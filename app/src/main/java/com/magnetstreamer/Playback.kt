package com.magnetstreamer

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import java.io.File

/**
 * The open library's books, shared by the UI and the playback service (which may run alone,
 * e.g. when Android Auto starts it).
 */
object LibraryStore {
    @Volatile
    var hash: String? = null
        private set

    @Volatile
    var books: List<Book> = emptyList()
        private set

    @Volatile
    private var byFile: Map<Int, Book> = emptyMap()

    @Volatile
    var meta: Map<Int, BookMeta> = emptyMap()

    fun set(hash: String, books: List<Book>, meta: Map<Int, BookMeta>) {
        this.hash = hash
        this.books = books
        this.byFile = books.flatMap { b -> b.files.map { it.index to b } }.toMap()
        this.meta = meta
    }

    fun book(id: Int): Book? = books.firstOrNull { it.id == id }
    fun bookOfFile(fileIndex: Int): Book? = byFile[fileIndex]

    fun titleOf(b: Book) = meta[b.id]?.title ?: b.title
    fun authorOf(b: Book) = meta[b.id]?.author ?: b.author

    /** Opens the most recent library if the UI hasn't (blocking; call off the main thread). */
    fun ensureLoaded(ctx: Context, timeoutMs: Long = 20_000): Boolean {
        if (hash != null && books.isNotEmpty()) return true
        val ref = Prefs.startupLibrary(ctx) ?: return false
        // Saved file list: browsable at once; the engine loads the torrent in the background.
        Library.loadFiles(ctx, ref.hash)?.let { files ->
            set(ref.hash, Library.buildBooks(files), Library.loadMeta(ctx, ref.hash))
            kotlin.concurrent.thread(name = "auto-open") { runCatching { TorrentEngine.add(ref.magnet) } }
            return true
        }
        val h = runCatching { TorrentEngine.add(ref.magnet) }.getOrNull() ?: return false
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val ti = TorrentEngine.find(h)?.torrentFile()
            if (ti != null) {
                if (hash == null || books.isEmpty()) {
                    set(h, Library.buildBooks(TorrentEngine.files(ti)), Library.loadMeta(ctx, h))
                }
                return true
            }
            Thread.sleep(300)
        }
        return false
    }
}

/** Builds the player's queue for a book; used by the app and by Android Auto. */
object Playlists {
    const val COVER_AUTHORITY = "com.magnetstreamer.covers"

    fun coverUri(hash: String, bookId: Int): Uri = Uri.parse("content://$COVER_AUTHORITY/$hash/$bookId.jpg")

    fun items(ctx: Context, hash: String, book: Book): List<MediaItem> {
        val title = LibraryStore.titleOf(book)
        val author = LibraryStore.authorOf(book)
        val hasCover = Covers.jpegBytes(ctx, hash, book.id) != null
        return book.files.map { f ->
            val url = StreamServer.url(hash, f)
            val md = MediaMetadata.Builder()
                .setTitle(if (book.files.size > 1) f.name.substringBeforeLast('.') else title)
                .setAlbumTitle(title)
                .setArtist(author)
                .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)
                // Lets the player know which book this is (finished, speed, sleep timer).
                .setExtras(Bundle().apply { putInt(PlaybackService.EXTRA_BOOK_ID, book.id) })
            if (hasCover) md.setArtworkUri(coverUri(hash, book.id))
            MediaItem.Builder()
                .setMediaId(PlaybackService.mediaId(hash, f.index))
                .setUri(url)
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse(url)).build())
                .setMediaMetadata(md.build())
                .build()
        }
    }

    /** Where to start: an explicit spot, else where the book was left (from the start if finished). */
    fun start(ctx: Context, hash: String, book: Book, fileIndex: Int? = null, positionMs: Long? = null): Pair<Int, Long> {
        val resume = Prefs.positions(ctx, hash).firstOrNull { it.fileIndex in book.fileIndices }
        val startFile = fileIndex ?: resume?.fileIndex ?: book.files.first().index
        var pos = positionMs ?: if (resume != null && resume.fileIndex == startFile) resume.positionMs else 0L
        if (positionMs == null && resume != null && resume.durationMs > 0 &&
            resume.positionMs > resume.durationMs - 5_000 && startFile == book.files.last().index
        ) pos = 0L
        return book.files.indexOfFirst { it.index == startFile }.coerceAtLeast(0) to pos
    }

    /** A playable entry for browsing (Android Auto). */
    fun bookItem(ctx: Context, hash: String, book: Book): MediaItem {
        val md = MediaMetadata.Builder()
            .setTitle(LibraryStore.titleOf(book))
            .setArtist(LibraryStore.authorOf(book))
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
        if (Covers.jpegBytes(ctx, hash, book.id) != null) md.setArtworkUri(coverUri(hash, book.id))
        return MediaItem.Builder().setMediaId("book:${book.id}").setMediaMetadata(md.build()).build()
    }

    fun folderItem(id: String, title: String): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS)
                .build(),
        )
        .build()
}

/** Serves saved cover images read-only, so Android Auto and the lock screen can show them. */
class CoverProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val ctx = context ?: return null
        val root = File(ctx.filesDir, "covers").canonicalFile
        val file = File(root, uri.path.orEmpty().trimStart('/')).canonicalFile
        if (!file.path.startsWith(root.path + File.separator) || !file.exists()) return null
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri) = "image/jpeg"
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
