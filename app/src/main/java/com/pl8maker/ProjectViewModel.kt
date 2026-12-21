package com.pl8maker

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pl8maker.audio.NativeEngine
import com.pl8maker.audio.SampleDecoder
import com.pl8maker.library.BrowserEntry
import com.pl8maker.library.SampleLibrary
import com.pl8maker.model.Channel
import com.pl8maker.model.Clip
import com.pl8maker.model.MASTER_ID
import com.pl8maker.model.Palette
import com.pl8maker.model.Project
import com.pl8maker.model.SampleRef
import com.pl8maker.model.dbToGain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.floor
import kotlin.math.max

enum class Tool { Draw, Select, Erase }

/** Grid sizes, in beats. */
enum class Snap(val label: String, val beats: Double) {
    Sixteenth("1/16", 0.25),
    Eighth("1/8", 0.5),
    Beat("1/4", 1.0),
    Half("1/2", 2.0),
    Bar("Bar", 4.0),
}

/** What the sample brush will place when you tap the timeline. */
data class Brush(val sampleId: Int, val name: String)

class ProjectViewModel(app: Application) : AndroidViewModel(app) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }
    private val projectFile = File(app.filesDir, "project.json")
    val library = SampleLibrary(app)

    // ---- Observable state -------------------------------------------------

    var project by mutableStateOf(loadProject())
        private set
    var selectedChannelId by mutableIntStateOf(1)
    var selectedClipId by mutableStateOf<Int?>(null)
    var tool by mutableStateOf(Tool.Draw)
    var snap by mutableStateOf(Snap.Beat)
    var brush by mutableStateOf<Brush?>(null)
        private set

    var playing by mutableStateOf(false)
        private set
    var positionBeats by mutableDoubleStateOf(0.0)
        private set
    var audioInfo by mutableStateOf("")
        private set
    /** Meter levels (0..1+, linear) by channel id, left and right. */
    var meters by mutableStateOf<Map<Int, Pair<Float, Float>>>(emptyMap())
        private set

    /** Waveform overview and length (seconds) of each loaded sample. */
    val waveforms = mutableStateMapOf<Int, FloatArray>()
    val sampleSeconds = mutableStateMapOf<Int, Double>()
    var message by mutableStateOf<String?>(null)
    /** Set by the channel long-press menu to open the Channel tab. */
    var requestChannelTab by mutableStateOf(false)
    var exportProgress by mutableFloatStateOf(-1f)
        private set
    var libraryVersion by mutableIntStateOf(0)
        private set

    private val undoStack = ArrayDeque<Project>()
    private val redoStack = ArrayDeque<Project>()
    private var lastCoalesceKey: String? = null
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    // Samples loaded into the engine: uri -> sample id.
    private val loadedByUri = mutableMapOf<String, Int>()
    // Name and uri of auditioned samples not yet used in the project.
    private val pendingNames = mutableMapOf<Int, Pair<String, String>>()
    private var nextSampleId = 1
    private val decodeLimit = Semaphore(2)
    private var saveJob: Job? = null

    init {
        NativeEngine.startAudio()
        syncAll()
        nextSampleId = (project.samples.maxOfOrNull { it.id } ?: 0) + 1
        project.samples.forEach { ref ->
            loadedByUri[ref.uri] = ref.id
            loadIntoEngine(ref.id, Uri.parse(ref.uri))
        }
        viewModelScope.launch {
            library.prepare()
            libraryVersion++
        }
        viewModelScope.launch { pollEngine() }
    }

    override fun onCleared() {
        NativeEngine.stop()
        NativeEngine.stopAudio()
        saveNow()
    }

    fun onAppForeground() {
        NativeEngine.startAudio()
    }

    fun onAppBackground() {
        // Release the audio device unless music is playing.
        if (!playing) NativeEngine.stopAudio()
        saveNow()
    }

    // ---- Engine sync ------------------------------------------------------

    private fun syncAll() {
        val p = project
        syncStructure(p)
        syncClips(p)
        NativeEngine.setTempo(p.bpm)
        NativeEngine.setLoop(p.loopEnabled, p.loopStartBeat, p.loopEndBeat)
    }

    private fun syncStructure(p: Project) {
        val ordered = p.ordered().map { it.first }
        NativeEngine.setChannels(
            ordered.map { it.id }.toIntArray(),
            ordered.map { it.parentId ?: -1 }.toIntArray(),
        )
        ordered.forEach(::syncParams)
    }

    private fun syncParams(c: Channel) {
        NativeEngine.setChannelParams(c.id, dbToGain(c.volumeDb), c.pan, c.mute, c.solo)
    }

    private fun syncClips(p: Project) {
        NativeEngine.setClips(
            p.clips.map { it.channelId }.toIntArray(),
            p.clips.map { it.sampleId }.toIntArray(),
            p.clips.map { it.startBeat }.toDoubleArray(),
            p.clips.map { dbToGain(it.gainDb) }.toFloatArray(),
        )
    }

    /**
     * Applies a change to the project, pushes what changed to the audio
     * engine, records it for undo and schedules an autosave. Changes with the
     * same [coalesce] key in a row (a fader drag) become one undo step.
     */
    private fun update(coalesce: String? = null, change: (Project) -> Project) {
        val old = project
        val new = change(old)
        if (new == old) return
        if (coalesce == null || coalesce != lastCoalesceKey) {
            undoStack.addLast(old)
            if (undoStack.size > 200) undoStack.removeFirst()
            redoStack.clear()
        }
        lastCoalesceKey = coalesce
        apply(old, new)
    }

    private fun apply(old: Project, new: Project) {
        project = new
        val structureChanged = old.channels.map { it.id to it.parentId } != new.channels.map { it.id to it.parentId }
        if (structureChanged) {
            syncStructure(new)
        } else if (old.channels != new.channels) {
            val before = old.channels.associateBy { it.id }
            new.channels.filter { before[it.id] != it }.forEach(::syncParams)
        }
        if (old.clips != new.clips || structureChanged) syncClips(new)
        if (old.bpm != new.bpm) NativeEngine.setTempo(new.bpm)
        if (old.loopEnabled != new.loopEnabled || old.loopStartBeat != new.loopStartBeat || old.loopEndBeat != new.loopEndBeat) {
            NativeEngine.setLoop(new.loopEnabled, new.loopStartBeat, new.loopEndBeat)
        }
        if (new.channel(selectedChannelId) == null) selectedChannelId = MASTER_ID
        if (selectedClipId != null && new.clips.none { it.id == selectedClipId }) selectedClipId = null
        canUndo = undoStack.isNotEmpty()
        canRedo = redoStack.isNotEmpty()
        scheduleSave()
    }

    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        redoStack.addLast(project)
        lastCoalesceKey = null
        apply(project, prev)
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        undoStack.addLast(project)
        lastCoalesceKey = null
        apply(project, next)
    }

    // ---- Transport --------------------------------------------------------

    fun togglePlay() {
        if (NativeEngine.isPlaying()) NativeEngine.stop() else {
            NativeEngine.startAudio()
            NativeEngine.play()
        }
    }

    fun stopAndRewind() {
        if (NativeEngine.isPlaying()) {
            NativeEngine.stop()
        } else {
            seek(if (project.loopEnabled) project.loopStartBeat else 0.0)
        }
    }

    fun seek(beat: Double) {
        NativeEngine.setPosition(max(0.0, beat))
        positionBeats = NativeEngine.getPosition()  // show it right away, even when idle
    }

    fun setBpm(bpm: Double) = update { it.copy(bpm = bpm.coerceIn(40.0, 300.0)) }

    fun setLoop(enabled: Boolean, startBeat: Double = project.loopStartBeat, endBeat: Double = project.loopEndBeat) =
        update { it.copy(loopEnabled = enabled, loopStartBeat = startBeat, loopEndBeat = max(startBeat + 1, endBeat)) }

    private suspend fun pollEngine() {
        var levels = mapOf<Int, Pair<Float, Float>>()
        var tick = 0
        while (viewModelScope.isActive) {
            playing = NativeEngine.isPlaying()
            positionBeats = NativeEngine.getPosition()
            val ids = project.channels.map { it.id }.toIntArray()
            val raw = FloatArray(ids.size * 2)
            NativeEngine.readPeaks(ids, raw)
            // Fast attack, smooth fall, like a hardware meter.
            levels = ids.withIndex().associate { (i, id) ->
                val prev = levels[id] ?: (0f to 0f)
                fun fall(v: Float) = if (v < 0.001f) 0f else v * 0.8f
                id to (max(raw[i * 2], fall(prev.first)) to max(raw[i * 2 + 1], fall(prev.second)))
            }
            // Only redraw meters when they change: no work while silent.
            if (levels != meters) meters = levels
            if (tick++ % 30 == 0) audioInfo = NativeEngine.outputInfo()
            // ~30 updates a second while there is something to show, a few
            // a second when idle to save battery.
            val busy = playing || levels.values.any { it.first > 0f || it.second > 0f }
            delay(if (busy) 33 else 150)
        }
    }

    // ---- Channels ---------------------------------------------------------

    fun addChannel(parentId: Int, name: String? = null): Int {
        var newId = 0
        update { p ->
            val parent = p.channel(parentId) ?: return@update p
            newId = p.nextId
            val color = if (parent.isMaster) Palette.colors[p.children(MASTER_ID).size % Palette.colors.size] else parent.color
            val label = name ?: if (parent.isMaster) "Channel ${p.children(MASTER_ID).size + 1}" else "${parent.name} ${p.children(parentId).size + 1}"
            val ch = Channel(newId, parentId, label, color)
            // Insert after the parent's last descendant so the list stays tidy.
            val subtree = p.subtreeIds(parentId)
            val insertAt = p.channels.indexOfLast { it.id in subtree } + 1
            val list = p.channels.toMutableList().apply { add(insertAt, ch) }
                .map { if (it.id == parentId) it.copy(collapsed = false) else it }
            p.copy(channels = list, nextId = p.nextId + 1)
        }
        if (newId != 0) selectedChannelId = newId
        return newId
    }

    fun renameChannel(id: Int, name: String) =
        editChannel(id) { it.copy(name = name.trim().ifEmpty { it.name }) }

    fun setChannelColor(id: Int, color: Long) = update { p ->
        // Recolour the whole group so sub-channels match.
        val ids = p.subtreeIds(id)
        p.copy(channels = p.channels.map { if (it.id in ids) it.copy(color = color) else it })
    }

    fun deleteChannel(id: Int) = update { p ->
        if (id == MASTER_ID) return@update p
        val ids = p.subtreeIds(id)
        p.copy(
            channels = p.channels.filter { it.id !in ids },
            clips = p.clips.filter { it.channelId !in ids },
        )
    }

    /** Moves a channel up or down among its siblings (with its sub-channels). */
    fun moveChannel(id: Int, direction: Int) = update { p ->
        val ch = p.channel(id) ?: return@update p
        if (ch.isMaster) return@update p
        val siblings = p.children(ch.parentId!!)
        val idx = siblings.indexOfFirst { it.id == id }
        val swapWith = siblings.getOrNull(idx + direction) ?: return@update p
        val list = p.channels.toMutableList()
        val a = list.indexOfFirst { it.id == id }
        val b = list.indexOfFirst { it.id == swapWith.id }
        list[a] = swapWith
        list[b] = ch
        p.copy(channels = list)
    }

    /** Puts a channel (and everything under it) inside another channel. */
    fun reparent(id: Int, newParentId: Int) = update { p ->
        val ch = p.channel(id) ?: return@update p
        if (ch.isMaster || newParentId in p.subtreeIds(id) || p.channel(newParentId) == null) return@update p
        val moving = p.subtreeIds(id)
        val rest = p.channels.filter { it.id !in moving }
        val block = p.channels.filter { it.id in moving }.map { if (it.id == id) it.copy(parentId = newParentId) else it }
        val parentSubtree = p.subtreeIds(newParentId) - moving
        val insertAt = rest.indexOfLast { it.id in parentSubtree } + 1
        p.copy(channels = rest.toMutableList().apply { addAll(insertAt, block) })
    }

    fun toggleCollapsed(id: Int) = editChannel(id, undoable = false) { it.copy(collapsed = !it.collapsed) }
    fun toggleMute(id: Int) = editChannel(id) { it.copy(mute = !it.mute) }
    fun toggleSolo(id: Int) = editChannel(id) { it.copy(solo = !it.solo) }
    fun setVolume(id: Int, db: Float) = editChannel(id, coalesce = "vol$id") { it.copy(volumeDb = db) }
    fun setPan(id: Int, pan: Float) = editChannel(id, coalesce = "pan$id") { it.copy(pan = pan) }

    private fun editChannel(id: Int, undoable: Boolean = true, coalesce: String? = null, change: (Channel) -> Channel) {
        val edit: (Project) -> Project = { p -> p.copy(channels = p.channels.map { if (it.id == id) change(it) else it }) }
        if (undoable) update(coalesce, edit) else {
            val old = project
            apply(old, edit(old))
        }
    }

    // ---- Samples and clips ------------------------------------------------

    /** Tapping a file in the browser: preview it and make it the brush. */
    fun audition(entry: BrowserEntry) {
        val uri = entry.uri ?: return
        val key = uri.toString()
        val existing = loadedByUri[key]
        val previous = brush
        if (existing != null) {
            brush = Brush(existing, entry.name)
            NativeEngine.preview(existing)
        } else {
            val id = nextSampleId++
            loadedByUri[key] = id
            brush = Brush(id, entry.name)
            pendingNames[id] = entry.name to key
            loadIntoEngine(id, uri, previewWhenReady = true)
        }
        previous?.let { if (it.sampleId != brush?.sampleId) unloadIfUnused(it.sampleId) }
    }

    fun stopPreview() = NativeEngine.stopPreview()

    private fun unloadIfUnused(sampleId: Int) {
        if (project.clips.any { it.sampleId == sampleId }) return
        if (undoStack.any { s -> s.clips.any { it.sampleId == sampleId } }) return
        if (redoStack.any { s -> s.clips.any { it.sampleId == sampleId } }) return
        val key = loadedByUri.entries.firstOrNull { it.value == sampleId }?.key ?: return
        loadedByUri.remove(key)
        pendingNames.remove(sampleId)
        waveforms.remove(sampleId)
        sampleSeconds.remove(sampleId)
        NativeEngine.removeSample(sampleId)
    }

    private fun loadIntoEngine(id: Int, uri: Uri, previewWhenReady: Boolean = false) {
        viewModelScope.launch {
            decodeLimit.withPermit {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val audio = SampleDecoder.decode(getApplication(), uri)
                        NativeEngine.loadSample(id, audio.data, audio.channels, audio.sampleRate)
                        audio.seconds to audio.overview()
                    }
                }
                result.onSuccess { (seconds, overview) ->
                    sampleSeconds[id] = seconds
                    waveforms[id] = overview
                    if (previewWhenReady && brush?.sampleId == id) NativeEngine.preview(id)
                }.onFailure {
                    message = "Couldn't open ${SampleLibrary.displayNameOf(uri)}: ${it.message ?: "unknown error"}"
                }
            }
        }
    }

    fun sampleName(id: Int): String = project.sample(id)?.name ?: pendingNames[id]?.first ?: "Sample"

    /** Length of a sample in beats at the current tempo. */
    fun clipBeats(sampleId: Int): Double = (sampleSeconds[sampleId] ?: 0.5) * project.bpm / 60.0

    fun snapBeat(beat: Double): Double = max(0.0, floor(beat / snap.beats) * snap.beats)

    /** Places the brush sample at [beat] (snapped) on [channelId]. */
    fun placeClip(channelId: Int, beat: Double): Boolean {
        val b = brush
        if (b == null) {
            message = "Pick a sample in the Samples tab first, then tap the timeline to place it."
            return false
        }
        if (channelId == MASTER_ID) {
            message = "Master holds no clips. Place sounds on a channel under it."
            return false
        }
        val start = snapBeat(beat)
        if (project.clips.any { it.channelId == channelId && it.sampleId == b.sampleId && it.startBeat == start }) return false
        update { p ->
            val samples = if (p.sample(b.sampleId) == null) {
                val (name, uri) = pendingNames[b.sampleId] ?: return@update p
                p.samples + SampleRef(b.sampleId, uri, name)
            } else p.samples
            val clip = Clip(p.nextId, channelId, b.sampleId, start)
            selectedClipId = clip.id
            p.copy(samples = samples, clips = p.clips + clip, nextId = p.nextId + 1)
        }
        pendingNames.remove(b.sampleId)
        selectedChannelId = channelId
        return true
    }

    fun clipAt(channelId: Int, beat: Double): Clip? =
        project.clips.lastOrNull { it.channelId == channelId && beat >= it.startBeat && beat < it.startBeat + clipBeats(it.sampleId) }

    fun moveClip(clipId: Int, startBeat: Double, coalesce: String) = update(coalesce) { p ->
        p.copy(clips = p.clips.map { if (it.id == clipId) it.copy(startBeat = max(0.0, startBeat)) else it })
    }

    fun deleteClip(clipId: Int) = update { p -> p.copy(clips = p.clips.filter { it.id != clipId }) }

    fun duplicateClip(clipId: Int) = update { p ->
        val c = p.clips.firstOrNull { it.id == clipId } ?: return@update p
        val len = clipBeats(c.sampleId)
        // Next grid position after the clip ends.
        val start = kotlin.math.ceil((c.startBeat + len) / snap.beats - 1e-9) * snap.beats
        val copy = c.copy(id = p.nextId, startBeat = start)
        selectedClipId = copy.id
        p.copy(clips = p.clips + copy, nextId = p.nextId + 1)
    }

    fun setClipGain(clipId: Int, db: Float) = update("clipgain$clipId") { p ->
        p.copy(clips = p.clips.map { if (it.id == clipId) it.copy(gainDb = db) else it })
    }

    fun selectBrushFromClip(clip: Clip) {
        brush = Brush(clip.sampleId, sampleName(clip.sampleId))
    }

    // ---- Library ----------------------------------------------------------

    fun addFolder(uri: Uri) {
        runCatching { library.addFolder(uri) }.onFailure { message = "Couldn't open that folder." }
        libraryVersion++
    }

    fun removeFolder(uri: Uri) {
        library.removeFolder(uri)
        libraryVersion++
    }

    fun importFiles(uris: List<Uri>) {
        viewModelScope.launch {
            val n = library.import(uris)
            libraryVersion++
            message = if (n == 1) "Imported 1 sample into My Samples" else "Imported $n samples into My Samples"
        }
    }

    // ---- Project files ----------------------------------------------------

    fun newProject() {
        NativeEngine.stop()
        NativeEngine.setPosition(0.0)
        undoStack.addLast(project)
        redoStack.clear()
        apply(project, Project.template())
        selectedChannelId = 1
    }

    private fun loadProject(): Project = runCatching {
        json.decodeFromString(Project.serializer(), projectFile.readText())
    }.getOrNull()?.takeIf { it.channel(MASTER_ID) != null } ?: Project.template()

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(1500)
            saveNow()
        }
    }

    /** Writes the project to disk right away, e.g. before the app is replaced by an update. */
    fun saveNow() {
        val text = json.encodeToString(Project.serializer(), project)
        runCatching {
            val tmp = File(projectFile.parentFile, "project.json.tmp")
            tmp.writeText(text)
            tmp.renameTo(projectFile)
        }
    }

    // ---- Export -----------------------------------------------------------

    fun export(uri: Uri, bits: Int) {
        if (project.clips.isEmpty()) {
            message = "Nothing to export yet. Place some clips first."
            return
        }
        NativeEngine.stop()
        exportProgress = 0f
        viewModelScope.launch {
            val poll = launch {
                while (isActive) {
                    exportProgress = NativeEngine.exportProgress()
                    delay(100)
                }
            }
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = getApplication<Application>().contentResolver
                    val pfd = runCatching { resolver.openFileDescriptor(uri, "wt") }.getOrNull()
                        ?: resolver.openFileDescriptor(uri, "w")
                    pfd?.use { NativeEngine.exportWav(it.fd, bits, 0.5) } ?: false
                }.getOrDefault(false)
            }
            poll.cancel()
            exportProgress = -1f
            message = if (ok) "Exported! Your track is saved and ready to share." else "Export failed. Try another location."
        }
    }
}
