package org.abs.app.ui

import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.abs.app.graph
import org.abs.app.playback.NowPlaying
import org.abs.model.*

private fun java(model: String?): Any? = model?.let { if (it.contains("://")) it else java.io.File(it) }

@Composable
private fun haptic(): () -> Unit {
    val view = LocalView.current
    val level = LocalContext.current.graph.settings.flow.collectAsState().value.haptics
    return {
        when (level) {
            Haptics.OFF -> Unit
            Haptics.LIGHT -> view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            Haptics.MEDIUM -> view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            Haptics.HEAVY -> view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }
}

@Composable
fun MiniPlayer(now: NowPlaying, onExpand: () -> Unit) {
    val player = LocalContext.current.graph.player
    val buzz = haptic()
    Surface(tonalElevation = 6.dp, shadowElevation = 8.dp, shape = RoundedCornerShape(20.dp), modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp).pointerInput(Unit) { detectVerticalDragGestures { _, dy -> if (dy < -12) onExpand() } }) {
        Column {
            LinearProgressIndicator({ if (now.durationMs > 0) now.positionMs.toFloat() / now.durationMs else 0f }, Modifier.fillMaxWidth())
            Row(Modifier.clickable(onClick = onExpand).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ArtCover(java(now.coverModel), "", Modifier.size(52.dp), Modifier.zoomBounds("player-art", 12, androidx.compose.ui.layout.ContentScale.Crop), corner = 8.dp)
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Text(now.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(now.error ?: now.author, maxLines = 1, style = MaterialTheme.typography.bodySmall)
                }
                IconButton({ buzz(); player.jumpBack() }) { JumpIcon(false) }
                IconButton({ buzz(); player.toggle() }) { Icon(if (now.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (now.playing) "Pause" else "Play") }
                IconButton({ buzz(); player.jumpForward() }) { JumpIcon(true) }
            }
        }
    }
}

@Composable
fun FullPlayer(now: NowPlaying, nav: Nav, onCollapse: () -> Unit) {
    val context = LocalContext.current
    val graph = context.graph
    val player = graph.player
    val settings by graph.settings.flow.collectAsState()
    val buzz = haptic()
    var locked by remember { mutableStateOf(context.getSharedPreferences("player", 0).getBoolean("locked", false)) }
    var sheet by remember { mutableStateOf<String?>(null) }
    var tint by remember(now.coverModel) { mutableStateOf<Color?>(null) }
    val loader = LocalImages.current
    LaunchedEffect(now.coverModel) {
        val request = coil3.request.ImageRequest.Builder(context).data(java(now.coverModel)).size(200).build()
        val image = (loader?.execute(request) as? coil3.request.SuccessResult)?.image ?: return@LaunchedEffect
        val bitmap = (image as? coil3.BitmapImage)?.bitmap?.copy(android.graphics.Bitmap.Config.ARGB_8888, false) ?: return@LaunchedEffect
        tint = androidx.palette.graphics.Palette.from(bitmap).generate().getDominantColor(0).takeIf { it != 0 }?.let { Color(it) }
    }
    BackHandler(onBack = onCollapse)

    val timeline = remember(now.chapters, now.durationMs) { BookTimeline(listOf(now.durationMs / 1000.0), now.chapters) }
    val chapter = timeline.chapterIndexAt(now.positionMs)?.let { now.chapters[it] }
    val chapterMode = settings.chapterTrack && chapter != null
    val startMs = if (chapterMode) (chapter!!.start * 1000).toLong() else 0
    val endMs = if (chapterMode) (chapter!!.end * 1000).toLong() else now.durationMs
    val divisor = if (settings.scaleTimeBySpeed) now.speed else 1f
    var dragging by remember { mutableStateOf<Float?>(null) }

    val background = tint?.copy(alpha = 0.45f) ?: MaterialTheme.colorScheme.surfaceVariant
    // The player follows the finger down; let go far or fast enough and it closes, otherwise it springs back.
    var pulled by remember { mutableFloatStateOf(0f) }
    var height by remember { mutableIntStateOf(1) }
    val drag = androidx.compose.foundation.gestures.rememberDraggableState { pulled = (pulled + it).coerceAtLeast(0f) }
    Surface(Modifier.fillMaxSize().onSizeChanged { height = it.height }.graphicsLayer { translationY = pulled }
        .draggable(drag, Orientation.Vertical, enabled = !locked, onDragStopped = { velocity ->
            if (pulled > height / 4 || velocity > 1500) onCollapse()
            else androidx.compose.animation.core.animate(pulled, 0f, velocity) { value, _ -> pulled = value.coerceAtLeast(0f) }
        })) {
        Column(
            Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(background, MaterialTheme.colorScheme.surface))).systemBarsPadding().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onCollapse) { Icon(Icons.Filled.KeyboardArrowDown, L("Collapse player")) }
                Text(now.method.label, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                if (now.syncFailed) Icon(Icons.Filled.SyncProblem, "Progress sync failed", tint = MaterialTheme.colorScheme.error)
                CastButton()
                IconButton({ locked = !locked; context.getSharedPreferences("player", 0).edit().putBoolean("locked", locked).apply() }) {
                    Icon(if (locked) Icons.Filled.Lock else Icons.Filled.LockOpen, if (locked) "Unlock player" else "Lock player")
                }
                IconButton({ sheet = "sound" }, enabled = !locked) { Icon(Icons.Filled.GraphicEq, L("Equalizer and enhancer")) }
                IconButton({ sheet = "settings" }, enabled = !locked) { Icon(Icons.Filled.Tune, L("Player settings")) }
            }
            val art: @Composable (Modifier) -> Unit = { m ->
                ArtCover(java(now.coverModel), now.title, m.fillMaxWidth().padding(8.dp),
                    Modifier.zoomBounds("player-art", 20, androidx.compose.ui.layout.ContentScale.Crop).shadow(16.dp, RoundedCornerShape(20.dp)), corner = 20.dp)
            }
            val controls: @Composable ColumnScope.() -> Unit = {
                Text(now.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp).clickable(enabled = !locked) { onCollapse(); nav.go("item/${now.itemId}") })
                Text(chapter?.title ?: now.author, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                now.error?.let { Text("Playback error: $it", color = MaterialTheme.colorScheme.error) }

                val small = MaterialTheme.typography.labelMedium
                // The bar that is not being dragged: the whole book beside a chapter slider, or the reverse.
                if (chapter != null) {
                    val otherStart = if (chapterMode) 0L else (chapter.start * 1000).toLong()
                    val otherEnd = if (chapterMode) now.durationMs else (chapter.end * 1000).toLong()
                    val otherSpan = (otherEnd - otherStart).coerceAtLeast(1)
                    val done = (now.positionMs - otherStart).coerceIn(0, otherSpan)
                    Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f))) {
                            Box(Modifier.fillMaxWidth(done.toFloat() / otherSpan).fillMaxHeight().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)))
                        }
                        Row(Modifier.fillMaxWidth().padding(top = 4.dp), Arrangement.SpaceBetween) {
                            Text(formatClock((done / divisor).toLong()), style = small)
                            Text("${L(if (chapterMode) "Book" else "Chapter")} ${done * 100 / otherSpan}%", style = small, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("-" + formatClock(((otherSpan - done) / divisor).toLong()), style = small)
                        }
                    }
                }

                val span = (endMs - startMs).coerceAtLeast(1)
                val fraction = dragging ?: ((now.positionMs - startMs).toFloat() / span).coerceIn(0f, 1f)
                Slider(fraction, { dragging = it }, Modifier.padding(top = 4.dp), enabled = !locked, onValueChangeFinished = {
                    dragging?.let { player.seekTo(startMs + (it * span).toLong()) }; dragging = null
                })
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Text(formatClock(((fraction * span) / divisor).toLong()), style = small)
                    if (chapter != null) Text(L(if (chapterMode) "Chapter" else "Book"), style = small, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("-" + formatClock(((1 - fraction) * span / divisor).toLong()), style = small)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton({ buzz(); player.previousChapter() }, enabled = !locked && now.chapters.isNotEmpty()) { Icon(Icons.Filled.SkipPrevious, L("Previous chapter")) }
                    IconButton({ buzz(); player.jumpBack() }, enabled = !locked) { JumpIcon(false) }
                    FilledIconButton({ buzz(); player.toggle() }, Modifier.size(72.dp), enabled = !locked) {
                        if (now.buffering) CircularProgressIndicator(color = MaterialTheme.colorScheme.onPrimary)
                        else Icon(if (now.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (now.playing) "Pause" else "Play", Modifier.size(40.dp))
                    }
                    IconButton({ buzz(); player.jumpForward() }, enabled = !locked) { JumpIcon(true) }
                    IconButton({ buzz(); player.nextChapter() }, enabled = !locked && now.chapters.isNotEmpty()) { Icon(Icons.Filled.SkipNext, L("Next chapter")) }
                }
                @OptIn(ExperimentalLayoutApi::class) FlowRow(Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)).padding(4.dp), Arrangement.SpaceEvenly, itemVerticalAlignment = Alignment.CenterVertically) {
                    TextButton({ sheet = "speed" }, enabled = !locked) { Text("${now.speed}×") }
                    IconButton({ sheet = "chapters" }, enabled = !locked && now.chapters.isNotEmpty()) { Icon(Icons.Filled.List, L("Chapters")) }
                    IconButton({ sheet = "bookmarks" }, enabled = !locked) { Icon(Icons.Filled.Bookmark, L("Bookmarks")) }
                    IconButton({ sheet = "queue" }, enabled = !locked) { Icon(Icons.Filled.QueueMusic, L("Play queue")) }
                    TextButton({ sheet = "sleep" }, enabled = !locked) {
                        Icon(Icons.Filled.Bedtime, L("Sleep timer"))
                        if (now.sleepRemainingSec > 0) Text(formatClock(now.sleepRemainingSec * 1000L))
                    }
                    IconButton({ player.stop(); onCollapse() }, enabled = !locked) { Icon(Icons.Filled.Close, L("Close player")) }
                }
            }
            // Sideways there is no height for a cover above the controls, so they sit beside it.
            if (LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }) {
                Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(0.8f).fillMaxHeight(), Alignment.Center) { art(Modifier.fillMaxHeight()) }
                    Column(Modifier.weight(1.2f).verticalScroll(rememberScrollState()).padding(start = 16.dp), horizontalAlignment = Alignment.CenterHorizontally, content = controls)
                }
            } else {
                art(Modifier.weight(1f))
                controls()
            }
        }
    }

    val dismiss = { sheet = null }
    when (sheet) {
        "speed" -> Sheet("Playback speed", dismiss) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ player.setSpeed(now.speed - settings.speedStep) }) { Icon(Icons.Filled.Remove, L("Slower")) }
                Text("%.2f×".format(now.speed), style = MaterialTheme.typography.headlineSmall)
                IconButton({ player.setSpeed(now.speed + settings.speedStep) }) { Icon(Icons.Filled.Add, L("Faster")) }
            }
            Slider(now.speed, { player.setSpeed(it) }, valueRange = 0.5f..3f)
            Row { listOf(0.8f, 1f, 1.25f, 1.5f, 2f).forEach { s -> TextButton({ player.setSpeed(s) }, Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) { Text("$s", maxLines = 1) } } }
        }
        "chapters" -> Sheet("Chapters", dismiss) {
            val current = timeline.chapterIndexAt(now.positionMs)
            LazyColumn(Modifier.height(420.dp), androidx.compose.foundation.lazy.rememberLazyListState((current ?: 0).coerceAtLeast(0))) {
                itemsIndexed(now.chapters) { i, c ->
                    Row2((if (i == current) "▶ " else "") + c.title, formatClock((c.start * 1000 / divisor).toLong())) { player.seekTo((c.start * 1000).toLong()); dismiss() }
                }
            }
        }
        "bookmarks" -> Bookmarks(now, dismiss)
        "sleep" -> Sheet("Sleep timer", dismiss) {
            if (now.sleepRemainingSec > 0) {
                Text("${formatClock(now.sleepRemainingSec * 1000L)}${if (now.sleepIsChapter) " (end of chapter)" else ""}", style = MaterialTheme.typography.headlineMedium)
                Row {
                    TextButton({ player.adjustSleep(-300_000) }) { Text("-5 min") }
                    TextButton({ player.adjustSleep(300_000) }) { Text("+5 min") }
                    TextButton({ player.cancelSleep(); dismiss() }) { Text(tr("ButtonCancel", "Cancel")) }
                }
            }
            var custom by remember { mutableStateOf("") }
            listOf(listOf(5, 10, 15, 30), listOf(45, 60, 90, 120)).forEach { row ->
                @OptIn(ExperimentalLayoutApi::class) FlowRow { row.forEach { m -> TextButton({ player.startSleep(m * 60_000L); dismiss() }) { Text("$m min") } } }
            }
            if (now.chapters.isNotEmpty()) TextButton({ player.startSleep(0); dismiss() }) { Text(tr("LabelEndOfChapter", "End of chapter")) }
            OutlinedTextField(custom, { custom = it.filter(Char::isDigit).take(4) }, label = { Text(L("Custom minutes")) }, singleLine = true, trailingIcon = {
                IconButton({ custom.toLongOrNull()?.takeIf { it > 0 }?.let { player.startSleep(it * 60_000); dismiss() } }) { Icon(Icons.Filled.Check, L("Start")) }
            })
        }
        "sound" -> Sheet("Sound", dismiss) { SoundControls() }
        "queue" -> Sheet("Play queue", dismiss) { org.abs.app.ui.web.QueueList() }
        "settings" -> Sheet("Player settings", dismiss) {
          // Scrolls: podcast options make this taller than a small phone.
          Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
            Text("Volume ${(settings.volume * 100).toInt()}%")
            Slider(settings.volume, { v -> graph.settings.update { it.copy(volume = v) }; player.applyVolume() })
            Toggle("Auto-play next in series or podcast", settings.autoPlayNext) { v -> graph.settings.update { it.copy(autoPlayNext = v) } }
            Stepper("Speed step (hundredths)", Math.round(settings.speedStep * 100), 1, 1..25) { v -> graph.settings.update { it.copy(speedStep = v / 100f) } }
            Stepper("Jump back (s)", settings.jumpBackSec, 5, 5..60) { v -> graph.settings.update { it.copy(jumpBackSec = v) } }
            Stepper("Jump forward (s)", settings.jumpForwardSec, 5, 5..60) { v -> graph.settings.update { it.copy(jumpForwardSec = v) } }
            Toggle("Chapter track", settings.chapterTrack) { v -> graph.settings.update { it.copy(chapterTrack = v) } }
            Toggle("Scale elapsed time by speed", settings.scaleTimeBySpeed) { v -> graph.settings.update { it.copy(scaleTimeBySpeed = v) } }
            Toggle("Remember speed per book", settings.perBookSpeed) { v -> graph.settings.update { it.copy(perBookSpeed = v) } }
            Toggle("Skip silence", settings.skipSilence) { v -> graph.settings.update { it.copy(skipSilence = v) }; player.applyAudioEffects() }
            Toggle("Volume boost", settings.volumeBoost) { v -> graph.settings.update { it.copy(volumeBoost = v) }; player.applyAudioEffects() }
            if (now.episodeId != null) {
                val skips = settings.podcastSkips[now.itemId] ?: PodcastSkips()
                fun set(next: PodcastSkips) = graph.settings.update { it.copy(podcastSkips = it.podcastSkips + (now.itemId to next)) }
                Stepper("Skip intro (s)", skips.introSec, 5, 0..600) { set(skips.copy(introSec = it)) }
                Stepper("Skip outro (s)", skips.outroSec, 5, 0..600) { set(skips.copy(outroSec = it)) }
                Stepper("Jump back (s)", skips.jumpBackSec ?: settings.jumpBackSec, 5, 5..60) { set(skips.copy(jumpBackSec = it)) }
                Stepper("Jump forward (s) for this podcast", skips.jumpForwardSec ?: settings.jumpForwardSec, 5, 5..60) { set(skips.copy(jumpForwardSec = it)) }
            }
          }
        }
    }
}

