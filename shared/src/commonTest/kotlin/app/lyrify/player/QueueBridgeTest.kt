package app.lyrify.player

import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEvent
import app.lyrify.stats.PlayStart
import app.lyrify.stats.StartedBy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The bridge from the queue model to the player, through a fake player; play events; place saving. Made-up names only.
 * The cases on :app's fakes, Guava and engine: :app's QueueBridgeServiceTest.
 */
class QueueBridgeTest {
    private val songs: List<Song> = (1..8).map { song("Music/Harbour Glass/0$it Paper Lantern $it.mp3", album = "Harbour Glass", track = it, durationMs = 180_000L + it) }
    private val refs = songs.map { it.ref }
    private val playlistSource = QueueSource(SourceKind.PLAYLIST, "playlist:harbour", "Harbour Glass")
    private val folderSource = QueueSource(SourceKind.FOLDER, "folder:Music", "Music")
    private val picked = QueueSource(SourceKind.PICKED, "picked", "")
    private val missing = mutableSetOf<String>()
    private val find: (SongRef) -> Song? = { ref -> songs.firstOrNull { it.path == ref.path }?.takeUnless { it.path in missing } }

    /**
     * A player that keeps a list of uids, as ExoPlayer keeps media items: removing the current item makes the next one
     * current. [taken] counts the edits that took the song it was on: Media3 1.11.1 then goes on with the song after it,
     * or with none ends there (removeMediaItemsInternal's STATE_ENDED), which the service hears as the queue played to
     * its end.
     */
    private class FakePort : PlayerPort {
        override var loaded: List<Long> = emptyList()
        override var index: Int = -1
        override var positionMs: Long = 0
        val calls = mutableListOf<String>()
        var taken: Int = 0

        /** The path it was handed for each song, by uid. */
        val paths = mutableMapOf<Long, String>()

        /** The size of each batch handed over. */
        val batches = mutableListOf<Int>()

        override fun load(items: List<Projected>, index: Int, positionMs: Long) {
            loaded = items.map { it.uid }
            items.forEach { paths[it.uid] = it.song.path }
            this.index = index
            this.positionMs = positionMs
            calls += "load"
        }

        override fun applyAll(edits: List<Edit>) {
            batches += edits.size
            edits.forEach(::apply)
        }

        override fun apply(edit: Edit) {
            val current = loaded.getOrNull(index)
            val list = loaded.toMutableList()
            when (edit) {
                is Edit.Remove -> {
                    if (current in list.subList(edit.at, edit.at + edit.count)) taken++
                    list.subList(edit.at, edit.at + edit.count).clear()
                }
                is Edit.Insert -> {
                    list.addAll(edit.at, edit.items.map { it.uid })
                    edit.items.forEach { paths[it.uid] = it.song.path }
                }
                is Edit.Move -> list.add(edit.to, list.removeAt(edit.from))
                is Edit.Replace -> {
                    list[edit.at] = edit.item.uid
                    paths[edit.item.uid] = edit.item.song.path
                    calls += "replace ${edit.at} ${edit.item.song.path}"
                    return
                }
                is Edit.Refresh -> {
                    check(edit.items.map { it.uid } == list.subList(edit.at, edit.at + edit.items.size)) { "a refresh hands the songs it holds" }
                    calls += "refresh ${edit.at} ${edit.items.size}"
                    return
                }
            }
            loaded = list
            index = if (current != null && current in list) list.indexOf(current) else index.coerceAtMost(list.lastIndex)
            calls += "edit"
        }

        override fun seek(index: Int, positionMs: Long) {
            this.index = index
            this.positionMs = positionMs
            calls += "seek"
        }

        val current: Long? get() = loaded.getOrNull(index)
    }

    /**
     * A player as ExoPlayer is one across its two threads (CR2). [loaded] and [index] are what the main thread sees: its
     * own edits show at once, and the song it sees playing stays current through them. [playing] is the song the playback
     * thread plays: at a song's end it goes on by itself ([moveOn]), and the main thread hears of that later. An edit
     * taking that song away makes the playback thread go on, as Media3 1.11.1 does (`resolveSubsequentPeriod`), with the
     * first song after it, in the list as it was before that edit, that the edit left, from its start; with none, playback
     * ends ([playing] null). A song taken out and put in again is another song to it. [beforeBatch] runs as a batch comes
     * in: a song ending between the plan and its edits.
     */
    private class ThreadedPort(private val repeatAll: Boolean = false) : PlayerPort {
        override var loaded: List<Long> = emptyList()
        override var index: Int = -1
        override val positionMs: Long = 0

        /** The song the playback thread plays; null once playback ended. */
        var playing: Long? = null

        /** Whether an edit made the playback thread start a song from its start. */
        var restarted: Boolean = false
        var beforeBatch: () -> Unit = {}

        override fun load(items: List<Projected>, index: Int, positionMs: Long) {
            loaded = items.map { it.uid }
            this.index = index
            playing = loaded.getOrNull(index)
        }

        override fun seek(index: Int, positionMs: Long) {
            this.index = index
            playing = loaded.getOrNull(index)
        }

        /** The song playing ended on the playback thread: the next one plays, the first after the last under Repeat all. */
        fun moveOn() {
            playing = loaded.getOrNull(loaded.indexOf(playing) + 1) ?: loaded.firstOrNull()?.takeIf { repeatAll }
        }

        override fun applyAll(edits: List<Edit>) {
            beforeBatch()
            beforeBatch = {}
            edits.forEach(::apply)
        }

        override fun apply(edit: Edit) {
            val before = loaded
            val seen = before.getOrNull(index)
            val list = before.toMutableList()
            // A Replace puts the new copy in and takes the old one out, as Media3 does for another file.
            val gone = when (edit) {
                is Edit.Remove -> list.subList(edit.at, edit.at + edit.count).toSet().also { list.subList(edit.at, edit.at + edit.count).clear() }
                is Edit.Insert -> emptySet<Long>().also { list.addAll(edit.at, edit.items.map { it.uid }) }
                is Edit.Move -> emptySet<Long>().also { list.add(edit.to, list.removeAt(edit.from)) }
                is Edit.Replace -> setOf(list[edit.at])
                // The same files in place: nothing taken out (ExoPlayer's canUpdateMediaItem).
                is Edit.Refresh -> emptySet()
            }
            loaded = list
            index = if (seen != null && seen in list) list.indexOf(seen) else index.coerceAtMost(list.lastIndex)
            val now = playing ?: return
            if (now !in gone) return
            restarted = true
            if (edit is Edit.Replace) return
            val at = before.indexOf(now)
            playing = (at + 1 until at + before.size).asSequence()
                .takeWhile { repeatAll || it < before.size }
                .map { before[it % before.size] }
                .firstOrNull { it in list }
        }
    }

