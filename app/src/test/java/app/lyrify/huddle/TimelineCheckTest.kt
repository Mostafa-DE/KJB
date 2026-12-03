package app.lyrify.huddle

import app.lyrify.huddle.Timeline.Command
import app.lyrify.huddle.Timeline.Entry
import app.lyrify.huddle.Timeline.Outcome
import app.lyrify.huddle.Timeline.Start
import app.lyrify.huddle.Timeline.Tapped
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ForkJoinPool
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import kotlin.random.Random

/**
 * The tap checker (design v11, 17.4 and 18.6): the pure [Timeline] and a tiny room, its host and two members, each phone
 * holding the last state it took, its face (that state run forward, 17.1) and its last tap still unanswered (18.2). The
 * host's states reach each member in order with any delay, and may be lost; a member's taps reach its host in order, and
 * may come twice (a resend, rt1/fx1). Time moves in classes, never milliseconds (C4): a short step inside COALESCE_MS, a
 * long one past the 3 s rule and any start, into a song's boundary window, and over a natural boundary. The host may turn
 * Wren's control on and off and switch between Everyone and Host only (18.11); a member may ask to skip, which its host
 * answers with a Skip when the ask arrives. Any phone may pause and play again on its own (18.14): that moves nothing for
 * any phone, and a member's PAUSE or PLAY CONTROL (an older KJB's) is a no-op, NOT_ALLOWED.
 *
 * Every tap the host folds is judged from the trace itself (C1): what its phone showed and had seen when it tapped, which of
 * its taps was still unanswered, which moves of other phones it could not have seen yet, whether its song is still there,
 * what the room names, whether the host's gate lets it in. That gives the outcome the promises call for, reason included,
 * and a phone alone's result for the rest (P2's solo model, C2); the timeline's own answer must be the same (P1-P5, P7). A
 * no-op or a drop changes no send at any time. Every start must be of a song still there (P5); once every message is in,
 * every song read and every start passed, every phone in the room names the same start at the same place (P6 at tl1, C5).
 * A counterexample prints as a short script.
 *
 * Search: every trace of up to [GATE_DEPTH] events of each [Profile] within its bounds, by default [SEARCH_TAPS] and
 * [SEARCH_MAX] (bounded exhaustive, reduced by sleep sets and a room memo, see [search]); "three taps" takes 3 taps and
 * short steps two events shallower. Then [GATE_TRACES] seeded random traces of [TRACE_EVENTS] events over every event at
 * once, short steps included, up to [TAPS_MAX] taps a phone. TIMELINE_DEPTH and TIMELINE_TRACES (environment) raise both
 * for the full run (17.4: 10 and 10^6).
 */
class TimelineCheckTest {
    /**
     * What a phone taps; a member's SKIP is its ask to skip, no tap, that its host answers with a Skip of its own (18.11). A
     * PAUSE pauses that phone only and a PLAY plays it again at the live place, both [own] (18.14): the host's never leave
     * its phone, a member's send a PAUSE or PLAY CONTROL as an older KJB does.
     */
    private enum class Kind(val own: Boolean = false) { NEXT, PREVIOUS, SEEK, PICK, REMOVE, PLAY_NOW, SKIP, PAUSE(own = true), PLAY(own = true) }

    /** What a host does, or what happens to the room, apart from a member's tap and the network; HOST_ONLY and LET_WREN flip the host's gate (18.11). */
    private enum class Doing { PLAY_NOW, PLAY_NEXT, MOVE_NEXT, REMOVE_HELD, END_NOW, HASH_READY, HASH_FAILS, HOST_ONLY, LET_WREN, SEND, HAND_OVER, SHORT, LONG, NEAR_END, BOUNDARY }

    private sealed interface Event {
        data class Tap(val phone: String, val kind: Kind) : Event

        /** A state from [from] reaches [to], or is [lost] on the way. */
        data class Deliver(val from: String, val to: String, val lost: Boolean = false) : Event

        /** [phone]'s next tap reaches its host; [again] its resend comes once more later. */
        data class Post(val phone: String, val again: Boolean = false) : Event

        data class Host(val doing: Doing) : Event
    }

    /** What a phone's screen shows (17.1): [start] at [positionMs]. */
    private data class Face(val start: Start, val positionMs: Long)

    /** A phone: the last state it took ([got]) from [host], its taps so far ([count]), its last tap unanswered ([waiting]), and whether it left ([out]). */
    private data class Phone(val got: Timeline.Sent? = null, val host: String = ROOK, val count: Long = 0, val waiting: Long? = null, val out: Boolean = false)

    /** A member's tap on its way to [to], its host when it tapped; [again] once its resend is the one left to come. */
    private data class Post(val to: String, val command: Command, val by: Tapped, val again: Boolean = false)

    /**
     * What the trace says of one tap (C1): its [kind], what its phone showed ([face]) and the seq it had [seen] when it
     * tapped, its tap still unanswered then ([a]), and [x], a SEEK's drag or a PICK's or REMOVE's entry. Once its host folds
     * it ([epoch]): the [outcome] the promises call for, the [base] it is judged from, its [target], whether it is a user
     * [move], its fold [order], and the first send that showed it ([shownAt]).
     */
    private data class Truth(
        val kind: Kind,
        val face: Face?,
        val seen: Long,
        val a: Long?,
        val x: Long,
        val outcome: Outcome? = null,
        val base: Start? = null,
        val baseMs: Long = 0,
        val target: Start? = null,
        val targetMs: Long = 0,
        val move: Boolean = false,
        val order: Int = 0,
        val shownAt: Long? = null,
        val epoch: String? = null,
    )

    /** The room: its server time [now], its [host] and that host's [timeline], each phone, what is on its way, every tap's truth, and the host's gate ([control], the members it lets control). */
    private data class World(
        val now: Long,
        val host: String,
        val timeline: Timeline,
        val phones: Map<String, Phone>,
        val down: Map<Pair<String, String>, List<Timeline.Sent>> = emptyMap(),
        val up: Map<String, List<Post>> = emptyMap(),
        val truths: Map<Tapped, Truth> = emptyMap(),
        val logFrom: Long = 0,
        val folds: Int = 0,
        val used: Map<Doing, Int> = emptyMap(),
        val control: CampControl = CampControl.EVERYONE,
        val controls: Set<String> = emptySet(),
    )

    /**
     * One search: songs [cold] at the start (unhashed), the phones that tap ([tappers]) and what they tap ([kinds]), and what
     * else may happen ([doings]); per trace up to [taps] taps in all and each doing up to [max] times, [shallower] events
     * short of the search's depth.
     */
    private data class Profile(
        val name: String,
        val cold: Set<Long>,
        val tappers: Set<String>,
        val kinds: Set<Kind>,
        val doings: Set<Doing>,
        val network: Boolean = true,
        val resends: Boolean = false,
        val losses: Boolean = false,
        val taps: Int = SEARCH_TAPS,
        val max: Map<Doing, Int> = SEARCH_MAX,
        val shallower: Int = 0,
    )

