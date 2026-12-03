@file:OptIn(ExperimentalMaterial3Api::class)

package com.magnetstreamer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// ====================================================================== player actions

@Composable
private fun ActionButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 8.dp),
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Speed · Sleep · Bookmark · Audio · Chapters, under the player controls. */
@Composable
fun PlayerActions(
    vm: MainViewModel,
    book: Book,
    player: Player,
    ui: PlayerUi,
    segmentEndMs: Long,
    hasChapters: Boolean,
    segments: Int,
    onChapters: () -> Unit,
) {
    var speedMenu by remember { mutableStateOf(false) }
    var sleepMenu by remember { mutableStateOf(false) }
    var audioMenu by remember { mutableStateOf(false) }
    var bookmarkAt by remember { mutableStateOf<Pair<Int, Long>?>(null) }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            ActionButton(AppIcons.Speed, speedLabel(ui.speed)) { speedMenu = true }
            DropdownMenu(expanded = speedMenu, onDismissRequest = { speedMenu = false }) {
                listOf(0.75f, 0.9f, 1f, 1.1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f).forEach { s ->
                    DropdownMenuItem(
                        text = { Text((if (s == ui.speed) "✓ " else "") + speedLabel(s)) },
                        onClick = { player.setPlaybackSpeed(s); speedMenu = false },
                    )
                }
                Text(
                    "Remembered for this book",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            val remaining = SleepTimer.remainingMs()
            val label = when {
                SleepTimer.endOfChapter -> "End of ch."
                remaining > 0 -> formatDuration(remaining)
                else -> "Sleep"
            }
            ActionButton(AppIcons.Timer, label) { sleepMenu = true }
            DropdownMenu(expanded = sleepMenu, onDismissRequest = { sleepMenu = false }) {
                DropdownMenuItem(text = { Text("Off") }, onClick = { SleepTimer.cancel(); sleepMenu = false })
                DropdownMenuItem(
                    text = { Text(if (hasChapters) "End of chapter" else if (segments > 1) "End of part" else "End of book") },
                    onClick = {
                        ui.mediaId?.let { SleepTimer.setEndOfChapter(it, segmentEndMs) }
                        sleepMenu = false
                    },
                )
                listOf(5, 10, 15, 30, 45, 60, 90).forEach { m ->
                    DropdownMenuItem(text = { Text("$m minutes") }, onClick = { SleepTimer.set(m); sleepMenu = false })
                }
                Text(
                    "Shake the phone to add 5 minutes",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            ActionButton(AppIcons.Bookmark, "Bookmark") {
                val file = PlaybackService.parseMediaId(ui.mediaId)?.second
                if (file != null) bookmarkAt = file to ui.positionMs
            }
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            ActionButton(AppIcons.Equalizer, "Audio") { audioMenu = true }
            DropdownMenu(expanded = audioMenu, onDismissRequest = { audioMenu = false }) {
                DropdownMenuItem(
                    text = { Text((if (vm.skipSilence) "✓ " else "") + "Skip silence") },
                    onClick = { vm.changeSkipSilence(!vm.skipSilence) },
                )
                HorizontalDivider()
                listOf(0 to "No volume boost", 300 to "Boost +3 dB", 600 to "Boost +6 dB", 900 to "Boost +9 dB").forEach { (mb, text) ->
                    DropdownMenuItem(
                        text = { Text((if (vm.volumeBoost == mb) "✓ " else "") + text) },
                        onClick = { vm.changeVolumeBoost(mb); audioMenu = false },
                    )
                }
            }
        }
        if (segments > 1) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                ActionButton(AppIcons.Chapters, if (hasChapters) "Chapters" else "Parts", onChapters)
            }
        }
    }

    bookmarkAt?.let { (file, pos) ->
        var note by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { bookmarkAt = null },
            title = { Text("Bookmark at ${formatDuration(pos)}") },
            text = {
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Note (optional)") },
                    minLines = 2,
                )
            },
            confirmButton = {
                TextButton(onClick = { vm.addBookmark(book, file, pos, note); bookmarkAt = null }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { bookmarkAt = null }) { Text("Cancel") } },
        )
    }
}

