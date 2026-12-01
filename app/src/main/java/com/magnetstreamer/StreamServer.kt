package com.magnetstreamer

import android.net.Uri
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Method
import fi.iki.elonen.NanoHTTPD.Response
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

/**
 * Tiny HTTP server on 127.0.0.1 that serves torrent files with HTTP Range support,
 * so ExoPlayer (or VLC etc.) can play and seek while the torrent downloads.
 *
 * URL format: http://127.0.0.1:<port>/t/<infohash>/<fileIndex>/<fileName>
 */
class StreamServer private constructor() : NanoHTTPD("127.0.0.1", 0) {

    override fun serve(session: IHTTPSession): Response {
        val parts = session.uri.trim('/').split('/')
        if (parts.size < 3 || parts[0] != "t") return text(Response.Status.NOT_FOUND, "Not found")
        val hash = parts[1]
        val index = parts[2].toIntOrNull() ?: return text(Response.Status.NOT_FOUND, "Bad file index")

        return try {
            val h = TorrentEngine.find(hash)
                ?: return text(Response.Status.NOT_FOUND, "Torrent not loaded")
            val ti = h.torrentFile()
                ?: return text(Response.Status.SERVICE_UNAVAILABLE, "Metadata not ready")
            val fs = ti.files()
            if (index !in 0 until fs.numFiles()) return text(Response.Status.NOT_FOUND, "No such file")

            val size = fs.fileSize(index)
            val mime = Media.mime(fs.fileName(index))
            TorrentEngine.prepareStream(h, index)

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
                NanoHTTPD.newFixedLengthResponse(status, mime, TorrentInputStream(h, ti, index, start, length), length)
            }
            response.addHeader("Accept-Ranges", "bytes")
            if (partial) response.addHeader("Content-Range", "bytes $start-$end/$size")
            response
        } catch (t: Throwable) {
            text(Response.Status.INTERNAL_ERROR, t.message ?: "error")
        }
    }

    private fun text(status: Response.Status, msg: String): Response =
        NanoHTTPD.newFixedLengthResponse(status, "text/plain", msg)

    companion object {
        @Volatile
        private var instance: StreamServer? = null

        @Synchronized
        fun ensureStarted(): StreamServer {
            instance?.let { if (it.isAlive) return it }
            val server = StreamServer()
            server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true)
            instance = server
            return server
        }

        fun url(hash: String, file: TorrentFile): String {
            val port = ensureStarted().listeningPort
            return "http://127.0.0.1:$port/t/$hash/${file.index}/${Uri.encode(file.name)}"
        }
    }
}

/**
 * Reads a byte range of one torrent file, blocking on pieces that are not downloaded yet
 * (and putting download deadlines on them so they come first).
 */
private class TorrentInputStream(
    private val handle: TorrentHandle,
    ti: TorrentInfo,
    fileIndex: Int,
    start: Long,
    length: Long,
) : InputStream() {

    private val fs = ti.files()
    private val pieceLength = ti.pieceLength().toLong()
    private val fileOffset = fs.fileOffset(fileIndex)
    private val fileSize = fs.fileSize(fileIndex)
    private val lastPiece = ((fileOffset + fileSize - 1) / pieceLength).toInt()
    private val file = File(fs.filePath(fileIndex, handle.savePath()))
    private var position = start
    private val endExclusive = start + length
    private var raf: RandomAccessFile? = null
    private var prioritizedPiece = -1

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

        val absolute = fileOffset + position
        val piece = (absolute / pieceLength).toInt()
        if (piece != prioritizedPiece) {
            TorrentEngine.prioritizeFrom(handle, piece, lastPiece, pieceLength)
            prioritizedPiece = piece
        }
        if (!TorrentEngine.waitForPiece(handle, piece) { closed }) throw IOException("stream closed")

        // Only read up to the end of this (verified) piece.
        val pieceEnd = (piece + 1) * pieceLength
        val n = minOf(len.toLong(), pieceEnd - absolute, endExclusive - position).toInt()
        val f = raf ?: RandomAccessFile(file, "r").also { raf = it }
        f.seek(position)
        val read = f.read(b, off, n)
        if (read > 0) position += read
        return read
    }

    override fun close() {
        closed = true
        try {
            raf?.close()
        } catch (_: IOException) {
        }
    }
}
