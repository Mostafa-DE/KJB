package app.lyrify.huddle

import app.lyrify.backup.ImportSong
import app.lyrify.backup.SongMatcher
import app.lyrify.data.LyricsStatus
import app.lyrify.dl.api.AudioQuality
import app.lyrify.dl.api.DlKind
import app.lyrify.downloads.CardAnswer
import app.lyrify.downloads.DownloadFailure
import app.lyrify.downloads.DownloadItem
import app.lyrify.downloads.DownloadState
import app.lyrify.downloads.DownloadsMemory
import app.lyrify.downloads.DownloadsUi
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.song
import app.lyrify.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import java.util.Locale
import kotlin.random.Random

/** What friends send each other: the messages there and back, padded to a few sizes, and a friend's song found here or not. */
class CardsTest {
    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000)
    private val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 187_500)

    @Test
    fun `a friend's card is clipped as KJB sends one, whatever came`() {
        // c5: titles, artists, albums and notes were taken whole; the history and the card only ellipsized them.
        val long = "Glass ".repeat(100)
        val card = (Messages.decode(Messages.encode(Message.Share("m1", 1, Card(CardKind.SONG, listOf(lantern.copy(title = long, artist = long, album = long)), name = long, note = long.repeat(2))))) as Message.Share).card
        val song = card.songs.single()
        assertTrue(listOfNotNull(song.title, song.artist, song.album, card.name).all { it.length <= Messages.TEXT_MAX })
        assertTrue(card.note!!.length <= Messages.NOTE_MAX)
        // A blank note is none, as KJB sends one.
        assertNull((Messages.decode(Messages.encode(Message.Share("m2", 1, Card(CardKind.SONG, listOf(lantern), note = " ")))) as Message.Share).card.note)
    }

    @Test
    fun `every kind of message comes back as it was sent`() {
        listOf(
            Message.Share("m1", 1_700_000_000_000, Card(CardKind.SONG, listOf(lantern), note = "for the drive")),
            Message.Share("m2", 1_700_000_000_001, Card(CardKind.ALBUM, listOf(lantern, bell), name = "Harbour Glass")),
            Message.Share("m3", 1_700_000_000_002, Card(CardKind.PLAYLIST, listOf(bell, lantern), name = "Sunday", note = "For the drive")),
            Message.Share("m4", 1_700_000_000_003, Card(CardKind.SONG, listOf(CardSong("وردة", null, null, 90_000)))),
            Message.Play("m5", 1_700_000_000_004, bell),
            Message.Play("m7", 1_700_000_000_006, lantern, favourite = true),
            Message.Bye("m6", 1_700_000_000_005),
            Message.Profile("m8", 1_700_000_000_007, "Juniper"),
            Message.Profile("m9", 1_700_000_000_008, "Juniper Vale", taken = true),
            Message.Profile("m10", 1_700_000_000_009, "Juniper", self = "AAECAwQFBgcICQoLDA0ODw"),
        ).forEach { message -> assertEquals(message, Messages.decode(Messages.encode(message))) }
    }

    @Test
    fun `a profile carries a name as KJB keeps names, and one without any is dropped`() {
        assertEquals(1024, Messages.encode(Message.Profile("m1", 1, "Juniper", taken = true)).size)
        val spaced = Messages.decode(Messages.encode(Message.Profile("m1", 1, "  Junco ‮  Vale ")))
        assertEquals(Message.Profile("m1", 1, "Junco Vale"), spaced)
        assertNull(Messages.decode(Messages.encode(Message.Profile("m1", 1, " ‎ "))))
    }

    @Test
    fun `every message is padded to one of a few sizes, so its length tells little`() {
        assertEquals(1024, Messages.encode(Message.Play("m1", 1, lantern)).size)
        assertEquals(1024, Messages.encode(Message.Bye("m1", 1)).size)
        assertEquals(1024, Messages.encode(Message.Share("m1", 1, Card(CardKind.SONG, listOf(lantern)))).size)
        val fifty = Card(CardKind.PLAYLIST, (1..50).map { lantern.copy(title = "Song $it") }, name = "Long")
        assertEquals(4 * 1024, Messages.encode(Message.Share("m1", 1, fifty)).size)
        val hundred = Card(CardKind.PLAYLIST, (1..100).map { lantern.copy(title = "Song $it") }, name = "Long")
        assertEquals(16 * 1024, Messages.encode(Message.Share("m1", 1, hundred)).size)
    }

    @Test
    fun `a list too long for one message keeps its first songs, as many as fit`() {
        val long = "x".repeat(Messages.TEXT_MAX)
        val huge = Card(CardKind.PLAYLIST, (1..Messages.SONGS_MAX).map { CardSong("${long.drop(4)} $it", long, long, 1_000L * it) }, name = "Huge")
        val bytes = Messages.encode(Message.Share("m1", 1, huge))
        assertEquals(48 * 1024, bytes.size)
        val back = Messages.decode(bytes) as Message.Share
        assertTrue(back.card.songs.size in 1 until Messages.SONGS_MAX)
        assertEquals(huge.songs.take(back.card.songs.size), back.card.songs)
    }

    @Test
    fun `a play with long tags of two bytes a character still fits its kilobyte, its tags cut`() {
        val long = "ن".repeat(Messages.TEXT_MAX)
        val play = Message.Play("m1", 1_700_000_000_000, CardSong(long, long, long, 200_000), favourite = true)
        val bytes = Messages.encode(play)
        assertEquals(1024, bytes.size)
        val back = Messages.decode(bytes) as Message.Play
        assertTrue(long.startsWith(back.song.title))
        assertTrue(back.song.title.isNotEmpty())
        assertEquals(200_000L, back.song.durationMs)
        assertTrue(back.favourite)
    }

    @Test
    fun `a now comes back with its state and place, padded to a kilobyte, its long tags cut, and a state of a newer KJB is dropped`() {
        listOf(
            Message.Now("m1", 1_700_000_000_000, lantern, NowState.PLAYING, 72_000, favourite = true),
            Message.Now("m2", 1_700_000_000_001, bell, NowState.PAUSED, 0),
            Message.Now("m3", 1_700_000_000_002, bell, NowState.STOPPED, 187_000),
        ).forEach { now ->
            assertEquals(1024, Messages.encode(now).size)
            assertEquals(now, Messages.decode(Messages.encode(now)))
        }
        val long = "ن".repeat(Messages.TEXT_MAX)
        val back = Messages.decode(Messages.encode(Message.Now("m4", 1, CardSong(long, long, long, 200_000), NowState.PLAYING, 5_000))) as Message.Now
        assertTrue(long.startsWith(back.song.title))
        assertEquals(5_000L, back.positionMs)
        assertNull(Messages.decode("""{"v":1,"i":"m1","t":1,"k":"now","s":{"t":"Paper Lantern","d":1},"e":"rewinding","p":0}""".toByteArray() + byteArrayOf(0x80.toByte())))
        assertNull("no place", Messages.decode("""{"v":1,"i":"m1","t":1,"k":"now","s":{"t":"Paper Lantern","d":1},"e":"paused"}""".toByteArray() + byteArrayOf(0x80.toByte())))
    }

    @Test
    fun `a now tells when this playing began and when playing last stopped, and a KJB 4_2_0 reads it as it did, passing over both (ho1)`() {
        val playing = Message.Now("m1", 1_700_000_000_000, lantern, NowState.PLAYING, 72_000, playingSince = 1_699_999_000_000)
        val paused = Message.Now("m2", 1_700_000_000_001, bell, NowState.PAUSED, 0, lastPlayed = 1_700_000_000_001)
        fun sent(message: Message): JsonObject = Messages.encode(message).let { box -> Json.parseToJsonElement(box.copyOfRange(0, box.indexOf(0x80.toByte())).decodeToString()) as JsonObject }
        for (now in listOf(playing, paused)) {
            assertEquals("still a kilobyte", 1024, Messages.encode(now).size)
            assertEquals(now, Messages.decode(Messages.encode(now)))
        }
        // KJB 4.2.0 reads a now's own keys only (v4.2.0 Cards.kt:327-335, from any JSON object, BackupSections.kt:426-427)
        // and passes over any other (its own CardsTest:623). The two times are new keys beside those, "ps" and "pl"; without
        // them the now is the one a 4.2 phone sends, read the same.
        assertEquals(setOf("ps"), sent(playing).keys - setOf("v", "i", "t", "k", "s", "e", "p", "f", "j"))
        assertEquals(setOf("pl"), sent(paused).keys - setOf("v", "i", "t", "k", "s", "e", "p", "f", "j"))
        assertEquals(playing.copy(playingSince = null), Messages.decode(boxed(JsonObject(sent(playing) - "ps").toString())))
        assertEquals(paused.copy(lastPlayed = null), Messages.decode(boxed(JsonObject(sent(paused) - "pl").toString())))
        // A time that is not one reads as none.
        val odd = Messages.decode(boxed("""{"v":1,"i":"m1","t":1,"k":"now","s":{"t":"Paper Lantern","d":1},"e":"paused","p":0,"ps":"soon","pl":-5}""")) as Message.Now
        assertNull(odd.playingSince)
        assertNull(odd.lastPlayed)
    }

    @Test
    fun `a now names the open Camp its sender is in, and a KJB 4_2_0 reads it as it did, passing over the key (cj1)`() {
        val camp = "Y2FtcC1vbmUtMTIzNDU2Nw"
        val playing = Message.Now("m1", 1_700_000_000_000, lantern, NowState.PLAYING, 72_000, playingSince = 1_699_999_000_000, openCamp = camp)
        fun sent(message: Message): JsonObject = Messages.encode(message).let { box -> Json.parseToJsonElement(box.copyOfRange(0, box.indexOf(0x80.toByte())).decodeToString()) as JsonObject }
        assertEquals("still a kilobyte", 1024, Messages.encode(playing).size)
        assertEquals(playing, Messages.decode(Messages.encode(playing)))
        // KJB 4.2.0 reads a now's own keys only (v4.2.0 Cards.kt:327-335) and passes over any other (its own CardsTest:623).
        // The Camp's id is one new key beside those, "oc", never "c" (PlayLog's NOT_CAMP marks a Camp song by "c":);
        // without it the now is the one a 4.2 phone sends, read the same.
        assertEquals(setOf("ps", "oc"), sent(playing).keys - setOf("v", "i", "t", "k", "s", "e", "p", "f", "j"))
        assertFalse("\"c\":" in sent(playing).toString())
        assertEquals(playing.copy(openCamp = null), Messages.decode(boxed(JsonObject(sent(playing) - "oc").toString())))
        assertNull("none unless named", (Messages.decode(Messages.encode(playing.copy(openCamp = null))) as Message.Now).openCamp)
        // An id that is not a Camp's reads as none.
        val odd = Messages.decode(boxed("""{"v":1,"i":"m1","t":1,"k":"now","s":{"t":"Paper Lantern","d":1},"e":"playing","p":0,"oc":"not a camp"}""")) as Message.Now
        assertNull(odd.openCamp)
    }

    @Test
    fun `a now with a cover brings it back, every cover in one size that seals within the server's 12 KiB, and a friend's too large reads as none`() {
        val largest = Random(7).nextBytes(Messages.COVER_MAX_BYTES)
        val long = "ن".repeat(Messages.TEXT_MAX)
        val now = Message.Now("m1", 1_700_000_000_000, CardSong(long, long, long, 200_000), NowState.PLAYING, 0, favourite = true, cover = NowCover(largest))
        val bytes = Messages.encode(now)
        assertEquals(10 * 1024, bytes.size)
        assertEquals("a small cover, the same size: its length tells nothing of the picture", 10 * 1024, Messages.encode(now.copy(song = lantern, cover = NowCover(byteArrayOf(1, 2, 3)))).size)
        val back = Messages.decode(bytes) as Message.Now
        assertArrayEquals(largest, back.cover?.jpeg)
        assertEquals("its tags cut as a now's without a cover", (Messages.decode(Messages.encode(now.copy(cover = null))) as Message.Now).song, back.song)
        assertTrue(back.favourite)
        // huddle-server's limit for a now (src/lib/limits.ts, dataBytes.now).
        val sealed = HuddleCrypto.seal(ByteArray(32), bytes, "box".encodeToByteArray(), SecureRandom())
        assertTrue("${sealed.size} bytes sealed", sealed.size <= 12 * 1024)
        // A friend's KJB that sends a cover over the limit, or one that is not base64url: the now reads, without it.
        for (cover in listOf(HuddleCrypto.encode(ByteArray(Messages.COVER_MAX_BYTES + 1)), "not base64!")) {
            val read = Messages.decode("""{"v":1,"i":"m1","t":1,"k":"now","s":{"t":"Paper Lantern","d":1},"e":"playing","p":0,"j":"$cover"}""".toByteArray() + byteArrayOf(0x80.toByte())) as Message.Now
            assertNull(read.cover)
            assertEquals(NowState.PLAYING, read.state)
        }
    }

    @Test
    fun `a now's state is written the same in any phone language, so a Turkish phone's playing reads on every other`() {
        val now = Message.Now("m1", 1_700_000_000_000, lantern, NowState.PLAYING, 72_000)
        val before = Locale.getDefault()
        val sealed = try {
            // Turkish lower-cases "I" to a dotless "ı": "playıng" would read on no other phone.
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            Messages.encode(now)
        } finally {
            Locale.setDefault(before)
        }
        assertEquals(now, Messages.decode(sealed))
    }

    @Test
    fun `a title, artist, album, list name or note loses the controls that reorder or hide text`() {
        val tricky = "Paper\u202E Lantern\u0007\u2066"
        val share = Message.Share("m1", 1, Card(CardKind.PLAYLIST, listOf(CardSong(tricky, tricky, tricky, 1_000)), name = tricky, note = tricky))
        val card = (Messages.decode(Messages.encode(share)) as Message.Share).card
        val clean = "Paper Lantern"
        assertEquals(CardSong(clean, clean, clean, 1_000), card.songs.single())
        assertEquals(clean, card.name)
        assertEquals(clean, card.note)
    }

    @Test
    fun `what is not a message of this version is dropped`() {
        assertNull(Messages.decode(ByteArray(0)))
        assertNull(Messages.decode(ByteArray(1024)))
        assertNull(Messages.decode("not json".toByteArray() + byteArrayOf(0x80.toByte())))
        assertNull(Messages.decode("""{"v":1,"i":"m1","t":1,"k":"wave"}""".toByteArray() + byteArrayOf(0x80.toByte())))
        assertNull(Messages.decode("""{"v":9,"i":"m1","t":1,"k":"bye"}""".toByteArray() + byteArrayOf(0x80.toByte())))
        assertNull(Messages.decode("""{"v":1,"i":"m1","t":1,"k":"share","c":{"k":"song","s":[]}}""".toByteArray() + byteArrayOf(0x80.toByte())))
        assertEquals(Message.Bye("m1", 1), Messages.decode("""{"v":1,"i":"m1","t":1,"k":"bye"}""".toByteArray() + byteArrayOf(0x80.toByte(), 0, 0)))
    }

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

        assertEquals(Match.Found(video), CardMatcher(listOf(video), listOf(download(rooms, done))).match(rooms))
        // Only for that song: another friend's song, or a download made for none, is found by its tags as before.
        assertEquals(Match.Missing, CardMatcher(listOf(video), listOf(download(rooms, done))).match(bell))
        assertEquals(Match.Missing, CardMatcher(listOf(video), listOf(download(null, done))).match(rooms))
        // Still to come, or not saved: nothing to play yet.
        val waiting = listOf(download(rooms, DownloadState.Queued), download(rooms, DownloadState.Running, "d2"), download(rooms, DownloadState.Failed(DownloadFailure.OFFLINE), "d3"))
        assertEquals(Match.Missing, CardMatcher(listOf(video), waiting).match(rooms))
        // The file deleted since: not in the library, so not played.
        assertEquals(Match.Missing, CardMatcher(emptyList(), listOf(download(rooms, done))).match(rooms))
        // Saved twice: the newer one, first on the list.
        val again = song("Music/KJB Downloads/Session 4 (2).mp3", title = "Harbour Records Session 4", artist = "Harbour Records", durationMs = 262_000)
        val both = listOf(download(rooms, DownloadState.Done(again.path, 1_800_000_200_000), "d2"), download(rooms, done))
        assertEquals(Match.Found(again), CardMatcher(listOf(video, again), both).match(rooms))
    }

    // A friend's song file, received and saved (spec 3.3, fx8)

    /** The friend's song file for [song], as Huddle keeps it: saved at [saved], or still at [stage]. */
    private fun received(song: CardSong, saved: String?, stage: FileStage = FileStage.SAVED, fileId: String = "Zm9vYmFyYmF6cXV4MTIzNA") =
        IncomingFile(fileId, "f-kit", song, SongFile("audio:mp3:" + "a1".repeat(32), "mp3", fileId, "kjb-huddle.up.railway.app", 1_000, 1, 9_000_000), stage, saved = saved)

    @Test
    fun `a song file a friend sent plays from their card once saved, whatever its tags say`() {
        // The owner's r5: tags the library reads otherwise never matched the card, and nothing linked the saved file to it.
        val file = song("Music/kjb/Kit Calloway - Paper Lantern.mp3", title = "Track 01", artist = null, durationMs = 199_000)

        assertEquals(Match.Found(file), CardMatcher(listOf(file), received = listOf(received(lantern, file.path))).match(lantern))
        // Only for that song.
        assertEquals(Match.Missing, CardMatcher(listOf(file), received = listOf(received(lantern, file.path))).match(bell))
        // Still to come, or saved where the library has nothing (not scanned yet, a skipped folder, deleted since): by its tags.
        assertEquals(Match.Missing, CardMatcher(listOf(file), received = listOf(received(lantern, null, FileStage.RECEIVING))).match(lantern))
        assertEquals(Match.Missing, CardMatcher(emptyList(), received = listOf(received(lantern, file.path))).match(lantern))
        // Received twice: the newer one, last on Huddle's list.
        val again = song("Music/kjb/Kit Calloway - Paper Lantern (1).mp3", title = "Track 01", artist = null, durationMs = 199_000)
        assertEquals(Match.Found(again), CardMatcher(listOf(file, again), received = listOf(received(lantern, file.path), received(lantern, again.path, fileId = "b2"))).match(lantern))
        // Its audio on this phone already (u6): the card plays the user's own copy, whatever its tags, never a file of theirs.
        val own = song("Music/Rips/Track 07.mp3", title = "Track 07", artist = null, durationMs = 199_000)
        assertEquals(Match.Found(own), CardMatcher(listOf(own), received = listOf(received(lantern, own.path).copy(had = true))).match(lantern))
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
        assertEquals(Match.Found(older), CardMatcher(listOf(older), newer).match(rooms))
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

    /** A made-up wake-up address, as Firebase's look. */
    private val push = "cXk1:APA91b" + "Qx_7-z".repeat(25)
    private val file = SongFile("audio-mp3:" + "a1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", "kjb-huddle.up.railway.app", 8_400_000, 9, 1_700_259_200_000, key = "k".repeat(43), token = "t".repeat(43), campId = "Y2FtcC1vbmUtMTIzNDU2Nw")
    private val camp = Message.CampState(
        "m1", 1_700_000_000_000, "Y2FtcC1vbmUtMTIzNDU2Nw", seq = 12, serverMs = 1_700_000_000_250, positionMs = 61_000, playing = true,
        song = lantern, hash = "audio-mp3:" + "a1".repeat(32), fileId = "Zm9vYmFyYmF6cXV4MTIzNA",
        next = listOf(CampSong(bell, "audio-flac:" + "b2".repeat(32))), control = CampControl.EVERYONE, membersAdd = true, autoSend = false, membersKeep = false,
        members = listOf(CampMember("Juniper", CampMemberState.LISTENING), CampMember("Rook", CampMemberState.STEPPED_OUT)),
    )

    /** [json] as a message box holds it, as a friend's KJB of any version could send it. */
    private fun boxed(json: String): ByteArray = json.toByteArray() + byteArrayOf(0x80.toByte())

    @Test
    fun `KJB 4_2's messages come back as they were sent`() {
        val campId = "Y2FtcC1vbmUtMTIzNDU2Nw"
        listOf(
            Message.Profile("m1", 1, "Juniper", self = "AAECAwQFBgcICQoLDA0ODw", push = push, level = Messages.LEVEL),
            Message.Share("m2", 2, Card(CardKind.SONG, listOf(lantern), note = "for the drive", file = file)),
            Message.Share("m3", 3, Card(CardKind.SONG, listOf(lantern), file = file.copy(key = null, token = null, campId = null))),
            camp,
            camp.copy(id = "m4", song = null, hash = null, fileId = null, next = emptyList(), members = emptyList(), playing = false, ended = true),
            Message.CampSignal("m5", 5, campId, CampSignalType.INVITE, song = lantern, startedAt = 1_699_999_000_000),
            Message.CampSignal("m6", 6, campId, CampSignalType.JOIN),
            Message.CampSignal("m7", 7, campId, CampSignalType.LEAVE),
            Message.CampSignal("m8", 8, campId, CampSignalType.STEP_OUT),
            Message.CampSignal("m9", 9, campId, CampSignalType.REJOIN),
            Message.CampSignal("m10", 10, campId, CampSignalType.END),
            Message.CampSignal("m11", 11, campId, CampSignalType.ASK_SKIP, seq = 12),
            Message.CampSignal("m12", 12, campId, CampSignalType.ADD, song = bell, hash = "audio-flac:" + "b2".repeat(32)),
            Message.CampSignal("m13", 13, campId, CampSignalType.NEED, hash = "audio-mp3:" + "a1".repeat(32)),
            Message.CampSignal("m14", 14, campId, CampSignalType.CONTROL, action = CampAction.SEEK, positionMs = 90_000),
            Message.CampSignal("m15", 15, campId, CampSignalType.CONTROL, action = CampAction.NEXT),
            Message.CampSignal("m16", 16, null, CampSignalType.RESEND, song = lantern, hash = "audio-mp3:" + "a1".repeat(32), fileId = "Zm9vYmFyYmF6cXV4MTIzNA"),
        ).forEach { message -> assertEquals(message, Messages.decode(Messages.encode(message))) }
    }

    @Test
    fun `a Camp's state fills 8,000 bytes, a signal and a song's file card 1 KiB, their long tags cut to fit`() {
        assertEquals(8_000, Messages.encode(camp).size)
        assertEquals(8_000, Messages.encode(camp.copy(song = null, hash = null, next = emptyList(), members = emptyList())).size)
        assertEquals(1024, Messages.encode(Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.JOIN)).size)
        assertEquals(1024, Messages.encode(Message.Share("m1", 1, Card(CardKind.SONG, listOf(lantern), file = file))).size)
        val long = "ن".repeat(Messages.TEXT_MAX)
        val tagged = CardSong(long, long, long, 200_000)
        val state = Messages.decode(Messages.encode(camp.copy(song = tagged, next = List(20) { CampSong(tagged, "h$it") }))) as Message.CampState
        assertTrue(long.startsWith(state.song!!.title))
        assertEquals(20, state.next.size)
        assertEquals(state.members, camp.members)
        val invite = Messages.decode(Messages.encode(Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.INVITE, song = tagged, startedAt = 5))) as Message.CampSignal
        assertTrue(long.startsWith(invite.song!!.title))
        val sent = Messages.encode(Message.Share("m1", 1, Card(CardKind.SONG, listOf(tagged), file = file)))
        assertEquals(1024, sent.size)
        assertEquals(file, (Messages.decode(sent) as Message.Share).card.file)
    }

    @Test
    fun `a Camp's state carries the song playing and the next 20, over an hour, and at its longest fits the server's 8 KiB sealed`() {
        val hash = "audio:flac:" + "c3".repeat(32)
        // Ordinary tags: the next 20 of a longer queue, whole, so the Camp plays on an hour without its host.
        val queue = List(25) { CardSong("Lantern Song $it", "Ida Moss and the Harbour Choir", "Harbour Glass (Deluxe Edition)", 200_000) }
        val members = List(9) { CampMember("Friend number $it", CampMemberState.LISTENING, self = "AAECAwQFBgcICQoLDA0ODw") }
        val read = Messages.decode(Messages.encode(camp.copy(next = queue.map { CampSong(it, hash) }, members = members))) as Message.CampState
        assertEquals(lantern, read.song)
        assertEquals(queue.take(20).map { CampSong(it, hash) }, read.next)
        assertEquals(members, read.members)
        // Every tag, hash and name at its longest, in a script of 4 bytes a character.
        val long = "\uD834\uDD1E".repeat(Messages.TEXT_MAX / 2)
        val longest = CardSong(long, long, long, Long.MAX_VALUE)
        // Each song with who added it and their favourite (4.3).
        val full = camp.copy(
            song = longest, hash = "x".repeat(128), fileId = "Zm9vYmFyYmF6cXV4MTIzNA", by = "AAECAwQFBgcICQoLDA0ODw", favourite = true,
            next = List(20) { CampSong(longest, "x".repeat(128), by = "AAECAwQFBgcICQoLDA0ODw", favourite = true) },
            // Each getting the song too (cm1, 4.3).
            members = List(9) { CampMember("\uD834\uDD1E".repeat(Invites.NAME_MAX / 2), CampMemberState.STEPPED_OUT, self = "AAECAwQFBgcICQoLDA0ODw", getting = true) },
        )
        val plain = Messages.encode(full)
        assertEquals(8_000, plain.size)
        assertEquals(full.members, (Messages.decode(plain) as Message.CampState).members)
        // 4.3's reactions never push it over: beside who added each song, their favourite and each member getting it, the 12
        // at most, each the longest emoji of the twelve (4.4, rx2) with its sender, leave such a state exactly as it was.
        val reactions = List(Messages.CAMP_REACTIONS_MAX) { CampReaction("cmVhY3Qtb25lLTEyMzQ1N${"%c".format('A' + it)}", longestReaction, Long.MAX_VALUE, self = "AAECAwQFBgcICQoLDA0ODw") }
        assertArrayEquals(plain, Messages.encode(full.copy(reactions = reactions)))
        // cm1 (4.3): who can join at the top ("j") and each of the 9 members getting the song ("o") and controlling ("c"),
        // beside the 12 reactions and who added each song and their favourite ("w", "f"): still one 8,000-byte state. What
        // gives way, in order: the reactions, then the songs' tags, cut by half till it fits; never a member, a flag or
        // who can join.
        val most = full.copy(join = CampJoin.FREE, members = full.members.map { it.copy(controls = true) }, reactions = reactions)
        val box = Messages.encode(most)
        assertEquals(8_000, box.size)
        val back = Messages.decode(box) as Message.CampState
        assertEquals(most.members, back.members)
        assertEquals(CampJoin.FREE, back.join)
        assertTrue("the reactions went first", back.reactions.isEmpty())
        assertEquals(20, back.next.size)
        assertTrue("then the tags were cut", back.song!!.title.length < longest.title.length)
        assertTrue(HuddleCrypto.seal(ByteArray(32), box, "b".repeat(43).encodeToByteArray(), SecureRandom()).size <= 8 * 1024)
        // The room left once every tag is cut to its least (one character): what the hashes, the members and the flags
        // leave, far from the 8,000 bytes a state takes.
        val one = CardSong("a", "a", "a", Long.MAX_VALUE)
        val least = most.copy(song = one, next = most.next.map { it.copy(song = one) }, reactions = emptyList())
        val used = Messages.encode(least).indexOfFirst { it == 0x80.toByte() }
        assertTrue("$used of 8,000 bytes with the tags at their least", used <= 6_500)
        // Of which cm1's "j", "o" and "c" take under 200 bytes.
        val bare = least.copy(join = CampJoin.INVITE, members = least.members.map { it.copy(getting = false, controls = false) })
        val cm1 = used - Messages.encode(bare).indexOfFirst { it == 0x80.toByte() }
        assertTrue("$cm1 bytes for who can join, getting and controls", cm1 < 200)
        // huddle-server keeps a camp message of 8 KiB at most (limits.ts dataBytes.camp), counted sealed.
        val sealed = HuddleCrypto.seal(ByteArray(32), plain, "b".repeat(43).encodeToByteArray(), SecureRandom())
        assertTrue("${sealed.size}", sealed.size <= 8 * 1024)
    }

    @Test
    fun `Get a friend's copy asks with a signal of no Camp, 1 KiB, that 4_0 and 4_1 drop, and the answer not here comes back so`() {
        // Item 140: the song as the card names it, nothing else; the answer when the phone has none names it back.
        val want = Message.CampSignal("m1", 1, null, CampSignalType.WANT, song = lantern)
        val notHere = Message.CampSignal("m2", 2, null, CampSignalType.NOT_HERE, song = lantern)
        // Not now, the owner's answer while they choose (fx13), the same way.
        val notNow = Message.CampSignal("m3", 3, null, CampSignalType.NOT_NOW, song = lantern)
        for (message in listOf(want, notHere, notNow)) {
            val box = Messages.encode(message)
            assertEquals(1024, box.size)
            assertEquals(message, Messages.decode(box))
            // A kind 4.0 and 4.1 do not know: their KJB drops it, as any message of an unknown kind (never a song's card).
            val json = box.decodeToString()
            assertTrue(json, json.contains(""""k":"signal""""))
            assertFalse(json, json.contains(""""c":"""))
        }
        // Long tags are cut to fit, as every signal's.
        val long = "ن".repeat(Messages.TEXT_MAX)
        val cut = Messages.decode(Messages.encode(want.copy(song = CardSong(long, long, long, 200_000)))) as Message.CampSignal
        assertTrue(long.startsWith(cut.song!!.title))
    }

    @Test
    fun `a want or a not here opens only with its song, never of a Camp, and leaves out what another type takes`() {
        val head = """{"v":1,"i":"m1","t":1,"k":"signal","q":"""
        assertNull("a want without its song", Messages.decode(boxed(head + """{"y":"want"}}""")))
        assertNull("a not here without its song", Messages.decode(boxed(head + """{"y":"not_here"}}""")))
        assertNull("a want with a song that does not read", Messages.decode(boxed(head + """{"y":"want","s":{"d":1}}}""")))
        val song = CardSong("Paper Lantern", null, null, 1)
        // A want with a file (u6) is the need it to a card on request: its file read too.
        assertEquals(
            Message.CampSignal("m1", 1, null, CampSignalType.WANT, song = song, fileId = "Zm9vYmFyYmF6cXV4MTIzNA"),
            Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"want","s":{"t":"Paper Lantern","d":1},"h":"x","g":"Zm9vYmFyYmF6cXV4MTIzNA","later":true}}""")),
        )
        assertEquals(Message.CampSignal("m1", 1, null, CampSignalType.NOT_HERE, song = song), Messages.decode(boxed(head + """{"y":"not_here","s":{"t":"Paper Lantern","d":1}}}""")))
        assertNull("a not now without its song", Messages.decode(boxed(head + """{"y":"not_now"}}""")))
        assertEquals(Message.CampSignal("m1", 1, null, CampSignalType.NOT_NOW, song = song), Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"not_now","s":{"t":"Paper Lantern","d":1}}}""")))
    }

    @Test
    fun `a song's file on request and the answers have it and need it read back, and an older card, answer or key read as before`() {
        // u6: a 4.4 card whose file goes up only on request, "r" in its file; one without "r" is today's, uploaded as ever.
        val asked = file.copy(campId = null, onRequest = true)
        val share = Messages.encode(Message.Share("m1", 1, Card(CardKind.SONG, listOf(lantern), file = asked)))
        assertEquals(1024, share.size)
        assertEquals(asked, (Messages.decode(share) as Message.Share).card.file)
        assertTrue(share.decodeToString().contains(""""r":true"""))
        assertFalse((Messages.decode(Messages.encode(Message.Share("m2", 2, Card(CardKind.SONG, listOf(lantern), file = asked.copy(onRequest = false))))) as Message.Share).card.file!!.onRequest)
        // A KJB before reads past "r", as any key it does not know: its card and file are the ones it always read.
        val head = """{"v":1,"i":"m1","t":1,"k":"share","c":{"k":"song","s":[{"t":"Paper Lantern","d":1}],"f":"""
        val older = """{"h":"x","x":"mp3","g":"Zm9vYmFyYmF6cXV4MTIzNA","o":"kjb-huddle.up.railway.app","z":10,"b":1,"e":5"""
        assertFalse((Messages.decode(boxed("$head$older}}}")) as Message.Share).card.file!!.onRequest)
        assertEquals(
            SongFile("x", "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", "kjb-huddle.up.railway.app", 10, 1, 5, onRequest = true),
            (Messages.decode(boxed("""$head$older,"r":true,"later":1},"later":2},"later":3}""")) as Message.Share).card.file,
        )

        // The answers name that file alone: have it, a signal of no Camp; need it, a want as Get <name>'s copy is, with the file.
        val fileId = "Zm9vYmFyYmF6cXV4MTIzNA"
        val have = Message.CampSignal("m3", 3, null, CampSignalType.HAVE, fileId = fileId)
        val need = Message.CampSignal("m4", 4, null, CampSignalType.WANT, song = lantern, fileId = fileId)
        for (answer in listOf(have, need)) {
            val box = Messages.encode(answer)
            assertEquals(1024, box.size)
            assertEquals(answer, Messages.decode(box))
        }
        val signal = """{"v":1,"i":"m1","t":1,"k":"signal","q":"""
        assertEquals(have, Messages.decode(boxed("""{"v":1,"i":"m3","t":3,"k":"signal","q":{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"have","g":"$fileId","s":{"t":"Paper Lantern","d":1},"later":1}}""")))
        assertNull("a have it without its file", Messages.decode(boxed(signal + """{"y":"have"}}""")))
        // An older want, without the file: Get <name>'s copy as ever.
        assertEquals(Message.CampSignal("m1", 1, null, CampSignalType.WANT, song = CardSong("Paper Lantern", null, null, 1)), Messages.decode(boxed(signal + """{"y":"want","s":{"t":"Paper Lantern","d":1}}}""")))
    }

    @Test
    fun `a signal without what its type takes, or of a type a newer KJB tells, does not open`() {
        val head = """{"v":1,"i":"m1","t":1,"k":"signal","q":"""
        assertNull("an invite without its song", Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"invite","r":5}}""")))
        assertNull("an ask to skip without the state it skips", Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"ask_skip"}}""")))
        assertNull("a need without the song's hash", Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"need"}}""")))
        assertNull("a control without its action", Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"control"}}""")))
        assertNull("a join without its Camp", Messages.decode(boxed(head + """{"y":"join"}}""")))
        assertNull("a resend without its file", Messages.decode(boxed(head + """{"y":"resend","s":{"t":"Paper Lantern","d":1},"h":"x"}}""")))
        assertNull("a type of a newer KJB", Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"wave"}}""")))
        assertNull("a control's action of a newer KJB", Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"control","a":"shuffle"}}""")))
        assertEquals(
            Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.JOIN),
            Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"join","later":true}}""")),
        )
    }

    @Test
    fun `a Camp's state from a newer KJB reads what this one knows, and one without its Camp or place does not open`() {
        val head = """{"v":1,"i":"m1","t":1,"k":"camp","q":"""
        val newer = Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","o":3,"r":1000,"p":0,"b":true,"y":"by_vote","m":[{"n":"Juniper","e":"dancing"},{"n":"Rook","e":"listening"}],"later":1}}""")) as Message.CampState
        assertEquals("a control this KJB does not know: only the host", CampControl.HOST, newer.control)
        assertEquals("a member in a state this KJB does not know is left out", listOf(CampMember("Rook", CampMemberState.LISTENING)), newer.members)
        assertNull(newer.song)
        assertNull("no Camp", Messages.decode(boxed(head + """{"o":3,"r":1000,"p":0,"b":true}}""")))
        assertNull("no place", Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","o":3,"r":1000,"b":true}}""")))
        assertNull("no camp at all", Messages.decode(boxed("""{"v":1,"i":"m1","t":1,"k":"camp"}""")))
    }

    @Test
    fun `a Camp's members tell who each is, longest present first, and a host who leaves hands the Camp over with a signal`() {
        val members = listOf(
            CampMember("Juniper", CampMemberState.LISTENING, self = "AAECAwQFBgcICQoLDA0ODw"),
            CampMember("Rook", CampMemberState.STEPPED_OUT, self = "EBESExQVFhcYGRobHB0eHw"),
        )
        assertEquals(members, (Messages.decode(Messages.encode(camp.copy(members = members))) as Message.CampState).members)
        val handOver = Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.HAND_OVER)
        assertEquals(handOver, Messages.decode(Messages.encode(handOver)))
        val head = """{"v":1,"i":"m1","t":1,"k":"camp","q":"""
        val odd = Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","o":3,"r":1000,"p":0,"b":true,"m":[{"n":"Rook","e":"listening","w":"short"}]}}""")) as Message.CampState
        assertEquals("an id that is not one reads as none", listOf(CampMember("Rook", CampMemberState.LISTENING)), odd.members)
    }

    // A Camp's reactions (4.3, rx1; eighteen in 4.4, rx2)

    /** The emoji of [Messages.CAMP_REACTIONS] that takes the most bytes in a message. */
    private val longestReaction = Messages.CAMP_REACTIONS.maxBy { it.encodeToByteArray().size }

    private val reacted = listOf(
        CampReaction("cmVhY3Qtb25lLTEyMzQ1Ng", "❤️", 1_000, self = "AAECAwQFBgcICQoLDA0ODw"),
        CampReaction("cmVhY3QtdHdvLTEyMzQ1Ng", "🤘", 1_200, self = "EBESExQVFhcYGRobHB0eHw"),
    )

    @Test
    fun `a Camp's state carries the last moments' reactions with who sent each, and a member's own go to its host in 1 KiB`() {
        // 4.3's six first, in their order, then 4.4's twelve (rx2): pig face, pig, angry, guitar, dancing, loudly crying, a
        // tear, a drum (rp1, the owner: brighter than the music notes it replaced), mind blown, heart hands, sleepy and
        // cool. A message still carries the newest 12 at most (CAMP_REACTIONS_MAX), whatever the list's length.
        assertEquals(listOf("❤️", "🔥", "😂", "😮", "👏", "🤘", "🐷", "🐖", "😡", "🎸", "💃", "😭", "😢", "🥁", "🤯", "🫶", "😴", "😎"), Messages.CAMP_REACTIONS)
        assertEquals(12, Messages.CAMP_REACTIONS_MAX)
        // The heart row (4.5): heart eyes, smiling with hearts, purple, black, broken, holding back tears, in that order.
        assertEquals(listOf("\uD83D\uDE0D", "\uD83E\uDD70", "\uD83D\uDC9C", "\uD83D\uDDA4", "\uD83D\uDC94", "\uD83E\uDD79"), Messages.CAMP_HEARTS)
        val state = camp.copy(reactions = reacted)
        assertEquals(8_000, Messages.encode(state).size)
        assertEquals(state, Messages.decode(Messages.encode(state)))
        val react = Message.CampReact("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", reacted.map { it.copy(self = null) })
        val box = Messages.encode(react)
        assertEquals(1024, box.size)
        assertEquals(react, Messages.decode(box))
        // A kind of its own, which a 4.2 phone does not open (Camp.kt sends one to a host at level 3 only).
        assertTrue(box.decodeToString().contains(""""k":"react""""))
        // Its most, 12 of the longest emoji, still 1 KiB. The new twelve are one code point of 4 bytes each, and a message
        // carries them as they are, never escaped, so the heart's 6 bytes stay the longest.
        assertEquals("❤️", longestReaction)
        assertEquals(6, longestReaction.encodeToByteArray().size)
        Messages.CAMP_REACTIONS.drop(6).forEach { emoji ->
            assertEquals(emoji, 4, emoji.encodeToByteArray().size)
            val one = react.copy(reactions = listOf(CampReaction("cmVhY3Qtb25lLTEyMzQ1Ng", emoji, 900)))
            assertTrue(emoji, Messages.encode(one).decodeToString().contains(""""e":"$emoji""""))
            assertEquals(one, Messages.decode(Messages.encode(one)))
        }
        val most = react.copy(reactions = List(Messages.CAMP_REACTIONS_MAX) { CampReaction("cmVhY3Qtb25lLTEyMzQ1N${"%c".format('A' + it)}", longestReaction, Long.MAX_VALUE) })
        assertEquals(1024, Messages.encode(most).size)
        assertEquals(most, Messages.decode(Messages.encode(most)))
    }

    @Test
    fun `a reaction that does not read is left out, never the state or the reactions around it`() {
        val head = """{"v":1,"i":"m1","t":1,"k":"camp","q":{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","o":3,"r":1000,"p":0,"b":true,"x":"""
        val read = Messages.decode(
            boxed(
                head + """[{"i":"cmVhY3Qtb25lLTEyMzQ1Ng","e":"❤️","r":900,"w":"AAECAwQFBgcICQoLDA0ODw"},{"i":"cmVhY3QtdHdvLTEyMzQ1Ng","e":"💩","r":900},""" +
                    """{"e":"🔥","r":900},{"i":"cmVhY3QtdGhyZWUtMTIzNA","e":"🔥"},{"i":"short","e":"🔥","r":900},"heart",""" +
                    """{"i":"cmVhY3QtZm91ci0xMjM0NQ","e":"👏","r":900,"w":"short"}]}}""",
            ),
        ) as Message.CampState
        assertEquals(
            "an emoji not of the twelve, no id, no time or an id that is not one: left out; a sender that is not one reads as none",
            listOf(CampReaction("cmVhY3Qtb25lLTEyMzQ1Ng", "❤️", 900, "AAECAwQFBgcICQoLDA0ODw"), CampReaction("cmVhY3QtZm91ci0xMjM0NQ", "👏", 900)),
            read.reactions,
        )
        assertEquals(emptyList<CampReaction>(), (Messages.decode(boxed(head + """"lots"}}""")) as Message.CampState).reactions)
        // At most 12 ride a state.
        val many = List(20) { """{"i":"cmVhY3Qtb25lLTEyMzQ1N${"%c".format('A' + it)}","e":"🔥","r":900}""" }.joinToString(",", "[", "]")
        assertEquals(12, (Messages.decode(boxed(head + many + "}}")) as Message.CampState).reactions.size)
        val react = """{"v":1,"i":"m1","t":1,"k":"react","q":"""
        assertEquals(Message.CampReact("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", emptyList()), Messages.decode(boxed(react + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","x":[{"e":"💩"}]}}""")))
        assertEquals(Message.CampReact("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", emptyList()), Messages.decode(boxed(react + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw"}}""")))
        assertNull("reactions of no Camp", Messages.decode(boxed(react + """{"x":[]}}""")))
    }

    @Test
    fun `music notes from a 4_4 test build before the drum still show, though no phone offers them now`() {
        // rp1: the owner swapped 🎶 for 🥁 after 4.4 test builds that send 🎶 were on phones. A state or a member's reactions
        // with one still reads it, among the others; an emoji KJB never had is still left out.
        assertFalse("🎶" in Messages.CAMP_REACTIONS)
        assertEquals(listOf("🎶"), Messages.CAMP_REACTIONS_RETIRED)
        val head = """{"v":1,"i":"m1","t":1,"k":"camp","q":{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","o":3,"r":1000,"p":0,"b":true,"x":"""
        val read = Messages.decode(
            boxed(head + """[{"i":"cmVhY3Qtb25lLTEyMzQ1Ng","e":"🎶","r":900,"w":"AAECAwQFBgcICQoLDA0ODw"},{"i":"cmVhY3QtdHdvLTEyMzQ1Ng","e":"💩","r":900},{"i":"cmVhY3QtZm91ci0xMjM0NQ","e":"🥁","r":900}]}}"""),
        ) as Message.CampState
        assertEquals(listOf(CampReaction("cmVhY3Qtb25lLTEyMzQ1Ng", "🎶", 900, "AAECAwQFBgcICQoLDA0ODw"), CampReaction("cmVhY3QtZm91ci0xMjM0NQ", "🥁", 900)), read.reactions)
        val react = Message.CampReact("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", listOf(CampReaction("cmVhY3Qtb25lLTEyMzQ1Ng", "🎶", 900)))
        assertEquals(react, Messages.decode(Messages.encode(react)))
    }

    @Test
    fun `a phone on 4_3_0 keeps the six it knows from a state with the new twelve and leaves those out alone, never the state`() {
        // KJB 4.3.0's list (git show v4.3.0:app/src/main/java/app/lyrify/huddle/Cards.kt, line 345): 4.4 keeps it first, in
        // its order, and none of the new twelve is in it.
        val v430 = listOf("\u2764\uFE0F", "\uD83D\uDD25", "\uD83D\uDE02", "\uD83D\uDE2E", "\uD83D\uDC4F", "\uD83E\uDD18")
        assertEquals(v430, Messages.CAMP_REACTIONS.take(6))
        assertEquals(12, Messages.CAMP_REACTIONS.drop(6).size)
        assertTrue(Messages.CAMP_REACTIONS.drop(6).none { it in v430 })
        // 4.3.0 reads a reaction with the same reactionsOf as today (its line 792: the emoji kept only if in its list). So a
        // 4.4 message with the new twelve reads on 4.3.0 as it reads here with them swapped for emoji this phone does not
        // know: the old ones kept in order, the others left out one by one, the rest of the state whole.
        val unknown = listOf("🐸", "🦄", "🐗", "🪕", "🕺", "😿", "🥲", "🎵", "🫠", "🤲", "🥱", "🤓")
        assertTrue(unknown.none { it in Messages.CAMP_REACTIONS })
        val all = Messages.CAMP_REACTIONS.mapIndexed { n, emoji -> CampReaction("cmVhY3Qtb25lLTEyMzQ1N${"%c".format('A' + n)}", emoji, 900L + n, self = "AAECAwQFBgcICQoLDA0ODw") }
        // The message's JSON, before its end mark and padding, with each of the new twelve swapped for one of [unknown].
        fun unknownToThisPhone(message: Message) = Messages.encode(message).let { bytes -> bytes.decodeToString(0, bytes.indexOfLast { it != 0.toByte() }) }
            .let { json -> Messages.CAMP_REACTIONS.drop(6).zip(unknown).fold(json) { swapped, (new, other) -> swapped.replace(""""e":"$new"""", """"e":"$other"""") } }
            .let(::boxed)
        // A message carries 12 at most: the first 12 of the eighteen, then the last 12, so each of the eighteen goes at least once.
        for (riding in listOf(all.take(Messages.CAMP_REACTIONS_MAX), all.takeLast(Messages.CAMP_REACTIONS_MAX))) {
            val old = riding.filter { it.emoji in v430 }
            val sent = camp.copy(reactions = riding)
            assertEquals("a 4.4 phone reads them all", sent, Messages.decode(Messages.encode(sent)))
            val read = Messages.decode(unknownToThisPhone(sent)) as Message.CampState
            assertEquals(old, read.reactions)
            assertEquals(sent.copy(reactions = emptyList()), read.copy(reactions = emptyList()))
            // A member's reactions to a 4.3.0 host: the new ones left out, the message still read.
            val react = Message.CampReact("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", riding.map { it.copy(self = null) })
            assertEquals(react, Messages.decode(Messages.encode(react)))
            assertEquals(react.copy(reactions = old.map { it.copy(self = null) }), Messages.decode(unknownToThisPhone(react)))
        }
    }

    @Test
    fun `a full Camp state leaves its reactions out before it cuts a single tag`() {
        val riding = List(12) { CampReaction("cmVhY3Qtb25lLTEyMzQ1N${"%c".format('A' + it)}", "🔥", 1_000, self = "AAECAwQFBgcICQoLDA0ODw") }
        fun full(chars: Int) = CardSong("t".repeat(chars), "a".repeat(chars), "l".repeat(chars), 200_000).let { tags -> camp.copy(song = tags, next = List(20) { CampSong(tags, "h$it") }) }
        // The longest tags a state carries whole with no reactions.
        val most = (1..Messages.TEXT_MAX).last { chars -> (Messages.decode(Messages.encode(full(chars))) as Message.CampState).song!!.title.length == chars }
        assertTrue("$most", most < Messages.TEXT_MAX)
        val read = Messages.decode(Messages.encode(full(most).copy(reactions = riding))) as Message.CampState
        assertEquals(most, read.song!!.title.length)
        assertEquals(most, read.next.last().song.album!!.length)
        assertEquals(emptyList<CampReaction>(), read.reactions)
        // With room, they ride.
        assertEquals(riding, (Messages.decode(Messages.encode(camp.copy(reactions = riding))) as Message.CampState).reactions)
    }

    @Test
    fun `a Camp queue's songs tell who added each and whether one of their favourites, and a member's add tells theirs (4_3)`() {
        val kit = "AAECAwQFBgcICQoLDA0ODw"
        val juniper = "EBESExQVFhcYGRobHB0eHw"
        val state = camp.copy(by = kit, favourite = true, next = listOf(CampSong(bell, "h2", by = juniper), CampSong(lantern, "h3", by = kit, favourite = true), CampSong(bell, "h4")))
        assertEquals(state, Messages.decode(Messages.encode(state)))
        val add = Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.ADD, song = bell, hash = "h4", favourite = true)
        assertEquals(add, Messages.decode(Messages.encode(add)))
        // Who added is who they are; anything else reads as not known, and a favourite only as true.
        val head = """{"v":1,"i":"m1","t":1,"k":"camp","q":{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","o":3,"r":1000,"p":0,"b":true,"s":{"t":"Paper Lantern","d":1},"h":"h1""""
        val odd = Messages.decode(boxed(head + ""","w":"short","f":"yes","n":[{"s":{"t":"Brass Bell","d":1},"h":"h2","w":5,"f":1}]}}""")) as Message.CampState
        assertNull(odd.by)
        assertFalse(odd.favourite)
        assertEquals(listOf(CampSong(CardSong("Brass Bell", null, null, 1), "h2")), odd.next)
        // Only an add tells a favourite: the extras its type takes.
        assertEquals(
            Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.JOIN),
            Messages.decode(boxed("""{"v":1,"i":"m1","t":1,"k":"signal","q":{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"join","f":true}}""")),
        )
    }

    @Test
    fun `a KJB 4_2_0 reads a 4_3 Camp state and add as it did, passing over who added each song (4_3)`() {
        // KJB 4.2.0 reads a state's, a next song's and an add's own keys only (v4.2.0 Cards.kt:337-367, 350-354 and 383)
        // and passes over any other (its own CardsTest:596, 616 and 623). Who added and their favourite are new keys
        // beside those, "w" and "f"; without them the message is the one a 4.2 phone sends, read the same.
        val kit = "AAECAwQFBgcICQoLDA0ODw"
        val state = camp.copy(by = kit, favourite = true, next = listOf(CampSong(bell, "h2", by = kit, favourite = true), CampSong(lantern, "h3", by = kit)))
        val add = Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.ADD, song = bell, hash = "h2", favourite = true)
        fun sent(message: Message): JsonObject = Messages.encode(message).let { box -> Json.parseToJsonElement(box.copyOfRange(0, box.indexOf(0x80.toByte())).decodeToString()) as JsonObject }
        val q = sent(state)["q"] as JsonObject
        assertEquals(setOf("w", "f"), q.keys - setOf("c", "o", "r", "p", "b", "s", "h", "g", "n", "y", "d", "u", "k", "m", "z"))
        assertEquals(listOf(setOf("w", "f"), setOf("w")), (q["n"] as JsonArray).map { (it as JsonObject).keys - setOf("s", "h") })
        assertEquals(setOf("f"), (sent(add)["q"] as JsonObject).keys - setOf("c", "y", "s", "h"))
        // What 4.2.0 reads of them: the same state and add, with no one who added.
        val plain = JsonObject(sent(state) + ("q" to JsonObject(q - "w" - "f" + ("n" to JsonArray((q["n"] as JsonArray).map { JsonObject(it as JsonObject - "w" - "f") })))))
        assertEquals(state.copy(by = null, favourite = false, next = state.next.map { it.copy(by = null, favourite = false) }), Messages.decode(boxed(plain.toString())))
        assertEquals(add.copy(favourite = false), Messages.decode(boxed(JsonObject(sent(add) + ("q" to JsonObject(sent(add)["q"] as JsonObject - "f"))).toString())))
    }

    @Test
    fun `a member's add of several songs goes in one 4,000-byte signal in their order, at most 10, a malformed one does not open (ma1)`() {
        val campId = "Y2FtcC1vbmUtMTIzNDU2Nw"
        val songs = listOf(CampSong(bell, "h1"), CampSong(lantern, "h2", favourite = true), CampSong(bell.copy(title = "Copper Moon"), "h3"))
        val add = Message.CampSignal("m1", 1, campId, CampSignalType.ADD, songs = songs)
        val box = Messages.encode(add)
        assertEquals(4_000, box.size)
        assertEquals(add, Messages.decode(box))
        // One song still goes as 4.2 reads it, in a kilobyte.
        assertEquals(1024, Messages.encode(Message.CampSignal("m1", 1, campId, CampSignalType.ADD, song = bell, hash = "h1")).size)
        // Ten of the longest, in a script of 4 bytes a character: all ten and their hashes, their tags cut, and sealed it is
        // within the 4 KiB the server keeps of a signal.
        val long = "𝄞".repeat(Messages.TEXT_MAX / 2)
        val longest = List(Messages.CAMP_ADD_MAX) { CampSong(CardSong(long, long, long, Long.MAX_VALUE), "x".repeat(127) + it, favourite = true) }
        val full = Messages.encode(Message.CampSignal("m1", 1, campId, CampSignalType.ADD, songs = longest))
        assertEquals(4_000, full.size)
        assertTrue(HuddleCrypto.seal(ByteArray(32), full, "b".repeat(43).encodeToByteArray(), SecureRandom()).size <= 4 * 1024)
        val back = (Messages.decode(full) as Message.CampSignal).songs
        assertEquals(longest.map { it.hash }, back.map { it.hash })
        assertTrue(back.all { long.startsWith(it.song.title) && it.song.title.isNotEmpty() && it.favourite })
        // More than 10 read as the first 10; who added is the sender, never the list's; a song without its hash is passed over.
        val head = """{"v":1,"i":"m1","t":1,"k":"signal","q":{"c":"$campId","y":"add","n":"""
        val twelve = (1..12).joinToString(",", "[", "]") { """{"s":{"t":"Song $it","d":1},"h":"h$it","w":"AAECAwQFBgcICQoLDA0ODw"}""" }
        assertEquals((1..10).map { CampSong(CardSong("Song $it", null, null, 1), "h$it") }, (Messages.decode(boxed("$head$twelve}}")) as Message.CampSignal).songs)
        assertEquals(listOf(CampSong(CardSong("Song 2", null, null, 1), "h2")), (Messages.decode(boxed(head + """[{"s":{"t":"Song 1","d":1}},{"s":{"t":"Song 2","d":1},"h":"h2"},5]}}""")) as Message.CampSignal).songs)
        // None that reads, a list that is not one, or neither one song nor a list: it does not open.
        assertNull(Messages.decode(boxed(head + """[{"h":"h1"}]}}""")))
        assertNull(Messages.decode(boxed(head + """{"s":{"t":"Song 1","d":1},"h":"h1"}}}""")))
        assertNull(Messages.decode(boxed(head + "[]}}")))
        assertNull(Messages.decode(boxed("""{"v":1,"i":"m1","t":1,"k":"signal","q":{"c":"$campId","y":"add"}}""")))
    }

    @Test
    fun `a member getting the song says so in the Camp's state, which a KJB 4_2 reads as the member it was (cm1)`() {
        val members = listOf(CampMember("Juniper", CampMemberState.LISTENING, getting = true), CampMember("Rook", CampMemberState.STEPPED_OUT))
        val encoded = Messages.encode(camp.copy(members = members))
        assertEquals(members, (Messages.decode(encoded) as Message.CampState).members)
        // A member's reader takes its name, state and who and passes over a field it does not know ("later"): the member and
        // the state stay. KJB 4.2.0's reader is these lines but for "o" (git v4.2.0, Cards.kt:361-365), so it reads a member
        // getting the song as the member it was.
        val head = """{"v":1,"i":"m1","t":1,"k":"camp","q":"""
        val older = Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","o":3,"r":1000,"p":0,"b":true,"m":[{"n":"Juniper","e":"listening","o":true,"later":[1]},{"n":"Rook","e":"stepped_out"}]}}""")) as Message.CampState
        assertEquals(listOf(CampMember("Juniper", CampMemberState.LISTENING, getting = true), CampMember("Rook", CampMemberState.STEPPED_OUT)), older.members)
        assertEquals("a field of a newer KJB in a member is passed over", 2, older.members.size)
    }

    @Test
    fun `a member's here goes with the song it is getting or none, and only in its Camp (cm1)`() {
        for (here in listOf(Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.HERE), Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.HERE, hash = "audio-mp3:" + "a1".repeat(32)))) {
            assertEquals(here, Messages.decode(Messages.encode(here)))
        }
        val head = """{"v":1,"i":"m1","t":1,"k":"signal","q":"""
        assertNull("a here without its Camp", Messages.decode(boxed(head + """{"y":"here"}}""")))
    }

    @Test
    fun `a state's start goes as "st", "r" stays when it went, and a state without one reads as before (ss1)`() {
        // Lead ruling (ss1): the start has its own key; "r" stays the send time, for a member's delivery and guess checks.
        val moving = camp.copy(startMs = 1_700_000_001_400)
        assertEquals(moving, Messages.decode(Messages.encode(moving)))
        val json = Messages.encode(moving).decodeToString()
        assertTrue(json.contains("\"st\":1700000001400"))
        assertTrue(json.contains("\"r\":1700000000250"))
        assertFalse("none for a state with no start", Messages.encode(camp).decodeToString().contains("\"st\""))
        assertNull((Messages.decode(Messages.encode(camp)) as Message.CampState).startMs)
    }

    @Test
    fun `a member's here tells its lead as "l", a 4_4 host reads it, and a here without one reads as before (ss1)`() {
        val here = Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.HERE, hash = "audio-mp3:" + "a1".repeat(32), leadMs = 420)
        assertEquals(here, Messages.decode(Messages.encode(here)))
        assertTrue(Messages.encode(here).decodeToString().contains("\"l\":420"))
        val head = """{"v":1,"i":"m1","t":1,"k":"signal","q":"""
        assertNull("none before 4.4", (Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"here"}}""")) as Message.CampSignal).leadMs)
        assertNull("one that is not a time reads as none", (Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"here","l":-5}}""")) as Message.CampSignal).leadMs)
    }

    @Test
    fun `who can join goes in the Camp's state and its invites, a Not now to an ask opens, and a KJB 4_2 reads them as before (cm1)`() {
        for (join in CampJoin.entries) {
            assertEquals(join, (Messages.decode(Messages.encode(camp.copy(join = join))) as Message.CampState).join)
            val invite = Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.INVITE, song = lantern, startedAt = 5, join = join)
            assertEquals(invite, Messages.decode(Messages.encode(invite)))
        }
        // Invite only, as every Camp before 4.3: nothing more on the wire.
        assertFalse(""""j"""" in Messages.encode(camp).toString(Charsets.UTF_8))
        val notIn = Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.NOT_IN)
        assertEquals(notIn, Messages.decode(Messages.encode(notIn)))
        // KJB 4.2.0 reads an INVITE's song and start, and a state's keys it knows, and passes over "j" (git v4.2.0,
        // Cards.kt:340-379): an open Camp's invite is an invite to it, its state the state it was.
        val head = """{"v":1,"i":"m1","t":1,"k":"signal","q":"""
        val open = Messages.decode(boxed(head + """{"y":"invite","c":"Y2FtcC1vbmUtMTIzNDU2Nw","s":{"t":"Paper Lantern","a":"Juniper Vale","d":214000},"r":5,"j":"free"}}""")) as Message.CampSignal
        assertEquals(CampJoin.FREE, open.join)
        val unknown = Messages.decode(boxed(head + """{"y":"invite","c":"Y2FtcC1vbmUtMTIzNDU2Nw","s":{"t":"Paper Lantern","a":"Juniper Vale","d":214000},"r":5,"j":"later"}}""")) as Message.CampSignal
        assertEquals("a mode of a newer KJB is an invite", CampJoin.INVITE, unknown.join)
    }

    @Test
    fun `the invite back to an old host names the new host's seq, and an invite without one reads as before (fx3 item 9)`() {
        val invite = Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.INVITE, song = lantern, startedAt = 5, seq = 42)
        assertEquals(invite, Messages.decode(Messages.encode(invite)))
        assertNull((Messages.decode(Messages.encode(invite.copy(seq = null))) as Message.CampSignal).seq)
    }

    @Test
    fun `a member who controls says so in the Camp's state, which a KJB 4_2 reads as the member it was (cm1)`() {
        val members = listOf(CampMember("Juniper", CampMemberState.LISTENING, controls = true), CampMember("Rook", CampMemberState.LISTENING))
        assertEquals(members, (Messages.decode(Messages.encode(camp.copy(members = members))) as Message.CampState).members)
        // Only when it does: nothing more on the wire for the others.
        assertFalse(""""c":true""" in Messages.encode(camp.copy(members = members.drop(1))).toString(Charsets.UTF_8))
        // KJB 4.2.0's member reader takes n, e and w (git v4.2.0, Cards.kt:361-365) and passes over "c".
        val head = """{"v":1,"i":"m1","t":1,"k":"camp","q":"""
        val older = Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","o":3,"r":1000,"p":0,"b":true,"m":[{"n":"Juniper","e":"listening","c":true}]}}""")) as Message.CampState
        assertEquals(listOf(CampMember("Juniper", CampMemberState.LISTENING, controls = true)), older.members)
    }

    @Test
    fun `a member's pick goes with the song's hash and how many of it come after it, and one missing either, or out of the queue's reach, does not open (pk1)`() {
        val hash = "audio-mp3:" + "a1".repeat(32)
        for (nth in listOf(0, 1, Messages.CAMP_NEXT_MAX - 1)) {
            val pick = Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.PICK, hash = hash, nth = nth)
            assertEquals(pick, Messages.decode(Messages.encode(pick)))
        }
        val head = """{"v":1,"i":"m1","t":1,"k":"signal","q":"""
        assertNull("no hash", Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"pick","n":0}}""")))
        assertNull("not a hash", Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"pick","h":"tin roof","n":0}}""")))
        assertNull("no copy", Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"pick","h":"$hash"}}""")))
        assertNull("before the first", Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"pick","h":"$hash","n":-1}}""")))
        assertNull("past the next songs a state carries", Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"pick","h":"$hash","n":${Messages.CAMP_NEXT_MAX}}}""")))
        assertNull("not a number", Messages.decode(boxed(head + """{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"pick","h":"$hash","n":"one"}}""")))
        assertNull("of no Camp", Messages.decode(boxed(head + """{"y":"pick","h":"$hash","n":0}}""")))
    }

    // The timeline on the wire (4.4, tl2a, design-v11 18.27 item 5). No LEVEL bump: every new key is optional.

    private val hashed = "audio-mp3:" + "a1".repeat(32)

    private fun qOf(message: Message): JsonObject = Messages.encode(message).let { box -> Json.parseToJsonElement(box.copyOfRange(0, box.indexOf(0x80.toByte())).decodeToString()) as JsonObject }["q"] as JsonObject

    private fun signal(type: CampSignalType, q: String) = Messages.decode(boxed("""{"v":1,"i":"m1","t":1,"k":"signal","q":{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","y":"${type.name.lowercase()}"$q}}""")) as Message.CampSignal?

    @Test
    fun `a Timeline host's state names its song, start, rev and each next song's id, and tells each member its last answer (tl2a)`() {
        val state = camp.copy(c = 7, cn = 3, rev = 41, k = Timeline.Answer(5, Timeline.Outcome.HELD), next = listOf(CampSong(bell, hashed, id = 8), CampSong(lantern, hashed, id = 9)))
        assertEquals(state, Messages.decode(Messages.encode(state)))
        for (outcome in Timeline.Outcome.entries) {
            val answered = camp.copy(k = Timeline.Answer(2, outcome))
            assertEquals(outcome.name, answered, Messages.decode(Messages.encode(answered)))
        }
        val q = qOf(state)
        assertEquals(JsonPrimitive(7), q["i"])
        assertEquals(JsonPrimitive(3), q["cn"])
        assertEquals(JsonPrimitive(41), q["rv"])
        assertEquals(JsonObject(mapOf("t" to JsonPrimitive(5), "e" to JsonPrimitive("held"))), q["ka"])
        assertEquals(listOf(JsonPrimitive(8), JsonPrimitive(9)), (q["n"] as JsonArray).map { (it as JsonObject)["i"] })
    }

    @Test
    fun `a member's control, pick, here and remove carry its tap, the tap before it and its face (tl2a)`() {
        val control = Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.CONTROL, action = CampAction.SEEK, positionMs = 61_000, seq = 12, t = 4, a = 3, face = Timeline.Start(7, 2))
        assertEquals(control, Messages.decode(Messages.encode(control)))
        val pick = Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.PICK, hash = hashed, nth = 0, t = 5, a = 4, entry = 9)
        assertEquals(pick, Messages.decode(Messages.encode(pick)))
        val here = Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.HERE, hash = hashed, leadMs = 420, length = Timeline.Command.Length(7, 211_500))
        assertEquals(here, Messages.decode(Messages.encode(here)))
        assertEquals(JsonArray(listOf(JsonPrimitive(7), JsonPrimitive(211_500))), qOf(here)["dl"])
        val remove = Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.REMOVE, entry = 9, t = 6, a = 5, face = Timeline.Start(7, 2))
        assertEquals(remove, Messages.decode(Messages.encode(remove)))
        assertEquals(JsonPrimitive("remove"), qOf(remove)["y"])
        // From an older KJB a remove has no face (18.24 item 1), and a first tap none before it.
        val bare = remove.copy(a = null, face = null)
        assertEquals(bare, Messages.decode(Messages.encode(bare)))
        assertNull("a remove without its song", signal(CampSignalType.REMOVE, ""","t":6"""))
        assertNull("a remove without its tap", signal(CampSignalType.REMOVE, ""","i":9"""))
        assertNull("a remove of no song", signal(CampSignalType.REMOVE, ""","i":0,"t":6"""))
    }

    @Test
    fun `a member's here tells its seek lead as "ls" next to "l", and a 4_4_0 here with "l" alone reads with none (sync441)`() {
        val here = Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.HERE, hash = hashed, leadMs = 420, seekLeadMs = 240)
        assertEquals(here, Messages.decode(Messages.encode(here)))
        assertEquals(setOf("c", "y", "h", "l", "ls"), qOf(here).keys)
        assertEquals(JsonPrimitive(240), qOf(here)["ls"])
        val older = signal(CampSignalType.HERE, ""","l":420""")!!
        assertEquals(420L, older.leadMs)
        assertNull(older.seekLeadMs)
        assertNull("one that is not a time reads as none", signal(CampSignalType.HERE, ""","l":420,"ls":-5""")!!.seekLeadMs)
    }

    @Test
    fun `a state, control, pick or here as 4_4 sends them before tl2a reads exactly as before, and a field that does not read is none (tl2a)`() {
        val today = listOf(
            camp,
            Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.CONTROL, action = CampAction.NEXT, positionMs = 3_000),
            Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.PICK, hash = hashed, nth = 1),
            Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.HERE, hash = hashed, leadMs = 420),
        )
        for (message in today) {
            assertEquals(message, Messages.decode(Messages.encode(message)))
            assertTrue("$message", qOf(message).keys.none { it in setOf("i", "cn", "rv", "ka", "t", "tb", "fi", "dl") })
        }
        assertTrue(qOf(camp)["n"].let { it as JsonArray }.none { "i" in (it as JsonObject) })
        val head = """{"v":1,"i":"m1","t":1,"k":"camp","q":{"c":"Y2FtcC1vbmUtMTIzNDU2Nw","o":3,"r":1000,"p":0,"b":true"""
        fun state(q: String) = Messages.decode(boxed("$head$q}}")) as Message.CampState
        assertEquals(state(""), state(""","i":0,"cn":-1,"rv":"x","ka":{"t":2,"e":"later"}"""))
        assertNull("an answer without its tap", state(""","ka":{"e":"held"}""").k)
        assertNull("a next song's id that is not one", state(""","n":[{"s":{"t":"Bell","d":1000},"h":"$hashed","i":-4}]""").next.single().id)
        val control = signal(CampSignalType.CONTROL, ""","a":"next","t":0,"tb":"x","fi":0,"cn":2""")!!
        assertEquals(listOf(null, null, null), listOf(control.t, control.a, control.face))
        assertNull("a length that is not one", signal(CampSignalType.HERE, ""","dl":[7]""")!!.length)
        assertNull("a length of no song", signal(CampSignalType.HERE, ""","dl":[0,1000]""")!!.length)
        // A member's add carries no ids: its host gives them.
        val add = signal(CampSignalType.ADD, ""","n":[{"s":{"t":"Bell","d":1000},"h":"$hashed","i":4}]""")!!
        assertNull(add.songs.single().id)
    }

    @Test
    fun `each Camp message's keys stay distinct, every field its own (18_27 item 5)`() {
        val state = camp.copy(
            by = "AAECAwQFBgcICQoLDA0ODw", favourite = true, membersAdd = true, autoSend = false, membersKeep = false, ended = true, join = CampJoin.FREE,
            reactions = listOf(CampReaction("cmVhY3Qtb25lLTEyMzQ1NA", Messages.CAMP_REACTIONS.first(), 5)), startMs = 1_700_000_001_400,
            c = 7, cn = 3, rev = 41, k = Timeline.Answer(5, Timeline.Outcome.APPLIED),
            next = listOf(CampSong(bell, hashed, by = "AAECAwQFBgcICQoLDA0ODw", favourite = true, id = 8)),
        )
        assertEquals(state, Messages.decode(Messages.encode(state)))
        assertEquals(setOf("c", "o", "r", "p", "b", "s", "h", "g", "w", "f", "n", "y", "d", "u", "k", "m", "z", "j", "x", "st", "i", "cn", "rv", "ka"), qOf(state).keys)
        assertEquals(setOf("s", "h", "w", "f", "i"), (qOf(state)["n"] as JsonArray).single().let { it as JsonObject }.keys)
        val signals = mapOf(
            Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.CONTROL, action = CampAction.SEEK, positionMs = 61_000, seq = 12, t = 4, a = 3, face = Timeline.Start(7, 2)) to setOf("c", "y", "a", "p", "o", "t", "tb", "fi", "cn"),
            Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.PICK, hash = hashed, nth = 0, t = 5, a = 4, entry = 9) to setOf("c", "y", "h", "n", "t", "tb", "i"),
            Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.HERE, hash = hashed, leadMs = 420, length = Timeline.Command.Length(7, 211_500)) to setOf("c", "y", "h", "l", "dl"),
            Message.CampSignal("m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", CampSignalType.REMOVE, entry = 9, t = 6, a = 5, face = Timeline.Start(7, 2)) to setOf("c", "y", "i", "t", "tb", "fi", "cn"),
        )
        for ((signal, keys) in signals) {
            assertEquals(signal, Messages.decode(Messages.encode(signal)))
            assertEquals("${signal.type}", keys, qOf(signal).keys)
        }
    }

    @Test
    fun `a Timeline host's state at its longest, every id at its largest, still fits the server's 8 KiB sealed (tl2a)`() {
        val long = "𝄞".repeat(Messages.TEXT_MAX / 2)
        val longest = CardSong(long, long, long, Long.MAX_VALUE)
        val full = camp.copy(
            song = longest, hash = "x".repeat(128), fileId = "Zm9vYmFyYmF6cXV4MTIzNA", by = "AAECAwQFBgcICQoLDA0ODw", favourite = true, join = CampJoin.FREE,
            next = List(20) { CampSong(longest, "x".repeat(128), by = "AAECAwQFBgcICQoLDA0ODw", favourite = true, id = Long.MAX_VALUE) },
            members = List(9) { CampMember("𝄞".repeat(Invites.NAME_MAX / 2), CampMemberState.STEPPED_OUT, self = "AAECAwQFBgcICQoLDA0ODw", getting = true, controls = true) },
            c = Long.MAX_VALUE, cn = Long.MAX_VALUE, rev = Long.MAX_VALUE, k = Timeline.Answer(Long.MAX_VALUE, Timeline.Outcome.READ_FAILED), startMs = Long.MAX_VALUE,
        )
        val box = Messages.encode(full)
        assertEquals(8_000, box.size)
        val back = Messages.decode(box) as Message.CampState
        assertEquals(full.next.map { it.id }, back.next.map { it.id })
        assertEquals(listOf(full.c, full.cn, full.rev), listOf(back.c, back.cn, back.rev))
        assertEquals(full.k, back.k)
        assertEquals(full.members, back.members)
        assertTrue(HuddleCrypto.seal(ByteArray(32), box, "b".repeat(43).encodeToByteArray(), SecureRandom()).size <= 8 * 1024)
        // The ids, start, rev and answer take under 700 bytes even at their largest, beside the 6,500 the rest leaves at least.
        val one = CardSong("a", "a", "a", Long.MAX_VALUE)
        val least = full.copy(song = one, next = full.next.map { it.copy(song = one) })
        val bare = least.copy(c = null, cn = null, rev = null, k = null, next = least.next.map { it.copy(id = null) })
        val tl2a = Messages.encode(least).indexOfFirst { it == 0x80.toByte() } - Messages.encode(bare).indexOfFirst { it == 0x80.toByte() }
        assertTrue("$tl2a bytes for the timeline's fields", tl2a < 700)
    }

    // A Camp's social side on the wire (4.5): cues, dedications, suggestions, goodbyes, the closing line, drinks and lost members.

    private val wren = "AAECAwQFBgcICQoLDA0ODw"
    private val auk = "EBESExQVFhcYGRobHB0eHw"
    private val campId = "Y2FtcC1vbmUtMTIzNDU2Nw"

    private fun cue(n: Int, code: String, self: String? = wren) = CampCue("Y3VlLW9uZS0xMjM0NTY3O${'A' + n}", code, 1_000L + n, self)

    private val social = camp.copy(
        by = wren, dedication = CampDedication(auk, "this solo is yours"),
        next = listOf(CampSong(bell, hashed, by = auk, dedication = CampDedication(wren, "for the road")), CampSong(lantern, hashed, dedication = CampDedication(auk))),
        members = listOf(CampMember("Auk", CampMemberState.LISTENING, self = auk, drink = true), CampMember("Rook", CampMemberState.STEPPED_OUT, lost = true)),
        cues = listOf(cue(0, "riff"), cue(1, "cheers", auk)),
        gone = listOf(CampGone(auk, "rock", 900), CampGone(wren, at = 950)),
        closing = "goodnight",
        suggestAnswer = CampSuggestAnswer("c3VnZ2VzdC0xMjM0NTY3OA", added = true),
    )

    @Test
    fun `a state, a member's reactions and each signal carry the Camp's cues, dedications, suggestions, goodbyes, closing line and drinks, each key its own (4_5)`() {
        assertEquals(social, Messages.decode(Messages.encode(social)))
        assertEquals(setOf("dd", "xs", "gn", "cl", "sa"), qOf(social).keys - qOf(camp).keys - setOf("w", "i", "cn", "rv", "ka", "st"))
        assertEquals(setOf("t", "m"), (qOf(social)["dd"] as JsonObject).keys)
        assertEquals(setOf("i", "c", "r", "w"), (qOf(social)["xs"] as JsonArray).first().let { it as JsonObject }.keys)
        assertEquals(setOf("w", "b", "r"), (qOf(social)["gn"] as JsonArray).first().let { it as JsonObject }.keys)
        assertEquals(setOf("i", "o"), (qOf(social)["sa"] as JsonObject).keys)
        assertEquals(listOf(setOf("n", "e", "w", "dk"), setOf("n", "e", "lc")), (qOf(social)["m"] as JsonArray).map { (it as JsonObject).keys })
        assertEquals(setOf("s", "h", "w", "dd"), (qOf(social)["n"] as JsonArray).first().let { it as JsonObject }.keys)
        val notNow = social.copy(suggestAnswer = CampSuggestAnswer("c3VnZ2VzdC0xMjM0NTY3OA", added = false), closing = null, dedication = null)
        assertEquals(notNow, Messages.decode(Messages.encode(notNow)))
        val react = Message.CampReact("m1", 1, campId, reacted.map { it.copy(self = null) }, listOf(cue(0, "hello", null), cue(1, "thanks", null)))
        assertEquals(react, Messages.decode(Messages.encode(react)))
        val cuesOnly = Message.CampReact("m1", 1, campId, emptyList(), listOf(cue(0, "fyeah", null)))
        assertEquals(cuesOnly, Messages.decode(Messages.encode(cuesOnly)))
        val signals = mapOf(
            Message.CampSignal("m1", 1, campId, CampSignalType.ADD, song = bell, hash = hashed, dedication = CampDedication(auk, "the riff from the road trip")) to setOf("c", "y", "s", "h", "dd"),
            Message.CampSignal("m1", 1, campId, CampSignalType.ADD, song = bell, hash = hashed, suggest = true) to setOf("c", "y", "s", "h", "sg"),
            Message.CampSignal("m1", 1, campId, CampSignalType.ADD, songs = listOf(CampSong(bell, hashed, dedication = CampDedication(auk)), CampSong(lantern, hashed))) to setOf("c", "y", "n"),
            Message.CampSignal("m1", 1, campId, CampSignalType.LEAVE, bye = "peace") to setOf("c", "y", "by"),
            Message.CampSignal("m1", 1, campId, CampSignalType.HAND_OVER, bye = "night") to setOf("c", "y", "by"),
            Message.CampSignal("m1", 1, campId, CampSignalType.END, closing = "encore") to setOf("c", "y", "cl"),
            Message.CampSignal("m1", 1, campId, CampSignalType.HERE, hash = hashed, leadMs = 420, drink = true) to setOf("c", "y", "h", "l", "dk"),
        )
        for ((signal, keys) in signals) {
            assertEquals(signal, Messages.decode(Messages.encode(signal)))
            assertEquals("${signal.type}", keys, qOf(signal).keys)
        }
    }

    @Test
    fun `a cue, a goodbye, a closing line or an answer a KJB does not know reads as none, never the message around it (4_5)`() {
        val head = """{"v":1,"i":"m1","t":1,"k":"camp","q":{"c":"$campId","o":3,"r":1000,"p":0,"b":true"""
        fun state(q: String) = Messages.decode(boxed("$head$q}}")) as Message.CampState
        val read = state(
            ""","xs":[{"i":"Y3VlLW9uZS0xMjM0NTY3OA","c":"riff","r":900,"w":"$wren"},{"i":"Y3VlLW9uZS0xMjM0NTY3OE","c":"later","r":900},{"c":"riff","r":900},""" +
                """{"i":"Y3VlLW9uZS0xMjM0NTY3OI","c":"solo"},"riff"],"gn":[{"w":"$auk","b":"later","r":900},{"w":"short","b":"rock","r":900},{"w":"$wren","r":"x"}],""" +
                """"cl":"later","sa":{"i":"c3VnZ2VzdC0xMjM0NTY3OA","o":"later"},"dd":{"t":"short","m":"hi"}""",
        )
        assertEquals(listOf(CampCue("Y3VlLW9uZS0xMjM0NTY3OA", "riff", 900, wren)), read.cues)
        assertEquals("a goodbye a KJB does not know is no goodbye; one of no one or no time is left out", listOf(CampGone(auk, null, 900)), read.gone)
        assertNull(read.closing)
        assertNull(read.suggestAnswer)
        assertNull("a dedication to no one", read.dedication)
        assertEquals(state(""), state(""","xs":"lots","gn":5,"cl":3,"sa":[],"dd":"x""""))
        val more = List(10) { """{"i":"Y3VlLW9uZS0xMjM0NTY3O${'A' + it}","c":"riff","r":900}""" }.joinToString(",", "[", "]")
        assertEquals("the newest 6 at most", (4 until 10).map { "Y3VlLW9uZS0xMjM0NTY3O${'A' + it}" }, state(""","xs":$more""").cues.map { it.id })
        val five = (1..5).joinToString(",", "[", "]") { """{"w":"$auk","r":$it}""" }
        assertEquals("4 goodbyes at most, the newest", (2L..5L).toList(), state(""","gn":$five""").gone.map { it.at })
        assertNull(signal(CampSignalType.LEAVE, ""","by":"later"""")!!.bye)
        assertNull(signal(CampSignalType.END, ""","cl":"later"""")!!.closing)
        assertFalse(signal(CampSignalType.ADD, ""","s":{"t":"Bell","d":1},"h":"$hashed","sg":"yes"""")!!.suggest)
        assertFalse(signal(CampSignalType.HERE, ""","dk":1""")!!.drink)
        val member = state(""","m":[{"n":"Auk","e":"listening","w":"$auk","dk":"yes","lc":1}]""").members.single()
        assertEquals(CampMember("Auk", CampMemberState.LISTENING, auk), member)
    }

    @Test
    fun `a 4_4 phone reads a 4_5 state, add, leave, end and here as it did, passing over the social keys, and a suggestion as an add (4_5)`() {
        // KJB 4.4 reads a state's, a member's, a next song's and a signal's own keys only and passes over any other (this
        // file's 4.4 tests above). The social keys are new beside those; without them each message is the one 4.4 sends.
        val socialKeys = setOf("dd", "xs", "gn", "cl", "sa", "sg", "by", "dk", "lc")
        fun strip(element: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonElement = when (element) {
            is JsonObject -> JsonObject(element.filterKeys { it !in socialKeys }.mapValues { strip(it.value) })
            is JsonArray -> JsonArray(element.map(::strip))
            else -> element
        }
        fun as44(message: Message) = Messages.encode(message).let { box -> Messages.decode(boxed(strip(Json.parseToJsonElement(box.copyOfRange(0, box.indexOf(0x80.toByte())).decodeToString())).toString())) }
        assertEquals(
            social.copy(dedication = null, cues = emptyList(), gone = emptyList(), closing = null, suggestAnswer = null, next = social.next.map { it.copy(dedication = null) }, members = social.members.map { it.copy(drink = false, lost = false) }),
            as44(social),
        )
        val suggestion = Message.CampSignal("m1", 1, campId, CampSignalType.ADD, song = bell, hash = hashed, suggest = true, dedication = CampDedication(auk))
        assertEquals("an ADD to a 4.4 host", suggestion.copy(suggest = false, dedication = null), as44(suggestion))
        for (signal in listOf(
            Message.CampSignal("m1", 1, campId, CampSignalType.LEAVE, bye = "rock"),
            Message.CampSignal("m1", 1, campId, CampSignalType.HAND_OVER, bye = "cheers"),
            Message.CampSignal("m1", 1, campId, CampSignalType.END, closing = "show"),
            Message.CampSignal("m1", 1, campId, CampSignalType.HERE, hash = hashed, drink = true),
        )) assertEquals(signal.copy(bye = null, closing = null, drink = false), as44(signal))
        assertEquals(Message.CampReact("m1", 1, campId, reacted), as44(Message.CampReact("m1", 1, campId, reacted, listOf(cue(0, "riff")))))
        // The state stays one 8,000-byte size either way.
        assertEquals(8_000, Messages.encode(social).size)
    }

    @Test
    fun `a dedication's note is one line of 60 characters at most, without the controls that reorder or hide text, never cutting an emoji (4_5)`() {
        val note = "  this solo\nis yours ‮too " + "🎸".repeat(40)
        val sent = Message.CampSignal("m1", 1, campId, CampSignalType.ADD, song = bell, hash = hashed, dedication = CampDedication(auk, note))
        val read = (Messages.decode(Messages.encode(sent)) as Message.CampSignal).dedication!!
        assertEquals(auk, read.to)
        assertTrue(read.note!!, read.note.length <= Messages.CAMP_NOTE_MAX)
        assertTrue(read.note, read.note.startsWith("this solois yours too 🎸"))
        assertFalse(Character.isHighSurrogate(read.note.last()))
        assertNull("a blank note is none", (Messages.decode(Messages.encode(sent.copy(dedication = CampDedication(auk, "  \n ")))) as Message.CampSignal).dedication!!.note)
        // As a friend's KJB of any version could send it: cleaned and clipped on the way in.
        val raw = signal(CampSignalType.ADD, ""","s":{"t":"Bell","d":1},"h":"$hashed","dd":{"t":"$auk","m":"one\nline‮ ${"x".repeat(80)}"}""")!!
        assertEquals("oneline " + "x".repeat(52), raw.dedication!!.note)
    }

    @Test
    fun `a member's reactions with its most reactions and cues pad to 4 KiB, under the camp limit (4_5)`() {
        val longestCue = Messages.CAMP_CUES.maxBy { it.length }
        val most = Message.CampReact(
            "m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw",
            List(Messages.CAMP_REACTIONS_MAX) { CampReaction("cmVhY3Qtb25lLTEyMzQ1N${"%c".format('A' + it)}", longestReaction, Long.MAX_VALUE) },
            List(Messages.CAMP_CUES_MAX) { cue(it, longestCue, self = null).copy(at = Long.MAX_VALUE) },
        )
        assertEquals(4 * 1024, Messages.encode(most).size)
        assertEquals(most, Messages.decode(Messages.encode(most)))
    }

    @Test
    fun `the longest add, 10 songs of the longest tags and the longest note, fits 4,000 bytes, and only its first dedication goes (4_5)`() {
        val long = "𝄞".repeat(Messages.TEXT_MAX / 2)
        val worst = CampDedication(wren, "語".repeat(Messages.CAMP_NOTE_MAX))
        val songs = List(Messages.CAMP_ADD_MAX) { CampSong(CardSong(long, long, long, Long.MAX_VALUE), "x".repeat(127) + it, favourite = true, dedication = worst.takeIf { _ -> it < 2 }) }
        val box = Messages.encode(Message.CampSignal("m1", 1, campId, CampSignalType.ADD, songs = songs))
        assertEquals(4_000, box.size)
        assertTrue(HuddleCrypto.seal(ByteArray(32), box, "b".repeat(43).encodeToByteArray(), SecureRandom()).size <= 4 * 1024)
        val back = (Messages.decode(box) as Message.CampSignal).songs
        assertEquals(listOf(worst) + List(9) { null }, back.map { it.dedication })
        assertEquals(songs.map { it.hash }, back.map { it.hash })
        // As a friend's KJB of any version could send it: a second one is passed over too.
        val two = signal(CampSignalType.ADD, ""","n":[{"s":{"t":"A","d":1},"h":"h1","dd":{"t":"$auk"}},{"s":{"t":"B","d":1},"h":"h2","dd":{"t":"$wren"}}]""")!!
        assertEquals(listOf(CampDedication(auk), null), two.songs.map { it.dedication })
        val one = Message.CampSignal("m1", 1, campId, CampSignalType.ADD, song = CardSong(long, long, long, Long.MAX_VALUE), hash = "x".repeat(128), favourite = true, dedication = worst, suggest = true)
        assertEquals(worst, (Messages.decode(Messages.encode(one)) as Message.CampSignal).dedication)
    }

    @Test
    fun `the fullest social state fits 8,000 bytes, the cues and reactions going first, then the next songs' notes, then tags, never the playing song's note or the gone list (4_5)`() {
        val long = "𝄞".repeat(Messages.TEXT_MAX / 2)
        val longest = CardSong(long, long, long, Long.MAX_VALUE)
        val note = "語".repeat(Messages.CAMP_NOTE_MAX)
        val reactions = List(Messages.CAMP_REACTIONS_MAX) { CampReaction("cmVhY3Qtb25lLTEyMzQ1N${'A' + it}", longestReaction, Long.MAX_VALUE, self = wren) }
        val cues = List(Messages.CAMP_CUES_MAX) { CampCue("Y3VlLW9uZS0xMjM0NTY3O${'A' + it}", "hellyeah", Long.MAX_VALUE, wren) }
        val gone = List(Messages.CAMP_GONE_MAX) { CampGone(auk, "night", Long.MAX_VALUE - it) }
        // A member has one dedicated song waiting at most: 10 phones, 10 notes, among the next 20.
        val full = camp.copy(
            song = longest, hash = "x".repeat(128), fileId = "Zm9vYmFyYmF6cXV4MTIzNA", by = wren, favourite = true, join = CampJoin.FREE,
            dedication = CampDedication(auk, note),
            next = List(20) { CampSong(longest, "x".repeat(128), by = wren, favourite = true, id = Long.MAX_VALUE, dedication = CampDedication(auk, note).takeIf { _ -> it % 2 == 0 }) },
            members = List(9) { CampMember("𝄞".repeat(Invites.NAME_MAX / 2), CampMemberState.STEPPED_OUT, self = auk, getting = true, controls = true, drink = true, lost = true) },
            c = Long.MAX_VALUE, cn = Long.MAX_VALUE, rev = Long.MAX_VALUE, k = Timeline.Answer(Long.MAX_VALUE, Timeline.Outcome.READ_FAILED), startMs = Long.MAX_VALUE,
            reactions = reactions, cues = cues, gone = gone, closing = "goodnight", suggestAnswer = CampSuggestAnswer("c3VnZ2VzdC0xMjM0NTY3OA", true),
        )
        val box = Messages.encode(full)
        assertEquals(8_000, box.size)
        assertTrue(HuddleCrypto.seal(ByteArray(32), box, "b".repeat(43).encodeToByteArray(), SecureRandom()).size <= 8 * 1024)
        val back = Messages.decode(box) as Message.CampState
        assertEquals("the playing song's note stays", full.dedication, back.dedication)
        assertEquals("the gone list stays", gone, back.gone)
        assertEquals(full.members, back.members)
        assertEquals(full.suggestAnswer, back.suggestAnswer)
        assertTrue("the cues and reactions went first", back.cues.isEmpty() && back.reactions.isEmpty())
        assertTrue("the tags", back.song!!.title.length < longest.title.length)
        assertTrue("with every entry and name at its longest, last of all the next songs' dedications", back.next.all { it.dedication == null })
        // Names a little shorter: the next songs' notes go before the tags are cut, each still naming who it is for.
        val named = full.copy(members = full.members.map { it.copy(name = "Auk") })
        val cut = Messages.decode(Messages.encode(named)) as Message.CampState
        assertTrue(cut.cues.isEmpty() && cut.reactions.isEmpty())
        assertEquals(full.next.map { it.dedication?.copy(note = null) }, cut.next.map { it.dedication })
        assertTrue(cut.song!!.title.length < longest.title.length)
        assertEquals(full.dedication, cut.dedication)
        // Room once its cues and reactions are out: every note rides, every tag whole.
        val fits = full.copy(song = bell, next = full.next.take(15).map { it.copy(song = bell) }, members = emptyList())
        val kept = Messages.decode(Messages.encode(fits)) as Message.CampState
        assertTrue(kept.cues.isEmpty() && kept.reactions.isEmpty())
        assertEquals(fits.next, kept.next)
        assertEquals(bell, kept.song)
    }

    // A song file's synced lyrics (4.3). Made-up lines only.

    private val lrc = "[00:10.00]Paper boats at dawn\n[00:20.5]Harbour lights below\n[00:31.25]Rowing home again\n"
    private val rendered = "[00:10.000]Paper boats at dawn\n[00:20.500]Harbour lights below\n[00:31.250]Rowing home again\n"

    @Test
    fun `a song file's synced lyrics go beside its card, Samsung-safe, the AI's told as the AI's, and only with a file (4_3)`() {
        assertEquals(CardLyrics(rendered, LyricsStatus.SYNCED), Messages.lyrics(lrc, lantern.durationMs, LyricsStatus.SYNCED))
        for (status in listOf(LyricsStatus.SYNCED, LyricsStatus.AI_ALIGNED, LyricsStatus.AI_TRANSCRIBED)) {
            val share = Message.Share("m1", 1, Card(CardKind.SONG, listOf(lantern), file = file), CardLyrics(rendered, status))
            assertEquals(share, Messages.decode(Messages.encode(share)))
            assertEquals(status, Messages.lyrics(lrc, lantern.durationMs, status)?.status)
        }
        // Only the AI's are told apart: a file of the owner's, or no entry, reads as synced.
        assertEquals(LyricsStatus.SYNCED, Messages.lyrics(lrc, lantern.durationMs, LyricsStatus.EXISTING)?.status)
        assertEquals(LyricsStatus.SYNCED, Messages.lyrics(lrc, lantern.durationMs, null)?.status)
        // A card without a song's file carries none.
        val bare = Message.Share("m1", 1, Card(CardKind.SONG, listOf(lantern)), CardLyrics(rendered, LyricsStatus.SYNCED))
        assertNull((Messages.decode(Messages.encode(bare)) as Message.Share).lyrics)
    }

    @Test
    fun `a friend's lyrics too long, timed past the song, or none Samsung shows are dropped, never the card or its file (4_3)`() {
        val card = Card(CardKind.SONG, listOf(lantern), file = file)
        fun read(lyrics: String) = Messages.decode(boxed("""{"v":1,"i":"m1","t":1,"k":"share","c":${Messages.cardJson(card)},"l":$lyrics}""")) as Message.Share
        assertEquals(CardLyrics(rendered, LyricsStatus.AI_ALIGNED), read("""{"t":${JsonPrimitive(lrc)},"y":"ai_aligned"}""").lyrics)
        assertEquals("a kind this KJB does not know reads as synced", LyricsStatus.SYNCED, read("""{"t":${JsonPrimitive(lrc)},"y":"removed"}""").lyrics?.status)
        val tooLong = (0 until 600).joinToString("") { "[00:${"%02d".format(it / 10)}.${it % 10}0]Paper boats at dawn\n" }
        // 1,500 stamps on one line fit as sent, but would be 1,500 lines once rendered.
        val stamps = (0 until 1_500).joinToString("") { "[%02d:%02d.%02d]".format(it / 600, it / 10 % 60, it % 10 * 10) } + "Paper boats at dawn"
        val bad = listOf(
            JsonPrimitive(tooLong).toString(),
            JsonPrimitive(stamps).toString(),
            JsonPrimitive("Paper boats at dawn\nHarbour lights below\nRowing home again").toString(),
            JsonPrimitive("[59:00.00]Paper boats\n[59:01.00]Harbour lights\n[59:02.00]Rowing home").toString(),
            "5",
            "null",
        )
        assertTrue(tooLong.length > Messages.LYRICS_MAX_BYTES)
        assertTrue(stamps.length < Messages.LYRICS_MAX_BYTES)
        for (text in bad) {
            val share = read("""{"t":$text}""")
            assertEquals(text.take(40), card, share.card)
            assertNull(text.take(40), share.lyrics)
        }
        assertNull((Messages.decode(boxed("""{"v":1,"i":"m1","t":1,"k":"share","c":${Messages.cardJson(card)},"l":"x"}""")) as Message.Share).lyrics)
        assertNull(Messages.lyrics("x".repeat(Messages.LYRICS_MAX_BYTES + 1), lantern.durationMs, null))
    }

    @Test
    fun `a song's card with the longest lyrics, its longest tags and note still fits a message, within the server's 64 KiB card (4_3)`() {
        // Every character JSON writes as two, every tag and note character as six.
        val worst = "\"".repeat(Messages.LYRICS_MAX_BYTES)
        val tag = "\u0001".repeat(Messages.TEXT_MAX)
        val song = CardSong(tag, tag, tag, 201_000)
        val share = Message.Share("m1", 1, Card(CardKind.SONG, listOf(song), note = "\u0001".repeat(Messages.NOTE_MAX), file = file), CardLyrics(worst, LyricsStatus.SYNCED))
        val boxed = Messages.encode(share)
        assertTrue("${boxed.size}", boxed.size <= 48 * 1024)
    }

    @Test
    fun `a song file whose parts do not match its size reads as the song's card alone`() {
        val sent = Messages.cardJson(Card(CardKind.SONG, listOf(lantern), file = file))
        assertEquals("8,400,000 bytes: 9 parts of 16 records of 64 KiB", file, Messages.cardOf(sent)!!.file)
        val fileJson = sent["f"] as JsonObject
        for (parts in listOf(Int.MAX_VALUE, 8, 10)) {
            assertNull("$parts", Messages.cardOf(JsonObject(sent + ("f" to JsonObject(fileJson + ("b" to JsonPrimitive(parts))))))!!.file)
        }
    }

    @Test
    fun `a song file named as no audio, an app or a page, reads as the song's card alone, never saved into Music`() {
        val sent = Messages.cardJson(Card(CardKind.SONG, listOf(lantern), file = file))
        val fileJson = sent["f"] as JsonObject
        for (ext in listOf("flac", "m4a", "ogg", "opus", "MP3")) {
            assertEquals(ext, file.copy(ext = ext), Messages.cardOf(JsonObject(sent + ("f" to JsonObject(fileJson + ("x" to JsonPrimitive(ext))))))!!.file)
        }
        for (ext in listOf("apk", "html", "exe", "jpg", "lrc")) {
            assertEquals(ext, Card(CardKind.SONG, listOf(lantern)), Messages.cardOf(JsonObject(sent + ("f" to JsonObject(fileJson + ("x" to JsonPrimitive(ext)))))))
        }
    }

    @Test
    fun `a 4_1 profile reads as a KJB before 4_2, a wake-up address not Firebase's reads as none, and a card's file a 4_1 KJB ignores`() {
        assertEquals(Message.Profile("m1", 1, "Juniper", self = "AAECAwQFBgcICQoLDA0ODw"), Messages.decode(boxed("""{"v":1,"i":"m1","t":1,"k":"profile","n":"Juniper","w":"AAECAwQFBgcICQoLDA0ODw"}""")))
        assertEquals(1, (Messages.decode(boxed("""{"v":1,"i":"m1","t":1,"k":"profile","n":"Juniper"}""")) as Message.Profile).level)
        for (bad in listOf("short", "x".repeat(99), push + " ", push.replace(':', '/'))) {
            assertNull(bad, (Messages.decode(boxed("""{"v":1,"i":"m1","t":1,"k":"profile","n":"Juniper","u":"$bad","g":2}""")) as Message.Profile).push)
        }
        // A file card is a song's card: its file beside the song, which a KJB before 4.2 (Messages.cardOf without it) skips.
        val sent = Messages.cardJson(Card(CardKind.SONG, listOf(lantern), file = file))
        assertEquals(Card(CardKind.SONG, listOf(lantern)), Messages.cardOf(JsonObject(sent - "f")))
        // A file this KJB cannot read (a newer KJB's, or broken): the song's card without it.
        val broken = JsonObject(sent + ("f" to JsonPrimitive("later")))
        assertEquals(Card(CardKind.SONG, listOf(lantern)), Messages.cardOf(broken))
        assertNull("a file on an album's card is no file", Messages.cardOf(Messages.cardJson(Card(CardKind.ALBUM, listOf(lantern, bell), name = "Harbour Glass", file = file)))?.file)
    }

    @Test
    fun `a profile with a photo brings it back in one size that seals within the server's 4 KiB, beside the longest name and a wake-up address (av1)`() {
        val largest = Random(7).nextBytes(Messages.PHOTO_MAX_BYTES)
        // The longest name in a script of 3 bytes a character, every other field a profile holds.
        val profile = Message.Profile("m1", 1_700_000_000_000, "語".repeat(Invites.NAME_MAX), taken = true, self = "AAECAwQFBgcICQoLDA0ODw", push = push, level = Messages.LEVEL, photo = NowCover(largest))
        val bytes = Messages.encode(profile)
        assertEquals(4_000, bytes.size)
        assertEquals("a small photo, the same size: its length tells nothing of the picture", 4_000, Messages.encode(profile.copy(name = "Juniper", photo = NowCover(byteArrayOf(1, 2, 3)))).size)
        val back = Messages.decode(bytes) as Message.Profile
        assertArrayEquals(largest, back.photo?.jpeg)
        assertEquals(profile.copy(photo = null), back.copy(photo = null))
        // huddle-server's limit for a profile (src/lib/limits.ts, dataBytes.profile; API.md).
        val sealed = HuddleCrypto.seal(ByteArray(32), bytes, "b".repeat(43).encodeToByteArray(), SecureRandom())
        assertTrue("${sealed.size} bytes sealed", sealed.size <= 4 * 1024)
        assertEquals("without a photo, the smallest size as before", 1024, Messages.encode(profile.copy(photo = null)).size)
    }

    @Test
    fun `a profile whose wake-up address leaves no room for the photo goes without it, and never past the server's 4 KiB (av1)`() {
        val photo = NowCover(Random(1).nextBytes(Messages.PHOTO_MAX_BYTES))
        val profile = Message.Profile("m1", 1, "Juniper", push = "A".repeat(1_500), level = Messages.LEVEL, photo = photo)
        val bytes = Messages.encode(profile)
        assertEquals(4_000, bytes.size)
        assertEquals(profile.copy(photo = null), Messages.decode(bytes))
        assertEquals("one past the smallest size without a photo seals within 4 KiB too", 4_000, Messages.encode(profile.copy(photo = null)).size)
    }

    @Test
    fun `a friend's photo too large or not base64url reads as none, and the profile still reads (av1)`() {
        for (photo in listOf(HuddleCrypto.encode(ByteArray(Messages.PHOTO_MAX_BYTES + 1)), "not base64!", "")) {
            val read = Messages.decode(boxed("""{"v":1,"i":"m1","t":1,"k":"profile","n":"Juniper","g":3,"ph":"$photo"}""")) as Message.Profile
            assertNull(photo, read.photo)
            assertEquals("Juniper", read.name)
        }
        assertArrayEquals(byteArrayOf(1, 2, 3), (Messages.decode(boxed("""{"v":1,"i":"m1","t":1,"k":"profile","n":"Juniper","g":3,"ph":"${HuddleCrypto.encode(byteArrayOf(1, 2, 3))}"}""")) as Message.Profile).photo?.jpeg)
    }

    @Test
    fun `a KJB 4_2_0 reads a 4_3 profile with a photo as the profile it was, and a 4_2 profile reads with no photo (av1)`() {
        // KJB 4.2.0 reads the whole box as any JSON object (v4.2.0 Cards.kt:312, SectionJson.jsonObject in v4.2.0
        // BackupSections.kt:426-430), and its PROFILE branch (v4.2.0 Cards.kt:320-326) reads "n", "x", "w", "u" and "g" by
        // name: any other key is passed over. The photo is one new key beside them, "ph"; without it the profile is the one
        // a 4.2 phone sends, read the same.
        val profile = Message.Profile("m1", 1, "Juniper", taken = true, self = "AAECAwQFBgcICQoLDA0ODw", push = push, level = Messages.LEVEL, photo = NowCover(Random(3).nextBytes(2_000)))
        val box = Messages.encode(profile)
        val sent = Json.parseToJsonElement(box.copyOfRange(0, box.indexOf(0x80.toByte())).decodeToString()) as JsonObject
        assertEquals(setOf("ph"), sent.keys - setOf("v", "i", "t", "k", "n", "x", "w", "u", "g"))
        assertEquals(profile.copy(photo = null), Messages.decode(boxed(JsonObject(sent - "ph").toString())))
        // A 4.2 friend's profile: no photo, so their face keeps its letter.
        assertNull((Messages.decode(boxed("""{"v":1,"i":"m1","t":1,"k":"profile","n":"Juniper","w":"AAECAwQFBgcICQoLDA0ODw","u":"$push","g":2}""")) as Message.Profile).photo)
    }

    @Test
    fun `a Yes to Is this the song plays that copy from then on, and a No never asks about it again (item 142)`() {
        val single = song("Music/Singles/Paper Lantern.mp3", title = "Paper Lantern", album = "Singles", durationMs = 200_500)
        assertEquals(Match.Maybe(single), CardMatcher(listOf(single)).match(lantern))

        assertEquals(Match.Found(single), CardMatcher(listOf(single), answers = listOf(CardAnswer(lantern, single.path, yes = true))).match(lantern))
        assertEquals(Match.Missing, CardMatcher(listOf(single), answers = listOf(CardAnswer(lantern, single.path, yes = false))).match(lantern))
        // Only for that song and that copy: another friend's song, or another copy, still asks.
        assertEquals(Match.Maybe(single), CardMatcher(listOf(single), answers = listOf(CardAnswer(bell, single.path, yes = false))).match(lantern))
        val other = song("Music/Rips/Paper Lantern.mp3", title = "Paper Lantern", album = "Rips", durationMs = 200_500)
        assertEquals(Match.Maybe(other), CardMatcher(listOf(other), answers = listOf(CardAnswer(lantern, single.path, yes = false))).match(lantern))
        // A Yes to a copy since gone: found by its tags again, as before.
        assertEquals(Match.Maybe(other), CardMatcher(listOf(other), answers = listOf(CardAnswer(lantern, single.path, yes = true))).match(lantern))
        // A Yes plays even where a song saved from YouTube for it would.
        val video = song("Music/KJB Downloads/x.mp3", title = "Paper Lantern (Official Video)", artist = "Kit Calloway", durationMs = 230_000)
        assertEquals(Match.Found(single), CardMatcher(listOf(single, video), listOf(download(lantern, DownloadState.Done(video.path, 1))), listOf(CardAnswer(lantern, single.path, yes = true))).match(lantern))
    }

    @Test
    fun `a No to one copy offers the next copy, and an answer kept reads back as Play or that next copy (Grok review)`() {
        val near = song("Music/Rips/Paper Lantern.mp3", title = "Paper Lantern", artist = "Kit Calloway", album = "Rips", durationMs = 205_000)
        val far = song("Music/Live/Paper Lantern.mp3", title = "Paper Lantern", artist = "Kit Calloway", album = "Live", durationMs = 240_000)
        assertEquals(Match.Maybe(near), CardMatcher(listOf(near, far)).match(lantern))

        val no = DownloadsMemory().answered(lantern, near.path, yes = false)
        assertEquals(Match.Maybe(far), CardMatcher(listOf(near, far), no.items, no.answers).match(lantern))
        val both = no.answered(lantern, far.path, yes = false)
        assertEquals(Match.Missing, CardMatcher(listOf(near, far), both.items, both.answers).match(lantern))
        val yes = no.answered(lantern, far.path, yes = true)
        assertEquals(Match.Found(far), CardMatcher(listOf(near, far), yes.items, yes.answers).match(lantern))
        // Videos too: the next one.
        val video = song("Music/KJB Downloads/a.mp3", title = "Paper Lantern (Official Video)", artist = "Kit Calloway", durationMs = 203_000)
        val other = song("Music/KJB Downloads/b.mp3", title = "Paper Lantern [HD]", artist = "Kit Calloway", durationMs = 260_000)
        assertEquals(Match.Maybe(other), CardMatcher(listOf(video, other), answers = listOf(CardAnswer(lantern, video.path, yes = false))).match(lantern))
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
            cardMatchers(libraries, downloads, files, dispatcher) { songs, items, answers, received -> builds++; CardMatcher(songs, items, answers, received) }.collect { made += it }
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
        job.cancel()
    }
}
