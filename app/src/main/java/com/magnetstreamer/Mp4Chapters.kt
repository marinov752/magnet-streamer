package com.magnetstreamer

data class Chapter(val startMs: Long, val title: String)

/** Tags and structure read from an MP4/M4B file's moov box. */
class Mp4Info(
    val title: String?,
    val artist: String?,
    val album: String?,
    val durationMs: Long,
    val chapters: List<Chapter>,
    val cover: ByteArray?,
)

/** Random access to a file's bytes. May block until the bytes are downloaded. */
fun interface ByteSource {
    fun read(position: Long, length: Int): ByteArray
}

/**
 * Reads the chapter list embedded in an MP4/M4B/M4A file (ExoPlayer plays these files but does
 * not expose their chapters). Supports both chapter formats found in audiobooks:
 *  - Nero chapters: a `chpl` box in moov/udta (no extra reads needed)
 *  - QuickTime chapters: a text track referenced by `tref/chap`, whose samples hold the titles
 */
object Mp4Chapters {
    private const val MAX_MOOV = 64L * 1024 * 1024
    private const val MAX_CHAPTERS = 5000

    fun read(src: ByteSource, fileSize: Long): List<Chapter> = try {
        val moov = findMoov(src, fileSize)
        if (moov == null) emptyList() else chapters(moov, src, fileSize)
    } catch (e: Exception) {
        emptyList()
    }

    /** Title, author, duration, chapters and cover art in one pass over the moov box. */
    fun readInfo(src: ByteSource, fileSize: Long): Mp4Info? {
        val moov = findMoov(src, fileSize) ?: return null
        val root = Box("moov", 0, moov.size)
        val tags = try { tags(moov, root) } catch (_: Exception) { emptyMap() }
        val chapters = try { chapters(moov, src, fileSize) } catch (_: Exception) { emptyList() }
        return Mp4Info(
            title = tags["©nam"]?.let { String(it, Charsets.UTF_8).trim() }?.ifBlank { null },
            artist = (tags["©ART"] ?: tags["aART"] ?: tags["©wrt"])
                ?.let { String(it, Charsets.UTF_8).trim() }?.ifBlank { null },
            album = tags["©alb"]?.let { String(it, Charsets.UTF_8).trim() }?.ifBlank { null },
            durationMs = try { duration(moov, root) } catch (_: Exception) { 0L },
            chapters = chapters,
            cover = tags["covr"],
        )
    }

    private fun chapters(moov: ByteArray, src: ByteSource, fileSize: Long): List<Chapter> {
        val nero = neroChapters(moov)
        return if (nero.size > 1) nero else quickTimeChapters(moov, src, fileSize)
    }

    private fun duration(m: ByteArray, root: Box): Long {
        val mvhd = child(m, root, "mvhd") ?: return 0
        val v1 = m[mvhd.start].toInt() == 1
        val timescale = u32(m, mvhd.start + if (v1) 20 else 12)
        val duration = if (v1) u64(m, mvhd.start + 24) else u32(m, mvhd.start + 16)
        return if (timescale > 0) duration * 1000 / timescale else 0
    }

    /** iTunes-style tags from moov/udta/meta/ilst: name -> raw data payload. */
    private fun tags(m: ByteArray, root: Box): Map<String, ByteArray> {
        val meta = path(m, root, "udta", "meta") ?: return emptyMap()
        // ISO "meta" is a full box (4 bytes version/flags before its children); QuickTime's is not.
        // QuickTime style: the first child's type is at +4; ISO style: at +8.
        val quickTimeStyle = fourcc(m, meta.start + 4) in setOf("hdlr", "ilst", "keys", "mhdr")
        val childrenStart = if (quickTimeStyle) meta.start else meta.start + 4
        val ilst = children(m, childrenStart, meta.end).firstOrNull { it.type == "ilst" } ?: return emptyMap()
        val out = HashMap<String, ByteArray>()
        for (item in children(m, ilst.start, ilst.end)) {
            val data = children(m, item.start, item.end).firstOrNull { it.type == "data" } ?: continue
            // data payload: 4 bytes type indicator + 4 bytes locale, then the value
            if (data.end - data.start <= 8) continue
            out.putIfAbsent(item.type, m.copyOfRange(data.start + 8, data.end))
        }
        return out
    }

    // ------------------------------------------------------------------ boxes