    /** A queue long enough that Shuffle takes more than [MAX_EDITS] edits, so the player is rebuilt around the song playing. */
    private val shelf: List<Song> = (1..40).map { song("Music/Long Shelf/${it.toString().padStart(2, '0')} Paper Lantern $it.mp3", album = "Long Shelf", track = it) }
    private val findOnShelf: (SongRef) -> Song? = { ref -> shelf.firstOrNull { it.path == ref.path } }

    private val port = FakePort()
    private var repeat = Repeat.OFF
    private val bridge = QueueBridge(port, { repeat }) { port.calls += "stop" }

    private fun uidsOf(book: QueueBook) = projection(book.current, find).map { it.uid }

    @Test
    fun `the first sync loads the queue at its current song and position`() {
        val book = QueueBook().play(refs, 2, playlistSource, now = 1).book.place(2, 42_000)
        bridge.sync(book, find)
        assertEquals(listOf("load"), port.calls)
        assertEquals(uidsOf(book), port.loaded)
        assertEquals(book.current!!.current!!.uid, port.current)
        assertEquals(42_000L, port.positionMs)
    }

    @Test
    fun `songs not on the phone are left out and a missing current song starts the next one from its start`() {
        missing += songs[2].path
        missing += songs[5].path
        val book = QueueBook().play(refs, 2, playlistSource, now = 1).book.place(2, 42_000)
        val projected = projection(book.current, find)
        assertEquals(6, projected.size)
        assertEquals(songs[3].path, projected[startOf(book.current!!, projected)].song.path)
        bridge.sync(book, find)
        assertEquals(book.current!!.items[3].uid, port.current)
        assertEquals(0L, port.positionMs)
        // A queue with nothing on the phone loads nothing.
        missing += songs.map { it.path }
        assertEquals(-1, startOf(book.current!!, projection(book.current, find)))
    }

    @Test
    fun `queue edits reach the player without touching the song playing`() {
        var book = QueueBook().play(refs.take(5), 1, playlistSource, now = 1).book
        bridge.sync(book, find)
        port.positionMs = 50_000
        val playing = port.current
        val id = book.currentId!!
        book = book.playNext(listOf(refs[6], refs[3]), picked, now = 2)!!.book
        bridge.sync(book, find)
        book = book.addTo(id, listOf(refs[7]))!!.book
        bridge.sync(book, find)
        book = book.move(id, 4, 0)
        bridge.sync(book, find)
        book = book.remove(id, book.current!!.items.last().uid)!!.book
        bridge.sync(book, find)
        book = book.toggleShuffle(Random(4))
        bridge.sync(book, find)
        assertEquals(uidsOf(book), port.loaded)
        assertEquals(playing, port.current)
        assertEquals(50_000L, port.positionMs)
        assertEquals(1, port.calls.count { it == "load" })
        assertEquals(0, port.calls.count { it == "seek" })
    }

    @Test
    fun `a queue that carries the song playing on a Camp's start loads nothing and the player plays on`() {
        var book = QueueBook().play(refs.take(5), 1, playlistSource, now = 1).book
        bridge.sync(book, find)
        port.positionMs = 50_000
        val playing = port.current
        book = book.adopt(QueueSource(SourceKind.CAMP, "camp-1", "Wren"), now = 2)!!.book
        bridge.sync(book, find)
        assertEquals(1, port.calls.count { it == "load" })
        assertEquals(listOf(playing), port.loaded)
        assertEquals(playing, port.current)
        assertEquals(50_000L, port.positionMs)
    }

    /** CR2: before CR1 an empty edit list made no engine calls; a batch of none would drop the crossfade's song waiting. */
    @Test
    fun `a change that leaves the player's songs as they are - a rename a tap inside the queue - hands the player no batch`() {
        var book = QueueBook().play(refs, 0, playlistSource, now = 1).book
        bridge.sync(book, find)
        book = book.rename(book.currentId!!, "Evening Set")
        bridge.sync(book, find)
        book = book.jump(book.currentId!!, 5, now = 2).book
        bridge.sync(book, find)
        assertEquals(emptyList<Int>(), port.batches)
        assertEquals(listOf("load", "seek"), port.calls)
    }

    @Test
    fun `a song starting Next or Previous only moves the place which the player has already so nothing goes to the bridge`() {
        var book = QueueBook().play(refs.take(6), 1, playlistSource, now = 1).book
        val id = book.currentId!!
        bridge.sync(book, find)
        // The player moves on, by itself or with Next and Previous, and the book follows it (the service's Follower), its
        // place saved too: the service hands the bridge none of these.
        listOf(2, 3, 2, 1).forEach { index ->
            val before = book
            port.index = index
            book = book.at(book.current!!.items[index].uid, now = 2L + index).place(index, 4_000)
            assertTrue(movedOnly(before, book), "song $index")
            bridge.sync(book, find)
        }
        assertEquals(listOf("load"), port.calls)
        // Anything else is more: a tap inside the queue (a jump), a Play next song starting (no longer waiting as one), an
        // edit, Shuffle, another queue.
        assertFalse(movedOnly(book, book.jump(id, 5, now = 9).book))
        val next = book.playNext(listOf(refs[7]), picked, now = 10)!!.book
        assertFalse(movedOnly(next, next.at(next.current!!.items[2].uid, now = 11)))
        assertFalse(movedOnly(book, book.move(id, 0, 5)))
        assertFalse(movedOnly(book, book.toggleShuffle(Random(2))))
        assertFalse(movedOnly(book, book.play(refs.take(3), 0, folderSource, now = 12).book))
    }

    @Test
    fun `a tap inside the queue moves the player there from the start`() {
        var book = QueueBook().play(refs, 0, playlistSource, now = 1).book
        bridge.sync(book, find)
        port.positionMs = 9_000
        book = book.jump(book.currentId!!, 5, now = 2).book
        bridge.sync(book, find)
        assertEquals(book.current!!.items[5].uid, port.current)
        assertEquals(0L, port.positionMs)
        assertEquals(listOf("load", "seek"), port.calls)
        // The player moving on by itself is followed in the book; nothing goes back to the player.
        book = book.at(book.current!!.items[6].uid, now = 3)
        port.index = 6
        bridge.sync(book, find)
        assertEquals(listOf("load", "seek"), port.calls)
    }

    @Test
    fun `removing the song playing goes on with the next one from its start`() {
        var book = QueueBook().play(refs.take(4), 1, playlistSource, now = 1).book
        bridge.sync(book, find)
        port.positionMs = 20_000
        book = book.remove(book.currentId!!, book.current!!.current!!.uid)!!.book
        bridge.sync(book, find)
        assertEquals(uidsOf(book), port.loaded)
        assertEquals(book.current!!.current!!.uid, port.current)
        assertEquals(0L, port.positionMs)
    }

