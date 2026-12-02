package com.magnetstreamer

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.system.Os
import android.util.Log
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AlertListener
import org.libtorrent4j.FileStorage
import org.libtorrent4j.InfoHash
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TcpEndpoint
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.Vectors
import org.libtorrent4j.alerts.AddTorrentAlert
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.MetadataReceivedAlert
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.swig.byte_vector
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.int_bitfield_map
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.settings_pack
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

data class TorrentFile(
    val index: Int,
    val path: String,
    val name: String,
    val size: Long,
)

data class Snapshot(
    val hasMetadata: Boolean,
    val name: String,
    val peers: Int,
    val seeds: Int,
    val downloadRate: Int,
    val uploadRate: Int,
    val dhtNodes: Long,
)

/**
 * One libtorrent session for all libraries.
 *
 * Streaming model: every file starts as "don't download". Reads (the player, cover and tag
 * lookups) open a *window* of pieces just ahead of the read position; only those pieces are
 * fetched. Files marked offline are downloaded completely. Everything else that was fetched
 * is cache, cleaned up on start when it grows too large.
 *
 * State (which pieces we have, the file list) is saved as resume data, so a library opens
 * instantly on the next start, even offline, without re-checking the files.
 */
object TorrentEngine {

    private val publicTrackers = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.demonii.com:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://exodus.desync.com:6969/announce",
        "udp://explodie.org:6969/announce",
        "udp://tracker.dler.org:6969/announce",
        "udp://tracker.openbittorrent.com:6969/announce",
        "udp://opentracker.io:6969/announce",
        "https://tracker.tamersunion.org:443/announce",
    )

    private const val TAG = "MagnetStreamer"
    private const val READ_AHEAD_BYTES = 24L * 1024 * 1024

    private val session = SessionManager(false)
    private val pieceSignal = Object()
    private val ready = CountDownLatch(1)
    private val lock = Any()
    private val windowIds = AtomicLong()

    private lateinit var app: Context
    lateinit var downloadDir: File
        private set
    private lateinit var resumeDir: File

    private class Window(val fileIndex: Int, val pieces: IntRange)

    private class TState(val hash: String) {
        var magnet: String? = null
        val offline = LinkedHashSet<Int>() // the download queue, in the order books were added
        val paused = HashSet<Int>() // queued downloads the user paused
        val wantedFiles = HashSet<Int>() // file priority > 0 in the current session
        val windows = HashMap<Long, Window>()
        var forceClean = false
    }

    private val states = ConcurrentHashMap<String, TState>()
    private val resumeLatches = ConcurrentHashMap<String, CountDownLatch>()

    // ------------------------------------------------------------------ lifecycle

    fun start(context: Context) {
        synchronized(this) {
            if (ready.count == 0L) return
            app = context.applicationContext
            downloadDir = File(app.filesDir, "torrents").apply { mkdirs() }
            resumeDir = File(app.filesDir, "resume").apply { mkdirs() }

            session.addListener(object : AlertListener {
                override fun types(): IntArray = intArrayOf(
                    AlertType.PIECE_FINISHED.swig(),
                    AlertType.METADATA_RECEIVED.swig(),
                    AlertType.ADD_TORRENT.swig(),
                    AlertType.TORRENT_ERROR.swig(),
                    AlertType.SAVE_RESUME_DATA.swig(),
                    AlertType.SAVE_RESUME_DATA_FAILED.swig(),
                )

                override fun alert(alert: Alert<*>) {
                    try {
                        when (alert) {
                            is MetadataReceivedAlert -> {
                                onTorrentReady(alert.handle())
                                alert.handle().saveResumeData(TorrentHandle.SAVE_INFO_DICT)
                            }
                            is AddTorrentAlert -> {
                                val h = alert.handle()
                                if (h.isValid && h.torrentFile() != null) onTorrentReady(h)
                            }
                            is SaveResumeDataAlert -> writeResume(alert)
                            else -> {}
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "alert handling failed: ${alert.type()}", t)
                    }
                    synchronized(pieceSignal) { pieceSignal.notifyAll() }
                }
            })

            val settings = SettingsPack()
                .connectionsLimit(200)
                .activeDownloads(8)
                .activeLimit(16)
            // Big libraries have big metadata (thousands of files); libtorrent4j's default is 2 MB.
            settings.setMaxMetadataSize(64 * 1024 * 1024)
            // Between reads nothing is wanted, so libtorrent sees the torrent as "finished" and
            // seeds drop us as redundant. Keep connections from our side, and reconnect within a
            // second (default: 60 s) as soon as a read wants pieces again.
            settings.setBoolean(settings_pack.bool_types.close_redundant_connections.swigValue(), false)
            settings.setInteger(settings_pack.int_types.min_reconnect_time.swigValue(), 1)
            // Dial out over TCP only. uTP connections kept timing out mid-transfer behind NAT (the
            // emulator's, and mobile carriers' are similar), stalling playback; TCP stayed up.
            // Peers can still reach us over uTP.
            settings.setBoolean(settings_pack.bool_types.enable_outgoing_utp.swigValue(), false)
            val params = SessionParams(settings)
            // The default (mmap) backend can report a piece as "have" while its blocks are still
            // being written. The posix backend writes synchronously, so a verified piece is on disk.
            params.setPosixDiskIO()
            session.start(params)
            ready.countDown()
            watchNetwork()

            thread(isDaemon = true, name = "engine-tick") {
                var n = 0
                while (true) {
                    Thread.sleep(20_000)
                    runCatching { rememberConnectedPeers() }
                    runCatching { kickStalledDownloads() }
                    if (++n % 6 == 0) runCatching { saveAll(onlyIfNeeded = true) }
                }
            }
        }
    }

    private fun awaitReady() = ready.await()

    /**
     * The id we use for a torrent: its v1 info-hash (what magnet links carry). For hybrid v1+v2
     * torrents libtorrent's "best" hash is the truncated v2 hash, which would not match.
     */
    private fun hexOf(ih: InfoHash): String = if (ih.hasV1()) ih.v1.toHex() else ih.best.toHex()

    /** libtorrent names the part file after the v1 or the (truncated) v2 hash; cover both. */
    private fun partFiles(hash: String, ti: TorrentInfo?): List<File> =
        listOfNotNull(hash, ti?.infoHashes()?.best?.toHex()).distinct().map { File(downloadDir, ".$it.parts") }

    private fun state(hash: String): TState = states.getOrPut(hash) {
        TState(hash).also {
            it.offline.addAll(Prefs.offlineFiles(app, hash))
            it.paused.addAll(Prefs.pausedDownloads(app, hash))
        }
    }

    // ------------------------------------------------------------------ adding torrents

    fun infoHash(magnet: String): String =
        hexOf(AddTorrentParams.parseMagnetUri(magnet).infoHashes)

    /** Adds the magnet (if not already added) and returns its info-hash as hex. */
    fun add(magnet: String): String {
        awaitReady()
        val withTrackers = magnet + publicTrackers.joinToString("") {
            "&tr=" + URLEncoder.encode(it, "UTF-8")
        }
        val parsed = AddTorrentParams.parseMagnetUri(withTrackers)
        val hash = hexOf(parsed.infoHashes)
        rememberPeers(hash, parsed.peers().map { it.address().toString() to it.port() })
        val st = state(hash)
        st.magnet = magnet
        if (find(hash) != null) return hash

        val params = loadResume(hash)?.also { prepareResume(it, st) } ?: parsed
        params.savePath = downloadDir.absolutePath
        params.flags = params.flags
            .or_(TorrentFlags.DEFAULT_DONT_DOWNLOAD)
            .and_(TorrentFlags.AUTO_MANAGED.inv())
            .and_(TorrentFlags.PAUSED.inv())
            .and_(TorrentFlags.SEQUENTIAL_DOWNLOAD.inv())
        synchronized(lock) {
            st.wantedFiles.clear()
            st.windows.clear()
        }
        session.swig().async_add_torrent(params.swig())
        return hash
    }

    fun find(hash: String): TorrentHandle? {
        awaitReady()
        return session.find(Sha1Hash.parseHex(hash))?.takeIf { it.isValid }
    }

    /** Files become wanted per session; offline files are re-applied whenever a torrent loads. */
    private fun onTorrentReady(h: TorrentHandle) {
        val ti = h.torrentFile() ?: return
        val st = state(hexOf(ti.infoHashes()))
        synchronized(lock) {
            val fs = ti.files()
            for (f in st.offline) ensureWanted(h, st, fs, f)
        }
    }

    fun files(ti: TorrentInfo): List<TorrentFile> {
        val fs = ti.files()
        return (0 until fs.numFiles())
            .filter { !fs.padFileAt(it) }
            .map { i -> TorrentFile(i, fs.filePath(i), fs.fileName(i), fs.fileSize(i)) }
    }

    fun snapshot(hash: String): Snapshot? {
        val h = find(hash) ?: return null
        val st = h.status()
        val ti = if (st.hasMetadata()) h.torrentFile() else null
        return Snapshot(
            hasMetadata = ti != null,
            name = ti?.name() ?: st.name(),
            peers = st.numPeers(),
            seeds = st.numSeeds(),
            downloadRate = st.downloadPayloadRate(),
            uploadRate = st.uploadPayloadRate(),
            dhtNodes = session.dhtNodes(),
        )
    }

    /** Bytes downloaded per file (piece granularity: cheap even for thousands of files). */
    fun fileProgress(hash: String): LongArray {
        val h = find(hash) ?: return LongArray(0)
        return h.fileProgress(TorrentHandle.PIECE_GRANULARITY)
    }

    // ------------------------------------------------------------------ priorities

    fun newWindowId(): Long = windowIds.incrementAndGet()

    /**
     * Declares which pieces a reader needs right now ([pieces] = null when it is done).
     * Only window pieces and offline files are downloaded.
     */
    fun setWindow(id: Long, hash: String, h: TorrentHandle, ti: TorrentInfo, fileIndex: Int, pieces: IntRange?) {
        synchronized(lock) {
            val st = state(hash)
            val fs = ti.files()
            val old = st.windows[id]
            if (pieces == null) st.windows.remove(id) else st.windows[id] = Window(fileIndex, pieces)
            ensureWanted(h, st, fs, fileIndex)
            old?.pieces?.forEach { p ->
                if (pieces == null || p !in pieces) {
                    h.resetPieceDeadline(p)
                    h.piecePriority(p, priorityFor(st, fs, p))
                }
            }
            pieces?.forEachIndexed { k, p ->
                h.piecePriority(p, priorityFor(st, fs, p))
                if (k < 4 && !h.havePiece(p)) h.setPieceDeadline(p, k * 300)
            }
        }
        if (pieces != null && pieces.any { !h.havePiece(it) }) findPeersIfNone(hash, h)
    }

    private val lastPeerKick = ConcurrentHashMap<String, Long>()

    /** Peers we have been connected to, per torrent ("host|port", most recent last). */
    private val knownPeers = ConcurrentHashMap<String, LinkedHashSet<String>>()

    private fun rememberPeers(hash: String, peers: List<Pair<String, Int>>) {
        if (peers.isEmpty()) return
        val set = knownPeers.getOrPut(hash) { LinkedHashSet() }
        synchronized(set) {
            for ((host, port) in peers) {
                val key = "$host|$port"
                set.remove(key)
                set.add(key)
            }
            while (set.size > 200) set.remove(set.first())
        }
    }

    private fun rememberConnectedPeers() {
        for (th in session.swig().get_torrents()) {
            if (!th.is_valid()) continue
            val h = TorrentHandle(th)
            val ti = h.torrentFile() ?: continue
            val peers = h.peerInfo().mapNotNull { parseEndpoint(it.ip()) }
            rememberPeers(hexOf(ti.infoHashes()), peers)
        }
    }

    /** "tcp://1.2.3.4:6881" or "tcp://[::1]:6881" -> (host, port) */
    private fun parseEndpoint(s: String): Pair<String, Int>? {
        val rest = s.removePrefix("tcp://").removePrefix("utp://")
        val port = rest.substringAfterLast(':').toIntOrNull() ?: return null
        val host = rest.substringBeforeLast(':').removePrefix("[").removeSuffix("]")
        return if (host.isEmpty()) null else host to port
    }

    /**
     * Pieces are wanted but (almost) nobody is connected. Seeds drop us while nothing is wanted,
     * and libtorrent then doesn't redial peers it already knows (its candidate count is stale
     * until a new peer is added). So reconnect to known peers directly, and ask trackers and
     * the DHT for fresh ones.
     */
    private fun findPeersIfNone(hash: String, h: TorrentHandle) {
        val now = System.currentTimeMillis()
        if (now - (lastPeerKick[hash] ?: 0L) < 10_000) return
        lastPeerKick[hash] = now
        thread(isDaemon = true, name = "peer-kick") {
            runCatching {
                if (!h.isValid) return@runCatching
                val st = h.status()
                // Several peers and data flowing: fine. The peer count alone isn't enough, since
                // half-open connections and peers without the wanted pieces count too.
                if (st.numPeers() >= 3 && st.downloadPayloadRate() > 0) return@runCatching
                val connected = h.peerInfo().mapNotNull { parseEndpoint(it.ip()) }
                    .map { "${it.first}|${it.second}" }.toSet()
                val peers = knownPeers[hash]?.let { synchronized(it) { it.toList() } }.orEmpty()
                    .filter { it !in connected }
                for (key in peers.takeLast(50)) {
                    val host = key.substringBefore('|')
                    val port = key.substringAfter('|').toIntOrNull() ?: continue
                    runCatching { h.swig().connect_peer(TcpEndpoint(host, port).swig()) }
                }
                Log.i(TAG, "stalled with ${st.numPeers()} peers ${connected.take(5)}: redialing ${minOf(peers.size, 50)} known peers")
                // Trackers dislike frequent announces; once a minute is plenty.
                if (now - (lastReannounce[hash] ?: 0L) >= 60_000) {
                    lastReannounce[hash] = now
                    h.forceReannounce()
                    h.forceDHTAnnounce()
                }
            }
        }
    }

    private val lastReannounce = ConcurrentHashMap<String, Long>()

    /** Offline downloads that are queued but not finished also need peers back after a drop. */
    private fun kickStalledDownloads() {
        if (!downloadsAllowed) return
        for ((hash, st) in states) {
            val queued = synchronized(st) { st.offline.any { it !in st.paused } }
            if (!queued) continue
            val h = find(hash) ?: continue
            if (!h.status().isFinished) findPeersIfNone(hash, h)
        }
    }

    /** Gives [fileIndex] a non-zero file priority so its data is written to the real file. */
    private fun ensureWanted(h: TorrentHandle, st: TState, fs: FileStorage, fileIndex: Int) {
        if (!st.wantedFiles.add(fileIndex)) return
        h.filePriority(fileIndex, Priority.DEFAULT)
        if (fs.fileSize(fileIndex) == 0L) return
        // A file priority sets all its pieces; keep only what is actually needed.
        for (p in fs.pieceIndexAtFile(fileIndex)..fs.lastPieceIndexAtFile(fileIndex)) {
            h.piecePriority(p, priorityFor(st, fs, p))
        }
    }

    private fun priorityFor(st: TState, fs: FileStorage, piece: Int): Priority {
        // What the listener needs right now always comes first.
        if (st.windows.values.any { piece in it.pieces }) return Priority.TOP_PRIORITY
        if (!downloadsAllowed) return Priority.IGNORE
        var best = Priority.IGNORE
        for (f in fs.fileIndexAtPiece(piece)..fs.lastFileIndexAtPiece(piece)) {
            if (f !in st.offline || f in st.paused) continue
            val p = queuePriority(st, f)
            if (p.swig() > best.swig()) best = p
        }
        return best
    }

    /** Earlier in the download queue = higher priority, so books finish one after another. */
    private fun queuePriority(st: TState, fileIndex: Int): Priority =
        when (st.offline.asSequence().filter { it !in st.paused }.indexOf(fileIndex)) {
            0 -> Priority.SIX
            1 -> Priority.FIVE
            2 -> Priority.DEFAULT
            3 -> Priority.THREE
            4 -> Priority.TWO
            else -> Priority.LOW
        }

    /** Recomputes piece priorities of the queued files (and [extra] files). */
    private fun reapply(hash: String, extra: Collection<Int>) {
        val h = find(hash) ?: return
        val ti = h.torrentFile() ?: return
        val st = state(hash)
        synchronized(lock) {
            val fs = ti.files()
            for (f in (st.offline + extra).toSet()) {
                if (f in st.offline) ensureWanted(h, st, fs, f)
                if (fs.fileSize(f) == 0L) continue
                for (p in fs.pieceIndexAtFile(f)..fs.lastPieceIndexAtFile(f)) {
                    h.piecePriority(p, priorityFor(st, fs, p))
                }
            }
        }
    }

    // ------------------------------------------------------------------ download policy

    /** False while "Wi-Fi only downloads" is on and the phone is on a metered network. */
    @Volatile
    var downloadsAllowed = true
        private set

    @Volatile
    private var onMeteredNetwork = false

    private fun watchNetwork() {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        onMeteredNetwork = cm.isActiveNetworkMetered
        downloadsAllowed = !(Prefs.wifiOnlyDownloads(app) && onMeteredNetwork)
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    if (metered != onMeteredNetwork) {
                        onMeteredNetwork = metered
                        updateDownloadPolicy()
                    }
                }
            })
        }
    }

    /** Re-evaluates whether queued downloads may run (network or setting changed). */
    fun updateDownloadPolicy() {
        val allowed = !(Prefs.wifiOnlyDownloads(app) && onMeteredNetwork)
        if (allowed == downloadsAllowed) return
        downloadsAllowed = allowed
        thread(isDaemon = true, name = "download-policy") {
            for (hash in states.keys) {
                runCatching {
                    reapply(hash, emptyList())
                    if (allowed) find(hash)?.let { findPeersIfNone(hash, it) }
                }
            }
        }
    }

    fun isDownloadPaused(hash: String, fileIndex: Int) = fileIndex in state(hash).paused

    /** Pauses or resumes queued downloads. */
    fun setDownloadPaused(hash: String, files: List<Int>, paused: Boolean) {
        val st = state(hash)
        synchronized(lock) {
            if (paused) st.paused.addAll(files) else st.paused.removeAll(files.toSet())
            Prefs.savePausedDownloads(app, hash, st.paused)
        }
        reapply(hash, files)
        if (!paused) find(hash)?.let { findPeersIfNone(hash, it) }
    }


    fun isOffline(hash: String, fileIndex: Int) = state(hash).offline.contains(fileIndex)

    /** Marks files for offline listening (download completely) or back to stream-only. */
    fun setOffline(hash: String, files: List<Int>, on: Boolean) {
        val st = state(hash)
        synchronized(lock) {
            if (on) {
                st.offline.addAll(files)
            } else {
                st.offline.removeAll(files.toSet())
                st.paused.removeAll(files.toSet())
                Prefs.savePausedDownloads(app, hash, st.paused)
            }
            Prefs.saveOfflineFiles(app, hash, st.offline)
        }
        val h = find(hash) ?: return
        h.torrentFile() ?: return
        files.forEach { f -> synchronized(lock) { h.torrentFile()?.files()?.let { ensureWanted(h, st, it, f) } } }
        reapply(hash, files) // queue positions shift for every queued book
        if (on) findPeersIfNone(hash, h)
        h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
    }

    // ------------------------------------------------------------------ reading

    private val sliceCache = object : LinkedHashMap<String, ByteArray>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > 3
    }

    /** Blocks until [piece] is downloaded and verified. Returns false if cancelled. */
    private fun waitForPiece(hash: String, h: TorrentHandle, piece: Int, cancelled: () -> Boolean): Boolean {
        var waits = 0
        while (!h.havePiece(piece)) {
            if (cancelled() || !h.isValid) return false
            synchronized(pieceSignal) { pieceSignal.wait(500) }
            // Still waiting after a while: peers may have dropped us, so look for them again.
            if (++waits % 20 == 0) findPeersIfNone(hash, h)
        }
        return true
    }

    /**
     * Returns the bytes of [piece] that belong to file [fileIndex], read from disk.
     * When the piece lies entirely inside the file its SHA-1 is checked against the torrent,
     * so the player never gets half-written data. Returns null if cancelled.
     */
    fun loadPieceSlice(
        hash: String,
        h: TorrentHandle,
        ti: TorrentInfo,
        fileIndex: Int,
        piece: Int,
        cancelled: () -> Boolean,
    ): ByteArray? {
        val key = "$hash:$fileIndex:$piece"
        synchronized(sliceCache) { sliceCache[key] }?.let { return it }
        if (!waitForPiece(hash, h, piece, cancelled)) return null
        val fs = ti.files()
        val pieceStart = piece.toLong() * ti.pieceLength()
        val pieceEnd = pieceStart + ti.pieceSize(piece)
        val fileStart = fs.fileOffset(fileIndex)
        val fileEnd = fileStart + fs.fileSize(fileIndex)
        val sliceStart = maxOf(pieceStart, fileStart)
        val sliceEnd = minOf(pieceEnd, fileEnd)
        val wholePiece = sliceStart == pieceStart && sliceEnd == pieceEnd
        val expected = if (wholePiece && ti.hasV1()) ti.hashForPiece(piece).toHex() else null
        val file = File(fs.filePath(fileIndex, h.savePath()))

        var attempts = 0
        while (true) {
            val data = ByteArray((sliceEnd - sliceStart).toInt())
            val ok = try {
                RandomAccessFile(file, "r").use {
                    it.seek(sliceStart - fileStart)
                    it.readFully(data)
                }
                expected == null || sha1Hex(data) == expected
            } catch (_: IOException) {
                false
            }
            if (ok) {
                synchronized(sliceCache) { sliceCache[key] = data }
                return data
            }
            if (cancelled() || !h.isValid) return null
            attempts++
            if (attempts == 10) h.flushCache()
            if (attempts > 150) return data // ~30 s: stop waiting, serve what is on disk
            Thread.sleep(200)
        }
    }

    private fun sha1Hex(data: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(data).joinToString("") { "%02x".format(it) }

    /** Window size in pieces for streaming reads. */
    fun readAheadPieces(ti: TorrentInfo): Int = (READ_AHEAD_BYTES / ti.pieceLength()).toInt().coerceIn(2, 40)

    /** Reads [length] bytes of a file at [position], downloading just the pieces needed. */
    fun readBytes(hash: String, fileIndex: Int, position: Long, length: Int, cancelled: () -> Boolean): ByteArray {
        val h = find(hash) ?: throw IOException("torrent not loaded")
        val ti = h.torrentFile() ?: throw IOException("metadata not ready")
        TorrentInputStream(hash, h, ti, fileIndex, position, length.toLong(), cancelled).use { input ->
            val out = ByteArray(length)
            var off = 0
            while (off < length) {
                val n = input.read(out, off, length - off)
                if (n <= 0) break
                off += n
            }
            if (off < length && cancelled()) throw IOException("cancelled")
            return if (off == length) out else out.copyOf(off)
        }
    }

    /**
     * Reads a small file (a cover image) as soon as all of its bytes are on disk, without
     * waiting for the whole surrounding piece (8 MB in big libraries) to finish and be verified.
     * Unarrived 16 KiB blocks are still zeros on disk, which never happens inside a real image.
     * Returns null if cancelled; callers fall back to [readBytes] if the image doesn't decode.
     */
    fun readSmallFileEarly(hash: String, fileIndex: Int, cancelled: () -> Boolean): ByteArray? {
        val h = find(hash) ?: return null
        val ti = h.torrentFile() ?: return null
        val fs = ti.files()
        val size = fs.fileSize(fileIndex)
        if (size <= 0 || size > 8L * 1024 * 1024) return null
        val fileStart = fs.fileOffset(fileIndex)
        val pieceLen = ti.pieceLength().toLong()
        val pieces = (fileStart / pieceLen).toInt()..((fileStart + size - 1) / pieceLen).toInt()
        val path = File(fs.filePath(fileIndex, h.savePath()))
        val id = newWindowId()
        setWindow(id, hash, h, ti, fileIndex, pieces)
        try {
            while (!cancelled() && h.isValid) {
                readIfAllBlocksArrived(path, size, fileStart)?.let { return it }
                synchronized(pieceSignal) { pieceSignal.wait(400) }
            }
            return null
        } finally {
            runCatching { setWindow(id, hash, h, ti, fileIndex, null) }
        }
    }

    private const val BLOCK = 16 * 1024L

    private fun readIfAllBlocksArrived(path: File, size: Long, fileStart: Long): ByteArray? {
        if (!path.exists() || path.length() < size) return null
        val data = try {
            RandomAccessFile(path, "r").use { r -> ByteArray(size.toInt()).also { r.readFully(it) } }
        } catch (_: IOException) {
            return null
        }
        // Blocks are aligned to 16 KiB in torrent offsets (piece sizes are multiples of 16 KiB).
        var blockStart = fileStart - fileStart % BLOCK
        while (blockStart < fileStart + size) {
            val from = (maxOf(blockStart, fileStart) - fileStart).toInt()
            val to = (minOf(blockStart + BLOCK, fileStart + size) - fileStart).toInt()
            var hasData = false
            for (i in from until to) if (data[i] != 0.toByte()) { hasData = true; break }
            if (!hasData) return null
            blockStart += BLOCK
        }
        return data
    }

    // ------------------------------------------------------------------ resume data + cache

    private fun resumeFile(hash: String) = File(resumeDir, "$hash.resume")

    private fun writeResume(alert: SaveResumeDataAlert) {
        val params = alert.params()
        if (params.torrentInfo == null) {
            Log.w(TAG, "resume data without metadata, not saved")
            return
        }
        val hash = hexOf(params.infoHashes)
        val bytes = AddTorrentParams.writeResumeDataBuf(params)
        val tmp = File(resumeDir, "$hash.tmp")
        tmp.writeBytes(bytes)
        tmp.renameTo(resumeFile(hash))
        Log.i(TAG, "saved state of $hash (${bytes.size} bytes)")
        resumeLatches.remove(hash)?.countDown()
    }

    private fun loadResume(hash: String): AddTorrentParams? {
        val f = resumeFile(hash)
        if (!f.exists()) {
            Log.i(TAG, "no saved state for $hash")
            return null
        }
        return try {
            val ec = error_code()
            val p = libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(f.readBytes()), ec)
            if (ec.value() != 0) {
                Log.w(TAG, "saved state of $hash unreadable: ${ec.message()}")
                null
            } else {
                Log.i(TAG, "loaded saved state of $hash")
                AddTorrentParams(p)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "saved state of $hash unreadable", t)
            null
        }
    }

    /** Saves resume data for every torrent (called periodically and when the app goes to background). */
    fun saveAll(onlyIfNeeded: Boolean = false) {
        if (ready.count != 0L) return
        for (th in session.swig().get_torrents()) {
            if (!th.is_valid()) continue
            val h = TorrentHandle(th)
            if (h.torrentFile() == null) continue
            if (onlyIfNeeded && !h.needSaveResumeData()) continue
            h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
        }
    }

    /** Resets saved priorities and, if the cache is too big (or forced), deletes streamed data. */
    private fun prepareResume(params: AddTorrentParams, st: TState) {
        val p = params.swig()
        p.set_file_priorities(byte_vector())
        p.set_piece_priorities(byte_vector())
        val ti = params.torrentInfo ?: return
        val keep = st.offline + Prefs.recentFiles(app, st.hash, 1)
        val limit = Prefs.cacheLimitMb(app) * 1024L * 1024
        if (!st.forceClean && cacheBytes(st.hash, ti, keep) < limit) return
        st.forceClean = false

        val fs = ti.files()
        val have = p.get_have_pieces()
        val bits = have.size()
        for (f in 0 until fs.numFiles()) {
            if (f in keep || fs.fileSize(f) == 0L || fs.padFileAt(f)) continue
            for (piece in fs.pieceIndexAtFile(f)..fs.lastPieceIndexAtFile(f)) {
                if (piece < bits) have.clear_bit(piece)
            }
            File(fs.filePath(f, downloadDir.absolutePath)).delete()
        }
        p.set_have_pieces(have)
        p.set_unfinished_pieces(int_bitfield_map())
        partFiles(st.hash, ti).forEach { it.delete() }
    }

    private fun allocated(f: File): Long =
        try { Os.stat(f.absolutePath).st_blocks * 512 } catch (_: Exception) { 0L }

    private fun cacheBytes(hash: String, ti: TorrentInfo, keep: Set<Int>): Long {
        val fs = ti.files()
        var total = partFiles(hash, ti).sumOf { allocated(it) }
        for (f in 0 until fs.numFiles()) {
            if (f in keep) continue
            val file = File(fs.filePath(f, downloadDir.absolutePath))
            if (file.exists()) total += allocated(file)
        }
        return total
    }

    /** Storage used by a library: (offline bytes, cache bytes). */
    fun storage(hash: String): Pair<Long, Long> {
        val h = find(hash) ?: return 0L to 0L
        val ti = h.torrentFile() ?: return 0L to 0L
        val st = state(hash)
        val fs = ti.files()
        var offline = 0L
        for (f in st.offline) {
            val file = File(fs.filePath(f, downloadDir.absolutePath))
            if (file.exists()) offline += allocated(file)
        }
        return offline to cacheBytes(hash, ti, st.offline)
    }

    /** Deletes streamed (non-offline) data now: save state, unload, clean, reload. */
    fun clearCache(hash: String) {
        val h = find(hash) ?: return
        val st = state(hash)
        val magnet = st.magnet ?: return
        val latch = CountDownLatch(1)
        resumeLatches[hash] = latch
        h.saveResumeData(TorrentHandle.SAVE_INFO_DICT)
        latch.await(10, TimeUnit.SECONDS)
        session.remove(h)
        for (i in 0 until 50) {
            if (find(hash) == null) break
            Thread.sleep(100)
        }
        Thread.sleep(300)
        st.forceClean = true
        add(magnet)
    }

    /** Removes a library: unloads it and deletes all its data. */
    fun removeLibrary(hash: String, name: String) {
        val h = find(hash)
        val parts = partFiles(hash, h?.torrentFile() ?: loadResume(hash)?.torrentInfo)
        h?.let { session.remove(it, SessionHandle.DELETE_FILES) }
        Thread.sleep(500)
        resumeFile(hash).delete()
        parts.forEach { it.delete() }
        if (name.isNotBlank()) {
            val target = File(downloadDir, name)
            if (target.canonicalPath.startsWith(downloadDir.canonicalPath + File.separator)) target.deleteRecursively()
        }
        Prefs.saveOfflineFiles(app, hash, emptySet())
        states.remove(hash)
    }
}
