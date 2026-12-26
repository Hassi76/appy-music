package com.halo.music.online

import com.halo.music.library.Song
import com.halo.music.online.PlaylistLink.Service
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaylistLinkTest {
    private val id = "37i9dQZF1DXcBWIGoYBM5M"
    private fun song(n: Long, title: String, artist: String, seconds: Int) = Song(n, title, artist, "", n, seconds * 1000L, 0, 0, 0, "", "vid$n")

    @Test fun findsTheLinkInsideASharedMessage() {
        assertEquals("https://open.spotify.com/playlist/$id?si=x", PlaylistLink.linkIn("Listen to this! https://open.spotify.com/playlist/$id?si=x"))
        assertEquals("https://open.spotify.com/playlist/$id", PlaylistLink.linkIn("open.spotify.com/playlist/$id"))
        assertEquals("spotify:playlist:$id", PlaylistLink.linkIn(" spotify:playlist:$id "))
        assertNull(PlaylistLink.linkIn("my playlist"))
    }

    @Test fun knowsWhereEachLinkLeads() {
        fun at(link: String) = PlaylistLink.place(link)?.let { Triple(it.service, it.id, it.album) }
        assertEquals(Triple(Service.SPOTIFY, id, false), at("https://open.spotify.com/intl-de/playlist/$id?si=abc"))
        assertEquals(Triple(Service.SPOTIFY, id, true), at("https://open.spotify.com/album/$id"))
        assertEquals(Triple(Service.APPLE, "pl.u-abc123", false), at("https://music.apple.com/in/playlist/my-mix/pl.u-abc123?ls=1"))
        assertEquals(Triple(Service.APPLE, "1499378108", true), at("https://music.apple.com/us/album/after-hours/1499378108?i=5"))
        assertEquals(Triple(Service.DEEZER, "908622995", false), at("https://www.deezer.com/en/playlist/908622995"))
        assertEquals(Triple(Service.YOUTUBE, "PLabc_-1", false), at("https://music.youtube.com/playlist?list=PLabc_-1&si=q"))
        assertEquals(Triple(Service.YOUTUBE, "PLabc", false), at("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PLabc"))
    }

    @Test fun knowsJioSaavnsLinks() {
        fun at(link: String) = PlaylistLink.place(link)?.let { Triple(it.service, it.id, it.album) }
        assertEquals(Triple(Service.JIOSAAVN, "zlJfJYVuyjpxWb5,FqsjKg__", false), at("https://www.jiosaavn.com/featured/hindi-india-superhits-top-50/zlJfJYVuyjpxWb5,FqsjKg__"))
        assertEquals(Triple(Service.JIOSAAVN, "abc_", false), at("https://www.jiosaavn.com/s/playlist/123/my-mix/abc_"))
        assertEquals(Triple(Service.JIOSAAVN, "xyz_", true), at("https://www.jiosaavn.com/album/brahmastra/xyz_"))
        assertNull(at("https://www.jiosaavn.com/song/kesariya/Oy8NdQZSYFY")); assertNull(at("https://jiosaavn.com.evil.example/album/a/b"))
    }

    @Test fun readsJioSaavnsSongs() {
        val rows = Json.parseToJsonElement("""[{"type":"song","title":"Tu Mil Jaaye (From &quot;KING&quot;)","image":"http://c.saavncdn.com/a-150x150.jpg","more_info":{"duration":"315","artistMap":{"primary_artists":[{"name":"Pritam"},{"name":"Arijit Singh"}]}}},{"type":"album","title":"No"}]""")
        val t = JioSaavn.tracks(rows).single()
        assertEquals("Tu Mil Jaaye (From \"KING\")", t.title); assertEquals("Pritam, Arijit Singh", t.artist); assertEquals(315_000L, t.durationMs); assertEquals("https://c.saavncdn.com/a-500x500.jpg", t.thumb)
    }

    @Test fun takesOnlySpotifysSessionAndOnlyFromSpotify() {
        val web = com.halo.music.account.SpotifyWeb
        assertEquals("AQ-x=1", web.sessionIn("sp_t=1; sp_dc=AQ-x=1; other=2")); assertNull(web.sessionIn("sp_t=1; not_sp_dc=3")); assertNull(web.sessionIn("sp_dc="))
        assertTrue(web.isSpotify("https://open.spotify.com/")); listOf("http://open.spotify.com/", "https://open.spotify.com.evil.example/", "https://evilspotify.com/", null).forEach { assertTrue(!web.isSpotify(it), "$it") }
    }

    @Test fun readsAmazonMusic() {
        val at = PlaylistLink.place("https://music.amazon.in/user-playlists/a322b42ca2d04f40b5cab88dec96bcb7sune?ref=dm_sh")!!
        assertEquals(Service.AMAZON to "https://music.amazon.in/embed/a322b42ca2d04f40b5cab88dec96bcb7sune", at.service to at.url)
        assertEquals("https://music.amazon.co.uk/embed/B0ABCDEF12", PlaylistLink.place("https://music.amazon.co.uk/albums/B0ABCDEF12?trackAsin=B0X")?.url)
        listOf("https://music.amazon.com.evil.example/playlists/B0ABCDEF12", "https://www.amazon.com/playlists/B0ABCDEF12", "https://music.amazon.com/artists/B0ABCDEF12").forEach { assertNull(PlaylistLink.place(it), it) }
        val page = """<a id="contentTitle" class="x">Rock &#x27;n&#x27; Roll</a><span> 3 songs </span><ul id="tracksContainer"><li class="trackItem a"><div class="trackListTitle truncate"> <a href="#"> Adorn &amp; Co </a></div><div class="trackListArtist truncate"><a href="#"> Miguel </a></div></li><li class="trackItem b"><div class="trackListTitle truncate"><a>Two [Explicit]</a></div><div class="trackListArtist truncate"><a>B</a></div></li></ul>"""
        val list = PlaylistLink.amazon(page)
        assertEquals("Rock 'n' Roll", list.name); assertTrue(list.cutShort); assertEquals(listOf("Adorn & Co" to "Miguel", "Two" to "B"), list.tracks.map { it.title to it.artist })
    }

    @Test fun refusesWhatIsNotAPlaylistOrOnlyLooksLikeOne() {
        listOf("https://open.spotify.com/track/$id", "https://open.spotify.com.evil.example/playlist/$id", "https://evilspotify.com/playlist/$id", "ftp://open.spotify.com/playlist/$id",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ", "https://example.com/playlist/$id", "http://127.0.0.1/playlist?list=PLabc").forEach { assertNull(PlaylistLink.place(it), it) }
        assertFailsWith<IOException> { runBlocking { PlaylistLink.read("hello") { error("not asked") } } }
    }

    @Test fun readsSpotifysPage() {
        val html = """<script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{"name":"Hits","trackList":[{"title":"One","subtitle":"A,${'\u00a0'}B","duration":225834},{"title":"","subtitle":"x"}]}},"settings":{"session":{"accessToken":"pass"}}}}}}</script>"""
        val (list, token) = PlaylistLink.embed(html)
        assertEquals("Hits", list.name); assertEquals("pass", token)
        assertEquals(listOf(Triple("One", "A, B", 225834L)), list.tracks.map { Triple(it.title, it.artist, it.durationMs) })
        assertFailsWith<IOException> { PlaylistLink.embed("""<script id="__NEXT_DATA__">{"props":{"pageProps":{"status":404}}}</script>""") }
        assertFailsWith<IOException> { PlaylistLink.embed("<html></html>") }
    }

    @Test fun readsTheRestOfALongSpotifyPlaylist() {
        val page = Json.parseToJsonElement("""{"totalCount":102,"items":[{"itemV2":{"data":{"name":"Good Times","artists":{"items":[{"profile":{"name":"CHIC"}}]},"trackDuration":{"totalMilliseconds":495400}}}},{"itemV2":{"data":{"__typename":"NotFound"}}}]}""")
        val (tracks, seen) = PlaylistLink.pageOf(page)
        assertEquals(2, seen); assertEquals(listOf("Good Times" to 495400L), tracks.map { it.title to it.durationMs })
    }

    @Test fun readsAppleMusicsPage() {
        val html = """<meta property="og:title" content="Tom &amp; Co by Me on Apple Music"><script type="application/json" id="serialized-server-data">{"data":[{"data":{"sections":[{"items":[{"title":"One","artistName":"A","duration":241562},{"title":"Header"}]}]}}]}</script>"""
        val list = PlaylistLink.apple(html)
        assertEquals("Tom & Co by Me", list.name); assertEquals(listOf("One"), list.tracks.map { it.title })
    }

    @Test fun readsDeezer() = assertEquals(listOf("Hey Jude" to 425000L), PlaylistLink.deezerPage(Json.parseToJsonElement("""{"data":[{"title":"Hey Jude","duration":425,"artist":{"name":"The Beatles"}}]}""")).map { it.title to it.durationMs })

    @Test fun picksTheRecordingAndNotARemixOrAStranger() {
        val wanted = LinkedTrack("Blinding Lights", "The Weeknd", 200_000)
        assertEquals(2L, PlaylistLink.pick(wanted, listOf(song(1, "Blinding Lights (Remix)", "The Weeknd", 200), song(2, "Blinding Lights", "The Weeknd", 201)))?.id)
        assertEquals(3L, PlaylistLink.pick(LinkedTrack("Here Comes The Sun - Remastered 2009", "The Beatles", 185_733), listOf(song(3, "Here Comes The Sun (Remastered 2009)", "The Beatles", 186)))?.id)
        assertNull(PlaylistLink.pick(wanted, listOf(song(4, "Something Else", "Somebody", 200))))
        assertNull(PlaylistLink.pick(wanted, emptyList()))
    }

    @Test fun keepsTheOrderAndCarriesOnPastAFailure() = runBlocking {
        val tracks = (1..12).map { LinkedTrack("Song $it", "Artist", 100_000) }
        val found = PlaylistLink.match(tracks, { q -> if (q.startsWith("Song 5 ")) emptyList() else { val n = q.removePrefix("Song ").substringBefore(' ').toLong(); kotlinx.coroutines.delay(20 - n); listOf(song(n, "Song $n", "Artist", 100)) } }) { _, _, _ -> }
        assertEquals((1L..12L).map { if (it == 5L) null else it }, found.map { it.song?.id })
    }

    @Test fun aDroppedConnectionIsTriedAgainAndNeverCalledAMissingSong() = runBlocking {
        val asked = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val tracks = listOf("Shaky", "Dead", "Unknown", "Fine").map { LinkedTrack(it, "Artist", 100_000) }
        val found = PlaylistLink.match(tracks, { q ->
            val n = asked.merge(q, 1, Int::plus)!!
            when (q.substringBefore(' ')) { "Shaky" -> if (n < 3) throw IOException("reset") else listOf(song(1, "Shaky", "Artist", 100)); "Dead" -> throw IOException("reset"); "Unknown" -> emptyList(); else -> listOf(song(4, "Fine", "Artist", 100)) }
        }, listOf(1, 1, 1)) { _, _, _ -> }
        assertEquals(listOf(1L to false, null to true, null to false, 4L to false), found.map { it.song?.id to it.failed })
        assertEquals("The connection dropped. Check the internet and try again.", PlaylistLink.said(java.net.UnknownHostException("music.apple.com")))
    }

    @Test fun saysSoWhenSearchesAreBeingRefused() = runBlocking {
        val tries = java.util.concurrent.atomic.AtomicInteger()
        val told = java.util.Collections.synchronizedList(ArrayList<Boolean>())
        val found = PlaylistLink.match((1..8).map { LinkedTrack("Song", "Artist", 100_000) }, { if (tries.incrementAndGet() <= 12) throw IOException("403") else listOf(song(1, "Song", "Artist", 100)) }, listOf(5, 5, 5)) { _, _, slow -> told += slow }
        assertTrue(true in told && !told.last()); assertTrue(found.all { it.song != null })
    }

    /** Against the real services. Runs only when asked: LIVE_LINKS=1. */
    @Test fun theRealServicesStillAnswer() {
        if (System.getenv("LIVE_LINKS") != "1") return
        runBlocking {
            mapOf("https://open.spotify.com/playlist/5Rrf7mqN8uus2AaQQQNdc1" to 400, "https://open.spotify.com/album/4yP0hdKOZPNshxUOjY0cZj" to 14, "https://music.apple.com/us/playlist/todays-hits/pl.f4d106fed2bd41149aaacabb233eb5eb" to 40, "https://www.deezer.com/en/playlist/908622995" to 40, "https://www.jiosaavn.com/featured/hindi-india-superhits-top-50/zlJfJYVuyjpxWb5,FqsjKg__" to 40, "https://music.amazon.com/user-playlists/b96b2b7450c94b8e9b4d71af1ab32d3asune" to 100).forEach { (link, least) ->
                val list = PlaylistLink.read(link) { error("YouTube") }
                println("LIVE ${list.service} | ${list.name} | ${list.tracks.size} | cut ${list.cutShort} | ${list.tracks.last().let { "${it.title} - ${it.artist} ${it.durationMs}" }}")
                assertTrue(list.tracks.size >= least && (list.tracks.all { it.durationMs > 0 } || list.service == "Amazon Music"), link)
            }
        }
    }
}
