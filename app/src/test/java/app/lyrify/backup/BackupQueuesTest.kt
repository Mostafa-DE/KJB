package app.lyrify.backup

import app.lyrify.backup.BackupFixtures.bell
import app.lyrify.backup.BackupFixtures.contents
import app.lyrify.backup.BackupFixtures.entries
import app.lyrify.backup.BackupFixtures.lantern
import app.lyrify.backup.BackupFixtures.snapshot
import app.lyrify.backup.BackupFixtures.water
import app.lyrify.backup.BackupFixtures.zip
import app.lyrify.huddle.HuddleBackup
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.JdbcHuddleLog
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.player.pickedSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

/** The queues in a backup, as [BackupBundle.write] puts them there. */
class BackupQueuesTest {
    private val random = SecureRandom()

    /** Huddle's part as the phone makes it, with a key of its own or none. */
    private fun part(withKey: Boolean): String = JdbcHuddleLog().use { history ->
        val key = if (withKey) HuddleBackup.newKey("0123456789".toCharArray(), random, rounds = 1_000) else null
        checkNotNull(runBlocking { HuddleBackup.seal(HuddleState(name = "Juniper", backupKey = key), history, random) })
    }

    private fun queue(n: Long, source: QueueSource, name: String? = null, songs: List<Song> = listOf(lantern, bell)) =
        Queue("q$n", source, songs.mapIndexed { i, song -> QueueItem(n * 10 + i, SongRef(song.path), i) }, index = songs.lastIndex, positionMs = 30_000 + n, name = name, updatedAt = 100 + n, startedAt = 50 + n)

    private val camp = queue(1, QueueSource(SourceKind.CAMP, CAMP_ID, "Wren"))
    private val campOnOwn = queue(2, QueueSource(SourceKind.PICKED, "$CAMP_ID#q2", "Wren"), "Wren's Camp · 21:30", listOf(water))
    private val card = queue(3, QueueSource(SourceKind.HUDDLE, CARD_ID, "Auk"), songs = listOf(bell, water))
    private val plays = queue(4, QueueSource(SourceKind.HUDDLE, "friend:$FRIEND_ID", "Rook"), songs = listOf(water, bell))
    private val cards = queue(5, QueueSource(SourceKind.HUDDLE, "picked", "Auk"), songs = listOf(bell))
    private val sunday = queue(6, QueueSource(SourceKind.PICKED, "$CAMP_ID#q2#q6", "Wren"), "Sunday songs", listOf(lantern))
    private val album = queue(7, QueueSource(SourceKind.ALBUM, "album:Harbour Glass", "Harbour Glass"), songs = listOf(lantern, bell, water))
    private val mood = queue(8, QueueSource(SourceKind.PICKED, "mood", "Keep this mood"), "Slow ones", listOf(water, lantern))
    private val night = queue(9, QueueSource(SourceKind.CAMP, CARD_ID, ""), "Night songs", listOf(bell))
    private val older = queue(10, QueueSource(SourceKind.PICKED, "friend:$FRIEND_ID", "Rook"), "rook's songs", listOf(lantern, water))
    private val oldest = queue(12, QueueSource(SourceKind.PICKED, "$FRIEND_ID:1799989200000", "Rook"), "Rook's evening", listOf(bell, lantern, water))
    private val called = queue(13, QueueSource(SourceKind.PICKED, "picked#q13", ""), "From Rook · 21:30", listOf(bell, lantern))

    /** Shuffled, with a song to play next, Smart shuffle and a mood on. */
    private val mixed = queue(11, QueueSource(SourceKind.HUDDLE, CARD_ID, "Auk"), songs = listOf(water, bell, lantern)).let { queue ->
        val (first, second, third) = queue.items
        queue.copy(items = listOf(first, second.copy(playNext = true), third.copy(suggested = Suggested.MOOD)), index = 0, unshuffled = queue.items.map { it.uid }.reversed(), smart = true, mood = water.path)
    }

    /** The Camp's queue playing, Sunday's, the mood and the mixed one saved, that one pinned, the rest in Recent. */
    private val book = QueueBook(
        queues = listOf(camp, campOnOwn, card, plays, cards, sunday, album, mood, night, older, mixed, oldest, called),
        currentId = "q1",
        recent = listOf("q2", "q3", "q4", "q5", "q7", "q9", "q10", "q12", "q13"),
        saved = listOf("q6", "q8", "q11"),
        nextId = 14,
        nextUid = 200,
        pinned = listOf("q11"),
    )

    private fun picked(queue: Queue, name: String? = null) = queue.copy(source = QueueSource(SourceKind.PICKED, "picked#${queue.id}", ""), name = name)

