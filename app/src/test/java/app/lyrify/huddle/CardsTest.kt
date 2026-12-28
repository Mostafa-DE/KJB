package app.lyrify.huddle

import app.lyrify.backup.ImportSong
import app.lyrify.backup.SongMatcher
import app.lyrify.dl.api.AudioQuality
import app.lyrify.dl.api.DlKind
import app.lyrify.downloads.DownloadFailure
import app.lyrify.downloads.DownloadItem
import app.lyrify.downloads.DownloadState
import app.lyrify.downloads.DownloadsMemory
import app.lyrify.downloads.DownloadsUi
import app.lyrify.downloads.savedCards
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.SongRef
import app.lyrify.library.VOLUME
import app.lyrify.library.song
import app.lyrify.settings.Settings
import app.lyrify.stats.FakePlayLog
import app.lyrify.stats.JdbcPlayLog
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.OpenState
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEnded
import app.lyrify.stats.PlayLogStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What friends send each other: the messages there and back, padded to a few sizes, and a friend's song found here or not. */
class CardsTest {
    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000)
    private val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 187_500)

    @Test
    fun `a card from the library keeps the tags, trims long texts, drops a blank note and stops at the most songs`() {
        val one = song("Music/Harbour Glass/01 Paper Lantern.mp3", title = "  Paper Lantern ", album = "Harbour Glass", durationMs = 201_000)
        assertEquals(Card(CardKind.SONG, listOf(lantern)), Messages.card(CardKind.SONG, listOf(one), note = "  "))
        val long = song("Music/x.mp3", title = "y".repeat(300), artist = null, album = null)
        val card = Messages.card(CardKind.PLAYLIST, List(Messages.SONGS_MAX + 20) { long }, name = "n".repeat(300), note = "z".repeat(900))
        assertEquals(Messages.SONGS_MAX, card.songs.size)
        assertEquals(Messages.TEXT_MAX, card.songs.first().title.length)
        assertNull(card.songs.first().artist)
        assertEquals(Messages.TEXT_MAX, card.name!!.length)
        assertEquals(Messages.NOTE_MAX, card.note!!.length)
    }

    @Test
    fun `a friend's song is found by its title, artist, album and length, case and accents aside`() {
        val mine = song("Music/HG/01.mp3", title = "paper lantern", artist = "Kit Callowáy", album = "Harbour Glass", durationMs = 202_500)
        val matcher = CardMatcher(listOf(mine, song("Music/HG/02.mp3", title = "Brass Bell", album = "Harbour Glass", durationMs = 187_000)))
        assertEquals(Match.Found(mine), matcher.match(lantern))
    }

    @Test
    fun `on another album, or by another artist, it is only a maybe the user confirms`() {
        val single = song("Music/Singles/Paper Lantern.mp3", title = "Paper Lantern", album = "Singles", durationMs = 200_500)
        assertEquals(Match.Maybe(single), CardMatcher(listOf(single)).match(lantern))
        val cover = song("Music/Covers/Paper Lantern.mp3", title = "Paper Lantern", artist = "Ida Moss", album = "Harbour Glass", durationMs = 201_000)
        assertEquals(Match.Maybe(cover), CardMatcher(listOf(cover)).match(lantern))
    }

    @Test
    fun `never a guess - two songs by others that fit, or nothing alike is missing`() {
        val one = song("Music/A/Paper Lantern.mp3", title = "Paper Lantern", artist = "Ida Moss", album = "A", durationMs = 201_000)
        val two = song("Music/B/Paper Lantern.mp3", title = "Paper Lantern", artist = "Bo Lane", album = "B", durationMs = 201_500)
        assertEquals(Match.Missing, CardMatcher(listOf(one, two)).match(lantern))
        assertEquals(Match.Missing, CardMatcher(listOf(song("Music/HG/02.mp3", title = "Brass Bell"))).match(lantern))
        assertEquals(Match.Missing, CardMatcher(emptyList()).match(lantern))
    }

    @Test
    fun `the song in your library at another length, or in two copies, is offered as a maybe, never YouTube`() {
        // Changed on purpose (user 2026-11-25): another length by the same artist was missing, so only YouTube was offered.
        val longer = song("Music/HG/01.mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 240_000)
        assertEquals(Match.Maybe(longer), CardMatcher(listOf(longer)).match(lantern))
        // Of several, the one nearest its length; title and artist case, accents and punctuation aside.
        val near = song("Music/Rips/Paper Lantern.mp3", title = "paper lantern!", artist = "Kit Callowáy", durationMs = 205_000)
        val far = song("Music/Live/Paper Lantern.mp3", title = "Paper Lantern", durationMs = 300_000)
        assertEquals(Match.Maybe(near), CardMatcher(listOf(far, near)).match(lantern))
        // Two copies that fit it all, which "never a guess" left missing.
        val copy = song("Music/HG/01.mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 201_000)
        val twin = song("Music/Copies/01.mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 201_000)
        assertEquals(Match.Maybe(copy), CardMatcher(listOf(copy, twin)).match(lantern))
        // Your copy by their artist at another length comes before someone else's within 2 s (Grok review).
        val cover = song("Music/Covers/Paper Lantern.mp3", title = "Paper Lantern", artist = "Ida Moss", durationMs = 201_000)
        assertEquals(Match.Maybe(longer), CardMatcher(listOf(cover, longer)).match(lantern))
        // By someone else, or a friend's song without an artist: still missing, YouTube as before.
        assertEquals(Match.Missing, CardMatcher(listOf(song("Music/X/Paper Lantern.mp3", title = "Paper Lantern", artist = "Ida Moss", durationMs = 300_000))).match(lantern))
        assertEquals(Match.Missing, CardMatcher(listOf(longer)).match(lantern.copy(artist = null)))
    }

    // A friend's song saved from YouTube (KJB Downloads, item 138)

    private val rooms = CardSong("Paper Lantern", "Glass Rooms", "Harbour Glass", 201_000)

    /** A download KJB Downloads keeps, for the friend's song [card] (Search on YouTube on it), in [state]. */
    private fun download(card: CardSong?, state: DownloadState, key: String = "d1") =
        DownloadItem(key, "https://video.example.com/watch?v=abc", DlKind.AUDIO, AudioQuality.MP3_320, null, true, "Paper Lantern", "Harbour Records", null, 262, 1_800_000_000_000, state, card = card)

    @Test
    fun `a song saved from a friend's song plays from their card at once, whatever its tags and length say`() {
        val video = song("Music/KJB Downloads/Session 4.mp3", title = "Harbour Records Session 4", artist = "Harbour Records", durationMs = 262_000)
        val done = DownloadState.Done(video.path, 1_800_000_100_000)

        assertEquals(Match.Found(video), cardMatcher(listOf(video), listOf(download(rooms, done)).savedCards()).match(rooms))
        // Only for that song: another friend's song, or a download made for none, is found by its tags as before.
        assertEquals(Match.Missing, cardMatcher(listOf(video), listOf(download(rooms, done)).savedCards()).match(bell))
        assertEquals(Match.Missing, cardMatcher(listOf(video), listOf(download(null, done)).savedCards()).match(rooms))
        // Still to come, or not saved: nothing to play yet.
        val waiting = listOf(download(rooms, DownloadState.Queued), download(rooms, DownloadState.Running, "d2"), download(rooms, DownloadState.Failed(DownloadFailure.OFFLINE), "d3"))
        assertEquals(Match.Missing, cardMatcher(listOf(video), waiting.savedCards()).match(rooms))
        // The file deleted since: not in the library, so not played.
        assertEquals(Match.Missing, cardMatcher(emptyList(), listOf(download(rooms, done)).savedCards()).match(rooms))
        // Saved twice: the newer one, first on the list.
        val again = song("Music/KJB Downloads/Session 4 (2).mp3", title = "Harbour Records Session 4", artist = "Harbour Records", durationMs = 262_000)
        val both = listOf(download(rooms, DownloadState.Done(again.path, 1_800_000_200_000), "d2"), download(rooms, done))
        assertEquals(Match.Found(again), cardMatcher(listOf(video, again), both.savedCards()).match(rooms))
    }

    // A friend's song file, received and saved (spec 3.3, fx8)

    /** The friend's song file for [song], as Huddle keeps it: saved at [saved], or still at [stage]. */
    private fun received(song: CardSong, saved: String?, stage: FileStage = FileStage.SAVED, fileId: String = "Zm9vYmFyYmF6cXV4MTIzNA", hash: String = "audio:mp3:" + "a1".repeat(32)) =
        IncomingFile(fileId, "f-kit", song, SongFile(hash, "mp3", fileId, "kjb-huddle.up.railway.app", 1_000, 1, 9_000_000), stage, saved = saved)

    @Test
    fun `a song file a friend sent plays from their card once saved, whatever its tags say`() {
        // The owner's r5: tags the library reads otherwise never matched the card, and nothing linked the saved file to it.
        val file = song("Music/kjb/Kit Calloway - Paper Lantern.mp3", title = "Track 01", artist = null, durationMs = 199_000)

        assertEquals(Match.Found(file), cardMatcher(listOf(file), received = listOf(received(lantern, file.path))).match(lantern))
        // Only for that song.
        assertEquals(Match.Missing, cardMatcher(listOf(file), received = listOf(received(lantern, file.path))).match(bell))
        // Still to come, or saved where the library has nothing (not scanned yet, a skipped folder, deleted since): by its tags.
        assertEquals(Match.Missing, cardMatcher(listOf(file), received = listOf(received(lantern, null, FileStage.RECEIVING))).match(lantern))
        assertEquals(Match.Missing, cardMatcher(emptyList(), received = listOf(received(lantern, file.path))).match(lantern))
        // Received twice: the newer one, last on Huddle's list.
        val again = song("Music/kjb/Kit Calloway - Paper Lantern (1).mp3", title = "Track 01", artist = null, durationMs = 199_000)
        assertEquals(Match.Found(again), cardMatcher(listOf(file, again), received = listOf(received(lantern, file.path), received(lantern, again.path, fileId = "b2"))).match(lantern))
        // Its audio on this phone already (u6): the card plays the user's own copy, whatever its tags, never a file of theirs.
        val own = song("Music/Rips/Track 07.mp3", title = "Track 07", artist = null, durationMs = 199_000)
        assertEquals(Match.Found(own), cardMatcher(listOf(own), received = listOf(received(lantern, own.path).copy(had = true))).match(lantern))
    }

    @Test
    fun `a counted play marks played the cards whose song it was, their file here or saved, or their song in the library`() {
        val salt = CardSong("Salt Road", "Auk", null, 187_500)
        val withFile = { id: String, fileId: String -> Received(id, "f-kit", 1_000, Card(CardKind.SONG, listOf(salt), file = received(salt, null, fileId = fileId, hash = "audio:$fileId").file)) }
        val have = Received("c-have", "f-kit", 1_000, Card(CardKind.SONG, listOf(bell)))
        val album = Received("c-album", "f-kit", 1_000, Card(CardKind.ALBUM, listOf(salt.copy(title = "Tin Roof"), rooms), name = "Harbour Glass"))
        val cards = listOf(withFile("c-listen", "listen-file"), withFile("c-kept", "kept-file"), withFile("c-had", "had-file"), have, album)
        val keptFile = song("Music/kjb/Auk - Salt Road.mp3", title = "Track 01", artist = null)
        val own = song("Music/Rips/Track 07.mp3", title = "Track 07", artist = null)
        val bellHere = song("Music/Kit Calloway - Brass Bell.mp3", title = "Brass Bell", album = "Harbour Glass", durationMs = 187_500)
        val roomsHere = song("Music/Glass Rooms - Paper Lantern.mp3", title = "Paper Lantern", artist = "Glass Rooms", album = "Harbour Glass", durationMs = 201_000)
        val incoming = mapOf(
            "listen-file" to received(salt, "/data/listen/listen-file.mp3", fileId = "listen-file", hash = "audio:listen-file"),
            "kept-file" to received(salt, keptFile.path, fileId = "kept-file", hash = "audio:kept-file"),
            "had-file" to received(salt, own.path, fileId = "had-file", hash = "audio:had-file").copy(had = true),
        )
        val matcher = cardMatcher(listOf(keptFile, own, bellHere, roomsHere))
        fun played(path: String) = playedCards(path, cards, incoming, matcher)

        // A Listen first copy plays at kjbfile://<its file id>.
        assertEquals(listOf("c-listen"), played("${SongFiles.SCHEME}://listen-file"))
        // Kept, or saved at once on Always keep: the path it was saved at.
        assertEquals(listOf("c-kept"), played(keptFile.path))
        // Its audio here already: this phone's own copy.
        assertEquals(listOf("c-had"), played(own.path))
        // A card without a file, for a song you have: the library's copy of it, by its path; any song of an album's card.
        assertEquals(listOf("c-have"), played(bellHere.path))
        assertEquals(listOf("c-album"), played(roomsHere.path))
        // Another song: nothing.
        assertEquals(emptyList<String>(), played("${SongFiles.SCHEME}://another-file"))
        assertEquals(emptyList<String>(), played(song("Music/Other.mp3").path))
        // The library not read yet: only the files say so.
        assertEquals(listOf("c-kept"), playedCards(keptFile.path, cards, incoming, null))
        assertEquals(emptyList<String>(), playedCards(bellHere.path, cards, incoming, null))
    }

    @Test
    fun `a counted play of a song two friends sent marks both cards played, whichever copy played`() {
        val salt = CardSong("Salt Road", "Auk", null, 187_500)
        val first = received(salt, "/data/listen/first.mp3", fileId = "first")
        val second = received(salt, "/data/listen/second.mp3", fileId = "second")
        val other = received(salt.copy(title = "Tin Roof"), "/data/listen/other.mp3", fileId = "other", hash = "audio:other")
        val cards = listOf(first, second, other).map { Received("c-${it.fileId}", "f-kit", 1_000, Card(CardKind.SONG, listOf(it.song), file = it.file)) }
        val incoming = listOf(first, second, other).associateBy { it.fileId }

        assertEquals(listOf("c-first", "c-second"), playedCards("${SongFiles.SCHEME}://second", cards, incoming, null))
        // One kept since: its path in the library.
        val kept = incoming + ("first" to first.copy(saved = "/storage/Music/kjb/Auk - Salt Road.mp3", listen = false))
        assertEquals(listOf("c-first", "c-second"), playedCards("/storage/Music/kjb/Auk - Salt Road.mp3", cards, kept, null))
    }

    @Test
    fun `plays counted while Huddle was not listening mark the cards they played, each pass reading only the plays written since the last`() = runTest {
        val salt = CardSong("Salt Road", "Auk", null, 187_500)
        val file = received(salt, "/storage/Music/kjb/Auk - Salt Road.mp3", fileId = "salt-file")
        val card = Received("c-salt", "f-kit", 5_000, Card(CardKind.SONG, listOf(salt), file = file.file))
        val incoming = mapOf("salt-file" to file)
        fun play(startedAt: Long, counted: Boolean = true) = LoggedPlay(SongRef(file.saved!!), startedAt, heardMs = 60_000, counted = counted)
        val store = FakePlayLog()
        store.put(play(1_000))
        store.put(play(9_000, counted = false))
        val reads = ArrayList<String>()
        val log = object : PlayLogStore by store {
            override suspend fun since(from: Long): List<LoggedPlay>? = store.since(from).also { reads += "since $from" }
            override suspend fun written(after: Long, from: Long): List<LoggedPlay>? = store.written(after, from).also { reads += "written $after $from" }
        }

        // The first pass reads from the oldest card: a play before it came, or one not counted, plays nothing.
        assertEquals(emptyList<String>() to 2L, playedCards(log, null, listOf(card), incoming, null))
        assertEquals(listOf("since 5000"), reads)
        store.put(play(20_000))
        store.put(play(30_000))
        assertEquals(listOf("c-salt") to 4L, playedCards(log, 2, listOf(card), incoming, null))
        assertEquals("then only the plays written since the last pass", "written 2 5000", reads.last())
        // A log started over, its writes below the last pass's, is read from the oldest card again.
        assertEquals(listOf("c-salt") to 4L, playedCards(log, 99, listOf(card), incoming, null))
        assertEquals("since 5000", reads.last())
        // No card not played yet: the log is not read.
        assertNull(playedCards(log, 4, emptyList(), incoming, null))
        assertEquals(3, reads.size)
        store.failing = true
        assertNull("a log that cannot be read is told apart", playedCards(log, 4, listOf(card), incoming, null))
    }

    @Test
    fun `a play that started before the last pass and was written after it marks its card`() = runTest {
        val salt = CardSong("Salt Road", "Auk", null, 187_500)
        val file = received(salt, "/storage/Music/kjb/Auk - Salt Road.mp3", fileId = "salt-file")
        val card = Received("c-salt", "f-kit", 5_000, Card(CardKind.SONG, listOf(salt), file = file.file))
        val incoming = mapOf("salt-file" to file)
        JdbcPlayLog().use { log ->
            // Going on at the pass and not counted yet, kept as PlayRules keeps it.
            log.put(LoggedPlay(SongRef(file.saved!!), 8_000, heardMs = 20_000, counted = false), OpenState(187_500, 20_000, emptyList()))
            val (none, read) = playedCards(log, null, listOf(card), incoming, null)!!
            assertEquals(emptyList<String>(), none)
            log.put(LoggedPlay(SongRef(file.saved!!), 8_000, heardMs = 120_000, counted = true, end = PlayEnded(PlayEnd.NEXT, 120_000)))
            assertEquals(listOf("c-salt"), playedCards(log, read, listOf(card), incoming, null)!!.first)
        }
    }

    @Test
    fun `a play the app stopped in, counted after the last pass and ended as the app starts again, marks its card`() = runTest {
        val salt = CardSong("Salt Road", "Auk", null, 187_500)
        val file = received(salt, "/storage/Music/kjb/Auk - Salt Road.mp3", fileId = "salt-file")
        val card = Received("c-salt", "f-kit", 5_000, Card(CardKind.SONG, listOf(salt), file = file.file))
        val incoming = mapOf("salt-file" to file)
        JdbcPlayLog().use { log ->
            log.put(LoggedPlay(SongRef(file.saved!!), 8_000, heardMs = 20_000, counted = false), OpenState(187_500, 20_000, emptyList()))
            val (none, read) = playedCards(log, null, listOf(card), incoming, null)!!
            assertEquals(emptyList<String>(), none)
            // Counted as it went on, then the app stopped: kept, never closed.
            log.put(LoggedPlay(SongRef(file.saved!!), 8_000, heardMs = 100_000, counted = true), OpenState(187_500, 100_000, emptyList()))
            // The app again: PlayRules ends it as stopped where it was kept, and closes nothing (PlayRules.stop).
            log.put(LoggedPlay(SongRef(file.saved!!), 8_000, heardMs = 100_000, counted = true, end = PlayEnded(PlayEnd.STOPPED, 100_000)))
            assertEquals(listOf("c-salt"), playedCards(log, read, listOf(card), incoming, null)!!.first)
        }
    }

    @Test
    fun `a play an older KJB writes to the same file, naming no write, marks its card`() = runTest {
        val salt = CardSong("Salt Road", "Auk", null, 187_500)
        val file = received(salt, "/storage/Music/kjb/Auk - Salt Road.mp3", fileId = "salt-file")
        val card = Received("c-salt", "f-kit", 5_000, Card(CardKind.SONG, listOf(salt), file = file.file))
        val incoming = mapOf("salt-file" to file)
        JdbcPlayLog().use { log ->
            val (none, read) = playedCards(log, null, listOf(card), incoming, null)!!
            assertEquals(emptyList<String>(), none)
            // As 4.6 writes a play, after a downgrade: its insert and its changes name no write.
            log.update("INSERT INTO plays (path, started_at, heard_ms, counted) VALUES (?, ?, ?, ?)", file.saved!!, 8_000, 20_000, 0)
            val (still, after) = playedCards(log, read, listOf(card), incoming, null)!!
            assertEquals(emptyList<String>(), still)
            log.update("UPDATE plays SET heard_ms = ?, counted = ? WHERE path = ? AND started_at = ?", 120_000, 1, file.saved!!, 8_000)
            assertEquals(listOf("c-salt"), playedCards(log, after, listOf(card), incoming, null)!!.first)
        }
    }

    @Test
    fun `a clock set back between passes hides no play`() = runTest {
        val salt = CardSong("Salt Road", "Auk", null, 187_500)
        val file = received(salt, "/storage/Music/kjb/Auk - Salt Road.mp3", fileId = "salt-file")
        val card = Received("c-salt", "f-kit", 5_000, Card(CardKind.SONG, listOf(salt), file = file.file))
        val incoming = mapOf("salt-file" to file)
        JdbcPlayLog().use { log ->
            log.put(LoggedPlay(SongRef("/storage/Music/Kit - Tide.mp3"), 60_000, heardMs = 120_000, counted = true, end = PlayEnded(PlayEnd.NEXT, 120_000)))
            val (none, read) = playedCards(log, null, listOf(card), incoming, null)!!
            assertEquals(emptyList<String>(), none)
            // Set back since: a play that starts before the plays the last pass read.
            log.put(LoggedPlay(SongRef(file.saved!!), 30_000, heardMs = 120_000, counted = true, end = PlayEnded(PlayEnd.NEXT, 120_000)))
            assertEquals(listOf("c-salt"), playedCards(log, read, listOf(card), incoming, null)!!.first)
        }
    }

    @Test
    fun `a video's title and tags still find the friend's song, asking first, whatever YouTube added to them`() {
        fun asks(title: String, artist: String?, durationMs: Long = 214_000) {
            val video = song("Music/KJB Downloads/x.mp3", title = title, artist = artist, durationMs = durationMs)
            assertEquals("$title by $artist", Match.Maybe(video), CardMatcher(listOf(video)).match(rooms))
        }
        // Words and brackets videos add, any case.
        asks("Paper Lantern (Official Video)", "Glass Rooms")
        asks("PAPER LANTERN (Official Music Video) [4K]", "glass rooms")
        asks("Paper Lantern (Lyrics)", "Glass Rooms")
        asks("Paper Lantern | HD", "Glass Rooms")
        asks("Paper Lantern", "Glass Rooms (Official Video)")
        // A remaster's year, in brackets or after a dash (every form: the test below).
        asks("Paper Lantern [Remastered 2015]", "Glass Rooms")
        asks("Paper Lantern - Remastered 2015", "Glass Rooms")
        // The artist as a channel names itself.
        asks("Paper Lantern", "Glass Rooms - Topic")
        asks("Paper Lantern", "Glass Rooms VEVO")
        // "Artist - Title" by a channel that is not the artist's, either way round, or with no artist at all.
        asks("Glass Rooms - Paper Lantern (Official Video)", "Harbour Records", 245_000)
        asks("Paper Lantern - Glass Rooms", "Harbour Records")
        asks("Glass Rooms - Paper Lantern", null)
        asks("Paper Lantern [HD]", null, 230_000)
        // feat. in the title or the artist, on either side.
        asks("Paper Lantern (feat. Ida Moss)", "Glass Rooms feat. Ida Moss")
        asks("Paper Lantern ft. Ida Moss", "Glass Rooms")
        // An intro and an outro: up to a minute and a half longer.
        asks("Paper Lantern (Official Video)", "Glass Rooms", 290_000)
        // A friend's card made from their own video finds your copy the same way.
        val mine = song("Music/HG/01.mp3", title = "Paper Lantern", artist = "Glass Rooms", album = "Harbour Glass", durationMs = 201_000)
        assertEquals(Match.Maybe(mine), CardMatcher(listOf(mine)).match(CardSong("Glass Rooms - Paper Lantern (Official Video)", "Harbour Records", "Glass Rooms - Paper Lantern (Official Video)", 245_000)))
    }

    @Test
    fun `a loose name is never a guess - another artist's, another song, too long, or a card with no artist is missing`() {
        fun missing(title: String, artist: String?, durationMs: Long = 214_000, card: CardSong = rooms) {
            val video = song("Music/KJB Downloads/x.mp3", title = title, artist = artist, durationMs = durationMs)
            assertEquals("$title by $artist", Match.Missing, CardMatcher(listOf(video)).match(card))
        }
        missing("Ida Moss - Paper Lantern (Official Video)", "Harbour Records")
        missing("Paper Lantern (Official Video)", "Ida Moss")
        missing("Paper Lanterns (Official Video)", "Glass Rooms")
        missing("Glass Rooms - Brass Bell (Official Video)", "Harbour Records")
        missing("Paper Lantern (Official Video)", "Glass Rooms", 201_000 + 180_000)
        missing("Paper Lantern (Official Video)", "Glass Rooms", card = rooms.copy(artist = null))
        // Your video by their artist comes before someone else's song of that title within 2 s.
        val cover = song("Music/Covers/Paper Lantern.mp3", title = "Paper Lantern", artist = "Ida Moss", durationMs = 201_000)
        val video = song("Music/KJB Downloads/Paper Lantern.mp3", title = "Glass Rooms - Paper Lantern (Official Video)", artist = "Harbour Records", durationMs = 245_000)
        assertEquals(Match.Maybe(video), CardMatcher(listOf(cover, video)).match(rooms))
        // Of two videos, the one nearest its length.
        val long = song("Music/KJB Downloads/a.mp3", title = "Paper Lantern (Official Video)", artist = "Glass Rooms", durationMs = 260_000)
        val near = song("Music/KJB Downloads/b.mp3", title = "Paper Lantern (Official Audio)", artist = "Glass Rooms - Topic", durationMs = 204_000)
        assertEquals(Match.Maybe(near), CardMatcher(listOf(long, near)).match(rooms))
    }

    @Test
    fun `a remaster or a deluxe edition is the same song on either side, in brackets, after a dash or bare, with or without a year`() {
        val forms = listOf(
            "Paper Lantern (Remastered 2015)", "Paper Lantern [2015 Remaster]", "Paper Lantern - Remastered", "Paper Lantern (2015 Remastered Version)",
            "Paper Lantern Remaster", "Paper Lantern Remastered 2015", "Paper Lantern 2015 Remastered", "Paper Lantern - 2015 Remaster",
            "Paper Lantern (Remastered)", "Paper Lantern - Remastered 2011 Version", "Paper Lantern (Digitally Remastered)", "Paper Lantern - 2015 Digital Remaster",
            "Paper Lantern (Deluxe)", "Paper Lantern - Deluxe Edition", "Paper Lantern [Remastered 2015 Deluxe Edition]", "Paper Lantern (Remaster 2015)",
        )
        for (form in forms) {
            // The file says it, the card does not.
            val file = song("Music/KJB Downloads/x.mp3", title = form, artist = "Glass Rooms", durationMs = 214_000)
            assertEquals("file: $form", Match.Maybe(file), CardMatcher(listOf(file)).match(rooms))
            // The card says it, the file does not.
            val plain = song("Music/HG/01.mp3", title = "Paper Lantern", artist = "Glass Rooms", durationMs = 214_000)
            assertEquals("card: $form", Match.Maybe(plain), CardMatcher(listOf(plain)).match(rooms.copy(title = form)))
        }
        // Everything else the same, the album's edition aside too, within 2 s: it plays, on either side.
        val remaster = song("Music/HG/01.mp3", title = "Paper Lantern (Remastered 2015)", artist = "Glass Rooms", album = "Harbour Glass (Deluxe Edition)", durationMs = 201_500)
        assertEquals(Match.Found(remaster), CardMatcher(listOf(remaster)).match(rooms))
        val original = song("Music/HG/01.mp3", title = "Paper Lantern", artist = "Glass Rooms", album = "Harbour Glass", durationMs = 201_500)
        assertEquals(Match.Found(original), CardMatcher(listOf(original)).match(rooms.copy(title = "Paper Lantern - 2015 Remaster", album = "Harbour Glass (Remastered)")))
        // Two such files: never a guess, it asks.
        val twin = song("Music/Copies/01.mp3", title = "Paper Lantern [2015 Remaster]", artist = "Glass Rooms", album = "Harbour Glass", durationMs = 201_000)
        assertEquals(Match.Maybe(twin), CardMatcher(listOf(remaster, twin)).match(rooms))
        // A song whose name only ends like one keeps its name: "Remastered Hearts" is not "Hearts".
        val hearts = song("Music/HG/02.mp3", title = "Hearts", artist = "Glass Rooms", durationMs = 214_000)
        assertEquals(Match.Missing, CardMatcher(listOf(hearts)).match(rooms.copy(title = "Remastered Hearts")))
    }

    @Test
    fun `a live take is only another live take, on either side`() {
        fun match(fileTitle: String, cardTitle: String): Match =
            CardMatcher(listOf(song("Music/KJB Downloads/x.mp3", title = fileTitle, artist = "Glass Rooms", durationMs = 214_000))).match(rooms.copy(title = cardTitle))
        assertEquals(Match.Missing, match("Paper Lantern (Live)", "Paper Lantern"))
        assertEquals(Match.Missing, match("Paper Lantern - Live at Harbour Hall", "Paper Lantern"))
        assertEquals(Match.Missing, match("Paper Lantern", "Paper Lantern [Live]"))
        assertEquals(Match.Missing, match("Paper Lantern (Remastered 2015)", "Paper Lantern (Live 1985)"))
        assertTrue(match("Paper Lantern (Live at Harbour Hall)", "Paper Lantern - Live") is Match.Maybe)
        assertTrue(match("Paper Lantern [Live] (Remastered 2015)", "Paper Lantern (Live)") is Match.Maybe)
    }

    @Test
    fun `of several copies, the one in a folder named kjb, any case, is the one (item 139)`() {
        // Two copies that fit it all: the one in kjb plays, where two elsewhere ask.
        val other = song("Music/Copies/01.mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 201_000)
        val main = song("kjb/Harbour Glass/01.mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 201_000)
        assertEquals(Match.Found(main), CardMatcher(listOf(other, main)).match(lantern))
        val upper = song("Music/KJB/Harbour Glass/01.mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 201_000)
        assertEquals(Match.Found(upper), CardMatcher(listOf(upper, other)).match(lantern))
        // KJB Downloads is not kjb; two in kjb are never a guess.
        val saved = song("Music/KJB Downloads/01.mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 201_000)
        assertEquals(Match.Maybe(other), CardMatcher(listOf(other, saved)).match(lantern))
        val second = song("kjb/Copies/01.mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 201_000)
        assertEquals(Match.Maybe(main), CardMatcher(listOf(main, second)).match(lantern))
        // At other lengths: the kjb one, even when another is nearer.
        val near = song("Music/Rips/Paper Lantern.mp3", title = "Paper Lantern", durationMs = 205_000)
        val far = song("kjb/Live/Paper Lantern.mp3", title = "Paper Lantern", durationMs = 240_000)
        assertEquals(Match.Maybe(far), CardMatcher(listOf(near, far)).match(lantern))
        // Videos too.
        val video = song("Music/KJB Downloads/x.mp3", title = "Paper Lantern (Official Video)", artist = "Glass Rooms", durationMs = 203_500)
        val kept = song("kjb/Glass Rooms/Paper Lantern.mp3", title = "Paper Lantern [HD]", artist = "Glass Rooms", durationMs = 230_000)
        assertEquals(Match.Maybe(kept), CardMatcher(listOf(video, kept)).match(rooms))
    }

    @Test
    fun `an Artist - Title video whose title holds a version word keeps its title, and is live only when the title says so (Grok review)`() {
        fun match(title: String, card: CardSong): Match {
            val video = song("Music/KJB Downloads/x.mp3", title = title, artist = "Harbour Records", durationMs = 214_000)
            return CardMatcher(listOf(video)).match(card)
        }
        fun asks(title: String, card: CardSong) = assertTrue(title, match(title, card) is Match.Maybe)
        // A song named with live, stereo or mix in it is that song, not a live take or a version.
        asks("Glass Rooms - Live Forever (Official Video)", rooms.copy(title = "Live Forever"))
        asks("Glass Rooms - Stereo Lights", rooms.copy(title = "Stereo Lights"))
        asks("Glass Rooms - Mix Tape Summer [HD]", rooms.copy(title = "Mix Tape Summer"))
        asks("Glass Rooms - Alive", rooms.copy(title = "Alive"))
        asks("Glass Rooms - Remaster (Official Video)", rooms.copy(title = "Remaster"))
        // A version after the title's own dash goes, as after a plain title.
        asks("Glass Rooms - Paper Lantern - Remastered 2015", rooms)
        // The artist half as a channel names itself.
        asks("Glass Rooms VEVO - Paper Lantern", rooms)
        // A live take in an "Artist - Title" video is still only another live take.
        assertEquals(Match.Missing, match("Glass Rooms - Paper Lantern (Live)", rooms))
        assertEquals(Match.Missing, match("Glass Rooms - Paper Lantern - Live at Harbour Hall", rooms))
        asks("Glass Rooms - Paper Lantern (Live)", rooms.copy(title = "Paper Lantern - Live"))
        assertEquals(Match.Missing, match("Glass Rooms - Live Forever", rooms.copy(title = "Live Forever (Live)")))
    }

    @Test
    fun `only a remaster or an edition plays at once - another bracket on the title or the album asks first (Grok review)`() {
        fun file(title: String, album: String) = song("Music/HG/01.mp3", title = title, artist = "Glass Rooms", album = album, durationMs = 201_500)
        val reprise = file("Paper Lantern (Reprise)", "Harbour Glass")
        assertEquals(Match.Maybe(reprise), CardMatcher(listOf(reprise)).match(rooms))
        val disc = file("Paper Lantern", "Harbour Glass (Disc 2)")
        assertEquals(Match.Maybe(disc), CardMatcher(listOf(disc)).match(rooms))
        val acoustic = file("Paper Lantern", "Harbour Glass")
        assertEquals(Match.Maybe(acoustic), CardMatcher(listOf(acoustic)).match(rooms.copy(title = "Paper Lantern (Acoustic)")))
        // A remaster and an expanded or anniversary edition still play.
        val expanded = file("Paper Lantern - 2015 Remaster", "Harbour Glass (Expanded Edition)")
        assertEquals(Match.Found(expanded), CardMatcher(listOf(expanded)).match(rooms))
        val anniversary = file("Paper Lantern", "Harbour Glass [20th Anniversary Edition]")
        assertEquals(Match.Found(anniversary), CardMatcher(listOf(anniversary)).match(rooms))
    }

    @Test
    fun `a newer download for the song whose file is gone leaves the older saved file playing (Grok review)`() {
        val older = song("Music/KJB Downloads/Session 4.mp3", title = "Harbour Records Session 4", artist = "Harbour Records", durationMs = 262_000)
        val newer = listOf(download(rooms, DownloadState.Done("Music/KJB Downloads/Session 4 (2).mp3", 1_800_000_200_000), "d2"), download(rooms, DownloadState.Done(older.path, 1_800_000_100_000)))
        assertEquals(Match.Found(older), cardMatcher(listOf(older), newer.savedCards()).match(rooms))
    }

    @Test
    fun `downloads, sent files, answers and Unicode titles match as before the move to shared (T-A6b-3)`() {
        val mine = song("Music/HG/01.mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 201_500)
        val kept = song("kjb/HG/01.mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 202_000)
        val cafe = song("Music/Ida/03.mp3", title = "Cafe Nandu", artist = "Ida Moss", album = "Elan Vital", durationMs = 232_000)
        val video = song("Music/KJB Downloads/x.mp3", title = "Glass Rooms - Paper Lantern (Official Video)", artist = "Harbour Records", durationMs = 215_000)
        val live = song("Music/KJB Downloads/y.mp3", title = "Ölmarsch (Live)", artist = "Zoë Quay VEVO", durationMs = 300_000)
        val rip = song("Music/Rips/z.mp3", title = "Ölmarsch", artist = "Zoë Quay", durationMs = 255_000)
        val sent = song("Music/Rips/sent.mp3", title = "Something Else", artist = "Auk", durationMs = 100_000)
        val songs = listOf(mine, kept, cafe, video, live, rip, sent)
        val ida = CardSong("Café Ñandú (Remastered 2015)", "Ida Möss", "Élan Vital", 233_000)
        val tide = CardSong("Ölmarsch - Live at Harbour Hall", "Zoë Quay", null, 260_000)
        val auk = CardSong("Something Else", "Auk", null, 100_000)
        val olmarsch = CardSong("Ölmarsch", "Zoë Quay", null, 256_000)
        val gone = VOLUME + "Music/Gone/"
        val matcher = cardMatcher(
            songs,
            listOf(download(rooms, DownloadState.Done(video.path, 1)), download(tide, DownloadState.Done(gone + "deleted.mp3", 1), "d2")).savedCards(),
            // A Yes on a copy since deleted never hides the download still here.
            listOf(CardAnswer(ida, cafe.path, yes = false), CardAnswer(tide, rip.path, yes = true), CardAnswer(rooms, gone + "old.mp3", yes = true)),
            listOf(received(auk, sent.path)),
        )
        val cards = listOf(lantern, ida, rooms, tide, auk, olmarsch)
        assertEquals(
            listOf(Match.Found(kept), Match.Missing, Match.Found(video), Match.Found(rip), Match.Found(sent), Match.Found(rip)),
            cards.map(matcher::match),
        )
        assertEquals(
            listOf(Match.Found(kept), Match.Found(cafe), Match.Maybe(video), Match.Maybe(live), Match.Found(sent), Match.Found(rip)),
            cards.map(CardMatcher(songs)::match),
        )
    }

    @Test
    fun `of two copies of a song, the one in the kjb folder is taken wherever KJB picks (items 105, 139)`() {
        val mine = song("Music/HG/01.mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 201_000)
        val received = song("kjb/Kit Calloway - Paper Lantern.mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 201_500)
        // On a friend's card (CardMatcher, which asks the kjb folder first): two copies that fit it all were never a
        // guess, now the kjb folder's plays.
        assertEquals(Match.Found(received), CardMatcher(listOf(mine, received)).match(lantern))
        assertEquals(Match.Found(received), CardMatcher(listOf(received, mine)).match(lantern))
        // Two copies in the kjb folder, or none: still no guess, as before.
        val twin = song("Music/KJB/Kit Calloway - Paper Lantern (2).mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 201_000)
        assertEquals(Match.Maybe(twin), CardMatcher(listOf(received, twin)).match(lantern))
        // The Camp's copy (CampPart.copy) goes through SongMatcher's own preference: of copies that fit alike, the kjb
        // folder's, and two there are still no guess.
        val kjb = { song: app.lyrify.library.Song -> SongFiles.inKjbFolder(song.path) }
        val tags = ImportSong(location = "Paper Lantern", path = null, title = "Paper Lantern", artist = "Kit Calloway", album = "Harbour Glass", durationMs = 201_000)
        assertEquals(received, SongMatcher(listOf(mine, received), kjb).find(tags))
        assertNull(SongMatcher(listOf(received, twin), kjb).find(tags))
        // By title and artist at another length: within 2 s of the nearest, the kjb folder's wins.
        val near = song("Music/Rips/Paper Lantern.mp3", title = "Paper Lantern", durationMs = 240_000)
        val close = song("Kjb/Rips/Paper Lantern.mp3", title = "Paper Lantern", durationMs = 241_500)
        assertEquals(close, SongMatcher(listOf(near, close), kjb).nearest("Paper Lantern", "Kit Calloway", 201_000))
        val far = song("kjb/Paper Lantern.mp3", title = "Paper Lantern", durationMs = 300_000)
        assertEquals(near, SongMatcher(listOf(near, far), kjb).nearest("Paper Lantern", "Kit Calloway", 201_000))
    }

    @Test
    fun `the kjb folder is any folder named kjb in any case, never KJB Downloads or a name that only starts so`() {
        assertTrue(SongFiles.inKjbFolder("/storage/emulated/0/kjb/a.mp3"))
        assertTrue(SongFiles.inKjbFolder("/storage/emulated/0/Music/KJB/Rips/a.mp3"))
        assertTrue(SongFiles.inKjbFolder("/storage/1A2B-3C4D/Kjb/a.mp3"))
        assertFalse(SongFiles.inKjbFolder("/storage/emulated/0/Music/KJB Downloads/a.mp3"))
        assertFalse(SongFiles.inKjbFolder("/storage/emulated/0/Music/kjbmix/a.mp3"))
        assertFalse("a song named kjb is no folder", SongFiles.inKjbFolder("/storage/emulated/0/Music/kjb"))
    }

    @Test
    fun `a Yes to Is this the song plays that copy from then on, and a No never asks about it again (item 142)`() {
        val single = song("Music/Singles/Paper Lantern.mp3", title = "Paper Lantern", album = "Singles", durationMs = 200_500)
        assertEquals(Match.Maybe(single), CardMatcher(listOf(single)).match(lantern))

        assertEquals(Match.Found(single), cardMatcher(listOf(single), answers = listOf(CardAnswer(lantern, single.path, yes = true))).match(lantern))
        assertEquals(Match.Missing, cardMatcher(listOf(single), answers = listOf(CardAnswer(lantern, single.path, yes = false))).match(lantern))
        // Only for that song and that copy: another friend's song, or another copy, still asks.
        assertEquals(Match.Maybe(single), cardMatcher(listOf(single), answers = listOf(CardAnswer(bell, single.path, yes = false))).match(lantern))
        val other = song("Music/Rips/Paper Lantern.mp3", title = "Paper Lantern", album = "Rips", durationMs = 200_500)
        assertEquals(Match.Maybe(other), cardMatcher(listOf(other), answers = listOf(CardAnswer(lantern, single.path, yes = false))).match(lantern))
        // A Yes to a copy since gone: found by its tags again, as before.
        assertEquals(Match.Maybe(other), cardMatcher(listOf(other), answers = listOf(CardAnswer(lantern, single.path, yes = true))).match(lantern))
        // A Yes plays even where a song saved from YouTube for it would.
        val video = song("Music/KJB Downloads/x.mp3", title = "Paper Lantern (Official Video)", artist = "Kit Calloway", durationMs = 230_000)
        assertEquals(Match.Found(single), cardMatcher(listOf(single, video), listOf(download(lantern, DownloadState.Done(video.path, 1))).savedCards(), listOf(CardAnswer(lantern, single.path, yes = true))).match(lantern))
    }

    @Test
    fun `a No to one copy offers the next copy, and an answer kept reads back as Play or that next copy (Grok review)`() {
        val near = song("Music/Rips/Paper Lantern.mp3", title = "Paper Lantern", artist = "Kit Calloway", album = "Rips", durationMs = 205_000)
        val far = song("Music/Live/Paper Lantern.mp3", title = "Paper Lantern", artist = "Kit Calloway", album = "Live", durationMs = 240_000)
        assertEquals(Match.Maybe(near), CardMatcher(listOf(near, far)).match(lantern))

        val no = DownloadsMemory().answered(lantern, near.path, yes = false)
        assertEquals(Match.Maybe(far), cardMatcher(listOf(near, far), no.items.savedCards(), no.answers).match(lantern))
        val both = no.answered(lantern, far.path, yes = false)
        assertEquals(Match.Missing, cardMatcher(listOf(near, far), both.items.savedCards(), both.answers).match(lantern))
        val yes = no.answered(lantern, far.path, yes = true)
        assertEquals(Match.Found(far), cardMatcher(listOf(near, far), yes.items.savedCards(), yes.answers).match(lantern))
        // Videos too: the next one.
        val video = song("Music/KJB Downloads/a.mp3", title = "Paper Lantern (Official Video)", artist = "Kit Calloway", durationMs = 203_000)
        val other = song("Music/KJB Downloads/b.mp3", title = "Paper Lantern [HD]", artist = "Kit Calloway", durationMs = 260_000)
        assertEquals(Match.Maybe(other), cardMatcher(listOf(video, other), answers = listOf(CardAnswer(lantern, video.path, yes = false))).match(lantern))
    }
    @Test
    fun `one matcher per library read and per change to the saved card songs or answers, none again for the same ones`() = runTest {
        // fx5 (item 16, perf audit findings 1 and 2): every sheet built its own matcher, a second one once Downloads came.
        val libraries = MutableStateFlow<LibraryState>(LibraryState.Loading)
        val downloads = MutableStateFlow(DownloadsUi())
        val files = MutableStateFlow(emptyList<IncomingFile>())
        var builds = 0
        val made = mutableListOf<CardMatcher>()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val job = launch(dispatcher) {
            cardMatchers(libraries, downloads.map { it.items.savedCards() to it.answers }, files, dispatcher) { songs, items, answers, received -> builds++; cardMatcher(songs, items, answers, received) }.collect { made += it }
        }
        assertEquals("nothing before the library is read", 0, builds)
        val library = Library.of(listOf(song("Music/Made up/Tide.mp3", title = "Made-up Tide")), Settings())
        libraries.value = LibraryState.Ready(library)
        assertEquals(1, builds)
        // A download's progress or the list being read changes nothing a matcher uses: no build.
        downloads.value = DownloadsUi(loaded = true)
        downloads.value = DownloadsUi(loaded = true, backgroundLimit = true)
        assertEquals(1, builds)
        // An answer to "Is this the song?" does.
        downloads.value = DownloadsUi(loaded = true, answers = listOf(CardAnswer(CardSong("Made-up Tide", null, null, 0), "/storage/emulated/0/Music/Made up/Tide.mp3", true)))
        assertEquals(2, builds)
        // A new library read does too; the same one again does not.
        libraries.value = LibraryState.Ready(library)
        assertEquals(2, builds)
        assertEquals(2, made.size)
        // A friend's song file on its way changes nothing a matcher uses; saved, it does (fx8).
        files.value = listOf(received(lantern, null, FileStage.RECEIVING))
        files.value = listOf(received(lantern, null, FileStage.RECEIVING).copy(got = 1))
        // Its name written down as it lands (c5) is no song saved yet either (council).
        files.value = listOf(received(lantern, "/storage/emulated/0/Music/Made up/Tide.mp3", FileStage.RECEIVING))
        assertEquals(2, builds)
        files.value = listOf(received(lantern, "/storage/emulated/0/Music/Made up/Tide.mp3"))
        assertEquals(3, builds)
        // A song saved for a friend's card does; the same one saved again, with only a new date, does not.
        val tide = "/storage/emulated/0/Music/Made up/Tide.mp3"
        downloads.value = downloads.value.copy(items = listOf(download(bell, DownloadState.Done(tide, 1))))
        assertEquals(4, builds)
        downloads.value = downloads.value.copy(items = listOf(download(bell, DownloadState.Done(tide, 2))))
        assertEquals(4, builds)
        job.cancel()
    }
}
