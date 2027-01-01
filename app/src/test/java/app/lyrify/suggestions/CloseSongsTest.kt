package app.lyrify.suggestions

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.settings.Adventure
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.SuggestionSettings
import app.lyrify.sound.SoundPoint
import app.lyrify.stats.FakePlayLog
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEnded
import app.lyrify.stats.PlayStart
import app.lyrify.stats.StartedBy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * What comes after a queue, and what Smart shuffle puts in, as the app asks for it ([Suggestions]): whether it is close to
 * the songs that lead, and in the setting's shares. Each figure is a mean over many draws from fixed seeds. Made-up names only.
 */
class CloseSongsTest {
    private val amman = ZoneId.of("Asia/Amman")
    private var now = ZonedDateTime.parse("2026-11-22T21:00+03:00").toInstant().toEpochMilli()
    private val day = DAY_MS.toLong()
    private val source = QueueSource(SourceKind.PLAYLIST, "trip", "Road trip")

    private var ids = 0L

    private fun made(title: String, artist: String, genre: String?, year: Int? = null, album: String? = null, albumArtist: String? = null) =
        song("Music/$artist/$title.mp3", title = title, artist = artist, album = album, albumArtist = albumArtist, genre = genre, year = year, id = ++ids, addedAt = 1L)

    /** [artists] artists of [each] songs, the genre by artist out of [genres]. */
    private fun many(artists: Int, each: Int, genres: Int, name: String = "Artist"): List<Song> =
        (0 until artists).flatMap { a -> (0 until each).map { n -> made("Song $a $n", "$name $a", "Genre ${a % genres}") } }

    private fun play(song: Song, at: Long, by: StartedBy = StartedBy.PICKED) =
        LoggedPlay(song.ref, at, song.durationMs, true, PlayStart(by, SourceKind.SONGS, false, null), 180, PlayEnded(PlayEnd.FINISHED, song.durationMs))

    /** [songs] heard to their end one after the other, the last ending now. */
    private fun tonight(vararg songs: Song, by: (Int) -> StartedBy = { StartedBy.PICKED }) = songs.mapIndexed { i, song -> play(song, now - (songs.size - i) * song.durationMs, by(i)) }

    private fun service(songs: List<Song>, plays: List<LoggedPlay>, adventure: Adventure = Adventure.MIX, lists: Map<String, List<SongRef>> = emptyMap(), log: FakePlayLog = FakePlayLog(plays.sortedBy { it.startedAt }), lyrics: (Song) -> Script? = { null }, random: Random = Random(7), similar: SimilarArtistSource = NoSimilarArtists, read: (() -> Library)? = null, sound: suspend () -> Map<String, SoundPoint> = { emptyMap() }, soundSays: (Boolean, Int) -> Unit = { _, _ -> }): Suggestions {
        val library = Library.of(songs, Settings())
        val settings = object : SettingsStore {
            override val settings = flowOf(Settings(suggestions = SuggestionSettings(adventure = adventure)))
            override suspend fun update(change: (Settings) -> Settings) = false
        }
        return Suggestions(
            log, { read?.invoke() ?: library }, { emptyMap() }, settings, null,
            clock = { now }, zone = { amman }, compute = Dispatchers.Unconfined, random = random, similar = similar, playlists = { lists }, lyrics = lyrics, sound = sound, soundSays = soundSays,
        )
    }

    /** [times] batches of Autoplay's after [queue]. */
    private fun Suggestions.batches(queue: List<Song>, times: Int = 60): List<List<Pick>> = runBlocking {
        List(times) { autoplay(queue, queue.mapTo(HashSet()) { it.path }).also { assertEquals(AUTOPLAY_SONGS, it.size) } }
    }

    private fun List<List<Pick>>.mean(which: (Pick) -> Boolean): Double = sumOf { it.count(which) }.toDouble() / size

    private fun assertNear(said: String, expected: Double, mean: Double, by: Double) = assertTrue("$said: $mean, not $expected", abs(mean - expected) <= by)

    // What is close at all

    @Test
    fun `a genre in common alone brings no song in another script close`() {
        val latin = (0 until 40).flatMap { a -> (0 until 3).map { made("Song $a $it", "Artist $a", "Pop") } }
        val arabic = (0 until 40).flatMap { a -> (0 until 3).map { made("أغنية ${"ابتثجحخدذر"[a % 10]} $a $it", "فرقة ${"ابتثجحخدذر"[a % 10]} $a", "Pop") } }
        val lead = latin[0]
        val songs = latin + arabic
        val mean = service(songs, tonight(lead), Adventure.FAMILIAR).batches(listOf(lead)).mean { it.song in arabic }
        // 18 of 20 close: at most the two others are by chance.
        assertTrue("$mean of 20 in the other script", mean < 3)
    }

    @Test
    fun `the songs of a short playlist with the song that leads are close to it, those of a playlist of nearly everything are not`() {
        val songs = many(artists = 100, each = 3, genres = 10)
        val lead = songs[0]
        // One song each of 12 artists of other genres.
        val beside = (0 until 12).map { songs[(it * 7 + 1 + if ((it * 7 + 1) % 10 == 0) 1 else 0) * 3] }
        val short = service(songs, tonight(lead), lists = mapOf("short" to (beside + lead).map { it.ref })).batches(listOf(lead))
        // Picked from about 30 songs, those of the genre just heard likelier. Were they not close, 5 places of 20 for some 260 songs would bring 0.2 of them.
        assertTrue("${short.mean { it.song in beside }} of the short list", short.mean { it.song in beside } >= 1.4)
        // Each artist of a genre of their own: were the list's songs close, they would take the places the lead's genre leaves.
        val apart = many(artists = 100, each = 3, genres = 100)
        val everything = service(apart, tonight(apart[0]), lists = mapOf("all" to apart.take(280).map { it.ref })).batches(listOf(apart[0]))
        assertEquals("close to it", setOf(apart[0].genre), everything.flatten().filter { it.led != null }.mapTo(HashSet()) { it.song.genre })
    }

    // Who leads, and how much

    /** Of the picks in the genres of [songs], the share in each one's; those by their own artists, likelier for the play just heard, apart. */
    private fun shares(batches: List<List<Pick>>, songs: List<Song>): List<Double> {
        val counts = songs.map { lead -> batches.sumOf { picks -> picks.count { it.song.genre == lead.genre && it.song.artist != lead.artist } } }
        return counts.map { it.toDouble() / counts.sum() }
    }

    @Test
    fun `of four songs that lead the last one brings about half of the close songs, and each one before it half as many`() {
        val songs = many(artists = 240, each = 4, genres = 12)
        val kept = (3 downTo 0).map { songs[it * 4] }
        val batches = service(songs, tonight(*kept.toTypedArray()), Adventure.FAMILIAR).batches(listOf(kept.last()))
        // 1,200 picks: a share of a half is out by 0.03 at most twice in a thousand.
        shares(batches, kept.reversed()).zip(listOf(0.53, 0.27, 0.13, 0.07)).forEachIndexed { i, (share, expected) -> assertNear("song $i", expected, share, 0.07) }
    }

    @Test
    fun `with nothing kept yet the queue's last four songs lead, the last one most`() {
        val songs = many(artists = 240, each = 4, genres = 12)
        val last = (3 downTo 0).map { songs[it * 4] }
        val before = (0 until 6).map { songs[(4 + it * 12) * 4] }
        val batches = service(songs, emptyList(), Adventure.FAMILIAR).batches(before + last)
        val shares = shares(batches, last.reversed())
        assertNear("the last one", 0.53, shares[0], 0.07)
        assertTrue("$shares", shares[0] > shares[1] && shares[1] > shares[2])
        // Its genre is one of the 8 not close: about a quarter of a song in 20 by chance.
        assertTrue("those before the last four", batches.mean { it.song.genre == before[0].genre } < 1)
    }

    @Test
    fun `with nothing kept yet Smart shuffle follows the song playing most, then the next ones, the nearest first`() = runBlocking {
        val songs = many(artists = 240, each = 4, genres = 12)
        val queue = shuffled((0 until 12).map { songs[it * 4] })
        val service = service(songs, emptyList(), Adventure.FAMILIAR)
        val led = List(400) { service.feed(queue, Repeat.OFF, autoplay = false).flatMap { it.songs }.mapNotNull { (_, song) -> (service.queueReason(queue.id, song.path) as? Reason.SameGenreAs)?.song } }.flatten()
        val near = queue.items.drop(queue.index).take(4).map { it.song.path }
        assertEquals("who led", near.toSet(), led.toSet())
        val shares = near.map { path -> led.count { it == path }.toDouble() / led.size }
        assertNear("the one playing, of ${led.size}", 0.53, shares[0], 0.08)
        assertTrue("$shares", shares[0] > shares[1] && shares[1] > shares[2] && shares[2] > shares[3])
    }

    @Test
    fun `with nothing kept yet a podcast or a book in the queue does not lead, neither Autoplay's songs nor Smart shuffle's`() = runBlocking {
        val songs = many(artists = 240, each = 4, genres = 12)
        val talk = made("Talk", "Auk", "Genre 5")
        val tale = song("Music/Audiobooks/Tale.mp3", title = "Tale", artist = "Auk", genre = "Genre 5", id = 9_999)
        // The podcast was none when the queue's songs were found.
        for ((what, odd, now) in listOf(Triple("a podcast", talk, talk.copy(isPodcast = true)), Triple("a book", tale, tale))) {
            val library = Library.of(songs + now, Settings())
            val service = service(emptyList(), emptyList(), read = { library })
            for ((queue, leads) in listOf(listOf(songs[0], odd) to listOf(songs[0].path), listOf(odd) to emptyList())) {
                val picks = service.autoplay(queue, queue.mapTo(HashSet()) { it.path })
                assertEquals("$what, Autoplay after ${queue.size}", AUTOPLAY_SONGS to setOf(leads), picks.size to picks.mapTo(HashSet()) { it.leaders })
            }
            val queue = shuffled(listOf(songs[0], odd, songs[8]))
            val led = List(100) { service.feed(queue, Repeat.OFF, autoplay = false).flatMap { it.songs }.mapNotNull { (_, song) -> (service.queueReason(queue.id, song.path) as? Reason.SameGenreAs)?.song } }.flatten()
            assertEquals("$what, Smart shuffle", setOf(songs[0].path, songs[8].path), led.toSet())
        }
    }

    @Test
    fun `a suggestion heard through leads half as much as a song the user picked`() {
        val songs = many(artists = 240, each = 4, genres = 12)
        val (picked, suggested) = listOf(songs[0], songs[4])
        val service = service(songs, tonight(picked, suggested) { if (it == 1) StartedBy.SUGGESTED else StartedBy.PICKED }, Adventure.FAMILIAR)
        assertEquals(listOf(suggested to 0.5, picked to 1.0), runBlocking { service.lead()!!.leaders.map { it.song to it.weight } })
        val both = shares(service(songs, tonight(picked, suggested), Adventure.FAMILIAR).batches(listOf(suggested)), listOf(suggested, picked))[0]
        assertNear("both picked", 0.67, both, 0.07)
        val half = shares(service.batches(listOf(suggested)), listOf(suggested, picked))[0]
        assertTrue("$half, of $both when picked", half < both - 0.15)
    }

    @Test
    fun `four songs of one genre that lead bring as many close songs as one does`() {
        val songs = many(artists = 45, each = 4, genres = 3)
        val kept = (3 downTo 0).map { songs[it * 3 * 4] }
        for (lead in listOf(kept.takeLast(1), kept)) {
            val batches = service(songs, tonight(*lead.toTypedArray())).batches(listOf(kept.last()))
            val close = batches.mean { it.reason is Reason.SameArtistAs || it.reason is Reason.SameGenreAs }
            assertNear("${lead.size} lead", 15.0, close, 0.7)
        }
    }