    private class Box(val type: String, val start: Int, val end: Int) // payload range

    private fun u32(d: ByteArray, p: Int): Long =
        ((d[p].toLong() and 0xff) shl 24) or ((d[p + 1].toLong() and 0xff) shl 16) or
            ((d[p + 2].toLong() and 0xff) shl 8) or (d[p + 3].toLong() and 0xff)

    private fun u64(d: ByteArray, p: Int): Long = (u32(d, p) shl 32) or u32(d, p + 4)

    private fun fourcc(d: ByteArray, p: Int) = String(d, p, 4, Charsets.ISO_8859_1)

    private fun children(d: ByteArray, from: Int, to: Int): List<Box> {
        val out = ArrayList<Box>()
        var p = from
        while (p + 8 <= to) {
            var size = u32(d, p)
            val type = fourcc(d, p + 4)
            var header = 8
            if (size == 1L) {
                if (p + 16 > to) break
                size = u64(d, p + 8)
                header = 16
            } else if (size == 0L) {
                size = (to - p).toLong()
            }
            if (size < header || p + size > to) break
            out.add(Box(type, p + header, (p + size).toInt()))
            p += size.toInt()
        }
        return out
    }

    private fun child(d: ByteArray, box: Box, type: String): Box? =
        children(d, box.start, box.end).firstOrNull { it.type == type }

    private fun path(d: ByteArray, root: Box, vararg types: String): Box? {
        var b = root
        for (t in types) b = child(d, b, t) ?: return null
        return b
    }

    /** Walks the top-level boxes (moov may come before or after the huge mdat). */
    private fun findMoov(src: ByteSource, fileSize: Long): ByteArray? {
        var pos = 0L
        for (i in 0 until 100) {
            if (pos + 8 > fileSize) return null
            val h = src.read(pos, minOf(16L, fileSize - pos).toInt())
            if (h.size < 8) return null
            var size = u32(h, 0)
            val type = fourcc(h, 4)
            var header = 8
            if (size == 1L) {
                if (h.size < 16) return null
                size = u64(h, 8)
                header = 16
            } else if (size == 0L) {
                size = fileSize - pos
            }
            if (size < header) return null
            if (type == "moov") {
                if (size > MAX_MOOV) return null
                return src.read(pos + header, (size - header).toInt())
            }
            pos += size
        }
        return null
    }

    // ------------------------------------------------------------------ Nero (chpl)

    private fun neroChapters(m: ByteArray): List<Chapter> {
        val chpl = path(m, Box("moov", 0, m.size), "udta", "chpl") ?: return emptyList()
        var p = chpl.start
        val version = m[p].toInt() and 0xff
        p += 4 // version + flags
        if (version != 0) p += 4
        if (p >= chpl.end) return emptyList()
        val count = m[p].toInt() and 0xff
        p += 1
        val list = ArrayList<Chapter>()
        for (i in 0 until count) {
            if (p + 9 > chpl.end) break
            val start = u64(m, p) // 100 ns units
            p += 8
            val len = m[p].toInt() and 0xff
            p += 1
            if (p + len > chpl.end) break
            val title = String(m, p, len, Charsets.UTF_8).trim()
            p += len
            list.add(Chapter(start / 10_000, title.ifBlank { "Chapter ${i + 1}" }))
        }
        return list
    }

    // ------------------------------------------------------------------ QuickTime chapter track

    private fun trackId(m: ByteArray, trak: Box): Long {
        val tkhd = child(m, trak, "tkhd") ?: return -1
        val version = m[tkhd.start].toInt()
        return u32(m, tkhd.start + if (version == 1) 20 else 12)
    }

    private fun handler(m: ByteArray, trak: Box): String? {
        val hdlr = path(m, trak, "mdia", "hdlr") ?: return null
        return fourcc(m, hdlr.start + 8)
    }

