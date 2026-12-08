package app.lyrify.audio

import android.content.ComponentCallbacks2
import androidx.media3.common.C
import app.lyrify.library.song
import app.lyrify.player.AbPart
import app.lyrify.player.PAUSED_BUFFER_MS
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SleepTimer
import app.lyrify.player.SongState
import app.lyrify.player.SourceKind
import app.lyrify.player.keepsLoading
import app.lyrify.player.sleepAfter
import app.lyrify.player.sleepFor
import app.lyrify.settings.RememberPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Crossfade's rules as pure functions: the equal-power curves, when a fade is planned, and which changes never fade. */
class CrossfadeTest {
    // The curves

    @Test
    fun `equal power - the squares of the two gains add up to 1 all through a fade`() {
        for (step in 0..100) {
            val share = step / 100f
            val out = fadeOutGain(share)
            val incoming = fadeInGain(share)
            assertEquals("at $share", 1f, out * out + incoming * incoming, 0.0005f)
        }
        assertEquals(1f, fadeOutGain(0f), 0f)
        assertEquals(0f, fadeInGain(0f), 0f)
        assertEquals(0f, fadeOutGain(1f), 1e-6f)
        assertEquals(1f, fadeInGain(1f), 1e-6f)
        // Half way both are at -3 dB, not -6 dB as a straight line would give: no dip in loudness.
        assertEquals(0.7071f, fadeInGain(0.5f), 0.0005f)
        assertEquals(0.7071f, fadeOutGain(0.5f), 0.0005f)
        // Shares outside the fade are held at its ends.
        assertEquals(1f, fadeInGain(2f), 0f)
        assertEquals(1f, fadeOutGain(-1f), 0f)
        // Each only rises or only falls.
        val ups = (0..20).map { fadeInGain(it / 20f) }
        assertEquals(ups.sorted(), ups)
    }

    @Test
    fun `a ramp follows the curve over the time it plays, and a ramp started part way goes on from its gain`() {
        val up = Ramp(up = true, lengthMs = 6_000)
        assertEquals(0f, up.gain, 0f)
        assertEquals(fadeInGain(0.5f), up.played(3_000).gain, 1e-5f)
        assertFalse(up.played(5_999).done)
        assertTrue(up.played(6_000).done)
        assertEquals(1f, up.played(9_000).gain, 0f)
        val down = Ramp(up = false, lengthMs = 6_000)
        assertEquals(1f, down.gain, 0f)
        assertEquals(fadeOutGain(0.25f), down.played(1_000).played(500).gain, 1e-5f)
        assertEquals(0f, down.played(6_000).gain, 1e-6f)
        // A fade shortened part way (a seek, a skip) starts from where it stood, never jumping.
        val shortDown = Ramp(up = false, lengthMs = SHORT_FADE_MS, fromGain = 0.8f)
        assertEquals(0.8f, shortDown.gain, 1e-5f)
        assertTrue(shortDown.played(150).gain in 0.01f..0.79f)
        assertEquals(0f, shortDown.played(SHORT_FADE_MS).gain, 1e-6f)
        val shortUp = Ramp(up = true, lengthMs = SHORT_FADE_MS, fromGain = 0.5f)
        assertEquals(0.5f, shortUp.gain, 1e-5f)
        assertTrue(shortUp.played(150).gain in 0.51f..0.99f)
        assertEquals(1f, shortUp.played(SHORT_FADE_MS).gain, 1e-6f)
    }