    @Test
    fun `each pick knows the songs that led its batch, and a close one which of them it goes with`() {
        val songs = many(artists = 240, each = 4, genres = 12)
        val kept = (3 downTo 0).map { songs[it * 4] }
        val service = service(songs, tonight(*kept.toTypedArray()))
        val picks = service.batches(listOf(kept.last()), times = 5).flatten()
        assertEquals(setOf(kept.reversed().map { it.path }), picks.mapTo(HashSet()) { it.leaders })
        val close = picks.filter { it.led != null }
        assertEquals(75, close.size)
        close.forEach { pick -> assertEquals(pick.song.title, kept.single { it.path == pick.led }.genre, pick.song.genre) }
        // Only a close one names a song that led, and that is the one it goes with.
        picks.forEach { pick -> assertEquals(pick.song.title, pick.led, (pick.reason as? Reason.SameArtistAs)?.song ?: (pick.reason as? Reason.SameGenreAs)?.song) }
    }

    @Test
    fun `a close song goes with the song it is most like, not with the one that leads most`() {
        val (last, before) = made("Last", "Auk", "Pop") to made("Before", "Wren", "Pop")
        val more = List(2) { made("More $it", "Wren", "Pop") }
        val songs = listOf(last, before) + more + many(artists = 60, each = 4, genres = 6)
        val picks = service(songs, tonight(before, last)).batches(listOf(last), times = 20).flatten().filter { it.song in more }
        assertTrue("set-up: ${picks.size}", picks.size >= 20)
        assertEquals(setOf(Reason.SameArtistAs(before.path)), picks.mapTo(HashSet()) { it.reason })
    }

    @Test
    fun `of songs all as like the one that leads any may come as a close one, not the same few each time`() {
        val songs = many(artists = 100, each = 4, genres = 2)
        val close = service(songs, tonight(songs[0])).batches(listOf(songs[0])).flatten().filter { it.led != null }
        // 900 close picks out of 199 songs of its genre, of which 40 are the nearest at a time.
        val different = close.distinctBy { it.song.path }.size
        assertTrue("$different different ones in ${close.size}", different >= 120)
    }

    @Test
    fun `a short song left just now for one of another queue leads and does not come again`() = runBlocking {
        // Never played before the one that is left, so both may bring it.
        val songs = many(artists = 60, each = 5, genres = 7).mapIndexed { i, song -> if (i == 4) song.copy(durationMs = 70_000) else song }
        val log = FakePlayLog(yearOf(songs).sortedBy { it.startedAt })
        val service = service(songs, emptyList(), log = log)
        val left = songs[4]
        val tapped = songs[7 * 5]
        // What is known of the plays is worked out as it starts, and within a minute not again.
        service.autoplay(listOf(left), setOf(left.path), left)
        log.plays += play(left, now).copy(heardMs = 52_000, end = PlayEnded(PlayEnd.JUMP, 52_000))
        now += 52_000
        val auto = List(40) { service.autoplay(listOf(tapped), setOf(tapped.path), tapped) }
        assertEquals(setOf(listOf(tapped.path, left.path)), auto.flatten().mapTo(HashSet()) { it.leaders })
        val queue = shuffled(listOf(tapped) + songs.filter { it != tapped && it != left }.shuffled(Random(3)).take(11))
        val smart = List(40) { service.feed(queue, Repeat.OFF, autoplay = false, chose = queue.current!!.uid).flatMap { it.songs } }
        assertTrue("set-up: Smart shuffle gives songs", smart.all { it.isNotEmpty() })
        assertEquals("times it came by Autoplay and by Smart shuffle", 0 to 0, auto.count { picks -> picks.any { it.song == left } } to smart.count { songsIn -> songsIn.any { it.second == left.ref } })
    }

    @Test
    fun `at most four different songs lead a batch, and a close pick goes with one of them, whoever leads`() = runBlocking {
        val songs = many(artists = 240, each = 4, genres = 12)
        val evening = (5 downTo 0).map { songs[it * 4] }
        // Six songs kept; four, the last one twice; the six, then three skipped at once and one kept; none at all.
        val found = songs[7 * 4]
        val searched = evening.mapIndexed { i, song -> play(song, now - (12 - i) * 200_000L) } +
            (0 until 3).map { i -> play(songs[(20 + i) * 4], now - 230_000 + i * 5_000L, StartedBy.NEXT).copy(heardMs = 5_000, counted = false, end = PlayEnded(PlayEnd.NEXT, 5_000)) } +
            play(found, now - 200_000)
        val tapped = songs[9 * 4]
        // The queue's last four songs are two, each twice.
        val twice = listOf(songs[0], songs[4], songs[8], songs[12], songs[8], songs[12])
        val cases = listOf(
            Triple(tonight(*evening.toTypedArray()), null, evening.reversed().take(4)),
            Triple(tonight(*(evening.take(4) + evening[3]).toTypedArray()), null, evening.take(4).reversed()),
            Triple(tonight(*evening.toTypedArray()), tapped, listOf(tapped) + evening.reversed().take(3)),
            Triple(searched, null, listOf(found)),
            Triple(searched, tapped, listOf(tapped, found)),
            Triple(emptyList(), null, listOf(songs[12], songs[8], songs[4], songs[0])),
        )
        for ((plays, chosen, leads) in cases) {
            val service = service(songs, plays)
            val queue = twice + listOfNotNull(chosen)
            repeat(5) {
                val picks = service.autoplay(queue, queue.mapTo(HashSet()) { it.path }, chosen)
                assertEquals(setOf(leads.map { it.path }), picks.mapTo(HashSet()) { it.leaders })
                assertTrue(picks.any { it.led != null } && picks.all { it.led == null || it.led in it.leaders })
            }
        }
    }

    @Test
    fun `the song playing leads before the log holds it only when the user chose it, after a queue and among Smart shuffle's songs`() = runBlocking {
        val songs = many(artists = 240, each = 4, genres = 12)
        val playing = songs[9 * 4]
        val alone = QueueBook().play(listOf(playing.ref), 0, source, now).book.current!!
        val mixed = shuffled(listOf(playing) + (20..31).map { songs[it * 4] })
        for (queue in listOf(alone, mixed)) {
            val service = service(songs, tonight(songs[0]))
            suspend fun led(chose: Long?): Int = List(20) {
                val put = service.feed(queue, Repeat.OFF, autoplay = true, chose = chose).flatMap { it.songs }
                assertTrue("set-up: songs come", put.isNotEmpty())
                put.count { (_, song) -> service.queueReason(queue.id, song.path) in listOf(Reason.SameGenreAs(playing.path), Reason.SameArtistAs(playing.path)) }
            }.sum()
            assertEquals("${queue.items.size} songs, it came by itself", 0, led(null))
            assertTrue("${queue.items.size} songs, chosen", led(queue.current!!.uid) > 0)
        }
    }

    @Test
    fun `a podcast the user chose does not lead, the song kept before it does`() = runBlocking {
        val songs = many(artists = 240, each = 4, genres = 12)
        val talk = made("Talk", "Auk", "Genre 5").copy(isPodcast = true)
        val queue = QueueBook().play(listOf(talk.ref), 0, source, now).book.current!!
        val service = service(songs + talk, tonight(songs[0]))
        val reasons = service.feed(queue, Repeat.OFF, autoplay = true, chose = queue.current!!.uid).single().songs.map { (_, song) -> service.queueReason(queue.id, song.path) }
        assertEquals("with the podcast", 0, reasons.count { it == Reason.SameGenreAs(talk.path) })
        assertTrue("$reasons", reasons.count { it == Reason.SameGenreAs(songs[0].path) || it == Reason.SameArtistAs(songs[0].path) } >= 13)
    }

    @Test
    fun `a song close by a playlist or by a genre of the same family says nothing of a genre in common`() = runBlocking {
        val lead = made("Lead", "Auk", "Indie folk")
        val same = made("Same", "Wren", "Indie folk")
        val family = made("Family", "Kit", "Acoustic")
        val other = made("Other", "Rook", "Techno")
        val songs = listOf(lead, same, family, other)
        val picks = service(songs, tonight(lead), lists = mapOf("short" to songs.map { it.ref })).autoplay(listOf(lead), setOf(lead.path))
        assertEquals("set-up: all three are close", setOf(same, family, other).associateWith { lead.path }, picks.associate { it.song to it.led })
        assertEquals(mapOf(same to Reason.SameGenreAs(lead.path), family to null, other to null), picks.associate { it.song to it.reason })
    }

    @Test
    fun `a song in a short playlist with the one that leads is close among Smart shuffle's songs too`() = runBlocking {
        val lead = made("Lead", "Auk", "Indie folk")
        val listed = made("Listed", "Wren", "Techno")
        val own = (0 until startOf(Adventure.MIX).oneIn).map { made("Own $it", "Own $it", "Blues") }
        val others = (0 until 20).map { made("Other $it", "Other $it", "Jazz") }
        val service = service(others + own + lead + listed, tonight(lead), lists = mapOf("short" to listOf(lead.ref, listed.ref)))
        val queue = QueueBook().play((listOf(lead) + own).map { it.ref }, 0, source, now).book.cycleShuffle(Random(1)).cycleShuffle(Random(1)).current!!
        val put = List(100) { service.feed(queue, Repeat.OFF, autoplay = false).single().songs.single().second.path }
        assertTrue("${put.count { it == listed.path }} of 100, 75 wanted", put.count { it == listed.path } > 50)
    }

    // Tags that change

    @Test
    fun `Same artist as and Same genre as are said by the tags as they are now`() = runBlocking {
        val lead = made("Lead", "Auk", "Indie folk")
        val artist = made("Artist", "Auk", "Techno")
        val genre = made("Genre", "Wren", "Indie folk")
        var library = Library.of(listOf(lead, artist, genre), Settings())
        val service = service(emptyList(), tonight(lead), read = { library })
        val queue = QueueBook().play(listOf(lead.ref), 0, source, now).book.current!!
        assertEquals("set-up", 2, service.feed(queue, Repeat.OFF, autoplay = true).single().songs.size)
        suspend fun says(vararg songs: Song): List<Reason?> {
            library = Library.of(songs.toList(), Settings())
            return listOf(artist, genre).map { service.queueReason(queue.id, it.path) }
        }
        val (byArtist, byGenre) = Reason.SameArtistAs(lead.path) to Reason.SameGenreAs(lead.path)
        assertEquals(listOf(byArtist, byGenre), says(lead, artist, genre))
        assertEquals("the songs' own tags edited", listOf(null, null), says(lead, artist.copy(artist = "Kit"), genre.copy(genre = "Techno")))
        assertEquals("the leading song's edited", listOf(null, null), says(lead.copy(artist = "Rook", genre = "Jazz"), artist, genre))
        assertEquals("by the same artist now", listOf(byArtist, byArtist), says(lead, artist, genre.copy(artist = "Auk")))
        assertEquals("the leading song gone", listOf(byArtist, byGenre), says(artist, genre))
    }

    /** How many of 20 picks are of [genre] in the mean, over [times] askings with [lead] just picked. */
    private suspend fun Suggestions.ofGenre(songs: List<Song>, lead: Song, genre: String, times: Int = 20): Double {
        val genres = songs.associate { it.ref to it.genre }
        val queue = QueueBook().play(listOf(lead.ref), 0, source, now).book.current!!
        return List(times) { feed(queue, Repeat.OFF, autoplay = true, chose = queue.current!!.uid).single().songs.count { (_, song) -> genres[song] == genre } }.average()
    }

    @Test
    fun `a song whose genre is edited leads by the new one, also when the library was read again in the middle of a picking`() = runBlocking {
        val songs = many(artists = 60, each = 5, genres = 7)
        val edited = songs[0].copy(genre = "Genre 3")
        val after = listOf(edited) + songs.drop(1)
        val (old, new) = Library.of(songs, Settings()) to Library.of(after, Settings())
        for (middle in listOf(false, true)) {
            var library = old
            var asks = 0
            // A picking asks for the library twice: for the queue's songs, then for what to pick from.
            val service = service(songs, yearOf(songs) + tonight(songs[0]), read = { library.also { if (middle && ++asks == 1) library = new } })
            if (!middle) assertTrue(service.ofGenre(songs, songs[0], "Genre 0") >= 10)
            else service.ofGenre(songs, songs[0], "Genre 0", times = 1)
            library = new
            val mean = service.ofGenre(after, edited, "Genre 3")
            // 15 of 20 are close at Mix; by the old genre about 1 of these would come.
            assertTrue("read again in the middle: $middle, $mean of the new genre", mean >= 10)
        }
    }

