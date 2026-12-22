package com.pl8maker.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pl8maker.ProjectViewModel
import com.pl8maker.model.Channel
import com.pl8maker.model.DRUM_BASE_NOTE
import com.pl8maker.model.DrumRack
import com.pl8maker.model.Sampler
import com.pl8maker.model.SamplerMode
import com.pl8maker.model.SliceBy
import com.pl8maker.model.isBlackKey
import com.pl8maker.model.noteName
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The selected channel's instrument: a Sampler (one sound across the keys, or
 * chopped into slices) or a Drum Rack (16 pads), with keys or pads to play.
 */
@Composable
fun InstrumentPanel(vm: ProjectViewModel, modifier: Modifier = Modifier) {
    val channel = vm.project.channel(vm.selectedChannelId)
    Column(modifier.background(Pl8Colors.background).verticalScroll(rememberScrollState()).padding(10.dp)) {
        when {
            channel == null || channel.isMaster -> InstHint("Select a channel (not Master) to give it an instrument.")
            channel.instrument == null -> ChooseInstrument(vm, channel)
            channel.instrument is Sampler -> SamplerEditor(vm, channel, channel.instrument)
            channel.instrument is DrumRack -> DrumRackEditor(vm, channel, channel.instrument)
        }
    }
}

@Composable
private fun InstHint(text: String) = Text(text, fontSize = 12.sp, color = Pl8Colors.textDim)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChooseInstrument(vm: ProjectViewModel, channel: Channel) {
    Text("Give ${channel.name} an instrument", fontWeight = FontWeight.Bold, color = Pl8Colors.text)
    Spacer(Modifier.height(4.dp))
    InstHint("With an instrument, the Draw tool makes note patterns on this channel instead of placing samples.")
    Spacer(Modifier.height(10.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ChoiceCard("Sampler", "One sound played across the keys, or chopped into slices. For basses, leads, vocals.") {
            vm.setInstrument(channel.id, Sampler())
            vm.loadBrushIntoSamplerIfAny(channel.id)
        }
        ChoiceCard("Drum Rack", "16 pads, each with its own sound. For beats.") {
            vm.setInstrument(channel.id, DrumRack())
        }
    }
}

@Composable
private fun ChoiceCard(title: String, text: String, onClick: () -> Unit) {
    Column(
        Modifier.width(220.dp).clip(RoundedCornerShape(8.dp)).background(Pl8Colors.surfaceHigh)
            .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(); if (waitForUpOrCancellation() != null) onClick() } }
            .padding(12.dp),
    ) {
        Text(title, fontWeight = FontWeight.Bold, color = Pl8Colors.accent)
        Spacer(Modifier.height(4.dp))
        Text(text, fontSize = 12.sp, color = Pl8Colors.textDim)
    }
}

