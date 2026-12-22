package com.pl8maker.ui

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Loop
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pl8maker.ProjectViewModel
import com.pl8maker.Snap
import com.pl8maker.Tool
import kotlin.math.floor
import kotlin.math.roundToInt

private enum class Panel(val label: String) { Samples("Samples"), Instrument("Instrument"), Mixer("Mixer"), Channel("Channel") }

@Composable
fun PL8App(vm: ProjectViewModel) {
    val density = LocalDensity.current
    val view = remember { TimelineView(with(density) { 16.dp.toPx() }) }
    val snackbar = remember { SnackbarHostState() }
    var panel by remember { mutableStateOf(Panel.Samples) }
    var panelOpen by remember { mutableStateOf(true) }
    var showExport by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var showHelp by remember { mutableStateOf(!helpSeen(context)) }
    val updates = rememberUpdateController(beforeInstall = vm::saveNow)

    LaunchedEffect(vm.message) {
        vm.message?.let {
            snackbar.showSnackbar(it)
            vm.message = null
        }
    }
    LaunchedEffect(vm.requestChannelTab) {
        if (vm.requestChannelTab) {
            panel = Panel.Channel
            panelOpen = true
            vm.requestChannelTab = false
        }
    }

    val screenHeight = LocalConfiguration.current.screenHeightDp
    val panelHeight = (screenHeight * 0.38f).coerceIn(200f, 340f).dp

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = Pl8Colors.background,
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad).imePadding()) {
            TransportBar(vm, onExport = { showExport = true }, onHelp = { showHelp = true }, onCheckUpdates = updates::checkNow)
            ToolBar(vm, view)
            Arrangement(vm, view, Modifier.weight(1f).fillMaxWidth())
            ClipBar(vm)
            TabRow(selectedTabIndex = panel.ordinal, containerColor = Pl8Colors.surface) {
                Panel.entries.forEach { p ->
                    Tab(
                        selected = panel == p,
                        onClick = {
                            panelOpen = if (panel == p) !panelOpen else true
                            panel = p
                        },
                        text = { Text(p.label, fontSize = 13.sp) },
                    )
                }
            }
            if (panelOpen) {
                val m = Modifier.fillMaxWidth().height(panelHeight)
                when (panel) {
                    Panel.Samples -> BrowserPanel(vm, m)
                    Panel.Instrument -> InstrumentPanel(vm, m)
                    Panel.Mixer -> MixerPanel(vm, m)
                    Panel.Channel -> ChannelPanel(vm, m)
                }
            }
        }
    }

    // The save-location picker must be registered here, on the main screen:
    // a launcher inside the dialog would be gone by the time Android returns
    // the chosen file, and the export would silently never start.
    var exportBits by remember { mutableIntStateOf(24) }
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri ->
        if (uri != null) vm.export(uri, exportBits)
    }
    if (showExport) ExportDialog(
        vm,
        onExport = { fileName, bits ->
            exportBits = bits
            saveAs.launch(fileName)
        },
        onDismiss = { showExport = false },
    )
    if (vm.exportProgress >= 0f) ExportProgress(vm.exportProgress)
    PianoRoll(vm)
    UpdateDialog(updates)
    if (showHelp) HelpDialog {
        markHelpSeen(context)
        showHelp = false
    }
}

// ---- Transport -------------------------------------------------------------

