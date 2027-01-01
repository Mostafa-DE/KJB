package app.lyrify.player

import app.lyrify.SHARED_SOURCE_ROOTS
import app.lyrify.library.SongRef
import app.lyrify.library.search.searchSource
import app.lyrify.stats.StartedBy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

class QueuesTest {
    private fun song(name: String) = SongRef("/storage/emulated/0/Music/$name.mp3", mediaStoreId = name.hashCode().toLong())

    private val album = (1..6).map { song("Harbour Glass $it") }
    private val folder = (1..4).map { song("Rips $it") }
    private val albumSource = QueueSource(SourceKind.ALBUM, "album:harbour", "Harbour Glass")
    private val playlistSource = QueueSource(SourceKind.PLAYLIST, "playlist:harbour", "Harbour Glass")
    private val folderSource = QueueSource(SourceKind.FOLDER, "folder:Music/Rips", "Rips")
    private val picked = QueueSource(SourceKind.PICKED, "picked", "")

    private fun paths(queue: Queue?) = queue!!.items.map { it.song.path.substringAfterLast('/').removeSuffix(".mp3") }

    private fun currentName(book: QueueBook) = book.current!!.current!!.song.path.substringAfterLast('/').removeSuffix(".mp3")

    /** The album's songs as a playlist, playing at song [start] (an album's own queue starts there, wrapped round). */
    private fun playing(start: Int = 0): QueueBook = QueueBook().play(album, start, playlistSource, now = 1).book

    // Tapping a song

    @Test
    fun `a tap in the list the playing queue came from starts a new queue, and the one playing goes to Recent with its place and Play next songs`() {
        val book = playing(2).place(2, 61_000).playNext(listOf(folder[0]), picked, now = 2)!!.book
        val old = book.currentId!!
        val tapped = book.play(album, 4, playlistSource, now = 3)
        assertNotEquals(old, tapped.book.currentId)
        assertEquals((1..6).map { "Harbour Glass $it" }, paths(tapped.book.current))
        assertEquals("Harbour Glass 5", currentName(tapped.book))
        assertTrue(tapped.toRecent)
        assertEquals(listOf(old), tapped.book.recent)
        assertEquals(2, tapped.book.queue(old)!!.index)
        assertEquals(61_000L, tapped.book.queue(old)!!.positionMs)
        assertEquals(book.queue(old)!!.items, tapped.book.queue(old)!!.items)
    }

    @Test
    fun `a tap in another list starts a new queue there, and the old one goes to Recent with its place`() {
        val book = playing(2).place(2, 61_000)
        val old = book.currentId!!
        val tapped = book.play(folder, 1, folderSource, now = 5)
        assertTrue(tapped.toRecent)
        assertNotEquals(old, tapped.book.currentId)
        assertEquals("Rips 2", currentName(tapped.book))
        assertEquals(listOf(old), tapped.book.recent)
        assertEquals(2, tapped.book.queue(old)!!.index)
        assertEquals(61_000L, tapped.book.queue(old)!!.positionMs)
        assertEquals(5L, tapped.book.queue(old)!!.updatedAt)
    }

    @Test
    fun `a tap in the list a saved queue came from starts a new queue there, and the saved one keeps its place`() {
        var book = playing(0).place(2, 61_000).play(folder, 0, folderSource, now = 2).book
        val kept = book.recent.single()
        book = book.keep(kept).resume(kept, now = 3).book.playNext(listOf(folder[1]), picked, now = 4)!!.book.place(2, 75_000)
        val before = book.queue(kept)!!
        val tapped = book.play(album, 4, playlistSource, now = 5)
        assertNotEquals(kept, tapped.book.currentId)
        assertEquals("Harbour Glass 5", currentName(tapped.book))
        assertFalse(tapped.toRecent)
        assertEquals(before.copy(updatedAt = 5), tapped.book.queue(kept))
        assertEquals(listOf(kept), tapped.book.saved)
        assertFalse(kept in tapped.book.recent)
    }

    // A friend's Play along and Play it: one queue per friend, used again (user 2026-11-25)

    private val wrenSource = QueueSource(SourceKind.HUDDLE, "friend:wren", "Wren")
    private val juniperSource = QueueSource(SourceKind.HUDDLE, "friend:juniper", "Juniper")

    @Test
    fun `Play along with a friend makes their queue, at their place in the song, and the queue left goes to Recent`() {
        val book = playing(2)
        val old = book.currentId!!
        val along = book.playAlong(folder[0], 61_000, wrenSource, now = 2)
        assertTrue(along.toRecent)
        assertEquals(listOf(old), along.book.recent)
        assertEquals(listOf("Rips 1"), paths(along.book.current))
        assertEquals(61_000L, along.book.current!!.positionMs)
        assertTrue(along.book.current!!.from(wrenSource))
    }

    @Test
    fun `Play along again with the same friend and another song adds it to their queue and plays it there, never a second queue`() {
        val first = playing(2).playAlong(folder[0], 61_000, wrenSource, now = 2).book
        val theirs = first.currentId!!
        val again = first.playAlong(folder[1], 15_000, wrenSource, now = 3)
        assertEquals(theirs, again.book.currentId)
        assertEquals(listOf("Rips 1", "Rips 2"), paths(again.book.current))
        assertEquals("Rips 2", currentName(again.book))
        assertEquals(15_000L, again.book.current!!.positionMs)
        assertFalse(again.toRecent)
        assertEquals(first.recent, again.book.recent)
        assertTrue("the player goes there", again.book.jumps > first.jumps)
        // The same song again goes to where they are in it, never in twice.
        val same = again.book.playAlong(folder[1], 40_000, wrenSource, now = 4).book
        assertEquals(listOf("Rips 1", "Rips 2"), paths(same.current))
        assertEquals("Rips 2", currentName(same))
        assertEquals(40_000L, same.current!!.positionMs)
        assertTrue(same.jumps > again.book.jumps)
    }

    @Test
    fun `each song of a friend's has its place in their one queue, also one the user had added, and what the user adds has none`() {
        val first = playing(2).playAlong(folder[0], 0, wrenSource, now = 2).book
        val added = first.addTo(first.currentId!!, listOf(folder[1], folder[2]))!!.book
        assertEquals(listOf(0, null, null), added.current!!.items.map { it.sourceIndex })
        val along = added.playAlong(folder[3], 0, wrenSource, now = 3).book.playAlong(folder[1], 0, wrenSource, now = 4).book
        assertEquals("each song's place", listOf("Rips 1" to 0, "Rips 2" to 2, "Rips 3" to null, "Rips 4" to 1), paths(along.current).zip(along.current!!.items.map { it.sourceIndex }))
        // Played again it keeps its place.
        assertEquals(along.current!!.items, along.playAlong(folder[3], 0, wrenSource, now = 5).book.current!!.items)
        // A Camp's queue has none for a song that came later, as before.
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        assertEquals("a Camp's", listOf(0, null), playing(2).playAlong(folder[0], 0, camp, now = 2).book.playAlong(folder[1], 0, camp, now = 3).book.current!!.items.map { it.sourceIndex })
    }

    @Test
    fun `a Camp's start carries the song playing into the Camp's queue as the same item, and the queue left keeps its own copy in Recent`() {
        val book = playing(2)
        val old = book.currentId!!
        val item = book.current!!.current!!
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        val adopted = book.adopt(camp, now = 2)!!
        assertTrue(adopted.toRecent)
        assertEquals(listOf(old), adopted.book.recent)
        assertEquals(listOf(item), adopted.book.current!!.items)
        assertTrue(adopted.book.current!!.from(camp))
        val left = adopted.book.queues.first { it.id == old }
        assertEquals(paths(book.current), paths(left))
        assertTrue("no uid in two queues", left.items.none { it.uid == item.uid })
        assertNull("nothing playing, nothing carried", QueueBook().adopt(camp, now = 2))
    }

    @Test
    fun `a Camp's songs left at its End go to its queue in Recent, a new one there when it has none or plays now, the queue playing untouched`() {
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        // Started on a podcast, never in the Camp: no Camp queue was made.
        val podcast = playing(2)
        val left = podcast.campLeft(folder.take(2), camp, now = 3)
        assertEquals(podcast.current, left.current)
        val kept = left.queue(left.recent.first())!!
        assertTrue(kept.from(camp))
        assertEquals("Wren", kept.source.name)
        assertEquals(listOf("Rips 1", "Rips 2"), paths(kept))
        assertEquals(listOf(kept.id), left.others.map { it.id })
        // On its own in the Camp's queue ("On my own"): that queue plays on as it is, the Camp's songs in a new one.
        val along = playing(2).playAlong(folder[0], 61_000, camp, now = 2).book
        val own = along.campLeft(folder.drop(1), camp, now = 3)
        assertEquals(along.current, own.current)
        assertEquals(listOf("Rips 2", "Rips 3", "Rips 4"), paths(own.queue(own.recent.first())))
        // Its queue in Recent already: the songs go to its end, each once.
        val again = own.campLeft(folder, camp, now = 4)
        assertEquals(own.recent, again.recent)
        assertEquals(listOf("Rips 2", "Rips 3", "Rips 4", "Rips 1"), paths(again.queue(own.recent.first())))
        // One the user saved, out of Recent, stays as they kept it: the songs go to a new one in Recent.
        val saved = again.keep(own.recent.first())
        val apart = saved.campLeft(folder.take(1), camp, now = 5)
        assertEquals(saved.queue(own.recent.first()), apart.queue(own.recent.first()))
        assertEquals(listOf("Rips 1"), paths(apart.queue(apart.recent.first())))
    }

    @Test
    fun `a Camp's songs its host plays on with come where Play next puts them, wait as none, and say who chose them, in any queue and once stored`() {
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        val theirs = setOf(folder[1].path, folder[3].path)
        fun kinds(queue: Queue?, by: StartedBy = StartedBy.AUTO) = queue!!.items.filter { it.song in folder }.map { loggedKind(queue, it, by, liveCamp = null) }
        // In the Camp's queue, and in one of the host's own that still plays as it takes over and ends the Camp.
        for ((own, live) in listOf(SourceKind.PICKED to playing(2).playAlong(folder[0], 0, camp, now = 2).book.campNext("q2", folder[1]) { false }!!, SourceKind.PLAYLIST to playing(2).play(listOf(folder[0], album[0]), 0, playlistSource, now = 2).book)) {
            val ended = live.campEnd(folder, theirs, picked, now = 3)
            assertEquals("$own", listOf("Rips 1", "Rips 2", "Rips 3", "Rips 4"), paths(ended.current).take(4))
            assertTrue("$own, none waits", ended.current!!.items.none { it.playNext })
            val stored = QueuesJson.decode(QueuesJson.encode(ended))!!
            assertEquals("$own", listOf(own, SourceKind.CAMP, own, SourceKind.CAMP), kinds(stored.current))
            assertEquals("$own, tapped", List(4) { own }, kinds(stored.current, by = StartedBy.PICKED))
            // Play next goes before them, and one of them played next or added is the user's own.
            val next = stored.playNext(listOf(album[4], folder[3]), picked, now = 4)!!.book
            assertEquals("$own", listOf("Rips 1", "Harbour Glass 5", "Rips 4", "Rips 2", "Rips 3"), paths(next.current).take(5))
            val added = next.addTo(next.currentId!!, listOf(folder[1]))!!.book
            assertEquals("$own, added", next.current!!.items.map { it.uid }, added.current!!.items.map { it.uid })
            assertEquals("$own, added", List(4) { own }, kinds(added.current))
        }
        // Kept in Recent for a host on its own music.
        val left = playing(2).campLeft(folder, camp, now = 3, theirs).let { it.queue(it.recent.first()) }
        assertEquals("left", listOf(SourceKind.PICKED, SourceKind.CAMP, SourceKind.PICKED, SourceKind.CAMP), kinds(left))
    }

