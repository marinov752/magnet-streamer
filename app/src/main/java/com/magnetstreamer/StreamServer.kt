package com.magnetstreamer

import android.net.Uri
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Tiny HTTP server that serves torrent files with HTTP Range support, so the player can play
 * and seek while the torrent downloads. It listens on all interfaces so a Chromecast on the same
 * Wi-Fi can stream from the phone; every URL carries a random secret made at app start, so other
 * devices on the network can't browse it.
 *
 * URL formats: http://<host>:<port>/<secret>/t/<infohash>/<fileIndex>/<fileName>
 *              http://<host>:<port>/<secret>/cover/<infohash>/<bookId>.jpg
 */
class StreamServer private constructor(private val context: android.content.Context) : NanoHTTPD(null, 0) {

    override fun serve(session: IHTTPSession): Response {
        val all = session.uri.trim('/').split('/')
        if (all.isEmpty() || all[0] != secret) return text(Response.Status.FORBIDDEN, "Forbidden")
        val parts = all.drop(1)
        if (parts.size == 3 && parts[0] == "cover") return cover(parts[1], parts[2].removeSuffix(".jpg"))
        if (parts.size < 3 || parts[0] != "t") return text(Response.Status.NOT_FOUND, "Not found")
        val hash = parts[1]
        val index = parts[2].toIntOrNull() ?: return text(Response.Status.NOT_FOUND, "Bad file index")

        return try {
            // Right after launch the library is shown before the engine has loaded the torrent:
            // give it a moment instead of failing playback.
            val h = waitFor { TorrentEngine.find(hash) }
                ?: return text(Response.Status.NOT_FOUND, "Torrent not loaded")
            val ti = waitFor { h.torrentFile() }
                ?: return text(Response.Status.SERVICE_UNAVAILABLE, "Metadata not ready")
            val fs = ti.files()
            if (index !in 0 until fs.numFiles()) return text(Response.Status.NOT_FOUND, "No such file")

            val size = fs.fileSize(index)
            val mime = Media.mime(fs.fileName(index))

            var start = 0L
            var end = size - 1
            var partial = false
            val range = session.headers["range"]
            if (range != null && range.startsWith("bytes=")) {
                val spec = range.removePrefix("bytes=").substringBefore(',').trim()
                val s = spec.substringBefore('-').trim()
                val e = spec.substringAfter('-', "").trim()
                if (s.isEmpty()) {
                    val suffix = e.toLongOrNull() ?: 0L
                    start = maxOf(0L, size - suffix)
                } else {
                    start = s.toLongOrNull() ?: 0L
                    if (e.isNotEmpty()) end = minOf(e.toLongOrNull() ?: end, size - 1)
                }
                partial = true
            }
            if (start >= size || start > end) {
                return text(Response.Status.RANGE_NOT_SATISFIABLE, "").apply {
                    addHeader("Content-Range", "bytes */$size")
                }
            }

            val length = end - start + 1
            val status = if (partial) Response.Status.PARTIAL_CONTENT else Response.Status.OK
            val response = if (session.method == Method.HEAD) {
                NanoHTTPD.newFixedLengthResponse(status, mime, ByteArrayInputStream(ByteArray(0)), 0)
                    .apply { addHeader("Content-Length", length.toString()) }
            } else {
                NanoHTTPD.newFixedLengthResponse(status, mime, TorrentInputStream(hash, h, ti, index, start, length), length)
            }
            response.addHeader("Accept-Ranges", "bytes")
            if (partial) response.addHeader("Content-Range", "bytes $start-$end/$size")
            response
        } catch (t: Throwable) {
            text(Response.Status.INTERNAL_ERROR, t.message ?: "error")
        }
    }

    private fun cover(hash: String, bookId: String): Response {
        val id = bookId.toIntOrNull() ?: return text(Response.Status.NOT_FOUND, "Not found")
        val bytes = Covers.jpegBytes(context, hash, id) ?: return text(Response.Status.NOT_FOUND, "No cover")
        return NanoHTTPD.newFixedLengthResponse(Response.Status.OK, "image/jpeg", ByteArrayInputStream(bytes), bytes.size.toLong())
    }

