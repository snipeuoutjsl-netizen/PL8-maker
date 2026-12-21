package com.pl8maker.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pl8maker.ProjectViewModel
import com.pl8maker.Tool
import com.pl8maker.model.Channel
import com.pl8maker.model.Clip
import com.pl8maker.model.MASTER_ID
import com.pl8maker.model.Note
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/** Horizontal view of the timeline, shared by the ruler and every row. */
@Stable
class TimelineView(initialPxPerBeat: Float) {
    var scrollBeats by mutableFloatStateOf(0f)
    var pxPerBeat by mutableFloatStateOf(initialPxPerBeat)
    var widthPx by mutableIntStateOf(0)

    fun beatAt(x: Float): Double = (scrollBeats + x / pxPerBeat).toDouble()
    fun xOf(beat: Double): Float = ((beat - scrollBeats) * pxPerBeat).toFloat()
    val visibleBeats: Float get() = widthPx / pxPerBeat

    fun scrollBy(dxPx: Float) {
        scrollBeats = max(0f, scrollBeats - dxPx / pxPerBeat)
    }

    fun zoom(factor: Float, minPx: Float, maxPx: Float) {
        val centre = scrollBeats + visibleBeats / 2
        pxPerBeat = (pxPerBeat * factor).coerceIn(minPx, maxPx)
        scrollBeats = max(0f, centre - visibleBeats / 2)
    }
}

val HeaderWidth = 156.dp
private val RowHeight = 52.dp
private val GroupRowHeight = 40.dp

