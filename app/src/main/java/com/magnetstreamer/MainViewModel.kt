package com.magnetstreamer

import android.app.Application
import android.net.Uri
import androidx.compose.foundation.lazy.grid.LazyGridState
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
    data object Settings : Screen
    data object Downloads : Screen
    data object Stats : Screen
    data class Author(val name: String) : Screen
}

/** What the library grid shows. */
sealed interface Shelf {
    data object All : Shelf
    data object Downloaded : Shelf
    data class Status(val status: BookStatus) : Shelf
    data class Custom(val listId: String) : Shelf
}

/** Storage used by the open library, in bytes. */
data class StorageUse(val downloads: Long = 0, val streamCache: Long = 0, val covers: Long = 0, val coverCount: Int = 0)

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx: Application get() = getApplication()

    // ------------------------------------------------------------------ navigation

    // With a library to open, start on it (it shows from the saved file list right away).
    var stack by mutableStateOf<List<Screen>>(
        listOf(if (Prefs.startupLibrary(app) != null) Screen.Library else Screen.Libraries),
    )
        private set

    /** True after [navigate], false after [back]: which way screens slide. */
    var navigatedForward by mutableStateOf(true)
        private set
    val screen: Screen get() = stack.last()

    fun navigate(s: Screen) {
        if (stack.last() == s) return
        navigatedForward = true
        stack = stack + s
    }

    /** Returns false when there is nothing to go back to (let the system close the app). */
    fun back(): Boolean {
        if (stack.size <= 1) return false
        navigatedForward = false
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

    /** Reading the saved book list (a moment at launch); no "getting the list" message then. */
    var restoring by mutableStateOf(false)
        private set
    val meta = mutableStateMapOf<Int, BookMeta>()
    var fileProgress by mutableStateOf(LongArray(0))
        private set
    var offline by mutableStateOf<Set<Int>>(emptySet())
        private set
    var positions by mutableStateOf<List<FilePosition>>(emptyList())
        private set
    var storage by mutableStateOf(StorageUse())
        private set
    var query by mutableStateOf("")
    var shelf by mutableStateOf<Shelf>(Shelf.All)
    var statuses by mutableStateOf<Map<Int, BookStatus>>(emptyMap())
        private set
    var lists by mutableStateOf<List<BookList>>(emptyList())
        private set

    /** Bumped when covers are cleared so visible tiles reload them. */
    var coverVersion by mutableStateOf(0)
        private set

    /** Top-level folders of the library (e.g. genres) with their book counts. */
    var categories by mutableStateOf<List<Pair<String, Int>>>(emptyList())
        private set
    var category by mutableStateOf<String?>(null)
    var message by mutableStateOf<String?>(null)
    var coversOnMobile by mutableStateOf(Prefs.coversOnMobileData(app))
        private set
    var smartRewind by mutableStateOf(Prefs.smartRewind(app))
        private set
    var skipSilence by mutableStateOf(Prefs.skipSilence(app))
        private set
    var volumeBoost by mutableStateOf(Prefs.volumeBoost(app))
        private set
    var sortMode by mutableStateOf(Prefs.sortMode(app))
        private set
    var cacheLimitMb by mutableStateOf(Prefs.cacheLimitMb(app))
        private set
    var wifiOnlyDownloads by mutableStateOf(Prefs.wifiOnlyDownloads(app))
        private set
    var downloadsAllowed by mutableStateOf(true)
        private set
    var pausedDownloads by mutableStateOf<Set<Int>>(emptySet())
        private set
    var bookmarks by mutableStateOf<List<Bookmark>>(emptyList())
        private set
    var defaultLibrary by mutableStateOf(Prefs.defaultLibrary(app))
        private set

    /** Books taken off "Continue listening" (book id -> when). */
    var hiddenFromContinue by mutableStateOf<Map<Int, Long>>(emptyMap())
        private set

    /** Where the cover that opened the current screen sits ("grid", "continue", "mini"), so it can fly. */
    var coverOrigin by mutableStateOf("grid")

    /** The library grid's scroll position, kept while you look at a book and come back. */
    var libraryGrid by mutableStateOf(LazyGridState())
        private set

    /** Shelf / category / search the grid was last shown with (to scroll to the top when it changes). */
    var gridFilter: Any? = null

    private var bookByFile: Map<Int, Book> = emptyMap()
    private var pollJob: Job? = null
    private val metaJobs = HashMap<Int, Job>()

    init {
        // Open the default library (or the one used last) straight away.
        Prefs.startupLibrary(app)?.let { openLibrary(it.magnet) }
    }

    // ------------------------------------------------------------------ libraries

    fun openLibrary(input: String) {
        val magnet = normalizeMagnet(input)
        if (magnet == null) {
            message = "That doesn't look like a magnet link"
            return
        }
        viewModelScope.launch {
            // Show the library at once from what was saved last time (the hash is in the link);
            // the torrent engine and peers catch up in the background.
            magnetHash(magnet)?.let { if (it != hash) switchTo(it, magnet) }
            val h = try {
                withContext(Dispatchers.IO) { TorrentEngine.add(magnet) }
            } catch (e: Exception) {
                message = "Invalid magnet link: ${e.message}"
                return@launch
            }
            if (h != hash) {
                switchTo(h, magnet)
            } else {
                Prefs.touchLibrary(ctx, h, magnet, libraryName)
                libraries = Prefs.libraries(ctx)
                stack = listOf(Screen.Library)
            }
            poll(h)
        }
    }

    private suspend fun switchTo(h: String, magnet: String) {
        pollJob?.cancel()
        books = emptyList()
        categories = emptyList()
        category = null
        shelf = Shelf.All
        booksLoaded = false
        bookByFile = emptyMap()
        fileProgress = LongArray(0)
        snapshot = null
        meta.clear()
        libraryGrid = LazyGridState()
        gridFilter = null
        hash = h
        libraryName = libraries.firstOrNull { it.hash == h }?.name?.takeIf { it != h }
            ?: displayName(magnet) ?: h
        Prefs.touchLibrary(ctx, h, magnet, libraryName)
        libraries = Prefs.libraries(ctx)
        offline = Prefs.offlineFiles(ctx, h)
        lists = Prefs.lists(ctx, h)
        bookmarks = Prefs.bookmarks(ctx, h)
        pausedDownloads = Prefs.pausedDownloads(ctx, h)
        hiddenFromContinue = Prefs.hiddenFromContinue(ctx, h)
        refreshPositions()
        navigatedForward = true
        stack = listOf(Screen.Library)
        restoring = true
        try {
            val (savedMeta, savedFiles) = withContext(Dispatchers.IO) { Library.loadMeta(ctx, h) to Library.loadFiles(ctx, h) }
            if (h != hash) return
            meta.putAll(savedMeta)
            if (savedFiles != null && !booksLoaded) showBooks(h, savedFiles, libraryName)
        } finally {
            restoring = false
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
                downloadsAllowed = TorrentEngine.downloadsAllowed
                n++
                delay(2000)
            }
        }
    }

    private suspend fun loadBooks(h: String, name: String) {
        val files = withContext(Dispatchers.Default) {
            val handle = TorrentEngine.find(h) ?: return@withContext null
            val ti = handle.torrentFile() ?: return@withContext null
            TorrentEngine.files(ti)
        } ?: return
        withContext(Dispatchers.IO) { Library.saveFiles(ctx, h, files) }
        showBooks(h, files, name)
        if (h != hash) return
        Prefs.renameLibrary(ctx, h, name)
        libraries = Prefs.libraries(ctx)
    }

    private suspend fun showBooks(h: String, files: List<TorrentFile>, name: String) {
        val built = withContext(Dispatchers.Default) { Library.buildBooks(files) }
        if (h != hash) return
        books = built
        bookByFile = built.flatMap { b -> b.files.map { it.index to b } }.toMap()
        LibraryStore.set(h, built, HashMap(meta))
        categories = built.mapNotNull { it.category }.groupingBy { it }.eachCount()
            .toList().sortedWith(compareBy<Pair<String, Int>, String>(NaturalOrder) { it.first })
        if (category != null && categories.none { it.first == category }) category = null
        booksLoaded = true
        libraryName = name
    }

    fun removeLibrary(ref: LibraryRef, player: Player?) {
        if (PlaybackService.parseMediaId(player?.currentMediaItem?.mediaId)?.first == ref.hash) {
            player?.stop()
            player?.clearMediaItems()
        }
        Prefs.removeLibrary(ctx, ref.hash)
        libraries = Prefs.libraries(ctx)
        defaultLibrary = Prefs.defaultLibrary(ctx)
        Library.deleteFiles(ctx, ref.hash)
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
        navigatedForward = true
        stack = listOf(Screen.Libraries)
    }

    /** Makes [ref] the library that opens at launch, or clears that when it already is. */
    fun toggleDefaultLibrary(ref: LibraryRef) {
        val new = if (defaultLibrary == ref.hash) null else ref.hash
        Prefs.setDefaultLibrary(ctx, new)
        defaultLibrary = new
        message = if (new != null) "\"${ref.name}\" opens at launch" else "Opens the library used last at launch"
    }

    fun changeSmartRewind(on: Boolean) {
        Prefs.setSmartRewind(ctx, on)
        smartRewind = on
    }

    fun changeSkipSilence(on: Boolean) {
        Prefs.setSkipSilence(ctx, on)
        skipSilence = on
    }

    fun changeVolumeBoost(mb: Int) {
        Prefs.setVolumeBoost(ctx, mb)
        volumeBoost = mb
    }

    fun changeSortMode(mode: SortMode) {
        Prefs.setSortMode(ctx, mode)
        sortMode = mode
    }

    fun changeCacheLimit(mb: Int) {
        Prefs.setCacheLimitMb(ctx, mb)
        cacheLimitMb = mb
    }

    fun changeWifiOnlyDownloads(on: Boolean) {
        Prefs.setWifiOnlyDownloads(ctx, on)
        wifiOnlyDownloads = on
        viewModelScope.launch(Dispatchers.IO) { TorrentEngine.updateDownloadPolicy() }
        downloadsAllowed = TorrentEngine.downloadsAllowed || !on
    }

    // ------------------------------------------------------------------ downloads queue

    /** Downloaded or downloading books, in queue order. */
    fun downloadQueue(): List<Book> {
        val order = offline.toList()
        return books.filter { isOffline(it) }.sortedBy { b -> order.indexOf(b.files.first().index) }
    }

    fun isPaused(book: Book) = book.fileIndices.any { it in pausedDownloads }

    fun setPaused(book: Book, paused: Boolean) {
        val h = hash ?: return
        pausedDownloads = if (paused) pausedDownloads + book.fileIndices else pausedDownloads - book.fileIndices.toSet()
        viewModelScope.launch(Dispatchers.IO) { runCatching { TorrentEngine.setDownloadPaused(h, book.fileIndices, paused) } }
    }

    fun setAllPaused(paused: Boolean) {
        val h = hash ?: return
        val files = downloadQueue().filter { downloaded(it) < 0.999f }.flatMap { it.fileIndices }
        pausedDownloads = if (paused) pausedDownloads + files else emptySet()
        viewModelScope.launch(Dispatchers.IO) { runCatching { TorrentEngine.setDownloadPaused(h, files, paused) } }
    }

    // ------------------------------------------------------------------ bookmarks

    fun bookmarksOf(book: Book): List<Bookmark> = bookmarks.filter { it.bookId == book.id }.sortedWith(
        compareBy<Bookmark>({ book.fileIndices.indexOf(it.fileIndex) }, { it.positionMs }),
    )

    fun addBookmark(book: Book, fileIndex: Int, positionMs: Long, note: String) {
        val h = hash ?: return
        val b = Bookmark(java.util.UUID.randomUUID().toString(), book.id, fileIndex, positionMs, note.trim(), System.currentTimeMillis())
        bookmarks = bookmarks + b
        Prefs.saveBookmarks(ctx, h, bookmarks)
        message = "Bookmark saved at ${formatDuration(positionMs)}"
    }

    fun deleteBookmark(id: String) {
        val h = hash ?: return
        bookmarks = bookmarks.filter { it.id != id }
        Prefs.saveBookmarks(ctx, h, bookmarks)
    }

    // ------------------------------------------------------------------ authors

    fun booksBy(author: String): List<Book> =
        books.filter { authorOf(it).equals(author, ignoreCase = true) }

    // ------------------------------------------------------------------ backup

    fun exportBackup(): String = Prefs.exportJson(ctx)

    /** Restores a backup, then reopens the library it contains. */
    fun importBackup(json: String) {
        if (!Prefs.importJson(ctx, json)) {
            message = "That file isn't a Magnet Streamer backup"
            return
        }
        libraries = Prefs.libraries(ctx)
        coversOnMobile = Prefs.coversOnMobileData(ctx)
        smartRewind = Prefs.smartRewind(ctx)
        skipSilence = Prefs.skipSilence(ctx)
        volumeBoost = Prefs.volumeBoost(ctx)
        sortMode = Prefs.sortMode(ctx)
        cacheLimitMb = Prefs.cacheLimitMb(ctx)
        wifiOnlyDownloads = Prefs.wifiOnlyDownloads(ctx)
        defaultLibrary = Prefs.defaultLibrary(ctx)
        hash = null
        message = "Backup restored"
        Prefs.startupLibrary(ctx)?.let { openLibrary(it.magnet) } ?: run { stack = listOf(Screen.Libraries) }
    }

    fun changeCoversOnMobile(on: Boolean) {
        Prefs.setCoversOnMobileData(ctx, on)
        coversOnMobile = on
    }

    fun refreshStorage() {
        val h = hash ?: return
        viewModelScope.launch {
            storage = withContext(Dispatchers.IO) {
                val (downloads, cache) = runCatching { TorrentEngine.storage(h) }.getOrDefault(0L to 0L)
                val (covers, coverCount) = Covers.usage(ctx, h)
                StorageUse(downloads, cache, covers, coverCount)
            }
        }
    }

    fun clearCovers() {
        val h = hash ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { Covers.clear(ctx, h) }
            coverVersion++
            refreshStorage()
            message = "Covers cleared. They load again as you browse."
        }
    }

    /** Turns every downloaded book back into stream-only and frees the space. */
    fun removeAllDownloads() {
        val h = hash ?: return
        val files = offline.toList()
        offline = emptySet()
        viewModelScope.launch {
            message = "Removing downloads…"
            withContext(Dispatchers.IO) {
                runCatching { TorrentEngine.setOffline(h, files, false) }
                runCatching { TorrentEngine.clearCache(h) }
            }
            refreshStorage()
            message = "Downloads removed"
        }
    }

    fun clearCache() {
        val h = hash ?: return
        viewModelScope.launch {
            message = "Clearing the stream cache…"
            withContext(Dispatchers.IO) { runCatching { TorrentEngine.clearCache(h) } }
            refreshStorage()
            message = "Stream cache cleared. Downloaded books and covers were kept."
        }
    }

    fun refreshPositions() {
        val h = hash ?: return
        positions = Prefs.positions(ctx, h)
        statuses = Prefs.statuses(ctx, h) // the player marks books finished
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
        val s = shelf
        val listBooks = (s as? Shelf.Custom)?.let { c -> lists.firstOrNull { it.id == c.listId }?.books?.toSet() }
        return books.filter { b ->
            when (s) {
                Shelf.All -> true
                Shelf.Downloaded -> isOffline(b)
                is Shelf.Status -> statuses[b.id] == s.status
                is Shelf.Custom -> listBooks?.contains(b.id) == true
            } &&
                (cat == null || b.category == cat) &&
                (q.isEmpty() || titleOf(b).contains(q, ignoreCase = true) ||
                    (authorOf(b)?.contains(q, ignoreCase = true) ?: false))
        }.let { sorted(it) }
    }

    private fun sorted(list: List<Book>): List<Book> = when (sortMode) {
        SortMode.TITLE -> list.sortedWith(compareBy<Book, String>(NaturalOrder) { titleOf(it) })
        SortMode.AUTHOR -> list.sortedWith(
            compareBy<Book, String>(NaturalOrder) { authorOf(it) ?: "\uFFFF" }.thenBy(NaturalOrder) { titleOf(it) },
        )
        SortMode.RECENT -> {
            val lastPlayed = HashMap<Int, Long>()
            for (p in positions) bookByFile[p.fileIndex]?.let { b -> lastPlayed.merge(b.id, p.time) { a, c -> maxOf(a, c) } }
            list.sortedWith(compareByDescending<Book> { lastPlayed[it.id] ?: 0L }.thenBy(NaturalOrder) { titleOf(it) })
        }
        // Duration once known (read from the file), otherwise size as a stand-in.
        SortMode.LENGTH -> list.sortedByDescending { meta[it.id]?.durationMs?.takeIf { d -> d > 0 } ?: (it.size / 16) }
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
        positions.mapNotNull { bookByFile[it.fileIndex] }.distinctBy { it.id }
            .filter { statuses[it.id] != BookStatus.FINISHED && it.id !in hiddenFromContinue }.take(12)

    /** Takes a book off "Continue listening" until it is played again. */
    fun hideFromContinue(book: Book) {
        val h = hash ?: return
        hiddenFromContinue = hiddenFromContinue + (book.id to System.currentTimeMillis())
        Prefs.saveHiddenFromContinue(ctx, h, hiddenFromContinue)
    }

    fun unhideFromContinue(book: Book) {
        val h = hash ?: return
        if (book.id !in hiddenFromContinue) return
        hiddenFromContinue = hiddenFromContinue - book.id
        Prefs.saveHiddenFromContinue(ctx, h, hiddenFromContinue)
    }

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
            LibraryStore.meta = HashMap(meta)
            withContext(Dispatchers.IO) {
                if (book.cover == null) info.cover?.let { Covers.store(ctx, h, book.id, it) }
                Library.saveMeta(ctx, h, HashMap(meta))
            }
        }
    }

    // ------------------------------------------------------------------ status + lists

    fun statusOf(book: Book): BookStatus? = statuses[book.id]

    fun setStatus(book: Book, status: BookStatus?) {
        val h = hash ?: return
        Prefs.setStatus(ctx, h, book.id, status)
        statuses = Prefs.statuses(ctx, h)
    }

    fun countIn(s: Shelf): Int = when (s) {
        Shelf.All -> books.size
        Shelf.Downloaded -> books.count { isOffline(it) }
        is Shelf.Status -> statuses.count { it.value == s.status }
        is Shelf.Custom -> lists.firstOrNull { it.id == s.listId }?.books?.size ?: 0
    }

    private fun saveLists(new: List<BookList>) {
        val h = hash ?: return
        lists = new
        Prefs.saveLists(ctx, h, new)
    }

    fun createList(name: String, withBook: Book? = null): BookList? {
        val clean = name.trim()
        if (clean.isEmpty()) return null
        lists.firstOrNull { it.name.equals(clean, ignoreCase = true) }?.let { existing ->
            if (withBook != null && withBook.id !in existing.books) toggleInList(existing.id, withBook)
            return existing
        }
        val list = BookList(java.util.UUID.randomUUID().toString(), clean, listOfNotNull(withBook?.id))
        saveLists(lists + list)
        return list
    }

    fun renameList(id: String, name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        saveLists(lists.map { if (it.id == id) it.copy(name = clean) else it })
    }

    fun deleteList(id: String) {
        if ((shelf as? Shelf.Custom)?.listId == id) shelf = Shelf.All
        saveLists(lists.filter { it.id != id })
    }

    fun toggleInList(id: String, book: Book) {
        saveLists(lists.map { l ->
            when {
                l.id != id -> l
                book.id in l.books -> l.copy(books = l.books - book.id)
                else -> l.copy(books = l.books + book.id)
            }
        })
    }

    fun listsWith(book: Book): List<BookList> = lists.filter { book.id in it.books }

    // ------------------------------------------------------------------ playback

    /** Starts a book; by default where it was left off. */
    fun play(player: Player?, book: Book, fileIndex: Int? = null, positionMs: Long? = null) {
        val h = hash ?: return
        if (player == null) {
            message = "Player is starting, try again in a second"
            return
        }
        // Playing a book puts it on the Listening shelf (unless it is finished and only resumed).
        if (statuses[book.id] != BookStatus.LISTENING &&
            (statuses[book.id] != BookStatus.FINISHED || positionMs == null)
        ) setStatus(book, BookStatus.LISTENING)
        unhideFromContinue(book)
        LibraryStore.meta = HashMap(meta)
        val (startIndex, startPos) = Playlists.start(ctx, h, book, fileIndex, positionMs)
        player.setMediaItems(Playlists.items(ctx, h, book), startIndex, startPos)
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