    /** A pin, green on the old bridge too: a Media3 port keeps jumpAfterEdit's seek, so an edit's jump reaches it as before. */
    @Test
    fun `the queue's song taken out as the player already went on to the next one seeks that one from its start`() {
        var book = QueueBook().play(refs.take(4), 1, playlistSource, now = 1).book
        bridge.sync(book, find)
        // The player went on by itself; the book hears of it later.
        port.index = 2
        port.positionMs = 400
        val queue = assertNotNull(book.current)
        book = assertNotNull(book.remove(queue.id, assertNotNull(queue.current).uid)).book
        bridge.sync(book, find)
        assertEquals(listOf("load", "edit", "seek"), port.calls)
        assertEquals(assertNotNull(book.current?.current).uid, port.current)
        assertEquals(0L, port.positionMs)
    }

    @Test
    fun `the song playing moved to the trash with none after it stops the player before it moves once`() {
        var book = QueueBook().play(refs.take(3), 2, playlistSource, now = 1).book
        bridge.sync(book, find)
        port.positionMs = 20_000
        book = book.forget(setOf(refs[2].path))
        bridge.sync(book, find)
        // 3.1 (PL1): the player moves to the queue's song before the edit, never left on the song that goes.
        assertEquals(listOf("load", "stop", "seek", "edit"), port.calls)
        assertEquals(uidsOf(book), port.loaded)
        assertEquals(book.current!!.items.first().uid, port.current)
        assertEquals(0L, port.positionMs)
        // The same book again, or a queue loaded afresh, stops nothing.
        bridge.sync(book.place(1, 5_000), find)
        QueueBridge(port) { port.calls += "stop" }.sync(book, find)
        assertEquals(1, port.calls.count { it == "stop" })
    }

    /**
     * 3.1 (PL1): an edit taking the song the player is on made ExoPlayer go on with the next one, or with none end there
     * (STATE_ENDED), which the service took for the queue played to its end: that song's play heard to its end, a book's
     * last part finishing the book. The player now moves to the queue's song first, and only then the songs change.
     */
    @Test
    fun `the song playing taken out never goes from under the player which moves to the queue's song first`() {
        var book = QueueBook().play(refs.take(6), 1, playlistSource, now = 1).book
        bridge.sync(book, find)
        port.positionMs = 20_000
        // Remove from queue.
        book = book.remove(book.currentId!!, book.current!!.current!!.uid)!!.book
        bridge.sync(book, find)
        assertEquals(listOf("load", "seek", "edit"), port.calls)
        assertEquals(book.current!!.current!!.uid, port.current)
        assertEquals(0L, port.positionMs)
        // The trash, and a controller's remove.
        book = book.forget(setOf(book.current!!.current!!.song.path))
        bridge.sync(book, find)
        assertEquals(book.current!!.current!!.uid, port.current)
        book = book.removeUids(book.currentId!!, setOf(book.current!!.current!!.uid))
        bridge.sync(book, find)
        assertEquals(book.current!!.current!!.uid, port.current)
        assertEquals(uidsOf(book), port.loaded)
        assertEquals(0, port.taken)
        // A song after it each time: playing goes on.
        assertFalse("stop" in port.calls)
    }

    @Test
    fun `the song playing taken out with none after it stops the player at the queue's song never as if it had played to its end`() {
        // Remove from queue: the song before it waits, paused.
        var book = QueueBook().play(refs.take(4), 3, playlistSource, now = 1).book
        bridge.sync(book, find)
        port.positionMs = 20_000
        book = book.remove(book.currentId!!, book.current!!.current!!.uid)!!.book
        bridge.sync(book, find)
        assertEquals(listOf("load", "stop", "seek", "edit"), port.calls)
        assertEquals(book.current!!.current!!.uid, port.current)
        assertEquals(0L, port.positionMs)

        // A controller's remove of the last song, then its file gone from the phone: the queue's first song waits.
        book = book.removeUids(book.currentId!!, setOf(book.current!!.current!!.uid))
        bridge.sync(book, find)
        assertEquals(book.current!!.current!!.uid, port.current)
        missing += book.current!!.current!!.song.path
        bridge.sync(book, find)
        assertEquals(projection(book.current, find).single().uid, port.current)
        assertEquals(3, port.calls.count { it == "stop" })
        assertEquals(0, port.taken)

        // A book's last part: the same, so the book is never finished by it.
        val parts = QueueSource(SourceKind.BOOK, "book:harbour", "Harbour Glass")
        val bookPort = FakePort()
        val bookBridge = QueueBridge(bookPort, { Repeat.ALL }) { bookPort.calls += "stop" }
        var reading = QueueBook().play(refs.take(4), 3, parts, now = 1).book
        bookBridge.sync(reading, find)
        reading = reading.remove(reading.currentId!!, reading.current!!.current!!.uid)!!.book
        bookBridge.sync(reading, find)
        assertEquals(listOf("load", "stop", "seek", "edit"), bookPort.calls)
        assertEquals(0, bookPort.taken)
    }

    @Test
    fun `while a live Camp's follower drives the player only a song the person takes out stops it`() {
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        // Playing on as this phone's own in another Camp, begun before the queue was put on or with no sync since.
        val earlier = QueueSource(SourceKind.CAMP, "camp-0", "Auk")
        val removed = { book: QueueBook -> book.remove(book.currentId!!, book.current!!.current!!.uid)!!.book }
        val trashed = { book: QueueBook -> book.forget(setOf(book.current!!.current!!.song.path)) }
        val byController = { book: QueueBook -> book.removeUids(book.currentId!!, setOf(book.current!!.current!!.uid)) }
        val gone = { book: QueueBook -> book.also { missing += it.current!!.current!!.song.path } }
        val putOn = { book: QueueBook -> book.playAlong(refs[0], 0, book.current!!.source, now = 2).book.let { it.campNext(it.currentId!!, null) { false } ?: it } }
        for (following in listOf(true, false)) for (songs in listOf(1, 2)) for ((source, before) in listOf(playlistSource to "camp-1", camp to "camp-1", earlier to "camp-1", earlier to "camp-0")) {
            // Outside a Camp an emptied queue stops nothing here, and the live Camp's emptied queue is its follower's to see.
            val takenOut = songs == 2 || following && source != camp
            listOf(removed to takenOut, trashed to takenOut, byController to takenOut, gone to !following, putOn to (songs == 2 && !following)).forEachIndexed { i, (change, stops) ->
                missing.clear()
                val at = FakePort()
                var live = before
                val bridge = QueueBridge(at, following = { following }, liveCamp = { live }) { at.calls += "stop" }
                val book = QueueBook().play(refs.take(songs), songs - 1, source, now = 1).book
                bridge.sync(book, find)
                live = "camp-1"
                bridge.sync(change(book), find)
                assertEquals(stops, "stop" in at.calls, "change $i of $songs from ${source.key}, $before before, following $following: ${at.calls}")
            }
        }
    }

