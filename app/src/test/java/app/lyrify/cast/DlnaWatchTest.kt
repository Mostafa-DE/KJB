package app.lyrify.cast

import app.lyrify.cast.DlnaEnd.BACK
import app.lyrify.cast.DlnaEnd.FAILED
import app.lyrify.cast.DlnaEnd.LOST
import app.lyrify.cast.DlnaEnd.NEXT
import app.lyrify.cast.DlnaEnd.STOPPED
import app.lyrify.cast.DlnaEnd.STUCK
import app.lyrify.cast.DlnaEnd.TAKEN
import app.lyrify.cast.DlnaEnd.UNHEARD
import app.lyrify.cast.DlnaEnd.UNTOLD
import org.junit.Assert.assertEquals
import org.junit.Test

/** [DlnaWatch] row by row of its table (handoff, WATCH-TABLE.md), with a look each second named here. */
class DlnaWatchTest {
    private val url = "http://10.0.0.5:4000/Kq3xRandomPart"

    private fun watch(durationMs: Long? = 45_000, quiet: Boolean = true) = DlnaWatch(url, durationMs, quiet, sent = 0)

    /** All it says to [looks], each at its second. */
    private fun DlnaWatch.told(vararg looks: Pair<Int, DlnaLook?>): List<Pair<Int, DlnaEnd>> =
        looks.mapNotNull { (second, look) -> see(look, second * 1_000L)?.let { second to it } }

    private fun told(vararg looks: Pair<Int, DlnaLook?>) = watch().told(*looks)

    private fun look(state: String, second: Int? = null, url: String? = this.url, length: Int? = null, failed: Boolean = false) =
        DlnaLook(state, failed, url, second?.times(1_000L), length?.times(1_000L))

    private fun playing(second: Int?, url: String? = this.url, length: Int? = null) = look("PLAYING", second, url, length)

    private val stopped = look("STOPPED", 0)
    private val failed = look("STOPPED", 0, failed = true)
    private val loading = look("TRANSITIONING")

    /** [look] at every second from [from] to [to]. */
    private fun each(from: Int, to: Int, look: (Int) -> DlnaLook?) = Array(to - from + 1) { from + it to look(from + it) }

    private fun plays(from: Int, to: Int, length: Int? = null) = each(from, to) { playing(it, length = length) }

    private fun silent(from: Int, to: Int, length: Int? = null) = each(from, to) { playing(null, length = length) }

    @Test
    fun `two songs, a jump, a loading look and a pause`() {
        assertEquals(listOf(90 to NEXT), watch(90_000).told(*plays(1, 89), 90 to stopped))
        val watch = watch(90_000)
        assertEquals(emptyList<Any>(), watch.told(*plays(1, 20)))
        watch.moved(50_000, 21_000)
        assertEquals(emptyList<Any>(), watch.told(22 to loading, *each(23, 33) { playing(it + 28) }, *each(34, 63) { look("PAUSED_PLAYBACK", 61) }))
        assertEquals(listOf(92 to NEXT), watch.told(*each(64, 91) { playing(it - 2) }, 92 to stopped))
    }

    @Test
    fun `rows 2 and 3 - no answer for 15 seconds and three looks is a TV that is lost`() {
        assertEquals(listOf(19 to LOST), told(*plays(1, 3), *each(4, 40) { null }))
        assertEquals("asked seldom", listOf(56 to LOST), told(*plays(1, 3), 4 to null, 30 to null, 56 to null))
        assertEquals("answered between", emptyList<Any>(), told(*plays(1, 3), *each(4, 17) { null }, 18 to playing(18), *each(19, 32) { null }))
    }

