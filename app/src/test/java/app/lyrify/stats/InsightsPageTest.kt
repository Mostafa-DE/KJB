package app.lyrify.stats

import app.lyrify.audio.OutputKind
import app.lyrify.huddle.CampHistory
import app.lyrify.huddle.CampRecap
import app.lyrify.huddle.CampVisit
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.HuddleBackup
import app.lyrify.huddle.KeptCampSong
import app.lyrify.huddle.KeptReaction
import app.lyrify.huddle.RecapSong
import app.lyrify.huddle.campRecapsOf
import app.lyrify.huddle.fullCamp
import app.lyrify.library.Library
import app.lyrify.library.Playlist
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.VOLUME
import app.lyrify.library.song
import app.lyrify.player.SourceKind
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import app.lyrify.suggestions.FriendPlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The Insights page (KJB v4, the approved mockup): each card's figures for a period and the period before, from made-up
 * plays. The phone is in Amman (UTC+3 all year, its week from Monday, its weekend Friday and Saturday) unless a test says
 * otherwise; now is Thursday 26 November 2026, 21:40. Made-up names only.
 */
class InsightsPageTest {
    private val amman = ammanCalendar.zone

    private fun at(text: String): Long = ZonedDateTime.parse(text).toInstant().toEpochMilli()

    /** [day] of November 2026 at [time], Amman. */
    private fun nov(day: Int, time: String = "12:00"): Long = at("2026-11-%02dT$time+03:00[Asia/Amman]".format(day))

    /** [day] of October 2026 at [time], Amman. */
    private fun oct(day: Int, time: String = "12:00"): Long = at("2026-10-%02dT$time+03:00[Asia/Amman]".format(day))

    private val now = nov(26, "21:40")

    // Low Sun: Kestrel's album of four, 2014, Indie.
    private val copper = song("Music/Low Sun/01 Copper Sky.mp3", artist = "Kestrel", album = "Low Sun", track = 1, year = 2014, genre = "Indie", id = 1, addedAt = 1_000)
    private val tide = song("Music/Low Sun/02 Tidewater.mp3", artist = "Kestrel", album = "Low Sun", track = 2, year = 2014, genre = "Indie", id = 2, addedAt = 2_000)
    private val lantern = song("Music/Low Sun/03 Lanterns.mp3", artist = "Kestrel", album = "Low Sun", track = 3, year = 2014, genre = "Indie", id = 3, addedAt = 3_000)
    private val signal = song("Music/Low Sun/04 Signal Fires.mp3", artist = "Kestrel", album = "Low Sun", track = 4, year = 2014, genre = "Indie", id = 4, addedAt = 4_000)

    // Tidelines: Mira Solen's, 2019, Folk. Night Drive: The Lowlands', 2008, Electronic. A loose song of Bexley Rowe's, 1996.
    private val harbour = song("Music/Tidelines/01 Paper Harbour.mp3", artist = "Mira Solen", album = "Tidelines", track = 1, year = 2019, genre = "Folk", id = 5, addedAt = 5_000)
    private val glass = song("Music/Tidelines/02 Glass Harbour.mp3", artist = "Mira Solen", album = "Tidelines", track = 2, year = 2019, genre = "Folk", id = 6, addedAt = 6_000)
    private val north = song("Music/Night Drive/Northbound.mp3", artist = "The Lowlands", album = "Night Drive", year = 2008, genre = "Electronic", id = 7, addedAt = 7_000)
    private val kite = song("Music/Loose/Kite Season.mp3", artist = "Bexley Rowe", year = 1996, genre = "Folk", id = 8, addedAt = 8_000)

    // A podcast episode, and a book's part (the book log's).
    private val talk = song("Music/Shows/Small Talk 12.mp3", artist = "Small Talk Radio", isPodcast = true, id = 9, addedAt = 9_000)
    private val saltRoad = SongRef(VOLUME + "Audiobooks/Salt Road/part 1.m4b")

    private val library = Library.of(listOf(copper, tide, lantern, signal, harbour, glass, north, kite, talk), Settings())

    private fun play(song: Song, startedAt: Long, heardMs: Long = 120_000, counted: Boolean = true, zone: Int? = null, clockMs: Long? = null) =
        LoggedPlay(song.ref, startedAt, heardMs, counted, zoneOffsetMinutes = zone, clockMs = clockMs)

    /** [count] plays of [song] that counted, ten minutes apart from [from]. */
    private fun plays(song: Song, count: Int, from: Long): List<LoggedPlay> = List(count) { play(song, from + it * 10 * MINUTE) }

    private fun bookPlay(startedAt: Long, heardMs: Long = 600_000, clockMs: Long? = null) = LoggedPlay(saltRoad, startedAt, heardMs, counted = false, clockMs = clockMs)

    private fun page(
        plays: List<LoggedPlay>,
        period: ListeningPeriod = ListeningPeriod.MONTH,
        books: List<LoggedPlay> = emptyList(),
        library: Library? = this.library,
        calendar: PhoneCalendar = ammanCalendar,
        now: Long = this.now,
        interactions: List<Interaction> = emptyList(),
        sources: PageSources = PageSources(),
        favourites: List<SongRef> = emptyList(),
    ): InsightsPage = runBlocking { stats(plays, books, library, interactions, sources, favourites).page(period, now, calendar) }

    private fun recap(plays: List<LoggedPlay>, month: YearMonth, calendar: PhoneCalendar = ammanCalendar, sources: PageSources = PageSources()): InsightsPage =
        runBlocking { stats(plays, emptyList(), library, sources = sources).page(month, now, calendar) }

    private fun stats(
        plays: List<LoggedPlay>,
        books: List<LoggedPlay>,
        library: Library?,
        interactions: List<Interaction> = emptyList(),
        sources: PageSources = PageSources(),
        favourites: List<SongRef> = emptyList(),
        leftOut: List<SongRef> = emptyList(),
    ) = PlayStats(
        FakePlayLog(plays.sortedBy { it.startedAt }, interactions),
        { library },
        Dispatchers.Unconfined,
        books = FakePlayLog(books),
        favourites = { favourites },
        sources = { from -> sources.copy(friendPlays = sources.friendPlays.filter { from == null || it.at >= from }) },
        leftOut = { leftOut },
    )

    /** [card], which must show. */
    private fun <T : Any> shown(card: T?): T {
        assertNotNull(card)
        return checkNotNull(card)
    }

    private fun minutes(vararg values: Long?): List<Long?> = values.map { it?.times(MINUTE) }

    // The period

    @Test
    fun `a week runs from the phone's first day of the week to today, against last week up to the same point`() {
        assertEquals(
            PagePeriod(
                kind = ListeningPeriod.WEEK,
                bounds = Period(nov(23, "00:00"), nov(30, "00:00")),
                firstDay = LocalDate.of(2026, 11, 23),
                lastDay = LocalDate.of(2026, 11, 26),
                going = true,
                before = Period(nov(16, "00:00"), nov(23, "00:00")),
                beforeUntil = nov(19, "21:40"),
            ),
            page(emptyList(), ListeningPeriod.WEEK).period,
        )
        val fromSunday = page(emptyList(), ListeningPeriod.WEEK, calendar = ammanCalendar.copy(firstDayOfWeek = DayOfWeek.SUNDAY)).period
        assertEquals(LocalDate.of(2026, 11, 22), fromSunday.firstDay)
        assertEquals(Period(nov(15, "00:00"), nov(22, "00:00")), fromSunday.before)
    }

    @Test
    fun `a month over ends on its last day against all of the month before, and all time starts on the first play's day`() {
        val october = recap(emptyList(), YearMonth.of(2026, 10)).period
        assertEquals(LocalDate.of(2026, 10, 31), october.lastDay)
        assertEquals(false, october.going)
        assertEquals(oct(1, "00:00"), october.beforeUntil)

        val all = page(listOf(play(copper, oct(3, "01:00"))), ListeningPeriod.ALL_TIME).period
        assertEquals(LocalDate.of(2026, 10, 3), all.firstDay)
        assertEquals(LocalDate.of(2026, 11, 26), all.lastDay)
        assertNull(all.before)
    }

    // Your time

    @Test
    fun `your time counts real minutes, books too, against last week up to the same point`() {
        val plays = listOf(
            play(copper, nov(23, "09:00"), clockMs = 100_000),
            play(harbour, nov(24, "10:00")),
            play(north, nov(26, "21:00")),
            // A podcast: time and a play, but no song, artist or album of the lists.
            play(talk, nov(25, "08:00")),
            // Last week up to Thursday 21:40, then after it: left out of the comparison.
            play(copper, nov(16, "09:00"), heardMs = 20 * MINUTE),
            play(tide, nov(19, "21:39"), heardMs = 20 * MINUTE),
            play(harbour, nov(19, "21:41")),
            play(north, nov(21)),
        )

        val time = shown(page(plays, ListeningPeriod.WEEK, books = listOf(bookPlay(nov(25, "07:00"), clockMs = 300_000))).cards.time)

        assertEquals(Totals(heardMs = 100_000 + 3 * 120_000L + 300_000, plays = 4, songs = 3, artists = 3, albums = 3), time.totals)
        assertEquals(Totals(heardMs = 40 * MINUTE, plays = 2, songs = 2, artists = 1, albums = 1), time.before)
    }

    @Test
    fun `the period before is left out when it had under 10 plays and under 30 minutes`() {
        val plays = listOf(play(copper, nov(23)), play(copper, nov(16), heardMs = 29 * MINUTE))

        assertNull(shown(page(plays, ListeningPeriod.WEEK).cards.time).before)
        assertNull(shown(page(plays, ListeningPeriod.WEEK).cards.time).heardBefore)
        assertNull(shown(page(plays, ListeningPeriod.ALL_TIME).cards.time).before)
    }