// ---- Sampler -----------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SamplerEditor(vm: ProjectViewModel, channel: Channel, s: Sampler) {
    val id = channel.id
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Sampler", fontWeight = FontWeight.Bold, color = Pl8Colors.text)
            Text(
                s.sampleId?.let { vm.sampleName(it).substringBeforeLast('.') } ?: "No sound yet",
                fontSize = 12.sp, color = Pl8Colors.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Pill("Use selected sound", enabled = vm.brush != null) { vm.loadBrushIntoSampler(id) }
        IconButton(onClick = { vm.setInstrument(id, null) }) { Icon(Icons.Default.Delete, "Remove instrument", tint = Pl8Colors.textDim) }
    }
    if (s.sampleId == null) {
        Spacer(Modifier.height(6.dp))
        InstHint("Tap a sound in the Samples tab, then \"Use selected sound\". Kit sounds named like \"Growl - D\" are set to their key automatically.")
        return
    }
    Spacer(Modifier.height(6.dp))
    SampleView(vm, id, s)
    Spacer(Modifier.height(8.dp))

    val slices = s.mode == SamplerMode.Slices
    if (slices) {
        SlicePads(vm, id, s)
    } else {
        PianoKeys(
            low = s.rootNote - 12,
            onPress = { pitch, vel -> vm.playNote(id, pitch, vel) },
            onRelease = { pitch -> vm.releaseNote(id, pitch) },
            highlight = s.rootNote,
        )
    }
    Spacer(Modifier.height(10.dp))

    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Pill("Keys", selected = s.mode == SamplerMode.Keys) { vm.setSamplerMode(id, SamplerMode.Keys) }
        Pill("One-shot", selected = s.mode == SamplerMode.OneShot) { vm.setSamplerMode(id, SamplerMode.OneShot) }
        Pill("Slices", selected = slices) { vm.setSamplerMode(id, SamplerMode.Slices) }
        if (slices) {
            Pill("By hits", selected = s.sliceBy == SliceBy.Hits) { vm.setSlicing(id, SliceBy.Hits, s.sliceCount) }
            Pill("Equal", selected = s.sliceBy == SliceBy.Equal) { vm.setSlicing(id, SliceBy.Equal, s.sliceCount) }
            listOf(4, 8, 16).forEach { n -> Pill("$n", selected = s.sliceCount == n) { vm.setSlicing(id, s.sliceBy, n) } }
        }
    }
    InstHint(
        when (s.mode) {
            SamplerMode.Keys -> "Plays while you hold a key, at that key's pitch."
            SamplerMode.OneShot -> "Plays to the end on each hit, at the key's pitch."
            SamplerMode.Slices -> "Each pad plays one slice. In the piano roll, slice 1 is on C1."
        },
    )
    Spacer(Modifier.height(8.dp))

    if (!slices) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Stepper("Root", noteName(s.rootNote), { vm.editSampler(id) { it.copy(rootNote = (it.rootNote - 1).coerceAtLeast(0)) } }) {
                vm.editSampler(id) { it.copy(rootNote = (it.rootNote + 1).coerceAtMost(127)) }
            }
            Spacer(Modifier.width(12.dp))
            Stepper("Transpose", signed(s.transpose.roundToInt()), { vm.editSampler(id) { it.copy(transpose = (it.transpose - 1).coerceAtLeast(-48f)) } }) {
                vm.editSampler(id) { it.copy(transpose = (it.transpose + 1).coerceAtMost(48f)) }
            }
        }
        ParamSlider("Fine", "${signed(s.fineCents.roundToInt())} ct", s.fineCents, -100f..100f) { v ->
            vm.editSampler(id, "fine") { it.copy(fineCents = if (abs(v) < 3) 0f else v) }
        }
    }
    ParamSlider("Volume", formatDb(s.gainDb), s.gainDb, -24f..12f) { v -> vm.editSampler(id, "gain") { it.copy(gainDb = (v * 2).roundToInt() / 2f) } }
    TimeSlider("Attack", s.attack, 2f) { v -> vm.editSampler(id, "atk") { it.copy(attack = v) } }
    TimeSlider("Decay", s.decay, 4f) { v -> vm.editSampler(id, "dec") { it.copy(decay = v) } }
    ParamSlider("Sustain", "${(s.sustain * 100).roundToInt()}%", s.sustain, 0f..1f) { v -> vm.editSampler(id, "sus") { it.copy(sustain = v) } }
    TimeSlider("Release", s.release, 4f) { v -> vm.editSampler(id, "rel") { it.copy(release = v) } }
    InstHint("Attack fades the start in, Release fades the end out after you let go.")
    if (!slices) {
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill(if (s.mono) "Mono: on" else "Mono: off", selected = s.mono) { vm.editSampler(id) { it.copy(mono = !it.mono) } }
            Spacer(Modifier.width(8.dp))
            InstHint("One note at a time, sliding between notes (great for basses).")
        }
        if (s.mono) TimeSlider("Glide", s.glide, 1f) { v -> vm.editSampler(id, "glide") { it.copy(glide = v) } }
    }
}

