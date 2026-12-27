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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

/** The queues in a backup, as [BackupBundle.write] puts them there. */
class BackupQueuesTest {
    private val random = SecureRandom()

    /** Huddle's part as the phone makes it, locked with a passphrase or plain. */
    private fun part(locked: Boolean): String = JdbcHuddleLog().use { history ->
        val key = if (locked) HuddleBackup.newKey("low tide at noon".toCharArray(), random, rounds = 1_000) else null
        checkNotNull(runBlocking { HuddleBackup.seal(HuddleState(name = "Juniper", backupKey = key), history, random) })
    }

    private fun queue(n: Long, source: QueueSource, name: String? = null, songs: List<Song> = listOf(lantern, bell)) =
        Queue("q$n", source, songs.mapIndexed { i, song -> QueueItem(n * 10 + i, SongRef(song.path), i) }, index = songs.lastIndex, positionMs = 30_000 + n, name = name, updatedAt = 100 + n, startedAt = 50 + n)

    private val camp = queue(1, QueueSource(SourceKind.CAMP, CAMP_ID, "Wren"))
    private val campOnOwn = queue(2, QueueSource(SourceKind.PICKED, "$CAMP_ID#q2", "Wren"), "Wren's Camp · 21:30", listOf(water))
    private val card = queue(3, QueueSource(SourceKind.HUDDLE, CARD_ID, "Auk"), songs = listOf(bell, water))
    private val plays = queue(4, QueueSource(SourceKind.HUDDLE, "friend:$FRIEND_ID", "Rook"), songs = listOf(water, bell))
    private val cards = queue(5, QueueSource(SourceKind.HUDDLE, "picked", "Auk"), songs = listOf(bell))
    private val named = queue(6, QueueSource(SourceKind.PICKED, "$CAMP_ID#q2#q6", "Wren"), "Sunday songs", listOf(lantern))
    private val album = queue(7, QueueSource(SourceKind.ALBUM, "album:Harbour Glass", "Harbour Glass"), songs = listOf(lantern, bell, water))
    private val mood = queue(8, QueueSource(SourceKind.PICKED, "mood", "Keep this mood"), "Slow ones", listOf(water, lantern))

    private val nameless = queue(9, QueueSource(SourceKind.CAMP, CARD_ID, ""), "Night songs", listOf(bell))

    /** The Camp's queue playing, the named one and the mood saved, the rest in Recent. */
    private val book = QueueBook(
        queues = listOf(camp, campOnOwn, card, plays, cards, named, album, mood, nameless),
        currentId = "q1",
        recent = listOf("q2", "q3", "q4", "q5", "q7", "q9"),
        saved = listOf("q6", "q8"),
        nextId = 10,
        nextUid = 100,
    )

    private fun picked(queue: Queue, name: String? = null) = queue.copy(source = QueueSource(SourceKind.PICKED, "picked#${queue.id}", ""), name = name)

    /** Every queue where it was, at its song and second. */
    private val written = book.copy(queues = listOf(picked(camp), picked(campOnOwn), picked(card), picked(plays), picked(cards), picked(named, "Sunday songs"), album, mood, picked(nameless, "Night songs")))

    private fun assertWritten(huddle: String?) {
        val bytes = zip(snapshot.copy(queues = book, huddle = huddle))
        val open = entries(bytes).filterNot { it.first == BackupBundle.HUDDLE }
        assertTrue("the queues are in it", open.any { (_, text) -> "Sunday songs" in text })
        assertEquals(
            "the sections",
            emptyList<Pair<String, String>>(),
            open.flatMap { (file, text) -> listOf("Wren", "Auk", "Rook", CAMP_ID, CARD_ID, FRIEND_ID).filter { it in text }.map { file to it } },
        )
        assertEquals(written, contents(bytes).queues)
    }

    @Test
    fun `small fixes to queues, the first case`() = assertWritten(part(locked = true))

    @Test
    fun `small fixes to queues, the second case`() = assertWritten(huddle = null)

    @Test
    fun `small fixes to queues, the third case`() {
        val three = QueueBook(listOf(camp, campOnOwn, card), currentId = "q1", recent = listOf("q2", "q3"), nextId = 4, nextUid = 100)
        val bytes = zip(BackupSnapshot(queues = three, huddle = part(locked = false)))

        assertEquals(
            """{"schemaVersion":1,"current":"q1","recent":["q2","q3"],"saved":[],"nextId":4,"nextUid":100,"queues":[""" +
                """{"id":"q1","source":{"kind":"PICKED","key":"$CAMP_ID","name":"Wren","camp":true},"index":1,"positionMs":30001,"updatedAt":101,"startedAt":51,"items":[""" +
                """{"uid":10,"path":"${lantern.path}","sourceIndex":0},{"uid":11,"path":"${bell.path}","sourceIndex":1}]},""" +
                """{"id":"q2","source":{"kind":"PICKED","key":"$CAMP_ID#q2","name":"Wren"},"name":"Wren's Camp · 21:30","index":0,"positionMs":30002,"updatedAt":102,"startedAt":52,"items":[""" +
                """{"uid":20,"path":"${water.path}","sourceIndex":0}]},""" +
                """{"id":"q3","source":{"kind":"PICKED","key":"$CARD_ID","name":"Auk","huddle":true},"index":1,"positionMs":30003,"updatedAt":103,"startedAt":53,"items":[""" +
                """{"uid":30,"path":"${bell.path}","sourceIndex":0},{"uid":31,"path":"${water.path}","sourceIndex":1}]}]}""",
            entries(bytes).single { it.first == Section.QUEUES.file }.second,
        )
    }

    private companion object {
        const val CAMP_ID = "Y2FtcC1vbmUtMTIzNDU2Nw"
        const val CARD_ID = "Y2FyZC1vbmUtMTIzNDU2Nw"
        const val FRIEND_ID = "ZnJpZW5kLTEyMw"
    }
}
