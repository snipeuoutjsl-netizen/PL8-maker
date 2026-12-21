package com.pl8maker.model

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
) {
    val isMaster: Boolean get() = parentId == null
}

@Serializable
data class SampleRef(
    val id: Int,
    /** content:// or file:// URI of the audio file. */
    val uri: String,
    val name: String,
)

@Serializable
data class Clip(
    val id: Int,
    val channelId: Int,
    val sampleId: Int,
    val startBeat: Double,
    val gainDb: Float = 0f,
)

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
