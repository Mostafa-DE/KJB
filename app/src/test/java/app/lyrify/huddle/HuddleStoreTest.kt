package app.lyrify.huddle

import app.lyrify.backup.ZipLimits
import app.lyrify.stats.JdbcPlayLog
import app.lyrify.stats.PlaysSchema
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.zip.GZIPOutputStream
import kotlin.random.Random

/**
 * `huddle.json` there and back, the history in plays.db (its SQL on the laptop's SQLite), and the backup's Huddle section:
 * sealed with a passphrase, opened only with it, merged on restore.
 */
class HuddleStoreTest {
    private val random = SecureRandom()
    private val card = Card(CardKind.SONG, listOf(lantern), note = "for the drive")

    private fun friend(id: String, name: String = "Juniper") = Friend(
        id = id,
        name = name,
        outBox = "out-$id",
        inBox = "in-$id",
        outKey = "ok-$id",
        inKey = "ik-$id",
        joinId = "join-$id",
        addedAt = 1_000,
        rename = "Junco",
        sharePlays = true,
        lastSentAt = 2_000,
        seen = listOf("m1", "m2"),
    )

    private val full = HuddleState(
        name = "Wren",
        friends = listOf(friend("f1"), friend("f2", "Rook")),
        invites = listOf(PendingInvite("pub", "private-key-1", "tok", "owner-id-1", 3_000, card)),
        inbox = listOf(Received("m9", "f1", 4_000, card, opened = true)),
        plays = listOf(FriendPlay("f2", 5_000, bell)),
        outbox = listOf(Outgoing("m10", "out-f1", "data", Kind.PLAY, 6_000, 6_500)),
        privateUntil = HuddleState.FOREVER,
        backupKey = BackupKey("salt", 1_000, "key"),
        past = listOf(PastFriend("f3", "Kea", 7_000)),
    )

    @Test
    fun `the whole state goes to huddle json and comes back`() {
        assertEquals(full, HuddleJson.decode(HuddleJson.encode(full)))
        assertEquals(HuddleState(), HuddleJson.decode(HuddleJson.encode(HuddleState())))
    }

    @Test
    fun `neither huddle json nor a backup tells of the empty Huddle that stands in`() = runBlocking {
        val standIn = HuddleState(standIn = true)
        val empty = """{"schemaVersion":2,"name":null,"friends":[],"invites":[],"inbox":[],"plays":[],"outbox":[],"joins":[],"privateUntil":null,"backupKey":null,""" +
            """"joined":[],"past":[],"self":null,"level":1,"push":null,"dropping":[],"stopped":[],"playsRead":null}"""
        assertEquals(empty, HuddleJson.encode(HuddleState()))
        assertEquals(empty, HuddleJson.encode(standIn))
        assertEquals(HuddleBackup.seal(HuddleState(), history(), random), HuddleBackup.seal(standIn, history(), random))
        assertFalse("nor is it read from one", HuddleJson.decode(empty.replace("\"stopped\"", "\"standIn\":true,\"stopped\"")).standIn)
    }

    @Test
    fun `a field this version does not know is ignored, and a missing one takes its default`() {
        val text = """{"schemaVersion":1,"name":"Wren","later":{"x":1},"friends":[{"id":"f1","name":"Juniper","outBox":"o","inBox":"i","outKey":"ok","inKey":"ik","joinId":"j","addedAt":1,"mood":"good"}]}"""
        val read = HuddleJson.decode(text)
        assertEquals("Wren", read.name)
        assertTrue(read.inbox.isEmpty())
        assertNull(read.friends.single().taken)
        assertFalse(read.friends.single().asksNewName)
        assertTrue(read.joined.isEmpty())
        assertTrue("a huddle.json from before past friends has none", read.past.isEmpty())
    }

    @Test
    fun `friends made before sharing was on by default get it once, and one turned off since stays off`() {
        fun stored(shares: Boolean) = """{"id":"f1","name":"Juniper","outBox":"o","inBox":"i","outKey":"ok","inKey":"ik","joinId":"j","addedAt":1,"sharePlays":$shares}"""
        // Written by a KJB before this version (schema 1, or none): sharing turns on for every friend, once.
        assertTrue(HuddleJson.decode("""{"schemaVersion":1,"friends":[${stored(false)}]}""").friends.single().sharePlays)
        assertTrue(HuddleJson.decode("""{"friends":[${stored(false)}]}""").friends.single().sharePlays)
        // Written by this version: the user's choice stays as it is.
        val off = HuddleJson.decode(HuddleJson.encode(HuddleState(friends = listOf(friend("f2").copy(sharePlays = false)))))
        assertFalse(off.friends.single().sharePlays)
        assertTrue(HuddleJson.encode(HuddleState()).contains(""""schemaVersion":2"""))
        // A new friend shares by default.
        assertTrue(Friend("f3", "Rook", "o", "i", "ok", "ik", "j", addedAt = 1).sharePlays)
    }

    @Test
    fun `a newer schema is told apart, and what is not Huddle's state throws`() {
        assertTrue(HuddleJson.fromNewer("""{"schemaVersion":3}"""))
        assertFalse(HuddleJson.fromNewer(HuddleJson.encode(full)))
        assertFalse(HuddleJson.fromNewer("not json"))
        assertThrows { HuddleJson.decode("not json") }
        assertThrows { HuddleJson.decode("[1,2]") }
    }