    private class Broken(message: String) : Exception(message)

    // The room's moves

    private fun World.step(event: Event): World = when (event) {
        is Event.Tap -> tapped(event.phone, event.kind, target(event.phone, event.kind)).also { after ->
            // A pause or a play on one phone moves nothing for any phone (18.14); a member's CONTROL is judged where it is folded.
            if (event.kind.own && (!timeline.sameAs(after.timeline, now) || phones.any { (name, phone) -> phone.face(now) != after.phones.getValue(name).face(now) })) {
                broken("18.14", "${event.phone.cap()}'s ${event.kind.name.lowercase()} moved the room")
            }
        }
        is Event.Deliver -> if (event.lost) copy(down = down + ((event.from to event.to) to down.getValue(event.from to event.to).drop(1))) else delivered(event.from, event.to)
        is Event.Post -> posted(event.phone, event.again)
        is Event.Host -> did(event.doing).let { it.copy(used = it.used + (event.doing to (it.used[event.doing] ?: 0) + 1)) }
    }.checked(this)

    private fun World.did(doing: Doing): World = when (doing) {
        Doing.PLAY_NOW -> tapped(host, Kind.PLAY_NOW, timeline.nextId)
        Doing.REMOVE_HELD -> tapped(host, Kind.REMOVE, timeline.rebased(now).held!!.entryId)
        Doing.PLAY_NEXT -> changed(Command.Add(listOf(Entry(0, GORSE)), next = true))
        Doing.MOVE_NEXT -> changed(Command.Move(nextAfterCursor()!!, null))
        Doing.END_NOW -> changed(Command.Length(timeline.rebased(now).current!!.entryId, 1))
        Doing.HASH_READY -> unhashed()!!.let { changed(Command.Hashed(it, "h-$it")) }
        Doing.HASH_FAILS -> changed(Command.Unreadable(unhashed()!!))
        Doing.HOST_ONLY -> copy(control = if (control == CampControl.EVERYONE) CampControl.HOST else CampControl.EVERYONE)
        Doing.LET_WREN -> copy(controls = if (WREN in controls) controls - WREN else controls + WREN)
        Doing.SEND -> sent()
        Doing.HAND_OVER -> handedOver()
        Doing.SHORT -> copy(now = now + 100)
        Doing.LONG -> copy(now = now + 4_000)
        Doing.NEAR_END -> copy(now = endsAt()!! - 500)
        Doing.BOUNDARY -> copy(now = endsAt()!! + 100)
    }

    /**
     * A tap by [name] ([kind], on entry [id] for a PICK or REMOVE) showing [face]: the host folds its own at once, a member's
     * goes to its host. A member's ask to skip goes the same way but is no tap: nothing waits on it (18.11).
     */
    private fun World.tapped(name: String, kind: Kind, id: Long?, face: Face? = phones.getValue(name).face(now)): World {
        // The host's pause or play never leaves its phone: no tap, nothing to fold (18.14).
        if (kind.own && name == host) return this
        val phone = phones.getValue(name)
        val t = phone.count + 1
        val by = Tapped(name, t)
        val seen = phone.got?.state?.seq ?: 0
        val x = when (kind) {
            Kind.SEEK -> if ((face?.positionMs ?: 0) > 3_000) 1_000L else 5_000L
            Kind.NEXT, Kind.PREVIOUS, Kind.SKIP, Kind.PAUSE, Kind.PLAY -> 0L
            else -> id!!
        }
        val command = when (kind) {
            Kind.NEXT -> Command.Tap(by, phone.waiting, CampAction.NEXT, seen, face?.start, face?.positionMs ?: 0)
            Kind.PREVIOUS -> Command.Tap(by, phone.waiting, CampAction.PREVIOUS, seen, face?.start, face?.positionMs ?: 0)
            Kind.SEEK -> Command.Tap(by, phone.waiting, CampAction.SEEK, seen, face?.start, x)
            Kind.PICK -> Command.Pick(by, phone.waiting, x)
            Kind.REMOVE -> Command.Remove(by, phone.waiting, x)
            Kind.PLAY_NOW -> Command.PlayNow(by, phone.waiting, listOf(Entry(0, FERN)))
            Kind.SKIP -> Command.Skip(by, null, face!!.start)
            Kind.PAUSE -> Command.Tap(by, phone.waiting, CampAction.PAUSE, seen, face?.start, face?.positionMs ?: 0)
            Kind.PLAY -> Command.Tap(by, phone.waiting, CampAction.PLAY, seen, face?.start, face?.positionMs ?: 0)
        }
        val asks = kind == Kind.SKIP && name != host
        val made = copy(phones = phones + (name to phone.copy(count = t, waiting = if (asks) phone.waiting else t)), truths = truths + (by to Truth(kind, face, seen, phone.waiting.takeUnless { kind == Kind.SKIP }, x)))
        return if (name == host) made.folded(command, by) else made.copy(up = up + (name to up[name].orEmpty() + Post(phone.host, command, by)))
    }

    /** [name]'s first tap on its way reaches its host; one it sent to a host that left is lost. */
    private fun World.posted(name: String, again: Boolean): World {
        val queue = up.getValue(name)
        val post = queue.first()
        val rest = if (again && !post.again) listOf(post.copy(again = true)) + queue.drop(1) else queue.drop(1)
        val world = copy(up = up + (name to rest))
        return when {
            post.to != host -> world
            // The host answers an ask to skip with a Skip of its own from the start the member showed (18.11).
            post.command is Command.Skip -> world.tapped(host, Kind.SKIP, null, truths.getValue(post.by).face)
            else -> world.folded(post.command, post.by)
        }
    }

