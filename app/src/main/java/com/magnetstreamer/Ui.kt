@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class, ExperimentalFoundationApi::class)

package com.magnetstreamer

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Star as StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.InputChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.Player
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

// ====================================================================== player state

@Stable
class PlayerUi {
    var mediaId by mutableStateOf<String?>(null)
    var isPlaying by mutableStateOf(false)
    var buffering by mutableStateOf(false)
    var positionMs by mutableLongStateOf(0L)
    var durationMs by mutableLongStateOf(0L)
    var speed by mutableFloatStateOf(1f)
    var itemIndex by mutableIntStateOf(0)
    var itemCount by mutableIntStateOf(0)
}

@Composable
fun rememberPlayerUi(player: Player?): PlayerUi {
    val ui = remember { PlayerUi() }
    DisposableEffect(player) {
        fun update() {
            if (player == null) {
                ui.mediaId = null
                ui.itemCount = 0
                return
            }
            ui.mediaId = player.currentMediaItem?.mediaId
            ui.isPlaying = player.isPlaying
            ui.buffering = player.playbackState == Player.STATE_BUFFERING
            ui.positionMs = player.currentPosition
            ui.durationMs = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
            ui.speed = player.playbackParameters.speed
            ui.itemIndex = player.currentMediaItemIndex
            ui.itemCount = player.mediaItemCount
        }
        update()
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) = update()
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }
    LaunchedEffect(player) {
        while (true) {
            if (player != null) {
                ui.positionMs = player.currentPosition
                ui.durationMs = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
            }
            delay(500)
        }
    }
    return ui
}

private fun nowPlayingBook(vm: MainViewModel, ui: PlayerUi): Book? {
    if (!vm.booksLoaded || ui.itemCount == 0) return null
    val (h, index) = PlaybackService.parseMediaId(ui.mediaId) ?: return null
    return if (h == vm.hash) vm.bookOfFile(index) else null
}

// ====================================================================== root

@Composable
fun AppRoot(vm: MainViewModel, player: Player?) {
    val context = LocalContext.current
    val ui = rememberPlayerUi(player)
    val nowBook = nowPlayingBook(vm, ui)

    LaunchedEffect(vm.message) {
        vm.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            vm.message = null
        }
    }
    LaunchedEffect(ui.mediaId, ui.isPlaying) { vm.refreshPositions() }
    BackHandler(enabled = vm.stack.size > 1) { vm.back() }

    // Covers fly between the grid, the book page, the player and the mini player.
    SharedTransitionLayout {
        CompositionLocalProvider(LocalSharedTransition provides this) {
            AnimatedContent(
                targetState = vm.screen,
                transitionSpec = { screenTransition(initialState, targetState, vm.navigatedForward) },
                label = "screen",
            ) { screen ->
                CompositionLocalProvider(LocalScreenAnimation provides this) {
                    ScreenContent(vm, screen, player, ui, nowBook)
                }
            }
        }
    }
}

/** Player slides up and back down; other screens slide a little sideways while fading. */
private fun screenTransition(from: Screen, to: Screen, forward: Boolean): ContentTransform {
    val (enter, exit) = when {
        to is Screen.Player ->
            (slideInVertically(tween(380)) { it / 3 } + fadeIn(tween(260))) to fadeOut(tween(220))
        from is Screen.Player ->
            fadeIn(tween(260)) to (slideOutVertically(tween(340)) { it / 3 } + fadeOut(tween(260)))
        forward ->
            (slideInHorizontally(tween(320)) { it / 6 } + fadeIn(tween(320))) to fadeOut(tween(200))
        else ->
            fadeIn(tween(320)) to (slideOutHorizontally(tween(320)) { it / 6 } + fadeOut(tween(220)))
    }
    // The screen coming in sits on top, except when going back (the old one slides away on top).
    val z = if (forward || to is Screen.Player) 1f else -1f
    return ContentTransform(enter, exit, z, SizeTransform(clip = false))
}

@Composable
private fun ScreenContent(vm: MainViewModel, screen: Screen, player: Player?, ui: PlayerUi, nowBook: Book?) {
    when (screen) {
        Screen.Libraries -> LibrariesScreen(vm, player)
        Screen.Library -> LibraryScreen(vm, player, ui, nowBook)
        is Screen.BookDetail -> {
            val book = vm.book(screen.bookId)
            if (book != null) BookScreen(vm, book, player, ui, nowBook)
            else LaunchedEffect(Unit) { vm.back() }
        }
        Screen.Settings -> SettingsScreen(vm)
        Screen.Downloads -> DownloadsScreen(vm, player, ui, nowBook)
        Screen.Stats -> StatsScreen(vm)
        is Screen.Author -> AuthorScreen(vm, screen.name, player, ui, nowBook)
        Screen.Player -> {
            if (nowBook != null && player != null) PlayerScreen(vm, nowBook, player, ui)
            else LaunchedEffect(Unit) { vm.back() }
        }
    }
}

private val LocalSharedTransition = compositionLocalOf<SharedTransitionScope?> { null }
private val LocalScreenAnimation = compositionLocalOf<AnimatedVisibilityScope?> { null }

/** Shared-element key of a book's cover; the book page and the player always use it. */
internal fun coverKey(book: Book) = "cover-${book.id}"

// ====================================================================== shared pieces

@Composable
fun BookCover(vm: MainViewModel, book: Book, modifier: Modifier = Modifier, corner: Dp = 10.dp, sharedKey: String? = null) {
    val context = LocalContext.current
    val hash = vm.hash ?: return
    val shared = LocalSharedTransition.current
    val animation = LocalScreenAnimation.current
    val flying = if (sharedKey != null && shared != null && animation != null) {
        with(shared) {
            Modifier.sharedElement(
                rememberSharedContentState(sharedKey),
                animation,
                clipInOverlayDuringTransition = OverlayClip(RoundedCornerShape(corner)),
            )
        }
    } else {
        Modifier
    }
    var image by remember(hash, book.id, vm.coverVersion) { mutableStateOf(Covers.cached(hash, book.id)) }
    LaunchedEffect(hash, book.id, vm.coversOnMobile, vm.coverVersion) {
        if (image == null) image = Covers.load(context, hash, book)
    }
    val title = vm.titleOf(book)
    Box(
        modifier = flying
            .then(modifier)
            .clip(RoundedCornerShape(corner))
            .background(placeholderColor(title)),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = image
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Text(
                initials(title),
                color = Color.White.copy(alpha = 0.92f),
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(8.dp),
            )
        }
    }
}