    @Test
    fun `the curves, ramps and fade lengths give exactly today's values`() {
        mapOf(
            0f to (0f to 1f),
            0.1f to (0.15643448f to 0.98768836f),
            0.25f to (0.38268346f to 0.9238795f),
            0.5f to (0.70710677f to 0.70710677f),
            0.75f to (0.9238795f to 0.38268343f),
            0.9f to (0.98768836f to 0.15643449f),
            1f to (1f to 0f),
        ).forEach { (share, gains) ->
            assertEquals("in at $share", gains.first, fadeInGain(share), 0f)
            assertEquals("out at $share", gains.second, fadeOutGain(share), 0f)
        }
        assertEquals(0.38268346f, Ramp(up = true, lengthMs = 6_000, playedMs = 1_500).gain, 0f)
        assertEquals(0.38268343f, Ramp(up = false, lengthMs = 6_000, playedMs = 4_500).gain, 0f)
        assertEquals(0.7660445f, Ramp(up = true, lengthMs = 300, fromGain = 0.5f, playedMs = 100).gain, 0f)
        assertEquals(0.3041998f, Ramp(up = false, lengthMs = 300, fromGain = 0.8f, playedMs = 200).gain, 0f)
        assertEquals(1f, Ramp(up = true, lengthMs = 0, fromGain = 0.3f).gain, 0f)
        assertEquals(3_365L, naturalFadeMs(6_000, 200_000, 1f, 7_000, 1.04f))
        assertEquals(4_326L, naturalFadeMs(12_000, 9_001, 1.04f, 200_000, 1f))
        // A speed below the floor (0.1) counts as the floor: 100 s at 0.1, not at 0.01.
        assertEquals(1_000_000L, naturalFadeMs(5_000_000, 200_000, 0.01f, 10_000_000, 1f))
        assertEquals(
            listOf(300L, 5_000L, 1_000L, 25L, 1_000L, 60_000L, 1_000L),
            listOf(SHORT_FADE_MS, PREPARE_LEAD_MS, NEXT_READY_AFTER_MS, FADE_STEP_MS, LOOK_EVERY_MS, FROZEN_FADE_MS, READS_AHEAD_MS),
        )
        assertEquals(3, SONGS_HELD)
    }

    // When a fade is planned

    @Test
    fun `a natural fade lasts the chosen seconds, at most half of either song`() {
        assertEquals(0L, naturalFadeMs(0, 200_000, 1f, 200_000, 1f))
        assertEquals(6_000L, naturalFadeMs(6_000, 200_000, 1f, 200_000, 1f))
        assertEquals(12_000L, naturalFadeMs(12_000, 200_000, 1f, null, 1f))
        assertEquals(4_000L, naturalFadeMs(12_000, 8_000, 1f, 200_000, 1f))
        assertEquals(5_000L, naturalFadeMs(12_000, 200_000, 1f, 10_000, 1f))
        // A song of unknown length does not fade.
        assertEquals(0L, naturalFadeMs(6_000, C.TIME_UNSET, 1f, 200_000, 1f))
    }

    @Test
    fun `the half-song cap is time at each song's own speed, as the fade runs`() {
        // 20 s songs at 1.5x last 13.3 s: half is 6.7 s of time, not 10.
        assertEquals(6_666L, naturalFadeMs(12_000, 20_000, 1.5f, 20_000, 1.5f))
        // At 0.75x they last 26.7 s: half is 13.3 s, so the full 12 s fade fits.
        assertEquals(12_000L, naturalFadeMs(12_000, 20_000, 0.75f, 20_000, 0.75f))
        // Each song at its own speed: the one coming in at 2x halves its cap.
        assertEquals(5_000L, naturalFadeMs(12_000, 200_000, 1f, 20_000, 2f))
        assertEquals(10_000L, naturalFadeMs(12_000, 30_000, 1.5f, 200_000, 1f))
    }

    @Test
    fun `the next song is loaded 5 s before its fade, and the fade starts once it is ready`() {
        // Far from the end: look again at the load point, at least once a second.
        assertEquals(FadeStep(prepare = false, start = false, nextMs = LOOK_EVERY_MS), fadeStep(leftMs = 60_000, fadeMs = 6_000, ready = false))
        assertEquals(FadeStep(prepare = false, start = false, nextMs = 400), fadeStep(leftMs = 11_400, fadeMs = 6_000, ready = false))
        // Within the lead: load it, and look again at the fade's start.
        assertEquals(FadeStep(prepare = true, start = false, nextMs = LOOK_EVERY_MS), fadeStep(leftMs = 11_000, fadeMs = 6_000, ready = false))
        assertEquals(FadeStep(prepare = true, start = false, nextMs = 300), fadeStep(leftMs = 6_300, fadeMs = 6_000, ready = true))
        // At the fade: start once the next song is ready; until then look again soon.
        assertEquals(FadeStep(prepare = true, start = true, nextMs = FADE_STEP_MS), fadeStep(leftMs = 6_000, fadeMs = 6_000, ready = true))
        assertEquals(FadeStep(prepare = true, start = false, nextMs = FADE_STEP_MS), fadeStep(leftMs = 5_000, fadeMs = 6_000, ready = false))
        // Too late to fade: the song plays into the next one gapless.
        assertEquals(FadeStep(prepare = false, start = false, nextMs = LOOK_EVERY_MS), fadeStep(leftMs = 20, fadeMs = 6_000, ready = true))
    }