    @Test
    fun `a Camp's queue says of its song playing and its next one who chose them as they go in, and a Camp started from a queue knows which the user did not`() {
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        val along = playing(2).playAlong(folder[0], 0, camp, now = 2).book
        val live = along.campNext(along.currentId!!, folder[1]) { it == folder[1] }!!
        assertEquals(listOf(false, true), live.current!!.items.map { it.theirs })
        assertNull("so already: nothing changes", live.campNext(along.currentId!!, folder[1]) { it == folder[1] })
        assertEquals("played next by the user meanwhile", listOf(false, false), live.campNext(along.currentId!!, folder[1]) { false }!!.current!!.items.map { it.theirs })
        fun others(book: QueueBook) = book.current!!.run { items.filter(::othersChose).map { it.song } }
        assertEquals("a Camp that is over", listOf(folder[1]), others(live))
        val last = playing(0).current!!.items.last()
        val suggested = playing(0).let { it.suggest(it.currentId!!, listOf(last.uid to folder[1], last.uid to folder[2]), Suggested.AUTOPLAY) }
        assertEquals("suggestions", listOf(folder[1], folder[2]), others(suggested))
        val starts = suggested.jump(suggested.currentId!!, suggested.current!!.items.indexOfFirst { it.song == folder[1] }, now = 2).book
        assertEquals("suggestions, one playing and one next", listOf(true, true), starts.campNext(starts.currentId!!, folder[2]) { true }?.current?.items?.takeLast(2)?.map { it.theirs })
        assertEquals("one the user added", listOf(folder[2]), others(suggested.addTo(suggested.currentId!!, listOf(folder[1]))!!.book))
        val sent = playing(0).play(folder.take(2), 0, QueueSource(SourceKind.HUDDLE, "card-1", "Kit"), now = 2).book
        assertEquals("a friend's card", folder.take(2), others(sent.addTo(sent.currentId!!, listOf(folder[3]))!!.book))
        assertEquals("a list KJB suggested", folder.take(2), others(playing(0).play(folder.take(2), 0, QueueSource(SourceKind.SUGGESTIONS, "weekly", ""), now = 2).book))
    }

    @Test
    fun `a Camp's songs go into its one queue, each once, and another Camp has its own`() {
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        val first = playing(2).playAlong(folder[0], 61_000, camp, now = 2).book
        val theirs = first.currentId!!
        val next = first.playAlong(folder[1], 0, camp, now = 3).book.playAlong(folder[0], 0, camp, now = 4).book
        assertEquals(theirs, next.currentId)
        assertEquals(listOf("Rips 1", "Rips 2"), paths(next.current))
        assertEquals("Rips 1", currentName(next))
        assertNotEquals(theirs, next.playAlong(folder[1], 0, QueueSource(SourceKind.CAMP, "camp-2", "Wren"), now = 5).book.currentId)
    }

    @Test
    fun `a Camp's queue holds its song playing then exactly the Camp's next one, moved there when it played before, the song playing untouched`() {
        // Camp sync (cs1 item 1): KJB 4.3 only added a next song missing from the queue, at its end, so after an ADD the
        // song after the one playing was an old one, and it played at the song's end.
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        val along = playing(2).playAlong(folder[0], 61_000, camp, now = 2).book
        val id = along.currentId!!
        val book = along.campNext(id, folder[1]) { false }!!
        assertEquals(listOf("Rips 1", "Rips 2"), paths(book.current))
        val playingUid = book.current!!.current!!.uid
        // An ADD makes the Camp's next songs Rips 3 then Rips 2: Rips 3 is next, and Rips 2 no longer is.
        val added = book.campNext(id, folder[2]) { false }!!
        assertEquals(listOf("Rips 1", "Rips 3"), paths(added.current))
        assertEquals(playingUid, added.current!!.current!!.uid)
        assertEquals(61_000L, added.current!!.positionMs)
        assertEquals("no move of the player", book.jumps, added.jumps)
        assertNull("so already: nothing changes", added.campNext(id, folder[2]) { false })
        assertEquals("a mood kept there is off", added, added.moodOn().campNext(id, folder[2]) { false })
        // Rips 3 plays; Rips 1, played before, is next again: it moves there, the same song, never in twice.
        val later = added.playAlong(folder[2], 0, camp, now = 3).book
        val back = later.campNext(id, folder[0]) { false }!!
        assertEquals(listOf("Rips 3", "Rips 1"), paths(back.current))
        assertEquals("Rips 3", currentName(back))
        assertEquals(playingUid, back.current!!.items.last().uid)
        // No next song (the Camp's last, or one not on this phone yet): nothing after the song playing.
        val none = back.campNext(id, null) { false }!!
        assertEquals(listOf("Rips 3"), paths(none.current))
        assertNull("the song playing next again: the queue holds it once", none.campNext(id, folder[2]) { false })
        // The Camp's next song queued while it arrived (kjbfile://), then saved: the saved copy takes its place, not a
        // second one after it (Claude R1a').
        val arriving = SongRef("kjbfile://" + "f".repeat(22))
        val streamed = none.campNext(id, arriving) { false }!!
        assertEquals(listOf("Rips 3", "f".repeat(22)), paths(streamed.current))
        assertEquals(listOf("Rips 3", "Rips 4"), paths(streamed.campNext(id, folder[3]) { false }!!.current))
    }

    @Test
    fun `Shuffle leaves a Camp's queue in the Camp's order while that Camp is live, and shuffles it once the Camp is over`() {
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        val book = playing(2).playAlong(folder[0], 0, camp, now = 2).book.playAlong(folder[1], 0, camp, now = 3).book
        assertEquals(book, book.toggleShuffle(Random(7), liveCamp = "camp-1"))
        assertEquals(book, book.cycleShuffle(Random(7), liveCamp = "camp-1"))
        // The Camp over, its queue in Recent or played again is like any other (lead's ruling, 2026-11-26), also while
        // another Camp is live.
        for (live in listOf(null, "camp-2")) {
            val shuffled = book.toggleShuffle(Random(7), liveCamp = live).current!!
            assertTrue(live, shuffled.shuffled)
            assertEquals(listOf("Rips 2", "Rips 1"), paths(shuffled))
            assertEquals(ShuffleStep.SHUFFLE, book.cycleShuffle(Random(7), liveCamp = live).current!!.shuffleStep)
        }
    }

    @Test
    fun `Wren's Shuffle tap leaves the live Camp's queue as it is when it is already shuffled, and Smart shuffle comes once the Camp is over`() {
        // Sense fix round 2 (G1): the Shuffle to Smart shuffle step asks the live Camp too, as Off to Shuffle does.
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Auk")
        val shuffled = playing(2).playAlong(folder[0], 0, camp, now = 2).book.playAlong(folder[1], 0, camp, now = 3).book.toggleShuffle(Random(7))
        assertEquals(ShuffleStep.SHUFFLE, shuffled.current!!.shuffleStep)
        assertEquals(shuffled, shuffled.cycleShuffle(Random(7), liveCamp = "camp-1"))
        for (live in listOf(null, "camp-2")) assertEquals(ShuffleStep.SMART, shuffled.cycleShuffle(Random(7), liveCamp = live).current!!.shuffleStep)
    }

    @Test
    fun `a friend's queue from before, keyed by their play's time, is the one Play along takes up again`() {
        val old = playing(2).play(listOf(folder[0]), 0, QueueSource(SourceKind.HUDDLE, "wren:1700000000000", "Wren"), now = 2).book
        val before = old.currentId!!
        val left = old.play(album, 0, albumSource, now = 3).book
        val back = left.playAlong(folder[1], 5_000, wrenSource, now = 4).book
        assertEquals(before, back.currentId)
        assertEquals(listOf("Rips 1", "Rips 2"), paths(back.current))
        assertTrue(back.current!!.from(wrenSource))
        // Another friend's, whose id only starts the same, is not theirs.
        assertNotEquals(before, left.playAlong(folder[1], 0, QueueSource(SourceKind.HUDDLE, "friend:wre", "Wre"), now = 5).book.currentId)
    }

    @Test
    fun `a friend's queue left for another list comes back from Recent at their next Play along, the only one of theirs, and another friend has their own`() {
        val along = playing(2).playAlong(folder[0], 61_000, wrenSource, now = 2).book
        val theirs = along.currentId!!
        val left = along.play(album, 0, albumSource, now = 3).book
        val other = left.currentId!!
        // Renamed meanwhile: their queue goes by the name you see now.
        val back = left.playAlong(folder[1], 5_000, wrenSource.copy(name = "Wren Vale"), now = 4)
        assertEquals(theirs, back.book.currentId)
        assertEquals("Wren Vale", back.book.current!!.source.name)
        assertEquals(listOf("Rips 1", "Rips 2"), paths(back.book.current))
        assertEquals("Rips 2", currentName(back.book))
        assertEquals(5_000L, back.book.current!!.positionMs)
        assertTrue(back.toRecent)
        assertEquals(other, back.book.recent.first())
        assertEquals(1, back.book.listed.count { it.from(wrenSource) })
        val juniper = back.book.playAlong(folder[2], 0, juniperSource, now = 5).book
        assertNotEquals(theirs, juniper.currentId)
        assertEquals(listOf("Rips 3"), paths(juniper.current))
        assertEquals(1, juniper.listed.count { it.from(wrenSource) })
        assertEquals(1, juniper.listed.count { it.from(juniperSource) })
    }

    // Tapping a song of an album (user 2026-11-24)

    @Test
    fun `a tap on an album's song starts its queue there, the album's songs after it next, then the songs before it`() {
        val queue = QueueBook().play(album, 2, albumSource, now = 1).book.current!!
        assertEquals(listOf("Harbour Glass 3", "Harbour Glass 4", "Harbour Glass 5", "Harbour Glass 6", "Harbour Glass 1", "Harbour Glass 2"), paths(queue))
        assertEquals(0, queue.index)
        // Each song keeps its place in the album's list, and the queue stays the album's, in order: the play log's source.
        assertEquals(listOf(2, 3, 4, 5, 0, 1), queue.items.map { it.sourceIndex })
        assertEquals(albumSource, queue.source)
        assertFalse(queue.shuffled)
    }

    @Test
    fun `an album tapped at its first song plays in track order, at its last song wraps round, and a one-song album plays its song`() {
        val first = QueueBook().play(album, 0, albumSource, now = 1).book.current!!
        assertEquals((1..6).map { "Harbour Glass $it" }, paths(first))
        assertEquals(0, first.index)
        val last = QueueBook().play(album, 5, albumSource, now = 1).book.current!!
        assertEquals(listOf("Harbour Glass 6", "Harbour Glass 1", "Harbour Glass 2", "Harbour Glass 3", "Harbour Glass 4", "Harbour Glass 5"), paths(last))
        assertEquals(0, last.index)
        val one = QueueBook().play(listOf(song("Lone Pier")), 0, albumSource, now = 1).book.current!!
        assertEquals(listOf("Lone Pier"), paths(one))
        assertEquals(0, one.index)
    }

    @Test
    fun `a tap on any other list keeps the list's order and plays from the tapped song`() {
        SourceKind.entries.filter { it != SourceKind.ALBUM }.forEach { kind ->
            val queue = QueueBook().play(folder, 2, QueueSource(kind, "list", "Rips"), now = 1).book.current!!
            assertEquals("$kind", listOf("Rips 1", "Rips 2", "Rips 3", "Rips 4"), paths(queue))
            assertEquals("$kind", 2, queue.index)
        }
    }

