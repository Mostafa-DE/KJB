package app.lyrify.huddle

import app.lyrify.huddle.Timeline.Command
import app.lyrify.huddle.Timeline.Entry
import app.lyrify.huddle.Timeline.Held
import app.lyrify.huddle.Timeline.Mode
import app.lyrify.huddle.Timeline.Outcome
import app.lyrify.huddle.Timeline.Place
import app.lyrify.huddle.Timeline.Start
import app.lyrify.huddle.Timeline.Tapped
import org.junit.Assert.assertEquals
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

    /** [phone]'s next tap. */
    private fun Timeline.by(phone: String = ROOK) = Tapped(phone, taps.count { it.by.phone == phone } + 1L)

    private fun Timeline.pick(id: Long, serverNow: Long) = does(Command.Pick(by(), null, id), serverNow)

    private fun Timeline.remove(id: Long, serverNow: Long) = does(Command.Remove(by(), null, id), serverNow)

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

    @Test
    fun `a natural walk takes the number a held move took, and a tap is judged by the whole start, the hold's never the walk's (18_13)`() {
        val held = camp(cold = setOf(3)).pick(3, 5_000).rebased(20_000)
        assertEquals(Held(Place(3, 2, 0, 5_000)), held.held)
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
    fun `next with a start waiting goes on from its target with a new stamp, paused it pauses on the next song, run out it is a no-op`() {
        assertEquals(Place(3, 3, 0, 5_550), camp().tap(CampAction.NEXT, 5_000).tap(CampAction.NEXT, 5_100).pending)
        val paused = camp().does(Command.PauseAll, 5_000).tap(CampAction.NEXT, 6_000)
        assertEquals(Mode.PAUSED_ALL, paused.mode)
        assertEquals(Place(2, 2, 0, 6_000), paused.current)
        assertNull(paused.pending)
        val ranOut = ranOut.tap(CampAction.NEXT, 10 * SONG_MS)
        assertEquals(Mode.RAN_OUT, ranOut.mode)
        assertEquals(listOf(Outcome.LAST), ranOut.outcomes)
    }

    // Previous

    @Test
    fun `previous past 3 s restarts the song, a new start, inside 3 s goes back a song, or restarts the first`() {
        assertEquals(Place(1, 2, 0, 5_450), camp().tap(CampAction.PREVIOUS, 5_000).pending)
        assertEquals(Place(1, 3, 0, 20_450), camp().tap(CampAction.PREVIOUS, 20_000).pending)
        assertEquals(Place(1, 2, 0, 1_450), camp().tap(CampAction.PREVIOUS, 1_000).pending)
    }

    @Test
    fun `previous with a start waiting judges 3 s on the waiting place, paused it stays paused, run out it plays the last song again`() {
        val waiting = camp().tap(CampAction.NEXT, 5_000)
        assertEquals(Place(1, 3, 0, 5_550), waiting.tap(CampAction.PREVIOUS, 5_100).pending)
        assertEquals(Place(2, 3, 0, 5_650), waiting.tap(CampAction.SEEK, 5_100, positionMs = 8_000).tap(CampAction.PREVIOUS, 5_200).pending)
        val paused = camp().does(Command.PauseAll, 5_000).tap(CampAction.PREVIOUS, 6_000)
        assertEquals(Mode.PAUSED_ALL, paused.mode)
        assertEquals(Place(1, 2, 0, 6_000), paused.current)
        val again = ranOut.tap(CampAction.PREVIOUS, 10 * SONG_MS)
        assertEquals(Mode.PLAYING, again.mode)
        assertEquals(Place(5, 6, 0, 10 * SONG_MS + 450), again.pending)
    }

    // SEEK

    @Test
    fun `a seek keeps its start, clamped to the song, stamped while playing or waiting, the paused place while paused, a no-op run out`() {
        assertEquals(Place(1, 1, 12_000, 5_450), camp().tap(CampAction.SEEK, 5_000, positionMs = 12_000).pending)
        assertEquals(SONG_MS - 1, camp().tap(CampAction.SEEK, 5_000, positionMs = 25_000).pending?.positionMs)
        assertEquals(1, camp().tap(CampAction.SEEK, 5_000, positionMs = 12_000).starts)
        assertEquals(Place(2, 2, 4_000, 5_550), camp().tap(CampAction.NEXT, 5_000).tap(CampAction.SEEK, 5_100, positionMs = 4_000).pending)
        assertEquals(Place(1, 1, 12_000, 6_000), camp().does(Command.PauseAll, 5_000).tap(CampAction.SEEK, 6_000, positionMs = 12_000).current)
        assertEquals(listOf(Outcome.NOT_NAMED), ranOut.tap(CampAction.SEEK, 10 * SONG_MS, positionMs = 1_000).outcomes)
    }

    // Pick and playNow

    @Test
    fun `a pick stamps its song from its place, a new stamp over a waiting start, the paused place while paused, and plays again from run out`() {
        assertEquals(Place(4, 2, 0, 5_450), camp().pick(4, 5_000).pending)
        assertEquals(Place(4, 3, 0, 5_550), camp().tap(CampAction.NEXT, 5_000).pick(4, 5_100).pending)
        assertEquals(Place(4, 2, 0, 6_000), camp().does(Command.PauseAll, 5_000).pick(4, 6_000).current)
        val again = ranOut.pick(3, 10 * SONG_MS)
        assertEquals(Mode.PLAYING, again.mode)
        assertEquals(Place(3, 6, 0, 10 * SONG_MS + 450), again.pending)
    }

    @Test
    fun `playNow adds its songs next and starts the first under one stamp, plays for everyone when paused, and plays again from run out`() {
        val now = camp().playNow(5_000)
        assertEquals(listOf(1L, 6L, 2L, 3L, 4L, 5L), now.ids)
        assertEquals(Place(6, 2, 0, 5_450), now.pending)
        val paused = camp().does(Command.PauseAll, 5_000).playNow(6_000)
        assertEquals(Mode.PLAYING, paused.mode)
        assertEquals(Place(6, 2, 0, 6_450), paused.current)
        assertEquals("Fern", paused.wire(6_000).state.song?.title)
        assertEquals(6_450L, paused.wire(6_000).state.startMs)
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

    // pauseAll, resumeAll, Play, End

    @Test
    fun `pauseAll pauses at the live place, or on a waiting start's target, and is a no-op paused or run out`() {
        val paused = camp().does(Command.PauseAll, 5_000)
        assertEquals(Mode.PAUSED_ALL, paused.mode)
        assertEquals(Place(1, 1, 6_000, 5_000), paused.current)
        assertEquals(false, paused.wire(9_000).state.playing)
        assertEquals(6_000, paused.wire(9_000).state.positionMs)
        val onTarget = camp().tap(CampAction.NEXT, 5_000).does(Command.PauseAll, 5_100)
        assertEquals(Place(2, 2, 0, 5_100), onTarget.current)
        assertNull(onTarget.pending)
        assertEquals(paused.rev, paused.does(Command.PauseAll, 6_000).rev)
        assertEquals(ranOut.rev, ranOut.does(Command.PauseAll, 10 * SONG_MS).rev)
    }

    @Test
    fun `resumeAll stamps the paused place and is a no-op playing or run out, Play is resumeAll paused, previous run out, and leaves a waiting start alone`() {
        val resumed = camp().does(Command.PauseAll, 5_000).does(Command.ResumeAll, 9_000)
        assertEquals(Mode.PLAYING, resumed.mode)
        assertEquals(9_450L, resumed.wire(9_000).state.startMs)
        assertEquals(6_000, resumed.wire(9_000).state.positionMs)
        assertEquals(6_550, resumed.wire(10_000).state.positionMs)
        assertEquals(resumed.current, camp().does(Command.PauseAll, 5_000).does(Command.Play, 9_000).current)
        assertEquals(0, camp().does(Command.ResumeAll, 5_000).rev)
        assertEquals(Mode.RAN_OUT, ranOut.does(Command.ResumeAll, 10 * SONG_MS).mode)
        val waiting = camp().tap(CampAction.NEXT, 5_000)
        assertEquals(waiting.pending, waiting.does(Command.Play, 5_100).pending)
        assertEquals(Place(5, 6, 0, 10 * SONG_MS + 450), ranOut.does(Command.Play, 10 * SONG_MS).pending)
    }

    @Test
    fun `end ends the Camp from any mode, and once ended every command is a no-op`() {
        for ((camp, t) in listOf(camp() to 6_000L, camp().tap(CampAction.NEXT, 5_000) to 5_100L, camp().does(Command.PauseAll, 5_000) to 6_000L, ranOut to 10 * SONG_MS)) {
            val ended = camp.does(Command.End, t)
            assertEquals(Mode.ENDED, ended.mode)
            assertEquals(true, ended.wire(t).state.ended)
            assertSame(ended, ended.tap(CampAction.NEXT, t + 1_000))
            assertSame(ended, ended.does(Command.ResumeAll, t + 1_000))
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
        assertEquals(Place(6, 6, 0, 10 * SONG_MS + 450, from = Start(5, 5)), again.pending)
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
        assertEquals(Held(Place(2, 2, 0, 5_000), cut = true), removed.held)
        assertEquals(listOf(Outcome.HELD), removed.outcomes)
        assertEquals("Alder", removed.wire(5_000).state.song?.title)
        assertEquals(6_000, removed.wire(5_000).state.positionMs)
        val read = removed.does(Command.Hashed(2, "h-2"), 6_000)
        assertEquals(Place(2, 2, 0, 6_450), read.pending)
        assertEquals(listOf(Outcome.APPLIED), read.outcomes)
    }

    @Test
    fun `removing the song playing behind a waiting start leaves the start, and paused moves the paused place on, or runs out with none after`() {
        val waiting = camp().tap(CampAction.NEXT, 5_000).remove(1, 5_100)
        assertEquals(Place(2, 2, 0, 5_450), waiting.pending)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED), waiting.outcomes)
        val paused = camp().does(Command.PauseAll, 5_000).remove(1, 6_000)
        assertEquals(Mode.PAUSED_ALL, paused.mode)
        assertEquals(Place(2, 2, 0, 6_000), paused.current)
        assertEquals(Mode.RAN_OUT, camp().rebased(4 * SONG_MS).does(Command.PauseAll, 4 * SONG_MS).remove(5, 4 * SONG_MS + 1_000).mode)
    }

    @Test
    fun `removing any other song drops it in every mode`() {
        for (camp in listOf(camp(), camp().tap(CampAction.NEXT, 5_000), camp().does(Command.PauseAll, 5_000))) assertEquals(listOf(1L, 2L, 3L, 5L), camp.remove(4, 6_000).ids)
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
        val shuffled = camp().does(Command.Add(listOf(Entry(0, FERN, "h-f")), next = true), 4_000).does(Command.Shuffle(7), 5_000)
        assertEquals(listOf(1L, 6L), shuffled.ids.take(2))
        assertEquals(setOf(2L, 3L, 4L, 5L), shuffled.ids.drop(2).toSet())
        assertEquals(shuffled.current, camp().does(Command.Add(listOf(Entry(0, FERN, "h-f")), next = true), 4_000).rebased(5_000).current)
        val added = shuffled.does(Command.Add(listOf(Entry(0, GORSE, "h-g")), next = true), 5_100)
        val restored = added.does(Command.Unshuffle, 5_200)
        assertEquals(listOf(1L, 7L, 6L, 2L, 3L, 4L, 5L), restored.ids)
        assertNull(restored.unshuffled)
        assertEquals(ranOut.entries, ranOut.does(Command.Shuffle(7), 10 * SONG_MS).entries)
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
        val waiting = camp().tap(CampAction.NEXT, 5_000).does(Command.Length(1, 1), 5_100)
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

    // The held-move slot and lazy hashes (section 4, 13.1, 14.3, 18.9)

    @Test
    fun `a move to a song not read yet is held off the wire while the song playing plays on, and starts from 0 once read`() {
        val held = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000)
        assertEquals(Held(Place(2, 2, 0, 5_000)), held.held)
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
    fun `a later move replaces the held one, and pauseAll drops it and pauses at the live place`() {
        val replaced = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000).pick(4, 5_100)
        assertEquals(Place(4, 3, 0, 5_550), replaced.pending)
        assertNull(replaced.held)
        assertEquals(listOf(Outcome.REPLACED, Outcome.APPLIED), replaced.outcomes)
        val paused = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000).does(Command.PauseAll, 6_000)
        assertNull(paused.held)
        assertEquals(Place(1, 1, 7_000, 6_000), paused.current)
        assertEquals(listOf(Outcome.PAUSE_ALL), paused.outcomes)
    }

    @Test
    fun `resumeAll with a move held while paused waits for it, so one start plays the new song`() {
        val waiting = camp(cold = setOf(2)).does(Command.PauseAll, 5_000).tap(CampAction.NEXT, 6_000).does(Command.ResumeAll, 7_000)
        assertEquals(Mode.PAUSED_ALL, waiting.mode)
        assertEquals(false, waiting.wire(7_000).state.playing)
        val read = waiting.does(Command.Hashed(2, "h-2"), 8_000)
        assertEquals(Mode.PLAYING, read.mode)
        assertEquals(Place(2, 2, 0, 8_450), read.pending)
        assertEquals("Birch", read.wire(8_000).state.song?.title)
        assertEquals(8_450L, read.wire(8_000).state.startMs)
    }

    @Test
    fun `a held move whose song cannot be read moves on to the song after it, still held or now applied, and with none after it is dropped, READ_FAILED`() {
        val first = camp(cold = setOf(2, 3)).tap(CampAction.NEXT, 5_000).does(Command.Unreadable(2), 6_000)
        assertEquals(Held(Place(3, 3, 0, 6_000)), first.held)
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
    fun `removing a held target moves the hold on to the song after it, and with none after it ends the move, LAST`() {
        val on = camp(cold = setOf(2, 3)).tap(CampAction.NEXT, 5_000).remove(2, 6_000)
        assertEquals(Held(Place(3, 3, 0, 6_000)), on.held)
        assertEquals(listOf(Outcome.HELD, Outcome.APPLIED), on.outcomes)
        val none = camp(cold = setOf(5)).pick(5, 5_000).remove(5, 6_000)
        assertNull(none.held)
        assertEquals(listOf(Outcome.LAST, Outcome.APPLIED), none.outcomes)
    }

    @Test
    fun `pauseAll keeps a removed song's move on, paused on the removed song at its end, and pauses on the song after once read (13_1, 15_3)`() {
        val paused = camp(cold = setOf(2)).remove(1, 5_000).does(Command.PauseAll, 6_000)
        assertEquals(Held(Place(2, 2, 0, 5_000), cut = true), paused.held)
        assertEquals(SONG_MS, paused.wire(6_000).state.positionMs)
        assertEquals(false, paused.wire(6_000).state.playing)
        val read = paused.does(Command.Hashed(2, "h-2"), 7_000)
        assertEquals(Mode.PAUSED_ALL, read.mode)
        assertEquals(Place(2, 2, 0, 7_000), read.current)
        assertEquals(listOf(Outcome.APPLIED), read.outcomes)
    }

    @Test
    fun `a start no tap made, its song removed, goes on only to a song read, else it is called off and a user's held move stays (checker)`() {
        val held = camp(cold = setOf(2, 3, 4)).does(Command.Hashed(2, "h-2"), 21_000).pick(4, 21_100)
        assertEquals(Place(2, 4, 0, 21_550, from = Start(1, 1)), held.pending)
        assertEquals(Held(Place(4, 3, 0, 21_100)), held.held)
        val removed = held.remove(2, 21_200)
        assertNull(removed.pending)
        assertEquals(Held(Place(4, 3, 0, 21_100)), removed.held)
        assertEquals(listOf(Outcome.HELD, Outcome.APPLIED), removed.outcomes)
    }

    @Test
    fun `a removed song's move on that is retargeted onto a song not read yet stays a removed song's move, so pauseAll keeps it (checker, seed 31942)`() {
        val retargeted = camp(cold = setOf(3)).remove(1, 5_000).remove(2, 5_100)
        assertEquals(Held(Place(3, 3, 0, 5_450), cut = true), retargeted.held)
        val paused = retargeted.does(Command.PauseAll, 5_200)
        assertEquals(Held(Place(3, 3, 0, 5_450), cut = true), paused.held)
        assertEquals(Mode.PAUSED_ALL, paused.mode)
        val read = paused.does(Command.Hashed(3, "h-3"), 6_000)
        assertEquals(Place(3, 3, 0, 6_000), read.current)
        assertEquals(Mode.PAUSED_ALL, read.mode)
    }

    @Test
    fun `a boundary wait's song read late starts from 0, stamped, paused in the wait it pauses on that song once read`() {
        val waiting = camp(cold = setOf(2))
        assertEquals(Place(2, 2, 0, 21_450, from = Start(1, 1)), waiting.does(Command.Hashed(2, "h-2"), 21_000).pending)
        val paused = waiting.does(Command.PauseAll, 20_000)
        assertEquals(Place(1, 1, SONG_MS, 20_000), paused.current)
        assertEquals(emptyList<CampSong>(), paused.wire(20_000).state.next)
        val read = paused.does(Command.Hashed(2, "h-2"), 21_000)
        assertEquals(Place(2, 2, 0, 21_000, from = Start(1, 1)), read.current)
        assertEquals(Place(2, 2, 0, 22_450, from = Start(1, 1)), read.does(Command.ResumeAll, 22_000).current)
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
        val back = restart.tap(CampAction.PREVIOUS, 25_200, WREN, c = Start(2, 2), positionMs = 6_200, o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.DUPLICATE, Outcome.APPLIED), back.outcomes)
        assertEquals(Place(1, 4, 0, 25_650), back.pending)
    }

    @Test
    fun `a member's taps chained by a compose as on a phone alone, a double Next skips two, a mid-song double Previous restarts then goes back, Next then Previous returns from 0 (P2, 18_2)`() {
        val twice = camp().tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0).tap(CampAction.NEXT, 5_100, WREN, c = Start(1, 1), o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED), twice.outcomes)
        assertEquals(Place(3, 3, 0, 5_550), twice.pending)
        val birch = camp().rebased(25_000)
        val back = birch.tap(CampAction.PREVIOUS, 25_000, WREN).tap(CampAction.PREVIOUS, 25_100, WREN, c = Start(2, 2), positionMs = 6_100, o = 0, a = 1)
        assertEquals(listOf(Outcome.APPLIED, Outcome.APPLIED), back.outcomes)
        assertEquals(Place(1, 4, 0, 25_550), back.pending)
        val returned = birch.tap(CampAction.NEXT, 25_000, WREN).tap(CampAction.PREVIOUS, 25_100, WREN, c = Start(2, 2), positionMs = 6_100, o = 0, a = 1)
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
    fun `a member's scrub of the song sounding while another phone's cold Next is held is NOT_NAMED, then its Next skips once and the held song starts from 0 (18_7, 18_10)`() {
        val scrub = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000).tap(CampAction.SEEK, 5_100, WREN, c = Start(1, 1), positionMs = 9_000, o = 0)
        assertEquals(listOf(Outcome.HELD, Outcome.NOT_NAMED), scrub.outcomes)
        val next = scrub.tap(CampAction.NEXT, 5_200, WREN, c = Start(1, 1), o = 0, a = 1)
        assertEquals(listOf(Outcome.HELD, Outcome.NOT_NAMED, Outcome.DUPLICATE), next.outcomes)
        assertEquals(Held(Place(2, 2, 0, 5_000)), next.held)
        assertEquals(Place(2, 2, 0, 6_450), next.does(Command.Hashed(2, "h-2"), 6_000).pending)
    }

    @Test
    fun `the host's scrub chained to its own held Next seeks the held song (18_2 over 16_5)`() {
        val scrub = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000).tap(CampAction.SEEK, 5_100, c = Start(1, 1), positionMs = 9_000, a = 1)
        assertEquals(listOf(Outcome.HELD, Outcome.APPLIED), scrub.outcomes)
        assertEquals(Held(Place(2, 2, 9_000, 5_000)), scrub.held)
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
    fun `a member's held Next then the host's Next skip once, the host's own second Next while its hold is unshown skips two (16_5)`() {
        val member = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0).tap(CampAction.NEXT, 5_100, c = Start(1, 1))
        assertEquals(listOf(Outcome.HELD, Outcome.DUPLICATE), member.outcomes)
        assertEquals(Held(Place(2, 2, 0, 5_000)), member.held)
        val host = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000).tap(CampAction.NEXT, 5_100, c = Start(1, 1), a = 1)
        assertEquals(listOf(Outcome.REPLACED, Outcome.APPLIED), host.outcomes)
        assertEquals(Place(3, 3, 0, 5_550), host.pending)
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
    fun `pauseAll or a pick drops a member's unshown Next, and that phone's Next from what it then shows skips once (18_10)`() {
        val paused = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0).does(Command.PauseAll, 5_100).sent()
        val again = paused.tap(CampAction.NEXT, 5_200, WREN, c = Start(1, 1), o = 1)
        assertEquals(listOf(Outcome.PAUSE_ALL, Outcome.HELD), again.outcomes)
        assertEquals(Held(Place(2, 3, 0, 5_200)), again.held)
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
    fun `a new host answers a member tap the old host applied as a no-op, applies one it never got, drops one chained to a tap it has no record of (CHAIN), and its first send answers no old tap (16_5, 18_3)`() {
        val applied = camp().tap(CampAction.NEXT, 5_000, KIT, c = Start(1, 1), o = 0).sent().wire(6_000)
        val resent = Command.Tap(Tapped(KIT, 1), null, CampAction.NEXT, 0, Start(1, 1), 5_000)
        assertEquals(listOf(Outcome.STALE), Timeline.rebuilt(WREN, applied, seq = 100, rev = 1, serverNow = 6_500).does(resent, 6_500).outcomes)
        val rebuilt = Timeline.rebuilt(WREN, camp().wire(5_500), seq = 100, rev = 1, serverNow = 6_000)
        assertEquals(emptyMap<String, Timeline.Answer>(), rebuilt.wire(6_000).k)
        assertEquals(listOf(Outcome.APPLIED), rebuilt.does(resent, 6_000).outcomes)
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
    }

    @Test
    fun `a NOT_ALLOWED tap is no P1 winner and no base for a chained tap, and a move held before control was turned off still runs (18_11)`() {
        val other = camp().tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0, allowed = false).tap(CampAction.NEXT, 5_100, KIT, c = Start(1, 1), o = 0)
        assertEquals(listOf(Outcome.NOT_ALLOWED, Outcome.APPLIED), other.outcomes)
        assertEquals(Place(2, 2, 0, 5_550), other.pending)
        // Chained on it after a walk, Wren's Next goes on from what Wren shows (Birch), not from the refused tap's Alder.
        val chained = camp().tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0, allowed = false).rebased(20_000).tap(CampAction.NEXT, 20_000, WREN, c = Start(2, 2), o = 0, a = 1)
        assertEquals(listOf(Outcome.NOT_ALLOWED, Outcome.APPLIED), chained.outcomes)
        assertEquals(Place(3, 3, 0, 20_450), chained.pending)
        val held = camp(cold = setOf(2)).tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0).tap(CampAction.NEXT, 5_100, KIT, c = Start(1, 1), o = 0, allowed = false)
        val read = held.does(Command.Hashed(2, "h-2"), 6_000)
        assertEquals(listOf(Outcome.APPLIED, Outcome.NOT_ALLOWED), read.outcomes)
        assertEquals(Place(2, 2, 0, 6_450), read.pending)
    }

    @Test
    fun `the host's Skip answer is its Next from the asked start, a duplicate of a move already made on it, and STALE once another song plays (18_11)`() {
        val skip = Command.Skip(Tapped(ROOK, 1), null, Start(1, 1))
        val alone = camp().does(skip, 5_000)
        assertEquals(listOf(Outcome.APPLIED), alone.outcomes)
        assertEquals(Place(2, 2, 0, 5_450), alone.pending)
        val waiting = camp().tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0).does(skip, 5_100)
        assertEquals(listOf(Outcome.APPLIED, Outcome.DUPLICATE), waiting.outcomes)
        assertEquals(Place(2, 2, 0, 5_450), waiting.pending)
        val late = camp().tap(CampAction.NEXT, 5_000, WREN, c = Start(1, 1), o = 0).does(skip, 6_000)
        assertEquals(listOf(Outcome.APPLIED, Outcome.STALE), late.outcomes)
        assertEquals(Place(2, 2, 0, 5_450), late.current)
        assertNull(late.pending)
    }

    @Test
    fun `the log drops taps past LOG_MS, each phone's last kept, and the log is whole from past the last send that showed one dropped`() {
        val log = camp().tap(CampAction.SEEK, 5_000, positionMs = 2_000).tap(CampAction.SEEK, 5_100, positionMs = 3_000).sent()
        val pruned = log.does(Command.ResumeAll, 70_000)
        assertEquals(listOf(Tapped(ROOK, 2)), pruned.taps.map { it.by })
        assertEquals(1, pruned.logFrom)
        assertTrue(log.logFrom < pruned.logFrom)
    }

    private companion object {
        const val ROOK = "rook"
        const val WREN = "wren"
        const val KIT = "kit"
        const val SONG_MS: Long = 20_000

        /** A start's lead; with COALESCE_MS a start is stamped 450 ms after its command. */
        const val LEAD: Long = 300
        val FERN = CardSong("Fern", "Rook Avery", "Low Tide", SONG_MS)
        val GORSE = CardSong("Gorse", "Rook Avery", "Low Tide", SONG_MS)
        val TEMPLATE = Message.CampState(id = "", at = 0, campId = "camp", seq = 0, serverMs = 0, positionMs = 0, playing = true, song = null, hash = null)
    }
}
