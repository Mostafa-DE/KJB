package app.lyrify.suggestions

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.VOLUME
import app.lyrify.library.song
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.QueuesJson
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.settings.Adventure
import app.lyrify.settings.HeldSong
import app.lyrify.settings.Settings
import app.lyrify.sound.SoundPoint
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.SuggestionSettings
import app.lyrify.stats.FakePlayLog
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEnded
import app.lyrify.stats.PlayLogStore
import app.lyrify.stats.PlayStart
import app.lyrify.stats.StartedBy
import app.lyrify.ui.listReason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.random.Random
import kotlinx.datetime.DayOfWeek

/** The suggestions service: held songs, the daily For you mix, the cache that reads only new plays, and the queue's feed. Made-up names only. */
class SuggestionsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val amman = ZoneId.of("Asia/Amman")
    private var now = ZonedDateTime.parse("2026-11-22T12:00+03:00").toInstant().toEpochMilli()
    private val day = DAY_MS.toLong()

    private val songs: List<Song> = (0 until 60).map { n ->
        song("Music/Artist ${n % 12}/Song $n.mp3", title = "Song $n", artist = "Artist ${n % 12}", album = "Album ${n % 12}", genre = "Genre ${n % 3}", id = n + 1L, addedAt = 1L)
    }
    private val library = Library.of(songs, Settings())

    private fun play(n: Int, at: Long, by: StartedBy = StartedBy.PICKED, end: PlayEnded? = PlayEnded(PlayEnd.FINISHED, songs[n].durationMs)) =
        LoggedPlay(songs[n].ref, at, end?.atMs ?: 60_000, true, PlayStart(by, SourceKind.SONGS, false, null), 180, end)

    /** Songs 0 to 29 each picked twice in the last month: plenty to suggest. */
    private val log = FakePlayLog((0 until 30).flatMap { n -> listOf(play(n, now - (n % 20 + 2) * day), play(n, now - (n % 20 + 3) * day + 1_000)) })

    /** [log], counting how it is read: whole, or from a start on. */
    private class CountingLog(private val log: PlayLogStore) : PlayLogStore by log {
        var whole = 0
        val froms = ArrayList<Long>()

        override suspend fun all(): List<LoggedPlay>? = log.all().also { whole++ }

        override suspend fun since(from: Long): List<LoggedPlay>? = log.since(from).also { froms += from }
    }

    private class MemorySettings(initial: Settings = Settings()) : SettingsStore {
        val now = MutableStateFlow(initial)
        override val settings: Flow<Settings> = now

        override suspend fun update(change: (Settings) -> Settings): Boolean {
            now.value = change(now.value)
            return true
        }
    }

    private val settings = MemorySettings()

    private fun suggestions(file: File? = File(folder.root, "for-you.json"), plays: PlayLogStore = log) =
        Suggestions(plays, { library }, { emptyMap() }, settings, file, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7))

    // Held songs

    @Test
    fun `Not now holds a song out for 30 days, Never until allowed, and Allow lets it back from either`() {
        val a = songs[1].ref
        val b = songs[2].ref
        val held = SuggestionSettings().notNow(a, now).never(b, now)
        assertEquals(listOf(HeldSong(a, now + 30 * day)), held.notNow)
        assertEquals(listOf(HeldSong(b, now)), held.never)
        assertEquals(setOf(a.path, b.path), held.heldPaths(now, library))
        assertEquals(setOf(b.path), held.heldPaths(now + 31 * day, library))
        assertEquals(SuggestionSettings(), held.allow(a).allow(b))
        // Never wins over Not now: a song said never to suggest leaves Not now.
        assertEquals(listOf(HeldSong(a, now)), held.never(a, now).never.filter { it.song == a })
        assertTrue(held.never(a, now).notNow.isEmpty())
        // A Not now that ran out leaves the list the next time it changes.
        assertEquals(listOf(HeldSong(b, now + 31 * day + 30 * day)), held.notNow(b, now + 31 * day).notNow)
    }

    @Test
    fun `a held song moved to another folder is still held, found by its id`() {
        val moved = SongRef(VOLUME + "Old/Song 3.mp3", songs[3].ref.mediaStoreId)
        assertEquals(setOf(songs[3].path), SuggestionSettings().never(moved, now).heldPaths(now, library))
    }

    // For you

    @Test
    fun `For you is the same after one more play and a new start, and new the next morning`() = runBlocking {
        val first = suggestions().forYou()
        assertEquals(FOR_YOU_SONGS, first.size)
        log.plays += play(40, now + 60_000)
        now += 3_600_000
        assertEquals(first.map { it.song }, suggestions().forYou().map { it.song })
        now += day
        assertNotEquals(first.map { it.song }, suggestions().forYou().map { it.song })
    }

    @Test
    fun `a song said never to suggest leaves today's For you at once, and Not now too`() = runBlocking {
        val service = suggestions()
        val first = service.forYou()
        assertTrue(service.never(first[3].song.ref))
        assertTrue(service.notNow(first[5].song.ref))
        val after = service.forYou()
        assertFalse(after.any { it.song == first[3].song || it.song == first[5].song })
        assertEquals(first.size - 2, after.size)
        assertTrue(service.allow(first[3].song.ref))
        assertTrue(service.forYou().any { it.song == first[3].song })
    }

    @Test
    fun `For you leaves out the songs played in the last day and the held ones`() = runBlocking {
        log.plays += play(5, now - 3_600_000)
        settings.now.value = Settings(suggestions = SuggestionSettings().never(songs[6].ref, now))
        val picks = suggestions().forYou()
        assertTrue(picks.isNotEmpty())
        assertFalse(picks.any { it.song == songs[5] || it.song == songs[6] })
    }

    // For you during the day

    /** [n] more plays, a minute apart, of the songs [of] gives by turn. */
    private fun hear(n: Int, change: (LoggedPlay) -> LoggedPlay = { it }, of: (Int) -> Int) {
        log.plays += List(n) { change(play(of(it), now + it * 60_000L, by = StartedBy.AUTO)) }
        now += n * 60_000L
    }

    private fun skipped(play: LoggedPlay, atMs: Long = 3_000) = play.copy(counted = false, heardMs = atMs, end = PlayEnded(PlayEnd.NEXT, atMs))

    private fun List<Pick>.paths() = map { it.song.path }

    /** The first song not in [list]. */
    private fun other(list: List<Pick>): Int = songs.indices.first { songs[it].path !in list.paths() }

    @Test
    fun `For you is made anew once 20 songs were heard or skipped, and has none of them`() = runBlocking {
        val service = suggestions()
        val first = service.forYou()
        val own = first.map { songs.indexOf(it.song) }
        hear(9) { own[it] }
        hear(10, change = ::skipped) { own[it + 9] }
        assertEquals("19", first.paths(), service.forYou().paths())
        hear(1, change = ::skipped) { own[19] }
        val second = service.forYou()
        assertEquals(FOR_YOU_SONGS, second.size)
        assertEquals("20, the last skipped a moment ago", emptySet<String>(), second.paths().toSet() intersect first.paths().toSet())
        hear(19) { own[0] }
        assertEquals("counted from the new list", second.paths(), service.forYou().paths())
    }

    @Test
    fun `what others chose, a play still going, one left halfway, one dated ahead and one from before the list bring no new For you`() = runBlocking {
        val service = suggestions()
        val first = service.forYou()
        val other = other(first)
        val made = now
        hear(25, change = { it.copy(startedAt = it.startedAt - 3 * 3_600_000) }) { other }
        assertEquals("before the list", first.paths(), service.forYou().paths())
        for (source in listOf(SourceKind.CAMP, SourceKind.HUDDLE)) {
            hear(25, change = { it.copy(start = it.start!!.copy(source = source)) }) { other }
            assertEquals("$source", first.paths(), service.forYou().paths())
        }
        hear(25, change = { it.copy(end = null) }) { other }
        assertEquals("still going", first.paths(), service.forYou().paths())
        hear(25, change = { skipped(it, atMs = 40_000) }) { other }
        assertEquals("left at 40 seconds", first.paths(), service.forYou().paths())
        log.plays += List(25) { play(other, now + 3_600_000 + it * 60_000L) }
        assertEquals("dated ahead", first.paths(), service.forYou().paths())
        assertTrue(now > made)
        hear(20) { other }
        assertNotEquals("20 that count", first.paths(), service.forYou().paths())
    }

    @Test
    fun `For you stays while it is open or plays, and at the first look after KJB starts`() = runBlocking {
        val service = suggestions()
        val first = service.forYou()
        hear(25) { other(first) }
        assertEquals("open, or playing", first.paths(), service.forYou(stays = true).paths())
        val again = suggestions()
        assertEquals("the first look after a start", first.paths(), again.forYou().paths())
        assertNotEquals("the next look", first.paths(), again.forYou().paths())
        now += day
        val old = service.forYou(stays = true)
        assertNotEquals("the next day, open too", first.paths(), old.paths())
    }

    @Test
    fun `a For you in sight is replaced neither by 20 songs, nor another mix, nor midnight, and the next look makes a new one`() = runBlocking {
        val service = suggestions()
        val first = service.forYou()
        val other = other(first)
        var seen = first
        for (what in listOf<Pair<String, () -> Unit>>(
            "20 songs" to { hear(25) { other } },
            "another mix" to { settings.now.value = Settings(suggestions = SuggestionSettings(adventure = Adventure.DISCOVER)) },
            "a Not now" to { settings.now.value = Settings(suggestions = SuggestionSettings(adventure = Adventure.DISCOVER).notNow(first[3].song.ref, now)) },
            "midnight" to { now += day },
        )) {
            what.second()
            seen = service.stillForYou(seen)
            assertEquals("${what.first}, the newest too", seen, service.forYou(newest = true))
            assertEquals(what.first, first.at to first.day, seen.at to seen.day)
            assertEquals(what.first, first.paths() - settings.now.value.suggestions.notNow.map { it.song.path }.toSet(), seen.paths())
        }
        assertEquals("the next look", now, service.forYou().at)
    }

    @Test
    fun `a For you in sight stays its own list whatever others are made, and asking for it makes and changes nothing`() = runBlocking {
        val file = File(folder.root, "for-you.json")
        var here: Library? = library
        val service = Suggestions(log, { here }, { emptyMap() }, settings, file, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7))
        val first = service.forYou()
        val other = other(first)
        hear(20) { other }
        val second = service.forYou()
        assertNotEquals(first.at, second.at)
        val kept = file.readText()
        assertEquals("another made since", first, service.stillForYou(first))
        assertTrue(service.notNow(first[0].song.ref))
        val less = service.stillForYou(first)
        assertEquals("a Not now", first.paths().drop(1), less.paths())
        assertTrue(service.allow(first[0].song.ref))
        assertEquals("allowed again", first, service.stillForYou(less))
        assertEquals("the newest is as it was", second.at to kept, service.forYou(newest = true).at to file.readText())

        repeat(4) {
            hear(20) { other }
            service.forYou()
        }
        assertFalse("no longer kept", """"at":${first.at}""" in file.readText())
        assertTrue(service.notNow(first[1].song.ref))
        assertEquals("no longer kept", first.at to first.paths() - first[1].song.path, service.stillForYou(first).let { it.at to it.paths() })
        here = null
        assertEquals("the library not there", first, service.stillForYou(first))
    }

    @Test
    fun `a list of 4_7_0 in sight stays past midnight when another is made, less the songs held out`() = runBlocking {
        File(folder.root, "for-you.json").writeText(oldJson.encodeToString(OldMix("2026-11-22", songs.take(20).map { OldPick(it.path, it.ref.mediaStoreId, Bucket.FAMILIAR) })))
        val service = suggestions()
        val old = service.forYou()
        assertNull(old.at)
        now += day
        assertEquals("the new day's", now, service.forYou().at)
        assertEquals(old, service.stillForYou(old))
        assertTrue(service.notNow(songs[0].ref))
        val less = service.stillForYou(old)
        assertEquals(null to songs.subList(1, 20), less.at to less.map { it.song })
        assertTrue(service.allow(songs[0].ref))
        assertEquals("allowed again", old, service.stillForYou(less))
    }

    @Test
    fun `another mix in Settings makes For you anew at once, open or not, and leaves the weekly mix and 4_7_0's list of the day`() = runBlocking {
        val service = suggestions()
        val first = service.forYou()
        val week = weekly().weekly().made().picks.paths()
        settings.now.value = Settings(suggestions = SuggestionSettings(adventure = Adventure.DISCOVER))
        log.plays += first.take(10).mapIndexed { at, pick -> skipped(play(songs.indexOf(pick.song), now + (at + 1) * 1_000L)) }
        now += 12_000
        val second = service.forYou(stays = true)
        assertNotEquals("open", first.paths(), second.paths())
        assertEquals("skipped a few seconds ago", emptySet<String>(), second.paths().toSet() intersect first.take(10).paths().toSet())
        assertEquals("the same mix", second.paths(), service.forYou().paths())
        settings.now.value = Settings(suggestions = SuggestionSettings(adventure = Adventure.FAMILIAR))
        now += 60_000
        assertNotEquals("the first look after a start", second.paths(), suggestions().forYou().paths())
        assertEquals(week, weekly().weekly().made().picks.paths())

        File(folder.root, "for-you.json").writeText(oldJson.encodeToString(OldMix("2026-11-22", songs.take(20).map { OldPick(it.path, it.ref.mediaStoreId, Bucket.FAMILIAR) })))
        val updated = suggestions()
        assertEquals(songs.take(20), updated.forYou().map { it.song })
        hear(25) { 40 }
        assertEquals("until midnight", songs.take(20), updated.forYou().map { it.song })
        now += day
        assertNotEquals(songs.take(20), updated.forYou().map { it.song })
    }

    @Test
    fun `a song said Not now, one said Never and one skipped come back in no new For you of the day`() = runBlocking {
        val service = suggestions()
        var list = service.forYou()
        val gone = list.take(3).map { it.song }
        assertTrue(service.notNow(gone[0].ref) && service.never(gone[1].ref))
        hear(1, change = ::skipped) { songs.indexOf(gone[2]) }
        val other = other(list)
        repeat(8) { round ->
            hear(20) { other }
            val next = service.forYou()
            assertNotEquals("round $round", list.paths(), next.paths())
            assertEquals("round $round, others in their places", FOR_YOU_SONGS, next.size)
            assertEquals("round $round", emptySet<Song>(), next.map { it.song }.toSet() intersect gone.toSet())
            list = next
        }
    }

    @Test
    fun `a new For you of fewer than 10 songs never takes the old one's place that day`() = runBlocking {
        val small = Library.of(songs.take(25), Settings())
        fun service() = Suggestions(
            log, { small }, { emptyMap() }, settings, File(folder.root, "small.json"), clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7),
        )
        for ((heard, anew) in listOf(16 to false, 15 to true)) {
            log.plays.clear()
            File(folder.root, "small.json").delete()
            val service = service()
            val first = service.forYou()
            assertEquals(FOR_YOU_SONGS, first.size)
            hear(20) { it % heard }
            val next = service.forYou()
            if (anew) {
                assertEquals("${25 - heard} left", songs.subList(heard, 25).toSet(), next.map { it.song }.toSet())
            } else {
                assertEquals("${25 - heard} left", first.paths(), next.paths())
                assertEquals("its queue's key", first.at, next.at)
                settings.now.value = Settings(suggestions = SuggestionSettings(adventure = Adventure.DISCOVER))
                assertEquals("another mix in Settings", first.paths(), service.forYou().paths())
                // All its songs to choose from again, but it isn't tried again before midnight.
                log.plays.clear()
                assertEquals(first.paths(), service.forYou().paths())
                hear(20) { 0 }
                assertEquals(first.paths(), service.forYou().paths())
                service().let { again -> repeat(2) { assertEquals("after a start", first.paths(), again.forYou().paths()) } }
                now += day
                assertNotEquals(first.at, service.forYou().at)
            }
        }
    }

    @Test
    fun `a queue of one of the three For you lists before the last has its own list's reasons, and an older one none`() = runBlocking {
        fun reasonsBy(service: Suggestions, key: String, of: List<Pick>) = runBlocking { of.map { service.listReason(QueueSource(SourceKind.SUGGESTIONS, key, ""), library, it.song.path) } }
        val service = suggestions()
        val lists = ArrayList<ForYou>()
        repeat(5) { round ->
            lists += service.forYou()
            hear(20) { other(lists.last()) }
            assertEquals("list $round has its time", round + 1, lists.mapNotNull { it.at }.toSet().size)
        }
        lists.drop(1).forEach { list ->
            assertTrue(list.any { it.reason != null })
            assertEquals(list.picks.map { it.reason }, reasonsBy(service, "for-you ${list.at}", list))
            assertEquals("its New queue, after a start", list.picks.map { it.reason }, reasonsBy(suggestions(), "for-you ${list.at}#q12", list))
        }
        assertEquals("the fifth from the end", List(FOR_YOU_SONGS) { null }, reasonsBy(service, "for-you ${lists[0].at}", lists[0]))
        assertEquals("the file: the last and three before, none with others of its own", 4 to 1, File(folder.root, "for-you.json").readText().let { it.split("\"songs\":").size - 1 to it.split("\"before\":").size - 1 })
        assertEquals("as 4.7.0 reads the file", lists.last().paths(), oldJson.decodeFromString<OldMix>(File(folder.root, "for-you.json").readText()).songs.map { it.path })
    }

    @Test
    fun `a For you that plays keeps each song's line after Discover and Mix again`() = runBlocking {
        val service = suggestions()
        val playing = service.forYou()
        assertTrue(playing.any { it.reason != null })
        for (adventure in listOf(Adventure.DISCOVER, Adventure.MIX)) {
            now += 60_000
            settings.now.value = Settings(suggestions = SuggestionSettings(adventure = adventure))
            assertEquals("$adventure: a new list", now, service.forYou(stays = true).at)
        }
        assertEquals(playing.picks.map { it.reason }, playing.map { service.listReason(QueueSource(SourceKind.SUGGESTIONS, "for-you ${playing.at}", ""), library, it.song.path) })
    }

    @Test
    fun `a song in two lists has each list's own reason, and a queue of 4_7_0 only that of a list without a time`() = runBlocking {
        fun list(at: Long?, why: Reason) = """"day":"2026-11-22","said":true,${at?.let { """"at":$it,""" }.orEmpty()}"songs":[{"path":"${songs[1].path}","bucket":"FAMILIAR","why":${why.kept()}}]"""
        val file = File(folder.root, "for-you.json")
        suspend fun says(key: String) = suggestions().listReason(QueueSource(SourceKind.SUGGESTIONS, "for-you$key", ""), library, songs[1].path)
        file.writeText("{${list(30, Reason.Favourite)},\"before\":[{${list(20, Reason.LikedGenre("Genre 1"))}}]}")
        assertEquals(listOf(Reason.Favourite, Reason.LikedGenre("Genre 1"), Reason.LikedGenre("Genre 1"), null, null), listOf(" 30", " 20", " 20#q4", "", " 10").map { says(it) })
        file.writeText("{${list(30, Reason.Favourite)},\"before\":[{${list(null, Reason.LikedGenre("Genre 1"))}}]}")
        assertEquals("of 4.7.0", listOf(Reason.LikedGenre("Genre 1"), Reason.LikedGenre("Genre 1")), listOf("", "#q4").map { says(it) })
        // The list before is corrected by the plays like the last: this song was heard at least once.
        for ((since, line) in listOf(0L to null, now to Reason.NotSince(now))) {
            file.writeText("{${list(30, Reason.Favourite)},\"before\":[{${list(20, Reason.NotSince(since))}}]}")
            assertEquals("not played since $since", line, says(" 20"))
        }
        file.writeText("{${list(30, Reason.Favourite)}}")
        // KJB started again the next morning, its first look at For you making the day's list.
        now += day
        assertNotEquals(30L, suggestions().forYou().at)
        assertEquals("yesterday's", listOf(Reason.Favourite, Reason.Favourite, null), listOf(" 30", " 30#q4", "").map { says(it) })
    }

    // The weekly mix (KJB 4.2): now is Sunday 22 November, so the week's Monday is the 16th.

    private val monday = LocalDate.of(2026, 11, 16)

    /** The mix made, as an assertion: none, or none yet, fails the test. */
    private fun WeeklyMix?.made(): WeeklyMix.Made = (this as? WeeklyMix.Made) ?: throw AssertionError("expected a mix made, was $this")

    private fun weekly(file: File? = File(folder.root, "weekly-mix.json"), plays: PlayLogStore = log) =
        Suggestions(plays, { library }, { emptyMap() }, settings, null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7), weeklyFile = file)

    @Test
    fun `the weekly mix is made on the mix day, 30 songs with reasons, and stays the same all week whatever is played`() = runBlocking {
        val first = weekly().weekly().made()
        assertEquals(monday, first.made)
        assertEquals(monday.plusWeeks(1), first.next)
        assertFalse(first.quiet)
        assertEquals(WEEKLY_SONGS, first.picks.size)
        // About half to rediscover or new to you (For you has about a third).
        assertTrue(first.picks.count { it.bucket != Bucket.FAMILIAR } >= WEEKLY_SONGS / 2 - 3)
        log.plays += play(40, now + 60_000)
        now += 3_600_000
        // Kept on the phone: another run of KJB reads the same mix.
        assertEquals(first.picks.map { it.song }, weekly().weekly().made().picks.map { it.song })
        now += day
        val next = weekly().weekly().made()
        assertEquals(monday.plusWeeks(1), next.made)
        assertNotEquals(first.picks.map { it.song }, next.picks.map { it.song })
    }

    @Test
    fun `the mix day is the one in Settings, and a song played since the mix was made counts as played`() = runBlocking {
        settings.now.value = Settings(suggestions = SuggestionSettings(weeklyDay = DayOfWeek.THURSDAY))
        val service = weekly(file = null)
        val made = service.weekly().made()
        assertEquals(LocalDate.of(2026, 11, 19), made.made)
        assertEquals(0, made.played)
        log.plays += LoggedPlay(made.picks[0].song.ref, now - 60_000, 60_000, true, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, made.picks[0].song.durationMs))
        // Grok review: counted at once, within the minute the taste is kept, not only once it is built again.
        now += 10_000
        assertEquals(1, service.weekly().made().played)
    }

    @Test
    fun `before 20 plays counted ahead of the mix day there is no mix yet, only how many so far and when the first comes`() = runBlocking {
        val few = FakePlayLog((0 until 8).map { n -> play(n, now - (n + 1) * day) })
        assertEquals(WeeklyMix.Waiting(8, monday.plusWeeks(1)), weekly(file = null, plays = few).weekly())
        // Plays after the mix day wait for the next one.
        val late = FakePlayLog((0 until 25).map { n -> play(n, now - 3 * 3_600_000 + n * 60_000) })
        assertEquals(WeeklyMix.Waiting(25, monday.plusWeeks(1)), weekly(file = null, plays = late).weekly())
    }

    @Test
    fun `after a quiet week the mix still comes, full, and leans on the songs loved before`() = runBlocking {
        // 30 songs played 4 times each three months ago, and only 2 plays in the week before the mix day.
        val quiet = FakePlayLog((0 until 30).flatMap { n -> (0 until 4).map { k -> play(n, now - (90 + k) * day - n * 60_000) } } + listOf(play(40, now - 8 * day), play(41, now - 9 * day)))
        val mix = weekly(file = null, plays = quiet).weekly().made()
        assertTrue(mix.quiet)
        assertEquals(WEEKLY_SONGS, mix.picks.size)
        assertTrue(mix.picks.count { it.bucket == Bucket.REDISCOVER } > mix.picks.size / 2)
    }

    @Test
    fun `a song held out leaves this week's mix at once`() = runBlocking {
        val service = weekly(file = null)
        val first = service.weekly().made()
        assertTrue(service.never(first.picks[2].song.ref))
        val after = service.weekly().made()
        assertEquals(first.picks.size - 1, after.picks.size)
        assertFalse(after.picks.any { it.song == first.picks[2].song })
    }

    @Test
    fun `the mix is ready news once a week, also when its day was missed, and only once it was told`() = runBlocking {
        val file = File(folder.root, "weekly-news.json")
        // Monday's mix not told by Sunday (the phone was off, say): told now (Grok review).
        val told = ArrayList<LocalDate>()
        assertEquals(monday, weekly(file).weeklyNews { told += it.made }?.made)
        assertEquals(listOf(monday), told)
        // Said once, also for another run of KJB.
        assertNull(weekly(file).weeklyNews { told += it.made })
        assertEquals(listOf(monday), told)
        assertTrue(weekly(file).weekly() is WeeklyMix.Made)
        // A note that could not be shown is not marked told: the next run tells it.
        settings.now.value = Settings(suggestions = SuggestionSettings(weeklyDay = DayOfWeek.SUNDAY))
        val other = File(folder.root, "weekly-news-2.json")
        runCatching { weekly(other).weeklyNews { error("no notification") } }
        assertEquals(LocalDate.of(2026, 11, 22), weekly(other).weeklyNews { }?.made)
    }

    // Why each song came, kept with its list

    /** 4.7.0's own shape of a list's file. */
    @Serializable
    private data class OldMix(val day: String, val songs: List<OldPick>, val quiet: Boolean = false, val told: Boolean = false)

    @Serializable
    private data class OldPick(val path: String, val id: Long? = null, val bucket: Bucket)

    private val oldJson = Json { ignoreUnknownKeys = true }

    /** Every song but [these] played some more: what the taste would say of any song changes. */
    private fun hearAllBut(these: Collection<Song>) {
        log.plays += songs.indices.filter { songs[it] !in these }.flatMap { n -> List(3) { play(n, now - 3_600_000 + n * 1_000L + it) } }
        now += 7_200_000
    }

    @Test
    fun `For you and the weekly mix keep each song's reason as it was when the list was made, whatever else is played since`() = runBlocking {
        val today = suggestions().forYou()
        val week = weekly().weekly().made().picks
        assertTrue(today.any { it.reason != null } && week.any { it.reason != null })
        hearAllBut((today + week).map { it.song })
        assertEquals(today.map { it.song.path to it.reason }, suggestions().forYou().map { it.song.path to it.reason })
        assertEquals(week.map { it.song.path to it.reason }, weekly().weekly().made().picks.map { it.song.path to it.reason })
    }

    @Test
    fun `a kept line stays as it was said, and goes the moment a play made it untrue, wherever it is read`() = runBlocking {
        val then = now - 90 * day
        log.plays += (41..42).flatMap { n -> List(3) { play(n, then - it * day) } } + listOf(43 to 3, 46 to 3, 47 to 12).flatMap { (n, times) -> List(times) { play(n, now - (it + 5) * day, by = StartedBy.AUTO) } }
        log.plays.sortBy { it.startedAt }
        val november = YearMonth.of(2026, 11).atDay(15).atStartOfDay(amman).toInstant().toEpochMilli()
        val kept = mapOf(
            1 to Reason.Picked(2, november), 2 to Reason.Played(2, november), 3 to Reason.Picked(2, november),
            41 to Reason.NotSince(then), 42 to Reason.NotSince(then), 43 to Reason.HeardToEnd, 44 to Reason.NewFrom("Artist 8"), 45 to Reason.LikedGenre("Genre 0"),
            46 to Reason.HeardToEnd, 47 to Reason.HeardToEnd,
        )
        val list = kept.entries.joinToString(",") { (n, why) -> """{"path":"${songs[n].path}","bucket":"FAMILIAR","why":${why.kept()}}""" }
        File(folder.root, "for-you.json").writeText("""{"day":"2026-11-22","said":true,"songs":[$list]}""")
        File(folder.root, "weekly-mix.json").writeText("""{"day":"2026-11-16","said":true,"songs":[$list]}""")
        reasonsFile.writeText("""{"queues":[{"id":"a queue","songs":[${kept.entries.joinToString(",") { (n, why) -> """{"path":"${songs[n].path}","why":${why.kept()}}""" }}]}]}""")
        val lists = listOf(suggestions(), weekly(), feeding())
        suspend fun assertSaid(moment: String, said: Map<Int, Reason?>) {
            val all = kept.keys.map { it to (if (it in said) said[it] else kept[it]) }
            assertEquals("$moment, For you", all, lists[0].forYou().map { songs.indexOf(it.song) to it.reason })
            assertEquals("$moment, the weekly mix", all, lists[1].weekly().made().picks.map { songs.indexOf(it.song) to it.reason })
            assertEquals("$moment, the player of For you", all, kept.keys.map { it to lists[0].keptReason(weekly = false, songs[it].path) })
            assertEquals("$moment, the player of the weekly mix", all, kept.keys.map { it to lists[1].keptReason(weekly = true, songs[it].path) })
            assertEquals("$moment, Up next", all, kept.keys.map { it to lists[2].queueReason("a queue", songs[it].path) })
        }
        assertSaid("before", emptyMap())

        // While it plays, the line still tells why it came on.
        val going = play(41, now, by = StartedBy.SUGGESTED, end = null)
        log.plays += going
        now += 120_000
        assertSaid("while song 41 plays", emptyMap())

        val next = play(44, now, by = StartedBy.SUGGESTED, end = null)
        log.plays += next
        now += 5_000
        assertSaid("while song 41 fades into song 44", emptyMap())
        now += 120_000
        assertSaid("while song 41 fades into song 44, the taste new", emptyMap())

        log.plays -= setOf(going, next)
        log.plays += listOf(going.copy(end = PlayEnded(PlayEnd.NEXT, 40_000)), next.copy(end = PlayEnded(PlayEnd.FINISHED, songs[44].durationMs)))
        fun skip(n: Int) = play(n, now + n * 1_000L, end = PlayEnded(PlayEnd.NEXT, 3_000)).copy(counted = false, heardMs = 3_000)
        log.plays += listOf(play(1, now), play(2, now + 1, by = StartedBy.SUGGESTED), play(3, now + 2, by = StartedBy.SUGGESTED), play(45, now + 4), skip(42), skip(43))
        // Left after 40 s: no early skip, and one of 4 plays is not "every time", where one of 13 is.
        log.plays += listOf(46, 47).map { play(it, now + it * 1_000L, end = PlayEnded(PlayEnd.NEXT, 40_000)) }
        now += 50_000
        val since = mapOf(41 to null, 43 to null, 46 to null)
        assertSaid("once heard, the taste as before", since)
        now += 120_000
        assertSaid("once heard, the taste new", since)

        log.plays += play(42, now, by = StartedBy.SUGGESTED, end = null)
        now += 120_000
        assertSaid("while song 42 plays, only skipped before", since)
    }

    @Test
    fun `a song played once right after the date its line tells of is no longer said to be unplayed since, however much came later`() = runBlocking {
        val then = now - 90 * day
        // The newest of all from another app: such a play has no end, and none goes on.
        val imported = LoggedPlay(songs[43].ref, now - 1, 0, true, imported = true)
        log.plays += listOf(play(41, then), play(41, then + 1), play(42, then + 2), imported)
        log.plays.sortBy { it.startedAt }
        val list = mapOf(41 to then, 42 to then + 2, 43 to then).map { (n, at) -> """{"path":"${songs[n].path}","bucket":"REDISCOVER","why":${Reason.NotSince(at).kept()}}""" }
        File(folder.root, "for-you.json").writeText("""{"day":"2026-11-22","said":true,"songs":$list}""")
        assertEquals(listOf(null, Reason.NotSince(then + 2), null), suggestions().forYou().map { it.reason })
    }

    @Test
    fun `a list 4_7_0 made gets its lines once and keeps them, and 4_7_0 opens a list made here`() = runBlocking {
        val file = File(folder.root, "for-you.json")
        file.writeText(oldJson.encodeToString(OldMix("2026-11-22", songs.take(20).map { OldPick(it.path, it.ref.mediaStoreId, Bucket.FAMILIAR) })))
        val first = suggestions().forYou()
        assertEquals(songs.take(20), first.map { it.song })
        assertTrue(first.toString(), first.count { it.reason is Reason.Played || it.reason is Reason.Picked } == 20)
        hearAllBut(songs.take(20))
        assertEquals(first, suggestions().forYou())

        val back = oldJson.decodeFromString<OldMix>(file.readText())
        assertEquals("2026-11-22" to songs.take(20).map { OldPick(it.path, it.ref.mediaStoreId, Bucket.FAMILIAR) }, back.day to back.songs)
        // The weekly mix the same way: up to six days of it are left after an update.
        val week = File(folder.root, "weekly-mix.json")
        week.writeText(oldJson.encodeToString(OldMix("2026-11-16", songs.take(20).map { OldPick(it.path, it.ref.mediaStoreId, Bucket.FAMILIAR) }, told = true)))
        assertEquals(20, weekly().weekly().made().picks.count { it.reason != null })
        assertNull("told already", weekly().weeklyNews { })
    }

    @Test
    fun `a list and its lines are the same whether or not the taste is built at each look`() = runBlocking {
        log.plays += (30 until 45).flatMap { n -> List(3) { play(n, now - (90 + n + it) * day) } }
        log.plays.sortBy { it.startedAt }
        fun service(name: String) = Suggestions(
            log, { library }, { emptyMap() }, settings, File(folder.root, "$name-day.json"), clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7), weeklyFile = File(folder.root, "$name-week.json"),
        )
        var ways = listOf("plain", "built").map(::service)
        suspend fun look(moment: String): List<Pick> {
            val (plain, built) = ways.mapIndexed { i, way ->
                if (i == 1) way.taste()
                listOf(way.forYou(), way.weekly().made(), way.forYou(stays = true))
            }
            assertEquals(moment, built, plain)
            return ways[0].forYou() + ways[0].weekly().made().picks
        }
        val made = look("made")
        val quiet = made.first { it.reason is Reason.NotSince }.song
        log.plays += play(songs.indexOf(quiet), now)
        now += 10_000
        assertTrue("its line taken back", look("a song heard").none { it.song == quiet && it.reason is Reason.NotSince })
        hearAllBut(made.map { it.song })
        assertEquals(made.map { it.song }, look("two hours on").map { it.song })
        now += day
        assertNotEquals("a new day and a new week", made.map { it.song }, look("over midnight").map { it.song })

        // 4.7.0's own lists, by another run of KJB; a play then changes what a taste says.
        for (name in listOf("plain", "built")) {
            val kept = songs.take(20).map { OldPick(it.path, it.ref.mediaStoreId, Bucket.FAMILIAR) }
            File(folder.root, "$name-day.json").writeText(oldJson.encodeToString(OldMix("2026-11-23", kept)))
            File(folder.root, "$name-week.json").writeText(oldJson.encodeToString(OldMix("2026-11-23", kept)))
        }
        ways = listOf("plain", "built").map(::service)
        val old = look("4.7.0's")
        assertEquals(40, old.count { it.reason != null })
        hearAllBut(emptyList())
        assertEquals(old.map { it.song }, look("4.7.0's, two hours on").map { it.song })
    }

    @Test
    fun `a kept list gives nothing while the log was never read, and stays once a later read fails`() = runBlocking {
        val first = suggestions().forYou()
        val week = weekly().weekly()
        val (day, weekly) = suggestions() to weekly()
        log.failing = true
        assertEquals(emptyList<Pick>() to null, day.forYou() to weekly.weekly())
        log.failing = false
        assertEquals(first to week, day.forYou() to weekly.weekly())
        log.failing = true
        assertEquals(first to week, day.forYou() to weekly.weekly())
    }

    @Test
    fun `a reason this KJB does not know costs its line, never the list`() = runBlocking {
        val file = File(folder.root, "for-you.json")
        file.writeText(
            """{"day":"2026-11-22","said":true,"songs":[{"path":"${songs[1].path}","bucket":"FAMILIAR","why":{"type":"moon","phase":3}},""" +
                """{"path":"${songs[2].path}","bucket":"FAMILIAR","why":{"type":"favourite"}},{"path":"${songs[3].path}","bucket":"FAMILIAR"}]}""",
        )
        assertEquals(listOf(Pick(songs[1], Bucket.FAMILIAR, null), Pick(songs[2], Bucket.FAMILIAR, Reason.Favourite), Pick(songs[3], Bucket.FAMILIAR, null)), suggestions().forYou())
    }

    @Test
    fun `the reason kept for a song moved to another folder since is found by its id`() = runBlocking {
        File(folder.root, "for-you.json").writeText(
            """{"day":"2026-11-21","said":true,"songs":[{"path":"${VOLUME}Old/Song 3.mp3","id":${songs[3].ref.mediaStoreId},"bucket":"FAMILIAR","why":{"type":"favourite"}}]}""",
        )
        assertEquals(Reason.Favourite, suggestions().keptReason(weekly = false, songs[3].path))
    }

    // The cache

    @Test
    fun `new plays reach the taste without reading the whole log again, and a play written again is read as it is now`() = runBlocking {
        val counting = CountingLog(log)
        val service = suggestions(file = null, plays = counting)
        assertEquals(null, service.taste()!!.songs[songs[50].path])
        log.plays += play(50, now - 60_000, end = null)
        now += 120_000
        assertEquals(1, service.taste()!!.songs.getValue(songs[50].path).counted)
        assertEquals(1, counting.whole)
        // Only from a while before the latest play it had (two days ago), not the month before it.
        assertTrue(counting.froms.isNotEmpty() && counting.froms.all { it > now - 3 * day })
        // The same play, written again as it closed: skipped after 3 s.
        val again = log.plays.single { it.song == songs[50].ref }
        log.plays.remove(again)
        log.plays += again.copy(counted = false, heardMs = 3_000, end = PlayEnded(PlayEnd.NEXT, 3_000))
        now += 120_000
        val taste = service.taste()!!.songs.getValue(songs[50].path)
        assertEquals(1, taste.earlySkips)
        assertEquals(0, taste.counted)
        assertEquals(1, counting.whole)
    }

    @Test
    fun `Suggestions health works out over the plays its taste holds, also right after new plays`() = runBlocking {
        val service = suggestions(file = null)
        service.taste()
        // New plays within the minute the taste is kept: one of a song the taste already has, then another song.
        log.plays += play(3, now - 60_000)
        log.plays += play(4, now - 30_000)
        now += 10_000
        val checked = service.health(again = true)!!
        assertTrue(checked.health.steps > 0)
        assertEquals(now, checked.at)
    }

    @Test
    fun `Autoplay and More like this never suggest a held song`() = runBlocking {
        settings.now.value = Settings(suggestions = SuggestionSettings().never(songs[13].ref, now).notNow(songs[25].ref, now))
        val service = suggestions(file = null)
        val queue = listOf(songs[1], songs[13 - 12])
        val autoplay = service.autoplay(queue, queue.map { it.path }.toSet())
        assertTrue(autoplay.isNotEmpty() && autoplay.none { it.song == songs[13] || it.song == songs[25] })
        val more = service.moreLike(Seed.OfSong(songs[1]), Basis.entries.toSet())
        assertTrue(more.picks.isNotEmpty() && more.picks.none { it.song == songs[13] || it.song == songs[25] })
    }

    // The queue's feed

    private val source = QueueSource(SourceKind.PLAYLIST, "trip", "Road trip")

    private fun queueOf(vararg n: Int, start: Int = 0) = QueueBook().play(n.map { songs[it].ref }, start, source, now).book

    @Test
    fun `Autoplay adds its songs after the queue's last song once that one plays, with Repeat off and Autoplay on only`() = runBlocking {
        val service = suggestions(file = null)
        val book = queueOf(1, 2, 3, start = 2)
        val feed = service.feed(book.current!!, Repeat.OFF, autoplay = true)
        val last = book.current!!.items.last().uid
        assertEquals(1, feed.size)
        assertEquals(Suggested.AUTOPLAY, feed[0].by)
        assertEquals(AUTOPLAY_SONGS, feed[0].songs.size)
        assertTrue(feed[0].songs.all { it.first == last })
        val fed = feed.fold(book) { b, f -> b.suggest(f.queueId, f.songs, f.by) }
        assertEquals(3 + AUTOPLAY_SONGS, fed.current!!.items.size)
        // Not before the last song, not with Repeat on, not with Autoplay off, and not twice.
        assertTrue(service.feed(queueOf(1, 2, 3, start = 1).current!!, Repeat.OFF, autoplay = true).isEmpty())
        assertTrue(service.feed(book.current!!, Repeat.ALL, autoplay = true).isEmpty())
        assertTrue(service.feed(book.current!!, Repeat.OFF, autoplay = false).isEmpty())
        assertTrue(service.feed(fed.current!!, Repeat.OFF, autoplay = true).isEmpty())
    }

    @Test
    fun `Autoplay goes on after an album tapped at a song, once the album's song before that one plays`() = runBlocking {
        val service = suggestions(file = null)
        val album = QueueSource(SourceKind.ALBUM, "album:tide", "Tide Lines")
        // Song 3 tapped: Song 3, Song 4, then round to Song 1 and Song 2, the last.
        var book = QueueBook().play(listOf(1, 2, 3, 4).map { songs[it].ref }, 2, album, now).book
        assertTrue(service.feed(book.current!!, Repeat.OFF, autoplay = true).isEmpty())
        book = book.jump(book.currentId!!, 3, now).book
        assertEquals(songs[2].path, book.current!!.current!!.song.path)
        val feed = service.feed(book.current!!, Repeat.OFF, autoplay = true).single()
        assertEquals(Suggested.AUTOPLAY, feed.by)
        assertTrue(feed.songs.all { it.first == book.current!!.items.last().uid })
    }

    @Test
    fun `Autoplay adds one batch of 20 when the queue's own songs end, nothing while it plays, and a fresh 20 only when its last song plays`() = runBlocking {
        // A library with room for two batches; songs 0 to 59 are the ones the log has plays of.
        val big = Library.of(
            (0 until 150).map { n -> song("Music/Artist ${n % 12}/Song $n.mp3", title = "Song $n", artist = "Artist ${n % 12}", album = "Album ${n % 12}", genre = "Genre ${n % 3}", id = n + 1L, addedAt = 1L) },
            Settings(),
        )
        val service = Suggestions(log, { big }, { emptyMap() }, settings, null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7))
        var book = queueOf(1, 2, 3, start = 2)
        val first = service.feed(book.current!!, Repeat.OFF, autoplay = true).single()
        assertEquals(Suggested.AUTOPLAY, first.by)
        assertEquals(20, AUTOPLAY_SONGS)
        assertEquals(AUTOPLAY_SONGS, first.songs.size)
        book = book.suggest(first.queueId, first.songs, first.by)
        // While the batch plays, nothing more: Up next holds at most what is left of it.
        (3 until 3 + AUTOPLAY_SONGS - 1).forEach { at ->
            book = book.jump(book.current!!.id, at, now).book
            assertEquals("at $at", emptyList<Feed>(), service.feed(book.current!!, Repeat.OFF, autoplay = true))
        }
        // Its last song playing: the next batch of 20, none of them queued before (the queue's own or the first batch).
        book = book.jump(book.current!!.id, 3 + AUTOPLAY_SONGS - 1, now).book
        val next = service.feed(book.current!!, Repeat.OFF, autoplay = true).single()
        assertEquals(AUTOPLAY_SONGS, next.songs.size)
        assertTrue(next.songs.all { it.first == book.current!!.items.last().uid })
        assertTrue(next.songs.none { (_, song) -> book.current!!.items.any { it.song.path == song.path } })
        assertEquals(AUTOPLAY_SONGS, book.suggest(next.queueId, next.songs, next.by).current!!.items.drop(3 + AUTOPLAY_SONGS).size)
    }

    @Test
    fun `Smart shuffle mixes about 1 in 3 into the queue's own songs however often it runs, and never into Autoplay's batch`() = runBlocking {
        val service = suggestions(file = null)
        var book = queueOf(*IntArray(12) { it }).cycleShuffle(Random(1)).cycleShuffle(Random(1))
        // As the playback service runs it: after every change, at every song, through the queue's own songs into Autoplay;
        // after each, at most 1 per (oneIn - 1) of the queue's own songs, never two suggestions together, none at or past
        // Autoplay's songs, and Up next never more than one batch of them.
        repeat(40) {
            repeat(2) { service.feed(book.current!!, Repeat.OFF, autoplay = true).forEach { book = book.suggest(it.queueId, it.songs, it.by) } }
            val order = book.current!!.items.joinToString { "${it.suggested}" }
            assertTrue(order, book.current!!.items.count { it.suggested == Suggested.SMART_SHUFFLE } <= 12 / (service.mix().oneIn - 1))
            assertTrue(order, book.current!!.items.zipWithNext().none { (before, after) -> before.suggested != null && after.suggested != null && Suggested.SMART_SHUFFLE in listOf(before.suggested, after.suggested) })
            assertTrue(order, book.current!!.items.dropWhile { it.suggested != Suggested.AUTOPLAY }.none { it.suggested == Suggested.SMART_SHUFFLE })
            assertTrue(order, book.current!!.items.drop(book.current!!.index + 1).count { it.suggested == Suggested.AUTOPLAY } <= AUTOPLAY_SONGS)
            if (book.current!!.index < book.current!!.items.lastIndex) book = book.jump(book.current!!.id, book.current!!.index + 1, now).book
        }
        // It did mix some in, and Autoplay took over at the end.
        assertTrue(book.current!!.items.any { it.suggested == Suggested.SMART_SHUFFLE })
        assertTrue(book.current!!.items.any { it.suggested == Suggested.AUTOPLAY })
    }

    @Test
    fun `a book's queue never gets Autoplay`() = runBlocking {
        val book = QueueBook().play(listOf(songs[1].ref), 0, QueueSource(SourceKind.BOOK, "book", "A book"), now).book
        assertTrue(suggestions(file = null).feed(book.current!!, Repeat.OFF, autoplay = true).isEmpty())
    }

    @Test
    fun `Smart shuffle puts suggestions among the songs to come, each after a song of the queue, none of the queue's own`() = runBlocking {
        val service = suggestions(file = null)
        val book = queueOf(*IntArray(12) { it }).cycleShuffle(Random(1)).cycleShuffle(Random(1))
        val queue = book.current!!
        val feed = service.feed(queue, Repeat.OFF, autoplay = true)
        val smart = feed.single { it.by == Suggested.SMART_SHUFFLE }
        val upcoming = queue.items.drop(queue.index + 1).map { it.uid }.toSet()
        assertTrue(smart.songs.isNotEmpty() && smart.songs.all { it.first in upcoming })
        assertTrue(smart.songs.none { (_, song) -> queue.items.any { it.song.path == song.path } })
        val fed = book.suggest(smart.queueId, smart.songs, smart.by)
        assertEquals(smart.songs.size, fed.current!!.items.count { it.suggested == Suggested.SMART_SHUFFLE })
    }

    // The song that leads

    /** 45 artists of 4 songs, the genre by artist. */
    private val wide = Library.of(
        (0 until 45).flatMap { a -> (0 until 4).map { n -> song("Music/Wide $a/Song $n.mp3", title = "Wide $a $n", artist = "Wide $a", album = "Wide $a", genre = "Genre ${a % 3}", id = 1_000L + a * 4 + n) } },
        Settings(),
    )

    /** Song [n] of genre [genre], each by an artist of its own. */
    private fun wideSong(genre: Int, n: Int): Song = wide.songs[(genre + 3 * n) * 4]

    /** How a play of this evening went: [song], left after [seconds] (null: heard to its end), then a pause of [thenMinutes]. */
    private class Evening(val song: Song, val seconds: Int? = null, val thenMinutes: Int = 0, val source: SourceKind = SourceKind.ALBUM, val playing: Boolean = false)

    private fun skipped(genre: Int, vararg n: Int, source: SourceKind = SourceKind.ALBUM) = n.map { Evening(wideSong(genre, it), 5, source = source) }

    /** The plays of [evening], one after the other, the last ending now. */
    private fun played(evening: List<Evening>): List<LoggedPlay> {
        var until = now
        return evening.asReversed().map { one ->
            val heard = one.seconds?.times(1_000L) ?: one.song.durationMs
            until -= one.thenMinutes * 60_000L + heard
            val end = if (one.playing) null else PlayEnded(if (one.seconds == null) PlayEnd.FINISHED else PlayEnd.NEXT, heard)
            LoggedPlay(one.song.ref, until, heard, heard >= one.song.durationMs / 2, PlayStart(StartedBy.NEXT, one.source, false, null), 180, end)
        }.asReversed()
    }

    private fun wideService(log: PlayLogStore, seed: Int = 7) =
        Suggestions(log, { wide }, { emptyMap() }, settings, null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(seed))

    /** The genre most of Autoplay's songs have after [service] is asked at the end of a queue of [queued]'s songs. */
    private suspend fun leadingGenre(service: Suggestions, queued: Int = 2): String? {
        val queue = QueueBook().play((10..12).map { wideSong(queued, it).ref }, 2, source, now).book.current!!
        val songs = service.feed(queue, Repeat.OFF, autoplay = true).single().songs.map { wide.song(it.second.path)!! }
        assertEquals(AUTOPLAY_SONGS, songs.size)
        return songs.groupingBy { it.genre }.eachCount().filterValues { it >= 15 }.keys.singleOrNull()
    }

    private suspend fun after(vararg evening: List<Evening>) = leadingGenre(wideService(FakePlayLog(played(evening.toList().flatten()))))

    private fun kept(genre: Int, n: Int = 0) = listOf(Evening(wideSong(genre, n)))

    @Test
    fun `Autoplay after three quick skips goes on with songs like the one then kept, not like those skipped`() = runBlocking {
        assertEquals("Genre 1", after(kept(0), skipped(2, 1, 2, 3), kept(1)))
    }

    @Test
    fun `two quick skips are no search, and the songs kept before still lead`() = runBlocking {
        assertEquals("Genre 1", after(kept(1), skipped(2, 1, 2)))
        // Three are, so what was kept before leads no more: the queue does.
        assertEquals("Genre 2", after(kept(1), skipped(0, 1, 2, 3)))
    }

    @Test
    fun `a song left after 40 seconds neither ends a search nor leads`() = runBlocking {
        val left = listOf(Evening(wideSong(1, 4), 40))
        assertEquals("Genre 2", after(kept(0), skipped(0, 1, 2, 3), left))
        assertEquals("Genre 1", after(kept(0), skipped(0, 1, 2, 3), listOf(Evening(wideSong(0, 4), 40)), kept(1)))
    }

    @Test
    fun `a song still playing leads from 30 seconds on`() = runBlocking {
        assertEquals("Genre 2", after(listOf(Evening(wideSong(1, 0), 29, playing = true))))
        assertEquals("Genre 1", after(listOf(Evening(wideSong(1, 0), 30, playing = true))))
        assertEquals("Genre 1", after(kept(0), skipped(0, 1, 2, 3), listOf(Evening(wideSong(1, 0), 30, playing = true))))
    }

    @Test
    fun `a pause of more than half an hour ends the lead, and the queue leads again`() = runBlocking {
        assertEquals("Genre 1", after(listOf(Evening(wideSong(1, 0), thenMinutes = 29))))
        assertEquals("Genre 2", after(listOf(Evening(wideSong(1, 0), thenMinutes = 31))))
        // Also between two plays: the song after it leads alone.
        assertEquals("Genre 0", after(listOf(Evening(wideSong(1, 0), thenMinutes = 31)), kept(0)))
    }

    @Test
    fun `songs of a Camp or the Huddle never lead and never make a search`() = runBlocking {
        listOf(SourceKind.CAMP, SourceKind.HUDDLE).forEach { others ->
            assertEquals("Genre 2", after(listOf(Evening(wideSong(1, 0), source = others))))
            val service = wideService(FakePlayLog(played(kept(1) + skipped(0, 1, 2, 3, source = others))))
            assertEquals("$others", false to emptyList<Song>(), service.lead()!!.let { it.searching to it.songs })
        }
        assertEquals(true, wideService(FakePlayLog(played(kept(1) + skipped(0, 1, 2, 3)))).lead()!!.searching)
    }

    @Test
    fun `a play logged while the clock was ahead neither leads nor makes a search, and the song playing leads`() = runBlocking {
        fun ahead(evening: List<Evening>) = played(evening).map { it.copy(startedAt = it.startedAt + day) }
        val playing = listOf(Evening(wideSong(1, 0), 30, playing = true))
        assertEquals("Genre 1", leadingGenre(wideService(FakePlayLog(played(playing) + ahead(kept(0))))))
        val skips = wideService(FakePlayLog(played(playing) + ahead(skipped(0, 1, 2, 3)))).lead()!!
        assertEquals(false to listOf(wideSong(1, 0)), skips.searching to skips.songs)
    }

    @Test
    fun `at most four songs lead, the last kept first, each once`() = runBlocking {
        val evening = kept(0, 1) + kept(1, 2) + kept(2, 3) + kept(0, 4) + kept(1, 5) + kept(1, 5)
        assertEquals(listOf(wideSong(1, 5), wideSong(0, 4), wideSong(2, 3), wideSong(1, 2)), wideService(FakePlayLog(played(evening))).lead()!!.songs)
    }

    @Test
    fun `a new lead is followed even while the taste is not built again yet`() = runBlocking {
        val log = FakePlayLog(played(kept(0)))
        val service = wideService(log)
        assertEquals("Genre 0", leadingGenre(service))
        val before = service.taste()
        now += 45_000
        log.plays += played(skipped(2, 1, 2, 3) + Evening(wideSong(1, 0), 30, playing = true))
        assertEquals("Genre 1", leadingGenre(service))
        assertTrue("the taste of before", before === service.taste())
    }

    @Test
    fun `the setting says how many are close, and Smart shuffle follows the lead too`() = runBlocking {
        val log = FakePlayLog(played(kept(1)))
        val shuffled = QueueBook().play((9..14).map { wideSong(2, it).ref }, 0, source, now).book.cycleShuffle(Random(1)).cycleShuffle(Random(1)).current!!
        val ended = QueueBook().play(listOf(wideSong(2, 9).ref), 0, source, now).book.current!!
        listOf(Adventure.FAMILIAR to 0.9, Adventure.MIX to 0.75, Adventure.DISCOVER to 0.5).forEach { (adventure, share) ->
            settings.now.value = Settings(suggestions = SuggestionSettings(adventure = adventure))
            val mixedIn = (1..100).flatMap { seed -> wideService(log, seed).feed(shuffled, Repeat.OFF, autoplay = false).flatMap { it.songs } }
            assertEquals("Smart shuffle, $adventure", share, mixedIn.count { wide.song(it.second.path)!!.genre == "Genre 1" } / mixedIn.size.toDouble(), 0.1)
            // Nothing here has gone quiet, so those places are close ones too.
            val batch = wideService(log).feed(ended, Repeat.OFF, autoplay = true).single().songs
            val new = mapOf(Adventure.FAMILIAR to 1, Adventure.MIX to 3, Adventure.DISCOVER to 6).getValue(adventure)
            assertEquals("Autoplay, $adventure", AUTOPLAY_SONGS - new, batch.count { wide.song(it.second.path)!!.genre == "Genre 1" })
        }
    }

    // Why each song came into a queue

    private val reasonsFile get() = File(folder.root, "queue-reasons.json")

    private fun feeding(library: Library = this.library) = Suggestions(log, { library }, { emptyMap() }, settings, null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7), queueReasonsFile = reasonsFile)

    @Test
    fun `why each song came into a queue is known at once and after KJB was closed, for Autoplay and Smart shuffle`() = runBlocking {
        val service = feeding()
        val auto = queueOf(1, 2, 3, start = 2).current!!
        val batch = service.feed(auto, Repeat.OFF, autoplay = true).single().songs.map { it.second.path }
        // An id of its own: each new book counts from the same first one.
        val shuffled = queueOf(*IntArray(12) { it }).cycleShuffle(Random(1)).cycleShuffle(Random(1)).current!!.copy(id = "shuffled")
        val mixed = service.feed(shuffled, Repeat.OFF, autoplay = true).single { it.by == Suggested.SMART_SHUFFLE }.songs.map { it.second.path }

        suspend fun Suggestions.says() = batch.map { queueReason(auto.id, it) } to mixed.map { queueReason(shuffled.id, it) }
        val said = service.says()
        assertTrue(said.toString(), said.first.any { it is Reason.LikeQueue } && said.second.any { it != null })
        assertEquals(said, feeding().says())
        // Asked by its own queue only.
        assertNull(service.queueReason("another queue", batch[said.first.indexOfFirst { it != null }]))
        // A file that cannot be read costs the lines, nothing else.
        reasonsFile.writeText("not json")
        assertEquals(batch.map { null }, feeding().says().first)
        assertEquals(AUTOPLAY_SONGS, feeding().feed(auto, Repeat.OFF, autoplay = true).single().songs.size)
    }

    @Test
    fun `why a song came into a queue is still known once its file moved, as for the lists`() = runBlocking {
        val auto = queueOf(1, 2, 3, start = 2).current!!
        val service = feeding()
        val batch = service.feed(auto, Repeat.OFF, autoplay = true).single().songs.map { fed -> songs.first { it.ref == fed.second } }
        val said = batch.map { service.queueReason(auto.id, it.path) }
        assertTrue(said.toString(), said.any { it != null })
        fun moved(song: Song) = song("Music/Moved/${song.title}.mp3", title = song.title, artist = song.artist, album = song.album, genre = song.genre, id = song.ref.mediaStoreId, addedAt = 1L)
        val after = feeding(Library.of(songs.map { if (it in batch) moved(it) else it }, Settings()))
        assertEquals(said, batch.map { after.queueReason(auto.id, moved(it).path) })
    }

    @Test
    fun `a song that comes into a queue again for no clear reason has none, not the one it came for before its file moved`() = runBlocking {
        val auto = queueOf(1, 2, 3, start = 2).current!!
        val batch = feeding().feed(auto, Repeat.OFF, autoplay = true).single().songs.map { fed -> songs.first { it.ref == fed.second } }
        val lone = song("Music/Lone.mp3", artist = null, id = 900L)
        val moved = batch.map { song("Music/Moved/${it.title}.mp3", title = it.title, artist = it.artist, album = it.album, genre = it.genre, id = it.ref.mediaStoreId, addedAt = 1L) }
        val after = feeding(Library.of(moved + lone, Settings()))
        assertTrue(moved.any { after.queueReason(auto.id, it.path) is Reason.LikeQueue })
        val again = after.feed(QueueBook().play(listOf(lone.ref), 0, source, now).book.current!!.copy(id = auto.id), Repeat.OFF, autoplay = true).single().songs.map { it.second.path }
        assertTrue("${again.size}", again.size > AUTOPLAY_SONGS / 2)
        assertEquals(emptyList<Reason>(), again.mapNotNull { after.queueReason(auto.id, it) }.filterIsInstance<Reason.LikeQueue>())
    }

    @Test
    fun `a suggestion the user placed keeps its reason however often the others are picked again`() = runBlocking {
        val many = (0 until 300).map { n -> song("Music/Artist ${n % 60}/Song $n.mp3", title = "Song $n", artist = "Artist ${n % 60}", album = "Album ${n % 60}", genre = "Genre ${n % 3}", id = n + 1L, addedAt = 1L) }
        val service = feeding(Library.of(many, Settings()))
        val queue = QueueBook().play(many.take(3).map { it.ref }, 2, source, now).book.current!!
        val placed = service.feed(queue, Repeat.OFF, autoplay = true).single().songs.map { it.second }.first { service.queueReason(queue.id, it.path) != null }
        val own = service.queueReason(queue.id, placed.path)
        val moved = queue.copy(items = queue.items + QueueItem(99, placed, suggested = Suggested.AUTOPLAY, placed = true))
        repeat(6) { service.feed(moved, Repeat.OFF, autoplay = true, ended = true) }
        val kept = Json.parseToJsonElement(reasonsFile.readText()).jsonObject.getValue("queues").jsonArray.single().jsonObject.getValue("songs").jsonArray
        assertEquals("set-up: no room for all", 60, kept.size)
        assertEquals(own, service.queueReason(queue.id, placed.path))
    }

    @Test
    fun `the reasons of the last 5 queues are kept, 60 songs each, and a queue of 100 songs writes them once a batch`() = runBlocking {
        // Room for suggestions beside a queue of 100.
        val many = (0 until 300).map { n -> song("Music/Artist ${n % 60}/Song $n.mp3", title = "Song $n", artist = "Artist ${n % 60}", album = "Album ${n % 60}", genre = "Genre ${n % 3}", id = n + 1L, addedAt = 1L) }
        val service = feeding(Library.of(many, Settings()))
        var book = QueueBook().play(many.take(100).map { it.ref }, 0, source, now).book.cycleShuffle(Random(1)).cycleShuffle(Random(1))
        var batches = 0
        var writes = 0
        // Through its own songs, then a few batches of Autoplay's.
        repeat(200) {
            repeat(2) {
                val before = reasonsFile.takeIf { it.isFile }?.let { Files.readAttributes(it.toPath(), BasicFileAttributes::class.java).fileKey() }
                val feeds = service.feed(book.current!!, Repeat.OFF, autoplay = true)
                val after = reasonsFile.takeIf { it.isFile }?.let { Files.readAttributes(it.toPath(), BasicFileAttributes::class.java).fileKey() }
                if (feeds.isNotEmpty()) batches++
                if (after != before) writes++
                assertTrue("a write without a song", feeds.isNotEmpty() || after == before)
                feeds.forEach { book = book.suggest(it.queueId, it.songs, it.by) }
            }
            if (book.current!!.index < book.current!!.items.lastIndex) book = book.jump(book.current!!.id, book.current!!.index + 1, now).book
        }
        assertTrue("$writes writes for $batches batches", batches > 1 && writes in 1..batches)
        fun kept() = Json.parseToJsonElement(reasonsFile.readText()).jsonObject.getValue("queues").jsonArray.map { it.jsonObject }
        val put = book.current!!.items.filter { it.suggested != null }.map { it.song.path }
        assertTrue("${put.size}", put.size > 60)
        val latest = kept().single().getValue("songs").jsonArray.map { it.jsonObject.getValue("path").jsonPrimitive.content }
        assertEquals(60, latest.size)
        assertTrue(latest.toString(), put.containsAll(latest) && latest.containsAll(put.takeLast(AUTOPLAY_SONGS)))

        val queues = (1..7).map { queueOf(it, it + 1, start = 1).current!!.copy(id = "queue $it") }
        queues.forEach { service.feed(it, Repeat.OFF, autoplay = true) }
        assertEquals((3..7).map { "queue $it" }, kept().map { it.getValue("id").jsonPrimitive.content })
        // The same queue fed again (its songs were taken out, say): each song once.
        service.feed(queues.last(), Repeat.OFF, autoplay = true)
        kept().forEach { queue -> queue.getValue("songs").jsonArray.map { it.jsonObject.getValue("path").jsonPrimitive.content }.let { assertEquals(it.distinct(), it) } }
    }

    @Test
    fun `what friends love is said in Up next and never put into the queues, which go into a backup`() = runBlocking {
        val lone = (0 until 30).map { song("Music/Lone $it.mp3", title = "Lone $it", artist = "Lone Artist $it", id = 500L + it) }
        val friends = object : FriendsSource {
            override suspend fun since(from: Long) = lone.drop(5).flatMap { song -> listOf("Wren", "Auk").map { FriendPlay(it, song.title, song.artist, null, null, now - day, favourite = true) } }
        }
        val service = Suggestions(FakePlayLog(), { Library.of(lone, Settings()) }, { emptyMap() }, settings, null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7), friends = friends, queueReasonsFile = reasonsFile)
        val book = QueueBook().play(listOf(lone[0].ref), 0, source, now).book
        val feed = service.feed(book.current!!, Repeat.OFF, autoplay = true).single()
        val fed = book.suggest(feed.queueId, feed.songs, feed.by)
        val loved = feed.songs.map { it.second.path }.filter { path -> lone.drop(5).any { it.path == path } }
        assertTrue(loved.isNotEmpty())
        assertEquals(loved.map { Reason.Friends(2) }, loved.map { service.queueReason(book.current!!.id, it) })
        val backup = QueuesJson.encode(fed)
        listOf("friend", "why", "reason", "Wren", "Auk").forEach { assertFalse(it, it in backup) }
        // Nor does the reasons' own file name anybody.
        listOf("Wren", "Auk").forEach { assertFalse(it, it in reasonsFile.readText()) }
    }

    // Keep this mood (KJB 4.2)

    private fun keeper(service: Suggestions = suggestions(file = null)) = MoodKeeper(service, log, clock = { now })

    private fun moodSongs(book: QueueBook) = book.current!!.let { q -> q.items.drop(q.index + 1).filter { it.suggested == Suggested.MOOD } }

    @Test
    fun `Keep this mood puts 3 songs after the song playing, each offer logged with its chance, and Autoplay and Smart shuffle leave its queue alone`() = runBlocking {
        val service = suggestions(file = null)
        val keeper = keeper(service)
        val book = queueOf(1, 2, 3).moodOn()
        val fed = keeper.follow(book)!!(book)

        assertEquals(3, moodSongs(fed).size)
        assertEquals(listOf(songs[1].path) + moodSongs(fed).map { it.song.path }, fed.current!!.items.take(4).map { it.song.path })
        assertEquals(moodSongs(fed).map { it.song.path }, log.offers.map { it.song })
        assertTrue(log.offers.all { it.chance > 0 && it.chance <= 1 && it.outcome == null && it.reason == "started" })
        assertEquals(fed.current!!.id, keeper.now.value?.queueId)
        // Full: nothing more to do; and the queue's own suggestions stay out of it, even at its last song.
        assertNull(keeper.follow(fed))
        val last = fed.current!!.let { q -> fed.at(q.items.last().uid, now) }
        assertTrue(service.feed(last.current!!, Repeat.OFF, autoplay = true).isEmpty())
    }

    @Test
    fun `a play that closes is learned from, the next song stays, the rest are picked again, and the offers say how each went`() = runBlocking {
        val keeper = keeper()
        val book = queueOf(1, 2, 3).moodOn()
        val fed = keeper.follow(book)!!(book)
        val (first, second, third) = moodSongs(fed)
        // The seed played through; the first mood song comes on.
        val onFirst = fed.at(first.uid, now)
        val moved = keeper.heard(play(1, now, StartedBy.PICKED), onFirst)!!(onFirst)
        assertEquals(second.uid, moodSongs(moved).first().uid)
        assertEquals(3, moodSongs(moved).size)
        assertTrue(third.song.path !in moodSongs(moved).map { it.song.path })
        // The first mood song skipped at once.
        val skipped = LoggedPlay(first.song, now + 1, 5_000, false, PlayStart(StartedBy.SUGGESTED, SourceKind.PICKED, false, null, suggested = Suggested.MOOD), 180, PlayEnded(PlayEnd.NEXT, 5_000))
        keeper.heard(skipped, moved.at(second.uid, now))
        assertEquals("early_skip", log.offers.single { it.song == first.song.path }.outcome)
        assertEquals("replaced", log.offers.single { it.song == third.song.path }.outcome)
    }

    @Test
    fun `with the seed analysed, the mood's offers take turns between metadata and sound, each logged with its side`() = runBlocking {
        val points = songs.associate { it.path to SoundPoint(floatArrayOf(1f, (it.path.length % 5).toFloat()), 0.0, 0.0) }
        val service = Suggestions(log, { library }, { emptyMap() }, settings, null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7), sound = { points })
        val book = queueOf(1, 2, 3).moodOn()
        MoodKeeper(service, log, clock = { now }, random = Random(1)).follow(book)!!(book)
        val sides = log.offers.sortedBy { it.slot }.map { it.sim }
        assertEquals(3, sides.size)
        assertTrue(sides.toString(), sides == listOf("sound", "metadata", "sound") || sides == listOf("metadata", "sound", "metadata"))
    }

    @Test
    fun `with the seed not analysed, every offer is metadata's`() = runBlocking {
        val points = songs.drop(2).associate { it.path to SoundPoint(floatArrayOf(1f), 0.0, 0.0) }
        val service = Suggestions(log, { library }, { emptyMap() }, settings, null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7), sound = { points })
        val book = queueOf(1, 2, 3).moodOn()
        MoodKeeper(service, log, clock = { now }, random = Random(1)).follow(book)!!(book)
        assertEquals(listOf("metadata", "metadata", "metadata"), log.offers.map { it.sim })
    }

    @Test
    fun `More like the first song picks every song to come again, and Stop ends the session`() = runBlocking {
        val keeper = keeper()
        val book = queueOf(1, 2, 3).moodOn()
        val fed = keeper.follow(book)!!(book)
        val before = moodSongs(fed).map { it.uid }
        val again = keeper.chip(MoodChip.FIRST_SONG, fed)!!(fed)
        assertTrue(moodSongs(again).none { it.uid in before })
        assertTrue(log.offers.filter { it.song in moodSongs(fed).map { item -> item.song.path } }.all { it.outcome == "replaced" })

        assertNull(keeper.follow(again.moodOff()))
        assertNull(keeper.now.value)
    }

    @Test
    fun `the app's Suggestions read the interaction log, the similar artists found and friends' plays`() {
        listOf("interactions = StatsGraph.interactions(app)", "similar = SimilarGraph.cache(app)", "friends = HuddleGraph.friends(app)").forEach {
            assertTrue(it, File("src/main/java/app/lyrify/suggestions/Suggestions.kt").readText().substringAfter("object SuggestionsGraph").contains(it))
        }
    }
}
