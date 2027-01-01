package app.lyrify.stats

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.VOLUME
import app.lyrify.library.song
import app.lyrify.player.SourceKind
import app.lyrify.settings.Settings
import app.lyrify.stats.Fact.After
import app.lyrify.stats.Fact.Times
import app.lyrify.suggestions.othersChose
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.random.Random

/** The counted facts: "You played this 9 times, last in June" and "after Copper Sky on 6 days". Made-up plays only. */
class FactsTest {
    private val amman = ZoneId.of("Asia/Amman")
    private val today = LocalDate.of(2026, 12, 29)
    private val now = at(today, "12:00")
    private val june = LocalDate.of(2026, 6, 20)

    private val harbour = song("Music/Mira Solen/Harbour Glass.mp3", title = "Harbour Glass", artist = "Mira Solen", id = 1)
    private val copper = song("Music/Kestrel/Copper Sky.mp3", title = "Copper Sky", artist = "Kestrel", id = 2)
    private val moss = song("Music/Halden/Paper Moss.mp3", title = "Paper Moss", artist = "Halden", id = 3)
    private val others = (0..9).map { song("Music/Other/$it.mp3", title = "Other $it", artist = "Other $it", id = 10L + it) }
    private var library = Library.of(listOf(harbour, copper, moss) + others, Settings())

    private fun at(day: LocalDate, time: String, zone: ZoneId = amman): Long = day.atTime(LocalTime.parse(time)).atZone(zone).toInstant().toEpochMilli()

    private fun play(song: Song, at: Long, source: SourceKind = SourceKind.SONGS, list: String? = null, by: StartedBy = StartedBy.PICKED, heard: Long = song.durationMs, zone: ZoneId = amman) = LoggedPlay(
        song.ref, at, heard, heard * 2 >= song.durationMs, PlayStart(by, source, false, null, playlistId = list),
        zone.rules.getOffset(java.time.Instant.ofEpochMilli(at)).totalSeconds / 60, PlayEnded(if (heard == song.durationMs) PlayEnd.FINISHED else PlayEnd.NEXT, heard),
    )

    private fun imported(song: Song, at: Long) = LoggedPlay(song.ref, at, 0, true, imported = true)

    /** [song] heard once on each of [days], in the morning. */
    private fun heard(song: Song, days: List<LocalDate>) = days.map { play(song, at(it, "09:00")) }

    /** 9 plays of [song] up to [last], six of them in the 90 days before it. */
    private fun loved(song: Song, last: LocalDate = june) = heard(song, listOf(200L, 150, 120, 20, 16, 12, 8, 4, 0).map(last::minusDays))

    /** One of the others heard in the evening of each of the [days] days before today. */
    private fun listening(days: Int = 12) = (1..days).map { play(others[it % 10], at(today.minusDays(it.toLong()), "20:00")) }

    private fun stats(plays: List<LoggedPlay>) = PlayStats(FakePlayLog(plays.sortedBy { it.startedAt }), { library }, Dispatchers.Unconfined)

    private fun said(plays: List<LoggedPlay>, song: Song = harbour, at: Long = now, zone: ZoneId = amman): List<Fact> = facts(plays, library, zone, at, setOf(song.path))[song.path].orEmpty()

    private val nine = listOf(Times(9, at(june, "09:00")))

    /** [song] picked [gapMs] after the end of [led], on each of [days]. */
    private fun pairs(days: List<LocalDate>, song: Song = harbour, led: Song = copper, time: String = "18:00", gapMs: Long = 1_000, first: (Song, Long) -> LoggedPlay = { it, at -> play(it, at) }, then: (Song, Long) -> LoggedPlay = { it, at -> play(it, at) }) =
        days.flatMap { day -> listOf(first(led, at(day, time)), then(song, at(day, time) + led.durationMs + gapMs)) }

    private val evenings = (1L..6L).map(today::minusDays)

    // How often, and last when

    @Test
    fun `a song once loved and then quiet is said with the numbers of Song info`() = runBlocking {
        val plays = loved(harbour) + listening()
        assertEquals(nine, said(plays))
        assertEquals(nine.single(), stats(plays).plays(harbour.ref)!!.let { Times(it.count, it.lastPlayedAt!!) })
        assertEquals("only the songs asked for", setOf(harbour.path), facts(plays + loved(moss), library, amman, now, setOf(harbour.path, others[0].path)).keys)
    }