private fun placeholderColor(title: String): Color {
    val hue = ((title.hashCode() and 0x7fffffff) % 360).toFloat()
    return Color.hsv(hue, 0.45f, 0.42f)
}

private fun initials(title: String): String =
    title.split(' ', '-', '_', '.').filter { it.isNotBlank() && it[0].isLetterOrDigit() }
        .take(2).joinToString("") { it.take(1).uppercase() }.ifEmpty { "♪" }

/** Play and pause icons morph into each other. */
@Composable
internal fun PlayPauseIcon(playing: Boolean, size: Dp) {
    AnimatedContent(
        targetState = playing,
        transitionSpec = {
            (scaleIn(tween(220), initialScale = 0.5f) + fadeIn(tween(220))) togetherWith
                (scaleOut(tween(180), targetScale = 0.5f) + fadeOut(tween(180)))
        },
        label = "playPause",
    ) { p ->
        Icon(if (p) AppIcons.Pause else AppIcons.Play, "Play/pause", Modifier.size(size))
    }
}

/** A light tap felt on buttons that control playback. */
@Composable
internal fun rememberTap(): () -> Unit {
    val view = LocalView.current
    return remember(view) { { view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); Unit } }
}

internal fun speedLabel(speed: Float) =
    String.format(Locale.US, "%.2f", speed).trimEnd('0').trimEnd('.') + "×"

@Composable
private fun IconWithLabel(icon: ImageVector, label: String, size: Dp = 32.dp) {
    Box(contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(size))
        Text(label, fontSize = 8.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 3.dp))
    }
}

/** Chapter / part the player is in, for single-file books with chapters or multi-file books. */
private class Position(
    val label: String?, // chapter or part title
    val index: Int, // chapter or part index
    val count: Int,
    val segmentStart: Long, // ms within the current file
    val segmentEnd: Long,
)

private fun positionIn(vm: MainViewModel, book: Book, ui: PlayerUi): Position {
    val chapters = if (book.files.size == 1) vm.meta[book.id]?.chapters.orEmpty() else emptyList()
    if (chapters.size > 1) {
        val i = chapters.indexOfLast { it.startMs <= ui.positionMs + 500 }.coerceAtLeast(0)
        val end = chapters.getOrNull(i + 1)?.startMs ?: ui.durationMs
        return Position(chapters[i].title, i, chapters.size, chapters[i].startMs, maxOf(end, chapters[i].startMs + 1))
    }
    if (book.files.size > 1) {
        val f = book.files.getOrNull(ui.itemIndex)
        return Position(f?.name?.substringBeforeLast('.'), ui.itemIndex, book.files.size, 0L, maxOf(ui.durationMs, 1L))
    }
    return Position(null, 0, 1, 0L, maxOf(ui.durationMs, 1L))
}

// ====================================================================== mini player

@Composable
fun MiniPlayer(vm: MainViewModel, player: Player?, ui: PlayerUi, book: Book?, coverShared: Boolean = true) {
    if (book == null || player == null) return
    val pos = positionIn(vm, book, ui)
    val tap = rememberTap()
    val swipe = with(LocalDensity.current) { 32.dp.toPx() }
    var dragged by remember { mutableFloatStateOf(0f) }
    val open = {
        vm.coverOrigin = "mini"
        vm.navigate(Screen.Player)
    }
    Surface(
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
        modifier = Modifier
            .fillMaxWidth()
            // Swipe up (or tap) to open the full player.
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { dragged += it },
                onDragStarted = { dragged = 0f },
                onDragStopped = { velocity -> if (dragged < -swipe || velocity < -900f) open() },
            )
            .clickable { open() },
    ) {
        Column(Modifier.windowInsetsPadding(WindowInsets.navigationBars)) {
            LinearProgressIndicator(
                progress = { if (ui.durationMs > 0) ui.positionMs.toFloat() / ui.durationMs else 0f },
                modifier = Modifier.fillMaxWidth().height(2.dp),
            )
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                BookCover(
                    vm, book, Modifier.size(48.dp), corner = 6.dp,
                    sharedKey = if (coverShared && vm.coverOrigin == "mini") coverKey(book) else null,
                )
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(vm.titleOf(book), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        pos.label ?: vm.authorOf(book) ?: formatDuration(ui.positionMs),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = { tap(); player.seekBack() }) { IconWithLabel(AppIcons.Replay, "30", 26.dp) }
                IconButton(onClick = { tap(); if (ui.isPlaying) player.pause() else player.play() }) {
                    if (ui.buffering && ui.isPlaying.not()) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    else PlayPauseIcon(ui.isPlaying, 30.dp)
                }
            }
        }
    }
}

// ====================================================================== libraries