    /** The host folds tap [by], a control or pick judged by its gate now (18.11): the timeline's answer must be the one the trace calls for (C1). */
    private fun World.folded(command: Command, by: Tapped): World {
        val truth = truths.getValue(by)
        val gated = when (command) {
            is Command.Tap -> command.copy(allowed = lets(by.phone))
            is Command.Pick -> command.copy(allowed = lets(by.phone))
            else -> command
        }
        val tl = timeline.apply(gated, now, LEAD)
        if (truth.epoch == host && truth.outcome != null) {
            // A resend of a tap already folded: answered as before, never applied twice (18.2).
            if (tl.rev != timeline.rev || tl.taps.count { it.by == by } != 1) broken("P1", "${say(by)} came again and was applied twice")
            return copy(timeline = tl)
        }
        val expected = expect(truth, by).copy(epoch = host, order = folds)
        val record = tl.taps.lastOrNull { it.by == by } ?: broken("P7", "${say(by)} left no answer: a tap silently lost")
        if (record.outcome != expected.outcome) broken(promiseOf(expected.outcome!!), "${say(by)} was ${record.outcome}, the trace says ${expected.outcome}")
        val moved = expected.outcome == Outcome.HELD || expected.outcome == Outcome.APPLIED
        // A no-op or a drop changes nothing in the room (P7, 18.11, 18.14).
        if (!moved && !timeline.sameAs(tl, now)) broken(promiseOf(expected.outcome), "${say(by)} was ${record.outcome} yet moved the room")
        if (moved && expected.move && record.target != expected.target) {
            broken("P2", "${say(by)} moved the room to ${title(record.target?.entryId)}#${record.target?.n}, a phone alone goes to ${title(expected.target?.entryId)}#${expected.target?.n}")
        }
        if (moved && truth.kind == Kind.SEEK && tl.rebased(now).namedMs(now) != expected.targetMs) broken("P3", "${say(by)} did not land at ${expected.targetMs} ms")
        var fates = truths + (by to expected)
        // A move takes the one slot: the move held there is replaced (18.3).
        if (moved && expected.move) fates = fates.mapValues { (key, other) -> if (key != by && other.epoch == host && other.outcome == Outcome.HELD) other.copy(outcome = Outcome.REPLACED) else other }
        // A REMOVE of the song a move waits on moves that move on to the song after it, as a failed read would (13.1).
        if (truth.kind == Kind.REMOVE && expected.outcome != Outcome.GONE) fates = retargeted(fates, timeline.rebased(now), tl, truth.x, Outcome.LAST)
        return copy(timeline = tl, truths = fates, folds = folds + 1)
    }

    /**
     * Whether [after] tells every phone what this timeline does, at [now] and every time on: the same mode, place, start
     * waiting, hold, songs and start count (all a send is made of, `k` aside), and so the same send now, 450 ms,
     * 20 s and 60 s on.
     */
    private fun Timeline.sameAs(after: Timeline, now: Long): Boolean =
        rebased(now).let { listOf(it.mode, it.current, it.pending, it.held, it.entries, it.starts) } == after.rebased(now).let { listOf(it.mode, it.current, it.pending, it.held, it.entries, it.starts) } &&
            listOf(now, now + 450, now + 20_000, now + 60_000).all { at(it, TEMPLATE).copy(k = emptyMap()) == after.at(it, TEMPLATE).copy(k = emptyMap()) }

    /** What the promises call for when the host folds [truth], from the trace (C1, C2). */
    private fun World.expect(truth: Truth, by: Tapped): Truth {
        val tl = timeline.rebased(now)
        val named = tl.named
        // A PAUSE or PLAY CONTROL is never let in, there is no pause for everyone (18.14); a control or pick the host's gate does not let in now
        // changes nothing, whatever its phone showed (18.11).
        if (truth.kind.own || truth.kind != Kind.REMOVE && truth.kind != Kind.PLAY_NOW && !lets(by.phone)) return truth.copy(outcome = Outcome.NOT_ALLOWED)
        if (truth.kind == Kind.SKIP) {
            // The host's Skip: STALE once the start asked about no longer plays, else the host's own Next from it, at its own seq (18.11).
            val playing = tl.current
            if (playing == null || playing.start != truth.face?.start) return truth.copy(outcome = Outcome.STALE, base = truth.face?.start)
            val ms = if (tl.mode == Timeline.Mode.PLAYING) playing.positionMs + (now - playing.atMs).coerceAtLeast(0) else playing.positionMs
            return expect(truth.copy(kind = Kind.NEXT, face = Face(playing.start, ms), seen = timeline.seq), by).copy(kind = Kind.SKIP)
        }
        if (truth.kind == Kind.PICK || truth.kind == Kind.REMOVE || truth.kind == Kind.PLAY_NOW) {
            // Based on the start the room names at the fold (18.5); never a duplicate.
            val base = truth.copy(base = named?.start, baseMs = tl.namedMs(now))
            if (truth.kind != Kind.PLAY_NOW && tl.entries.none { it.id == truth.x && !it.gone }) return base.copy(outcome = Outcome.GONE)
            if (truth.kind == Kind.REMOVE) {
                val cut = truth.x == tl.current?.entryId && tl.pending == null && tl.held == null && tl.mode == Timeline.Mode.PLAYING
                if (!cut) return base.copy(outcome = Outcome.APPLIED)
                val next = tl.entries.dropWhile { it.id != truth.x }.drop(1).firstOrNull { !it.gone }
                return base.copy(outcome = if (next?.hash == null && next != null) Outcome.HELD else Outcome.APPLIED, target = next?.let { Start(it.id, tl.starts + 1) }, move = true)
            }
            val hashed = truth.kind == Kind.PICK && tl.entries.first { it.id == truth.x }.hash != null
            return base.copy(outcome = if (hashed) Outcome.APPLIED else Outcome.HELD, target = Start(truth.x, tl.starts + 1), move = true)
        }
        val record = truth.a?.let { truths[Tapped(by.phone, it)] }
        // Chained on a tap the host has no answer for (lost, or folded by a host before a hand-over), or one dropped (18.2).
        if (truth.a != null && (record?.outcome == null || record.epoch != host || record.outcome.dropped)) return truth.copy(outcome = Outcome.CHAIN)
        // Chained on a tap not let in, it goes on from its own face (18.11).
        val chained = record?.takeUnless { it.outcome == Outcome.NOT_ALLOWED }
        val (base, baseMs) = when {
            chained == null -> truth.face?.let { it.start to if (truth.kind == Kind.SEEK) truth.x else it.positionMs } ?: (null to 0L)
            chained.outcome == Outcome.HELD || chained.outcome == Outcome.APPLIED || chained.outcome == Outcome.DUPLICATE -> if (chained.target != null) chained.target to chained.targetMs else chained.base to chained.baseMs
            else -> chained.base to chained.baseMs
        }
        fun no(outcome: Outcome) = truth.copy(outcome = outcome, base = base, baseMs = baseMs)
        if (base == null) return no(Outcome.GONE)
        val stale = base != named?.start && base != named?.from
        if (chained == null && truth.seen < logFrom && stale) return no(Outcome.STALE)
        val entry = tl.entries.firstOrNull { it.id == base.entryId && !it.gone } ?: return no(Outcome.GONE)
        if (truth.kind == Kind.SEEK) {
            if (tl.mode == Timeline.Mode.RAN_OUT || base != named?.start) return no(Outcome.NOT_NAMED)
            // Where it was dragged, on its song's bar (a bar ends 1 ms before the song does, section 3).
            val lengthMs = entry.card.durationMs
            return truth.copy(outcome = Outcome.APPLIED, base = base, baseMs = baseMs, target = base, targetMs = if (lengthMs > 0) truth.x.coerceIn(0, lengthMs - 1) else truth.x)
        }
        // The first move from the same start by another phone, which this one could not have seen yet, wins (P1).
        val winner = truths.entries.filter { (key, other) ->
            key.phone != by.phone && other.epoch == host && other.move && other.base == base && (other.outcome == Outcome.HELD || other.outcome == Outcome.APPLIED) && (other.shownAt ?: Long.MAX_VALUE) > truth.seen
        }.minByOrNull { it.value.order }?.value
        if (winner != null) return truth.copy(outcome = Outcome.DUPLICATE, base = base, baseMs = baseMs, target = winner.target, targetMs = winner.targetMs)
        if (chained == null && stale) return no(Outcome.STALE)
        val to = solo(tl.entries.filterNot { it.gone }, truth.kind, entry, baseMs) ?: return no(Outcome.LAST)
        if (to.id == named?.entryId && named.from == base) return no(Outcome.ALREADY_THERE)
        return truth.copy(outcome = if (to.hash == null) Outcome.HELD else Outcome.APPLIED, base = base, baseMs = baseMs, target = Start(to.id, tl.starts + 1), move = true)
    }