    @Test
    fun `their own queue emptied in a live Camp ends the wait for new details and stops once however often it is looked at`() {
        val versions = mutableMapOf<String, Int>()
        val waits = mutableListOf<Long?>()
        val bridge = QueueBridge(port, coverVersion = { versions[it] ?: 0 }, later = { waits += it }, following = { true }, liveCamp = { "camp-1" }) { port.calls += "stop" }
        val book = QueueBook().play(refs, 0, playlistSource, now = 1).book
        bridge.sync(book, find)
        // The first new cover goes at once, the next one waits.
        for (at in listOf(4, 5)) {
            versions[songs[at].path] = 1
            bridge.sync(book, find)
        }
        assertEquals(DETAILS_EVERY_MS, waits.last())
        port.calls.clear()

        val emptied = book.removeUids(book.currentId!!, uidsOf(book))
        repeat(2) { bridge.sync(emptied, find) }
        assertEquals(listOf("stop", "load"), port.calls)
        assertNull(waits.last())
    }

    @Test
    fun `with nothing after the song playing that leaves Repeat one stops the player too and Repeat all goes round`() {
        // Repeat one: no next song, as the player's Next reads it.
        repeat = Repeat.ONE
        var book = QueueBook().play(refs.take(6), 5, playlistSource, now = 1).book
        bridge.sync(book, find)
        book = book.forget(setOf(refs[5].path))
        bridge.sync(book, find)
        assertEquals(listOf("load", "stop", "seek", "edit"), port.calls)
        // Every song after it moved too.
        book = book.jump(book.currentId!!, 2, now = 2).book
        bridge.sync(book, find)
        book = book.forget(refs.drop(2).map { it.path }.toSet())
        bridge.sync(book, find)
        assertEquals(2, port.calls.count { it == "stop" })

        // Repeat all goes on with the first song, playing.
        repeat = Repeat.ALL
        book = QueueBook().play(refs.take(6), 5, playlistSource, now = 3).book
        val round = FakePort()
        val bridge = QueueBridge(round, { repeat }) { round.calls += "stop" }
        bridge.sync(book, find)
        book = book.forget(setOf(refs[5].path))
        bridge.sync(book, find)
        assertEquals(listOf("load", "seek", "edit"), round.calls)
        assertEquals(book.current!!.items.first().uid, round.current)
        assertEquals(0, port.taken + round.taken)
    }

    @Test
    fun `Repeat all goes round only to a song that is on this phone`() {
        val here = songs.take(2).mapIndexed { i, song -> Projected(i + 1L, song) }
        for (round in listOf(true, false)) {
            assertEquals(true, stopsAsItLeaves(listOf(3), 0, emptyList(), round), "none left here, round $round")
            assertEquals(!round, stopsAsItLeaves(listOf(1, 2, 3), 2, here, round), "two before it left, round $round")
            assertEquals(false, stopsAsItLeaves(listOf(3, 1, 2), 0, here, round), "two after it left, round $round")
        }
        // The second song stays in the queue and is not on the phone; the first is taken out, or its file goes too.
        for (following in listOf(false, true)) for (takenOut in listOf(true, false)) {
            missing.clear()
            missing += refs[1].path
            val at = FakePort()
            val bridge = QueueBridge(at, { Repeat.ALL }, following = { following }) { at.calls += "stop" }
            var book = QueueBook().play(refs.take(2), 0, playlistSource, now = 1).book
            bridge.sync(book, find)
            if (takenOut) book = book.remove(book.currentId!!, book.current!!.current!!.uid)!!.book else missing += refs[0].path
            bridge.sync(book, find)
            assertEquals(if (takenOut || !following) listOf("load", "stop", "load") else listOf("load", "load"), at.calls, "taken out $takenOut, following $following")
            assertEquals(emptyList(), at.loaded)
        }
    }

    @Test
    fun `under Repeat all the song playing leaving last stops a live Camp's queue and a book and goes round elsewhere`() {
        // The Repeat the player plays is the bridge's too (P-143): a live Camp's queue plays Repeat off.
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        val parts = QueueSource(SourceKind.BOOK, "book:harbour", "Harbour Glass")
        // An earlier Camp's queue while another Camp is live plays the Repeat as set, as it shuffles (sense fix round 1, F2).
        listOf(Triple(camp, "camp-1", true), Triple(camp, null, false), Triple(camp, "camp-2", false), Triple(playlistSource, "camp-1", false), Triple(parts, null, true)).forEach { (source, live, stops) ->
            var book = QueueBook().play(refs.take(4), 3, source, now = 1).book
            assertEquals(if (stops) Repeat.OFF else Repeat.ALL, repeatPlayed(book.current, Repeat.ALL, live), "$source live $live")
            assertEquals(if (stops) Repeat.OFF else Repeat.ONE, repeatPlayed(book.current, Repeat.ONE, live))
            val at = FakePort()
            val bridge = QueueBridge(at, { repeatPlayed(book.current, Repeat.ALL, live) }) { at.calls += "stop" }
            bridge.sync(book, find)
            book = book.remove(book.currentId!!, book.current!!.current!!.uid)!!.book
            bridge.sync(book, find)
            assertEquals(if (stops) listOf("load", "stop", "seek", "edit") else listOf("load", "seek", "edit"), at.calls, "$source live $live")
        }
    }

    /** 3.1 (PL1B, Grok review of PL1): the song the queue goes on with may be one the player does not hold yet. */
    @Test
    fun `the song playing taken out for a song the player does not hold yet loads the queue there never taking the song playing`() {
        // The second song is not on the phone: the player holds the others.
        missing += songs[1].path
        var book = QueueBook().play(refs.take(4), 0, playlistSource, now = 1).book
        bridge.sync(book, find)
        port.positionMs = 20_000
        // Its file is back as the song playing is taken out, so the queue goes on with it.
        missing -= songs[1].path
        book = book.remove(book.currentId!!, book.current!!.current!!.uid)!!.book
        bridge.sync(book, find)
        assertEquals(listOf("load", "load"), port.calls)
        assertEquals(uidsOf(book), port.loaded)
        assertEquals(book.current!!.items.first().uid, port.current)
        assertEquals(0L, port.positionMs)
        assertEquals(0, port.taken)
    }