    /** The library is [old] until it is asked for once, then [new]: a picking asks twice, for the queue's songs, then for what to pick from. */
    private fun readInTheMiddle(old: Library, new: Library): () -> Library {
        var asks = 0
        return { if (++asks == 1) old else new }
    }

    @Test
    fun `a song whose genre is edited in the middle of a picking leads that one by the new genre, chosen or not`() = runBlocking {
        val songs = many(artists = 60, each = 5, genres = 7)
        val edited = songs[0].copy(genre = "Genre 3")
        val after = listOf(edited) + songs.drop(1)
        val genres = after.associate { it.ref to it.genre }
        val queue = QueueBook().play(listOf(songs[0].ref), 0, source, now).book.current!!
        // One chosen while another song leads by the log; one that came on by itself, with none in the log to lead.
        val means = listOf(true, false).associateWith { chosen ->
            List(20) { seed ->
                val service = service(songs, yearOf(songs) + if (chosen) tonight(songs[5]) else emptyList<LoggedPlay>(), random = Random(seed), read = readInTheMiddle(Library.of(songs, Settings()), Library.of(after, Settings())))
                service.feed(queue, Repeat.OFF, autoplay = true, chose = queue.current!!.uid.takeIf { chosen }).single().songs.count { (_, song) -> genres[song] == "Genre 3" }
            }.average()
        }
        println("picking: of the new genre in the middle of a picking: $means")
        // Of 20 songs 15 are close at Mix: all to it, or two thirds with another song leading beside it. By the old genre about 1 comes by chance.
        assertTrue("$means", means.values.all { it >= 6.5 })
    }

    @Test
    fun `a song chosen, its genre edited in the middle of Smart shuffle's picking, leads that one by the new genre`() = runBlocking {
        val songs = many(artists = 60, each = 5, genres = 7)
        val after = listOf(songs[0].copy(genre = "Genre 3")) + songs.drop(1)
        val genres = after.associate { it.ref to it.genre }
        val queue = shuffled(songs.filterIndexed { i, _ -> i % 25 == 0 })
        assertEquals("set-up: it plays", songs[0].ref, queue.current!!.song)
        val put = (0 until 100).flatMap { seed ->
            val service = service(songs, yearOf(songs) + tonight(songs[5]), random = Random(seed), read = readInTheMiddle(Library.of(songs, Settings()), Library.of(after, Settings())))
            service.feed(queue, Repeat.OFF, autoplay = false, chose = queue.current!!.uid).flatMap { it.songs }.map { (_, song) -> genres[song] }
        }
        val mine = put.count { it == "Genre 3" }
        println("picking: of the new genre in the middle of Smart shuffle's: $mine of ${put.size}")
        assertTrue("set-up: ${put.size} came", put.size >= 100)
        // Of the 5 songs a time some 4 are close at Mix, two thirds of them to it; by the old genre a few in a hundred come by chance.
        assertTrue("$mine of ${put.size}", mine >= put.size / 4)
    }

    @Test
    fun `an artist's genres that come later from MusicBrainz lead from the next taste on`() = runBlocking {
        val songs = many(artists = 60, each = 5, genres = 7).map { it.copy(genre = null) }
        fun genre(artist: String) = "Genre ${artist.substringAfter(' ').toInt() % 7}"
        var ofTheLead = "Genre 0"
        val source = object : SimilarArtistSource by NoSimilarArtists {
            override suspend fun genres(artists: Collection<String>) = artists.associateWith { listOf(if (it == songs[0].artist) ofTheLead else genre(it)) }
        }
        val service = service(songs, yearOf(songs) + tonight(songs[0]), similar = source)
        val told = songs.map { it.copy(genre = genre(it.artist!!)) }
        val before = service.ofGenre(told, songs[0], "Genre 0")
        assertTrue("$before", before >= 10)
        ofTheLead = "Genre 3"
        now += 11 * 60_000L
        val after = service.ofGenre(told, songs[0], "Genre 3")
        assertTrue("$after", after >= 10)
    }

    // What is called new

    @Test
    fun `only a song never begun is called new, in For you and after a queue`() = runBlocking {
        val songs = many(artists = 60, each = 5, genres = 7)
        val year = yearOf(songs)
        // Every other song without a play was begun once and left at once, long enough ago to rest no more.
        val begun = (songs - year.mapTo(HashSet()) { play -> songs.first { it.ref == play.song } }).filterIndexed { i, _ -> i % 2 == 0 }
        val skipped = begun.mapIndexed { i, song -> play(song, now - (100 + i) * day).copy(counted = false, heardMs = 3_000, coveredMs = 3_000, end = PlayEnded(PlayEnd.NEXT, 3_000)) }
        val service = service(songs, skipped + year + tonight(songs[0]), Adventure.DISCOVER)
        for ((said, picks) in mapOf("Autoplay" to service.batches(listOf(songs[0])), "For you" to List(20) { service.forYou().picks.also { now += day } })) {
            val (new, more) = picks.flatten().let { all -> all.filter { it.reason is Reason.NewFrom } to all.filter { it.reason is Reason.MoreFrom } }
            assertEquals("$said: called new, though begun", emptyList<Song>(), new.map { it.song }.filter { it in begun })
            assertTrue("$said: ${new.size} called new, ${more.count { it.song in begun }} begun ones more", new.isNotEmpty() && more.any { it.song in begun })
        }
    }

    // Lyrics are for Keep this mood alone

    /** A queue whose Smart shuffle has places for suggestions. */
    private fun shuffled(songs: List<Song>) = QueueBook().play(songs.map { it.ref }, 0, source, now).book.cycleShuffle(Random(1)).cycleShuffle(Random(1)).current!!

    @Test
    fun `no everyday suggestion looks at a song's lyrics, only Keep this mood does`() = runBlocking {
        val songs = many(artists = 60, each = 5, genres = 7)
        val asked = ArrayList<String>()
        val service = service(songs, yearOf(songs) + tonight(songs[0]), lyrics = { song -> asked += song.path; null })
        suspend fun asksNothing(said: String, given: suspend () -> Int) {
            assertTrue("set-up: $said gives songs", given() > 0)
            assertEquals("$said: songs whose lyrics were asked for", 0, asked.size)
        }
        asksNothing("For you") { service.forYou().picks.size }
        asksNothing("the weekly mix") { (service.weekly() as WeeklyMix.Made).picks.size }
        asksNothing("More like this") { service.moreLike(Seed.OfSong(songs[0]), Basis.entries.toSet()).picks.size }
        asksNothing("Autoplay") { service.autoplay(songs.take(1), setOf(songs[0].path)).size }
        asksNothing("Smart shuffle") { service.feed(shuffled(songs.take(12)), Repeat.OFF, autoplay = false).sumOf { it.songs.size } }
        assertTrue(service.moodPicks(MoodSession.start(songs[0].path), listOf(songs[0].ref), setOf(songs[0].path), 3, 0).isNotEmpty())
        assertTrue("Keep this mood asked", asked.isNotEmpty())
    }

    @Test
    fun `a mood kept before changes no pick, nor does a pick before change a mood`() = runBlocking {
        val songs = many(artists = 60, each = 5, genres = 7)
        val number = songs.withIndex().associate { (i, song) -> song.path to i }
        // The same numbers for each asking, whatever was asked before.
        val dice = object : Random() {
            var from = Random(7)
            override fun nextBits(bitCount: Int): Int = from.nextBits(bitCount)
        }
        fun service() = service(songs, yearOf(songs) + tonight(songs[0]), lyrics = { song -> Script.ARABIC.takeIf { number.getValue(song.path) % 2 == 1 } }, random = dice)
        suspend fun Suggestions.picks(): List<String> {
            dice.from = Random(7)
            return autoplay(songs.take(1), setOf(songs[0].path)).map { it.song.path } + feed(shuffled(songs.take(12)), Repeat.OFF, autoplay = false).flatMap { it.songs }.map { it.second.path }
        }
        suspend fun Suggestions.mood(): List<Pair<String, Double>> {
            dice.from = Random(7)
            return moodPicks(MoodSession.start(songs[0].path), listOf(songs[0].ref), setOf(songs[0].path), 3, 0).map { it.song.path to it.chance }
        }
        val (moodFirst, picksFirst) = service() to service()
        val mood = moodFirst.mood()
        val picks = picksFirst.picks()
        assertTrue("set-up", mood.size == 3 && picks.size > AUTOPLAY_SONGS)
        assertEquals("the picks after a mood", picks, moodFirst.picks())
        assertEquals("a mood after the picks", mood, picksFirst.mood())
    }

    // The setting's shares

    /**
     * [songs] as somebody has them after a year: of every 15, [loved] played lately, 2 loved and gone quiet, the others new. Each
     * time round over ten days in another order, so no song follows another often.
     */
    private fun yearOf(songs: List<Song>, loved: Int = 11): List<LoggedPlay> = songs.flatMapIndexed { i, song ->
        fun rounds(times: Int, daysAgo: Int) = List(times) { play(song, now - (daysAgo + it * 12) * day - (i * listOf(7L, 11L, 13L, 17L, 19L)[it] % songs.size) * 10 * day / songs.size) }
        when (i * 7 % 15) {
            in 0 until loved -> rounds(3, daysAgo = 2)
            loved, loved + 1 -> rounds(5, daysAgo = 200)
            else -> emptyList()
        }
    }

    private fun assertShares(said: String, batches: List<List<Pick>>, vararg expected: Double) {
        val means = Bucket.entries.map { bucket -> batches.mean { it.bucket == bucket } }
        means.zip(expected.toList()).forEachIndexed { i, (mean, share) -> assertNear("$said, ${Bucket.entries[i]} of $means", share, mean, 0.7) }
    }

    @Test
    fun `300 songs after a year still give each setting's loved, quiet and new songs`() {
        val songs = many(artists = 60, each = 5, genres = 7)
        val lead = songs[0]
        for ((adventure, kinds) in listOf(Adventure.FAMILIAR to listOf(16.0, 3.0, 1.0), Adventure.MIX to listOf(14.0, 3.0, 3.0), Adventure.DISCOVER to listOf(10.0, 4.0, 6.0))) {
            val batches = service(songs, yearOf(songs) + tonight(lead), adventure).batches(listOf(lead))
            println("picking: 300 songs, $adventure: ${Bucket.entries.map { kind -> batches.mean { it.bucket == kind } to batches.mean { it.bucket == kind && it.led != null } }} (of each kind, close of those)")
            assertShares("$adventure", batches, *kinds.toDoubleArray())
        }
    }

    @Test
    fun `7,500 songs give each setting's loved, quiet and new songs, and as many close ones as it says`() {
        val songs = many(artists = 750, each = 10, genres = 20)
        val lead = songs[0]
        val plays = yearOf(songs) + tonight(lead)
        for ((adventure, kinds, close) in listOf(Triple(Adventure.FAMILIAR, listOf(16.0, 3.0, 1.0), 18.0), Triple(Adventure.MIX, listOf(14.0, 3.0, 3.0), 15.0), Triple(Adventure.DISCOVER, listOf(10.0, 4.0, 6.0), 10.0))) {
            val batches = service(songs, plays, adventure).batches(listOf(lead), times = 30)
            assertShares("$adventure", batches, *kinds.toDoubleArray())
            val near = batches.mean { it.song.genre == lead.genre }
            println("picking: 7,500 songs, $adventure: $near of the leading genre")
            assertNear("$adventure, close", close, near, 1.0)
        }
    }

