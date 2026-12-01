package com.magnetstreamer

import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.audiofx.LoudnessEnhancer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Executors
import kotlin.math.sqrt

/** Sleep timer shared between the UI and the playback service (same process). */
object SleepTimer {
    /** elapsedRealtime at which playback pauses (minutes mode), or 0. */
    @Volatile
    var endsAt: Long = 0L
        private set

    /** End-of-chapter mode: pause when [chapterMediaId] reaches [chapterEndMs]. */
    @Volatile
    var chapterMediaId: String? = null
        private set

    @Volatile
    var chapterEndMs: Long = 0L
        private set

    val active: Boolean get() = endsAt != 0L || chapterMediaId != null
    val endOfChapter: Boolean get() = chapterMediaId != null

    fun set(minutes: Int) {
        chapterMediaId = null
        endsAt = if (minutes <= 0) 0L else SystemClock.elapsedRealtime() + minutes * 60_000L
    }

    fun setEndOfChapter(mediaId: String, endMs: Long) {
        endsAt = 0L
        chapterEndMs = endMs
        chapterMediaId = mediaId
    }

    fun cancel() {
        endsAt = 0L
        chapterMediaId = null
    }

    /** Shake: give the listener [minutes] more. */
    fun extend(minutes: Int) {
        val base = if (endsAt != 0L) maxOf(endsAt, SystemClock.elapsedRealtime()) else SystemClock.elapsedRealtime()
        chapterMediaId = null
        endsAt = base + minutes * 60_000L
    }

    fun remainingMs(): Long = if (endsAt == 0L) 0L else maxOf(0L, endsAt - SystemClock.elapsedRealtime())
}

/**
 * Owns the ExoPlayer so audio keeps playing with the screen off, with lock-screen and
 * notification controls. The UI talks to it through a MediaController; Android Auto browses
 * the library through the MediaLibrarySession.
 */
class PlaybackService : MediaLibraryService() {