    /** 3.1 (PL1B, Grok review of PL1): CR2's two threads, as the song the main thread sees playing is taken out. */
    @Test
    fun `the song playing taken out just after it ended keeps the song the player went on to playing`() {
        val threads = ThreadedPort()
        val bridge = QueueBridge(threads) { threads.playing = null }
        var book = QueueBook().play(refs.take(4), 1, playlistSource, now = 1).book
        bridge.sync(book, find)
        val next = threads.loaded[2]
        // The song ends on the playback thread; the main thread still sees it playing as Remove from queue comes.
        threads.moveOn()
        book = book.remove(book.currentId!!, book.current!!.current!!.uid)!!.book
        bridge.sync(book, find)
        assertEquals(next, threads.playing, "the song playing")
        assertFalse(threads.restarted, "started again")
        assertEquals(uidsOf(book), threads.loaded)
        assertEquals(next, threads.loaded[threads.index])
    }

    @Test
    fun `switching queues loads the other one at its place and nothing playing empties the player`() {
        var book = QueueBook().play(refs.take(3), 0, playlistSource, now = 1).book
        bridge.sync(book, find)
        book = book.play(refs.drop(3), 0, folderSource, now = 2).book.place(1, 3_000)
        bridge.sync(book, find)
        val albumQueue = book.recent.single()
        book = book.resume(albumQueue, now = 3).book
        bridge.sync(book, find)
        assertEquals(uidsOf(book), port.loaded)
        assertEquals(listOf("load", "load", "load"), port.calls)

        book = book.remove(albumQueue, book.current!!.items[0].uid)!!.book
        book = book.remove(albumQueue, book.current!!.items[0].uid)!!.book
        book = book.remove(albumQueue, book.current!!.items[0].uid)!!.book
        bridge.sync(book, find)
        assertEquals(emptyList<Long>(), port.loaded)
        assertEquals(-1, port.index)
    }

    @Test
    fun `a queue whose songs come later begins at its own place and so once they went and came back`() {
        missing += songs.map { it.path }
        val book = QueueBook().play(refs.take(5), 2, playlistSource, now = 1).book.place(2, 40_000)
        repeat(2) { bridge.sync(book, find) }
        assertEquals(listOf("load"), port.calls)
        missing.clear()
        bridge.sync(book, find)
        assertEquals(Triple(uidsOf(book), 2, 40_000L), Triple(port.loaded, port.index, port.positionMs))

        missing += songs.map { it.path }
        bridge.sync(book, find)
        assertEquals(emptyList<Long>(), port.loaded)
        missing.clear()
        bridge.sync(book, find)
        assertEquals(Triple(uidsOf(book), 2, 40_000L), Triple(port.loaded, port.index, port.positionMs))
    }

    @Test
    fun `a queue put on after the person emptied the last one starts at its own song and not at the old place`() {
        var book = QueueBook().play(refs.take(5), 3, playlistSource, now = 1).book.place(3, 40_000)
        bridge.sync(book, find)
        book = book.removeUids(book.currentId!!, uidsOf(book))
        bridge.sync(book, find)
        assertEquals(emptyList<Long>(), port.loaded)
        book = book.play(refs.take(5), 1, playlistSource, now = 2).book
        bridge.sync(book, find)
        assertEquals(Triple(uidsOf(book), 1, 0L), Triple(port.loaded, port.index, port.positionMs))
        assertEquals(listOf("load", "load", "load"), port.calls)
    }

    @Test
    fun `a Camp's songs put on one after the other load once and then the player only goes on to the next at its place`() {
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        var book = QueueBook().playAlong(refs[0], 20_000, camp, now = 1).book
        repeat(2) { bridge.sync(book, find) }
        assertEquals(20_000L, port.positionMs)
        book = book.playAlong(refs[1], 30_000, camp, now = 2).book
        bridge.sync(book, find)
        assertEquals(Triple(uidsOf(book), 1, 30_000L), Triple(port.loaded, port.index, port.positionMs))
        assertEquals(listOf("load", "edit", "seek"), port.calls)
    }

    @Test
    fun `the edits from any order to any other keep the current song and end in the order wanted`() {
        val random = Random(11)
        repeat(200) {
            val from = (1L..12L).shuffled(random).take(random.nextInt(2, 12))
            val current = from[random.nextInt(from.size)]
            val to = ((from - current).filter { random.nextBoolean() } + (20L..24L).filter { random.nextBoolean() } + current).shuffled(random)
            val fake = FakePort().apply {
                loaded = from
                index = from.indexOf(current)
            }
            edits(fake.loaded, to.map { Projected(it, songs[0]) })!!.forEach(fake::apply)
            assertEquals(to, fake.loaded)
            assertEquals(current, fake.current)
        }
    }

    @Test
    fun `a plan from any order to any other is a few edits keeps the song playing and hands moved files their new path`() {
        val random = Random(17)
        val elsewhere = "Music/Elsewhere/Paper Lantern.mp3"
        repeat(400) {
            val from = (1L..60L).shuffled(random).take(random.nextInt(1, 60))
            val playing = from[random.nextInt(from.size)]
            val stays = random.nextInt(4) != 0
            val others = (from - playing).filter { random.nextInt(5) != 0 } + (100L..110L).filter { random.nextBoolean() }
            // Small changes (the old order, a song or two out of place) and large ones (a shuffle).
            val all = others + listOfNotNull(playing.takeIf { stays })
            val rank = all.associateWith { uid -> from.indexOf(uid).takeIf { it >= 0 } ?: random.nextInt(60) }
            val to = if (random.nextBoolean()) all.shuffled(random) else all.sortedBy(rank::getValue)
            val handed = from.associateWith { if (random.nextInt(12) == 0) elsewhere else songs[0].path }
            val fake = FakePort().apply {
                loaded = from
                index = from.indexOf(playing)
                paths += handed
            }
            val plan = plan(from, to.map { Projected(it, songs[0]) }, playing, handed)
            if (plan == null) {
                assertTrue(!stays, "only a large change without the song playing loads again")
                return@repeat
            }
            assertTrue(plan.size <= MAX_EDITS, "${plan.size} edits")
            plan.forEach(fake::apply)
            assertEquals(to, fake.loaded)
            if (stays) assertEquals(playing, fake.current)
            assertEquals(to.map { songs[0].path }, to.map { fake.paths[it] })
        }
    }

    @Test
    fun `a song dragged from any place to any other is one move`() {
        val from = (1L..30L).toList()
        for (a in from.indices) for (b in from.indices) {
            if (a == b) continue
            val to = from.toMutableList().apply { add(b, removeAt(a)) }
            val fake = FakePort().apply {
                loaded = from
                index = 0
            }
            val edits = edits(from, to.map { Projected(it, songs[0]) })!!
            assertEquals(1, edits.size, "$a to $b")
            edits.forEach(fake::apply)
            assertEquals(to, fake.loaded)
        }
    }

