package com.magnetstreamer

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLDecoder

sealed interface Screen {
    data object Libraries : Screen
    data object Library : Screen
    data class BookDetail(val bookId: Int) : Screen
    data object Player : Screen
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx: Application get() = getApplication()

    // ------------------------------------------------------------------ navigation

    var stack by mutableStateOf<List<Screen>>(listOf(Screen.Libraries))
        private set
    val screen: Screen get() = stack.last()

    fun navigate(s: Screen) {
        if (stack.last() != s) stack = stack + s
    }

    /** Returns false when there is nothing to go back to (let the system close the app). */
    fun back(): Boolean {
        if (stack.size <= 1) return false
        stack = stack.dropLast(1)
        return true
    }

    // ------------------------------------------------------------------ state

    var libraries by mutableStateOf(Prefs.libraries(app))
        private set
    var hash by mutableStateOf<String?>(null)
        private set
    var libraryName by mutableStateOf("")
        private set
    var snapshot by mutableStateOf<Snapshot?>(null)
        private set
    var books by mutableStateOf<List<Book>>(emptyList())
        private set
    var booksLoaded by mutableStateOf(false)
        private set
    val meta = mutableStateMapOf<Int, BookMeta>()
    var fileProgress by mutableStateOf(LongArray(0))
        private set
    var offline by mutableStateOf<Set<Int>>(emptySet())
        private set
    var positions by mutableStateOf<List<FilePosition>>(emptyList())
        private set
    var storage by mutableStateOf(0L to 0L)
        private set
    var query by mutableStateOf("")
    var downloadedOnly by mutableStateOf(false)

    /** Top-level folders of the library (e.g. genres) with their book counts. */
    var categories by mutableStateOf<List<Pair<String, Int>>>(emptyList())
        private set
    var category by mutableStateOf<String?>(null)
    var message by mutableStateOf<String?>(null)
    var coversOnMobile by mutableStateOf(Prefs.coversOnMobileData(app))
        private set

    private var bookByFile: Map<Int, Book> = emptyMap()
    private var pollJob: Job? = null
    private val metaJobs = HashMap<Int, Job>()

    init {
        // Reopen the library used last time.
        libraries.firstOrNull()?.let { openLibrary(it.magnet) }
    }

    // ------------------------------------------------------------------ libraries

    fun openLibrary(input: String) {
        val magnet = normalizeMagnet(input)
        if (magnet == null) {
            message = "That doesn't look like a magnet link"
            return
        }
        viewModelScope.launch {
            val h = try {
                withContext(Dispatchers.IO) { TorrentEngine.add(magnet) }
            } catch (e: Exception) {
                message = "Invalid magnet link: ${e.message}"
                return@launch
            }
            if (h != hash) {
                pollJob?.cancel()
                books = emptyList()
                categories = emptyList()
                category = null
                booksLoaded = false
                bookByFile = emptyMap()
                fileProgress = LongArray(0)
                snapshot = null
                meta.clear()
                meta.putAll(withContext(Dispatchers.IO) { Library.loadMeta(ctx, h) })
            }
            hash = h
            libraryName = libraries.firstOrNull { it.hash == h }?.name?.takeIf { it != h }
                ?: displayName(magnet) ?: h
            Prefs.touchLibrary(ctx, h, magnet, libraryName)
            libraries = Prefs.libraries(ctx)
            offline = Prefs.offlineFiles(ctx, h)
            refreshPositions()
            stack = listOf(Screen.Library)
            poll(h)
        }
    }