    @Test
    fun `the numbers are Song info's in any history, moved files, imports, Camps and restored plays in it`() = runBlocking {
        val dice = Random(471)
        var said = 0
        var withImports = 0
        var moved = 0
        var inCamps = 0
        var importLast = 0
        repeat(300) { run ->
            val old = harbour.copy(ref = SongRef(VOLUME + "Music/Old/Harbour Glass.mp3", 1))
            val last = june.minusDays(dice.nextLong(100))
            val plays = (0 until 6 + dice.nextInt(8)).flatMap { n ->
                val day = last.minusDays(n * dice.nextLong(1, 9))
                val own = play(if (dice.nextInt(3) == 0) old else harbour, at(day, "09:00") + n)
                listOf(
                    when (dice.nextInt(12)) {
                        0 -> own.copy(start = null, end = null, zoneOffsetMinutes = null)
                        // Without the id, which a play may lack.
                        1, 2, 3 -> own.copy(song = SongRef(own.song.path))
                        4 -> own.copy(heardMs = 3_000, counted = false, end = PlayEnded(PlayEnd.NEXT, 3_000))
                        5, 6 -> own.copy(heardMs = 300, counted = false, end = PlayEnded(PlayEnd.NEXT, 300))
                        else -> own
                    },
                ) + if (n == 0 || dice.nextInt(4) > 0) emptyList() else listOf(imported(if (dice.nextBoolean()) old else harbour, at(day, "03:00") + n))
            } + when (dice.nextInt(4)) {
                0 -> listOf(play(harbour, at(last.plusDays(2), "22:00"), SourceKind.CAMP))
                1 -> listOf(imported(harbour, at(last.plusDays(2), "22:00")))
                2 -> listOf(play(harbour, at(last.minusDays(3), "22:00"), SourceKind.CAMP))
                else -> emptyList()
            }
            val log = (plays + listening()).distinctBy { it.song.path to it.startedAt }
            val fact = said(log).filterIsInstance<Times>().singleOrNull() ?: return@repeat
            assertEquals("history $run", stats(log).plays(harbour.ref)!!.let { Times(it.count, it.lastPlayedAt!!) }, fact)
            said++
            if (plays.any { it.imported }) withImports++
            if (plays.any { it.song.path == old.path }) moved++
            if (plays.any(::othersChose)) inCamps++
            if (plays.maxBy { it.startedAt }.imported) importLast++
        }
        assertTrue("said $said, with imports $withImports, moved $moved, in Camps $inCamps, an import last $importLast", said > 50 && withImports > 20 && moved > 20 && inCamps > 20 && importLast > 10)
    }

    @Test
    fun `6 plays on 4 days within 90, then 60 quiet days with something heard on 10 of them, and not one less`() {
        val six = listOf(80L, 80, 40, 20, 20, 0).mapIndexed { n, days -> play(harbour, at(june.minusDays(days), "09:00") + n * 600_000L) }
        assertEquals(listOf(Times(6, six.last().startedAt)), said(six + listening()))
        assertEquals("5 plays", emptyList<Fact>(), said(six.drop(1) + listening()))
        assertEquals("5 heard to the end of 6 counted", emptyList<Fact>(), said(six.drop(1) + play(harbour, six[0].startedAt, heard = harbour.durationMs * 6 / 10).copy(counted = true) + listening()))
        assertEquals("one of them left at 2 minutes", emptyList<Fact>(), said(six.drop(1) + play(harbour, six[0].startedAt, heard = 120_000) + listening()))
        assertEquals("3 days", emptyList<Fact>(), said(six.map { if (it.startedAt == six[2].startedAt) play(harbour, at(june, "05:00")) else it } + listening()))
        assertEquals("the first two 91 days before", emptyList<Fact>(), said(six.map { if (it in six.take(2)) it.copy(startedAt = it.startedAt - 11 * DAY) else it } + listening()))

        val quiet = loved(harbour, today.minusDays(60)) + listening()
        assertEquals("60 days", 1, said(quiet, at = at(today, "09:00")).size)
        assertEquals("a minute less", emptyList<Fact>(), said(quiet, at = at(today, "08:59")))

        assertEquals("10 days", nine, said(loved(harbour) + listening(10)))
        assertEquals("9 days", emptyList<Fact>(), said(loved(harbour) + listening(9)))
        assertEquals("in a Camp or left at half", emptyList<Fact>(), said(loved(harbour) + listening(9) + play(others[0], at(today.minusDays(20), "20:00"), SourceKind.CAMP) + play(others[0], at(today.minusDays(21), "20:00"), heard = 120_000)))
    }