    @Test
    fun `an album's Shuffle shuffles as any list's does, and Shuffle off on a tapped album brings its wrapped order back`() {
        val shuffled = QueueBook().shuffle(album, albumSource, Random(3), now = 1).book.current!!
        assertEquals(paths(QueueBook().shuffle(album, folderSource, Random(3), now = 1).book.current), paths(shuffled))
        assertEquals(0, shuffled.index)
        val round = QueueBook().play(album, 2, albumSource, now = 1).book.toggleShuffle(Random(1)).toggleShuffle(Random(1)).current!!
        assertEquals(listOf("Harbour Glass 3", "Harbour Glass 4", "Harbour Glass 5", "Harbour Glass 6", "Harbour Glass 1", "Harbour Glass 2"), paths(round))
        assertEquals(0, round.index)
    }

    @Test
    fun `a second tap on the album playing starts it again from that song, wrapped round, the queue before kept in Recent`() {
        val book = QueueBook().play(album, 2, albumSource, now = 1).book.playNext(listOf(folder[0]), picked, now = 2)!!.book
        val tapped = book.play(album, 4, albumSource, now = 3)
        assertEquals(listOf("Harbour Glass 5", "Harbour Glass 6", "Harbour Glass 1", "Harbour Glass 2", "Harbour Glass 3", "Harbour Glass 4"), paths(tapped.book.current))
        assertEquals(0, tapped.book.current!!.index)
        // The album's queue before goes to Recent as it was, the Play next song in it.
        assertEquals(listOf(book.currentId), tapped.book.recent)
        assertEquals(book.current!!.items, tapped.book.queue(book.currentId!!)!!.items)
        assertTrue(tapped.toRecent)
        // A song taken out of the album's queue and tapped again starts the album from it too.
        val removed = book.remove(book.currentId!!, book.current!!.items.first { it.song.path == album[4].path }.uid)!!.book
        assertEquals(paths(tapped.book.current), paths(removed.play(album, 4, albumSource, now = 3).book.current))
    }

    // Every queue left goes to Recent, the newest first, two from the same list too (user 2026-11-24)

    /** The songs of each queue in Recent from a list of [kind], newest first. */
    private fun recentFrom(book: QueueBook, kind: SourceKind) = book.recent.mapNotNull(book::queue).filter { it.source.kind == kind }.map(::paths)

    @Test
    fun `a new sort of the Songs tab starts a new queue in the order shown, and the old one stays in Recent`() {
        val byArtist = album.reversed()
        val first = QueueBook().play(album, 0, SongsTabSource, now = 1).book
        val sorted = first.play(byArtist, 2, SongsTabSource, now = 2)
        assertEquals(byArtist.map { it.path }, sorted.book.current!!.items.map { it.song.path })
        assertEquals("Harbour Glass 4", currentName(sorted.book))
        assertTrue(sorted.toRecent)
        assertEquals(listOf(first.currentId), sorted.book.recent)
        val later = sorted.book.play(folder, 0, folderSource, now = 3).book
        assertEquals(listOf(paths(sorted.book.current), paths(first.current)), recentFrom(later, SourceKind.SONGS))
    }

    @Test
    fun `a new filter of the Songs tab starts a new queue of the songs shown, and the old one stays in Recent`() {
        val synced = album.filterIndexed { i, _ -> i % 2 == 0 }
        val filtered = QueueBook().play(album, 1, SongsTabSource, now = 1).book.play(synced, 1, SongsTabSource, now = 2).book
        assertEquals(listOf("Harbour Glass 1", "Harbour Glass 3", "Harbour Glass 5"), paths(filtered.current))
        assertEquals("Harbour Glass 3", currentName(filtered))
        val later = filtered.play(folder, 0, folderSource, now = 3).book
        assertEquals(listOf(listOf("Harbour Glass 1", "Harbour Glass 3", "Harbour Glass 5"), (1..6).map { "Harbour Glass $it" }), recentFrom(later, SourceKind.SONGS))
    }

    @Test
    fun `two searches both stay in Recent, the newest first`() {
        var book = QueueBook().play(album.take(2), 0, searchSource("harbour"), now = 1).book
        book = book.play(folder.take(3), 1, searchSource("rips"), now = 2).book
        assertEquals(listOf("Rips 1", "Rips 2", "Rips 3"), paths(book.current))
        book = book.play(album, 0, albumSource, now = 3).book
        assertEquals(listOf(listOf("Rips 1", "Rips 2", "Rips 3"), listOf("Harbour Glass 1", "Harbour Glass 2")), recentFrom(book, SourceKind.SEARCH))
    }

    @Test
    fun `two multi-select Plays both stay in Recent, the newest first`() {
        var book = QueueBook().play(listOf(album[0], album[3]), 0, pickedSource("2 songs"), now = 1).book
        book = book.play(listOf(folder[2], folder[0], album[1]), 0, pickedSource("3 songs"), now = 2).book
        assertEquals(listOf("Rips 3", "Rips 1", "Harbour Glass 2"), paths(book.current))
        book = book.play(album, 0, albumSource, now = 3).book
        assertEquals(listOf(listOf("Rips 3", "Rips 1", "Harbour Glass 2"), listOf("Harbour Glass 1", "Harbour Glass 4")), recentFrom(book, SourceKind.PICKED))
    }

    @Test
    fun `two queues from the same playlist both stay in Recent with their places, and so does one its Shuffle followed`() {
        val first = playing(1).place(1, 20_000)
        val second = first.play(album, 3, playlistSource, now = 2).book.place(3, 40_000)
        val shuffled = second.shuffle(album, playlistSource, Random(4), now = 3).book
        assertEquals(listOf(second.currentId, first.currentId), shuffled.recent)
        assertEquals(3, shuffled.queues.size)
        assertEquals(1 to 20_000L, shuffled.queue(first.currentId!!)!!.let { it.index to it.positionMs })
        assertEquals(3 to 40_000L, shuffled.queue(second.currentId!!)!!.let { it.index to it.positionMs })
    }

    @Test
    fun `no place mints its own picked key, so songs picked by hand are one place`() {
        // Unit tests run in the module's folder.
        val minted = (listOf("src/main/java") + SHARED_SOURCE_ROOTS).flatMap { root -> File(root).walk().filter { it.extension == "kt" && it.readText().contains("\"picked:") } }.map { it.name }
        assertEquals(emptyList<String>(), minted)
    }

    @Test
    fun `the keys name the place, not its sort, filter, words or time`() {
        assertEquals(searchSource("harbour").key, searchSource("rips").key)
        assertEquals(pickedSource("2 songs").key, pickedSource("3 songs").key)
        assertEquals(QueueSource(SourceKind.SONGS, "songs", ""), SongsTabSource)
    }

    @Test
    fun `a queue never holds a song twice, so a list with repeats keeps the first of each`() {
        val list = listOf(album[0], album[1], album[0], album[2])
        val book = QueueBook().play(list, 2, albumSource, now = 1).book
        assertEquals(listOf("Harbour Glass 1", "Harbour Glass 2", "Harbour Glass 3"), paths(book.current))
        assertEquals("Harbour Glass 1", currentName(book))
    }

    // Play next and Add to queue

    @Test
    fun `Play next goes after the current song and the Play next songs still waiting, in the order added`() {
        val first = playing(0).playNext(listOf(folder[0]), picked, now = 2)!!.book
        val second = first.playNext(listOf(folder[1], folder[2]), picked, now = 3)!!.book
        assertEquals(
            listOf("Harbour Glass 1", "Rips 1", "Rips 2", "Rips 3", "Harbour Glass 2", "Harbour Glass 3", "Harbour Glass 4", "Harbour Glass 5", "Harbour Glass 6"),
            paths(second.current),
        )
        // Once a Play next song plays, it no longer waits: the next one goes after the two still waiting.
        val moved = second.at(second.current!!.items[1].uid, now = 4)
        val third = moved.playNext(listOf(folder[3]), picked, now = 5)!!.book
        assertEquals(listOf("Harbour Glass 1", "Rips 1", "Rips 2", "Rips 3", "Rips 4", "Harbour Glass 2"), paths(third.current).take(6))
    }

    @Test
    fun `Play next moves a song already in the queue instead of adding it twice, and leaves the current song alone`() {
        val book = playing(1)
        val edited = book.playNext(listOf(album[4], album[1]), picked, now = 2)!!
        assertEquals(listOf("Harbour Glass 1", "Harbour Glass 2", "Harbour Glass 5", "Harbour Glass 3", "Harbour Glass 4", "Harbour Glass 6"), paths(edited.book.current))
        assertEquals("Harbour Glass 2", currentName(edited.book))
        assertNull(book.playNext(listOf(album[1]), picked, now = 3))
        // Undo puts the songs back as they were.
        assertEquals(paths(book.current), paths(edited.book.restore(edited.queueId, edited.before).current))
    }

    @Test
    fun `Play next and Add to queue without a queue make one of the songs`() {
        val next = QueueBook().playNext(listOf(folder[0], folder[1]), picked, now = 1)!!
        assertEquals(listOf("Rips 1", "Rips 2"), paths(next.book.current))
        val added = QueueBook().addToCurrent(listOf(folder[2]), picked, now = 1)!!
        assertEquals(listOf("Rips 3"), paths(added.book.current))
        assertEquals(1, added.added)
    }

    @Test
    fun `adding to a queue skips the songs already there and says how many`() {
        val book = playing(0)
        val added = book.addTo(book.currentId!!, listOf(album[1], folder[0], folder[1], album[3], folder[0]))!!
        assertEquals(2, added.added)
        assertEquals(2, added.already)
        assertEquals(listOf("Rips 1", "Rips 2"), paths(added.book.current).takeLast(2))
        assertEquals(paths(book.current), paths(added.book.removeUids(added.queueId, added.uids).current))
        assertEquals(0, book.addTo(book.currentId!!, listOf(album[0]))!!.added)
    }

    @Test
    fun `editing a queue that is not playing changes it and nothing else`() {
        val book = playing(0).play(folder, 0, folderSource, now = 2).book
        val other = book.recent.single()
        val added = book.addTo(other, listOf(folder[3]))!!.book
        val moved = added.move(other, 0, 2)
        val removed = moved.remove(other, moved.queue(other)!!.items.last().uid)!!.book
        assertEquals(book.currentId, removed.currentId)
        assertEquals(book.current, removed.current)
        assertEquals(book.jumps, removed.jumps)
        assertEquals(listOf("Harbour Glass 2", "Harbour Glass 3", "Harbour Glass 1", "Harbour Glass 4", "Harbour Glass 5", "Harbour Glass 6"), paths(removed.queue(other)))
    }

    @Test
    fun `a new queue from Add to is saved and waits, under the name given`() {
        val book = playing(0)
        val made = book.newQueue("Road trip", folder, folderSource, now = 3)!!.book
        val queue = made.queue(made.saved.single())!!
        assertEquals("Road trip", queue.name)
        assertEquals(book.currentId, made.currentId)
        assertEquals(book.jumps, made.jumps)
        // Its own source: a tap in the folder starts a queue of its own, and the saved one stays.
        val tapped = made.play(folder, 0, folderSource, now = 4).book
        assertNotEquals(queue.id, tapped.currentId)
        assertTrue(queue.id in tapped.saved)
    }

    // Removing and moving

    @Test
    fun `removing the current song makes the next one current from its start, and Undo puts it back before it`() {
        val book = playing(2).place(2, 30_000)
        val removed = book.remove(book.currentId!!, book.current!!.current!!.uid)!!
        assertEquals("Harbour Glass 4", currentName(removed.book))
        assertEquals(0L, removed.book.current!!.positionMs)
        assertEquals(book.jumps + 1, removed.book.jumps)
        val back = removed.book.putBack(removed.queueId, removed.item, removed.at)
        assertEquals(paths(book.current), paths(back.current))
        assertEquals("Harbour Glass 4", currentName(back))
    }

