package app.lyrify.huddle

import app.lyrify.huddle.Timeline.Entry
import app.lyrify.huddle.Timeline.Mode
import app.lyrify.huddle.Timeline.Place
import app.lyrify.huddle.Timeline.Start
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The Camp's one timeline (design v11, sections 2-7 and 17-18): its places and starts, the wire it sends ([Timeline.at]),
 * every cell of the transition table, the held-move slot, lazy hashes, lengths, and the tap rule's named cases. The tap
 * rule as a whole is proved by TimelineCheckTest. Made-up names only.
 */
class TimelineTest {
    private val songs = listOf("Alder", "Birch", "Cedar", "Driftwood", "Ember").mapIndexed { at, title -> Entry(at + 1L, CardSong(title, "Juniper Vale", "Low Tide", SONG_MS)) }

    /** Alder playing at [positionMs] at time 0, its first start; the songs in [cold] not hashed yet. */
    private fun camp(cold: Set<Long> = emptySet(), positionMs: Long = 1_000): Timeline =
        Timeline.started(ROOK, songs.map { if (it.id in cold) it else it.copy(hash = "h-${it.id}") }, playing = 0, positionMs = positionMs, serverNow = 0)

    private fun Timeline.wire(serverNow: Long): Timeline.Sent = at(serverNow, TEMPLATE)

    /** What a phone reads of [state] at [t]: the song's hash, its place, when it began. */
    private fun read(state: Message.CampState, t: Long) = campPlace(state, t)?.let { Triple(it.hash, it.positionMs, it.startedAt) }

    // Places and starts (sections 2, 6; 18.1)

    @Test
    fun `a Camp starts on the song playing, its first start numbered 1, and with nothing to play it has run out`() {
        val camp = camp()
        assertEquals(Mode.PLAYING, camp.mode)
        assertEquals(Place(1, 1, 1_000, 0), camp.current)
        assertEquals(1, camp.starts)
        assertEquals(6, camp.nextId)
        assertEquals(Mode.RAN_OUT, Timeline.started(ROOK, emptyList(), playing = 0, positionMs = 0, serverNow = 0).mode)
    }

    @Test
    fun `a send is today's wire, the song at its place now, the contiguous hashed run after it with its ids, and the start it names`() {
        val sent = camp(cold = setOf(4)).wire(5_000)
        assertEquals("Alder", sent.state.song?.title)
        assertEquals("h-1", sent.state.hash)
        assertEquals(6_000, sent.state.positionMs)
        assertEquals(5_000, sent.state.serverMs)
        assertNull(sent.state.startMs)
        assertEquals(listOf("h-2", "h-3"), sent.state.next.map { it.hash })
        assertEquals(listOf(2L, 3L), sent.ids)
        assertEquals(1L, sent.c)
        assertEquals(1, sent.cn)
    }

    @Test
    fun `a natural walk is a start, one more than the start it came from, which it names as where it was walked from`() {
        val walked = camp().rebased(SONG_MS + 500)
        assertEquals(Place(2, 2, 0, SONG_MS - 1_000, from = Start(1, 1)), walked.current)
        assertEquals(2, walked.starts)
        assertEquals(Start(2, 2), walked.named?.start)
        assertEquals(1_500, walked.namedMs(SONG_MS + 500))
        assertEquals(2L to 2L, camp().wire(SONG_MS + 500).let { it.c to it.cn })
    }

    @Test
    fun `a natural walk into a song not hashed yet waits silent at the end of the one before, named, not run out (section 4)`() {
        val camp = camp(cold = setOf(2)).rebased(SONG_MS + 3_000)
        assertEquals(Mode.PLAYING, camp.mode)
        assertEquals(1L, camp.current?.entryId)
        val sent = camp.wire(SONG_MS + 3_000)
        assertEquals("Alder", sent.state.song?.title)
        assertEquals(SONG_MS, sent.state.positionMs)
        assertEquals(emptyList<CampSong>(), sent.state.next)
        assertNull(sent.state.startMs)
        assertNull(campPlace(sent.state, SONG_MS + 3_000))
    }

    @Test
    fun `past the last song the Camp runs out, pinned at its end`() {
        val camp = camp().rebased(10 * SONG_MS)
        assertEquals(Mode.RAN_OUT, camp.mode)
        assertEquals(Place(5, 5, SONG_MS, 5 * SONG_MS - 1_000, from = Start(4, 4)), camp.current)
        assertNull(campPlace(camp.wire(10 * SONG_MS).state, 10 * SONG_MS))
    }