    @Test
    fun `the number said is 6 or more, where a play heard to its end counts only later too`() = runBlocking {
        // Heard to nine tenths, as Settings has a play count at its very end.
        val plays = loved(harbour).dropLast(1).map { it.copy(heardMs = harbour.durationMs * 9 / 10, counted = false, end = PlayEnded(PlayEnd.NEXT, harbour.durationMs * 9 / 10)) } + loved(harbour).last() + listening()
        fun with(imports: Int) = plays + List(imports) { imported(harbour, at(june.minusDays(30), "03:00") + it) }
        assertEquals("one counted", emptyList<Fact>(), said(plays))
        assertEquals("5", emptyList<Fact>(), said(with(4)))
        assertEquals("6", listOf(Times(6, at(june, "09:00"))), said(with(5)))
        assertEquals("6 in Song info", 6, stats(with(5)).plays(harbour.ref)!!.count)
    }

    @Test
    fun `any later play but an early skip ends the quiet, one still going once it counts`() {
        val plays = loved(harbour) + listening()
        val july = at(LocalDate.of(2026, 7, 9), "09:00")
        assertEquals("skipped early", nine, said(plays + play(harbour, july, heard = 3_000)))
        assertEquals("left before it counted", emptyList<Fact>(), said(plays + play(harbour, july, heard = 40_000)))
        assertEquals("dated ahead", emptyList<Fact>(), said(plays + play(harbour, now + DAY)))
        val going = play(harbour, now - 60_000, heard = 60_000).copy(end = null)
        assertEquals("still going", nine, said(plays + going))
        assertEquals("it counts", emptyList<Fact>(), said(plays + going.copy(heardMs = 120_000, counted = true)))
    }

    @Test
    fun `plays in a Camp, from the Huddle and an import's are in the number and may be the last, as in Song info, but earn no line`() = runBlocking {
        val plays = loved(harbour) + listening()
        val elsewhere = listOf("Camp" to { time: Long -> play(harbour, time, SourceKind.CAMP) }, "Huddle" to { time: Long -> play(harbour, time, SourceKind.HUDDLE) }, "import" to { time: Long -> imported(harbour, time) })
        for ((name, other) in elsewhere) {
            for ((day, lastAt) in listOf(june.minusDays(30) to nine.single().lastAt, june.plusDays(1) to at(june.plusDays(1), "22:00"))) {
                val all = plays + other(at(day, "22:00"))
                assertEquals("$name on $day", listOf(Times(10, lastAt)), said(all))
                assertEquals("$name on $day, in Song info", Times(10, lastAt), stats(all).plays(harbour.ref)!!.let { Times(it.count, it.lastPlayedAt!!) })
            }
            assertEquals("$name last week", emptyList<Fact>(), said(plays + other(at(today.minusDays(7), "22:00"))))
            assertEquals("$name the sixth", emptyList<Fact>(), said(plays.filterNot { it.startedAt == at(june.minusDays(4), "09:00") } + other(at(june.minusDays(4), "09:00"))))
        }
    }

    @Test
    fun `a short song left past its half counts, as in Song info, though it was left early`() {
        val brief = harbour.copy(durationMs = 40_000)
        library = Library.of(listOf(brief, copper, moss) + others, Settings())
        val plays = loved(brief) + listening()
        val july = at(LocalDate.of(2026, 7, 9), "09:00")
        assertEquals("before its half", nine, said(plays + play(brief, july, heard = 12_000)))
        assertEquals("past it", listOf(Times(10, july)), said(plays + play(brief, july, heard = 22_000)))
        assertEquals("last week", emptyList<Fact>(), said(plays + play(brief, at(today.minusDays(7), "09:00"), heard = 22_000)))
    }