    private fun <T> waitFor(timeoutMs: Long = 30_000, get: () -> T?): T? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            runCatching(get).getOrNull()?.let { return it }
            if (System.currentTimeMillis() > deadline) return null
            Thread.sleep(200)
        }
    }

    private fun text(status: Response.Status, msg: String): Response =
        NanoHTTPD.newFixedLengthResponse(status, "text/plain", msg)

    companion object {
        @Volatile
        private var instance: StreamServer? = null
        private lateinit var appContext: android.content.Context

        /** Random per app run; required in every URL. */
        private val secret: String = java.security.SecureRandom().let { r ->
            ByteArray(12).also { r.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        }

        fun init(context: android.content.Context) {
            appContext = context.applicationContext
        }

        @Synchronized
        fun ensureStarted(): StreamServer {
            instance?.let { if (it.isAlive) return it }
            val server = StreamServer(appContext)
            server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
            instance = server
            return server
        }

        /** URL for the phone's own player. */
        fun url(hash: String, file: TorrentFile): String = urlFor("127.0.0.1", hash, file.index, file.name)

        fun urlFor(host: String, hash: String, fileIndex: Int, fileName: String): String {
            val port = ensureStarted().listeningPort
            return "http://$host:$port/$secret/t/$hash/$fileIndex/${Uri.encode(fileName)}"
        }

        fun coverUrl(host: String, hash: String, bookId: Int): String {
            val port = ensureStarted().listeningPort
            return "http://$host:$port/$secret/cover/$hash/$bookId.jpg"
        }
    }
}

/**
 * Reads a byte range of one torrent file, blocking on pieces that are not downloaded yet
 * (and putting download deadlines on them so they come first). Data is served from
 * hash-verified piece buffers, never straight from a possibly half-written file.
 */
internal class TorrentInputStream(
    private val hash: String,
    private val handle: TorrentHandle,
    private val ti: TorrentInfo,
    private val fileIndex: Int,
    start: Long,
    length: Long,
    private val cancelled: () -> Boolean = { false },
) : InputStream() {

    private val fs = ti.files()
    private val pieceLength = ti.pieceLength().toLong()
    private val fileOffset = fs.fileOffset(fileIndex)
    private var position = start
    private val endExclusive = start + length
    // Last piece this reader will ever need (end of the requested range).
    private val lastPiece = ((fileOffset + maxOf(endExclusive - 1, start)) / pieceLength).toInt()
    private val windowId = TorrentEngine.newWindowId()
    private val readAhead = TorrentEngine.readAheadPieces(ti)
    private var windowStart = -1

    private var bufPiece = -1
    private var buf: ByteArray = ByteArray(0)
    private var bufFileStart = 0L // position within the file of buf[0]

    @Volatile
    private var closed = false

    override fun read(): Int {
        val one = ByteArray(1)
        val n = read(one, 0, 1)
        return if (n <= 0) -1 else one[0].toInt() and 0xff
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (closed) throw IOException("closed")
        if (position >= endExclusive) return -1
        if (len == 0) return 0

        val piece = ((fileOffset + position) / pieceLength).toInt()
        if (piece != bufPiece) {
            if (piece != windowStart) {
                // Only the pieces just ahead of this reader get downloaded.
                windowStart = piece
                val window = piece..minOf(lastPiece, piece + readAhead - 1)
                TorrentEngine.setWindow(windowId, hash, handle, ti, fileIndex, window)
            }
            val data = TorrentEngine.loadPieceSlice(hash, handle, ti, fileIndex, piece) { closed || cancelled() }
                ?: throw IOException("stream closed")
            buf = data
            bufPiece = piece
            bufFileStart = maxOf(piece * pieceLength, fileOffset) - fileOffset
        }

        val inBuf = (position - bufFileStart).toInt()
        val n = minOf(len.toLong(), (buf.size - inBuf).toLong(), endExclusive - position).toInt()
        if (n <= 0) return -1
        System.arraycopy(buf, inBuf, b, off, n)
        position += n
        return n
    }

    override fun close() {
        if (closed) return
        closed = true
        if (windowStart >= 0) {
            runCatching { TorrentEngine.setWindow(windowId, hash, handle, ti, fileIndex, null) }
        }
    }
}