    @Test
    fun `a pending start goes out as its target at its place with its start, and begins then (section 6)`() {
        val camp = camp().copy(pending = Place(4, 2, 3_000, 8_000))
        val before = camp.wire(5_000)
        assertEquals("Driftwood", before.state.song?.title)
        assertEquals(3_000, before.state.positionMs)
        assertEquals(8_000L, before.state.startMs)
        assertEquals(4L to 2L, before.c to before.cn)
        assertEquals(listOf(5L), before.ids)
        val after = camp.rebased(9_000)
        assertEquals(Place(4, 2, 3_000, 8_000), after.current)
        assertNull(after.pending)
        assertEquals(4_000, after.wire(9_000).state.positionMs)
    }

    @Test
    fun `a state rebased to any later time reads the place a send then reads, playing, waiting for a start, at a boundary wait or paused (at(t))`() {
        val camps = listOf(
            camp(),
            camp(cold = setOf(3)),
            camp().copy(pending = Place(4, 2, 3_000, 8_000)),
            camp().copy(mode = Mode.PAUSED_ALL, current = Place(2, 2, 7_000, 0)),
        )
        for (camp in camps) for (from in 0L..60_000L step 2_500) for (t in from..from + 30_000 step 250) {
            val now = camp.wire(t).state
            assertEquals("$camp from $from at $t", read(now, t), read(camp.wire(from).state.rebased(t), t))
            assertEquals("$camp from $from at $t", read(now, t + 1_000), read(camp.wire(from).state, t + 1_000))
        }
    }

    @Test
    fun `a send raises seq and rev stays, the same rev sends the same place at every time`() {
        val camp = camp()
        val sent = camp.sent()
        assertEquals(camp.seq + 1, sent.seq)
        assertEquals(camp.rev, sent.rev)
        assertEquals(campPlace(camp.wire(1_000).state, 9_000), campPlace(sent.wire(4_000).state, 9_000))
    }

    // A new host (5.2, 16.4)

    @Test
    fun `a new host rebuilds from the last state it took, ids and start numbers kept, new ids above them, its log from its own seq on, rev rising`() {
        val last = camp().copy(rev = 7, seq = 12).wire(SONG_MS + 500)
        val rebuilt = Timeline.rebuilt(WREN, last, seq = 111, rev = 8, serverNow = SONG_MS + 1_000)
        assertEquals(listOf(2L, 3L, 4L, 5L), rebuilt.entries.map { it.id })
        assertEquals(listOf("h-2", "h-3", "h-4", "h-5"), rebuilt.entries.map { it.hash })
        assertEquals(Place(2, 2, 2_000, SONG_MS + 1_000), rebuilt.current)
        assertEquals(6, rebuilt.nextId)
        assertEquals(111, rebuilt.seq)
        assertEquals(112, rebuilt.logFrom)
        assertEquals(8, rebuilt.rev)
        assertEquals(2, rebuilt.starts)
        assertEquals(WREN, rebuilt.host)
    }

    @Test
    fun `a new host rebuilds a start still waiting as the wire has it, with no song running`() {
        val last = camp().copy(pending = Place(4, 2, 3_000, 8_000)).wire(5_000)
        val rebuilt = Timeline.rebuilt(WREN, last, seq = 100, rev = 1, serverNow = 6_000)
        assertNull(rebuilt.current)
        assertEquals(Place(4, 2, 3_000, 8_000), rebuilt.pending)
        assertEquals(Mode.PLAYING, rebuilt.mode)
    }

    @Test
    fun `a new host rebuilding a song that ended with nothing after it runs out, or pauses on it if paused for everyone (16_4)`() {
        val waiting = camp(cold = setOf(2)).wire(SONG_MS + 3_000)
        assertEquals(Mode.RAN_OUT, Timeline.rebuilt(WREN, waiting, seq = 100, rev = 1, serverNow = SONG_MS + 4_000).mode)
        val paused = Timeline.rebuilt(WREN, waiting.copy(state = waiting.state.copy(playing = false)), seq = 100, rev = 1, serverNow = SONG_MS + 4_000)
        assertEquals(Mode.PAUSED_ALL, paused.mode)
        assertEquals(Place(1, 1, SONG_MS, SONG_MS + 4_000), paused.current)
    }

    private companion object {
        const val ROOK = "rook"
        const val WREN = "wren"
        const val SONG_MS: Long = 20_000
        val TEMPLATE = Message.CampState(id = "", at = 0, campId = "camp", seq = 0, serverMs = 0, positionMs = 0, playing = true, song = null, hash = null)
    }
}
