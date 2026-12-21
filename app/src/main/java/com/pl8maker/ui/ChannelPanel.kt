package com.pl8maker.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pl8maker.ProjectViewModel
import com.pl8maker.model.Channel
import com.pl8maker.model.Palette
import kotlin.math.abs
import kotlin.math.roundToInt

/** Settings for the selected channel: name, colour and where it sits in the tree. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChannelPanel(vm: ProjectViewModel, modifier: Modifier = Modifier) {
    val p = vm.project
    val channel = p.channel(vm.selectedChannelId) ?: return
    val parent = channel.parentId?.let { p.channel(it) }
    var name by remember(channel.id) { mutableStateOf(channel.name) }
    var confirmDelete by remember { mutableStateOf(false) }
    var moveMenu by remember { mutableStateOf(false) }

    Column(modifier.background(Pl8Colors.background).verticalScroll(rememberScrollState()).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(14.dp).clip(CircleShape).background(Color(channel.color)))
            Spacer(Modifier.size(8.dp))
            Text(
                if (channel.isMaster) "Master: everything plays through here"
                else "Inside: ${parent?.name}",
                fontSize = 12.sp, color = Pl8Colors.textDim,
            )
        }
        Spacer(Modifier.height(8.dp))
        if (!channel.isMaster) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Channel name") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { vm.renameChannel(channel.id, name) }),
                modifier = Modifier.fillMaxWidth(),
            )
            if (name != channel.name) {
                TextButton(onClick = { vm.renameChannel(channel.id, name) }) { Text("Save name") }
            }
            Spacer(Modifier.height(10.dp))
            Text("Colour", fontSize = 12.sp, color = Pl8Colors.textDim)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Palette.colors.forEach { c ->
                    Box(
                        Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(Color(c))
                            .border(2.dp, if (c == channel.color) Color.White else Color.Transparent, CircleShape)
                            .clickable { vm.setChannelColor(channel.id, c) },
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        if (!channel.isMaster) {
            SidechainSection(vm, channel)
            Spacer(Modifier.height(14.dp))
        }

        Text("Arrange", fontSize = 12.sp, color = Pl8Colors.textDim)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("+ Sub-channel inside") { vm.addChannel(channel.id) }
            if (!channel.isMaster) {
                Pill("+ Channel next to this") { vm.addChannel(channel.parentId!!) }
                Pill("Move up") { vm.moveChannel(channel.id, -1) }
                Pill("Move down") { vm.moveChannel(channel.id, 1) }
                Box {
                    Pill("Move into…") { moveMenu = true }
                    val blocked = p.subtreeIds(channel.id)
                    DropdownMenu(expanded = moveMenu, onDismissRequest = { moveMenu = false }) {
                        p.ordered().filter { (c, _) -> c.id !in blocked && c.id != channel.parentId }.forEach { (c, depth) ->
                            DropdownMenuItem(
                                text = { Text("  ".repeat(depth) + c.name) },
                                onClick = {
                                    vm.reparent(channel.id, c.id)
                                    moveMenu = false
                                },
                            )
                        }
                    }
                }
                Pill("Delete") { confirmDelete = true }
            }
        }
        Spacer(Modifier.height(14.dp))
        val subs = p.subtreeIds(channel.id).size - 1
        val clips = p.clips.count { it.channelId in p.subtreeIds(channel.id) }
        Text(
            "$subs sub-channel${if (subs == 1) "" else "s"} · $clips clip${if (clips == 1) "" else "s"}. " +
                "The volume, pan, mute and solo of this channel apply to everything inside it.",
            fontSize = 12.sp, color = Pl8Colors.textDim,
        )
    }

    if (confirmDelete) {
        val subs = p.subtreeIds(channel.id).size - 1
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${channel.name}?") },
            text = {
                Text(
                    if (subs > 0) "This also deletes the $subs channel(s) inside it and their clips. You can undo this."
                    else "Its clips are deleted too. You can undo this.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteChannel(channel.id)
                    confirmDelete = false
                }) { Text("Delete", color = Pl8Colors.meterHigh, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

/**
 * Sidechain ("pump"): the channel dips each time the trigger channel hits.
 * The classic EDM use is bass, pads and chords ducking to the kick.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SidechainSection(vm: ProjectViewModel, channel: Channel) {
    val sc = channel.sidechain
    val on = sc?.enabled == true
    val sources = vm.sidechainSources(channel.id)
    val source = sc?.let { vm.project.channel(it.sourceId) }
    var pick by remember { mutableStateOf(false) }

    Text("Sidechain (pump)", fontSize = 12.sp, color = Pl8Colors.textDim)
    Spacer(Modifier.height(6.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SidechainChip(on, { vm.ducks[channel.id] ?: 0f }, Modifier.size(width = 96.dp, height = 30.dp), label = if (on) "ON" else "OFF") {
            vm.toggleSidechain(channel.id)
        }
        Box {
            Pill(
                when {
                    sc == null -> "Triggered by…"
                    source == null || source.id !in sources.map { it.id } -> "Choose a trigger ▾"
                    else -> "Triggered by: ${source.name} ▾"
                },
                enabled = sources.isNotEmpty(),
            ) { pick = true }
            DropdownMenu(expanded = pick, onDismissRequest = { pick = false }) {
                val depthOf = vm.project.ordered().associate { it.first.id to it.second }
                sources.forEach { c ->
                    DropdownMenuItem(
                        text = { Text("  ".repeat((depthOf[c.id] ?: 1) - 1) + c.name) },
                        leadingIcon = { Box(Modifier.size(10.dp).clip(CircleShape).background(Color(c.color))) },
                        onClick = {
                            vm.setSidechainSource(channel.id, c.id)
                            pick = false
                        },
                    )
                }
            }
        }
    }
    if (sc != null) {
        Spacer(Modifier.height(4.dp))
        LabeledSlider("Amount", "${(sc.amount * 100).roundToInt()}%", sc.amount, 0f..1f, on) {
            vm.setSidechainAmount(channel.id, it)
        }
        LabeledSlider("Release", "${sc.releaseMs.roundToInt()} ms", sc.releaseMs, 20f..1000f, on) {
            vm.setSidechainRelease(channel.id, it)
        }
        val bpm = vm.project.bpm
        val beatMs = 60000.0 / bpm
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Release presets in note lengths, so the pump breathes with the tempo.
            listOf("1/16" to 0.25, "1/8" to 0.5, "1/4" to 1.0).forEach { (label, beats) ->
                val ms = (beatMs * beats).toFloat().coerceIn(20f, 1000f)
                Pill("Release $label", selected = abs(sc.releaseMs - ms) < 1f, enabled = on) {
                    vm.setSidechainRelease(channel.id, ms)
                }
            }
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(
        "Turns this channel down each time the trigger hits, then lets it swell back: " +
            "the EDM \"pump\". Usually bass, pads and chords are triggered by the kick. " +
            "It still works with the trigger muted, so a silent \"ghost kick\" can drive the pump.",
        fontSize = 12.sp, color = Pl8Colors.textDim,
    )
}

@Composable
private fun LabeledSlider(
    label: String,
    value: String,
    v: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onChange: (Float) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, color = Pl8Colors.text, modifier = Modifier.width(64.dp))
        Slider(
            value = v.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range, enabled = enabled,
            colors = SliderDefaults.colors(thumbColor = Pl8Colors.sidechain, activeTrackColor = Pl8Colors.sidechain),
            modifier = Modifier.weight(1f),
        )
        Text(value, fontSize = 12.sp, color = Pl8Colors.textDim, modifier = Modifier.width(56.dp))
    }
}
