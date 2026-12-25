package com.halo.music.online

import com.halo.music.account.LastFm
import com.halo.music.library.Song
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SourcesTest {
    private fun song(title: String, artist: String, seconds: Int) = Song(1, title, artist, "", 1, seconds * 1000L, 0, 0, 0, "")

    @Test fun aSourcesTrackIdMayHoldColons() = assertEquals("ab12" to "album:7:track", Sources.parts("src:ab12:album:7:track"))
    @Test fun aYouTubeIdIsNotASource() { assertNull(Sources.parts("dQw4w9WgXcQ")); assertEquals("dQw4w9WgXcQ", Sources.fileName("dQw4w9WgXcQ")) }
    @Test fun aFileNameNeverLeavesItsFolder() = assertTrue(Regex("s[0-9a-f]{32}").matches(Sources.fileName("src:x:/../../etc/passwd")))
    @Test fun idsStayAsTheyWere() { var h = 7L; "abc".forEach { h = h * 31 + it.code }; assertEquals(-(h and Long.MAX_VALUE) - 1, Sources.songId("abc")) }

    @Test fun namesComeFromFilesAndFolders() {
        assertEquals(Triple("Daft Punk", "One More Time", "Discovery"), Sources.named("/Music/Daft%20Punk/Discovery/01%20-%20One%20More%20Time.flac"))
        assertEquals(Triple("Daft Punk", "Aerodynamic", "Loose"), Sources.named("/Loose/Daft Punk - Aerodynamic.mp3"))
    }

    @Test fun onlyTheSameRecordingMatches() {
        val wanted = song("Blinding Lights", "The Weeknd", 200)
        assertTrue(Sources.same(wanted, song("Blinding Lights (Official Audio)", "The Weeknd", 201)))
        assertFalse(Sources.same(wanted, song("Blinding Lights (Remix)", "The Weeknd", 200)))
        assertFalse(Sources.same(wanted, song("Blinding Lights", "The Weeknd", 240)))
        assertFalse(Sources.same(wanted, song("Blinding Lights", "Somebody Else", 200)))
    }

    @Test fun lengthsComeInSeveralShapes() = assertEquals(listOf(225_000L, 3_723_000L, 225_400L, 0L, 0L), listOf("3:45", "1:02:03", "225.4", null, "x").map(Sources::length))

    @Test fun theArchiveIsThereFromTheStart() {
        val fresh = com.halo.music.library.Settings()
        assertEquals(listOf(Sources.ARCHIVE), fresh.everySource)
        assertTrue(fresh.copy(online = false).everySource.isEmpty() && fresh.copy(freeLossless = false).everySource.isEmpty())
    }

    @Test fun filesAreKnownByTheirFirstBytes() {
        fun of(vararg b: Int) = File.createTempFile("sniff", null).run { writeBytes(ByteArray(12) { i -> b.getOrElse(i) { 0 }.toByte() }); Sources.sniff(this).also { delete() } }
        assertEquals("FLAC", of(0x66, 0x4C, 0x61, 0x43)); assertEquals("MP3", of(0xFF, 0xFB)); assertNull(of(0x1A, 0x45, 0xDF, 0xA3))
    }

    @Test fun aServerAtHomeSkipsTheProxy() {
        assertTrue(ProxyRoute.nearby("192.168.1.9") && ProxyRoute.nearby("172.20.0.1") && ProxyRoute.nearby("nas.local"))
        assertFalse(ProxyRoute.nearby("172.40.0.1") || ProxyRoute.nearby("music.youtube.com") || ProxyRoute.nearby("10.example.com"))
    }

    /** md5("api_keyKmethodauth.getTokenS") */
    @Test fun lastFmSignsInNameOrder() = assertEquals(
        java.security.MessageDigest.getInstance("MD5").digest("api_keyKmethodauth.getTokenS".encodeToByteArray()).joinToString("") { "%02x".format(it) },
        LastFm.signature(mapOf("method" to "auth.getToken", "api_key" to "K"), "S"))
}