    @Test
    fun `the song after is the next one, the first again with Repeat all, and none with Repeat one or at the end`() {
        assertEquals(1, nextIndexFor(0, 4, Repeat.OFF))
        assertNull(nextIndexFor(3, 4, Repeat.OFF))
        assertEquals(0, nextIndexFor(3, 4, Repeat.ALL))
        assertEquals(2, nextIndexFor(1, 4, Repeat.ALL))
        assertNull(nextIndexFor(1, 4, Repeat.ONE))
        // One song with Repeat all is Repeat one.
        assertNull(nextIndexFor(0, 1, Repeat.ALL))
        assertNull(nextIndexFor(-1, 0, Repeat.OFF))
    }

    // Changes that never fade

    private val album = (1..4).map { song("Music/Harbour Glass/%02d Paper Lantern %d.flac".format(it, it), album = "Harbour Glass", track = it) }
    private val albumSource = QueueSource(SourceKind.ALBUM, "album:harbour", "Harbour Glass")
    private val listSource = QueueSource(SourceKind.PLAYLIST, "playlist:road", "Road trip")

    @Test
    fun `a book's parts never fade into each other, whatever the settings`() {
        val parts = (1..3).map { song("Audiobooks/Folder Book/%02d.mp3".format(it), album = "Folder Book") }
        val queue = QueueBook().play(parts.map { it.ref }, 0, QueueSource(SourceKind.BOOK, "book", "Folder Book"), now = 1).book.current!!
        val (a, b) = queue.items.map { it.uid }
        assertFalse(mayCrossfade(queue, a, b, keepAlbumsGapless = false, part = null, sleep = null))
    }

    @Test
    fun `Keep albums gapless - songs of one album in track order never fade into each other`() {
        val book = QueueBook().play(album.map { it.ref }, 0, albumSource, now = 1).book
        val queue = book.current!!
        val (a, b, c) = queue.items.map { it.uid }
        assertFalse(mayCrossfade(queue, a, b, keepAlbumsGapless = true, part = null, sleep = null))
        assertFalse(mayCrossfade(queue, b, c, keepAlbumsGapless = true, part = null, sleep = null))
        // The switch off: they fade like any songs.
        assertTrue(mayCrossfade(queue, a, b, keepAlbumsGapless = false, part = null, sleep = null))
        // The same songs as a playlist, or the album shuffled, are not an album in order.
        val list = QueueBook().play(album.map { it.ref }, 0, listSource, now = 1).book.current!!
        assertTrue(mayCrossfade(list, list.items[0].uid, list.items[1].uid, keepAlbumsGapless = true, part = null, sleep = null))
        val shuffled = book.toggleShuffle(Random(7)).current!!
        assertTrue(mayCrossfade(shuffled, shuffled.items[0].uid, shuffled.items[1].uid, keepAlbumsGapless = true, part = null, sleep = null))
        // A Play next song breaks the order: it fades in, and the album fades back in after it.
        val extra = song("Music/Rips/Loose Thread.mp3", title = "Loose Thread")
        val withNext = book.playNext(listOf(extra.ref), listSource, now = 2)!!.book.current!!
        val (first, inserted, second) = withNext.items.map { it.uid }
        assertTrue(mayCrossfade(withNext, first, inserted, keepAlbumsGapless = true, part = null, sleep = null))
        assertTrue(mayCrossfade(withNext, inserted, second, keepAlbumsGapless = true, part = null, sleep = null))
    }

