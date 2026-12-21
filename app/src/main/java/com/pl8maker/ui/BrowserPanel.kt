package com.pl8maker.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pl8maker.ProjectViewModel
import com.pl8maker.library.BrowserEntry
import com.pl8maker.library.BrowserLocation

/**
 * File browser for samples. Left: sources (built-in kit, imported files,
 * phone folders you added). Right: the current folder. Tap a sound to hear
 * it; it becomes the "brush" that the Draw tool places on the timeline.
 */
@Composable
fun BrowserPanel(vm: ProjectViewModel, modifier: Modifier = Modifier) {
    val roots = remember(vm.libraryVersion) { vm.library.roots() }
    // Folder path inside the current root, outermost first.
    val path = remember { mutableStateListOf<BrowserLocation>() }
    var entries by remember { mutableStateOf<List<BrowserEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }

    LaunchedEffect(roots) {
        if (path.isEmpty() || roots.none { it.location == path.first() }) {
            path.clear()
            roots.firstOrNull()?.let { path.add(it.location) }
        }
    }
    val current = path.lastOrNull()
    LaunchedEffect(current, vm.libraryVersion) {
        if (current == null) return@LaunchedEffect
        loading = true
        entries = runCatching { vm.library.list(current) }.getOrDefault(emptyList())
        loading = false
    }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        uri?.let { vm.addFolder(it) }
    }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.importFiles(uris)
    }

    Row(modifier) {
        // Sources
        Column(Modifier.width(140.dp).fillMaxHeight().background(Pl8Colors.surface)) {
            LazyColumn(Modifier.weight(1f)) {
                items(roots, key = { it.location.toString() }) { root ->
                    val active = path.firstOrNull() == root.location
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(if (active) Pl8Colors.surfaceHigh else Pl8Colors.surface)
                            .clickable {
                                path.clear()
                                path.add(root.location)
                            }
                            .padding(horizontal = 8.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            if (root.removable) Icons.Default.Folder else Icons.Default.LibraryMusic, null,
                            tint = if (active) Pl8Colors.accent else Pl8Colors.textDim, modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            root.location.title, fontSize = 12.sp, color = Pl8Colors.text, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                        val loc = root.location
                        if (root.removable && loc is BrowserLocation.Tree) {
                            Icon(
                                Icons.Default.Close, "Remove folder from list", tint = Pl8Colors.textDim,
                                modifier = Modifier.size(16.dp).clickable { vm.removeFolder(loc.treeUri) },
                            )
                        }
                    }
                }
            }
            SourceButton(Icons.Default.CreateNewFolder, "Add folder") { pickFolder.launch(null) }
            SourceButton(Icons.Default.FileUpload, "Import files") { pickFiles.launch(arrayOf("audio/*")) }
        }

        // Folder contents
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(
                Modifier.fillMaxWidth().height(36.dp).background(Pl8Colors.surfaceHigh),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (path.size > 1) {
                    IconButton(onClick = { path.removeAt(path.lastIndex) }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Up one folder", tint = Pl8Colors.text)
                    }
                } else {
                    Spacer(Modifier.width(12.dp))
                }
                Text(
                    path.joinToString("  ›  ") { it.title }, fontSize = 12.sp, color = Pl8Colors.textDim,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { vm.stopPreview() }, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Stop, "Stop preview", tint = Pl8Colors.text)
                }
            }
            BrushHint(vm)
            when {
                loading -> Hint("Loading…")
                entries.isEmpty() && current is BrowserLocation.Local && current.title == "My Samples" ->
                    Hint("No samples yet. Tap \"Import files\" to copy sounds from your phone, or \"Add folder\" to browse a folder of samples.")
                entries.isEmpty() -> Hint("No audio files here.")
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(entries, key = { (it.uri ?: it.location).toString() + it.name }) { e ->
                        val isBrush = e.uri != null && vm.brush?.name == e.name
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(if (isBrush) Pl8Colors.accent.copy(alpha = 0.15f) else Pl8Colors.background)
                                .clickable {
                                    if (e.isFolder) e.location?.let { path.add(it) } else vm.audition(e)
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                if (e.isFolder) Icons.Default.Folder else Icons.Default.AudioFile, null,
                                tint = if (e.isFolder) Pl8Colors.mute else if (isBrush) Pl8Colors.accent else Pl8Colors.textDim,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                if (e.isFolder) e.name else e.name.substringBeforeLast('.'),
                                fontSize = 13.sp, color = Pl8Colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrushHint(vm: ProjectViewModel) {
    val b = vm.brush ?: return
    Box(Modifier.fillMaxWidth().background(Pl8Colors.accent.copy(alpha = 0.12f)).padding(horizontal = 12.dp, vertical = 6.dp)) {
        Text(
            "Selected: ${b.name.substringBeforeLast('.')}. Use the Draw tool and tap a channel's row to place it.",
            fontSize = 11.sp, color = Pl8Colors.accent, fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun SourceButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Pl8Colors.accent, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, fontSize = 12.sp, color = Pl8Colors.accent, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun Hint(text: String) {
    Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 13.sp, color = Pl8Colors.textDim)
    }
}