    @Test
    fun `Undo of a remove in a shuffled queue puts the song back in the order Shuffle off restores too`() {
        val on = playing(0).toggleShuffle(Random(7))
        val gone = on.current!!.items.first { it.song == album[3] }
        val removed = on.remove(on.currentId!!, gone.uid)!!
        val back = removed.book.putBack(removed.queueId, removed.item, removed.at, removed.order)
        assertEquals(paths(on.current), paths(back.current))
        // Shuffle off: the album's own order, the song at its own place again rather than at the end.
        assertEquals((1..6).map { "Harbour Glass $it" }, paths(back.toggleShuffle(Random(7)).current))
    }

    @Test
    fun `Undo after Shuffle was turned off since the remove puts the song back at its place in the order`() {
        val on = playing(0).toggleShuffle(Random(7))
        val removed = on.remove(on.currentId!!, on.current!!.items.first { it.song == album[3] }.uid)!!
        val off = removed.book.toggleShuffle(Random(7))
        assertEquals((1..6).map { "Harbour Glass $it" }, paths(off.putBack(removed.queueId, removed.item, removed.at, removed.order).current))
    }

    @Test
    fun `Undo after Shuffle was turned on since the remove puts the song back where Shuffle off restores it`() {
        val book = playing(0)
        val removed = book.remove(book.currentId!!, book.current!!.items[3].uid)!!
        val back = removed.book.toggleShuffle(Random(7)).let { on -> on.putBack(removed.queueId, removed.item, removed.at, removed.order) }
        assertEquals(6, back.current!!.items.size)
        assertEquals((1..6).map { "Harbour Glass $it" }, paths(back.toggleShuffle(Random(7)).current))
    }

    /** Shuffle on at song [start] of the album, Play next [next], [gone] removed, Shuffle off, then the remove's Undo. */
    private fun undoneAfterShuffleOff(start: Int, next: List<SongRef>, gone: SongRef): QueueBook {
        val on = playing(start).toggleShuffle(Random(7)).playNext(next, picked, now = 2)!!.book
        val removed = on.remove(on.currentId!!, on.current!!.items.first { it.song == gone }.uid)!!
        return removed.book.toggleShuffle(Random(7)).putBack(removed.queueId, removed.item, removed.at, removed.order)
    }

    @Test
    fun `Undo after a Play next while shuffled, a remove and Shuffle off puts the song back after the Play next song, where it was`() {
        val back = undoneAfterShuffleOff(0, listOf(folder[0]), album[3])
        assertEquals(listOf("Harbour Glass 1", "Rips 1") + (2..6).map { "Harbour Glass $it" }, paths(back.current))
        assertEquals("Harbour Glass 1", currentName(back))
    }

    @Test
    fun `Undo after two Play next songs while shuffled, a remove and Shuffle off puts the song back after both`() {
        val back = undoneAfterShuffleOff(0, listOf(folder[0], folder[1]), album[3])
        assertEquals(listOf("Harbour Glass 1", "Rips 1", "Rips 2") + (2..6).map { "Harbour Glass $it" }, paths(back.current))
        assertEquals("Harbour Glass 1", currentName(back))
    }

    @Test
    fun `Undo after a Play next while shuffled and Shuffle off puts a song from before the song playing back where it was`() {
        val back = undoneAfterShuffleOff(3, listOf(folder[0]), album[1])
        assertEquals((1..4).map { "Harbour Glass $it" } + listOf("Rips 1", "Harbour Glass 5", "Harbour Glass 6"), paths(back.current))
        assertEquals(3, back.current!!.index)
    }

    @Test
    fun `Undo after a Play next while shuffled and Shuffle off puts the song right after the song playing, or the last, back after the Play next song`() {
        listOf(album[4], album[5]).forEach { gone ->
            val back = undoneAfterShuffleOff(3, listOf(folder[0]), gone)
            assertEquals((1..4).map { "Harbour Glass $it" } + listOf("Rips 1", "Harbour Glass 5", "Harbour Glass 6"), paths(back.current))
            assertEquals(3, back.current!!.index)
        }
    }

    @Test
    fun `Undo after a Play next since the remove puts the song back after the Play next song, where it was`() {
        val book = playing(0)
        val removed = book.remove(book.currentId!!, book.current!!.items[3].uid)!!
        val next = removed.book.playNext(listOf(folder[0]), picked, now = 2)!!.book
        val back = next.putBack(removed.queueId, removed.item, removed.at, removed.order)
        assertEquals(listOf("Harbour Glass 1", "Rips 1") + (2..6).map { "Harbour Glass $it" }, paths(back.current))
        assertEquals("Harbour Glass 1", currentName(back))
    }

    @Test
    fun `Undo after the song that followed it was dragged to the top puts the song back after the one before it`() {
        val book = playing(0)
        val removed = book.remove(book.currentId!!, book.current!!.items[4].uid)!!
        val dragged = removed.book.move(removed.queueId, 4, 0)
        val back = dragged.putBack(removed.queueId, removed.item, removed.at, removed.order)
        assertEquals(listOf("Harbour Glass 6") + (1..5).map { "Harbour Glass $it" }, paths(back.current))
        assertEquals("Harbour Glass 1", currentName(back))
    }

    @Test
    fun `Undo of the last song after its Play next song started puts it back after that song, which plays on`() {
        val book = playing(4)
        val removed = book.remove(book.currentId!!, book.current!!.items[5].uid)!!
        val next = removed.book.playNext(listOf(folder[0]), picked, now = 2)!!.book
        val started = next.at(next.current!!.items.last().uid, now = 3)
        val back = started.putBack(removed.queueId, removed.item, removed.at, removed.order)
        assertEquals((1..5).map { "Harbour Glass $it" } + listOf("Rips 1", "Harbour Glass 6"), paths(back.current))
        assertEquals("Rips 1", currentName(back))
    }

    @Test
    fun `Undo of the last song puts it back after the mood's songs that came in after the song playing`() {
        val book = playing(4).moodOn()
        val removed = book.remove(book.currentId!!, book.current!!.items[5].uid)!!
        val fed = removed.book.moodAhead(removed.queueId, listOf(song("Glass Steps")), keep = 0)
        val back = fed.putBack(removed.queueId, removed.item, removed.at, removed.order)
        assertEquals((1..5).map { "Harbour Glass $it" } + listOf("Glass Steps", "Harbour Glass 6"), paths(back.current))
    }

    @Test
    fun `Undo after the song was played next or added again leaves it there once`() {
        val book = playing(0)
        val removed = book.remove(book.currentId!!, book.current!!.items[3].uid)!!
        val next = removed.book.playNext(listOf(album[3]), picked, now = 2)!!.book
        assertEquals(paths(next.current), paths(next.putBack(removed.queueId, removed.item, removed.at, removed.order).current))
        val added = removed.book.addToCurrent(listOf(album[3]), picked, now = 2)!!.book
        assertEquals(paths(added.current), paths(added.putBack(removed.queueId, removed.item, removed.at, removed.order).current))
    }

    @Test
    fun `removing the last song takes the queue with it`() {
        val book = QueueBook().play(listOf(folder[0]), 0, folderSource, now = 1).book
        val removed = book.remove(book.currentId!!, book.current!!.items.single().uid)!!
        assertTrue(removed.queueGone)
        assertNull(removed.book.currentId)
        assertTrue(removed.book.queues.isEmpty())
    }

    @Test
    fun `moving a song keeps the current song current`() {
        val book = playing(1)
        val moved = book.move(book.currentId!!, 1, 4)
        assertEquals("Harbour Glass 2", currentName(moved))
        assertEquals(4, moved.current!!.index)
    }

    @Test
    fun `a controller moving several songs at once moves them all, and the current song stays current`() {
        val book = playing(1)
        val numbers = { queue: Queue? -> paths(queue).map { it.removePrefix("Harbour Glass ").toInt() } }
        val up = controllerMove(book, book.current!!.items.map { it.uid }, fromIndex = 3, toIndex = 5, newIndex = 1)
        assertEquals(listOf(1, 4, 5, 2, 3, 6), numbers(up.current))
        assertEquals("Harbour Glass 2", currentName(up))
        val down = controllerMove(up, up.current!!.items.map { it.uid }, fromIndex = 0, toIndex = 2, newIndex = 4)
        assertEquals(listOf(5, 2, 3, 6, 1, 4), numbers(down.current))
        assertEquals("Harbour Glass 2", currentName(down))
        // One song, as before.
        val one = controllerMove(down, down.current!!.items.map { it.uid }, fromIndex = 5, toIndex = 6, newIndex = 0)
        assertEquals(listOf(4, 5, 2, 3, 6, 1), numbers(one.current))
    }

    // Recent and Saved

    @Test
    fun `Recent keeps the 25 left last, the oldest going first, and a list played again keeps its queue before`() {
        assertEquals(25, QueueBook.MAX_RECENT)
        var book = QueueBook()
        (1..28).forEach { n -> book = book.play(listOf(song("Loose $n")), 0, QueueSource(SourceKind.SEARCH, "search:$n", "$n"), now = n.toLong()).book }
        assertEquals(25, book.recent.size)
        assertEquals("search:27", book.queue(book.recent.first())!!.source.key)
        assertEquals("search:3", book.queue(book.recent.last())!!.source.key)
        assertEquals(26, book.queues.size)
        // The same search again: a new queue, the one from before still in Recent, the oldest gone.
        book = book.play(listOf(song("Loose 5")), 0, QueueSource(SourceKind.SEARCH, "search:5", "5"), now = 40).book
        val searched = book.recent.map { book.queue(it)!!.source.key }
        assertEquals("search:5", book.current!!.source.key)
        assertTrue("search:5" in searched)
        assertFalse("search:3" in searched)
        assertEquals(25, searched.size)
    }

    @Test
    fun `Recent keeps at most 20,000 songs in all, its oldest queues going first, the newest always kept`() {
        assertEquals(20_000, QueueBook.MAX_RECENT_SONGS)
        val shelf = (1..7_000).map { song("Long Shelf $it") }
        var book = QueueBook()
        (1..4).forEach { n -> book = book.play(shelf, n, SongsTabSource, now = n.toLong()).book }
        // Three left: 21,000 songs, so the first goes; the playing queue does not count.
        assertEquals(listOf("q3", "q2"), book.recent)
        assertEquals(listOf("q2", "q3", "q4"), book.queues.map { it.id })
        // A queue over the budget on its own stays while it is the newest, and goes once another follows it.
        book = book.play(shelf + (1..14_000).map { song("Far Shelf $it") }, 0, SongsTabSource, now = 5).book.play(album, 0, albumSource, now = 6).book
        assertEquals(listOf("q5"), book.recent)
        book = book.play(folder, 0, folderSource, now = 7).book
        assertEquals(listOf("q6"), book.recent)
        // A saved queue does not count either: a kept 7,000-song queue stays, and Recent still holds two of them.
        book = book.play(shelf, 0, SongsTabSource, now = 8).book.let { it.keep(it.currentId!!) }
        (9..12).forEach { n -> book = book.play(shelf, 1, SongsTabSource, now = n.toLong()).book }
        assertEquals(listOf("q8"), book.saved)
        assertEquals(listOf("q11", "q10"), book.recent)
    }