@Composable
fun Arrangement(vm: ProjectViewModel, view: TimelineView, modifier: Modifier = Modifier) {
    val project = vm.project
    val rows = project.visibleRows()
    val textMeasurer = rememberTextMeasurer()

    // Keep the playhead on screen while playing.
    LaunchedEffect(view) {
        snapshotFlow { vm.positionBeats to vm.playing }.collect { (pos, playing) ->
            if (!playing || view.widthPx == 0) return@collect
            val right = view.scrollBeats + view.visibleBeats
            if (pos > right - view.visibleBeats * 0.1 || pos < view.scrollBeats) {
                view.scrollBeats = max(0f, pos.toFloat() - view.visibleBeats * 0.1f)
            }
        }
    }

    Column(modifier.background(Pl8Colors.background)) {
        Row(Modifier.fillMaxWidth().height(30.dp)) {
            Row(
                Modifier.width(HeaderWidth).fillMaxHeight().background(Pl8Colors.surface).padding(start = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("CHANNELS", fontSize = 11.sp, color = Pl8Colors.textDim, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton(onClick = { vm.addChannel(MASTER_ID) }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Add, "Add channel under Master", tint = Pl8Colors.accent)
                }
            }
            Ruler(vm, view, textMeasurer, Modifier.weight(1f).fillMaxHeight())
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(rows, key = { it.first.id }) { (channel, depth) ->
                val hasChildren = project.channels.any { it.parentId == channel.id }
                val height = if (hasChildren || channel.isMaster) GroupRowHeight else RowHeight
                Row(Modifier.fillMaxWidth().height(height)) {
                    ChannelHeader(vm, channel, depth, hasChildren, Modifier.width(HeaderWidth).fillMaxHeight())
                    TimelineRow(vm, view, channel, hasChildren, textMeasurer, Modifier.weight(1f).fillMaxHeight())
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(Pl8Colors.background))
            }
            item { Spacer(Modifier.height(80.dp)) }
        }
    }
}

@Composable
private fun ChannelHeader(vm: ProjectViewModel, channel: Channel, depth: Int, hasChildren: Boolean, modifier: Modifier) {
    val selected = vm.selectedChannelId == channel.id
    val color = Color(channel.color)
    var menu by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(
            Modifier
                .fillMaxSize()
                .background(if (selected) Pl8Colors.surfaceHigh else Pl8Colors.surface)
                .combinedClickable(onClick = { vm.selectedChannelId = channel.id }, onLongClick = {
                    vm.selectedChannelId = channel.id
                    menu = true
                }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width((depth * 12).dp))
            Box(Modifier.width(4.dp).fillMaxHeight().background(color))
            if (hasChildren) {
                Icon(
                    if (channel.collapsed) Icons.AutoMirrored.Filled.KeyboardArrowRight else Icons.Default.KeyboardArrowDown,
                    if (channel.collapsed) "Show sub-channels" else "Hide sub-channels",
                    tint = Pl8Colors.textDim,
                    modifier = Modifier.size(22.dp).combinedClickable(onClick = { vm.toggleCollapsed(channel.id) }),
                )
            } else {
                Spacer(Modifier.width(8.dp))
            }
            Column(Modifier.weight(1f).padding(end = 4.dp)) {
                Text(
                    channel.name,
                    fontSize = if (hasChildren || channel.isMaster) 13.sp else 12.sp,
                    fontWeight = if (hasChildren || channel.isMaster) FontWeight.Bold else FontWeight.Normal,
                    color = Pl8Colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                LevelMeter({ vm.meters[channel.id] ?: (0f to 0f) }, Modifier.fillMaxWidth().height(5.dp))
            }
            // Channels with a sidechain show its button here too.
            if (channel.sidechain != null) {
                SidechainChip(channel.sidechain.enabled, { vm.ducks[channel.id] ?: 0f }, Modifier.size(22.dp, 20.dp)) {
                    vm.toggleSidechain(channel.id)
                }
                Spacer(Modifier.width(3.dp))
            }
            ToggleChip("M", channel.mute, Pl8Colors.mute, 20.dp) { vm.toggleMute(channel.id) }
            Spacer(Modifier.width(3.dp))
            ToggleChip("S", channel.solo, Pl8Colors.solo, 20.dp) { vm.toggleSolo(channel.id) }
            Spacer(Modifier.width(5.dp))
        }
        ChannelMenu(vm, channel, menu) { menu = false }
    }
}

/** Long-press menu on a channel name. */
@Composable
fun ChannelMenu(vm: ProjectViewModel, channel: Channel, expanded: Boolean, onDismiss: () -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(text = { Text("Add sub-channel") }, onClick = {
            vm.addChannel(channel.id)
            onDismiss()
        })
        if (!channel.isMaster) {
            DropdownMenuItem(text = { Text("Add channel next to this") }, onClick = {
                vm.addChannel(channel.parentId!!)
                onDismiss()
            })
            DropdownMenuItem(text = { Text("Move up") }, onClick = { vm.moveChannel(channel.id, -1) })
            DropdownMenuItem(text = { Text("Move down") }, onClick = { vm.moveChannel(channel.id, 1) })
            DropdownMenuItem(text = { Text("Delete", color = Pl8Colors.meterHigh) }, onClick = {
                vm.deleteChannel(channel.id)
                onDismiss()
            })
        }
        if (!channel.isMaster) {
            DropdownMenuItem(
                text = { Text(if (channel.sidechain == null) "Add sidechain (duck to the kick)" else "Sidechain settings…") },
                onClick = {
                    if (channel.sidechain == null) vm.toggleSidechain(channel.id)
                    vm.requestChannelTab = true
                    onDismiss()
                },
            )
        }
        DropdownMenuItem(text = { Text("More in the Channel tab…", color = Pl8Colors.textDim) }, onClick = {
            vm.requestChannelTab = true
            onDismiss()
        })
    }
}

@Composable
private fun Ruler(vm: ProjectViewModel, view: TimelineView, tm: TextMeasurer, modifier: Modifier) {
    val beatsPerBar = vm.project.beatsPerBar
    Canvas(
        modifier
            .background(Pl8Colors.surface)
            .clipToBounds()
            .onSizeChanged { view.widthPx = it.width }
            .pointerInput(view) { detectTapGestures { vm.seek(vm.snapBeat(view.beatAt(it.x))) } }
            .pointerInput(view) { detectHorizontalDragGestures { ch, dx -> ch.consume(); view.scrollBy(dx) } },
    ) {
        val p = vm.project
        if (p.loopEnabled) {
            val x0 = view.xOf(p.loopStartBeat)
            val x1 = view.xOf(p.loopEndBeat)
            drawRect(Pl8Colors.solo.copy(alpha = 0.35f), Offset(x0, 0f), Size(x1 - x0, size.height))
        }
        val first = floor(view.scrollBeats / beatsPerBar).toInt()
        val last = first + (view.visibleBeats / beatsPerBar).toInt() + 2
        val labelEvery = when {
            view.pxPerBeat * beatsPerBar < 30.dp.toPx() -> 4
            view.pxPerBeat * beatsPerBar < 60.dp.toPx() -> 2
            else -> 1
        }
        for (bar in first..last) {
            val x = view.xOf((bar * beatsPerBar).toDouble())
            drawLine(Pl8Colors.gridBar, Offset(x, size.height * 0.45f), Offset(x, size.height), 1.dp.toPx())
            if (bar % labelEvery == 0) {
                drawLabel(tm, "${bar + 1}", Offset(x + 3.dp.toPx(), 2.dp.toPx()), TextStyle(color = Pl8Colors.textDim, fontSize = 10.sp))
            }
        }
        drawPlayhead(view.xOf(vm.positionBeats))
    }
}

