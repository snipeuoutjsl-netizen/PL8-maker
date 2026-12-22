package com.pl8maker.midi

import org.junit.Assert.assertEquals
import org.junit.Test

class MidiNoteParserTest {
    private fun parse(vararg bytes: Int): List<Pair<Int, Float>> {
        val out = mutableListOf<Pair<Int, Float>>()
        val p = MidiNoteParser { pitch, vel -> out += pitch to vel }
        val b = ByteArray(bytes.size) { bytes[it].toByte() }
        p.onSend(b, 0, b.size, 0)
        return out
    }

    @Test fun noteOnAndOff() {
        assertEquals(listOf(60 to 1f, 60 to 0f), parse(0x90, 60, 127, 0x80, 60, 40))
    }

    @Test fun runningStatusAndZeroVelocityOff() {
        // One status byte, then three notes; velocity 0 is a release.
        assertEquals(listOf(62 to 1f, 65 to 1f, 62 to 0f), parse(0x91, 62, 127, 65, 127, 62, 0))
    }

    @Test fun ignoresClockAndOtherMessages() {
        // Clock in the middle of a note, a control change, then a note.
        assertEquals(listOf(50 to 1f), parse(0xB0, 64, 127, 0x90, 50, 0xF8, 127))
    }
}