    /** Whether the host's gate lets [name]'s control or pick in now: always its own, else today's [campControls] (18.11). */
    private fun World.lets(name: String): Boolean =
        name == host || campControls(TEMPLATE.copy(control = control, members = controls.map { CampMember(it, CampMemberState.LISTENING, self = it, controls = true) }), name)

    /** A phone alone (P2): Next goes to the song after [entry] (an ended one's waiting song skipped), Previous restarts it past 3 s, else the song before. */
    private fun solo(entries: List<Entry>, kind: Kind, entry: Entry, positionMs: Long): Entry? {
        val at = entries.indexOf(entry)
        val ended = entry.card.durationMs in 1..positionMs
        return if (kind == Kind.NEXT) entries.getOrNull(at + if (ended) 2 else 1) else if (ended || positionMs > 3_000) entry else entries.getOrNull(at - 1) ?: entry
    }

    /** The host's [command] that is no tap: a held move's fate follows it (18.3, 18.9). */
    private fun World.changed(command: Command): World {
        val before = timeline.rebased(now)
        val tl = timeline.apply(command, now, LEAD)
        if (command is Command.Unreadable) return copy(timeline = tl, truths = retargeted(truths, before, tl, command.id, Outcome.READ_FAILED))
        val slot = truths.entries.firstOrNull { it.value.epoch == host && it.value.outcome == Outcome.HELD } ?: return copy(timeline = tl)
        if (command !is Command.Hashed || command.id != slot.value.target?.entryId) return copy(timeline = tl)
        return copy(timeline = tl, truths = truths + (slot.key to slot.value.copy(outcome = Outcome.APPLIED)))
    }

    /**
     * The tap's move waiting on [id] in [before] (held, or a stamped start to another song) once [id] is removed or cannot be read
     * (13.1, 18.9): on to the song after it from 0, held if that one is not read yet, its duplicates following it; with none
     * after it the move ends, [why].
     */
    private fun World.retargeted(fates: Map<Tapped, Truth>, before: Timeline, tl: Timeline, id: Long, why: Outcome): Map<Tapped, Truth> {
        val waiting = listOfNotNull(before.held?.start, before.pending?.start).firstOrNull { it.entryId == id && it != before.current?.start } ?: return fates
        // A start no tap made (a walk on after an edit or a short length) has no move to keep.
        if (fates.values.none { it.epoch == host && it.move && it.target == waiting && (it.outcome == Outcome.HELD || it.outcome == Outcome.APPLIED) }) return fates
        val next = before.entries.dropWhile { it.id != id }.drop(1).firstOrNull { !it.gone }
        val to = next?.let { song -> listOfNotNull(tl.held, tl.pending, tl.current).firstOrNull { it.entryId == song.id }?.start }
        if (next != null && to == null) broken("P2", "the move to ${title(id)} did not go on to ${title(next.id)} when ${title(id)} left")
        return fates.mapValues { (_, truth) ->
            when {
                truth.epoch != host || truth.target != waiting -> truth
                truth.move && (truth.outcome == Outcome.HELD || truth.outcome == Outcome.APPLIED) -> truth.copy(outcome = next?.let { if (it.hash == null) Outcome.HELD else Outcome.APPLIED } ?: why, target = to ?: waiting)
                truth.outcome == Outcome.DUPLICATE -> truth.copy(target = to ?: waiting)
                else -> truth
            }
        }
    }

    /** The host sends: every move folded and out of the slot is shown from this seq on. Every send plays, even built on a template that says paused, as a host paused on its own phone has: there is no pause for everyone (18.14). */
    private fun World.sent(): World {
        val tl = timeline.sent()
        val sent = tl.at(now, TEMPLATE.copy(playing = false))
        if (!sent.state.playing) broken("18.14", "${host.cap()} sent state ${tl.seq} paused")
        val shown = truths.mapValues { (_, truth) -> if (truth.epoch == host && truth.outcome != null && truth.outcome != Outcome.HELD && truth.shownAt == null) truth.copy(shownAt = tl.seq) else truth }
        val members = phones.filter { (name, phone) -> name != host && !phone.out }.keys
        return copy(timeline = tl, truths = shown, down = down + members.associate { (host to it) to down[host to it].orEmpty() + sent }).took(host, host, sent)
    }

    private fun World.delivered(from: String, to: String): World {
        val queue = down.getValue(from to to)
        return copy(down = down + ((from to to) to queue.drop(1))).took(from, to, queue.first())
    }

    /** [to] takes [sent] from [from] if it is newer; its tap unanswered is answered by `k`, or dropped by a new host's first state (18.3). */
    private fun World.took(from: String, to: String, sent: Timeline.Sent): World {
        val phone = phones.getValue(to)
        if (phone.out || (phone.got?.state?.seq ?: -1) >= sent.state.seq) return this
        val answer = sent.k[to]
        val waiting = when {
            from != phone.host -> null
            phone.waiting != null && answer != null && answer.t >= phone.waiting && answer.outcome != Outcome.HELD -> null
            else -> phone.waiting
        }
        return copy(phones = phones + (to to phone.copy(got = sent, host = from, waiting = waiting)))
    }