@Composable
private fun TransportBar(vm: ProjectViewModel, onExport: () -> Unit, onHelp: () -> Unit, onCheckUpdates: () -> Unit) {
    var editBpm by remember { mutableStateOf(false) }
    var editLoop by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirmNew by remember { mutableStateOf(false) }
    val p = vm.project

    Row(
        Modifier.fillMaxWidth().background(Pl8Colors.surface).padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("PL8", fontWeight = FontWeight.Black, fontSize = 18.sp, color = Pl8Colors.accent, modifier = Modifier.padding(horizontal = 6.dp))
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = vm::stopAndRewind) { Icon(Icons.Default.SkipPrevious, "Stop / back to start", tint = Pl8Colors.text) }
            Box(
                Modifier.size(44.dp).background(if (vm.playing) Pl8Colors.accent else Pl8Colors.surfaceHigh, shape = androidx.compose.foundation.shape.CircleShape)
                    .clickable(onClick = vm::togglePlay),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (vm.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    if (vm.playing) "Pause" else "Play",
                    tint = if (vm.playing) Color.Black else Pl8Colors.text, modifier = Modifier.size(28.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(positionText(vm.positionBeats, p.beatsPerBar), fontFamily = FontFamily.Monospace, fontSize = 15.sp, color = Pl8Colors.text)
            Spacer(Modifier.width(10.dp))
            Pill("${formatBpm(p.bpm)} BPM") { editBpm = true }
            Spacer(Modifier.width(6.dp))
            Row(
                Modifier.background(if (p.loopEnabled) Pl8Colors.solo else Pl8Colors.surfaceHigh, androidx.compose.foundation.shape.RoundedCornerShape(50))
                    .clickable { editLoop = true }.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Default.Loop, null, tint = if (p.loopEnabled) Color.Black else Pl8Colors.text, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                val bpb = p.beatsPerBar
                Text(
                    if (p.loopEnabled) "Bars ${(p.loopStartBeat / bpb).toInt() + 1}–${(p.loopEndBeat / bpb).toInt()}" else "Loop off",
                    fontSize = 13.sp, color = if (p.loopEnabled) Color.Black else Pl8Colors.text,
                )
            }
            Spacer(Modifier.width(6.dp))
            IconButton(onClick = vm::undo, enabled = vm.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo") }
            IconButton(onClick = vm::redo, enabled = vm.canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "Redo") }
        }
        Pill("Export", selected = true, onClick = onExport)
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("New track") }, onClick = { menu = false; confirmNew = true })
                DropdownMenuItem(text = { Text("How to use PL8") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.HelpOutline, null) }, onClick = { menu = false; onHelp() })
                DropdownMenuItem(
                    text = { Text("Check for updates") },
                    leadingIcon = { Icon(Icons.Default.SystemUpdate, null) },
                    trailingIcon = { Text("build ${com.pl8maker.BuildConfig.VERSION_CODE}", color = Pl8Colors.textDim, fontSize = 12.sp) },
                    onClick = { menu = false; onCheckUpdates() },
                )
                DropdownMenuItem(text = { Text(vm.audioInfo.ifEmpty { "Audio output" }, color = Pl8Colors.textDim, fontSize = 12.sp) }, onClick = { menu = false })
                DropdownMenuItem(
                    text = {
                        Text(
                            if (vm.midiDevices.isEmpty()) "No MIDI keyboard connected" else "MIDI: " + vm.midiDevices.joinToString(),
                            color = Pl8Colors.textDim, fontSize = 12.sp,
                        )
                    },
                    onClick = { menu = false },
                )
            }
        }
    }

    if (editBpm) NumberDialog("Tempo (BPM)", formatBpm(p.bpm), onDismiss = { editBpm = false }) { v ->
        v.toDoubleOrNull()?.let(vm::setBpm)
    }
    if (editLoop) LoopDialog(vm) { editLoop = false }
    if (confirmNew) AlertDialog(
        onDismissRequest = { confirmNew = false },
        title = { Text("Start a new track?") },
        text = { Text("Your current track is replaced by the starting channel layout. You can undo this.") },
        confirmButton = { TextButton(onClick = { vm.newProject(); confirmNew = false }) { Text("New track") } },
        dismissButton = { TextButton(onClick = { confirmNew = false }) { Text("Cancel") } },
    )
}

private fun positionText(beats: Double, bpb: Int): String {
    val bar = floor(beats / bpb).toInt() + 1
    val beat = floor(beats % bpb).toInt() + 1
    val sixteenth = floor((beats % 1.0) * 4).toInt() + 1
    return "%3d.%d.%d".format(bar, beat, sixteenth)
}

private fun formatBpm(bpm: Double) = if (bpm % 1.0 == 0.0) bpm.toInt().toString() else "%.1f".format(bpm)

// ---- Tools -----------------------------------------------------------------