@Composable
fun LibrariesScreen(vm: MainViewModel, player: Player?) {
    var input by rememberSaveable { mutableStateOf("") }
    var confirmRemove by remember { mutableStateOf<LibraryRef?>(null) }
    val clipboard = LocalClipboardManager.current

    Scaffold(topBar = { TopAppBar(title = { Text("Libraries") }) }) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
            item {
                Text("Open an audiobook library", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Paste the magnet link of a torrent with audiobooks. Books stream as you listen; " +
                        "download the ones you want offline.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("Magnet link") },
                    placeholder = { Text("magnet:?xt=urn:btih:…") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
                    OutlinedButton(onClick = {
                        val text = clipboard.getText()?.text.orEmpty().trim()
                        if (text.isNotEmpty()) input = text
                    }) { Text("Paste") }
                    Button(onClick = { vm.openLibrary(input) }, enabled = input.isNotBlank()) { Text("Open") }
                }
            }
            if (vm.libraries.isNotEmpty()) {
                item {
                    Text(
                        "Your libraries",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 28.dp, bottom = 4.dp),
                    )
                }
                items(vm.libraries, key = { it.hash }) { ref ->
                    ListItem(
                        leadingContent = { Icon(AppIcons.Library, null) },
                        headlineContent = { Text(ref.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            Text(
                                listOfNotNull(
                                    "Opens at launch".takeIf { ref.hash == vm.defaultLibrary },
                                    "Open now".takeIf { ref.hash == vm.hash },
                                ).joinToString(" · ").ifEmpty { ref.hash.take(12) + "…" },
                            )
                        },
                        trailingContent = {
                            Row {
                                val isDefault = ref.hash == vm.defaultLibrary
                                IconButton(onClick = { vm.toggleDefaultLibrary(ref) }) {
                                    Icon(
                                        if (isDefault) Icons.Filled.Star else Icons.Outlined.StarOutline,
                                        if (isDefault) "Default library" else "Make default library",
                                        tint = if (isDefault) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                                    )
                                }
                                IconButton(onClick = { confirmRemove = ref }) { Icon(Icons.Default.Delete, "Remove") }
                            }
                        },
                        modifier = Modifier.clickable { vm.openLibrary(ref.magnet) },
                    )
                }
            }
            if (vm.libraries.isNotEmpty()) {
                item {
                    Text(
                        "★ = the library that opens when the app starts (otherwise the one used last).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
            item {
                Text(
                    "Only stream content you have the right to access.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 24.dp),
                )
            }
        }
    }

    confirmRemove?.let { ref ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text("Remove library?") },
            text = { Text("\"${ref.name}\" will be removed with its downloads, cache and listening progress.") },
            confirmButton = {
                TextButton(onClick = { vm.removeLibrary(ref, player); confirmRemove = null }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = null }) { Text("Cancel") } },
        )
    }
}

// ====================================================================== library grid

@Composable
fun LibraryScreen(vm: MainViewModel, player: Player?, ui: PlayerUi, nowBook: Book?) {
    var searching by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val visible by remember { derivedStateOf { vm.visibleBooks() } }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val removeFromContinue: (Book) -> Unit = { book ->
        vm.hideFromContinue(book)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(
                "\"${vm.titleOf(book)}\" removed from Continue listening",
                actionLabel = "Undo",
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) vm.unhideFromContinue(book)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (searching) {
                        TextField(
                            value = vm.query,
                            onValueChange = { vm.query = it },
                            placeholder = { Text("Title or author") },
                            singleLine = true,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Column {
                            Text(vm.libraryName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                libraryStatus(vm),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    if (!searching) CastButton()
                    IconButton(onClick = {
                        searching = !searching
                        if (!searching) vm.query = ""
                    }) { Icon(if (searching) Icons.Default.Close else Icons.Default.Search, "Search") }
                    Box {
                        var sortMenu by remember { mutableStateOf(false) }
                        IconButton(onClick = { sortMenu = true }) { Icon(AppIcons.Sort, "Sort") }
                        DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                            SortMode.entries.forEach { mode ->
                                DropdownMenuItem(
                                    text = { Text((if (vm.sortMode == mode) "✓ " else "") + mode.label) },
                                    onClick = { vm.changeSortMode(mode); sortMenu = false },
                                )
                            }
                        }
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Menu") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Downloads") }, onClick = { menu = false; vm.navigate(Screen.Downloads) })
                            DropdownMenuItem(text = { Text("Listening stats") }, onClick = { menu = false; vm.navigate(Screen.Stats) })
                            DropdownMenuItem(
                                text = { Text("Settings & storage") },
                                onClick = { menu = false; vm.navigate(Screen.Settings) },
                            )
                            DropdownMenuItem(text = { Text("Libraries") }, onClick = { menu = false; vm.showLibraries() })
                        }
                    }
                },
            )
        },
        bottomBar = { MiniPlayer(vm, player, ui, nowBook) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (!vm.booksLoaded) {
            LoadingLibrary(vm, Modifier.padding(padding))
            return@Scaffold
        }
        val grid = vm.libraryGrid
        val continueBooks = vm.continueListening()
        val showContinue = continueBooks.isNotEmpty() && vm.query.isBlank() && vm.shelf == Shelf.All && vm.category == null
        // A different shelf, category or search starts at the top.
        val filter = Triple(vm.shelf, vm.category, vm.query)
        LaunchedEffect(filter) {
            if (vm.gridFilter != null && vm.gridFilter != filter) grid.scrollToItem(0)
            vm.gridFilter = filter
        }
        // The grid keeps its first item in place when "Continue listening" is added above it;
        // when you are at the top, show the new row instead of leaving it hidden above.
        LaunchedEffect(showContinue) {
            if (showContinue && grid.firstVisibleItemIndex <= 1 && grid.firstVisibleItemScrollOffset == 0) grid.scrollToItem(0)
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 104.dp),
            state = grid,
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(padding).fillMaxSize(),
        ) {
            if (showContinue) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "continue") {
                    ContinueListening(vm, continueBooks, player, removeFromContinue)
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }, key = "filters") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ShelfChips(vm)
                    if (vm.categories.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item(key = "all-categories") {
                                FilterChip(
                                    selected = vm.category == null,
                                    onClick = { vm.category = null },
                                    label = { Text("All categories") },
                                )
                            }
                            items(vm.categories, key = { it.first }) { (name, count) ->
                                FilterChip(
                                    selected = vm.category == name,
                                    onClick = { vm.category = if (vm.category == name) null else name },
                                    label = { Text("$name · $count") },
                                )
                            }
                        }
                    }
                }
            }
            items(visible, key = { it.id }) { book ->
                BookTile(vm, book) { vm.navigate(Screen.BookDetail(book.id)) }
            }
            if (visible.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "empty") {
                    Text(
                        when (vm.shelf) {
                            Shelf.Downloaded -> "No downloaded books yet. Open a book and tap Download."
                            is Shelf.Status -> "No books here yet. Set a book's status on its page."
                            is Shelf.Custom -> "This list is empty. Add books from their page."
                            Shelf.All -> "No books match."
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            }
        }
    }
}

