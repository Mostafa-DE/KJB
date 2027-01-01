package app.lyrify.player

import app.lyrify.library.SongRef
import kotlinx.coroutines.flow.first
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `queues.json` and `playback.json` as text: every field stored reads back, the text is KJB's byte for byte, and any
 * old or broken file reads as much as it can. Made-up names only. The files and the store: :app's QueueStoreTest.
 */
class QueuesJsonTest {
    private fun song(name: String, id: Long? = null) = SongRef("/storage/emulated/0/Music/$name.flac", id)

    private val album = (1..4).map { song("Paper Lantern $it", it.toLong()) }
    private val folderSongs = (1..3).map { song("Rips $it") }
    private val albumSource = QueueSource(SourceKind.ALBUM, "album:lantern", "Paper Lantern")
    private val folderSource = QueueSource(SourceKind.FOLDER, "folder:Music/Rips", "Rips")
    private val picked = QueueSource(SourceKind.PICKED, "picked", "")

    /** A book with a playing queue (shuffled, a Play next song waiting), a saved named queue and a recent one. */
    private fun book(): QueueBook {
        var book = QueueBook().play(album, 1, albumSource, now = 10).book
        book = book.play(folderSongs, 0, folderSource, now = 20).book.place(0, 4_000)
        book = book.keep(book.recent.single()).rename(book.recent.single(), "Sunday chores")
        book = book.play(listOf(song("Loose")), 0, QueueSource(SourceKind.SEARCH, "search", "loose"), now = 30).book
        book = book.resume(book.saved.single(), now = 40).book.toggleShuffle(Random(5))
        return book.playNext(listOf(song("Loose")), picked, now = 50)!!.book.place(1, 75_000)
    }

    @Test
    fun `everything stored reads back the same`() {
        val book = book()
        assertEquals(book.copy(jumps = 0), QueuesJson.decode(QueuesJson.encode(book)))
        assertEquals(QueueBook(), QueuesJson.decode(QueuesJson.encode(QueueBook())))
    }

    @Test
    fun `the jumps an edit made and the songs it took out are kept only while KJB runs`() {
        val book = book().let { assertNotNull(it.remove(assertNotNull(it.currentId), assertNotNull(it.current?.current).uid)).book }
        assertEquals(1L, book.leftJumps)
        assertEquals(1, book.current?.takenOut?.size)
        val stored = book.copy(queues = book.queues.map { it.copy(takenOut = emptySet()) }, jumps = 0, leftJumps = 0)
        assertEquals(stored, QueuesJson.decode(QueuesJson.encode(book)))
    }

    @Test
    fun `queues are stored as KJB stored them before byte for byte and read back the same`() {
        val tideBell = song("Tide Bell")
        val book = QueueBook(
            queues = listOf(
                Queue(
                    id = "q1",
                    source = albumSource,
                    items = listOf(QueueItem(1, album[0], sourceIndex = 0), QueueItem(2, album[1], sourceIndex = 1, suggested = Suggested.SMART_SHUFFLE)),
                    index = 1,
                    positionMs = 61_000,
                    name = "Sunday chores",
                    unshuffled = listOf(2, 1),
                    updatedAt = 40,
                    startedAt = 10,
                    smart = true,
                ),
                Queue(
                    id = "q2",
                    source = QueueSource(SourceKind.CAMP, "camp-1", "Wren"),
                    items = listOf(QueueItem(3, tideBell, playNext = true, suggested = Suggested.MOOD)),
                    updatedAt = 30,
                    startedAt = 20,
                    mood = tideBell.path,
                ),
            ),
            currentId = "q1",
            recent = listOf("q2"),
            saved = listOf("q1"),
            pinned = listOf("q1"),
            nextId = 3,
            nextUid = 4,
        )
        val text = """{"schemaVersion":1,"current":"q1","recent":["q2"],"saved":["q1"],"pinned":["q1"],"nextId":3,"nextUid":4,"queues":[""" +
            """{"id":"q1","source":{"kind":"ALBUM","key":"album:lantern","name":"Paper Lantern"},"name":"Sunday chores","index":1,""" +
            """"positionMs":61000,"updatedAt":40,"startedAt":10,"smart":true,"unshuffled":[2,1],"items":[""" +
            """{"uid":1,"path":"/storage/emulated/0/Music/Paper Lantern 1.flac","mediaStoreId":1,"sourceIndex":0},""" +
            """{"uid":2,"path":"/storage/emulated/0/Music/Paper Lantern 2.flac","mediaStoreId":2,"sourceIndex":1,"suggested":"SMART_SHUFFLE"}]},""" +
            """{"id":"q2","source":{"kind":"PICKED","key":"camp-1","name":"Wren","camp":true},"index":0,"positionMs":0,"updatedAt":30,""" +
            """"startedAt":20,"mood":"/storage/emulated/0/Music/Tide Bell.flac","items":[""" +
            """{"uid":3,"path":"/storage/emulated/0/Music/Tide Bell.flac","playNext":true,"suggested":"MOOD"}]}]}"""
        assertEquals(text, QueuesJson.encode(book))
        assertEquals(book, QueuesJson.decode(text))
    }

