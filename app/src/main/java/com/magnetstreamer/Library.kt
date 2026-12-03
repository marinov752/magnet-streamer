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
    val author: String? = null, // from "Author - Title" file names or an author folder
    val category: String? = null, // top-level folder, e.g. "Category/Author/Title/book.m4b"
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

    /**
     * Groups the torrent's audio files into books and pairs each with a cover image.
     * Folders above a book are read as Category / Author / …, a common library layout.
     */
    fun buildBooks(files: List<TorrentFile>): List<Book> {
        val audio = files.filter { Media.isAudio(it.name) }
        val imagesByDir = files.filter { isImage(it.name) }.groupBy { dir(it.path) }
        // Multi-file torrents keep everything under one top folder (the torrent's name).
        val firstSegments = files.map { it.path.substringBefore('/', "") }.toSet()
        val rootDir = if (firstSegments.size == 1) firstSegments.first() else ""
        val books = ArrayList<Book>()

        fun segments(d: String) = d.removePrefix(rootDir).split('/').filter { it.isNotEmpty() }

        for ((d, list) in audio.groupBy { dir(it.path) }) {
            val sorted = list.sortedWith(compareBy<TorrentFile, String>(NaturalOrder) { it.path })
            val images = imagesByDir[d].orEmpty()
            val eachFileIsABook = d == rootDir || sorted.size == 1 || sorted.size > 300 ||
                sorted.all { Media.ext(it.name) == "m4b" }
            val segs = segments(d)

            if (eachFileIsABook) {
                val ownFolder = sorted.size == 1 && d != rootDir
                // Folders above the book: the book's own folder doesn't count.
                val parents = if (ownFolder) segs.dropLast(1) else segs
                for (f in sorted) {
                    // A single book in its own folder is usually best named after the folder.
                    val folderTitle = if (ownFolder) segs.last() else null
                    val (fileAuthor, fileTitle) = splitAuthorTitle(base(f.name), folderTitle)
                    books += Book(
                        id = f.index,
                        title = folderTitle ?: fileTitle,
                        files = listOf(f),
                        cover = coverFor(f, images, onlyBookInDir = sorted.size == 1),
                        author = fileAuthor ?: parents.getOrNull(1),
                        category = parents.firstOrNull(),
                    )
                }
            } else {
                val parents = segs.dropLast(1)
                books += Book(
                    id = sorted.first().index,
                    title = segs.lastOrNull() ?: d,
                    files = sorted,
                    cover = folderCover(images),
                    author = parents.getOrNull(1),
                    category = parents.firstOrNull(),
                )
            }
        }
        return books.sortedWith(compareBy<Book, String>(NaturalOrder) { it.title })
    }

    /**
     * "Author - Title" file names: returns (author, title). When the book has its own folder,
     * only trust the split if the part after " - " matches the folder name.
     */
    private fun splitAuthorTitle(name: String, folderTitle: String?): Pair<String?, String> {
        val i = name.indexOf(" - ")
        if (i <= 0) return null to name
        val author = name.substring(0, i).trim()
        val title = name.substring(i + 3).trim()
        if (author.isEmpty() || title.isEmpty()) return null to name
        if (folderTitle != null && !title.equals(folderTitle, ignoreCase = true)) return null to name
        return author to title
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

    private fun filesCache(ctx: Context, hash: String) = File(File(ctx.filesDir, "library"), "$hash.json")

    /** Saves the torrent's file list so the library shows instantly at the next launch. */
    fun saveFiles(ctx: Context, hash: String, files: List<TorrentFile>) {
        val f = filesCache(ctx, hash)
        if (f.exists()) return // a torrent's files never change
        runCatching {
            f.parentFile?.mkdirs()
            val arr = JSONArray()
            files.forEach { arr.put(JSONArray().put(it.index).put(it.path).put(it.size)) }
            val tmp = File(f.path + ".tmp")
            tmp.writeText(arr.toString())
            tmp.renameTo(f)
        }
    }

    /** The file list saved by [saveFiles], or null if there is none yet. */
    fun loadFiles(ctx: Context, hash: String): List<TorrentFile>? {
        val f = filesCache(ctx, hash)
        if (!f.exists()) return null
        return runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { i ->
                val a = arr.getJSONArray(i)
                val path = a.getString(1)
                TorrentFile(a.getInt(0), path, path.substringAfterLast('/'), a.getLong(2))
            }
        }.getOrNull()
    }

    fun deleteFiles(ctx: Context, hash: String) {
        filesCache(ctx, hash).delete()
    }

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