@Composable
private fun ToolBar(vm: ProjectViewModel, view: TimelineView) {
    val density = LocalDensity.current
    var snapMenu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().background(Pl8Colors.surface).horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ToolButton(Icons.Default.Edit, "Draw", vm.tool == Tool.Draw) { vm.tool = Tool.Draw }
        ToolButton(Icons.Default.PanTool, "Select", vm.tool == Tool.Select) { vm.tool = Tool.Select }
        ToolButton(Icons.Outlined.AutoFixHigh, "Erase", vm.tool == Tool.Erase) { vm.tool = Tool.Erase }
        Spacer(Modifier.width(6.dp))
        Box {
            Pill("Grid ${vm.snap.label}") { snapMenu = true }
            DropdownMenu(expanded = snapMenu, onDismissRequest = { snapMenu = false }) {
                Snap.entries.forEach { s ->
                    DropdownMenuItem(text = { Text(s.label) }, onClick = { vm.snap = s; snapMenu = false })
                }
            }
        }
        IconButton(onClick = { with(density) { view.zoom(1f / 1.5f, 4.dp.toPx(), 160.dp.toPx()) } }, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Default.ZoomOut, "Zoom out", tint = Pl8Colors.text)
        }
        IconButton(onClick = { with(density) { view.zoom(1.5f, 4.dp.toPx(), 160.dp.toPx()) } }, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Default.ZoomIn, "Zoom in", tint = Pl8Colors.text)
        }
        Text(
            when (vm.tool) {
                Tool.Draw -> vm.brush?.let { "Tap or drag a row to place ${it.name.substringBeforeLast('.')}" } ?: "Pick a sound in Samples, then tap a row"
                Tool.Select -> "Tap a clip to select it, drag to move it. Drag empty space to scroll."
                Tool.Erase -> "Tap or drag over clips to remove them"
            },
            fontSize = 11.sp, color = Pl8Colors.textDim, maxLines = 1,
        )
    }
}

@Composable
private fun ToolButton(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.background(if (selected) Pl8Colors.accent else Pl8Colors.surfaceHigh, androidx.compose.foundation.shape.RoundedCornerShape(50))
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (selected) Color.Black else Pl8Colors.text, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, fontSize = 13.sp, color = if (selected) Color.Black else Pl8Colors.text)
    }
}

/** Actions for the selected clip. */
@Composable
private fun ClipBar(vm: ProjectViewModel) {
    val clip = vm.project.clips.firstOrNull { it.id == vm.selectedClipId } ?: return
    Row(
        Modifier.fillMaxWidth().background(Pl8Colors.surfaceHigh).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (clip.isPattern) {
            Pill("Edit notes", selected = true) { vm.editingClipId = clip.id }
            Spacer(Modifier.width(6.dp))
            Text("${clip.notes.orEmpty().size} notes", fontSize = 11.sp, color = Pl8Colors.textDim)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { vm.duplicateClip(clip.id) }) { Icon(Icons.Default.ContentCopy, "Duplicate", tint = Pl8Colors.text) }
            IconButton(onClick = { vm.deleteClip(clip.id) }) { Icon(Icons.Default.Delete, "Delete clip", tint = Pl8Colors.meterHigh) }
            return@Row
        }
        Text(
            vm.sampleName(clip.sampleId).substringBeforeLast('.'), fontSize = 12.sp, color = Pl8Colors.text,
            maxLines = 1, modifier = Modifier.widthIn(max = 120.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text("Gain ${formatDb(clip.gainDb)}", fontSize = 11.sp, color = Pl8Colors.textDim)
        Slider(
            value = clip.gainDb, onValueChange = { vm.setClipGain(clip.id, (it * 2).roundToInt() / 2f) },
            valueRange = -24f..12f, modifier = Modifier.weight(1f).height(32.dp),
        )
        IconButton(onClick = { vm.selectBrushFromClip(clip) }) { Icon(Icons.Default.Brush, "Use this sound as the brush", tint = Pl8Colors.text) }
        IconButton(onClick = { vm.duplicateClip(clip.id) }) { Icon(Icons.Default.ContentCopy, "Duplicate", tint = Pl8Colors.text) }
        IconButton(onClick = { vm.deleteClip(clip.id) }) { Icon(Icons.Default.Delete, "Delete clip", tint = Pl8Colors.meterHigh) }
    }
}

// ---- Dialogs ---------------------------------------------------------------

@Composable
private fun NumberDialog(title: String, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(text); onDismiss() }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun LoopDialog(vm: ProjectViewModel, onDismiss: () -> Unit) {
    val p = vm.project
    val bpb = p.beatsPerBar
    var from by remember { mutableIntStateOf((p.loopStartBeat / bpb).toInt() + 1) }
    var to by remember { mutableIntStateOf((p.loopEndBeat / bpb).toInt().coerceAtLeast(from)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Loop") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Repeat a section while you build it up.", color = Pl8Colors.textDim, fontSize = 13.sp)
                Stepper("From bar", from) { from = it.coerceIn(1, 999); if (to < from) to = from }
                Stepper("To end of bar", to) { to = it.coerceIn(from, 999) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                vm.setLoop(true, (from - 1) * bpb.toDouble(), to * bpb.toDouble())
                onDismiss()
            }) { Text("Loop these bars") }
        },
        dismissButton = {
            TextButton(onClick = { vm.setLoop(false); onDismiss() }) { Text("Turn loop off") }
        },
    )
}