    /** The host hands the Camp over to [WREN] (5.2): everything it sent Wren arrives first, then Wren rebuilds from it; the old host leaves. */
    private fun World.handedOver(): World {
        var world = this
        while (world.down[host to WREN].orEmpty().isNotEmpty()) world = world.delivered(host, WREN)
        val last = world.phones.getValue(WREN).got!!
        val seq = last.state.seq + HAND_OVER_GAP - 1
        return world.copy(
            host = WREN,
            timeline = Timeline.rebuilt(WREN, last, seq, last.rev + 1, now),
            logFrom = seq + 1,
            phones = world.phones + (host to world.phones.getValue(host).copy(out = true)) + (WREN to world.phones.getValue(WREN).copy(host = WREN, waiting = null)),
            up = world.up - WREN,
        )
    }

    /** P5 after every step: a new start is of a song still in the Camp; P7: every answer is still the one the trace calls for. */
    private fun World.checked(before: World): World {
        val places = timeline.rebased(now).let { listOfNotNull(it.current, it.pending, it.held) }
        val old = before.timeline.rebased(now).let { listOfNotNull(it.current, it.pending, it.held) }.map { it.start }
        places.filter { it.start !in old }.forEach { place ->
            if (timeline.entries.none { it.id == place.entryId && !it.gone }) broken("P5", "the room starts ${title(place.entryId)}, no longer in the Camp")
        }
        truths.forEach { (by, truth) ->
            if (truth.epoch != host || truth.outcome == null) return@forEach
            val record = timeline.taps.lastOrNull { it.by == by } ?: broken("P7", "the answer to ${say(by)} is gone")
            if (record.outcome != truth.outcome) broken(promiseOf(truth.outcome), "${say(by)} is ${record.outcome} now, the trace says ${truth.outcome}")
        }
        return this
    }

