package com.magnetstreamer

import android.content.Context
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AlertListener
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch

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
    val files: List<TorrentFile>?,
    val fileProgress: LongArray,
    val error: String?,
)

/**
 * Wraps a single libtorrent session. Torrents are added with every file set to "don't download";
 * a file only starts downloading when it is streamed, and then in sequential order with
 * deadlines on the pieces right ahead of the playback position.
 */
object TorrentEngine {

    /** Extra public trackers appended to every magnet so hash-only links find peers faster. */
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
        "udp://tracker.tiny-vps.com:6969/announce",
        "https://tracker.tamersunion.org:443/announce",
    )

    private val session = SessionManager(false)
    private val pieceSignal = Object()
    private val ready = CountDownLatch(1)

    lateinit var downloadDir: File
        private set

    fun start(context: Context) {
        synchronized(this) {
            if (ready.count == 0L) return
            // Internal app storage (ext4/f2fs): avoids the FUSE layer on Android/data, which is
            // slow and unreliable for libtorrent's memory-mapped writes.
            downloadDir = File(context.filesDir, "torrents")
            downloadDir.mkdirs()

            session.addListener(object : AlertListener {
                override fun types(): IntArray = intArrayOf(
                    AlertType.PIECE_FINISHED.swig(),
                    AlertType.METADATA_RECEIVED.swig(),
                    AlertType.TORRENT_ERROR.swig(),
                )

                override fun alert(alert: Alert<*>) {
                    synchronized(pieceSignal) { pieceSignal.notifyAll() }
                }
            })

            val settings = SettingsPack()
                .connectionsLimit(200)
                .activeDownloads(8)
                .activeLimit(16)
            session.start(SessionParams(settings))
            ready.countDown()
        }
    }

    private fun awaitReady() = ready.await()

    fun infoHash(magnet: String): String =
        AddTorrentParams.parseMagnetUri(magnet).infoHashes.best.toHex()

    /** Adds the magnet (if not already added) and returns its info-hash as hex. */
    fun add(magnet: String): String {
        awaitReady()
        val withTrackers = magnet + publicTrackers.joinToString("") {
            "&tr=" + URLEncoder.encode(it, "UTF-8")
        }
        val params = AddTorrentParams.parseMagnetUri(withTrackers)
        val hash = params.infoHashes.best.toHex()
        if (find(hash) != null) return hash

        params.savePath = downloadDir.absolutePath
        params.flags = params.flags
            .or_(TorrentFlags.DEFAULT_DONT_DOWNLOAD)
            .and_(TorrentFlags.AUTO_MANAGED.inv())
            .and_(TorrentFlags.PAUSED.inv())
        session.swig().async_add_torrent(params.swig())
        return hash
    }

    fun find(hash: String): TorrentHandle? {
        awaitReady()
        return session.find(Sha1Hash.parseHex(hash))?.takeIf { it.isValid }
    }

    fun files(ti: TorrentInfo): List<TorrentFile> {
        val fs = ti.files()
        return (0 until fs.numFiles())
            .filter { !fs.padFileAt(it) }
            .map { i -> TorrentFile(i, fs.filePath(i), fs.fileName(i), fs.fileSize(i)) }
    }

    fun snapshot(hash: String, includeFiles: Boolean): Snapshot? {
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
            files = if (includeFiles && ti != null) files(ti) else null,
            fileProgress = if (ti != null) h.fileProgress() else LongArray(0),
            error = null,
        )
    }

    /** Called when a file is about to be streamed: make sure it downloads, in order. */
    fun prepareStream(h: TorrentHandle, fileIndex: Int) {
        if (h.filePriority(fileIndex) == Priority.IGNORE) {
            h.filePriority(fileIndex, Priority.DEFAULT)
        }
        h.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
    }

    /** Puts deadlines on the pieces just ahead of the read position so they arrive first. */
    fun prioritizeFrom(h: TorrentHandle, piece: Int, lastPiece: Int, pieceLength: Long) {
        val window = (READ_AHEAD_BYTES / pieceLength).toInt().coerceIn(3, 40)
        val end = minOf(lastPiece, piece + window - 1)
        for ((k, p) in (piece..end).withIndex()) {
            if (!h.havePiece(p)) h.setPieceDeadline(p, k * 400)
        }
    }

    /** Blocks until [piece] is downloaded and verified. Returns false if cancelled. */
    fun waitForPiece(h: TorrentHandle, piece: Int, cancelled: () -> Boolean): Boolean {
        while (!h.havePiece(piece)) {
            if (cancelled() || !h.isValid) return false
            synchronized(pieceSignal) { pieceSignal.wait(500) }
        }
        return true
    }

    /** Removes a torrent from the session and deletes its downloaded data. */
    fun remove(hash: String, name: String) {
        val h = find(hash)
        if (h != null) {
            session.remove(h, SessionHandle.DELETE_FILES)
            Thread.sleep(300)
        }
        // Also clean up data left over from an earlier app session (torrent not loaded now).
        if (name.isNotBlank()) {
            val target = File(downloadDir, name)
            val root = downloadDir.canonicalPath + File.separator
            if (target.canonicalPath.startsWith(root) && target.exists()) target.deleteRecursively()
        }
        File(downloadDir, ".$hash.parts").delete()
    }

    /** Removes every torrent and wipes the download folder. */
    fun clearAll() {
        awaitReady()
        for (th in session.swig().get_torrents()) {
            if (th.is_valid()) session.swig().remove_torrent(th, SessionHandle.DELETE_FILES)
        }
        Thread.sleep(500)
        downloadDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    fun downloadedBytes(): Long {
        if (!this::downloadDir.isInitialized) return 0
        return downloadDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private const val READ_AHEAD_BYTES = 12L * 1024 * 1024
}