    @Test
    fun `rows 4 and 5 - another song twice is somebody else's, once it is not yet`() {
        assertEquals(listOf(5 to TAKEN), told(*plays(1, 3), 4 to playing(1, "other"), 5 to playing(2, "other")))
        assertEquals("one without a name between", listOf(7 to TAKEN), told(*plays(1, 3), 4 to playing(1, "other"), 5 to playing(2, null), 6 to playing(3, null), 7 to playing(4, "other")))
        assertEquals("ours between", emptyList<Any>(), told(*plays(1, 3), 4 to playing(1, "other"), 5 to playing(5), 6 to playing(1, "other"), 7 to playing(7)))
        assertEquals("at our end", listOf(45 to NEXT), told(*plays(1, 43), 44 to playing(1, "other"), 45 to stopped))
        assertEquals("the one after it without a name", listOf(46 to NEXT), told(*plays(1, 43), 44 to playing(1, "other"), 45 to look("STOPPED", url = null), 46 to stopped))
        assertEquals("another address once it stopped", listOf(45 to NEXT), told(*plays(1, 44), 45 to look("STOPPED", url = "other")))
        assertEquals("and in the middle", listOf(22 to STOPPED), told(*plays(1, 20), *each(21, 30) { look("STOPPED", url = "other") }))
        assertEquals("before ours was named", listOf(45 to NEXT), told(*each(1, 44) { playing(it, "its own") }, 45 to look("STOPPED", url = "its own")))
        for (spelt in listOf("HTTP://10.0.0.5:4000//Kq3xRandomPart?x=1", url.lowercase())) {
            assertEquals("ours as $spelt", listOf(45 to NEXT), told(*plays(1, 3), *each(4, 44) { playing(it, spelt) }, 45 to stopped))
        }
    }

    @Test
    fun `rows 6 to 8 - a song that doesn't sound yet has 40 seconds, or 10 with an error`() {
        assertEquals(listOf(40 to UNHEARD), told(*each(0, 39) { loading }, 40 to stopped))
        assertEquals("an error left from the last song", emptyList<Any>(), told(*each(0, 9) { failed }, 10 to playing(1)))
        assertEquals(listOf(10 to FAILED), told(*each(0, 12) { failed }))
    }

    @Test
    fun `without a silence only its name begins a song, or three places it can have that move on`() {
        fun told(vararg looks: Pair<Int, DlnaLook?>) = watch(quiet = false).told(*looks)
        assertEquals("the last song, near its start, goes on and stops", listOf(40 to UNHEARD), told(*each(1, 38) { playing(1 + it, "last") }, *each(39, 45) { look("STOPPED", url = "last") }))
        assertEquals("no place", listOf(40 to UNHEARD), told(*each(1, 45) { playing(null, null) }))
        assertEquals("one that stands", listOf(40 to UNHEARD), told(*each(1, 45) { playing(3, null) }))
        assertEquals("one out of reach", listOf(40 to UNHEARD), told(*each(1, 45) { playing(100 + it, null) }))
        assertEquals("its name", listOf(45 to NEXT), told(1 to playing(42, "last"), 2 to playing(43, "last"), *plays(3, 44), 45 to stopped))
        assertEquals("its places", listOf(45 to NEXT), told(1 to playing(42, null), *each(2, 44) { playing(it, null) }, 45 to stopped))
    }

    @Test
    fun `row 9 - a pause has no end, and a stop after it is a stop`() {
        val watch = watch()
        assertEquals(emptyList<Any>(), watch.told(*plays(1, 42), *each(43, 643) { look("PAUSED_PLAYBACK", 42) }))
        assertEquals(listOf(645 to STOPPED), watch.told(644 to stopped, 645 to stopped))
        assertEquals("a stop that loads first", listOf(50 to STOPPED), told(*plays(1, 42), *each(43, 47) { look("PAUSED_PLAYBACK", 42) }, 48 to loading, 49 to stopped, 50 to stopped))
        assertEquals("paused from the first look", listOf(105 to NEXT), told(*each(1, 60) { look("PAUSED_PLAYBACK", 0) }, *each(61, 104) { playing(it - 60) }, 105 to stopped))
        val on = watch()
        on.told(*plays(1, 44), 45 to look("PAUSED_PLAYBACK", 44))
        on.resumed(60_000)
        assertEquals("KJB had it play on", listOf(63 to NEXT), on.told(*each(61, 63) { stopped }))
    }

