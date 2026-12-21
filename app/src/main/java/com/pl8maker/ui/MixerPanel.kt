package com.pl8maker.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pl8maker.ProjectViewModel
import com.pl8maker.model.Channel
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * One strip per channel, in the same order as the channel list. Groups are
 * drawn a little wider and darker; their fader controls everything under them.
 */
@Composable
fun MixerPanel(vm: ProjectViewModel, modifier: Modifier = Modifier) {
    val ordered = vm.project.ordered()
    val hasChildren = vm.project.channels.mapNotNull { it.parentId }.toSet()
    LazyRow(
        modifier.background(Pl8Colors.background).padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(ordered, key = { it.first.id }) { (channel, depth) ->
            Strip(vm, channel, depth, channel.id in hasChildren || channel.isMaster)
        }
    }
}

@Composable
private fun Strip(vm: ProjectViewModel, channel: Channel, depth: Int, isGroup: Boolean) {
    val color = Color(channel.color)
    val selected = vm.selectedChannelId == channel.id
    Column(
        Modifier
            .width(if (isGroup) 78.dp else 70.dp)
            .fillMaxHeight()
            .background(if (selected) Pl8Colors.surfaceHigh else if (isGroup) Color(0xFF15181D) else Pl8Colors.surface)
            .clickable { vm.selectedChannelId = channel.id }
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().height(4.dp).background(color))
        // Depth dots show where the strip sits in the tree.
        Row(Modifier.height(8.dp).padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            repeat(depth) { Box(Modifier.size(4.dp).background(Pl8Colors.textDim.copy(alpha = 0.6f))) }
        }
        Text(
            channel.name, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = if (isGroup) FontWeight.Bold else FontWeight.Normal, color = Pl8Colors.text,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
        )
        // Pan
        Text(panLabel(channel.pan), fontSize = 9.sp, color = Pl8Colors.textDim,
            modifier = Modifier.clickable { vm.setPan(channel.id, 0f) })
        Slider(
            value = channel.pan,
            onValueChange = { vm.setPan(channel.id, if (abs(it) < 0.04f) 0f else it) },
            valueRange = -1f..1f,
            colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = Pl8Colors.gridBar, inactiveTrackColor = Pl8Colors.gridBar),
            modifier = Modifier.height(24.dp),
        )
        // Fader + meter
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            Fader(channel.volumeDb, color, { vm.setVolume(channel.id, it) }, Modifier.width(34.dp).fillMaxHeight())
            Spacer(Modifier.width(4.dp))
            LevelMeter({ vm.meters[channel.id] ?: (0f to 0f) }, Modifier.width(8.dp).fillMaxHeight())
        }
        Text(formatDb(channel.volumeDb), fontSize = 10.sp, color = Pl8Colors.textDim)
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ToggleChip("M", channel.mute, Pl8Colors.mute) { vm.toggleMute(channel.id) }
            ToggleChip("S", channel.solo, Pl8Colors.solo) { vm.toggleSolo(channel.id) }
        }
        if (!channel.isMaster) {
            Spacer(Modifier.height(4.dp))
            SidechainChip(
                on = channel.sidechain?.enabled == true,
                duck = { vm.ducks[channel.id] ?: 0f },
                label = "SIDECHAIN",
                modifier = Modifier.fillMaxWidth().height(20.dp),
            ) {
                vm.selectedChannelId = channel.id
                vm.toggleSidechain(channel.id)
            }
        }
    }
}

private fun panLabel(pan: Float): String {
    val v = (pan * 50).roundToInt()
    return when {
        v == 0 -> "C"
        v < 0 -> "${-v}L"
        else -> "${v}R"
    }
}