    /** Every queue where it was, at its song and second. */
    private val written = book.copy(queues = listOf(picked(camp), picked(campOnOwn), picked(card), picked(plays), picked(cards), picked(sunday, "Sunday songs"), album, mood, picked(night, "Night songs"), picked(older), picked(mixed), picked(oldest), picked(called)))

    private fun assertWritten(huddle: String?) {
        val bytes = zip(snapshot.copy(queues = book, huddle = huddle, labels = listOf("Rook", "From Rook", "Rook's Camp")))
        val open = entries(bytes).filterNot { it.first == BackupBundle.HUDDLE }
        assertTrue("the queues are in it", open.any { (_, text) -> "Sunday songs" in text })
        assertEquals(
            "the sections",
            emptyList<Pair<String, String>>(),
            open.flatMap { (file, text) -> listOf("Wren", "Auk", "Rook", CAMP_ID, CARD_ID, FRIEND_ID).filter { it in text }.map { file to it } },
        )
        assertEquals(written, contents(bytes).queues)
        assertEquals("on a new phone", written, restored(bytes, QueueBook()))
        assertEquals("on this phone", book, restored(bytes, book))
    }

    /** The queues of a phone that had [now], after a restore of [bytes]; its songs by their paths. */
    private fun restored(bytes: ByteArray, now: QueueBook): QueueBook {
        val phone = MemoryStores(queues = now)
        runBlocking { RestorePlan(contents(bytes), BackupFixtures.library).apply(Section.entries.toSet(), phone, { "new" }, now = BackupFixtures.RESTORED_AT) }
        return phone.queues.copy(queues = phone.queues.queues.map { queue -> queue.copy(items = queue.items.map { it.copy(song = SongRef(it.song.path)) }) })
    }

    /** New queues from [source], one called by each of [words], as a backup with [huddle], [labels] and [made] has them. */
    private fun words(source: QueueSource, words: List<String>, huddle: String?, labels: List<String>, made: List<String> = emptyList()): List<String?> {
        val book = words.fold(QueueBook()) { now, word -> now.newQueue(word, listOf(lantern.ref, bell.ref), source, now = 1)!!.book }
        return contents(zip(BackupSnapshot(queues = book, huddle = huddle, labels = labels, made = made))).queues!!.queues.map { it.name }
    }

    @Test
    fun `new queues come back with their own words`() {
        val source = QueueSource(SourceKind.PICKED, CAMP_ID, "Al")
        val own = listOf("Sunday songs", "All night", "Final songs", "Al2")
        assertEquals(own + List(4) { null }, words(source, own + listOf("Al", "al's night", "From AL", "Medal, al"), huddle = null, labels = emptyList()))
        // Cards of several friends are called Huddle's.
        assertEquals(listOf("Huddle night"), words(QueueSource(SourceKind.HUDDLE, "picked", "Huddle"), listOf("Huddle night"), huddle = null, labels = emptyList()))
    }

    @Test
    fun `new queues of picked songs come back with their own words`() {
        val labels = listOf("Wren", "From Wren", "Wren's Camp", "Kit (pier)", "From Kit (pier)", "Kit (pier)'s Camp")
        val own = listOf("Songs for Wren", "Wren's Camp fire", "Wren's Camp · the good half", "From Wrentham", "Wren 2", "Sunday · 21:30", "Kit")
        val kjbs = listOf("Wren", "wren", "FROM WREN · 21:30", "Wren's Camp · 9:30 PM", "Wren's Camp · 9:30\u202fp.\u00a0m.", "Wren's Camp", "Wren's Camp · 21:30 2", "Kit (pier)", "Kit (pier)'s Camp · 21.30")
        val huddle = part(withKey = true)
        assertEquals(own + kjbs.map { null }, words(pickedSource(""), own + kjbs, huddle, labels))
        assertEquals(own + kjbs.map { null }, words(pickedSource(""), own + kjbs, huddle = null, labels))
        // An album's queue called the same is the album's, and with no labels nor made, or a part as it was, every word stays.
        assertEquals(own + kjbs, words(album.source, own + kjbs, huddle, labels))
        assertEquals(own + kjbs, words(pickedSource(""), own + kjbs, huddle, labels = emptyList()))
        assertEquals(own + kjbs, words(pickedSource(""), own + kjbs, part(withKey = false), labels))
    }

    @Test
    fun `new queues with a time come back with their own words`() {
        val made = listOf("From %1\$s", "%1\$s's Camp")
        val own = listOf("From Wrentham", "Merle", "Merle's Camp", "Merle's Camp fire · 21:30", "Sunday · 21:30", "From · 21:30", "'s Camp · 21:30", "Merle's Camp · the good half")
        val kjbs = listOf("From Merle · 21:30", "from merle · 9:30 PM", "Merle's Camp · 21:30", "Merle's Camp · 21.30 2")
        val huddle = part(withKey = true)
        assertEquals(own + kjbs.map { null }, words(pickedSource(""), own + kjbs, huddle, labels = emptyList(), made))
        assertEquals(own + kjbs, words(album.source, own + kjbs, huddle, labels = emptyList(), made))
        assertEquals(own + kjbs, words(pickedSource(""), own + kjbs, part(withKey = false), labels = emptyList(), made))
    }

