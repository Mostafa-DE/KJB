package app.lyrify.huddle

import app.lyrify.huddle.Timeline.Command
import app.lyrify.huddle.Timeline.Entry
import app.lyrify.huddle.Timeline.Start
import app.lyrify.huddle.Timeline.Tapped
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The tap checker's tests that need no search, on [TimelineModel]: the cases by hand, then [GATE_TRACES] seeded random
 * traces of [TRACE_EVENTS] events over every event at once. It reads no environment; the search and the full run are
 * TimelineSearchTest's (androidHostTest).
 */
class TimelineCheckTest : TimelineModel() {
    @Test
    fun `a held move's face stands still for the host and a member alike, so their Previous past the end of the song before goes back alike (18_22 item 2, council r6 Opus F2)`() {
        // Next onto cold Birch, held; past the end of Alder, Previous: the host's at once, the member's once its post comes and a send told it HELD.
        val cold = Profile("cold", setOf(2L), setOf(ROOK, WREN), setOf(Kind.NEXT, Kind.PREVIOUS), setOf(Doing.SEND, Doing.BOUNDARY)).start()
        val host = listOf(Event.Tap(ROOK, Kind.NEXT), Event.Host(Doing.BOUNDARY), Event.Tap(ROOK, Kind.PREVIOUS))
        val member = listOf(
            Event.Tap(WREN, Kind.NEXT), Event.Post(WREN), Event.Host(Doing.SEND), Event.Deliver(ROOK, WREN), Event.Host(Doing.BOUNDARY), Event.Tap(WREN, Kind.PREVIOUS), Event.Post(WREN),
        )
        val (byHost, byMember) = listOf(host, member).map { events -> events.fold(cold) { world, event -> world.step(event) }.let { it.timeline.rebased(it.now).named?.entryId } }
        assertEquals(1L, byHost)
        assertEquals(byHost, byMember)
    }

    @Test
    fun `a member's scrub chained on its held move stands as the host's does, though no send has answered the scrub yet (18_23 item 2, council r7 Opus F3)`() {
        // Next onto cold Birch, held, then a scrub of it and 4 s: the host's at once, the member's once a send told it the Next is HELD, the scrub posted and not answered.
        val cold = Profile("cold", setOf(2L), setOf(ROOK, WREN), setOf(Kind.NEXT, Kind.SEEK), setOf(Doing.SEND, Doing.LONG)).start()
        val host = listOf(Event.Tap(ROOK, Kind.NEXT), Event.Tap(ROOK, Kind.SEEK), Event.Host(Doing.LONG))
        val member = listOf(
            Event.Tap(WREN, Kind.NEXT), Event.Post(WREN), Event.Host(Doing.SEND), Event.Deliver(ROOK, WREN), Event.Tap(WREN, Kind.SEEK), Event.Post(WREN), Event.Host(Doing.LONG),
        )
        val (byHost, byMember) = listOf(host to ROOK, member to WREN).map { (events, name) -> events.fold(cold) { world, event -> world.step(event) }.shows(name)?.let { it.start.entryId to it.positionMs } }
        // Only the entry: a member's guess has no start number (18.21 item 6).
        assertEquals(2L to 5_000L, byHost)
        assertEquals(byHost, byMember)
    }

    @Test
    fun `a member removes the song its screen shows, its guess while a tap waits, never a song only its last send shows (18_23 item 3, Grok r10 review)`() {
        // Wren's Next waits: its screen guesses Birch while its last send still shows Alder.
        val waiting = Profile("picks", emptySet(), setOf(WREN), setOf(Kind.NEXT, Kind.REMOVE), setOf(Doing.SEND)).start().step(Event.Tap(WREN, Kind.NEXT))
        val removed = waiting.step(Event.Tap(WREN, Kind.REMOVE)).truths.getValue(Tapped(WREN, 2))
        assertEquals(2L, waiting.shows(WREN)?.start?.entryId)
        assertEquals(2L, removed.x)
    }

    @Test
    fun `the oracle's room stands on a song of unknown length as the core does, heard where it runs, and Next from it goes to the song after it (18_22 item 7)`() {
        val core = Timeline.started(ROOK, SONGS.mapIndexed { at, card -> Entry(at + 1L, if (at == 0) card.copy(durationMs = 0) else card, hash = "h-${at + 1}") }, playing = 0, positionMs = 1_000, serverNow = 0)
        val room = Room(SONGS.mapIndexed { at, card -> Song(at + 1L, card.title, if (at == 0) 0 else card.durationMs, "h-${at + 1}") }, Spot(Start(1, 1), 1_000, 0), starts = 1, nextId = SONGS.size + 1L)
        val t = 60_000L
        assertEquals(core.rebased(t).named?.start, room.settled(room, t, t).named?.start)
        assertEquals(campPlace(core.at(t, TEMPLATE).state, t)?.positionMs, room.at(t).heard(t)?.positionMs)
        val next = core.apply(Command.Tap(Tapped(ROOK, 1), null, CampAction.NEXT, core.seq, Start(1, 1), 61_000), t, LEAD)
        assertEquals(next.taps.single().target?.entryId, solo(room.songs, true, room.songs.first(), 61_000)?.id)
    }

    @Test
    fun `a seeded random run over every event breaks no promise`() = randomRun(GATE_TRACES)
}