/** Waveform with draggable start and end markers and the slice lines. */
@Composable
private fun SampleView(vm: ProjectViewModel, id: Int, s: Sampler) {
    val wave = s.sampleId?.let { vm.waveforms[it] }
    val sNow by rememberUpdatedState(s)
    val color = Pl8Colors.accent
    Canvas(
        Modifier.fillMaxWidth().height(72.dp).clip(RoundedCornerShape(6.dp)).background(Pl8Colors.surface)
            .pointerInput(id) {
                var dragging = 0  // 1 = start marker, 2 = end marker
                detectDragGestures(
                    onDragStart = { o ->
                        val x = o.x / size.width
                        dragging = if (abs(x - sNow.start) <= abs(x - sNow.end)) 1 else 2
                    },
                    onDragEnd = { dragging = 0 },
                ) { change, _ ->
                    val x = (change.position.x / size.width).coerceIn(0f, 1f)
                    if (dragging == 1) vm.editSampler(id, "start") { it.copy(start = x.coerceAtMost(it.end - 0.01f)) }
                    else vm.editSampler(id, "end") { it.copy(end = x.coerceAtLeast(it.start + 0.01f)) }
                }
            },
    ) {
        val w = size.width
        val h = size.height
        if (wave != null && wave.isNotEmpty()) {
            val step = 2f
            var x = 0f
            while (x < w) {
                val a = wave[((x / w) * wave.size).toInt().coerceIn(0, wave.size - 1)] * h * 0.45f
                val inside = x / w in s.start..s.end
                drawLine(if (inside) color else color.copy(alpha = 0.25f), Offset(x, h / 2 - a), Offset(x, h / 2 + a), 1.5f)
                x += step
            }
        }
        // Trimmed-off parts are shaded.
        drawRect(Color.Black.copy(alpha = 0.45f), Offset.Zero, Size(w * s.start, h))
        drawRect(Color.Black.copy(alpha = 0.45f), Offset(w * s.end, 0f), Size(w * (1 - s.end), h))
        if (s.mode == SamplerMode.Slices) {
            s.slices.forEach { p -> drawLine(Pl8Colors.solo, Offset(w * p.toFloat(), 0f), Offset(w * p.toFloat(), h), 2f) }
        }
        drawLine(Color.White, Offset(w * s.start, 0f), Offset(w * s.start, h), 3f)
        drawLine(Color.White, Offset(w * s.end, 0f), Offset(w * s.end, h), 3f)
    }
    InstHint("Drag the white lines to trim the start and end.")
}

@Composable
private fun SlicePads(vm: ProjectViewModel, id: Int, s: Sampler) {
    val n = s.slices.size
    if (n == 0) {
        InstHint("Finding the hits…")
        return
    }
    PadGrid(
        count = n,
        label = { "Slice ${it + 1}" },
        sub = { noteName(DRUM_BASE_NOTE + it) },
        filled = { true },
        selected = -1,
        onPress = { i -> vm.playNote(id, DRUM_BASE_NOTE + i, 0.9f) },
        onRelease = { i -> vm.releaseNote(id, DRUM_BASE_NOTE + i) },
    )
}

// ---- Drum Rack ---------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DrumRackEditor(vm: ProjectViewModel, channel: Channel, rack: DrumRack) {
    val id = channel.id
    var sel by remember(id) { mutableIntStateOf(0) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Drum Rack", fontWeight = FontWeight.Bold, color = Pl8Colors.text, modifier = Modifier.weight(1f))
        if (rack.pads.any { it.sampleId == null }) Pill("Fill with Starter Kit") { vm.fillPadsWithStarterKit(id) }
        IconButton(onClick = { vm.setInstrument(id, null) }) { Icon(Icons.Default.Delete, "Remove instrument", tint = Pl8Colors.textDim) }
    }
    Spacer(Modifier.height(6.dp))
    PadGrid(
        count = 16,
        label = { rack.pads[it].name.ifEmpty { "Pad ${it + 1}" } },
        sub = { noteName(DRUM_BASE_NOTE + it) },
        filled = { rack.pads[it].sampleId != null },
        selected = sel,
        onPress = { i ->
            sel = i
            vm.playNote(id, DRUM_BASE_NOTE + i, 0.9f)
        },
        onRelease = { i -> vm.releaseNote(id, DRUM_BASE_NOTE + i) },
    )
    Spacer(Modifier.height(10.dp))
    val pad = rack.pads[sel]
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Pad ${sel + 1}: ${pad.name.ifEmpty { "empty" }}", color = Pl8Colors.text, fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Pill("Use selected sound", enabled = vm.brush != null) { vm.loadBrushIntoPad(id, sel) }
    }
    if (pad.sampleId != null) {
        ParamSlider("Volume", formatDb(pad.gainDb), pad.gainDb, -24f..12f) { v -> vm.editPad(id, sel, "gain") { it.copy(gainDb = (v * 2).roundToInt() / 2f) } }
        ParamSlider("Pan", if (abs(pad.pan) < 0.02f) "C" else "${(abs(pad.pan) * 50).roundToInt()}${if (pad.pan < 0) "L" else "R"}", pad.pan, -1f..1f) { v ->
            vm.editPad(id, sel, "pan") { it.copy(pan = if (abs(v) < 0.04f) 0f else v) }
        }
        ParamSlider("Tune", "${signed(pad.tune.roundToInt())} st", pad.tune, -24f..24f) { v -> vm.editPad(id, sel, "tune") { it.copy(tune = v.roundToInt().toFloat()) } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Choke", fontSize = 13.sp, color = Pl8Colors.text, modifier = Modifier.width(72.dp))
            listOf(0 to "Off", 1 to "Group 1", 2 to "Group 2").forEach { (g, label) ->
                Pill(label, selected = pad.choke == g) { vm.editPad(id, sel) { it.copy(choke = g) } }
                Spacer(Modifier.width(6.dp))
            }
        }
        InstHint("Pads in the same choke group cut each other off, like an open hat stopped by a closed hat.")
    } else {
        InstHint("Tap a sound in the Samples tab, then \"Use selected sound\" to put it on this pad.")
    }
}