/** Bookmarks section of the book page. */
fun LazyListScope.bookmarkItems(vm: MainViewModel, book: Book, player: Player?) {
    val list = vm.bookmarksOf(book)
    if (list.isEmpty()) return
    item(key = "bookmarks-title") { SectionTitle("Bookmarks") }
    items(list, key = { "bm-" + it.id }) { b ->
        val part = if (book.files.size > 1) " · part ${book.fileIndices.indexOf(b.fileIndex) + 1}" else ""
        ListItem(
            leadingContent = { Icon(AppIcons.Bookmark, null, tint = MaterialTheme.colorScheme.primary) },
            headlineContent = { Text(b.note.ifBlank { "Bookmark" }, maxLines = 3, overflow = TextOverflow.Ellipsis) },
            supportingContent = { Text(formatDuration(b.positionMs) + part) },
            trailingContent = {
                IconButton(onClick = { vm.deleteBookmark(b.id) }) { Icon(Icons.Default.Delete, "Delete bookmark") }
            },
            modifier = Modifier.clickable { vm.play(player, book, b.fileIndex, b.positionMs) }.padding(horizontal = 8.dp),
        )
    }
}

// ====================================================================== downloads

@Composable
fun DownloadsScreen(vm: MainViewModel, player: Player?, ui: PlayerUi, nowBook: Book?) {
    val queue = vm.downloadQueue()
    val firstActive = queue.firstOrNull { vm.downloaded(it) < 0.999f && !vm.isPaused(it) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Downloads") },
                navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        bottomBar = { MiniPlayer(vm, player, ui, nowBook) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                ListItem(
                    headlineContent = { Text("Download on Wi-Fi only") },
                    supportingContent = {
                        Text(
                            if (!vm.downloadsAllowed) "On mobile data: downloads wait until you're back on Wi-Fi."
                            else "Downloads pause automatically on mobile data.",
                        )
                    },
                    trailingContent = { Switch(checked = vm.wifiOnlyDownloads, onCheckedChange = { vm.changeWifiOnlyDownloads(it) }) },
                    modifier = Modifier.clickable { vm.changeWifiOnlyDownloads(!vm.wifiOnlyDownloads) },
                )
            }
            if (queue.isEmpty()) {
                item {
                    Text(
                        "No downloads yet. Open a book and tap Download to keep it for offline listening.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            } else {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp)) {
                        Text(
                            "${booksLabel(queue.size)} · ${formatBytes(vm.storage.downloads)}",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { vm.setAllPaused(true) }) { Text("Pause all") }
                        TextButton(onClick = { vm.setAllPaused(false) }) { Text("Resume all") }
                    }
                }
                items(queue, key = { it.id }) { b ->
                    val done = vm.downloaded(b)
                    val paused = vm.isPaused(b)
                    val pct = "${(done * 100).toInt()}%"
                    val status = when {
                        done >= 0.999f -> "Downloaded · ${formatBytes(b.size)}"
                        paused -> "Paused · $pct"
                        !vm.downloadsAllowed -> "Waiting for Wi-Fi · $pct"
                        b == firstActive -> "Downloading · $pct" +
                            (vm.snapshot?.downloadRate?.takeIf { it > 0 }?.let { " · ${formatBytes(it.toLong())}/s" } ?: "")
                        else -> "Queued · $pct"
                    }
                    ListItem(
                        leadingContent = { BookCover(vm, b, Modifier.size(52.dp), corner = 6.dp) },
                        headlineContent = { Text(vm.titleOf(b), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            Column {
                                Text(status, style = MaterialTheme.typography.bodySmall)
                                if (done < 0.999f) {
                                    LinearProgressIndicator(progress = { done }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                                }
                            }
                        },
                        trailingContent = {
                            Row {
                                if (done < 0.999f) {
                                    IconButton(onClick = { vm.setPaused(b, !paused) }) {
                                        Icon(if (paused) AppIcons.Play else AppIcons.Pause, if (paused) "Resume" else "Pause")
                                    }
                                }
                                IconButton(onClick = { vm.toggleOffline(b) }) { Icon(Icons.Default.Delete, "Remove download") }
                            }
                        },
                        modifier = Modifier.clickable { vm.navigate(Screen.BookDetail(b.id)) },
                    )
                }
            }
        }
    }
}

// ====================================================================== stats

private fun hoursMinutes(seconds: Long): String {
    val m = seconds / 60
    return when {
        m >= 60 -> "${m / 60} h ${m % 60} min"
        else -> "$m min"
    }
}

@Composable
private fun StatCard(label: String, value: String, modifier: Modifier) {
    Card(modifier) {
        Column(Modifier.padding(12.dp)) {
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun StatsScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val days = remember { Prefs.listeningByDay(context) }
    val finished = remember(vm.hash, vm.statuses) { vm.hash?.let { Prefs.finishedTimes(context, it) } ?: emptyMap() }
    val today = LocalDate.now()
    fun secondsOn(d: LocalDate) = days[d.toString()] ?: 0L
    val week = (0..6L).sumOf { secondsOn(today.minusDays(it)) }
    val total = days.values.sum()
    val last14 = (13L downTo 0L).map { today.minusDays(it) }
    val max = maxOf(1L, last14.maxOf { secondsOn(it) })
    var streak = 0
    var d = if (secondsOn(today) > 0) today else today.minusDays(1)
    while (secondsOn(d) > 0) { streak++; d = d.minusDays(1) }
    val zone = ZoneId.systemDefault()
    val monthStart = today.withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val dateFormat = DateTimeFormatter.ofPattern("d MMM")

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Listening stats") },
                navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatCard("Today", hoursMinutes(secondsOn(today)), Modifier.weight(1f))
                    StatCard("Last 7 days", hoursMinutes(week), Modifier.weight(1f))
                    StatCard("All time", hoursMinutes(total), Modifier.weight(1f))
                }
            }
            item {
                Text("Last 14 days", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 24.dp, bottom = 8.dp))
                Row(
                    Modifier.fillMaxWidth().height(140.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    last14.forEach { day ->
                        Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                            val fraction = secondsOn(day).toFloat() / max
                            Box(
                                Modifier.fillMaxWidth().height((110 * fraction).dp.coerceAtLeast(2.dp))
                                    .background(
                                        if (day == today) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                                        RoundedCornerShape(3.dp),
                                    ),
                            )
                            Text("${day.dayOfMonth}", style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
            item {
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatCard("Day streak", "$streak", Modifier.weight(1f))
                    StatCard("Books finished", "${finished.size}", Modifier.weight(1f))
                    StatCard("This month", "${finished.values.count { it >= monthStart }}", Modifier.weight(1f))
                }
            }
            val recent = finished.entries.sortedByDescending { it.value }.take(10)
                .mapNotNull { (id, time) -> vm.book(id)?.let { it to time } }
            if (recent.isNotEmpty()) {
                item { Text("Recently finished", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 24.dp)) }
                items(recent, key = { it.first.id }) { (book, time) ->
                    ListItem(
                        leadingContent = { BookCover(vm, book, Modifier.size(44.dp), corner = 6.dp) },
                        headlineContent = { Text(vm.titleOf(book), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(Instant.ofEpochMilli(time).atZone(zone).toLocalDate().format(dateFormat)) },
                        modifier = Modifier.clickable { vm.navigate(Screen.BookDetail(book.id)) },
                    )
                }
            }
        }
    }
}

// ====================================================================== author page

@Composable
fun AuthorScreen(vm: MainViewModel, name: String, player: Player?, ui: PlayerUi, nowBook: Book?) {
    val books = vm.booksBy(name)
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            booksLabel(books.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
        bottomBar = { MiniPlayer(vm, player, ui, nowBook) },
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 104.dp),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(padding).fillMaxSize(),
        ) {
            items(books, key = { it.id }) { book ->
                BookTile(vm, book) { vm.navigate(Screen.BookDetail(book.id)) }
            }
        }
    }
}