    @Test
    fun `a song skipped early twice since it was last heard to its end has no fact, a search's skips left out`() {
        val plays = loved(harbour) + listening()
        fun skips(vararg days: Long) = days.map { play(harbour, at(june.plusDays(it), "10:00"), heard = 3_000) }
        assertEquals("once", nine, said(plays + skips(30)))
        assertEquals("twice", emptyList<Fact>(), said(plays + skips(30, 40)))
        assertEquals("twice, before the last time", nine, said(plays + skips(-3, -2)))
        val ahead = play(harbour, now + DAY)
        assertEquals("after another song", listOf(After(copper.path, 6)), said(pairs(evenings) + ahead))
        assertEquals("a play dated ahead lets no skip go", emptyList<Fact>(), said(pairs(evenings) + listOf("09:00", "10:00").map { play(harbour, at(today, it), heard = 3_000) } + ahead))
        val search = listOf(30L, 40).flatMap { day -> listOf(others[0], harbour, others[1]).mapIndexed { n, song -> play(song, at(june.plusDays(day), "10:00") + n * 5_000, heard = 3_000) } }
        assertEquals("while searching", nine, said(plays + search))
        assertEquals("after another song too", emptyList<Fact>(), said(pairs(evenings) + listOf("09:00", "10:00").map { play(harbour, at(today, it), heard = 3_000) }))
    }

    // After another song

    @Test
    fun `a song picked by hand right after another on 6 days is said after it, each day once`() {
        assertEquals(listOf(After(copper.path, 6)), said(pairs(evenings)))
        assertEquals("5 days", emptyList<Fact>(), said(pairs(evenings.take(5)) + pairs(evenings.take(5), time = "22:00")))
        assertEquals("both facts", listOf(Times(14, at(june, "18:03:21")), After(copper.path, 6)), said(loved(harbour).dropLast(1) + pairs((0L..5L).map(june::minusDays)) + listening()))
    }

    @Test
    fun `it was picked after it on half of the days on which anything was, a pick skipped at once and the same song again too`() {
        val half = pairs(evenings) + pairs((7L..12L).map(today::minusDays), song = moss)
        assertEquals("6 of 12 days", listOf(After(copper.path, 6)), said(half))
        val day = listOf(today.minusDays(13))
        for ((what, plays) in listOf(
            "another song" to pairs(day, song = moss),
            "one skipped at once" to pairs(day, song = moss, then = { song, at -> play(song, at, heard = 3_000) }),
            "itself" to pairs(day, song = copper),
            "one no longer on the phone" to pairs(day, song = song("Music/Gone/Old Tide.mp3", id = 99)),
        )) assertEquals(what, emptyList<Fact>(), said(half + plays))
        for ((what, plays) in listOf(
            "once more that day" to pairs(listOf(today.minusDays(12)), song = moss, time = "12:00"),
            "by itself" to pairs(day, song = moss, then = { song, at -> play(song, at, by = StartedBy.AUTO) }),
            "from the Huddle" to pairs(day, song = moss, then = { song, at -> play(song, at, SourceKind.HUDDLE) }),
            "after a longer pause" to pairs(day, song = moss, gapMs = 30 * 60_000 + 1),
            "the other left at half" to pairs(day, song = moss, first = { song, at -> play(song, at, heard = 120_000) }),
            "the other in a Camp" to pairs(day, song = moss, first = { song, at -> play(song, at, SourceKind.CAMP) }),
            "dated ahead" to pairs(listOf(today.plusDays(4)), song = moss),
            "still going" to pairs(day, song = moss, then = { song, at -> play(song, at, heard = 40_000).copy(end = null) }),
        )) assertEquals(what, listOf(After(copper.path, 6)), said(half + plays))
    }