    @Test
    fun `the names stored for sources suggestions and Repeat never change`() {
        assertEquals(
            listOf(
                "SONGS", "ALBUM", "ARTIST", "FOLDER", "GENRE", "PLAYLIST", "FAVOURITES", "MOST_PLAYED", "RECENTLY_PLAYED", "RECENTLY_ADDED",
                "SEARCH", "PICKED", "OPENED", "BOOK", "SUGGESTIONS", "HUDDLE", "NOT_PLAYED", "CAMP",
            ),
            SourceKind.entries.map { it.name },
        )
        assertEquals(listOf("AUTOPLAY", "SMART_SHUFFLE", "MOOD"), Suggested.entries.map { it.name })
        assertEquals(listOf("OFF", "ALL", "ONE"), Repeat.entries.map { it.name })
    }

    @Test
    fun `suggested songs and Smart shuffle read back and a mark this version does not know reads as a plain song`() {
        val shuffled = book().cycleShuffle(Random(3))
        val queue = shuffled.current!!
        val smart = shuffled.suggest(queue.id, listOf(queue.items[0].uid to song("Glass Steps")), Suggested.SMART_SHUFFLE)
            .let { it.suggest(queue.id, listOf(it.current!!.items.last().uid to song("Copper Moon")), Suggested.AUTOPLAY) }
        assertEquals(smart.copy(jumps = 0), QueuesJson.decode(QueuesJson.encode(smart)))
        val text = QueuesJson.encode(smart).replace("\"SMART_SHUFFLE\"", "\"RADIO\"")
        val read = QueuesJson.decode(text)!!.current!!
        assertEquals(listOf(Suggested.AUTOPLAY), read.items.mapNotNull { it.suggested })
        assertTrue(read.smart)
    }

    @Test
    fun `a suggestion the user placed is stored with a mark only it has and a KJB that does not know the mark keeps its song`() {
        val book = book().let { it.suggest(it.currentId!!, listOf(it.current!!.items.last().uid to song("Glass Steps"), it.current!!.items.last().uid to song("Copper Moon")), Suggested.AUTOPLAY) }
        val placed = book.addTo(book.currentId!!, listOf(song("Copper Moon")))!!.book
        val before = QueuesJson.encode(book)
        val text = QueuesJson.encode(placed)
        assertFalse("placed" in before)
        val item = "\"path\":\"/storage/emulated/0/Music/Copper Moon.flac\",\"suggested\":\"AUTOPLAY\""
        assertEquals(before.replace(item, "$item,\"placed\":true"), text)
        assertEquals(placed.copy(jumps = 0), QueuesJson.decode(text))
        assertEquals(book.copy(jumps = 0), QueuesJson.decode(text.replace("\"placed\"", "\"a later KJB's\"")))
    }

    @Test
    fun `a queue keeping a mood reads back with its seed and its mood's songs`() {
        val book = book().moodOn()
        val queue = book.current!!
        val fed = book.moodAhead(queue.id, listOf(song("Glass Steps")), keep = 0)
        assertEquals(fed.copy(jumps = 0), QueuesJson.decode(QueuesJson.encode(fed)))
        assertEquals(queue.current!!.song.path, QueuesJson.decode(QueuesJson.encode(fed))!!.current!!.mood)
    }

