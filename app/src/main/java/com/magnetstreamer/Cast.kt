package com.magnetstreamer

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.view.ContextThemeWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.mediarouter.app.MediaRouteButton
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import java.net.Inet4Address

/** Tells the Cast SDK to use Google's default media receiver (plays MP4/M4B/MP3 from a URL). */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions = CastOptions.Builder()
        .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
        .setStopReceiverApplicationWhenEndingSession(true)
        .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

object Cast {
    /** The Cast context, or null when Google Play services / Cast aren't available. */
    fun context(ctx: Context): CastContext? = runCatching { CastContext.getSharedInstance(ctx) }.getOrNull()

    /** Name of the device we're casting to, if any. */
    fun deviceName(ctx: Context): String? =
        context(ctx)?.sessionManager?.currentCastSession?.castDevice?.friendlyName

    /** The phone's address on the local (Wi-Fi) network, which the Chromecast can reach. */
    fun lanAddress(ctx: Context): String? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        for (network in listOfNotNull(cm.activeNetwork) + cm.allNetworks.toList()) {
            val addr = cm.getLinkProperties(network)?.linkAddresses
                ?.map { it.address }
                ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress && it.isSiteLocalAddress }
            if (addr != null) return addr.hostAddress
        }
        return null
    }

    /**
     * Rewrites a queue item for the Chromecast: stream and cover URLs on the phone's LAN address
     * (the receiver can't reach 127.0.0.1), plus the MIME type the Cast player requires.
     */
    fun toCastItem(ctx: Context, item: MediaItem): MediaItem {
        val (hash, index) = PlaybackService.parseMediaId(item.mediaId) ?: return item
        val host = lanAddress(ctx) ?: return item
        val name = TorrentEngine.find(hash)?.torrentFile()?.files()?.fileName(index) ?: return item
        val url = StreamServer.urlFor(host, hash, index, name)
        val bookId = item.mediaMetadata.extras?.getInt(PlaybackService.EXTRA_BOOK_ID, -1) ?: -1
        val md = item.mediaMetadata.buildUpon()
        if (bookId >= 0 && Covers.jpegBytes(ctx, hash, bookId) != null) {
            md.setArtworkUri(Uri.parse(StreamServer.coverUrl(host, hash, bookId)))
        }
        return item.buildUpon()
            .setUri(url)
            .setMimeType(Media.mime(name))
            .setMediaMetadata(md.build())
            .build()
    }

    /** Rewrites a queue item back for the phone's own player. */
    fun toLocalItem(item: MediaItem): MediaItem {
        val (hash, index) = PlaybackService.parseMediaId(item.mediaId) ?: return item
        val name = TorrentEngine.find(hash)?.torrentFile()?.files()?.fileName(index) ?: return item
        val url = StreamServer.urlFor("127.0.0.1", hash, index, name)
        val bookId = item.mediaMetadata.extras?.getInt(PlaybackService.EXTRA_BOOK_ID, -1) ?: -1
        val md = item.mediaMetadata.buildUpon()
        if (bookId >= 0) md.setArtworkUri(Playlists.coverUri(hash, bookId))
        return item.buildUpon().setUri(url).setMediaMetadata(md.build()).build()
    }
}

/** The standard Cast button; hidden automatically when no Cast device is on the network. */
@Composable
fun CastButton(modifier: Modifier = Modifier) {
    val dark = isSystemInDarkTheme()
    AndroidView(
        modifier = modifier.size(48.dp),
        factory = { ctx ->
            val themed = ContextThemeWrapper(
                ctx,
                if (dark) androidx.appcompat.R.style.Theme_AppCompat else androidx.appcompat.R.style.Theme_AppCompat_Light,
            )
            MediaRouteButton(themed).also { button ->
                runCatching { CastButtonFactory.setUpMediaRouteButton(ctx.applicationContext, button) }
            }
        },
    )
}