    @Test
    fun `Recent's budget keeps queues up to exactly 20,000 songs, and never fewer than the newest`() {
        val sizes = mapOf("a" to 7_000, "b" to 13_000, "c" to 1, "big" to 30_000)
        assertEquals(listOf("a", "b"), recentKept(listOf("a", "b", "c")) { sizes.getValue(it) })
        assertEquals(listOf("big"), recentKept(listOf("big", "a")) { sizes.getValue(it) })
        assertEquals(emptyList<String>(), recentKept(emptyList<String>()) { sizes.getValue(it) })
    }

    @Test
    fun `a book's queue left for music or another book is never kept in Recent, the music queue before it is`() {
        val parts = (1..3).map { song("Lantern Road $it") }
        val lanternRoad = QueueSource(SourceKind.BOOK, "/storage/emulated/0/Audiobooks/Lantern Road/|Lantern Road", "Lantern Road")
        val tideChart = QueueSource(SourceKind.BOOK, "/storage/emulated/0/Audiobooks/Tide Chart.m4b", "Tide Chart")
        val music = playing(0)
        val musicId = music.currentId!!
        val reading = music.play(parts, 1, lanternRoad, now = 2).book
        assertEquals(listOf(musicId), reading.recent)

        // Another book, then music: neither book waits in Recent; books.json keeps their places for the Continue row.
        val other = reading.play(listOf(song("Tide Chart")), 0, tideChart, now = 3)
        val back = other.book.play(folder, 0, folderSource, now = 4)

        assertFalse(other.toRecent)
        assertFalse(back.toRecent)
        assertEquals(listOf(musicId), back.book.recent)
        assertEquals(listOf(playlistSource.key, folderSource.key), back.book.queues.map { it.source.key })
        // Resume of a recent queue from a book leaves no book behind either.
        val resumed = back.book.play(parts, 0, lanternRoad, now = 5).book.resume(musicId, now = 6).book
        assertEquals(listOf(SourceKind.FOLDER), resumed.recent.map { resumed.queue(it)!!.source.kind })
    }

    @Test
    fun `Keep moves a recent queue to Saved, where it never drops off and never goes to Recent`() {
        var book = playing(0).play(folder, 0, folderSource, now = 2).book
        val kept = book.recent.single()
        book = book.keep(kept)
        assertEquals(listOf(kept), book.saved)
        assertTrue(book.recent.isEmpty())
        // Resumed then left again: it stays in Saved, its place updated.
        book = book.resume(kept, now = 3).book.place(3, 12_000)
        book = book.play(folder, 2, folderSource, now = 4).book
        assertEquals(listOf(kept), book.saved)
        assertFalse(kept in book.recent)
        assertEquals(3, book.queue(kept)!!.index)
        assertEquals(12_000L, book.queue(kept)!!.positionMs)
        (1..15).forEach { n -> book = book.play(listOf(song("Loose $n")), 0, QueueSource(SourceKind.SEARCH, "search:$n", "$n"), now = 10L + n).book }
        assertTrue(kept in book.saved)
        assertTrue(book.queue(kept) != null)
    }

    @Test
    fun `Rename names a queue, and a blank name changes nothing`() {
        val book = playing(0)
        val id = book.currentId!!
        assertEquals("Sunday chores", book.rename(id, "  Sunday chores ").queue(id)!!.name)
        assertEquals(book, book.rename(id, "   "))
    }

    @Test
    fun `Delete removes only the queue, never the one playing`() {
        val book = playing(0).play(folder, 0, folderSource, now = 2).book
        val other = book.recent.single()
        val deleted = book.delete(other)
        assertNull(deleted.queue(other))
        assertTrue(deleted.recent.isEmpty())
        assertEquals(book, book.delete(book.currentId!!))
        val saved = book.keep(other).delete(other)
        assertTrue(saved.saved.isEmpty())
    }

    @Test
    fun `Undo of Delete puts the queue back where it was, in Saved or in Recent, and only once`() {
        var book = playing(0).play(folder, 0, folderSource, now = 2).book
        val recent = book.recent.single()
        book = book.play(listOf(song("Loose 1")), 0, QueueSource(SourceKind.SEARCH, "search:loose", "loose"), now = 3).book
        assertEquals(2, book.recent.size)
        val kept = book.recent.first()
        book = book.keep(kept)
        val before = book

        val fromRecent = book.deleted(recent)!!
        assertNull(fromRecent.book.queue(recent))
        assertEquals(before, fromRecent.book.undelete(fromRecent))
        val fromSaved = book.deleted(kept)!!
        assertTrue(fromSaved.book.saved.isEmpty())
        assertEquals(before, fromSaved.book.undelete(fromSaved))
        // A second Undo, or one after the queue came back, changes nothing.
        assertEquals(before, before.undelete(fromSaved))
        // The queue playing is never deleted.
        assertNull(book.deleted(book.currentId!!))
        assertNull(book.deleted("q999"))
    }

    @Test
    fun `Undo of Delete brings back exactly the queue deleted, never taking another, even once Recent has filled again`() {
        var book = playing(0)
        (1..QueueBook.MAX_RECENT).forEach { n -> book = book.play(listOf(song("Loose $n")), 0, QueueSource(SourceKind.SEARCH, "search:$n", "$n"), now = 1L + n).book }
        assertEquals(QueueBook.MAX_RECENT, book.recent.size)
        val first = book.recent.first()
        val gone = book.deleted(first)!!
        // Another queue joins Recent before Undo: Recent is full again.
        val refilled = gone.book.play(listOf(song("Late")), 0, QueueSource(SourceKind.SEARCH, "search:late", "late"), now = 50).book
        assertEquals(QueueBook.MAX_RECENT, refilled.recent.size)
        val undone = refilled.undelete(gone)
        assertEquals(gone.queue, undone.queue(first))
        assertEquals(first, undone.recent.first())
        // Every queue there was is still there, as it was.
        refilled.queues.forEach { assertEquals(it, undone.queue(it.id)) }
        assertEquals(refilled.recent, undone.recent - first)
        assertEquals(refilled.saved, undone.saved)
        assertEquals(refilled.currentId, undone.currentId)
    }

    // Pin, Clear all and Select on the Queues page (PQ1, user feedback 2026-11-25 items 88 and 89)

    /** The album playing, with three queues left before it in Recent: Rips, then two searches, the newest first. */
    private fun withOthers(): QueueBook {
        var book = QueueBook().play(folder, 0, folderSource, now = 1).book
        (1..2).forEach { n -> book = book.play(listOf(song("Loose $n")), 0, QueueSource(SourceKind.SEARCH, "search:$n", "$n"), now = 1L + n).book }
        return book.play(album, 0, albumSource, now = 10).book
    }

    @Test
    fun `Pin keeps a queue as Saved does and marks it, Unpin puts it back in Recent by when it last played, and the queue playing is never pinned`() {
        val book = withOthers()
        val rips = book.others.last().id
        val pinned = book.pin(rips)
        assertEquals(listOf(rips), pinned.pinned)
        assertTrue(rips in pinned.saved)
        assertFalse(rips in pinned.recent)
        assertEquals(book.others.map { it.id }.toSet(), pinned.others.map { it.id }.toSet())
        // Pinned again, or the queue playing, or one that is gone: nothing changes.
        assertEquals(pinned, pinned.pin(rips))
        assertEquals(book, book.pin(book.currentId!!))
        assertEquals(book, book.pin("q999"))
        // Unpinned, it is back in Recent, no longer kept, at its place by when it last played: the oldest, so the last.
        val unpinned = pinned.unpin(rips)
        assertTrue(unpinned.pinned.isEmpty())
        assertFalse(rips in unpinned.saved)
        assertEquals(book.recent, unpinned.recent)
        assertEquals(unpinned, unpinned.unpin(rips))
    }

    @Test
    fun `Unpin with Recent full takes no other queue, and the next queue joining ages the unpinned one out first`() {
        var book = withOthers()
        val rips = book.others.last().id
        book = book.pin(rips)
        (1..QueueBook.MAX_RECENT).forEach { n -> book = book.play(listOf(song("Late $n")), 0, QueueSource(SourceKind.SEARCH, "search:late$n", "late $n"), now = 20L + n).book }
        assertEquals(QueueBook.MAX_RECENT, book.recent.size)
        val unpinned = book.unpin(rips)
        // One past the cap, as Undo of a Delete holds it, never a queue gone unasked.
        assertEquals(book.recent + rips, unpinned.recent)
        val next = unpinned.play(listOf(song("Later")), 0, QueueSource(SourceKind.SEARCH, "search:later", "later"), now = 100).book
        assertEquals(QueueBook.MAX_RECENT, next.recent.size)
        assertNull(next.queue(rips))
    }

    @Test
    fun `a pinned queue never drops off Recent's end, plays and comes back pinned, and goes with Delete`() {
        var book = withOthers()
        val rips = book.others.last().id
        book = book.pin(rips)
        (1..QueueBook.MAX_RECENT + 2).forEach { n -> book = book.play(listOf(song("Late $n")), 0, QueueSource(SourceKind.SEARCH, "search:late$n", "late $n"), now = 20L + n).book }
        assertEquals(listOf(rips), book.pinned)
        assertTrue(book.queue(rips) != null)
        // Played, it shows as the queue playing; left again, it is still pinned.
        book = book.resume(rips, now = 60).book.play(album, 1, albumSource, now = 61).book
        assertEquals(listOf(rips), book.pinned)
        assertFalse(rips in book.recent)
        val deleted = book.deleted(rips)!!
        assertTrue(deleted.book.pinned.isEmpty())
        assertEquals(book, deleted.book.undelete(deleted))
    }

    @Test
    fun `Clear all deletes every other queue but the pinned ones and the one playing, and Undo puts each back where it was`() {
        val book = withOthers()
        val (rips, older, newer) = book.others.map { it.id }.reversed()
        val pinned = book.pin(older)
        assertEquals(listOf(newer, rips), pinned.clearable)
        val cleared = pinned.deletedAll(pinned.clearable)!!
        assertEquals(listOf(pinned.currentId, older), cleared.book.listed.map { it.id })
        assertEquals(listOf(older), cleared.book.pinned)
        assertEquals(2, cleared.gone.size)
        assertEquals(pinned, cleared.book.undeleteAll(cleared))
        // Nothing to clear: nothing happens.
        assertTrue(cleared.book.clearable.isEmpty())
        assertNull(cleared.book.deletedAll(cleared.book.clearable))
    }

    @Test
    fun `Delete selected deletes the queues picked, never the one playing, and Undo brings them all back`() {
        val book = withOthers().let { it.pin(it.others.last().id) }
        val picked = listOf(book.others.first().id, book.pinned.single(), book.currentId!!)
        val gone = book.deletedAll(picked)!!
        assertEquals(2, gone.gone.size)
        assertEquals(book.currentId, gone.book.currentId)
        assertEquals(book.others.map { it.id } - picked.toSet(), gone.book.others.map { it.id })
        assertTrue(gone.book.pinned.isEmpty())
        assertEquals(book, gone.book.undeleteAll(gone))
        assertNull(book.deletedAll(listOf(book.currentId!!)))
    }

    @Test
    fun `Keep selected deletes every other queue, pinned ones too, but the ones picked and the one playing`() {
        val book = withOthers().let { it.pin(it.others.first().id) }
        val kept = book.others.last().id
        assertEquals(book.others.map { it.id } - kept, book.keepOnly(setOf(kept)))
        val left = book.deletedAll(book.keepOnly(setOf(kept)))!!.book
        assertEquals(listOf(book.currentId, kept), left.listed.map { it.id })
        assertTrue(left.pinned.isEmpty())
        // Every queue picked: nothing goes.
        assertTrue(book.keepOnly(book.others.map { it.id }.toSet()).isEmpty())
    }

    // The lists the screens show (QF3): the queue playing first, then the others, with no Saved part

