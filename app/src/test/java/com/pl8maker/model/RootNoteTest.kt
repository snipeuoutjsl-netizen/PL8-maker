package com.pl8maker.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RootNoteTest {
    @Test fun readsKeysFromNames() {
        assertEquals(62, rootNoteFromName("Growl Yoi - D.wav"))
        assertEquals(66, rootNoteFromName("bass_F#m.wav"))
        assertEquals(63, rootNoteFromName("Pad (Eb).flac"))
        assertEquals(69, rootNoteFromName("Reese A min.wav"))
        assertEquals(71, rootNoteFromName("Lead - B.wav"))
        assertEquals(71, rootNoteFromName("Lead - Cb.wav"))
    }

    @Test fun ignoresNamesWithoutKey() {
        assertNull(rootNoteFromName("Kick - Punchy.wav"))
        assertNull(rootNoteFromName("Snare.wav"))
        assertNull(rootNoteFromName("Big Drop.wav"))
    }
}
