package com.pl8maker.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.pow

/** Id of the Master channel. Every other channel lives somewhere under it. */
const val MASTER_ID = 0

@Serializable
data class Channel(
    val id: Int,
    /** Parent channel id; null only for Master. */
    val parentId: Int?,
    val name: String,
    val color: Long,
    val volumeDb: Float = 0f,
    /** -1 = hard left, 0 = centre, +1 = hard right. */
    val pan: Float = 0f,
    val mute: Boolean = false,
    val solo: Boolean = false,
    /** Sub-channels hidden in the channel list. */
    val collapsed: Boolean = false,
    /** Plays the notes of pattern clips on this channel. */
    val instrument: Instrument? = null,
    /** Ducks this channel whenever another one (usually the kick) hits. */
    val sidechain: Sidechain? = null,
) {
    val isMaster: Boolean get() = parentId == null
}

/**
 * Sidechain "pump": the channel turns down by [amount] each time [sourceId]
 * hits, then comes back up over [releaseMs]. Kept when switched off, so the
 * settings come back when it's switched on again.
 */
@Serializable
data class Sidechain(
    val sourceId: Int,
    val enabled: Boolean = true,
    /** 0..1: how far it ducks. */
    val amount: Float = 0.8f,
    val releaseMs: Float = 180f,
)

@Serializable
data class SampleRef(
    val id: Int,
    /** content:// or file:// URI of the audio file. */
    val uri: String,
    val name: String,
)

/**
 * Something placed on the timeline: either an audio clip (one sample) or a
 * pattern clip (notes for the channel's instrument).
 */
@Serializable
data class Clip(
    val id: Int,
    val channelId: Int,
    /** The sample an audio clip plays; -1 for a pattern clip. */
    val sampleId: Int = -1,
    val startBeat: Double,
    val gainDb: Float = 0f,
    /** Notes of a pattern clip (null for audio clips). */
    val notes: List<Note>? = null,
    /** Length of a pattern clip in beats. */
    val lengthBeats: Double = 4.0,
) {
    val isPattern: Boolean get() = notes != null
}

/** A note inside a pattern clip. Times are in beats from the clip's start. */
@Serializable
data class Note(
    val pitch: Int,
    val start: Double,
    val length: Double,
    val velocity: Float = 0.8f,
)

@Serializable
sealed class Instrument

/** One sample played across the keyboard, or chopped into slices. */
@Serializable
@SerialName("sampler")
data class Sampler(
    val sampleId: Int? = null,
    /** The note that plays the sample at its recorded pitch. */
    val rootNote: Int = 60,
    val transpose: Float = 0f,
    val fineCents: Float = 0f,
    val gainDb: Float = 0f,
    val attack: Float = 0.002f,
    val decay: Float = 0f,
    val sustain: Float = 1f,
    val release: Float = 0.05f,
    val start: Float = 0f,
    val end: Float = 1f,
    val mode: SamplerMode = SamplerMode.Keys,
    val mono: Boolean = false,
    val glide: Float = 0.08f,
    val sliceBy: SliceBy = SliceBy.Hits,
    val sliceCount: Int = 8,
    /** Slice start points (0..1), filled in when [mode] is Slices. */
    val slices: List<Double> = emptyList(),
) : Instrument()

enum class SamplerMode { Keys, OneShot, Slices }
enum class SliceBy { Hits, Equal }

/** 16 pads; note 36 (C1) plays pad 1, 37 pad 2, and so on. */
@Serializable
@SerialName("drums")
data class DrumRack(val pads: List<Pad> = List(16) { Pad() }) : Instrument()

@Serializable
data class Pad(
    val sampleId: Int? = null,
    val name: String = "",
    val gainDb: Float = 0f,
    val pan: Float = 0f,
    val tune: Float = 0f,
    /** Pads with the same non-zero group cut each other off (closed hat stops open hat). */
    val choke: Int = 0,
)

const val DRUM_BASE_NOTE = 36

private val noteNames = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

/** "C3" for 60, like Ableton and FL Studio. */
fun noteName(pitch: Int): String = noteNames[((pitch % 12) + 12) % 12] + (pitch / 12 - 2)

private val keyInName = Regex("""(?:^|[\s_\-(\[])([A-G])([#b♯♭]?)(?:m|min|maj)?(?=$|[\s_\-)\]])""")

/**
 * The root note written in a sample's file name, e.g. "Growl - D.wav", "bass_F#m"
 * or "Pad (Eb)". Sample packs rarely say the octave, so the note is placed in the
 * middle octave (C3–B3): play that key to hear the sample at its own pitch.
 * Returns null when the name has no key.
 */
fun rootNoteFromName(fileName: String): Int? {
    val m = keyInName.findAll(fileName.substringBeforeLast('.')).lastOrNull() ?: return null
    val base = mapOf('C' to 0, 'D' to 2, 'E' to 4, 'F' to 5, 'G' to 7, 'A' to 9, 'B' to 11).getValue(m.groupValues[1][0])
    val accidental = when (m.groupValues[2]) { "#", "♯" -> 1; "b", "♭" -> -1; else -> 0 }
    return 60 + ((base + accidental) % 12 + 12) % 12
}