    @Test
    fun `the time step by step is a day each for a week or a month and a month each for a year or all time, none yet for days to come`() {
        val plays = listOf(
            play(copper, nov(23, "09:00"), heardMs = 60 * MINUTE),
            play(harbour, nov(23, "10:00"), heardMs = 30 * MINUTE),
            play(north, nov(26, "21:00"), heardMs = 10 * MINUTE),
            play(copper, nov(17), heardMs = 40 * MINUTE),
            play(tide, nov(22, "23:59"), heardMs = 50 * MINUTE),
            play(kite, oct(2), heardMs = 20 * MINUTE),
            play(kite, at("2026-09-30T23:00+03:00[Asia/Amman]"), heardMs = 5 * MINUTE),
        )
        val book = bookPlay(nov(25, "07:00"), heardMs = 45 * MINUTE)

        val week = shown(page(plays, ListeningPeriod.WEEK, books = listOf(book)).cards.time)
        assertEquals(Steps(Step.DAY, LocalDate.of(2026, 11, 23), minutes(90, 0, 45, 10, null, null, null)), week.heard)
        assertEquals(Steps(Step.DAY, LocalDate.of(2026, 11, 16), minutes(0, 40, 0, 0, 0, 0, 50)), week.heardBefore)
        assertEquals(week.totals.heardMs, week.heard.heardMs.sumOf { it ?: 0 })

        val month = shown(page(plays, ListeningPeriod.MONTH, books = listOf(book)).cards.time).heard
        assertEquals(30, month.heardMs.size)
        assertEquals(LocalDate.of(2026, 11, 1), month.first)
        assertEquals(minutes(90, 0, 45, 10, null, null, null, null), month.heardMs.subList(22, 30))
        assertEquals(40 * MINUTE, month.heardMs[16])

        val year = shown(page(plays, ListeningPeriod.YEAR, books = listOf(book)).cards.time).heard
        assertEquals(Steps(Step.MONTH, LocalDate.of(2026, 1, 1), minutes(0, 0, 0, 0, 0, 0, 0, 0, 5, 20, 235, null)), year)

        val all = shown(page(plays, ListeningPeriod.ALL_TIME, books = listOf(book)).cards.time)
        assertEquals(Steps(Step.MONTH, LocalDate.of(2026, 9, 1), minutes(5, 20, 235)), all.heard)
        assertNull(all.heardBefore)
    }

    @Test
    fun `a play counts on the day and at the hour it was heard, where it was heard`() {
        // Tuesday 02:00 in Amman is Monday 18:00 in New York, where it was heard.
        val away = play(copper, nov(24, "02:00"), zone = -300)
        val home = plays(harbour, 9, nov(24, "10:00"))

        val page = page(home + away, ListeningPeriod.WEEK)

        assertEquals(minutes(2, 18, 0, 0, null, null, null), shown(page.cards.time).heard.heardMs)
        assertEquals(120_000L, shown(page.cards.clock).hours[18])
    }

    @Test
    fun `a play heard where it is tomorrow already counts on today's step and day, so the steps still add up`() {
        // Thursday 21:30 in Amman is Friday 03:30 in Tokyo, where it was heard.
        val ahead = play(copper, nov(26, "21:30"), heardMs = 30 * MINUTE, zone = 540)

        val cards = page(plays(harbour, 9, nov(23)) + ahead, ListeningPeriod.WEEK).cards

        assertEquals(minutes(18, 0, 0, 30, null, null, null), shown(cards.time).heard.heardMs)
        assertEquals(minutes(18, 0, 0, 30, null, null, null), shown(cards.days).heard.heardMs)
        assertEquals(DayHeard(LocalDate.of(2026, 11, 26), 30 * MINUTE), shown(cards.days).busiest)
    }

    @Test
    fun `the period before goes up to the same day and time on the clock, across a clock change`() {
        val berlin = ammanCalendar.copy(zone = ZoneId.of("Europe/Berlin"), weekend = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY))
        // Sunday 25 October 2026 has 25 hours in Berlin: its noon is 157 hours into the week, the Sunday before's 156.
        val sundayNoon = at("2026-10-25T12:00+01:00[Europe/Berlin]")
        val plays = listOf(
            play(copper, at("2026-10-19T12:00+02:00[Europe/Berlin]")),
            play(harbour, at("2026-10-18T11:00+02:00[Europe/Berlin]"), heardMs = 40 * MINUTE),
            play(north, at("2026-10-18T12:30+02:00[Europe/Berlin]"), heardMs = 40 * MINUTE),
        )

        val page = page(plays, ListeningPeriod.WEEK, calendar = berlin, now = sundayNoon)