@Composable
fun SoundControls() {
    val graph = LocalContext.current.graph
    val s by graph.settings.flow.collectAsState()
    Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
        Text(L("Equalizer"), style = MaterialTheme.typography.titleMedium)
        @OptIn(ExperimentalLayoutApi::class) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EqPreset.entries.forEach { p -> FilterChip(s.eqPreset == p, { graph.settings.update { it.copy(eqPreset = p) } }, { Text(p.label, maxLines = 1) }) }
        }
        if (s.eqPreset == EqPreset.CUSTOM) EQ_BANDS.forEachIndexed { i, f ->
            val gain = s.eqCustom.getOrElse(i) { 0f }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (f >= 1000) "${f / 1000} kHz" else "${f.toInt()} Hz", Modifier.width(72.dp))
                Slider(gain, { v -> graph.settings.update { st -> st.copy(eqCustom = EQ_BANDS.indices.map { j -> if (j == i) Math.round(v).toFloat() else st.eqCustom.getOrElse(j) { 0f } }) } },
                    Modifier.weight(1f), valueRange = -12f..12f)
                Text("${gain.toInt()} dB", Modifier.width(52.dp))
            }
        }
        Text(L("Audio enhancer"), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
        @OptIn(ExperimentalLayoutApi::class) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EnhancerLevel.entries.forEach { l -> FilterChip(s.enhancer == l, { graph.settings.update { it.copy(enhancer = l) } }, { Text(l.label, maxLines = 1) }) }
        }
        if (s.enhancer != EnhancerLevel.OFF) {
            Text(L("Method"), style = MaterialTheme.typography.titleSmall)
            @OptIn(ExperimentalLayoutApi::class) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                EnhancerMethod.entries.forEach { m -> FilterChip(s.enhancerMethod == m, { graph.settings.update { it.copy(enhancerMethod = m) } }, { Text(m.label) }) }
            }
        }
        Text(L("Spectral copies the upper spectrum into the missing highs; Smooth generates them continuously. Low-rate files are also upsampled from the next book opened. It estimates detail; it cannot restore it."),
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun Sheet(title: String, onDismiss: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    @OptIn(ExperimentalMaterial3Api::class)
    // Fully expanded: a half-open sheet leaves its lower controls behind the navigation bar.
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        // Keep controls above the system navigation bar, where taps would go to Home or Back.
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp)) { Text(L(title), style = MaterialTheme.typography.titleLarge); body() }
    }
}

