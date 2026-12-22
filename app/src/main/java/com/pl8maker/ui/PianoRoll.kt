package com.pl8maker.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pl8maker.ProjectViewModel
import com.pl8maker.Snap
import com.pl8maker.model.DRUM_BASE_NOTE
import com.pl8maker.model.DrumRack
import com.pl8maker.model.Note
import com.pl8maker.model.Sampler
import com.pl8maker.model.SamplerMode
import com.pl8maker.model.isBlackKey
import com.pl8maker.model.noteName
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/** One row of the piano roll: a pitch, and what to call it. */
private data class Lane(val pitch: Int, val label: String, val dark: Boolean)

/**
 * Full-screen note editor for a pattern clip.
 * Tap empty space to add a note, tap a note to delete it, drag a note to move
 * it, drag its right end to change its length. The bottom lane sets velocity.
 */
@Composable
fun PianoRoll(vm: ProjectViewModel) {
    val clip = vm.project.clips.firstOrNull { it.id == vm.editingClipId && it.isPattern }
    if (clip == null) {
        if (vm.editingClipId != null) LaunchedEffect(Unit) { vm.editingClipId = null }
        return
    }
    val channel = vm.project.channel(clip.channelId) ?: return
    val notes = clip.notes.orEmpty()
    val close = { vm.editingClipId = null; vm.recording = false }

    // Rows: drum pads and slices get their names; otherwise the full keyboard.
    val lanes: List<Lane> = when (val inst = channel.instrument) {
        is DrumRack -> inst.pads.mapIndexed { i, p -> Lane(DRUM_BASE_NOTE + i, p.name.ifEmpty { "Pad ${i + 1}" }, false) }.reversed()
        else -> if (inst is Sampler && inst.mode == SamplerMode.Slices) {
            List(max(1, inst.slices.size)) { Lane(DRUM_BASE_NOTE + it, "Slice ${it + 1}", false) }.reversed()
        } else {
            (127 downTo 0).map { Lane(it, noteName(it), isBlackKey(it)) }
        }
    }
    // Notes outside the rows (e.g. after switching instrument) are still shown, in a spare row.
    val rowOf = lanes.withIndex().associate { (i, l) -> l.pitch to i }

    var grid by remember { mutableStateOf(Snap.Sixteenth) }
    var beatDp by remember { mutableStateOf(56f) }
    val density = LocalDensity.current
    val rowH = with(density) { 26.dp.toPx() }
    val beatW = with(density) { beatDp.dp.toPx() }
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()

    // Start scrolled to the notes, or to the sampler's root / middle C.
    LaunchedEffect(clip.id, lanes.size) {
        val focus = notes.maxByOrNull { it.pitch }?.pitch
            ?: (channel.instrument as? Sampler)?.takeIf { it.mode != SamplerMode.Slices }?.rootNote
            ?: lanes.first().pitch
        val row = rowOf[focus] ?: 0
        vScroll.scrollTo((row * rowH - rowH * 3).roundToInt().coerceAtLeast(0))
    }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Pl8Colors.background).windowInsetsPadding(WindowInsets.systemBars)) {
            // ---- Top bar ----
            Row(
                Modifier.fillMaxWidth().background(Pl8Colors.surface).padding(horizontal = 6.dp, vertical = 4.dp)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = close) { Icon(Icons.Default.Close, "Close", tint = Pl8Colors.text) }
                Text("${channel.name} pattern", fontWeight = FontWeight.Bold, color = Pl8Colors.text, maxLines = 1)
                Spacer(Modifier.width(10.dp))
                IconButton(onClick = { if (vm.playing) vm.togglePlay() else vm.loopClip(clip) }) {
                    Icon(if (vm.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (vm.playing) "Pause" else "Loop this pattern", tint = Pl8Colors.accent)
                }
                IconButton(onClick = { vm.recording = !vm.recording }) {
                    Icon(Icons.Default.FiberManualRecord, "Record notes you play", tint = if (vm.recording) Pl8Colors.meterHigh else Pl8Colors.textDim)
                }
                Spacer(Modifier.width(6.dp))
                val bar = vm.project.beatsPerBar.toDouble()
                listOf(1, 2, 4, 8).forEach { bars ->
                    Pill("$bars bar${if (bars > 1) "s" else ""}", selected = abs(clip.lengthBeats - bars * bar) < 1e-6) {
                        vm.setPatternLength(clip.id, bars * bar)
                    }
                    Spacer(Modifier.width(4.dp))
                }
                Spacer(Modifier.width(6.dp))
                listOf(Snap.Sixteenth, Snap.Eighth, Snap.Beat).forEach { s ->
                    Pill("Grid ${s.label}", selected = grid == s) { grid = s }
                    Spacer(Modifier.width(4.dp))
                }
                Pill("−") { beatDp = (beatDp / 1.4f).coerceAtLeast(20f) }
                Spacer(Modifier.width(4.dp))
                Pill("+") { beatDp = (beatDp * 1.4f).coerceAtMost(200f) }
            }
            if (vm.recording) {
                Text(
                    "Recording: press Play, then play keys or a MIDI keyboard. Notes snap to the grid.",
                    fontSize = 11.sp, color = Pl8Colors.meterHigh, modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                )
            }

            // ---- Keys + grid ----
            Row(Modifier.weight(1f).fillMaxWidth().verticalScroll(vScroll)) {
                LaneLabels(vm, clip.channelId, lanes, rowH)
                Box(Modifier.weight(1f).horizontalScroll(hScroll)) {
                    NoteGrid(vm, clip.id, clip.channelId, clip.startBeat, clip.lengthBeats, notes, lanes, rowOf, rowH, beatW, grid.beats)
                }
            }

            // ---- Velocity ----
            Row(Modifier.fillMaxWidth().height(64.dp).background(Pl8Colors.surface)) {
                Box(Modifier.width(LabelWidth).fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Velocity", fontSize = 10.sp, color = Pl8Colors.textDim)
                }
                VelocityLane(vm, clip.id, clip.lengthBeats, notes, beatW, hScroll, Modifier.weight(1f).fillMaxSize())
            }
        }
    }
}

