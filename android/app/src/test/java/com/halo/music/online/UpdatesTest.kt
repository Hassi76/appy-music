package com.halo.music.online

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdatesTest {
    private fun file(name: String, host: String = "https://github.com/x/") = """{"name":"$name","size":100,"digest":"sha256:ab","browser_download_url":"$host$name"}"""
    private fun release(tag: String, files: String, more: String = "") = """{"tag_name":"$tag","draft":false,"prerelease":false,"body":"Intro\n- **New** [Home](http://x)\n* Faster",$more"assets":[$files]}"""
    private val every = listOf("A-1.2.0-Android-arm64.apk", "A-1.2.0-Android-armv7.apk", "A-1.2.0-Android.apk", "A-1.2.0-Windows.exe").joinToString(",") { file(it) }

    @Test fun comparesVersionsAsNumbers() {
        assertTrue(Updates.newer("1.10.0", "1.9.9")); assertTrue(Updates.newer("2", "1.9")); assertFalse(Updates.newer("1.1.0", "1.1")); assertFalse(Updates.newer("1.0.9", "1.1.0"))
    }

    @Test fun picksTheFileForThisPhone() {
        val r = "[${release("v1.2.0", every)}]"
        fun name(vararg abi: String) = Updates.pick(r, "1.1.0", abi.toList())!!.url.substringAfterLast('/')
        assertEquals("A-1.2.0-Android-arm64.apk", name("arm64-v8a", "armeabi-v7a")); assertEquals("A-1.2.0-Android-armv7.apk", name("armeabi-v7a", "armeabi")); assertEquals("A-1.2.0-Android.apk", name("x86_64"))
        val u = Updates.pick(r, "1.1.0", listOf("x86_64"))!!
        assertEquals("ab", u.sha256); assertEquals(listOf("New Home", "Faster"), u.notes)
    }

    @Test fun saysNothingWhenThereIsNothingForAndroid() {
        val abi = listOf("arm64-v8a")
        assertNull(Updates.pick("[${release("v1.1.0", every)}]", "1.1.0", abi))
        assertNull(Updates.pick("[${release("v2.0.0", file("A-2.0.0-Windows.exe"))}]", "1.1.0", abi))
        assertNull(Updates.pick("[${release("v2.0.0", every).replace("\"prerelease\":false", "\"prerelease\":true")}]", "1.1.0", abi))
        assertNull(Updates.pick("[${release("v2.0.0", file("A-Android.apk", "https://evil.example/"))}]", "1.1.0", abi))
        assertNull(Updates.pick("{}", "1.1.0", abi))
        // A newer release for the PC alone does not hide an older one that has an Android file.
        assertEquals("1.2.0", Updates.pick("[${release("v1.3.0", file("A-1.3.0-Windows.exe"))},${release("v1.2.0", every)}]", "1.1.0", abi)?.version)
    }
}
