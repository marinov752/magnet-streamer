package com.magnetstreamer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Book covers: memory cache → disk cache → torrent. Fetching from the torrent costs a whole
 * piece, so it runs at most two at a time, is cancelled when the tile scrolls away, and can be
 * restricted to Wi‑Fi.
 */
object Covers {
    private const val MAX_SIDE = 480
    private val memory = LruCache<String, ImageBitmap>(120)
    // Each cover costs a whole torrent piece; fetch several at once so a screenful fills quickly.
    private val fetching = Semaphore(6)

    private fun key(hash: String, bookId: Int) = "$hash-$bookId"
    private fun file(ctx: Context, hash: String, bookId: Int) =
        File(File(ctx.filesDir, "covers/$hash").apply { mkdirs() }, "$bookId.jpg")

    fun cached(hash: String, bookId: Int): ImageBitmap? = memory.get(key(hash, bookId))

    private fun dir(ctx: Context, hash: String) = File(ctx.filesDir, "covers/$hash")

    /** (bytes, count) of saved covers for a library. */
    fun usage(ctx: Context, hash: String): Pair<Long, Int> {
        val files = dir(ctx, hash).listFiles().orEmpty()
        return files.sumOf { it.length() } to files.size
    }

    /** Deletes saved covers; they are downloaded again when shown. */
    fun clear(ctx: Context, hash: String) {
        dir(ctx, hash).deleteRecursively()
        memory.evictAll()
    }

    /** Raw (downscaled) JPEG for the notification / lock screen, if already cached on disk. */
    fun jpegBytes(ctx: Context, hash: String, bookId: Int): ByteArray? =
        file(ctx, hash, bookId).takeIf { it.exists() }?.readBytes()

    fun mayDownload(ctx: Context): Boolean {
        if (Prefs.coversOnMobileData(ctx)) return true
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return !cm.isActiveNetworkMetered
    }

    /** Loads a cover; null if the book has none or downloading isn't allowed right now. */
    suspend fun load(ctx: Context, hash: String, book: Book): ImageBitmap? {
        val k = key(hash, book.id)
        memory.get(k)?.let { return it }
        return withContext(Dispatchers.IO) {
            val f = file(ctx, hash, book.id)
            if (f.exists()) return@withContext decode(f.readBytes())?.also { memory.put(k, it) }
            if (!mayDownload(ctx)) return@withContext null
            val job = coroutineContext[Job]
            val small = fetching.withPermit {
                if (f.exists()) return@withPermit f.readBytes()
                fetch(hash, book) { job?.isActive != true }
            } ?: return@withContext null
            if (!f.exists()) f.writeBytes(small)
            decode(small)?.also { memory.put(k, it) }
        }
    }

    /** Stores a cover found elsewhere (e.g. embedded in the M4B while reading its tags). */
    fun store(ctx: Context, hash: String, bookId: Int, bytes: ByteArray) {
        val f = file(ctx, hash, bookId)
        if (f.exists()) return
        val small = shrink(bytes) ?: return
        f.writeBytes(small)
        decode(small)?.let { memory.put(key(hash, bookId), it) }
    }

    /** Downloads the cover and returns it as a small JPEG (null if none / not decodable). */
    private fun fetch(hash: String, book: Book, cancelled: () -> Boolean): ByteArray? = runCatching {
        val image = book.cover
        if (image != null && image.size in 1..(8L * 1024 * 1024)) {
            // Fast path: use the image as soon as its own bytes arrive.
            TorrentEngine.readSmallFileEarly(hash, image.index, cancelled)?.let { early ->
                shrink(early)?.let { return@runCatching it }
            }
            if (cancelled()) return@runCatching null
            // Fallback: wait for the hash-verified pieces.
            shrink(TorrentEngine.readBytes(hash, image.index, 0, image.size.toInt(), cancelled))
        } else {
            // No image file: use the cover embedded in an M4B/M4A (requires its moov box).
            val audio = book.files.first()
            if (Media.ext(audio.name) !in Media.mp4Family) return@runCatching null
            val source = ByteSource { pos, len -> TorrentEngine.readBytes(hash, audio.index, pos, len, cancelled) }
            Mp4Chapters.readInfo(source, audio.size)?.cover?.let { shrink(it) }
        }
    }.getOrNull()

    private fun shrink(bytes: ByteArray): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_SIDE && bounds.outHeight / (sample * 2) >= MAX_SIDE) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val scale = MAX_SIDE.toFloat() / maxOf(bmp.width, bmp.height)
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
        } else bmp
        return ByteArrayOutputStream().use {
            scaled.compress(Bitmap.CompressFormat.JPEG, 85, it)
            it.toByteArray()
        }
    }

    private fun decode(bytes: ByteArray): ImageBitmap? =
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}