/** 4-across pads you can hit with several fingers at once. */
@Composable
private fun PadGrid(
    count: Int,
    label: (Int) -> String,
    sub: (Int) -> String,
    filled: (Int) -> Boolean,
    selected: Int,
    onPress: (Int) -> Unit,
    onRelease: (Int) -> Unit,
) {
    val rows = (count + 3) / 4
    // Bottom-left is pad 1, like hardware drum machines.
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (r in rows - 1 downTo 0) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (c in 0 until 4) {
                    val i = r * 4 + c
                    Box(Modifier.weight(1f)) {
                        if (i < count) PadButton(label(i), sub(i), filled(i), i == selected, { onPress(i) }, { onRelease(i) })
                    }
                }
            }
        }
    }
}

@Composable
private fun PadButton(label: String, sub: String, filled: Boolean, selected: Boolean, onPress: () -> Unit, onRelease: () -> Unit) {
    var down by remember { mutableStateOf(false) }
    val press by rememberUpdatedState(onPress)
    val release by rememberUpdatedState(onRelease)
    Column(
        Modifier.fillMaxWidth().aspectRatio(2.4f).clip(RoundedCornerShape(6.dp))
            .background(if (down) Pl8Colors.accent else if (filled) Pl8Colors.surfaceHigh else Pl8Colors.surface)
            .border(2.dp, if (selected) Pl8Colors.accent else Color.Transparent, RoundedCornerShape(6.dp))
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    down = true
                    press()
                    waitForUpOrCancellation()
                    down = false
                    release()
                }
            }
            .padding(4.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            label, fontSize = 11.sp, color = if (down) Color.Black else if (filled) Pl8Colors.text else Pl8Colors.textDim,
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
        Text(sub, fontSize = 9.sp, color = if (down) Color.Black else Pl8Colors.textDim)
    }
}

// ---- Keys --------------------------------------------------------------------

/**
 * Two octaves of keys starting at the C at or below [low]. Several fingers can
 * play at once, and sliding a finger moves to the next key (with Mono and
 * Glide on, the sound slides with it). Pressing lower on a key plays louder.
 */