    /** A history holding [cards] and [plays], closed after the test. */
    private suspend fun history(cards: List<KeptCard> = emptyList(), plays: List<FriendPlay> = emptyList()): JdbcHuddleLog =
        JdbcHuddleLog().also(histories::add).also { assertTrue(it.keep(cards, plays, playsFrom = 0)) }

    private val histories = ArrayList<JdbcHuddleLog>()

    @After
    fun close() = histories.forEach(JdbcHuddleLog::close)

    private val cards = listOf(
        Received("m9", "f1", 4_000, card, opened = true),
        Sent("m10", "f1", 4_500, Card(CardKind.PLAYLIST, listOf(lantern, bell), name = "Sunday drive", note = "for the coast")),
        Sent("m11", "f2", 3_000, card, delivered = false),
    )
    private val plays = listOf(FriendPlay("f2", 5_000, bell, favourite = true), FriendPlay("f1", 4_800, lantern), FriendPlay("f2", 2_000, lantern.copy(artist = null)))

    @Test
    fun `with a passphrase the friends and the history go into the backup sealed, and come back only with that passphrase`() = runBlocking {
        val key = HuddleBackup.newKey("correct horse".toCharArray(), random, rounds = 1_000)
        val section = HuddleBackup.seal(full.copy(backupKey = key), history(cards, plays), random)!!
        val back = HuddleBackup.open(section, "correct horse".toCharArray())
        assertNotNull(back)
        assertEquals(full.friends, back!!.state.friends)
        assertEquals(full.name, back.state.name)
        assertEquals("each friend's latest play, for now playing", full.plays, back.state.plays)
        assertEquals(full.invites, back.state.invites)
        assertEquals("past friends, whose history it holds too", full.past, back.state.past)
        assertEquals("every card both ways, the newest first", cards.sortedByDescending { it.at }, back.cards)
        assertEquals("every play, the newest first", plays, back.plays)
        assertTrue("what was waiting to go is not restored", back.state.outbox.isEmpty())
        assertEquals("opened, it holds the key its passphrase makes, for the next backups", key, back.state.backupKey)
        assertNull(HuddleBackup.open(section, "correct horses".toCharArray()))
        assertNull(HuddleBackup.open(section.replace("\"rounds\":1000", "\"rounds\":1001"), "correct horse".toCharArray()))
        assertNull(HuddleBackup.open("not a section", "correct horse".toCharArray()))
    }

    @Test
    fun `a history that cannot be read keeps Huddle out of that backup, as any store that cannot be read`() = runBlocking {
        val key = HuddleBackup.newKey("correct horse".toCharArray(), random, rounds = 1_000)
        assertNull(HuddleBackup.seal(full.copy(backupKey = key), history(cards, plays).apply { failing = true }, random))
    }

    @Test
    fun `a section made before the history came opens with its cards and plays as the history`() {
        // KJB v4 test builds (format 1): the whole state sealed as huddle.json keeps it, the newest 100 cards and 30 days of plays in it.
        val passphrase = "correct horse".toCharArray()
        val key = HuddleBackup.newKey(passphrase, random, rounds = 1_000)
        val box = HuddleCrypto.seal(HuddleCrypto.decode(key.key)!!, HuddleJson.encode(full.copy(outbox = emptyList(), backupKey = null)).encodeToByteArray(), "KJB Huddle 1 backup".encodeToByteArray(), random)
        val section = """{"format":1,"kdf":"pbkdf2-sha256","rounds":1000,"salt":"${key.salt}","box":"${HuddleCrypto.encode(box)}"}"""
        val back = HuddleBackup.open(section, passphrase)!!
        assertEquals(full.friends, back.state.friends)
        assertEquals(full.inbox, back.cards)
        assertEquals(full.plays, back.plays)
        assertTrue("the cards are the history's now", back.state.inbox.isEmpty())
    }