    /** 3.1: Shuffle moves the song playing to the top; the player keeps playing it, never loading or seeking. */
    @Test
    fun `Shuffle with a song playing far into a long queue moves it first and it goes on from where it is`() {
        var book = QueueBook().play(shelf.map { it.ref }, 25, playlistSource, now = 1).book
        bridge.sync(book, findOnShelf)
        port.positionMs = 95_000
        val playing = port.current
        book = book.toggleShuffle(Random(9))
        bridge.sync(book, findOnShelf)
        assertEquals(projection(book.current, findOnShelf).map { it.uid }, port.loaded)
        assertEquals(0, port.index)
        assertEquals(playing, port.current)
        assertEquals(95_000L, port.positionMs)
        assertEquals(listOf("load"), port.calls.filter { it != "edit" })
    }

    /** CR2 (Codex review P1 on CR1): the main thread's place is behind the playback thread's at a song's end. */
    @Test
    fun `a Shuffle whose edits come just after the song playing ended keeps the song the player went on to playing`() {
        val threads = ThreadedPort()
        val bridge = QueueBridge(threads)
        var book = QueueBook().play(shelf.map { it.ref }, 9, playlistSource, now = 1).book
        bridge.sync(book, findOnShelf)
        val next = threads.loaded[10]
        // Song 10 ends on the playback thread as the edits come in; the main thread still sees it playing.
        threads.beforeBatch = threads::moveOn
        book = book.toggleShuffle(Random(3))
        bridge.sync(book, findOnShelf)
        assertEquals(next, threads.playing, "the song playing")
        assertFalse(threads.restarted, "started again")
        assertEquals(projection(book.current, findOnShelf).map { it.uid }, threads.loaded)
    }

    @Test
    fun `a large change whose edits come just after the song playing ended never stops the song the player went on to`() {
        val random = Random(23)
        repeat(400) { case ->
            val from = (1L..60L).shuffled(random).take(random.nextInt(30, 60))
            val repeatAll = random.nextBoolean()
            val at = if (random.nextInt(4) == 0) from.lastIndex else random.nextInt(from.size)
            val playing = from[at]
            val threads = ThreadedPort(repeatAll).apply { load(from.map { Projected(it, songs[0]) }, at, 0) }
            threads.moveOn()
            // The last song ended with Repeat off: playback is over, and no edit starts it again.
            val next = threads.playing ?: return@repeat
            val to = ((from - playing).filter { random.nextInt(5) != 0 } + (100L..110L).filter { random.nextBoolean() } + playing).shuffled(random)
            val projected = to.map { Projected(it, songs[0]) }
            assertNull(edits(from, projected, MAX_EDITS), "case $case is a large change")
            val plan = plan(from, projected, playing, from.associateWith { songs[0].path })!!
            assertTrue(plan.size <= MAX_EDITS, "case $case: ${plan.size} edits")
            threads.applyAll(plan)
            assertEquals(to, threads.loaded, "case $case: the player's songs")
            assertEquals(playing, threads.loaded[threads.index], "case $case: the song the main thread sees")
            if (next in to) {
                assertEquals(next, threads.playing, "case $case: the song playing")
                assertFalse(threads.restarted, "case $case: started again")
            } else {
                // The song it went on to left the queue: on with the song after the one playing in the new order.
                val after = to.getOrNull(to.indexOf(playing) + 1) ?: to.first().takeIf { repeatAll }
                assertEquals(after, threads.playing, "case $case: the song after the one that left")
            }
        }
    }

    // Play events

    private var wall = 1_000_000L
    private val events = mutableListOf<PlayEvent>()
    private val tracker = PlayTracker({ events += it }, wall = { wall })

    @Test
    fun `a play reports its start its position on play and pause and while playing its seeks and its end`() {
        tracker.start(refs[0], 180_001, positionMs = 0, playing = true)
        wall += 5_000
        tracker.position(5_000, playing = true)
        wall += 25_000
        tracker.position(30_000, playing = false)
        wall += 60_000
        tracker.position(30_000, playing = true)
        wall += 10_000
        tracker.seeked(40_000, 100_000)
        wall += 5_000
        tracker.end()
        val id = (events.first() as PlayEvent.Started).playId
        assertEquals(
            listOf(
                PlayEvent.Started(id, refs[0], 1_000_000, 180_001),
                PlayEvent.Position(id, refs[0], 1_000_000, 0, playing = true),
                PlayEvent.Position(id, refs[0], 1_005_000, 5_000, playing = true),
                PlayEvent.Position(id, refs[0], 1_030_000, 30_000, playing = false),
                PlayEvent.Position(id, refs[0], 1_090_000, 30_000, playing = true),
                PlayEvent.Seeked(id, refs[0], 1_100_000, 40_000, 100_000),
                PlayEvent.Ended(id, refs[0], 1_105_000, 100_000),
            ),
            events,
        )
    }

    @Test
    fun `a song that played to its end ends at its length a skipped one where it was and each play has its own id`() {
        tracker.start(refs[0], 180_001, positionMs = 0, playing = true)
        tracker.position(170_000, playing = true)
        wall += 10_000
        // The next song started by itself: the one before ended at its length.
        tracker.start(refs[1], 180_002, positionMs = 0, playing = true, ended = PlayEnd.FINISHED)
        tracker.position(12_000, playing = true)
        // Next was pressed: it ended where it was.
        tracker.start(refs[2], 180_003, positionMs = 0, playing = true)
        tracker.end(PlayEnd.FINISHED)
        tracker.end()
        tracker.position(1_000, playing = true)
        val ended = events.filterIsInstance<PlayEvent.Ended>()
        assertEquals(listOf(180_001L, 12_000L, 180_003L), ended.map { it.positionMs })
        assertEquals(listOf(refs[0], refs[1], refs[2]), ended.map { it.song })
        val ids = events.filterIsInstance<PlayEvent.Started>().map { it.playId }
        assertEquals(ids.distinct(), ids)
        assertEquals(3, ids.size)
        // Nothing after the end: no play to report on.
        assertTrue(events.last() is PlayEvent.Ended)
    }

