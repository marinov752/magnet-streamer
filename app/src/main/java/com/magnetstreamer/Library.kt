package com.magnetstreamer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A book in a library torrent: either one audio file (typically .m4b), or a folder of
 * audio files that belong together (one MP3 per chapter).
 */
data class Book(
    val id: Int, // index of the first audio file: stable for the torrent
    val title: String,
    val files: List<TorrentFile>,
    val cover: TorrentFile?, // image next to the audio, if the torrent has one
) {
    val size: Long get() = files.sumOf { it.size }
    val fileIndices: List<Int> get() = files.map { it.index }
}

/** Details read from the audio file itself (M4B tags) — cached per library. */
data class BookMeta(
    val title: String?,
    val author: String?,
    val durationMs: Long,
    val chapters: List<Chapter>,
)

object Library {
    private val imageExt = setOf("jpg", "jpeg", "png", "webp")
    private val preferredCoverNames = listOf("cover", "folder", "front", "poster")

    private fun dir(path: String) = path.substringBeforeLast('/', "")
    private fun base(name: String) = name.substringBeforeLast('.')
    private fun isImage(name: String) = Media.ext(name) in imageExt

    /** Groups the torrent's audio files into books and pairs each with a cover image. */
    fun buildBooks(files: List<TorrentFile>): List<Book> {
        val audio = files.filter { Media.isAudio(it.name) }
        val imagesByDir = files.filter { isImage(it.name) }.groupBy { dir(it.path) }
        val rootDir = files.map { dir(it.path) }.minByOrNull { it.length } ?: ""
        val books = ArrayList<Book>()

        for ((d, list) in audio.groupBy { dir(it.path) }) {
            val sorted = list.sortedWith(compareBy<TorrentFile, String>(NaturalOrder) { it.path })
            val images = imagesByDir[d].orEmpty()
            val eachFileIsABook = d == rootDir || sorted.size == 1 || sorted.size > 300 ||
                sorted.all { Media.ext(it.name) == "m4b" }

            if (eachFileIsABook) {
                for (f in sorted) {
                    // A single book in its own folder is usually best named after the folder.
                    val title = if (sorted.size == 1 && d != rootDir) d.substringAfterLast('/') else base(f.name)
                    books += Book(f.index, title, listOf(f), coverFor(f, images, onlyBookInDir = sorted.size == 1))
                }
            } else {
                books += Book(sorted.first().index, d.substringAfterLast('/'), sorted, folderCover(images))
            }
        }
        return books.sortedWith(compareBy<Book, String>(NaturalOrder) { it.title })
    }

    private fun coverFor(f: TorrentFile, images: List<TorrentFile>, onlyBookInDir: Boolean): TorrentFile? {
        val name = base(f.name)
        images.firstOrNull { base(it.name).equals(name, ignoreCase = true) }?.let { return it }
        return if (onlyBookInDir) folderCover(images) else null
    }

    private fun folderCover(images: List<TorrentFile>): TorrentFile? {
        for (n in preferredCoverNames) {
            images.firstOrNull { base(it.name).equals(n, ignoreCase = true) }?.let { return it }
        }
        return images.minWithOrNull(compareBy<TorrentFile, String>(NaturalOrder) { it.name })
    }

    // ------------------------------------------------------------------ cached book details

    private fun metaFile(ctx: Context, hash: String) = File(File(ctx.filesDir, "meta").apply { mkdirs() }, "$hash.json")

    fun loadMeta(ctx: Context, hash: String): Map<Int, BookMeta> {
        val f = metaFile(ctx, hash)
        if (!f.exists()) return emptyMap()
        return try {
            val root = JSONObject(f.readText())
            root.keys().asSequence().associate { key ->
                val o = root.getJSONObject(key)
                val ch = o.optJSONArray("chapters") ?: JSONArray()
                key.toInt() to BookMeta(
                    title = o.optString("title").ifBlank { null },
                    author = o.optString("author").ifBlank { null },
                    durationMs = o.optLong("duration"),
                    chapters = (0 until ch.length()).map {
                        val c = ch.getJSONObject(it)
                        Chapter(c.getLong("s"), c.getString("t"))
                    },
                )
            }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    @Synchronized
    fun saveMeta(ctx: Context, hash: String, all: Map<Int, BookMeta>) {
        val root = JSONObject()
        for ((id, m) in all) {
            val ch = JSONArray()
            m.chapters.forEach { ch.put(JSONObject().put("s", it.startMs).put("t", it.title)) }
            root.put(
                id.toString(),
                JSONObject().put("title", m.title ?: "").put("author", m.author ?: "")
                    .put("duration", m.durationMs).put("chapters", ch),
            )
        }
        val f = metaFile(ctx, hash)
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(root.toString())
        tmp.renameTo(f)
    }
}