    @Test
    fun `a section whose salt is empty or short opens to nothing, never a crash`() = runBlocking {
        val section = HuddleBackup.seal(full.copy(backupKey = HuddleBackup.newKey("correct horse".toCharArray(), random, rounds = 1_000)), history(), random)!!
        val salt = Regex(""""salt":"([^"]*)"""").find(section)!!.groupValues[1]
        assertNull(HuddleBackup.open(section.replace(salt, ""), "correct horse".toCharArray()))
        assertNull(HuddleBackup.open(section.replace(salt, "AA"), "correct horse".toCharArray()))
    }

    @Test
    fun `without a passphrase the friends, their keys and the history go into the backup plain, and come back with no passphrase`() = runBlocking {
        // Changed on purpose (user 2026-11-23, item 60): Huddle is always in the backup, plain when no passphrase is set.
        val state = full.copy(backupKey = null, joins = listOf(PendingJoin("join-f9", "accept-data", "out-f9", "in-f9", "ok-f9", "ik-f9", "Rook", card)))
        val section = HuddleBackup.seal(state, history(cards, plays), random)
        assertNotNull("always in the backup", section)
        assertFalse("no passphrase is asked for it", HuddleBackup.locked(section!!))
        val back = HuddleBackup.open(section, CharArray(0))
        assertNotNull(back)
        assertEquals("with their mailboxes and keys", state.friends, back!!.state.friends)
        assertEquals(state.name, back.state.name)
        assertEquals(state.invites, back.state.invites)
        assertEquals(state.joins, back.state.joins)
        assertEquals(state.plays, back.state.plays)
        assertEquals(cards.sortedByDescending { it.at }, back.cards)
        assertEquals(plays, back.plays)
        assertTrue("what was waiting to go is not restored", back.state.outbox.isEmpty())
        assertNull("no key comes with it, so a restore keeps the phone's own", back.state.backupKey)
        assertEquals("a passphrase typed anyway is no matter", back, HuddleBackup.open(section, "correct horse".toCharArray()))
        // Packed as a sealed one is, so it fits the same room.
        val sealed = HuddleBackup.seal(state.copy(backupKey = HuddleBackup.newKey("correct horse".toCharArray(), random, rounds = 1_000)), history(cards, plays), random)!!
        assertTrue("a sealed one asks for its passphrase", HuddleBackup.locked(sealed))
        assertTrue("${section.length} against ${sealed.length}", section.length <= sealed.length)
        assertNull("a plain one never came before the history", HuddleBackup.open(section.replace("\"format\":2", "\"format\":1"), CharArray(0)))
        assertNull(HuddleBackup.open("""{"format":2,"lines":"not packed lines"}""", CharArray(0)))
    }

    @Test
    fun `a sealed section given plain lines too opens only with its passphrase, and only to what it sealed`() = runBlocking {
        // Made by hand: a stranger's lines beside the sealed box never skip the passphrase the restore row asks for.
        val key = HuddleBackup.newKey("correct horse".toCharArray(), random, rounds = 1_000)
        val sealed = HuddleBackup.seal(full.copy(backupKey = key), history(cards, plays), random)!!
        val plain = HuddleBackup.seal(full.copy(backupKey = null, friends = listOf(friend("f7", "Stranger"))), history(), random)!!
        val both = sealed.dropLast(1) + ""","lines":"${Regex(""""lines":"([^"]*)"""").find(plain)!!.groupValues[1]}"}"""
        assertTrue(HuddleBackup.locked(both))
        assertNull(HuddleBackup.open(both, CharArray(0)))
        assertNull(HuddleBackup.open(both, "correct horses".toCharArray()))
        val back = HuddleBackup.open(both, "correct horse".toCharArray())!!
        assertEquals(full.friends, back.state.friends)
        assertEquals(key, back.state.backupKey)
    }

    @Test
    fun `a section that unpacks past what a backup holds opens to nothing, plain or sealed`() = runBlocking {
        // A few bytes in the zip can unpack to gigabytes: reading stops at the limit, as the play log's parts do.
        val key = HuddleBackup.newKey("correct horse".toCharArray(), random, rounds = 1_000)
        val plain = HuddleBackup.seal(full.copy(backupKey = null), history(cards, plays), random)!!
        val sealed = HuddleBackup.seal(full.copy(backupKey = key), history(cards, plays), random)!!
        assertNull(HuddleBackup.open(plain, CharArray(0), ZipLimits(partsBytes = 100)))
        assertNull(HuddleBackup.open(sealed, "correct horse".toCharArray(), ZipLimits(partsBytes = 100)))
        assertNotNull(HuddleBackup.open(plain, CharArray(0)))
        assertNotNull(HuddleBackup.open(sealed, "correct horse".toCharArray()))
    }

    @Test
    fun `one line past what a backup entry holds stops the reading there, before it is read whole`() {
        // Made by hand: one endless line would fill the memory before its end was ever counted.
        val packed = ByteArrayOutputStream()
        GZIPOutputStream(packed).bufferedWriter().use { out ->
            out.appendLine(HuddleJson.encode(HuddleState(name = "Wren")))
            out.appendLine("x".repeat(4_096))
        }
        val section = """{"format":2,"lines":"${HuddleCrypto.encode(packed.toByteArray())}"}"""
        assertEquals("a line it cannot read is left out", "Wren", HuddleBackup.open(section, CharArray(0))?.state?.name)
        assertNull(HuddleBackup.open(section, CharArray(0), ZipLimits(entryBytes = 1_024)))
    }

    @Test
    fun `a restore brings back the joins the phone is not making yet, once each`() {
        // A join whose answer was lost, sent again as it was from the new phone, makes the same friend on both phones.
        val join = PendingJoin("join-f9", "accept-data", "out-f9", "in-f9", "ok-f9", "ik-f9", "Rook", card)
        val mine = PendingJoin("join-f8", "accept-mine", "out-f8", "in-f8", "ok-f8", "ik-f8", "Kea", null)
        val phone = HuddleState(name = "Wren", joins = listOf(mine))
        val backup = full.copy(outbox = emptyList(), backupKey = null, joins = listOf(join, mine.copy(data = "accept-older")))
        val restored = phone.restored(backup, null)
        assertEquals(listOf(mine, join), restored.joins)
        assertEquals("once each", restored, restored.restored(backup, null))
    }

    @Test
    fun `a friend request's slot and the stopped members go to huddle json and come back, and an invite from before is one for anyone`() {
        val request = PendingInvite("pub-2", "private-key-2", "tok-2", "owner-id-2", 3_500, forSelf = "Auk".padEnd(22, '0'), campId = "camp-1", ended = true)
        val state = full.copy(invites = full.invites + request, stopped = listOf("Kit".padEnd(22, '0')))
        assertEquals(state, HuddleJson.decode(HuddleJson.encode(state)))
        val before = HuddleJson.decode("""{"schemaVersion":2,"invites":[{"publicKey":"p","privateKey":"k","token":"t","owner":"o","madeAt":1}]}""")
        assertEquals(PendingInvite("p", "k", "t", "o", 1), before.invites.single())
        assertNull(before.invites.single().forSelf)
        assertFalse(before.invites.single().ended)
        assertTrue(before.stopped.isEmpty())
    }

    @Test
    fun `a restore adds the backup's stopped members to the phone's, at most 200 with the phone's own kept, and a friend request's slot comes back ended`() {
        val request = PendingInvite("pub-2", "private-key-2", "tok-2", "owner-id-2", 3_500, forSelf = "Auk".padEnd(22, '0'), campId = "camp-1")
        val backed = (1..HuddleState.STOPPED_MAX).map { "s$it" }
        val phone = HuddleState(name = "Wren", stopped = listOf("mine"))
        val backup = full.copy(outbox = emptyList(), backupKey = null, invites = full.invites + request, stopped = backed + "mine")
        val restored = phone.restored(backup, null)
        assertEquals("a Camp is kept in memory only: none is current on a new phone", full.invites + request.copy(ended = true), restored.invites)
        assertEquals(backed.drop(1) + "mine", restored.stopped)
        assertEquals("once each", restored, restored.restored(backup, null))
    }

    @Test
    fun `a plain backup's restore keeps the phone's own passphrase key, and a sealed one's key replaces it`() {
        val mine = BackupKey("salt-1", 1_000, "key-1")
        val phone = HuddleState(name = "Wren", backupKey = mine)
        val backup = full.copy(outbox = emptyList(), backupKey = null)
        assertEquals(mine, phone.restored(backup, null).backupKey)
        assertNull(HuddleState().restored(backup, null).backupKey)
        val theirs = BackupKey("salt-2", 1_000, "key-2")
        assertEquals(theirs, phone.restored(backup, theirs).backupKey)
    }

    @Test
    fun `the section holds no name, title, note, mailbox or key in the clear`() = runBlocking {
        // A fixed seed, so the salt and the box (random base64) are the same each run: a short name like "Kea" turned up in
        // them now and then by chance (INT13), while a name sealed in the clear shows on every run.
        // The JDK's own SHA1PRNG, which a seed set first makes the same each run: a Robolectric test in the same JVM puts
        // Conscrypt first, whose SHA1PRNG only adds the seed to its own (av1, HuddlePhotosTest).
        val random = SecureRandom.getInstance("SHA1PRNG", "SUN").apply { setSeed(7L) }
        val key = HuddleBackup.newKey("correct horse".toCharArray(), random, rounds = 1_000)
        val section = HuddleBackup.seal(full.copy(backupKey = key), history(cards, plays), random)!!
        val again = SecureRandom.getInstance("SHA1PRNG", "SUN").apply { setSeed(7L) }
        val sameKey = HuddleBackup.newKey("correct horse".toCharArray(), again, rounds = 1_000)
        assertEquals("the same seed seals the same section", section, HuddleBackup.seal(full.copy(backupKey = sameKey), history(cards, plays), again))
        listOf("Wren", "Juniper", "Kea", "out-f1", "in-f1", "ok-f1", "ik-f1", "private-key-1", "owner-id-1", key.key, "correct horse", "Paper Lantern", "Kit Calloway", "Sunday drive", "for the coast", "for the drive")
            .forEach { assertFalse(it, section.contains(it)) }
    }

    @Test
    fun `a year of ten friends' plays and every card fit one entry any KJB reads, and all of it comes back`() = runBlocking {
        // Ten friends, each about 50 songs a day for a year (the user's whole Huddle), from 2,000 made-up songs.
        val songs = (0 until 2_000).map { CardSong("Made-up song $it", "Band ${it % 150}", "Record ${it % 400}", 150_000L + it * 37) }
        val year = (0 until 182_500).map { FriendPlay("friend-${it % 10}", 1_700_000_000_000L - it * 172_800L, songs[(it * 7919) % songs.size], favourite = it % 11 == 0) }
        val sent = (0 until 1_000).map { Sent("card-$it", "friend-${it % 10}", 1_700_000_000_000L - it * 3_600_000L, Card(CardKind.SONG, listOf(songs[it]), note = "note number $it")) }
        val key = HuddleBackup.newKey("correct horse".toCharArray(), random, rounds = 1_000)
        val section = HuddleBackup.seal(full.copy(backupKey = key), history(sent, year), random)!!
        assertTrue("${section.length} characters", section.length < ZipLimits().entryBytes / 2)
        val back = HuddleBackup.open(section, "correct horse".toCharArray())!!
        assertEquals(sent.size, back.cards.size)
        assertEquals(year.size, back.plays.size)
        assertTrue(back.plays.zip(year).all { (a, b) -> a == b })
    }

    @Test
    fun `past its size a section keeps every card first, then the newest plays, never a part of one`() = runBlocking {
        val plays = (0 until 3_000).map { FriendPlay("f1", 1_000_000L - it, CardSong("Song $it ${"x".repeat(it % 40)}", "Band $it", null, it * 1_000L)) }
        val key = HuddleBackup.newKey("correct horse".toCharArray(), random, rounds = 1_000)
        val section = HuddleBackup.seal(full.copy(backupKey = key), history(cards, plays), random, bytes = 16 * 1024)!!
        val back = HuddleBackup.open(section, "correct horse".toCharArray())!!
        assertEquals(cards.sortedByDescending { it.at }, back.cards)
        assertTrue(back.plays.size in 1 until plays.size)
        assertEquals("the newest", plays.take(back.plays.size), back.plays)
    }

    @Test
    fun `the history keeps a card once by its id, as first kept, and reads it back either way`() = runBlocking {
        val history = history(cards)
        assertTrue(history.keep(listOf(Received("m9", "f1", 4_000, card, opened = false), Sent("m11", "f2", 3_000, card)), playsFrom = 0))
        assertEquals(cards[0], history.card("m9"))
        assertEquals("still not delivered", cards[2], history.card("m11"))
        assertEquals(cards[1], history.card("m10"))
        assertNull(history.card("m404"))
    }

    @Test
    fun `a friend's play sent again is kept once, and other plays at the same time are each kept`() = runBlocking {
        val history = history()
        val play = FriendPlay("f1", 5_000, bell)
        val others = listOf(play.copy(song = lantern), play.copy(song = bell.copy(artist = null)), play.copy(song = bell.copy(album = null)), play.copy(favourite = true), play.copy(song = bell.copy(durationMs = 0)))
        assertTrue(history.keep(plays = listOf(play) + others, playsFrom = 0))
        assertTrue(history.keep(plays = listOf(play) + others, playsFrom = 0))
        assertEquals((listOf(play) + others).toSet(), history.plays("f1", 0, 100)!!.toSet())
        assertEquals(6, history.plays("f1", 0, 100)!!.size)
    }

    @Test
    fun `plays from before a year go, and a friend past the most kept loses their oldest, nobody else's`() = runBlocking {
        val history = history(plays = listOf(FriendPlay("f1", 999, bell), FriendPlay("f1", 1_000, lantern), FriendPlay("f2", 1_000, bell)))
        assertTrue(history.keep(playsFrom = 1_000))
        assertEquals(listOf(FriendPlay("f1", 1_000, lantern)), history.plays("f1", 0, 10))
        val many = (1..HuddleLog.PLAYS_PER_FRIEND + 2).map { FriendPlay("f1", 10_000L + it, bell) }
        assertTrue(history.keep(plays = many, playsFrom = 1_000))
        assertEquals(HuddleLog.PLAYS_PER_FRIEND, history.plays("f1", 0, Int.MAX_VALUE)!!.size)
        assertEquals("the newest kept", many.last(), history.plays("f1", 0, 1)!!.single())
        assertEquals(10_003L, history.plays("f1", HuddleLog.PLAYS_PER_FRIEND - 1, 1)!!.single().at)
        assertEquals(listOf(FriendPlay("f2", 1_000, bell)), history.plays("f2", 0, 10))
    }

    @Test
    fun `a thread is one friend's cards both ways, Sent to you every friend's received, the newest first, in pages`() = runBlocking {
        val history = history(cards + Received("m12", "f2", 4_200, card) + Received("m13", "f1", 4_000, card.copy(note = "same time")))
        assertEquals(listOf("m10", "m9", "m13"), history.thread("f1", 0, 10)!!.map { it.id })
        assertEquals(listOf("m9"), history.thread("f1", 1, 1)!!.map { it.id })
        assertEquals(listOf("m12", "m11"), history.thread("f2", 0, 10)!!.map { it.id })
        assertEquals(listOf("m12", "m9", "m13"), history.received(0, 10)!!.map { it.id })
        assertEquals(listOf("m13"), history.received(2, 5)!!.map { it.id })
        assertEquals(listOf("m10", "m12", "m9", "m13", "m11"), history.cards(0, 10)!!.map { it.id })
        assertTrue(history.received(5, 5)!!.isEmpty())
    }

    @Test
    fun `Sent to you's filter reads one friend's received cards, the newest first, in pages`() = runBlocking {
        val history = history(cards + Received("m12", "f2", 4_200, card) + Received("m13", "f1", 4_000, card.copy(note = "same time")))
        assertEquals("never a card you sent them", listOf("m9", "m13"), history.received("f1", 0, 10)!!.map { it.id })
        assertEquals(listOf("m13"), history.received("f1", 1, 5)!!.map { it.id })
        assertEquals(listOf("m9"), history.received("f1", 0, 1)!!.map { it.id })
        assertEquals(listOf("m12"), history.received("f2", 0, 10)!!.map { it.id })
        assertTrue(history.received("f404", 0, 10)!!.isEmpty())
        history.failing = true
        assertNull("a history that cannot be read is told apart from none", history.received("f1", 0, 10))
    }

    @Test
    fun `several cards are marked opened at once, and nothing else of them changes`() = runBlocking {
        val history = history(listOf(Received("m30", "f1", 4_000, card), Received("m31", "f2", 4_100, card), Received("m32", "f1", 4_200, card, dismissed = true)))
        assertTrue(history.opened(listOf("m30", "m32")))
        val read = history.received(0, 10)!!.associateBy { it.id }
        assertTrue(read.getValue("m30").opened)
        assertFalse(read.getValue("m31").opened)
        assertTrue("still put away", read.getValue("m32").opened && read.getValue("m32").dismissed)
    }

    @Test
    fun `a Camp's song file card is in no list either way, one kept by an older KJB too, and the same song sent with Send is`() = runBlocking {
        val file = SongFile("audio-mp3:" + "a1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", "kjb-huddle.up.railway.app", 8_400_000, 9, 1_700_259_200_000, key = "k".repeat(43), token = "t".repeat(43))
        val sent = Card(CardKind.SONG, listOf(lantern), file = file)
        val camp = sent.copy(file = file.copy(campId = "Y2FtcC1vbmUtMTIzNDU2Nw"))
        val history = history(listOf(Received("m20", "f1", 5_000, camp), Sent("m21", "f1", 5_100, camp), Received("m22", "f1", 4_900, sent), Sent("m23", "f2", 5_300, camp)))
        // As KJB 4.2.0 kept a member's Camp song in its history, before this KJB: the card's JSON as that version wrote it.
        val older = """{"k":"song","s":[{"t":"Brass Bell","a":"Kit Calloway","l":"Harbour Glass","d":187500}],"f":{"h":"audio-mp3:${"b2".repeat(32)}","x":"mp3",""" +
            """"g":"Zm9vYmFyYmF6cXV4MTIzNA","o":"kjb-huddle.up.railway.app","z":8400000,"b":9,"e":1700259200000,"k":"${"k".repeat(43)}","w":"${"t".repeat(43)}","c":"Y2FtcC1vbmUtMTIzNDU2Nw"}}"""
        history.db.update("INSERT INTO huddle_cards (id, friend, sent, at, card) VALUES ('m24', 'f2', 0, 5400, ?)", older)
        assertEquals("the older row reads as a Camp's card", "Y2FtcC1vbmUtMTIzNDU2Nw", history.card("m24")?.card?.file?.campId)
        assertEquals(listOf("m22"), history.thread("f1", 0, 10)!!.map { it.id })
        assertEquals("a page counts only what shows", listOf("m22"), history.thread("f1", 0, 1)!!.map { it.id })
        assertTrue(history.thread("f2", 0, 10)!!.isEmpty())
        assertEquals(listOf("m22"), history.received(0, 10)!!.map { it.id })
        assertEquals(listOf("m22"), history.received(0, 1)!!.map { it.id })
        assertEquals("nor in Insights' cards and a backup's", listOf("m22"), history.cards(0, 10)!!.map { it.id })
    }

    @Test
    fun `a card sent with Send, with every field a card holds and the Camp key's text in each, names no Camp and shows in every list`() = runBlocking {
        // The history keeps only the card ([keptCardArgs], Messages.cardJson; a message's lyrics and cover never): every
        // field it can hold, each text with the very text the Camp filter looks for, quotes and backslashes too.
        val odd = "Kit \"c\":\\\"c\": c"
        val file = SongFile("audio-mp3:" + "c3".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", "kjb-huddle.up.railway.app", 8_400_000, 9, 1_700_259_200_000, key = "c".repeat(43), token = "c".repeat(43))
        val song = Card(CardKind.SONG, listOf(CardSong(odd, odd, odd, 201_000)), name = odd, note = odd, file = file)
        val playlist = Card(CardKind.PLAYLIST, listOf(CardSong("c", "c", "c", 0), lantern), name = "c", note = "c")
        fun keys(json: JsonElement): List<String> = when (json) {
            is JsonObject -> json.keys.toList() + json.values.flatMap(::keys)
            is JsonArray -> json.flatMap(::keys)
            else -> emptyList()
        }
        for (card in listOf(song, playlist)) {
            val json = Messages.cardJson(card)
            assertFalse("no key c but a Camp's: ${keys(json)}", "c" in keys(json))
            assertFalse(json.toString().contains("\"c\":"))
        }
        assertTrue("a Camp's card is the one that names it", "c" in keys(Messages.cardJson(song.copy(file = file.copy(campId = "Y2FtcC1vbmUtMTIzNDU2Nw")))))
        val history = history(listOf(Received("m30", "f1", 6_000, song), Sent("m31", "f1", 6_100, playlist)))
        assertEquals(listOf("m31", "m30"), history.thread("f1", 0, 10)!!.map { it.id })
        assertEquals(listOf("m30"), history.received(0, 10)!!.map { it.id })
        assertEquals(listOf("m31", "m30"), history.cards(0, 10)!!.map { it.id })
        assertEquals(song, history.card("m30")?.card)
    }

    @Test
    fun `a friend's plays read the newest first in pages, and Suggestions read everyone's from a time on, the oldest first`() = runBlocking {
        val history = history(plays = plays)
        assertEquals(listOf(plays[0]), history.plays("f2", 0, 1))
        assertEquals(listOf(plays[2]), history.plays("f2", 1, 5))
        assertEquals(plays, history.plays(null, 0, 10))
        assertEquals(listOf(plays[1], plays[0]), history.playsSince(4_800))
        assertEquals(plays.reversed(), history.playsSince(0))
    }

    @Test
    fun `a card that comes now is not played till a play counts, one kept before reads played, and a card you sent is never marked`() = runBlocking {
        val before = JdbcHuddleLog(JdbcPlayLog(version = 12)).also(histories::add)
        before.db.update("INSERT INTO huddle_cards (id, friend, sent, at, card) VALUES ('m1', 'f1', 0, 10, ?)", Messages.cardJson(card).toString())
        before.db.upgrade(12, PlaysSchema.VERSION)
        assertEquals("no flood of marks after the update", Received("m1", "f1", 10, card), before.card("m1"))
        assertEquals(emptyList<Received>(), before.unplayed())

        val history = history(listOf(Received("m40", "f1", 4_000, card, played = false), Received("m41", "f2", 4_100, card, played = false), Received("m42", "f1", 4_200, card), Sent("m43", "f1", 4_300, card)))
        assertEquals(listOf("m41", "m40"), history.unplayed()!!.map { it.id })
        assertTrue(history.cardsPlayed(listOf("m40", "m43")))
        assertEquals(listOf("m41"), history.unplayed()!!.map { it.id })
        assertEquals(Received("m40", "f1", 4_000, card), history.card("m40"))
        assertEquals(Sent("m43", "f1", 4_300, card), history.card("m43"))
        // The same card read again (the server sends it twice) stays as first kept: played.
        assertTrue(history.keep(listOf(Received("m40", "f1", 4_000, card, played = false)), playsFrom = 0))
        assertEquals(listOf("m41"), history.unplayed()!!.map { it.id })
        history.failing = true
        assertNull("a history that cannot be read is told apart from none", history.unplayed())
    }

    @Test
    fun `a card opened stays opened, put away stays put away, and a card you sent is never marked`() = runBlocking {
        val history = history(cards)
        assertTrue(history.opened("m9", dismissed = false))
        assertEquals(Received("m9", "f1", 4_000, card, opened = true), history.card("m9"))
        assertTrue(history.opened("m9", dismissed = true))
        assertTrue(history.opened("m9", dismissed = false))
        assertEquals(Received("m9", "f1", 4_000, card, opened = true, dismissed = true), history.card("m9"))
        history.opened("m10", dismissed = true)
        assertEquals(cards[1], history.card("m10"))
    }

    @Test
    fun `forgetting a friend lets go of their cards and plays, both ways, and of nobody else's`() = runBlocking {
        val history = history(cards, plays)
        assertTrue(history.forget("f1"))
        assertEquals(listOf("m11"), history.cards(0, 10)!!.map { it.id })
        assertEquals(listOf(plays[0], plays[2]), history.plays(null, 0, 10))
    }

    @Test
    fun `a damaged row of the history reads leniently, and one without what it needs is dropped`() = runBlocking {
        val history = history()
        history.db.update("INSERT INTO huddle_cards (id, friend, sent, at, card) VALUES ('m1', 'f1', 0, 10, 'not json')")
        history.db.update("INSERT INTO huddle_cards (id, friend, sent, at, card) VALUES ('m2', '', 0, 10, ?)", Messages.cardJson(card).toString())
        history.db.update("INSERT INTO huddle_cards (id, friend, sent, at, card, opened, delivered) VALUES ('m3', 'f1', 1, 'soon', ?, 'x', 0)", Messages.cardJson(card).toString())
        history.db.update("INSERT INTO huddle_cards (id, friend, sent, at, card, opened, dismissed, delivered) VALUES ('m4', 'f1', 0, 20, ?, 'x', 2.0, 'y')", Messages.cardJson(card).toString())
        history.db.update("INSERT INTO friend_plays (friend, at, title, duration_ms, favourite) VALUES ('f1', 'soon', 'Brass Bell', 0, 0)")
        history.db.update("INSERT INTO friend_plays (friend, at, title, duration_ms, favourite) VALUES ('f1', 30, '', 0, 0)")
        history.db.update("INSERT INTO friend_plays (friend, at, title, artist, duration_ms, favourite) VALUES ('f1', 40, 'Brass Bell', 'Kit Calloway', -5, 'x')")
        assertEquals(listOf(Received("m4", "f1", 20, card, opened = false, dismissed = true)), history.cards(0, 10))
        assertEquals(listOf(FriendPlay("f1", 40, CardSong("Brass Bell", "Kit Calloway", null, 0))), history.plays("f1", 0, 10))
    }

    @Test
    fun `a new key is the passphrase's under its own salt, never the passphrase`() {
        val one = HuddleBackup.newKey("correct horse".toCharArray(), random, rounds = 1_000)
        val two = HuddleBackup.newKey("correct horse".toCharArray(), random, rounds = 1_000)
        assertFalse(one.salt == two.salt)
        assertFalse(one.key == two.key)
        assertEquals(1_000, one.rounds)
        assertFalse(one.key.contains("correct"))
    }

    @Test
    fun `a restore adds the backup's friends to what the phone has, once each, each friend's latest play, and keeps the key for the next backups`() {
        val key = BackupKey("s", 1_000, "k")
        val older = FriendPlay("f2", 4_000, lantern)
        val newer = FriendPlay("f1", 9_000, lantern)
        val phone = HuddleState(name = "Wren 2", friends = listOf(friend("f1")), inbox = listOf(Received("m1", "f1", 1, card)), plays = listOf(older, newer))
        val backup = full.copy(outbox = emptyList(), backupKey = null)
        val restored = phone.restored(backup, key)
        assertEquals("Wren 2", restored.name)
        assertEquals(listOf("f1", "f2"), restored.friends.map { it.id })
        // Changed on purpose: the backup's cards go to the history (Huddle.restore), not into huddle.json.
        assertEquals(listOf("m1"), restored.inbox.map { it.id })
        assertEquals(setOf(newer, full.plays.single()), restored.plays.toSet())
        assertEquals(full.invites, restored.invites)
        assertEquals(key, restored.backupKey)
        assertEquals("Wren", HuddleState().restored(backup, key).name)
    }

    @Test
    fun `a restore brings the backup's past friends back as past, and a friend who left this phone stays left`() {
        val key = BackupKey("s", 1_000, "k")
        // The backup was made while f1 was a friend, and after f3 left; on this phone f1 left since.
        val phone = HuddleState(name = "Wren", friends = listOf(friend("f2", "Rook")), past = listOf(PastFriend("f1", "Junco", 8_000)))
        val backup = HuddleState(name = "Wren", friends = listOf(friend("f1"), friend("f2", "Rook")), plays = listOf(FriendPlay("f1", 5_000, bell)), past = listOf(PastFriend("f3", "Kea", 7_000)))
        val restored = phone.restored(backup, key)
        assertEquals(listOf("f2"), restored.friends.map { it.id })
        assertTrue("nor their latest play, for now playing", restored.plays.isEmpty())
        assertEquals(listOf(PastFriend("f1", "Junco", 8_000), PastFriend("f3", "Kea", 7_000)), restored.past)
        assertEquals("once each", restored, restored.restored(backup, key))
    }

    @Test
    fun `a name a backup brings is cleaned as one from an invite is, and no friend is left out for it`() {
        val tall = "x" + "\n".repeat(1_000) + "x"
        val backup = HuddleState(
            name = tall,
            friends = listOf(friend("f1", tall).copy(rename = tall, taken = tall), friend("f2", "\n \u202e").copy(rename = "\n", taken = " ")),
            past = listOf(PastFriend("f3", tall, 7_000), PastFriend("f4", "\n", 7_000)),
            joins = listOf(join.copy(name = tall), join.copy(joinId = "j-none", name = " ")),
        )
        val restored = HuddleState().restored(backup, null)
        assertEquals("x x", restored.name)
        assertEquals(listOf(friend("f1", "x x").copy(rename = "x x", taken = "x x"), friend("f2", "?").copy(rename = null)), restored.friends)
        assertEquals(listOf(PastFriend("f3", "x x", 7_000), PastFriend("f4", "?", 7_000)), restored.past)
        assertEquals(listOf("x x", "?"), restored.joins.map { it.name })
        assertNull("asked for again", HuddleState().restored(HuddleState(name = "\n"), null).name)
        val long = "x".repeat(2_000)
        val cut = HuddleState().restored(HuddleState(friends = listOf(friend("f1", long).copy(taken = long)), past = listOf(PastFriend("f2", long, 7_000))), null)
        assertEquals("a stand-in has room for its number, up to 9999", listOf(40, 45, 45), listOf(cut.friends.single().name, cut.friends.single().taken, cut.past.single().name).map { it?.length })
        assertEquals("the phone's own stay", listOf(friend("f1", tall)), HuddleState(friends = listOf(friend("f1", tall))).restored(HuddleState(), null).friends)
    }

    @Test
    fun `every name KJB writes comes back letter for letter`() {
        val random = Random(7)
        val parts = listOf("x", "W", " ", "  ", "é", "وردة", "語", "🤘", "🤘🏽", "👩‍👩‍👧", "\n", "\u202e", "\u00a0", "\u2028", "'", "2")
        val typed = List(5_000) { List(random.nextInt(1, 45)) { parts.random(random) }.joinToString("") } + listOf("x".repeat(39) + "🤘", "x".repeat(39) + " x", "🤘".repeat(25), " x ")
        val names = typed.mapNotNull(Invites::cleanName)
        assertTrue("${names.size}", names.size > 4_500 && names.any { it.length == Invites.NAME_MAX })
        for (name in names) {
            // Whose name another friend has goes by "<name> 2" (Huddle's standIn), and may have left so.
            for (standIn in listOf("$name 2", "$name 1000")) {
                val backup = HuddleState(name = name, friends = listOf(friend("f1", name).copy(rename = name, taken = standIn)), past = listOf(PastFriend("f2", standIn, 7_000), PastFriend("f3", name, 7_000)), joins = listOf(join.copy(name = name)))
                assertEquals(backup, HuddleState().restored(backup, null))
            }
        }
    }

    private val join = PendingJoin("j-1", "data", "out", "in", "ok", "ik", "Rook")

    private fun assertThrows(block: () -> Unit) {
        try {
            block()
        } catch (_: SerializationException) {
            return
        } catch (_: IllegalArgumentException) {
            return
        }
        throw AssertionError("nothing thrown")
    }

    @Test
    fun `a backup keeps friends' wake-up addresses and levels, never this phone's own, and a song file's card without its key and token`() = runBlocking {
        val push = "cXk1:APA91b" + "Qx_7-z".repeat(25)
        val file = SongFile("audio-mp3:" + "a1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", "kjb-huddle.up.railway.app", 8_400_000, 9, 1_700_259_200_000, key = "k".repeat(43), token = "t".repeat(43))
        val state = full.copy(backupKey = null, friends = full.friends.map { it.copy(push = push, level = Messages.LEVEL) }, level = Messages.LEVEL, push = push.reversed())
        val received = Received("m20", "f1", 9_000, Card(CardKind.SONG, listOf(lantern), file = file))
        val sent = Sent("m21", "f2", 9_500, Card(CardKind.SONG, listOf(bell), file = file))
        val log = history(listOf(received, sent))
        assertEquals("the phone's own history keeps the file whole, to fetch it", received, log.card("m20"))
        val back = HuddleBackup.open(HuddleBackup.seal(state, log, random)!!, CharArray(0))!!
        assertEquals(state.friends, back.state.friends)
        assertNull("this phone's own address stays on this phone", back.state.push)
        assertEquals(Messages.LEVEL, back.state.level)
        val bare = file.copy(key = null, token = null)
        assertEquals(listOf(sent.copy(card = sent.card.copy(file = bare)), received.copy(card = received.card.copy(file = bare))), back.cards)
        // In huddle.json the phone's own address stays, to tell friends only when it changes.
        assertEquals(state, HuddleJson.decode(HuddleJson.encode(state)))
    }
}