/**
 * Draws a single-line label. Measured without width limits: drawText's own
 * limit is the space to the right of the label, which is negative (and
 * throws) for labels that start past the right edge.
 */
private fun DrawScope.drawLabel(tm: TextMeasurer, text: String, topLeft: Offset, style: TextStyle) {
    if (topLeft.x >= size.width || topLeft.y >= size.height) return
    drawText(tm.measure(text, style, maxLines = 1, softWrap = false), topLeft = topLeft)
}

/** Mini piano roll inside a pattern clip on the timeline. */
private fun DrawScope.drawPatternNotes(notes: List<Note>, length: Double, x0: Float, top: Float, w: Float, h: Float, color: Color) {
    if (notes.isEmpty() || length <= 0) return
    val lo = notes.minOf { it.pitch }
    val hi = notes.maxOf { it.pitch }
    val rows = (hi - lo + 1).coerceAtLeast(6)
    val areaTop = top + h * 0.3f
    val rowH = (h * 0.65f) / rows
    clipRect(x0, top, x0 + w, top + h) {
        for (n in notes) {
            if (n.start >= length) continue
            val nx = x0 + (n.start / length * w).toFloat()
            val nw = (minOf(n.length, length - n.start) / length * w).toFloat().coerceAtLeast(2f)
            val ny = areaTop + (hi - n.pitch + (rows - (hi - lo + 1)) / 2) * rowH
            drawRect(color, Offset(nx, ny), Size(nw, rowH.coerceAtLeast(2f)))
        }
    }
}

private fun DrawScope.drawPlayhead(x: Float) {
    if (x < 0 || x > size.width) return
    drawLine(Pl8Colors.playhead, Offset(x, 0f), Offset(x, size.height), 1.5f.dp.toPx())
}