@Composable
fun PianoKeys(low: Int, onPress: (Int, Float) -> Unit, onRelease: (Int) -> Unit, highlight: Int? = null) {
    var octaveShift by remember { mutableIntStateOf(0) }
    val first = ((low / 12) * 12 + octaveShift * 12).coerceIn(0, 103)
    val whites = (0 until 24).map { first + it }.filter { !isBlackKey(it) }
    val held = remember { mutableStateMapOf<PointerId, Int>() }
    val press by rememberUpdatedState(onPress)
    val release by rememberUpdatedState(onRelease)

    Row(verticalAlignment = Alignment.CenterVertically) {
        Pill("◀") { octaveShift-- }
        Text(
            "${noteName(first)}–${noteName(first + 23)}", fontSize = 11.sp, color = Pl8Colors.textDim,
            textAlign = TextAlign.Center, modifier = Modifier.weight(1f),
        )
        Pill("▶") { octaveShift++ }
    }
    Spacer(Modifier.height(4.dp))
    Canvas(
        Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(6.dp))
            .pointerInput(first) {
                val whiteW = size.width.toFloat() / whites.size
                fun keyAt(o: Offset): Int? {
                    if (o.x < 0 || o.x >= size.width || o.y < 0 || o.y > size.height) return null
                    val wi = (o.x / whiteW).toInt().coerceIn(0, whites.size - 1)
                    val white = whites[wi]
                    if (o.y < size.height * 0.6f) {
                        // Black keys sit over the gaps between white keys.
                        val frac = o.x / whiteW - wi
                        if (frac > 0.68f && white + 1 <= first + 23 && isBlackKey(white + 1)) return white + 1
                        if (frac < 0.32f && white - 1 >= first && isBlackKey(white - 1)) return white - 1
                    }
                    return white
                }
                fun velocity(o: Offset) = (0.35f + 0.65f * (o.y / size.height)).coerceIn(0.2f, 1f)
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        for (c in event.changes) {
                            val now = if (c.pressed) keyAt(c.position) else null
                            val was = held[c.id]
                            if (now != was) {
                                was?.let { release(it) }
                                if (now != null) {
                                    held[c.id] = now
                                    press(now, velocity(c.position))
                                } else held.remove(c.id)
                            }
                            c.consume()
                        }
                    }
                }
            },
    ) {
        val whiteW = size.width / whites.size
        val down = held.values.toSet()
        whites.forEachIndexed { i, k ->
            val x = i * whiteW
            val col = when {
                k in down -> Pl8Colors.accent
                k == highlight -> Color(0xFFD8F5E0)
                else -> Color(0xFFE8E8EC)
            }
            drawRect(col, Offset(x + 1, 0f), Size(whiteW - 2, size.height))
            if (k % 12 == 0) {
                drawCircle(Color(0xFF8A8F98), 2.5f.dp.toPx(), Offset(x + whiteW / 2, size.height - 8.dp.toPx()))
            }
        }
        whites.forEachIndexed { i, k ->
            if (k + 1 <= first + 23 && isBlackKey(k + 1)) {
                val x = (i + 1) * whiteW - whiteW * 0.32f
                drawRect(if (k + 1 in down) Pl8Colors.accent else Color(0xFF1B1D22), Offset(x, 0f), Size(whiteW * 0.64f, size.height * 0.6f))
            }
        }
    }
}

// ---- Controls ----------------------------------------------------------------

@Composable
fun ParamSlider(label: String, value: String, v: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, color = Pl8Colors.text, modifier = Modifier.width(72.dp))
        Slider(
            value = v.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range,
            colors = SliderDefaults.colors(thumbColor = Pl8Colors.accent, activeTrackColor = Pl8Colors.accent),
            modifier = Modifier.weight(1f).height(36.dp),
        )
        Text(value, fontSize = 12.sp, color = Pl8Colors.textDim, modifier = Modifier.width(60.dp), textAlign = TextAlign.End)
    }
}

/** A time from 0 to [max] seconds; the slider is squared so short times are easy to set. */
@Composable
private fun TimeSlider(label: String, seconds: Float, max: Float, onChange: (Float) -> Unit) {
    ParamSlider(label, formatTime(seconds), sqrt((seconds / max).coerceIn(0f, 1f)), 0f..1f) { p ->
        onChange((p * p * max).let { if (it < 0.001f) 0f else it })
    }
}

@Composable
private fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, color = Pl8Colors.text)
        Spacer(Modifier.width(6.dp))
        Pill("−", onClick = onMinus)
        Text(value, fontSize = 13.sp, color = Pl8Colors.text, textAlign = TextAlign.Center, modifier = Modifier.width(44.dp))
        Pill("+", onClick = onPlus)
    }
}

private fun signed(v: Int) = if (v > 0) "+$v" else "$v"

private fun formatTime(s: Float): String = when {
    s < 0.001f -> "0 ms"
    s < 1f -> "${(s * 1000).roundToInt()} ms"
    else -> "%.2f s".format(s)
}
