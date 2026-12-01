package com.magnetstreamer

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLDecoder

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx: Application get() = getApplication()

    var recents by mutableStateOf(Prefs.recents(app))
        private set
    var currentHash by mutableStateOf<String?>(null)
        private set
    var torrentName by mutableStateOf("")
        private set
    var snapshot by mutableStateOf<Snapshot?>(null)
        private set
    var files by mutableStateOf<List<TorrentFile>>(emptyList())
        private set
    var resume by mutableStateOf<ResumePoint?>(null)
        private set
    var storageUsed by mutableStateOf(0L)
        private set
    var message by mutableStateOf<String?>(null)

    /** Chapters embedded in the file that is playing (M4B/M4A/MP4), keyed by media id. */
    var chapters by mutableStateOf<List<Chapter>>(emptyList())
        private set
    var chaptersFor by mutableStateOf<String?>(null)
        private set
    private val chapterCache = HashMap<String, List<Chapter>>()
    private var chapterJob: Job? = null

    private var pollJob: Job? = null

    init {
        refreshStorage()
    }

    fun open(input: String) {
        val magnet = normalizeMagnet(input)
        if (magnet == null) {
            message = "That doesn't look like a magnet link"
            return
        }
        viewModelScope.launch {
            val hash = try {
                withContext(Dispatchers.IO) { TorrentEngine.add(magnet) }
            } catch (e: Exception) {
                message = "Invalid magnet link: ${e.message}"
                return@launch
            }
            if (hash != currentHash) {
                files = emptyList()
                snapshot = null
            }
            currentHash = hash
            torrentName = displayName(magnet)
                ?: recents.firstOrNull { it.hash == hash }?.name?.takeIf { it.isNotBlank() }
                ?: hash
            Prefs.addRecent(ctx, hash, magnet, torrentName)
            recents = Prefs.recents(ctx)
            resume = Prefs.position(ctx, hash)
            poll(hash)
        }
    }

    private fun poll(hash: String) {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (isActive) {
                val needFiles = files.isEmpty()
                val snap = withContext(Dispatchers.IO) {
                    runCatching { TorrentEngine.snapshot(hash, needFiles) }.getOrNull()
                }
                if (snap != null && hash == currentHash) {
                    snapshot = snap
                    val list = snap.files
                    if (files.isEmpty() && list != null) {
                        files = list.sortedWith(compareBy<TorrentFile, String>(NaturalOrder) { it.path })
                        torrentName = snap.name
                        Prefs.renameRecent(ctx, hash, snap.name)
                        recents = Prefs.recents(ctx)
                    }
                }
                delay(1000)
            }
        }
    }

    /** Parses the embedded chapter list of the playing file in the background. */
    fun loadChapters(mediaId: String?) {
        if (mediaId == chaptersFor) return
        chapterJob?.cancel()
        chaptersFor = mediaId
        chapters = emptyList()
        val (hash, index) = PlaybackService.parseMediaId(mediaId) ?: return
        chapterCache[mediaId!!]?.let { chapters = it; return }

        chapterJob = viewModelScope.launch {
            val job = coroutineContext[Job]
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val h = TorrentEngine.find(hash) ?: return@runCatching emptyList()
                    val ti = h.torrentFile() ?: return@runCatching emptyList()
                    val fs = ti.files()
                    if (Media.ext(fs.fileName(index)) !in Media.mp4Family) return@runCatching emptyList()
                    val source = ByteSource { pos, len ->
                        TorrentEngine.readBytes(hash, index, pos, len) { job?.isActive != true }
                    }
                    Mp4Chapters.read(source, fs.fileSize(index))
                }.getOrDefault(emptyList())
            }
            chapterCache[mediaId] = result
            if (chaptersFor == mediaId) chapters = result
        }
    }

    fun refreshResume() {
        currentHash?.let { resume = Prefs.position(ctx, it) }
    }

    fun closeTorrent() {
        pollJob?.cancel()
        currentHash = null
        snapshot = null
        files = emptyList()
        resume = null
        recents = Prefs.recents(ctx)
        refreshStorage()
    }

    fun removeRecent(r: RecentTorrent) {
        Prefs.removeRecent(ctx, r.hash)
        recents = Prefs.recents(ctx)
        viewModelScope.launch {
            withContext(Dispatchers.IO) { TorrentEngine.remove(r.hash, r.name) }
            refreshStorage()
        }
    }

    fun clearAll() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { TorrentEngine.clearAll() }
            Prefs.clearRecents(ctx)
            recents = emptyList()
            refreshStorage()
            message = "All downloaded data deleted"
        }
    }

    fun refreshStorage() {
        viewModelScope.launch {
            storageUsed = withContext(Dispatchers.IO) { runCatching { TorrentEngine.downloadedBytes() }.getOrDefault(0L) }
        }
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
