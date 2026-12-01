@file:OptIn(ExperimentalMaterial3Api::class)

package com.magnetstreamer

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

data class NowPlaying(
    val mediaId: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val isPlaying: Boolean = false,
    val hasItems: Boolean = false,
)

@Composable
fun rememberNowPlaying(player: Player?): State<NowPlaying> {
    val state = remember { mutableStateOf(NowPlaying()) }
    DisposableEffect(player) {
        fun update() {
            // player.mediaMetadata merges our item metadata with tags embedded in the file
            // (M4B title / author / cover).
            val meta = player?.mediaMetadata
            state.value = if (player == null) NowPlaying() else NowPlaying(
                mediaId = player.currentMediaItem?.mediaId,
                title = (meta?.title ?: meta?.displayTitle)?.toString(),
                artist = meta?.artist?.toString(),
                isPlaying = player.isPlaying,
                hasItems = player.mediaItemCount > 0,
            )
        }
        update()
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = update()
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }
    return state
}

@Composable
fun AppRoot(vm: MainViewModel, controller: Player?, activity: Activity) {
    val context = LocalContext.current
    val now by rememberNowPlaying(controller)
    var fullscreen by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(vm.message) {
        vm.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            vm.message = null
        }
    }
    LaunchedEffect(fullscreen) { applyFullscreen(activity, fullscreen) }

    val hash = vm.currentHash
    if (hash == null) {
        HomeScreen(vm, controller, now)
    } else {
        TorrentScreen(vm, hash, controller, now, fullscreen) { fullscreen = it }
    }
}

// ---------------------------------------------------------------- Home

@Composable
fun HomeScreen(vm: MainViewModel, controller: Player?, now: NowPlaying) {
    var input by rememberSaveable { mutableStateOf("") }
    var confirmRemove by remember { mutableStateOf<RecentTorrent?>(null) }
    var confirmClearAll by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    Scaffold(topBar = { TopAppBar(title = { Text("Magnet Streamer") }) }) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
        ) {
            item {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("Magnet link or info-hash") },
                    placeholder = { Text("magnet:?xt=urn:btih:…") },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        if (input.isNotEmpty()) {
                            IconButton(onClick = { input = "" }) { Icon(Icons.Default.Clear, "Clear") }
                        }
                    },
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    OutlinedButton(onClick = {
                        val text = clipboard.getText()?.text.orEmpty()
                        if (text.isNotBlank()) {
                            input = text.trim()
                            if (normalizeMagnet(text) != null) vm.open(text)
                        }
                    }) { Text("Paste & open") }
                    Button(onClick = { vm.open(input) }, enabled = input.isNotBlank()) {
                        Icon(Icons.Default.PlayArrow, null)
                        Spacer(Modifier.width(4.dp))
                        Text("Open")
                    }
                }
            }

            val playing = PlaybackService.parseMediaId(now.mediaId)
            if (now.hasItems && playing != null) {
                item {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 20.dp)
                            .clickable {
                                val magnet = vm.recents.firstOrNull { it.hash == playing.first }?.magnet
                                    ?: "magnet:?xt=urn:btih:${playing.first}"
                                vm.open(magnet)
                            },
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                if (now.isPlaying) "Now playing" else "Paused",
                                style = MaterialTheme.typography.labelMedium,
                            )
                            Text(now.title ?: "", maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            if (vm.recents.isNotEmpty()) {
                item {
                    Text(
                        "Recent",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 24.dp, bottom = 4.dp),
                    )
                }
                items(vm.recents, key = { it.hash }) { r ->
                    val resume = remember(r.hash, vm.recents) { Prefs.position(context, r.hash) }
                    ListItem(
                        headlineContent = {
                            Text(r.name.ifBlank { r.hash }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        },
                        supportingContent = {
                            Text(
                                resume?.let { "▶ ${it.title} · ${formatDuration(it.positionMs)}" }
                                    ?: (r.hash.take(16) + "…"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        trailingContent = {
                            IconButton(onClick = { confirmRemove = r }) { Icon(Icons.Default.Delete, "Remove") }
                        },
                        modifier = Modifier.clickable { vm.open(r.magnet) },
                    )
                }
            }

            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 24.dp),
                ) {
                    Text(
                        "Downloaded data: ${formatBytes(vm.storageUsed)}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { confirmClearAll = true }) { Text("Clear all") }
                }
                Text(
                    "Tip: tap any magnet link in your browser and choose Magnet Streamer, " +
                        "or share it to this app.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }

    confirmRemove?.let { r ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text("Remove torrent?") },
            text = { Text("\"${r.name.ifBlank { r.hash }}\" will be removed from the list and its downloaded data deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    if (PlaybackService.parseMediaId(now.mediaId)?.first == r.hash) {
                        controller?.stop()
                        controller?.clearMediaItems()
                    }
                    vm.removeRecent(r)
                    confirmRemove = null
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } },
        )
    }

    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text("Delete everything?") },
            text = { Text("Stops playback, deletes all downloaded data, and clears the recent list.") },
            confirmButton = {
                TextButton(onClick = {
                    controller?.stop()
                    controller?.clearMediaItems()
                    vm.clearAll()
                    confirmClearAll = false
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmClearAll = false }) { Text("Cancel") } },
        )
    }
}