    @Test
    fun `row 10 - a stop near the end is the end, but not after the person pressed Pause`() {
        assertEquals("5 seconds before", listOf(40 to NEXT), told(*plays(1, 39), 40 to stopped))
        assertEquals("6 before", listOf(40 to STOPPED), told(*plays(1, 38), 39 to stopped, 40 to stopped))
        for ((length, stop) in listOf(8 to 4, 9 to 5, 3 to 2)) assertEquals("half of $length", listOf(stop to NEXT), watch(length * 1_000L).told(*plays(1, stop - 1), stop to stopped))
        val pressed = watch()
        pressed.told(*plays(1, 42))
        pressed.pressed(42_500)
        assertEquals("a look asked for before the TV paused", listOf(45 to STOPPED), pressed.told(43 to playing(43), 44 to stopped, 45 to stopped))
        val refused = watch()
        refused.told(*plays(1, 30))
        refused.pressed(30_500)
        assertEquals("a TV that plays on all the same", listOf(45 to NEXT), refused.told(*plays(31, 44), 45 to stopped))
        for ((stop, end) in listOf(48 to listOf(49 to STOPPED), 62 to listOf(62 to NEXT))) {
            val unanswered = watch()
            unanswered.told(*plays(1, 42))
            unanswered.pressed(42_000)
            unanswered.told(43 to playing(43), 45 to playing(44))
            unanswered.pauseUnanswered(47_000)
            assertEquals("a Pause without an answer, stopped at $stop", end, unanswered.told(47 to playing(45), stop to stopped, stop + 1 to stopped))
        }
        val on = watch()
        on.told(*plays(1, 31))
        on.pressed(31_000)
        on.pauseUnanswered(36_000)
        on.playPressed()
        assertEquals("then Play, which the TV refuses as it plays", listOf(45 to NEXT), on.told(*plays(37, 44), 45 to stopped))
        val stood = watch()
        stood.told(*plays(1, 38))
        stood.pressed(38_000)
        stood.told(40 to playing(40))
        stood.pauseUnanswered(43_000)
        stood.playPressed()
        assertEquals("then a refused Play, but no later look that says PLAYING", listOf(45 to STOPPED), stood.told(44 to stopped, 45 to stopped))
        val slow = watch()
        slow.told(*plays(1, 42))
        slow.pressed(42_500)
        slow.see(playing(43), 46_000, asked = 43_000)
        assertEquals("answered late", listOf(48 to STOPPED), slow.told(47 to stopped, 48 to stopped))
    }

    @Test
    fun `row 10 - right after KJB's own start, jump or Play near the end only the third stop is the end`() {
        fun begun() = listOf(
            0 to watch().also { it.moved(42_000, 0) },
            20 to watch().also { it.told(*plays(1, 20)); it.moved(42_000, 20_000) },
            60 to watch().also { it.told(*plays(1, 42), 43 to look("PAUSED_PLAYBACK", 42)); it.resumed(60_000) },
        )
        for (stops in 1..2) for ((at, watch) in begun()) {
            val on = at + 2 + stops
            assertEquals("$stops while it loads, from $at", listOf(on + 2 to NEXT), watch.told(at + 1 to playing(null), *each(at + 2, on - 1) { stopped }, on to playing(43), on + 1 to playing(44), on + 2 to stopped))
        }
        for ((at, watch) in begun()) assertEquals("its end, from $at", listOf(at + 4 to NEXT), watch.told(at + 1 to playing(null), *each(at + 2, at + 4) { stopped }))
        for ((at, watch) in begun()) assertEquals("one unanswered, from $at", listOf(at + 5 to NEXT), watch.told(at + 1 to playing(null), at + 2 to stopped, at + 3 to null, at + 4 to stopped, at + 5 to stopped))
        for ((at, watch) in begun()) assertEquals("one that plays between, from $at", listOf(at + 6 to NEXT), watch.told(at + 1 to stopped, at + 2 to stopped, at + 3 to playing(null), *each(at + 4, at + 6) { stopped }))
        assertEquals("a start at 0 of 8 seconds", listOf(10 to NEXT), watch(8_000).told(*silent(1, 5), 6 to stopped, 7 to stopped, 8 to playing(5), 9 to playing(6), 10 to stopped))
        assertEquals("and its end", listOf(8 to NEXT), watch(8_000).told(*silent(1, 5), *each(6, 8) { stopped }))
        for ((at, watch) in begun()) assertEquals("10 seconds later, from $at", listOf(at + 11 to NEXT), watch.told(*silent(at + 1, at + 10), at + 11 to stopped))
    }