    @Test
    fun `the queue playing is listed first and only there, the others under it with the last left first`() {
        val first = QueueBook().play(album, 0, albumSource, now = 1).book
        val albumId = first.currentId!!
        val second = first.play(folder, 0, folderSource, now = 2).book
        val ripsId = second.currentId!!
        val book = second.play(listOf(song("Loose 1")), 0, QueueSource(SourceKind.SEARCH, "search:loose", "loose"), now = 3).book
        assertEquals(listOf(book.currentId, ripsId, albumId), book.listed.map { it.id })
        assertEquals(listOf(ripsId, albumId), book.others.map { it.id })
        // Kept while it plays (a New queue played, or Keep in 3.0.0), it still shows once, first.
        val kept = book.keep(book.currentId!!)
        assertEquals(listOf(kept.currentId), kept.saved)
        assertEquals(listOf(kept.currentId, ripsId, albumId), kept.listed.map { it.id })
        assertFalse(kept.currentId in kept.others.map { it.id })
        // The album played again: a new queue first, the one before still among the others.
        val again = book.play(album, 3, albumSource, now = 4).book
        assertEquals(listOf(albumSource.key, "search:loose", folderSource.key, albumSource.key), again.listed.map { it.source.key })
    }

    @Test
    fun `a queue kept with Keep before stays listed among the others by when it was left, and Recent still keeps its 25`() {
        var book = playing(0)
        val kept = book.currentId!!
        book = book.keep(kept).play(folder, 0, folderSource, now = 2).book
        (1..QueueBook.MAX_RECENT + 2).forEach { n -> book = book.play(listOf(song("Loose $n")), 0, QueueSource(SourceKind.SEARCH, "search:$n", "$n"), now = 2L + n).book }
        assertEquals(QueueBook.MAX_RECENT, book.recent.size)
        val others = book.others
        assertEquals(QueueBook.MAX_RECENT + 1, others.size)
        // Left first (at 2), it shows last, under Recent's queues, the newest first.
        assertEquals(kept, others.last().id)
        assertEquals(book.recent, others.dropLast(1).map { it.id })
        // A queue made with New queue is kept too, and shows first, as the newest.
        val made = book.newQueue("Road trip", folder, folderSource, now = 50)!!.book
        assertEquals("Road trip", made.others.first().name)
        assertEquals(made.others.map { it.id }.distinct(), made.others.map { it.id })
    }

    @Test
    fun `with nothing playing the others are listed alone, and with no queue at all nothing is`() {
        assertEquals(emptyList<Queue>(), QueueBook().listed)
        val book = playing(0).play(folder, 0, folderSource, now = 2).book
        val albumId = book.recent.single()
        // Every song taken out of the queue playing takes the queue with it: nothing plays.
        val id = book.currentId!!
        val emptied = book.queue(id)!!.items.fold(book) { left, item -> left.remove(id, item.uid)!!.book }
        assertNull(emptied.current)
        assertEquals(listOf(albumId), emptied.listed.map { it.id })
        assertEquals(emptied.listed, emptied.others)
    }

    // Resume and Play from start

    @Test
    fun `Resume switches at the saved song and position, Play from start at the first song`() {
        val book = playing(3).place(3, 90_000).play(folder, 1, folderSource, now = 2).book
        val other = book.recent.single()
        val resumed = book.resume(other, now = 3)
        assertEquals(other, resumed.book.currentId)
        assertEquals(3, resumed.book.current!!.index)
        assertEquals(90_000L, resumed.book.current!!.positionMs)
        assertEquals(book.jumps + 1, resumed.book.jumps)
        // The folder queue went to Recent in its place, with its own place kept.
        assertEquals(1, resumed.book.queue(resumed.book.recent.single())!!.index)

        val fromStart = book.playFromStart(other, now = 3).book
        assertEquals(other, fromStart.currentId)
        assertEquals(0, fromStart.current!!.index)
        assertEquals(0L, fromStart.current!!.positionMs)
    }

    @Test
    fun `a tap in a queue that is not playing switches to it at that song`() {
        val book = playing(0).play(folder, 0, folderSource, now = 2).book
        val other = book.recent.single()
        val jumped = book.jump(other, 4, now = 3)
        assertEquals(other, jumped.book.currentId)
        assertEquals("Harbour Glass 5", currentName(jumped.book))
        assertTrue(jumped.toRecent)
    }

    // Shuffle

    // 3.1 (user 2026-11-18): Shuffle with a song playing puts that song first and shuffles every other one after it, the
    // songs before it too; before, only the songs after it were shuffled and the ones before stayed above it.
    @Test
    fun `Shuffle puts the song playing first, where it is in it, and every other song after it, and off restores the order`() {
        val book = playing(2).place(2, 61_000)
        val on = book.toggleShuffle(Random(7))
        assertTrue(on.current!!.shuffled)
        assertEquals(0, on.current!!.index)
        assertEquals(book.current!!.current!!.uid, on.current!!.current!!.uid)
        assertEquals(61_000L, on.current!!.positionMs)
        assertEquals(paths(book.current).toSet() - "Harbour Glass 3", paths(on.current).drop(1).toSet())
        // The songs before it mix in with the ones after it, rather than following them.
        assertTrue((1..20).any { seed -> paths(book.toggleShuffle(Random(seed)).current)[1] in setOf("Harbour Glass 1", "Harbour Glass 2") })
        val off = on.toggleShuffle(Random(7))
        assertEquals(paths(book.current), paths(off.current))
        assertEquals("Harbour Glass 3", currentName(off))
        assertEquals(2, off.current!!.index)
        assertEquals(61_000L, off.current!!.positionMs)
        assertFalse(off.current!!.shuffled)
    }

    @Test
    fun `Shuffle keeps the Play next songs waiting right after the song playing, in their order`() {
        val book = playing(2).playNext(listOf(folder[0], folder[1]), picked, now = 2)!!.book
        val before = listOf("Harbour Glass 1", "Harbour Glass 2", "Harbour Glass 3", "Rips 1", "Rips 2", "Harbour Glass 4", "Harbour Glass 5", "Harbour Glass 6")
        assertEquals(before, paths(book.current))
        (1..20).forEach { seed ->
            val on = book.toggleShuffle(Random(seed))
            assertEquals(listOf("Harbour Glass 3", "Rips 1", "Rips 2"), paths(on.current).take(3))
            assertEquals(listOf(false, true, true), on.current!!.items.take(3).map { it.playNext })
            assertEquals(setOf("Harbour Glass 1", "Harbour Glass 2", "Harbour Glass 4", "Harbour Glass 5", "Harbour Glass 6"), paths(on.current).drop(3).toSet())
            assertEquals(before, paths(on.toggleShuffle(Random(seed)).current))
        }
        // Still waiting: another Play next goes after them.
        val more = book.toggleShuffle(Random(1)).playNext(listOf(folder[2]), picked, now = 3)!!.book
        assertEquals(listOf("Harbour Glass 3", "Rips 1", "Rips 2", "Rips 3"), paths(more.current).take(4))
    }

    @Test
    fun `turning Shuffle off keeps added songs at the end and waiting Play next songs after the current one`() {
        val on = playing(0).toggleShuffle(Random(3))
        val added = on.addTo(on.currentId!!, listOf(folder[0]))!!.book
        val next = added.playNext(listOf(folder[1]), picked, now = 2)!!.book
        val off = next.toggleShuffle(Random(3))
        assertEquals(listOf("Harbour Glass 1", "Rips 2", "Harbour Glass 2", "Harbour Glass 3", "Harbour Glass 4", "Harbour Glass 5", "Harbour Glass 6", "Rips 1"), paths(off.current))
    }

    @Test
    fun `Shuffle also brings a Play next song the queue jumped past right after the song playing`() {
        // Rips 1 waits after the first song; a tap further down the queue plays Harbour Glass 4 and leaves it waiting.
        val book = playing(0).playNext(listOf(folder[0]), picked, now = 2)!!.book.let { it.jump(it.currentId!!, 4, now = 3).book }
        assertEquals("Harbour Glass 4", currentName(book))
        assertEquals(listOf("Harbour Glass 1", "Rips 1"), paths(book.current).take(2))
        assertTrue(book.current!!.items[1].playNext)
        val on = book.toggleShuffle(Random(5))
        assertEquals(listOf("Harbour Glass 4", "Rips 1"), paths(on.current).take(2))
        val off = on.toggleShuffle(Random(5))
        assertEquals(paths(book.current), paths(off.current))
        assertEquals(4, off.current!!.index)
    }

    @Test
    fun `a list header's Shuffle plays a new queue in a random order`() {
        val book = QueueBook().shuffle(album, albumSource, Random(1), now = 1).book
        assertTrue(book.current!!.shuffled)
        assertEquals(album.map { it.path }.toSet(), book.current!!.items.map { it.song.path }.toSet())
        assertEquals(0, book.current!!.index)
    }

    // The player moving on, and missing songs

    @Test
    fun `the player moving on makes that song current from its start, and ends its Play next wait`() {
        val book = playing(0).playNext(listOf(folder[0]), picked, now = 2)!!.book.place(0, 40_000)
        val next = book.current!!.items[1]
        val moved = book.at(next.uid, now = 3)
        assertEquals(1, moved.current!!.index)
        assertEquals(0L, moved.current!!.positionMs)
        assertFalse(moved.current!!.current!!.playNext)
        assertEquals(book.jumps, moved.jumps)
        assertEquals(book, book.at(999, now = 3))
    }

    @Test
    fun `a controller removing the song playing makes the next one current from its start`() {
        val book = playing(2).place(2, 61_000)
        val queue = book.current!!
        val removed = book.removeUids(queue.id, setOf(queue.items[2].uid))
        assertEquals(queue.items[3].uid, removed.current!!.current!!.uid)
        assertEquals(0L, removed.current!!.positionMs)
        // Removing another song keeps the place.
        assertEquals(61_000L, book.removeUids(queue.id, setOf(queue.items[0].uid)).current!!.positionMs)
    }

    @Test
    fun `the player loading the song already current keeps its place, only its Play next wait ends`() {
        val book = playing(2).place(2, 61_000)
        assertEquals(book, book.at(book.current!!.current!!.uid, now = 9))

        val waiting = playing(0).playNext(listOf(folder[0]), picked, now = 2)!!.book
        val next = waiting.current!!.items[1]
        val jumped = waiting.place(1, 12_000)
        val loaded = jumped.at(next.uid, now = 9)
        assertEquals(12_000L, loaded.current!!.positionMs)
        assertFalse(loaded.current!!.current!!.playNext)
    }

    @Test
    fun `songs gone from the phone leave saved queues on the next load, moved ones take their new path`() {
        var book = playing(0).play(folder, 0, folderSource, now = 2).book
        book = book.keep(book.recent.single())
        val savedId = book.saved.single()
        val gone = album[1].path
        val moved = folder[2]
        val movedTo = SongRef("/storage/emulated/0/Music/Elsewhere/Rips 3.mp3", moved.mediaStoreId)
        val refreshed = book.refresh { ref ->
            when (ref.path) {
                gone -> null
                moved.path -> movedTo
                else -> ref
            }
        }
        assertFalse(gone in refreshed.queue(savedId)!!.items.map { it.song.path })
        assertTrue(movedTo.path in refreshed.current!!.items.map { it.song.path })
        // A queue that is not saved skips them quietly instead.
        val notSaved = playing(0).refresh { if (it.path == gone) null else it }
        assertTrue(gone in notSaved.current!!.items.map { it.song.path })
        assertEquals(book.refresh { it }, book)
    }

    // Songs moved to the trash