    @Test
    fun `what came by itself, late, after a song left or skipped, or among others' songs is no pick after it`() {
        val none = emptyList<Fact>()
        assertEquals("by itself", none, said(pairs(evenings, then = { song, at -> play(song, at, by = StartedBy.AUTO) })))
        assertEquals("skipped at once", none, said(pairs(evenings, then = { song, at -> play(song, at, heard = 3_000) })))
        assertEquals("one of seven skipped at once", listOf(After(copper.path, 6)), said(pairs(evenings) + pairs(listOf(today.minusDays(9)), then = { song, at -> play(song, at, heard = 3_000) })))
        assertEquals("the other left at half", none, said(pairs(evenings, first = { song, at -> play(song, at, heard = 120_000) })))
        assertEquals("30 minutes later", 1, said(pairs(evenings, gapMs = 30 * 60_000)).size)
        assertEquals("after a longer pause", none, said(pairs(evenings, gapMs = 30 * 60_000 + 1)))
        assertEquals("another skipped in between", none, said(pairs(evenings, gapMs = 9_000) + evenings.map { play(moss, at(it, "18:00") + copper.durationMs + 2_000, heard = 500) }))
        for (source in listOf(SourceKind.CAMP, SourceKind.HUDDLE)) {
            assertEquals("$source", none, said(pairs(evenings, then = { song, at -> play(song, at, source) })))
            assertEquals("the other: $source", none, said(pairs(evenings, first = { song, at -> play(song, at, source) })))
        }
        assertEquals("dated ahead", none, said(pairs(evenings.map { it.plusDays(10) })))
    }

    @Test
    fun `two songs of one album, one playlist or a list KJB suggested stand together without the user`() {
        fun lists(first: Pair<SourceKind, String?>, then: Pair<SourceKind, String?>) = said(pairs(evenings, first = { song, at -> play(song, at, first.first, first.second) }, then = { song, at -> play(song, at, then.first, then.second) })).size
        val (list, songs, suggested) = Triple(SourceKind.PLAYLIST, SourceKind.SONGS to null, SourceKind.SUGGESTIONS to null)
        assertEquals("one playlist", 0, lists(list to "p1", list to "p1"))
        assertEquals("two playlists", 1, lists(list to "p1", list to "p2"))
        assertEquals("one that is not known", listOf(0, 0), listOf(lists(list to null, list to "p1"), lists(list to "p1", list to null)))
        assertEquals("one of them from a playlist", listOf(1, 1), listOf(lists(songs, list to "p1"), lists(list to "p1", songs)))
        assertEquals("suggested", 0, lists(suggested, suggested))
        assertEquals("one of them suggested", listOf(1, 1), listOf(lists(songs, suggested), lists(suggested, songs)))
        assertEquals("a play from before KJB kept its list", 0, said(pairs(evenings, first = { song, at -> play(song, at).copy(start = null) }, then = { song, at -> play(song, at, list, "p1") })).size)

        fun retagged(edit: (Song) -> Song) {
            library = Library.of(listOf(harbour, copper).map(edit) + moss + others, Settings())
        }
        retagged { it.copy(album = "Tide Charts", albumArtist = "Wren") }
        assertEquals("one album", 0, said(pairs(evenings)).size)
        retagged { it.copy(album = "Tide Charts") }
        assertEquals("two albums of one name", 1, said(pairs(evenings)).size)
    }

    @Test
    fun `a song is never said to be played after a copy of itself, whatever its title has more`() {
        val copy = song("Download/Copper Sky.m4a", artist = "Kestrel", id = 4)
        fun after(title: String, artist: String? = "Kestrel"): List<Fact> {
            library = Library.of(listOf(copy.copy(title = title, artist = artist), copper) + others, Settings())
            return said(pairs(evenings, song = copy), copy)
        }
        for (title in listOf("Copper Sky", "COPPER SKY", "Copper Sky (Remastered)", "Copper Sky - 2015 Remaster", "Copper Sky (feat. Auk)", "Copper Sky feat. Auk", "04. Copper Sky (Official Video)")) assertEquals(title, emptyList<Fact>(), after(title))
        for (title in listOf("Kestrel - Copper Sky (Official Video)", "Copper Sky - Kestrel")) assertEquals("the artist in the title: $title", emptyList<Fact>(), after(title, artist = null))
        assertEquals("another song", listOf(After(copper.path, 6)), after("Copper Sky Nights"))
    }