@Composable
private fun TimelineRow(
    vm: ProjectViewModel,
    view: TimelineView,
    channel: Channel,
    isGroup: Boolean,
    tm: TextMeasurer,
    modifier: Modifier,
) {
    val density = LocalDensity.current
    val clips = vm.project.clips.filter { it.channelId == channel.id }
    val color = Color(channel.color)

    Canvas(
        modifier
            .clipToBounds()
            .pointerInput(channel.id, vm.tool) {
                detectTapGestures { o ->
                    val beat = view.beatAt(o.x)
                    val hit = vm.clipAt(channel.id, beat)
                    vm.selectedChannelId = channel.id
                    when (vm.tool) {
                        Tool.Draw -> when {
                            hit?.isPattern == true -> {
                                vm.selectedClipId = hit.id
                                vm.editingClipId = hit.id
                            }
                            hit != null -> vm.selectedClipId = hit.id
                            vm.project.channel(channel.id)?.instrument != null -> vm.createPattern(channel.id, beat)?.let { vm.editingClipId = it }
                            else -> vm.placeClip(channel.id, beat)
                        }
                        Tool.Select -> vm.selectedClipId = hit?.id
                        Tool.Erase -> hit?.let { vm.deleteClip(it.id) }
                    }
                }
            }
            .pointerInput(channel.id, vm.tool) {
                var moving: Clip? = null
                var grab = 0.0
                var dragX = 0f
                var key = ""
                detectHorizontalDragGestures(
                    onDragStart = { o ->
                        dragX = o.x
                        val beat = view.beatAt(o.x)
                        moving = if (vm.tool == Tool.Select) vm.clipAt(channel.id, beat) else null
                        moving?.let {
                            grab = beat - it.startBeat
                            vm.selectedClipId = it.id
                            key = "move${it.id}-${System.nanoTime()}"
                        }
                        if (vm.tool == Tool.Draw && vm.project.channel(channel.id)?.instrument == null && vm.clipAt(channel.id, beat) == null) vm.placeClip(channel.id, beat)
                        if (vm.tool == Tool.Erase) vm.clipAt(channel.id, beat)?.let { vm.deleteClip(it.id) }
                    },
                    onHorizontalDrag = { ch, dx ->
                        ch.consume()
                        dragX += dx
                        val beat = view.beatAt(dragX)
                        when (vm.tool) {
                            Tool.Select -> {
                                val m = moving
                                if (m == null) {
                                    view.scrollBy(dx)
                                    dragX -= dx  // the content moved with the finger
                                } else {
                                    val step = vm.snap.beats
                                    val start = ((beat - grab) / step).roundToInt() * step
                                    vm.moveClip(m.id, start, key)
                                }
                            }
                            Tool.Draw -> {
                                val snapped = vm.snapBeat(beat)
                                if (vm.project.channel(channel.id)?.instrument == null && vm.clipAt(channel.id, snapped + 1e-6) == null) vm.placeClip(channel.id, snapped)
                            }
                            Tool.Erase -> vm.clipAt(channel.id, beat)?.let { vm.deleteClip(it.id) }
                        }
                    },
                    onDragEnd = { moving = null },
                )
            },
    ) {
        val p = vm.project
        val bpb = p.beatsPerBar
        drawRect(if (isGroup) Color(0xFF16191E) else Color(0xFF181B20))

        // Grid: alternate bar shading, beat lines, bar lines.
        val firstBeat = floor(view.scrollBeats).toInt()
        val lastBeat = firstBeat + view.visibleBeats.toInt() + 2
        val showBeats = view.pxPerBeat >= 6.dp.toPx()
        for (b in firstBeat..lastBeat) {
            val x = view.xOf(b.toDouble())
            if (b % bpb == 0) {
                if ((b / bpb) % 2 == 1) drawRect(Color(0x08FFFFFF), Offset(x, 0f), Size(view.pxPerBeat * bpb, size.height))
                drawLine(Pl8Colors.gridBar, Offset(x, 0f), Offset(x, size.height), 1f)
            } else if (showBeats) {
                drawLine(Pl8Colors.gridBeat, Offset(x, 0f), Offset(x, size.height), 1f)
            }
        }
        if (p.loopEnabled) {
            val x0 = view.xOf(p.loopStartBeat)
            drawRect(Pl8Colors.loop, Offset(x0, 0f), Size(view.xOf(p.loopEndBeat) - x0, size.height))
        }

        // Clips.
        val pad = 3.dp.toPx()
        for (clip in clips) {
            val x0 = view.xOf(clip.startBeat)
            val w = (vm.clipLength(clip) * view.pxPerBeat).toFloat()
            if (x0 > size.width || x0 + w < 0) continue
            val selected = clip.id == vm.selectedClipId
            val top = pad
            val h = size.height - 2 * pad
            drawRoundRect(color.copy(alpha = 0.30f), Offset(x0, top), Size(w, h), CornerRadius(4.dp.toPx()))
            drawRoundRect(color, Offset(x0, top), Size(w, 2.dp.toPx()), CornerRadius(2.dp.toPx()))
            clip.notes?.let { notes -> drawPatternNotes(notes, clip.lengthBeats, x0, top, w, size.height - 2 * pad, color) }
            if (!clip.isPattern) vm.waveforms[clip.sampleId]?.let { wave ->
                clipRect(x0, top, x0 + w, top + h) {
                    val mid = top + h * 0.58f
                    val amp = h * 0.38f
                    val step = max(1f, with(density) { 2.dp.toPx() })
                    var x = max(x0, 0f)
                    val end = minOf(x0 + w, size.width)
                    while (x < end) {
                        val idx = (((x - x0) / w) * wave.size).toInt().coerceIn(0, wave.size - 1)
                        val a = wave[idx] * amp
                        drawLine(color.copy(alpha = 0.9f), Offset(x, mid - a), Offset(x, mid + a), 1f)
                        x += step
                    }
                }
            }
            if (w > 28.dp.toPx()) {
                clipRect(x0, top, x0 + w - 2, top + h) {
                    drawLabel(
                        tm, if (clip.isPattern) "${channel.name} pattern" else vm.sampleName(clip.sampleId).substringBeforeLast('.'),
                        Offset(x0 + 4.dp.toPx(), top + 3.dp.toPx()),
                        TextStyle(color = Pl8Colors.text, fontSize = 9.sp, fontWeight = FontWeight.Medium),
                    )
                }
            }
            if (selected) {
                drawRoundRect(Color.White, Offset(x0, top), Size(w, h), CornerRadius(4.dp.toPx()), style = Stroke(1.5f.dp.toPx()))
            }
        }
        drawPlayhead(view.xOf(vm.positionBeats))
    }
}
