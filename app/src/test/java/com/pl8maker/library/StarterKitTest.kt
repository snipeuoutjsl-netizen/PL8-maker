package com.pl8maker.library

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StarterKitTest {
    /** Renders the kit; set PL8_KIT_DIR to keep the files for listening. */
    @Test
    fun rendersEverySound() {
        val dir = System.getenv("PL8_KIT_DIR")?.let(::File) ?: createTempDir()
        dir.deleteRecursively()
        StarterKit.ensure(dir)
        val wavs = dir.walkTopDown().filter { it.extension == "wav" }.toList()
        assertTrue("expected the whole kit, got ${wavs.size}", wavs.size >= 22)
        for (w in wavs) assertTrue("${w.name} is empty", w.length() > 1000)
    }
}
