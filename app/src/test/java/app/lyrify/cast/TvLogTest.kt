package app.lyrify.cast

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.lyrify.overnight.AiRunLog
import java.io.File
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The log of a TV session: what each call writes, what never gets in, and that it stays small. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TvLogTest {
    @get:Rule
    val folder = TemporaryFolder()

    private var now = 5_000L
    private val file: File get() = File(folder.root, "cast/tv.log")

    private fun log(scope: CoroutineScope = CoroutineScope(Dispatchers.Unconfined), maxBytes: Long = TvLog.MAX_BYTES) =
        TvLog(AiRunLog(file, clock = { 0 }, zone = ZoneOffset.UTC, maxBytes = maxBytes), "KJB 1", scope) { now }

    /** What is kept, without each line's time. */
    private fun TvLog.lines(): List<String> = text().lines().filter { it.isNotEmpty() }.map { it.removePrefix("01-01 00:00:00 ") }

    private fun playing(answered: Long, uid: Long, positionMs: Long, durationMs: Long? = 200_000) = TvReport(answered, TvDoing.PLAYING, uid, positionMs, durationMs)

    @Test
    fun `a session from the pick to the way back, each step once`() {
        val log = log()
        log.state(TvState.Phone(near = true))
        log.state(TvState.Connecting("Wren's TV"))
        log.state(TvState.On(null))
        log.state(TvState.On("Wren's TV"))
        log.state(TvState.On("Wren's TV", TvStuck(7, TvTrouble.CANT_PLAY)))
        log.state(TvState.Lost("Wren's TV"))
        log.state(TvState.Phone(near = false, left = TvLeft.LOST))
        log.state(TvState.Phone(near = true, left = TvLeft.LOST))

        assertEquals(
            listOf("KJB 1", "connecting", "on the TV", "on the TV, stuck: CANT_PLAY", "connection broken", "on the phone, LOST"),
            log.lines(),
        )
    }

    @Test
    fun `leaving the TV says when it last spoke and last asked for a song, in this session alone`() {
        val log = log()
        repeat(2) { round ->
            log.state(TvState.Connecting(null))
            log.state(TvState.On(null))
            if (round == 0) log.server("cast: GET audio 206, 7 bytes")
            now += 3_000
            log.report(playing(answered = 1, uid = 7, positionMs = 3_000))
            now += 4_000
            log.state(TvState.Lost(null))
            log.state(TvState.Phone(left = TvLeft.LOST))
        }

        assertEquals(
            listOf("last word from the TV 4000 ms ago, last asked for a song 7000 ms ago", "last word from the TV 4000 ms ago, last asked for a song never"),
            log.lines().filter { it.startsWith("last") },
        )
    }

    @Test
    fun `a load is asked and answered with its time, whatever older reports come between`() {
        val log = log()
        log.load(4, "audio/MP4", 30L * 1024 * 1024, 15_000, play = true)
        now += 200
        log.report(playing(answered = 3, uid = 6, positionMs = 90_000))
        now += 112
        log.report(playing(answered = 4, uid = 7, positionMs = 15_001))
        now += 100
        log.report(playing(answered = 5, uid = 7, positionMs = 15_101))

        assertEquals(listOf("load 4: audio/mp4, under 50 MB, playing from 15000 ms", "load 4 answered after 312 ms", "PLAYING at 15001 ms"), log.lines())
    }

    @Test
    fun `the size is a class, never the file's own`() {
        val log = log()
        listOf(0L, 1_048_575L, 1_048_576L, 104_857_599L, 104_857_600L).forEach { log.load(1, "audio/flac", it, 0, play = false) }

        assertEquals(listOf("under 1 MB", "under 1 MB", "under 5 MB", "under 100 MB", "100 MB or more"), log.lines().map { it.removePrefix("load 1: audio/flac, ").removeSuffix(", paused from 0 ms") })
    }

    @Test
    fun `the place is written once a minute, and at each change`() {
        val log = log()
        repeat(25) {
            log.report(playing(answered = 1, uid = 7, positionMs = it * 5_000L))
            now += 5_000
        }
        log.report(TvReport(1, TvDoing.PAUSED, 7, 121_000))

        assertEquals(listOf("PLAYING at 0 ms", "PLAYING at 60000 ms", "PLAYING at 120000 ms", "PAUSED at 121000 ms"), log.lines())
    }

    @Test
    fun `why a song ended, by itself or not`() {
        val log = log()
        log.report(playing(answered = 1, uid = 7, positionMs = 191_000))
        log.report(playing(answered = 1, uid = 8, positionMs = 0))
        log.report(TvReport(1, TvDoing.PLAYING, null, null, theirs = true))
        log.report(playing(answered = 1, uid = 9, positionMs = 40, durationMs = null))
        log.report(TvReport(1, TvDoing.IDLE, null, 0, idle = TvIdle.FINISHED))

        assertEquals(
            listOf(
                "PLAYING at 191000 ms", "song over, last heard of at 191000 ms, near its end",
                "PLAYING at 0 ms", "song over, last heard of at 0 ms, not near its end",
                "PLAYING, somebody else's, place unknown",
                "PLAYING at 40 ms", "song over, last heard of at 40 ms, its length unknown",
                "IDLE FINISHED at 0 ms",
            ),
            log.lines(),
        )
    }

    @Test
    fun `the server's lines are told once a song each, without a file's size`() {
        val log = log()
        val stranger = "cast: hung up on IPv4, same network, not the phone's own address, "
        log.server(stranger + "nothing handed out yet")
        log.load(1, "audio/mpeg", 5, 0, play = true)
        now += 180
        repeat(3) {
            log.server("cast: GET audio 206, ${131_072 + it} bytes")
            log.server(stranger + "${200 + it} ms after the last hand-out")
        }
        log.server("cast: GET audio 206, 7 bytes, last")
        log.server("cast: connection ended, SocketException")
        log.load(2, "audio/mpeg", 5, 0, play = true)
        log.server("cast: GET audio 206, 131072 bytes")

        assertEquals(
            listOf(
                "server: hung up on IPv4, same network, not the phone's own address, nothing handed out yet, before any load",
                "server: GET audio 206, 180 ms after the load",
                "server: hung up on IPv4, same network, not the phone's own address, 200 ms after the last hand-out, 180 ms after the load",
                "server: GET audio 206, last, 180 ms after the load",
                "server: connection ended, SocketException, 180 ms after the load",
                "server: GET audio 206, 0 ms after the load",
            ),
            log.lines().filter { "server" in it },
        )
    }

    @Test
    fun `of Google's library the log takes codes, times and an exception's name, and nothing else`() {
        val lines = listOf(
            "Google's library did not start (Google Play services: 2)", "Google's library did not start (IllegalStateException)",
            "Google's library did not start (no answer in 10000 ms)", "no volume (IOException)", "ended, 2156, reason 2, asked false",
            "looking for the TV again", "the TV is there again, 21000 ms after the break",
            "Google Play services aren't ready, 18", "Google Play services are ready",
            "the phone refused the network callback, asked again each minute", "the phone took the network callback",
        )
        val log = log()
        (lines + listOf("TV picked, Wren's TV", "load 1 failed, Paper Lantern", "no volume (http://192.0.2.1/a)")).forEach { log.google("cast: $it") }
        assertEquals(lines + List(3) { "another line of Google's library" }, log.lines())
    }

    @Test
    fun `of a DLNA TV the log takes codes, counts and times, and nothing else`() {
        val lines = listOf(
            "searched, 3 answers of players, 12 refused", "the search broke off, SocketException", "a player found, pause true, jumps false, volume true",
            "on a home network, sockets tied false, VPN true", "sockets tied false from now on", "held back, a VPN's route covers the TV", "held back, the VPN's routes not told", "held back, sockets not tied and no VPN on",
            "held back, the Wi-Fi has gone", "held back, the VPN goes by mobile data",
            "a player not read, STATUS 404", "a player not read, NO_XML", "SetAVTransportURI done, 812 ms", "the song plays from its start", "Seek failed, 20 ms, REFUSED 710", "SetVolume failed, 5001 ms, SocketTimeoutException", "SetMute done, 12 ms",
            "the phone refused the network callback, asked again each minute", "the phone took the network callback",
        )
        val log = log()
        (lines + listOf("a player found, Wren's TV", "Play failed, 3 ms, Paper Lantern", "a player not read, http://192.0.2.1/a", "Play failed, 3 ms, REFUSED uuid:7", "the song plays from Paper Lantern", "GetVolume done, 5 ms", "held back, 192.0.2.0/24 covers the TV")).forEach { log.dlna("cast: $it") }
        assertEquals(lines + List(7) { "another line of a DLNA TV" }, log.lines())
    }

    @Test
    fun `of a DLNA TV's queue the log takes codes, counts and times too, and nothing else`() {
        val lines = listOf(
            "TV picked", "no connection, 15012 ms after the pick", "connected, 812 ms after the pick", "call 7 refused, unchanged true, the TV has run out",
            "call 7 refused, unchanged false, NOT_SILENT", "call 7 refused, unchanged true, DLNA_REFUSED 710", "load 3 failed, DLNA_SocketTimeoutException", "load 3 failed, NO_ANSWER",
            "the TV hasn't taken its first song, 3000 ms", "the song stands, UNHEARD", "the volume doesn't move, taken as fixed",
            "the TV's volume is 0 of 100", "volume 45 sent, 30 heard, of 60", "volume 45 sent, none heard, of 60", "the TV tells no volume, DLNA_REFUSED 501",
            "the TV's mute is true", "the TV tells no mute, DLNA_NO_XML",
            "connection broke", "looking for the TV again", "connection back after 4012 ms", "the connection ended, asked true",
        )
        val log = log()
        (lines + listOf("Wren's TV picked", "load 3 failed, Paper Lantern", "call 7 refused, unchanged true, http://192.0.2.1/a", "the song stands, PAPER_LANTERN", "connection broke, 192.0.2.1", "the TV's volume is Paper Lantern", "the TV tells no volume, http://192.0.2.1/a")).forEach { log.dlna("cast: $it") }
        assertEquals(lines + List(7) { "another line of a DLNA TV" }, log.lines())
    }

    @Test
    fun `each line the server writes is told in its own words`() {
        val lines = listOf(
            "GET application 206, last", "HEAD image 200", "404", "hung up on IPv4, another network, the phone's own address, nothing handed out yet",
            "hung up on IPv4, unknown network, not the phone's own address, nothing handed out yet",
            "hung up on an unknown one, networks not read, SocketException", "strangers hung up on: 3, connections beyond 8 threads: 1",
            "the connection that stood still longest made room", "no connection taken, SocketException", "not opened, FileNotFoundException",
            "a song not read, InterruptedIOException", "no server, BindException", "no server, the TV has the phone's own address",
            "the phone refused the network callback, asked again each minute", "the phone took the network callback",
        )
        val log = log()
        lines.forEach { log.server("cast: $it") }

        assertEquals(lines.map { "server: $it, before any load" }, log.lines().filter { "server" in it })
    }

    @Test
    fun `a line whose counts grew is the same kind, and another answer is another`() {
        val log = log()
        for (strangers in 3..5) log.server("cast: strangers hung up on: $strangers, connections beyond 24 threads: ${strangers - 3}")
        for (code in listOf(206, 404, 206)) log.server("cast: GET audio $code, 7 bytes")

        assertEquals(
            listOf("strangers hung up on: 3, connections beyond 24 threads: 0", "GET audio 206", "GET audio 404").map { "server: $it, before any load" },
            log.lines().filter { "server" in it },
        )
    }

    @Test
    fun `a song that follows by itself has its type told and a clock of its own`() {
        val log = log()
        log.load(1, "audio/mpeg", 5, 0, play = true)
        log.append(8, "audio/FLAC", 30L * 1024 * 1024)
        log.append(9, "Paper Lantern", 5)
        log.report(playing(answered = 2, uid = 7, positionMs = 0))
        log.server("cast: GET audio 206, 7 bytes")
        now += 200_000
        log.report(playing(answered = 2, uid = 8, positionMs = 40))
        now += 90
        log.server("cast: GET audio 206, 7 bytes")
        log.report(playing(answered = 2, uid = 9, positionMs = 0))

        val lines = log.lines()
        assertEquals(listOf("next song: audio/flac, under 50 MB", "next song: another type, under 1 MB"), lines.filter { "next" in it })
        assertEquals(listOf("server: GET audio 206, 0 ms after the load", "server: GET audio 206, 90 ms after the song's start"), lines.filter { "server" in it })
    }

    @Test
    fun `a song the TV gave up before telling of it has its own type, told once`() {
        val log = log()
        log.load(1, "audio/mpeg", 5, 0, play = true)
        log.append(8, "audio/flac", 30L * 1024 * 1024)
        log.report(playing(answered = 1, uid = 7, positionMs = 0))
        log.failed(8, "2100 LOAD_FAILED")
        log.report(playing(answered = 1, uid = 8, positionMs = 0))

        assertEquals(
            listOf("PLAYING at 0 ms", "song over, last heard of at 0 ms, not near its end", "next song: audio/flac, under 50 MB", "song failed, code 2100 LOAD_FAILED", "PLAYING at 0 ms"),
            log.lines().drop(2),
        )
    }

    @Test
    fun `a refused load waits for no answer, and a failure and the screen are told`() {
        val log = log()
        log.load(3, "audio/mpeg", 5, 0, play = true)
        log.refused(3, "2100")
        log.report(playing(answered = 2, uid = 7, positionMs = 9))
        log.failed(null, "LOAD_FAILED")
        log.failed(null, "2100 LOAD_FAILED null 104")
        log.failed(null, "ERROR")
        log.failed(null, null)
        log.screen(on = false)
        log.screen(on = true)

        assertEquals(listOf("call 3 refused, code 2100", "PLAYING at 9 ms", "song failed, code LOAD_FAILED", "song failed, code 2100 LOAD_FAILED null 104", "song failed, code ERROR", "song failed, no code", "screen off", "screen on"), log.lines().drop(1))
    }

    @Test
    fun `a whole session keeps no title, artist, file, address or TV's name, whatever a call is given`() {
        val log = log()
        val secrets = listOf(
            "Paper Lantern", "Kit Calloway", "Paper Lantern.mp3", "/storage/emulated/0/Music/Paper Lantern.mp3", "192.168.1.20", "fe80::1c2d",
            "http://192.168.1.20:4000/x7Yq", "Wren's TV", "LANTERN", "ERROR LANTERN 104", "2100 LANTERN", "KIT_CALLOWAY".repeat(9), "audio/mpeg; name=Paper Lantern", "GET audio 206, Paper Lantern",
        )
        secrets.forEachIndexed { call, secret ->
            log.state(TvState.Phone(near = true))
            log.state(TvState.Connecting(secret))
            log.state(TvState.On(secret))
            log.load(call.toLong(), secret, 5, 0, play = true)
            log.append(call.toLong(), secret, 5)
            log.server(secret)
            log.server("cast: not opened, $secret")
            log.report(playing(answered = call.toLong(), uid = call.toLong(), positionMs = 10))
            log.state(TvState.On(secret, TvStuck(call.toLong(), TvTrouble.CANT_PLAY)))
            log.failed(call.toLong(), secret)
            log.refused(call.toLong(), secret)
            log.screen(on = false)
            log.state(TvState.Lost(secret))
            log.state(TvState.Phone(left = TvLeft.LOST))
        }

        val text = log.text()
        listOf("next song: another type", "another code", "another line", "stuck: CANT_PLAY", "connection broken", "PLAYING", "on the phone, LOST").forEach { assertTrue(it, it in text) }
        listOf("paper", "lantern", "kit", "calloway", "mp3", "storage", "192.", "fe80", "http", "x7yq", "wren", "name=").forEach { assertFalse(it, text.contains(it, ignoreCase = true)) }
    }

    @Test
    fun `the oldest lines go, and Clear leaves nothing`() {
        val log = log(maxBytes = 1_000)
        repeat(200) { log.screen(on = it % 2 == 0) }

        assertTrue(file.parentFile!!.listFiles().orEmpty().sumOf { it.length() } < 1_100)
        assertEquals("screen off", log.lines().last())
        assertTrue(runBlocking { log.clear() })
        assertEquals("", log.text())
        assertEquals(emptyList<File>(), file.parentFile!!.listFiles().orEmpty().toList())
    }

    @Test
    fun `Clear takes the lines still waiting too, and the next one opens the log anew`() {
        val later = StandardTestDispatcher()
        val log = log(CoroutineScope(later))
        log.state(TvState.Connecting(null))
        later.scheduler.advanceUntilIdle()
        log.screen(on = false)
        val cleared = CoroutineScope(Dispatchers.Unconfined).async { log.clear() }
        later.scheduler.advanceUntilIdle()
        assertEquals("", log.text())
        assertTrue(runBlocking { cleared.await() })

        log.screen(on = true)
        log.screen(on = false)
        later.scheduler.advanceUntilIdle()
        assertEquals(listOf("KJB 1", "screen on", "screen off"), log.lines())
    }

    @Test
    fun `a log the phone doesn't let go of is not said to be cleared`() {
        val log = log()
        log.screen(on = false)
        file.parentFile!!.setWritable(false)
        try {
            assertFalse(runBlocking { log.clear() })
            assertEquals(listOf("screen off"), log.lines())
            // Not to be read either, it is there all the same.
            file.setReadable(false)
            assertFalse(runBlocking { log.clear() })
        } finally {
            file.setReadable(true)
            file.parentFile!!.setWritable(true)
        }
    }

    @Test
    fun `no call writes by itself, and the lines keep the calls' order`() {
        val later = StandardTestDispatcher()
        val log = log(CoroutineScope(later))
        log.state(TvState.Connecting(null))
        log.screen(on = false)
        assertFalse(file.exists())

        later.scheduler.advanceUntilIdle()
        assertEquals(listOf("KJB 1", "connecting", "screen off"), log.lines())
    }

    @Test
    fun `KJB has one log, in its own files`() {
        forget()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val log = TvLog.of(context)
        assertSame(log, TvLog.of(context))
        log.state(TvState.Connecting(null))

        val kept = File(context.filesDir, "cast/tv.log")
        val until = System.nanoTime() + 5_000_000_000
        while (System.nanoTime() < until && (!kept.exists() || "connecting" !in log.text())) Thread.sleep(10)
        assertTrue(log.text(), Regex("""\d\d-\d\d \d\d:\d\d:\d\d KJB \S+ \(\d+\), Android \S+ \(SDK 35\)\n\d\d-\d\d \d\d:\d\d:\d\d connecting""").matches(log.text()))
        forget()
    }

    /** The process's one log is each test's own. */
    private fun forget() = TvLog::class.java.getDeclaredField("kept").apply { isAccessible = true }.set(null, null)
}