    @Test
    fun `an artist with 300 songs that leads does not fill the places`() {
        val own = (0 until 300).map { made("Own $it", "Kestrel", "Genre 0") }
        // In the smaller library the artist has more songs than there are places for close ones.
        for (others in listOf(many(artists = 720, each = 10, genres = 20), many(artists = 140, each = 5, genres = 7))) {
            val songs = own + others
            val batches = service(songs, yearOf(songs) + tonight(own[0])).batches(listOf(own[0]), times = 40)
            val counts = batches.map { picks -> picks.count { it.song.artist == "Kestrel" } }.sorted()
            println("picking: an artist with 300 songs of ${songs.size} leads: ${counts[counts.size / 2]} of 20 in the middle, ${counts.last()} at most")
            assertTrue("$counts", counts.last() <= 5)
            assertNear("of ${songs.size}, close ones", 15.0, batches.mean { it.led != null }, 1.0)
        }
    }

    /** [times] batches of Autoplay's after [kept], the last of which plays, as they come into the queue: each song's path, and whether it is said to go with one that leads. */
    private suspend fun Suggestions.fed(kept: List<Song>, times: Int = 40): List<List<Pair<String, Boolean>>> {
        val queue = QueueBook().play(kept.map { it.ref }, kept.lastIndex, source, now).book.current!!
        return List(times) {
            feed(queue, Repeat.OFF, autoplay = true).single().songs.map { (_, song) -> song.path to queueReason(queue.id, song.path).let { it is Reason.SameArtistAs || it is Reason.SameGenreAs } }
                .also { assertEquals(AUTOPLAY_SONGS, it.size) }
        }
    }

    private fun List<List<Pair<String, Boolean>>>.close(): Double = sumOf { batch -> batch.count { it.second } }.toDouble() / size

    private val closeOf20 = listOf(Adventure.FAMILIAR to 18.0, Adventure.MIX to 15.0, Adventure.DISCOVER to 10.0)

    @Test
    fun `with a favourite artist of many songs leading, as many songs are close as the setting says`() = runBlocking {
        val said = ArrayList<String>()
        val wrong = ArrayList<String>()
        for ((own, all, loved) in listOf(Triple(40, 500, 5), Triple(25, 300, 11))) {
            val songs = (0 until own).map { made("Own $it", "Kestrel", "Genre 0") } + many(artists = (all - own) / 5, each = 5, genres = 7)
            for (leads in listOf(1, 4)) for ((adventure, close) in closeOf20) {
                val kept = songs.take(leads)
                val batches = service(songs, yearOf(songs, loved) + tonight(*kept.toTypedArray()), adventure).fed(kept)
                val most = batches.maxOf { batch -> batch.count { "Kestrel" in it.first } }
                val line = "$all songs, $own by the artist, $leads lead, $adventure: ${batches.close()} close of $close, at most $most by the artist"
                said += line
                // 40 batches: the mean of what is drawn by chance is out by less than 0.1.
                if (abs(batches.close() - close) > 1.0 || most > 5) wrong += line
            }
        }
        println("picking: $said")
        assertEquals("not as many", emptyList<String>(), wrong)
    }

    @Test
    fun `in a library by one artist every song is close to the one that leads`() = runBlocking {
        val songs = (0 until 300).map { made("Own $it", "Kestrel", "Genre 0") }
        for ((adventure, close) in closeOf20) assertNear("$adventure", 20.0, service(songs, yearOf(songs) + tonight(songs[0]), adventure).fed(songs.take(1), times = 10).close(), 0.0)
    }

    @Test
    fun `a song that leads and that no song is close to leaves its places to the others that lead`() = runBlocking {
        val lone = made("Lone", "Halden", "Dream pop")
        val songs = many(artists = 60, each = 5, genres = 4) + lone
        val wrong = ArrayList<String>()
        for ((said, kept) in listOf("the last of four" to listOf(songs[0], songs[5], songs[10], lone), "the first of two" to listOf(lone, songs[0]))) {
            for ((adventure, close) in closeOf20) {
                val mean = service(songs, yearOf(songs) + tonight(*kept.toTypedArray()), adventure).fed(kept).close()
                if (abs(mean - close) > 1.0) wrong += "$said, $adventure: $mean close of $close"
            }
        }
        assertEquals("not as many", emptyList<String>(), wrong)
    }

    @Test
    fun `of two songs that lead the second brings songs of its own besides those the first one brought`() = runBlocking {
        // Of every 15 songs 5 are loved: the first 30 hold the 10 the last song kept brings, and the other is still more like them.
        val songs = (0 until 300).map { made("Song $it", "Artist $it", if (it < 150) "Genre 0" else "Genre 1", year = if (it < 30) 2000 else null) }
        val kept = listOf(made("Before", "Wren", "Genre 0", year = 2000), made("Last", "Auk", "Genre 0", year = 2003))
        val mean = service(songs + kept, yearOf(songs, loved = 5) + tonight(*kept.toTypedArray()), Adventure.FAMILIAR).fed(kept).close()
        assertNear("close at Familiar", 18.0, mean, 1.0)
    }

    @Test
    fun `in a library of albums over the years, by artists of two genres, as many songs are close as the setting says`() = runBlocking {
        val songs = (0 until 100).flatMap { a ->
            (0 until 10).map { n -> made("Song $a $n", "Artist $a", "Genre ${if (n < 5) a % 10 else (a * 3 + 4) % 10}", year = 1980 + (a * 7 + n / 5 * 6) % 45).copy(album = "Album $a ${n / 5}") }
        }
        val wrong = ArrayList<String>()
        for (kept in listOf(songs.take(1), listOf(songs[0], songs[115], songs[237], songs[359]))) for ((adventure, close) in closeOf20) {
            val mean = service(songs, yearOf(songs, loved = 5) + tonight(*kept.toTypedArray()), adventure).fed(kept).close()
            val line = "albums and years, ${kept.size} lead, $adventure: $mean close of $close"
            println("picking: $line")
            if (abs(mean - close) > 0.5) wrong += line
        }
        assertEquals("not as many", emptyList<String>(), wrong)
    }

    @Test
    fun `songs whose tag says the genre is unknown have no genre in common`() {
        val said = listOf("Other", "Unknown", "unknown genre", "<unknown>", "None").associateWith { tag ->
            val songs = (0 until 60).flatMap { a -> (0 until 2).map { made("Song $a $it", "Artist $a", tag) } }
            service(songs, tonight(songs[0])).batches(listOf(songs[0]), times = 5).sumOf { batch -> batch.count { it.reason is Reason.SameGenreAs } }
        }
        assertEquals(said.mapValues { 0 }, said)
    }

    // Picked again after a song the user chose

    /**
     * How often what waits is picked again in an evening of 60 songs with a tap at a third of them: half on a song that
     * waits, the others on one of the person's own, mostly of two genres, a few of those in a queue of its own. With it how
     * many songs were tapped, how many of those are none that waited, and how many of these not close to the song before.
     */
    private suspend fun pickedAgain(seed: Int): List<Int> {
        val dice = Random(seed)
        val songs = many(artists = 150, each = 4, genres = 10)
        val log = FakePlayLog(yearOf(songs).sortedBy { it.startedAt })
        val service = service(songs, emptyList(), log = log)
        fun own() = generateSequence { songs[dice.nextInt(songs.size)] }.first { dice.nextDouble() < if (it.genre in listOf("Genre 0", "Genre 1")) 1.0 else 0.15 }
        var book = QueueBook().play(listOf(own().ref), 0, source, now).book
        var tapped = true
        var again = 0
        val alike = Likeness(Library.of(songs, Settings()), emptyMap(), emptyMap(), emptyMap())
        fun song(item: QueueItem) = songs.single { it.path == item.song.path }
        var (taps, chosen, far) = listOf(0, 0, 0)
        repeat(60) { n ->
            val before = book.current!!
            if (n > 0) {
                val how = dice.nextDouble()
                tapped = how < 0.35
                book = when {
                    how < 0.17 -> book.jump(before.id, before.index + 1 + dice.nextInt(before.items.size - before.index - 1), now).book
                    how < 0.28 -> (book.playNext(listOf(own().ref), source, now)?.book ?: book).jump(before.id, before.index + 1, now).book
                    how < 0.35 -> book.play(listOf(own().ref), 0, source, now).book
                    else -> book.jump(before.id, before.index + 1, now).book
                }
            }
            val item = book.current!!.current!!
            val chose = item.uid.takeIf { tapped }
            if (n > 0 && tapped) {
                taps++
                if (item.suggested == null) {
                    chosen++
                    if (!alike.close(song(before.current!!), song(item))) far++
                }
            }
            fun QueueBook.fed(feeds: List<Feed>) = feeds.fold(this) { fed, feed -> fed.suggest(feed.queueId, feed.songs, feed.by) }
            val waited = book.current!!.run { items.drop(index + 1) }.any { it.suggested != null }
            book = book.fed(service.feed(book.current!!, Repeat.OFF, autoplay = true, chose = chose))
            val by = if (tapped) StartedBy.PICKED else if (item.suggested != null) StartedBy.SUGGESTED else StartedBy.AUTO
            val whole = LoggedPlay(item.song, now, 200_000, true, PlayStart(by, SourceKind.PLAYLIST, false, null, suggested = item.suggested), 180, PlayEnded(PlayEnd.FINISHED, 200_000))
            log.plays += whole.copy(heardMs = 30_000, counted = false, end = null)
            now += 30_000
            // What was all picked for this song isn't looked at for it again (SuggestionsPart.looked).
            if (waited && service.strayed(book.current!!, chose) == true) {
                again++
                book = book.unsuggest(book.current!!.id, Suggested.AUTOPLAY)
                book = book.fed(service.feed(book.current!!, Repeat.OFF, autoplay = true, chose = chose))
            }
            log.plays[log.plays.lastIndex] = whole
            now += 170_000
        }
        return listOf(again, taps, chosen, far)
    }

    @Test
    fun `an evening of tapping about has what waits picked again a few times, not at every tap`() = runBlocking {
        val times = (1..20).map { pickedAgain(it) }
        println("picking: evenings of 60 songs, each picked again, tapped, of those chosen, of those far from the one before: $times")
        assertTrue("$times", times.map { it[0] }.average() in 2.0..7.0)
    }

    // Smart shuffle, one place at a time

    @Test
    fun `right after a song of a favourite artist of many songs, Smart shuffle's one place is close as often as the setting says`() = runBlocking {
        val songs = (0 until 200).map { made("Own $it", "Kestrel", "Genre 0") } + many(artists = 100, each = 5, genres = 7)
        val queued = listOf(songs[0]) + many(artists = 8, each = 1, genres = 1, name = "Queued").take(startOf(Adventure.MIX).oneIn).map { it.copy(genre = "Genre 20") }
        val service = service(songs + queued.drop(1), yearOf(songs, loved = 5))
        val queue = QueueBook().play(queued.map { it.ref }, 0, source, now).book.cycleShuffle(Random(1)).cycleShuffle(Random(1)).current!!
        assertEquals("set-up: the artist's song plays", songs[0].path, queue.current!!.song.path)
        val put = List(400) { service.feed(queue, Repeat.OFF, autoplay = false, chose = queue.current!!.uid).single().songs.single().second.path.let { it to service.queueReason(queue.id, it) } }
        assertTrue("none of the artist's again so soon", put.none { (path) -> "Kestrel" in path })
        val close = put.count { (_, reason) -> reason == Reason.SameGenreAs(songs[0].path) } / 400.0
        // Of 400 draws a share is out by 0.07 about once in a thousand times.
        assertNear("close", 0.75, close, 0.07)
    }