@Composable
private fun Stepper(label: String, value: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Pill("−") { onChange(value - 1) }
        Text("$value", modifier = Modifier.width(44.dp), fontSize = 16.sp, fontWeight = FontWeight.Bold,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Pill("+") { onChange(value + 1) }
    }
}

@Composable
private fun ExportDialog(vm: ProjectViewModel, onExport: (fileName: String, bits: Int) -> Unit, onDismiss: () -> Unit) {
    data class Format(val bits: Int, val title: String, val detail: String)
    val formats = listOf(
        Format(24, "WAV 24-bit (recommended)", "Studio quality. Best for SoundCloud, distributors and mastering."),
        Format(32, "WAV 32-bit float", "Maximum headroom: never clips. Very large files."),
        Format(16, "WAV 16-bit", "CD quality, smaller files. Dithered for a clean sound."),
    )
    var choice by remember { mutableStateOf(formats[0]) }
    var name by remember { mutableStateOf(vm.project.name.takeIf { it != "Untitled" } ?: "PL8 track") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export track") },
        text = {
            Column {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("File name") }, singleLine = true)
                Spacer(Modifier.height(10.dp))
                formats.forEach { f ->
                    Row(Modifier.fillMaxWidth().clickable { choice = f }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = choice == f, onClick = { choice = f })
                        Column {
                            Text(f.title, fontSize = 14.sp)
                            Text(f.detail, fontSize = 11.sp, color = Pl8Colors.textDim)
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text("48 kHz stereo. Renders the whole song, from the start to the end of the last clip.", fontSize = 11.sp, color = Pl8Colors.textDim)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onExport(name.trim().ifEmpty { "PL8 track" }.removeSuffix(".wav") + ".wav", choice.bits)
                onDismiss()
            }) { Text("Choose where to save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ExportProgress(progress: Float) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Exporting…") },
        text = { LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth()) },
        confirmButton = {},
    )
}

@Composable
private fun HelpDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Welcome to PL8") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HelpStep("1", "Channels", "Everything plays through Master. Groups like Drums hold sub-channels like Kick and Snare. A group's fader, mute and solo affect everything inside it. Long-press a channel to add or move channels.")
                HelpStep("2", "Pick a sound", "Open Samples, tap a sound to hear it. Add your own with \"Import files\" or \"Add folder\".")
                HelpStep("3", "Draw", "With Draw on, tap a channel's row to place the sound on the grid. Drag along the row to paint a beat.")
                HelpStep("4", "Play and loop", "Press play. Tap the bar numbers to jump, drag them to scroll. Use Loop to repeat a section.")
                HelpStep("5", "Mix and export", "Balance levels in Mixer. When it sounds right, tap Export for a studio-quality WAV.")
                Text("For the best timing use wired or USB headphones. Bluetooth (like AirPods) works but has a short delay.", fontSize = 11.sp, color = Pl8Colors.textDim)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Let's go") } },
    )
}

@Composable
private fun HelpStep(n: String, title: String, body: String) {
    Row {
        Box(Modifier.size(22.dp).background(Pl8Colors.accent, androidx.compose.foundation.shape.CircleShape), contentAlignment = Alignment.Center) {
            Text(n, color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(8.dp))
        Column {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(body, fontSize = 12.sp, color = Pl8Colors.textDim)
        }
    }
}

private fun helpSeen(context: Context) =
    context.getSharedPreferences("ui", Context.MODE_PRIVATE).getBoolean("helpSeen", false)

private fun markHelpSeen(context: Context) =
    context.getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putBoolean("helpSeen", true).apply()