    private fun quickTimeChapters(m: ByteArray, src: ByteSource, fileSize: Long): List<Chapter> {
        val traks = children(m, 0, m.size).filter { it.type == "trak" }

        val chapterIds = HashSet<Long>()
        for (t in traks) {
            val chap = path(m, t, "tref", "chap") ?: continue
            var p = chap.start
            while (p + 4 <= chap.end) {
                chapterIds.add(u32(m, p)); p += 4
            }
        }
        val trak = traks.firstOrNull { trackId(m, it) in chapterIds }
            ?: traks.firstOrNull { handler(m, it) == "text" }
            ?: return emptyList()

        val mdhd = path(m, trak, "mdia", "mdhd") ?: return emptyList()
        val timescale = if (m[mdhd.start].toInt() == 1) u32(m, mdhd.start + 20) else u32(m, mdhd.start + 12)
        if (timescale <= 0) return emptyList()
        val stbl = path(m, trak, "mdia", "minf", "stbl") ?: return emptyList()

        // Sample start times (stts).
        val starts = ArrayList<Long>()
        val stts = child(m, stbl, "stts") ?: return emptyList()
        run {
            val entries = u32(m, stts.start + 4).toInt()
            var p = stts.start + 8
            var t = 0L
            for (e in 0 until entries) {
                if (p + 8 > stts.end) break
                val count = u32(m, p)
                val delta = u32(m, p + 4)
                p += 8
                var k = 0L
                while (k < count && starts.size < MAX_CHAPTERS) {
                    starts.add(t); t += delta; k++
                }
            }
        }

        // Sample sizes (stsz).
        val stsz = child(m, stbl, "stsz") ?: return emptyList()
        val fixedSize = u32(m, stsz.start + 4)
        val sampleCount = minOf(u32(m, stsz.start + 8), MAX_CHAPTERS.toLong()).toInt()
        val sizes = IntArray(sampleCount) { i ->
            if (fixedSize != 0L) fixedSize.toInt() else u32(m, stsz.start + 12 + 4 * i).toInt()
        }

        // Chunk offsets (stco / co64).
        val chunkOffsets: LongArray = child(m, stbl, "stco")?.let { b ->
            val n = u32(m, b.start + 4).toInt()
            LongArray(n) { u32(m, b.start + 8 + 4 * it) }
        } ?: child(m, stbl, "co64")?.let { b ->
            val n = u32(m, b.start + 4).toInt()
            LongArray(n) { u64(m, b.start + 8 + 8 * it) }
        } ?: return emptyList()

        // Samples per chunk (stsc).
        val stsc = child(m, stbl, "stsc") ?: return emptyList()
        val stscCount = u32(m, stsc.start + 4).toInt()
        if (stscCount == 0) return emptyList()
        val firstChunk = IntArray(stscCount) { u32(m, stsc.start + 8 + 12 * it).toInt() }
        val perChunk = IntArray(stscCount) { u32(m, stsc.start + 12 + 12 * it).toInt() }

        val offsets = LongArray(sizes.size)
        var sample = 0
        var entry = 0
        for (c in chunkOffsets.indices) {
            val chunkNumber = c + 1
            while (entry + 1 < stscCount && firstChunk[entry + 1] <= chunkNumber) entry++
            var off = chunkOffsets[c]
            for (k in 0 until perChunk[entry]) {
                if (sample >= sizes.size) break
                offsets[sample] = off
                off += sizes[sample]
                sample++
            }
            if (sample >= sizes.size) break
        }

        val n = minOf(sample, starts.size)
        val chapters = ArrayList<Chapter>(n)
        for (i in 0 until n) {
            var title = ""
            val size = sizes[i]
            if (size >= 2 && offsets[i] + size <= fileSize) {
                title = decodeTextSample(src.read(offsets[i], minOf(size, 2048)))
            }
            chapters.add(Chapter(starts[i] * 1000 / timescale, title.ifBlank { "Chapter ${i + 1}" }))
        }
        return chapters
    }

    /** QuickTime text sample: 16-bit length, then UTF-8 (or UTF-16 with BOM) text. */
    private fun decodeTextSample(b: ByteArray): String {
        if (b.size < 2) return ""
        val len = minOf(((b[0].toInt() and 0xff) shl 8) or (b[1].toInt() and 0xff), b.size - 2)
        if (len <= 0) return ""
        val isBomBE = len >= 2 && b[2] == 0xFE.toByte() && b[3] == 0xFF.toByte()
        val isBomLE = len >= 2 && b[2] == 0xFF.toByte() && b[3] == 0xFE.toByte()
        return when {
            isBomBE -> String(b, 4, len - 2, Charsets.UTF_16BE)
            isBomLE -> String(b, 4, len - 2, Charsets.UTF_16LE)
            else -> String(b, 2, len, Charsets.UTF_8)
        }.trim()
    }
}