    @Test
    fun `Smart shuffle's one place is a quiet or a new song by the setting's own split of the two`() = runBlocking {
        val songs = many(artists = 300, each = 5, genres = 10)
        val queued = many(artists = 8, each = 1, genres = 1, name = "Queued")
        for ((adventure, quiet) in listOf(Adventure.FAMILIAR to 0.65, Adventure.MIX to 0.5, Adventure.DISCOVER to 0.4)) {
            val service = service(songs + queued, yearOf(songs), adventure)
            val queue = QueueBook().play(queued.take(startOf(adventure).oneIn + 1).map { it.ref }, 0, source, now).book.cycleShuffle(Random(1)).cycleShuffle(Random(1)).current!!
            val taste = service.taste()!!
            val put = List(400) { service.feed(queue, Repeat.OFF, autoplay = false).single().songs.single().second.path }
            // Of 400 draws a share is out by 0.1 once in 20,000 times.
            assertNear("$adventure", quiet, put.count { bucketOf(taste, it) == Bucket.REDISCOVER } / 400.0, 0.1)
        }
    }

    // Close by how they sound

    /** Two albums of 5 songs by each of [artists] artists, the genre by artist out of [genres] of one family. */
    private fun records(artists: Int, genres: Int = 10): List<Song> =
        (0 until artists).flatMap { a -> (0 until 10).map { n -> made("Song $a $n", "Artist $a", "Genre ${a % genres} rock", album = "Album $a ${n / 5}") } }

    /** Which of [of] sounds the album of [song], one of [records], has: in every genre there are several. */
    private fun kind(song: Song, of: Int = 24): Int = song.album!!.split(' ').let { (_, artist, n) -> (artist.toInt() * 2 + n.toInt()) * 7 % of }

    private fun closeBySound(songs: List<Song>, sounds: Map<String, SoundPoint>): Pair<Likeness, CloseBySound> {
        val library = Library.of(songs, Settings())
        val likeness = Likeness(library, emptyMap(), emptyMap(), emptyMap())
        return likeness to CloseBySound(library, sounds, likeness)
    }

    @Test
    fun `after a song come some that only sound like it, and each says so`() {
        val songs = records(150)
        val lead = songs[0]
        val sounds = madeSounds(songs) { kind(it) }
        val batches = service(songs, tonight(lead), Adventure.FAMILIAR, sound = { sounds }).batches(listOf(lead), times = 100)
        val picks = batches.flatten().filter { it.reason is Reason.SoundsLike }
        // About 20 songs by sound beside the 150 by tags: one or two of a batch's 18 close ones. 100 batches: out by 0.4 at most.
        assertTrue("${picks.size} in 100 batches", picks.size in 30..300)
        assertEquals("no other song is named", setOf(Reason.SoundsLike(lead.path) to lead.path), picks.mapTo(HashSet()) { it.reason to it.led })
        val its = picks.map { it.song }.distinct()
        // Of 1,500 songs one or two are as near by chance.
        assertTrue("${its.count { kind(it) == kind(lead) }} of ${its.size} sound like it", its.count { kind(it) == kind(lead) } >= its.size * 0.7)
        assertEquals("a song close by its tags says those", emptyList<Song>(), its.filter { it.artist == lead.artist })
        assertTrue("those are still most", batches.mean { it.reason is Reason.SameGenreAs || it.reason is Reason.SameArtistAs } >= 14)
    }

    @Test
    fun `Smart shuffle too puts in songs that only sound like the one that leads`() = runBlocking {
        val songs = records(150)
        val lead = songs[0]
        val sounds = madeSounds(songs) { kind(it) }
        val queued = many(artists = 12, each = 1, genres = 12, name = "Queued")
        val service = service(songs + queued, tonight(lead), Adventure.FAMILIAR, sound = { sounds })
        val queue = shuffled(queued)
        val put = List(400) { service.feed(queue, Repeat.OFF, autoplay = false).flatMap { it.songs } }.flatten().map { (_, song) -> song.path to service.queueReason(queue.id, song.path) }.filter { it.second is Reason.SoundsLike }
        // Of 400 or more songs, 9 of 10 close, about one in 12 of those by sound.
        assertTrue("${put.size}", put.size >= 8)
        assertEquals(setOf<Reason?>(Reason.SoundsLike(lead.path)), put.mapTo(HashSet()) { it.second })
    }

    @Test
    fun `where the sounds tell nothing every pick is the one it is without them`() = runBlocking {
        for (artists in listOf(30, 150, 750)) {
            val songs = records(artists)
            val said = ArrayList<Pair<Boolean, Int>>()
            val blind = madeSounds(songs) { null }
            suspend fun picks(service: Suggestions): List<Any> {
                val queue = shuffled(songs.filterIndexed { i, _ -> i % (songs.size / 12) == 0 })
                return service.batches(listOf(songs[0]), times = 3) + List(10) { service.feed(queue, Repeat.OFF, autoplay = false).map { feed -> feed.songs.map { (after, song) -> Triple(after, song, service.queueReason(queue.id, song.path)) } } }
            }
            val plays = yearOf(songs) + tonight(songs[0])
            val without = picks(service(songs, plays))
            assertEquals("${songs.size} songs", without, picks(service(songs, plays, sound = { blind }, soundSays = { speaks, pairs -> said += speaks to pairs })))
            assertEquals("${songs.size} songs: worked out once", listOf(false to if (artists == 30) 600 else 2_000), said)
        }
    }

    @Test
    fun `sound has a say from 30 pairs of one album and artist on, two recordings of a title and songs by nobody left out`() = runBlocking {
        val alone = (0 until 300).map { made("Alone $it", "Alone $it", "Genre ${it % 10}", album = "Alone $it") }
        val none = (0 until 40).flatMap { a ->
            listOf(
                made("Twice $a", "Twin $a", "Genre 0", album = "Twin $a"), made("Twice $a (Live)", "Twin $a", "Genre 0", album = "Twin $a"),
                made("Nobody $a 1", "Unknown artist", "Genre 0", album = "Loose $a"), made("Nobody $a 2", "Unknown artist", "Genre 0", album = "Loose $a"),
                made("Several $a 1", "Various Artists", "Genre 0", album = "Hits $a"), made("Several $a 2", "Various Artists", "Genre 0", album = "Hits $a"),
                made("Mixed $a 1", "Guest $a", "Genre 0", album = "Mixed $a", albumArtist = "Various Artists"), made("Mixed $a 2", "Host $a", "Genre 0", album = "Mixed $a", albumArtist = "Various Artists"),
            )
        }
        for (pairs in listOf(29, 30)) {
            val songs = alone + none + (0 until pairs).flatMap { a -> listOf("First $a", "Second $a").map { made(it, "Pair $a", "Genre ${a % 10}", album = "Pair $a") } }
            val sounds = madeSounds(songs, much = 3.0) { it.album }
            val said = ArrayList<Pair<Boolean, Int>>()
            service(songs, tonight(songs[0]), sound = { sounds }, soundSays = { speaks, its -> said += speaks to its }).autoplay(listOf(songs[0]), setOf(songs[0].path))
            assertEquals(listOf((pairs == 30) to pairs), said)
        }
    }

    @Test
    fun `sound has a say only when the middle pair of an album is nearer than 9 in 10 pairs of any songs`() {
        // Of 4 sounds a quarter of all pairs share one: an album's middle pair is nearer than some 87 in 100.
        val few = records(30).let { songs -> closeBySound(songs, madeSounds(songs, much = 3.0) { kind(it, of = 4) }).second }
        assertEquals(false to 600, few.speaks to few.pairs)
        // Of 24, faint ones: nearer than some 94 in 100.
        val faint = records(150).let { songs -> closeBySound(songs, madeSounds(songs, much = 0.7) { kind(it) }).second }
        assertEquals(true to 2_000, faint.speaks to faint.pairs)
    }

    @Test
    fun `close by sound are the nearest 3 in 100 of the songs heard, by the sound's part of the likeness Keep this mood has`() {
        val songs = records(30)
        val all = madeSounds(songs, much = 3.0) { kind(it, of = 8) }
        for ((heard, most) in listOf(all to 9, all.filterKeys { path -> path.removeSuffix(".mp3").last().digitToInt() % 2 == 0 } to 4)) {
            val (likeness, sounds) = closeBySound(songs, heard)
            val both = SoundLikeness(likeness) { heard[it.path] }
            val leaders = songs.filter { it.path in heard }
            assertEquals(most, leaders.maxOf { sounds.to(it).size })
            for (lead in leaders) {
                val near = leaders.filter { it != lead }.associate { it.path to both.sim(lead, it) - 0.35 * likeness.sim(lead, it) }.entries.sortedByDescending { it.value }
                val its = sounds.to(lead).entries.toList()
                assertEquals(near.take(its.size).map { it.key }, its.map { it.key })
                its.zip(near).forEach { (one, other) -> assertEquals(other.value, one.value, 1e-9) }
            }
            assertEquals("a song never heard has none", emptySet<Int>(), (songs - leaders.toSet()).mapTo(HashSet()) { sounds.to(it).size } - 0)
        }
    }

    @Test
    fun `no song is close by sound that is farther than an album's middle pair, or no nearer than chance makes one`() {
        val songs = records(150)
        // Faint sounds: an album's songs are nearer than most, and still no nearer than some are by chance.
        val faint = closeBySound(songs, madeSounds(songs, much = 0.7) { kind(it) }).second
        val near = songs.filterIndexed { i, _ -> i % 5 == 0 }.flatMap { lead -> faint.to(lead).keys.map { path -> kind(songs.single { it.path == path }) == kind(lead) } }
        // Without that, 6 in 10 are of its sound.
        assertTrue("${near.count { it }} of ${near.size}", near.size >= 300 && near.count { it } >= near.size * 0.85)

        // Each album its own sound, near that of a tenth of the others: only the album's own are as near as its songs are to each other.
        val own = madeSounds(songs, much = 3.0) { it.album }
        val family = madeSounds(songs, seed = 6, much = 4.0) { kind(it, of = 10) }
        val both = songs.associate { song ->
            val (one, other) = own.getValue(song.path) to family.getValue(song.path)
            song.path to SoundPoint(FloatArray(64) { one.vector[it] + other.vector[it] }, (one.valence + other.valence) / sqrt(2.0), (one.arousal + other.arousal) / sqrt(2.0))
        }
        val sounds = closeBySound(songs, both).second
        val its = songs.filterIndexed { i, _ -> i % 5 == 0 }.flatMap { lead -> sounds.to(lead).keys.map { path -> songs.single { it.path == path }.album == lead.album } }
        assertTrue("set-up", its.size >= 200)
        assertTrue("${its.count { !it }} of ${its.size} of other albums", its.count { !it } <= its.size * 0.1)
    }