@Composable
fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(L(label), Modifier.weight(1f)); Switch(value, onChange)
    }

@Composable
fun Stepper(label: String, value: Int, step: Int, range: IntRange, onChange: (Int) -> Unit) =
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(L(label), Modifier.weight(1f))
        IconButton({ onChange((value - step).coerceIn(range)) }) { Icon(Icons.Filled.Remove, L("Decrease {0}", L(label))) }
        Text("$value")
        IconButton({ onChange((value + step).coerceIn(range)) }) { Icon(Icons.Filled.Add, L("Increase {0}", L(label))) }
    }

@Composable
private fun Bookmarks(now: NowPlaying, onDismiss: () -> Unit) {
    val graph = LocalContext.current.graph
    val repo = graph.session()?.repo ?: return
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    val me by load(version) { repo.me() }
    var editing by remember { mutableStateOf<Bookmark?>(null) }
    var creating by remember { mutableStateOf<Int?>(null) }
    fun run(block: suspend () -> Unit) = scope.launch { try { block(); version++ } catch (e: Exception) { message.value = e.message } }
    Sheet("Bookmarks", onDismiss) {
        TextButton({ creating = (now.positionMs / 1000).toInt() }) { Text("Bookmark ${formatClock(now.positionMs)}") }
        Box(Modifier.height(360.dp)) {
            Content(me) { user ->
                val list = user.bookmarks.filter { it.libraryItemId == now.itemId }.sortedBy { it.time }
                LazyColumn { items(list) { b ->
                    Row2(b.title, formatClock((b.time * 1000).toLong()), trailing = {
                        Row {
                            IconButton({ editing = b }) { Icon(Icons.Filled.Edit, L("Rename bookmark")) }
                            IconButton({ run { repo.api.deleteBookmark(now.itemId, b.time.toInt()) } }) { Icon(Icons.Filled.Delete, L("Delete bookmark")) }
                        }
                    }) { graph.player.seekTo((b.time * 1000).toLong()); onDismiss() }
                } }
            }
        }
    }
    creating?.let { at -> TextPrompt("New bookmark", formatClock(at * 1000L), { creating = null }) { run { repo.api.createBookmark(now.itemId, at, it) } } }
    editing?.let { b -> TextPrompt("Rename bookmark", b.title, { editing = null }) { run { repo.api.renameBookmark(now.itemId, b.time.toInt(), it) } } }
}

@Composable
private fun JumpIcon(forward: Boolean) {
    val settings by LocalContext.current.graph.settings.flow.collectAsState()
    val seconds = if (forward) settings.jumpForwardSec else settings.jumpBackSec
    Box(contentAlignment = Alignment.Center) {
        Icon(if (forward) Icons.Filled.Refresh else Icons.Filled.Replay, "Jump ${if (forward) "forward" else "back"} $seconds seconds", Modifier.size(34.dp))
        Text("$seconds", Modifier.padding(top = 3.dp), style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp))
    }
}
