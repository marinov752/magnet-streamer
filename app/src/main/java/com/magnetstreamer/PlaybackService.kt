package com.magnetstreamer

import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** Sleep timer shared between the UI and the playback service (same process). */
object SleepTimer {
    /** elapsedRealtime at which playback pauses, or 0 when off. */
    @Volatile
    var endsAt: Long = 0L

    fun set(minutes: Int) {
        endsAt = if (minutes <= 0) 0L else SystemClock.elapsedRealtime() + minutes * 60_000L
    }

    fun remainingMs(): Long = if (endsAt == 0L) 0L else maxOf(0L, endsAt - SystemClock.elapsedRealtime())
}

/**
 * Owns the ExoPlayer so audio keeps playing with the screen off, with lock-screen and
 * notification controls. The UI talks to it through a MediaController.
 */
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private val handler = Handler(Looper.getMainLooper())
    private var ticks = 0

    private val tick = object : Runnable {
        override fun run() {
            val player = mediaSession?.player
            if (player != null && SleepTimer.endsAt != 0L && SleepTimer.remainingMs() == 0L) {
                SleepTimer.endsAt = 0L
                player.pause()
            }
            if (++ticks % 5 == 0) savePosition()
            handler.postDelayed(this, 1_000)
        }
    }

    override fun onCreate() {
        super.onCreate()

        // Pieces can take a while to arrive, so be patient instead of failing playback.
        val httpFactory = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(30_000)
            .setReadTimeoutMs(180_000)
        val mediaSourceFactory = DefaultMediaSourceFactory(this)
            .setDataSourceFactory(httpFactory)
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(50))

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(30_000)
            .setSeekForwardIncrementMs(30_000)
            .build()

        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = savePosition()
            override fun onIsPlayingChanged(isPlaying: Boolean) = savePosition()
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) markFinished()
            }
        })

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(object : MediaSession.Callback {
                // Media items sent by the controller carry their stream URL in requestMetadata.
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> {
                    val resolved = mediaItems.map { item ->
                        val uri = item.requestMetadata.mediaUri
                        if (uri != null) item.buildUpon().setUri(uri).build() else item
                    }.toMutableList()
                    return Futures.immediateFuture(resolved)
                }
            })
            .build()

        handler.postDelayed(tick, 1_000)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        savePosition()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    /** Remembers where each book was left, so it can be resumed later. */
    private fun savePosition() {
        val player = mediaSession?.player ?: return
        val item = player.currentMediaItem ?: return
        val (hash, index) = parseMediaId(item.mediaId) ?: return
        val position = player.currentPosition
        if (position <= 0) return
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        Prefs.savePosition(this, hash, index, position, duration)
        if (player.isPlaying) Log.i("MagnetStreamer", "playing file=$index position=$position")
    }

    /** Played to the very end: put the book on the Finished shelf. */
    private fun markFinished() {
        val player = mediaSession?.player ?: return
        val item = player.currentMediaItem ?: return
        val (hash, _) = parseMediaId(item.mediaId) ?: return
        val bookId = item.mediaMetadata.extras?.getInt(EXTRA_BOOK_ID, -1) ?: -1
        if (bookId >= 0) Prefs.setStatus(this, hash, bookId, BookStatus.FINISHED)
    }

    companion object {
        const val EXTRA_BOOK_ID = "bookId"

        fun mediaId(hash: String, fileIndex: Int) = "$hash/$fileIndex"

        fun parseMediaId(id: String?): Pair<String, Int>? {
            if (id == null) return null
            val hash = id.substringBefore('/', "")
            val index = id.substringAfter('/', "").toIntOrNull() ?: return null
            return if (hash.isEmpty()) null else hash to index
        }
    }
}