/** All · Listening · Want to read · Finished · Downloaded · user lists · + New list */
@Composable
private fun ShelfChips(vm: MainViewModel) {
    var newList by remember { mutableStateOf(false) }
    var editList by remember { mutableStateOf<BookList?>(null) }
    val shelves = buildList {
        add(Shelf.All to "All")
        BookStatus.entries.forEach { add(Shelf.Status(it) to it.label) }
        add(Shelf.Downloaded to "Downloaded")
        vm.lists.forEach { add(Shelf.Custom(it.id) to it.name) }
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(shelves, key = { it.first.toString() }) { (shelf, label) ->
            FilterChip(
                selected = vm.shelf == shelf,
                onClick = { vm.shelf = if (vm.shelf == shelf) Shelf.All else shelf },
                label = { Text("$label · ${vm.countIn(shelf)}") },
            )
        }
        item(key = "new-list") {
            AssistChip(onClick = { newList = true }, label = { Text("+ New list") })
        }
    }
    val selectedList = (vm.shelf as? Shelf.Custom)?.let { c -> vm.lists.firstOrNull { it.id == c.listId } }
    if (selectedList != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                selectedList.name,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = { editList = selectedList }) { Text("Rename") }
            TextButton(onClick = { vm.deleteList(selectedList.id) }) { Text("Delete list") }
        }
    }
    if (newList) {
        NameDialog(title = "New list", initial = "", confirm = "Create", onDismiss = { newList = false }) { name ->
            vm.createList(name)?.let { vm.shelf = Shelf.Custom(it.id) }
            newList = false
        }
    }
    editList?.let { list ->
        NameDialog(title = "Rename list", initial = list.name, confirm = "Save", onDismiss = { editList = null }) { name ->
            vm.renameList(list.id, name)
            editList = null
        }
    }
}

@Composable
private fun NameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("List name") },
                singleLine = true,
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun libraryStatus(vm: MainViewModel): String {
    val s = vm.snapshot ?: return "Connecting…"
    val books = if (vm.booksLoaded) "${booksLabel(vm.books.size)} · " else ""
    val speed = if (s.downloadRate > 0) "↓ ${formatBytes(s.downloadRate.toLong())}/s · " else ""
    return "$books$speed${s.peers} peers"
}