    /** Every message in, every song read, every start passed: P6. */
    private fun World.settledRoom() {
        var world = this
        repeat(3) {
            while (world.unhashed() != null) world = world.step(Event.Host(Doing.HASH_READY))
            while (world.up.values.any { it.isNotEmpty() }) world = world.step(Event.Post(world.up.entries.first { it.value.isNotEmpty() }.key))
            world = world.step(Event.Host(Doing.SEND))
            while (world.down.values.any { it.isNotEmpty() }) world.down.entries.first { it.value.isNotEmpty() }.key.let { (from, to) -> world = world.step(Event.Deliver(from, to)) }
        }
        world.timeline.rebased(world.now).pending?.let { world = world.copy(now = it.atMs + 1) }
        world = world.step(Event.Host(Doing.SEND))
        while (world.down.values.any { it.isNotEmpty() }) world.down.entries.first { it.value.isNotEmpty() }.key.let { (from, to) -> world = world.step(Event.Deliver(from, to)) }
        val room = world.phones.filterValues { !it.out }
        val faces = room.mapValues { (_, phone) -> phone.face(world.now) }
        if (faces.values.toSet().size > 1) broken("P6", "once everything arrived the room is apart: " + faces.entries.joinToString { (name, face) -> "${name.cap()} ${face?.let { "${title(it.start.entryId)}#${it.start.n} at ${it.positionMs} ms" }}" })
    }

    // What may happen next

    private fun World.enabled(profile: Profile): List<Event> {
        val events = mutableListOf<Event>()
        for (name in profile.tappers) {
            val phone = phones.getValue(name)
            if (phone.out || phone.count >= TAPS_MAX || name == ROOK && host != ROOK) continue
            for (kind in profile.kinds) if (target(name, kind) != null || kind in setOf(Kind.NEXT, Kind.PREVIOUS, Kind.SEEK, Kind.PAUSE, Kind.PLAY)) events += Event.Tap(name, kind)
        }
        if (profile.network) {
            for ((key, queue) in down) if (queue.isNotEmpty()) {
                events += Event.Deliver(key.first, key.second)
                if (profile.losses) events += Event.Deliver(key.first, key.second, lost = true)
            }
            for ((name, queue) in up) if (queue.isNotEmpty()) {
                events += Event.Post(name)
                if (profile.resends && !queue.first().again) events += Event.Post(name, again = true)
            }
        }
        val tl = timeline.rebased(now)
        for (doing in profile.doings) {
            if ((used[doing] ?: 0) >= (DOINGS_MAX[doing] ?: Int.MAX_VALUE)) continue
            val can = when (doing) {
                Doing.REMOVE_HELD -> tl.held != null
                Doing.MOVE_NEXT -> nextAfterCursor() != null
                Doing.END_NOW -> tl.mode == Timeline.Mode.PLAYING && tl.current != null && tl.pending == null
                Doing.HASH_READY, Doing.HASH_FAILS -> unhashed() != null
                Doing.HAND_OVER -> host == ROOK && phones.getValue(WREN).got != null
                Doing.LET_WREN -> host != WREN
                Doing.SHORT, Doing.LONG -> now < TIME_MAX
                Doing.NEAR_END -> endsAt()?.let { it - 500 > now && it < TIME_MAX } == true
                Doing.BOUNDARY -> endsAt()?.let { it + 100 > now && it + 100 < TIME_MAX } == true
                else -> true
            }
            if (can) events += Event.Host(doing)
        }
        return events
    }

    /** The entry a PICK, REMOVE or ask to skip of [name]'s names: a member picks the last song its state shows next, the host the Camp's last; a REMOVE and a member's ask are of the song its face shows. */
    private fun World.target(name: String, kind: Kind): Long? {
        val phone = phones.getValue(name)
        return when (kind) {
            Kind.PICK -> if (name == host) timeline.entries.lastOrNull { !it.gone }?.id else phone.got?.ids?.lastOrNull()
            Kind.REMOVE -> phone.face(now)?.start?.entryId
            Kind.SKIP -> phone.face(now)?.start?.entryId?.takeIf { name != host }
            else -> null
        }
    }

    /** The song a read would start on: the held target, else the first song still unread. */
    private fun World.unhashed(): Long? = timeline.rebased(now).let { tl -> tl.held?.entryId?.takeIf { id -> tl.entries.any { it.id == id && it.hash == null } } ?: tl.entries.firstOrNull { it.hash == null && !it.gone }?.id }

    private fun World.nextAfterCursor(): Long? = timeline.rebased(now).let { tl ->
        val cursor = (tl.pending ?: tl.current)?.entryId ?: return null
        tl.entries.dropWhile { it.id != cursor }.drop(1).firstOrNull { !it.gone && it.id != tl.held?.entryId }?.id
    }

    /** When the song the room names now ends, on the server's clock. */
    private fun World.endsAt(): Long? = timeline.rebased(now).let { tl ->
        val place = tl.pending ?: tl.current ?: return null
        if (tl.mode != Timeline.Mode.PLAYING) return null
        val length = tl.entries.firstOrNull { it.id == place.entryId }?.card?.durationMs ?: return null
        place.atMs + length - place.positionMs
    }

    private fun Phone.face(now: Long): Face? {
        val sent = got ?: return null
        val c = sent.c ?: return null
        val ids = listOf(c) + sent.ids
        campPlace(sent.state, now)?.let { return Face(Start(ids[it.index], sent.cn + it.index), it.positionMs) }
        val song = (listOfNotNull(sent.state.song) + sent.state.next.map { it.song }).lastOrNull() ?: return null
        return Face(Start(ids.last(), sent.cn + ids.lastIndex), song.durationMs)
    }

    // The search

    private fun Profile.start(): World {
        val songs = SONGS.mapIndexed { at, card -> Entry(at + 1L, card, hash = "h-${at + 1}".takeIf { at + 1L !in cold }) }
        val world = World(now = 0, host = ROOK, timeline = Timeline.started(ROOK, songs, playing = 0, positionMs = 1_000, serverNow = 0), phones = listOf(ROOK, WREN, KIT).associateWith { Phone() })
        var started = world.step(Event.Host(Doing.SEND))
        for (to in listOf(WREN, KIT)) started = started.step(Event.Deliver(ROOK, to))
        return started.copy(used = emptyMap())
    }

    /**
     * What [event] reads and writes of the room, as (reads, writes): the clock, the host's side (its timeline and every
     * tap's truth), each phone, each queue. Appending to a queue is left out: it commutes with taking the head off it, since
     * that head was there before (an asleep event was possible when it fell asleep and stays so).
     */
    private fun World.footprint(event: Event): Pair<Set<String>, Set<String>> = when (event) {
        is Event.Tap -> when {
            // The host's pause or play never leaves its phone and changes nothing (18.14).
            event.kind.own && event.phone == host -> emptySet<String>() to emptySet()
            event.phone == host -> setOf("now", "host", "phone ${event.phone}") to setOf("host", "phone ${event.phone}")
            else -> setOf("now", "phone ${event.phone}") to setOf("phone ${event.phone}")
        }
        is Event.Deliver -> setOf("down ${event.from} ${event.to}", "phone ${event.to}").let { it to it }
        is Event.Post -> setOf("now", "host", "up ${event.phone}") to setOf("host", "up ${event.phone}")
        is Event.Host -> when (event.doing) {
            Doing.SEND -> setOf("now", "host", "phone $host") to setOf("host", "phone $host")
            Doing.SHORT, Doing.LONG -> setOf("now") to setOf("now")
            Doing.NEAR_END, Doing.BOUNDARY -> setOf("now", "host") to setOf("now")
            Doing.HAND_OVER -> setOf("all") to setOf("all")
            Doing.HOST_ONLY, Doing.LET_WREN -> setOf("host") to setOf("host")
            else -> setOf("now", "host", "phone $host") to setOf("host", "phone $host")
        }
    }

    /** Whether [first] then [then] reach the same room as [then] then [first], both being possible: neither writes what the other touches. */
    private fun World.independent(first: Event, then: Event): Boolean {
        val (readsFirst, writesFirst) = footprint(first)
        val (readsThen, writesThen) = footprint(then)
        if ("all" in writesFirst || "all" in writesThen) return false
        return writesFirst.none { it in readsThen || it in writesThen } && writesThen.none { it in readsFirst }
    }

    /**
     * Every trace of [profile] up to [depth] events within the search's bounds, with two reductions that drop no room
     * (Godefroid's sleep sets and a room memo). An event walked from a room sleeps in the walk of each later event
     * independent of it, and stays asleep down that walk while independent of each event taken: every order of independent
     * events reaches the same room, so one is enough. A room reached again with the same events asleep and no more events
     * left to go is not walked twice. Rooms are kept as 60-bit prints (two hashes of the whole room) in one flat table so
     * the search fits a test JVM, and the rooms [SPLIT] events in are walked on [SEARCH_THREADS] threads.
     */
    private fun search(profile: Profile, depth: Int): List<String> {
        val memo = AtomicLongArray(1 shl MEMO_BITS)
        val rooms = AtomicLong()
        val found = ConcurrentLinkedQueue<String>()
        var frontier: MutableList<Triple<World, List<Event>, Set<Event>>>? = mutableListOf()

        /** Whether [print] is new with [left] events to go, or was walked with fewer: its top 60 bits and [left] share a slot. */
        fun fresh(print: Long, left: Int): Boolean {
            val key = (print and 0xfL.inv()).takeIf { it != 0L } ?: 0x10L
            var slot = (print * -7046029254386353131L ushr (64 - MEMO_BITS)).toInt()
            while (true) {
                val had = memo.get(slot)
                when {
                    had == 0L -> if (memo.compareAndSet(slot, 0, key or left.toLong())) {
                        check(rooms.incrementAndGet() < (1L shl MEMO_BITS) / 4 * 3) { "the room memo is full, raise MEMO_BITS" }
                        return true
                    }
                    had and 0xfL.inv() != key -> slot = (slot + 1) and ((1 shl MEMO_BITS) - 1)
                    had and 0xf >= left -> return false
                    memo.compareAndSet(slot, had, key or left.toLong()) -> return true
                }
            }
        }

        lateinit var walk: (World, List<Event>, Set<Event>) -> Unit
        fun onward(world: World, trace: List<Event>, sleep: Set<Event>) {
            val walked = sleep.toMutableList()
            for (event in world.enabled(profile)) {
                if (event in sleep || event is Event.Tap && world.phones.values.sumOf { it.count } >= profile.taps || event is Event.Host && (world.used[event.doing] ?: 0) >= (profile.max[event.doing] ?: Int.MAX_VALUE)) continue
                val next = try {
                    world.step(event)
                } catch (broken: Broken) {
                    found += script(profile, trace + event, broken, settled = false)
                    continue
                }
                walk(next, trace + event, walked.filterTo(HashSet()) { world.independent(event, it) })
                walked += event
            }
        }
        walk = walk@{ world, trace, sleep ->
            if (found.size >= FOUND_MAX) return@walk
            val left = depth - trace.size
            if (!fresh(((world.hashCode().toLong() shl 32) or (world.toString().hashCode().toLong() and 0xffff_ffffL)) * 31 + sleep.hashCode(), left)) return@walk
            try {
                world.settledRoom()
            } catch (broken: Broken) {
                found += script(profile, trace, broken, settled = true)
                return@walk
            }
            if (left == 0) return@walk
            val split = frontier
            if (split != null && trace.size == SPLIT) split += Triple(world, trace, sleep) else onward(world, trace, sleep)
        }
        walk(profile.start(), emptyList(), emptySet())
        val split = frontier!!
        frontier = null
        val pool = ForkJoinPool(SEARCH_THREADS)
        try {
            split.map { (world, trace, sleep) -> pool.submit { onward(world, trace, sleep) } }.forEach { it.get() }
        } finally {
            pool.shutdown()
        }
        println("${profile.name}: ${rooms.get()} rooms to $depth events")
        return found.toList()
    }

    /** [broken] as a short script: the trace replayed, one line per event. */
    private fun script(profile: Profile, trace: List<Event>, broken: Broken, settled: Boolean): String {
        var world = profile.start()
        val lines = trace.map { event ->
            val line = "%6.1f s  %s".format(world.now / 1000.0, world.say(event))
            world = try {
                world.step(event)
            } catch (_: Broken) {
                world
            }
            line
        }
        val end = if (settled) listOf("          then every message arrives, every song is read and every start passes") else emptyList()
        return "${broken.message}\n  [${profile.name}, cold ${profile.cold.map { world.title(it) }}]\n" + (lines + end).joinToString("\n") { "  $it" }
    }

    private fun World.say(event: Event): String = when (event) {
        is Event.Tap -> {
            val phone = phones.getValue(event.phone)
            val face = phone.face(now)?.let { "${title(it.start.entryId)}#${it.start.n} at ${it.positionMs} ms" } ?: "nothing"
            val what = when (event.kind) {
                Kind.PICK, Kind.REMOVE -> "${event.kind.name.lowercase()}s ${title(target(event.phone, event.kind))}"
                Kind.PLAY_NOW -> "plays Fern now for everyone"
                Kind.SKIP -> "asks to skip"
                Kind.PAUSE -> if (event.phone == host) "pauses on its own phone" else "pauses, its older KJB sending a PAUSE CONTROL"
                Kind.PLAY -> if (event.phone == host) "plays again on its own phone, at the live place" else "plays again, its older KJB sending a PLAY CONTROL"
                else -> "taps ${event.kind.name.lowercase()}"
            }
            "${event.phone.cap()} $what, showing $face (state ${phone.got?.state?.seq}${phone.waiting?.let { ", tap $it unanswered" } ?: ""})"
        }
        is Event.Deliver -> down.getValue(event.from to event.to).first().let { sent ->
            val said = "state ${sent.state.seq} (${title(sent.c)}#${sent.cn} at ${sent.state.positionMs} ms${if (sent.state.startMs != null) ", starts at ${sent.state.startMs}" else ""}, k ${sent.k[event.to]})"
            if (event.lost) "$said to ${event.to.cap()} is lost" else "${event.to.cap()} gets $said from ${event.from.cap()}"
        }
        is Event.Post -> up.getValue(event.phone).first().let { "${it.to.cap()} gets ${event.phone.cap()}'s ${if (it.command is Command.Skip) "ask to skip, and answers Skip" else "tap ${it.by.t}"}${if (event.again) ", and its resend comes again later" else ""}" }
        is Event.Host -> when (event.doing) {
            Doing.SEND -> "${host.cap()} sends state ${timeline.seq + 1}"
            Doing.SHORT -> "100 ms pass"
            Doing.LONG -> "4 s pass"
            Doing.NEAR_END -> "to 500 ms before ${title(timeline.rebased(now).let { it.pending ?: it.current }?.entryId)} ends"
            Doing.BOUNDARY -> "past the end of ${title(timeline.rebased(now).let { it.pending ?: it.current }?.entryId)}"
            Doing.HASH_READY -> "${title(unhashed())} is read"
            Doing.HASH_FAILS -> "${title(unhashed())} cannot be read"
            Doing.PLAY_NEXT -> "${host.cap()} adds Gorse with Play next (unread)"
            Doing.MOVE_NEXT -> "${host.cap()} moves ${title(nextAfterCursor())} to the end"
            Doing.REMOVE_HELD -> "${host.cap()} removes ${title(timeline.rebased(now).held?.entryId)}, the held target"
            Doing.END_NOW -> "a length report ends ${title(timeline.rebased(now).current?.entryId)} now"
            Doing.HAND_OVER -> "${host.cap()} hands the Camp over to Wren"
            Doing.HOST_ONLY -> "${host.cap()} switches control to ${if (control == CampControl.EVERYONE) "Host only" else "Everyone"}"
            Doing.LET_WREN -> "${host.cap()} turns Wren's control ${if (WREN in controls) "off" else "on"}"
            else -> "${host.cap()} ${event.doing.name.lowercase().replace('_', ' ')}"
        }
    }

    private fun World.say(by: Tapped): String = truths[by]?.let { "${by.phone.cap()}'s tap ${by.t} (${it.kind.name.lowercase()}${it.face?.let { face -> " on ${title(face.start.entryId)}#${face.start.n} at ${face.positionMs} ms" } ?: ""})" } ?: "${by.phone}'s tap ${by.t}"

    private fun World.title(id: Long?): String = timeline.entries.firstOrNull { it.id == id }?.card?.title ?: SONGS.getOrNull((id ?: 0).toInt() - 1)?.title ?: "song $id"

    private fun String.cap() = replaceFirstChar { it.uppercase() }

    private fun promiseOf(outcome: Outcome): String = when (outcome) {
        Outcome.DUPLICATE -> "P1"
        Outcome.NOT_NAMED -> "P3"
        Outcome.ALREADY_THERE -> "P4"
        Outcome.GONE -> "P5"
        Outcome.HELD, Outcome.APPLIED -> "P2"
        else -> "P7"
    }

    private fun broken(promise: String, what: String): Nothing = throw Broken("$promise: $what")

    private fun exhaustive(profile: Profile) {
        val depth = (System.getenv("TIMELINE_DEPTH")?.toIntOrNull() ?: GATE_DEPTH) - profile.shallower
        val began = System.nanoTime()
        val found = search(profile, depth)
        println("${profile.name}: ${(System.nanoTime() - began) / 1_000_000} ms")
        assertEquals("", found.joinToString("\n\n"))
    }

    @Test
    fun `two members tapping on one host break no promise`() = exhaustive(Profile("two members", emptySet(), setOf(WREN, KIT), setOf(Kind.NEXT, Kind.PREVIOUS, Kind.SEEK), setOf(Doing.SEND, Doing.SHORT, Doing.LONG, Doing.BOUNDARY)))

    @Test
    fun `the host and a member tapping, a resend, break no promise`() = exhaustive(Profile("host and member", setOf(3L), setOf(ROOK, WREN), setOf(Kind.NEXT, Kind.PREVIOUS, Kind.SEEK), setOf(Doing.SEND, Doing.SHORT, Doing.LONG, Doing.BOUNDARY), resends = true))

    @Test
    fun `taps and pauses onto a song still being read break no promise`() = exhaustive(Profile("cold", setOf(2L), setOf(ROOK, WREN), setOf(Kind.NEXT, Kind.PREVIOUS, Kind.SEEK, Kind.PAUSE, Kind.PLAY), setOf(Doing.SEND, Doing.HASH_READY, Doing.HASH_FAILS, Doing.REMOVE_HELD, Doing.BOUNDARY)))

    @Test
    fun `picks, removes and a playNow racing taps break no promise`() = exhaustive(Profile("picks", setOf(3L), setOf(WREN, KIT), setOf(Kind.PICK, Kind.REMOVE), setOf(Doing.SEND, Doing.PLAY_NOW, Doing.HASH_READY, Doing.NEAR_END, Doing.BOUNDARY)))

    @Test
    fun `the host's edits racing taps break no promise`() = exhaustive(Profile("edits", setOf(3L), setOf(WREN, KIT), setOf(Kind.NEXT), setOf(Doing.SEND, Doing.PLAY_NEXT, Doing.MOVE_NEXT, Doing.END_NOW, Doing.HASH_READY, Doing.BOUNDARY)))

    @Test
    fun `the host's gate turned off and on, and asks to skip, racing taps break no promise`() = exhaustive(Profile("gate", setOf(2L), setOf(WREN, KIT), setOf(Kind.NEXT, Kind.PICK, Kind.SKIP), setOf(Doing.SEND, Doing.HOST_ONLY, Doing.LET_WREN, Doing.HASH_READY, Doing.BOUNDARY)))

    @Test
    fun `up to three taps with short steps, any of a chained pair and another phone's tap, a tap and its resend, a revoke race, break no promise`() = exhaustive(
        Profile(
            "three taps", setOf(2L), setOf(WREN, KIT), setOf(Kind.NEXT, Kind.PREVIOUS), setOf(Doing.SEND, Doing.SHORT, Doing.LONG, Doing.HASH_READY, Doing.HOST_ONLY),
            resends = true, taps = 3, max = SEARCH_MAX + (Doing.SHORT to 2), shallower = 2,
        ),
    )

    @Test
    fun `a hand-over and lost states break no promise`() = exhaustive(Profile("hand-over", emptySet(), setOf(WREN, KIT), setOf(Kind.NEXT, Kind.PREVIOUS), setOf(Doing.SEND, Doing.HAND_OVER, Doing.LONG, Doing.BOUNDARY), losses = true))

    @Test
    fun `a seeded random run over every event breaks no promise`() {
        val traces = System.getenv("TIMELINE_TRACES")?.toIntOrNull() ?: GATE_TRACES
        val began = System.nanoTime()
        val found = mutableListOf<String>()
        var three = 0
        var four = 0
        var chain = 0
        var short = 0
        for (seed in 0 until traces) {
            val random = Random(seed)
            val profile = EVERYTHING.copy(cold = (1L..SONGS.size).filter { it > 1 && random.nextInt(3) == 0 }.toSet())
            var world = profile.start()
            val trace = mutableListOf<Event>()
            try {
                repeat(TRACE_EVENTS) {
                    val events = world.enabled(profile)
                    if (events.isEmpty()) return@repeat
                    val event = events.random(random)
                    trace += event
                    world = world.step(event)
                }
                world.settledRoom()
                val taps = trace.count { it is Event.Tap }
                if (taps >= 3) three++
                if (taps >= 4) four++
                if (world.phones.values.any { it.count >= TAPS_MAX }) chain++
                if (Event.Host(Doing.SHORT) in trace) short++
            } catch (broken: Broken) {
                found += "seed $seed: " + script(profile, trace, broken, settled = trace.size == TRACE_EVENTS || world.enabled(profile).isEmpty())
                if (found.size >= FOUND_MAX) break
            }
        }
        println("random: $traces traces of $TRACE_EVENTS events in ${(System.nanoTime() - began) / 1_000_000} ms, $three with 3 taps or more, $four with 4 or more, $chain with $TAPS_MAX from one phone, $short with a short step")
        assertEquals("", found.joinToString("\n\n"))
    }

    private companion object {
        const val ROOK = "rook"
        const val WREN = "wren"
        const val KIT = "kit"

        /** A start's lead (ss1), as one phone's would be. */
        const val LEAD: Long = 300

        /** A deliberate hand-over's seq gap (5.2, SEQ_HANDOVER_GAP; tl2a puts it in Camp). */
        const val HAND_OVER_GAP: Long = 100

        /** The gate's search depth and random traces; TIMELINE_DEPTH=10 TIMELINE_TRACES=1000000 is the full run (17.4). */
        const val GATE_DEPTH = 7
        const val GATE_TRACES = 20_000
        const val TRACE_EVENTS = 30
        const val TAPS_MAX = 3
        const val FOUND_MAX = 3

        /** Time stops here, inside the log's minute (17.3) with a start's lead to spare, so a trace never outlives the log. */
        const val TIME_MAX: Long = 50_000

        /** The search walks the rooms this many events in on [SEARCH_THREADS] threads; its memo has 2^[MEMO_BITS] slots (256 MB). */
        const val SPLIT = 4
        const val SEARCH_THREADS = 8
        const val MEMO_BITS = 25

        /**
         * The search's default bounds besides its depth, per trace: taps in all, and how often time moves, the host sends,
         * fails a read, or flips its gate. A short step changes no position class (18.10: 0, under 3 s,
         * past 3 s, past the end), so only "three taps" and the random run take it; the random run keeps only [TAPS_MAX]
         * and [DOINGS_MAX].
         */
        const val SEARCH_TAPS = 2
        val SEARCH_MAX = mapOf(Doing.SEND to 2, Doing.SHORT to 0, Doing.LONG to 2, Doing.NEAR_END to 1, Doing.BOUNDARY to 1, Doing.HASH_FAILS to 1, Doing.HOST_ONLY to 1, Doing.LET_WREN to 1)

        val DOINGS_MAX = mapOf(
            Doing.PLAY_NOW to 1, Doing.PLAY_NEXT to 1, Doing.MOVE_NEXT to 1, Doing.REMOVE_HELD to 1, Doing.END_NOW to 1, Doing.HASH_FAILS to 2,
            Doing.HOST_ONLY to 2, Doing.LET_WREN to 2, Doing.HAND_OVER to 1,
        )

        val SONGS = listOf("Alder", "Birch", "Cedar", "Driftwood", "Ember").map { CardSong(it, "Juniper Vale", "Low Tide", 20_000) }
        val FERN = CardSong("Fern", "Rook Avery", "Low Tide", 20_000)
        val GORSE = CardSong("Gorse", "Rook Avery", "Low Tide", 20_000)

        val TEMPLATE = Message.CampState(id = "", at = 0, campId = "camp", seq = 0, serverMs = 0, positionMs = 0, playing = true, song = null, hash = null)

        val EVERYTHING = Profile("everything", emptySet(), setOf(ROOK, WREN, KIT), Kind.entries.toSet() - Kind.PLAY_NOW, Doing.entries.toSet(), resends = true, losses = true)
    }
}