    @Test
    fun `a queue comes back with its songs and its place`() = assertWritten(part(withKey = true))

    @Test
    fun `a queue comes back with its songs and its place when only the queues were read`() = assertWritten(huddle = null)

    @Test
    fun `a song others chose in a Camp comes back as theirs`() {
        val marked = camp.copy(items = listOf(camp.items[0], camp.items[1].copy(placed = true)))
        for (huddle in listOf(null, part(withKey = false), part(withKey = true))) {
            val bytes = zip(snapshot.copy(queues = QueueBook(listOf(marked), currentId = "q1", nextId = 2, nextUid = 20), huddle = huddle))
            // On a new phone, and beside a phone's own queue.
            for (now in listOf(QueueBook(), QueueBook(listOf(album), currentId = "q7", nextId = 8, nextUid = 80))) {
                assertEquals(listOf(false, true), restored(bytes, now).queues.last().items.map { it.theirs })
            }
        }
    }

    @Test
    fun `a queue comes back as it was`() {
        val three = QueueBook(listOf(camp, campOnOwn, card), currentId = "q1", recent = listOf("q2", "q3"), nextId = 4, nextUid = 100)
        val huddle = part(withKey = false)
        val bytes = zip(BackupSnapshot(queues = three, huddle = huddle, labels = listOf("Wren", "Wren's Camp")))

        val queues =
            """{"schemaVersion":1,"current":"q1","recent":["q2","q3"],"saved":[],"nextId":4,"nextUid":100,"queues":[""" +
                """{"id":"q1","source":{"kind":"PICKED","key":"$CAMP_ID","name":"Wren","camp":true},"index":1,"positionMs":30001,"updatedAt":101,"startedAt":51,"items":[""" +
                """{"uid":10,"path":"${lantern.path}","sourceIndex":0},{"uid":11,"path":"${bell.path}","sourceIndex":1}]},""" +
                """{"id":"q2","source":{"kind":"PICKED","key":"$CAMP_ID#q2","name":"Wren"},"name":"Wren's Camp · 21:30","index":0,"positionMs":30002,"updatedAt":102,"startedAt":52,"items":[""" +
                """{"uid":20,"path":"${water.path}","sourceIndex":0}]},""" +
                """{"id":"q3","source":{"kind":"PICKED","key":"$CARD_ID","name":"Auk","huddle":true},"index":1,"positionMs":30003,"updatedAt":103,"startedAt":53,"items":[""" +
                """{"uid":30,"path":"${bell.path}","sourceIndex":0},{"uid":31,"path":"${water.path}","sourceIndex":1}]}]}"""
        assertEquals(listOf("manifest.json" to MANIFEST, "songs.json" to SONGS, Section.QUEUES.file to queues, BackupBundle.HUDDLE to huddle), entries(bytes))
    }

    private companion object {
        const val CAMP_ID = "Y2FtcC1vbmUtMTIzNDU2Nw"
        const val CARD_ID = "Y2FyZC1vbmUtMTIzNDU2Nw"
        const val FRIEND_ID = "ZnJpZW5kMTI"
        const val MANIFEST = """{"format":2,"appVersion":"3.0.0","createdAt":1800000000000,"songs":{"version":1},"sections":{"queues":{"version":1}},"huddle":{"version":3}}"""
        const val SONGS = """{"songs":[{"path":"/storage/emulated/0/Music/Harbour Glass/01 Paper Lantern.mp3","title":"Paper Lantern","artist":"Kit Calloway","album":"Harbour Glass","durationMs":201000,"relativePath":"Music/Harbour Glass/01 Paper Lantern.mp3","sizeBytes":4000000}""" +
            """,{"path":"/storage/emulated/0/Music/Harbour Glass/02 Tide Bell.mp3","title":"Tide Bell","artist":"Kit Calloway","album":"Harbour Glass","durationMs":185000,"relativePath":"Music/Harbour Glass/02 Tide Bell.mp3","sizeBytes":4000000}""" +
            """,{"path":"/storage/emulated/0/Music/Night Ferry/01 Low Water.mp3","title":"Low Water","artist":"Mira Solen","album":"Night Ferry","durationMs":240000,"relativePath":"Music/Night Ferry/01 Low Water.mp3","sizeBytes":4000000}]}"""
    }
}