@Composable
private fun LoadingLibrary(vm: MainViewModel, modifier: Modifier) {
    if (vm.restoring) return // the saved list shows in a moment
    val s = vm.snapshot
    Column(
        modifier = modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator()
        Spacer(Modifier.height(20.dp))
        Text("Getting the book list from peers…", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            "The first time can take a minute or two for big libraries. After that it opens instantly, even offline." +
                (s?.let { "\n\n${it.peers} peers · ${it.dhtNodes} DHT nodes" } ?: ""),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
internal fun BookTile(vm: MainViewModel, book: Book, onClick: () -> Unit) {
    val listened = vm.listened(book)
    val offline = vm.isOffline(book)
    Column(
        Modifier.clip(RoundedCornerShape(10.dp)).clickable {
            vm.coverOrigin = "grid"
            onClick()
        },
    ) {
        Box {
            BookCover(
                vm, book, Modifier.fillMaxWidth().aspectRatio(1f),
                sharedKey = if (vm.coverOrigin == "grid") coverKey(book) else null,
            )
            if (offline) {
                val done = vm.downloaded(book)
                Box(
                    Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp)
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (done >= 0.999f) {
                        Icon(AppIcons.Downloaded, "Downloaded", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                    } else {
                        CircularProgressIndicator(progress = { done }, modifier = Modifier.size(18.dp), strokeWidth = 2.5.dp)
                    }
                }
            }
            when (vm.statusOf(book)) {
                BookStatus.FINISHED -> Text(
                    "✓ Finished",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier.align(Alignment.BottomStart).padding(6.dp)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
                BookStatus.WANT -> Box(
                    Modifier.align(Alignment.TopStart).padding(6.dp).size(24.dp)
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Icon(AppIcons.Bookmark, "Want to read", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp)) }
                else -> {}
            }
            if (listened > 0f && vm.statusOf(book) != BookStatus.FINISHED) {
                LinearProgressIndicator(
                    progress = { listened },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
                )
            }
        }
        Text(
            vm.titleOf(book),
            style = MaterialTheme.typography.labelLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp),
        )
        vm.authorOf(book)?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }
    }
}

@Composable
private fun ContinueListening(vm: MainViewModel, books: List<Book>, player: Player?, onRemove: (Book) -> Unit) {
    Column {
        Text("Continue listening", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(books, key = { it.id }) { book ->
                var menu by remember { mutableStateOf(false) }
                Column(
                    Modifier.width(132.dp).animateItem().clip(RoundedCornerShape(10.dp)).combinedClickable(
                        onClick = {
                            vm.coverOrigin = "continue"
                            vm.play(player, book)
                            vm.navigate(Screen.Player)
                        },
                        onLongClick = { menu = true },
                    ),
                ) {
                    Box {
                        BookCover(
                            vm, book, Modifier.size(132.dp),
                            sharedKey = if (vm.coverOrigin == "continue") coverKey(book) else null,
                        )
                        Box(
                            Modifier.align(Alignment.Center).size(44.dp)
                                .background(Color.Black.copy(alpha = 0.45f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) { Icon(AppIcons.Play, "Play", tint = Color.White, modifier = Modifier.size(28.dp)) }
                    }
                    LinearProgressIndicator(
                        progress = { vm.listened(book) },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp),
                    )
                    Row(verticalAlignment = Alignment.Top) {
                        Text(
                            vm.titleOf(book),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(top = 4.dp),
                        )
                        Box {
                            IconButton(onClick = { menu = true }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Default.MoreVert, "Book options", Modifier.size(18.dp))
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text("Remove from Continue listening") },
                                    leadingIcon = { Icon(Icons.Default.Close, null) },
                                    onClick = { menu = false; onRemove(book) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Mark as finished") },
                                    leadingIcon = { Icon(AppIcons.Downloaded, null) },
                                    onClick = { menu = false; vm.setStatus(book, BookStatus.FINISHED) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Book details") },
                                    leadingIcon = { Icon(AppIcons.Library, null) },
                                    onClick = {
                                        menu = false
                                        vm.coverOrigin = "continue"
                                        vm.navigate(Screen.BookDetail(book.id))
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

// ====================================================================== book page

@Composable
fun BookScreen(vm: MainViewModel, book: Book, player: Player?, ui: PlayerUi, nowBook: Book?) {
    LaunchedEffect(book.id) { vm.loadBookMeta(book) }
    val meta = vm.meta[book.id]
    val isMp4 = Media.ext(book.files.first().name) in Media.mp4Family
    val playingThis = nowBook?.id == book.id
    val resume = vm.resumePoint(book)
    val offline = vm.isOffline(book)
    val downloaded = vm.downloaded(book)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
            )
        },
        bottomBar = { MiniPlayer(vm, player, ui, nowBook, coverShared = nowBook?.id != book.id) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    BookCover(
                        vm, book, Modifier.widthIn(max = 260.dp).fillMaxWidth(0.7f).aspectRatio(1f), corner = 14.dp,
                        sharedKey = coverKey(book),
                    )
                    Spacer(Modifier.height(20.dp))
                    book.category?.let {
                        Text(
                            it.uppercase(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 4.dp).clickable {
                                vm.category = it
                                vm.back()
                            },
                        )
                    }
                    Text(vm.titleOf(book), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    vm.authorOf(book)?.let { author ->
                        Text(
                            author,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.clickable { vm.navigate(Screen.Author(author)) },
                        )
                    }
                    val facts = listOfNotNull(
                        meta?.durationMs?.takeIf { it > 0 }?.let { durationText(it) },
                        formatBytes(book.size),
                        meta?.chapters?.size?.takeIf { it > 1 }?.let { "$it chapters" },
                        book.files.size.takeIf { it > 1 }?.let { "$it parts" },
                    )
                    Text(
                        facts.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }

            item {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 20.dp),
                ) {
                    Button(
                        onClick = {
                            if (playingThis && player != null) {
                                if (!ui.isPlaying) player.play()
                            } else vm.play(player, book)
                            vm.navigate(Screen.Player)
                        },
                        modifier = Modifier.weight(1f).height(52.dp),
                    ) {
                        Icon(AppIcons.Play, null)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            when {
                                playingThis -> "Now playing"
                                resume != null -> "Resume"
                                else -> "Play"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(onClick = { vm.toggleOffline(book) }, modifier = Modifier.weight(1f).height(52.dp)) {
                        when {
                            offline && downloaded >= 0.999f -> {
                                Icon(AppIcons.Downloaded, null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(6.dp))
                                Text("Downloaded", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            offline -> {
                                CircularProgressIndicator(progress = { downloaded }, modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "${(downloaded * 100).toInt()}%" + when {
                                        vm.isPaused(book) -> " · paused"
                                        !vm.downloadsAllowed -> " · Wi-Fi"
                                        else -> ""
                                    },
                                    maxLines = 1,
                                )
                            }
                            else -> {
                                Icon(AppIcons.Download, null)
                                Spacer(Modifier.width(6.dp))
                                Text("Download", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                if (resume != null && !playingThis) {
                    Text(
                        "Stopped at ${formatDuration(resume.positionMs)}" +
                            (if (book.files.size > 1) " in part ${book.fileIndices.indexOf(resume.fileIndex) + 1}" else ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                }
                BookStatusAndLists(vm, book)
                if (offline && downloaded < 0.999f) {
                    Text(
                        when {
                            vm.isPaused(book) -> "Download paused. Resume it in Downloads."
                            !vm.downloadsAllowed -> "Waiting for Wi-Fi to download (change this in Downloads)."
                            else -> "Downloading for offline listening… tap again to cancel."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                    )
                }
            }

            bookmarkItems(vm, book, player)

            val chapters = meta?.chapters.orEmpty()
            when {
                book.files.size > 1 -> {
                    item { SectionTitle("Parts") }
                    itemsIndexed(book.files, key = { _, f -> f.index }) { i, f ->
                        val current = playingThis && ui.itemIndex == i
                        ChapterRow(i + 1, f.name.substringBeforeLast('.'), formatBytes(f.size), current) {
                            vm.play(player, book, fileIndex = f.index, positionMs = 0L)
                        }
                    }
                }
                chapters.size > 1 -> {
                    item { SectionTitle("Chapters") }
                    val currentChapter = if (playingThis) chapters.indexOfLast { it.startMs <= ui.positionMs + 500 } else -1
                    itemsIndexed(chapters) { i, c ->
                        ChapterRow(i + 1, c.title, chapterLength(chapters, i, meta?.durationMs ?: 0L), i == currentChapter) {
                            vm.play(player, book, fileIndex = book.files.first().index, positionMs = c.startMs)
                        }
                    }
                }
                isMp4 && meta == null -> item {
                    Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("Reading chapters…", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

/** How long chapter [i] lasts (until the next chapter, or the end of the book). */
internal fun chapterLength(chapters: List<Chapter>, i: Int, totalMs: Long): String {
    val end = chapters.getOrNull(i + 1)?.startMs ?: totalMs
    val length = end - chapters[i].startMs
    return if (length > 0) formatDuration(length) else ""
}

/** Want to read / Listening / Finished, and the user's lists this book is on. */
@Composable
private fun BookStatusAndLists(vm: MainViewModel, book: Book) {
    var addToList by remember { mutableStateOf(false) }
    val status = vm.statusOf(book)
    Column(Modifier.padding(horizontal = 24.dp)) {
        // Sized to their labels (equal widths cut them off on narrow phones); scrolls if needed.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            BookStatus.entries.forEach { s ->
                FilterChip(
                    selected = status == s,
                    onClick = { vm.setStatus(book, if (status == s) null else s) },
                    label = { Text(s.label, maxLines = 1) },
                )
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            items(vm.listsWith(book), key = { it.id }) { list ->
                InputChip(
                    selected = true,
                    onClick = { vm.shelf = Shelf.Custom(list.id); vm.back() },
                    label = { Text(list.name) },
                )
            }
            item(key = "add") {
                AssistChip(onClick = { addToList = true }, label = { Text("+ Add to list") })
            }
        }
    }
    if (addToList) {
        var newName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addToList = false },
            title = { Text("Lists") },
            text = {
                Column {
                    vm.lists.forEach { list ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clickable { vm.toggleInList(list.id, book) },
                        ) {
                            Checkbox(checked = book.id in list.books, onCheckedChange = { vm.toggleInList(list.id, book) })
                            Text(list.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                        OutlinedTextField(
                            value = newName,
                            onValueChange = { newName = it },
                            label = { Text("New list") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { vm.createList(newName, book); newName = "" },
                            enabled = newName.isNotBlank(),
                        ) { Text("Create") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { addToList = false }) { Text("Done") } },
        )
    }
}

private fun durationText(ms: Long): String {
    val m = ms / 60_000
    return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
}

@Composable
internal fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
}

@Composable
private fun ChapterRow(number: Int, title: String, trailing: String, current: Boolean, onClick: () -> Unit) {
    ListItem(
        leadingContent = {
            Text(
                if (current) "▶" else "$number",
                style = MaterialTheme.typography.bodyMedium,
                color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(28.dp),
            )
        },
        headlineContent = {
            Text(
                title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                fontWeight = if (current) FontWeight.Bold else null,
                color = if (current) MaterialTheme.colorScheme.primary else Color.Unspecified,
            )
        },
        trailingContent = { Text(trailing, style = MaterialTheme.typography.bodySmall) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 8.dp),
    )
}

// ====================================================================== full player

@Composable
fun PlayerScreen(vm: MainViewModel, book: Book, player: Player, ui: PlayerUi) {
    LaunchedEffect(book.id) { vm.loadBookMeta(book) }
    val pos = positionIn(vm, book, ui)
    val chapters = if (book.files.size == 1) vm.meta[book.id]?.chapters.orEmpty() else emptyList()
    var showChapters by remember { mutableStateOf(false) }
    val closeDistance = with(LocalDensity.current) { 120.dp.toPx() }
    var dragY by remember { mutableFloatStateOf(0f) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "Now playing",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(AppIcons.ExpandMore, "Close") } },
                actions = {
                    CastButton()
                    TextButton(onClick = { vm.navigate(Screen.BookDetail(book.id)) }) { Text("Book") }
                },
            )
        },
        // Pull the player down to close it.
        modifier = Modifier
            .offset { IntOffset(0, dragY.roundToInt()) }
            .draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState { dragY = (dragY + it).coerceAtLeast(0f) },
                onDragStopped = { velocity ->
                    if (dragY > closeDistance || velocity > 2500f) vm.back()
                    else animate(dragY, 0f, animationSpec = tween(220)) { v, _ -> dragY = v }
                },
            ),
    ) { padding ->
        BoxWithConstraints(Modifier.padding(padding).fillMaxSize()) {
            val wide = maxWidth > maxHeight && maxWidth >= 520.dp
            val cramped = !wide && maxHeight < 440.dp
            val cover: @Composable (Modifier) -> Unit = { m ->
                BookCover(vm, book, m, corner = 18.dp, sharedKey = coverKey(book))
            }
            val details: @Composable () -> Unit = {
                PlayerDetails(vm, book, player, ui, pos, chapters) { showChapters = true }
            }
            when {
                // Landscape / tablets: cover on the left, everything else on the right.
                wide -> Row(
                    Modifier.fillMaxSize().padding(horizontal = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(28.dp),
                ) {
                    Box(Modifier.weight(0.42f).fillMaxHeight().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                        cover(Modifier.sizeIn(maxWidth = 440.dp, maxHeight = 440.dp).aspectRatio(1f, matchHeightConstraintsFirst = true))
                    }
                    BoxWithConstraints(Modifier.weight(0.58f).fillMaxHeight()) {
                        Column(
                            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) { details() }
                    }
                }
                // Very short screens: small cover, and the page scrolls.
                cramped -> Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    cover(Modifier.padding(vertical = 8.dp).size(120.dp))
                    details()
                    Spacer(Modifier.height(16.dp))
                }
                // Phones: the cover takes whatever room the controls leave, so nothing is cut off.
                else -> Column(
                    Modifier.fillMaxSize().padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                        cover(Modifier.sizeIn(maxWidth = 380.dp, maxHeight = 380.dp).aspectRatio(1f))
                    }
                    details()
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }

    if (showChapters) {
        ModalBottomSheet(onDismissRequest = { showChapters = false }) {
            LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
                if (chapters.size > 1) {
                    itemsIndexed(chapters) { i, c ->
                        ChapterRow(i + 1, c.title, chapterLength(chapters, i, vm.meta[book.id]?.durationMs?.takeIf { it > 0 } ?: ui.durationMs), i == pos.index) {
                            player.seekTo(c.startMs)
                            player.play()
                            showChapters = false
                        }
                    }
                } else {
                    itemsIndexed(book.files) { i, f ->
                        ChapterRow(i + 1, f.name.substringBeforeLast('.'), formatBytes(f.size), i == pos.index) {
                            player.seekTo(i, 0L)
                            player.play()
                            showChapters = false
                        }
                    }
                }
            }
        }
    }
}

/** Title, chapter, seek bar, controls and actions of the full player. */
@Composable
private fun PlayerDetails(
    vm: MainViewModel,
    book: Book,
    player: Player,
    ui: PlayerUi,
    pos: Position,
    chapters: List<Chapter>,
    onChapters: () -> Unit,
) {
    val tap = rememberTap()
    var dragging by remember { mutableStateOf<Float?>(null) }

    fun previous() {
        tap()
        when {
            chapters.size > 1 -> {
                val restart = ui.positionMs - pos.segmentStart > 3_000 || pos.index == 0
                player.seekTo(if (restart) pos.segmentStart else chapters[pos.index - 1].startMs)
            }
            else -> player.seekToPrevious()
        }
    }

    fun next() {
        tap()
        when {
            chapters.size > 1 -> chapters.getOrNull(pos.index + 1)?.let { player.seekTo(it.startMs) }
            else -> player.seekToNext()
        }
    }

    Text(
        vm.titleOf(book),
        style = MaterialTheme.typography.titleLarge,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    Cast.deviceName(LocalContext.current)?.let { device ->
        Text(
            "Casting to $device",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 2.dp),
        )
    }
    // The chapter name slides when it changes.
    AnimatedContent(
        targetState = listOfNotNull(pos.label, vm.authorOf(book).takeIf { pos.label == null }).joinToString(" · "),
        transitionSpec = {
            (slideInVertically(tween(250)) { it / 2 } + fadeIn(tween(250))) togetherWith
                (slideOutVertically(tween(200)) { -it / 2 } + fadeOut(tween(200)))
        },
        label = "chapter",
    ) { line ->
        Text(
            line,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
    }

    Spacer(Modifier.height(12.dp))
    val segmentLength = (pos.segmentEnd - pos.segmentStart).toFloat()
    val inSegment = (ui.positionMs - pos.segmentStart).coerceIn(0L, pos.segmentEnd - pos.segmentStart).toFloat()
    Slider(
        value = dragging ?: inSegment,
        onValueChange = { dragging = it },
        onValueChangeFinished = {
            dragging?.let { player.seekTo(pos.segmentStart + it.toLong()) }
            dragging = null
        },
        valueRange = 0f..maxOf(segmentLength, 1f),
    )
    Row(Modifier.fillMaxWidth()) {
        Text(formatDuration((dragging ?: inSegment).toLong()), style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.weight(1f))
        if (pos.count > 1) {
            Text(
                "${if (chapters.size > 1) "Chapter" else "Part"} ${pos.index + 1} of ${pos.count}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
        }
        Text(
            "-" + formatDuration(((segmentLength - (dragging ?: inSegment)) / maxOf(ui.speed, 0.1f)).toLong()),
            style = MaterialTheme.typography.labelSmall,
        )
    }
    // With chapters the bar shows one chapter; say how much of the whole book is left too.
    if (chapters.size > 1 && ui.durationMs > 0) {
        val left = ((ui.durationMs - ui.positionMs).coerceAtLeast(0L) / maxOf(ui.speed, 0.1f)).toLong()
        Text(
            "${(ui.positionMs * 100 / ui.durationMs).coerceIn(0L, 100L)}% of the book · ${durationText(left)} left",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
    }

    Spacer(Modifier.height(10.dp))
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { previous() }, modifier = Modifier.size(52.dp)) { Icon(AppIcons.SkipPrevious, "Previous", Modifier.size(32.dp)) }
        IconButton(onClick = { tap(); player.seekBack() }, modifier = Modifier.size(56.dp)) { IconWithLabel(AppIcons.Replay, "30", 38.dp) }
        FilledIconButton(
            onClick = { tap(); if (ui.isPlaying) player.pause() else player.play() },
            modifier = Modifier.size(76.dp),
            colors = IconButtonDefaults.filledIconButtonColors(),
        ) {
            if (ui.buffering && !ui.isPlaying) {
                CircularProgressIndicator(Modifier.size(32.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 3.dp)
            } else {
                PlayPauseIcon(ui.isPlaying, 42.dp)
            }
        }
        IconButton(onClick = { tap(); player.seekForward() }, modifier = Modifier.size(56.dp)) { IconWithLabel(AppIcons.Forward, "30", 38.dp) }
        IconButton(onClick = { next() }, modifier = Modifier.size(52.dp)) { Icon(AppIcons.SkipNext, "Next", Modifier.size(32.dp)) }
    }
    if (ui.buffering) {
        Text(
            "Buffering… ${vm.snapshot?.let { "↓ ${formatBytes(it.downloadRate.toLong())}/s · ${it.peers} peers" } ?: ""}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    Spacer(Modifier.height(10.dp))
    PlayerActions(
        vm = vm,
        book = book,
        player = player,
        ui = ui,
        segmentEndMs = pos.segmentEnd,
        hasChapters = chapters.size > 1,
        segments = pos.count,
        onChapters = onChapters,
    )
}

// ====================================================================== settings & storage

@Composable
fun SettingsScreen(vm: MainViewModel) {
    LaunchedEffect(Unit) { vm.refreshStorage() }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    val st = vm.storage

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings & storage") },
                navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item { SectionTitle("Storage · ${vm.libraryName}") }
            item {
                StorageRow(
                    title = "Downloaded books",
                    detail = "${formatBytes(st.downloads)} · ${booksLabel(vm.countIn(Shelf.Downloaded))} kept for offline listening",
                    action = "Remove all",
                    enabled = vm.offline.isNotEmpty(),
                ) { confirm = "Remove all downloaded books? They can still be streamed." to { vm.removeAllDownloads() } }
            }
            item {
                StorageRow(
                    title = "Stream cache",
                    detail = "${formatBytes(st.streamCache)} · audio fetched while listening (cleared automatically above ${cacheLimitLabel(vm.cacheLimitMb)})",
                    action = "Clear",
                    enabled = st.streamCache > 0,
                ) { confirm = "Clear the stream cache? Downloaded books and covers are kept." to { vm.clearCache() } }
            }
            item {
                StorageRow(
                    title = "Covers",
                    detail = "${formatBytes(st.covers)} · ${st.coverCount} saved covers",
                    action = "Clear",
                    enabled = st.coverCount > 0,
                ) { confirm = "Clear saved covers? They are downloaded again as you browse." to { vm.clearCovers() } }
            }
            item {
                var limitMenu by remember { mutableStateOf(false) }
                Box {
                    ListItem(
                        headlineContent = { Text("Stream cache limit") },
                        supportingContent = { Text("Above this, streamed audio is cleaned up when the app starts") },
                        trailingContent = { Text(cacheLimitLabel(vm.cacheLimitMb), color = MaterialTheme.colorScheme.primary) },
                        modifier = Modifier.clickable { limitMenu = true },
                    )
                    DropdownMenu(expanded = limitMenu, onDismissRequest = { limitMenu = false }) {
                        listOf(500, 1024, 2048, 5120, 10240).forEach { mb ->
                            DropdownMenuItem(
                                text = { Text((if (vm.cacheLimitMb == mb) "✓ " else "") + cacheLimitLabel(mb)) },
                                onClick = { vm.changeCacheLimit(mb); limitMenu = false },
                            )
                        }
                    }
                }
            }
            item { SectionTitle("Playback") }
            item {
                ListItem(
                    headlineContent = { Text("Smart rewind") },
                    supportingContent = { Text("After a pause, go back a little: 3 s after 10 s, up to 30 s after an hour") },
                    trailingContent = { Switch(checked = vm.smartRewind, onCheckedChange = { vm.changeSmartRewind(it) }) },
                    modifier = Modifier.clickable { vm.changeSmartRewind(!vm.smartRewind) },
                )
            }
            item {
                ListItem(
                    headlineContent = { Text("Skip silence") },
                    supportingContent = { Text("Shortens pauses in the narration") },
                    trailingContent = { Switch(checked = vm.skipSilence, onCheckedChange = { vm.changeSkipSilence(it) }) },
                    modifier = Modifier.clickable { vm.changeSkipSilence(!vm.skipSilence) },
                )
            }
            item { SectionTitle("Downloads") }
            item {
                ListItem(
                    headlineContent = { Text("Download on Wi-Fi only") },
                    supportingContent = { Text("Downloads pause on mobile data and continue on Wi-Fi") },
                    trailingContent = { Switch(checked = vm.wifiOnlyDownloads, onCheckedChange = { vm.changeWifiOnlyDownloads(it) }) },
                    modifier = Modifier.clickable { vm.changeWifiOnlyDownloads(!vm.wifiOnlyDownloads) },
                )
            }
            item {
                ListItem(
                    headlineContent = { Text("Manage downloads") },
                    supportingContent = { Text("Queue, pause and resume") },
                    modifier = Modifier.clickable { vm.navigate(Screen.Downloads) },
                )
            }
            item { SectionTitle("Covers") }
            item {
                ListItem(
                    headlineContent = { Text("Load covers on mobile data") },
                    supportingContent = {
                        Text("Each cover downloads a whole torrent piece (up to several MB). Off: covers load on Wi-Fi only.")
                    },
                    trailingContent = { Switch(checked = vm.coversOnMobile, onCheckedChange = { vm.changeCoversOnMobile(it) }) },
                    modifier = Modifier.clickable { vm.changeCoversOnMobile(!vm.coversOnMobile) },
                )
            }
            item { SectionTitle("Backup") }
            item { BackupRows(vm) { text, action -> confirm = text to action } }
            item { SectionTitle("Library") }
            item {
                ListItem(
                    headlineContent = { Text("Listening stats") },
                    modifier = Modifier.clickable { vm.navigate(Screen.Stats) },
                )
            }
            item {
                ListItem(
                    headlineContent = { Text("Switch or add a library") },
                    supportingContent = { Text("Open another magnet link") },
                    modifier = Modifier.clickable { vm.showLibraries() },
                )
            }
        }
    }

    confirm?.let { (text, action) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            text = { Text(text) },
            confirmButton = { TextButton(onClick = { action(); confirm = null }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun StorageRow(title: String, detail: String, action: String, enabled: Boolean, onAction: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(detail) },
        trailingContent = { OutlinedButton(onClick = onAction, enabled = enabled) { Text(action) } },
    )
}

private fun cacheLimitLabel(mb: Int) = if (mb >= 1024) "${mb / 1024} GB" else "$mb MB"

/** Back up / restore progress, statuses, lists, bookmarks and settings to a file. */
@Composable
private fun BackupRows(vm: MainViewModel, confirm: (String, () -> Unit) -> Unit) {
    val context = LocalContext.current
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val ok = runCatching {
            context.contentResolver.openOutputStream(uri)?.use { it.write(vm.exportBackup().toByteArray()) } != null
        }.getOrDefault(false)
        vm.message = if (ok) "Backup saved" else "Couldn't save the backup"
    }
    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()
        if (text == null) vm.message = "Couldn't read that file" else vm.importBackup(text)
    }
    Column {
        ListItem(
            headlineContent = { Text("Back up to a file") },
            supportingContent = { Text("Progress, statuses, lists, bookmarks, stats and settings (not the audio)") },
            modifier = Modifier.clickable {
                saveLauncher.launch("magnet-streamer-backup-${java.time.LocalDate.now()}.json")
            },
        )
        ListItem(
            headlineContent = { Text("Restore from a file") },
            supportingContent = { Text("Replaces what's on this phone") },
            modifier = Modifier.clickable {
                confirm("Restore a backup? It replaces your current progress, lists and settings.") {
                    openLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                }
            },
        )
    }
}