    @Test
    fun `a TV that names another length while it loads doesn't end the song`() {
        assertEquals("a second", listOf(49 to NEXT), told(1 to playing(null, length = 1), 2 to stopped, 3 to stopped, *plays(4, 48, 45), 49 to stopped))
        assertEquals("none on the phone", listOf(50 to NEXT), watch(null).told(1 to playing(null, length = 1), *each(2, 5) { stopped }, *each(6, 49) { playing(it - 5, length = 45) }, 50 to stopped))
        assertEquals("with a place", listOf(46 to NEXT), told(1 to playing(1, length = 1), 2 to stopped, *plays(3, 45, 45), 46 to stopped))
        assertEquals("5 seconds, and stopped at the TV", listOf(5 to STOPPED), told(*plays(1, 3, 5), 4 to stopped, 5 to stopped))
        assertEquals("KJB's was wrong", listOf(8 to STOPPED), watch(3_000).told(*plays(1, 6, 7), 7 to stopped, 8 to stopped))
    }

    @Test
    fun `without a length on the phone the TV's counts from 10 seconds on, or from 40 where it tells no place`() {
        assertEquals(listOf(12 to NEXT), watch(null).told(*plays(1, 11, 12), 12 to stopped))
        assertEquals("no place", listOf(45 to NEXT), watch(null).told(*silent(1, 44, 45), 45 to stopped))
        assertEquals("given up: 8 seconds", listOf(9 to STOPPED), watch(null).told(*plays(1, 7, 8), 8 to stopped, 9 to stopped))
    }

    @Test
    fun `the time of the last song that goes on is not this one's`() {
        fun told(vararg looks: Pair<Int, DlnaLook?>) = watch(quiet = false).told(*each(1, 20) { playing(100 + it, "last") }, *looks)
        assertEquals("stopped at 20", listOf(42 to STOPPED), told(*silent(21, 40), *each(41, 45) { stopped }))
        assertEquals("to its end", listOf(65 to NEXT), told(*silent(21, 64), 65 to stopped))
    }

    @Test
    fun `row 11 - a TV that loads may say STOPPED however often`() {
        for (looks in listOf(1, 3, 8, 25)) {
            assertEquals("$looks times", listOf(75 to NEXT), told(0 to playing(null), *each(1, looks) { stopped }, *each(30, 74) { playing(it - 29) }, 75 to stopped))
        }
        for (watch in listOf(watch().also { it.told(*plays(1, 20)); it.moved(5_000, 20_500) }, watch().also { it.told(*plays(1, 5), 6 to look("PAUSED_PLAYBACK", 5)); it.resumed(20_500) })) {
            assertEquals("after a jump, or a Play", listOf(69 to NEXT), watch.told(*each(21, 29) { stopped }, *each(30, 68) { playing(it - 24) }, 69 to stopped))
        }
        val gone = watch()
        gone.told(*plays(1, 20))
        gone.moved(5_000, 20_500)
        assertEquals("10 seconds after the jump", listOf(32 to STOPPED), gone.told(*each(21, 40) { stopped }))
    }

    @Test
    fun `row 12 - an error in a song is told at once, but not at its end`() {
        assertEquals(listOf(21 to FAILED), told(*plays(1, 20), 21 to failed))
        assertEquals(listOf(45 to NEXT), told(*plays(1, 44), 45 to failed))
    }

    @Test
    fun `row 13 - stopped twice in a row in the middle is somebody at the TV`() {
        assertEquals(listOf(22 to STOPPED), told(*plays(1, 20), *each(21, 30) { stopped }))
        assertEquals("no answer between", listOf(23 to STOPPED), told(*plays(1, 20), 21 to stopped, 22 to null, 23 to stopped))
        assertEquals("once is not", listOf(46 to NEXT), told(*plays(1, 20), 21 to stopped, *each(22, 45) { playing(it - 1) }, 46 to stopped))
    }

    @Test
    fun `rows 14 and 15 - loading has 40 seconds`() {
        for (word in listOf("TRANSITIONING", "", "X_BUFFERING")) {
            assertEquals("'$word'", listOf(61 to STUCK), told(*plays(1, 20), *each(21, 40) { look(word) }, 41 to null, *each(42, 70) { look(word) }))
        }
        assertEquals("near the end, then on", listOf(75 to NEXT), told(*plays(1, 42), *each(43, 72) { look("TRANSITIONING", 42) }, 73 to playing(43), 74 to playing(44), 75 to stopped))
    }

