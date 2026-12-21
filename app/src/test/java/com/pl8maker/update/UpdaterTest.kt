package com.pl8maker.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdaterTest {
    private val release = """
        {"tag_name":"build-main","body":"Build 42: Add the in-app updater\n\nAlready have PL8 maker? ...",
         "assets":[
           {"name":"PL8-maker-b42-abc1234.apk","size":12345,"browser_download_url":"https://github.com/x/y/releases/download/build-main/PL8-maker-b42-abc1234.apk","extra":1},
           {"name":"notes.txt","size":3,"browser_download_url":"https://example.com/n"}
         ]}
    """.trimIndent()

    @Test fun findsNewerBuild() {
        val info = Updater.parse(release, current = 7)!!
        assertEquals(42, info.build)
        assertEquals("Add the in-app updater", info.notes)
        assertEquals(12345L, info.sizeBytes)
        assertEquals(true, info.apkUrl.endsWith("PL8-maker-b42-abc1234.apk"))
    }

    @Test fun sameOrOlderBuildIsNotAnUpdate() {
        assertNull(Updater.parse(release, current = 42))
        assertNull(Updater.parse(release, current = 50))
    }

    @Test fun oldStyleNamesAreIgnored() {
        val old = """{"assets":[{"name":"PL8-maker-f62ec41.apk","size":1,"browser_download_url":"u"}]}"""
        assertNull(Updater.parse(old, current = 1))
    }
}