    private var mediaSession: MediaLibrarySession? = null
    private var exo: ExoPlayer? = null
    private var castPlayer: CastPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private val background = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())
    private var ticks = 0
    private var listenedMs = 0L
    private var lastBookKey: String? = null
    private var loudness: LoudnessEnhancer? = null

    // smart rewind
    private var pausedAt = 0L
    private var pausedMediaId: String? = null
    private var pausedPosition = 0L

    private val tick = object : Runnable {
        override fun run() {
            val player = mediaSession?.player
            if (player != null) {
                sleepTimerTick(player)
                if (player.isPlaying) listenedMs += TICK_MS
            }
            if (++ticks % (5_000 / TICK_MS).toInt() == 0) {
                savePosition()
                if (listenedMs >= 1_000) {
                    Prefs.addListening(this@PlaybackService, listenedMs / 1_000)
                    listenedMs %= 1_000
                }
            }
            handler.postDelayed(this, TICK_MS)
        }
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Prefs.KEY_SKIP_SILENCE || key == Prefs.KEY_BOOST) applyAudioSettings()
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
        exo = player
        applyAudioSettings()
        Prefs.shared(this).registerOnSharedPreferenceChangeListener(prefsListener)

        player.addListener(playerListener)

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        mediaSession = MediaLibrarySession.Builder(this, player, LibraryCallback())
            .setSessionActivity(openApp)
            .build()
        setUpCast()

        handler.postDelayed(tick, TICK_MS)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        stopShakeDetection()
        Prefs.shared(this).unregisterOnSharedPreferenceChangeListener(prefsListener)
        savePosition()
        Prefs.addListening(this, listenedMs / 1_000)
        runCatching { loudness?.release() }
        castPlayer?.setSessionAvailabilityListener(null)
        castPlayer?.release()
        exo?.release()
        mediaSession?.release()
        mediaSession = null
        background.shutdown()
        super.onDestroy()
    }

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            savePosition()
            applyBookSpeed(mediaItem)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) = savePosition()

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) markFinished()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = smartRewind(playWhenReady)

        override fun onPlaybackParametersChanged(params: PlaybackParameters) = rememberSpeed(params.speed)
    }

    // ------------------------------------------------------------------ Chromecast

    /** When a Cast session starts, playback moves to the Chromecast (and back when it ends). */
    private fun setUpCast() {
        val castContext = Cast.context(this) ?: return
        val cp = runCatching { CastPlayer(castContext) }.getOrNull() ?: return
        castPlayer = cp
        cp.addListener(playerListener)
        cp.setSessionAvailabilityListener(object : SessionAvailabilityListener {
            override fun onCastSessionAvailable() = switchPlayer(cp)
            override fun onCastSessionUnavailable() {
                exo?.let { switchPlayer(it) }
            }
        })
        if (cp.isCastSessionAvailable) switchPlayer(cp)
    }

    private val casting: Boolean get() = castPlayer != null && mediaSession?.player === castPlayer

    /** Items for whichever player is active: LAN URLs for the Chromecast, local ones otherwise. */
    private fun forActivePlayer(items: List<MediaItem>): List<MediaItem> =
        if (casting) items.map { Cast.toCastItem(this, it) } else items

    private fun switchPlayer(target: Player) {
        val session = mediaSession ?: return
        val current = session.player
        if (current === target) return
        val items = (0 until current.mediaItemCount).map { current.getMediaItemAt(it) }
        val index = current.currentMediaItemIndex
        val position = current.currentPosition
        val playWhenReady = current.playWhenReady
        val speed = current.playbackParameters.speed
        savePosition()
        current.stop()
        if (items.isNotEmpty()) {
            val moved = if (target === castPlayer) items.map { Cast.toCastItem(this, it) } else items.map { Cast.toLocalItem(it) }
            target.setMediaItems(moved, index, position)
            target.setPlaybackSpeed(speed)
            target.playWhenReady = playWhenReady
            target.prepare()
        }
        session.player = target
        lastBookKey = null
        Log.i(TAG, if (target === castPlayer) "playback moved to Chromecast" else "playback back on the phone")
    }

    // ------------------------------------------------------------------ book of the current item

    private fun bookKey(item: MediaItem?): Pair<String, Int>? {
        item ?: return null
        val (hash, _) = parseMediaId(item.mediaId) ?: return null
        val bookId = item.mediaMetadata.extras?.getInt(EXTRA_BOOK_ID, -1) ?: -1
        return if (bookId >= 0) hash to bookId else null
    }

    /** Played to the very end: put the book on the Finished shelf. */
    private fun markFinished() {
        val (hash, bookId) = bookKey(mediaSession?.player?.currentMediaItem) ?: return
        Prefs.setStatus(this, hash, bookId, BookStatus.FINISHED)
    }

    /** Each book remembers its own speed; new books start at the last speed used. */
    private fun applyBookSpeed(item: MediaItem?) {
        val (hash, bookId) = bookKey(item) ?: return
        val key = "$hash/$bookId"
        if (key == lastBookKey) return
        lastBookKey = key
        val speed = Prefs.bookSpeed(this, hash, bookId) ?: Prefs.defaultSpeed(this)
        mediaSession?.player?.let { if (it.playbackParameters.speed != speed) it.setPlaybackSpeed(speed) }
    }

    private fun rememberSpeed(speed: Float) {
        val (hash, bookId) = bookKey(mediaSession?.player?.currentMediaItem) ?: return
        Prefs.setBookSpeed(this, hash, bookId, speed)
        Prefs.setDefaultSpeed(this, speed)
    }

    // ------------------------------------------------------------------ smart rewind

    /** After a pause, step back a little so the listener catches the thread again. */
    private fun smartRewind(playWhenReady: Boolean) {
        val player = mediaSession?.player ?: return
        if (!playWhenReady) {
            pausedAt = SystemClock.elapsedRealtime()
            pausedMediaId = player.currentMediaItem?.mediaId
            pausedPosition = player.currentPosition
            return
        }
        if (pausedAt == 0L) return
        val away = SystemClock.elapsedRealtime() - pausedAt
        pausedAt = 0L
        if (!Prefs.smartRewind(this)) return
        // Only if the listener resumes where they paused (not after picking a chapter).
        if (player.currentMediaItem?.mediaId != pausedMediaId) return
        if (kotlin.math.abs(player.currentPosition - pausedPosition) > 1_500) return
        val back = when {
            away > 60 * 60_000L -> 30_000L
            away > 5 * 60_000L -> 15_000L
            away > 60_000L -> 10_000L
            away > 10_000L -> 3_000L
            else -> 0L
        }
        if (back > 0) player.seekTo(maxOf(0L, player.currentPosition - back))
    }

    // ------------------------------------------------------------------ sleep timer

    private fun sleepTimerTick(player: Player) {
        if (!SleepTimer.active) {
            if (player.volume != 1f) player.volume = 1f
            stopShakeDetection()
            return
        }
        startShakeDetection()
        val chapterId = SleepTimer.chapterMediaId
        if (chapterId != null) {
            val current = player.currentMediaItem?.mediaId
            if (current != chapterId || player.currentPosition >= SleepTimer.chapterEndMs - 300) {
                SleepTimer.cancel()
                player.pause()
                if (current != chapterId) player.seekTo(player.currentMediaItemIndex, 0)
            }
            return
        }
        val remaining = SleepTimer.remainingMs()
        if (remaining <= 0) {
            SleepTimer.cancel()
            player.pause()
            player.volume = 1f
        } else if (remaining < 10_000) {
            player.volume = remaining / 10_000f // fade out over the last 10 seconds
        } else if (player.volume != 1f) {
            player.volume = 1f
        }
    }

    private var sensorManager: SensorManager? = null
    private var lastShake = 0L
    private val shakeListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val g = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]) /
                SensorManager.GRAVITY_EARTH
            val now = SystemClock.elapsedRealtime()
            if (g > 2.6f && now - lastShake > 1_500) {
                lastShake = now
                SleepTimer.extend(5)
                mediaSession?.player?.volume = 1f
                Toast.makeText(this@PlaybackService, "Sleep timer: 5 more minutes", Toast.LENGTH_SHORT).show()
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private fun startShakeDetection() {
        if (sensorManager != null) return
        val sm = getSystemService(SENSOR_SERVICE) as? SensorManager ?: return
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sm.registerListener(shakeListener, accel, SensorManager.SENSOR_DELAY_UI)
        sensorManager = sm
    }

    private fun stopShakeDetection() {
        sensorManager?.unregisterListener(shakeListener)
        sensorManager = null
    }

    // ------------------------------------------------------------------ audio settings

    private fun applyAudioSettings() {
        val player = exo ?: return
        player.skipSilenceEnabled = Prefs.skipSilence(this)
        val boost = Prefs.volumeBoost(this)
        runCatching {
            if (boost > 0) {
                val le = loudness ?: LoudnessEnhancer(player.audioSessionId).also { loudness = it }
                le.setTargetGain(boost)
                le.setEnabled(true)
            } else {
                loudness?.setEnabled(false)
            }
        }.onFailure { Log.w(TAG, "volume boost unavailable", it) }
    }

    // ------------------------------------------------------------------ positions

    /** Remembers where each book was left, so it can be resumed later. */
    private fun savePosition() {
        val player = mediaSession?.player ?: return
        val item = player.currentMediaItem ?: return
        val (hash, index) = parseMediaId(item.mediaId) ?: return
        val position = player.currentPosition
        if (position <= 0) return
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        Prefs.savePosition(this, hash, index, position, duration)
        if (player.isPlaying) Log.i(TAG, "playing file=$index position=$position")
    }

    // ------------------------------------------------------------------ browsing (Android Auto)

    private inner class LibraryCallback : MediaLibrarySession.Callback {

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(Playlists.folderItem(ROOT, "Audiobooks"), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = background.submit<LibraryResult<ImmutableList<MediaItem>>> {
            val all = children(parentId)
            val from = (page * pageSize).coerceAtMost(all.size)
            val to = (from + pageSize).coerceAtMost(all.size)
            LibraryResult.ofItemList(all.subList(from, to), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = background.submit<LibraryResult<MediaItem>> {
            val ctx = this@PlaybackService
            val book = mediaId.removePrefix("book:").toIntOrNull()
                ?.takeIf { LibraryStore.ensureLoaded(ctx) }?.let { LibraryStore.book(it) }
            val hash = LibraryStore.hash
            if (book != null && hash != null) LibraryResult.ofItem(Playlists.bookItem(ctx, hash, book), null)
            else LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        }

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
            return Futures.immediateFuture(forActivePlayer(resolved).toMutableList())
        }

        /** A book picked in Android Auto: play the whole book from where it was left. */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val bookId = mediaItems.singleOrNull()?.mediaId?.takeIf { it.startsWith("book:") }
                ?.removePrefix("book:")?.toIntOrNull()
                ?: return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
            return background.submit<MediaSession.MediaItemsWithStartPosition> {
                val ctx = this@PlaybackService
                LibraryStore.ensureLoaded(ctx)
                val hash = LibraryStore.hash
                val book = LibraryStore.book(bookId)
                if (hash == null || book == null) {
                    MediaSession.MediaItemsWithStartPosition(emptyList(), 0, 0)
                } else {
                    if (Prefs.statuses(ctx, hash)[book.id] != BookStatus.FINISHED) {
                        Prefs.setStatus(ctx, hash, book.id, BookStatus.LISTENING)
                    }
                    val (index, pos) = Playlists.start(ctx, hash, book)
                    MediaSession.MediaItemsWithStartPosition(forActivePlayer(Playlists.items(ctx, hash, book)), index, pos)
                }
            }
        }
    }

    /** Browse tree: Continue listening, Downloaded, Want to read, categories, all books. */
    private fun children(parentId: String): List<MediaItem> {
        val ctx = this
        if (!LibraryStore.ensureLoaded(ctx)) return emptyList()
        val hash = LibraryStore.hash ?: return emptyList()
        val books = LibraryStore.books
        fun items(list: List<Book>) = list.map { Playlists.bookItem(ctx, hash, it) }
        return when {
            parentId == ROOT -> buildList {
                add(Playlists.folderItem("continue", "Continue listening"))
                add(Playlists.folderItem("downloaded", "Downloaded"))
                add(Playlists.folderItem("want", "Want to read"))
                if (books.any { it.category != null }) add(Playlists.folderItem("categories", "Categories"))
                add(Playlists.folderItem("all", "All books"))
            }
            parentId == "continue" -> {
                val statuses = Prefs.statuses(ctx, hash)
                items(
                    Prefs.positions(ctx, hash).mapNotNull { LibraryStore.bookOfFile(it.fileIndex) }
                        .distinctBy { it.id }.filter { statuses[it.id] != BookStatus.FINISHED }.take(20),
                )
            }
            parentId == "downloaded" -> {
                val offline = Prefs.offlineFiles(ctx, hash)
                items(books.filter { b -> b.fileIndices.all { it in offline } })
            }
            parentId == "want" -> {
                val statuses = Prefs.statuses(ctx, hash)
                items(books.filter { statuses[it.id] == BookStatus.WANT })
            }
            parentId == "categories" -> books.mapNotNull { it.category }.distinct()
                .sortedWith(NaturalOrder).map { Playlists.folderItem("cat:$it", it) }
            parentId.startsWith("cat:") -> items(books.filter { it.category == parentId.removePrefix("cat:") })
            parentId == "all" -> items(books)
            else -> emptyList()
        }
    }

    companion object {
        const val EXTRA_BOOK_ID = "bookId"
        private const val TAG = "MagnetStreamer"
        private const val ROOT = "root"
        private const val TICK_MS = 500L

        fun mediaId(hash: String, fileIndex: Int) = "$hash/$fileIndex"

        fun parseMediaId(id: String?): Pair<String, Int>? {
            if (id == null) return null
            val hash = id.substringBefore('/', "")
            val index = id.substringAfter('/', "").toIntOrNull() ?: return null
            return if (hash.isEmpty()) null else hash to index
        }
    }
}