    @Test
    fun `what sound adds weighs a fifth of the songs heard that are close by their tags, each by the larger of its two likenesses`() {
        // Five songs an artist: each takes a place.
        val songs = records(150, genres = 50).filter { it.album!!.endsWith(" 0") }
        val lead = songs[0]
        val heard = madeSounds(songs) { it.artist!!.removePrefix("Artist ").toInt() % 24 }.filterKeys { path -> path.removeSuffix(".mp3").last().digitToInt() % 2 == 0 }
        val (likeness, sounds) = closeBySound(songs, heard)
        val library = sounds.library
        val pools = pools(Taste.of(emptyList(), library, emptyMap(), now, amman), library, setOf(lead.path))
        val without = closest(pools, likeness, listOf(Leader(lead)), Random(1)).discover.associateBy { it.song.path }
        val with = closest(pools, likeness, listOf(Leader(lead)), Random(1), sounds).discover.associateBy { it.song.path }
        val both = SoundLikeness(likeness) { heard[it.path] }

        val (tags, others) = without.values.partition { it.close }
        assertTrue("every song close by its tags is so still", tags.all { with.getValue(it.song.path).close })
        val added = others.map { with.getValue(it.song.path) }.filter { it.close }
        assertTrue("set-up: ${added.size} added", added.isNotEmpty())
        val own = pools.discover.associate { it.song.path to it.weight }
        added.forEach { assertEquals(own.getValue(it.song.path) * max(likeness.sim(lead, it.song), both.sim(lead, it.song)), it.weight, 1e-9) }
        // One close both ways, more alike by its tags, keeps that likeness.
        val either = tags.filter { it.song.path in sounds.to(lead) }
        assertTrue("set-up: ${either.size}", either.isNotEmpty() && either.all { likeness.sim(lead, it.song) > both.sim(lead, it.song) })
        either.forEach { assertEquals(it.song.title, own.getValue(it.song.path) * likeness.sim(lead, it.song), with.getValue(it.song.path).weight, 1e-9) }
        val gained = tags.sumOf { with.getValue(it.song.path).weight - it.weight } + added.sumOf { it.weight }
        val most = 0.2 * tags.filter { it.song.path in heard }.sumOf { it.weight }
        // As far as it goes: what is left has no room for the least of them.
        assertTrue("$gained of $most", gained <= most + 1e-9 && gained > most - own.values.max())
        assertTrue("set-up: some were left out", sounds.to(lead).keys.any { !with.getValue(it).close })

        // Another artist's, close by its tags, that sounds just as the one that leads: more alike by its sound, it has that likeness.
        val just = tags.first { it.song.artist != lead.artist }.song
        val nearer = heard + (just.path to heard.getValue(lead.path))
        val bySound = SoundLikeness(likeness) { nearer[it.path] }.sim(lead, just)
        assertTrue("set-up: $bySound", bySound > likeness.sim(lead, just))
        val raised = closest(pools, likeness, listOf(Leader(lead)), Random(1), closeBySound(songs, nearer).second).discover.single { it.song == just }
        assertEquals("close both ways, more alike by its sound", own.getValue(just.path) * bySound, raised.weight, 1e-9)
    }

    @Test
    fun `what sound adds weighs a fifth of the songs that take a place, at most 5 an artist, however many an artist has`() {
        val songs = records(150, genres = 50) + (2 until 22).flatMap { album -> (0 until 5).map { made("More $album $it", "Artist 0", "Genre 0 rock", album = "Album 0 $album") } }
        val lead = songs[0]
        val heard = madeSounds(songs) { kind(it) }
        val (likeness, sounds) = closeBySound(songs, heard)
        val pools = pools(Taste.of(emptyList(), sounds.library, emptyMap(), now, amman), sounds.library, setOf(lead.path))
        val (without, with) = listOf(null, sounds).map { by -> closest(pools, likeness, listOf(Leader(lead)), Random(1), by).discover.filter { it.close } }
        val gained = with.sumOf { it.weight } - without.sumOf { it.weight }
        val most = 0.2 * without.groupBy { it.song.artist }.values.sumOf { its -> its.map { it.weight }.sortedDescending().take(5).sum() }
        val batches = service(songs, tonight(lead), sound = { heard }).batches(listOf(lead), times = 100)
        println("picking: by sound, an artist with 110 songs leads: ${with.size - without.size} beside ${without.size}, ${batches.mean { it.reason is Reason.SoundsLike }} of a batch, ${batches.mean { it.close }} close")
        assertTrue("set-up: ${with.size - without.size} added", with.size > without.size)
        assertTrue("$gained of $most", gained <= most + 1e-9)
    }

    @Test
    fun `a song close by its tags stays with the song it goes with by them, whatever it sounds like`() {
        val songs = records(150, genres = 30)
        // The one that leads most sounds like 15 songs of the other's genre.
        val (first, second) = songs[0] to songs[420]
        val leaders = listOf(Leader(first), Leader(second, 0.5))
        val (likeness, sounds) = closeBySound(songs, madeSounds(songs, much = 2.0) { kind(it) })
        val pools = pools(Taste.of(emptyList(), sounds.library, emptyMap(), now, amman), sounds.library, leaders.mapTo(HashSet()) { it.song.path })
        fun led(sounds: CloseBySound?) = closest(pools, likeness, leaders, Random(1), sounds).discover.filter { it.close }.associate { it.song.path to it.led!!.path }
        val (without, with) = led(null) to led(sounds)
        assertTrue("set-up", without.count { (path, by) -> by == second.path && path in sounds.to(first) } > 0)
        assertEquals(without, with.filterKeys { it in without })
        assertEquals("both bring songs by sound", 2, (with - without.keys).values.distinct().size)
    }

    @Test
    fun `a copy of the song that leads does not come in for sounding like it, nor does it take the place of a song that does`() {
        val songs = records(30)
        val all = madeSounds(songs, much = 3.0) { kind(it, of = 8) }
        val lead = closeBySound(songs, all).second.let { sounds -> songs.first { sounds.to(it).size == 9 } }
        val copies = listOf(lead.title, "${lead.title} (Live)", "${lead.title} - Remastered 2011", "${lead.title.uppercase()} (feat. Rook)").mapIndexed { i, title -> made(title, "Unknown artist", "Genre ${20 + i} rock") }
        val heard = all + copies.associate { it.path to all.getValue(lead.path) }
        val picks = service(songs + copies, tonight(lead), Adventure.FAMILIAR, sound = { heard }).batches(listOf(lead), times = 100).flatten().filter { it.reason is Reason.SoundsLike }
        assertTrue("set-up: others come", picks.any { it.song !in copies })
        assertEquals(emptyList<String>(), picks.map { it.song }.filter { it in copies }.map { it.title }.distinct())
        val near = closeBySound(songs + copies, heard).second.to(lead).keys
        assertEquals(9 to emptyList<String>(), near.size to copies.map { it.path }.filter { it in near })
    }

    @Test
    fun `a copy is known by its title however the file has it, and two songs of an artist whose files start with the name are no copies`() {
        val songs = records(30)
        val all = madeSounds(songs, much = 3.0) { kind(it, of = 8) }
        val lead = closeBySound(songs, all).second.let { sounds -> songs.first { sounds.to(it).size == 9 } }
        // As an untagged file has it: its title is the file's name.
        val copies = listOf("04. ${lead.title}", "04 ${lead.title}", "${lead.title} - Official Audio", "${lead.artist} - ${lead.title}", "${lead.title} - ${lead.artist}", "${lead.artist} - ${lead.title} (Live)", "${lead.title} (feat. Auk) - Live")
            .mapIndexed { i, title -> made(title, "Unknown artist", "Genre ${20 + i} rock") }
        val near = closeBySound(songs + copies, all + copies.associate { it.path to all.getValue(lead.path) }).second.to(lead).keys
        assertEquals(9 to emptyList<String>(), near.size to copies.filter { it.path in near }.map { it.title })

        val (tagged, forever, wire) = listOf(made("Paper Sky", "Kestrel", "Genre 20 rock"), made("Kestrel - Live Forever", "Unknown artist", "Genre 20 rock"), made("Kestrel - Live Wire", "Unknown artist", "Genre 20 rock"))
        val heard = all + listOf(tagged, forever, wire).associate { it.path to all.getValue(lead.path) }
        assertTrue("two songs of Kestrel's", wire.path in closeBySound(songs + tagged + forever + wire, heard).second.to(forever))

        val remasters = listOf("Harrow", "Halden").map { made("$it - 2015 Remaster", it, "Genre 20 rock") }
        assertTrue("two self-titled songs", remasters[1].path in closeBySound(songs + remasters, all + remasters.associate { it.path to all.getValue(lead.path) }).second.to(remasters[0]))
        val harrow = made("Harrow", "Harrow", "Genre 20 rock")
        assertEquals("a version of a self-titled song", listOf(remasters[1].path), closeBySound(songs + harrow + remasters, all + (remasters + harrow).associate { it.path to all.getValue(lead.path) }).second.to(harrow).keys.filter { path -> remasters.any { it.path == path } })
        val live = listOf("Kestrel - Live Forever", "Live Forever").map { made(it, "Kestrel", "Genre 20 rock") }
        assertEquals("the artist's own", emptyList<String>(), closeBySound(songs + live, all + live.associate { it.path to all.getValue(lead.path) }).second.to(live[0]).keys.filter { it == live[1].path })

        val (sky, harbour) = listOf("Copper Sky", "Slow Harbour").map { made("Kestrel feat. Auk - $it", "Unknown artist", "Genre 20 rock") }
        assertTrue("two songs of Kestrel's with a guest", harbour.path in closeBySound(songs + sky + harbour, all + listOf(sky, harbour).associate { it.path to all.getValue(lead.path) }).second.to(sky))
    }

    @Test
    fun `what follows the dash is a version only when it says nothing else`() {
        val songs = records(30)
        val all = madeSounds(songs, much = 3.0) { kind(it, of = 8) }
        val lead = closeBySound(songs, all).second.let { sounds -> songs.first { sounds.to(it).size == 9 } }
        fun copies(one: Pair<String, String>, other: Pair<String, String>): Boolean {
            val (a, b) = listOf(one, other).map { (title, artist) -> made(title, artist, "Genre 20 rock") }
            val more = listOf("Halden", "Kestrel").map { made("Paper Moss", it, "Genre 21 rock") }
            return b.path !in closeBySound(songs + a + b + more, all + listOf(a, b).associate { it.path to all.getValue(lead.path) }).second.to(a)
        }
        val said = listOf(
            // Another artist's name is a song's title here.
            ("Halden" to "Mira Solen") to ("Halden - Live" to "Mira Solen"),
            // No plain "Harrow" on the phone.
            ("Harrow - Live" to "Harrow") to ("Harrow - 2015 Remaster" to "Harrow"),
            ("Harrow" to "Harrow") to ("Harrow - Re-Recorded 2015" to "Harrow"),
            ("Stereo" to "Kestrel") to ("Kestrel - Stereo" to "Unknown artist"),
            ("Harrow" to "Harrow") to ("Harrow - Live for the Evening" to "Harrow"),
            ("Halden - Live" to "Halden") to ("Harrow - Live" to "Harrow"),
        ).map { (one, other) -> "${one.first} / ${other.first}: ${if (copies(one, other)) "copies" else "two songs"}" }
        assertEquals(
            listOf(
                "Halden / Halden - Live: copies",
                "Harrow - Live / Harrow - 2015 Remaster: copies",
                "Harrow / Harrow - Re-Recorded 2015: copies",
                "Stereo / Kestrel - Stereo: copies",
                "Harrow / Harrow - Live for the Evening: two songs",
                "Halden - Live / Harrow - Live: two songs",
            ).joinToString("\n"),
            said.joinToString("\n"),
        )
    }

    @Test
    fun `a hidden song leads by its tags, but not by its sound`() {
        val songs = records(150)
        val lead = songs[0]
        val sounds = madeSounds(songs) { kind(it) }
        val bySound = listOf(emptyList(), listOf(lead.ref)).map { hidden ->
            val library = Library.of(songs, Settings(library = LibrarySettings(hiddenSongs = hidden)))
            val picks = service(songs, emptyList(), Adventure.FAMILIAR, read = { library }, sound = { sounds }).batches(listOf(lead), times = 100).flatten()
            assertTrue("set-up: it leads", picks.count { it.led == lead.path } > 1_000)
            picks.count { it.reason is Reason.SoundsLike }
        }
        assertTrue("set-up: ${bySound[0]} while it is not hidden", bySound[0] > 0)
        assertEquals(0, bySound[1])
    }