    @Test
    fun `each play's start and how the play before it ended reach the counter`() {
        val picked = PlayStart(StartedBy.PICKED, SourceKind.ALBUM, shuffled = false, songKey = "low water 1|kit calloway|night ferry|90")
        val next = PlayStart(StartedBy.NEXT, SourceKind.ALBUM, shuffled = false, songKey = null)
        val auto = PlayStart(StartedBy.AUTO, SourceKind.ALBUM, shuffled = false, songKey = null)
        tracker.start(refs[0], 180_001, positionMs = 0, playing = true, start = picked)
        tracker.position(12_000, playing = true)
        tracker.start(refs[1], 180_002, positionMs = 0, playing = true, ended = PlayEnd.NEXT, start = next)
        tracker.position(170_000, playing = true)
        // Crossfade: the song going out counts as heard to its end, and is left where its fade began.
        tracker.start(refs[2], 180_003, positionMs = 0, playing = true, ended = PlayEnd.FINISHED, leftAtMs = 174_000, start = auto)
        tracker.position(3_000, playing = true)
        tracker.end(PlayEnd.STOPPED)

        assertEquals(listOf(picked, next, auto), events.filterIsInstance<PlayEvent.Started>().map { it.start })
        assertEquals(
            listOf(Triple(PlayEnd.NEXT, 12_000L, 12_000L), Triple(PlayEnd.FINISHED, 180_002L, 174_000L), Triple(PlayEnd.STOPPED, 3_000L, 3_000L)),
            events.filterIsInstance<PlayEvent.Ended>().map { Triple(it.how, it.positionMs, it.leftAtMs) },
        )
    }

    @Test
    fun `how a play ended and the next began come from the engine's word and the user's move to the song`() {
        // By itself: the song played to its end, and the next came on its own; one that waited from Play next was picked.
        assertEquals(PlayEnd.FINISHED to StartedBy.AUTO, playTurn(natural = true, move = null, playNext = false))
        assertEquals(PlayEnd.FINISHED to StartedBy.PICKED, playTurn(natural = true, move = null, playNext = true))
        // A move noted for the song that then came on by itself (Next as the song ended): the engine's word wins.
        assertEquals(PlayEnd.FINISHED to StartedBy.AUTO, playTurn(natural = true, move = Move.NEXT, playNext = false))
        assertEquals(PlayEnd.NEXT to StartedBy.NEXT, playTurn(natural = false, move = Move.NEXT, playNext = false))
        assertEquals(PlayEnd.NEXT to StartedBy.PICKED, playTurn(natural = false, move = Move.NEXT, playNext = true))
        assertEquals(PlayEnd.BACK to StartedBy.BACK, playTurn(natural = false, move = Move.BACK, playNext = false))
        assertEquals(PlayEnd.JUMP to StartedBy.PICKED, playTurn(natural = false, move = Move.PICK, playNext = false))
        // Shuffle, Resume, Play from start: the user picked the list, not its song.
        assertEquals(PlayEnd.JUMP to StartedBy.UNKNOWN, playTurn(natural = false, move = Move.START, playNext = false))
        // No move known: a song that could not be played, the song playing taken out of the queue, KJB starting.
        assertEquals(PlayEnd.UNKNOWN to StartedBy.UNKNOWN, playTurn(natural = false, move = null, playNext = false))
        assertEquals(PlayEnd.UNKNOWN to StartedBy.PICKED, playTurn(natural = false, move = null, playNext = true))
        // A suggestion's song (v4): a suggestion started it, unless the user picked that very song or put it next.
        assertEquals(PlayEnd.FINISHED to StartedBy.SUGGESTED, playTurn(natural = true, move = null, playNext = false, suggested = true))
        assertEquals(PlayEnd.NEXT to StartedBy.SUGGESTED, playTurn(natural = false, move = Move.NEXT, playNext = false, suggested = true))
        assertEquals(PlayEnd.JUMP to StartedBy.SUGGESTED, playTurn(natural = false, move = Move.START, playNext = false, suggested = true))
        assertEquals(PlayEnd.JUMP to StartedBy.PICKED, playTurn(natural = false, move = Move.PICK, playNext = false, suggested = true))
        assertEquals(PlayEnd.FINISHED to StartedBy.PICKED, playTurn(natural = true, move = null, playNext = true, suggested = true))
        // Left where a TV couldn't go on with it: no skip, and the next one began as it did.
        assertEquals(PlayEnd.UNKNOWN to StartedBy.NEXT, playTurn(natural = false, move = Move.NEXT, playNext = false, stuck = true))
        assertEquals(PlayEnd.UNKNOWN to StartedBy.PICKED, playTurn(natural = false, move = Move.PICK, playNext = false, stuck = true))
        assertEquals(PlayEnd.FINISHED to StartedBy.AUTO, playTurn(natural = true, move = null, playNext = false, stuck = true))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `while playing something runs every few seconds and stops on pause`() = runTest {
        val playing = MutableStateFlow(false)
        val ran = mutableListOf<Long>()
        val job = launch { repeatWhilePlaying(playing, 5_000) { ran += testScheduler.currentTime } }
        runCurrent()
        playing.value = true
        runCurrent()
        advanceTimeBy(12_000)
        playing.value = false
        runCurrent()
        advanceTimeBy(20_000)
        assertEquals(listOf(5_000L, 10_000L), ran)
        job.cancel()
    }

    // Saving the place

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the place is saved every 10 s while playing and on every pause`() = runTest {
        val playing = MutableStateFlow(false)
        val saved = mutableListOf<Long>()
        val job = launch { savePlaces(playing) { saved += testScheduler.currentTime } }
        runCurrent()
        assertEquals(emptyList<Long>(), saved)
        playing.value = true
        runCurrent()
        advanceTimeBy(25_000)
        playing.value = false
        runCurrent()
        assertEquals(listOf(10_000L, 20_000L, 25_000L), saved)
        advanceTimeBy(60_000)
        playing.value = true
        runCurrent()
        advanceTimeBy(10_001)
        assertEquals(listOf(10_000L, 20_000L, 25_000L, 95_000L), saved)
        job.cancel()
    }

    @Test
    fun `a song moved on the phone reaches the player at its new path and only that song is replaced`() {
        val elsewhere = songs[2].copy(ref = SongRef("Music/Moved/03 Paper Lantern 3.mp3", songs[2].ref.mediaStoreId))
        var moved = false
        val findMoved: (SongRef) -> Song? = { ref -> if (moved && ref.path in setOf(songs[2].path, elsewhere.path)) elsewhere else find(ref) }
        val book = QueueBook().play(refs, 0, playlistSource, now = 1).book
        bridge.sync(book, findMoved)
        val uids = port.loaded
        port.calls.clear()

        moved = true
        bridge.sync(book, findMoved)
        assertEquals(listOf("replace 2 ${elsewhere.path}"), port.calls)
        assertEquals(uids, port.loaded)
        // The queue taking the new path too (the next library read) changes nothing more.
        port.calls.clear()
        bridge.sync(book.refresh { ref -> if (ref.path == songs[2].path) elsewhere.ref else ref }, findMoved)
        assertEquals(emptyList<String>(), port.calls)
    }

    @Test
    fun `a song whose tags alone changed - a new title in Edit tags - is handed to the player again in place the song playing going on`() {
        val book = QueueBook().play(refs, 2, playlistSource, now = 1).book.place(2, 42_000)
        bridge.sync(book, find)
        val uids = port.loaded
        port.calls.clear()

        // The library read the songs again after the write: the session, the notification, the lock screen and the
        // widget show the new title, as for a new cover.
        val renamed = songs[2].copy(title = "Paper Lantern (live)")
        val findRenamed: (SongRef) -> Song? = { ref -> if (ref.path == renamed.path) renamed else find(ref) }
        bridge.sync(book, findRenamed)
        assertEquals(listOf("refresh 2 1"), port.calls)
        assertEquals(uids, port.loaded)
        assertEquals(2, port.index)
        assertEquals(42_000L, port.positionMs)

        // Read again with the same tags: nothing handed again.
        port.calls.clear()
        bridge.sync(book, findRenamed)
        assertEquals(emptyList<String>(), port.calls)
    }

    @Test
    fun `a song whose cover Covers and tags changed is handed to the player again in place the song playing going on`() {
        val versions = mutableMapOf<String, Int>()
        val bridge = QueueBridge(port, coverVersion = { versions[it] ?: 0 })
        var book = QueueBook().play(refs, 2, playlistSource, now = 1).book.place(2, 42_000)
        bridge.sync(book, find)
        val uids = port.loaded
        port.calls.clear()

        // Covers & tags gave songs 3 to 5 (3 playing) and song 7 a new cover: each run side by side handed again, in
        // one batch, never loaded or moved, so the session shows the new cover's uri and the song plays on.
        listOf(2, 3, 4, 6).forEach { versions[songs[it].path] = 1 }
        bridge.sync(book, find)
        assertEquals(listOf("refresh 2 3", "refresh 6 1"), port.calls)
        assertEquals(listOf(2), port.batches)
        assertEquals(uids, port.loaded)
        assertEquals(2, port.index)
        assertEquals(42_000L, port.positionMs)

        // Nothing changed since: nothing handed again.
        port.calls.clear()
        bridge.sync(book, find)
        assertEquals(emptyList<String>(), port.calls)

        // A queue edit and a new cover at once: the edits first, then the song refreshed at its place after them; a song
        // coming in is handed with its cover as it is now, never again.
        val id = book.currentId!!
        book = book.remove(id, book.current!!.items.first().uid)!!.book
        versions[songs[5].path] = 1
        bridge.sync(book, find)
        assertEquals(listOf("edit", "refresh 4 1"), port.calls)
        port.calls.clear()
        versions[songs[0].path] = 2
        book = book.addTo(id, listOf(refs[0]))!!.book
        bridge.sync(book, find)
        assertEquals(listOf("edit"), port.calls)
        assertEquals(uidsOf(book), port.loaded)
    }

    @Test
    fun `covers changed all over a long queue are handed again in one edit never one per song`() {
        val versions = mutableMapOf<String, Int>()
        val bridge = QueueBridge(port, coverVersion = { versions[it] ?: 0 })
        val book = QueueBook().play(shelf.map { it.ref }, 10, playlistSource, now = 1).book
        bridge.sync(book, findOnShelf)
        port.calls.clear()

        (1 until 38 step 2).forEach { versions[shelf[it].path] = 1 }
        bridge.sync(book, findOnShelf)

        // Nineteen runs apart: one refresh from the first to the last, the songs between taken as they are.
        assertEquals(listOf("refresh 1 37"), port.calls)
        assertEquals(10, port.index)
    }

    // A song that cannot be played

    @Test
    fun `a song that fails while a live Camp's follower drives the player is neither skipped nor stopped`() {
        // Camp sync audit, issue 8: a skip made the follower put the song back on, again and again; a stop read as the
        // member's own Pause and stepped them out.
        assertEquals(AfterError.Wait, afterError(next = 2, failedInARow = 1, size = 4, following = true))
        assertEquals(AfterError.Wait, afterError(next = -1, failedInARow = 1, size = 4, following = true))
        assertEquals(AfterError.Wait, afterError(next = 0, failedInARow = 1, size = 1, following = true))
    }