private val LabelWidth = 64.dp

/** Row names down the left; tap one to hear it. */
@Composable
private fun LaneLabels(vm: ProjectViewModel, channelId: Int, lanes: List<Lane>, rowH: Float) {
    val density = LocalDensity.current
    Column(Modifier.width(LabelWidth)) {
        lanes.forEach { lane ->
            Box(
                Modifier.fillMaxWidth().height(with(density) { rowH.toDp() })
                    .background(if (lane.dark) Color(0xFF1B1D22) else Pl8Colors.surfaceHigh)
                    .pointerInput(lane.pitch) {
                        awaitEachGesture {
                            awaitFirstDown()
                            vm.playNote(channelId, lane.pitch, 0.85f)
                            waitForUpOrCancellation()
                            vm.releaseNote(channelId, lane.pitch)
                        }
                    }
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    lane.label, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (lane.label.startsWith("C") && !lane.label.startsWith("C#")) Pl8Colors.text else Pl8Colors.textDim,
                )
            }
        }
    }
}

@Composable
private fun NoteGrid(
    vm: ProjectViewModel,
    clipId: Int,
    channelId: Int,
    clipStart: Double,
    lengthBeats: Double,
    notes: List<Note>,
    lanes: List<Lane>,
    rowOf: Map<Int, Int>,
    rowH: Float,
    beatW: Float,
    gridBeats: Double,
) {
    val density = LocalDensity.current
    val notesNow by rememberUpdatedState(notes)
    val gridNow by rememberUpdatedState(gridBeats)
    val lastLength = remember { mutableStateOf(gridBeats) }
    val widthPx = (lengthBeats * beatW).toFloat()
    val accent = Pl8Colors.accent
    val beatsPerBar = vm.project.beatsPerBar

    Canvas(
        Modifier
            .width(with(density) { widthPx.toDp() })
            .height(with(density) { (lanes.size * rowH).toDp() })
            .pointerInput(clipId, lanes, beatW) {
                fun snapDown(b: Double) = floor(b / gridNow) * gridNow
                fun noteRect(n: Note): Pair<Offset, Size>? {
                    val row = rowOf[n.pitch] ?: return null
                    return Offset((n.start * beatW).toFloat(), row * rowH) to Size((n.length * beatW).toFloat(), rowH)
                }
                fun hit(o: Offset): Int = notesNow.indexOfLast { n ->
                    val (p, s) = noteRect(n) ?: return@indexOfLast false
                    o.x >= p.x && o.x <= p.x + s.width && o.y >= p.y && o.y <= p.y + s.height
                }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val index = hit(down.position)
                    if (index < 0) {
                        // Empty space: a tap adds a note; a drag scrolls (handled by the scroll containers).
                        val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                        val row = (up.position.y / rowH).toInt()
                        val lane = lanes.getOrNull(row) ?: return@awaitEachGesture
                        val start = snapDown(up.position.x / beatW.toDouble()).coerceIn(0.0, lengthBeats - gridNow)
                        val len = lastLength.value.coerceAtMost(lengthBeats - start)
                        vm.editNotes(clipId) { it + Note(lane.pitch, start, len) }
                        vm.playNote(channelId, lane.pitch, 0.8f)
                        vm.releaseNote(channelId, lane.pitch)
                        return@awaitEachGesture
                    }
                    // On a note: drag its right end to resize, the rest to move; a tap deletes it.
                    down.consume()
                    val n0 = notesNow[index]
                    val (p, s) = noteRect(n0)!!
                    val resize = down.position.x > p.x + s.width - max(s.width * 0.3f, 0f).coerceAtMost(14.dp.toPx())
                    var moved = false
                    var total = Offset.Zero
                    val key = "note$clipId-${System.nanoTime()}"
                    var lastPitch = n0.pitch
                    while (true) {
                        val ev = awaitPointerEvent()
                        val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) break
                        total += c.positionChange()
                        if (!moved && total.getDistance() < viewConfiguration.touchSlop) continue
                        moved = true
                        c.consume()
                        if (resize) {
                            val end = (n0.start + n0.length + total.x / beatW)
                            val snapped = max(gridNow, (end / gridNow).roundToInt() * gridNow - n0.start)
                            val len = snapped.coerceAtMost(lengthBeats - n0.start)
                            lastLength.value = len
                            vm.editNotes(clipId, key) { list -> list.mapIndexed { i, it -> if (i == index) it.copy(length = len) else it } }
                        } else {
                            val start = ((n0.start + total.x / beatW) / gridNow).roundToInt() * gridNow
                            val row = ((p.y + rowH / 2 + total.y) / rowH).toInt().coerceIn(0, lanes.size - 1)
                            val pitch = lanes[row].pitch
                            val st = start.coerceIn(0.0, lengthBeats - n0.length.coerceAtMost(lengthBeats))
                            vm.editNotes(clipId, key) { list -> list.mapIndexed { i, it -> if (i == index) it.copy(start = st, pitch = pitch) else it } }
                            if (pitch != lastPitch) {
                                vm.playNote(channelId, pitch, n0.velocity)
                                vm.releaseNote(channelId, pitch)
                                lastPitch = pitch
                            }
                        }
                    }
                    if (!moved) {
                        lastLength.value = n0.length
                        vm.editNotes(clipId) { list -> list.filterIndexed { i, _ -> i != index } }
                    }
                }
            },
    ) {
        val h = size.height
        // Rows.
        lanes.forEachIndexed { i, lane ->
            drawRect(
                if (lane.dark) Color(0xFF15171B) else Pl8Colors.surface,
                Offset(0f, i * rowH), Size(size.width, rowH),
            )
            drawLine(Pl8Colors.background, Offset(0f, (i + 1) * rowH), Offset(size.width, (i + 1) * rowH), 1f)
        }
        // Grid lines: bars, beats, grid steps.
        var b = 0.0
        while (b <= lengthBeats + 1e-9) {
            val x = (b * beatW).toFloat()
            val isBar = abs(b / beatsPerBar - (b / beatsPerBar).roundToInt()) < 1e-9
            val isBeat = abs(b - b.roundToInt()) < 1e-9
            drawLine(
                when { isBar -> Pl8Colors.textDim; isBeat -> Pl8Colors.gridBar; else -> Pl8Colors.gridBar.copy(alpha = 0.35f) },
                Offset(x, 0f), Offset(x, h), if (isBar) 2f else 1f,
            )
            b += gridBeats
        }
        // Notes: brighter when louder.
        notes.forEach { n ->
            val row = rowOf[n.pitch] ?: return@forEach
            val x = (n.start * beatW).toFloat()
            val w = max(4f, (n.length * beatW).toFloat() - 1f)
            drawRoundRect(accent.copy(alpha = 0.35f + 0.65f * n.velocity), Offset(x, row * rowH + 2), Size(w, rowH - 4), CornerRadius(4f))
            drawRect(Color.Black.copy(alpha = 0.35f), Offset(x + w - 4.dp.toPx(), row * rowH + 4), Size(2.dp.toPx(), rowH - 8))
        }
        // Playhead, while this pattern is playing.
        val pos = vm.positionBeats - clipStart
        if (vm.playing && pos >= 0) {
            val inClip = pos % lengthBeats
            val x = (inClip * beatW).toFloat()
            drawLine(Color.White, Offset(x, 0f), Offset(x, h), 2f)
        }
    }
}