    @Test
    fun `songs moved to the trash leave every queue, Recent and Saved too, and a queue left without songs goes`() {
        var book = QueueBook().play(listOf(folder[3]), 0, picked, now = 1).book
        val lone = book.currentId!!
        book = book.play(album, 2, playlistSource, now = 2).book.place(2, 40_000)
        val albumId = book.currentId!!
        book = book.play(folder, 1, folderSource, now = 3).book.place(1, 12_000)
        val folderId = book.currentId!!
        book = book.keep(albumId)

        val forgotten = book.forget(setOf(album[0].path, album[4].path, folder[0].path, folder[3].path))
        assertNull(forgotten.queue(lone))
        assertFalse(lone in forgotten.recent)
        assertEquals(listOf("Harbour Glass 2", "Harbour Glass 3", "Harbour Glass 4", "Harbour Glass 6"), paths(forgotten.queue(albumId)))
        // A queue whose current song stays keeps it, and its place in it.
        assertEquals("Harbour Glass 3", forgotten.queue(albumId)!!.current!!.song.path.substringAfterLast('/').removeSuffix(".mp3"))
        assertEquals(40_000L, forgotten.queue(albumId)!!.positionMs)
        assertTrue(albumId in forgotten.saved)
        assertEquals(folderId, forgotten.currentId)
        assertEquals(listOf("Rips 2", "Rips 3"), paths(forgotten.current))
        assertEquals("Rips 2", currentName(forgotten))
        assertEquals(12_000L, forgotten.current!!.positionMs)
        // The song playing stayed: the player is not moved.
        assertEquals(book.jumps, forgotten.jumps)
        assertSame(book, book.forget(setOf("/storage/emulated/0/Music/Elsewhere.mp3")))
    }

    @Test
    fun `the song playing moved to the trash gives way to the next song left, from its start`() {
        val book = playing(2).place(2, 30_000)
        val forgotten = book.forget(setOf(album[2].path, album[3].path))
        assertEquals(listOf("Harbour Glass 1", "Harbour Glass 2", "Harbour Glass 5", "Harbour Glass 6"), paths(forgotten.current))
        assertEquals("Harbour Glass 5", currentName(forgotten))
        assertEquals(0L, forgotten.current!!.positionMs)
        assertEquals(book.jumps + 1, forgotten.jumps)

        // Shuffled, the next song is the one that would play next, and the order before Shuffle loses the song too.
        val shuffled = playing(0).toggleShuffle(Random(7))
        val next = shuffled.current!!.items[1]
        val left = shuffled.forget(setOf(album[0].path))
        assertEquals(next.uid, left.current!!.current!!.uid)
        assertEquals(left.current!!.items.map { it.uid }.sorted(), left.current!!.unshuffled!!.sorted())
    }

    @Test
    fun `the song playing moved to the trash with none after it leaves the queue at its first song`() {
        val book = playing(5).place(5, 10_000)
        val stopped = book.forget(setOf(album[5].path))
        assertEquals("Harbour Glass 1", currentName(stopped))
        assertEquals(0L, stopped.current!!.positionMs)
        assertEquals(book.jumps + 1, stopped.jumps)
        // Every song after it moved too.
        assertEquals("Harbour Glass 1", currentName(playing(3).forget(album.drop(3).map { it.path }.toSet())))
    }

    @Test
    fun `a queue playing that loses every song to the trash goes, and nothing is left playing`() {
        val book = QueueBook().play(folder.take(2), 1, folderSource, now = 1).book
        val gone = book.forget(folder.take(2).map { it.path }.toSet())
        assertNull(gone.currentId)
        assertTrue(gone.queues.isEmpty())
    }

    // Names

    /** The made name as the app builds it: the list's name and the minute the queue started. */
    private fun made(queue: Queue) = "${queue.source.name.ifEmpty { "Picked" }} · ${queue.startedAt / 60_000}"

    @Test
    fun `a queue starts at the time it was made, and playing, leaving or keeping it later does not change that`() {
        var book = playing(0)
        val first = book.currentId!!
        book = book.play(folder, 0, folderSource, now = 120_000).book
        val second = book.currentId!!
        book = book.keep(first).resume(first, now = 300_000).book.place(2, 5_000)
        assertEquals(1L, book.queue(first)!!.startedAt)
        assertEquals(120_000L, book.queue(second)!!.startedAt)
        val made = book.newQueue(null, folder, folderSource, now = 400_000)!!.book
        assertEquals(400_000L, made.queue(made.saved.first())!!.startedAt)
    }

    @Test
    fun `two queues from the same list show their start times, and the same minute twice takes a number, the older plain`() {
        // The phone: a saved queue and a recent one, both from Songs, both read "Songs".
        val songs = QueueSource(SourceKind.SONGS, "songs", "Songs")
        var book = QueueBook().play(album, 0, songs, now = 60_000).book
        val first = book.currentId!!
        book = book.keep(first).play(album, 1, songs, now = 30 * 60_000).book
        val second = book.currentId!!
        assertEquals(mapOf(first to "Songs · 1", second to "Songs · 30"), queueNames(book.queues, ::made))

        book = book.keep(second).resume(first, now = 30 * 60_000 + 10_000).book.play(album, 2, songs, now = 30 * 60_000 + 20_000).book
        val third = book.currentId!!
        val names = queueNames(book.queues, ::made)
        assertEquals("Songs · 30", names[second])
        assertEquals("Songs · 30 2", names[third])
        assertEquals(3, names.values.toSet().size)
    }

    @Test
    fun `the user's name stays as given, and a made name it already takes gets the next number`() {
        var book = playing(0).play(folder, 0, folderSource, now = 120_000).book
        val named = book.currentId!!
        book = book.keep(named).rename(named, "Rips · 2")
        book = book.play(folder, 1, QueueSource(SourceKind.FOLDER, "folder:Music/Rips/2", "Rips"), now = 150_000).book
        val names = queueNames(book.queues, ::made)
        assertEquals("Rips · 2", names[named])
        assertEquals("Rips · 2 2", names[book.currentId])
        assertEquals("Harbour Glass · 0", names[book.recent.single()])
    }

    // albumInOrder

    @Test
    fun `an album plays in track order until shuffle, a Play next song or another list breaks it`() {
        val book = QueueBook().play(album, 0, albumSource, now = 1).book
        val queue = book.current!!
        assertTrue((0 until 6).all { albumInOrder(queue, it) })
        assertFalse(albumInOrder(book.toggleShuffle(Random(2)).current!!, 1))

        val withNext = book.playNext(listOf(folder[0]), picked, now = 2)!!.book.current!!
        assertTrue(albumInOrder(withNext, 0))
        assertFalse(albumInOrder(withNext, 1))
        assertFalse(albumInOrder(withNext, 2))
        assertTrue(albumInOrder(withNext, 3))

        val moved = book.move(book.currentId!!, 4, 1).current!!
        assertFalse(albumInOrder(moved, 1))
        assertFalse(albumInOrder(moved, 2))

        val fromFolder = QueueBook().play(folder, 0, folderSource, now = 1).book.current!!
        assertFalse(albumInOrder(fromFolder, 1))
        assertFalse(albumInOrder(queue, 6))
    }

    @Test
    fun `an album tapped at a song plays in track order throughout, its first song right after its last`() {
        val items = listOf(2, 3, 4, 5, 0, 1).mapIndexed { i, place -> QueueItem(i + 1L, album[place], sourceIndex = place) }
        val wrapped = Queue("q1", albumSource, items)
        assertTrue((0 until 6).all { albumInOrder(wrapped, it) })
        // The last of the album's songs in the queue: with the album's last song taken out, its first follows the one before.
        assertTrue(albumInOrder(wrapped.copy(items = items.filter { it.sourceIndex != 5 }), 3))
        // Only the album's first song counts after its last; not another song, nor after a Play next song.
        assertFalse(albumInOrder(wrapped.copy(items = items.filter { it.sourceIndex != 0 }), 4))
        assertFalse(albumInOrder(wrapped.copy(items = listOf(QueueItem(9, folder[0]), items[4])), 1))
    }

    // Suggestions in the queue (v4)

    private fun suggestedPaths(queue: Queue?) = queue!!.items.filter { it.suggested != null }.map { it.song.path.substringAfterLast('/').removeSuffix(".mp3") }

    @Test
    fun `the Shuffle button steps Off, Shuffle, Smart shuffle, then Off, and Smart shuffle keeps the order`() {
        val book = playing(1)
        assertEquals(ShuffleStep.OFF, book.current!!.shuffleStep)
        val shuffled = book.cycleShuffle(Random(4))
        assertEquals(ShuffleStep.SHUFFLE, shuffled.current!!.shuffleStep)
        assertEquals(paths(book.current).toSet(), paths(shuffled.current).toSet())
        val smart = shuffled.cycleShuffle(Random(4))
        assertEquals(ShuffleStep.SMART, smart.current!!.shuffleStep)
        assertEquals(paths(shuffled.current), paths(smart.current))
        val off = smart.cycleShuffle(Random(4))
        assertEquals(ShuffleStep.OFF, off.current!!.shuffleStep)
        assertEquals(paths(book.current), paths(off.current))
        assertFalse(off.current!!.smart)
    }

    // Keep this mood (KJB 4.2)

    private val mood = moodSource("Keep this mood")

    @Test
    fun `Keep this mood on a song of a list starts a queue of that song, keeping its mood, the queue before in Recent`() {
        val before = playing(2)
        val moved = before.keepMood(folder[1], mood, now = 9)
        val queue = moved.book.current!!
        assertEquals(listOf("Rips 2"), paths(queue))
        assertEquals(folder[1].path, queue.mood)
        assertNull(queue.current!!.suggested)
        assertEquals(before.currentId, moved.book.recent.first())
        assertFalse(queue.suggests(queue.current!!))
    }

    @Test
    fun `Keep this mood leaves a Camp's queue in the Camp's order while that Camp is live, and keeps it once the Camp is over`() {
        val camp = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        val book = playing(2).playAlong(folder[0], 0, camp, now = 2).book.playAlong(folder[1], 0, camp, now = 3).book
        assertEquals(book, book.moodOn(liveCamp = "camp-1"))
        assertEquals(folder[1].path, book.moodOn(liveCamp = null).current!!.mood)
        assertEquals(folder[1].path, book.moodOn(liveCamp = "camp-2").current!!.mood)
        // A queue of the user's own keeps its mood while a Camp is live: the host's queue is the Camp's next songs.
        assertEquals(album[1].path, playing(1).moodOn(liveCamp = "camp-1").current!!.mood)
    }

    @Test
    fun `Keep this mood on the song playing keeps its queue and its place, Stop takes the mood's songs to come out`() {
        val on = playing(1).moodOn()
        val queue = on.current!!
        assertEquals(album[1].path, queue.mood)
        assertEquals(1, queue.index)
        val fed = on.moodAhead(queue.id, listOf(song("Glass Steps"), song("Copper Moon")), keep = 0)
        assertEquals(listOf("Harbour Glass 1", "Harbour Glass 2", "Glass Steps", "Copper Moon", "Harbour Glass 3"), paths(fed.current).take(5))
        assertEquals(listOf(Suggested.MOOD, Suggested.MOOD), fed.current!!.items.mapNotNull { it.suggested })
        val off = fed.moodOff()
        assertNull(off.current!!.mood)
        assertEquals(paths(playing(1).current), paths(off.current))
    }

    @Test
    fun `the mood's songs come after the Play next songs still waiting`() {
        val on = playing(0).playNext(listOf(song("Glass Steps")), picked, now = 2)!!.book.moodOn()
        val fed = on.moodAhead(on.currentId!!, listOf(song("Copper Moon")), keep = 0)
        assertEquals(listOf("Harbour Glass 1", "Glass Steps", "Copper Moon", "Harbour Glass 2"), paths(fed.current).take(4))
    }