    @Test
    fun `after a song fails the player goes on with the song it would play next wrapping under Repeat all`() {
        assertEquals(AfterError.Skip(2), afterError(next = 2, failedInARow = 1, size = 4))
        // The last song failed with Repeat all: back to the first, never a stall past the end.
        assertEquals(AfterError.Skip(0), afterError(next = 0, failedInARow = 1, size = 4))
        // The last song failed with Repeat off: nothing follows.
        assertEquals(AfterError.Stop, afterError(next = -1, failedInARow = 1, size = 4))
    }

    @Test
    fun `when every song fails in a row the player stops with the error instead of going round for ever`() {
        val size = 3
        var at = 0
        val steps = (1..size).map { failed ->
            afterError(next = (at + 1) % size, failedInARow = failed, size = size).also { if (it is AfterError.Skip) at = it.index }
        }
        assertEquals(listOf(AfterError.Skip(1), AfterError.Skip(2), AfterError.Stop), steps)
        assertEquals(AfterError.Stop, afterError(next = 0, failedInARow = 1, size = 1))
    }

    @Test
    fun nextGoesOnToTheSongAfterAndFromTheLastToTheFirst() {
        val port = FakePort()
        port.toNext()
        assertEquals(-1, port.index)
        port.loaded = listOf(1, 2, 3)
        port.index = 1
        port.toNext()
        assertEquals(2, port.index)
        port.toNext()
        assertEquals(0, port.index)
    }

    @Test
    fun previousGoesToTheSongBeforeUntilThreeSecondsInThenStartsTheSongAgain() {
        val port = FakePort()
        port.toPrevious(Repeat.OFF)
        assertEquals(-1, port.index)
        port.loaded = listOf(1, 2, 3)
        fun from(index: Int, positionMs: Long, repeat: Repeat): Pair<Int, Long> {
            port.seek(index, positionMs)
            port.toPrevious(repeat)
            return port.index to port.positionMs
        }
        assertEquals(1 to 0L, from(2, 3_000, Repeat.OFF))
        assertEquals(2 to 0L, from(2, 3_001, Repeat.OFF))
        assertEquals(0 to 0L, from(0, 2_000, Repeat.ONE))
        assertEquals(2 to 0L, from(0, 2_000, Repeat.ALL))
        assertEquals(0 to 0L, from(0, 3_001, Repeat.ALL))
    }
}