    @Test
    fun `a song comes in at its kept place when Remember my place keeps one, else from its start`() {
        val long = (1..2).map { song("Music/Talks/Night Ferry Talk %d.mp3".format(it), durationMs = 1_800_000) }
        val queue = QueueBook().play(long.map { it.ref }, 0, listSource, now = 1).book.current!!
        val (a, b) = queue.items.map { it.uid }
        val kept = SongState(places = mapOf(long[1].path to 240_000L))
        assertEquals(240_000L, comingInAt(queue, b, 1_800_000, kept, RememberPlace.LONG_SONGS))
        assertNull(comingInAt(queue, a, 1_800_000, kept, RememberPlace.LONG_SONGS))
        assertNull(comingInAt(queue, b, 1_800_000, kept, RememberPlace.OFF))
        // A short song does not resume under Long songs, and a place too near the end is not one.
        assertNull(comingInAt(queue, b, 300_000, kept, RememberPlace.LONG_SONGS))
        assertNull(comingInAt(queue, b, 245_000, kept, RememberPlace.ALL_SONGS))
        // A song with a part repeating starts in its part, not at its place.
        assertNull(comingInAt(queue, b, 1_800_000, kept.copy(part = AbPart(long[1].path, 10_000, 20_000)), RememberPlace.LONG_SONGS))
        assertNull(comingInAt(null, b, 1_800_000, kept, RememberPlace.LONG_SONGS))
    }

    @Test
    fun `no fade out of a song with a part repeating, nor past the sleep timer's last song`() {
        val queue = QueueBook().play(album.map { it.ref }, 0, listSource, now = 1).book.current!!
        val (a, b) = queue.items.map { it.uid }
        val loop = AbPart(album[0].path, 40_000, 55_000)
        assertFalse(mayCrossfade(queue, a, b, keepAlbumsGapless = true, part = loop, sleep = null))
        // A part on another song changes nothing here.
        assertTrue(mayCrossfade(queue, a, b, keepAlbumsGapless = true, part = loop.copy(path = album[2].path), sleep = null))
        // The sleep timer stopping after this song: the song ends as it would, then the music stops.
        assertFalse(mayCrossfade(queue, a, b, keepAlbumsGapless = true, part = null, sleep = sleepAfter(1)))
        assertFalse(mayCrossfade(queue, a, b, keepAlbumsGapless = true, part = null, sleep = SleepTimer.BySongs(songs = 3, left = 1)))
        assertTrue(mayCrossfade(queue, a, b, keepAlbumsGapless = true, part = null, sleep = sleepAfter(2)))
        // By time, its own fade runs over both songs.
        assertTrue(mayCrossfade(queue, a, b, keepAlbumsGapless = true, part = null, sleep = sleepFor(15, now = 0)))
        // A song the queue no longer holds.
        assertTrue(mayCrossfade(queue, a, 9_999, keepAlbumsGapless = true, part = null, sleep = null))
        assertFalse(mayCrossfade(null, a, b, keepAlbumsGapless = true, part = null, sleep = null))
    }

    // What the second player holds on to (PW2, the lead's round 3)

    @Test
    fun `a player that does not play loads only a few seconds ahead, and one that plays as ExoPlayer would`() {
        assertTrue(keepsLoading(playing = false, bufferedMs = 0))
        assertTrue(keepsLoading(playing = false, bufferedMs = PAUSED_BUFFER_MS - 1))
        assertFalse(keepsLoading(playing = false, bufferedMs = PAUSED_BUFFER_MS))
        assertFalse(keepsLoading(playing = false, bufferedMs = 50_000))
        assertTrue(keepsLoading(playing = true, bufferedMs = 50_000))
    }

    @Test
    fun `memory goes back when the phone moves KJB to its background list, or runs low on Android 13 and older, not when its screens close`() {
        assertTrue(memoryLow(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertFalse(memoryLow(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        @Suppress("DEPRECATION")
        val olderPhones = listOf(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW, ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL, ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        olderPhones.forEach { assertTrue("$it", memoryLow(it)) }
        @Suppress("DEPRECATION")
        assertFalse(memoryLow(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
    }
}
