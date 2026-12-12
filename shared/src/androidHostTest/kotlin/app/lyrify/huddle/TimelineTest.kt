package app.lyrify.huddle

import app.lyrify.huddle.Timeline.Command
import app.lyrify.huddle.Timeline.Entry
import app.lyrify.huddle.Timeline.Mode
import app.lyrify.huddle.Timeline.Outcome
import app.lyrify.huddle.Timeline.Place
import app.lyrify.huddle.Timeline.Start
import app.lyrify.huddle.Timeline.Tapped
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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

    private fun Timeline.does(command: Command, serverNow: Long): Timeline = apply(command, serverNow, LEAD)

    /**
     * [phone]'s next tap ([action]) at [serverNow], from what the room names then, or from [c] at [positionMs] (a SEEK's
     * drag), having seen seq [o], its tap [a] still unanswered, let in by the host's gate or not ([allowed]).
     */
    private fun Timeline.tap(action: CampAction, serverNow: Long, phone: String = ROOK, positionMs: Long? = null, c: Start? = rebased(serverNow).named?.start, o: Long = seq, a: Long? = null, allowed: Boolean = true): Timeline =
        does(Command.Tap(by(phone), a, action, o, c, positionMs ?: rebased(serverNow).namedMs(serverNow), allowed), serverNow)

    /** [phone]'s next tap: one past its last logged counter, which the log keeps however much it dropped. */
    private fun Timeline.by(phone: String = ROOK) = Tapped(phone, (taps.filter { it.by.phone == phone }.maxOfOrNull { it.by.t } ?: 0) + 1)

    private fun Timeline.pick(id: Long, serverNow: Long, positionMs: Long = 0) = does(Command.Pick(by(), null, id, positionMs), serverNow)

    /** A remove of [id] from a face showing [c], by default the start the room names. */
    private fun Timeline.remove(id: Long, serverNow: Long, c: Start? = rebased(serverNow).named?.start) = does(Command.Remove(by(), null, id, c), serverNow)

    private fun Timeline.playNow(serverNow: Long) = does(Command.PlayNow(by(), null, listOf(Entry(0, FERN, "h-f"))), serverNow)

    private val Timeline.outcomes get() = taps.map { it.outcome }

    private val Timeline.ids get() = entries.map { it.id }

    /** Run out past Ember's end, pinned there. */
    private val ranOut get() = camp().rebased(10 * SONG_MS)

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
        assertEquals(listOf("Birch", "Cedar"), sent.state.next.map { it.song.title })
        assertEquals(listOf(2L, 3L), sent.ids)
        assertEquals(1L, sent.c)
        assertEquals(1, sent.cn)
    }

    @Test
    fun `a send's cards say who added each song and whether it is their favourite, next and once it plays (18_26 item 1)`() {
        val added = camp().does(Command.Add(listOf(Entry(0, FERN, "h-f", by = KIT, favourite = true)), next = true), 5_000)
        assertEquals(CampSong(FERN, "h-f", KIT, favourite = true), added.wire(5_000).state.next.first())
        val playing = added.wire(SONG_MS + 500).state
        assertEquals(Triple(FERN, KIT, true), Triple(playing.song, playing.by, playing.favourite))
    }

    @Test
    fun `one send lists every read song to come, so a phone that takes no other walks it across four songs to Ember (18_23 item 7, council r7 Grok P2)`() {
        assertEquals(Triple("h-5", 2_000L, 79_000L), read(camp().wire(1_000).state, 81_000))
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
    fun `a state rebased to any later time reads the place a send then reads, playing, waiting for a start or at a boundary wait (at(t))`() {
        val camps = listOf(
            camp(),
            camp(cold = setOf(3)),
            camp().copy(pending = Place(4, 2, 3_000, 8_000)),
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

    @Test
    fun `a natural walk takes the number a held move took, and a tap is judged by the whole start, the hold's never the walk's (18_13)`() {
        val held = camp(cold = setOf(3)).pick(3, 5_000).rebased(20_000)
        assertEquals(Place(3, 2, 0, 5_000), held.held)
        assertEquals(Place(2, 2, 0, 19_000, from = Start(1, 1)), held.current)
        val next = held.tap(CampAction.NEXT, 20_000, c = Start(3, 2))
        assertEquals(Start(4, 3), next.taps.last().target)
        assertEquals(Outcome.STALE, held.tap(CampAction.NEXT, 20_000, c = Start(5, 2)).taps.last().outcome)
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
    fun `a song's dedication rides its entry through a fold, the wire and a new host's rebuild, the state's own once it plays (4_5)`() {
        val note = CampDedication(WREN, "this solo is yours")
        val sent = camp().does(Command.Add(listOf(Entry(0, FERN, "h-f", ROOK, dedication = note)), next = true), 2_000).wire(2_000)
        assertEquals(note, sent.state.next.first().dedication)
        assertNull(sent.state.dedication)
        val rebuilt = Timeline.rebuilt(WREN, sent, seq = 100, rev = 1, serverNow = 2_500)
        assertEquals(note, rebuilt.entries.first { it.hash == "h-f" }.dedication)
        val playing = rebuilt.wire(2_500 + SONG_MS).state
        assertEquals("h-f", playing.hash)
        assertEquals(note, playing.dedication)
        assertNull(playing.next.firstNotNullOfOrNull { it.dedication })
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
    fun `a new host rebuilding a song that ended with nothing after it runs out, and a state that says paused rebuilds playing, there is no pause for everyone (16_4, 18_14)`() {
        val waiting = camp(cold = setOf(2)).wire(SONG_MS + 3_000)
        for (sent in listOf(waiting, waiting.copy(state = waiting.state.copy(playing = false)))) {
            val ended = Timeline.rebuilt(WREN, sent, seq = 100, rev = 1, serverNow = SONG_MS + 4_000)
            assertEquals(Mode.RAN_OUT, ended.mode)
            assertEquals(Place(1, 1, SONG_MS, SONG_MS + 4_000), ended.current)
        }
        val playing = camp().wire(5_000)
        val paused = Timeline.rebuilt(WREN, playing.copy(state = playing.state.copy(playing = false)), seq = 100, rev = 1, serverNow = 6_000)
        assertEquals(Mode.PLAYING, paused.mode)
        assertEquals(7_000, paused.wire(7_000).state.positionMs)
        assertEquals(true, paused.wire(7_000).state.playing)
    }

    // The transition table (section 3): Next

    @Test
    fun `next while playing stamps the song after the current one from 0 as a new start, and on the last song is a no-op, LAST (18_9)`() {
        val next = camp().tap(CampAction.NEXT, 5_000)
        assertEquals(Place(2, 2, 0, 5_450), next.pending)
        assertEquals(1, next.rev)
        assertEquals(listOf(Outcome.APPLIED), next.outcomes)
        assertEquals(5_450L, next.wire(5_000).state.startMs)
        val last = camp().rebased(4 * SONG_MS).tap(CampAction.NEXT, 4 * SONG_MS)
        assertNull(last.pending)
        assertEquals(0, last.rev)
        assertEquals(listOf(Outcome.LAST), last.outcomes)
    }

    @Test
    fun `next with a start waiting goes on from its target with a new stamp, run out it is a no-op`() {
        assertEquals(Place(3, 3, 0, 5_550), camp().tap(CampAction.NEXT, 5_000).tap(CampAction.NEXT, 5_100).pending)
        val ranOut = ranOut.tap(CampAction.NEXT, 10 * SONG_MS)
        assertEquals(Mode.RAN_OUT, ranOut.mode)
        assertEquals(listOf(Outcome.LAST), ranOut.outcomes)
    }

    // Previous

    @Test
    fun `previous past 3 s restarts the song, a new start, at 3 s or inside goes back a song, or restarts the first`() {
        assertEquals(Place(1, 2, 0, 5_450), camp().tap(CampAction.PREVIOUS, 5_000).pending)
        assertEquals(Place(1, 3, 0, 20_450), camp().tap(CampAction.PREVIOUS, 20_000).pending)
        assertEquals(Place(1, 3, 0, 22_450), camp().tap(CampAction.PREVIOUS, 22_000).pending)
        assertEquals(Place(2, 3, 0, 22_451), camp().tap(CampAction.PREVIOUS, 22_001).pending)
        assertEquals(Place(1, 2, 0, 1_450), camp().tap(CampAction.PREVIOUS, 1_000).pending)
    }

    @Test
    fun `previous with a start waiting judges 3 s on the waiting place, run out it plays the last song again`() {
        val waiting = camp().tap(CampAction.NEXT, 5_000)
        assertEquals(Place(1, 3, 0, 5_550), waiting.tap(CampAction.PREVIOUS, 5_100).pending)
        assertEquals(Place(2, 3, 0, 5_650), waiting.tap(CampAction.SEEK, 5_100, positionMs = 8_000).tap(CampAction.PREVIOUS, 5_200).pending)
        val again = ranOut.tap(CampAction.PREVIOUS, 10 * SONG_MS)
        assertEquals(Mode.PLAYING, again.mode)
        assertEquals(Place(5, 6, 0, 10 * SONG_MS + 450), again.pending)
    }

    @Test
    fun `a seek in the song playing and a Previous back to its start are stamped on the seek lead, a move to another song on the load lead (sync441)`() {
        fun Timeline.seekLed(action: CampAction, serverNow: Long, positionMs: Long? = null) =
            apply(Command.Tap(by(), null, action, seq, rebased(serverNow).named?.start, positionMs ?: rebased(serverNow).namedMs(serverNow)), serverNow, LEAD, seekLead = 100)
        assertEquals(Place(1, 1, 8_000, 5_250), camp().seekLed(CampAction.SEEK, 5_000, 8_000).pending)
        assertEquals(Place(1, 2, 0, 5_250), camp().seekLed(CampAction.PREVIOUS, 5_000).pending)
        assertEquals(Place(1, 3, 0, 20_450), camp().seekLed(CampAction.PREVIOUS, 20_000).pending)
        assertEquals(Place(2, 3, 0, 22_251), camp().seekLed(CampAction.PREVIOUS, 22_001).pending)
        assertEquals(Place(2, 2, 0, 5_450), camp().seekLed(CampAction.NEXT, 5_000).pending)
        // A seek of a start waiting: in its song, the seek lead; a start of another song waiting, its load lead.
        assertEquals(Place(1, 1, 9_000, 5_350), camp().seekLed(CampAction.SEEK, 5_000, 8_000).seekLed(CampAction.SEEK, 5_100, 9_000).pending)
        assertEquals(Place(2, 2, 8_000, 5_550), camp().tap(CampAction.NEXT, 5_000).seekLed(CampAction.SEEK, 5_100, 8_000).pending)
    }

    @Test
    fun `run out on a song removed, Previous plays the last song still in the Camp again and Next is LAST, never GONE (17_3 nit 12, 18_21 item 4, council r5 Opus F4)`() {
        // Ember playing is removed: the Camp runs out pinned on the removed Ember's end.
        val out = camp().rebased(81_000).remove(5, 81_000).sent()
        assertEquals(Mode.RAN_OUT, out.mode)
        val back = out.tap(CampAction.PREVIOUS, 82_000, KIT, c = Start(5, 5), positionMs = SONG_MS)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED), back.outcomes)
        assertEquals(Place(4, 6, 0, 82_450), back.pending)
        assertEquals(listOf(Outcome.APPLIED, Outcome.LAST), out.tap(CampAction.NEXT, 82_000, KIT, c = Start(5, 5), positionMs = SONG_MS).outcomes)
        // A removed Ember 2 s long: Previous from its end goes on from Driftwood's end, so it plays Driftwood again, never Cedar (18.22 item 5, council r6 Opus F5).
        val short = camp().does(Command.Length(5, 2_000), 1_000).rebased(80_000).remove(5, 80_000).sent()
        assertEquals(Mode.RAN_OUT, short.mode)
        assertEquals(Place(4, 6, 0, 81_450), short.tap(CampAction.PREVIOUS, 81_000, KIT, c = Start(5, 5), positionMs = 2_000).pending)
    }

    @Test
    fun `a song of unknown length stands, never walks, the send stays on it and a phone reads it there (18_22 item 7, council r6 Grok P3)`() {
        val unknown = Timeline.started(ROOK, songs.map { it.copy(card = if (it.id == 1L) it.card.copy(durationMs = 0) else it.card, hash = "h-${it.id}") }, playing = 0, positionMs = 1_000, serverNow = 0)
        val later = unknown.rebased(60_000)
        assertEquals(Mode.PLAYING, later.mode)
        assertEquals(Start(1, 1), later.named?.start)
        assertEquals(Triple("h-1", 61_000L, -1_000L), read(later.wire(60_000).state, 60_000))
    }

    @Test
    fun `a song of unknown length playing takes a length sent for it and walks on at its end, and a seek or pick of one goes anywhere past 0 (18_23 item 6, council r7 Opus F2)`() {
        val unknown = Timeline.started(ROOK, songs.map { it.copy(card = if (it.id <= 2L) it.card.copy(durationMs = 0) else it.card, hash = "h-${it.id}") }, playing = 0, positionMs = 1_000, serverNow = 0)
        val known = unknown.does(Command.Length(1, 30_000), 5_000)
        assertEquals(Place(2, 2, 0, 29_000, from = Start(1, 1)), known.rebased(29_100).current)
        assertEquals(Place(1, 1, 90_000, 5_450), unknown.tap(CampAction.SEEK, 5_000, positionMs = 90_000).pending)
        assertEquals(Place(1, 1, 0, 5_450), unknown.tap(CampAction.SEEK, 5_000, positionMs = -500).pending)
        assertEquals(Place(2, 2, 50_000, 5_450), unknown.pick(2, 5_000, positionMs = 50_000).pending)
    }

    // SEEK

    @Test
    fun `a seek keeps its start, clamped to the song, stamped while playing or waiting, a no-op run out`() {
        assertEquals(Place(1, 1, 12_000, 5_450), camp().tap(CampAction.SEEK, 5_000, positionMs = 12_000).pending)
        assertEquals(SONG_MS - 1, camp().tap(CampAction.SEEK, 5_000, positionMs = 25_000).pending?.positionMs)
        assertEquals(1, camp().tap(CampAction.SEEK, 5_000, positionMs = 12_000).starts)
        assertEquals(Place(2, 2, 4_000, 5_550), camp().tap(CampAction.NEXT, 5_000).tap(CampAction.SEEK, 5_100, positionMs = 4_000).pending)
        assertEquals(listOf(Outcome.NOT_NAMED), ranOut.tap(CampAction.SEEK, 10 * SONG_MS, positionMs = 1_000).outcomes)
    }

    // Pick and playNow

    @Test
    fun `a pick stamps its song from its place, a new stamp over a waiting start, and plays again from run out`() {
        assertEquals(Place(4, 2, 0, 5_450), camp().pick(4, 5_000).pending)
        assertEquals(Place(4, 3, 0, 5_550), camp().tap(CampAction.NEXT, 5_000).pick(4, 5_100).pending)
        assertEquals(Place(4, 2, 7_000, 5_450), camp().pick(4, 5_000, positionMs = 7_000).pending)
        val again = ranOut.pick(3, 10 * SONG_MS)
        assertEquals(Mode.PLAYING, again.mode)
        assertEquals(Place(3, 6, 0, 10 * SONG_MS + 450), again.pending)
    }

    @Test
    fun `a pick's place is held to its song's bar by the length known at fold, as a seek's is (18_20 item 9, checker seed 13327)`() {
        // Driftwood turns out 5 s long before Rook's pick at 15 s folds: it starts 1 ms before its end, and the record says so.
        val short = camp().does(Command.Length(4, 5_000), 1_000).pick(4, 5_000, positionMs = 15_000)
        assertEquals(Place(4, 2, 4_999, 5_450), short.pending)
        assertEquals(Start(4, 2) to 4_999L, short.taps.single().let { it.target to it.targetMs })
        // Not read yet, the held place is held to the bar too.
        assertEquals(Place(4, 2, 4_999, 5_000), camp(cold = setOf(4)).does(Command.Length(4, 5_000), 1_000).pick(4, 5_000, positionMs = 15_000).held)
    }

    @Test
    fun `playNow adds its songs next and starts the first under one stamp, and plays again from run out`() {
        val now = camp().playNow(5_000)
        assertEquals(listOf(1L, 6L, 2L, 3L, 4L, 5L), now.ids)
        assertEquals(Place(6, 2, 0, 5_450), now.pending)
        assertEquals("Fern", now.wire(5_000).state.song?.title)
        assertEquals(5_450L, now.wire(5_000).state.startMs)
        val again = ranOut.playNow(10 * SONG_MS)
        assertEquals(Mode.PLAYING, again.mode)
        assertEquals(Place(6, 6, 0, 10 * SONG_MS + 450), again.pending)
    }

    @Test
    fun `a playNow that adds nothing, no songs or the queue full, is ALREADY_THERE and changes nothing (18_13)`() {
        val empty = camp().does(Command.PlayNow(Tapped(ROOK, 1), null, emptyList()), 6_000)
        assertEquals(listOf(Outcome.ALREADY_THERE), empty.outcomes)
        assertEquals(camp().wire(6_000), empty.wire(6_000).copy(k = emptyMap()))
        val full = camp().does(Command.Add(List(Timeline.CAMP_QUEUE_MAX) { Entry(0, FERN) }, next = false), 5_000)
        val more = full.does(Command.PlayNow(Tapped(ROOK, 1), null, listOf(Entry(0, GORSE, "h-g"))), 6_000)
        assertEquals(listOf(Outcome.ALREADY_THERE), more.outcomes)
        assertEquals(full.wire(6_000), more.wire(6_000).copy(k = emptyMap()))
    }

    // Play, End

    @Test
    fun `run out the Camp waits silent, the host's Play being no command, till an add or a pick (18_15, 18_16 item 5)`() {
        val later = ranOut.rebased(20 * SONG_MS)
        assertEquals(Mode.RAN_OUT, later.mode)
        assertNull(later.pending)
        assertEquals(ranOut.wire(10 * SONG_MS).copy(state = ranOut.wire(10 * SONG_MS).state.copy(serverMs = 20 * SONG_MS)), later.wire(20 * SONG_MS))
        assertEquals(Place(4, 6, 0, 20 * SONG_MS + 450), later.pick(4, 20 * SONG_MS).pending)
    }

    @Test
    fun `end ends the Camp from any mode, and once ended every command is a no-op`() {
        for ((camp, t) in listOf(camp() to 6_000L, camp().tap(CampAction.NEXT, 5_000) to 5_100L, ranOut to 10 * SONG_MS)) {
            val ended = camp.does(Command.End, t)
            assertEquals(Mode.ENDED, ended.mode)
            assertEquals(true, ended.wire(t).state.ended)
            assertSame(ended, ended.tap(CampAction.NEXT, t + 1_000))
            assertSame(ended, ended.does(Command.Unshuffle, t + 1_000))
        }
    }

    // Edits

    @Test
    fun `add with Play next goes after the cursor's earlier Play next songs, or the waiting start's target, and a song already coming moves there`() {
        val twice = camp().does(Command.Add(listOf(Entry(0, FERN, "h-f")), next = true), 5_000).does(Command.Add(listOf(Entry(0, GORSE, "h-g")), next = true), 5_100)
        assertEquals(listOf(1L, 6L, 7L, 2L, 3L, 4L, 5L), twice.ids)
        assertEquals(8, twice.nextId)
        val waiting = camp().tap(CampAction.NEXT, 5_000).tap(CampAction.NEXT, 5_100).does(Command.Add(listOf(Entry(0, FERN, "h-f")), next = true), 5_200)
        assertEquals(listOf(1L, 2L, 3L, 6L, 4L, 5L), waiting.ids)
        val moved = camp().does(Command.Add(listOf(Entry(0, songs[3].card, "h-4")), next = true), 5_000)
        assertEquals(listOf(1L, 4L, 2L, 3L, 5L), moved.ids)
        assertEquals(6, moved.nextId)
    }

    @Test
    fun `add at the end goes before the songs Autoplay fed, a song already coming stays, and from run out the room plays the first added`() {
        val fed = camp().does(Command.Add(listOf(Entry(0, FERN, "h-f", fed = true)), next = false), 5_000)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L), fed.ids)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 7L, 6L), fed.does(Command.Add(listOf(Entry(0, GORSE, "h-g")), next = false), 5_100).ids)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), camp().does(Command.Add(listOf(Entry(0, songs[3].card, "h-4")), next = false), 5_000).ids)
        val again = ranOut.does(Command.Add(listOf(Entry(0, FERN, "h-f")), next = false), 10 * SONG_MS)
        assertEquals(Mode.PLAYING, again.mode)
        assertEquals(Place(6, 6, 0, 10 * SONG_MS + 450, from = Start(5, 5), fromOut = true), again.pending)
    }

    @Test
    fun `a member's Play next of a song already coming takes it over with their dedication, its favourite kept, whether the host's own, Autoplay's or another member's plain add`() {
        val dedication = CampDedication(ROOK, "for you")
        for ((twin, next) in listOf(Entry(0, FERN, "h-f", by = ROOK, favourite = true) to false, Entry(0, FERN, "h-f", by = ROOK, fed = true) to false, Entry(0, FERN, "h-f", by = AUK) to true)) {
            val coming = camp().does(Command.Add(listOf(twin), next), 5_000)
            val added = coming.does(Command.Add(listOf(Entry(0, FERN, "h-f", by = WREN, dedication = dedication)), next = true), 5_100)
            assertEquals("moved, not twice: $twin", listOf(1L, 6L, 2L, 3L, 4L, 5L), added.ids)
            val moved = added.entries[1]
            assertEquals(WREN, moved.by)
            assertEquals(dedication, moved.dedication)
            assertEquals(twin.favourite, moved.favourite)
            assertFalse("the member's now, not Autoplay's: $twin", moved.fed)
            assertTrue(moved.playNext)
        }
    }

    @Test
    fun `a member's Play next of Autoplay's song already coming makes it theirs, so a full Camp never drops it for a later add`() {
        val dedication = CampDedication(ROOK, "for you")
        val full = Timeline.started(ROOK, List(Timeline.CAMP_QUEUE_MAX) { Entry(it + 1L, FERN, "h-$it", by = if (it == 0 || it == 499) ROOK else AUK, fed = it == 499) }, playing = 0, positionMs = 0, serverNow = 0)
        val taken = full.does(Command.Add(listOf(Entry(0, FERN, "h-499", by = WREN, dedication = dedication)), next = true), 5_000)
        val later = taken.does(Command.Add(listOf(Entry(0, GORSE, "h-a", by = AUK)), next = true), 5_100)
        val kept = later.entries.firstOrNull { it.id == 500L }
        assertEquals(WREN to dedication, kept?.by to kept?.dedication)
    }

    @Test
    fun `the host's plain Play next of Autoplay's song already coming makes it a pick, so a full Camp never drops it`() {
        val full = Timeline.started(ROOK, List(Timeline.CAMP_QUEUE_MAX) { Entry(it + 1L, FERN, "h-$it", by = if (it == 0 || it == 499) ROOK else AUK, fed = it == 499) }, playing = 0, positionMs = 0, serverNow = 0)
        val picked = full.does(Command.Add(listOf(Entry(0, FERN, "h-499", by = ROOK)), next = true), 5_000)
        val later = picked.does(Command.Add(listOf(Entry(0, GORSE, "h-a", by = AUK)), next = true), 5_100)
        assertTrue(500L in later.ids)
    }

    @Test
    fun `the host's plain Play next or Play now of a member's song already coming moves it as it is, the member's credit kept`() {
        val coming = camp().does(Command.Add(listOf(Entry(0, FERN, "h-f", by = AUK)), next = false), 5_000)
        val next = coming.does(Command.Add(listOf(Entry(0, FERN, "h-f", by = ROOK)), next = true), 5_100)
        assertEquals(listOf(1L, 6L, 2L, 3L, 4L, 5L), next.ids)
        assertEquals(AUK, next.entries[1].by)
        val now = coming.does(Command.PlayNow(Tapped(ROOK, 1), null, listOf(Entry(0, FERN, "h-f", by = ROOK))), 5_100)
        assertEquals(6L, now.pending?.entryId)
        assertEquals(AUK, now.entries.single { it.id == 6L }.by)
    }

    @Test
    fun `a member's dedicated Play next of a song already coming with someone else's dedication goes in as its own entry right after it, that dedication left with its giver`() {
        val theirs = CampDedication(ROOK, "from Auk")
        val mine = CampDedication(ROOK, "from Wren")
        val coming = camp().does(Command.Add(listOf(Entry(0, FERN, "h-f", by = AUK, dedication = theirs)), next = true), 5_000)
        val added = coming.does(Command.Add(listOf(Entry(0, FERN, "h-f", by = WREN, dedication = mine)), next = true), 5_100)
        assertEquals(listOf(1L, 6L, 7L, 2L, 3L, 4L, 5L), added.ids)
        assertEquals(listOf(AUK to theirs, WREN to mine), added.entries.slice(1..2).map { it.by to it.dedication })
    }

    @Test
    fun `a member's plain Play next of a song already coming with someone else's dedication moves it up as it is, so it plays once`() {
        val theirs = CampDedication(ROOK, "from Auk")
        val coming = camp().does(Command.Add(listOf(Entry(0, FERN, "h-f", by = AUK, dedication = theirs)), next = false), 5_000)
        val added = coming.does(Command.Add(listOf(Entry(0, FERN, "h-f", by = WREN)), next = true), 5_100)
        assertEquals(listOf(1L, 6L, 2L, 3L, 4L, 5L), added.ids)
        val moved = added.entries[1]
        assertEquals(AUK to theirs, moved.by to moved.dedication)
        assertTrue(moved.playNext)
    }

    @Test
    fun `a member's add to a full Camp drops the oldest played song first, then Autoplay's last song to come, never a song someone picked, and with none of them goes past it`() {
        val dedication = CampDedication(AUK, "for you")
        val full = Timeline.started(ROOK, List(Timeline.CAMP_QUEUE_MAX) { Entry(it + 1L, FERN, "h-$it", by = if (it in 400..489) AUK else ROOK, fed = it in 490..491, dedication = if (it == 492) dedication else null) }, playing = 2, positionMs = 0, serverNow = 0)
        fun Timeline.added(hash: String, by: String = WREN, fed: Boolean = false) = does(Command.Add(listOf(Entry(0, GORSE, hash, by = by, fed = fed)), next = !fed), 5_000)
        val played = full.added("h-a").added("h-b")
        assertEquals(Timeline.CAMP_QUEUE_MAX, played.entries.size)
        assertEquals("the two played first", listOf(3L, 501L, 502L), played.ids.take(3))
        assertEquals("the host's own add keeps what fits", played.ids, played.added("h-x", by = ROOK).ids)
        assertEquals("and Autoplay's", played.ids, played.added("h-y", fed = true).ids)
        val one = played.added("h-c")
        assertEquals(Timeline.CAMP_QUEUE_MAX, one.entries.size)
        assertTrue("then Autoplay's last", 492L !in one.ids && 491L in one.ids)
        val both = one.added("h-d")
        assertFalse(491L in both.ids)
        val over = both.added("h-e")
        assertEquals("then past it", Timeline.CAMP_QUEUE_MAX + 1, over.entries.size)
        assertTrue("never a song someone picked", ((3L..490L) + (493L..500L)).all { it in over.ids })
    }

    @Test
    fun `a member's add to a full Camp with nothing to make room for it goes past CAMP_QUEUE_MAX up to CAMP_QUEUE_CEILING, then nowhere`() {
        val members = Timeline.started(ROOK, List(Timeline.CAMP_QUEUE_MAX) { Entry(it + 1L, FERN, "h-$it", by = if (it == 0) ROOK else AUK) }, playing = 0, positionMs = 0, serverNow = 0)
        val over = members.does(Command.Add(listOf(Entry(0, GORSE, "h-a", by = WREN)), next = true), 5_000)
        assertEquals(Timeline.CAMP_QUEUE_MAX + 1, over.entries.size)
        assertEquals(501L, over.ids[1])
        val ceiling = over.does(Command.Add(List(Timeline.CAMP_QUEUE_CEILING) { Entry(0, GORSE, "h-b$it", by = WREN) }, next = true), 5_100)
        assertEquals(Timeline.CAMP_QUEUE_CEILING, ceiling.entries.size)
        assertEquals("past it, nowhere", ceiling.ids, ceiling.does(Command.Add(listOf(Entry(0, GORSE, "h-c", by = WREN)), next = true), 5_200).ids)
        assertEquals("the host's own add keeps what fits", members.ids, members.does(Command.Add(listOf(Entry(0, GORSE, "h-d", by = ROOK)), next = true), 5_300).ids)
    }

    @Test
    fun `from run out, a Next from the run-out face goes one song on to the first song added, ALREADY_THERE while the room walks there or plays it (18_23 item 4, council r7 Opus F5)`() {
        val added = ranOut.does(Command.Add(listOf(Entry(0, FERN, "h-f"), Entry(0, GORSE, "h-g")), next = false), 10 * SONG_MS)
        for (at in listOf(10 * SONG_MS + 100, 10 * SONG_MS + 1_000)) {
            val next = added.tap(CampAction.NEXT, at, KIT, c = Start(5, 5), positionMs = SONG_MS)
            assertEquals(listOf(Outcome.ALREADY_THERE), next.outcomes)
            assertEquals(Start(6, 6), next.taps.single().target)
            assertEquals(Start(6, 6), next.rebased(at).named?.start)
        }
        // Once Fern has played to its end the room walks on as ever: a Next from Fern's end passes Gorse, where the room walked, to Heath (18.25 item 1).
        val past = ranOut.does(Command.Add(listOf(Entry(0, FERN, "h-f"), Entry(0, GORSE, "h-g"), Entry(0, HEATH, "h-h")), next = false), 10 * SONG_MS)
        val next = past.tap(CampAction.NEXT, 11 * SONG_MS + 1_000, KIT, c = Start(6, 6), positionMs = SONG_MS)
        assertEquals(listOf(Outcome.APPLIED), next.outcomes)
        assertEquals(Start(8, 8), next.taps.single().target)
    }

    @Test
    fun `from run out an unread song added or played now is held, silent till it is read, and a second add leaves that hold (18_19 item 4, council r3 Grok P2)`() {
        val added = ranOut.does(Command.Add(listOf(Entry(0, GORSE)), next = true), 10 * SONG_MS)
        assertEquals(Mode.RAN_OUT, added.mode)
        assertEquals(Place(6, 6, 0, 10 * SONG_MS), added.held)
        assertEquals(null, added.pending)
        val twice = added.does(Command.Add(listOf(Entry(0, FERN)), next = true), 10 * SONG_MS + 100)
        assertEquals(Place(6, 6, 0, 10 * SONG_MS), twice.held)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L, 6L, 7L), twice.ids)
        val read = added.does(Command.Hashed(6, "h-g"), 10 * SONG_MS + 1_000)
        assertEquals(Mode.PLAYING, read.mode)
        assertEquals(Place(6, 6, 0, 10 * SONG_MS + 1_450), read.pending)
        val now = ranOut.does(Command.PlayNow(Tapped(ROOK, 1), null, listOf(Entry(0, GORSE))), 10 * SONG_MS)
        assertEquals(listOf(Outcome.HELD), now.outcomes)
        assertEquals(Mode.RAN_OUT, now.mode)
        assertEquals(Place(6, 6, 0, 10 * SONG_MS), now.held)
        // Its scrub seeks that hold, the named start, though the room is still run out (P3; Grok r6).
        val seeked = now.tap(CampAction.SEEK, 10 * SONG_MS + 100, c = Start(6, 6), positionMs = 5_000, a = 1)
        assertEquals(listOf(Outcome.HELD, Outcome.APPLIED), seeked.outcomes)
        assertEquals(Place(6, 6, 5_000, 10 * SONG_MS), seeked.held)
        assertEquals(Mode.RAN_OUT, seeked.mode)
    }

    @Test
    fun `an add keeps what fits in CAMP_QUEUE_MAX songs`() {
        val full = camp().does(Command.Add(List(600) { Entry(0, FERN) }, next = false), 5_000)
        assertEquals(Timeline.CAMP_QUEUE_MAX, full.entries.size)
        assertEquals(501, full.nextId)
    }

    @Test
    fun `removing a waiting start's target moves it on to the song after, same start time, with none after the start is called off and the song plays on`() {
        val on = camp().tap(CampAction.NEXT, 5_000).remove(2, 5_100)
        assertEquals(Place(3, 3, 0, 5_450), on.pending)
        assertEquals(listOf(1L, 3L, 4L, 5L), on.ids)
        assertEquals(Start(3, 3), on.taps.first().target)
        val off = camp().pick(5, 5_000).remove(5, 5_100)
        assertNull(off.pending)
        assertEquals(listOf(Outcome.LAST, Outcome.APPLIED), off.outcomes)
        assertEquals(6_100, off.wire(5_100).state.positionMs)
        assertEquals("Alder", off.wire(5_100).state.song?.title)
    }

    @Test
    fun `removing the song playing moves the room on to the song after it, a stamped start, the removed song sent till then, the last one runs out at once`() {
        val removed = camp().remove(1, 5_000)
        assertEquals(Place(2, 2, 0, 5_450), removed.pending)
        assertEquals("Birch", removed.wire(5_000).state.song?.title)
        assertEquals(listOf(Outcome.APPLIED), removed.outcomes)
        assertEquals(listOf(2L, 3L, 4L, 5L), removed.rebased(6_000).ids)
        val last = camp().rebased(4 * SONG_MS).remove(5, 4 * SONG_MS)
        assertEquals(Mode.RAN_OUT, last.mode)
        assertNull(campPlace(last.wire(4 * SONG_MS).state, 4 * SONG_MS))
    }

    @Test
    fun `removing the song playing with the song after it unread holds the move on, the removed song sounding till it is read`() {
        val removed = camp(cold = setOf(2)).remove(1, 5_000)
        assertEquals(Place(2, 2, 0, 5_000), removed.held)
        assertEquals(listOf(Outcome.HELD), removed.outcomes)
        assertEquals("Alder", removed.wire(5_000).state.song?.title)
        assertEquals(6_000, removed.wire(5_000).state.positionMs)
        val read = removed.does(Command.Hashed(2, "h-2"), 6_000)
        assertEquals(Place(2, 2, 0, 6_450), read.pending)
        assertEquals(listOf(Outcome.APPLIED), read.outcomes)
    }

    @Test
    fun `a length report for the removed song still sounding ends it now like any song playing, the move on still held (section 7, checker seeds 267 and 726)`() {
        val ended = camp(cold = setOf(2)).remove(1, 5_000).does(Command.Length(1, 3_000), 6_000)
        assertEquals(3_000, ended.wire(6_000).state.positionMs)
        assertEquals(Place(2, 2, 0, 5_000), ended.held)
    }

    @Test
    fun `removing the song playing while a picked song waits in the held slot lists no next songs till the waiting song starts, so no phone walks on alone (18_16 item 4, council F3)`() {
        val removed = camp(cold = setOf(4)).pick(4, 5_000).remove(1, 5_100)
        assertEquals(Place(4, 2, 0, 5_000), removed.held)
        for (t in listOf(5_100L, 25_000L)) {
            assertEquals("$t", emptyList<CampSong>(), removed.wire(t).state.next)
            assertEquals("$t", emptyList<Long>(), removed.wire(t).ids)
        }
        val read = removed.does(Command.Hashed(4, "h-4"), 26_000)
        assertEquals(listOf(5L), read.wire(26_450).ids)
    }

    @Test
    fun `removing the song playing behind a held move drops a seek of it stamped, so once the held move fails the room goes on at once, never stuck on the removed song (checker seeds 147173 and 165399)`() {
        val removed = camp(cold = setOf(5)).tap(CampAction.SEEK, 5_000, positionMs = 8_000).pick(5, 5_100).remove(1, 5_200)
        assertEquals(Place(5, 2, 0, 5_100), removed.held)
        assertNull(removed.pending)
        // The last song cannot be read: the held move ends with nothing after it.
        val failed = removed.does(Command.Unreadable(5), 6_000)
        assertEquals(Place(2, 3, 0, 6_450, from = Start(1, 1)), failed.pending)
    }

    @Test
    fun `removing the song playing behind a waiting start leaves the start`() {
        val waiting = camp().tap(CampAction.NEXT, 5_000).remove(1, 5_100)
        assertEquals(Place(2, 2, 0, 5_450), waiting.pending)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED), waiting.outcomes)
    }

    @Test
    fun `removing the song playing while a seek of it is stamped drops the seek and is the remover's move on, so its chained Next goes on from it (council F7)`() {
        val seeked = camp().tap(CampAction.SEEK, 5_000, positionMs = 8_000)
        val removed = seeked.does(Command.Remove(Tapped(WREN, 1), null, 1, Start(1, 1)), 5_100)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED), removed.outcomes)
        assertEquals(Start(2, 2), removed.taps.last().target)
        assertEquals(Place(2, 2, 0, 5_550), removed.pending)
        // The remover's Next made before it saw the answer goes on from Birch; another phone's Next from Alder finds it removed, GONE checked first (17.3, 18.16 item 2).
        val chained = removed.tap(CampAction.NEXT, 5_200, WREN, c = Start(1, 1), o = 0, a = 1)
        assertEquals(Outcome.APPLIED, chained.outcomes.last())
        assertEquals(Place(3, 3, 0, 5_650), chained.pending)
        val other = removed.tap(CampAction.NEXT, 5_200, KIT, c = Start(1, 1), o = 0)
        assertEquals(Outcome.GONE, other.outcomes.last())
        assertEquals(Place(2, 2, 0, 5_550), other.pending)
        // The song after it unread: the move on is held, the seek still dropped.
        val cold = camp(cold = setOf(2)).tap(CampAction.SEEK, 5_000, positionMs = 8_000).remove(1, 5_100)
        assertEquals(listOf(Outcome.APPLIED, Outcome.HELD), cold.outcomes)
        assertEquals(Place(2, 2, 0, 5_100), cold.held)
        assertNull(cold.pending)
    }

    @Test
    fun `removing any other song drops it in every mode`() {
        for (camp in listOf(camp(), camp().tap(CampAction.NEXT, 5_000))) assertEquals(listOf(1L, 2L, 3L, 5L), camp.remove(4, 6_000).ids)
        assertEquals(listOf(1L, 2L, 3L, 5L), ranOut.remove(4, 10 * SONG_MS).ids)
    }

    @Test
    fun `move reorders the songs to come only, never the song named or one before it`() {
        assertEquals(listOf(1L, 5L, 2L, 3L, 4L), camp().does(Command.Move(5, 2), 5_000).ids)
        assertEquals(listOf(1L, 3L, 4L, 5L, 2L), camp().does(Command.Move(2, null), 5_000).ids)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), camp().does(Command.Move(1, null), 5_000).ids)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), camp().does(Command.Move(3, 1), 5_000).ids)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), camp().tap(CampAction.NEXT, 5_000).tap(CampAction.NEXT, 5_100).does(Command.Move(2, null), 5_200).ids)
    }

    @Test
    fun `shuffle mixes the songs to come only, Play next ones first, and unshuffle restores the order, Play next songs added since right after the cursor`() {
        // Seed 7 happens to leave Birch, Cedar, Driftwood and Ember in place, so seed 8 shows the songs to come really move.
        val shuffled = camp().does(Command.Add(listOf(Entry(0, FERN, "h-f")), next = true), 4_000).does(Command.Shuffle(8), 5_000)
        assertEquals(listOf(1L, 6L, 3L, 5L, 2L, 4L), shuffled.ids)
        assertEquals(shuffled.current, camp().does(Command.Add(listOf(Entry(0, FERN, "h-f")), next = true), 4_000).rebased(5_000).current)
        val added = shuffled.does(Command.Add(listOf(Entry(0, GORSE, "h-g")), next = true), 5_100)
        val restored = added.does(Command.Unshuffle, 5_200)
        assertEquals(listOf(1L, 7L, 6L, 2L, 3L, 4L, 5L), restored.ids)
        assertNull(restored.unshuffled)
        assertEquals(ranOut.entries, ranOut.does(Command.Shuffle(8), 10 * SONG_MS).entries)
    }

    // Lengths (section 7, 14.8)

    @Test
    fun `a later length is taken before the song's last BOUNDARY_MS and never inside it, and never stamps a start`() {
        val longer = camp().does(Command.Length(1, 30_000), 5_000)
        assertEquals(30_000, longer.entries.first().card.durationMs)
        assertEquals(1, longer.rev)
        assertNull(longer.pending)
        val late = camp().does(Command.Length(1, 30_000), 18_000)
        assertEquals(SONG_MS, late.entries.first().card.durationMs)
        assertEquals(0, late.rev)
    }

    @Test
    fun `a length at or below the live place ends the song now and the song after it starts from 0, stamped, a waiting start wins`() {
        val ended = camp().does(Command.Length(1, 5_000), 5_000)
        assertEquals(Place(2, 2, 0, 5_450, from = Start(1, 1)), ended.pending)
        assertEquals(5_000, ended.entries.first().card.durationMs)
        // One equal to the live place inside the last BOUNDARY_MS still ends it (council r3 P3: `ms <= liveMs`).
        val at = camp().does(Command.Length(1, 19_000), 18_000)
        assertEquals(Place(2, 2, 0, 18_450, from = Start(1, 1)), at.pending)
        assertEquals(19_000, at.entries.first().card.durationMs)
        val waiting =camp().tap(CampAction.NEXT, 5_000).does(Command.Length(1, 1), 5_100)
        assertEquals(Place(2, 2, 0, 5_450), waiting.pending)
    }

    @Test
    fun `a length that ends the song with the song after it unread waits silent, not run out, and that song starts from 0 once read`() {
        val ended = camp(cold = setOf(2)).does(Command.Length(1, 1), 5_000)
        assertEquals(Mode.PLAYING, ended.mode)
        assertNull(ended.pending)
        assertNull(campPlace(ended.wire(5_000).state, 5_000))
        assertEquals(Place(2, 2, 0, 7_450, from = Start(1, 1)), ended.does(Command.Hashed(2, "h-2"), 7_000).pending)
    }

    private fun Timeline.told(id: Long, ms: Long, serverNow: Long) = does(Command.Length(id, ms, member = true), serverNow)

    @Test
    fun `a member's length goes in only for the song playing or the start waiting, the first member's only, and the host's replaces it and holds (section 7, tl2b 1b)`() {
        val later = camp().told(3, 30_000, 5_000)
        assertEquals(SONG_MS, later.entries[2].card.durationMs)
        assertEquals(0, later.rev)
        val first = camp().told(1, 30_000, 5_000)
        assertEquals(30_000, first.entries.first().card.durationMs)
        assertEquals("a second member's", 30_000, first.told(1, 35_000, 5_100).entries.first().card.durationMs)
        assertEquals("the host's", 25_000, first.does(Command.Length(1, 25_000), 5_200).entries.first().card.durationMs)
        assertEquals("a member's after the host's", 25_000, camp().does(Command.Length(1, 25_000), 5_000).told(1, 30_000, 5_100).entries.first().card.durationMs)
        assertEquals("the start waiting", 30_000, camp().tap(CampAction.NEXT, 5_000).told(2, 30_000, 5_100).entries[1].card.durationMs)
        assertEquals("run out", SONG_MS, ranOut.told(5, 30_000, 10 * SONG_MS).entries.last().card.durationMs)
    }

    @Test
    fun `a member's end more than EARLY_END_MS before the song's length goes in only at the live place, so no member shortens a song ahead or cuts it back (14_8, tl2b 1b)`() {
        // Alder live at 6 s: the member's player ended it 100 ms ago, a VBR file with no header.
        assertEquals(Place(2, 2, 0, 5_450, from = Start(1, 1)), camp().told(1, 5_900, 5_000).pending)
        for (ms in listOf(12_000L, 1_000L)) {
            val refused = camp().told(1, ms, 5_000)
            assertEquals("$ms", SONG_MS, refused.entries.first().card.durationMs)
            assertNull("$ms", refused.pending)
        }
        assertEquals("an end after a length a member named", Place(2, 2, 0, 5_450, from = Start(1, 1)), camp().told(1, 30_000, 1_000).told(1, 5_900, 5_000).pending)
        assertEquals("the host's ends it anywhere", Place(2, 2, 0, 5_450, from = Start(1, 1)), camp().does(Command.Length(1, 1_000), 5_000).pending)
    }

    // The held-move slot and lazy hashes (section 4, 13.1, 14.3, 18.9)

    @Test
    fun `the hasher reads the held move's target first, else the first song not hashed from the one the room names on, at most CAMP_NEXT_MAX + 2 after it (section 4, tl2b)`() {
        assertNull(camp().unread)
        assertEquals(3L, camp(cold = setOf(3, 5)).unread?.id)
        assertEquals("the held target", 5L, camp(cold = setOf(3, 5)).pick(5, 5_000).unread?.id)
        assertEquals("the boundary wait", 2L, camp(cold = setOf(2)).rebased(19_500).unread?.id)
        assertNull("ended", camp(cold = setOf(3)).does(Command.End, 1_000).unread)
        val many = (1L..30L).map { Entry(it, FERN, "h-$it") }
        fun far(cold: Long) = Timeline.started(ROOK, many.map { if (it.id == cold) it.copy(hash = null) else it }, playing = 0, positionMs = 0, serverNow = 0).unread?.id
        assertEquals(Messages.CAMP_NEXT_MAX + 3L, far(Messages.CAMP_NEXT_MAX + 3L))
        assertNull(far(Messages.CAMP_NEXT_MAX + 4L))
    }

    @Test
    fun `a move to a song not read yet is held off the wire while the song playing plays on, and starts from 0 once read`() {
        val held = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000)
        assertEquals(Place(2, 2, 0, 5_000), held.held)
        assertEquals(listOf(Outcome.HELD), held.outcomes)
        assertEquals(0, held.rev)
        assertEquals("Alder", held.wire(5_000).state.song?.title)
        assertEquals(emptyList<Long>(), held.wire(5_000).ids)
        val read = held.does(Command.Hashed(2, "h-2"), 6_000)
        assertEquals(Place(2, 2, 0, 6_450), read.pending)
        assertNull(read.held)
        assertEquals(listOf(Outcome.APPLIED), read.outcomes)
    }

    @Test
    fun `a hash of the song right after the one playing goes at once, a later one within HASH_BATCH_MS and never past the walk that makes it that song (14_4)`() {
        val cold = camp(cold = setOf(2, 3, 4))
        val birch = cold.does(Command.Hashed(2, "h-2"), 5_000)
        assertEquals("Birch, after Alder", 0, birch.sendWithin(cold, 5_000, TEMPLATE))
        // Driftwood behind Cedar, still unread: nothing a phone reads changes yet.
        val driftwood = birch.does(Command.Hashed(4, "h-4"), 5_100)
        assertEquals(Timeline.HASH_BATCH_MS, driftwood.sendWithin(birch, 5_100, TEMPLATE))
        val cedar = driftwood.does(Command.Hashed(3, "h-3"), 5_200)
        assertEquals(listOf("h-2", "h-3", "h-4", "h-5"), cedar.wire(5_200).state.next.map { it.hash })
        assertEquals(Timeline.HASH_BATCH_MS, cedar.sendWithin(driftwood, 5_200, TEMPLATE))
        // Read 400 ms before Alder ends: it goes by then, as the walk makes Cedar the song after Birch.
        val late = SONG_MS - 1_000 - 400
        assertEquals(400, driftwood.does(Command.Hashed(3, "h-3"), late).sendWithin(driftwood, late, TEMPLATE))
    }

    @Test
    fun `a later song's hash behind a song of no known length, or behind a start still to come, waits HASH_BATCH_MS (14_4, tl2a Grok r2)`() {
        val unknown = Timeline.started(ROOK, listOf(songs[0].copy(card = songs[0].card.copy(durationMs = 0), hash = "h-1"), songs[1].copy(hash = "h-2")) + songs.drop(2), playing = 0, positionMs = 1_000, serverNow = 0)
        assertEquals(Timeline.HASH_BATCH_MS, unknown.does(Command.Hashed(3, "h-3"), 30_000).sendWithin(unknown, 30_000, TEMPLATE))
        val starting = camp(cold = setOf(4)).tap(CampAction.NEXT, 5_000)
        assertEquals(Timeline.HASH_BATCH_MS, starting.does(Command.Hashed(4, "h-4"), 5_100).sendWithin(starting, 5_100, TEMPLATE))
    }

    @Test
    fun `a hash that starts a held move, the song right after a boundary wait, and any other change go at once (14_4)`() {
        val held = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000)
        assertEquals(0, held.does(Command.Hashed(2, "h-2"), 6_000).sendWithin(held, 6_000, TEMPLATE))
        // Alder ended with Birch unread, the walk waiting on it.
        val waiting = camp(cold = setOf(2, 3))
        assertEquals(0, waiting.does(Command.Hashed(2, "h-2"), SONG_MS).sendWithin(waiting, SONG_MS, TEMPLATE))
        // The song right after Alder read again as other audio: its card on the wire changes.
        assertEquals(0, camp().does(Command.Hashed(2, "h-2b"), 5_000).sendWithin(camp(), 5_000, TEMPLATE))
        val skipped = camp().tap(CampAction.NEXT, 5_000)
        assertEquals(0, skipped.sendWithin(camp(), 5_000, TEMPLATE))
    }

    @Test
    fun `a later move replaces the held one`() {
        val replaced = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000).pick(4, 5_100)
        assertEquals(Place(4, 3, 0, 5_550), replaced.pending)
        assertNull(replaced.held)
        assertEquals(listOf(Outcome.REPLACED, Outcome.APPLIED), replaced.outcomes)
    }

    @Test
    fun `a held move whose song cannot be read moves on to the song after it, still held or now applied, and with none after it is dropped, READ_FAILED`() {
        val first = camp(cold = setOf(2, 3)).tap(CampAction.NEXT, 5_000).does(Command.Unreadable(2), 6_000)
        assertEquals(Place(3, 3, 0, 6_000), first.held)
        assertEquals(listOf(Outcome.HELD), first.outcomes)
        assertEquals(Start(3, 3), first.taps.single().target)
        assertEquals(listOf(1L, 3L, 4L, 5L), first.ids)
        val second = first.does(Command.Unreadable(3), 7_000)
        assertEquals(Place(4, 4, 0, 7_450), second.pending)
        assertEquals(listOf(Outcome.APPLIED), second.outcomes)
        val none = camp(cold = setOf(5)).pick(5, 5_000).does(Command.Unreadable(5), 6_000)
        assertNull(none.held)
        assertEquals(listOf(Outcome.READ_FAILED), none.outcomes)
        assertEquals(listOf(1L, 2L, 3L, 4L), none.ids)
    }

    @Test
    fun `the song playing that cannot be read ends now as a remove of it does, a seek of it dropped, the song after it stamped or held (18_20 item 6, council r4 Grok P2)`() {
        val seeked = camp().tap(CampAction.SEEK, 5_000, positionMs = 12_000).does(Command.Unreadable(1), 5_100)
        assertEquals(Place(2, 2, 0, 5_550), seeked.pending)
        assertTrue(seeked.entries.first().gone)
        val cold = camp(cold = setOf(2)).does(Command.Unreadable(1), 5_000)
        assertEquals(Place(2, 2, 0, 5_000), cold.held)
        // A Next from the song that could not be read is judged as after a remove of it: GONE.
        assertEquals(listOf(Outcome.GONE), cold.tap(CampAction.NEXT, 5_100, KIT, c = Start(1, 1), o = 0).outcomes)
        // A start stamped to it (Previous restarting it) is a move waiting on it, so it goes on to the song after it, as for a remove (18.9).
        val restart = camp().tap(CampAction.PREVIOUS, 1_000).does(Command.Unreadable(1), 1_100)
        assertEquals(Place(2, 3, 0, 1_450), restart.pending)
        assertEquals(listOf(Outcome.APPLIED), restart.outcomes)
        // Sounding behind another phone's held move, it plays on till that move starts, but a seek of it waiting is dropped as a remove drops it (Grok r7).
        val behind = camp(cold = setOf(2)).tap(CampAction.SEEK, 5_000, positionMs = 12_000).tap(CampAction.NEXT, 5_100, WREN, c = Start(1, 1), o = 0)
        assertEquals(Place(1, 1, 12_000, 5_450), behind.pending)
        val failed = behind.does(Command.Unreadable(1), 5_200)
        assertNull(failed.pending)
        assertEquals(Place(2, 2, 0, 5_100), failed.held)
        assertEquals(behind.remove(1, 5_200).let { listOf(it.pending, it.held, it.entries) }, listOf(failed.pending, failed.held, failed.entries))
    }

    @Test
    fun `removing a held target moves the hold on to the song after it, the remove a held move there too (18_19 item 3), and with none after it ends the move, LAST`() {
        val on = camp(cold = setOf(2, 3)).tap(CampAction.NEXT, 5_000).remove(2, 6_000)
        assertEquals(Place(3, 3, 0, 6_000), on.held)
        assertEquals(listOf(Outcome.HELD, Outcome.HELD), on.outcomes)
        val none = camp(cold = setOf(5)).pick(5, 5_000).remove(5, 6_000)
        assertNull(none.held)
        assertEquals(listOf(Outcome.LAST, Outcome.APPLIED), none.outcomes)
    }

    @Test
    fun `a remove that sends a waiting move on is a move to where it landed, so its phone's Next chained on it goes one song past the retarget (18_19 item 3, council r3 Grok P1)`() {
        val stamped = camp().tap(CampAction.NEXT, 5_000).remove(2, 5_100)
        assertEquals(Start(3, 3), stamped.taps.last().target)
        val next = stamped.tap(CampAction.NEXT, 5_200, a = 2)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED, Outcome.APPLIED), next.outcomes)
        assertEquals(Place(4, 4, 0, 5_650), next.pending)
        // A cold hold: the remove holds the move on Cedar, and the chained Next goes on to Driftwood.
        val held = camp(cold = setOf(2, 3)).tap(CampAction.NEXT, 5_000).remove(2, 5_100).tap(CampAction.NEXT, 5_200, a = 2)
        assertEquals(listOf(Outcome.REPLACED, Outcome.REPLACED, Outcome.APPLIED), held.outcomes)
        assertEquals(Place(4, 4, 0, 5_650), held.pending)
        // A walk stamped behind Rook's held pick is no move: removing its song sends the walk on and the remove stays no move (checker seed 7240).
        val walk = camp(cold = setOf(5)).pick(5, 5_000).does(Command.Length(1, 1), 5_100).remove(2, 5_200)
        assertEquals(listOf(Outcome.HELD, Outcome.APPLIED), walk.outcomes)
        assertNull(walk.taps.last().target)
        assertEquals(Start(5, 2), walk.held?.start)
    }

    @Test
    fun `removing the song a stamped walk goes to from a face showing it, no other move held, is a move to where the walk landed, so a Next chained on it goes one past, and from the queue list it is no move (18_23 item 3, 18_24 item 1)`() {
        // Alder ends while Birch is read late: a walk to Birch stamped; Birch removed sends it on to Cedar.
        val walk = camp(cold = setOf(2)).does(Command.Hashed(2, "h-2"), 21_000)
        val removed = walk.remove(2, 21_100, c = Start(2, 2))
        assertEquals(Start(3, 3), removed.taps.single().target)
        assertTrue(removed.taps.single().move)
        val next = removed.tap(CampAction.NEXT, 21_200, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED), next.outcomes)
        assertEquals(Place(4, 4, 0, 21_650), next.pending)
        // From the queue list while the face still shows Alder, or from an older KJB with no face, it is no move: a chained Next never goes past Cedar.
        for (c in listOf(Start(1, 1), null)) {
            val listed = walk.remove(2, 21_100, c)
            assertNull(listed.taps.single().target)
            assertFalse(listed.taps.single().move)
            val after = listed.tap(CampAction.NEXT, 21_200, a = 1)
            assertEquals(3L, after.rebased(21_700).named?.entryId)
        }
    }

    @Test
    fun `a start no tap made, its song removed, goes on only to a song read, else it is called off and a user's held move stays (checker)`() {
        val held = camp(cold = setOf(2, 3, 4)).does(Command.Hashed(2, "h-2"), 21_000).pick(4, 21_100)
        assertEquals(Place(2, 4, 0, 21_550, from = Start(1, 1)), held.pending)
        assertEquals(Place(4, 3, 0, 21_100), held.held)
        val removed = held.remove(2, 21_200)
        assertNull(removed.pending)
        assertEquals(Place(4, 3, 0, 21_100), removed.held)
        assertEquals(listOf(Outcome.HELD, Outcome.APPLIED), removed.outcomes)
    }

    @Test
    fun `a boundary wait's song read late starts from 0, stamped`() {
        assertEquals(Place(2, 2, 0, 21_450, from = Start(1, 1)), camp(cold = setOf(2)).does(Command.Hashed(2, "h-2"), 21_000).pending)
    }

    @Test
    fun `Play next or a hash inside the boundary window makes the boundary a stamped start from 0, earlier the walk stays natural (section 4)`() {
        val late = camp().does(Command.Add(listOf(Entry(0, FERN, "h-f")), next = true), 18_600)
        assertEquals(Place(6, 2, 0, 19_050, from = Start(1, 1)), late.pending)
        val early = camp().does(Command.Add(listOf(Entry(0, FERN, "h-f")), next = true), 10_000)
        assertNull(early.pending)
        assertEquals(Place(6, 2, 0, 19_000, from = Start(1, 1)), early.rebased(19_500).current)
        assertEquals(Place(2, 2, 0, 19_000, from = Start(1, 1)), camp(cold = setOf(2)).does(Command.Hashed(2, "h-2"), 18_500).pending)
    }

    @Test
    fun `a hash equal to a later song a member added drops that later one, or this one when the later one is the move the room waits on`() {
        val twin = Entry(0, songs[1].card, "h-2", by = WREN)
        val added = camp(cold = setOf(2)).does(Command.Add(listOf(twin), next = false), 5_000)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), added.does(Command.Hashed(2, "h-2"), 6_000).ids)
        assertEquals(listOf(1L, 3L, 4L, 5L, 6L), added.pick(6, 5_500).does(Command.Hashed(2, "h-2"), 5_600).ids)
    }

    @Test
    fun `rev rises with a hash that grows the window, and not with a hash of a song gone`() {
        assertEquals(1, camp(cold = setOf(3)).does(Command.Hashed(3, "h-3"), 5_000).rev)
        assertEquals(0, camp().does(Command.Hashed(9, "h-9"), 5_000).rev)
    }

    // Taps (17.3, 18.2-18.5): 16.5's tests as 18.7 rewrites them, and 18.7's and 18.10's

    @Test
    fun `two phones' taps on one start act once, two Nexts skip once, two Previous mid-song restart once, in a boundary wait the ended song restarts once (P1)`() {
        val next = camp().tap(CampAction.NEXT, 5_000).tap(CampAction.NEXT, 5_100, WREN, c = Start(1, 1), o = 0)
        assertEquals(listOf(Outcome.APPLIED, Outcome.DUPLICATE), next.outcomes)
        assertEquals(Place(2, 2, 0, 5_450), next.pending)
        val previous = camp().tap(CampAction.PREVIOUS, 5_000).tap(CampAction.PREVIOUS, 5_100, WREN, c = Start(1, 1), o = 0)
        assertEquals(listOf(Outcome.APPLIED, Outcome.DUPLICATE), previous.outcomes)
        assertEquals(Place(1, 2, 0, 5_450), previous.pending)
        val waiting = camp(cold = setOf(2)).tap(CampAction.PREVIOUS, 20_000).tap(CampAction.PREVIOUS, 20_100, WREN, c = Start(1, 1), o = 0)
        assertEquals(listOf(Outcome.APPLIED, Outcome.DUPLICATE), waiting.outcomes)
        assertEquals(Place(1, 2, 0, 20_450), waiting.pending)
    }

    @Test
    fun `two phones' Previous just after a natural walk, no send since, go back once, and a restart winner then the other phone's second Previous goes back one song`() {
        val walked = camp().tap(CampAction.PREVIOUS, 19_500).tap(CampAction.PREVIOUS, 19_600, WREN, c = Start(2, 2), o = 0)
        assertEquals(listOf(Outcome.APPLIED, Outcome.DUPLICATE), walked.outcomes)
        assertEquals(Place(1, 3, 0, 19_950), walked.pending)
        val restart = camp().rebased(25_000).tap(CampAction.PREVIOUS, 25_000).tap(CampAction.PREVIOUS, 25_100, WREN, c = Start(2, 2), positionMs = 6_100, o = 0)
        assertEquals(listOf(Outcome.APPLIED, Outcome.DUPLICATE), restart.outcomes)
        // Its face shows its guess, Birch again at 100 ms, so its second Previous goes back (18.21 item 6).
        val back = restart.tap(CampAction.PREVIOUS, 25_200, WREN, c = Start(2, 0), positionMs = 100, o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.DUPLICATE, Outcome.APPLIED), back.outcomes)
        assertEquals(Place(1, 4, 0, 25_650), back.pending)
    }

    @Test
    fun `a member's taps chained by a compose as on a phone alone, a double Next skips two, a mid-song double Previous restarts then goes back, Next then Previous returns from 0 (P2, 18_2)`() {
        val twice = camp().tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0).tap(CampAction.NEXT, 5_100, WREN, c = Start(1, 1), o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED), twice.outcomes)
        assertEquals(Place(3, 3, 0, 5_550), twice.pending)
        val birch = camp().rebased(25_000)
        // The chained tap's face shows its guess: Birch again, or Cedar, at 100 ms (18.21 item 6).
        val back = birch.tap(CampAction.PREVIOUS, 25_000, WREN).tap(CampAction.PREVIOUS, 25_100, WREN, c = Start(2, 0), positionMs = 100, o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED), back.outcomes)
        assertEquals(Place(1, 4, 0, 25_550), back.pending)
        val returned = birch.tap(CampAction.NEXT, 25_000, WREN).tap(CampAction.PREVIOUS, 25_100, WREN, c = Start(3, 0), positionMs = 100, o = 0, a = 1)
        assertEquals(Place(2, 4, 0, 25_550), returned.pending)
    }

    @Test
    fun `a member's fast double Previous in a song's first 3 s goes back two songs (18_7)`() {
        val twice = camp().rebased(40_000).tap(CampAction.PREVIOUS, 40_000, WREN).tap(CampAction.PREVIOUS, 40_100, WREN, c = Start(3, 3), positionMs = 1_100, o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED), twice.outcomes)
        assertEquals(Place(1, 5, 0, 40_550), twice.pending)
    }

    @Test
    fun `two lyric-line seeks 300 ms apart both land, one phone's or two phones', and a seek under 3 s applies (P3, 18_7)`() {
        val chained = camp().tap(CampAction.SEEK, 5_000, WREN, positionMs = 8_000).tap(CampAction.SEEK, 5_300, WREN, c = Start(1, 1), positionMs = 9_000, o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED), chained.outcomes)
        assertEquals(Place(1, 1, 9_000, 5_750), chained.pending)
        val two = camp().tap(CampAction.SEEK, 5_000, WREN, positionMs = 8_000).tap(CampAction.SEEK, 5_300, KIT, c = Start(1, 1), positionMs = 9_000, o = 0)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED), two.outcomes)
        assertEquals(Place(1, 1, 9_000, 5_750), two.pending)
        assertEquals(Place(1, 1, 2_000, 5_450), camp().tap(CampAction.SEEK, 5_000, WREN, positionMs = 2_000).pending)
    }

    @Test
    fun `a SEEK in a boundary wait seeks the ended song (16_5, 18_10)`() {
        val seek = camp(cold = setOf(2)).tap(CampAction.SEEK, 20_000, WREN, c = Start(1, 1), positionMs = 5_000, o = 0)
        assertEquals(listOf(Outcome.APPLIED), seek.outcomes)
        assertEquals(Place(1, 1, 5_000, 20_450), seek.pending)
    }

    @Test
    fun `a pick and another phone's Next end on the picked song in both arrival orders (18_5)`() {
        val pickFirst = camp().pick(4, 5_000).tap(CampAction.NEXT, 5_100, WREN, c = Start(1, 1), o = 0)
        assertEquals(listOf(Outcome.APPLIED, Outcome.DUPLICATE), pickFirst.outcomes)
        assertEquals(Place(4, 2, 0, 5_450), pickFirst.pending)
        val nextFirst = camp().tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0).pick(4, 5_100)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED), nextFirst.outcomes)
        assertEquals(Place(4, 3, 0, 5_550), nextFirst.pending)
    }

    @Test
    fun `removing the song playing and another phone's Next play the song after it in both arrival orders, a Next whose c was removed is GONE (P5, 18_7, 18_10)`() {
        val removeFirst = camp().remove(1, 5_000).tap(CampAction.NEXT, 5_100, WREN, c = Start(1, 1), o = 0)
        assertEquals(listOf(Outcome.APPLIED, Outcome.GONE), removeFirst.outcomes)
        assertEquals(Place(2, 2, 0, 5_450), removeFirst.pending)
        val nextFirst = camp().tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0).remove(1, 5_100)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED), nextFirst.outcomes)
        assertEquals(Place(2, 2, 0, 5_450), nextFirst.pending)
    }

    @Test
    fun `a resent post is answered with its recorded outcome, never applied twice (18_2)`() {
        val post = Command.Tap(Tapped(WREN, 1), null, CampAction.NEXT, 0, Start(1, 1), 5_000)
        val once = camp().does(post, 5_000)
        assertSame(once, once.does(post, 5_100))
        assertEquals(Timeline.Answer(1, Outcome.APPLIED), once.wire(5_100).k[WREN])
    }

    @Test
    fun `a member's scrub of the song sounding while another phone's cold Next is held is NOT_NAMED, then its chained Next is dropped, the room skips once and the held song starts from 0 (18_7, 18_10, 18_16)`() {
        val scrub = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000).tap(CampAction.SEEK, 5_100, WREN, c = Start(1, 1), positionMs = 9_000, o = 0)
        assertEquals(listOf(Outcome.HELD, Outcome.NOT_NAMED), scrub.outcomes)
        val next = scrub.tap(CampAction.NEXT, 5_200, WREN, c = Start(1, 1), o = 0, a = 1)
        assertEquals(listOf(Outcome.HELD, Outcome.NOT_NAMED, Outcome.CHAIN), next.outcomes)
        assertEquals(Place(2, 2, 0, 5_000), next.held)
        assertEquals(Place(2, 2, 0, 6_450), next.does(Command.Hashed(2, "h-2"), 6_000).pending)
    }

    @Test
    fun `the host's scrub chained to its own held Next seeks the held song (18_2 over 16_5)`() {
        // Its face shows the Birch it holds, whose bar it drags (18.5, 18.22 item 1).
        val scrub = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000).tap(CampAction.SEEK, 5_100, c = Start(2, 2), positionMs = 9_000, a = 1)
        assertEquals(listOf(Outcome.HELD, Outcome.APPLIED), scrub.outcomes)
        assertEquals(Place(2, 2, 9_000, 5_000), scrub.held)
    }

    @Test
    fun `a merged tap with a cold winner is a DUPLICATE answered with the winner's target, and that phone's next Next chains from it (18_7, 16_5)`() {
        val merged = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000).tap(CampAction.NEXT, 5_100, WREN, c = Start(1, 1), o = 0)
        assertEquals(listOf(Outcome.HELD, Outcome.DUPLICATE), merged.outcomes)
        assertEquals(Start(2, 2), merged.taps.last().target)
        assertEquals(Timeline.Answer(1, Outcome.DUPLICATE), merged.wire(5_100).k[WREN])
        val chained = merged.tap(CampAction.NEXT, 5_200, WREN, c = Start(1, 1), o = 0, a = 1)
        assertEquals(listOf(Outcome.REPLACED, Outcome.DUPLICATE, Outcome.APPLIED), chained.outcomes)
        assertEquals(Place(3, 3, 0, 5_650), chained.pending)
    }

    @Test
    fun `a DUPLICATE of a pick carries the pick's place, so a Previous chained on it restarts the picked song, and a retarget sends both on from 0 (18_2, 18_9, council r4 Opus F2)`() {
        // Rook picks Driftwood at 15 s; Wren's Next from Alder is its duplicate, at Driftwood's 15 s, and Wren's Previous from there restarts Driftwood.
        val picked = camp().pick(4, 5_000, positionMs = 15_000).tap(CampAction.NEXT, 5_100, WREN, c = Start(1, 1), o = 0)
        assertEquals(listOf(Outcome.APPLIED, Outcome.DUPLICATE), picked.outcomes)
        assertEquals(Start(4, 2) to 15_000L, picked.taps.last().let { it.target to it.targetMs })
        val back = picked.tap(CampAction.PREVIOUS, 5_200, WREN, c = Start(1, 1), o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.DUPLICATE, Outcome.APPLIED), back.outcomes)
        assertEquals(Place(4, 3, 0, 5_650), back.pending)
        // Birch picked at 15 s, not read yet, then unreadable: the pick goes on to Cedar from 0, and its duplicate with it.
        val sent = camp(cold = setOf(2)).pick(2, 5_000, positionMs = 15_000).tap(CampAction.NEXT, 5_100, WREN, c = Start(1, 1), o = 0)
        assertEquals(Start(2, 2) to 15_000L, sent.taps.last().let { it.target to it.targetMs })
        assertEquals(listOf(Start(3, 3) to 0L, Start(3, 3) to 0L), sent.does(Command.Unreadable(2), 5_200).taps.map { it.target to it.targetMs })
    }

    @Test
    fun `a member's held Next then the host's Next skip once, the host's own second Next while its hold is unshown skips two (16_5)`() {
        val member = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0).tap(CampAction.NEXT, 5_100, c = Start(1, 1))
        assertEquals(listOf(Outcome.HELD, Outcome.DUPLICATE), member.outcomes)
        assertEquals(Place(2, 2, 0, 5_000), member.held)
        val host = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000).tap(CampAction.NEXT, 5_100, c = Start(1, 1), a = 1)
        assertEquals(listOf(Outcome.REPLACED, Outcome.APPLIED), host.outcomes)
        assertEquals(Place(3, 3, 0, 5_550), host.pending)
    }

    @Test
    fun `k gives a phone's latest folded tap, HELD while a move of that phone is held, so a scrub chained on a held Next keeps the hold and the next Next chains on it (18_18 items 1 and 2, council r2 Opus P1 and P2)`() {
        val held = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0)
        val scrubbed = held.tap(CampAction.SEEK, 5_100, WREN, c = Start(2, 2), positionMs = 8_000, o = 0, a = 1).sent()
        assertEquals(listOf(Outcome.HELD, Outcome.APPLIED), scrubbed.outcomes)
        assertEquals(Timeline.Answer(2, Outcome.HELD), scrubbed.wire(5_200).k[WREN])
        // Still waiting on its Next, the phone's next Next chains on the scrub's target: Cedar, as on a phone alone.
        // Its move replaced by that Next, the scrub that rode it is REPLACED too (18.23 item 1).
        val next = scrubbed.tap(CampAction.NEXT, 5_300, WREN, c = Start(1, 1), o = 1, a = 2)
        assertEquals(listOf(Outcome.REPLACED, Outcome.REPLACED, Outcome.APPLIED), next.outcomes)
        assertEquals(Timeline.Answer(3, Outcome.APPLIED), next.wire(5_300).k[WREN])
        // Once the held song is read and starts, k gives the latest tap's own outcome.
        assertEquals(Timeline.Answer(2, Outcome.APPLIED), scrubbed.does(Command.Hashed(2, "h-2"), 6_000).wire(6_000).k[WREN])
    }

    @Test
    fun `a state sent while a move is held does not show it, the same phone's second Next still chains and another phone's tap is still a duplicate (16_5)`() {
        val sent = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0).sent()
        val other = sent.tap(CampAction.NEXT, 5_100, KIT, c = Start(1, 1), o = 1)
        assertEquals(listOf(Outcome.HELD, Outcome.DUPLICATE), other.outcomes)
        val chained = other.tap(CampAction.NEXT, 5_200, WREN, c = Start(1, 1), o = 1, a = 1)
        assertEquals(listOf(Outcome.REPLACED, Outcome.DUPLICATE, Outcome.APPLIED), chained.outcomes)
        assertEquals(Place(3, 3, 0, 5_650), chained.pending)
    }

    @Test
    fun `a boundary wait whose song is read, a member's Next then the host's Next before the start is shown skip once (16_5)`() {
        val read = camp(cold = setOf(2)).does(Command.Hashed(2, "h-2"), 21_000)
        val skipped = read.tap(CampAction.NEXT, 21_100, WREN, c = Start(1, 1), positionMs = SONG_MS, o = 0).tap(CampAction.NEXT, 21_200, c = Start(1, 1), positionMs = SONG_MS)
        assertEquals(listOf(Outcome.APPLIED, Outcome.DUPLICATE), skipped.outcomes)
        assertEquals(3L, skipped.pending?.entryId)
    }

    @Test
    fun `a pick replaces a member's unshown Next, and that phone's Next from what it then shows skips once (18_10)`() {
        val picked = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0).pick(4, 5_100).sent()
        val next = picked.tap(CampAction.NEXT, 5_200, WREN, c = Start(4, 3), positionMs = 0, o = 1)
        assertEquals(listOf(Outcome.REPLACED, Outcome.APPLIED, Outcome.APPLIED), next.outcomes)
        assertEquals(Place(5, 4, 0, 5_650), next.pending)
    }

    @Test
    fun `a tap in flight across a natural boundary, or one made just before a stamped boundary start, is ALREADY_THERE, across two walks STALE (16_5, 18_4)`() {
        val one = camp().rebased(19_200).tap(CampAction.NEXT, 19_200, WREN, c = Start(1, 1), positionMs = 18_900, o = 0)
        assertEquals(listOf(Outcome.ALREADY_THERE), one.outcomes)
        val two = camp().rebased(40_000).tap(CampAction.NEXT, 40_000, WREN, c = Start(1, 1), positionMs = 18_900, o = 0)
        assertEquals(listOf(Outcome.STALE), two.outcomes)
        val stamped = camp().does(Command.Add(listOf(Entry(0, FERN, "h-f")), next = true), 18_600).tap(CampAction.NEXT, 18_700, WREN, c = Start(1, 1), positionMs = 18_500, o = 0)
        assertEquals(listOf(Outcome.ALREADY_THERE), stamped.outcomes)
    }

    @Test
    fun `a refused tap resolves its base from its tap before it first, and is logged there (18_21 item 1, council r5 Grok P1)`() {
        // Wren's Next onto Ember, stamped; then Wren's Previous, refused, made before the answer: its base is Ember#5 from 0, where its Next went, not the send's Driftwood.
        val refused = camp().rebased(60_000).tap(CampAction.NEXT, 60_000, WREN, c = Start(4, 4), o = 0)
            .tap(CampAction.PREVIOUS, 60_100, WREN, c = Start(4, 4), positionMs = 1_100, o = 0, a = 1, allowed = false)
        assertEquals(listOf(Outcome.APPLIED, Outcome.NOT_ALLOWED), refused.outcomes)
        assertEquals(Start(5, 5) to 0L, refused.taps.last().let { it.base to it.baseMs })
        // A scrub made after its own scrub, refused: on the same start, at the guess its face shows, and a Previous chained on it from 9.2 s restarts Driftwood.
        val scrubs = camp().rebased(60_000).tap(CampAction.SEEK, 60_000, WREN, c = Start(4, 4), positionMs = 9_000, o = 0)
            .tap(CampAction.NEXT, 60_100, WREN, c = Start(4, 4), positionMs = 9_100, o = 0, a = 1, allowed = false)
        assertEquals(Start(4, 4) to 9_100L, scrubs.taps.last().let { it.base to it.baseMs })
        val back = scrubs.tap(CampAction.PREVIOUS, 60_200, WREN, c = Start(4, 4), positionMs = 9_200, o = 0, a = 2)
        assertEquals(listOf(Outcome.APPLIED, Outcome.NOT_ALLOWED, Outcome.APPLIED), back.outcomes)
        assertEquals(Place(4, 5, 0, 60_650), back.pending)
    }

    @Test
    fun `a chained tap is at its own place when its face shows the base start, else at its tap before's, and a scrub that did nothing records its drag (18_21 item 2, council r5 Opus F1, Grok P3)`() {
        // Kit's Next 2.6 s into Ember is LAST; its Previous made at 3.4 s, before the answer, restarts Ember as on a phone alone.
        val straddle = camp().rebased(81_600).tap(CampAction.NEXT, 81_600, KIT, c = Start(5, 5), o = 0)
            .tap(CampAction.PREVIOUS, 82_400, KIT, c = Start(5, 5), positionMs = 3_400, o = 0, a = 1)
        assertEquals(listOf(Outcome.LAST, Outcome.APPLIED), straddle.outcomes)
        assertEquals(Place(5, 6, 0, 82_850), straddle.pending)
        // Wren's Next 5 s into Ember is LAST; Ember ends; Wren's scrub to 1 s, chained on it, is NOT_NAMED and records its drag, so its Previous from 1.1 s goes back.
        val scrub = camp().rebased(84_000).tap(CampAction.NEXT, 84_000, WREN, c = Start(5, 5), o = 0).rebased(100_000)
            .tap(CampAction.SEEK, 100_000, WREN, c = Start(5, 5), positionMs = 1_000, o = 0, a = 1)
        assertEquals(listOf(Outcome.LAST, Outcome.NOT_NAMED), scrub.outcomes)
        assertEquals(Start(5, 5) to 1_000L, scrub.taps.last().let { it.base to it.baseMs })
        val back = scrub.tap(CampAction.PREVIOUS, 100_100, WREN, c = null, o = 0, a = 2)
        assertEquals(Place(4, 6, 0, 100_550), back.pending)
    }

    @Test
    fun `a scrub applied on a start still to come rides it whatever stamped it, another phone's move or a walk, and a walk a remove calls off leaves it GONE, never LAST (18_25 item 3, council r8 Opus F2)`() {
        // Kit's Next stamped Birch; Wren scrubs Birch; Rook removes Birch and Kit's move goes on to Cedar: so does Wren's scrub, from 0.
        val moved = camp().tap(CampAction.NEXT, 5_000, KIT).tap(CampAction.SEEK, 5_100, WREN, c = Start(2, 2), positionMs = 5_000).remove(2, 5_200, c = Start(2, 2))
        assertEquals(Start(3, 3) to 0L, moved.taps.first { it.by.phone == WREN }.let { it.target to it.targetMs })
        // Birch read in Alder's last moments stamps a walk to it; Wren scrubs it; Kit removes it, and with Cedar unread the walk is called off.
        val walk = camp(cold = setOf(2, 3)).does(Command.Hashed(2, "h-2"), 18_500).tap(CampAction.SEEK, 18_600, WREN, c = Start(2, 2), positionMs = 5_000)
        assertEquals(listOf(Outcome.APPLIED), walk.outcomes)
        val off = walk.does(Command.Remove(Tapped(KIT, 1), null, 2, Start(2, 2)), 18_700)
        assertNull(off.pending)
        assertEquals(Outcome.GONE, off.taps.first { it.by.phone == WREN }.outcome)
    }

    @Test
    fun `a Next that found a late walk already there rides the walk on when a remove retargets it, so a fast double Next ends on Driftwood as across a move (18_26 item 2, council r9 Opus F2)`() {
        // Birch read in Alder's last moments stamps a walk to it; Kit's Next from Alder finds it there; Rook removes Birch and the walk goes on to Cedar.
        val there = camp(cold = setOf(2)).does(Command.Hashed(2, "h-2"), 18_500).tap(CampAction.NEXT, 18_600, KIT, positionMs = 18_600, c = Start(1, 1), o = 0)
        assertEquals(listOf(Outcome.ALREADY_THERE), there.outcomes)
        val removed = there.remove(2, 18_650, c = Start(2, 2))
        assertEquals(Start(3, 3) to 0L, removed.taps.first().let { it.target to it.targetMs })
        val double = removed.tap(CampAction.NEXT, 18_700, KIT, positionMs = 18_700, c = Start(1, 1), o = 0, a = 1)
        assertEquals(Outcome.APPLIED, double.taps.last().outcome)
        assertEquals(4L, double.pending?.entryId)
    }

    @Test
    fun `a scrub applied on its phone's held move rides that move, on through a retarget or a remove and dropped with a replace (18_23 item 1, council r7 Opus F1)`() {
        // Wren's Next onto cold Birch is held and Wren scrubs Birch to 8 s; Birch fails, or Rook removes it, and the move goes on to Cedar: Wren's Next chained on
        // the scrub goes on from Cedar to Driftwood, as one chained on the Next would.
        val scrubbed = camp(cold = setOf(2)).tap(CampAction.NEXT, 1_000, WREN, c = Start(1, 1), o = 0).tap(CampAction.SEEK, 1_100, WREN, c = Start(2, 0), positionMs = 8_000, o = 0, a = 1)
        assertEquals(listOf(Outcome.HELD, Outcome.APPLIED), scrubbed.outcomes)
        for (moved in listOf(scrubbed.does(Command.Unreadable(2), 2_000), scrubbed.remove(2, 2_000))) {
            assertEquals(Start(3, 3) to 0L, moved.taps.single { it.by == Tapped(WREN, 2) }.let { it.target to it.targetMs })
            val next = moved.tap(CampAction.NEXT, 2_100, WREN, c = Start(2, 0), positionMs = 8_000, o = 0, a = 2)
            assertEquals(Outcome.APPLIED, next.taps.last().outcome)
            assertEquals(4L, next.pending?.entryId)
        }
        // Kit's pick of Driftwood replaces the hold: the scrub is dropped with it, and Wren's Next chained on it is CHAIN (18.2).
        val replaced = scrubbed.does(Command.Pick(Tapped(KIT, 1), null, 4, 0), 2_000)
        assertEquals(Outcome.REPLACED, replaced.taps.single { it.by == Tapped(WREN, 2) }.outcome)
        assertEquals(Outcome.CHAIN, replaced.tap(CampAction.NEXT, 2_100, WREN, c = Start(2, 0), positionMs = 8_000, o = 0, a = 2).taps.last().outcome)
    }

    @Test
    fun `a SEEK chained on a move that went to another song than the one dragged is NOT_NAMED, on that move's start at its drag (18_22 item 1, council r6 Opus F1)`() {
        // Wren's Next onto cold Birch is held, Birch cannot be read and the move goes on to Cedar; Wren drags its guessed Birch's bar: Cedar never jumps.
        val retargeted = camp(cold = setOf(2)).tap(CampAction.NEXT, 1_000, WREN, c = Start(1, 1), o = 0).does(Command.Unreadable(2), 2_000)
        val scrub = retargeted.tap(CampAction.SEEK, 2_100, WREN, c = Start(2, 0), positionMs = 5_000, o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.NOT_NAMED), scrub.outcomes)
        assertEquals(Start(3, 3) to 5_000L, scrub.taps.last().let { it.base to it.baseMs })
        assertEquals(retargeted.pending, scrub.pending)
        // Kit's Previous restarts Alder; Wren's Next from it, unseen, is its DUPLICATE; Wren's lyric tap on its guessed Birch leaves Alder where it is.
        val duplicate = camp().tap(CampAction.PREVIOUS, 1_000, KIT, c = Start(1, 1), o = 0).tap(CampAction.NEXT, 1_100, WREN, c = Start(1, 1), o = 0)
        val lyric = duplicate.tap(CampAction.SEEK, 1_200, WREN, c = Start(2, 0), positionMs = 8_000, o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.DUPLICATE, Outcome.NOT_NAMED), lyric.outcomes)
        assertEquals(Start(1, 2) to 8_000L, lyric.taps.last().let { it.base to it.baseMs })
        assertEquals(duplicate.pending, lyric.pending)
    }

    @Test
    fun `a chained tap's face is its guess, an entry with no start number, so a Previous 3_5 s into a skipped-to song restarts it (18_21 item 6, council r5 Opus F1)`() {
        // Kit's Next onto Ember, not sent yet; its Previous 3.5 s into the Ember its screen guesses, chained on it: Ember again, never back to Driftwood.
        val skipped = camp().rebased(60_000).tap(CampAction.NEXT, 60_000, KIT, c = Start(4, 4), o = 0)
        val back = skipped.tap(CampAction.PREVIOUS, 63_500, KIT, c = Start(5, 0), positionMs = 3_500, o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED), back.outcomes)
        assertEquals(Start(5, 5) to 3_500L, back.taps.last().let { it.base to it.baseMs })
        assertEquals(Place(5, 6, 0, 63_950), back.pending)
    }

    @Test
    fun `a tap chained on one that did nothing goes on from the start the room names while a walk from that tap's base brought it there, else CHAIN, never back (18_16 item 1, council F1)`() {
        // A fast double Next in Alder's last moment, both arriving as Birch starts: two skips, as on a phone alone.
        val walked = camp().rebased(19_100).tap(CampAction.NEXT, 19_100, KIT, c = Start(1, 1), positionMs = 18_800, o = 0)
        val double = walked.tap(CampAction.NEXT, 19_100, KIT, c = Start(1, 1), positionMs = 18_950, o = 0, a = 1)
        assertEquals(listOf(Outcome.ALREADY_THERE, Outcome.APPLIED), double.outcomes)
        assertEquals(Place(3, 3, 0, 19_550), double.pending)
        // The room walked on since: the chained tap is dropped and the room stays.
        assertEquals(listOf(Outcome.ALREADY_THERE, Outcome.CHAIN), walked.rebased(39_200).tap(CampAction.NEXT, 39_200, KIT, c = Start(1, 1), positionMs = 18_950, o = 0, a = 1).outcomes)
        // Held up across two walks: the first is STALE and the chained one never pulls the room back to Birch.
        val two = camp().rebased(40_000).tap(CampAction.NEXT, 40_000, KIT, c = Start(1, 1), positionMs = 18_800, o = 0).tap(CampAction.NEXT, 40_000, KIT, c = Start(1, 1), positionMs = 18_950, o = 0, a = 1)
        assertEquals(listOf(Outcome.STALE, Outcome.CHAIN), two.outcomes)
        assertEquals(Start(3, 3), two.current?.start)
        assertNull(two.pending)
        // Chained on a GONE or NOT_NAMED tap from a start the room left: CHAIN.
        val gone = camp().remove(1, 5_000).tap(CampAction.NEXT, 5_100, KIT, c = Start(1, 1), o = 0).tap(CampAction.NEXT, 5_100, KIT, c = Start(1, 1), o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.GONE, Outcome.CHAIN), gone.outcomes)
        val unnamed = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000).tap(CampAction.SEEK, 5_100, WREN, c = Start(1, 1), positionMs = 9_000, o = 0).tap(CampAction.NEXT, 5_100, WREN, c = Start(1, 1), o = 0, a = 1)
        assertEquals(listOf(Outcome.HELD, Outcome.NOT_NAMED, Outcome.CHAIN), unnamed.outcomes)
        // Chained on a LAST tap while the room still names its base: on from there at that tap's place, as on a phone alone (18.20 item 1, council r4 Opus trace A).
        val last = camp().rebased(81_000).tap(CampAction.NEXT, 81_000, KIT, o = 0).tap(CampAction.PREVIOUS, 81_000, KIT, o = 0, a = 1)
        assertEquals(listOf(Outcome.LAST, Outcome.APPLIED), last.outcomes)
        assertEquals(Place(4, 6, 0, 81_450), last.pending)
        // Run out the same: Previous past 3 s of the ended song plays it again (17.3).
        val out = camp().rebased(110_000).tap(CampAction.NEXT, 110_000, KIT, o = 0).tap(CampAction.PREVIOUS, 110_000, KIT, o = 0, a = 1)
        assertEquals(listOf(Outcome.LAST, Outcome.APPLIED), out.outcomes)
        assertEquals(Place(5, 6, 0, 110_450), out.pending)
        // Its own Next shown, then LAST from Ember, then Previous once Ember sounds: back to Driftwood (council r4 Opus trace B).
        val shown = camp().rebased(61_000).tap(CampAction.NEXT, 61_000, KIT, o = 0).sent().tap(CampAction.NEXT, 61_100, KIT, o = 0, a = 1)
            .rebased(62_000).tap(CampAction.PREVIOUS, 62_000, KIT, a = 2)
        assertEquals(listOf(Outcome.APPLIED, Outcome.LAST, Outcome.APPLIED), shown.outcomes)
        assertEquals(Place(4, 6, 0, 62_450), shown.pending)
    }

    @Test
    fun `a tap chained on one that did nothing while that phone's own move is named goes on from that move, what its face shows (18_19 item 1, council r3 Opus F1)`() {
        // Rook picks Ember, not read yet; its Next from there is LAST; its Previous goes back from Ember to Driftwood, as on a phone alone.
        val host = camp(cold = setOf(5)).pick(5, 5_000).tap(CampAction.NEXT, 5_100, a = 1).tap(CampAction.PREVIOUS, 5_200, a = 2)
        assertEquals(listOf(Outcome.REPLACED, Outcome.LAST, Outcome.APPLIED), host.outcomes)
        assertEquals(Place(4, 3, 0, 5_650), host.pending)
        // Kit on Driftwood: Next onto Ember, held; Next again, LAST; Previous back to Driftwood.
        val member = camp(cold = setOf(5)).rebased(60_000).tap(CampAction.NEXT, 60_000, KIT, o = 0).tap(CampAction.NEXT, 60_100, KIT, o = 0, a = 1).tap(CampAction.PREVIOUS, 60_200, KIT, o = 0, a = 2)
        assertEquals(listOf(Outcome.REPLACED, Outcome.LAST, Outcome.APPLIED), member.outcomes)
        assertEquals(Place(4, 6, 0, 60_650), member.pending)
        // From where that move is, its target's position as for a chain on the move itself (18.19 item 6): picked at 15 s, Previous restarts Ember.
        val late = camp(cold = setOf(5)).pick(5, 5_000, positionMs = 15_000).tap(CampAction.NEXT, 5_100, a = 1).tap(CampAction.PREVIOUS, 5_200, a = 2)
        assertEquals(listOf(Outcome.REPLACED, Outcome.LAST, Outcome.HELD), late.outcomes)
        assertEquals(Place(5, 3, 0, 5_200), late.held)
        // A pick held at 15 s that a retarget sends on to the song after it lands at 0, and a tap chained on it goes on from there (18.9).
        val sent = camp(cold = setOf(2)).pick(2, 5_000, positionMs = 15_000).does(Command.Unreadable(2), 5_100)
        assertEquals(Start(3, 3), sent.taps.single().target)
        assertEquals(0L, sent.taps.single().targetMs)
    }

    @Test
    fun `a tap chained on one with no record goes on from its phone's own move the room names, else CHAIN, and the late tap is dropped with no new record (18_20 items 4 and 5, council r4 Opus)`() {
        // Kit's Next onto Birch, not read yet, is held; its second Next is lost on the way, so its third, chained on that one, goes on from Birch to Cedar, the hold replaced.
        val held = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000, KIT, c = Start(1, 1), o = 0)
        val third = held.does(Command.Tap(Tapped(KIT, 3), 2, CampAction.NEXT, 0, Start(1, 1), 5_000), 5_200)
        assertEquals(listOf(Outcome.REPLACED, Outcome.APPLIED), third.outcomes)
        assertEquals(Place(3, 3, 0, 5_650), third.pending)
        // The second comes in after the third: at or below Kit's `k` and never in the log, it is dropped and changes nothing.
        assertSame(third, third.does(Command.Tap(Tapped(KIT, 2), 1, CampAction.NEXT, 0, Start(1, 1), 5_100), 5_300))
        // With no move of Kit's named, the third is CHAIN, and the second, never folded and below Kit's latest `t`, is dropped when it comes (18.21 item 3,
        // council r5 Opus F2): a phone posts its taps in `t` order, so only a tap already settled arrives this late.
        val chained = camp().does(Command.Tap(Tapped(KIT, 3), 2, CampAction.NEXT, 0, Start(1, 1), 5_000), 5_200)
        assertEquals(listOf(Outcome.CHAIN), chained.outcomes)
        assertSame(chained, chained.does(Command.Tap(Tapped(KIT, 2), null, CampAction.NEXT, 0, Start(1, 1), 5_100), 5_300))
    }

    @Test
    fun `the duplicate check runs before any staleness check, and a chained tap is stale too once the room left its base, so it never pulls the room back (18_16 items 1 and 2, Grok review)`() {
        // Below the log's start yet covered by a move still in the log: DUPLICATE, never STALE.
        val log = camp().tap(CampAction.NEXT, 1_000, WREN, c = Start(1, 1), o = 0).tap(CampAction.SEEK, 1_500, positionMs = 2_000).tap(CampAction.SEEK, 1_600, positionMs = 3_000).sent()
        val pruned = log.does(Command.Unshuffle, 62_000)
        assertEquals(1, pruned.logFrom)
        val late = pruned.tap(CampAction.NEXT, 62_100, KIT, c = Start(1, 1), positionMs = 18_000, o = 0)
        assertEquals(Outcome.DUPLICATE, late.outcomes.last())
        assertEquals(Start(2, 2), late.taps.last().target)
        // A duplicate's chained tap after the room walked twice from the winner's target: STALE, the room stays on Driftwood.
        val shown = camp().tap(CampAction.NEXT, 1_000, WREN, c = Start(1, 1), o = 0).sent()
        val twice = shown.tap(CampAction.NEXT, 45_000, KIT, c = Start(1, 1), positionMs = 1_000, o = 0).tap(CampAction.NEXT, 45_000, KIT, c = Start(1, 1), positionMs = 1_000, o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.DUPLICATE, Outcome.STALE), twice.outcomes)
        assertEquals(Start(4, 4), twice.current?.start)
        assertNull(twice.pending)
        // A pick lands between a member's two fast Nexts: the chained one duplicates the pick, a move from its base, and the picked song plays (17.3, 18.5).
        val picked = camp().tap(CampAction.NEXT, 5_000, KIT, c = Start(1, 1), o = 0).pick(4, 5_100).tap(CampAction.NEXT, 5_200, KIT, c = Start(1, 1), o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED, Outcome.DUPLICATE), picked.outcomes)
        assertEquals(Place(4, 3, 0, 5_550), picked.pending)
    }

    @Test
    fun `a new host answers a member tap the old host applied as a no-op, applies one it never got as its own move not shown yet, drops one chained to a tap it has no record of (CHAIN), and its first send answers no old tap (16_5, 18_3)`() {
        val applied = camp().tap(CampAction.NEXT, 5_000, KIT, c = Start(1, 1), o = 0).sent().wire(6_000)
        val resent = Command.Tap(Tapped(KIT, 1), null, CampAction.NEXT, 0, Start(1, 1), 5_000)
        // Its base song is not in the new host's timeline: GONE, checked before any staleness (18.16 item 2).
        assertEquals(listOf(Outcome.GONE), Timeline.rebuilt(WREN, applied, seq = 100, rev = 1, serverNow = 6_500).does(resent, 6_500).outcomes)
        val rebuilt = Timeline.rebuilt(WREN, camp().wire(5_500), seq = 100, rev = 1, serverNow = 6_000)
        assertEquals(emptyMap<String, Timeline.Answer>(), rebuilt.wire(6_000).k)
        assertEquals(listOf(Outcome.APPLIED), rebuilt.does(resent, 6_000).outcomes)
        // The new host's own Next from the same start, made before it sent anything, is that move's duplicate (P1).
        assertEquals(listOf(Outcome.APPLIED, Outcome.DUPLICATE), rebuilt.does(resent, 6_000).tap(CampAction.NEXT, 6_100, WREN, positionMs = 7_100, c = Start(1, 1), o = 0).outcomes)
        assertEquals(listOf(Outcome.CHAIN), rebuilt.does(Command.Tap(Tapped(KIT, 2), 1, CampAction.NEXT, 0, Start(1, 1), 5_100), 6_000).outcomes)
    }

    // Who may tap (18.11)

    @Test
    fun `a member's tap the host's gate does not let in at the fold is NOT_ALLOWED, answered, and changes the wire at no time, one it lets in applies (18_11)`() {
        val next = camp().tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0, allowed = false)
        val pick = camp().does(Command.Pick(Tapped(WREN, 1), null, 4, allowed = false), 5_000)
        assertEquals(listOf(Outcome.NOT_ALLOWED), next.outcomes)
        assertEquals(listOf(Outcome.NOT_ALLOWED), pick.outcomes)
        // Its answer goes out, so the tapper's guess snaps back to the room (P5).
        assertEquals(Timeline.Answer(1, Outcome.NOT_ALLOWED), next.wire(5_000).k[WREN])
        for (t in listOf(5_000L, 5_450L, 25_000L)) {
            assertEquals(camp().wire(t), next.wire(t).copy(k = emptyMap()))
            assertEquals(camp().wire(t), pick.wire(t).copy(k = emptyMap()))
        }
        assertEquals(listOf(Outcome.APPLIED), camp().tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0, allowed = true).outcomes)
        // A refused scrub is based at its drag, as any scrub is; a Previous chained on it while the room names Alder goes on from there and restarts it (18.20 items 1 and 2, checker seeds 257184 and 479511).
        val scrub = camp().tap(CampAction.SEEK, 5_000, WREN, c = Start(1, 1), positionMs = 9_000, o = 0, allowed = false)
        assertEquals(Start(1, 1) to 9_000L, scrub.taps.single().let { it.base to it.baseMs })
        val back = scrub.tap(CampAction.PREVIOUS, 5_100, WREN, c = Start(1, 1), positionMs = 1_100, o = 0, a = 1)
        assertEquals(listOf(Outcome.NOT_ALLOWED, Outcome.APPLIED), back.outcomes)
        assertEquals(Place(1, 2, 0, 5_550), back.pending)
    }

    @Test
    fun `a member's remove the host's gate does not let in is NOT_ALLOWED from the start the room names, the song playing, the held move's or any other, and one it lets in applies (18_20 items 3 and 8)`() {
        fun Timeline.out(id: Long, allowed: Boolean) = does(Command.Remove(Tapped(WREN, 1), null, id, rebased(5_000).named?.start, allowed), 5_000)
        val held = camp(cold = setOf(2)).tap(CampAction.NEXT, 4_000)
        for (room in listOf(camp(), held)) for (id in listOf(1L, 2L, 4L)) {
            val refused = room.out(id, allowed = false)
            assertEquals(Outcome.NOT_ALLOWED, refused.taps.last().outcome)
            assertEquals(room.rebased(5_000).named?.start, refused.taps.last().base)
            assertEquals(room.wire(5_000), refused.wire(5_000).copy(k = room.wire(5_000).k))
        }
        assertEquals(listOf(Outcome.APPLIED), camp().out(1, allowed = true).outcomes)
        assertEquals(listOf(1L, 2L, 3L, 5L), camp().out(4, allowed = true).ids)
    }

    @Test
    fun `a NOT_ALLOWED tap is no P1 winner, a tap chained on it once the room left its base is dropped (CHAIN), and a move held before control was turned off still runs (18_11, 18_16, 18_20 item 1)`() {
        val other = camp().tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0, allowed = false).tap(CampAction.NEXT, 5_100, KIT, c = Start(1, 1), o = 0)
        assertEquals(listOf(Outcome.NOT_ALLOWED, Outcome.APPLIED), other.outcomes)
        assertEquals(Place(2, 2, 0, 5_550), other.pending)
        // Chained on it after a walk, Wren's Next is dropped: it never goes on from the refused tap's Alder, nor guesses Birch (18.16 item 1).
        val chained = camp().tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0, allowed = false).rebased(20_000).tap(CampAction.NEXT, 20_000, WREN, c = Start(2, 2), o = 0, a = 1)
        assertEquals(listOf(Outcome.NOT_ALLOWED, Outcome.CHAIN), chained.outcomes)
        assertNull(chained.pending)
        val held = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0).tap(CampAction.NEXT, 5_100, KIT, c = Start(1, 1), o = 0, allowed = false)
        val read = held.does(Command.Hashed(2, "h-2"), 6_000)
        assertEquals(listOf(Outcome.APPLIED, Outcome.NOT_ALLOWED), read.outcomes)
        assertEquals(Place(2, 2, 0, 6_450), read.pending)
    }

    @Test
    fun `the host's Skip answer is a duplicate of another phone's move from the asked start not shown yet, else its Next from the start the room sends, from its beginning, and STALE once the room names a later start (18_11, 18_16 item 3, 18_18 item 4)`() {
        fun Timeline.skip(asked: Start, serverNow: Long) = does(Command.Skip(by(), null, asked), serverNow)
        val alone = camp().skip(Start(1, 1), 5_000)
        assertEquals(listOf(Outcome.APPLIED), alone.outcomes)
        assertEquals(Place(2, 2, 0, 5_450), alone.pending)
        // Another phone's move from the asked start, not shown yet, answered the ask first: DUPLICATE onto its target.
        val waiting = camp().tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0).skip(Start(1, 1), 5_100)
        assertEquals(listOf(Outcome.APPLIED, Outcome.DUPLICATE), waiting.outcomes)
        assertEquals(Start(2, 2), waiting.taps.last().target)
        assertEquals(Place(2, 2, 0, 5_450), waiting.pending)
        // Shown and begun: the room names a later start.
        val late = camp().tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0).sent().skip(Start(1, 1), 6_000)
        assertEquals(listOf(Outcome.APPLIED, Outcome.STALE), late.outcomes)
        assertEquals(Place(2, 2, 0, 5_450), late.current)
        assertNull(late.pending)
        // Asked about the start the room sends before it begins (picked, stamped): it applies, though the host still sounds Alder.
        val stamped = camp().pick(2, 5_000).skip(Start(2, 2), 5_100)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED), stamped.outcomes)
        assertEquals(Place(3, 3, 0, 5_550), stamped.pending)
        // Asked about Alder while the room waits at its end for Birch to be read: Birch is the song skipped to, never passed over (council F6).
        val wait = camp(cold = setOf(2)).skip(Start(1, 1), 22_000)
        assertEquals(listOf(Outcome.HELD), wait.outcomes)
        assertEquals(Start(2, 2), wait.held?.start)
    }

    @Test
    fun `a Skip that duplicates another phone's move follows its retarget, so the host's Next chained on it goes one song past the retarget (18_18 item 4, council r2 Grok P2)`() {
        val skipped = camp().tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0).does(Command.Skip(Tapped(ROOK, 1), null, Start(1, 1)), 5_100)
        // Kit removes Birch, the start waiting: Wren's move, and the Skip with it, go on to Cedar (18.9).
        val retargeted = skipped.does(Command.Remove(Tapped(KIT, 1), null, 2, Start(2, 2)), 5_200)
        assertEquals(Start(3, 3), retargeted.taps.first { it.by == Tapped(ROOK, 1) }.target)
        val next = retargeted.tap(CampAction.NEXT, 5_300, c = Start(1, 1), o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.DUPLICATE, Outcome.APPLIED, Outcome.APPLIED), next.outcomes)
        assertEquals(Place(4, 4, 0, 5_750), next.pending)
    }

    @Test
    fun `a tap chained on a stale Skip goes on from the start the room names when a walk or another phone's same move took it there from the asked start, else CHAIN (18_16 items 1 and 3, checker seeds 416 and 11054)`() {
        fun Timeline.skip(asked: Start, serverNow: Long, a: Long? = null) = does(Command.Skip(by(), a, asked), serverNow)
        // The room walked on from Alder before the ask came: the Skip is STALE, the host's seek made meanwhile lands on Birch.
        val walked = camp().skip(Start(1, 1), 22_500).tap(CampAction.SEEK, 22_500, c = Start(2, 2), positionMs = 3_500, o = 0, a = 1)
        assertEquals(listOf(Outcome.STALE, Outcome.APPLIED), walked.outcomes)
        assertEquals(Place(2, 2, 3_500, 22_950, from = Start(1, 1)), walked.pending)
        // Another phone's Next took the room from Alder to Birch: the host's chained Next goes on to Cedar.
        val moved = camp().tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0).sent().skip(Start(1, 1), 6_000).tap(CampAction.NEXT, 6_000, c = Start(1, 1), o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.STALE, Outcome.APPLIED), moved.outcomes)
        assertEquals(Place(3, 3, 0, 6_450), moved.pending)
        // Wren's pick took the room elsewhere: CHAIN, the picked song plays.
        val picked = camp().does(Command.Pick(Tapped(WREN, 1), null, 4), 5_000).sent().skip(Start(1, 1), 6_000).tap(CampAction.NEXT, 6_000, c = Start(1, 1), o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.STALE, Outcome.CHAIN), picked.outcomes)
        assertEquals(Start(4, 2), picked.current?.start)
        // The host's own held Next names Birch: its Skip, chained on that Next by its `a`, is still STALE (18.17, 18.19 item 2), and its Next chained on the Skip goes
        // on from Birch, what its face shows (18.19 item 1, council r3 Opus F1 trace C).
        val own = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000).skip(Start(1, 1), 5_100, a = 1).tap(CampAction.NEXT, 5_200, o = 0, a = 2)
        assertEquals(listOf(Outcome.REPLACED, Outcome.STALE, Outcome.APPLIED), own.outcomes)
        assertEquals(Place(3, 3, 0, 5_650), own.pending)
        // Judged when the chained tap folds, not when the Skip did: the host's held pick named Ember then, yet it could not be
        // read, and the room walked on from Alder to Birch meanwhile, so the chained Next goes on to Cedar (checker seed 11054).
        val dropped = camp(cold = setOf(5)).pick(5, 5_000).skip(Start(1, 1), 5_100).does(Command.Unreadable(5), 30_000).tap(CampAction.NEXT, 30_000, c = Start(1, 1), o = 0, a = 2)
        assertEquals(listOf(Outcome.READ_FAILED, Outcome.STALE, Outcome.APPLIED), dropped.outcomes)
        assertEquals(Place(3, 3, 0, 30_450), dropped.pending)
    }

    @Test
    fun `a member's PAUSE or PLAY CONTROL from an older KJB is NOT_ALLOWED even let in, answered, changes the wire at no time, is no P1 winner, and a tap chained on it is CHAIN (18_14, 18_16)`() {
        for (action in listOf(CampAction.PAUSE, CampAction.PLAY)) {
            val paused = camp().tap(action, 5_000, WREN, c = Start(1, 1), o = 0)
            assertEquals("$action", listOf(Outcome.NOT_ALLOWED), paused.outcomes)
            // Its answer goes out, so its guess snaps back and the Camp keeps going.
            assertEquals("$action", Timeline.Answer(1, Outcome.NOT_ALLOWED), paused.wire(5_000).k[WREN])
            for (t in listOf(5_000L, 5_450L, 25_000L, 60_000L)) assertEquals("$action at $t", camp().wire(t), paused.wire(t).copy(k = emptyMap()))
            val other = paused.tap(CampAction.NEXT, 5_100, KIT, c = Start(1, 1), o = 0)
            assertEquals("$action", listOf(Outcome.NOT_ALLOWED, Outcome.APPLIED), other.outcomes)
            assertEquals("$action", Place(2, 2, 0, 5_550), other.pending)
            val chained = paused.rebased(20_000).tap(CampAction.NEXT, 20_000, WREN, c = Start(2, 2), o = 0, a = 1)
            assertEquals("$action", listOf(Outcome.NOT_ALLOWED, Outcome.CHAIN), chained.outcomes)
            assertNull("$action", chained.pending)
            // The room still on its base: a chained Next goes on from there, a NOT_ALLOWED tap a no-op like any (18.20 items 1-2).
            val stayed = paused.tap(CampAction.NEXT, 5_100, WREN, c = Start(1, 1), o = 0, a = 1)
            assertEquals("$action", listOf(Outcome.NOT_ALLOWED, Outcome.APPLIED), stayed.outcomes)
            assertEquals("$action", Place(2, 2, 0, 5_550), stayed.pending)
        }
    }

    @Test
    fun `the log drops taps past LOG_MS, each phone's last kept, the log is whole from the last send that showed one dropped, and that phone's next tap folds`() {
        val log = camp().tap(CampAction.SEEK, 5_000, positionMs = 2_000).tap(CampAction.SEEK, 5_100, positionMs = 3_000).sent()
        val pruned = log.does(Command.Unshuffle, 70_000)
        assertEquals(listOf(Tapped(ROOK, 2)), pruned.taps.map { it.by })
        assertEquals(1, pruned.logFrom)
        assertTrue(log.logFrom < pruned.logFrom)
        assertEquals(listOf(Tapped(ROOK, 3)), pruned.tap(CampAction.NEXT, 70_100).taps.map { it.by })
    }

    @Test
    fun `a move still held is never shown, so the log keeps it past LOG_MS and another phone's same move stays its duplicate (council r3 Grok, the pruned mutant)`() {
        val held = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000, KIT, c = Start(1, 1), o = 0).tap(CampAction.NEXT, 5_100, KIT, c = Start(1, 1), o = 0).sent()
        val pruned = held.does(Command.Unshuffle, 70_000)
        assertEquals(listOf(Tapped(KIT, 1), Tapped(KIT, 2)), pruned.taps.map { it.by })
        val again = pruned.tap(CampAction.NEXT, 70_100, WREN, c = Start(1, 1), o = 0)
        assertEquals(Outcome.DUPLICATE, again.taps.last().outcome)
        assertEquals(Start(2, 2), again.held?.start)
    }

    @Test
    fun `a resend of a tap the log already dropped is answered as folded, never applied again (18_2, council F8)`() {
        val seeks = camp().does(Command.Length(1, 200_000), 1_000).tap(CampAction.SEEK, 5_000, KIT, c = Start(1, 1), positionMs = 2_000, o = 0)
            .tap(CampAction.SEEK, 5_100, KIT, c = Start(1, 1), positionMs = 3_000, o = 0).sent()
        val pruned = seeks.does(Command.Unshuffle, 70_000)
        assertEquals(listOf(Tapped(KIT, 2)), pruned.taps.map { it.by })
        assertSame(pruned, pruned.does(Command.Tap(Tapped(KIT, 1), null, CampAction.SEEK, 0, Start(1, 1), 2_000), 70_100))
    }

    private companion object {
        const val ROOK = "rook"
        const val WREN = "wren"
        const val KIT = "kit"
        const val AUK = "auk"
        const val SONG_MS: Long = 20_000

        /** A start's lead; with COALESCE_MS a start is stamped 450 ms after its command. */
        const val LEAD: Long = 300
        val FERN = CardSong("Fern", "Rook Avery", "Low Tide", SONG_MS)
        val GORSE = CardSong("Gorse", "Rook Avery", "Low Tide", SONG_MS)
        val HEATH = CardSong("Heath", "Rook Avery", "Low Tide", SONG_MS)
        val TEMPLATE = Message.CampState(id = "", at = 0, campId = "camp", seq = 0, serverMs = 0, positionMs = 0, playing = true, song = null, hash = null)
    }
}