fun isBlackKey(pitch: Int): Boolean = (((pitch % 12) + 12) % 12) in setOf(1, 3, 6, 8, 10)

@Serializable
data class Project(
    val name: String = "Untitled",
    val bpm: Double = 128.0,
    val beatsPerBar: Int = 4,
    val channels: List<Channel>,
    val samples: List<SampleRef> = emptyList(),
    val clips: List<Clip> = emptyList(),
    val loopEnabled: Boolean = false,
    val loopStartBeat: Double = 0.0,
    val loopEndBeat: Double = 16.0,
    val nextId: Int = 1000,
) {
    fun channel(id: Int): Channel? = channels.firstOrNull { it.id == id }
    fun children(id: Int): List<Channel> = channels.filter { it.parentId == id }
    fun sample(id: Int): SampleRef? = samples.firstOrNull { it.id == id }

    /** Every sample the track needs: clips plus instruments. */
    fun usedSampleIds(): Set<Int> {
        val ids = clips.filter { !it.isPattern }.map { it.sampleId }.toMutableSet()
        for (c in channels) {
            when (val inst = c.instrument) {
                is Sampler -> inst.sampleId?.let { ids += it }
                is DrumRack -> inst.pads.mapNotNullTo(ids) { it.sampleId }
                null -> {}
            }
        }
        return ids
    }

    /** Channels in display order: each parent followed by its sub-channels. */
    fun ordered(): List<Pair<Channel, Int>> {
        val out = ArrayList<Pair<Channel, Int>>(channels.size)
        fun walk(c: Channel, depth: Int) {
            out += c to depth
            children(c.id).forEach { walk(it, depth + 1) }
        }
        channel(MASTER_ID)?.let { walk(it, 0) }
        return out
    }

    /** Rows shown in the arrangement, skipping the insides of collapsed groups. */
    fun visibleRows(): List<Pair<Channel, Int>> {
        val out = ArrayList<Pair<Channel, Int>>()
        fun walk(c: Channel, depth: Int) {
            out += c to depth
            if (!c.collapsed) children(c.id).forEach { walk(it, depth + 1) }
        }
        channel(MASTER_ID)?.let { walk(it, 0) }
        return out
    }

    /** The channel and every channel below it. */
    fun subtreeIds(id: Int): Set<Int> {
        val out = mutableSetOf(id)
        var frontier = listOf(id)
        while (frontier.isNotEmpty()) {
            frontier = channels.filter { it.parentId in frontier }.map { it.id }
            out += frontier
        }
        return out
    }

    fun depthOf(id: Int): Int {
        var d = 0
        var c = channel(id)
        while (c?.parentId != null) {
            d++
            c = channel(c.parentId!!)
        }
        return d
    }

    companion object {
        /**
         * The starting layout for a new track:
         *
         * Master
         *  ├ Drums ─ Kick, Snare, Hats & Rides, Percussion
         *  ├ Main Bass ─ Mids, Highs
         *  ├ Sustain
         *  ├ Sub
         *  ├ FX
         *  └ Vox
         */
        fun template(): Project {
            var next = 1
            val list = mutableListOf(Channel(MASTER_ID, null, "Master", Palette.MASTER))
            fun add(parent: Int, name: String, color: Long): Int {
                val id = next++
                list += Channel(id, parent, name, color)
                return id
            }
            val drums = add(MASTER_ID, "Drums", Palette.colors[0])
            add(drums, "Kick", Palette.colors[0])
            add(drums, "Snare", Palette.colors[0])
            add(drums, "Hats & Rides", Palette.colors[0])
            add(drums, "Percussion", Palette.colors[0])
            val bass = add(MASTER_ID, "Main Bass", Palette.colors[2])
            add(bass, "Mids", Palette.colors[2])
            add(bass, "Highs", Palette.colors[2])
            add(MASTER_ID, "Sustain", Palette.colors[4])
            add(MASTER_ID, "Sub", Palette.colors[3])
            add(MASTER_ID, "FX", Palette.colors[6])
            add(MASTER_ID, "Vox", Palette.colors[8])
            return Project(channels = list, nextId = 1000)
        }
    }
}

object Palette {
    const val MASTER = 0xFFB0B8C8
    val colors = listOf(
        0xFFFF5C5C, // red
        0xFFFF9F43, // orange
        0xFFFFD93D, // yellow
        0xFF6BCB77, // green
        0xFF4D96FF, // blue
        0xFF2EC4B6, // teal
        0xFF9B5DE5, // purple
        0xFFF15BB5, // pink
        0xFF00BBF9, // sky
        0xFFC0C0C0, // grey
    )
}

fun dbToGain(db: Float): Float = if (db <= MIN_DB) 0f else 10f.pow(db / 20f)

/** Fader bottom: treated as silence. */
const val MIN_DB = -60f
const val MAX_DB = 6f