    @Test
    fun `how near the others sound to the one that leads is worked out only for what may be added, and for songs Smart shuffle uses`() = runBlocking {
        val songs = records(150, genres = 50)
        val lead = songs[0]
        // Of the songs close by their tags only those loved lately were heard, so the quiet and the new ones have nothing to add.
        val loved = songs.filter { it.genre == lead.genre && it.artist != lead.artist }.take(5)
        val sounds = madeSounds(songs) { kind(it) }.filterKeys { path -> path == lead.path || path in loved.map { it.path } || songs.single { it.path == path }.genre != lead.genre }
        var asked = 0
        val counted = object : Map<String, SoundPoint> by sounds {
            override fun get(key: String): SoundPoint? = sounds[key].also { if (key == lead.path) asked++ }
        }
        val queued = many(artists = 12, each = 1, genres = 12, name = "Queued")
        // With 60 plays since, as one of the last 50 heard would be left out before sound is asked.
        val plays = loved.flatMapIndexed { i, song -> (3..6).map { play(song, now - it * day - i * 600_000L) } } + List(60) { play(queued[0], now - 2 * day - it * queued[0].durationMs) }
        val said = ArrayList<Boolean>()
        val service = service(songs + queued, plays + tonight(lead), sound = { counted }, soundSays = { speaks, _ -> said += speaks })
        val taste = service.taste()!!
        assertEquals("set-up: loved lately, not just heard", setOf(Bucket.FAMILIAR to false), loved.map { bucketOf(taste, it.path) to (it.path in taste.recentPaths) }.toSet())
        assertEquals("set-up", 1, service.feed(shuffled(queued), Repeat.OFF, autoplay = false).size)
        assertEquals("set-up: sound has a say", listOf(true), said)
        assertEquals("asked for once, as all were read", 1, asked)
    }

    @Test
    fun `sound brings only songs of the family of the one that leads, by a kind of music their own tags name`() = runBlocking {
        val songs = records(30)
        val queued = many(artists = 12, each = 1, genres = 12, name = "Queued")
        /** How often a song came for its sound by Autoplay and by Smart shuffle after one of genre [one], when 15 of [other] sound like it, and whether each pick was the one it is without sound. */
        suspend fun came(one: String?, other: String?, lookedUp: String? = null): Triple<Int, Int, Boolean> {
            // The leading artist's other songs make room for what sound adds. Only the one that leads sounds like the other artist's.
            val own = (0 until 20).map { made("Own $it", "Wren", one) }
            val others = (0 until 15).map { made("Other $it", "Rook", other) }
            val sounds = madeSounds(songs, much = 3.0) { kind(it, of = 8) } + madeSounds(own.drop(1), seed = 8) { null } + madeSounds(others + own[0], seed = 9, much = 4.0) { "a voice" }
            val source = object : SimilarArtistSource by NoSimilarArtists {
                override suspend fun genres(artists: Collection<String>) = listOf("Wren", "Rook").associateWith { listOfNotNull(lookedUp) }
            }
            val queue = shuffled(queued)
            val (with, without) = listOf(sounds, emptyMap<String, SoundPoint>()).map { points ->
                val (auto, smart) = List(2) { service(songs + own + others + queued, tonight(own[0]), Adventure.FAMILIAR, similar = source, sound = { points }) }
                auto.batches(listOf(own[0]), times = 30).flatten().map { it.song.path to it.reason } to
                    List(150) { smart.feed(queue, Repeat.OFF, autoplay = false).flatMap { it.songs }.map { (_, song) -> song.path to smart.queueReason(queue.id, song.path) } }.flatten()
            }
            return Triple(with.first.count { it.second is Reason.SoundsLike }, with.second.count { it.second is Reason.SoundsLike }, with == without)
        }
        val family = listOf(came("Indie folk", "Acoustic"), came("Arabic pop", "Tarab"))
        println("picking: by sound within a family: $family")
        assertTrue("$family", family.all { (auto, smart) -> auto > 0 && smart > 0 })
        val never = listOf(
            Triple("Indie folk", "Arabic pop", null), Triple("Quran", "Acoustic", null), Triple("Acoustic", "Quran", null), Triple("Quran", "Quran", null), Triple("Vocal", "Vocal", null),
            Triple("Arabic", "Arabic pop", null), Triple("Arabic pop", "Arabic", null), Triple("Arabic", "Arabic", null),
            Triple(null, "Acoustic", null), Triple("Acoustic", null, null), Triple(null, null, null), Triple(null, "Acoustic", "acoustic"), Triple("Acoustic", null, "acoustic"),
        ).associateWith { (one, other, lookedUp) -> came(one, other, lookedUp) }
        println("picking: by sound otherwise: $never")
        assertEquals("by sound, or not as without it", emptyMap<Any, Any>(), never.filterValues { it != Triple(0, 0, true) })
    }

    @Test
    fun `a song that sounds like the one that leads stays out just heard or resting, and stays as far from its artist as others`() = runBlocking {
        val rest = records(30)
        val own = (0 until 20).map { made("Own $it", "Wren", "Indie folk") }
        val others = (0 until 9).map { made("Other $it", "Rook", "Acoustic") }
        val (heard, skipped) = others.take(4).chunked(2)
        val queued = many(artists = 12, each = 1, genres = 12, name = "Queued")
        val sounds = madeSounds(rest, much = 3.0) { kind(it, of = 8) } + madeSounds(own.drop(1), seed = 8) { null } + madeSounds(others + own[0], seed = 9, much = 4.0) { "a voice" }
        // Skipped on three days, no two within an hour, and with 60 plays since.
        val skips = skipped.flatMapIndexed { i, song ->
            (3..5).map { LoggedPlay(song.ref, now - it * day - i * day / 12, 5_000, false, PlayStart(StartedBy.NEXT, SourceKind.ALBUM, false, null), 180, PlayEnded(PlayEnd.NEXT, 5_000)) }
        }
        val since = List(60) { play(queued[0], now - 2 * day - it * queued[0].durationMs) }
        val service = service(rest + own + others + queued, skips + since + tonight(*(heard + own.take(4).reversed()).toTypedArray()), Adventure.FAMILIAR, sound = { sounds })
        val taste = service.taste()!!
        assertTrue("set-up: they rest", skipped.all { taste.songs.getValue(it.path).restsUntil > now && it.path !in taste.recentPaths })
        val batches = service.batches(listOf(own[0]), times = 100)
        val queue = shuffled(queued)
        val put = List(400) { service.feed(queue, Repeat.OFF, autoplay = false).flatMap { it.songs }.map { (_, song) -> song.path to service.queueReason(queue.id, song.path) } }.flatten()
        val came = mapOf("Autoplay" to batches.flatten().map { it.song.path to it.reason }, "Smart shuffle" to put)
        came.forEach { (by, songs) -> assertTrue("set-up: $by brings some for their sound", songs.any { it.second == Reason.SoundsLike(own[0].path) }) }
        assertEquals(came.mapValues { emptyList<String>() }, came.mapValues { (_, songs) -> (heard + skipped).filter { song -> songs.any { it.first == song.path } }.map { it.title } })
        val near = batches.flatMap { picks ->
            val artists = (listOf(own[0]) + picks.map { it.song }).map { it.artist }
            artists.filterIndexed { i, artist -> artist in artists.subList(max(0, i - ARTIST_GAP), i) }
        }
        assertEquals("three between two songs of an artist", emptyList<String?>(), near)
    }

    /** In ten pickings in the middle of which [before] turns into [after], and in those after them: how many of 15 songs that sound like it came, how many lines say so, and how often it came itself. */
    private suspend fun turned(before: Song, after: Song, chosen: Boolean): List<Triple<Int, Int, Int>> {
        val rest = records(30)
        // Under either genre the lead has 19 songs close by their tags, at most five an artist's, so what sound adds has room.
        val own = (1 until 5).map { made("Own $it", "Wren", "Indie folk") } +
            listOf("Indie folk" to listOf("Auk", "Kit", "Kestrel"), "Quran" to List(3) { "Reciter $it" }).flatMap { (genre, artists) -> artists.flatMap { artist -> (0 until 5).map { made("Own $it", artist, genre) } } }
        val others = (0 until 15).map { made("Other $it", "Rook", "Acoustic") }
        val sounds = (madeSounds(rest, much = 3.0) { kind(it, of = 8) } + madeSounds(own, seed = 8) { null } + madeSounds(others + before, seed = 9, much = 4.0) { "a voice" })
            .let { it + (after.path to it.getValue(before.path)) }
        val queue = QueueBook().play(listOf(before.ref), 0, source, now).book.current!!
        val (old, new) = listOf(before, after).map { Library.of(rest + own + others + it, Settings()) }
        return List(10) { seed ->
            // One chosen while another song leads by the log; one that came on by itself, with none in the log to lead.
            val service = service(emptyList(), if (chosen) tonight(rest[0]) else listOf(play(before, now - 2 * day)), Adventure.FAMILIAR, random = Random(seed), sound = { sounds }, read = readInTheMiddle(old, new))
            List(2) {
                val put = service.feed(queue, Repeat.OFF, autoplay = true, chose = queue.current!!.uid.takeIf { chosen }).single().songs.map { (_, song) -> song.path }
                Triple(put.count { path -> others.any { it.path == path } }, put.count { service.queueReason(queue.id, it) == Reason.SoundsLike(after.path) }, put.count { it == after.path })
            }
        }.reduce { sum, one -> sum.zip(one) { a, b -> Triple(a.first + b.first, a.second + b.second, a.third + b.third) } }
    }

    @Test
    fun `a song moved in the middle of a picking leads that one from its new place, chosen or not, and does not follow itself`() = runBlocking {
        val lead = made("Own 0", "Wren", "Indie folk")
        val moved = song("Music/Moved/Own 0.mp3", title = lead.title, artist = lead.artist, genre = lead.genre, id = lead.ref.mediaStoreId, addedAt = 1L)
        val all = listOf(true, false).associateWith { chosen -> turned(lead, moved, chosen) }
        println("picking: by sound, moved in the middle of a picking: $all")
        assertEquals("$all", all.mapValues { List(2) { true to 0 } }, all.mapValues { (_, pickings) -> pickings.map { (_, lines, itself) -> (lines > 0) to itself } })
    }

    @Test
    fun `a song whose genre is edited in the middle of a picking brings songs for its sound by the new one, and so go their lines`() = runBlocking {
        val lead = made("Own 0", "Wren", "Indie folk")
        val all = listOf("Indie folk" to "Quran", "Quran" to "Indie folk").flatMap { listOf(it to true, it to false) }.associateWith { (genres, chosen) -> turned(lead.copy(genre = genres.first), lead.copy(genre = genres.second), chosen) }
        println("picking: by sound, edited in the middle of a picking: $all")
        val lines = all.mapValues { (_, pickings) -> pickings.map { it.second > 0 } }
        assertEquals(all.mapValues { (edit) -> List(2) { edit.first.second == "Indie folk" } }, lines)
        // By chance some of the others come too, but fewer.
        for (chosen in listOf(true, false)) for (picking in 0..1) {
            val (quran, folk) = listOf("Indie folk" to "Quran", "Quran" to "Indie folk").map { all.getValue(it to chosen)[picking].first }
            assertTrue("chosen: $chosen, $all", quran < folk)
        }
    }

    @Test
    fun `a word that names only a language or a region is no kind of music to sound`() {
        val said = listOf("Arabic", "World", "Latin", "Celtic", "Ethnic", "Tribal", "Islamic Arabic", "World music", "Quran", "Vocal", "Other", null, "Arabic pop", "Arabic hip hop", "Tarab", "Khaleeji", "Latin jazz", "Quran; Celtic rock", "Classical Arabic", "Quran - Classical Arabic", "Classical/Arabic", "Arabic/Pop", "(17)", "Classical (Arabic)", "Arabic (Classical)", "Arabic Classical", "Classical Arabic Pop")
        assertEquals(
            listOf(null, null, null, null, null, null, null, null, null, null, null, null, "arabic", "arabic", "arabic", "arabic", "jazz", "rock", null, null, "classical", "pop", "rock", null, null, null, "pop").map { setOfNotNull(it) },
            said.map(::soundFamilies),
        )
    }

    @Test
    fun `songs of another family take no place among those that sound like the one that leads`() {
        val songs = records(30)
        val all = madeSounds(songs, much = 3.0) { kind(it, of = 8) }
        val lead = closeBySound(songs, all).second.let { sounds -> songs.first { sounds.to(it).size == 9 } }
        val voices = (0 until 12).map { made("Voice $it", "Reciter $it", "Quran") }
        val near = closeBySound(songs + voices, all + voices.associate { it.path to all.getValue(lead.path) }).second.to(lead).keys
        assertEquals(9 to emptyList<String>(), near.size to voices.map { it.path }.filter { it in near })
    }