/** Bars for each note's velocity; drag up and down across them to change it. */
@Composable
private fun VelocityLane(
    vm: ProjectViewModel,
    clipId: Int,
    lengthBeats: Double,
    notes: List<Note>,
    beatW: Float,
    hScroll: ScrollState,
    modifier: Modifier,
) {
    val notesNow by rememberUpdatedState(notes)
    val accent = Pl8Colors.accent
    Canvas(
        modifier.pointerInput(clipId, beatW) {
            awaitEachGesture {
                val down = awaitFirstDown()
                val key = "vel$clipId-${System.nanoTime()}"
                var pos = down.position
                while (true) {
                    val beat = (pos.x + hScroll.value) / beatW
                    val vel = (1f - pos.y / size.height).coerceIn(0.05f, 1f)
                    // Every note under the finger (chords move together).
                    val starts = notesNow.filter { beat >= it.start && beat <= it.start + max(it.length, 0.25) }.map { it.start }.toSet()
                    if (starts.isNotEmpty()) {
                        vm.editNotes(clipId, key) { list -> list.map { if (it.start in starts) it.copy(velocity = vel) else it } }
                    }
                    val ev = awaitPointerEvent()
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (!c.pressed) break
                    c.consume()
                    pos = c.position
                }
            }
        },
    ) {
        val off = hScroll.value.toFloat()
        drawLine(Pl8Colors.gridBar, Offset(0f, size.height - 1), Offset(size.width, size.height - 1), 1f)
        notes.forEach { n ->
            val x = (n.start * beatW).toFloat() - off
            if (x < -10 || x > size.width) return@forEach
            val top = size.height * (1 - n.velocity)
            drawLine(accent, Offset(x + 3, size.height), Offset(x + 3, top), 4f)
            drawCircle(accent, 4f, Offset(x + 3, top))
        }
        if ((lengthBeats * beatW).toFloat() - off < size.width) {
            drawRect(Color.Black.copy(alpha = 0.3f), Offset((lengthBeats * beatW).toFloat() - off, 0f), Size(size.width, size.height))
        }
    }
}