    @Test
    fun `row 16 - a TV that begins the song again by itself is told at the first place`() {
        assertEquals(listOf(45 to NEXT), told(*plays(1, 44), 45 to playing(1)))
        assertEquals("a TV that names 60 seconds", listOf(46 to NEXT), told(*each(1, 60) { playing(it % 45, length = 60) }))
        assertEquals("one that names 20", emptyList<Any>(), told(*plays(1, 20, 20), 21 to playing(1, length = 20)))
        assertEquals("KJB's was 30 too short", listOf(75 to NEXT), told(*plays(1, 74, 75), 75 to playing(1, length = 75)))
        assertEquals("told each 7 seconds", listOf(52 to NEXT), told(*each(0, 51) { playing(it / 7 * 7) }, 52 to playing(7)))
        assertEquals("a second back is a shaking place", emptyList<Any>(), told(*plays(1, 44), 45 to playing(43)))
        assertEquals("back from 5 before", emptyList<Any>(), told(*plays(1, 40), 41 to playing(1), 42 to playing(2)))
    }

    @Test
    fun `a late TV that says too short a length and tells of KJB's jump back is not at its end`() {
        // Seed 10498 of an earlier watch.
        val watch = watch(64_152)
        assertEquals(emptyList<Any>(), watch.told(*each(1, 4) { look("STOPPED", 0, "last", 24) }, *each(5, 10) { playing(0, "last", 24) }, 11 to playing(0, length = 13), 12 to playing(2, length = 13), 15 to playing(4, length = 13), 16 to playing(6, length = 13)))
        watch.moved(4_100, 17_700)
        assertEquals(emptyList<Any>(), watch.told(18 to playing(8, length = 13), 20 to playing(10, length = 13), 22 to playing(12, length = 13), 23 to playing(12, length = 13), 25 to playing(5, length = 13), 26 to playing(6, length = 13)))
    }

    @Test
    fun `row 17 - a place that stands at the end for 15 seconds, is gone or 0, is the end`() {
        for ((what, look) in listOf("stands" to playing(45), "gone" to playing(null))) {
            assertEquals(what, listOf(60 to NEXT), told(*plays(1, 45), *each(46, 80) { look }))
        }
        assertEquals("0", listOf(61 to NEXT), told(*plays(1, 45), *each(46, 80) { playing(0) }))
        for ((what, look) in listOf("no answer" to null, "loading" to loading)) {
            assertEquals("$what between", listOf(71 to NEXT), told(*plays(1, 45), *each(46, 55) { playing(45) }, 55 to look, *each(56, 80) { playing(45) }))
        }
        assertEquals("in its middle is none, but told once it must be over", listOf(61 to UNTOLD), told(*plays(1, 20), *each(21, 90) { playing(20) }))
        val on = watch()
        on.told(*plays(1, 42))
        on.pressed(42_500)
        on.resumed(59_500)
        assertEquals("a Play that waited 17 seconds for its yes", listOf(75 to NEXT), on.told(*each(60, 80) { playing(42) }))
    }

    @Test
    fun `row 18 - a TV that never tells a place says no end, and may play on`() {
        assertEquals(listOf(62 to UNTOLD), told(*silent(1, 80)))
        assertEquals("but its stop is one", listOf(46 to NEXT), told(*silent(1, 45), 46 to look("NO_MEDIA_PRESENT")))
        assertEquals("a jump at the TV to its last second, where it stands", listOf(216 to UNTOLD), watch(200_000).told(*plays(1, 100), *each(101, 300) { playing(199) }))
    }

    @Test
    fun `after a stand or a loss the song is back once the TV plays it again, and told only once`() {
        val back = watch()
        assertEquals(listOf(22 to STOPPED, 60 to BACK), back.told(*plays(1, 20), *each(21, 59) { stopped }, 60 to playing(20)))
        assertEquals("goes on from there", 20_000L, back.place)
        assertEquals("to its end", listOf(85 to NEXT), back.told(*each(61, 84) { playing(it - 40) }, 85 to stopped))
        val loads = watch()
        loads.told(*plays(1, 20))
        loads.moved(5_000, 20_500)
        assertEquals("while it still loads KJB's jump", listOf(23 to STOPPED, 24 to BACK, 65 to NEXT), loads.told(21 to playing(6), 22 to stopped, 23 to stopped, 24 to playing(6), *each(25, 27) { stopped }, *each(28, 64) { playing(it - 21) }, 65 to stopped))
        assertEquals("a loss", listOf(35 to LOST, 50 to BACK), told(*plays(1, 19), *each(20, 49) { null }, 50 to playing(30), 51 to playing(31)))
        for (place in listOf(null, 0)) {
            val lost = watch()
            assertEquals("a loss, and no place told", listOf(35 to LOST, 50 to BACK), lost.told(*silent(1, 19), *each(20, 49) { null }, 50 to playing(place)))
            assertEquals("goes on where it was", 18_000L, lost.place)
            assertEquals("to its end", listOf(77 to NEXT), lost.told(*silent(51, 76), 77 to stopped))
        }
        assertEquals("only ours", listOf(22 to STOPPED), told(*plays(1, 20), 21 to stopped, 22 to stopped, 23 to playing(1, "other"), 24 to playing(2, null), 25 to look("PAUSED_PLAYBACK", 2)))
        assertEquals("after row 18 only with a place", listOf(62 to UNTOLD, 71 to BACK), told(*silent(1, 70), 71 to playing(1)))
        assertEquals("never after the end", listOf(45 to NEXT), told(*plays(1, 44), *each(45, 50) { stopped }, 51 to playing(1)))
    }

