package app.lyrify.huddle

import app.lyrify.backup.SongMatcher
import app.lyrify.library.song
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
    fun `every kind of message comes back as it was sent`() {
        listOf(
            Message.Share("m1", 1_700_000_000_000, Card(CardKind.SONG, listOf(lantern), note = "for the drive")),
            Message.Share("m2", 1_700_000_000_001, Card(CardKind.ALBUM, listOf(lantern, bell), name = "Harbour Glass")),
            Message.Share("m3", 1_700_000_000_002, Card(CardKind.PLAYLIST, listOf(bell, lantern), name = "Sunday", note = "")),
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
        val spaced = Messages.decode(Messages.encode(Message.Profile("m1", 1, "  June ‮  Vale ")))
        assertEquals(Message.Profile("m1", 1, "June Vale"), spaced)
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
        val huge = Card(CardKind.PLAYLIST, (1..Messages.SONGS_MAX).map { CardSong("$long $it", long, long, 1_000L * it) }, name = "Huge")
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
        val matcher = SongMatcher(listOf(mine, song("Music/HG/02.mp3", title = "Brass Bell", album = "Harbour Glass", durationMs = 187_000)))
        assertEquals(Match.Found(mine), matcher.match(lantern))
    }

    @Test
    fun `on another album, or by another artist, it is only a maybe the user confirms`() {
        val single = song("Music/Singles/Paper Lantern.mp3", title = "Paper Lantern", album = "Singles", durationMs = 200_500)
        assertEquals(Match.Maybe(single), SongMatcher(listOf(single)).match(lantern))
        val cover = song("Music/Covers/Paper Lantern.mp3", title = "Paper Lantern", artist = "Ida Moss", album = "Harbour Glass", durationMs = 201_000)
        assertEquals(Match.Maybe(cover), SongMatcher(listOf(cover)).match(lantern))
    }

    @Test
    fun `never a guess - two songs by others that fit, or nothing alike is missing`() {
        val one = song("Music/A/Paper Lantern.mp3", title = "Paper Lantern", artist = "Ida Moss", album = "A", durationMs = 201_000)
        val two = song("Music/B/Paper Lantern.mp3", title = "Paper Lantern", artist = "Bo Lane", album = "B", durationMs = 201_500)
        assertEquals(Match.Missing, SongMatcher(listOf(one, two)).match(lantern))
        assertEquals(Match.Missing, SongMatcher(listOf(song("Music/HG/02.mp3", title = "Brass Bell"))).match(lantern))
        assertEquals(Match.Missing, SongMatcher(emptyList()).match(lantern))
    }

    @Test
    fun `the song in your library at another length, or in two copies, is offered as a maybe, never YouTube`() {
        // Changed on purpose (user 2026-11-25): another length by the same artist was missing, so only YouTube was offered.
        val longer = song("Music/HG/01.mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 240_000)
        assertEquals(Match.Maybe(longer), SongMatcher(listOf(longer)).match(lantern))
        // Of several, the one nearest its length; title and artist case, accents and punctuation aside.
        val near = song("Music/Rips/Paper Lantern.mp3", title = "paper lantern!", artist = "Kit Callowáy", durationMs = 205_000)
        val far = song("Music/Live/Paper Lantern.mp3", title = "Paper Lantern", durationMs = 300_000)
        assertEquals(Match.Maybe(near), SongMatcher(listOf(far, near)).match(lantern))
        // Two copies that fit it all, which "never a guess" left missing.
        val copy = song("Music/HG/01.mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 201_000)
        val twin = song("Music/Copies/01.mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 201_000)
        assertEquals(Match.Maybe(copy), SongMatcher(listOf(copy, twin)).match(lantern))
        // Your copy by their artist at another length comes before someone else's within 2 s (Grok review).
        val cover = song("Music/Covers/Paper Lantern.mp3", title = "Paper Lantern", artist = "Ida Moss", durationMs = 201_000)
        assertEquals(Match.Maybe(longer), SongMatcher(listOf(cover, longer)).match(lantern))
        // By someone else, or a friend's song without an artist: still missing, YouTube as before.
        assertEquals(Match.Missing, SongMatcher(listOf(song("Music/X/Paper Lantern.mp3", title = "Paper Lantern", artist = "Ida Moss", durationMs = 300_000))).match(lantern))
        assertEquals(Match.Missing, SongMatcher(listOf(longer)).match(lantern.copy(artist = null)))
    }

    @Test
    fun `of two copies of a song, the one in the kjb folder is taken wherever KJB picks (items 105, 139)`() {
        val kjb = { song: app.lyrify.library.Song -> SongFiles.inKjbFolder(song.path) }
        val mine = song("Music/HG/01.mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 201_000)
        val received = song("kjb/Kit Calloway - Paper Lantern.mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 201_500)
        // Two copies that fit it all were never a guess: now the kjb folder's plays.
        assertEquals(Match.Found(received), SongMatcher(listOf(mine, received), kjb).match(lantern))
        assertEquals(Match.Found(received), SongMatcher(listOf(received, mine), kjb).match(lantern))
        // Two copies in the kjb folder, or none: still no guess, as before.
        val twin = song("Music/KJB/Kit Calloway - Paper Lantern (2).mp3", title = "Paper Lantern", album = "Harbour Glass", durationMs = 201_000)
        assertEquals(Match.Maybe(twin), SongMatcher(listOf(received, twin), kjb).match(lantern))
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
        next = listOf(CampSong(bell, "audio-flac:" + "b2".repeat(32))), control = CampControl.EVERYONE, membersAdd = true, autoSend = false,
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
        val full = camp.copy(
            song = longest, hash = "x".repeat(128), fileId = "Zm9vYmFyYmF6cXV4MTIzNA",
            next = List(20) { CampSong(longest, "x".repeat(128)) },
            members = List(9) { CampMember("\uD834\uDD1E".repeat(Invites.NAME_MAX / 2), CampMemberState.STEPPED_OUT, self = "AAECAwQFBgcICQoLDA0ODw") },
        )
        val plain = Messages.encode(full)
        assertEquals(8_000, plain.size)
        assertTrue(Messages.decode(plain) is Message.CampState)
        // huddle-server keeps a camp message of 8 KiB at most (limits.ts dataBytes.camp), counted sealed.
        val sealed = HuddleCrypto.seal(ByteArray(32), plain, "b".repeat(43).encodeToByteArray(), SecureRandom())
        assertTrue("${sealed.size}", sealed.size <= 8 * 1024)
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
}