        assertEquals(at("2026-10-18T12:00+02:00[Europe/Berlin]"), page.period.beforeUntil)
        assertEquals(40 * MINUTE, shown(page.cards.time).before?.heardMs)
        // in1's Insights set the week against the same point.
        val insights = runBlocking { stats(plays, emptyList(), library).insights(ListeningPeriod.WEEK, sundayNoon, berlin.zone, DayOfWeek.MONDAY) }
        assertEquals(40 * MINUTE, insights.versus?.beforeHeardMs)
    }

    @Test
    fun `the period before goes up to the same date a year or a month earlier, a day the shorter month lacks at its last`() {
        fun beforeUntil(period: ListeningPeriod, now: String): Long? = page(emptyList(), period, now = at(now)).period.beforeUntil

        // 2024 has 29 February: 15 March is a day further into it than into 2025, but the same date.
        assertEquals(at("2024-03-15T12:00+03:00[Asia/Amman]"), beforeUntil(ListeningPeriod.YEAR, "2025-03-15T12:00+03:00[Asia/Amman]"))
        assertEquals(at("2023-02-28T12:00+03:00[Asia/Amman]"), beforeUntil(ListeningPeriod.YEAR, "2024-02-29T12:00+03:00[Asia/Amman]"))
        assertEquals(at("2025-02-28T12:00+03:00[Asia/Amman]"), beforeUntil(ListeningPeriod.MONTH, "2025-03-31T12:00+03:00[Asia/Amman]"))
    }

    @Test
    fun `a month's days follow the phone's calendar across a clock change`() {
        val berlin = ammanCalendar.copy(zone = ZoneId.of("Europe/Berlin"), weekend = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY))
        // 25 October 2026 has 25 hours in Berlin: a play at 23:30 is still on the 25th.
        val late = play(copper, at("2026-10-25T23:30+01:00[Europe/Berlin]"), heardMs = 10 * MINUTE)

        val heard = shown(recap(listOf(late), YearMonth.of(2026, 10), berlin).cards.time).heard

        assertEquals(31, heard.heardMs.size)
        assertEquals(10 * MINUTE, heard.heardMs[24])
    }

    // Every day you listened

    @Test
    fun `every day you listened has the run up to today, the period's longest run from its first day, and the busiest day`() {
        val plays = listOf(nov(2), nov(3), nov(4)).map { play(kite, it) } +
            (10..14).map { play(kite, nov(it)) } + plays(harbour, 2, nov(12, "18:00")) +
            listOf(nov(24), nov(25), nov(26, "08:00")).map { play(kite, it) }

        val days = shown(page(plays).cards.days)

        assertEquals(3, days.current)
        assertEquals(Run(5, LocalDate.of(2026, 11, 10)), days.longest)
        assertEquals(DayHeard(LocalDate.of(2026, 11, 12), 3 * 120_000L), days.busiest)
        assertEquals(page(plays).cards.time?.heard, days.heard)
    }

    @Test
    fun `of two runs as long, the longest run is the earlier`() {
        val plays = (2..4).map { play(kite, nov(it)) } + (10..12).map { play(kite, nov(it)) }

        assertEquals(Run(3, LocalDate.of(2026, 11, 2)), shown(page(plays).cards.days).longest)
    }

    @Test
    fun `a year's heat map has a day each, and a month over has no run up to today`() {
        val plays = (2..4).map { play(kite, oct(it)) }

        val year = shown(page(plays, ListeningPeriod.YEAR).cards.days)
        assertEquals(Steps(Step.DAY, LocalDate.of(2026, 1, 1), year.heard.heardMs), year.heard)
        assertEquals(365, year.heard.heardMs.size)
        assertEquals(listOf(2 * MINUTE, null), listOf(year.heard.heardMs[275], year.heard.heardMs[331]))

        val october = shown(recap(plays, YearMonth.of(2026, 10)).cards.days)
        assertNull(october.current)
        assertEquals(Run(3, LocalDate.of(2026, 10, 2)), october.longest)
    }

    @Test
    fun `every day you listened needs plays on two days`() {
        assertNull(page(plays(kite, 5, nov(3))).cards.days)
    }

    // Your day on a record

    @Test
    fun `the clock puts real minutes in the hour heard, and splits weekdays from the phone's own weekend`() {
        // Friday 20 November is a weekend day in Jordan, a weekday where the weekend is Saturday and Sunday.
        val plays = plays(kite, 4, nov(20, "10:00")) + plays(harbour, 6, nov(23, "21:00"))

        val jordan = shown(page(plays).cards.clock)
        assertEquals(21, jordan.peak)
        assertEquals(listOf(4 * 120_000L, 6 * 120_000L), listOf(jordan.hours[10], jordan.hours[21]))
        assertEquals(6 * 120_000L to 4 * 120_000L, jordan.weekdaysMs to jordan.weekendMs)

        val elsewhere = shown(page(plays, calendar = ammanCalendar.copy(weekend = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY))).cards.clock)
        assertEquals(10 * 120_000L to 0L, elsewhere.weekdaysMs to elsewhere.weekendMs)
    }

    @Test
    fun `the clock has the morning, afternoon, evening and night, and the time after 9 pm`() {
        val plays = plays(kite, 2, nov(3, "07:00")) + plays(kite, 2, nov(3, "13:00")) + plays(kite, 2, nov(3, "19:00")) +
            plays(kite, 2, nov(3, "21:30")) + plays(kite, 2, nov(3, "23:00"))

        val clock = shown(page(plays).cards.clock)

        assertEquals(listOf(240_000L, 240_000L, 480_000L, 240_000L), listOf(clock.morningMs, clock.afternoonMs, clock.eveningMs, clock.nightMs))
        assertEquals(480_000L, clock.lateMs)
    }

    @Test
    fun `the clock needs 10 plays that counted`() {
        assertNull(page(plays(kite, 9, nov(3))).cards.clock)
    }

    // The stories row

    @Test
    fun `the stories row lists each month with a recap, the latest first, with covers of its most played songs of different albums`() {
        val october = plays(copper, 4, oct(3)) + plays(tide, 3, oct(4)) + plays(harbour, 2, oct(5)) + plays(north, 1, oct(6))
        val august = plays(kite, 10, at("2026-08-10T12:00+03:00[Asia/Amman]"))
        val september = plays(kite, 9, at("2026-09-10T12:00+03:00[Asia/Amman]"))
        val november = plays(kite, 12, nov(3))
        val plays = october + august + september + november

        assertEquals(
            listOf(RecapMonth(YearMonth.of(2026, 10), listOf(copper, harbour, north)), RecapMonth(YearMonth.of(2026, 8), listOf(kite))),
            page(plays, ListeningPeriod.WEEK).cards.recaps,
        )
        assertEquals(emptyList<RecapMonth>(), recap(plays, YearMonth.of(2026, 10)).cards.recaps)
    }

    @Test
    fun `the rings of this month and this year so far have their own totals, whatever the page's period`() {
        // Nothing this week (from Monday 23 November); three plays earlier this month, two in October.
        val plays = plays(copper, 3, nov(10)) + plays(kite, 2, oct(5))
        val november = Totals(heardMs = 3 * 120_000L, plays = 3, songs = 1, artists = 1, albums = 1)
        val year = Totals(heardMs = 5 * 120_000L, plays = 5, songs = 2, artists = 2, albums = 1)

        val week = page(plays, ListeningPeriod.WEEK).cards
        assertNull(week.time)
        assertEquals(november to year, week.monthSoFar to week.yearSoFar)
        assertEquals(november to year, page(plays, ListeningPeriod.ALL_TIME).cards.let { it.monthSoFar to it.yearSoFar })
        // A year page with nothing this month: no month ring, whose story would be empty.
        val quietMonth = page(plays(kite, 2, oct(5)), ListeningPeriod.YEAR).cards
        assertEquals(null to Totals(heardMs = 2 * 120_000L, plays = 2, songs = 1, artists = 1, albums = 0), quietMonth.monthSoFar to quietMonth.yearSoFar)
        // A month's story has no stories row.
        assertEquals(null to null, recap(plays, YearMonth.of(2026, 10)).cards.let { it.monthSoFar to it.yearSoFar })
    }

    // The top lists

    @Test
    fun `the top lists rank the music by plays, each with its place in all of the period before and the song whose cover shows it`() {
        val november = plays(copper, 5, nov(3)) + plays(harbour, 4, nov(4)) + plays(tide, 3, nov(5)) + plays(north, 2, nov(6)) + plays(kite, 1, nov(7))
        // October: The Lowlands' plays come after the 26th, so only all of October ranks them.
        val october = plays(harbour, 6, oct(3)) + plays(north, 5, oct(28)) + plays(copper, 2, oct(5))

        val cards = page(november + october).cards

        val songs = shown(cards.songs)
        assertEquals(true, songs.compared)
        assertEquals(listOf(Triple(copper, 3, copper), Triple(harbour, 1, harbour), Triple(tide, null, tide), Triple(north, 2, north), Triple(kite, null, kite)), songs.rows.map { Triple(it.top.item, it.before, it.cover) })
        assertEquals(listOf(5, 4, 3, 2, 1), songs.rows.map { it.top.plays })
        assertEquals(
            listOf(Triple("Kestrel", 3, copper), Triple("Mira Solen", 1, harbour), Triple("The Lowlands", 2, north), Triple("Bexley Rowe", null, kite)),
            shown(cards.artists).rows.map { Triple(it.top.item.name, it.before, it.cover) },
        )
        assertEquals(listOf(Triple("Low Sun", 3, copper), Triple("Tidelines", 1, harbour), Triple("Night Drive", 2, north)), shown(cards.albums).rows.map { Triple(it.top.item.title, it.before, it.cover) })
    }

    @Test
    fun `the top lists are not compared for all time, nor against a period before with under 10 plays`() {
        val plays = plays(copper, 5, nov(3)) + plays(harbour, 4, nov(4)) + plays(tide, 3, nov(5)) + plays(harbour, 9, oct(3))

        assertEquals(false, shown(page(plays).cards.songs).compared)
        assertEquals(listOf(null, null, null), shown(page(plays).cards.songs).rows.map { it.before })
        assertEquals(false, shown(page(plays + plays(north, 1, oct(4)), ListeningPeriod.ALL_TIME).cards.songs).compared)
        assertEquals(true, shown(page(plays + plays(north, 1, oct(4))).cards.songs).compared)
    }

    @Test
    fun `the top lists need 10 music plays that counted`() {
        val plays = plays(copper, 4, nov(3)) + plays(harbour, 3, nov(4)) + plays(north, 2, nov(5)) + plays(talk, 5, nov(6))

        assertNull(page(plays).cards.songs)
        assertNull(page(plays).cards.artists)
        assertNotNull(page(plays + plays(kite, 1, nov(7))).cards.songs)
    }

    @Test
    fun `the top artist's run counts the weeks or months in a row it was number 1`() {
        // Kestrel leads this week and the two before; Mira Solen led the week before those.
        val weeks = listOf(nov(24), nov(17), nov(10)).flatMap { plays(copper, 4, it) + plays(harbour, 3, it + HOUR) + plays(north, 3, it + 2 * HOUR) } +
            plays(harbour, 5, nov(3)) + plays(copper, 1, nov(3) + HOUR)

        assertEquals(Loyalty.Running(3), shown(page(weeks, ListeningPeriod.WEEK).cards.artists).loyalty)
        // November (Kestrel 16 to Mira Solen's 14) and October: two months.
        assertEquals(Loyalty.Running(2), shown(page(weeks + plays(copper, 3, nov(26, "08:00")) + plays(copper, 10, oct(5)), ListeningPeriod.MONTH).cards.artists).loyalty)
        // Number 1 for this week only: no run to tell.
        assertNull(shown(page(weeks.filter { it.startedAt >= nov(20) } + plays(harbour, 9, nov(18)), ListeningPeriod.WEEK).cards.artists).loyalty)
    }

    @Test
    fun `a year's number 1 counts its months, and all time's says since when it leads`() {
        val year = listOf(1, 2, 4).flatMap { plays(copper, 4, at("2026-%02d-10T12:00+03:00[Asia/Amman]".format(it))) } +
            plays(harbour, 5, at("2026-03-10T12:00+03:00[Asia/Amman]")) + plays(north, 2, nov(5))

        assertEquals(Loyalty.MonthsOf(3, 11), shown(page(year, ListeningPeriod.YEAR).cards.artists).loyalty)

        // Mira Solen leads in September, Kestrel overtakes her in October and stays ahead.
        val all = plays(harbour, 5, at("2026-09-10T12:00+03:00[Asia/Amman]")) + plays(copper, 10, oct(10)) + plays(harbour, 3, nov(5)) + plays(north, 2, nov(6))
        assertEquals(Loyalty.Since(YearMonth.of(2026, 10)), shown(page(all, ListeningPeriod.ALL_TIME).cards.artists).loyalty)
    }

    @Test
    fun `the top song's busiest day`() {
        val plays = plays(copper, 3, nov(10)) + plays(copper, 2, nov(11)) + plays(harbour, 4, nov(12)) + plays(north, 2, nov(13))

        assertEquals(DayPlays(copper, LocalDate.of(2026, 11, 10), 3), shown(page(plays).cards.songs).firstsDay)
    }

    // Your taste

    @Test
    fun `your taste has the genres by plays, the plays by decade with the empty ones between, and the middle year`() {
        val plays = plays(copper, 5, nov(3)) + plays(tide, 3, nov(4)) + plays(harbour, 4, nov(5)) + plays(north, 2, nov(6)) + plays(kite, 1, nov(7))

        val taste = shown(page(plays).cards.taste)

        assertEquals(listOf("Indie" to 8, "Folk" to 5, "Electronic" to 2), taste.genres.map { it.item.name to it.plays })
        assertEquals(listOf(Decade(1990, 1), Decade(2000, 2), Decade(2010, 12)), taste.decades)
        assertEquals(2014, taste.middleYear)
    }

    @Test
    fun `decades need 10 plays of songs with a year, and the genres 2 genres`() {
        val untagged = song("Music/Loose/No Tags.mp3", artist = "Bexley Rowe", id = 20)
        val library = Library.of(listOf(copper, harbour, untagged), Settings())
        val plays = plays(copper, 5, nov(3)) + plays(harbour, 4, nov(4)) + plays(untagged, 3, nov(5))

        val taste = shown(page(plays, library = library).cards.taste)
        assertEquals(emptyList<Decade>(), taste.decades)
        assertNull(taste.middleYear)
        assertEquals(2, taste.genres.size)
        assertNull(page(plays(copper, 12, nov(3)) + plays(tide, 1, nov(4)), library = Library.of(listOf(copper, tide), Settings())).cards.taste?.genres?.takeIf { it.isNotEmpty() })
    }

    // How you listen

    private fun started(play: LoggedPlay, by: StartedBy, source: SourceKind = SourceKind.SONGS, shuffled: Boolean = false, end: PlayEnd? = PlayEnd.FINISHED, endedAtMs: Long = 200_000) =
        play.copy(start = PlayStart(by, source, shuffled, songKey = null), end = end?.let { PlayEnded(it, endedAtMs) })

    @Test
    fun `how you listen sorts the plays by what started them and how they ended, quick skips too, older plays left out`() {
        val day = nov(10)
        val plays = listOf(
            started(play(copper, day), StartedBy.PICKED),
            started(play(tide, day + 1 * MINUTE), StartedBy.PICKED),
            started(play(lantern, day + 2 * MINUTE), StartedBy.PICKED, end = PlayEnd.STOPPED),
            // Low Sun in order: two to the end, one skipped at 10 s, one moved on from at a minute.
            started(play(copper, day + 3 * MINUTE), StartedBy.AUTO, SourceKind.ALBUM),
            started(play(tide, day + 4 * MINUTE), StartedBy.AUTO, SourceKind.ALBUM),
            started(play(lantern, day + 5 * MINUTE, heardMs = 10_000, counted = false), StartedBy.AUTO, SourceKind.ALBUM, end = PlayEnd.NEXT, endedAtMs = 10_000),
            started(play(signal, day + 6 * MINUTE, heardMs = 60_000, counted = false), StartedBy.AUTO, SourceKind.ALBUM, end = PlayEnd.NEXT, endedAtMs = 60_000),
            // Shuffle: one to the end, three skipped early, two of them quick skips the log keeps apart.
            started(play(harbour, day + 7 * MINUTE), StartedBy.AUTO, shuffled = true),
            started(play(glass, day + 8 * MINUTE, heardMs = 500, counted = false), StartedBy.AUTO, shuffled = true, end = PlayEnd.NEXT, endedAtMs = 500),
            started(play(glass, day + 9 * MINUTE, heardMs = 400, counted = false), StartedBy.AUTO, shuffled = true, end = PlayEnd.JUMP, endedAtMs = 400),
            started(play(glass, day + 10 * MINUTE, heardMs = 20_000, counted = false), StartedBy.AUTO, shuffled = true, end = PlayEnd.NEXT, endedAtMs = 20_000),
            started(play(glass, day + 11 * MINUTE), StartedBy.AUTO, shuffled = true),
            started(play(north, day + 12 * MINUTE), StartedBy.SUGGESTED),
            started(play(kite, day + 13 * MINUTE), StartedBy.AUTO, SourceKind.SUGGESTIONS),
            started(play(kite, day + 14 * MINUTE), StartedBy.PICKED, SourceKind.HUDDLE),
            // From before KJB kept how plays began.
            play(copper, nov(2)),
            play(tide, nov(2, "13:00")),
        )

        val how = shown(page(plays).cards.how)

        assertEquals(Starts(picked = 3, inOrder = 4, shuffle = 5, suggestions = 2, huddle = 1), how.started)
        assertEquals(Ends(finished = 9, movedOn = 1, early = 4), how.ends)
        assertEquals(Ends(finished = 2, movedOn = 0, early = 3), how.shuffled)
        assertEquals(Ends(finished = 2, movedOn = 1, early = 1), how.inOrder)
        assertEquals(Skipped(glass, early = 3, plays = 4), how.mostSkipped)
    }

    @Test
    fun `how you listen needs 10 plays that keep how they began, and a song skipped early 3 times to name one`() {
        val few = List(9) { started(play(copper, nov(10) + it * MINUTE), StartedBy.PICKED) }
        assertNull(page(few).cards.how)
        assertNull(shown(page(few + started(play(tide, nov(11)), StartedBy.PICKED, end = PlayEnd.NEXT, endedAtMs = 5_000)).cards.how).mostSkipped)
    }

    // Moments

    @Test
    fun `moments find the song on repeat, the longest session, the latest night and a year ago today`() {
        val plays = plays(copper, 4, nov(10, "09:00")) + plays(harbour, 3, nov(11, "09:00")) +
            // Twelve 4-minute plays back to back from 20:00: 48 minutes; then, after a break, three more.
            List(12) { play(if (it < 7) north else kite, nov(12, "20:00") + it * 4 * MINUTE, heardMs = 4 * MINUTE) } +
            List(3) { play(lantern, nov(12, "21:10") + it * 4 * MINUTE, heardMs = 4 * MINUTE) } +
            listOf(play(glass, nov(13, "23:30")), play(harbour, nov(14, "01:48")), play(tide, nov(14, "06:30"))) +
            plays(signal, 3, at("2025-11-26T12:00+03:00[Asia/Amman]"))

        val moments = page(plays).cards.moments

        assertEquals(
            listOf(
                Moment.OnRepeat(north, LocalDate.of(2026, 11, 12), 7),
                Moment.LongestSession(java.time.LocalDateTime.of(2026, 11, 12, 20, 0), 48 * MINUTE, north),
                Moment.LatestNight(java.time.LocalDateTime.of(2026, 11, 14, 1, 48), harbour),
                Moment.YearAgo(signal, LocalDate.of(2025, 11, 26), 3),
            ),
            moments,
        )
    }

    @Test
    fun `moments find albums played start to finish, time zones, and the time faster speeds saved`() {
        val inOrder = listOf(copper, tide, lantern, signal).mapIndexed { i, song -> started(play(song, nov(10) + i * 5 * MINUTE, zone = 180), StartedBy.AUTO, SourceKind.ALBUM) }
        // Low Sun again, a song skipped; Tidelines in order, but only two songs long.
        val broken = listOf(copper, tide, signal).mapIndexed { i, song -> started(play(song, nov(11) + i * 5 * MINUTE, zone = 180), StartedBy.AUTO, SourceKind.ALBUM) }
        val short = listOf(harbour, glass).mapIndexed { i, song -> started(play(song, nov(12) + i * 5 * MINUTE, zone = 60), StartedBy.AUTO, SourceKind.ALBUM) }
        val podcast = play(talk, nov(13), heardMs = 30 * MINUTE, clockMs = 20 * MINUTE)
        val book = bookPlay(nov(14), heardMs = 60 * MINUTE, clockMs = 40 * MINUTE)

        val moments = page(inOrder + broken + short + podcast, books = listOf(book)).cards.moments

        assertEquals(
            listOf(
                Moment.StartToFinish(1, checkNotNull(library.albums.firstOrNull { it.title == "Low Sun" })),
                Moment.OnTheMove(listOf(180, 60)),
                Moment.Faster(booksMs = 20 * MINUTE, podcastsMs = 10 * MINUTE),
            ),
            moments.filter { it is Moment.StartToFinish || it is Moment.OnTheMove || it is Moment.Faster },
        )
    }

    @Test
    fun `on the move needs a time zone other than the phone's own, never only its summer time`() {
        val berlin = ammanCalendar.copy(zone = ZoneId.of("Europe/Berlin"), weekend = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY))
        val home = listOf(play(copper, at("2026-07-10T12:00+02:00[Europe/Berlin]"), heardMs = 10 * MINUTE, zone = 120), play(harbour, at("2026-11-10T12:00+01:00[Europe/Berlin]"), zone = 60))
        val amman = play(north, at("2026-08-01T12:00+03:00[Asia/Amman]"), zone = 180)
        // London in July is UTC+1, as Berlin is now in November: still a trip.
        val london = play(kite, at("2026-07-20T12:00+01:00[Europe/London]"), zone = 60)
        fun onTheMove(plays: List<LoggedPlay>) = page(plays, ListeningPeriod.YEAR, calendar = berlin).cards.moments.filterIsInstance<Moment.OnTheMove>()

        assertEquals(emptyList<Moment>(), onTheMove(home))
        // The phone's own time zone at the offset heard most there (UTC+2, its summer), the most heard first.
        assertEquals(listOf(Moment.OnTheMove(listOf(120, 180))), onTheMove(home + amman))
        assertEquals(listOf(Moment.OnTheMove(listOf(120, 60))), onTheMove(home + london))
    }

    @Test
    fun `the longest session is the longest listening, never a shorter one shown in its place`() {
        // A book for an hour without a break, then 40 minutes of music on another day.
        val book = List(6) { bookPlay(nov(10, "08:00") + it * 10 * MINUTE, heardMs = 10 * MINUTE) }
        val music = List(10) { play(north, nov(12, "20:00") + it * 4 * MINUTE, heardMs = 4 * MINUTE) }

        assertEquals(emptyList<Moment>(), page(music, books = book).cards.moments.filterIsInstance<Moment.LongestSession>())
        assertEquals(
            listOf(Moment.LongestSession(java.time.LocalDateTime.of(2026, 11, 12, 20, 0), 40 * MINUTE, north)),
            page(music).cards.moments.filterIsInstance<Moment.LongestSession>(),
        )
    }

    @Test
    fun `all time begins with the first play, and a month over has no year ago today`() {
        val plays = listOf(play(north, at("2025-02-14T19:00+03:00[Asia/Amman]"))) + plays(signal, 3, at("2025-10-26T12:00+03:00[Asia/Amman]")) + plays(copper, 10, nov(3))

        assertEquals(Moment.FirstPlay(north, LocalDate.of(2025, 2, 14)), page(plays, ListeningPeriod.ALL_TIME).cards.moments.firstOrNull())
        assertEquals(emptyList<Moment>(), page(plays, ListeningPeriod.ALL_TIME).cards.moments.filterIsInstance<Moment.YearAgo>())
        assertEquals(emptyList<Moment>(), recap(plays + plays(copper, 10, oct(3)), YearMonth.of(2026, 10)).cards.moments.filterIsInstance<Moment.YearAgo>())
    }

    // New to you, back again, still quiet

    @Test
    fun `new to you has the artists first heard in the period, those kept, the new songs' share, and where the artists came from`() {
        val known = plays(copper, 2, oct(10)) + LoggedPlay(kite.ref, oct(1), 0, counted = true, imported = true)
        val november = plays(copper, 5, nov(2)) +
            listOf(started(play(harbour, nov(3)), StartedBy.SUGGESTED), play(harbour, nov(5)), play(harbour, nov(7))) +
            started(play(north, nov(4)), StartedBy.PICKED, SourceKind.HUDDLE) + play(tide, nov(6)) + play(kite, nov(8))

        val found = shown(page(known + november).cards.found)

        assertEquals(listOf(FoundArtist(checkNotNull(library.artist("Mira Solen")), kept = true), FoundArtist(checkNotNull(library.artist("The Lowlands")), kept = false)), found.artists)
        assertEquals(3, found.songs)
        assertEquals(5 to 11, found.newPlays to found.plays)
        assertEquals(Triple(1, 1, 0), Triple(found.fromSuggestions, found.fromFriends, found.onYourOwn))

        val all = shown(page(known + november, ListeningPeriod.ALL_TIME).cards.found)
        assertEquals(listOf("Kestrel", "Mira Solen", "Bexley Rowe", "The Lowlands"), all.artists.map { it.artist.name })
        assertEquals(5, all.songs)
    }

    @Test
    fun `back again has the songs played after 60 quiet days, the longest quiet first, and the favourites still quiet stay on the period pages`() {
        val plays = plays(tide, 5, at("2026-08-01T12:00+03:00[Asia/Amman]")) + play(tide, nov(10)) +
            play(harbour, at("2026-09-01T12:00+03:00[Asia/Amman]")) + play(harbour, nov(11)) +
            play(copper, oct(20)) + plays(copper, 9, nov(3)) +
            plays(north, 5, at("2026-07-01T12:00+03:00[Asia/Amman]")) + plays(kite, 5, at("2026-07-02T12:00+03:00[Asia/Amman]")) + plays(signal, 5, at("2026-07-03T12:00+03:00[Asia/Amman]"))

        val cards = page(plays).cards

        assertEquals(listOf(Comeback(tide, 101), Comeback(harbour, 71)), cards.comebacks)
        assertEquals(listOf(signal, kite, north), cards.forgotten.map { it.item })
        assertEquals(emptyList<Top<Song>>(), recap(plays, YearMonth.of(2026, 10)).cards.forgotten)
    }

    // Your library

    @Test
    fun `your library counts its music, what was ever played, what the period added, file types, never played and dig deeper`() {
        val library = Library.of(
            listOf(copper, tide.copy(addedAt = nov(20)), lantern, signal, harbour, glass.copy(addedAt = nov(21), mimeType = "audio/flac"), north, kite.copy(mimeType = "audio/flac"), talk),
            Settings(),
        )
        val plays = plays(copper, 12, nov(3)) + plays(harbour, 8, nov(4)) + play(glass, nov(22)) + LoggedPlay(kite.ref, oct(1), 0, counted = true, imported = true)
        val lowSun = checkNotNull(library.albums.firstOrNull { it.title == "Low Sun" })

        val card = shown(page(plays, library = library).cards.library)

        assertEquals(Triple(8, 8 * 4_000_000L, 8 * 200_000L), Triple(card.songs, card.bytes, card.durationMs))
        assertEquals(4, card.played)
        assertEquals(2 to 1, card.added to card.addedPlayed)
        assertEquals(listOf(FileType("audio/mpeg", 6), FileType("audio/flac", 2)), card.types)
        assertEquals(listOf(tide.path, north.path, signal.path, lantern.path), card.neverPlayed.map { it.path })
        assertEquals(listOf(DigDeeper(lowSun, copper, lowSun.songs.drop(1))), card.digDeeper)
        // All time: added in the last 30 days.
        assertEquals(2, shown(page(plays, ListeningPeriod.ALL_TIME, library = library).cards.library).added)
        assertNull(recap(plays + plays(copper, 10, oct(5)), YearMonth.of(2026, 10)).cards.library)
    }

    // Milestones and badges

    @Test
    fun `milestones have those reached in the period, the next one and when this month's pace reaches it, and the badges of all time`() {
        val october = (1..20).flatMap { day -> plays(copper, 3, oct(day)) }
        val november = (1..15).flatMap { day -> listOf(play(copper, nov(day)), play(harbour, nov(day, "13:00")), play(copper, nov(day, "14:00"))) }
        val hundredth = (october + november).sortedBy { it.startedAt }[99].startedAt

        val card = shown(page(october + november).cards.milestones)

        assertEquals(listOf(Milestone(MilestoneKind.PLAYS, 100, hundredth)), card.reached)
        assertEquals(NextMilestone(MilestoneKind.PLAYS, 250, 145), card.next)
        assertEquals(YearMonth.of(2027, 2), card.nextAround)
        assertEquals(Run(20, LocalDate.of(2026, 10, 1)), card.longestRun)
        assertEquals(Milestone(MilestoneKind.PLAYS, 100, hundredth), card.plays)
        assertNull(card.hours)
        assertEquals(MonthArtists(YearMonth.of(2026, 11), 2), card.artistsMonth)
        assertEquals(0, card.booksFinished)
    }

    // Your listening type

    @Test
    fun `your listening type has the three strongest words, each with its number`() {
        val night = List(10) { started(play(copper, nov(10 + it, "22:00")), StartedBy.AUTO, shuffled = true) }
        val day = List(5) { started(play(harbour, nov(10 + it, "10:00")), StartedBy.PICKED) }
        val album = List(5) { started(play(north, nov(10 + it, "12:00")), StartedBy.AUTO, SourceKind.ALBUM) }
        val kestrel = checkNotNull(library.artist("Kestrel"))

        assertEquals(
            listOf(Trait(TraitKind.EXPLORER, 100), Trait(TraitKind.LOYAL, 50, kestrel), Trait(TraitKind.SHUFFLER, 50)),
            page(night + day + album).cards.traits,
        )
        assertEquals(
            listOf(Trait(TraitKind.LOYAL, 50, kestrel), Trait(TraitKind.SHUFFLER, 50), Trait(TraitKind.NIGHT_OWL, 50)),
            page(night + day + album, ListeningPeriod.ALL_TIME).cards.traits,
        )
        assertEquals(emptyList<Trait>(), page(night.take(9)).cards.traits)
    }

    // Read along, new favourites, your searches

    private fun lyrics(song: Song, at: Long) = Interaction(at, InteractionKind.LYRICS, 180, Target(TargetKind.SONG, song.path))

    private fun search(words: String?, at: Long, target: Target? = null) = Interaction(at, InteractionKind.SEARCH, 180, target, words)

    @Test
    fun `read along counts the times you turned to lyrics, the song read most, and the plays of songs with synced lyrics`() {
        val plays = plays(copper, 5, nov(3)) + plays(harbour, 5, nov(4))
        val opened = listOf(lyrics(harbour, nov(4, "08:00")), lyrics(harbour, nov(5)), lyrics(copper, nov(6)), lyrics(harbour, nov(7)), lyrics(copper, oct(3)), lyrics(copper, oct(4)))

        val card = page(plays, interactions = opened, sources = PageSources(synced = setOf(harbour.path))).cards.lyrics

        assertEquals(LyricsCard(opened = 4, most = harbour, mostTimes = 3, syncedPlays = 5, plays = 10), card)
        assertNull(page(plays, interactions = opened.drop(4)).cards.lyrics)
    }

    @Test
    fun `your searches count the searches, the taps, the plays within a minute, the words and what was opened`() {
        val searches = listOf(
            search("Kestrel", nov(10, "10:00"), Target(TargetKind.ARTIST, "Kestrel")),
            search("harbour lights", nov(10, "11:00"), Target(TargetKind.SONG, harbour.path)),
            search("HARBOUR", nov(10, "12:00")),
            // Words removed from Recent searches: the search stays, its words are gone.
            search(null, nov(10, "13:00"), Target(TargetKind.ALBUM, "Low Sun")),
            search("kite", oct(3)),
        )
        val plays = listOf(play(copper, nov(10, "10:00") + 30_000), play(harbour, nov(10, "11:02")))

        val card = shown(page(plays, interactions = searches).cards.searches)

        assertEquals(
            SearchesCard(4, tapped = 3, played = 1, words = listOf(WordCount("harbour", 2), WordCount("kestrel", 1), WordCount("lights", 1)), songs = 1, artists = 1, albums = 1, others = 0),
            card,
        )
        assertNull(page(plays).cards.searches)
    }

    @Test
    fun `new favourites are the songs hearted in the period and the one played most, all time every favourite`() {
        val dates = mapOf(harbour.path to nov(5), copper.path to nov(6), tide.path to oct(3))
        val favourites = listOf(harbour.ref, copper.ref, tide.ref, kite.ref)
        val plays = plays(copper, 3, nov(7)) + plays(harbour, 2, nov(8)) + plays(tide, 9, oct(4))

        assertEquals(FavouritesCard(added = 2, mostPlayed = copper), page(plays, sources = PageSources(favouriteAdded = dates), favourites = favourites).cards.favourites)
        assertEquals(FavouritesCard(added = 4, mostPlayed = tide), page(plays, ListeningPeriod.ALL_TIME, sources = PageSources(favouriteAdded = dates), favourites = favourites).cards.favourites)
        assertNull(page(plays, ListeningPeriod.WEEK, sources = PageSources(favouriteAdded = dates), favourites = favourites).cards.favourites)
    }

    // Where you listen, top playlists (KJB v4: plays keep both from then on), and the songs left out of Insights

    /** A play of [song] that counted (or not), heard on [output] (none: a play from before), from [playlist] when given. */
    private fun heardOn(song: Song, startedAt: Long, output: OutputKind?, playlist: String? = null, counted: Boolean = true) =
        play(song, startedAt, counted = counted).copy(start = PlayStart(StartedBy.AUTO, if (playlist == null) SourceKind.ALBUM else SourceKind.PLAYLIST, false, null, output, playlist))

    @Test
    fun `where you listen splits the plays by the output they were heard on, headphones wired or USB, from 10 plays that keep any`() {
        val plays = List(4) { heardOn(copper, nov(3) + it * HOUR, OutputKind.BLUETOOTH) } +
            List(2) { heardOn(tide, nov(4) + it * HOUR, OutputKind.WIRED) } + heardOn(tide, nov(4, "18:00"), OutputKind.USB) +
            heardOn(harbour, nov(5), OutputKind.SPEAKER) + heardOn(talk, nov(5, "14:00"), OutputKind.SPEAKER) + heardOn(north, nov(6), OutputKind.CAR) +
            // Left out: a play that did not count, one from before plays kept where they were heard, another kind of
            // output (a dock, a screen: no row, but real listening toward the 10), and a play of October.
            heardOn(kite, nov(7), OutputKind.SPEAKER, counted = false) + play(kite, nov(8)) + heardOn(kite, nov(9), OutputKind.OTHER) + heardOn(kite, oct(3), OutputKind.SPEAKER)

        assertEquals(OutputsCard(speaker = 2, headphones = 3, bluetooth = 4, car = 1), page(plays).cards.outputs)
        assertEquals(OutputsCard(speaker = 3, headphones = 3, bluetooth = 4, car = 1), page(plays, ListeningPeriod.ALL_TIME).cards.outputs)
        // Changed on purpose (IN4, lead 2026-11-25): a dock's or a screen's play counts toward the 10, so nine on the
        // four rows and one on a dock show the card.
        assertEquals(OutputsCard(speaker = 2, headphones = 3, bluetooth = 3, car = 1), page(plays.drop(1)).cards.outputs)
        // Nine plays that keep one: the card waits for more (the plays from before the update have none).
        assertNull(page(plays.drop(1).filterNot { it.start?.output == OutputKind.OTHER }).cards.outputs)
        // Only docks and screens: no row to draw, so no card.
        assertNull(page(List(12) { heardOn(kite, nov(10) + it * HOUR, OutputKind.OTHER) }).cards.outputs)
    }

    @Test
    fun `top playlists rank the playlists the music came from, the most played first, from 10 such plays of 2 playlists`() {
        val late = Playlist("p-late", "Late Walks", listOf(copper.ref, harbour.ref), createdAt = 1_000)
        val gym = Playlist("p-gym", "Gym", listOf(north.ref), createdAt = 2_000)
        val lates = List(6) { heardOn(copper, nov(3) + it * HOUR, OutputKind.SPEAKER, "p-late") }
        val gyms = List(4) { heardOn(north, nov(4) + it * HOUR, OutputKind.BLUETOOTH, "p-gym") }
        // Left out: a playlist since deleted, a play that did not count, a podcast, and a play of October.
        val others = listOf(
            heardOn(kite, nov(5), OutputKind.SPEAKER, "p-gone"),
            heardOn(copper, nov(6), OutputKind.SPEAKER, "p-late", counted = false),
            heardOn(talk, nov(7), OutputKind.SPEAKER, "p-late"),
            heardOn(north, oct(3), OutputKind.SPEAKER, "p-gym"),
        )
        val sources = PageSources(playlists = listOf(gym, late))

        assertEquals(
            PlaylistsCard(listOf(Top(late, 6, 6 * 120_000L, lates.last().startedAt), Top(gym, 4, 4 * 120_000L, gyms.last().startedAt))),
            page(lates + gyms + others, sources = sources).cards.playlists,
        )
        assertNull(page(lates + gyms.drop(1) + others, sources = sources).cards.playlists)
        assertNull(page(lates + List(4) { heardOn(copper, nov(10) + it * HOUR, OutputKind.SPEAKER, "p-late") }, sources = sources).cards.playlists)
    }

    @Test
    fun `a song left out of Insights leaves every card and the stories, found again after a move, and still counts for Most played`() {
        val plays = plays(copper, 10, nov(3)) + plays(kite, 5, nov(4)) + plays(kite, 12, oct(3))
        // Left out before its file moved: found again by its id.
        val stats = stats(plays, emptyList(), library, leftOut = listOf(SongRef(VOLUME + "Music/Old/Kite Season.mp3", kite.ref.mediaStoreId)))

        val page = runBlocking { stats.page(ListeningPeriod.MONTH, now, ammanCalendar) }

        assertEquals(Totals(10 * 120_000L, 10, 1, 1, 1), shown(page.cards.time).totals)
        assertEquals(emptyList<RecapMonth>(), page.cards.recaps)
        assertEquals(emptyList<YearMonth>(), runBlocking { stats.recaps(now, amman) })
        assertEquals(listOf(kite.path, copper.path), runBlocking { stats.mostPlayed() }.map { it.song.path })
        // Let back in, it counts again (a loose song: no album).
        assertEquals(Totals(15 * 120_000L, 15, 2, 2, 1), shown(page(plays).cards.time).totals)
    }

    @Test
    fun `a hidden song and a podcast episode Insights count can be found to leave out, and leave Your time once left out`() {
        val hiding = Library.of(listOf(copper, kite, talk), Settings(library = LibrarySettings(hiddenSongs = listOf(kite.ref))))
        val plays = plays(copper, 10, nov(3)) + plays(kite, 5, nov(4)) + plays(talk, 2, nov(5))
        // Insights count both while they are in: the hidden song's plays and the episode's.
        assertEquals(17, shown(page(plays, library = hiding).cards.time).totals.plays)
        // The page lists every song played (everySong), the hidden song and the episode too.
        assertEquals(setOf(copper.path, kite.path, talk.path), runBlocking { stats(plays, emptyList(), hiding).everySong() }.keys)

        val time = runBlocking { stats(plays, emptyList(), hiding, leftOut = listOf(kite.ref, talk.ref)).page(ListeningPeriod.MONTH, now, ammanCalendar) }.cards.time

        assertEquals(Totals(10 * 120_000L, 10, 1, 1, 1), shown(time).totals)
    }

    @Test
    fun `a song left out of Insights is never named on Read along, New favourites or Your searches, nor counted there`() {
        val plays = plays(copper, 10, nov(3)) + plays(kite, 5, nov(4))
        val opened = listOf(lyrics(kite, nov(5)), lyrics(kite, nov(6)), lyrics(kite, nov(7)), lyrics(copper, nov(8)))
        val searches = listOf(search("kite", nov(20, "10:00"), Target(TargetKind.SONG, kite.path)), search("copper", nov(20, "11:00")))
        val dates = mapOf(kite.path to nov(5), copper.path to nov(6))
        val stats = stats(plays, emptyList(), library, opened + searches, PageSources(favouriteAdded = dates), listOf(kite.ref, copper.ref), leftOut = listOf(kite.ref))

        val cards = runBlocking { stats.page(ListeningPeriod.MONTH, now, ammanCalendar) }.cards

        assertEquals(LyricsCard(opened = 1, most = copper, mostTimes = 1, syncedPlays = 0, plays = 10), cards.lyrics)
        assertEquals(FavouritesCard(added = 1, mostPlayed = copper), cards.favourites)
        assertEquals(SearchesCard(1, tapped = 0, played = 0, words = listOf(WordCount("copper", 1)), songs = 0, artists = 0, albums = 0, others = 0), cards.searches)
        // Let back in, it is named again.
        val all = page(plays, interactions = opened + searches, sources = PageSources(favouriteAdded = dates), favourites = listOf(kite.ref, copper.ref)).cards
        assertEquals(kite, all.lyrics?.most)
        assertEquals(2, all.favourites?.added)
        assertEquals(1, all.searches?.songs)
    }

    // Books and podcasts

    @Test
    fun `books and podcasts count real minutes, the time faster speeds saved, bookmarks made and books finished`() {
        val podcast = play(talk, nov(5), heardMs = 20 * MINUTE, clockMs = 10 * MINUTE)
        val book = bookPlay(nov(6), heardMs = 90 * MINUTE, clockMs = 60 * MINUTE)
        val sources = PageSources(bookmarks = listOf(nov(3), nov(4), oct(1)), finishedBooks = listOf(nov(10), oct(20)))
        // The book's part in the library, so its cover shows.
        val withBook = Library.of(listOf(copper, harbour, talk, song("Audiobooks/Salt Road/part 1.m4b", artist = "Wren Aster", album = "Salt Road", id = 30)), Settings())

        val page = page(listOf(podcast), books = listOf(book), sources = sources, library = withBook)

        assertEquals(
            SpokenCard(booksMs = 60 * MINUTE, podcastsMs = 10 * MINUTE, savedMs = 40 * MINUTE, bookmarks = 2, finished = 1, book = withBook.bookOf(saltRoad.path), podcast = talk),
            page.cards.spoken,
        )
        assertNotNull(withBook.bookOf(saltRoad.path))
        assertEquals(2, shown(page(plays(copper, 10, oct(5)) + plays(copper, 2, nov(3)), sources = sources).cards.milestones).booksFinished)
        assertNull(page(plays(copper, 3, nov(3)), sources = sources).cards.spoken)
    }

    @Test
    fun `a book finished with a played time after now counts as finished now`() {
        val book = bookPlay(nov(6), heardMs = 90 * MINUTE, clockMs = 60 * MINUTE)
        val page = page(emptyList(), books = listOf(book), sources = PageSources(finishedBooks = listOf(nov(10), at("2100-01-01T12:00+03:00[Asia/Amman]"))))
        assertEquals(2, page.cards.spoken?.finished)
    }

    // You and your friends

    private fun heard(friend: String, song: Song, at: Long) = FriendPlay(friend, song.title, song.artist, song.album, song.durationMs, at)

    private fun shared(card: String, friend: String, at: Long, sent: Boolean, song: Song) = SharedSong(card, friend, at, sent, song.title, song.artist, song.durationMs)

    @Test
    fun `you and your friends have the taste match by artists, past friends too, cards both ways, songs kept, in sync and the song sent you played most`() {
        val mine = plays(copper, 5, nov(3)) + play(copper, nov(10, "20:00")) + plays(harbour, 3, nov(4)) + play(harbour, nov(11, "10:00")) +
            play(north, nov(7)) + play(north, nov(8)) + play(glass, nov(9))
        val wren = List(5) { heard("f-wren", copper, nov(12) + it * HOUR) } + heard("f-wren", copper, nov(10, "20:30")) +
            List(3) { heard("f-wren", harbour, nov(13) + it * HOUR) } + heard("f-wren", harbour, nov(11, "12:00"))
        val ouzel = List(10) { heard("f-ouzel", north, nov(14) + it * HOUR) }
        val sources = PageSources(
            friends = listOf(FriendName("f-wren", "Wren", past = false), FriendName("f-ouzel", "Ouzel", past = true)),
            friendPlays = wren + ouzel,
            shared = listOf(
                shared("c1", "f-wren", nov(3), sent = true, kite),
                shared("c2", "f-ouzel", oct(20), sent = true, kite),
                shared("c3", "f-wren", nov(4), sent = false, north),
                shared("c4", "f-ouzel", nov(6), sent = false, glass),
            ),
        )

        val card = shown(page(mine, sources = sources).cards.friends)

        assertEquals(listOf(FriendMatch("f-wren", "Wren", past = false, percent = 85), FriendMatch("f-ouzel", "Ouzel", past = true, percent = 15)), card.matches)
        assertEquals(listOf("Kestrel", "Mira Solen"), card.both.map { it.name })
        assertEquals(Triple(1, 2, 1), Triple(card.sent, card.got, card.kept))
        assertEquals(InSync("f-wren", "Wren", copper, 1), card.inSync)
        assertEquals(SentKept("f-wren", "Wren", north, 2), card.favourite)
        assertNull(page(mine).cards.friends)
    }

    @Test
    fun `a card from a friend no longer listed is left out, never the whole page`() {
        val sources = PageSources(
            friends = listOf(FriendName("f-wren", "Wren", past = false)),
            shared = listOf(shared("c1", "f-wren", nov(3), sent = true, north), shared("c9", "f-gone", nov(4), sent = false, kite)),
        )

        val card = shown(page(plays(kite, 12, nov(5)), sources = sources).cards.friends)

        assertEquals(Triple(1, 0, 0), Triple(card.sent, card.got, card.kept))
        assertNull(card.favourite)
    }

    // Camp

    private val wren = FriendName("f-wren", "Wren", past = false)
    private val ouzel = FriendName("f-ouzel", "Ouzel", past = true)
    private val kit = FriendName("f-kit", "Kit", past = false)
    private val rook = FriendName("f-rook", "Rook", past = false)

    private fun visit(id: String, at: Long, hosted: Boolean, togetherMs: Long = 0, friends: Map<String, Long> = emptyMap()) =
        CampVisit(id, at, hosted, endedAt = at + togetherMs, lastSeen = at + togetherMs, togetherMs = togetherMs, friends = friends)

    /** [count] reactions of [emoji] in the Camp [camp] from [at], sent by you, else by the friend [from]. */
    private fun reactions(emoji: String, count: Int, at: Long, from: String? = null, camp: String = "c1") =
        List(count) { KeptReaction("r-$emoji-$at-$it", camp, at + it, emoji, sent = from == null, friend = from, hash = null) }

    private fun inCamp(song: Song, at: Long, camp: String = "c1") = KeptCampSong(camp, at, "h-${song.title}", CardSong(song.title, song.artist, song.album, song.durationMs))

    private val nightSwim = CardSong("Night Swim", "Made-up Stranger", null, 200_000)

    private val camps = CampHistory(
        visits = listOf(
            // Before the period: not this month's.
            visit("c0", oct(20), hosted = true, 3 * HOUR, mapOf("f-wren" to 3 * HOUR)),
            visit("c1", nov(3), hosted = true, HOUR, mapOf("f-wren" to HOUR, "f-ouzel" to 20 * MINUTE)),
            // A friend no longer listed is left out.
            visit("c2", nov(10), hosted = false, 2 * HOUR, mapOf("f-wren" to 30 * MINUTE, "f-kit" to 2 * HOUR, "f-gone" to 5 * HOUR)),
            visit("c3", nov(12), hosted = false, 30 * MINUTE, mapOf("f-rook" to 30 * MINUTE)),
            // Alone the whole time.
            visit("c4", nov(20), hosted = true),
        ),
        // October's Camp went on past midnight into November: all of it counts in October, the month it started.
        reactions = reactions("\uD83D\uDD25", 3, oct(20), camp = "c0") + reactions("\uD83D\uDD25", 4, nov(1, "00:30"), camp = "c0") + reactions("\uD83D\uDD25", 3, nov(3)) + reactions("\u2764\uFE0F", 3, nov(4)) + reactions("\uD83E\uDD18", 2, nov(5)) +
            // A reaction no phone offers any more never wins a tie over the picker's.
            reactions("\uD83D\uDC4F", 1, nov(6)) + reactions("\uD83C\uDFB6", 1, nov(6, "13:00")) + reactions("\uD83D\uDE2E", 1, nov(7)) + reactions("\uD83D\uDE02", 1, nov(8)) +
            reactions("\uD83D\uDE02", 2, nov(9), from = "f-kit") + reactions("\u2764\uFE0F", 1, nov(9, "13:00"), from = null).map { it.copy(sent = false) },
        songs = listOf(inCamp(harbour, oct(20), "c0"), inCamp(harbour, oct(20, "13:00"), "c0")) + List(3) { inCamp(north, nov(1, "00:30") + it * MINUTE, "c0") } +
            List(3) { inCamp(harbour, nov(3) + it * MINUTE) } + List(2) { inCamp(copper, nov(10) + it * MINUTE, "c2") } +
            List(2) { KeptCampSong("c2", nov(10, "13:00") + it * MINUTE, "h-night", nightSwim) } + inCamp(north, nov(12), "c3"),
    )

    @Test
    fun `camp counts the Camps hosted and joined in the period, the time together, the friends camped with most, the reactions and the songs played most`() {
        val sources = PageSources(friends = listOf(wren, ouzel, kit, rook), camps = camps)

        val card = shown(page(emptyList(), sources = sources).cards.camp)

        assertEquals(2 to 2, card.hosted to card.joined)
        assertEquals(3 * HOUR + 30 * MINUTE, card.togetherMs)
        // Every listed friend camped with, past ones too, past the three shown: Kit, Wren, Rook and Ouzel.
        assertEquals(4, card.withFriends)
        // By the time together, three at most: Ouzel's 20 minutes are fourth, and the friend no longer listed is left out.
        assertEquals(listOf(Top(kit, 1, 2 * HOUR, null), Top(wren, 2, 90 * MINUTE, null), Top(rook, 1, 30 * MINUTE, null)), card.friends)
        // Ties in the picker's order: love before fire, laugh before wow before clap.
        assertEquals(
            listOf(WordCount("\u2764\uFE0F", 3), WordCount("\uD83D\uDD25", 3), WordCount("\uD83E\uDD18", 2), WordCount("\uD83D\uDE02", 1), WordCount("\uD83D\uDE2E", 1)),
            card.emojis,
        )
        assertEquals(12 to 3, card.sent to card.received)
        // A song not in the library is named as the Camp told it, without a cover. Each play's time is until the next song
        // of its Camp or the Camp's end, never more than the song's length (3:20 here): Paper Harbour's 1 + 1 min and 3:20.
        assertEquals(
            listOf(CampPlayed(inCamp(harbour, 0).song, 3, 320_000, harbour), CampPlayed(inCamp(copper, 0).song, 2, 260_000, copper), CampPlayed(nightSwim, 2, 260_000, null)),
            card.songs,
        )
    }

    @Test
    fun `Camps at every limit of a backup add up, as many as one brings, with the songs they have room for`() {
        val nobodys = CardSong("Nobody Has This", null, null, CampRecap.MS_MAX)
        val full = fullCamp("c-full").copy(host = null, closing = null, friends = mapOf(wren.id to CampRecap.MS_MAX), sent = mapOf("\uD83D\uDD25" to CampRecap.COUNT_MAX), songs = List(20) { RecapSong("h", nobodys, CampRecap.TIME_MAX, CampRecap.MS_MAX) }, dedications = emptyList(), goodbyes = emptyList(), loved = emptyMap())
        assertTrue(HuddleBackup.CAMPS_MAX * Json { encodeDefaults = true }.encodeToString(CampRecap.serializer(), full).encodeToByteArray().size <= HuddleBackup.CAMPS_BYTES)
        val sources = PageSources(friends = listOf(wren), camps = CampHistory(recaps = (1..HuddleBackup.CAMPS_MAX).map { full.copy(campId = "c-$it") }))

        val card = shown(page(emptyList(), period = ListeningPeriod.ALL_TIME, sources = sources).cards.camp)

        assertEquals(500_000_000 to 500_000_000, card.sent to card.received)
        assertEquals(158_112_000_000_000, card.togetherMs)
        assertEquals(listOf(Top(wren, 5_000, 158_112_000_000_000, null)), card.friends)
        assertEquals(5_000, card.recaps.size)
        assertEquals(listOf(CampPlayed(nobodys, 100_000, 3_162_240_000_000_000, null)), card.songs)
    }

    @Test
    fun `all time counts every Camp, and a song left out of Insights is never named in Camp`() {
        val sources = PageSources(friends = listOf(wren, ouzel, kit, rook), camps = camps)

        val all = shown(page(emptyList(), period = ListeningPeriod.ALL_TIME, sources = sources).cards.camp)
        assertEquals(3 to 2, all.hosted to all.joined)
        assertEquals(Top(wren, 3, 4 * HOUR + 30 * MINUTE, null), all.friends.first())

        val left = runBlocking { stats(emptyList(), emptyList(), library, sources = sources, leftOut = listOf(harbour.ref)).page(ListeningPeriod.MONTH, now, ammanCalendar) }
        assertEquals(listOf(copper.title, "Night Swim", north.title), shown(left.cards.camp).songs.map { it.song.title })
    }

    @Test
    fun `a song a Camp kept a little longer than the library's file is still the library's song, and still never named when left out`() {
        // Another phone's copy, 5 s longer: too far for friendSong's 2 s, so that keep alone matches nothing. It comes first.
        val longer = KeptCampSong("x1", nov(3), "h-longer", CardSong(harbour.title, harbour.artist, harbour.album, harbour.durationMs + 5_000))
        val sources = PageSources(camps = CampHistory(visits = listOf(visit("x1", nov(3), hosted = true, HOUR), visit("x2", nov(4), hosted = false, HOUR)), songs = listOf(longer, inCamp(harbour, nov(4), "x2"))))

        val card = shown(page(emptyList(), sources = sources).cards.camp)
        assertEquals(listOf(CampPlayed(inCamp(harbour, 0).song, 2, 2 * harbour.durationMs + 5_000, harbour)), card.songs)

        val left = runBlocking { stats(emptyList(), emptyList(), library, sources = sources, leftOut = listOf(harbour.ref)).page(ListeningPeriod.MONTH, now, ammanCalendar) }
        assertEquals(emptyList<CampPlayed>(), shown(left.cards.camp).songs)
    }

    @Test
    fun `a Camp's songs play in their order whatever order they were kept in, the last until the Camp's last look while it goes on, one with no length uncapped`() {
        val going = CampVisit("y1", nov(5), hosted = true, endedAt = null, lastSeen = nov(5) + 2 * MINUTE, togetherMs = 0, friends = emptyMap())
        val songs = listOf(inCamp(copper, nov(5) + MINUTE, "y1"), inCamp(north, nov(5), "y1"), KeptCampSong("y2", nov(6), "h-loose", CardSong("Loose Thread", "Made-up Wren", null, 0)))
        val sources = PageSources(camps = CampHistory(visits = listOf(going, visit("y2", nov(6), hosted = false, 10 * MINUTE)), songs = songs))

        val card = shown(page(emptyList(), sources = sources).cards.camp)

        assertEquals(mapOf(north.title to MINUTE, copper.title to MINUTE, "Loose Thread" to 10 * MINUTE), card.songs.associate { it.song.title to it.heardMs })
    }

    @Test
    fun `camp does not show without a Camp in the period`() {
        val sources = PageSources(friends = listOf(wren), camps = camps.copy(visits = camps.visits.take(1)))

        assertNull(page(plays(kite, 12, nov(5)), sources = sources).cards.camp)
        assertNull(page(plays(kite, 12, nov(5))).cards.camp)
    }

    // Camp recaps (KJB 4.5): a Camp ended is folded into one recap, its raw rows deleted

    private val auk = FriendName("f-auk", "Auk", past = false)

    private fun played(song: Song, at: Long, heardMs: Long) = RecapSong("h-${song.title}", inCamp(song, 0).song, at, heardMs)

    @Test
    fun `Camp counts the same from Camps' recaps as from their raw rows, a friend no longer listed left out either way`() {
        val raw = PageSources(friends = listOf(wren, ouzel, kit, rook), camps = camps)
        val folded = raw.copy(camps = CampHistory(recaps = campRecapsOf(camps)))

        assertEquals(shown(page(emptyList(), sources = raw).cards.camp), shown(page(emptyList(), sources = folded).cards.camp))
        assertEquals(shown(page(emptyList(), period = ListeningPeriod.ALL_TIME, sources = raw).cards.camp), shown(page(emptyList(), period = ListeningPeriod.ALL_TIME, sources = folded).cards.camp))
        assertEquals(listOf("c4", "c3", "c2", "c1"), shown(page(emptyList(), sources = folded).cards.camp).recaps.map { it.campId })
    }

    @Test
    fun `a Camp rejoined after its recap counts once, whole, in the period it first started, its times added`() {
        val recap = CampRecap(
            "r1", oct(30), oct(30) + HOUR, hosted = false, host = wren.id, togetherMs = HOUR, friends = mapOf(wren.id to HOUR),
            sent = mapOf("🔥" to 2), songs = listOf(played(harbour, oct(30), harbour.durationMs)),
        )
        // Rejoined in November, still going: its raw rows, the recap kept.
        val rejoin = CampVisit("r1", nov(2), hosted = false, endedAt = null, lastSeen = nov(2) + HOUR, togetherMs = HOUR, friends = mapOf(auk.id to HOUR))
        val sources = PageSources(
            friends = listOf(wren, auk),
            camps = CampHistory(visits = listOf(rejoin), reactions = reactions("🔥", 1, nov(2), camp = "r1"), songs = listOf(inCamp(copper, nov(2), "r1")), recaps = listOf(recap)),
        )

        val october = shown(recap(emptyList(), YearMonth.of(2026, 10), sources = sources).cards.camp)
        assertEquals(0 to 1, october.hosted to october.joined)
        assertEquals(2 * HOUR, october.togetherMs)
        assertEquals(listOf(Top(auk, 1, HOUR, null), Top(wren, 1, HOUR, null)), october.friends)
        assertEquals(3, october.sent)
        assertEquals(listOf(copper.title, harbour.title), october.songs.map { it.song.title })
        // Still going: no recap to open yet.
        assertEquals(emptyList<CampRecap>(), october.recaps)
        // November counts none of it.
        assertNull(page(emptyList(), sources = sources).cards.camp)
    }

    @Test
    fun `after a rejoin the song still playing is one play capped by its length, and one played again past its length two`() {
        val still = CampRecap("s1", nov(3), nov(3) + 2 * MINUTE, hosted = true, songs = listOf(played(harbour, nov(3), 2 * MINUTE)))
        val again = CampRecap("s2", nov(4), nov(4) + 2 * MINUTE, hosted = true, songs = listOf(played(harbour, nov(4), 2 * MINUTE)))
        val rejoins = listOf(
            // Back at 3:00, inside Paper Harbour's 3:20: the same play, its 2 min and 7 min since capped at 3:20.
            CampVisit("s1", nov(3) + 3 * MINUTE, hosted = true, endedAt = nov(3) + 10 * MINUTE, lastSeen = nov(3) + 10 * MINUTE),
            // Back at 5:00, past it: played again, for a minute.
            CampVisit("s2", nov(4) + 5 * MINUTE, hosted = true, endedAt = nov(4) + 6 * MINUTE, lastSeen = nov(4) + 6 * MINUTE),
        )
        val songs = listOf(inCamp(harbour, nov(3) + 3 * MINUTE, "s1"), inCamp(harbour, nov(4) + 5 * MINUTE, "s2"))
        val sources = PageSources(camps = CampHistory(visits = rejoins, songs = songs, recaps = listOf(still, again)))

        val card = shown(page(emptyList(), sources = sources).cards.camp)

        assertEquals(2 to 0, card.hosted to card.joined)
        assertEquals(listOf(CampPlayed(inCamp(harbour, 0).song, 3, harbour.durationMs + 3 * MINUTE, harbour)), card.songs)
        assertEquals(listOf("s2", "s1"), card.recaps.map { it.campId })
    }

    @Test
    fun `a recap counts in the period it started, by its start`() {
        val sources = PageSources(camps = CampHistory(recaps = listOf(CampRecap("p1", oct(31, "23:30"), nov(1, "01:00"), hosted = true), CampRecap("p2", nov(1, "00:10"), nov(1, "01:00"), hosted = false))))

        assertEquals(1 to 0, shown(recap(emptyList(), YearMonth.of(2026, 10), sources = sources).cards.camp).let { it.hosted to it.joined })
        assertEquals(0 to 1, shown(page(emptyList(), sources = sources).cards.camp).let { it.hosted to it.joined })
    }

    // Nothing to show

    @Test
    fun `an empty log and an empty library show no card, and without the library only your time is known`() {
        assertEquals(InsightsCards(), page(emptyList(), library = Library.of(emptyList(), Settings())).cards)

        val cards = page(plays(kite, 12, nov(3)), library = null).cards
        assertEquals(Totals(12 * 120_000L, 12, 0, 0, 0), shown(cards.time).totals)
        assertEquals(InsightsCards(time = cards.time), cards)
    }

    private companion object {
        const val MINUTE: Long = 60_000
        const val HOUR: Long = 3_600_000
    }
}