    @Test
    fun `what follows the dash is a version only when it says nothing else`() {
        fun after(title: String, first: String, artist: String): List<Fact> {
            val (led, then) = listOf(copper.copy(title = first, artist = artist), song("Download/Then.m4a", title = title, artist = artist, id = 4))
            library = Library.of(listOf(led, then, moss) + others, Settings())
            return said(pairs(evenings, song = then, led = led), then)
        }
        assertEquals("another artist's name is a song's title", emptyList<Fact>(), after("Halden - Live", first = "Halden", artist = "Mira Solen"))
        assertEquals("no plain one on the phone", emptyList<Fact>(), after("Harrow - 2015 Remaster", first = "Harrow - Live", artist = "Harrow"))
        assertEquals("a title of its own", listOf(After(copper.path, 6)), after("Harrow - Live for the Evening", first = "Harrow", artist = "Harrow"))
    }

    @Test
    fun `of several songs before it the one of the most days is said, while it is on the phone`() {
        val plays = pairs((1L..7L).map(today::minusDays)) + pairs((8L..13L).map(today::minusDays), led = moss)
        assertEquals(listOf(After(copper.path, 7)), said(plays))
        assertEquals("7 days, then 6 later ones after another", listOf(After(copper.path, 7)), said(pairs((7L..13L).map(today::minusDays)) + pairs(evenings, led = moss)))
        assertEquals("as many days: the latest", listOf(After(moss.path, 6)), said(pairs(evenings, led = moss) + pairs((7L..12L).map(today::minusDays))))
        val several = others.take(4).flatMapIndexed { n, led -> pairs(evenings, led = led, time = "1$n:00") }
        assertEquals("the same days: by path", listOf(After(others[3].path, 6)), said(several))
        library = Library.of(listOf(harbour, moss) + others, Settings())
        assertEquals("gone", listOf(After(moss.path, 6)), said(plays))
        val moved = song("Music/New/Copper Sky.mp3", title = "Copper Sky", artist = "Kestrel", id = 2)
        library = Library.of(listOf(harbour, moss, moved) + others, Settings())
        assertEquals("moved", listOf(After(moved.path, 7)), said(plays))
        library = Library.of(listOf(harbour, moss, copper) + others, Settings().let { it.copy(library = it.library.copy(hiddenSongs = listOf(copper.ref))) })
        assertEquals("hidden", listOf(After(moss.path, 6)), said(plays))
    }

    @Test
    fun `the days are those where the play was, a pair over midnight on the day of the pick`() {
        // Ten to and ten past midnight in New York are two days there, and one morning in Amman.
        val newYork = ZoneId.of("America/New_York")
        val day = today.minusDays(9)
        val plays = listOf(at(day, "23:46", newYork), at(day.plusDays(1), "00:06", newYork), at(day.plusDays(2), "23:46", newYork), at(day.plusDays(3), "00:06", newYork), at(day.plusDays(4), "23:46", newYork), at(day.plusDays(5), "00:06", newYork))
            .flatMap { listOf(play(copper, it, zone = newYork), play(harbour, it + copper.durationMs + 1_000, zone = newYork)) }
        assertEquals(listOf(After(copper.path, 6)), said(plays))
        val others = (0L..6L).map { at(today.minusDays(40 - it), if (it % 2 == 0L) "23:46" else "00:06", newYork) }.flatMap { listOf(play(copper, it, zone = newYork), play(moss, it + copper.durationMs + 1_000, zone = newYork)) }
        assertEquals("6 of 12 days there", listOf(After(copper.path, 6)), said(plays + others.dropLast(2)))
        assertEquals("6 of 13", emptyList<Fact>(), said(plays + others))
        val nights = { from: LocalDate, count: Int, song: Song -> (0 until count).flatMap { n -> listOf("23:46", "00:06").mapIndexed { late, time -> play(song, at(from.plusDays(2L * n + late), time, newYork), zone = newYork) } } }
        val six = nights(june, 2, harbour) + listOf("00:12", "00:18").map { play(harbour, at(june.plusDays(3), it, newYork), zone = newYork) }
        assertEquals("4 days of plays and 10 of listening there", listOf(Times(6, six.last().startedAt)), said(six + nights(today.minusDays(20), 5, this.others[0])))
        val midnight = pairs(evenings, time = "23:58") + pairs(listOf(evenings[0].plusDays(1)), time = "00:30")
        assertEquals("the last of them on the pick's own day too", listOf(After(copper.path, 6)), said(midnight))
    }

    private companion object {
        const val DAY = 86_400_000L
    }
}
