package com.pl8maker.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pl8maker.update.UpdateInfo
import com.pl8maker.update.UpdateState
import com.pl8maker.update.Updater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What the update dialog is showing. */
sealed interface UpdateStep {
    data object Hidden : UpdateStep
    data object Checking : UpdateStep
    data object UpToDate : UpdateStep
    data class Available(val info: UpdateInfo) : UpdateStep
    data class NeedsPermission(val info: UpdateInfo) : UpdateStep
    data class Downloading(val info: UpdateInfo) : UpdateStep
    data object Installing : UpdateStep
    data class Failed(val message: String) : UpdateStep
}

@Stable
class UpdateController(private val context: Context, private val scope: CoroutineScope, private val beforeInstall: () -> Unit) {
    var step by mutableStateOf<UpdateStep>(UpdateStep.Hidden)
    var progress by mutableFloatStateOf(0f)

    private val prefs = context.getSharedPreferences("pl8_update", Context.MODE_PRIVATE)

    /** Checks quietly at most twice a day; only speaks up if there's an update. */
    fun checkInBackground() {
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("lastCheck", 0) < 12 * 3600_000L) return
        scope.launch {
            val info = runCatching { Updater.check() }.getOrNull()
            prefs.edit().putLong("lastCheck", now).apply()
            if (info != null && step == UpdateStep.Hidden && prefs.getInt("skipped", 0) != info.build) {
                step = UpdateStep.Available(info)
            }
        }
    }

    /** "Check for updates" from the menu: always reports the result. */
    fun checkNow() {
        step = UpdateStep.Checking
        scope.launch {
            step = runCatching { Updater.check() }.fold(
                onSuccess = { it?.let(UpdateStep::Available) ?: UpdateStep.UpToDate },
                onFailure = { UpdateStep.Failed("Couldn't reach GitHub: ${it.message ?: "no connection"}") },
            )
        }
    }

    fun skip(info: UpdateInfo) {
        prefs.edit().putInt("skipped", info.build).apply()
        step = UpdateStep.Hidden
    }

    fun start(info: UpdateInfo) {
        if (!Updater.canInstall(context)) {
            step = UpdateStep.NeedsPermission(info)
            return
        }
        step = UpdateStep.Downloading(info)
        progress = 0f
        scope.launch {
            runCatching {
                val apk = Updater.download(context, info) { p -> scope.launch { progress = p } }
                beforeInstall()
                step = UpdateStep.Installing
                UpdateState.failure = null
                Updater.install(context, apk)
            }.onFailure { step = UpdateStep.Failed("Update failed: ${it.message ?: it.javaClass.simpleName}") }
        }
    }

    fun openPermissionSettings() = Updater.openInstallPermissionSettings(context)

    /** Back from Android's settings or installer screen. */
    fun onResume() {
        when (val s = step) {
            is UpdateStep.NeedsPermission -> if (Updater.canInstall(context)) start(s.info)
            UpdateStep.Installing -> UpdateState.failure?.let {
                UpdateState.failure = null
                step = UpdateStep.Failed("The update wasn't installed ($it).")
            }
            else -> {}
        }
    }
}

@Composable
fun rememberUpdateController(beforeInstall: () -> Unit): UpdateController {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val controller = androidx.compose.runtime.remember { UpdateController(context, scope, beforeInstall) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(controller) {
        controller.checkInBackground()
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { controller.onResume() }
    }
    return controller
}

@Composable
fun UpdateDialog(c: UpdateController) {
    val dismiss = { c.step = UpdateStep.Hidden }
    when (val s = c.step) {
        UpdateStep.Hidden -> {}
        UpdateStep.Checking -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("Checking for updates…") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
        )
        UpdateStep.UpToDate -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("You're up to date") },
            text = { Text("PL8 maker build ${Updater.currentBuild} is the newest version.") },
            confirmButton = { TextButton(onClick = dismiss) { Text("OK") } },
        )
        is UpdateStep.Available -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("Update available") },
            text = {
                Column {
                    Text("Build ${s.info.build} is ready (you have build ${Updater.currentBuild}).")
                    if (s.info.notes.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text("What's new: ${s.info.notes}", color = Pl8Colors.textDim, fontSize = 13.sp)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Your track and samples are kept. ${"%.0f".format(s.info.sizeBytes / 1_048_576.0)} MB download.",
                        color = Pl8Colors.textDim, fontSize = 13.sp,
                    )
                }
            },
            confirmButton = { TextButton(onClick = { c.start(s.info) }) { Text("Update now") } },
            dismissButton = { TextButton(onClick = { c.skip(s.info) }) { Text("Skip this one") } },
        )
        is UpdateStep.NeedsPermission -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("One-time permission") },
            text = {
                Text(
                    "Android needs your OK before PL8 maker can install its own updates. " +
                        "Turn on \"Allow from this source\" on the next screen, then come back.",
                )
            },
            confirmButton = { TextButton(onClick = c::openPermissionSettings) { Text("Open settings") } },
            dismissButton = { TextButton(onClick = dismiss) { Text("Not now") } },
        )
        is UpdateStep.Downloading -> AlertDialog(
            onDismissRequest = {},
            title = { Text("Downloading build ${s.info.build}…") },
            text = { LinearProgressIndicator(progress = { c.progress }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {},
        )
        UpdateStep.Installing -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("Installing…") },
            text = { Text("Confirm the update on Android's screen. PL8 maker closes when it's done; open it again to use the new version.") },
            confirmButton = { TextButton(onClick = dismiss) { Text("Hide") } },
        )
        is UpdateStep.Failed -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("Update") },
            text = { Text(s.message) },
            confirmButton = { TextButton(onClick = dismiss) { Text("OK") } },
        )
    }
}