    @Test
    fun `a place out of reach is believed only when it moves on, and not by waiting`() {
        for (late in listOf(42, 100)) {
            assertEquals("$late stands", listOf(41 to STOPPED), told(*each(1, 37) { playing(late) }, *each(38, 45) { stopped }))
        }
        assertEquals("a jump ahead at the TV", listOf(24 to NEXT), told(*plays(1, 20), 21 to playing(41), 22 to playing(42), 23 to playing(43), 24 to stopped))
        assertEquals("told each other second", listOf(26 to NEXT), told(*plays(1, 20), *each(21, 25) { playing(39 + (it - 21) / 2 * 2) }, 26 to stopped))
        assertEquals("told twice", listOf(24 to STOPPED), told(*plays(1, 20), 21 to playing(41), 22 to playing(42), 23 to stopped, 24 to stopped))
        assertEquals("a pause breaks the row", listOf(26 to STOPPED), told(*plays(1, 20), 21 to playing(41), 22 to playing(42), 23 to look("PAUSED_PLAYBACK", 42), 24 to playing(43), 25 to stopped, 26 to stopped))
    }

    @Test
    fun `for 10 seconds after KJB's jump the places before it are the old ones`() {
        val back = watch()
        back.told(*plays(1, 42))
        back.moved(5_000, 42_500)
        assertEquals("back from near the end", listOf(52 to STOPPED), back.told(43 to playing(43), 44 to playing(44), 45 to playing(7), *each(46, 50) { playing(it - 38) }, 51 to stopped, 52 to stopped))
        val ahead = watch()
        ahead.told(*plays(1, 5))
        ahead.moved(35_000, 5_500)
        assertEquals("ahead", listOf(16 to NEXT), ahead.told(6 to playing(6), 7 to playing(7), 8 to playing(8), *each(9, 15) { playing(null) }, 16 to stopped))
    }

    @Test
    fun `a place without a name counts for nothing before the last sure one, once the TV has named ours`() =
        assertEquals("somebody else's song, at our end", listOf(47 to TAKEN), told(*plays(1, 44), 45 to playing(1, null), 46 to playing(2, "other"), 47 to playing(3, "other")))

    @Test
    fun `the clock adds 10 seconds to a place, or to a gap between two looks`() {
        assertEquals("silent for 14", listOf(45 to STOPPED), told(*plays(1, 29), *each(30, 43) { null }, 44 to stopped, 45 to stopped))
        assertEquals("silent for 6", listOf(43 to NEXT), told(*plays(1, 36), *each(37, 42) { null }, 43 to stopped))
        assertEquals("a place that stands", listOf(45 to STOPPED), told(*plays(1, 29), *each(30, 43) { playing(29) }, 44 to stopped, 45 to stopped))
        assertEquals("no place at all", listOf(46 to STOPPED), told(*silent(1, 25), 26 to null, 45 to stopped, 46 to stopped))
    }