    @Test
    fun `a song close by a playlist alone says that it sounds like the one that led when it does, else nothing`() {
        val own = records(30)
        val lead = own[0]
        // Of the lead's genre and in another script: not close by its tags.
        val script = made("أغنية", "فرقة", lead.genre)
        val songs = own + script
        val heard = madeSounds(own, much = 3.0) { kind(it, of = 8) }.let { it + (script.path to it.getValue(lead.path)) }
        val near = closeBySound(songs, heard).second.to(lead).keys
        val (alike, others) = own.filter { it.genre != lead.genre }.let { far -> far.filter { it.path in near }.take(6) to far.filter { kind(it, of = 8) != kind(lead, of = 8) }.take(6) }
        val list = alike + others + lead
        val likeness = Likeness(Library.of(songs, Settings()), emptyMap(), mapOf("short" to list.map { it.path }), emptyMap())
        assertTrue("set-up", alike.size >= 3 && (alike + others).all { likeness.close(lead, it) } && !likeness.close(lead, script))
        val picks = service(songs, tonight(lead), Adventure.FAMILIAR, lists = mapOf("short" to list.map { it.ref }), sound = { heard }).batches(listOf(lead), times = 100).flatten().filter { it.led != null }
        fun said(by: List<Song>): Set<Reason?> = picks.filter { it.song in by }.mapTo(HashSet()) { it.reason }
        assertEquals("they sound like it", setOf<Reason?>(Reason.SoundsLike(lead.path)), said(alike))
        assertEquals("they don't", setOf<Reason?>(null), said(others))
        assertEquals("the genre in common didn't bring it", setOf<Reason?>(Reason.SoundsLike(lead.path)), said(listOf(script)))
    }

    @Test
    fun `a song that came for its sound still says so when it is put in a playlist with the one that led`() = runBlocking {
        val songs = records(150)
        val lead = songs[0]
        val sounds = madeSounds(songs) { kind(it) }
        val lists = HashMap<String, List<SongRef>>()
        var asked = 0
        val counted = object : Map<String, List<SongRef>> by lists {
            override val entries: Set<Map.Entry<String, List<SongRef>>> get() = lists.entries.also { asked++ }
        }
        val service = service(songs, tonight(lead), Adventure.FAMILIAR, lists = counted, sound = { sounds })
        val queue = QueueBook().play(listOf(lead.ref), 0, source, now).book.current!!
        var came: SongRef? = null
        repeat(100) {
            if (came == null) came = service.feed(queue, Repeat.OFF, autoplay = true).single().songs.map { it.second }.firstOrNull { service.queueReason(queue.id, it.path) is Reason.SoundsLike }
        }
        assertTrue("a song by sound within 100 batches", came != null)
        val song = songs.single { it.ref == came }
        val library = Library.of(songs, Settings())
        val close = listOf(emptyMap<String, List<String>>(), mapOf("two" to listOf(lead.path, song.path))).map { Likeness(library, emptyMap(), it, emptyMap()).close(lead, song) }
        assertEquals("set-up: only the playlist makes it close", listOf(false, true), close)
        lists["two"] = listOf(lead.ref, song.ref)
        // What is known of the playlists is read again with the taste.
        now += 3_600_000
        val before = asked
        assertEquals(Reason.SoundsLike(lead.path), service.queueReason(queue.id, song.path))
        assertTrue("set-up: the playlists were read again", asked > before)
    }

    @Test
    fun `a song that came for its genre says nothing once it has another, though it sounds like the one that led`() = runBlocking {
        val songs = records(150)
        val lead = songs[0]
        val sounds = madeSounds(songs) { kind(it) }
        var library = Library.of(songs, Settings())
        val service = service(songs, tonight(lead), Adventure.FAMILIAR, sound = { sounds }, read = { library })
        val queue = QueueBook().play(listOf(lead.ref), 0, source, now).book.current!!
        val near = closeBySound(songs, sounds).second.to(lead).keys
        var came: SongRef? = null
        repeat(100) {
            if (came == null) came = service.feed(queue, Repeat.OFF, autoplay = true).single().songs.map { it.second }.firstOrNull { it.path in near && service.queueReason(queue.id, it.path) is Reason.SameGenreAs }
        }
        assertTrue("one that sounds like it too within 100 batches", came != null)
        val after = songs.map { if (it.ref == came) it.copy(genre = "Genre 99 rock") else it }
        assertTrue("set-up: it sounds like it still", came!!.path in closeBySound(after, sounds).second.to(lead))
        library = Library.of(after, Settings())
        assertEquals(null, service.queueReason(queue.id, came!!.path))
    }

    @Test
    fun `hidden songs, books and podcasts are not among the songs close by sound`() {
        val songs = records(30)
        val all = madeSounds(songs, much = 3.0) { kind(it, of = 8) }
        val sounds = closeBySound(songs, all).second
        val lead = songs.first { sounds.to(it).size == 9 }
        val (hidden, podcast, book) = songs.filter { it.path in sounds.to(lead) }
        val library = Library.of(songs.map { if (it == podcast) it.copy(isPodcast = true) else if (it == book) it.copy(isAudiobook = true) else it }, Settings(library = LibrarySettings(hiddenSongs = listOf(hidden.ref))))
        val near = CloseBySound(library, all, Likeness(library, emptyMap(), emptyMap(), emptyMap())).to(lead).keys
        assertTrue("set-up: others are", near.size >= 6)
        assertEquals(emptyList<String>(), listOf(hidden, podcast, book).map { it.path }.filter { it in near })
    }

    @Test
    fun `Smart shuffle asks how songs sound only when it has a place to fill`() = runBlocking {
        val songs = records(30)
        val queued = many(artists = 12, each = 1, genres = 12, name = "Queued")
        var asked = 0
        val service = service(songs + queued, tonight(songs[0]), sound = { asked++; emptyMap() })
        val queue = shuffled(queued)
        val put = service.feed(queue, Repeat.OFF, autoplay = false).single()
        assertEquals("set-up", 1, asked)
        val full = QueueBook(queues = listOf(queue), currentId = queue.id, nextUid = 100).suggest(queue.id, put.songs, put.by).current!!
        assertEquals("set-up: every place is taken", emptyList<Feed>(), service.feed(full, Repeat.OFF, autoplay = false))
        assertEquals(1, asked)
    }

    @Test
    fun `an album of hundreds of songs is asked as one of ten is`() {
        val songs = (0 until 400).map { made("Big $it", "Big one", "Rock", album = "Big") } + (0 until 1_200).map { made("Alone $it", "Alone $it", "Genre 1", album = "Alone $it") }
        val sounds = closeBySound(songs, madeSounds(songs, much = 3.0) { it.album }).second
        assertEquals(true to 2_000, sounds.speaks to sounds.pairs)
        assertEquals(setOf("Big"), sounds.to(songs[0]).keys.mapTo(HashSet()) { path -> songs.single { it.path == path }.album })
    }

    @Test
    fun `with half of the songs heard only those come by sound, and none after a song not heard`() {
        val songs = records(150)
        val heard = madeSounds(songs) { kind(it) }.filterKeys { path -> path.removeSuffix(".mp3").last().digitToInt() % 2 == 0 }
        fun bySound(lead: Song) = service(songs, tonight(lead), Adventure.FAMILIAR, sound = { heard }).batches(listOf(lead), times = 100).flatten().filter { it.reason is Reason.SoundsLike }.map { it.song.path }
        val its = bySound(songs[0])
        assertTrue("${its.size}", its.size >= 10)
        assertEquals(emptyList<String>(), its.filter { it !in heard })
        assertEquals("after a song not heard", emptyList<String>(), bySound(songs[1]))
    }

    @Test
    fun `sounds that come or change while KJB runs count from the next picking on, and a line that is no longer true goes`() = runBlocking {
        val songs = records(150)
        val lead = songs[0]
        var sounds = emptyMap<String, SoundPoint>()
        var library = Library.of(songs, Settings())
        val said = ArrayList<Pair<Boolean, Int>>()
        val service = service(songs, tonight(lead), Adventure.FAMILIAR, sound = { sounds }, soundSays = { speaks, pairs -> said += speaks to pairs }, read = { library })
        val queue = QueueBook().play(listOf(lead.ref), 0, source, now).book.current!!
        suspend fun reasons(): Map<String, Reason?> = service.feed(queue, Repeat.OFF, autoplay = true).single().songs.associate { (_, song) -> song.path to service.queueReason(queue.id, song.path) }
        suspend fun bySound() = List(20) { reasons() }.flatMap { it.entries }.filter { it.value is Reason.SoundsLike }.map { it.key }
        assertEquals(emptyList<String>(), bySound())
        assertEquals("nothing analysed, nothing said", emptyList<Pair<Boolean, Int>>(), said)

        sounds = madeSounds(songs) { kind(it) }
        assertTrue("once there are sounds", bySound().isNotEmpty())
        var last = reasons()
        repeat(100) { if (last.values.none { it is Reason.SoundsLike }) last = reasons() }
        assertTrue("a song by sound within 100 more batches", last.values.any { it is Reason.SoundsLike })
        val path = last.entries.first { it.value is Reason.SoundsLike }.key
        assertEquals(listOf(true to 2_000), said)

        // The same sounds, in a library read again.
        library = Library.of(songs + made("Song new", "Artist new", "Genre 0"), Settings())
        assertEquals(Reason.SoundsLike(lead.path), service.queueReason(queue.id, path))
        assertEquals(2, said.size)

        library = Library.of(songs.map { if (it.path == path) it.copy(artist = lead.artist) else it }, Settings())
        assertEquals("by the same artist now", Reason.SameArtistAs(lead.path), service.queueReason(queue.id, path))
        library = Library.of(songs, Settings())

        sounds = sounds + madeSounds(songs.filter { it.path == path }, seed = 8) { null }
        assertEquals("it sounds like another now", null, service.queueReason(queue.id, path))
        sounds = madeSounds(songs) { null }
        assertEquals("the sounds tell nothing now", emptyList<String>(), bySound())
        assertEquals(false to 2_000, said.last())
        sounds = emptyMap()
        assertEquals("the sounds gone", emptyList<String>(), bySound())
        assertEquals("that they are gone is said", false to 0, said.last())
    }

    @Test
    fun `sounds that can't be read change no pick, nor does a word of them that can't be written`() {
        val songs = records(150)
        val plays = tonight(songs[0])
        fun picks(sound: suspend () -> Map<String, SoundPoint>, soundSays: (Boolean, Int) -> Unit = { _, _ -> }) =
            runCatching { service(songs, plays, sound = sound, soundSays = soundSays).batches(listOf(songs[0]), times = 20) }.getOrElse { "no picks: $it" }
        val without = picks({ emptyMap() })
        assertEquals(without, picks({ throw IOException("made up") }))
        val sounds = madeSounds(songs) { kind(it) }
        val with = picks({ sounds })
        assertTrue("set-up", with != without)
        assertEquals(with, picks({ sounds }, { _, _ -> throw IOException("made up") }))
    }
}

/** A made-up sound for each of [songs]: 64 numbers and a mood of its own, with [much] times those of its [group]. */
internal fun madeSounds(songs: List<Song>, seed: Long = 5, much: Double = 1.0, group: (Song) -> Any?): Map<String, SoundPoint> {
    val dice = java.util.Random(seed)
    val groups = HashMap<Any, DoubleArray>()
    fun numbers() = DoubleArray(66) { dice.nextGaussian() }
    return songs.associate { song ->
        val shared = group(song)?.let { groups.getOrPut(it) { numbers() } }
        val all = numbers().mapIndexed { i, own -> own + much * (shared?.get(i) ?: 0.0) }
        val spread = if (shared == null) 1.0 else sqrt(1 + much * much)
        song.path to SoundPoint(FloatArray(64) { all[it].toFloat() }, all[64] / spread, all[65] / spread)
    }
}
