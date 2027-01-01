package app.lyrify.stats

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.VOLUME
import app.lyrify.library.song
import app.lyrify.player.SourceKind
import app.lyrify.settings.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/** Insights' From your plays: which songs it shows in which week, and what their rows say, as Song info does. Made-up plays only. */
class FromPlaysTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val amman = ZoneId.of("Asia/Amman")

    /** A Tuesday. */
    private val today = LocalDate.of(2026, 12, 29)
    private var now = at(today, "12:00")
    private val june = LocalDate.of(2026, 6, 20)

    private val harbour = song("Music/Mira Solen/Harbour Glass.mp3", title = "Harbour Glass", artist = "Mira Solen", id = 1)
    private val copper = song("Music/Kestrel/Copper Sky.mp3", title = "Copper Sky", artist = "Kestrel", id = 2)
    private val moss = song("Music/Halden/Paper Moss.mp3", title = "Paper Moss", artist = "Halden", id = 3)
    private val lantern = song("Music/Odile Marsh/Slow Lantern.mp3", title = "Slow Lantern", artist = "Odile Marsh", id = 4)
    private val ember = song("Music/Tamsin/Ember Road.mp3", title = "Ember Road", artist = "Tamsin", id = 5)
    private val others = (0..9).map { song("Music/Other/$it.mp3", title = "Other $it", artist = "Other $it", id = 10L + it) }
    private var library: Library? = Library.of(listOf(harbour, copper, moss, lantern, ember) + others, Settings())
    private var leftOut = emptyList<SongRef>()
    private var never = emptyList<SongRef>()

    /** Harbour Glass with another title, with its file in another folder, and with its file named anew: what KJB finds a song again by. */
    private val renamed = harbour.copy(title = "Harbour Glass at Night")
    private val anew = listOf(renamed, renamed.copy(ref = SongRef(VOLUME + "Music/Moved/Harbour Glass.mp3", 1)), renamed.copy(ref = SongRef(VOLUME + "Music/Mira Solen/Harbour.mp3", 1)))

    private val file get() = File(folder.root, "from-plays.json")
    private val logged = ArrayList<String>()

    private fun at(day: LocalDate, time: String): Long = day.atTime(LocalTime.parse(time)).atZone(amman).toInstant().toEpochMilli()

    private fun play(song: Song, at: Long, heard: Long = song.durationMs) = LoggedPlay(
        song.ref, at, heard, heard * 2 >= song.durationMs, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null),
        amman.rules.getOffset(Instant.ofEpochMilli(at)).totalSeconds / 60, PlayEnded(if (heard == song.durationMs) PlayEnd.FINISHED else PlayEnd.NEXT, heard),
    )

    /** [times] plays of [song] (6 to 12) up to [last], a day between two, at an hour of its own: no song comes right after another. */
    private fun loved(song: Song, times: Int = 9, last: LocalDate = june) = List(times) { play(song, at(last.minusDays(it * 2L), "%02d:00".format(7 + 2 * song.ref.mediaStoreId!!))) }

    /** One of the others in the evening of each of the 12 days before [today]. */
    private val listening = (1..12).map { play(others[it % 10], at(today.minusDays(it.toLong()), "20:00")) }

    /** [song] picked right after [led] on each of the [days] days before [today]. */
    private fun pairs(song: Song = lantern, led: Song = copper, days: Int = 6, time: String = "18:00") =
        (1L..days).flatMap { ago -> at(today.minusDays(ago), time).let { listOf(play(led, it), play(song, it + led.durationMs + 1_000)) } }

    /** The app's play log and stats over [plays], as a start of KJB makes them over what is kept in [folder]. */
    private inner class App(plays: List<LoggedPlay>) {
        /** What fails ("count", "left out" or "never") and how; and how often the counting was asked for. */
        var broken = ""
        var failure: Exception = IllegalStateException("Harbour Glass")
        var counts = 0
        val fake = FakePlayLog(plays.sortedBy { it.startedAt })
        var stats = start()
        val log = WatchedPlayLog(fake) { stats.changed(it) }

        fun start() = PlayStats(fake, { library }, Dispatchers.Unconfined, leftOut = { works("left out"); leftOut }, fromPlays = FromPlaysLooks(file, ::counted, never = { works("never"); never }) { logged += it })

        private fun works(what: String) {
            if (broken == what) throw failure
        }

        private fun counted(plays: List<LoggedPlay>, library: Library, zone: ZoneId, now: Long, of: Set<String>): Map<String, List<Fact>> {
            counts++
            works("count")
            return facts(plays, library, zone, now, of)
        }

        fun rows(zone: ZoneId = amman): List<Pair<Song, Fact>> = runBlocking { stats.fromPlays(now, zone) }.map { it.song to it.fact }

        fun titles(zone: ZoneId = amman): List<String> = rows(zone).map { it.first.title }

        /** What Song info says of [song]. */
        fun info(song: Song): Fact = runBlocking { stats.plays(song.ref) }!!.let { Fact.Times(it.count, it.lastPlayedAt!!) }
    }

    private fun with(vararg songs: Song) {
        library = Library.of(songs.toList() + others, Settings())
    }

    // What the rows say

    @Test
    fun `it shows the song played most of those once loved and then quiet, and one picked after the same song`() {
        val app = App(loved(harbour) + loved(moss, times = 8) + pairs() + listening)
        assertEquals(listOf(harbour to Fact.Times(9, at(june, "09:00")), lantern to Fact.After(copper.path, 6)), app.rows())
    }

    @Test
    fun `its number is Song info's in any time zone, once a play is taken back and once the song is renamed or moved, and it goes with the song`() {
        for (zone in listOf("Asia/Amman", "Pacific/Kiritimati", "Pacific/Pago_Pago", "Asia/Kolkata", "America/St_Johns", "UTC").map(ZoneId::of)) {
            file.delete()
            with(harbour, copper, moss)
            // Some from before KJB kept the zone of a play.
            val app = App(loved(harbour).mapIndexed { i, play -> if (i % 2 == 0) play.copy(zoneOffsetMinutes = null) else play } + loved(moss, times = 7) + LoggedPlay(harbour.ref, at(june.minusDays(300), "03:00"), 0, true, imported = true) + listening)
            assertEquals("$zone", listOf(harbour to Fact.Times(10, at(june, "09:00"))), app.rows(zone))
            assertEquals("$zone, Song info", app.info(harbour), app.rows(zone).single().second)

            runBlocking { app.log.removeAll(listOf(app.fake.plays.first { it.song == harbour.ref && !it.imported })) }
            assertEquals("$zone, a play taken back", 9, (app.rows(zone).single().second as Fact.Times).times)
            assertEquals("$zone, a play taken back, Song info", app.info(harbour), app.rows(zone).single().second)

            for (its in anew) {
                with(its, copper, moss)
                assertEquals("$zone, ${its.path}", listOf(its to app.info(its)), app.rows(zone))
                app.stats = app.start()
                assertEquals("$zone, ${its.path}, after a start", listOf(its to app.info(its)), app.rows(zone))
            }
            with(copper, moss)
            assertEquals("$zone, the song gone", emptyList<Pair<Song, Fact>>(), app.rows(zone))
        }
    }

    @Test
    fun `the days of plays that kept no zone are the phone's`() {
        // Each two of them an hour apart over a midnight in Amman, on one day in UTC.
        val nights = (0L..2L).flatMap { n -> listOf(at(june.minusDays(3 * n), "23:30"), at(june.minusDays(3 * n - 1), "00:30")) }
        val app = App(nights.map { play(harbour, it).copy(zoneOffsetMinutes = null) } + listening)
        assertEquals("6 days in Amman", listOf(harbour to Fact.Times(6, nights[1])), app.rows())
        file.delete()
        app.stats = app.start()
        assertEquals("3 days in UTC", emptyList<Pair<Song, Fact>>(), app.rows(ZoneOffset.UTC))
    }

    @Test
    fun `a number goes once its song is heard again, and no other song takes its place that week`() {
        val app = App(loved(harbour) + loved(moss, times = 8) + pairs() + listening)
        assertEquals(listOf("Harbour Glass", "Slow Lantern"), app.titles())
        runBlocking { app.log.put(play(harbour, now - 600_000)) }
        assertEquals("heard again", listOf("Slow Lantern"), app.titles())
        app.stats = app.start()
        now = at(LocalDate.of(2027, 1, 3), "23:59")
        assertEquals("on Sunday", listOf("Slow Lantern"), app.titles())
    }

    @Test
    fun `a song renamed or moved since the look loses its number once it is heard again`() {
        for (its in anew) {
            file.delete()
            with(harbour, moss)
            val app = App(loved(harbour) + listening)
            assertEquals(listOf("Harbour Glass"), app.titles())
            with(its, moss)
            assertEquals(its.path, listOf("Harbour Glass at Night"), app.titles())
            runBlocking { app.log.put(play(its, now - 600_000)) }
            assertEquals("${its.path}, heard again", emptyList<String>(), app.titles())
        }
    }

    @Test
    fun `a row goes once its song is skipped at once twice, as in the lists`() {
        val app = App(pairs() + listening)
        assertEquals(listOf("Slow Lantern"), app.titles())
        runBlocking { for (ago in 1..2) app.log.put(play(lantern, now - ago * 600_000, heard = 300)) }
        assertEquals("skipped twice", emptyList<String>(), app.titles())
    }

    @Test
    fun `the song it is picked after is the one the lists say, another as true once that one is gone, and with none the row goes`() {
        val app = App(pairs() + listening)
        assertEquals(listOf(lantern to Fact.After(copper.path, 6)), app.rows())
        runBlocking { app.log.putAll(pairs(led = moss, days = 7, time = "15:00")) }
        assertEquals("another on more days", listOf(lantern to Fact.After(moss.path, 7)), app.rows())
        with(copper, lantern)
        assertEquals("that one gone", listOf(lantern to Fact.After(copper.path, 6)), app.rows())
        with(lantern)
        assertEquals("both gone", emptyList<Pair<Song, Fact>>(), app.rows())
    }

    @Test
    fun `a song with both to say has its number alone, and the other row is the next song's with something to say`() {
        val both = (0L..7L).flatMap { ago -> at(june.minusDays(ago), "18:00").let { listOf(play(copper, it), play(harbour, it + copper.durationMs + 1_000)) } }
        assertEquals(listOf(harbour to Fact.Times(8, at(june, "18:00") + copper.durationMs + 1_000)), App(both + listening).rows())
        file.delete()
        assertEquals("its number the second most", listOf("Paper Moss", "Slow Lantern"), App(both + loved(moss) + pairs(led = ember) + listening).titles())
    }

    @Test
    fun `of songs with as much to say it is the one played or picked last, whatever their order`() {
        for (order in listOf(listOf(harbour, moss, ember), listOf(ember, moss, harbour))) {
            file.delete()
            library = Library.of(order + others, Settings())
            assertEquals("played last", listOf("Paper Moss"), App(order.flatMap { loved(it, last = if (it == moss) june.plusDays(1) else june) } + listening).titles())
        }
        with(harbour, copper, moss, lantern, ember)
        for ((last, time) in listOf("Slow Lantern" to "15:00", "Paper Moss" to "21:00")) {
            file.delete()
            assertEquals("so picked last", listOf(last), App(pairs() + pairs(song = moss, led = ember, time = time) + listening).titles())
        }
        file.delete()
        val since = play(moss, now - 3_600_000)
        assertEquals("a later pick after no song", listOf("Slow Lantern"), App(pairs() + pairs(song = moss, led = ember, time = "15:00") + since + listening).titles())
        file.delete()
        assertEquals("on more days, though not picked last", listOf("Paper Moss"), App(pairs() + pairs(song = moss, led = ember, days = 7, time = "15:00") + listening).titles())
    }

    // Nothing to say

    @Test
    fun `with nothing true to say there is no row, which stands for the week too`() {
        val app = App(loved(harbour).drop(4) + pairs(days = 5) + listening)
        assertEquals(emptyList<String>(), app.titles())
        runBlocking { app.log.putAll(loved(moss)) }
        assertEquals("true since", emptyList<String>(), app.titles())
        now = at(LocalDate.of(2027, 1, 4), "00:00")
        assertEquals("next Monday", listOf("Paper Moss"), app.titles())
    }

    @Test
    fun `while the library is read or the log can't be, nothing is looked for, and the next ask looks`() {
        val whole = library
        val app = App(loved(harbour) + listening)
        library = null
        assertEquals("no library", emptyList<String>(), app.titles())
        library = whole
        app.fake.failing = true
        assertEquals("no log", emptyList<String>(), app.titles())
        assertFalse("nothing kept", file.exists())
        app.fake.failing = false
        assertEquals(listOf("Harbour Glass"), app.titles())
    }

    @Test
    fun `rows once found stand while the library is read again or the log can't be`() {
        val whole = library
        val app = App(loved(harbour) + pairs() + listening)
        val rows = app.rows()
        assertEquals(2, rows.size)
        library = null
        assertEquals("no library", rows, app.rows())
        library = whole
        runBlocking { app.log.put(play(harbour, now - 600_000)) }
        app.fake.failing = true
        assertEquals("no log", rows, app.rows())
        assertEquals("for a page drawn anew", rows, app.stats.lastFromPlays.map { it.song to it.fact })
        app.fake.failing = false
        assertEquals("the log again", rows.drop(1), app.rows())
        assertEquals("the log again, for a page drawn anew", rows.drop(1), app.stats.lastFromPlays.map { it.song to it.fact })
    }

    @Test
    fun `a count that fails, or a read of the songs it leaves out, is logged without a name, is no look, and leaves the rows as they were`() {
        val failed = "from your plays: not counted (IllegalStateException)"
        for (what in listOf("count", "never", "left out")) {
            file.delete()
            logged.clear()
            val app = App(loved(harbour) + listening)
            app.broken = what
            assertEquals("$what, before the look", emptyList<String>() to listOf(failed), runCatching { app.titles() }.getOrElse { listOf("thrown") } to logged)
            assertFalse("$what, nothing kept", file.exists())
            app.broken = ""
            assertEquals("$what, the next ask looks", listOf("Harbour Glass"), app.titles())
            app.broken = what
            assertEquals("$what, after the look", listOf("Harbour Glass") to listOf(failed, failed), runCatching { app.titles() }.getOrElse { listOf("thrown") } to logged)
            app.failure = CancellationException("the page left")
            assertEquals("$what, an ask given up", true to 2, (runCatching { app.titles() }.exceptionOrNull() is CancellationException) to logged.size)
        }
    }

    @Test
    fun `the log is counted once at each ask, the week's first too`() {
        val app = App(loved(harbour) + pairs() + listening)
        assertEquals(listOf("Harbour Glass", "Slow Lantern") to 1, app.titles() to app.counts)
        assertEquals("the next ask", listOf("Harbour Glass", "Slow Lantern") to 2, app.titles() to app.counts)
    }

    // The week

    @Test
    fun `what a week's look found stands until Sunday's end, over a start too, whatever comes to be true meanwhile`() {
        now = at(LocalDate.of(2026, 12, 28), "00:00")
        val app = App(loved(harbour) + listening)
        assertEquals(listOf("Harbour Glass"), app.titles())
        runBlocking { app.log.putAll(loved(moss, times = 12) + pairs()) }
        for ((day, time) in listOf("2026-12-28" to "00:01", "2026-12-30" to "12:00", "2027-01-03" to "23:59")) {
            now = at(LocalDate.parse(day), time)
            assertEquals("$day $time", listOf("Harbour Glass"), app.titles())
            app.stats = app.start()
            assertEquals("$day $time, after a start", listOf("Harbour Glass"), app.titles())
        }
        now = at(LocalDate.of(2027, 1, 4), "00:00")
        assertEquals("on Monday", listOf("Paper Moss", "Slow Lantern"), app.titles())
    }

    @Test
    fun `flown west over Monday's midnight the week's songs stay, and a clock once far ahead doesn't hold them`() {
        now = at(LocalDate.of(2026, 12, 28), "00:30")
        val app = App(loved(harbour) + listening)
        assertEquals(listOf("Harbour Glass"), app.titles())
        runBlocking { app.log.putAll(loved(moss, times = 12)) }
        assertEquals("Sunday again", listOf("Harbour Glass"), app.titles(ZoneId.of("America/New_York")))
        assertEquals("and home", listOf("Harbour Glass"), app.titles())

        file.delete()
        now = at(LocalDate.of(2028, 5, 2), "12:00")
        val ahead = App(loved(harbour) + listening)
        assertEquals(listOf("Harbour Glass"), ahead.titles())
        now = at(today, "12:00")
        runBlocking { ahead.log.putAll(loved(moss, times = 12)) }
        assertEquals("the clock set right", listOf("Paper Moss"), ahead.titles())
    }

    @Test
    fun `a song it has shown stays away for the 12 weeks after`() {
        val app = App(loved(harbour) + loved(moss, times = 8) + loved(ember, times = 7) + pairs() + listening)
        val weeks = List(15) {
            app.stats = app.start()
            app.titles().also { now += 7 * 86_400_000L }
        }
        val first = listOf(listOf("Harbour Glass", "Slow Lantern"), listOf("Paper Moss"), listOf("Ember Road"))
        assertEquals(first + List(10) { emptyList() } + first.take(2), weeks)
    }

    @Test
    fun `a song it has shown stays away under its new name and place too`() {
        for (its in anew) {
            file.delete()
            with(harbour, moss)
            val app = App(loved(harbour) + loved(moss, times = 8) + listening)
            assertEquals(listOf("Harbour Glass"), app.titles())
            with(its, moss)
            now += 7 * 86_400_000L
            assertEquals(its.path, listOf("Paper Moss"), app.titles())
        }
    }

    @Test
    fun `what it keeps, once unreadable, is looked for anew`() {
        val app = App(loved(harbour) + listening)
        file.writeText("{\"week\":")
        assertEquals(listOf("Harbour Glass"), app.titles())
        assertEquals(listOf("from your plays: unreadable (JsonDecodingException)"), logged)
        runBlocking { app.log.putAll(loved(moss, times = 12)) }
        app.stats = app.start()
        assertEquals("kept again", listOf("Harbour Glass"), app.titles())
        assertEquals(1, logged.size)
    }

    // Left out of Insights, and never to be suggested

    @Test
    fun `a song marked Never suggest has no row, nor has one picked after it`() {
        val app = App(loved(harbour) + loved(moss, times = 8) + pairs() + listening)
        never = listOf(harbour.ref)
        assertEquals("before the look", listOf("Paper Moss", "Slow Lantern"), app.titles())
        never = listOf(copper.ref)
        assertEquals("the one before it", listOf("Paper Moss"), app.titles())
        never = listOf(moss.ref)
        assertEquals("after the look", listOf("Slow Lantern"), app.titles())
    }

    @Test
    fun `a song left out of Insights has no row, nor has one picked after it`() {
        val app = App(loved(harbour) + loved(moss, times = 8) + pairs() + listening)
        leftOut = listOf(harbour.ref)
        assertEquals("before the look", listOf("Paper Moss", "Slow Lantern"), app.titles())
        leftOut = listOf(copper.ref)
        assertEquals("the one before it", listOf("Paper Moss"), app.titles())
        leftOut = listOf(moss.ref)
        assertEquals("after the look", listOf("Slow Lantern"), app.titles())
        assertTrue(file.exists())
    }
}