// ---------------------------------------------------------------- Torrent

@Composable
fun TorrentScreen(
    vm: MainViewModel,
    hash: String,
    controller: Player?,
    now: NowPlaying,
    fullscreen: Boolean,
    onFullscreen: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val files = vm.files
    val snap = vm.snapshot
    val playingHere = now.hasItems && PlaybackService.parseMediaId(now.mediaId)?.first == hash
    val playingIndex = if (playingHere) PlaybackService.parseMediaId(now.mediaId)?.second else null
    val playingFile = files.firstOrNull { it.index == playingIndex }
    val isVideo = playingFile?.let { Media.isVideo(it.name) } ?: false

    BackHandler { vm.closeTorrent() }
    BackHandler(enabled = fullscreen) { onFullscreen(false) }

    fun play(file: TorrentFile, startMs: Long = 0) {
        val player = controller
        if (player == null) {
            vm.message = "Player is starting, try again in a second"
            return
        }
        playFile(player, hash, vm.torrentName, files, file, startMs)
    }

    // Embedded chapters of the playing file (M4B audiobooks) + a position ticker.
    LaunchedEffect(now.mediaId) { vm.loadChapters(now.mediaId) }
    val chapters = if (playingHere && vm.chaptersFor == now.mediaId) vm.chapters else emptyList()
    var positionMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(controller, playingHere) {
        while (playingHere && controller != null) {
            positionMs = controller.currentPosition
            delay(500)
        }
    }
    val chapterIndex = chapters.indexOfLast { it.startMs <= positionMs + 500 }.coerceAtLeast(0)

    if (fullscreen && playingHere && controller != null) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            PlayerBox(controller, isVideo = true, modifier = Modifier.fillMaxSize()) { onFullscreen(false) }
        }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(vm.torrentName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = { vm.closeTorrent() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Text(
                statusText(snap),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )

            if (playingHere && controller != null) {
                PlayerBox(
                    controller,
                    isVideo = isVideo,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (isVideo) Modifier.aspectRatio(16f / 9f) else Modifier.height(240.dp)),
                ) { onFullscreen(true) }
                if (chapters.size > 1) {
                    ChapterBar(chapters, chapterIndex, now.artist, positionMs, controller)
                } else if (!isVideo) {
                    Text(
                        listOfNotNull(now.title, now.artist).joinToString(" · "),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            } else {
                val r = vm.resume
                val resumeFile = r?.let { rp -> files.firstOrNull { it.index == rp.fileIndex } }
                if (r != null && resumeFile != null) {
                    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Continue where you left off", style = MaterialTheme.typography.labelMedium)
                                Text(
                                    "${r.title} · ${formatDuration(r.positionMs)}",
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Button(onClick = { play(resumeFile, r.positionMs) }) { Text("Resume") }
                        }
                    }
                }
            }

            if (files.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(16.dp))
                    Text("Fetching file list from peers…", textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Links without trackers are found through DHT, which can take a minute. " +
                            "The torrent needs at least one online seeder.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                val showChapters = chapters.size > 1
                var tab by rememberSaveable(hash) { mutableIntStateOf(0) }
                if (showChapters) {
                    TabRow(selectedTabIndex = tab) {
                        Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Chapters (${chapters.size})") })
                        Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Files") })
                    }
                }
                if (showChapters && tab == 0) {
                    ChapterList(chapters, chapterIndex) { c ->
                        controller?.seekTo(c.startMs)
                        controller?.play()
                    }
                } else {
                    FileList(
                        vm = vm,
                        hash = hash,
                        files = files,
                        snap = snap,
                        playingIndex = playingFile?.index,
                        onPlay = { play(it) },
                        onExternal = { openExternal(context, hash, it) },
                        onCopyLink = {
                            clipboard.setText(AnnotatedString(StreamServer.url(hash, it)))
                            vm.message = "Stream link copied"
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun FileList(
    vm: MainViewModel,
    hash: String,
    files: List<TorrentFile>,
    snap: Snapshot?,
    playingIndex: Int?,
    onPlay: (TorrentFile) -> Unit,
    onExternal: (TorrentFile) -> Unit,
    onCopyLink: (TorrentFile) -> Unit,
) {
    var mediaOnly by rememberSaveable(hash) { mutableStateOf(true) }
    val hasMedia = files.any { Media.isMedia(it.name) }
    val shown = if (mediaOnly && hasMedia) files.filter { Media.isMedia(it.name) } else files

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(horizontal = 16.dp),
    ) {
        if (hasMedia) {
            FilterChip(
                selected = mediaOnly,
                onClick = { mediaOnly = !mediaOnly },
                label = { Text("Media only") },
            )
        }
        Spacer(Modifier.weight(1f))
        Text(
            "${shown.size} of ${files.size} files · ${formatBytes(files.sumOf { it.size })}",
            style = MaterialTheme.typography.bodySmall,
        )
    }

    LazyColumn(Modifier.fillMaxSize()) {
        items(shown, key = { it.index }) { f ->
            FileRow(
                file = f,
                label = f.path.removePrefix(vm.torrentName + "/"),
                downloaded = snap?.fileProgress?.getOrNull(f.index) ?: 0L,
                isPlaying = playingIndex == f.index,
                onClick = {
                    if (Media.isMedia(f.name)) onPlay(f)
                    else vm.message = "Can't play this file here. Use ⋮ → Open in other app"
                },
                onPlay = { onPlay(f) },
                onExternal = { onExternal(f) },
                onCopyLink = { onCopyLink(f) },
            )
        }
    }
}

/** Current chapter with previous / next chapter buttons. */
@Composable
fun ChapterBar(chapters: List<Chapter>, index: Int, artist: String?, positionMs: Long, player: Player) {
    val current = chapters[index]
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
    ) {
        TextButton(onClick = {
            // Like a CD player: first press restarts the chapter, a quick second press goes back one.
            val restart = positionMs - current.startMs > 3_000 || index == 0
            player.seekTo(if (restart) current.startMs else chapters[index - 1].startMs)
        }) { Text("⏮", fontSize = 22.sp) }
        Column(Modifier.weight(1f)) {
            Text(
                current.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull("Chapter ${index + 1} of ${chapters.size}", artist).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(
            onClick = { player.seekTo(chapters[index + 1].startMs) },
            enabled = index + 1 < chapters.size,
        ) { Text("⏭", fontSize = 22.sp) }
    }
}

@Composable
fun ChapterList(chapters: List<Chapter>, current: Int, onSelect: (Chapter) -> Unit) {
    val listState = rememberLazyListState()
    LaunchedEffect(chapters) { listState.scrollToItem((current - 2).coerceAtLeast(0)) }
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        itemsIndexed(chapters) { i, c ->
            val active = i == current
            ListItem(
                leadingContent = {
                    Text(
                        if (active) "🔊" else "${i + 1}",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.width(32.dp),
                    )
                },
                headlineContent = {
                    Text(
                        c.title,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = if (active) FontWeight.Bold else null,
                        color = if (active) MaterialTheme.colorScheme.primary else Color.Unspecified,
                    )
                },
                trailingContent = { Text(formatDuration(c.startMs), style = MaterialTheme.typography.bodySmall) },
                modifier = Modifier.clickable { onSelect(c) },
            )
        }
    }
}


@Composable
fun FileRow(
    file: TorrentFile,
    label: String,
    downloaded: Long,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onPlay: () -> Unit,
    onExternal: () -> Unit,
    onCopyLink: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val fraction = if (file.size > 0) (downloaded.toFloat() / file.size).coerceIn(0f, 1f) else 0f
    ListItem(
        leadingContent = { Text(if (isPlaying) "🔊" else Media.icon(file.name), fontSize = 22.sp) },
        headlineContent = {
            Text(
                label,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                fontWeight = if (isPlaying) FontWeight.Bold else null,
                color = if (isPlaying) MaterialTheme.colorScheme.primary else Color.Unspecified,
            )
        },
        supportingContent = {
            Column {
                val pct = (fraction * 100).toInt()
                Text(if (downloaded > 0) "${formatBytes(file.size)} · $pct% downloaded" else formatBytes(file.size))
                if (downloaded > 0) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    )
                }
            }
        },
        trailingContent = {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (Media.isMedia(file.name)) {
                        DropdownMenuItem(text = { Text("Play") }, onClick = { menu = false; onPlay() })
                    }
                    DropdownMenuItem(
                        text = { Text("Open in other app (VLC…)") },
                        onClick = { menu = false; onExternal() },
                    )
                    DropdownMenuItem(text = { Text("Copy stream link") }, onClick = { menu = false; onCopyLink() })
                }
            }
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
fun PlayerBox(
    player: Player,
    isVideo: Boolean,
    modifier: Modifier = Modifier,
    onFullscreenClick: () -> Unit,
) {
    val onFullscreen by rememberUpdatedState(onFullscreenClick)
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            PlayerView(ctx).apply {
                setShowNextButton(true)
                setShowPreviousButton(true)
                setShowSubtitleButton(true)
                setFullscreenButtonClickListener { onFullscreen() }
            }
        },
        update = { view ->
            view.player = player
            view.keepScreenOn = isVideo
            if (isVideo) {
                view.controllerShowTimeoutMs = 3000
                view.controllerHideOnTouch = true
            } else {
                // Audio: keep the controls visible all the time.
                view.controllerShowTimeoutMs = 0
                view.controllerHideOnTouch = false
                view.showController()
            }
        },
        onRelease = { it.player = null },
    )
}

// ---------------------------------------------------------------- helpers

private fun statusText(s: Snapshot?): String = when {
    s == null -> "Connecting…"
    !s.hasMetadata -> "Fetching metadata · ${s.peers} peers · ${s.dhtNodes} DHT nodes"
    else -> "↓ ${formatBytes(s.downloadRate.toLong())}/s · ↑ ${formatBytes(s.uploadRate.toLong())}/s · " +
        "${s.peers} peers (${s.seeds} seeds)"
}

/**
 * Plays [file] and queues the other files of the same kind (all audio or all video) in
 * natural order, so audiobook chapters continue automatically.
 */
fun playFile(
    player: Player,
    hash: String,
    torrentName: String,
    files: List<TorrentFile>,
    file: TorrentFile,
    startMs: Long,
) {
    val playlist = when {
        Media.isAudio(file.name) -> files.filter { Media.isAudio(it.name) }
        Media.isVideo(file.name) -> files.filter { Media.isVideo(it.name) }
        else -> listOf(file)
    }
    val items = playlist.map { f ->
        val url = StreamServer.url(hash, f)
        val fileTitle = f.name.substringBeforeLast('.')
        val meta = MediaMetadata.Builder().setDisplayTitle(fileTitle)
        // M4B files carry their own title / author / cover: don't override them.
        // For other files (e.g. one MP3 per chapter) the file name is the best title.
        if (Media.ext(f.name) != "m4b") meta.setTitle(fileTitle)
        MediaItem.Builder()
            .setMediaId(PlaybackService.mediaId(hash, f.index))
            .setUri(url)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(Uri.parse(url)).build())
            .setMediaMetadata(meta.build())
            .build()
    }
    player.setMediaItems(items, playlist.indexOf(file).coerceAtLeast(0), startMs)
    player.prepare()
    player.play()
}

/** Hands the stream URL to another app (VLC, MX Player…) for formats ExoPlayer can't play. */
fun openExternal(context: Context, hash: String, file: TorrentFile) {
    val url = StreamServer.url(hash, file)
    KeepAliveService.start(context, file.name)
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(Uri.parse(url), Media.mime(file.name))
        .putExtra("title", file.name)
    try {
        context.startActivity(Intent.createChooser(intent, "Open with"))
    } catch (e: Exception) {
        Toast.makeText(context, "No app found to open this file", Toast.LENGTH_LONG).show()
    }
}