    private fun poll(h: String) {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            var n = 0
            while (isActive) {
                val snap = withContext(Dispatchers.IO) { runCatching { TorrentEngine.snapshot(h) }.getOrNull() }
                if (h != hash) return@launch
                if (snap != null) {
                    snapshot = snap
                    if (!booksLoaded && snap.hasMetadata) loadBooks(h, snap.name)
                    if (booksLoaded) {
                        fileProgress = withContext(Dispatchers.IO) { runCatching { TorrentEngine.fileProgress(h) }.getOrDefault(LongArray(0)) }
                    }
                }
                if (booksLoaded && n % 15 == 0) refreshStorage()
                n++
                delay(2000)
            }
        }
    }

    private suspend fun loadBooks(h: String, name: String) {
        val built = withContext(Dispatchers.Default) {
            val handle = TorrentEngine.find(h) ?: return@withContext null
            val ti = handle.torrentFile() ?: return@withContext null
            Library.buildBooks(TorrentEngine.files(ti))
        } ?: return
        if (h != hash) return
        books = built
        bookByFile = built.flatMap { b -> b.files.map { it.index to b } }.toMap()
        categories = built.mapNotNull { it.category }.groupingBy { it }.eachCount()
            .toList().sortedWith(compareBy<Pair<String, Int>, String>(NaturalOrder) { it.first })
        if (category != null && categories.none { it.first == category }) category = null
        booksLoaded = true
        libraryName = name
        Prefs.renameLibrary(ctx, h, name)
        libraries = Prefs.libraries(ctx)
    }

    fun removeLibrary(ref: LibraryRef, player: Player?) {
        if (PlaybackService.parseMediaId(player?.currentMediaItem?.mediaId)?.first == ref.hash) {
            player?.stop()
            player?.clearMediaItems()
        }
        Prefs.removeLibrary(ctx, ref.hash)
        libraries = Prefs.libraries(ctx)
        if (ref.hash == hash) {
            pollJob?.cancel()
            hash = null
            books = emptyList()
            booksLoaded = false
            stack = listOf(Screen.Libraries)
        }
        viewModelScope.launch(Dispatchers.IO) { TorrentEngine.removeLibrary(ref.hash, ref.name) }
    }

    fun showLibraries() {
        stack = listOf(Screen.Libraries)
    }

    fun changeCoversOnMobile(on: Boolean) {
        Prefs.setCoversOnMobileData(ctx, on)
        coversOnMobile = on
    }

    fun refreshStorage() {
        val h = hash ?: return
        viewModelScope.launch {
            storage = withContext(Dispatchers.IO) { runCatching { TorrentEngine.storage(h) }.getOrDefault(0L to 0L) }
        }
    }

    fun clearCache() {
        val h = hash ?: return
        viewModelScope.launch {
            message = "Clearing streamed data…"
            withContext(Dispatchers.IO) { runCatching { TorrentEngine.clearCache(h) } }
            refreshStorage()
            message = "Cache cleared. Downloaded books were kept."
        }
    }

    fun refreshPositions() {
        val h = hash ?: return
        positions = Prefs.positions(ctx, h)
    }

    fun onBackground() {
        viewModelScope.launch(Dispatchers.IO) { runCatching { TorrentEngine.saveAll() } }
    }

    // ------------------------------------------------------------------ books

    fun book(id: Int): Book? = books.firstOrNull { it.id == id }
    fun bookOfFile(fileIndex: Int): Book? = bookByFile[fileIndex]

    fun titleOf(book: Book): String = meta[book.id]?.title ?: book.title
    fun authorOf(book: Book): String? = meta[book.id]?.author ?: book.author

    fun visibleBooks(): List<Book> {
        val q = query.trim()
        val cat = category
        return books.filter { b ->
            (!downloadedOnly || isOffline(b)) &&
                (cat == null || b.category == cat) &&
                (q.isEmpty() || titleOf(b).contains(q, ignoreCase = true) ||
                    (authorOf(b)?.contains(q, ignoreCase = true) ?: false))
        }
    }

    fun isOffline(book: Book) = book.fileIndices.all { it in offline }

    /** 0..1 of the book's bytes on the device. */
    fun downloaded(book: Book): Float {
        if (book.size == 0L) return 0f
        val done = book.files.sumOf { fileProgress.getOrNull(it.index) ?: 0L }
        return (done.toFloat() / book.size).coerceIn(0f, 1f)
    }

    fun resumePoint(book: Book): FilePosition? = positions.firstOrNull { it.fileIndex in book.fileIndices }

    /** 0..1 of the book listened to. */
    fun listened(book: Book): Float {
        val p = resumePoint(book) ?: return 0f
        val inFile = if (p.durationMs > 0) p.positionMs.toFloat() / p.durationMs else 0f
        val fileIdx = book.fileIndices.indexOf(p.fileIndex).coerceAtLeast(0)
        return ((fileIdx + inFile) / book.files.size).coerceIn(0f, 1f)
    }

    fun continueListening(): List<Book> =
        positions.mapNotNull { bookByFile[it.fileIndex] }.distinctBy { it.id }.take(12)

    fun toggleOffline(book: Book) {
        val h = hash ?: return
        val on = !isOffline(book)
        offline = if (on) offline + book.fileIndices else offline - book.fileIndices.toSet()
        message = if (on) "Downloading \"${titleOf(book)}\" for offline listening"
        else "Removed from downloads. Its space is freed when the cache is cleared."
        viewModelScope.launch(Dispatchers.IO) { runCatching { TorrentEngine.setOffline(h, book.fileIndices, on) } }
    }

    /** Reads title / author / duration / chapters (and an embedded cover) from the M4B. */
    fun loadBookMeta(book: Book) {
        val h = hash ?: return
        if (meta.containsKey(book.id) || metaJobs[book.id]?.isActive == true) return
        val audio = book.files.first()
        if (Media.ext(audio.name) !in Media.mp4Family) return
        metaJobs[book.id] = viewModelScope.launch {
            val info = withContext(Dispatchers.IO) {
                runCatching {
                    val source = ByteSource { pos, len -> TorrentEngine.readBytes(h, audio.index, pos, len) { false } }
                    Mp4Chapters.readInfo(source, audio.size)
                }.getOrNull()
            } ?: return@launch
            if (h != hash) return@launch
            meta[book.id] = BookMeta(info.title, info.artist, info.durationMs, info.chapters)
            withContext(Dispatchers.IO) {
                if (book.cover == null) info.cover?.let { Covers.store(ctx, h, book.id, it) }
                Library.saveMeta(ctx, h, HashMap(meta))
            }
        }
    }

    // ------------------------------------------------------------------ playback

    /** Starts a book; by default where it was left off. */
    fun play(player: Player?, book: Book, fileIndex: Int? = null, positionMs: Long? = null) {
        val h = hash ?: return
        if (player == null) {
            message = "Player is starting, try again in a second"
            return
        }
        val resume = resumePoint(book)
        val startFile = fileIndex ?: resume?.fileIndex ?: book.files.first().index
        var startPos = positionMs ?: if (resume != null && resume.fileIndex == startFile) resume.positionMs else 0L
        // Finished? Start over.
        if (positionMs == null && resume != null && resume.durationMs > 0 &&
            resume.positionMs > resume.durationMs - 5_000 && startFile == book.files.last().index
        ) startPos = 0L

        val artwork = Covers.jpegBytes(ctx, h, book.id)
        val title = titleOf(book)
        val items = book.files.map { f ->
            val url = StreamServer.url(h, f)
            val md = MediaMetadata.Builder()
                .setTitle(if (book.files.size > 1) f.name.substringBeforeLast('.') else title)
                .setAlbumTitle(title)
                .setArtist(authorOf(book))
            if (artwork != null) md.setArtworkData(artwork, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
            MediaItem.Builder()
                .setMediaId(PlaybackService.mediaId(h, f.index))
                .setUri(url)
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse(url)).build())
                .setMediaMetadata(md.build())
                .build()
        }
        val startIndex = book.files.indexOfFirst { it.index == startFile }.coerceAtLeast(0)
        player.setMediaItems(items, startIndex, startPos)
        player.prepare()
        player.play()
    }

    override fun onCleared() {
        pollJob?.cancel()
    }

    private fun displayName(magnet: String): String? =
        magnet.substringAfter('?', "").split('&')
            .firstOrNull { it.startsWith("dn=") }
            ?.removePrefix("dn=")
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            ?.takeIf { it.isNotBlank() }
}