    @Test
    fun `a list of suggestions is stored as picked songs with a mark so an older KJB keeps its songs`() {
        val forYou = QueueBook().play(listOf(song("Glass Steps"), song("Copper Moon", 4)), 1, QueueSource(SourceKind.SUGGESTIONS, "for-you", "For you"), now = 5).book
        val text = QueuesJson.encode(forYou)
        assertEquals(forYou.copy(jumps = 0), QueuesJson.decode(text))
        assertFalse("SUGGESTIONS" in text)
        // An older KJB knows no mark: it reads the songs a picked list, never drops them.
        val older = QueuesJson.decode(text.replace(Regex(""","?suggestions"?:true"""), ""))!!.current!!
        assertEquals(SourceKind.PICKED, older.source.kind)
        assertEquals(forYou.current!!.items, older.items)
    }

    @Test
    fun `a card a friend sent is stored as picked songs with a mark so an older KJB keeps its songs`() {
        val card = QueueBook().play(listOf(song("Glass Steps"), song("Copper Moon", 4)), 0, QueueSource(SourceKind.HUDDLE, "card-1", "Wren"), now = 5).book
        val text = QueuesJson.encode(card)
        assertEquals(card.copy(jumps = 0), QueuesJson.decode(text))
        assertFalse("HUDDLE" in text)
        val older = QueuesJson.decode(text.replace(Regex(""","?huddle"?:true"""), ""))!!.current!!
        assertEquals(SourceKind.PICKED, older.source.kind)
        assertEquals(card.current!!.items, older.items)
    }