    @Test
    fun `a length the song went past is wrong, and the last one left stays`() {
        for (length in listOf(1, 20, 60)) {
            assertEquals("the TV's $length", listOf(45 to NEXT), told(*plays(1, 44, length), 45 to stopped))
            assertEquals("and a stop at 30", listOf(31 to STOPPED), told(*plays(1, 29, length), 30 to stopped, 31 to stopped))
        }
        assertEquals("right at last", listOf(45 to NEXT), told(*plays(1, 3, 1), *plays(4, 44, 45), 45 to stopped))
        assertEquals("KJB's too short", listOf(60 to NEXT), told(*plays(1, 59, 60), 60 to stopped))
        assertEquals("only the TV's", listOf(60 to NEXT), watch(null).told(*plays(1, 59, 60), 60 to stopped))
        assertEquals("beyond all reckoning", emptyList<Any>(), watch(Long.MAX_VALUE).told(*plays(1, 99)))
        assertEquals("without a place", listOf(46 to NEXT), told(*silent(1, 45, 60), 46 to stopped))
    }

    // What the table gives up, on purpose

    @Test
    fun `given up - nobody knows the length, or the TV's words don't let a song end`() {
        assertEquals("no length", listOf(100 to STOPPED), watch(null).told(*plays(1, 98), 99 to stopped, 100 to stopped))
        assertEquals("paused at its natural end", listOf(47 to STOPPED), told(*plays(1, 44), 45 to look("PAUSED_PLAYBACK", 45), 46 to stopped, 47 to stopped))
        assertEquals("a place 6 seconds late", listOf(46 to STOPPED), told(*each(7, 44) { playing(it - 6) }, 45 to stopped, 46 to stopped))
        assertEquals("a place that freezes at 25", listOf(46 to STOPPED), told(*plays(1, 25), *each(26, 44) { playing(25) }, 45 to stopped, 46 to stopped))
        assertEquals("never quiet, ours in its own way", listOf(40 to UNHEARD), watch(quiet = false).told(*each(1, 45) { playing(it, "its own") }))
        assertEquals("ours, then without its token", listOf(5 to TAKEN), told(*plays(1, 3), *each(4, 9) { playing(it, "its own") }))
        assertEquals("a second between two looks", listOf(40 to UNHEARD), watch(1_000).told(*each(0, 45) { stopped }))
    }

    @Test
    fun `given up - a wrong length, or a place that is told late or no more`() {
        assertEquals("stands near one too short", listOf(33 to NEXT), told(*plays(1, 18, 20), *each(19, 40) { playing(18, length = 20) }))
        assertEquals("stands 15 before the end", listOf(45 to NEXT), told(*plays(1, 30), *each(31, 60) { playing(30) }))
        assertEquals("and 16 before", emptyList<Any>(), told(*plays(1, 29), *each(30, 60) { playing(29) }))
        assertEquals("the phone's 6 seconds too long, no place", listOf(47 to STOPPED), watch(51_000).told(*silent(1, 45, 45), 46 to stopped, 47 to stopped))
        assertEquals("and repeats", emptyList<Any>(), watch(51_000).told(*each(1, 200) { playing(it % 45, length = 45) }))
        assertEquals("12 seconds, stood for 3", listOf(12 to NEXT), watch(11_900).told(*plays(1, 8), *each(9, 11) { playing(8) }, 12 to playing(9)))
        assertEquals("played on with the remote, no place", listOf(41 to STOPPED, 50 to BACK, 76 to STOPPED), told(*silent(1, 20), *each(21, 49) { stopped }, *silent(50, 74), *each(75, 80) { stopped }))
        val jumped = watch(90_000)
        jumped.told(*plays(1, 5))
        jumped.moved(25_000, 5_500)
        assertEquals("no place after KJB's jump", listOf(72 to STOPPED), jumped.told(*silent(6, 70), 71 to stopped, 72 to stopped))
    }

    @Test
    fun `given up - somebody at the TV near the end, or before it told`() {
        assertEquals("stopped in the last 5 seconds", listOf(41 to NEXT), told(*plays(1, 40), 41 to stopped))
        assertEquals("from the last 2 seconds to the start", listOf(44 to NEXT), told(*plays(1, 43), 44 to playing(3)))
        assertEquals("back and stopped before it is told", listOf(43 to NEXT), told(*plays(1, 41), 42 to playing(41), 43 to stopped))
        assertEquals("to 0, and no place then", listOf(59 to NEXT), told(*plays(1, 43), 44 to playing(0), *each(45, 70) { playing(null) }))
        assertEquals("a wrong length on the phone alone", listOf(60 to NEXT), told(*plays(1, 59), 60 to stopped))
        assertEquals("no place told, stopped at 20", listOf(41 to STOPPED), watch(180_000).told(*silent(1, 20), *each(21, 45) { stopped }))
    }
}
