package app.lyrify.huddle

import androidx.test.core.app.ApplicationProvider
import app.lyrify.stats.OpenHelperSql
import app.lyrify.stats.PlaysDb
import app.lyrify.stats.PlaysSchema
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okio.Buffer
import okio.GzipSink
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.security.SecureRandom
import java.time.Instant
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

/** Past Camps in Huddle's part of a backup, brought back by [Huddle.restore] into plays.db on Android's SQLite. Made-up names only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class CampsRestoreTest {
    private val random = SecureRandom()
    private val json = Json { encodeDefaults = true }
    private val scope = CoroutineScope(Job())
    private val opened = ArrayList<PlaysDb>()

    @After
    fun close() {
        scope.cancel()
        opened.forEach(PlaysDb::close)
    }

    private val wren = Friend("f-wren", "Wren", "o-wren", "i-wren", "ok", "ik", "j-wren", addedAt = 1)
    private val state = HuddleState(name = "Kit", friends = listOf(wren), past = listOf(PastFriend("f-auk", "Auk", 5)))

    private fun recap(n: Int) = CampRecap(
        campId(n), T0 + n * HOUR, T0 + n * HOUR + 600_000, hosted = n % 2 == 0, host = wren.id, togetherMs = 500_000, inMs = 600_000, friends = mapOf(wren.id to 500_000L, "f-auk" to 1_000L), others = 1,
        sent = mapOf("🔥" to 2), received = mapOf("❤️" to 1), loved = mapOf("h-lantern" to 3), songs = listOf(RecapSong("h-lantern", lantern, T0 + n * HOUR, 201_000)),
        dedications = listOf(RecapDedication(wren.id, HuddleBackup.OWN, "h-lantern", "line one\nline \"two\" \\ \u0000 \u202e 🤘🏽", thanked = true)), otherDedications = 1,
        goodbyes = listOf(RecapGoodbye("f-auk", "rock")), joins = 2, breaks = 1, lost = 1, celebrations = 1, newHost = wren.id, closing = "goodnight",
    )

    private val odd = recap(98).let { it.copy(dedications = listOf(it.dedications.single().copy(note = "\r\n\t\u0001 {\"camp\":1} \u2028\u202e\ufeff عود 🤘🏽 \\n \\\\ end\n"))) }
    private val received = Received("m1", wren.id, T0, Card(CardKind.SONG, listOf(lantern), note = "for Kit"))
    private val sent = Sent("m2", wren.id, T0 + 1, Card(CardKind.SONG, listOf(lantern)))
    private val plays = listOf(FriendPlay(wren.id, T0 + 3, lantern, favourite = true), FriendPlay(wren.id, T0 + 2, lantern))
    private val photo = ByteArray(64) { (it * 7).toByte() }

    private fun camp(recap: CampRecap): String = """{"camp":${json.encodeToString(CampRecap.serializer(), recap)}}"""

    /** [recap]'s line with [change] made to its JSON. */
    private fun changed(recap: CampRecap, change: (JsonObject) -> Map<String, JsonElement>): String =
        """{"camp":${JsonObject(change(json.encodeToJsonElement(CampRecap.serializer(), recap).jsonObject))}}"""

    /** Huddle's part as a backup holds it: [state], then [lines]; locked with [passphrase], plain without one. */
    private fun part(lines: List<String>, passphrase: String? = null): String {
        val packed = Buffer().also { sink -> GzipSink(sink).buffer().use { out -> (listOf(HuddleJson.encode(state)) + lines).forEach { out.writeUtf8(it).writeByte('\n'.code) } } }.readByteArray()
        val key = passphrase?.let { HuddleBackup.newKey(it.toCharArray(), random, rounds = 1_000) } ?: return """{"format":2,"lines":"${HuddleCrypto.encode(packed)}"}"""
        val box = HuddleCrypto.seal(checkNotNull(HuddleCrypto.decode(key.key)), packed, "KJB Huddle 2 backup".encodeToByteArray(), random)
        return """{"format":2,"kdf":"pbkdf2-sha256","rounds":1000,"salt":"${key.salt}","box":"${HuddleCrypto.encode(box)}"}"""
    }

    private inner class Phone {
        val db = PlaysDb(ApplicationProvider.getApplicationContext(), name = null).also(opened::add)
        val log = SqlHuddleLog(OpenHelperSql(db), Dispatchers.Unconfined)
        val storage = MemoryHuddle()
        private val server = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(HuddleServer::class.java)) { _, method, _ -> error("the server was asked: ${method.name}") } as HuddleServer
        val photos = tempPhotos()
        private val huddle = Huddle(storage, server, "huddle.invalid", listOf("huddle.invalid"), { T0 + 1_000 * HOUR }, random, scope, log, photos = photos, opens = { true })

        suspend fun back(part: String, passphrase: String = ""): BroughtBack? = huddle.restore(part, passphrase.toCharArray())

        suspend fun restore(part: String, passphrase: String = ""): Int? = back(part, passphrase)?.friends

        suspend fun camps(): List<CampRecap> = campRecapsOf(checkNotNull(log.campHistorySince(0)))

        /** The Camps with a recap here, one that can't be read too. */
        fun rows(): List<String> = db.readableDatabase.rawQuery("SELECT camp_id FROM camp_recaps ORDER BY camp_id", null).use { found -> buildList { while (found.moveToNext()) add(found.getString(0)) } }
    }

    private fun bytes(recap: CampRecap): Int = json.encodeToString(CampRecap.serializer(), recap).encodeToByteArray().size

    /** A Camp of [CampRecap.BYTES_MAX] bytes to the byte: songs of two-byte letters, just past it, then as many letters of one byte as it is past. */
    private fun fullBytes(campId: String): CampRecap {
        fun of(songs: Int, past: Int) = CampRecap(
            campId, T0, T0, hosted = false,
            songs = List(songs) { i -> (past - i * 200).coerceIn(0, 200).let { RecapSong("h", CardSong("x".repeat(it) + "é".repeat(200 - it), "é".repeat(200), "é".repeat(200), 1), 1, 1) } },
        )
        val songs = (1..CampRecap.LIST_MAX).first { bytes(of(it, 0)) >= CampRecap.BYTES_MAX }
        return of(songs, bytes(of(songs, 0)) - CampRecap.BYTES_MAX).also { assertEquals(CampRecap.BYTES_MAX, bytes(it)) }
    }

    @Test
    fun `past Camps come back from a plain part and from a locked one, with the friends`() = runBlocking {
        val camps = (1..100).map(::recap)
        val plain = Phone()
        assertEquals(1, plain.restore(part(camps.map(::camp))))
        assertEquals(camps, plain.camps())
        val locked = Phone()
        assertEquals(1, locked.restore(part(camps.map(::camp), PASSPHRASE), PASSPHRASE))
        assertEquals(camps, locked.camps())
        assertEquals(listOf("Wren"), locked.storage.now.friends.map { it.name })
    }

    /**
     * Huddle's part as it is kept in src/test/resources/camps-in-a-backup, plain and locked with [PASSPHRASE]: a friend with a
     * photo, a card each way, two plays and a hundred Camps, the 98th with a note of odd characters and line breaks, the 99th
     * with every optional field missing and the 100th with a field no version knows. 4.6.0 and 4.7.0 opened these two files
     * with their own code on 27 December 2026: everything but the Camps came back. So they are never written again.
     */
    @Test
    fun `the part kept in the repository comes back whole, plain and locked`() = runBlocking {
        val camps = (1..97).map(::recap) + odd + CampRecap(campId(99), T0 + 99 * HOUR, T0 + 99 * HOUR + 5, hosted = true) + recap(100)
        for ((file, passphrase) in mapOf("plain" to "", "locked" to PASSPHRASE)) {
            val phone = Phone()
            assertEquals(file, BroughtBack(1), phone.back(checkNotNull(javaClass.getResource("/camps-in-a-backup/$file.json")).readText(), passphrase))
            assertEquals(file, camps, phone.camps())
            assertEquals(file, listOf(sent, received), phone.log.cards(0, 10))
            assertEquals(file, plays, phone.log.plays(null, 0, 10))
            assertEquals(file, state.copy(backupKey = phone.storage.now.backupKey), phone.storage.now)
            assertEquals(file, file == "locked", phone.storage.now.backupKey != null)
            assertEquals(file, listOf(photo.toList()), phone.photos.load().map { (id, kept) -> kept.jpeg.toList().also { assertEquals(wren.id, id) } })
        }
    }

    @Test
    fun `restored twice, each Camp is there once`() = runBlocking {
        val phone = Phone()
        repeat(2) { assertEquals(1, phone.restore(part(listOf(camp(recap(1)), camp(recap(2)))))) }
        assertEquals(listOf(recap(1), recap(2)), phone.camps())
    }

    @Test
    fun `another passphrase brings nothing back`() = runBlocking {
        val phone = Phone()
        assertNull(phone.restore(part(listOf(camp(recap(1))), PASSPHRASE), "high tide at noon"))
        assertEquals(emptyList<CampRecap>(), phone.camps())
        assertEquals(HuddleState(), phone.storage.now)
    }

    @Test
    fun `the phone's own Camps stay as they are, a Camp on both the phone's`() = runBlocking {
        val phone = Phone()
        val own = recap(1).copy(joins = 9)
        phone.log.keepCamp(CampVisit(recap(3).campId, T0, hosted = false, endedAt = T0 + 60_000, lastSeen = T0 + 60_000))
        assertTrue(phone.log.foldCamps(emptySet()))
        phone.db.writableDatabase.execSQL(PlaysSchema.CAMP_RECAP, campRecapArgs(own))
        val before = phone.camps()

        assertEquals(1, phone.restore(part(listOf(camp(recap(1)), camp(recap(2))))))
        assertEquals((before + recap(2)).sortedBy { it.startedAt }, phone.camps())
    }

    @Test
    fun `a Camp whose rows this phone hasn't folded yet isn't added to itself`() = runBlocking {
        val phone = Phone()
        val visit = CampVisit(campId(1), T0, hosted = false, endedAt = T0 + 60_000, lastSeen = T0 + 60_000, togetherMs = 60_000, inMs = 60_000, host = wren.id, friends = mapOf(wren.id to 60_000L))
        assertTrue(phone.log.keepCamp(visit))
        assertTrue(phone.log.keepCampSong(KeptCampSong(campId(1), T0, "h-lantern", lantern)))
        val before = phone.camps()

        assertEquals(1, phone.restore(part(before.map(::camp))))
        assertTrue(phone.log.foldCamps(emptySet()))
        assertEquals(before, phone.camps())
    }

    @Test
    fun `a Camp this phone has any one row of, not folded yet, stays the phone's own`() = runBlocking {
        val rows = mapOf(
            "camp_visits" to "(camp_id, started_at, last_seen) VALUES ('${campId(1)}', 7, 8)",
            "camp_friends" to "(camp_id, friend) VALUES ('${campId(1)}', 'f-wren')",
            "camp_reactions" to "(id, camp_id, at, emoji, sent) VALUES ('r-1', '${campId(1)}', 7, '🔥', 1)",
            "camp_songs" to "(camp_id, at, hash, title) VALUES ('${campId(1)}', 7, 'h-lantern', 'Lantern')",
            "camp_moments" to "(camp_id, at, kind) VALUES ('${campId(1)}', 7, 'joined')",
        )
        for ((table, row) in rows) {
            val phone = Phone()
            phone.db.writableDatabase.execSQL("INSERT INTO $table $row")
            assertEquals(table, 1, phone.restore(part(listOf(camp(recap(1)), camp(recap(2))))))
            assertEquals(table, listOf(campId(2)), phone.rows())
        }
    }

    @Test
    fun `KJB stopped between the Camps and the friends brings the rest at the next restore`() = runBlocking {
        val phone = Phone()
        phone.storage.writable = false
        assertNull(phone.restore(part(listOf(camp(recap(1))))))
        phone.storage.writable = true
        assertEquals(1, phone.restore(part(listOf(camp(recap(1))))))
        assertEquals(listOf(recap(1)), phone.camps())
        assertEquals(listOf("Wren"), phone.storage.now.friends.map { it.name })
    }

    @Test
    fun `when a Camp can't be written, the cards and plays before it aren't kept either`() = runBlocking {
        val phone = Phone()
        phone.db.writableDatabase.execSQL("DROP TABLE camp_recaps")
        val section = part(
            listOf("""{"received":${json.encodeToString(Received.serializer(), received)}}""", """{"play":${json.encodeToString(FriendPlay.serializer(), plays.first())}}""", camp(recap(1))),
        )
        assertNull(phone.restore(section))
        assertEquals(emptyList<KeptCard>(), phone.log.cards(0, 10))
        assertEquals(emptyList<FriendPlay>(), phone.log.plays(null, 0, 10))
        assertEquals(HuddleState(), phone.storage.now)
        val whole = Phone()
        assertEquals(1, whole.restore(section))
        assertEquals(listOf(received) to plays.take(1), whole.log.cards(0, 10) to whole.log.plays(null, 0, 10))
    }

    @Test
    fun `a Camp's row this phone can't read stays, and the others come back`() = runBlocking {
        val phone = Phone()
        phone.db.writableDatabase.execSQL("INSERT INTO camp_recaps (camp_id, started_at, ended_at, hosted, recap) VALUES ('${campId(1)}', 7, 8, 0, 'not a recap')")
        assertEquals(1, phone.restore(part(listOf(camp(recap(1)), camp(recap(2))))))
        assertEquals(listOf(recap(2)), phone.camps())
        assertEquals(listOf("not a recap"), phone.db.readableDatabase.rawQuery("SELECT recap FROM camp_recaps WHERE camp_id = ?", arrayOf(campId(1))).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } })
    }

    @Test
    fun `a Camp with every optional field missing and one with a field no version knows read back`() = runBlocking {
        val phone = Phone()
        val short = """{"camp":{"campId":"${campId(1)}","startedAt":$T0,"endedAt":${T0 + 5},"hosted":true}}"""
        assertEquals(1, phone.restore(part(listOf(short, changed(recap(2)) { it + ("mood" to JsonPrimitive("loud")) }))))
        assertEquals(listOf(CampRecap(campId(1), T0, T0 + 5, hosted = true), recap(2)), phone.camps())
    }

    @Test
    fun `a line that is no Camp ended is left out alone`() = runBlocking {
        val bad = listOf(
            "not JSON", """{"camp":7}""", """{"camp":{}}""", camp(recap(3).copy(endedAt = null)), camp(recap(3).copy(campId = "")),
            changed(recap(3)) { it - "campId" }, changed(recap(3)) { it + ("joins" to JsonPrimitive("many")) }, changed(recap(3)) { it + ("joins" to JsonPrimitive(99_999_999_999)) },
        )
        for (line in bad) {
            val phone = Phone()
            assertEquals(line, 1, phone.restore(part(listOf(camp(recap(1)), line, camp(recap(2))))))
            assertEquals(line, listOf(recap(1), recap(2)), phone.camps())
        }
    }

    @Test
    fun `a Camp with a text longer than KJB keeps, or too large in all, is left out alone`() = runBlocking {
        val long = "x".repeat(Messages.TEXT_MAX + 1)
        val base = recap(3)
        val song = base.songs.single()
        val dedication = base.dedications.single()
        val past = mapOf(
            "id" to base.copy(campId = long),
            "host" to base.copy(host = long),
            "friend's id" to base.copy(friends = mapOf(long to 1)),
            "sent emoji" to base.copy(sent = mapOf(long to 1)),
            "received emoji" to base.copy(received = mapOf(long to 1)),
            "song's hash" to base.copy(songs = listOf(song.copy(hash = long))),
            "song's title" to base.copy(songs = listOf(song.copy(song = lantern.copy(title = long)))),
            "song's artist" to base.copy(songs = listOf(song.copy(song = lantern.copy(artist = long)))),
            "song's album" to base.copy(songs = listOf(song.copy(song = lantern.copy(album = long)))),
            "dedication from" to base.copy(dedications = listOf(dedication.copy(from = long))),
            "dedication to" to base.copy(dedications = listOf(dedication.copy(to = long))),
            "dedication hash" to base.copy(dedications = listOf(dedication.copy(hash = long))),
            "dedication note" to base.copy(dedications = listOf(dedication.copy(note = "x".repeat(Messages.CAMP_NOTE_MAX + 1)))),
            "goodbye's friend" to base.copy(goodbyes = listOf(RecapGoodbye(long, "rock"))),
            "goodbye" to base.copy(goodbyes = listOf(RecapGoodbye("f-auk", long))),
            "new host" to base.copy(newHost = long),
            "closing line" to base.copy(closing = long),
            "bytes with no song" to base.copy(sent = (1..CampRecap.LIST_MAX).associate { "$it ".padEnd(Messages.TEXT_MAX, '\u0001') to 1 }),
        )
        for ((what, camp) in past) {
            val phone = Phone()
            assertEquals(what, 1, phone.restore(part(listOf(camp(recap(1)), camp(camp), camp(recap(2))))))
            assertEquals(what, listOf(recap(1), recap(2)), phone.camps())
        }
    }

    /** [camp] with its first [songs] songs, and of the loved ones those among them. */
    private fun cut(camp: CampRecap, songs: Int): CampRecap =
        camp.songs.take(songs).let { kept -> camp.copy(songs = kept, loved = camp.loved.filterKeys { hash -> kept.any { it.hash == hash } }) }

    /** [camp] with [letters] more bytes in its goodbyes, up to 2,000. */
    private fun padded(camp: CampRecap, letters: Int): CampRecap =
        camp.copy(goodbyes = List(10) { RecapGoodbye("f-auk", "x".repeat((letters - it * Messages.TEXT_MAX).coerceIn(0, Messages.TEXT_MAX))) })

    @Test(timeout = 120_000)
    fun `Camps of 1,000 songs with long names in letters of two bytes come back with as many of their first songs as fit, and the most loved of those`() = runBlocking {
        val long = "ش".repeat(Messages.TEXT_MAX)
        val songs = List(CampRecap.LIST_MAX) { RecapSong("h-$it", CardSong(long, long, long, 200_000), T0 + it * 200_000L, 200_000) }
        val camps = List(40) { recap(it).copy(songs = songs, loved = mapOf("h-999" to 9, "h-0" to 2, "h-1" to 5)) }
        val phone = Phone()
        assertEquals(BroughtBack(1, campsLeftOut = 24), phone.back(part(camps.map(::camp))))
        val back = phone.camps()
        assertEquals(HuddleBackup.CAMPS_BYTES / CampRecap.BYTES_MAX, back.size)
        val fit = back.last().songs.size
        assertTrue("$fit", fit in 1 until CampRecap.LIST_MAX)
        assertTrue(bytes(cut(camps.last(), fit)) <= CampRecap.BYTES_MAX && bytes(cut(camps.last(), fit + 1)) > CampRecap.BYTES_MAX)
        assertEquals(mapOf("h-0" to 2, "h-1" to 5), back.last().loved)
        assertEquals(camps.takeLast(back.size).map { cut(it, fit) }, back)
    }

    @Test(timeout = 120_000)
    fun `a Camp's songs fill what it may hold to the byte, and it's left out only when it doesn't fit without them`() = runBlocking {
        suspend fun back(camp: CampRecap) = Phone().let { phone -> phone.restore(part(listOf(camp(camp)))).let { phone.camps() } }
        val name = "é語\"\n🤘 ".padEnd(Messages.TEXT_MAX, 'ش')
        // Every third song is one played before, some of them loved.
        val songs = List(CampRecap.LIST_MAX) { RecapSong("h \"é\" ${it - it % 3}", CardSong(name, name, name.takeIf { _ -> it % 2 == 0 }, 200_000), T0 + it, 200_000) }
        val many = padded(recap(3).copy(songs = songs, loved = songs.filterIndexed { i, _ -> i % 5 == 0 }.associate { it.hash to 12 }), 0)
        val fit = (1..songs.size).first { bytes(cut(many, it)) > CampRecap.BYTES_MAX } - 1
        val room = CampRecap.BYTES_MAX - bytes(cut(many, fit))
        assertEquals(CampRecap.BYTES_MAX, bytes(cut(padded(many, room), fit)))
        assertEquals(listOf(cut(padded(many, room), fit)), back(padded(many, room)))
        assertEquals(listOf(cut(padded(many, room + 1), fit - 1)), back(padded(many, room + 1)))

        fun reactions(n: Int) = padded(many.copy(sent = (100 until 100 + n).associate { "$it ".padEnd(Messages.TEXT_MAX, '\u0001') to 1 }), 0)
        val most = reactions((1..900).last { bytes(cut(reactions(it), 0)) <= CampRecap.BYTES_MAX })
        val left = CampRecap.BYTES_MAX - bytes(cut(most, 0))
        assertEquals(listOf(cut(padded(most, left), 0)), back(padded(most, left)))
        assertEquals(emptyList<CampRecap>(), back(padded(most, left + 1)))
    }

    @Test(timeout = 120_000)
    fun `a Camp comes back however the clock was set during it`() = runTest(timeout = 120.seconds) {
        for ((what, set) in mapOf("not at all" to 0L, "back a day" to -24 * HOUR, "on two years" to 2 * CampRecap.MS_MAX)) {
            val own = Phone()
            var ahead = 0L
            val views = MutableStateFlow(CampView())
            watchCamp(views, emptyFlow(), MutableStateFlow(state), own.log, backgroundScope, resumeGapMs = null, gapCheck = {}) { T0 + testScheduler.currentTime + ahead }
            runCurrent()
            val start = T0 + testScheduler.currentTime
            // A song whose length its host doesn't know.
            views.value = CampView(CampPhase.LISTENING, campId(1), hostId = wren.id, hostName = wren.name, state = Message.CampState("s1", 0, campId(1), 1, 0, 0, true, lantern.copy(durationMs = 0), "h-lantern"))
            advanceTimeBy(90_000)
            ahead = set
            advanceTimeBy(60_000)
            views.value = CampView(CampPhase.ENDED, campId(1))
            runCurrent()

            val camp = own.camps().single()
            assertEquals(what, start to start + 150_000 + set, camp.startedAt to camp.endedAt)
            val phone = Phone()
            assertEquals(what, 1, phone.restore(part(listOf(camp(camp)))))
            val most = CampRecap.MS_MAX
            assertEquals(what, listOf(if (set > 0) camp.copy(togetherMs = most, inMs = most, friends = mapOf(wren.id to most), songs = listOf(camp.songs.single().copy(heardMs = most))) else camp), phone.camps())
        }
    }

    @Test
    fun `a time, a count or a list past what KJB shows of a Camp is brought inside, and the Camp comes back`() = runBlocking {
        val base = recap(3)
        val song = base.songs.single()
        val dedication = base.dedications.single()
        val list = CampRecap.LIST_MAX
        val many = 1..list + 1
        val count = CampRecap.COUNT_MAX
        val ms = CampRecap.MS_MAX
        val last = CampRecap.TIME_MAX
        fun songs(n: Int) = (1..n).map { song.copy(at = song.at + it) }
        fun other(n: Int) = songs(n).mapIndexed { i, it -> it.copy(hash = "h-${i + 1}") }
        val two = listOf(song, song.copy(hash = "h-bell"))
        fun dedications(n: Int) = (1..n).map { dedication.copy(note = "$it") }
        fun goodbyes(n: Int) = (1..n).map { RecapGoodbye("f-$it", "rock") }
        val past = mapOf(
            "start before 1970" to (base.copy(startedAt = -1) to base.copy(startedAt = 0)),
            "start past the last day" to (base.copy(startedAt = last + 1) to base.copy(startedAt = last)),
            "end before 1970" to (base.copy(endedAt = -1) to base.copy(endedAt = 0)),
            "end past the last day" to (base.copy(endedAt = last + 1) to base.copy(endedAt = last)),
            "time together below 0" to (base.copy(togetherMs = -1) to base.copy(togetherMs = 0)),
            "time together" to (base.copy(togetherMs = ms + 1) to base.copy(togetherMs = ms)),
            "length below 0" to (base.copy(inMs = -1) to base.copy(inMs = 0)),
            "length" to (base.copy(inMs = ms + 1) to base.copy(inMs = ms)),
            "friend's time below 0" to (base.copy(friends = mapOf(wren.id to -1, "f-auk" to 5)) to base.copy(friends = mapOf(wren.id to 0, "f-auk" to 5))),
            "friend's time" to (base.copy(friends = mapOf(wren.id to ms + 1, "f-auk" to 5)) to base.copy(friends = mapOf(wren.id to ms, "f-auk" to 5))),
            "friends" to (base.copy(friends = many.associate { "f-$it" to 1L }) to base.copy(friends = (1..list).associate { "f-$it" to 1L })),
            "others below 0" to (base.copy(others = -1) to base.copy(others = 0)),
            "others" to (base.copy(others = count + 1) to base.copy(others = count)),
            "sent below 0" to (base.copy(sent = mapOf("🔥" to -1, "🤘" to 5)) to base.copy(sent = mapOf("🔥" to 0, "🤘" to 5))),
            "sent" to (base.copy(sent = mapOf("🔥" to 7, "🤘" to Int.MAX_VALUE, "🥁" to 5)) to base.copy(sent = mapOf("🔥" to 7, "🤘" to count - 7, "🥁" to 0))),
            "sent emojis" to (base.copy(sent = many.associate { "$it" to 1 }) to base.copy(sent = (1..list).associate { "$it" to 1 })),
            "received below 0" to (base.copy(received = mapOf("🔥" to -1, "🤘" to 5)) to base.copy(received = mapOf("🔥" to 0, "🤘" to 5))),
            "received" to (base.copy(received = mapOf("🔥" to 7, "🤘" to Int.MAX_VALUE, "🥁" to 5)) to base.copy(received = mapOf("🔥" to 7, "🤘" to count - 7, "🥁" to 0))),
            "received emojis" to (base.copy(received = many.associate { "$it" to 1 }) to base.copy(received = (1..list).associate { "$it" to 1 })),
            "loved below 0" to (base.copy(loved = mapOf("h-lantern" to -1)) to base.copy(loved = mapOf("h-lantern" to 0))),
            "loved" to (base.copy(loved = mapOf("h-lantern" to count + 1, "h-bell" to 5), songs = two) to base.copy(loved = mapOf("h-lantern" to count, "h-bell" to 5), songs = two)),
            "loved songs it doesn't have" to (base.copy(loved = many.associate { "$it".padStart(Messages.TEXT_MAX + 1) to 9 } + base.loved) to base),
            "loved songs past those kept" to (base.copy(loved = mapOf("h-${list + 1}" to 9, "h-1" to 2), songs = other(list + 1)) to base.copy(loved = mapOf("h-1" to 2), songs = other(list))),
            "song's length below 0" to (base.copy(songs = listOf(song.copy(song = lantern.copy(durationMs = -1)))) to base.copy(songs = listOf(song.copy(song = lantern.copy(durationMs = 0))))),
            "song's length" to (base.copy(songs = listOf(song.copy(song = lantern.copy(durationMs = ms + 1)))) to base.copy(songs = listOf(song.copy(song = lantern.copy(durationMs = ms))))),
            "song's time below 0" to (base.copy(songs = listOf(song.copy(at = -1))) to base.copy(songs = listOf(song.copy(at = 0)))),
            "song's time" to (base.copy(songs = listOf(song.copy(at = last + 1))) to base.copy(songs = listOf(song.copy(at = last)))),
            "song's time heard below 0" to (base.copy(songs = listOf(song.copy(heardMs = -1))) to base.copy(songs = listOf(song.copy(heardMs = 0)))),
            "song's time heard" to (base.copy(songs = listOf(song.copy(heardMs = ms + 1))) to base.copy(songs = listOf(song.copy(heardMs = ms)))),
            "songs" to (base.copy(songs = songs(list + 1)) to base.copy(songs = songs(list))),
            "dedications" to (base.copy(dedications = dedications(list + 1)) to base.copy(dedications = dedications(list))),
            "other dedications below 0" to (base.copy(otherDedications = -1) to base.copy(otherDedications = 0)),
            "other dedications" to (base.copy(otherDedications = count + 1) to base.copy(otherDedications = count)),
            "goodbyes" to (base.copy(goodbyes = goodbyes(list + 1)) to base.copy(goodbyes = goodbyes(list))),
            "joins below 0" to (base.copy(joins = -1) to base.copy(joins = 0)), "joins" to (base.copy(joins = count + 1) to base.copy(joins = count)),
            "breaks below 0" to (base.copy(breaks = -1) to base.copy(breaks = 0)), "breaks" to (base.copy(breaks = count + 1) to base.copy(breaks = count)),
            "lost below 0" to (base.copy(lost = -1) to base.copy(lost = 0)), "lost" to (base.copy(lost = count + 1) to base.copy(lost = count)),
            "celebrations below 0" to (base.copy(celebrations = -1) to base.copy(celebrations = 0)), "celebrations" to (base.copy(celebrations = count + 1) to base.copy(celebrations = count)),
        )
        for ((what, camps) in past) {
            val phone = Phone()
            assertEquals(what, 1, phone.restore(part(listOf(camp(camps.first)))))
            assertEquals(what, listOf(camps.second), phone.camps())
        }
    }

    @Test
    fun `half an emoji in any text of a Camp leaves that Camp out alone, a whole one comes back`() = runBlocking {
        val base = recap(3)
        val song = base.songs.single()
        val dedication = base.dedications.single()
        val texts = mapOf(
            "id" to base.copy(campId = HALF), "host" to base.copy(host = HALF), "friend's id" to base.copy(friends = mapOf(HALF to 1)),
            "sent emoji" to base.copy(sent = mapOf(HALF to 1)), "received emoji" to base.copy(received = mapOf(HALF to 1)),
            "song's hash" to base.copy(songs = listOf(song.copy(hash = HALF)), loved = mapOf(HALF to 3)), "song's title" to base.copy(songs = listOf(song.copy(song = lantern.copy(title = HALF)))),
            "song's artist" to base.copy(songs = listOf(song.copy(song = lantern.copy(artist = HALF)))), "song's album" to base.copy(songs = listOf(song.copy(song = lantern.copy(album = HALF)))),
            "dedication from" to base.copy(dedications = listOf(dedication.copy(from = HALF))), "dedication to" to base.copy(dedications = listOf(dedication.copy(to = HALF))),
            "dedication hash" to base.copy(dedications = listOf(dedication.copy(hash = HALF))), "dedication note" to base.copy(dedications = listOf(dedication.copy(note = HALF))),
            "goodbye's friend" to base.copy(goodbyes = listOf(RecapGoodbye(HALF, "rock"))), "goodbye" to base.copy(goodbyes = listOf(RecapGoodbye("f-auk", HALF))),
            "new host" to base.copy(newHost = HALF), "closing line" to base.copy(closing = HALF),
        )
        for ((what, camp) in texts) {
            for (half in listOf("\\ud83e", "a\\udd18", "\\udd18\\ud83e")) {
                val phone = Phone()
                assertEquals("$what $half", 1, phone.restore(part(listOf(camp(recap(1)), camp(camp).replace(HALF, half), camp(recap(2))))))
                assertEquals("$what $half", listOf(campId(1), campId(2)), phone.rows())
            }
            val phone = Phone()
            assertEquals(what, 1, phone.restore(part(listOf(camp(camp).replace(HALF, "a\\ud83e\\udd18")))))
            assertEquals(what, listOf(json.decodeFromString(CampRecap.serializer(), json.encodeToString(CampRecap.serializer(), camp).replace(HALF, "a🤘"))), phone.camps())
        }
        val phone = Phone()
        assertEquals(1, phone.restore(part(listOf(camp(base.copy(loved = base.loved + (HALF to 9))).replace(HALF, "\\ud83e")))))
        assertEquals("loved, no song of the Camp", listOf(base), phone.camps())
    }

    @Test
    fun `a Camp at every one of those limits comes back as it is`() = runBlocking {
        val phone = Phone()
        assertEquals(1, phone.restore(part(listOf(camp(fullCamp(campId(1)))))))
        assertEquals(listOf(fullCamp(campId(1))), phone.camps())
        assertEquals("a day before the year 10000, which has begun nowhere then", "9999-12-30T23:59:59.999Z", Instant.ofEpochMilli(CampRecap.TIME_MAX).toString())
    }

    @Test(timeout = 120_000)
    fun `the newest 5,000 Camps of a backup come back, and the newest 16 MB of them, in any order, the rest counted`() = runBlocking {
        fun small(n: Int) = CampRecap("c-$n", T0 - n, T0 - n, hosted = false)
        val most = HuddleBackup.CAMPS_MAX
        val lines = (1..most + 2).map { camp(small(it)) }
        for ((order, given) in mapOf("newest first" to lines, "oldest first" to lines.reversed(), "no order, some twice" to (lines + lines.take(9)).shuffled(Random(7)))) {
            val phone = Phone()
            assertEquals(order, BroughtBack(1, campsLeftOut = 2), phone.back(part(given)))
            assertEquals(order, (most downTo 1).map { "c-$it" }, phone.camps().map { it.campId })
        }

        fun large(n: Int) = fullCamp("c-$n").copy(startedAt = T0 - n)
        val room = HuddleBackup.CAMPS_BYTES / bytes(large(10))
        assertTrue("$room", room in 16..80)
        for ((order, given) in mapOf("newest first" to (10..99), "oldest first" to (99 downTo 10))) {
            val phone = Phone()
            // The small one is older than all of them: no older Camp takes the room of a newer one.
            assertEquals(order, BroughtBack(1, campsLeftOut = 91 - room), phone.back(part(listOf(camp(small(200))) + given.map { camp(large(it)) })))
            assertEquals(order, (10 + room - 1 downTo 10).map { "c-$it" }, phone.camps().map { it.campId })
        }
    }

    @Test(timeout = 120_000)
    fun `at both limits every Camp comes back, and none is counted`() = runBlocking {
        val full = Phone()
        val one = fullBytes(campId(0))
        val sixteen = List(HuddleBackup.CAMPS_BYTES / CampRecap.BYTES_MAX) { one.copy(campId = campId(it)) }
        assertEquals(BroughtBack(1), full.back(part(sixteen.map(::camp))))
        assertEquals(sixteen, full.camps())
        val phone = Phone()
        assertEquals(BroughtBack(1), phone.back(part((1..HuddleBackup.CAMPS_MAX).map { camp(CampRecap("c-$it", T0 - it, T0 - it, hosted = false)) })))
        assertEquals(HuddleBackup.CAMPS_MAX, phone.camps().size)
    }

    private companion object {
        const val PASSPHRASE = "low tide at noon"

        /** Stands in a Camp for what its JSON gets in its place. */
        const val HALF = "half an emoji"

        const val T0 = 1_790_000_000_000L
        const val HOUR = 3_600_000L

        /** A Camp's id as KJB makes it: 22 characters of base64url. */
        fun campId(n: Int): String = "Y2FtcC1vbmUtMTIzNDU" + n.toString().padStart(3, '0')
    }
}