    @Test
    fun `a Camp's queue is stored as picked songs with a mark so an older KJB keeps its songs`() {
        val camp = QueueBook().play(listOf(song("Glass Steps"), song("Copper Moon", 4)), 0, QueueSource(SourceKind.CAMP, "camp-1", "Wren"), now = 5).book
        val text = QueuesJson.encode(camp)
        assertEquals(camp.copy(jumps = 0), QueuesJson.decode(text))
        assertTrue(""""kind":"PICKED"""" in text)
        val older = QueuesJson.decode(text.replace(Regex(""","?camp"?:true"""), ""))!!.current!!
        assertEquals(SourceKind.PICKED, older.source.kind)
        assertEquals(camp.current!!.items, older.items)
    }

    @Test
    fun `a queue from Not played is stored as picked songs with a mark so an older KJB keeps its songs`() {
        val unplayed = QueueBook().play(listOf(song("Glass Steps"), song("Copper Moon", 4)), 0, QueueSource(SourceKind.NOT_PLAYED, "NOT_PLAYED", ""), now = 5).book
        val text = QueuesJson.encode(unplayed)
        assertEquals(unplayed.copy(jumps = 0), QueuesJson.decode(text))
        assertTrue(""""kind":"PICKED"""" in text)
        val older = QueuesJson.decode(text.replace(Regex(""","?notPlayed"?:true"""), ""))!!.current!!
        assertEquals(SourceKind.PICKED, older.source.kind)
        assertEquals(unplayed.current!!.items, older.items)
    }

    @Test
    fun `a queue stored before start times were kept starts at its last play`() {
        val old = QueuesJson.encode(book()).replace(Regex(""","?startedAt"?:\d+"""), "")
        val read = QueuesJson.decode(old)!!
        assertEquals(book().queues.size, read.queues.size)
        assertTrue(read.queues.all { it.startedAt == it.updatedAt && it.startedAt > 0 })
    }

    @Test
    fun `queues stored with the old keys per sort per search and per selection read as their one place`() {
        fun queue(id: Int, kind: String, key: String) =
            """{"id":"q$id","source":{"kind":"$kind","key":"$key","name":""},"items":[{"uid":$id,"path":"/storage/emulated/0/Music/$id.mp3","sourceIndex":0}]}"""
        val keys = listOf(
            "SONGS" to "songs:ARTIST:SYNCED", "SEARCH" to "search:paper lantern", "PICKED" to "picked:1731600000000",
            // New queues from Add to keep their own keys, and other lists keep theirs.
            "PICKED" to "picked:1731600000000#q4", "SEARCH" to "search:paper#q5", "SONGS" to "tab:albums", "SONGS" to "status:SYNCED:x",
        )
        val text = """{"schemaVersion":1,"recent":[${keys.indices.joinToString(",") { "\"q${it + 1}\"" }}],"queues":[${keys.mapIndexed { i, (kind, key) -> queue(i + 1, kind, key) }.joinToString(",")}]}"""
        assertEquals(
            listOf("songs", "search", "picked", "picked:1731600000000#q4", "search:paper#q5", "tab:albums", "status:SYNCED:x"),
            QueuesJson.decode(text)!!.queues.map { it.source.key },
        )
    }

    /** F2 kept a Songs tab list the other way round under its own key, "songs:<sort>-reversed:<filter>": the same one place. */
    @Test
    fun `a Songs queue stored under a reversed sort's old key reads as the Songs tab's one place`() {
        val text = """{"schemaVersion":1,"recent":["q1"],"queues":[{"id":"q1","source":{"kind":"SONGS","key":"songs:TITLE-reversed:ALL","name":""},""" +
            """"items":[{"uid":1,"path":"/storage/emulated/0/Music/1.mp3","sourceIndex":0}]}]}"""
        assertEquals(listOf(SongsTabSource.key), QueuesJson.decode(text)!!.queues.map { it.source.key })
    }

    @Test
    fun `missing parts read as empty unknown keys are ignored and only text that is no JSON object is not queues`() {
        assertEquals(QueueBook(), QueuesJson.decode("{}"))
        assertEquals(QueueBook(), QueuesJson.decode("""{"schemaVersion":9,"somethingNew":[1,2]}"""))
        assertNull(QueuesJson.decode("[]"))
        assertNull(QueuesJson.decode("not json"))
    }

    @Test
    fun `a song entry or a queue this version cannot read is dropped and counted the rest read`() {
        val text = """
            {"schemaVersion":1,"current":"q1","recent":["q2","q9","q3"],"saved":["q3"],"nextId":2,"nextUid":3,
             "queues":[
              {"id":"q1","source":{"kind":"ALBUM","key":"album:lantern","name":"Paper Lantern"},"index":7,"positionMs":5000,"newField":true,
               "items":[{"uid":1,"path":"/storage/emulated/0/Music/a.mp3","sourceIndex":0},{"uid":2},{"uid":5,"path":"/storage/emulated/0/Music/a.mp3"},
                        {"uid":6,"path":"/storage/emulated/0/Music/b.mp3","mediaStoreId":12,"playNext":true}]},
              {"id":"q2","source":{"kind":"FUTURE_KIND","key":"x","name":"x"},"items":[{"uid":7,"path":"/storage/emulated/0/Music/c.mp3"}]},
              {"id":"q3","source":{"kind":"FOLDER","key":"folder:Music","name":"Music"},"name":"Road trip","unshuffled":[8,99],
               "items":[{"uid":8,"path":"/storage/emulated/0/Music/d.mp3"}]},
              {"id":"q4","source":{"kind":"SONGS","key":"songs","name":""},"items":[{"uid":9,"path":"/storage/emulated/0/Music/e.mp3"}]},
              {"id":"q5","source":{"kind":"SONGS","key":"songs","name":""},"items":[]},
              "a queue"
             ]}
        """.trimIndent()
        var dropped = 0
        val book = QueuesJson.decode(text) { dropped += it }!!
        // q1: the item without a path and the second copy of a.mp3 go; the index past the end is the last song.
        val q1 = book.queue("q1")!!
        assertEquals(listOf(1L, 6L), q1.items.map { it.uid })
        assertEquals(SongRef("/storage/emulated/0/Music/b.mp3", 12), q1.items[1].song)
        assertTrue(q1.items[1].playNext)
        assertEquals(1, q1.index)
        assertEquals(0L, q1.positionMs)
        // q2 (a kind this version does not know), q4 (in no list), q5 (no songs) and the string go.
        assertEquals(listOf("q1", "q3"), book.queues.map { it.id })
        assertEquals("q1", book.currentId)
        // Saved wins over Recent; names of queues not there are left out.
        assertEquals(listOf("q3"), book.saved)
        assertEquals(emptyList<String>(), book.recent)
        assertEquals("Road trip", book.queue("q3")!!.name)
        assertEquals(listOf(8L), book.queue("q3")!!.unshuffled)
        // Counters never hand out an id or uid already used.
        assertTrue(book.nextId > 4)
        assertTrue(book.nextUid > 9)
        assertTrue(dropped >= 6)
    }

    @Test
    fun `a song an older KJB stored twice is read once and the queue resumes at the song its index named`() {
        fun item(uid: Int, name: String) = """{"uid":$uid,"path":"/storage/emulated/0/Music/$name.mp3"}"""
        val text = """{"schemaVersion":1,"current":"q1","queues":[{"id":"q1","source":{"kind":"ALBUM","key":"album:lantern","name":"Paper Lantern"},""" +
            """"index":3,"positionMs":61000,"items":[${item(1, "a")},${item(2, "a")},{"uid":7},${item(3, "b")},${item(4, "c")}]}]}"""
        val queue = QueuesJson.decode(text)!!.current!!
        assertEquals(listOf(1L, 3L, 4L), queue.items.map { it.uid })
        assertEquals(3L, queue.current!!.uid)
        assertEquals(61_000L, queue.positionMs)
        // A dropped entry names its song by uid first: its path may be an earlier song's.
        val twice = """{"schemaVersion":1,"current":"q1","queues":[{"id":"q1","source":{"kind":"ALBUM","key":"album:lantern","name":"Paper Lantern"},""" +
            """"index":2,"items":[${item(10, "b")},${item(20, "a")},${item(20, "b")}]}]}"""
        assertEquals(20L, QueuesJson.decode(twice)!!.current!!.current!!.uid)
    }

    @Test
    fun `queues saved with Keep before read back whole and show among the others by when each was left`() {
        val text = """
            {"schemaVersion":1,"current":"q3","recent":["q2"],"saved":["q1","q4"],"nextId":5,"nextUid":9,
             "queues":[
              {"id":"q1","source":{"kind":"FOLDER","key":"folder:Music/Rips","name":"Rips"},"name":"Sunday chores","index":1,"positionMs":42000,"updatedAt":100,
               "items":[{"uid":1,"path":"/storage/emulated/0/Music/a.mp3"},{"uid":2,"path":"/storage/emulated/0/Music/b.mp3"}]},
              {"id":"q2","source":{"kind":"SONGS","key":"songs","name":""},"updatedAt":300,"items":[{"uid":3,"path":"/storage/emulated/0/Music/c.mp3"}]},
              {"id":"q3","source":{"kind":"ALBUM","key":"album:lantern","name":"Paper Lantern"},"updatedAt":400,"items":[{"uid":4,"path":"/storage/emulated/0/Music/d.mp3"}]},
              {"id":"q4","source":{"kind":"PICKED","key":"picked#q4","name":""},"name":"Road trip","updatedAt":200,"items":[{"uid":5,"path":"/storage/emulated/0/Music/e.mp3"}]}
             ]}
        """.trimIndent()
        val book = QueuesJson.decode(text)!!
        assertEquals(listOf("q3", "q2", "q4", "q1"), book.listed.map { it.id })
        assertEquals("Sunday chores", book.queue("q1")!!.name)
        assertEquals(1, book.queue("q1")!!.index)
        assertEquals(42_000L, book.queue("q1")!!.positionMs)
        // Stored again, nothing about them changed: a backup or an older KJB reads them as before.
        assertEquals(listOf("q1", "q4"), book.saved)
        assertEquals(book, QueuesJson.decode(QueuesJson.encode(book)))
    }

    @Test
    fun `pinned queues read back pinned and are stored as Saved too so an older KJB keeps them`() {
        val book = book().let { it.pin(it.others.first().id) }
        val text = QueuesJson.encode(book)
        assertEquals(book.copy(jumps = 0), QueuesJson.decode(text))
        val pinned = book.pinned.single()
        assertTrue(pinned in QueuesJson.decode(text.replace("\"pinned\"", "\"unknown\""))!!.saved)
        // A pin naming a queue that is not kept reads as no pin.
        val stray = text.replace("\"pinned\":[\"$pinned\"]", "\"pinned\":[\"q999\"]")
        assertTrue(QueuesJson.decode(stray)!!.pinned.isEmpty())
    }

    @Test
    fun `Recent reads back at most its 25 queues the newest`() {
        val queues = (1..30).map { n -> Queue("q$n", folderSource, listOf(QueueItem(n.toLong(), song("Rips $n"), sourceIndex = 0)), updatedAt = n.toLong()) }
        val text = QueuesJson.encode(QueueBook(queues, currentId = "q30", recent = (29 downTo 1).map { "q$it" }, nextId = 31, nextUid = 31))
        val book = QueuesJson.decode(text)!!
        assertEquals((29 downTo 5).map { "q$it" }, book.recent)
        assertEquals(26, book.queues.size)
    }

    @Test
    fun `Recent reads back at most 20000 songs in all the newest queue whatever its size`() {
        val queues = (1..4).map { n -> Queue("q$n", folderSource, (1..7_000).map { i -> QueueItem(n * 10_000L + i, song("Shelf $n $i"), sourceIndex = i - 1) }, updatedAt = n.toLong()) }
        val text = QueuesJson.encode(QueueBook(queues, currentId = "q4", recent = listOf("q3", "q2", "q1"), nextId = 5, nextUid = 50_000))
        val book = QueuesJson.decode(text)!!
        assertEquals(listOf("q3", "q2"), book.recent)
        assertEquals(listOf("q2", "q3", "q4"), book.queues.map { it.id })
        val one = QueuesJson.encode(QueueBook(queues.take(1).map { it.copy(items = it.items + (1..14_000).map { i -> QueueItem(90_000L + i, song("Far $i")) }) } + queues[1], currentId = "q2", recent = listOf("q1"), nextId = 5, nextUid = 200_000))
        assertEquals(21_000, QueuesJson.decode(one)!!.queue("q1")!!.items.size)
        assertEquals(listOf("q1"), QueuesJson.decode(one)!!.recent)
    }

    @Test
    fun `a current queue that is gone reads as nothing playing`() {
        val text = """{"current":"q8","queues":[{"id":"q1","source":{"kind":"SONGS","key":"songs","name":""},"items":[{"uid":1,"path":"/storage/emulated/0/a.mp3"}]}],"recent":["q1"]}"""
        val book = QueuesJson.decode(text)!!
        assertNull(book.currentId)
        assertEquals(listOf("q1"), book.recent)
    }

    // playback.json

    @Test
    fun `the place reads back and anything it cannot use reads as no place or its default`() {
        val place = PlaybackPlace("q3", 7, 61_500, Repeat.ONE, at = 1_000)
        assertEquals("""{"queueId":"q3","uid":7,"positionMs":61500,"repeat":"ONE","at":1000}""", PlaybackJson.encode(place))
        assertEquals(place, PlaybackJson.decode(PlaybackJson.encode(place)))
        assertEquals(PlaybackPlace(null, null, 0, Repeat.OFF), PlaybackJson.decode("""{"queueId":null}"""))
        assertEquals(PlaybackPlace("q1", null, 0, Repeat.OFF), PlaybackJson.decode("""{"queueId":"q1","uid":"x","positionMs":"x","repeat":"SOMETIMES","at":-1}"""))
        assertNull(PlaybackJson.decode("[1]"))
        assertNull(PlaybackJson.decode(""))
    }

    @Test
    fun `the place applies to the queue it names at the song it names when it is newer than the queue's own`() {
        val book = QueueBook().play(album, 0, albumSource, now = 10).book
        val id = book.currentId!!
        val third = book.current!!.items[2].uid
        val placed = withPlace(book, PlaybackPlace(id, third, 33_000, Repeat.ALL, at = 15))
        assertEquals(2, placed.current!!.index)
        assertEquals(33_000L, placed.current!!.positionMs)
        assertEquals(15L, placed.current!!.updatedAt)
        assertEquals(book, withPlace(book, PlaybackPlace("q99", third, 33_000, at = 15)))
        assertEquals(book, withPlace(book, PlaybackPlace(id, 999, 33_000, at = 15)))
        // Written before the queue's own place: the queue's wins.
        assertEquals(book, withPlace(book, PlaybackPlace(id, third, 33_000, at = 5)))
        assertEquals(book, withPlace(book, null))
    }
}
