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
import app.lyrify.player.ShuffleStep
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.settings.Adventure
import app.lyrify.settings.HeldSong
import app.lyrify.settings.Settings
import app.lyrify.sound.SoundPoint
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.SuggestionSettings
import app.lyrify.stats.Fact
import app.lyrify.stats.FakePlayLog
import app.lyrify.stats.FromPlaysLooks
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.Look
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEnded
import app.lyrify.stats.PlayLogStore
import app.lyrify.stats.PlayStart
import app.lyrify.stats.PlayStats
import app.lyrify.stats.StartedBy
import app.lyrify.stats.WatchedPlayLog
import app.lyrify.stats.facts
import app.lyrify.ui.listReason
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.toKotlinLocalDate

/** The suggestions service: held songs, For you and the weekly mix, the cache that reads only new plays, and the queue's feed. Made-up names only. */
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

    private fun suggestions(file: File? = File(folder.root, "for-you.json"), plays: PlayLogStore = log, library: Library = this.library) =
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
    fun `songs of an artist like one of yours come once that one was tapped 3 times, or played enough beside the most liked`() = runBlocking {
        val (kestrel, halden, odile) = listOf("Kestrel", "Halden", "Odile Marsh").mapIndexed { a, artist ->
            List(4) { song("Music/$artist/$it.mp3", title = "$artist $it", artist = artist, id = 7_000L + a * 10 + it) }
        }
        val alike = object : SimilarArtistSource {
            override suspend fun similar(artists: Collection<String>) = mapOf("Kestrel" to listOf(SimilarArtist("Odile Marsh", 0.9f)))

            override suspend fun genres(artists: Collection<String>): Map<String, List<String>> = emptyMap()
        }
        fun heard(song: Song, at: Long, by: StartedBy) = LoggedPlay(song.ref, at, song.durationMs, true, PlayStart(by, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, song.durationMs))
        suspend fun comes(times: Int, by: StartedBy, others: List<LoggedPlay> = emptyList()): Boolean {
            val library = Library.of(if (others.isEmpty()) kestrel + odile else kestrel + odile + halden, Settings())
            val plays = FakePlayLog((others + List(times) { heard(kestrel[it % 4], now - 2 * day + it * 300_000L, by) }).sortedBy { it.startedAt })
            val picks = Suggestions(plays, { library }, { emptyMap() }, MemorySettings(), null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7), similar = alike).forYou()
            val why = picks.filter { it.song in odile }.also { assertTrue("$times $by", it.isNotEmpty()) }.map { it.reason }.distinct().single()
            return why is Reason.LikeArtist && why.artist == "Kestrel"
        }
        assertEquals("a new phone, 1, 2 and 3 taps", listOf(false, false, true), listOf(1, 2, 3).map { comes(it, StartedBy.PICKED) })
        assertEquals("a new phone, 1, 5 and 6 plays of a list in order", listOf(false, false, true), listOf(1, 5, 6).map { comes(it, StartedBy.AUTO) })
        // 60 taps of the most liked artist over a year: 30 percent of that is 5 taps of this week.
        val year = List(60) { heard(halden[it % 4], now - day - it * 364 * day / 59, StartedBy.PICKED) }
        assertEquals("a year's library, 3, 4 and 5 taps", listOf(false, false, true), listOf(3, 4, 5).map { comes(it, StartedBy.PICKED, year) })
    }

    @Test
    fun `on a new phone one play of an artist does not fill For you with that artist`() = runBlocking {
        val large = Library.of(
            (0 until 101).flatMap { a -> (0 until if (a == 0) 10 else 4).map { n -> song("Music/New $a/Song $n.mp3", title = "New $a $n", artist = "New $a", album = "New $a", genre = "Genre $a", id = 5_000L + a * 10 + n) } },
            Settings(),
        )
        val one = large.songs.first { it.artist == "New 0" }
        val plays = FakePlayLog(listOf(LoggedPlay(one.ref, now - 3_600_000, one.durationMs, true, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, one.durationMs))))
        val service = Suggestions(plays, { large }, { emptyMap() }, MemorySettings(), File(folder.root, "new-phone.json"), clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7))
        val ofIt = List(6) {
            service.forYou().also { assertEquals(FOR_YOU_SONGS, it.size) }.count { it.song.artist == "New 0" }.also { now += day }
        }
        assertTrue("of 20 each day: $ofIt", ofIt.average() <= 3.0)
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

    /** Songs of 35 seconds. */
    private val chimes = List(2) { song("Music/Chimes/Chime $it.mp3", artist = "Chimes", durationMs = 35_000, id = 100L + it, addedAt = 1L) }

    @Test
    fun `a song heard through counts for a new For you, a short one and one that did not count as a play too`() = runBlocking {
        val service = suggestions(library = Library.of(songs + chimes, Settings()))
        val cases = mapOf<String, (LoggedPlay) -> LoggedPlay>(
            "29 of 35 seconds" to { play -> skipped(play, atMs = 29_000).copy(song = chimes[0].ref) },
            "29 of 35 seconds covered" to { play -> skipped(play, atMs = 29_000).copy(song = chimes[0].ref, coveredMs = 29_000) },
            "170 of 200 seconds" to { play -> skipped(play, atMs = 170_000) },
            "170 of 200 seconds covered" to { play -> skipped(play, atMs = 170_000).copy(coveredMs = 170_000) },
        )
        val lists = cases.mapValues { (_, heard) ->
            val first = service.forYou().paths()
            hear(19, change = heard) { 0 }
            val after19 = service.forYou().paths()
            hear(1, change = heard) { 0 }
            listOf(after19 == first, service.forYou().paths() == first)
        }
        assertEquals("the same list after 19 and after 20", cases.mapValues { listOf(true, false) }, lists)
    }

    @Test
    fun `a short song heard through within 30 seconds is one heard for the line said of it`() = runBlocking {
        val then = now - 90 * day
        val list = listOf(Reason.HeardToEnd, Reason.NotSince(then)).mapIndexed { n, why -> """{"path":"${chimes[n].path}","bucket":"FAMILIAR","why":${why.kept()}}""" }
        for (coveredMs in listOf(null, 29_000L)) {
            fun through(n: Int, at: Long) = skipped(play(0, at), atMs = 29_000).copy(song = chimes[n].ref, coveredMs = coveredMs)
            val plays = FakePlayLog(log.plays + List(3) { through(0, now - (3 - it) * 3_600_000L) } + through(1, now - 60_000))
            File(folder.root, "for-you.json").writeText("""{"day":"2026-11-22","said":true,"songs":[${list.joinToString(",")}]}""")
            assertEquals("covered $coveredMs: said still, and not", listOf(Reason.HeardToEnd, null), suggestions(plays = plays, library = Library.of(songs + chimes, Settings())).forYou().map { it.reason })
        }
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
            hear(20, ::skipped) { it % heard }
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
            46 to Reason.HeardToEnd, 47 to Reason.HeardToEnd, 48 to Reason.NewFrom("Artist 0"), 49 to Reason.NewFrom("Artist 1"),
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
            assertEquals("$moment, the player of For you", all, kept.keys.map { it to lists[0].keptReason(weekly = false, songs[it].path, at = null) })
            assertEquals("$moment, the player of the weekly mix", all, kept.keys.map { it to lists[1].keptReason(weekly = true, songs[it].path, at = null) })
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
        log.plays += listOf(play(1, now), play(2, now + 1, by = StartedBy.SUGGESTED), play(3, now + 2, by = StartedBy.SUGGESTED), play(45, now + 4), skip(42), skip(43), skip(48))
        // Left after 40 s: no early skip, and one of 4 plays is not "every time", where one of 13 is.
        log.plays += listOf(46, 47).map { play(it, now + it * 1_000L, end = PlayEnded(PlayEnd.NEXT, 40_000)) }
        now += 50_000
        val since = mapOf(41 to null, 43 to null, 44 to Reason.MoreFrom("Artist 8"), 46 to null, 48 to Reason.MoreFrom("Artist 0"))
        assertSaid("once heard, the taste as before", since)
        now += 120_000
        assertSaid("once heard, the taste new", since)

        log.plays += play(42, now, by = StartedBy.SUGGESTED, end = null)
        now += 120_000
        assertSaid("while song 42 plays, only skipped before", since)
    }

    @Test
    fun `a song played once right after the date its line tells of is no longer said to be unplayed since, however much came later or however soon it was left`() = runBlocking {
        val then = now - 90 * day
        // The newest of all from another app: such a play has no end, and none goes on.
        val imported = LoggedPlay(songs[43].ref, now - 1, 0, true, imported = true)
        // As with "Count a play after" at a tenth: skipped early, and counted.
        val short = play(44, then + 1, end = PlayEnded(PlayEnd.NEXT, 20_000))
        log.plays += listOf(play(41, then), play(41, then + 1), play(42, then + 2), short, imported)
        log.plays.sortBy { it.startedAt }
        val list = mapOf(41 to then, 42 to then + 2, 43 to then, 44 to then).map { (n, at) -> """{"path":"${songs[n].path}","bucket":"REDISCOVER","why":${Reason.NotSince(at).kept()}}""" }
        File(folder.root, "for-you.json").writeText("""{"day":"2026-11-22","said":true,"songs":$list}""")
        assertEquals(listOf(null, Reason.NotSince(then + 2), null, null), suggestions().forYou().map { it.reason })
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
        assertEquals(Reason.Favourite, suggestions().keptReason(weekly = false, songs[3].path, at = null))
    }

    // What the plays say of a song in a list

    private fun telling(name: String, plays: PlayLogStore = log, library: Library = this.library, wait: Long = 30_000, compute: CoroutineDispatcher = Dispatchers.Unconfined, factsOf: suspend (List<LoggedPlay>, Library, ZoneId, Long, Set<String>) -> Map<String, List<Fact>> = ::facts) = Suggestions(
        plays, { library }, { emptyMap() }, settings, File(folder.root, "$name-day.json"), clock = { now }, zone = { amman }, compute = compute, random = Random(7), weeklyFile = File(folder.root, "$name-week.json"),
        factsOf = factsOf, factsWaitMs = wait,
    )

    /** Songs 30 to 34 as today's For you and this week's mix, with [whys]; song 32 kept under its old path. */
    private fun keepLists(name: String, whys: List<Reason?>) {
        val list = whys.mapIndexed { i, why -> """{"path":"${if (i == 2) "${VOLUME}Old/Song 32.mp3" else songs[30 + i].path}","id":${31 + i},"bucket":"REDISCOVER"${why?.let { ""","why":${it.kept()}""" }.orEmpty()}}""" }
        File(folder.root, "$name-day.json").writeText("""{"day":"2026-11-22","said":true,"songs":$list}""")
        File(folder.root, "$name-week.json").writeText("""{"day":"$monday","said":true,"songs":$list}""")
    }

    /** For you's page and the weekly mix's, each song by its number with its fact. */
    private suspend fun Suggestions.told(): List<List<Pair<Int, Fact>>> = listOf(withFacts(weekly = false, forYou()), weekly().made().let { withFacts(weekly = true, it.picks, made = it.made) })
        .map { picks -> picks.orEmpty().mapNotNull { pick -> pick.fact?.let { songs.indexOf(pick.song) to it } } }

    @Test
    fun `the first two songs of a list with something to say have it, one that has both its number alone, and none takes the place of one that went`() = runBlocking {
        val then = now - 90 * day
        val (nine, after) = Fact.Times(9, then) to Fact.After(songs[1].path, 6)
        keepLists("kept", listOf(Reason.NewFrom("Artist 6"), Reason.NotSince(then), Reason.NotSince(then), null, null))
        var say = mapOf(30 to listOf(nine, after), 31 to listOf(after), 32 to listOf(nine, after), 33 to listOf(after), 34 to listOf(nine, after))
        fun service() = telling("kept") { _, _, _, _, of -> say.mapKeys { songs[it.key].path }.filterKeys { it in of } }
        val open = service()
        fun both(vararg said: Pair<Int, Fact>) = List(2) { said.toList() }
        assertEquals(both(31 to after, 32 to nine), open.told())
        assertEquals("the reasons as before", listOf<Reason?>(Reason.NotSince(then), Reason.NotSince(then)), open.withFacts(weekly = false, open.forYou()).orEmpty().filter { it.fact != null }.map { it.reason })

        say = say + mapOf(31 to listOf(nine, after.copy(days = 7)), 32 to listOf(after))
        for (service in listOf(open, service())) assertEquals("one went, the other counted anew", both(31 to after.copy(days = 7)), service.told())

        val file = File(folder.root, "kept-day.json").readText()
        assertEquals("only which it is", listOf("false", "true"), Regex(""""times":(\w+)""").findAll(file).map { it.groupValues[1] }.toList())
        assertEquals("4.7.0 opens it", 5, oldJson.decodeFromString<OldMix>(file).songs.size)
    }

    @Test
    fun `the song it is picked after stands in place of what is said of its artist, its genre or its count, its number only of Not played since, and neither of why it came`() = runBlocking {
        val then = now - 90 * day
        val (nine, after) = Fact.Times(9, then) to Fact.After(songs[1].path, 6)
        val quiet = listOf(null, Reason.NotSince(then))
        val general = listOf(Reason.NewFrom("Artist 6"), Reason.MoreFrom("Artist 6"), Reason.LikedGenre("Genre 1"), Reason.Picked(9, then), Reason.Played(9, then))
        val why = listOf(
            Reason.HeardToEnd, Reason.Favourite, Reason.Friends(2), Reason.Follows(songs[1].path), Reason.Together(true), Reason.LikeArtist("Artist 6", true), Reason.LikeQueue("Artist 6"),
            Reason.SameArtistAs(songs[1].path), Reason.SameGenreAs(songs[1].path), Reason.SoundsLike(songs[1].path), Reason.SameArtist(false), Reason.SameGenre("Genre 1", false), Reason.SameYears,
        )
        suspend fun stands(reason: Reason?, fact: Fact): Boolean {
            keepLists("one", List(5) { null })
            val service = telling("one") { _, _, _, _, _ -> mapOf(songs[30].path to listOf(fact)) }
            return service.withFacts(weekly = false, service.forYou().map { it.copy(reason = reason) }).orEmpty().first().fact == fact
        }
        assertEquals(quiet + general, (quiet + general + why).filter { stands(it, after) })
        assertEquals(quiet, (quiet + general + why).filter { stands(it, nine) })
    }

    @Test
    fun `a list whose songs had nothing to say as it was first shown stays without, one whose plays could not be counted does not`() = runBlocking {
        val then = now - 90 * day
        var say: () -> List<Fact> = { error("no facts") }
        keepLists("kept", List(5) { null })
        val kept = File(folder.root, "kept-day.json").readText()
        val service = telling("kept") { _, _, _, _, of -> say().let { said -> of.associateWith { said } } }
        val none = List(2) { emptyList<Pair<Int, Fact>>() }
        assertEquals("failed", none, service.told())
        assertEquals(kept, File(folder.root, "kept-day.json").readText())

        say = { listOf(Fact.Times(9, then)) }
        assertEquals("counted", List(2) { listOf(30, 31) }, service.told().map { list -> list.map { it.first } })
        keepLists("empty", List(5) { null })
        say = { emptyList() }
        val empty = telling("empty") { _, _, _, _, of -> say().let { said -> of.associateWith { said } } }
        assertEquals("nothing to say", none, empty.told())
        say = { listOf(Fact.Times(9, then)) }
        assertEquals("later neither", none, empty.told())
    }

    @Test
    fun `a list waits a moment for its facts and no longer, however long they are counted, nothing else waits meanwhile, and it has them the next time`() = runBlocking {
        keepLists("kept", List(5) { null })
        val counted = CountDownLatch(1)
        val asked = CountDownLatch(1)
        val service = telling("kept", wait = 5_000, compute = Dispatchers.Default) { _, _, _, _, of ->
            asked.countDown()
            counted.await(60, TimeUnit.SECONDS)
            of.associateWith { listOf(Fact.Times(9, now)) }
        }
        val list = service.forYou()
        val waiting = async(Dispatchers.Default) { service.withFacts(weekly = false, list) }
        assertTrue(withContext(Dispatchers.IO) { asked.await(30, TimeUnit.SECONDS) })
        val meanwhile = withTimeoutOrNull(20_000) { service.forYou() }
        val waited = !waiting.isCompleted
        val got = withTimeoutOrNull(20_000) { waiting.await() ?: "nothing" } ?: "still waiting after 20 s"
        counted.countDown()
        assertEquals("the list asked for meanwhile, still waiting for its facts", list to true, meanwhile to waited)
        assertEquals("nothing", got)
        assertEquals("the next time", 2, service.withFacts(weekly = false, list).orEmpty().count { it.fact != null })
    }

    @Test
    fun `a list on screen keeps its facts while they can't be counted anew, a number until its song is heard, and one without gets none`() = runBlocking {
        val then = now - 90 * day
        val (nine, after) = Fact.Times(9, then) to Fact.After(songs[1].path, 6)
        var say: () -> Map<Int, Fact> = { mapOf(30 to nine, 32 to after) }
        keepLists("kept", List(5) { null })
        val service = telling("kept") { _, _, _, _, _ -> say().map { (n, fact) -> songs[n].path to listOf(fact) }.toMap() }
        // What the page shows, one after the other.
        suspend fun look(shown: List<Pick>?): List<List<Pick>> = ArrayList<List<Pick>>().also { all -> service.showWithFacts(weekly = false, service.forYou(newest = true).picks, shown = shown) { all += it } }
        fun List<Pick>.said() = mapNotNull { pick -> pick.fact?.let { songs.indexOf(pick.song) to it } }.toMap()

        val first = look(null)
        assertEquals("it waits for them at first", listOf(say()), first.map { it.said() })
        say = { mapOf(30 to nine, 32 to after.copy(days = 7)) }
        assertEquals("on screen at once, then counted anew", listOf(mapOf(30 to nine, 32 to after), say()), look(first.last()).map { it.said() })

        say = { error("not now") }
        settings.now.value = Settings(suggestions = SuggestionSettings().never(songs[31].ref, now))
        val held = look(first.last())
        assertEquals("a song held out has left", List(2) { listOf(30, 32, 33, 34) }, held.map { list -> list.map { songs.indexOf(it.song) } })
        assertEquals("the others as they were", List(2) { mapOf(30 to nine, 32 to after) }, held.map { it.said() })
        log.plays += play(30, now - 400_000, end = PlayEnded(PlayEnd.NEXT, 3_000)).copy(counted = false, heardMs = 3_000)
        assertEquals("skipped at once", mapOf(30 to nine, 32 to after), look(held.last()).last().said())
        val before = log.plays.toList()
        for ((how, play) in listOf(
            "heard" to play(30, now - 300_000),
            "still on, and counted" to play(30, now - 300_000, end = null),
            // As with "Count a play after" at a tenth.
            "skipped early, and counted" to play(30, now - 300_000, end = PlayEnded(PlayEnd.NEXT, 20_000)),
        )) {
            log.plays.clear()
            log.plays += before + play + play(32, now - 60_000)
            assertEquals(how, mapOf(32 to after), look(held.last()).last().said())
        }

        say = { mapOf(30 to nine, 32 to after) }
        assertEquals("one without", listOf(emptyMap<Int, Fact>()), look(held.last().map { it.copy(fact = null) }).map { it.said() })
    }

    @Test
    fun `a line that went from a list on screen stays away, no other song gets one, and none is said after another song than before`() = runBlocking {
        val (nine, after) = Fact.Times(9, now - 90 * day) to Fact.After(songs[1].path, 6)
        var say = mapOf(30 to nine, 32 to after)
        keepLists("kept", List(5) { null })
        val service = telling("kept") { _, _, _, _, _ -> say.map { (n, fact) -> songs[n].path to listOf(fact) }.toMap() }
        suspend fun look(shown: List<Pick>?): List<Pick> = ArrayList<List<Pick>>().also { all -> service.showWithFacts(weekly = false, service.forYou(newest = true).picks, shown = shown) { all += it } }.last()
        fun List<Pick>.said() = mapNotNull { pick -> pick.fact?.let { songs.indexOf(pick.song) to it } }.toMap()
        val first = look(null)
        assertEquals(say, first.said())

        say = mapOf(30 to nine)
        val less = look(first)
        assertEquals("one went", say, less.said())
        say = mapOf(30 to nine, 31 to after, 32 to after)
        assertEquals("it is true again", mapOf(30 to nine), look(less).said())
        say = mapOf(30 to nine, 32 to Fact.After(songs[2].path, 7))
        assertEquals("after another song now", mapOf(30 to nine), look(first).said())
        val still = say
        say = say + (31 to after)
        assertEquals("the page opened again", still, look(null).said())
    }

    @Test
    fun `a list whose plays could not be read again is shown without its facts, and has them once they are`() = runBlocking {
        val then = now - 90 * day
        log.plays += List(9) { play(32, then - it * 3 * day) }
        keepLists("kept", listOf(null, null, Reason.NotSince(then), null, null))
        val service = telling("kept")
        val list = service.forYou()
        log.failing = true
        assertNull("the newest plays not read", service.withFacts(weekly = false, list))
        log.failing = false
        service.forYou()
        log.failing = true
        service.changed(null)
        assertNull("nor the whole log after an import", service.withFacts(weekly = false, list))
        assertFalse("\"facts\"" in File(folder.root, "kept-day.json").readText())
        log.failing = false
        assertEquals(listOf(Fact.Times(9, then)), service.withFacts(weekly = false, list).orEmpty().mapNotNull { it.fact })
    }

    @Test
    fun `what was counted for a week's mix marks none made meanwhile`() = runBlocking {
        var next: WeeklyMix? = null
        var meanwhile: suspend () -> Unit = {}
        val service = telling("kept") { _, _, _, _, of ->
            meanwhile()
            of.associateWith { listOf(Fact.After(songs[1].path, 6)) }
        }
        val old = service.weekly().made()
        meanwhile = {
            now += 7 * day
            next = withTimeoutOrNull(5_000) { service.weekly() }
        }
        service.withFacts(weekly = true, old.picks, made = old.made)
        assertEquals("the next mix, asked for while the plays are counted", old.next, (next as? WeeklyMix.Made)?.made)
        assertFalse("the new mix is marked", "\"facts\"" in File(folder.root, "kept-week.json").readText())
        meanwhile = {}
        val new = service.weekly().made()
        assertEquals("its own", 2, service.withFacts(weekly = true, new.picks, made = new.made).orEmpty().count { it.fact != null })
    }

    @Test
    fun `a For you in sight keeps its facts once another is made, and one no page showed in time gets none`() = runBlocking {
        log.plays += (30 until 45).flatMap { n -> List(3) { play(n, now - (90 + n + it) * day) } }
        log.plays.sortBy { it.startedAt }
        val service = telling("kept") { _, _, _, at, of -> of.associateWith { listOf(Fact.Times(9, at)) } }
        val first = service.forYou()
        val shown = service.withFacts(weekly = false, first, first.at).orEmpty()
        assertEquals(2, shown.count { it.fact != null })
        now += day
        val second = service.forYou()
        now += day
        service.forYou()
        assertEquals("the first", shown.map { it.song to (it.fact != null) }, service.withFacts(weekly = false, first, first.at).orEmpty().map { it.song to (it.fact != null) })
        assertEquals("the second", second.picks, service.withFacts(weekly = false, second, second.at))
    }

    @Test
    fun `the number in a list is the plays' own right after an import and its Undo`() = runBlocking {
        val then = now - 90 * day
        val own = FakePlayLog((log.plays + List(9) { play(32, then - it * 3 * day) }).sortedBy { it.startedAt })
        lateinit var service: Suggestions
        val watched = WatchedPlayLog(own) { service.changed(it) }
        keepLists("kept", listOf(null, null, Reason.NotSince(then), null, null))
        service = telling("kept", watched)
        val from = List(5) { LoggedPlay(songs[32].ref, then - 40 * day + it, 0, true, imported = true) }
        fun times(n: Int) = List(2) { listOf(32 to Fact.Times(n, then)) }
        assertEquals(times(9), service.told())
        watched.putAll(from)
        assertEquals("imported", times(14), service.told())
        watched.removeAll(from)
        assertEquals("taken back", times(9), service.told())
    }

    @Test
    fun `a song heard since its list was read has no number any more, and the log is read whole once for both`() = runBlocking {
        val then = now - 90 * day
        log.plays += List(9) { play(32, then - it * 3 * day) }
        keepLists("kept", listOf(null, null, Reason.NotSince(then), null, null))
        val counting = CountingLog(log)
        val service = telling("kept", counting)
        val list = service.forYou()
        suspend fun said() = service.withFacts(weekly = false, list).orEmpty().mapNotNull { it.fact }
        assertEquals(listOf(Fact.Times(9, then)), said())
        log.plays += play(32, now - 240_000)
        assertEquals(emptyList<Fact>(), said())
        assertEquals("the whole log", 1, counting.whole)
    }

    @Test
    fun `the lists and what is kept of them are the same with facts and without, with 300 songs and with 1,500`() = runBlocking {
        for (size in listOf(300, 1_500)) {
            val songs = List(size) { n -> song("Music/Big ${n % (size / 10)}/Song $n.mp3", title = "Big $n", artist = "Big ${n % (size / 10)}", album = "Big ${n % (size / 10)}", genre = "Genre ${n % 7}", id = 10_000L + n, addedAt = 1L) }
            val library = Library.of(songs, Settings())
            val dice = Random(size)
            // Twelve songs an evening, for 40 days of the same 60.
            fun evening(ago: Int): List<LoggedPlay> = List(12) { n ->
                val song = songs[((400 - ago) / 40 * 60 + dice.nextInt(60)) % size]
                val skipped = dice.nextInt(5) == 0
                val at = now - ago * day - 6 * 3_600_000 + n * 201_000L
                LoggedPlay(song.ref, at, if (skipped) 20_000 else song.durationMs, !skipped, PlayStart(StartedBy.entries[dice.nextInt(3)], SourceKind.SONGS, false, null), 180, PlayEnded(if (skipped) PlayEnd.NEXT else PlayEnd.FINISHED, if (skipped) 20_000 else song.durationMs))
            }
            val log = FakePlayLog((400 downTo 1).flatMap(::evening))
            val without = telling("without$size", log, library) { _, _, _, _, _ -> error("without") }
            val with = telling("with$size", log, library)
            var facts = 0
            repeat(15) { turn ->
                val lists = listOf(without, with).map { service ->
                    val (today, week) = service.forYou() to service.weekly().made()
                    val shown = (service.withFacts(weekly = false, today, today.at) ?: today) + (service.withFacts(weekly = true, week.picks, made = week.made) ?: week.picks)
                    if (service === with) facts += shown.count { it.fact != null }
                    shown.map { it.copy(fact = null) }.toString() + today + week
                }
                assertEquals("$size songs, day $turn", lists[0], lists[1])
                for (list in listOf("day", "week")) {
                    val (plain, told) = listOf("without", "with").map { File(folder.root, "$it$size-$list.json").readText() }
                    assertEquals("$size songs, day $turn, the $list's file", plain, told.replace(Regex(""","(times|facts)":(true|false)"""), ""))
                }
                now += day
                log.plays += evening(0)
            }
            assertTrue("$size songs, $facts facts", facts >= 15)
        }
    }

    @Test
    fun `every pick is the same with Insights' From your plays, without it and with it ended`() = runBlocking {
        val dice = Random(471)
        // Eight songs an evening for half a year, of 20 for some weeks and then of others: some once loved and then quiet, some picked after the same one.
        fun evening(ago: Int): List<LoggedPlay> = List(8) { n -> play((ago / 60 * 20 + if (n < 2) n else dice.nextInt(20)) % 60, now - ago * day - 6 * 3_600_000 + n * 201_000L) }
        val before = (180 downTo 1).flatMap(::evening)
        // A log each, so one the card wrote to would differ.
        val logs = listOf("with", "without", "ended").associateWith { FakePlayLog(before) }
        val shown = Settings()
        val ended = shown.copy(suggestions = shown.suggestions.copy(fromPlaysCard = false))
        val services = listOf("with" to shown, "without" to shown, "ended" to ended).associate { (name, its) ->
            name to Suggestions(logs.getValue(name), { library }, { emptyMap() }, MemorySettings(its), File(folder.root, "$name-day.json"), clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7), weeklyFile = File(folder.root, "$name-week.json"))
        }
        var said = 0
        repeat(20) { turn ->
            val picks = services.map { (name, service) ->
                // As Insights asks before each list.
                if (name == "with") said += PlayStats(logs.getValue(name), { library }, Dispatchers.Unconfined, fromPlays = FromPlaysLooks(File(folder.root, "from-plays.json"))).fromPlays(now, amman).size
                val lists = listOf(service.forYou(), service.weekly(), service.autoplay(songs.take(3), songs.take(3).mapTo(HashSet()) { it.path }), service.moreLike(Seed.OfSong(songs[turn]), Basis.entries.toSet()).picks)
                lists.toString() + listOf("day", "week").map { File(folder.root, "$name-$it.json").readText() }
            }
            assertEquals("day $turn, without", picks[1], picks[0])
            assertEquals("day $turn, ended", picks[1], picks[2])
            now += day
            val evening = evening(0)
            logs.values.forEach { it.plays += evening }
        }
        assertTrue("$said rows", said >= 15)
    }

    // The cache

    @Test
    fun `many plays written at once are read at the next ask, once for them all, and no list is made anew`() = runBlocking {
        val counting = CountingLog(log)
        lateinit var service: Suggestions
        val watched = WatchedPlayLog(counting) { service.changed(it) }
        service = suggestions(plays = watched)
        suspend fun lists() = listOf(service.forYou(), service.weekly().made().picks).map { list -> list.map { it.song } }
        fun brought(taste: Taste?) = (50..52).map { taste!!.songs[songs[it].path]?.counted }
        val before = lists()
        watched.put(play(41, now - 60_000))
        lists()
        assertEquals("one play alone", 1, counting.whole)

        val imports = (50..52).map { n -> List(4) { LoggedPlay(songs[n].ref, now - (100 + it) * day, 0, true, imported = true) } }
        imports.forEach { watched.putAll(it) }
        assertEquals("nobody asked", 1, counting.whole)
        assertEquals(before, lists())
        assertEquals("imported", listOf(4, 4, 4), brought(service.taste()))
        assertEquals("one read for the three", 2, counting.whole)

        watched.removeAll(imports.flatten())
        log.failing = true
        assertEquals("the log not to be read just now", before, lists())
        log.failing = false
        assertEquals("taken back", listOf(null, null, null), brought(service.taste()))
        val whole = counting.whole
        lists()
        assertEquals("read once it could be", whole, counting.whole)
    }

    @Test
    fun `what is asked for first after many plays were written at once, or taken back, goes by the plays there are now`() = runBlocking {
        val book = queueOf(*IntArray(12) { it }).cycleShuffle(Random(1)).cycleShuffle(Random(1))
        suspend fun ask(service: Suggestions, what: String): Any? = when (what) {
            "Weekly mix" -> service.weekly()
            "More like this" -> service.moreLike(Seed.OfSong(songs[0]), Basis.entries.toSet()).picks
            else -> service.feed(book.current!!, Repeat.OFF, autoplay = false).map { it.songs }
        }
        val plays = log.plays.toList()
        for (what in listOf("Weekly mix", "More like this", "Smart shuffle")) for (back in listOf(false, true)) {
            val own = FakePlayLog(if (back) plays else emptyList())
            val before = ask(suggestions(file = null, plays = own), what)
            lateinit var service: Suggestions
            val watched = WatchedPlayLog(own) { service.changed(it) }
            service = suggestions(file = null, plays = watched)
            assertEquals("$what, set-up", back, service.taste()!!.songs.values.any { it.counted > 0 })
            if (back) watched.removeAll(plays) else watched.putAll(plays)
            val anew = ask(suggestions(file = null, plays = own), what)
            assertNotEquals("$what, set-up", before, anew)
            assertEquals("$what, ${if (back) "taken back" else "imported"}, as KJB started anew has it", anew, ask(service, what))
        }
    }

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
    fun `the last 50 plays are those up to now, whatever was logged while the clock was ahead`() = runBlocking {
        fun paths(songs: List<Song>) = songs.map { it.path }.toSet()
        val log = FakePlayLog(played(wide.songs.take(55).map { Evening(it) }))
        val service = wideService(log)
        now += 3 * day
        val right = now
        assertEquals(paths(wide.songs.subList(5, 55)), service.taste()!!.recentPaths)
        now += 2 * day
        log.plays += played(wide.songs.subList(60, 120).map { Evening(it) })
        assertEquals("while it runs ahead", paths(wide.songs.subList(60, 120)), service.taste()!!.recentPaths)
        now = right + 600_000
        assertEquals("right again", paths(wide.songs.subList(5, 55)), service.taste()!!.recentPaths)
        log.plays += played(kept(1))
        now += 120_000
        assertEquals("a song heard since", paths(wide.songs.subList(6, 55) + wideSong(1, 0)), service.taste()!!.recentPaths)
    }

    @Test
    fun `the whole log is read again a day after the clock is right, however far ahead it ran`() = runBlocking {
        val log = FakePlayLog(played(kept(0)))
        val service = wideService(log)
        val right = now
        now += 30 * day
        service.taste()
        now = right + 60_000
        service.taste()
        // A play from long ago comes in, as an import brings it.
        log.plays += played(kept(1)).map { it.copy(startedAt = it.startedAt - 90 * day) }
        now += day + 60_000
        assertEquals(1, service.taste()!!.songs[wideSong(1, 0).path]?.counted)
    }

    @Test
    fun `plays logged since suggestions were last asked for are all read, however long ago that is within the day`() = runBlocking {
        val log = FakePlayLog(played(kept(0)))
        val service = wideService(log)
        service.taste()
        now += 3_600_000
        log.plays += played(kept(1))
        now += 9 * 3_600_000L
        assertEquals(1, service.taste()!!.songs[wideSong(1, 0).path]?.counted)
    }

    @Test
    fun `plays logged since suggestions were last asked for are all read also while one dated ahead is in the log`() = runBlocking {
        val log = FakePlayLog(played(kept(0)) + played(kept(2)).map { it.copy(startedAt = it.startedAt + 30 * day) })
        val service = wideService(log)
        service.taste()
        for (n in 0..1) {
            now += 3_600_000
            log.plays += played(kept(1, n))
            now += 9 * 3_600_000L
            assertEquals("after ask ${n + 1}", 1, service.taste()!!.songs[wideSong(1, n).path]?.counted)
        }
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

    /** [n] songs by [few] artists in turn, an album each. */
    private fun byFew(few: Int, n: Int) =
        List(n) { song("Music/Few ${it % few}/Song $it.mp3", title = "Song $it", artist = "Few ${it % few}", album = "Album ${it % few}", id = it + 1L, addedAt = 1L) }

    private fun suggesting(songs: List<Song>, plays: List<LoggedPlay> = emptyList()): Suggestions {
        val library = Library.of(songs, Settings())
        return Suggestions(FakePlayLog(plays), { library }, { emptyMap() }, MemorySettings(), null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7))
    }

    @Test
    fun `Autoplay brings batch after batch with one, two or three artists too, each artist as far back as can be`() = runBlocking {
        val batches = (1..3).associateWith { few ->
            val made = byFew(few, 48)
            val service = suggesting(made)
            var book = QueueBook().play(listOf(made[0].ref), 0, source, now).book
            val sizes = List(2) {
                book = book.jump(book.currentId!!, book.current!!.items.lastIndex, now).book
                val feeds = service.feed(book.current!!, Repeat.OFF, autoplay = true)
                book = feeds.fold(book) { fed, feed -> fed.suggest(feed.queueId, feed.songs, feed.by) }
                feeds.sumOf { it.songs.size }
            }
            val artists = book.current!!.items.map { item -> made.first { it.path == item.song.path }.artist }
            assertTrue("$few artists: $artists", artists.windowed(few).all { it.distinct().size == few })
            sizes
        }
        assertEquals((1..3).associateWith { List(2) { AUTOPLAY_SONGS } }, batches)
    }

    @Test
    fun `with one artist too Autoplay brings back only the songs heard longest ago of the last 24 hours`() = runBlocking {
        val made = byFew(1, 30)
        val today = made.subList(1, 13).mapIndexed { i, song ->
            LoggedPlay(song.ref, now - 3 * 3_600_000 + i * 240_000L, song.durationMs, true, PlayStart(StartedBy.AUTO, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, song.durationMs))
        }
        val feeds = suggesting(made, today).feed(QueueBook().play(listOf(made[0].ref), 0, source, now).book.current!!, Repeat.OFF, autoplay = true)
        // 17 not played today, and 3 of the 12 played: never the queue's own.
        assertEquals((made.drop(13) + made.subList(1, 4)).map { it.path }.sorted(), feeds.flatMap { feed -> feed.songs.map { it.second.path } }.sorted())
    }

    @Test
    fun `how suggestions went moves no surface's mix, it stays where the setting puts it`() = runBlocking {
        val wide = (0 until 60).flatMap { a -> (0 until 7).map { n -> song("Music/Wide $a/Song $n.mp3", title = "Wide $a $n", artist = "Wide $a", album = "Wide $a", genre = "Genre ${a % 3}", id = 1_000L + a * 7 + n) } }
        val shelf = Library.of(wide, Settings())
        fun heard(song: Song, at: Long, by: StartedBy = StartedBy.AUTO, good: Boolean = true) = LoggedPlay(
            song.ref, at, if (good) song.durationMs else 3_000, good, PlayStart(by, SourceKind.SONGS, false, null), 180, PlayEnded(if (good) PlayEnd.FINISHED else PlayEnd.NEXT, if (good) song.durationMs else 3_000),
        )
        // Of each artist one song loved now and one long ago, the others new.
        val before = (0 until 60).flatMap { a ->
            List(3) { heard(wide[a * 7], now - (12 + it * 5) * day - a * 240_000L) } + List(5) { heard(wide[a * 7 + 1 + a % 2], now - (200 + it * 4) * day - a * 240_000L) }
        }
        // One genre in the queue, so two thirds of the songs are not close to it.
        val wides = QueueBook().play((0 until 12).map { wide[it * 21 + 6].ref }, 0, source, now).book
        val found = wide.associateBy { it.ref }

        // By setting and surface, once 120 new songs came: how many of each kind, how many say what they share with the song that leads and how many are quiet, how many mixed in, or the mix.
        suspend fun surfaces(by: StartedBy, good: Boolean): Map<String, Any> = Adventure.entries.flatMap { adventure ->
            settings.now.value = Settings(suggestions = SuggestionSettings(adventure = adventure))
            val plays = FakePlayLog(before + (0 until 120).map { n -> heard(wide[(n % 60) * 7 + 3 + n / 60], now - 5 * day - n * 240_000L, by, good) })
            val service = Suggestions(plays, { shelf }, { emptyMap() }, settings, null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7))
            val last = QueueBook().play(listOf(wide[6].ref), 0, source, now).book.current!!
            val fed = service.feed(last, Repeat.OFF, autoplay = true).single().songs.map { found.getValue(it.second) }
            // Asked before the other queue's songs, of which reasons are kept too.
            val close = fed.count { service.queueReason(last.id, it.path) in listOf(Reason.SameArtistAs(wide[6].path), Reason.SameGenreAs(wide[6].path)) }
            // A part of a place is drawn there, so the share shows over many.
            val smart = wides.cycleShuffle(Random(1)).cycleShuffle(Random(1)).current!!
            val mixed = List(40) { service.feed(smart, Repeat.OFF, autoplay = false).single().songs.map { service.queueReason(smart.id, found.getValue(it.second).path) } }
            // By what they say: some that are not picked as close are of the genre too.
            assertEquals("$adventure, $by, $good: Smart shuffle's close ones", closeShare(adventure), mixed.flatten().run { count { it is Reason.SameArtistAs || it is Reason.SameGenreAs } / size.toDouble() }, 0.07)
            listOf(
                "For you" to service.forYou().groupingBy { it.bucket }.eachCount(),
                "the weekly mix" to service.weekly().made().picks.groupingBy { it.bucket }.eachCount(),
                "Autoplay" to (close to fed.count { song -> wide.indexOf(song).let { it % 7 == 1 + it / 7 % 2 } }),
                "Smart shuffle" to mixed.first().size,
                "the mix" to service.mix(),
            ).map { (surface, gave) -> "$adventure, $surface" to gave }
        }.toMap()

        val still = surfaces(StartedBy.AUTO, good = true)
        assertEquals(Adventure.entries.map(::startOf), Adventure.entries.map { still["$it, the mix"] })
        assertEquals(listOf(18 to 3, 15 to 3, 10 to 4), Adventure.entries.map { still["$it, Autoplay"] })
        assertEquals("heard to the end", still, surfaces(StartedBy.SUGGESTED, good = true))
        assertEquals("skipped at once", still, surfaces(StartedBy.SUGGESTED, good = false))
    }

    /** Smart shuffle's and Autoplay's songs picked in one go, 40 times, for a queue of [own] whose last song was added to it, with [others] on the phone: what was picked, and the queue with it. */
    private suspend fun pickedTogether(own: List<Song>, others: List<Song>): List<Pair<List<Feed>, List<QueueItem>>> {
        val service = suggesting(own + others)
        val book = QueueBook().play(own.dropLast(1).map { it.ref }, 0, source, now).book.cycleShuffle(Random(1)).cycleShuffle(Random(1))
            .let { it.addTo(it.currentId!!, listOf(own.last().ref))!!.book }
        return List(40) {
            val feeds = service.feed(book.current!!, Repeat.OFF, autoplay = true, ended = true)
            feeds to feeds.fold(book) { fed, feed -> fed.suggest(feed.queueId, feed.songs, feed.by) }.current!!.items
        }
    }

    @Test
    fun `on a phone with few songs Smart shuffle and Autoplay picked in one go bring no song twice, and Autoplay its whole batch`() = runBlocking {
        val made = List(31) { song("Music/Lone $it.mp3", artist = "Lone $it", id = it + 1L, addedAt = 1L) }
        pickedTogether(made.take(7), made.drop(7)).forEach { (feeds, items) ->
            val (mixed, after) = listOf(Suggested.SMART_SHUFFLE, Suggested.AUTOPLAY).map { by -> feeds.single { it.by == by }.songs.map { it.second.path } }
            assertTrue("set-up: Smart shuffle's songs come", mixed.isNotEmpty())
            assertEquals("in both", emptySet<String>(), mixed.toSet().intersect(after.toSet()))
            assertEquals(AUTOPLAY_SONGS, after.size)
            assertEquals("all go in", mapOf(null to 7, Suggested.SMART_SHUFFLE to mixed.size, Suggested.AUTOPLAY to AUTOPLAY_SONGS), items.groupingBy { it.suggested }.eachCount())
        }
    }

    @Test
    fun `Autoplay keeps as far from the artists and albums of Smart shuffle's songs picked with it as from the queue's own`() = runBlocking {
        fun taped(path: String, artist: String, id: Int, tape: Boolean) =
            song(path, artist = artist, album = if (tape) "Tape" else null, albumArtist = if (tape) "Various" else null, id = id + 1L, addedAt = 1L)
        val own = List(7) { taped("Music/Own $it.mp3", "Own $it", it, tape = it == 6) }
        val others = List(60) { taped("Music/Few $it.mp3", "Few ${it % 6}", 100 + it, tape = it / 6 % 2 == 0) }
        val byPath = (own + others).associateBy { it.path }
        val orders = pickedTogether(own, others).map { (_, items) -> items.map { byPath.getValue(it.song.path) } }
        assertTrue("set-up: a song of the last one's album comes right before it", orders.any { songs -> songs[songs.indexOf(own.last()) - 1].album == "Tape" })
        orders.forEach { songs ->
            assertEquals("an artist again within 3 songs", emptyList<List<String?>>(), songs.map { it.artist }.windowed(4).filter { it.distinct().size < 4 })
            assertEquals("three of an album in a row", emptyList<List<String?>>(), songs.map { it.album }.windowed(3).filter { run -> run.all { it == "Tape" } })
        }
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

    // What was shown: For you and the weekly mix alone

    private val bell = song("Music/Shown/Brass Bell.mp3", title = "Brass Bell", artist = "Kestrel", id = 901, addedAt = 1L)
    private val moss = song("Music/Shown/Paper Moss.mp3", title = "Paper Moss", artist = "Halden", id = 902, addedAt = 1L)
    private val often = song("Music/Shown/Ember Road.mp3", title = "Ember Road", artist = "Odile Marsh", id = 903, addedAt = 1L)

    /** How often Brass Bell comes before Paper Moss, its equal in all but the [looks] at it and [plays], of 3,000 lists each made anew by [list]. */
    private suspend fun bellFirst(looks: List<Look>, plays: List<LoggedPlay> = emptyList(), list: suspend (Suggestions) -> List<String>): Double {
        val small = Library.of(listOf(bell, moss, often), Settings())
        val heard = { song: Song, at: Long -> LoggedPlay(song.ref, at, song.durationMs, true, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, song.durationMs)) }
        val log = FakePlayLog(((0 until 60).map { heard(often, now - 40 * day + it * 3_600_000) } + plays).sortedBy { it.startedAt }).also { it.looks += looks }
        val random = Random(11)
        return (1..3_000).count {
            val order = list(Suggestions(log, { small }, { emptyMap() }, settings, null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = random))
            assertEquals(setOf(bell.path, moss.path), order.filter { it != often.path }.toSet())
            order.first { it != often.path } == bell.path
        } / 3_000.0
    }

    private fun looks(vararg daysAgo: Int, list: String = "for_you") = daysAgo.map { Look(dayOf(now - it * day, null, amman).toKotlinLocalDate(), list, setOf(bell.path)) }

    @Test
    fun `a song that stood in a list looked at and was not played comes a little less, in For you and the weekly mix alone`() = runBlocking {
        val forYou: suspend (Suggestions) -> List<String> = { it.forYou().paths() }
        val weekly: suspend (Suggestions) -> List<String> = { (it.weekly() as WeeklyMix.Made).picks.paths() }
        // Of two alike the one that keeps a share s comes first s times in 1 + s.
        val (even, once, least) = listOf(1.0, 0.7, 0.5).map { it / (1 + it) }
        val said = { what: String, expected: Double, was: Double -> assertEquals(what, expected, was, 0.03) }
        said("never shown", even, bellFirst(emptyList(), list = forYou))
        said("shown yesterday", once, bellFirst(looks(1), list = forYou))
        said("shown yesterday, the weekly mix", once, bellFirst(looks(1), list = weekly))
        said("shown in the weekly mix", once, bellFirst(looks(1, list = "weekly_mix"), list = forYou))
        said("in both lists on one day", once, bellFirst(looks(1) + looks(1, list = "weekly_mix"), list = forYou))
        said("on two days", least, bellFirst(looks(1, 2), list = forYou))
        said("on ten days", least, bellFirst(looks(*IntArray(10) { it + 1 }), list = forYou))
        said("the first of 14 days", once, bellFirst(looks(13), list = forYou))
        said("a day before those", even, bellFirst(looks(14), list = forYou))
        // Both played once at the same time, so they stay alike.
        val both = { ago: Int, source: SourceKind ->
            listOf(bell, moss).map { LoggedPlay(it.ref, now - ago * day, it.durationMs, true, PlayStart(StartedBy.PICKED, source, false, null), 180, PlayEnded(PlayEnd.FINISHED, it.durationMs)) } +
                (0 until 60).map { LoggedPlay(often.ref, now - ago * day + (it + 1) * 600_000, often.durationMs, true, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, often.durationMs)) }
        }
        said("played since it was shown", even, bellFirst(looks(10), both(5, SourceKind.SONGS), forYou))
        said("played before it was shown", once, bellFirst(looks(5), both(10, SourceKind.SONGS), forYou))
        said("played since, but others chose it", once, bellFirst(looks(10), both(5, SourceKind.CAMP), forYou))
    }

    @Test
    fun `a new For you during the day brings fewer of the songs the one before showed and nobody played`() = runBlocking {
        val fresh = List(40) { n -> song("Music/Fresh $n/Song.mp3", title = "Fresh $n", artist = "Fresh $n", id = 950L + n, addedAt = 1L) }
        val small = Library.of(fresh + often, Settings())
        val heard = { at: Long -> LoggedPlay(often.ref, at, often.durationMs, true, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, often.durationMs)) }
        val random = Random(11)
        val start = now
        /** How many of the first list's 20 songs, out of 40 alike, are in the one made 20 plays later. */
        suspend fun again(looked: Boolean): Double = List(500) {
            now = start
            val log = FakePlayLog((0 until 60).map { heard(now - 40 * day + it * 3_600_000) })
            val service = Suggestions(log, { small }, { emptyMap() }, settings, null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = random)
            val first = service.forYou()
            if (looked) service.looked(weekly = false, first)
            log.plays += (1..20).map { heard(now + it * 60_000L) }
            now += 21 * 60_000L
            val next = service.forYou()
            assertEquals(listOf(20, 20), listOf(first, next).map { it.size })
            next.count { it.song.path in first.paths() }
        }.average()
        assertEquals("nobody looked at the first", 10.0, again(looked = false), 0.3)
        // Of 40 songs the 20 that keep 0.7 of their weight get 8.8 of 20 places.
        assertEquals("somebody did", 8.8, again(looked = true), 0.3)
    }

    @Test
    fun `a look kept while the phone's clock was ahead counts for nothing once the clock is back`() = runBlocking {
        val library = Library.of(listOf(bell, moss, often), Settings())
        val log = FakePlayLog()
        val ahead = Suggestions(log, { library }, { emptyMap() }, settings, null, clock = { now + 3 * day }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7))
        ahead.looked(weekly = false, ahead.forYou().filter { it.song.path == bell.path })
        assertEquals("set-up", listOf(setOf(bell.path)), log.looks.map { it.songs })
        assertEquals("today's own look counts", 0.7 / 1.7, bellFirst(looks(0), list = { it.forYou().paths() }), 0.03)
        assertEquals("For you", 0.5, bellFirst(log.looks, list = { it.forYou().paths() }), 0.03)
        assertEquals("the weekly mix", 0.5, bellFirst(log.looks, list = { (it.weekly() as WeeklyMix.Made).picks.paths() }), 0.03)
    }

    @Test
    fun `Autoplay and Smart shuffle pick the same whatever was looked at`() = runBlocking {
        val seen = FakePlayLog(log.plays).also { it.looks += (1..13).map { ago -> Look(dayOf(now - ago * day, null, amman).toKotlinLocalDate(), "for_you", songs.filterIndexed { n, _ -> n % 2 == 0 }.mapTo(HashSet()) { it.path }) } }
        val smart = QueueBook().play((1..12).map { songs[it].ref }, 0, source, now).book.cycleShuffle(Random(7)).cycleShuffle(Random(7)).current!!
        assertEquals("set-up", ShuffleStep.SMART, smart.shuffleStep)
        for (queue in listOf(queueOf(1, 2, 3, start = 2).current!!, smart)) {
            val (plain, shown) = listOf(log, seen).map { suggestions(file = null, plays = it).feed(queue, Repeat.OFF, autoplay = true).single() }
            assertTrue(plain.songs.isNotEmpty())
            assertEquals(plain, shown)
        }
        assertNotEquals("set-up: For you does look", suggestions(file = null).forYou().paths(), suggestions(file = null, plays = seen).forYou().paths())
    }

    @Test
    fun `looks that cannot be read change nothing but that`() = runBlocking {
        val unread = object : PlayLogStore by log {
            override suspend fun looks(from: kotlinx.datetime.LocalDate): List<Look>? = error("not read")
        }
        // Looked at on 5 days, and played on none of them.
        fun picks(plays: PlayLogStore) = runBlocking { suggestions(file = null, plays = plays).forYou().map { it.song.path to it.reason } }
        val without = picks(log)
        assertEquals(20, without.size)
        val looked = object : PlayLogStore by log {
            override suspend fun looks(from: kotlinx.datetime.LocalDate): List<Look> = List(5) { Look(dayOf(now - it * day, null, amman).toKotlinLocalDate(), "for_you", without.take(10).mapTo(HashSet()) { (path) -> path }) }
        }
        assertNotEquals("set-up: looks count", without, picks(looked))
        assertEquals("none could be read", without, picks(unread))
        assertEquals("the log has none to give", without, picks(object : PlayLogStore by log {
            override suspend fun looks(from: kotlinx.datetime.LocalDate): List<Look>? = null
        }))
    }

    @Test
    fun `For you and the weekly mix have at most 2 songs an artist in any 20, but the setting's kinds and a full list come first`() = runBlocking {
        /** [artists] with 12 songs each, all played as often, and [others] never played, each by its own artist. */
        fun phone(artists: Int, others: Int): Pair<Library, FakePlayLog> {
            val loved = (0 until artists * 12).map { n -> song("Music/Loved ${n % artists}/Song $n.mp3", title = "Song $n", artist = "Loved ${n % artists}", album = "Album $n", id = n + 1L, addedAt = 1L) }
            val new = (0 until others).map { n -> song("Music/New $n/Song.mp3", title = "New $n", artist = "New $n", album = "New $n", id = 5_000L + n, addedAt = 1L) }
            val plays = loved.flatMapIndexed { n, song -> listOf(3, 9).map { LoggedPlay(song.ref, now - it * day + n * 60_000, song.durationMs, true, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, song.durationMs)) } }
            return Library.of(loved + new, Settings()) to FakePlayLog(plays.sortedBy { it.startedAt })
        }
        val lists = { (library, log): Pair<Library, FakePlayLog>, seed: Int ->
            runBlocking {
                val service = Suggestions(log, { library }, { emptyMap() }, settings, null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(seed))
                mapOf("For you" to service.forYou().map { it.song.artist }, "the weekly mix" to (service.weekly() as WeeklyMix.Made).picks.map { it.song.artist })
            }
        }
        val most = { artists: List<String?> -> artists.windowed(20, partialWindows = true).maxOf { some -> some.groupingBy { it }.eachCount().values.max() } }
        for (seed in 1..20) {
            lists(phone(artists = 12, others = 40), seed).forEach { (name, artists) ->
                assertEquals(name, if (name == "For you") 20 else 30, artists.size)
                assertTrue("$name, seed $seed: $artists", most(artists) <= 2)
            }
        }
        // 96 songs of each kind by as many artists, by 12 or by 4: as many of each kind every time.
        fun kinds(artists: Int, seed: Int): List<Map<Bucket, Int>> = runBlocking {
            fun songs(kind: String, id: Long) = (0 until 96).map { n -> song("Music/$kind $n/Song.mp3", title = "$kind $n", artist = "$kind by ${n % artists}", album = "$kind $n", id = id + n, addedAt = 1L) }
            fun heard(song: Song, at: Long) = LoggedPlay(song.ref, at, song.durationMs, true, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, song.durationMs))
            val (loved, quiet, new) = listOf("Loved" to 1L, "Quiet" to 1_000L, "New" to 2_000L).map { (kind, id) -> songs(kind, id) }
            // The first artist far ahead of the others; all in the week before the mix was made, so that week was no quiet one.
            val plays = loved.flatMapIndexed { n, song -> List(if (n % artists == 0) 6 else 2) { heard(song, now - (it + 8) * day + n * 60_000) } } + quiet.flatMapIndexed { n, song -> List(3) { heard(song, now - (it + 200) * day + n * 60_000) } }
            val service = Suggestions(FakePlayLog(plays.sortedBy { it.startedAt }), { Library.of(loved + quiet + new, Settings()) }, { emptyMap() }, settings, null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(seed))
            listOf(service.forYou(), (service.weekly() as WeeklyMix.Made).picks).map { picks ->
                if (artists >= 12) assertTrue("$artists artists, seed $seed", most(picks.map { it.song.artist }) <= 2)
                picks.groupingBy { it.bucket }.eachCount()
            }
        }
        val shares = mapOf(
            Adventure.FAMILIAR to listOf(listOf(16, 3, 1), listOf(15, 10, 5)),
            Adventure.MIX to listOf(listOf(14, 3, 3), listOf(14, 8, 8)),
            Adventure.DISCOVER to listOf(listOf(10, 4, 6), listOf(15, 6, 9)),
        )
        for ((adventure, wanted) in shares) {
            settings.now.value = Settings(suggestions = SuggestionSettings(adventure = adventure))
            for (seed in 1..20) for (artists in listOf(96, 12, 4)) {
                assertEquals("$adventure, seed $seed, $artists artists", wanted.map { Bucket.entries.zip(it).toMap() }, kinds(artists, seed))
            }
        }
        settings.now.value = Settings()
        // Nine artists in all: 2 of each while 3 songs can stand between them, then more of them rather than a short list.
        lists(phone(artists = 9, others = 0), 1).forEach { (name, artists) ->
            assertEquals(name, if (name == "For you") 20 else 30, artists.size)
            assertEquals(name, 2, artists.take(15).groupingBy { it }.eachCount().values.max())
        }
        /** Artists with so many [songs] each, none heard yet, and one song played 50 times lately: it comes only where they are too few. */
        fun few(songs: List<Int>, album: String? = null): Pair<Library, FakePlayLog> {
            val new = songs.flatMapIndexed { by, count -> List(count) { n -> song("Music/Few $by/Song $n.mp3", title = "Few $by $n", artist = "Few $by", album = album ?: "Few $by $n", id = by * 100L + n + 1, addedAt = 1L) } }
            val often = song("Music/Often/Song.mp3", title = "Often", artist = "Often", id = 9_000L, addedAt = 1L)
            val plays = List(50) { LoggedPlay(often.ref, now - 8 * day + it * 60_000, often.durationMs, true, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, often.durationMs)) }
            return Library.of(new + often, Settings()) to FakePlayLog(plays)
        }
        // Five artists, two of them with few songs: still 3 songs between two of one.
        for (seed in 1..20) {
            val artists = lists(few(listOf(7, 7, 7, 3, 3)), seed).getValue("For you")
            assertEquals("five artists, seed $seed", 20, artists.size)
            assertTrue("five artists, seed $seed: $artists", artists.windowed(4).all { it.distinct().size == 4 })
        }
        // One artist with most of the music: no more of theirs than of the others.
        lists(few(List(20) { 2 } + 200), 1).forEach { (name, artists) ->
            assertEquals(name, if (name == "For you") 20 else 30, artists.size)
            assertTrue("$name beside 200 songs of one artist: $artists", most(artists) <= 2)
        }
        // One album alone, two artists, three, 24 songs each: as long a list as the songs allow, each artist as far back as can be.
        val short = (1..3).associateWith { artists -> lists(few(List(artists) { 24 }, album = "One album".takeIf { artists == 1 }), 1) }
        assertEquals("For you and the weekly mix by the number of artists", mapOf(1 to listOf(20, 25), 2 to listOf(20, 30), 3 to listOf(20, 30)), short.mapValues { (_, both) -> both.values.map { it.size } })
        short.forEach { (artists, both) ->
            both.forEach { (name, list) -> assertTrue("$name of $artists artists: $list", list.windowed(artists).all { it.distinct().size == artists }) }
        }
    }

    // Songs just heard, on a phone with few

    /** Suggestions on a phone that has [songs] alone, with [plays]. */
    private fun onPhone(songs: List<Song>, plays: List<LoggedPlay>, seed: Int = 7, hearts: List<Song> = emptyList(), opened: List<Song> = emptyList()): Suggestions {
        val library = Library.of(songs, Settings())
        val looks = object : InteractionSource {
            override suspend fun since(from: Long) = opened.map { Interaction(now - day, InteractionKind.SONG_OPENED, it.ref) }
        }
        return Suggestions(FakePlayLog(plays.sortedBy { it.startedAt }), { library }, { hearts.associate { it.ref to 0L } }, settings, null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(seed), interactions = looks)
    }

    /** The songs [order] heard whole, or left after [leftAtMs], one every 10 minutes, the last one [ago] before now. */
    private fun heard(order: List<Int>, ago: Long = 600_000, leftAtMs: Long? = null): List<LoggedPlay> = order.mapIndexed { i, n ->
        val end = leftAtMs?.let { PlayEnded(PlayEnd.NEXT, it) } ?: PlayEnded(PlayEnd.FINISHED, songs[n].durationMs)
        play(n, now - ago - (order.lastIndex - i) * 600_000L, end = end)
    }

    /** The places in [songs] of what came, each once. */
    private fun came(picks: List<Pick>): Set<Int> = picks.map { songs.indexOf(it.song) }.also { assertEquals("none twice", it.size, it.toSet().size) }.toSet()

    @Test
    fun `on a phone whose songs were all heard today For you is full, with those heard longest ago`() = runBlocking {
        // Each heard on two days three months ago too: without today's play they would be long unplayed.
        val before = listOf(100, 101).flatMap { heard((0 until 24).toList(), ago = it * day) }
        assertTrue("set-up", onPhone(songs.take(24), before).forYou().any { it.reason is Reason.NotSince })
        val picks = onPhone(songs.take(24), before + heard((0 until 24).toList())).forYou()
        assertEquals((0 until 20).toSet(), came(picks))
        assertTrue("nothing untrue said: ${picks.map { it.reason }}", picks.none { it.reason is Reason.NotSince || it.reason is Reason.NewFrom })
        assertEquals("the last one heard, of 20 songs and of 21", listOf(true, false), listOf(20, 21).map { n -> n - 1 in came(onPhone(songs.take(n), heard((0 until n).toList())).forYou()) })
    }

    @Test
    fun `where a few songs are missing only so many just heard come, and none held out`() = runBlocking {
        settings.now.value = Settings(suggestions = SuggestionSettings().never(songs[0].ref, now).notNow(songs[1].ref, now))
        // Six never heard, 24 heard today, the two heard longest ago held out.
        val picks = onPhone(songs.take(30), heard((0 until 24).toList())).forYou()
        assertEquals((24 until 30).toSet() + (2 until 16), came(picks))
    }

    @Test
    fun `where the last 50 plays hold every song For you and the weekly mix are as long as the songs allow`() = runBlocking {
        // 27 songs, 0 to 22 heard once more after 23 to 26.
        val service = onPhone(songs.take(27), heard((0 until 50).map { it % 27 }, ago = 8 * day))
        assertEquals((23..26).toSet() + (0..15), came(service.forYou()))
        assertEquals((0 until 27).toSet(), came((service.weekly() as WeeklyMix.Made).picks))
    }

    @Test
    fun `a song skipped comes back for a short list once its rest is over, not before`() = runBlocking {
        // 0 to 7 skipped three days ago, their rest over, and the others heard since.
        val skipped = heard((0..7).toList(), ago = 3 * day, leftAtMs = 5_000)
        assertEquals((0..19).toSet(), came(onPhone(songs.take(27), skipped + heard((8..26).toList(), ago = 2 * day)).forYou()))
        // 0 skipped on five days, so it rests for 16; since then left halfway once, before 49 other plays.
        val rests = (10..14).flatMap { heard(listOf(0), ago = it * day, leftAtMs = 5_000) }
        val since = heard(listOf(0), ago = 3 * day, leftAtMs = songs[0].durationMs / 2) + heard((0 until 49).map { 1 + it % 26 }, ago = 2 * day)
        assertEquals((24..26).toSet() + (1..17), came(onPhone(songs.take(27), rests + since).forYou()))
    }

    @Test
    fun `Autoplay goes on where every song was heard today, but not with the last ones heard`() = runBlocking {
        suspend fun after(order: List<Int>): List<Pick> {
            val service = onPhone(order.map { songs[it] }, heard(order))
            val queue = queueOf(order.last()).current!!
            val fed = service.feed(queue, Repeat.OFF, autoplay = true).singleOrNull()?.songs.orEmpty().map { it.second }
            return onPhone(order.map { songs[it] }, heard(order)).autoplay(listOf(songs[order.last()]), setOf(songs[order.last()].path)).also { picks -> assertEquals("fed as picked", picks.map { it.song.ref }, fed) }
        }
        assertEquals("24 songs", (0 until 20).toSet(), came(after((0 until 24).toList())))
        assertEquals("ten artists, a song each: 3 songs between", (0..6).toSet(), came(after((0..9).toList())))
        // Two artists: one song can stand between, and that is the queue's own.
        val two = after(listOf(0, 1, 12, 13, 24, 25, 36, 37))
        assertEquals("two artists", setOf(0, 1, 12, 13, 24, 25, 36), came(two))
        assertTrue("none close to itself: ${two.map { it.led }}", two.none { it.led == it.song.path })
    }

    @Test
    fun `Autoplay goes on as far back also while the song that plays is not in the log yet`() = runBlocking {
        suspend fun after(before: List<Int>, playing: Int): Set<Int> =
            onPhone((before + playing).map { songs[it] }, heard(before)).feed(queueOf(playing).current!!, Repeat.OFF, autoplay = true)
                .flatMap { it.songs }.map { (_, song) -> songs.indexOfFirst { it.ref == song } }.toSet()
        assertEquals(
            mapOf("two songs by two artists" to setOf(0), "ten artists, a song each" to (0..6).toSet(), "two songs by one artist" to setOf(0)),
            mapOf("two songs by two artists" to after(listOf(0), 1), "ten artists, a song each" to after((0..8).toList(), 9), "two songs by one artist" to after(listOf(0), 12)),
        )
    }

    @Test
    fun `Autoplay goes on also where few songs name many artists, or none`() = runBlocking {
        suspend fun after(vararg artists: String?): List<Int> {
            val on = artists.mapIndexed { n, artist -> song("Music/Credits/Song $n.mp3", title = "Song $n", artist = artist, id = 200L + n, addedAt = 1L) }
            val plays = heard(on.indices.toList()).mapIndexed { n, play -> play.copy(song = on[n].ref) }
            return onPhone(on, plays).autoplay(listOf(on.last()), setOf(on.last().path)).map { on.indexOf(it.song) }.sorted()
        }
        assertEquals(
            mapOf("three songs of two artists each" to listOf(0), "two such songs" to listOf(0), "five songs without an artist" to listOf(0, 1, 2, 3), "four songs that share an artist" to listOf(0, 1, 2), "one song of three artists and one by each" to listOf(0, 1)),
            mapOf(
                "three songs of two artists each" to after("Kestrel, Mira Solen", "Halden, Odile Marsh", "Mara Quinn, Bexley Rowe"),
                "two such songs" to after("Kestrel, Mira Solen", "Halden, Odile Marsh"),
                "five songs without an artist" to after(null, null, null, null, null),
                "four songs that share an artist" to after("Kestrel", "Kestrel, Mira Solen", "Kestrel, Halden", "Kestrel, Odile Marsh"),
                "one song of three artists and one by each" to after("Kestrel, Mira Solen, Halden", "Kestrel", "Mira Solen", "Halden"),
            ),
        )
    }

    @Test
    fun `a song just skipped does not come back as Autoplay goes on, also within the minute the taste is kept`() = runBlocking {
        // All by one artist, so none stays out for being heard last.
        val order = listOf(0, 12, 24, 36, 48)
        log.plays.clear()
        log.plays += heard(order)
        val service = suggestions(file = null, library = Library.of(order.map { songs[it] }, Settings()))
        suspend fun comes(): Set<Int> = came(service.autoplay(listOf(songs[48]), setOf(songs[48].path)))
        assertEquals("before", setOf(0, 12, 24, 36), comes())
        log.plays += play(12, now)
        now += 10_000
        assertEquals("one heard whole a moment ago", setOf(0, 12, 24, 36), comes())
        log.plays += skipped(play(0, now))
        now += 10_000
        assertEquals("one skipped", setOf(12, 24, 36), comes())
    }

    @Test
    fun `on a phone of one song or two the song that plays never comes after itself`() = runBlocking {
        suspend fun plays(on: List<Song>, order: List<Int>): List<String> {
            val service = onPhone(on, heard(order))
            var book = queueOf(order.last())
            // What comes plays too, and Autoplay is asked again.
            repeat(2) {
                book = service.feed(book.current!!, Repeat.OFF, autoplay = true).fold(book) { fed, feed -> fed.suggest(feed.queueId, feed.songs, feed.by) }
                book = book.jump(book.currentId!!, book.current!!.items.lastIndex, now).book
            }
            return book.current!!.items.map { it.song.path }
        }
        assertEquals("one song", listOf(songs[0].path), plays(songs.take(1), listOf(0)))
        assertEquals("one song whose file moved", listOf(songs[0].path), plays(listOf(song("Music/Moved/Song 0.mp3", title = "Song 0", artist = "Artist 0", id = 1L, addedAt = 1L)), listOf(0)))
        assertEquals("two artists", listOf(songs[1].path, songs[0].path), plays(songs.take(2), listOf(0, 1)))
        assertEquals("one artist", listOf(songs[12].path, songs[0].path), plays(listOf(songs[0], songs[12]), listOf(0, 12)))
    }

    @Test
    fun `on a phone with few songs the one that plays never comes after itself, also when its file moves as Autoplay picks`() = runBlocking {
        suspend fun after(order: List<Int>, playing: Int): List<String> {
            val moved = song("Music/Moved/Song $playing.mp3", title = "Song $playing", artist = songs[playing].artist, id = playing + 1L, addedAt = 1L)
            val (before, later) = listOf(songs[playing], moved).map { its -> Library.of(order.map { if (it == playing) its else songs[it] }, Settings()) }
            var asks = 0
            // Asked for twice: for the queue's songs, then for what to pick from.
            val service = Suggestions(FakePlayLog(heard(order)), { if (++asks == 1) before else later }, { emptyMap() }, settings, null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7))
            val fed = service.feed(queueOf(playing).current!!, Repeat.OFF, autoplay = true).flatMap { it.songs }.map { it.second.path }
            assertTrue("set-up: moved meanwhile", asks > 1)
            return fed
        }
        assertEquals(
            mapOf("one song" to emptyList<String>(), "one artist" to listOf(songs[0].path), "four artists, the one that plays not heard last" to listOf(songs[1].path)),
            mapOf("one song" to after(listOf(0), 0), "one artist" to after(listOf(0, 12), 12), "four artists, the one that plays not heard last" to after((0..3).toList(), 0)),
        )
    }

    @Test
    fun `Smart shuffle puts nothing in where every song was heard today`() = runBlocking {
        val queue = queueOf(0, 1, 2, 3).cycleShuffle(Random(1)).cycleShuffle(Random(1)).current!!
        assertTrue(onPhone(songs.take(24), heard((0 until 24).toList())).feed(queue, Repeat.OFF, autoplay = false).isEmpty())
    }

    @Test
    fun `where every song was skipped today For you and Autoplay stay empty`() = runBlocking {
        val service = onPhone(songs.take(24), heard((0 until 24).toList(), leftAtMs = 5_000))
        assertTrue(service.forYou().isEmpty())
        assertTrue(service.feed(queueOf(23).current!!, Repeat.OFF, autoplay = true).isEmpty())
    }

    @Test
    fun `on a phone with songs enough For you stays as it is from the same seed, and none just heard comes`() = runBlocking {
        val many = (0 until 300).map { n -> song("Music/Many ${n % 75}/Song $n.mp3", title = "Many $n", artist = "Many ${n % 75}", album = "Many ${n % 75}", id = n + 1L, addedAt = 1L) }
        val library = Library.of(many, Settings())
        fun at(n: Int, at: Long) = LoggedPlay(many[n].ref, at, many[n].durationMs, true, PlayStart(StartedBy.PICKED, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, many[n].durationMs))
        val plays = ((60 until 150).flatMap { n -> listOf(20, 21).map { at(n, now - it * day - n * 60_000L) } } + (0 until 60).map { at(it, now - (60 - it) * 600_000L) }).sortedBy { it.startedAt }
        val taste = Taste.of(plays, library, emptyMap(), now, amman)
        for (seed in 1..10) {
            val service = onPhone(many, plays, seed)
            assertEquals("seed $seed", forYou(taste, library, startOf(Adventure.MIX), taste.recentPaths, Random(seed), amman).map { it.song.path }, service.forYou().map { it.song.path })
            val autoplay = service.autoplay(listOf(many[59]), setOf(many[59].path))
            assertEquals(AUTOPLAY_SONGS, autoplay.size)
            assertTrue("seed $seed", autoplay.none { it.song.path in taste.recentPaths })
        }
    }

    // Songs heard more than once and not liked, and quiet ones not loved

    /** [songs] come on one after the other this many [days] ago each, in their list's order or [shuffled], heard through or [left] with Next at 60 %. */
    private fun cameOn(songs: List<Song>, vararg days: Int, left: Boolean = false, shuffled: Boolean = false): List<LoggedPlay> = songs.flatMapIndexed { n, song ->
        val until = if (left) song.durationMs * 6 / 10 else song.durationMs
        days.map { ago -> LoggedPlay(song.ref, now - ago * day + n * 60_000L, until, true, PlayStart(StartedBy.AUTO, SourceKind.SONGS, shuffled, null), 180, PlayEnded(if (left) PlayEnd.NEXT else PlayEnd.FINISHED, until)) }
    }

    /** What each surface brings from [songs]: Autoplay after the queue [after], Smart shuffle among the first eight. */
    private suspend fun everywhere(service: Suggestions, songs: List<Song>, after: List<Song> = songs.take(8)): Map<String, List<Int>> {
        val place = songs.withIndex().associate { (n, song) -> song.path to n }
        val smart = QueueBook().play(songs.take(8).map { it.ref }, 0, source, now).book.cycleShuffle(Random(1)).cycleShuffle(Random(1)).current!!
        return mapOf(
            "For you" to service.forYou().map { it.song.path },
            "the weekly mix" to service.weekly().made().picks.map { it.song.path },
            "Autoplay" to service.autoplay(after, after.mapTo(HashSet()) { it.path }).map { it.song.path },
            "Smart shuffle" to service.feed(smart, Repeat.OFF, autoplay = false).flatMap { it.batch.offers }.map { it.song },
        ).mapValues { (_, paths) -> paths.map(place::getValue) }
    }

    /** As many as each surface has places for. */
    private val full = mapOf("For you" to FOR_YOU_SONGS, "the weekly mix" to WEEKLY_SONGS, "Autoplay" to AUTOPLAY_SONGS, "Smart shuffle" to 3)

    /** 300 songs: 0 to 99 liked, 100 to 159 loved long ago, 160 to 229 left at 60 % twice, 230 to 299 heard twice long ago and not loved. */
    private val shelf = byFew(60, 300)

    private fun shelfPlays(lately: Int = 10) =
        cameOn(shelf.take(100), 20, lately) + cameOn(shelf.subList(100, 160), 92, 91, 90) + cameOn(shelf.subList(160, 230), 30, 29, left = true) + cameOn(shelf.subList(230, 300), 81, 80)

    @Test
    fun `songs heard four times are suggested the same whether Shuffle brought them or their list in order`() = runBlocking {
        val (inOrder, shuffled) = listOf(false, true).map { by ->
            val service = onPhone(shelf, cameOn(shelf.take(100), 12, 11, 10, 9, shuffled = by) + cameOn(shelf.subList(100, 160), 84, 83, 82, 81, shuffled = by))
            listOf(service.forYou().picks, service.weekly().made().picks, service.autoplay(shelf.take(1), setOf(shelf[0].path)))
        }
        assertEquals("set-up: quiet ones in For you", 3, inOrder[0].count { it.reason is Reason.NotSince })
        assertEquals(inOrder, shuffled)
    }

    @Test
    fun `where enough others are left no surface brings a song heard twice and not liked, nor a quiet one not loved`() = runBlocking {
        for ((week, lately) in mapOf("a week with plays" to 10, "after a quiet week" to 19)) for (seed in 1..10) {
            val came = everywhere(onPhone(shelf, shelfPlays(lately), seed), shelf)
            assertEquals("$week, seed $seed: those", full.mapValues { emptyList<Int>() }, came.mapValues { (_, songs) -> songs.filter { it >= 160 } })
            assertEquals("$week, seed $seed: how many", full, came.mapValues { it.value.size })
        }
    }

    @Test
    fun `where too few others are left as many of those as are missing fill each list, the one on longest ago first, none called new`() = runBlocking {
        // 0 to 23 just heard, 24 to 28 never; 29 to 42 heard twice long ago, 43 to 57 left at 60 % twice since, 58 begun long before that and 59 skipped since.
        val made = byFew(12, 60)
        val plays = cameOn(made.take(24), 9, 8, 3, 2) + cameOn(made.subList(29, 43), 81, 80) + cameOn(made.subList(43, 58), 30, 29, left = true) +
            cameOn(listOf(made[58]), 200, 28, left = true) + cameOn(listOf(made[59]), 60, 59, left = true) + cameOn(listOf(made[59]), 12).map { skipped(it) }
        for (seed in 1..5) {
            val service = onPhone(made, plays, seed)
            val came = everywhere(service, made)
            assertEquals("seed $seed: how many", full, came.mapValues { it.value.size })
            assertEquals("seed $seed", mapOf("For you" to (24..43).toList(), "the weekly mix" to (24..53).toList(), "Autoplay" to (24..43).toList()), (came - "Smart shuffle").mapValues { it.value.sorted() })
            // It looks for a window of twelve songs.
            assertEquals("seed $seed: Smart shuffle", emptyList<Int>(), came.getValue("Smart shuffle") - (24..35).toSet())
            val (new, others) = (service.forYou().picks + service.weekly().made().picks).partition { made.indexOf(it.song) in 24..28 }
            assertTrue("set-up: a new one says so", new.any { it.reason is Reason.NewFrom })
            assertTrue("set-up: they say their artist", others.any { it.reason is Reason.MoreFrom })
            assertEquals("seed $seed: called new", emptyList<Pick>(), others.filter { it.reason is Reason.NewFrom })
        }
    }

    @Test
    fun `those come before the songs just heard, which fill what is still missing`() = runBlocking {
        // 0 to 23 just heard, 24 to 37 heard twice long ago.
        val made = byFew(12, 38)
        val came = everywhere(onPhone(made, cameOn(made.take(24), 9, 8, 3, 2) + cameOn(made.drop(24), 81, 80)), made, after = listOf(made[23]))
        assertEquals("how many", full, came.mapValues { it.value.size })
        assertEquals(
            mapOf("For you" to (0..5) + (24..37), "the weekly mix" to (0..15) + (24..37), "Autoplay" to (0..5) + (24..37)),
            (came - "Smart shuffle").mapValues { it.value.sorted() },
        )
        assertEquals("Smart shuffle", emptyList<Int>(), came.getValue("Smart shuffle") - (24..35).toSet())
    }

    @Test
    fun `where most of the others are one artist's, those of other artists left at 60 percent twice still come between them`() = runBlocking {
        // The last ones heard come first: Smart shuffle's queue is of those.
        val rest = byFew(20, 60).reversed()
        val one = List(24) { song("Music/One/$it.mp3", title = "One $it", artist = "One", album = "One ${it / 6}", id = 101L + it, addedAt = 1L) }
        val left = cameOn(rest.reversed(), 30, 29, left = true)
        // At most as many by One as when every song had a place, but for the weekly mix of those never heard: that had 4.
        val phones = mapOf(
            "never heard" to left,
            "liked" to cameOn(one, 45, 44) + left,
        )
        val most = mapOf("For you" to 10, "the weekly mix" to 8, "Autoplay" to 11)
        for ((name, plays) in phones) for (seed in 1..5) {
            val came = everywhere(onPhone(rest + one, plays, seed), rest + one, after = rest.take(1))
            val byOne = came.mapValues { (_, songs) -> songs.count { it >= rest.size } }
            assertEquals("$name, seed $seed: by One $byOne", emptyMap<String, Int>(), most.filter { (list, n) -> byOne.getValue(list) > n })
            assertEquals("$name, seed $seed: how many", full, came.mapValues { it.value.size })
        }
    }

    /** How many of [songs] come within [ARTIST_GAP] songs of one by the same artist. */
    private fun tooNear(songs: List<Song>): Int = songs.indices.count { songs[it].artist != null && songs[it].artist in songs.subList(maxOf(0, it - ARTIST_GAP), it).map(Song::artist) }

    /** Records of twelve songs, [each] songs by one of [artists] artists before the next one's. */
    private fun records(artists: Int, each: Int = 12) =
        List(artists * each) { song("Music/Record ${it / 12}/${10 + it % 12}.mp3", title = "Track $it", artist = "Artist ${it / each}", album = "Record ${it / 12}", id = 101L + it, addedAt = 1L) }

    @Test
    fun `where only whole albums heard twice long ago are left, each list brings enough of their artists to keep them apart`() = runBlocking {
        // 0 to 7 just heard, then five albums of twelve by an artist each, played through one after the other.
        val made = byFew(8, 8) + records(5)
        val plays = cameOn(made.take(8), 9, 8, 7, 6, 5, 4, 3, 2) + cameOn(made.drop(8), 81, 80)
        for (seed in 1..5) {
            val came = everywhere(onPhone(made, plays, seed), made)
            assertEquals("seed $seed: how many", full, came.mapValues { it.value.size })
            assertEquals("seed $seed: just heard", emptyList<Int>(), came.values.flatten().filter { it < 8 })
            val lists = (came - "Smart shuffle").mapValues { (_, songs) -> songs.map(made::get) }
            assertEquals("seed $seed: artists", mapOf("For you" to 5, "the weekly mix" to 5, "Autoplay" to 5), lists.mapValues { (_, songs) -> songs.distinctBy { it.artist }.size })
            // The last places of a draw may leave one no choice.
            val near = lists.mapValues { tooNear(it.value) }
            assertTrue("seed $seed: too near $near", near.values.all { it <= 1 })
            val smart = came.getValue("Smart shuffle").map { made[it].artist }
            assertTrue("seed $seed: Smart shuffle, one after the other $smart", smart.zipWithNext().none { (one, next) -> one == next })
        }
    }

    @Test
    fun `where only whole albums by one to four artists are left, For you, the weekly mix and Autoplay are full, two to four in turn for as long as they can`() = runBlocking {
        // 0 to 7 just heard, then 36 songs by an artist, played through one after the other, before the next artist's.
        val heard = byFew(8, 8)
        fun by(artist: Int) = records(4, each = 36).filter { it.artist == "Artist $artist" }
        val liked = List(5) { song("Music/Liked/$it.mp3", title = "Liked $it", artist = "Artist 0", album = "Liked", id = 501L + it, addedAt = 1L) }
        val phones = (1..4).associate { few -> "$few artists" to (0 until few).flatMap { by(it) } } + mapOf(
            "five liked ones by the first of three" to (0..2).flatMap { by(it) } + liked,
            "the first of three with a guest each time" to by(0).mapIndexed { n, song -> song.copy(artist = "Artist 0, Guest $n") } + by(1) + by(2),
        )
        val wrong = phones.flatMap { (name, albums) ->
            val made = heard + albums
            val plays = cameOn(heard, 9, 8, 7, 6, 5, 4, 3, 2) + cameOn(albums - liked.toSet(), 81, 80) + cameOn(albums.filter { it in liked }, 45, 44)
            val few = albums.distinctBy { it.artist!!.substringBefore(",") }.size
            (1..5).flatMap { seed ->
                val came = everywhere(onPhone(made, plays, seed), made) - "Smart shuffle"
                assertEquals("$name, seed $seed: how many", full - "Smart shuffle", came.mapValues { it.value.size })
                assertEquals("$name, seed $seed: just heard", emptyList<Int>(), came.values.flatten().filter { it < heard.size })
                came.mapValues { (_, songs) -> songs.map { made[it].artist!!.substringBefore(",") } }
                    .filterValues { songs -> songs.take(songs.size / few * few).windowed(few).any { it.distinct().size < few } || (few > 1 && songs.zipWithNext().any { (one, next) -> one == next }) }
                    .map { (list, songs) -> "$name, seed $seed, $list: ${songs.joinToString("") { it.takeLast(1) }}" }
            }
        }
        assertEquals("not in turn", emptyList<String>(), wrong)
    }

    @Test
    fun `songs without an artist take turns with the artists as one more, and alone they fill each list`() = runBlocking {
        val heard = byFew(8, 8)
        val untagged = List(40) { song("Music/Download/$it.mp3", title = "Download $it", artist = null, album = "Download", id = 501L + it, addedAt = 1L) }
        val both = untagged.take(20) + records(8)
        val phones = mapOf("heard first" to both, "mixed in age" to both.shuffled(Random(3)), "alone" to untagged)
        // Nine take turns.
        val most = mapOf("For you" to 3, "the weekly mix" to 4, "Autoplay" to 3, "Smart shuffle" to 2)
        val wrong = phones.flatMap { (name, songs) ->
            val made = heard + songs
            (1..5).flatMap { seed ->
                val came = everywhere(onPhone(made, cameOn(heard, 9, 8, 7, 6, 5, 4, 3, 2) + cameOn(songs, 81, 80), seed), made)
                assertEquals("$name, seed $seed: how many", full, came.mapValues { it.value.size })
                came.mapValues { (_, places) -> places.count { made[it].artist == null } }
                    .filter { (list, n) -> name != "alone" && n > most.getValue(list) }.map { (list, n) -> "$name, seed $seed, $list: $n" }
            }
        }
        assertEquals("too many without an artist", emptyList<String>(), wrong)
    }

    /** 40 songs without an artist and 60 by each of [few], all heard twice long ago but for the first [liked] of each artist's. The first 8 are the ones just heard. */
    private suspend fun besideUntagged(few: Int, liked: Int, seed: Int): Pair<List<Song>, Map<String, List<Int>>> {
        val heard = byFew(8, 8)
        val byArtists = records(few, each = 60)
        val (lately, long) = byArtists.withIndex().partition { it.index % 60 < liked }.toList().map { songs -> songs.map { it.value } }
        val untagged = List(40) { song("Music/Download/$it.mp3", title = "Download $it", artist = null, id = 501L + it, addedAt = 1L) }
        val made = heard + byArtists + untagged
        val plays = cameOn(heard, 9, 8, 7, 6, 5, 4, 3, 2) + cameOn(lately, 45, 44) + cameOn(long, 81, 80) + cameOn(untagged, 79, 78)
        val came = everywhere(onPhone(made, plays, seed), made) - "Smart shuffle"
        assertEquals("$few artists, $liked liked, seed $seed: how many", full - "Smart shuffle", came.mapValues { it.value.size })
        return made to came
    }

    /** The lists beside songs without an artist that have more than [run] songs in a row by one of [few] artists, or more than [near] too near the artist's last one ([tooNear]). */
    private suspend fun together(few: Int, liked: Int, run: Int, near: Map<String, Int>): List<String> = (1..5).flatMap { seed ->
        val (made, came) = besideUntagged(few, liked, seed)
        near.keys.associateWith { came.getValue(it).map(made::get) }
            .filter { (list, songs) -> tooNear(songs) > near.getValue(list) || songs.windowed(run + 1).any { some -> some[0].artist != null && some.all { it.artist == some[0].artist } } }
            .map { (list, songs) -> "$few artists, $liked liked, seed $seed, $list: ${songs.joinToString("") { it.artist?.takeLast(1) ?: "." }}" }
    }

    @Test
    fun `beside songs without an artist as many by each artist come as can stand apart, those on longest ago`() = runBlocking {
        // Of 20 songs 5 by each can, of 30 8.
        val most = mapOf("For you" to 5, "the weekly mix" to 8, "Autoplay" to 5)
        for (few in 1..2) for (seed in 1..5) {
            val (made, came) = besideUntagged(few, liked = 0, seed)
            val first = { list: String -> (0 until few).flatMap { artist -> List(most.getValue(list)) { 8 + artist * 60 + it } } }
            val wanted = most.keys.associateWith { list -> first(list).let { those -> those + List(full.getValue(list) - those.size) { made.size - 40 + it } } }
            assertEquals("$few artists, seed $seed: which", wanted, came.mapValues { it.value.sorted() })
        }
    }

    @Test
    fun `songs without an artist keep those of one to three artists apart`() = runBlocking {
        // How many are too near, at best: 0, but for three artists in the weekly mix, whose 6 places between their 24 songs leave 3.
        // Allowed: one more there and with two artists, whose 16 fill it to the last place, and 2 in Autoplay with three.
        val wrong = listOf(Triple(0, 0, 0), Triple(0, 1, 0), Triple(0, 4, 2)).flatMapIndexed { n, (forYou, weekly, autoplay) ->
            together(few = n + 1, liked = 30, run = 1, near = mapOf("For you" to forYou, "the weekly mix" to weekly, "Autoplay" to autoplay))
        }
        assertEquals("together", emptyList<String>(), wrong)
    }

    @Test
    fun `where every song left comes anyway, those without an artist leave no artist's together at the end`() = runBlocking {
        // At best none is too near, but each place is drawn. Allowed in For you and the weekly mix, by one, two and three artists; and two in a row.
        val near = listOf(1 to 2, 1 to 4, 3 to 5)
        val wrong = near.flatMapIndexed { n, (forYou, weekly) ->
            listOf(0, 2, 5).flatMap { liked -> together(few = n + 1, liked, run = 2, near = mapOf("For you" to forYou, "the weekly mix" to weekly)) }
        }
        assertEquals("together", emptyList<String>(), wrong)
    }

    /**
     * A phone with so many songs liked lately, never heard, set aside and loved long ago by each of [artists], and [untagged] without an artist. Those set aside
     * were heard twice long ago, or [left] at 60 % twice. With [guests] each song names one more artist, another each time.
     */
    private data class Small(val name: String, val artists: List<List<Int>>, val untagged: List<Int>, val left: Boolean = false, val guests: Boolean = false)

    /** What comes on [phone]; the first 8 songs are the ones just heard, the title of the others begins with their kind. */
    private suspend fun onSmall(phone: Small, seed: Int): Pair<List<Song>, Map<String, List<Int>>> {
        val heard = byFew(8, 8)
        val rest = (phone.artists + listOf(phone.untagged)).flatMapIndexed { who, kinds ->
            listOf("Liked", "New", "Aside", "Loved").zip(kinds).flatMap { (kind, n) -> List(n) { Triple(kind, "Artist $who".takeIf { who < phone.artists.size }, it) } }
        }.mapIndexed { n, (kind, artist, of) ->
            song("Music/Small/$n.mp3", title = "$kind $n", artist = if (phone.guests && artist != null) "$artist, Guest $n" else artist, album = artist?.let { "$it $kind ${of / 12}" }, id = 101L + n, addedAt = 1L)
        }
        val ofKind = { kind: String -> rest.filter { it.title.startsWith(kind) } }
        val aside = if (phone.left) cameOn(ofKind("Aside"), 30, 29, left = true) else cameOn(ofKind("Aside"), 81, 80)
        val plays = cameOn(heard, 9, 8, 7, 6, 5, 4, 3, 2) + cameOn(ofKind("Liked"), 45, 44) + aside + cameOn(ofKind("Loved"), 102, 101, 100)
        val made = heard + rest
        val came = everywhere(onPhone(made, plays, seed), made) - "Smart shuffle"
        assertEquals("${phone.name}, seed $seed: how many", full - "Smart shuffle", came.mapValues { it.value.size })
        return made to came
    }

    /** The lists of [phone] with more than [near] songs too near their artist's last one ([tooNear]), or two in a row. */
    private suspend fun leftForTheEnd(phone: Small, near: Map<String, Int>): List<String> = (1..5).flatMap { seed ->
        val (made, came) = onSmall(phone, seed)
        near.keys.associateWith { list -> came.getValue(list).map { n -> made[n].copy(artist = made[n].artist?.substringBefore(',')) } }
            .filter { (list, songs) -> tooNear(songs) > near.getValue(list) || songs.zipWithNext().any { (one, next) -> one.artist != null && one.artist == next.artist } }
            .map { (list, songs) -> "${phone.name}, seed $seed, $list: ${songs.joinToString("") { it.artist?.takeLast(1) ?: "." }}" }
    }

    @Test
    fun `where hardly more songs can stand apart than a list has places, no artist's are left for its end`() = runBlocking {
        // At best none is too near, but each place is drawn: allowed in For you and the weekly mix.
        val wrong = listOf(
            Small("a new album", listOf(listOf(0, 12, 0)), listOf(0, 0, 40)) to (0 to 1),
            Small("one liked, one set aside", listOf(listOf(30, 0, 0), listOf(0, 0, 60)), listOf(0, 0, 40)) to (0 to 0),
            Small("one liked, two set aside", listOf(listOf(30, 0, 0), listOf(0, 0, 60), listOf(0, 0, 60)), listOf(0, 0, 40)) to (0 to 1),
            Small("three with new ones", listOf(listOf(0, 2, 12), listOf(0, 12, 5), listOf(0, 30, 0)), listOf(0, 0, 40), left = true) to (0 to 3),
            Small("four, a song to spare", listOf(listOf(2, 0, 0), listOf(30, 0, 30), listOf(2, 30, 2), listOf(12, 12, 5)), listOf(5, 0, 0)) to (0 to 3),
        ).flatMap { (phone, near) -> leftForTheEnd(phone, mapOf("For you" to near.first, "the weekly mix" to near.second)) }
        assertEquals("together", emptyList<String>(), wrong)
    }

    @Test
    fun `an album with another guest on each song counts as its artist's, so none of it is left for a list's end`() = runBlocking {
        val album = Small("a new album with guests", listOf(listOf(0, 12, 0)), listOf(0, 0, 40), guests = true)
        assertEquals("together", emptyList<String>(), leftForTheEnd(album, mapOf("For you" to 0, "the weekly mix" to 1)))
    }

    @Test
    fun `where each kind has songs for its share, the weekly mix keeps the shares though artists aren't spread`() = runBlocking {
        val wrong = listOf(
            Small("a few new ones", listOf(listOf(5, 0, 12, 12), listOf(12, 12, 0, 2), listOf(0, 5, 5, 5)), listOf(0, 5, 0)),
            Small("two with many new ones", listOf(listOf(2, 0, 5, 5), listOf(5, 30, 0, 2), listOf(12, 30, 5, 12)), listOf(0, 5, 0)),
            Small("one liked much", listOf(listOf(5, 12, 0, 0), listOf(30, 12, 0, 5), listOf(2, 0, 0, 12)), listOf(0, 0, 5)),
        ).flatMap { phone ->
            (1..10).mapNotNull { seed ->
                val (made, came) = onSmall(phone, seed)
                val kinds = came.getValue("the weekly mix").groupingBy { made[it].title.substringBefore(' ') }.eachCount()
                val of = { kind: String -> kinds[kind] ?: 0 }
                // Songs of three artists can't always stand apart and keep to it: one place of the 30 may go to another kind.
                val missed = maxOf(0, 14 - of("Liked")) + maxOf(0, 8 - of("Loved")) + maxOf(0, 8 - of("New") - of("Aside"))
                "${phone.name}, seed $seed: $kinds".takeIf { missed > 1 }
            }
        }
        assertEquals("shares missed", emptyList<String>(), wrong)
    }

    @Test
    fun `where a few more songs can stand apart than For you has places, its artists stay spread`() = runBlocking {
        // Five by each of three, nine by others and one without an artist: 25 for 20 places.
        val phone = Small("25 for 20 places", List(3) { listOf(0, 30, 0) } + List(9) { listOf(0, 1, 0) }, listOf(0, 1, 0))
        for (seed in 1..10) {
            val (made, came) = onSmall(phone, seed)
            val artists = came.getValue("For you").take(13).mapNotNull { made[it].artist }
            assertTrue("seed $seed, three by one of the first 13: $artists", artists.groupingBy { it }.eachCount().values.max() <= 2)
        }
    }

    @Test
    fun `the artists stay spread where every song left has one, and where more are left than a list has places`() = runBlocking {
        val heard = byFew(8, 8)
        val some = List(5) { song("Music/Download/$it.mp3", title = "Download $it", artist = null, id = 501L + it, addedAt = 1L) }
        for ((name, songs, plays) in listOf(Triple("each has one", records(8), cameOn(records(8), 81, 80)), Triple("more are left", records(12) + some, emptyList()))) for (seed in 1..10) {
            val came = everywhere(onPhone(heard + songs, cameOn(heard, 9, 8, 7, 6, 5, 4, 3, 2) + plays, seed), heard + songs)
            // Two by each of eight are 16; the last of those may have to wait for their artist's first.
            for (list in listOf("For you", "the weekly mix")) {
                val artists = came.getValue(list).take(13).mapNotNull { (heard + songs)[it].artist }
                assertTrue("$name, seed $seed, $list, three by one of the first 13: $artists", artists.groupingBy { it }.eachCount().values.max() <= 2)
            }
        }
    }

    @Test
    fun `where only whole albums by seven artists are left, Smart shuffle leaves no place empty, whoever its queue is by`() = runBlocking {
        val short = (1..20).filter { seed ->
            // The queue, the last 50 plays, is by the same seven.
            val order = (0 until 7).shuffled(Random(seed))
            val made = List(8) { song("Music/Queue/$it.mp3", title = "Queue $it", artist = "Artist ${order[it % 7]}", album = "Queue $it", id = it + 1L, addedAt = 1L) } + records(7)
            everywhere(onPhone(made, cameOn(made.take(8), 9, 8, 7, 6, 5, 4, 3, 2) + cameOn(made.drop(8), 81, 80), seed), made).getValue("Smart shuffle").size < 3
        }
        assertEquals("seeds with a place left empty", emptyList<Int>(), short)
    }

    /** What comes where 0 to 19 were left at 60 % twice, with [duets] first on the phone, then [alone] songs by each of their artists, none of those heard. */
    private suspend fun besideDuets(duets: List<String>, alone: Int, seed: Int): Map<String, List<Int>> {
        val credits = duets + duets.flatMap { it.split(", ") }.distinct().flatMap { artist -> List(alone) { artist } }
        val made = byFew(20, 20) + credits.mapIndexed { n, artist -> song("Music/Credits/${100 + n}.mp3", title = "Credit $n", artist = artist, id = 200L + n, addedAt = 1L) } + often
        // With 60 plays since, so none of them is one of the last 50 heard.
        val came = everywhere(onPhone(made, cameOn(made.take(20), 30, 29, left = true) + cameOn(List(60) { often }, 3), seed), made, after = listOf(made[19]))
        assertEquals("seed $seed: how many", full, came.mapValues { it.value.size })
        return came.mapValues { (_, songs) -> songs.filter { it < 20 } }
    }

    @Test
    fun `where four artists have songs enough of their own, their duets make no list count as short`() = runBlocking {
        val names = listOf("Kestrel", "Mira Solen", "Halden", "Odile Marsh")
        val pairs = names.flatMapIndexed { i, one -> names.drop(i + 1).map { "$one, $it" } }
        for (seed in 1..5) assertEquals("seed $seed", full.mapValues { emptyList<Int>() }, besideDuets(pairs + pairs, alone = 10, seed))
    }

    @Test
    fun `duets of two artists take no place from the songs each has alone, so only as many of the rest come as are missing`() = runBlocking {
        // Of 20 songs 5 by each of the two can stand apart, of the weekly mix's 30 8, of Smart shuffle's 12 3; 0 to 7 are its queue.
        val missing = mapOf("For you" to 0..9, "the weekly mix" to 0..13, "Autoplay" to 0..9, "Smart shuffle" to 8..13)
        for (seed in 1..5) {
            val came = besideDuets(List(5) { "Kestrel, Mira Solen" }, alone = 15, seed)
            assertEquals("seed $seed", missing.mapValues { emptyList<Int>() }, came.mapValues { (list, songs) -> songs - missing.getValue(list).toSet() })
        }
    }

    @Test
    fun `a heart is a liking, for a song left at 60 percent twice and for a quiet one`() = runBlocking {
        val hearts = (160 until 170) + (230 until 240)
        val came = (1..10).flatMap { seed -> everywhere(onPhone(shelf, shelfPlays(), seed, hearts.map(shelf::get)), shelf).values.flatten() }.filter { it >= 160 }.toSet()
        assertEquals("without a heart", emptySet<Int>(), came - hearts.toSet())
        assertTrue("$came", came.any { it < 230 } && came.any { it >= 230 })
    }

    @Test
    fun `Smart shuffle brings no song with a heart as one of the rest, however few others are left`() = runBlocking {
        // 0 to 23 just heard, 24 to 39 left at 60 % twice, 24 to 31 with a heart.
        val made = byFew(12, 40)
        val plays = cameOn(made.take(24), 9, 8, 3, 2) + cameOn(made.drop(24), 30, 29, left = true)
        for (seed in 1..10) {
            val came = everywhere(onPhone(made, plays, seed, hearts = made.subList(24, 32)), made).getValue("Smart shuffle")
            assertEquals("seed $seed: with a heart, or just heard", emptyList<Int>(), came - (32..39).toSet())
            assertEquals("seed $seed: how many", 3, came.size)
        }
    }

    @Test
    fun `songs never heard or heard once are the new ones, not those heard twice and not liked`() = runBlocking {
        // 160 to 194 never heard, 195 to 229 once, long ago.
        val plays = shelfPlays() - cameOn(shelf.subList(160, 230), 30, 29, left = true).toSet() + cameOn(shelf.subList(195, 230), 100)
        val new = (1..10).flatMap { seed ->
            onPhone(shelf, plays, seed).forYou().picks.filter { it.bucket == Bucket.DISCOVER }.map { shelf.indexOf(it.song) }.also { assertEquals("seed $seed", 3, it.size) }
        }
        assertEquals("heard twice", emptyList<Int>(), new.filter { it !in 160 until 230 })
        assertTrue("$new", new.any { it < 195 } && new.any { it >= 195 })
    }

    @Test
    fun `a play skipped early or where others chose never counts a song as heard twice, however soon the app counts a play`() = runBlocking {
        fun skippedAt(ms: Long) = { play: LoggedPlay -> skipped(play, ms) }
        val ways = mapOf<String, Pair<Long, (LoggedPlay) -> LoggedPlay>>(
            "a song under a minute skipped at 20 s" to (50_000L to skippedAt(20_000)),
            "a long one skipped at 25 s" to (200_000L to skippedAt(25_000)),
            "one heard through in a Camp" to (200_000L to { it.copy(start = PlayStart(StartedBy.AUTO, SourceKind.CAMP, false, null)) }),
        )
        for ((way, how) in ways) for (days in listOf(intArrayOf(30, 29, 28), intArrayOf(82, 81, 80))) for (seed in 1..3) {
            val phone = shelf.mapIndexed { n, song -> if (n in 160 until 230) song.copy(durationMs = how.first) else song }
            val others = shelfPlays() - cameOn(shelf.subList(160, 230), 30, 29, left = true).toSet()
            val (counted, not) = listOf(true, false).map { by -> everywhere(onPhone(phone, others + cameOn(phone.subList(160, 230), *days).map { how.second(it).copy(counted = by) }, seed), phone) }
            assertEquals("$way, ${days.last()} days ago, seed $seed", not, counted)
            assertTrue("set-up: $way comes", counted.values.flatten().any { it in 160 until 230 })
        }
    }

    @Test
    fun `plays dated after now, by a clock that was ahead, never count a song as heard twice`() = runBlocking {
        val others = shelfPlays() - cameOn(shelf.subList(160, 230), 30, 29, left = true).toSet()
        for (seed in 1..3) {
            val (counted, not) = listOf(true, false).map { by -> everywhere(onPhone(shelf, others + cameOn(shelf.subList(160, 230), -1, -2).map { it.copy(counted = by) }, seed), shelf) }
            assertTrue("set-up: they come", not.values.flatten().any { it in 160 until 230 })
            assertEquals("seed $seed", not, counted)
        }
    }

    @Test
    fun `a song left at 60 percent twice keeps a small place once it was opened lately, a quiet one none`() = runBlocking {
        val opened = (160 until 180) + (230 until 250)
        val came = (1..10).flatMap { seed ->
            val service = onPhone(shelf, shelfPlays(), seed, opened = opened.map(shelf::get))
            val picks = service.forYou().picks + service.weekly().made().picks + service.autoplay(shelf.take(8), shelf.take(8).mapTo(HashSet()) { it.path })
            assertEquals("Smart shuffle, seed $seed", emptyList<Int>(), everywhere(service, shelf).getValue("Smart shuffle").filter { it >= 160 })
            picks
        }
        val these = came.filter { shelf.indexOf(it.song) >= 160 }
        assertEquals("only those", emptySet<Int>(), these.mapTo(HashSet()) { shelf.indexOf(it.song) } - (160 until 180).toSet())
        assertEquals(setOf(Bucket.FAMILIAR), these.mapTo(HashSet()) { it.bucket })
        // 0 to 49 are liked and not just heard.
        val liked = came.count { shelf.indexOf(it.song) < 50 } / 50.0
        assertTrue("each ${these.size / 20.0} times, a liked one $liked", these.size / 20.0 < liked)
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
    fun `once the clock that ran ahead is right again, Autoplay follows the song just heard`() = runBlocking {
        val log = FakePlayLog(played(kept(0)))
        val service = wideService(log)
        val right = now + 3_600_000
        now += 2 * day
        log.plays += played(kept(2, 1) + kept(2, 2))
        assertEquals("while it runs ahead", "Genre 2", leadingGenre(service, queued = 0))
        now = right
        assertEquals("right again, nothing heard yet", "Genre 0", leadingGenre(service, queued = 0))
        now += 600_000
        log.plays += played(kept(1))
        assertEquals("Genre 1", leadingGenre(service, queued = 0))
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
        val shuffled = QueueBook().play((9..14).map { wideSong(2, it).ref }, 0, source, now).book.cycleShuffle(Random(1)).cycleShuffle(Random(1)).current!!
        /** The songs that Smart shuffle's say they share a genre with. */
        suspend fun leads() = List(20) { service.feed(shuffled, Repeat.OFF, autoplay = false).flatMap { it.songs }.mapNotNull { (service.queueReason(shuffled.id, it.second.path) as? Reason.SameGenreAs)?.song } }.flatten().toSet()
        assertEquals(setOf(wideSong(0, 0).path), leads())
        val before = service.taste()
        now += 45_000
        log.plays += played(skipped(2, 1, 2, 3) + Evening(wideSong(1, 0), 30, playing = true))
        assertEquals(setOf(wideSong(1, 0).path), leads())
        assertTrue("the taste of before", before === service.taste())
        assertEquals("Genre 1", leadingGenre(service))
        assertTrue("Autoplay built it again first", before !== service.taste())
    }

    @Test
    fun `the setting says how many are close, and Smart shuffle follows the lead too`() = runBlocking {
        val log = FakePlayLog(played(kept(1)))
        val shuffled = QueueBook().play((9..14).map { wideSong(2, it).ref }, 0, source, now).book.cycleShuffle(Random(1)).cycleShuffle(Random(1)).current!!
        val ended = QueueBook().play(listOf(wideSong(2, 9).ref), 0, source, now).book.current!!
        val lead = wideSong(1, 0).path
        /** How many of [songs] say what they share with the song that leads: one that is not close may be of its genre too. */
        suspend fun Suggestions.close(queue: String, songs: List<Pair<Long, SongRef>>) = songs.count { queueReason(queue, it.second.path) in listOf(Reason.SameArtistAs(lead), Reason.SameGenreAs(lead)) }
        listOf(Adventure.FAMILIAR to 0.9, Adventure.MIX to 0.75, Adventure.DISCOVER to 0.5).forEach { (adventure, share) ->
            settings.now.value = Settings(suggestions = SuggestionSettings(adventure = adventure))
            // One service all along, as in the app: Kotlin's Random with seeds in a row gives numbers alike at the same draw.
            val shuffling = wideService(log)
            val close = List(400) { shuffling.feed(shuffled, Repeat.OFF, autoplay = false).flatMap { it.songs }.let { songs -> shuffling.close(shuffled.id, songs) to songs.size } }
            assertEquals("Smart shuffle, $adventure", share, close.sumOf { it.first } / close.sumOf { it.second }.toDouble(), 0.07)
            val service = wideService(log)
            val batch = service.feed(ended, Repeat.OFF, autoplay = true).single().songs
            assertEquals("Autoplay, $adventure", share * AUTOPLAY_SONGS, service.close(ended.id, batch).toDouble(), 1.0)
        }
    }

    @Test
    fun `a batch is kept under the setting its songs were picked by, also when another is chosen meanwhile`() = runBlocking {
        var asks = 0
        // Familiar as the first one asks, Discover from then on.
        val changing = object : SettingsStore {
            override val settings: Flow<Settings> = flow { emit(Settings(suggestions = SuggestionSettings(adventure = if (asks++ == 0) Adventure.FAMILIAR else Adventure.DISCOVER))) }

            override suspend fun update(change: (Settings) -> Settings) = false
        }
        val service = Suggestions(FakePlayLog(played(kept(1))), { wide }, { emptyMap() }, changing, null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7))
        val ended = QueueBook().play(listOf(wideSong(2, 9).ref), 0, source, now).book.current!!
        val shuffled = QueueBook().play((9..14).map { wideSong(2, it).ref }, 0, source, now).book.cycleShuffle(Random(1)).cycleShuffle(Random(1)).current!!
        val batch = service.feed(ended, Repeat.OFF, autoplay = true).single().batch
        assertTrue("set-up: asked again meanwhile", asks > 1)
        assertEquals("familiar", batch.setting)
        assertEquals("close ones, 18 as Familiar has them", 18.0, batch.offers.count { it.close }.toDouble(), 1.0)
        asks = 0
        val smart = service.feed(shuffled, Repeat.OFF, autoplay = false).single().batch
        assertEquals("among 5 songs to come, 1 as Familiar has them", "familiar" to 1, smart.setting to smart.offers.size)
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
        assertTrue(said.toString(), said.first.any { it is Reason.SameArtistAs || it is Reason.SameGenreAs } && said.second.any { it != null })
        assertEquals(said, feeding().says())
        // Asked by its own queue only.
        assertNull(service.queueReason("another queue", batch[said.first.indexOfFirst { it != null }]))
        // A file that cannot be read costs the lines, nothing else.
        reasonsFile.writeText("not json")
        assertEquals(batch.map { null }, feeding().says().first)
        assertEquals(AUTOPLAY_SONGS, feeding().feed(auto, Repeat.OFF, autoplay = true).single().songs.size)
    }

    @Test
    fun `why a song came into a queue is not said while the log was never read, since it may be untrue by now`() = runBlocking {
        reasonsFile.writeText("""{"queues":[{"id":"evening","songs":[{"path":"${songs[40].path}","why":{"type":"new_from","artist":"Artist 4"}}]}]}""")
        val service = feeding()
        log.failing = true
        assertNull(service.queueReason("evening", songs[40].path))
        log.failing = false
        assertEquals(Reason.NewFrom("Artist 4"), service.queueReason("evening", songs[40].path))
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
        assertTrue(moved.any { after.queueReason(auto.id, it.path).run { this is Reason.SameArtistAs || this is Reason.SameGenreAs } })
        val again = after.feed(QueueBook().play(listOf(lone.ref), 0, source, now).book.current!!.copy(id = auto.id), Repeat.OFF, autoplay = true).single().songs.map { it.second.path }
        assertTrue("${again.size}", again.size > AUTOPLAY_SONGS / 2)
        assertEquals(emptyList<Reason>(), again.mapNotNull { after.queueReason(auto.id, it) }.filter { it is Reason.SameArtistAs || it is Reason.SameGenreAs })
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
        assertTrue(latest.toString(), put.containsAll(latest) && put.takeLast(AUTOPLAY_SONGS).count { it in latest } >= 15)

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
    fun `the mood's songs the user swipes out do not come back as new ones are picked`() = runBlocking {
        val few = Library.of(songs.take(8), Settings())
        val keeper = keeper(Suggestions(log, { few }, { emptyMap() }, settings, null, clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = Random(7)))
        val book = queueOf(1, 2, 3).moodOn()
        val fed = keeper.follow(book)!!(book)
        val out = moodSongs(fed)
        // Of the 5 songs not in the queue: three others there are not.
        assertEquals("set-up", 3, out.size)
        val swiped = out.fold(fed) { left, item -> left.remove(left.currentId!!, item.uid)!!.book }
        val after = keeper.follow(swiped)?.invoke(swiped) ?: swiped
        // The two there are left, and none of those.
        assertEquals(few.songs.map { it.path }.toSet() - fed.current!!.items.map { it.song.path }.toSet(), moodSongs(after).map { it.song.path }.toSet())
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