    @Test
    fun `the mood's next song stays fixed while the songs after it are picked again`() {
        val on = playing(0).moodOn()
        val id = on.currentId!!
        val first = on.moodAhead(id, listOf(song("Glass Steps"), song("Copper Moon"), song("Salt Lattice")), keep = 0)
        val again = first.moodAhead(id, listOf(song("Ember Ledger"), song("Alder Smoke")), keep = 1)
        assertEquals(listOf("Harbour Glass 1", "Glass Steps", "Ember Ledger", "Alder Smoke", "Harbour Glass 2"), paths(again.current).take(5))
        // A song the queue holds already is never put in twice.
        val twice = again.moodAhead(id, listOf(album[4]), keep = 1)
        assertEquals(1, paths(twice.current).count { it == "Harbour Glass 5" })
    }

    @Test
    fun `suggestions go right after the songs they name, marked, never a song the queue holds, never after one gone`() {
        val book = playing(0).cycleShuffle(Random(2)).cycleShuffle(Random(2))
        val queue = book.current!!
        val first = queue.items[0].uid
        val third = queue.items[2].uid
        val suggested = book.suggest(queue.id, listOf(first to folder[0], first to folder[1], third to folder[2], third to album[4], 999L to folder[3]), Suggested.SMART_SHUFFLE)
        val after = suggested.current!!
        assertEquals(listOf("Rips 1", "Rips 2", "Rips 3"), suggestedPaths(after))
        assertEquals(paths(queue).take(1) + listOf("Rips 1", "Rips 2") + paths(queue).subList(1, 3) + "Rips 3" + paths(queue).drop(3), paths(after))
        assertTrue(after.items.filter { it.suggested != null }.all { it.suggested == Suggested.SMART_SHUFFLE && it.uid >= book.nextUid && !it.playNext && it.sourceIndex == null })
        assertEquals(book.nextUid + 3, suggested.nextUid)
        assertEquals(queue.current!!.uid, after.current!!.uid)
        assertEquals(queue.unshuffled, after.unshuffled)
    }

    @Test
    fun `Autoplay's songs go after the queue's last song, and leave again when it is turned off`() {
        val book = playing(5)
        val queue = book.current!!
        val withAutoplay = book.suggest(queue.id, listOf(queue.items.last().uid to folder[0], queue.items.last().uid to folder[1]), Suggested.AUTOPLAY)
        assertEquals(paths(queue) + listOf("Rips 1", "Rips 2"), paths(withAutoplay.current))
        val off = withAutoplay.unsuggest(queue.id, Suggested.AUTOPLAY)
        assertEquals(paths(queue), paths(off.current))
    }

    @Test
    fun `suggestions of one kind leave only after the song playing, which stays even when it is one`() {
        val book = playing(0).cycleShuffle(Random(2)).cycleShuffle(Random(2))
        val queue = book.current!!
        val withBoth = book.suggest(queue.id, listOf(queue.items[0].uid to folder[0], queue.items[3].uid to folder[1]), Suggested.SMART_SHUFFLE)
            .let { it.suggest(queue.id, listOf(it.current!!.items.last().uid to folder[2]), Suggested.AUTOPLAY) }
        val onFirst = withBoth.at(withBoth.current!!.items[1].uid, now = 9)
        assertEquals("Rips 1", currentName(onFirst))
        val gone = onFirst.unsuggest(queue.id, Suggested.SMART_SHUFFLE)
        assertEquals(listOf("Rips 1", "Rips 3"), suggestedPaths(gone.current))
        assertEquals("Rips 1", currentName(gone))
    }

    @Test
    fun `a suggestion is a song a suggestion put in, or a song of a suggested list, never one the user added to it`() {
        val book = playing(0).suggest(playing(0).current!!.id, listOf(playing(0).current!!.items.last().uid to folder[0]), Suggested.AUTOPLAY)
        val queue = book.current!!
        assertEquals(listOf("Rips 1"), queue.items.filter(queue::suggests).map { it.song.path.substringAfterLast('/').removeSuffix(".mp3") })
        val forYou = QueueBook().play(album.take(3), 0, QueueSource(SourceKind.SUGGESTIONS, "for-you", "For you"), now = 1).book
        val withPlayNext = forYou.playNext(listOf(folder[1]), picked, now = 2)!!.book
        val list = withPlayNext.current!!
        assertEquals(3, list.items.count(list::suggests))
        assertFalse(list.suggests(list.items.single { it.song == folder[1] }))
    }

    @Test
    fun `Smart shuffle's Undo goes back to plain Shuffle, its suggestions to come gone and the order kept`() {
        val book = playing(0).cycleShuffle(Random(2)).cycleShuffle(Random(2))
        val queue = book.current!!
        val withSuggestions = book.suggest(queue.id, listOf(queue.items[0].uid to folder[0], queue.items[2].uid to folder[1]), Suggested.SMART_SHUFFLE)
        val plain = withSuggestions.plainShuffle()
        assertEquals(ShuffleStep.SHUFFLE, plain.current!!.shuffleStep)
        assertEquals(paths(queue), paths(plain.current))
        assertEquals(queue.unshuffled, plain.current!!.unshuffled)
        assertEquals(playing(0), playing(0).plainShuffle())
    }

    @Test
    fun `Smart shuffle off takes the suggestions still to come out with it, from the button or the notification`() {
        val book = playing(0).cycleShuffle(Random(2)).cycleShuffle(Random(2))
        val queue = book.current!!
        val withSuggestions = book.suggest(queue.id, listOf(queue.items[0].uid to folder[0], queue.items[2].uid to folder[1]), Suggested.SMART_SHUFFLE)
        val off = withSuggestions.cycleShuffle(Random(2))
        assertEquals(paths(playing(0).current), paths(off.current))
        val toggled = withSuggestions.toggleShuffle(Random(2))
        assertEquals(paths(playing(0).current), paths(toggled.current))
        assertEquals(ShuffleStep.OFF, toggled.current!!.shuffleStep)
    }

    // What the user placed

    /** The album's last song playing, [folder]'s songs waiting after it as Autoplay's. */
    private fun withAutoplay(): QueueBook = playing(5).let { book -> book.suggest(book.currentId!!, folder.map { book.current!!.items.last().uid to it }, Suggested.AUTOPLAY) }

    private fun QueueBook.item(song: SongRef) = current!!.items.single { it.song == song }

    private fun placed(book: QueueBook) = book.current!!.items.filter { it.placed }.map { it.song.path.substringAfterLast('/').removeSuffix(".mp3") }

    @Test
    fun `a suggestion the user moves, adds or puts back stays as the others leave to be picked again`() {
        val book = withAutoplay()
        val id = book.currentId!!
        assertEquals(emptyList<String>(), placed(book))
        val moved = book.move(id, 9, 6)
        assertEquals(listOf("Rips 4"), placed(moved))
        val added = moved.addTo(id, listOf(folder[0], album[0]))!!
        assertEquals("nothing new", 0 to 2, added.added to added.already)
        assertEquals(paths(moved.current), paths(added.book.current))
        val removed = added.book.remove(id, book.item(folder[1]).uid)!!
        val back = removed.book.putBack(id, removed.item, removed.at, removed.order)
        assertEquals(listOf("Rips 4", "Rips 1", "Rips 2"), placed(back))
        assertEquals(paths(playing(5).current) + listOf("Rips 4", "Rips 1", "Rips 2"), paths(back.unsuggest(id, Suggested.AUTOPLAY, evenPlaced = false).current))
        // Autoplay turned off takes them all.
        assertEquals(paths(playing(5).current), paths(back.unsuggest(id, Suggested.AUTOPLAY).current))
        // Neither the user's own song nor a suggestion it passes is one they placed, and one added beside a new song is.
        assertEquals(emptyList<String>(), placed(book.move(id, 0, 9)))
        val both = book.addTo(id, listOf(folder[2], song("Glass Steps")))!!
        assertEquals(1 to 1, both.added to both.already)
        assertEquals(listOf("Rips 3"), placed(both.book))
        assertEquals("Glass Steps", paths(both.book.current).last())
    }

    @Test
    fun `Shuffle on and off, a move of several, a file found elsewhere and a Play next taken back keep what the user placed`() {
        val book = withAutoplay().let { it.addTo(it.currentId!!, listOf(folder[1]))!!.book }
        val on = book.toggleShuffle(Random(7))
        assertEquals(listOf("Rips 2"), placed(on))
        assertEquals(listOf("Rips 2"), placed(on.toggleShuffle(Random(7))))
        val several = controllerMove(withAutoplay(), withAutoplay().current!!.items.map { it.uid }, fromIndex = 6, toIndex = 8, newIndex = 8)
        assertEquals(listOf("Rips 3", "Rips 4", "Rips 1", "Rips 2"), suggestedPaths(several.current!!))
        assertEquals(listOf("Rips 1", "Rips 2"), placed(several))
        assertEquals(listOf("Rips 2 moved"), placed(book.refresh { ref -> if (ref == folder[1]) song("Rips 2 moved") else ref }))
        val next = book.playNext(listOf(song("Glass Steps")), picked, now = 3)!!
        assertEquals(listOf("Rips 2"), placed(next.book))
        assertEquals(listOf("Rips 2"), placed(next.book.restore(next.queueId, next.before)))
        // It plays, and is left again: still the user's.
        val played = book.at(book.item(folder[1]).uid, now = 4).at(book.item(album[0]).uid, now = 5)
        assertEquals(listOf("Rips 2"), placed(played))
    }

    /** Autoplay's songs still to come picked again, [songs] in their place, as the suggestions' own part does. */
    private fun QueueBook.again(vararg songs: SongRef): QueueBook = unsuggest(currentId!!, Suggested.AUTOPLAY, evenPlaced = false)
        .let { left -> left.suggest(currentId!!, songs.map { left.current!!.items.last().uid to it }, Suggested.AUTOPLAY) }

    @Test
    fun `Undo after the suggestions were picked again puts the song back before the new ones, at its place while shuffled, and never twice`() {
        val book = withAutoplay()
        val removed = book.remove(book.currentId!!, book.item(folder[1]).uid)!!
        val back = removed.book.again(song("Glass Steps"), song("Tide Bell")).putBack(removed.queueId, removed.item, removed.at, removed.order)
        assertEquals(paths(playing(5).current) + listOf("Rips 2", "Glass Steps", "Tide Bell"), paths(back.current))
        assertEquals(listOf("Rips 2"), placed(back))
        assertEquals("picked once more", paths(playing(5).current) + listOf("Rips 2", "Ember Road"), paths(back.again(song("Ember Road")).current))

        val on = playing(5).toggleShuffle(Random(7)).let { it.suggest(it.currentId!!, folder.map { song -> it.current!!.items.last().uid to song }, Suggested.AUTOPLAY) }
        val out = on.remove(on.currentId!!, on.item(folder[1]).uid)!!
        val shuffled = out.book.again(song("Glass Steps"), song("Tide Bell")).putBack(out.queueId, out.item, out.at, out.order)
        assertEquals(listOf("Glass Steps", "Rips 2", "Tide Bell"), suggestedPaths(shuffled.current!!))
        assertEquals(listOf("Rips 2"), placed(shuffled))

        // Picked again itself meanwhile: there once, and the user's now.
        val once = removed.book.again(song("Glass Steps"), folder[1]).putBack(removed.queueId, removed.item, removed.at, removed.order)
        assertEquals(listOf("Glass Steps", "Rips 2"), suggestedPaths(once.current!!))
        assertEquals(listOf("Rips 2"), placed(once))
    }
}
