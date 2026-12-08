package app.lyrify.huddle

import app.lyrify.audio.READS_AHEAD_MS
import app.lyrify.huddle.Timeline.Command
import app.lyrify.huddle.Timeline.Entry
import app.lyrify.huddle.Timeline.Outcome
import app.lyrify.huddle.Timeline.Start
import app.lyrify.huddle.Timeline.Tapped
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ForkJoinPool
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import kotlin.random.Random

/**
 * The tap checker (design v11, 17.4, 18.6 and 18.16 item 6): the pure [Timeline] and a tiny room, its host and two members,
 * each phone holding the last state it took, its face (that state run forward, 17.1) and its last tap still unanswered
 * (18.2). The host's states reach each member in order with any delay, and may be lost; a member's taps reach its host in
 * order, and may come twice (a resend, rt1/fx1) or fall behind the next one (lost once and resent, 18.20 items 4 and 5). Time moves in classes, never milliseconds (C4): a short step inside
 * COALESCE_MS, a long one past the 3 s rule and any start, into a song's boundary window, and over a natural boundary. The
 * host may turn Wren's control on and off and switch between Everyone and Host only (18.11); a member may ask to skip, which
 * its host answers with a Skip when the ask arrives. Any phone may pause and play again on its own (18.14): that moves
 * nothing for any phone, and a member's PAUSE or PLAY CONTROL (an older KJB's) is a no-op, NOT_ALLOWED.
 *
 * The oracle is independent of the timeline (18.16 item 6): it never calls the timeline's fold and never reads its named
 * place, its `from` or its start counter. It keeps its own room ([Room]), changed by every event from the design's rules:
 * the songs, what sounds, a start stamped to come, the one held move, and the start numbers and the start each one was
 * walked from, counted here from the walks, the moves and the retargets. Every tap the host folds is judged on that room and
 * on the trace (C1): what its phone showed and had seen when it tapped, which of its taps was still unanswered, which moves
 * of other phones it could not have seen yet, whether its song is still there, whether the host's gate lets it in. Each
 * phone also has a solo player (P2): a plain list player fed only that phone's taps, from its face or from where its tap
 * before left it. The timeline's answer must be the oracle's (P1, P3-P5, P7); every tap either leaves the room on the song
 * the solo player is on, or has the true reason it does not (P2, C2); a no-op or a drop changes no send at any time; after
 * every event the timeline names what the oracle's room names, walked from the same start, with the same songs; and a phone
 * holding the host's last send, the room changed since only by the clock, shows the start the oracle's room sounds (P6).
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
    private enum class Doing { PLAY_NOW, PLAY_NEXT, PLAY_NEXT_READ, MOVE_NEXT, REMOVE_HELD, END_NOW, SHUFFLE, UNSHUFFLE, HASH_READY, HASH_FAILS, PLAYING_FAILS, HOST_ONLY, LET_WREN, SEND, HAND_OVER, SHORT, LONG, NEAR_END, BOUNDARY }

    private sealed interface Event {
        data class Tap(val phone: String, val kind: Kind) : Event

        /** A state from [from] reaches [to], or is [lost] on the way. */
        data class Deliver(val from: String, val to: String, val lost: Boolean = false) : Event

        /**
         * [phone]'s next tap reaches its host; [again] its resend comes once more later; [forwarded] one sent to a host that left reaches the new host (16.1,
         * Rebuild); [late] it reaches no one yet and falls behind the tap after it: lost once and resent, or overtaken (18.20 items 4 and 5).
         */
        data class Post(val phone: String, val again: Boolean = false, val forwarded: Boolean = false, val late: Boolean = false) : Event

        data class Host(val doing: Doing) : Event
    }

    /** What a phone's screen shows (17.1): [start] at [positionMs]. */
    private data class Face(val start: Start, val positionMs: Long)

    /** A phone: the last state it took ([got]) from [host] as the wire gave it ([wired]), its taps so far ([count]), its last tap unanswered ([waiting]), and whether it left ([out]). */
    private data class Phone(val got: Message.CampState? = null, val host: String = ROOK, val count: Long = 0, val waiting: Long? = null, val out: Boolean = false)

    /** A member's tap on its way to [to], its host when it tapped, as its phone posts it ([signal]); [again] once its resend is the one left to come. */
    private data class Post(val to: String, val signal: Message.CampSignal, val by: Tapped, val again: Boolean = false)

    /**
     * What the trace says of one tap (C1): its [kind], what its phone showed ([face]) and the seq it had [seen] when it
     * tapped [at], its tap still unanswered then ([a]), [x], a SEEK's drag or a PICK's or REMOVE's entry, and what its screen guesses after it ([guess]). Once its host folds
     * it ([epoch]): the [outcome] the promises call for, the [base] it is judged from, its [target], whether it is a user
     * [move], its fold [order], the first send that showed it ([shownAt]), the song its phone's solo player is on after
     * it ([soloId] at [soloMs], P2), and for a STALE or ALREADY_THERE tap the song it was heading to at its fold ([toward],
     * which a retarget it rides leaves as it was, 18.26 item 2).
     */
    private data class Truth(
        val kind: Kind,
        val face: Face?,
        val seen: Long,
        val a: Long?,
        val x: Long,
        val at: Long,
        val guess: Face?,
        val outcome: Outcome? = null,
        val base: Start? = null,
        val baseMs: Long = 0,
        val target: Start? = null,
        val targetMs: Long = 0,
        val move: Boolean = false,
        val order: Int = 0,
        val shownAt: Long? = null,
        val epoch: String? = null,
        val soloId: Long? = null,
        val soloMs: Long = 0,
        val toward: Long? = null,
    )

    /**
     * A song of the oracle's room: [id], [title], [ms] long, its [hash] once read, added [by] a phone or none and whether it is their [favourite], [next]
     * while it is a Play next song, [gone] while removed but still sounding.
     */
    private data class Song(val id: Long, val title: String, val ms: Long, val hash: String?, val by: String? = null, val favourite: Boolean = false, val next: Boolean = false, val gone: Boolean = false) {
        val read: Boolean get() = hash != null

        /** [x] on this song's bar, which ends 1 ms before the song does; a song of unknown length has no end (section 3, as the core's `Entry.bar`). */
        fun bar(x: Long): Long = if (ms > 0) x.coerceIn(0, ms - 1) else x.coerceAtLeast(0)
    }

    /**
     * A place in the oracle's room: [start] at [positionMs] from the server's time [atMs] on, walked to from [from] (null for a stamped one), [fromOut] from
     * the start the room ran out on, by an add (18.23 item 4).
     */
    private data class Spot(val start: Start, val positionMs: Long, val atMs: Long, val from: Start? = null, val fromOut: Boolean = false)

    /**
     * The oracle's own room (18.16 item 6), changed by the events alone and never read from the timeline: its [songs] in
     * play order, the place sounding ([on], pinned at its end once [out]), a start stamped to come ([waiting]), the one held
     * move ([held]), the last start number given ([starts]), the next new song's id ([nextId]) and, shuffled, the order before ([unshuffled]).
     */
    private data class Room(val songs: List<Song>, val on: Spot?, val waiting: Spot? = null, val held: Spot? = null, val out: Boolean = false, val starts: Long, val nextId: Long, val unshuffled: List<Long>? = null) {
        /** What the room names (17.3): the held move, else the start stamped, else the place sounding. */
        val named: Spot? get() = held ?: waiting ?: on

        /** What a send names (section 6): the start stamped, else the place sounding; a hold is never on the wire. */
        val sent: Spot? get() = waiting ?: on

        fun song(id: Long?): Song? = songs.firstOrNull { it.id == id }

        fun live(id: Long?): Song? = song(id)?.takeUnless { it.gone }

        /** Where a phone hears the room at [t]: the start sent, never past its song's end (a boundary wait), a removed song no move runs behind at its end (14.3, 15.3). */
        fun heard(t: Long): Face? = sent?.let { spot -> song(spot.start.entryId)!!.let { song -> Face(spot.start, if (song.gone && held == null) song.ms else if (song.ms > 0) ms(spot, t).coerceAtMost(song.ms) else ms(spot, t)) } }

        /** The move waiting on song [id]: held, or a start stamped to it, never a seek of the song sounding. */
        fun waitingOn(id: Long): Spot? = held?.takeIf { it.start.entryId == id } ?: waiting?.takeIf { it.start.entryId == id && it.start != on?.start }

        fun after(id: Long): Song? = songs.dropWhile { it.id != id }.drop(1).firstOrNull { !it.gone }

        /** Where [spot] is at [t]: the place sounding runs on, past its end too; any other stands. */
        fun ms(spot: Spot, t: Long): Long = if (spot == on && !out) spot.positionMs + (t - spot.atMs).coerceAtLeast(0) else spot.positionMs

        /**
         * The room at [t] (17.1, section 4): a stamped start begun once its time came, then the song after each one that ends,
         * one start more each, walked from it; never into a song not read yet (the boundary wait) nor off a removed one or one
         * of unknown length, which plays on (18.22 item 7); past the last song, run out. A removed song leaves once nothing sounds it.
         */
        fun at(t: Long): Room {
            if (out) return this
            var room = waiting?.takeIf { t >= it.atMs }?.let { copy(on = it, waiting = null) } ?: this
            while (room.waiting == null) {
                val on = room.on ?: break
                val song = room.song(on.start.entryId) ?: break
                val ends = on.atMs + song.ms - on.positionMs
                if (song.ms <= 0 || t < ends || song.gone) break
                val next = room.after(song.id)
                if (next == null) room = room.copy(on = on.copy(positionMs = song.ms, atMs = ends), out = true)
                if (next == null || !next.read) break
                room = room.copy(on = Spot(Start(next.id, on.start.n + 1), 0, ends, from = on.start), starts = maxOf(room.starts, on.start.n + 1))
            }
            return room.copy(songs = room.songs.filter { !it.gone || it.id == room.on?.start?.entryId })
        }

        /**
         * The room once a change is done at [t] (section 4, 13.1, 14.3), [before] the change: a held move whose song is read
         * begins, stamped for [stamp]. With no start stamped, a removed song no move is held behind, or a song that has ended,
         * goes on to the song after it, stamped, walked from it; a removed one with none after it runs out. A change to the
         * song after the one sounding inside the last max(lead + COALESCE_MS, READS_AHEAD_MS) before its end makes that end
         * a stamped start, walked from it.
         */
        fun settled(before: Room, t: Long, stamp: Long): Room {
            held?.takeIf { song(it.start.entryId)?.read == true }?.let { return copy(held = null, waiting = it.copy(atMs = stamp), out = false).settled(before, t, stamp) }
            val on = on
            val song = song(on?.start?.entryId)
            if (on == null || song == null || waiting != null || out) return at(t)
            val next = after(song.id)
            if (if (song.gone) held == null else song.ms in 1..ms(on, t)) {
                if (next?.read == true) return copy(waiting = Spot(Start(next.id, starts + 1), 0, stamp, from = on.start), starts = starts + 1).settled(before, t, stamp)
                if (next == null && song.gone) return copy(on = on.copy(positionMs = song.ms, atMs = t), out = true)
            }
            val ends = on.atMs + song.ms - on.positionMs
            val was = before.after(song.id)
            val window = ends - maxOf(LEAD + Camp.COALESCE_MS, READS_AHEAD_MS) until ends
            if (!song.gone && before.on?.start?.entryId == song.id && t in window && next?.read == true && (was?.id != next.id || !was.read)) {
                return copy(waiting = Spot(Start(next.id, starts + 1), 0, maxOf(stamp, ends), from = on.start), starts = starts + 1)
            }
            return at(t)
        }

        /** [id] removed: the song sounding stays, removed, till the room moves on from it (section 3). */
        fun without(id: Long): Room = if (id == on?.start?.entryId) copy(songs = songs.map { if (it.id == id) it.copy(gone = true) else it }) else copy(songs = songs.filterNot { it.id == id })

        /** A new song [card], read with [hash] or not yet, added [by] a phone, a [favourite] of theirs or not, with Play next: after the song named and the Play next songs after it (section 3); run out, still silent. */
        fun added(card: CardSong, hash: String?, by: String, favourite: Boolean = false): Room {
            val cursor = songs.indexOfFirst { it.id == named?.start?.entryId }
            val at = cursor + 1 + songs.drop(cursor + 1).takeWhile { it.next }.size
            return copy(songs = songs.take(at) + Song(nextId, card.title, card.durationMs, hash, by, favourite, next = true) + songs.drop(at), nextId = nextId + 1)
        }

        /** The songs after the one named shuffled by [seed] (Kotlin's seeded shuffle; unlike Queues.toggleShuffle, the songs before it stay), Play next ones first and in order; run out, none (section 3). */
        fun shuffled(seed: Long): Room {
            if (out) return this
            val cursor = songs.indexOfFirst { it.id == named?.start?.entryId }
            val (next, rest) = songs.drop(cursor + 1).partition { it.next }
            return copy(songs = songs.take(cursor + 1) + next + rest.shuffled(Random(seed)), unshuffled = unshuffled ?: songs.map { it.id })
        }

        /** The order before the shuffle back for the songs still in it; Play next songs added since right after the one named, others at the end; run out, none (section 3). */
        fun restored(): Room {
            val order = unshuffled?.takeUnless { out } ?: return this
            val since = songs.filterNot { it.id in order }
            val kept = order.mapNotNull { song(it) } + since.filterNot { it.next }
            val cursor = kept.indexOfFirst { it.id == named?.start?.entryId }
            return copy(songs = kept.take(cursor + 1) + since.filter { it.next } + kept.drop(cursor + 1), unshuffled = null)
        }
    }

    /**
     * The room: its server time [now], its [host], that host's [timeline] and its own seq ([seq], counted here), the
     * oracle's [room] and that room when the host last sent ([sentRoom]), each phone, what is on its way, every tap's truth,
     * and the host's gate ([control], the members it lets control).
     */
    private data class World(
        val now: Long,
        val host: String,
        val timeline: Timeline,
        val room: Room,
        val phones: Map<String, Phone>,
        val down: Map<Pair<String, String>, List<Timeline.Sent>> = emptyMap(),
        val up: Map<String, List<Post>> = emptyMap(),
        val truths: Map<Tapped, Truth> = emptyMap(),
        val seq: Long = 0,
        val sentRoom: Room? = null,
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
        val playing: Int = 0,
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
        is Event.Post -> if (event.late) copy(up = up + (event.phone to up.getValue(event.phone).let { listOf(it[1], it[0]) + it.drop(2) })) else posted(event.phone, event.again, event.forwarded)
        is Event.Host -> did(event.doing).let { it.copy(used = it.used + (event.doing to (it.used[event.doing] ?: 0) + 1)) }
    }.checked(this)

    /** [doing]: the timeline's command and, beside it, the oracle's own change of its room. */
    private fun World.did(doing: Doing): World = when (doing) {
        Doing.PLAY_NOW -> tapped(host, Kind.PLAY_NOW, room.nextId)
        Doing.REMOVE_HELD -> tapped(host, Kind.REMOVE, room.at(now).held!!.start.entryId)
        // From run out with nothing held the room plays on from the song added (section 3): unread, held as any cold start (18.19 item 4); read, walked to from
        // the song that ended, a walk from run out (18.23 item 4). The read one is Heath, 2 s, so 4 s pass it to its end and the room walks on (18.25 item 1);
        // it is the host's favourite, the one favourite every card check sees (18.26 item 1).
        Doing.PLAY_NEXT, Doing.PLAY_NEXT_READ -> (if (doing == Doing.PLAY_NEXT_READ) HEATH else GORSE).let { card ->
            val read = card == HEATH
            val hash = if (read) "h-h${room.nextId}" else null
            changed(Command.Add(listOf(Entry(0, card, hash, by = host, favourite = read)), next = true)) {
                val added = copy(room = room.added(card, hash, host, favourite = read))
                when {
                    !room.out || room.held != null -> added
                    read -> added.copy(room = added.room.copy(waiting = Spot(Start(room.nextId, room.starts + 1), 0, now + Camp.COALESCE_MS + LEAD, from = room.on!!.start, fromOut = true), out = false, starts = room.starts + 1))
                    else -> added.movedTo(room.nextId, 0)
                }
            }
        }
        Doing.MOVE_NEXT -> nextAfterCursor()!!.let { id ->
            changed(Command.Move(id, null)) {
                // Only a song still to come after the one named moves (section 3).
                val song = room.live(id)!!
                if (room.songs.indexOf(song) <= room.songs.indexOfFirst { it.id == room.named?.start?.entryId }) this else copy(room = room.copy(songs = room.songs - song + song))
            }
        }
        Doing.END_NOW -> room.at(now).on!!.start.entryId.let { id ->
            changed(Command.Length(id, 1)) {
                // A length at or below the live place ends the song now; a later one is taken only before its last BOUNDARY_MS (section 7).
                val on = room.on!!
                val longer = room.copy(songs = room.songs.map { if (it.id == id) it.copy(ms = 1) else it })
                val live = room.ms(on, now)
                copy(room = if (live >= 1) longer.copy(on = on.copy(positionMs = 1, atMs = now)) else if (live < room.song(id)!!.ms - CampFollower.BOUNDARY_MS) longer else room)
            }
        }
        Doing.SHUFFLE -> changed(Command.Shuffle(now)) { copy(room = room.shuffled(now)) }
        Doing.UNSHUFFLE -> changed(Command.Unshuffle) { copy(room = room.restored()) }
        Doing.HASH_READY -> unhashed()!!.let { id ->
            changed(Command.Hashed(id, "h-$id")) {
                // A held move whose song is read begins (section 4).
                val read = copy(room = room.copy(songs = room.songs.map { if (it.id == id) it.copy(hash = "h-$id") else it }))
                room.held?.takeIf { it.start.entryId == id }?.let { read.copy(truths = fated(it.start, Outcome.APPLIED, null)) } ?: read
            }
        }
        Doing.HASH_FAILS, Doing.PLAYING_FAILS -> failing(doing)!!.let { id ->
            changed(Command.Unreadable(id)) {
                // A move waiting on a song that cannot be read moves on to the song after it (18.9); the song sounding ends now as a remove of it does (section 4, 18.20 item 6); the song leaves.
                room.waitingOn(id)?.let { waited -> retargeted(waited, Outcome.READ_FAILED).let { it.copy(room = it.room.without(id)) } }
                    ?: cutOff(room.song(id)!!) ?: copy(room = room.copy(waiting = room.waiting?.takeUnless { it.start.entryId == id }).without(id))
            }
        }
        Doing.HOST_ONLY -> copy(control = if (control == CampControl.EVERYONE) CampControl.HOST else CampControl.EVERYONE)
        Doing.LET_WREN -> copy(controls = if (WREN in controls) controls - WREN else controls + WREN)
        Doing.SEND -> sent()
        Doing.HAND_OVER -> handedOver()
        Doing.SHORT -> copy(now = now + 100)
        Doing.LONG -> copy(now = now + 4_000)
        Doing.NEAR_END -> copy(now = endsAt()!! - 500)
        Doing.BOUNDARY -> copy(now = endsAt()!! + 100)
    }

    /** The host's [command] that is no tap, folded by the timeline, and [oracle], the same change in the oracle's own room (with the fates of the moves it touches), then settled. */
    private fun World.changed(command: Command, oracle: World.() -> World): World {
        val before = copy(room = room.at(now))
        val after = before.oracle()
        return after.copy(timeline = timeline.apply(command, now, LEAD), room = after.room.settled(before.room, now, now + Camp.COALESCE_MS + LEAD))
    }

    /**
     * A tap by [name] ([kind], on entry [id] for a PICK or REMOVE) showing [face]: the host folds its own at once, a member's
     * goes to its host. A member's ask to skip goes the same way but is no tap: nothing waits on it (18.11).
     */
    private fun World.tapped(name: String, kind: Kind, id: Long?, face: Face? = if (kind == Kind.SKIP && name != host) phones.getValue(name).face(now) else shows(name)): World {
        // The host's pause or play never leaves its phone: no tap, nothing to fold (18.14).
        if (kind.own && name == host) return this
        val phone = phones.getValue(name)
        val t = phone.count + 1
        val by = Tapped(name, t)
        val seen = phone.got?.seq ?: 0
        val a = unanswered(name)
        val x = when (kind) {
            Kind.SEEK -> if ((face?.positionMs ?: 0) > 3_000) 1_000L else 5_000L
            Kind.NEXT, Kind.PREVIOUS, Kind.SKIP, Kind.PAUSE, Kind.PLAY -> 0L
            else -> id!!
        }
        val command = when (kind) {
            Kind.NEXT -> Command.Tap(by, a, CampAction.NEXT, seen, face?.start, face?.positionMs ?: 0)
            Kind.PREVIOUS -> Command.Tap(by, a, CampAction.PREVIOUS, seen, face?.start, face?.positionMs ?: 0)
            Kind.SEEK -> Command.Tap(by, a, CampAction.SEEK, seen, face?.start, x)
            Kind.PICK -> Command.Pick(by, a, x, PICK_MS)
            Kind.REMOVE -> Command.Remove(by, a, x, face?.start)
            Kind.PLAY_NOW -> Command.PlayNow(by, a, listOf(Entry(0, FERN, by = name)))
            Kind.SKIP -> Command.Skip(by, a.takeIf { name == host }, face!!.start)
            Kind.PAUSE -> Command.Tap(by, a, CampAction.PAUSE, seen, face?.start, face?.positionMs ?: 0)
            Kind.PLAY -> Command.Tap(by, a, CampAction.PLAY, seen, face?.start, face?.positionMs ?: 0)
        }
        // A member's ask is no tap and waits on nothing; the host's Skip is a host tap with its `t` and `a` (18.11, 18.19 item 2). The host's `a` is never kept on its phone ([unanswered]).
        val asks = kind == Kind.SKIP && name != host
        // What its screen shows after it, as a phone alone guesses (18.21 item 6): a scrub at its drag, a Next or Previous on the song a plain list player goes to, a pick
        // on its song at its place, a remove of the song shown on the song after it; a guessed start has no number of its own (18.5), here 0.
        val guess = when (kind) {
            Kind.SEEK -> face?.copy(positionMs = x)
            Kind.NEXT, Kind.PREVIOUS -> room.live(face?.start?.entryId)?.let { solo(room.songs, kind == Kind.NEXT, it, face!!.positionMs) }?.let { Face(Start(it.id, 0), 0) } ?: face
            Kind.PICK -> room.live(x)?.let { Face(Start(it.id, 0), it.bar(PICK_MS)) } ?: face
            Kind.REMOVE -> if (x == face?.start?.entryId) room.after(x)?.let { Face(Start(it.id, 0), 0) } else face
            else -> face
        }
        val made = copy(phones = phones + (name to phone.copy(count = t, waiting = if (asks || name == host) phone.waiting else t)), truths = truths + (by to Truth(kind, face, seen, a.takeUnless { asks }, x, now, guess)))
        if (name == host) return made.folded(command, by)
        // A member's tap as its phone posts it (step 1's wire): a CONTROL, PICK or REMOVE with its `t`, `a` and face, or an ask to skip.
        val signal = when (command) {
            is Command.Tap -> Message.CampSignal("p$t", 0, CAMP, CampSignalType.CONTROL, action = command.action, positionMs = command.positionMs, seq = seen, t = t, a = a, face = command.c)
            is Command.Pick -> Message.CampSignal("p$t", 0, CAMP, CampSignalType.PICK, hash = phone.got?.next?.lastOrNull { it.id == x }?.hash, nth = 0, t = t, a = a, entry = x)
            is Command.Remove -> Message.CampSignal("p$t", 0, CAMP, CampSignalType.REMOVE, t = t, a = a, face = command.c, entry = x)
            else -> Message.CampSignal("p$t", 0, CAMP, CampSignalType.ASK_SKIP, seq = seen)
        }
        return made.copy(up = up + (name to up[name].orEmpty() + Post(phone.host, signal, by)))
    }

    /**
     * [name]'s tap still unanswered: a member's last tap till a send answers it; the host's own latest while its `k` is HELD, which a read, a replace or a
     * retarget ends as surely as a fold (18.19 item 2, 18.20 item 7).
     */
    private fun World.unanswered(name: String): Long? = if (name == host) answers()[name]?.takeIf { it.outcome == Outcome.HELD }?.t else phones.getValue(name).waiting

    /** [name]'s first tap on its way reaches its host; one it sent to a host that left is lost, or [forwarded] to the new host. */
    private fun World.posted(name: String, again: Boolean, forwarded: Boolean): World {
        val queue = up.getValue(name)
        val post = queue.first()
        val rest = if (again && !post.again) listOf(post.copy(again = true)) + queue.drop(1) else queue.drop(1)
        val world = copy(up = up + (name to rest))
        if (post.to != host && !forwarded) return world
        // The host reads the post as the wire gave it, as Camp's hostHeard does.
        val signal = wired(post.signal)
        val by = Tapped(name, signal.t ?: 0)
        return when (signal.type) {
            // The host answers an ask to skip with a Skip of its own from the start the member showed (18.11).
            CampSignalType.ASK_SKIP -> world.tapped(host, Kind.SKIP, null, truths.getValue(post.by).face)
            // The wire carries no pick place: a pick here starts its song at PICK_MS, as before.
            CampSignalType.PICK -> world.folded(Command.Pick(by, signal.a, signal.entry ?: 0, PICK_MS), post.by)
            CampSignalType.REMOVE -> world.folded(Command.Remove(by, signal.a, signal.entry ?: 0, signal.face), post.by)
            else -> world.folded(Command.Tap(by, signal.a, signal.action!!, signal.seq ?: 0, signal.face, signal.positionMs ?: 0), post.by)
        }
    }

    /**
     * The host folds tap [by], a control or pick judged by its gate now (18.11). The oracle judges it on its own room
     * ([judged]); the timeline's answer must be the oracle's (C1), and the room the solo player's unless the true reason
     * says otherwise (P2, C2).
     */
    private fun World.folded(command: Command, by: Tapped): World {
        val truth = truths.getValue(by)
        val gated = when (command) {
            is Command.Tap -> command.copy(allowed = lets(by.phone))
            is Command.Pick -> command.copy(allowed = lets(by.phone))
            is Command.Remove -> command.copy(allowed = lets(by.phone))
            else -> command
        }
        val tl = timeline.apply(gated, now, LEAD)
        if (truth.epoch == host && truth.outcome != null) {
            // A resend of a tap already folded: answered as before, never applied twice (18.2).
            if (tl.rev != timeline.rev || tl.taps.count { it.by == by } != 1) broken("P1", "${say(by)} came again and was applied twice")
            return copy(timeline = tl)
        }
        // One that came in after a later tap of its phone's, at or below that phone's `k` and never in the log, is dropped with no new record (18.20 item 5).
        if (truths.any { (key, other) -> key.phone == by.phone && key.t > by.t && other.epoch == host && other.outcome != null }) {
            if (tl !== timeline) broken("18.20", "${say(by)} came in after a later tap of its phone's and was folded")
            return this
        }
        val before = room.at(now)
        val judged = copy(room = before).judged(truth, by)
        val expected = judged.truths.getValue(by)
        val record = tl.taps.lastOrNull { it.by == by } ?: broken("P7", "${say(by)} left no answer: a tap silently lost")
        // A tap chained on one of its phone's that did nothing is never dropped as CHAIN while the room still names that tap's base, or that phone's own move,
        // where its face shows (18.19 item 1, 18.20 item 1), nor one chained on a tap never folded here (a lost post, a hand-over) while that phone's own move is
        // named (18.20 item 4); one chained on a tap dropped is (18.2).
        val earlier = truth.a?.let { truths[Tapped(by.phone, it)] }
        val missing = earlier != null && (earlier.outcome == null || earlier.epoch != host)
        val noOp = earlier?.takeIf { it.epoch == host && it.outcome?.let { outcome -> outcome.noOp && outcome != Outcome.DUPLICATE } == true }
        if (record.outcome == Outcome.CHAIN && (noOp != null || missing) && (noOp?.base?.let { it == before.named?.start } == true || copy(room = before).own(by.phone, truth.seen) != null)) {
            broken("P2", "${say(by)} was CHAIN while the room names where ${by.phone.cap()}'s face shows")
        }
        if (record.outcome != expected.outcome) broken(promiseOf(expected.outcome!!), "${say(by)} was ${record.outcome}, the trace says ${expected.outcome}")
        // Based where the trace resolves it, a refused tap too (18.21 item 1), so a tap chained on it goes on from the right place.
        if (record.base != expected.base || record.baseMs != expected.baseMs) {
            broken(promiseOf(expected.outcome), "${say(by)} was based on ${title(record.base?.entryId)}#${record.base?.n} at ${record.baseMs} ms, the trace says ${title(expected.base?.entryId)}#${expected.base?.n} at ${expected.baseMs} ms")
        }
        // A move goes where a phone alone goes (P2).
        if (expected.move && (expected.outcome == Outcome.HELD || expected.outcome == Outcome.APPLIED) && record.target != expected.target) {
            broken("P2", "${say(by)} moved the room to ${title(record.target?.entryId)}#${record.target?.n}, the oracle's room to ${title(expected.target?.entryId)}#${expected.target?.n}")
        }
        // Every field a tap chained on it reads: its target and place, whether it is a move, and where a STALE or ALREADY_THERE move was heading (18.22 item 4);
        // a scrub heads nowhere, as a tap chained on one never goes on from where the room walked (17.3, 18.18 item 5).
        if (record.target != expected.target || record.targetMs != expected.targetMs || record.move != expected.move) {
            broken(promiseOf(expected.outcome), "${say(by)} went to ${title(record.target?.entryId)}#${record.target?.n} at ${record.targetMs} ms (move ${record.move}), the trace says ${title(expected.target?.entryId)}#${expected.target?.n} at ${expected.targetMs} ms (move ${expected.move})")
        }
        if ((expected.outcome == Outcome.STALE || expected.outcome == Outcome.ALREADY_THERE) && truth.kind != Kind.SEEK && record.toward != expected.toward) {
            broken(promiseOf(expected.outcome), "${say(by)} was heading to ${title(record.toward)}, a phone alone to ${title(expected.toward)}")
        }
        val moved = expected.outcome == Outcome.HELD || expected.outcome == Outcome.APPLIED
        // A no-op or a drop changes nothing in the room (P7, 18.11, 18.14).
        if (!moved && !timeline.sameAs(tl, now)) broken(promiseOf(expected.outcome), "${say(by)} was ${record.outcome} yet moved the room")
        val named = tl.rebased(now).let { it.named?.entryId to it.namedMs(now) }
        if (moved && truth.kind == Kind.SEEK && named.second != expected.targetMs) broken("P3", "${say(by)} did not land at ${expected.targetMs} ms")
        // A scrub moves only the song whose bar was dragged (P3, 18.22 item 1).
        if (moved && truth.kind == Kind.SEEK && named.first != truth.face?.start?.entryId) broken("P3", "${say(by)} moved ${title(named.first)}, not the song dragged")
        // P2 on every tap: one that moved the room or found it already there leaves it on the song the phone's solo player is on; any other has its true reason, checked above.
        if ((moved && (expected.move || truth.kind == Kind.SEEK) || expected.outcome == Outcome.ALREADY_THERE) && named.first != expected.soloId) {
            broken("P2", "${say(by)} left the room on ${title(named.first)}, a phone alone is on ${title(expected.soloId)}")
        }
        return judged.copy(timeline = tl, room = judged.room.settled(before, now, now + Camp.COALESCE_MS + LEAD))
    }

    /**
     * Whether [after] tells every phone what this timeline does, at [now] and every time on: the same mode, place, start
     * waiting, hold, songs and start count (all a send is made of, `k` aside), and so the same send now, 450 ms,
     * 20 s and 60 s on.
     */
    private fun Timeline.sameAs(after: Timeline, now: Long): Boolean =
        rebased(now).let { listOf(it.mode, it.current, it.pending, it.held, it.entries, it.starts) } == after.rebased(now).let { listOf(it.mode, it.current, it.pending, it.held, it.entries, it.starts) } &&
            listOf(now, now + 450, now + 20_000, now + 60_000).all { at(it, TEMPLATE).copy(k = emptyMap()) == after.at(it, TEMPLATE).copy(k = emptyMap()) }

    /**
     * The oracle's answer to [truth] (tap [by]) as its host folds it, judged on the oracle's own room (rebased to now) and the
     * trace, never on the timeline (C1, 18.16): its outcome with the true reason, its base and target (a new start numbered
     * here), every other tap's fate, the oracle's room after it, and where its phone's solo player then stands (P2).
     */
    private fun World.judged(truth: Truth, by: Tapped): World {
        val named = room.named
        val namedMs = named?.let { room.ms(it, now) } ?: 0
        val earlier = truth.a?.let { truths[Tapped(by.phone, it)] }
        // After a tap of its own that did nothing, or one this host has no record of (a lost post, a hand-over), what its face shows: that tap's base at its
        // place while the room still names it (18.20 item 1), else this phone's own move the room names, at its target (18.19 items 1 and 6, 18.20 item 4).
        val missing = earlier?.outcome == null || earlier.epoch != host
        val stood = earlier?.takeIf { missing || it.outcome!!.noOp && it.outcome != Outcome.DUPLICATE }?.let { noOp ->
            noOp.base?.takeIf { !missing && it == named?.start }?.let { it to noOp.baseMs } ?: own(by.phone, truth.seen)?.let { it.target!! to it.targetMs }
        }
        // P2's solo player, a plain list player fed this phone's taps only: on from where its tap before left it while that one was unanswered (where its face shows
        // after one that did nothing, as a phone alone stays where it was), at its face's place when its face shows that song (18.21 items 2 and 6), else from its face.
        val solo = if (truth.a != null) {
            (stood?.let { it.first.entryId to it.second } ?: earlier?.soloId?.let { it to earlier.soloMs })?.let { (id, ms) -> id to (truth.face?.takeIf { it.start.entryId == id }?.positionMs ?: ms) }
        } else {
            truth.face?.let { it.start.entryId to it.positionMs }
        }
        val soloSong = room.live(solo?.first)
        val (soloId, soloMs) = when (truth.kind) {
            // Run out on a song removed, a phone alone goes on from the last song still in its list, at its end (17.3 nit 12, 18.21 item 4).
            Kind.NEXT, Kind.PREVIOUS -> (soloSong?.let { it to solo!!.second } ?: room.songs.lastOrNull { !it.gone }?.takeIf { room.out && solo?.first == named?.start?.entryId }?.let { it to it.ms })
                ?.let { (song, at) ->
                    // From the song the room ran out on, the one song on is the walk an add started (18.23 item 4).
                    named?.takeIf { it.fromOut && it.from?.entryId == song.id && truth.kind == Kind.NEXT }?.let { room.live(it.start.entryId) } ?: solo(room.songs, truth.kind == Kind.NEXT, song, at)
                }?.id to 0L
            Kind.SKIP -> room.live(truth.face?.start?.entryId)?.let { solo(room.songs, true, it, 0) }?.id to 0L
            // Dragged on the song's bar, which ends 1 ms before the song does (section 3).
            Kind.SEEK -> soloSong?.id to (soloSong?.bar(truth.x) ?: 0)
            Kind.PICK -> truth.x to (room.live(truth.x)?.bar(PICK_MS) ?: 0)
            Kind.PLAY_NOW -> truth.x to 0L
            Kind.REMOVE, Kind.PAUSE, Kind.PLAY -> null to 0L
        }

        fun World.judgedAs(outcome: Outcome, base: Start?, baseMs: Long, target: Start? = null, targetMs: Long = 0, move: Boolean = false): World {
            // The solo player stands where the tap went (moved, already there, or would have, stale), on the winner's target after a duplicate (P1), else nowhere.
            // A remove is no tap from a face: the solo player goes on from the room's answer to it, the start it moved to or the one named at its fold (18.5).
            val stands = when {
                outcome == Outcome.DUPLICATE -> target?.entryId to targetMs
                truth.kind == Kind.REMOVE && (outcome == Outcome.APPLIED || outcome == Outcome.HELD) -> (target ?: base)?.entryId to if (target != null) 0L else baseMs
                outcome == Outcome.HELD || outcome == Outcome.APPLIED || outcome == Outcome.ALREADY_THERE || outcome == Outcome.STALE -> soloId to soloMs
                else -> null to 0L
            }
            // Folded again by a new host (a resend after a hand-over), it is that host's own record, which none of its sends has shown yet.
            val judged = truth.copy(outcome = outcome, base = base, baseMs = baseMs, target = target, targetMs = targetMs, move = move, shownAt = null, soloId = stands.first, soloMs = stands.second,
                toward = stands.first.takeIf { outcome == Outcome.STALE || outcome == Outcome.ALREADY_THERE }, epoch = host, order = folds)
            return copy(truths = truths + (by to judged), folds = folds + 1)
        }

        // A pick or a remove the host's gate does not let in now changes nothing (18.11, 18.20 items 3 and 8), based on the start named at the fold (18.5).
        if ((truth.kind == Kind.PICK || truth.kind == Kind.REMOVE) && !lets(by.phone)) return judgedAs(Outcome.NOT_ALLOWED, named?.start, namedMs)
        when (truth.kind) {
            Kind.SKIP -> {
                // The host's Skip: a duplicate of another phone's move from the start asked about not shown yet (18.18 item 4); else
                // its own Next from that start, from its beginning, while the room still sends it; else STALE (18.11, 18.16, 18.17).
                val asked = truth.face!!.start
                winner(by, asked, seq)?.let { return judgedAs(Outcome.DUPLICATE, asked, 0, it.target, it.targetMs) }
                if (room.sent?.start != asked) return judgedAs(Outcome.STALE, asked, 0)
                // Its own Next from the asked start, never from its `a` (18.17).
                val next = judged(truth.copy(kind = Kind.NEXT, face = Face(asked, 0), seen = seq, a = null), by)
                return next.copy(truths = next.truths + (by to next.truths.getValue(by).copy(kind = Kind.SKIP, a = truth.a)))
            }
            // A pick, a playNow and a remove are based on the start the room names at the fold, never duplicates (18.5).
            Kind.PICK -> {
                val song = room.live(truth.x) ?: return judgedAs(Outcome.GONE, named?.start, namedMs)
                val target = Start(song.id, room.starts + 1)
                // On the song's bar by the length known at the fold (18.20 item 9).
                val x = song.bar(PICK_MS)
                return movedTo(song.id, x).judgedAs(if (song.read) Outcome.APPLIED else Outcome.HELD, named?.start, namedMs, target, x, move = true)
            }
            Kind.PLAY_NOW -> {
                val target = Start(truth.x, room.starts + 1)
                return copy(room = room.added(FERN, null, by.phone)).movedTo(truth.x, 0).judgedAs(Outcome.HELD, named?.start, namedMs, target, move = true)
            }
            Kind.REMOVE -> {
                val song = room.live(truth.x) ?: return judgedAs(Outcome.GONE, named?.start, namedMs)
                // The song a move waits on: the move goes on to the song after it (13.1, 18.9).
                val waited = room.waitingOn(song.id)
                if (waited != null) {
                    val moved = retargeted(waited, Outcome.LAST).let { it.copy(room = it.room.without(song.id)) }
                    // A move waiting (the held one, a tap's start, or a stamped walk with no move held, removed from a face showing its song) sent on to a new
                    // start: the remove is a move there, a tap chained on it based there (18.19 item 3, 18.23 item 3, 18.24 item 1). One that ended the move,
                    // a walk sent on behind a held move, or one removed from a face showing another song, is no move.
                    val move = waited == room.held || room.held == null && truth.face?.start?.entryId == song.id || truths.values.any { it.epoch == host && it.move && it.target == waited.start }
                    val landed = listOfNotNull(moved.room.held, moved.room.waiting).firstOrNull { move && moved.room.starts > room.starts && it.start.n == moved.room.starts }
                    return landed?.let { moved.judgedAs(if (it == moved.room.held) Outcome.HELD else Outcome.APPLIED, named?.start, namedMs, it.start, move = true) } ?: moved.judgedAs(Outcome.APPLIED, named?.start, namedMs)
                }
                // The song sounding removed is a user move (section 3, 17.3); any other song, or the song sounding behind a move, goes with a seek of it waiting (14.3).
                val cut = cutOff(song) ?: return copy(room = room.copy(waiting = room.waiting?.takeUnless { it.start.entryId == song.id }).without(song.id)).judgedAs(Outcome.APPLIED, named?.start, namedMs)
                val next = room.after(song.id)
                return cut.judgedAs(if (next?.read == false) Outcome.HELD else Outcome.APPLIED, named?.start, namedMs, next?.let { Start(it.id, room.starts + 1) }, move = true)
            }
            else -> Unit
        }
        // A tap made before its phone saw the one before it answered goes on from that one's fate (18.2, 18.16).
        val (base, recordedMs) = when {
            truth.a == null -> truth.face?.start to (truth.face?.positionMs ?: 0)
            earlier?.outcome == null || earlier.epoch != host -> stood ?: return judgedAs(Outcome.CHAIN, null, 0)
            earlier.outcome.dropped -> return judgedAs(Outcome.CHAIN, null, 0)
            earlier.outcome == Outcome.HELD || earlier.outcome == Outcome.APPLIED || earlier.outcome == Outcome.DUPLICATE ->
                if (earlier.target != null) earlier.target to earlier.targetMs else earlier.base to earlier.baseMs
            // One that found the room already there: on from where it went, a retarget's start too, while the room names it (18.26 item 2).
            earlier.outcome == Outcome.ALREADY_THERE && named != null && earlier.target == named.start -> named.start to 0L
            // One that did nothing: on from the start the room names, from its beginning, if a walk or another phone's same move took the room there from that tap's base (18.16),
            // never after a SEEK, which no other phone's move makes (17.3, 18.18 item 5); else where its face shows ([stood]: 18.20 item 1, 18.19 items 1 and 6).
            earlier.kind != Kind.SEEK && (earlier.outcome == Outcome.ALREADY_THERE || earlier.outcome == Outcome.STALE) && named != null && named.start.entryId == earlier.toward &&
                (named.from == earlier.base || truths.any { (key, other) -> key.phone != by.phone && other.epoch == host && other.move && other.base == earlier.base && other.target == named.start }) -> named.start to 0L
            else -> stood ?: return judgedAs(Outcome.CHAIN, null, 0)
        }
        // At its own place when its face shows that song, a guess too, else where tap `a` left it; a scrub at its drag (18.21 items 2 and 6, 18.20 item 10).
        val baseMs = if (truth.kind == Kind.SEEK) truth.x else truth.face?.takeIf { it.start.entryId == base?.entryId }?.positionMs ?: recordedMs
        // A control the host's gate does not let in, and a PAUSE or PLAY CONTROL never let in (no pause for everyone, 18.14), changes nothing, logged where its
        // base resolved (18.11, 18.21 item 1); a tap chained on it goes on from there while the room still names it (18.20 items 1 and 2).
        if (truth.kind.own || !lets(by.phone)) return judgedAs(Outcome.NOT_ALLOWED, base, baseMs)
        if (base == null) return judgedAs(Outcome.GONE, null, baseMs)
        // Run out on a song removed, a Next or Previous from it goes on from the last song still in the Camp, at its end (17.3 nit 12, 18.21 item 4).
        val out = room.songs.lastOrNull { !it.gone }?.takeIf { room.out && base == named?.start && truth.kind != Kind.SEEK && room.live(base.entryId) == null }
        val song = room.live(base.entryId) ?: out ?: return judgedAs(Outcome.GONE, base, baseMs)
        // A tap from a start neither named nor walked from into the one named is stale (18.4), chained or not (18.16 item 2); the log's gate only for one of its own (18.2).
        val stale = base != named?.start && base != named?.from
        if (truth.kind == Kind.SEEK) {
            if (stale && truth.a == null && truth.seen < logFrom) return judgedAs(Outcome.STALE, base, baseMs)
            // Only the song whose bar was dragged seeks (P3, 18.22 item 1). Run out, only a song added and held there is named to seek; the ended one never replays (18.15).
            if (base != named?.start || base.entryId != truth.face?.start?.entryId || room.out && room.held == null) return judgedAs(Outcome.NOT_NAMED, base, baseMs)
            // Where it was dragged, on its song's bar (a bar ends 1 ms before the song does, section 3), at the same start.
            val x = song.bar(truth.x)
            val held = room.held
            val waiting = room.waiting
            val seeked = when {
                held != null -> room.copy(held = held.copy(positionMs = x))
                waiting != null -> room.copy(waiting = waiting.copy(positionMs = x, atMs = now + Camp.COALESCE_MS + LEAD))
                else -> room.copy(waiting = room.on!!.copy(positionMs = x, atMs = now + Camp.COALESCE_MS + LEAD))
            }
            return copy(room = seeked).judgedAs(Outcome.APPLIED, base, baseMs, base, x)
        }
        // The first move from the same start by another phone, which this one could not have seen yet, wins (P1); before any staleness (18.16).
        winner(by, base, truth.seen)?.let { return judgedAs(Outcome.DUPLICATE, base, baseMs, it.target, it.targetMs) }
        if (stale) return judgedAs(Outcome.STALE, base, baseMs)
        // From the song the room ran out on, the walk an add started is the one song on: no song waited there to pass over (18.23 item 4).
        val to = named?.takeIf { it.fromOut && it.from?.entryId == base.entryId && truth.kind == Kind.NEXT }?.let { room.live(it.start.entryId) }
            ?: solo(room.songs, truth.kind == Kind.NEXT, song, out?.ms ?: baseMs) ?: return judgedAs(Outcome.LAST, base, baseMs)
        // P4: where the room already is, walked there from this tap's base.
        if (to.id == named?.start?.entryId && named.from == base) return judgedAs(Outcome.ALREADY_THERE, base, baseMs, named.start, 0)
        val target = Start(to.id, room.starts + 1)
        return movedTo(to.id, 0).judgedAs(if (to.read) Outcome.APPLIED else Outcome.HELD, base, baseMs, target, move = true)
    }

    /**
     * The oracle's room after a user move to [id] at [positionMs] (section 3, 4, 18.1), its start numbered here: a read song
     * a start stamped; one not read yet the one held move, the move held before it REPLACED (18.3), a start stamped to
     * another song called off, a stamped seek of the song sounding kept.
     */
    private fun World.movedTo(id: Long, positionMs: Long): World {
        val start = Start(id, room.starts + 1)
        val fates = room.held?.let { fated(it.start, Outcome.REPLACED, null) } ?: truths
        val moved = if (room.song(id)!!.read) {
            room.copy(held = null, waiting = Spot(start, positionMs, now + Camp.COALESCE_MS + LEAD), out = false)
        } else {
            room.copy(held = Spot(start, positionMs, now), waiting = room.waiting?.takeIf { it.start == room.on?.start })
        }
        return copy(room = moved.copy(starts = start.n), truths = fates)
    }

    /**
     * The oracle's room once [song], sounding with no move waiting past it, leaves (section 3, 4, 17.3): a seek of it waiting
     * dropped, on to the song after it from 0 as a user move, or run out with none. Null while it sounds behind a move, or run out.
     */
    private fun World.cutOff(song: Song): World? {
        val on = room.on?.takeIf { it.start.entryId == song.id && room.held == null && !room.out && room.waiting?.start?.let { waiting -> waiting != it.start } != true } ?: return null
        val cut = copy(room = room.copy(waiting = null).without(song.id))
        val next = room.after(song.id) ?: return cut.copy(room = cut.room.copy(on = on.copy(positionMs = song.ms, atMs = now), out = true))
        return cut.movedTo(next.id, 0)
    }

    /**
     * The move waiting on [spot] (the held one, or a start stamped to another song) once its song is removed or cannot be
     * read (13.1, 18.9), predicted here: on to the song after it from 0 as a new start, a stamped one keeping its time, the
     * move's truth and its duplicates following it; with none after it, or none read after a start no tap made, called off,
     * the move [why].
     */
    private fun World.retargeted(spot: Spot, why: Outcome): World {
        val next = room.after(spot.start.entryId)
        val slot = spot == room.held
        val cleared = room.copy(held = room.held.takeUnless { slot }, waiting = room.waiting.takeIf { slot })
        val tapped = slot || truths.values.any { it.epoch == host && it.move && it.target == spot.start }
        if (next == null || !next.read && !tapped) return copy(room = cleared, truths = fated(spot.start, why, null))
        val to = Spot(Start(next.id, room.starts + 1), 0, if (slot) now else spot.atMs)
        val moved = when {
            !next.read -> cleared.copy(held = to)
            slot -> cleared.copy(waiting = to.copy(atMs = now + Camp.COALESCE_MS + LEAD), out = false)
            else -> cleared.copy(waiting = to)
        }
        return copy(room = moved.copy(starts = to.start.n), truths = fated(spot.start, if (next.read) Outcome.APPLIED else Outcome.HELD, to.start))
    }

    /**
     * Every tap's fate once the move to [start] came to [outcome] (and on to [to], a retarget, 18.9): that move's, its duplicates' and the taps that found the
     * room already there, which go on from its target (18.2, 18.26 item 2), and a scrub's that rode it (18.23 item 1), their solo players with them.
     */
    private fun World.fated(start: Start, outcome: Outcome, to: Start?): Map<Tapped, Truth> = truths.mapValues { (_, truth) ->
        when {
            truth.epoch != host || truth.target != start -> truth
            truth.move && (truth.outcome == Outcome.HELD || truth.outcome == Outcome.APPLIED) -> truth.copy(outcome = outcome, target = to ?: start, targetMs = if (to != null) 0 else truth.targetMs, soloId = to?.entryId ?: truth.soloId, soloMs = if (to != null) 0 else truth.soloMs)
            // A duplicate of it, and a tap that found the room already there, ride it (18.9, 18.26 item 2).
            truth.outcome == Outcome.DUPLICATE || truth.outcome == Outcome.ALREADY_THERE -> truth.copy(target = to ?: start, targetMs = if (to != null) 0 else truth.targetMs, soloId = to?.entryId ?: truth.soloId, soloMs = if (to != null) 0 else truth.soloMs)
            // A scrub of it rides it too, whatever stamped it, and takes its outcome once it ends with nowhere to go, GONE for a remove's LAST (P5; 18.23 item 1,
            // 18.25 item 3).
            truth.outcome == Outcome.APPLIED -> if (to != null) {
                truth.copy(target = to, targetMs = 0, soloId = to.entryId, soloMs = 0)
            } else {
                truth.copy(outcome = if (outcome == Outcome.LAST) Outcome.GONE else outcome)
            }
            else -> truth
        }
    }

    /** [phone]'s own move the room names: held, stamped, or sounding and not seen by seq [seen] (18.19 item 1), its last such truth. */
    private fun World.own(phone: String, seen: Long): Truth? = room.named?.start?.let { start ->
        truths.entries.lastOrNull { (key, truth) ->
            key.phone == phone && truth.epoch == host && truth.move && (truth.outcome == Outcome.HELD || truth.outcome == Outcome.APPLIED) && truth.target == start &&
                (room.held != null || room.waiting != null || (truth.shownAt ?: Long.MAX_VALUE) > seen)
        }?.value
    }

    /** P1 by the trace: the first move from [base] folded by this host, of a phone other than [by]'s, that phone [by] had not seen by seq [seen]. */
    private fun World.winner(by: Tapped, base: Start, seen: Long): Truth? = truths.entries.filter { (key, other) ->
        key.phone != by.phone && other.epoch == host && other.move && other.base == base && (other.outcome == Outcome.HELD || other.outcome == Outcome.APPLIED) && (other.shownAt ?: Long.MAX_VALUE) > seen
    }.minByOrNull { it.value.order }?.value

    /** Whether the host's gate lets [name]'s control, pick or remove in now: always its own, else today's [campControls] (18.11). */
    private fun World.lets(name: String): Boolean =
        name == host || campControls(TEMPLATE.copy(control = control, members = controls.map { CampMember(it, CampMemberState.LISTENING, self = it, controls = true) }), name)

    /** A phone alone (P2), a plain list player over [songs]: [next] to the song after [song] (an ended one's waiting song skipped too), else Previous: restart past 3 s or once ended, else the song before, or the first again. */
    private fun solo(songs: List<Song>, next: Boolean, song: Song, positionMs: Long): Song? {
        val live = songs.filterNot { it.gone }
        val at = live.indexOf(song)
        val ended = song.ms in 1..positionMs
        return if (next) live.getOrNull(at + if (ended) 2 else 1) else if (ended || positionMs > Camp.PREVIOUS_RESTARTS_MS) song else live.getOrNull(at - 1) ?: song
    }

    /** The host sends: every move folded and out of the slot is shown from this seq on, the oracle's room kept as it sent. Every send plays, even built on a template that says paused, as a host paused on its own phone has: there is no pause for everyone (18.14). */
    private fun World.sent(): World {
        val tl = timeline.sent()
        val sent = tl.at(now, TEMPLATE.copy(playing = false))
        if (!sent.state.playing) broken("18.14", "${host.cap()} sent state ${tl.seq} paused")
        if (sent.state.seq != seq + 1) broken("18.16", "${host.cap()} sent state ${sent.state.seq}, its ${seq + 1}th")
        val shown = truths.mapValues { (_, truth) -> if (truth.epoch == host && truth.outcome != null && truth.outcome != Outcome.HELD && truth.shownAt == null) truth.copy(shownAt = seq + 1) else truth }
        val k = answers()
        if (sent.k != k) broken("18.18", "${host.cap()} sent k ${sent.k}, the oracle's records say $k")
        // Its next songs: the read songs after the one it sends, up to CAMP_NEXT_MAX, none after an ended or removed one (P6, 18.23 item 7).
        val sounding = room.at(now)
        val spot = sounding.sent
        val song = sounding.song(spot?.start?.entryId)
        val window = if (spot == null || song == null || sounding.out || song.gone || song.ms in 1..sounding.ms(spot, now)) {
            emptyList()
        } else {
            sounding.songs.dropWhile { it.id != song.id }.drop(1).filterNot { it.gone }.takeWhile { it.read }.take(Messages.CAMP_NEXT_MAX)
        }
        if (sent.ids != window.map { it.id }) broken("P6", "${host.cap()} sent next songs ${sent.ids.map { title(it) }}, the oracle's room ${window.map { it.title }}")
        // The song it sends and each next song as the oracle's room has them: title, length, hash, who added it and whether it is their favourite (18.25 item 2, 18.26 item 1).
        val cards = listOfNotNull(sent.state.song?.let { listOf(it.title, it.durationMs, sent.state.hash, sent.state.by, sent.state.favourite) }) +
            sent.state.next.map { listOf(it.song.title, it.song.durationMs, it.hash, it.by, it.favourite) }
        val mine = (listOfNotNull(song) + window).map { listOf(it.title, it.ms, it.hash, it.by, it.favourite) }
        if (cards != mine) broken("P6", "${host.cap()} sent cards $cards, the oracle's room $mine")
        val members = phones.filter { (name, phone) -> name != host && !phone.out }.keys
        return copy(timeline = tl, seq = seq + 1, sentRoom = room.at(now), truths = shown, down = down + members.associate { (host to it) to down[host to it].orEmpty() + sent }).took(host, host, sent)
    }

    /** Each phone's `k` by the oracle's own records: its latest folded tap, HELD while a move of that phone is in the oracle room's held slot (18.18 items 1-2), never taken on trust. */
    private fun World.answers(): Map<String, Timeline.Answer> {
        val holding = room.at(now).held?.start
        return truths.entries.filter { (_, truth) -> truth.epoch == host && truth.outcome != null }.groupBy { it.key.phone }.mapValues { (_, folded) ->
            Timeline.Answer(folded.maxOf { it.key.t }, if (folded.any { it.value.move && it.value.outcome == Outcome.HELD && it.value.target == holding }) Outcome.HELD else folded.maxBy { it.key.t }.value.outcome!!)
        }
    }

    private fun World.delivered(from: String, to: String): World {
        val queue = down.getValue(from to to)
        return copy(down = down + ((from to to) to queue.drop(1))).took(from, to, queue.first())
    }

    /** [to] takes [sent] from [from] if it is newer; its tap unanswered is answered by `k`, or dropped by a new host's first state (18.3). */
    private fun World.took(from: String, to: String, sent: Timeline.Sent): World {
        val phone = phones.getValue(to)
        if (phone.out || (phone.got?.seq ?: -1) >= sent.state.seq) return this
        val got = wired(sent, to)
        val answer = got.k
        val waiting = when {
            from != phone.host -> null
            phone.waiting != null && answer != null && answer.t >= phone.waiting && answer.outcome != Outcome.HELD -> null
            else -> phone.waiting
        }
        return copy(phones = phones + (to to phone.copy(got = got, host = from, waiting = waiting)))
    }

    /**
     * The host hands the Camp over to [WREN] (5.2): everything it sent Wren arrives first, then Wren rebuilds from it; the old
     * host leaves. The oracle's room is what Wren's last state names run forward (17.1): its songs, the start it names now
     * counted on from its `cn` one per walk and walked from the one before it, or the start it waits on.
     */
    private fun World.handedOver(): World {
        var world = this
        while (world.down[host to WREN].orEmpty().isNotEmpty()) world = world.delivered(host, WREN)
        // Wren rebuilds from its last state as the wire gave it: its entry, start number, next ids and rev (16.1, Rebuild).
        val got = world.phones.getValue(WREN).got!!
        val ids = listOf(got.c ?: broken("codec", "state ${got.seq} came with no entry")) + got.next.map { it.id ?: broken("codec", "state ${got.seq} came with no next ids") }
        val last = Timeline.Sent(got, got.c, got.cn ?: broken("codec", "state ${got.seq} came with no start number"), ids.drop(1), got.rev ?: broken("codec", "state ${got.seq} came with no rev"), emptyMap())
        val seq = last.state.seq + Camp.SEQ_HANDOVER_GAP - 1
        val songs = ids.zip(listOf(CampSong(last.state.song!!, last.state.hash!!, last.state.by, last.state.favourite)) + last.state.next) { id, next -> Song(id, next.song.title, next.song.durationMs, next.hash, next.by, next.favourite) }
        val place = campPlace(last.state, now)
        val nextId = ids.max() + 1
        val room = when {
            last.state.startMs?.let { now < it } == true -> Room(songs, null, waiting = Spot(Start(ids[0], last.cn), last.state.positionMs, last.state.startMs!!), starts = last.cn, nextId = nextId)
            place == null -> Room(songs, Spot(Start(ids.last(), last.cn + ids.lastIndex), songs.last().ms, now), out = true, starts = last.cn + ids.lastIndex, nextId = nextId)
            else -> Room(songs, Spot(Start(ids[place.index], last.cn + place.index), place.positionMs, now, ids.getOrNull(place.index - 1)?.let { Start(it, last.cn + place.index - 1) }), starts = last.cn + place.index, nextId = nextId)
        }
        return world.copy(
            host = WREN,
            timeline = Timeline.rebuilt(WREN, last, seq, last.rev + 1, now),
            room = room,
            seq = seq,
            sentRoom = null,
            logFrom = seq + 1,
            phones = world.phones + (host to world.phones.getValue(host).copy(out = true)) + (WREN to world.phones.getValue(WREN).copy(host = WREN, waiting = null)),
            up = world.up - WREN,
        )
    }

    /**
     * After every step: P5, a new start is of a song still in the oracle's room; P7, every answer is still the one the trace
     * calls for; 18.16, the timeline names what the oracle's room names, walked from the same start, at the same place, with
     * the same songs read in the same order; P6, a phone holding the host's last send, the room changed since only by the
     * clock, shows the start the oracle's room sounds.
     */
    private fun World.checked(before: World): World {
        val tl = timeline.rebased(now)
        val room = room.at(now)
        val old = before.timeline.rebased(now).let { listOfNotNull(it.current, it.pending, it.held) }.map { it.start }
        listOfNotNull(tl.current, tl.pending, tl.held).filter { it.start !in old }.forEach { place ->
            if (room.live(place.entryId) == null) broken("P5", "the room starts ${title(place.entryId)}, no longer in the Camp")
        }
        truths.forEach { (by, truth) ->
            if (truth.epoch != host || truth.outcome == null) return@forEach
            val record = timeline.taps.lastOrNull { it.by == by } ?: broken("P7", "the answer to ${say(by)} is gone")
            if (record.outcome != truth.outcome) broken(promiseOf(truth.outcome), "${say(by)} is ${record.outcome} now, the trace says ${truth.outcome}")
            // And every field a tap chained on it reads, as a retarget or a ride since its fold left it (18.25 item 4).
            if (record.target != truth.target || record.targetMs != truth.targetMs || record.move != truth.move) {
                broken(promiseOf(truth.outcome), "${say(by)} goes to ${title(record.target?.entryId)}#${record.target?.n} at ${record.targetMs} ms (move ${record.move}) now, the trace says ${title(truth.target?.entryId)}#${truth.target?.n} at ${truth.targetMs} ms (move ${truth.move})")
            }
        }
        val told = Named(tl.named?.start, tl.named?.from, tl.named?.fromOut == true, tl.namedMs(now), (tl.pending ?: tl.current)?.start, tl.mode == Timeline.Mode.RAN_OUT, tl.entries.filterNot { it.gone }.map { it.id to (it.hash != null) })
        val mine = Named(room.named?.start, room.named?.from, room.named?.fromOut == true, room.named?.let { room.ms(it, now) } ?: 0, room.sent?.start, room.out, room.songs.filterNot { it.gone }.map { it.id to it.read })
        if (told != mine) broken("18.16", "the timeline names ${say(told)}, the oracle's room ${say(mine)}")
        if (sentRoom?.at(now) == room) {
            phones.forEach { (name, phone) ->
                val face = phone.face(now)
                val sounds = room.heard(now)
                if (!phone.out && phone.host == host && phone.got?.seq == seq && face != sounds) {
                    broken("P6", "${name.cap()} shows ${title(face?.start?.entryId)}#${face?.start?.n} at ${face?.positionMs} ms from the last send, the room sounds ${title(sounds?.start?.entryId)}#${sounds?.start?.n} at ${sounds?.positionMs} ms")
                }
            }
        }
        return this
    }

    /** What a room names, as the 18.16 check compares it: the [start] named and the start it was walked [from], its place ([ms]), the start a send names ([sent]), whether it ran [out], and the songs in order, read or not. */
    private data class Named(val start: Start?, val from: Start?, val fromOut: Boolean, val ms: Long, val sent: Start?, val out: Boolean, val songs: List<Pair<Long, Boolean>>)

    private fun World.say(named: Named): String =
        "${title(named.start?.entryId)}#${named.start?.n} (from ${named.from?.let { "${title(it.entryId)}#${it.n}" }}${if (named.fromOut) ", run out" else ""}) at ${named.ms} ms, sending ${title(named.sent?.entryId)}#${named.sent?.n}${if (named.out) ", run out" else ""}, songs ${named.songs.joinToString { (id, read) -> title(id) + if (read) "" else " (unread)" }}"

    /** Every message in, every song read, every start passed: P6, every phone in the room on one start. */
    private fun World.settledRoom() {
        var world = this
        repeat(3) {
            while (world.unhashed() != null) world = world.step(Event.Host(Doing.HASH_READY))
            while (world.up.values.any { it.isNotEmpty() }) world = world.step(Event.Post(world.up.entries.first { it.value.isNotEmpty() }.key))
            world = world.step(Event.Host(Doing.SEND))
            while (world.down.values.any { it.isNotEmpty() }) world.down.entries.first { it.value.isNotEmpty() }.key.let { (from, to) -> world = world.step(Event.Deliver(from, to)) }
        }
        world.room.at(world.now).waiting?.let { world = world.copy(now = it.atMs + 1) }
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
                if (queue.first().to != host) events += Event.Post(name, forwarded = true)
                if (profile.losses && queue.size > 1 && queue[0].to == queue[1].to && queue.take(2).none { it.signal.type == CampSignalType.ASK_SKIP }) events += Event.Post(name, late = true)
            }
        }
        val room = room.at(now)
        for (doing in profile.doings) {
            if ((used[doing] ?: 0) >= (DOINGS_MAX[doing] ?: Int.MAX_VALUE)) continue
            val can = when (doing) {
                Doing.REMOVE_HELD -> room.held != null
                Doing.MOVE_NEXT -> nextAfterCursor() != null
                Doing.END_NOW -> !room.out && room.on != null && room.waiting == null
                Doing.SHUFFLE -> !room.out
                Doing.UNSHUFFLE -> room.unshuffled != null
                Doing.HASH_READY -> unhashed() != null
                Doing.HASH_FAILS, Doing.PLAYING_FAILS -> failing(doing) != null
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

    /**
     * The entry a PICK, REMOVE or ask to skip of [name]'s names: a member picks the last song its state shows next, the host the Camp's last; a REMOVE is of
     * the song its screen shows ([shows]), a guess too, so a remove is shown on the remover's face (18.23 item 3); a member's ask is of the song its state shows.
     */
    private fun World.target(name: String, kind: Kind): Long? {
        val phone = phones.getValue(name)
        return when (kind) {
            Kind.PICK -> if (name == host) room.songs.lastOrNull { !it.gone }?.id else phone.got?.next?.lastOrNull()?.id
            Kind.REMOVE -> shows(name)?.start?.entryId
            Kind.SKIP -> phone.face(now)?.start?.entryId?.takeIf { name != host }
            else -> null
        }
    }

    /** The song a read would start on, in the oracle's room: the held target, else the first song still unread. */
    private fun World.unhashed(): Long? = room.at(now).let { room -> room.held?.start?.entryId?.takeIf { room.song(it)?.read == false } ?: room.songs.firstOrNull { !it.read && !it.gone }?.id }

    /**
     * The song whose read fails next: for HASH_FAILS one not read yet; for PLAYING_FAILS the song sounding, which may still fail, while other songs are unread
     * or a move is held too (18.20 item 6, 18.21 item 5).
     */
    private fun World.failing(doing: Doing): Long? =
        if (doing == Doing.HASH_FAILS) unhashed() else room.at(now).let { room -> room.on?.start?.entryId?.takeIf { !room.out && room.live(it) != null } }

    private fun World.nextAfterCursor(): Long? = room.at(now).let { room ->
        val cursor = room.sent?.start?.entryId ?: return null
        room.songs.dropWhile { it.id != cursor }.drop(1).firstOrNull { !it.gone && it.id != room.held?.start?.entryId }?.id
    }

    /** When the song the oracle's room sends now ends, on the server's clock. */
    private fun World.endsAt(): Long? = room.at(now).let { room ->
        val spot = room.sent?.takeUnless { room.out } ?: return null
        spot.atMs + room.song(spot.start.entryId)!!.ms - spot.positionMs
    }

    /**
     * What [name]'s screen shows as it taps: a member's, the last send run forward, or while its tap waits that tap's guess run on, never past its song's end as
     * its last send gives it (18.21 item 6), standing at its place once `k` says HELD for that tap or the tap it chains on, as a held move stands silent (13.1,
     * 18.22 item 2, 18.23 item 2; before any `k` it runs on, a known exception to 18.2); the host's, the room as it would send it now (17.3, 18.20 item 7), or its
     * own move held, which no send carries, at its place: its guess ("Skipping...", 18.5, 18.18 item 3). A start of its own stamped runs on as the room's does.
     */
    private fun World.shows(name: String): Face? {
        if (name != host) {
            val phone = phones.getValue(name)
            val waiting = phone.waiting ?: return phone.face(now)
            val tap = truths.getValue(Tapped(name, waiting))
            val held = phone.got?.k?.let { it.outcome == Outcome.HELD && it.t >= (tap.a ?: waiting) } == true
            return tap.guess?.let { guess ->
                val ms = phone.got?.let { got -> (listOf(got.c) + got.next.map { it.id }).zip(listOfNotNull(got.song) + got.next.map { it.song }).firstOrNull { it.first == guess.start.entryId } }
                Face(guess.start, if (held) guess.positionMs else (guess.positionMs + now - tap.at).coerceAtMost(ms?.second?.durationMs ?: Long.MAX_VALUE))
            }
        }
        val room = room.at(now)
        return room.held?.takeIf { held -> truths.any { (by, truth) -> by.phone == host && truth.epoch == host && truth.move && truth.outcome == Outcome.HELD && truth.target == held.start } }
            ?.let { Face(it.start, it.positionMs) } ?: room.heard(now)
    }

    private fun Phone.face(now: Long): Face? {
        val got = got ?: return null
        val ids = listOf(got.c ?: return null) + got.next.map { it.id }
        val cn = got.cn ?: return null
        campPlace(got, now)?.let { place -> return ids[place.index]?.let { Face(Start(it, cn + place.index), place.positionMs) } }
        val song = (listOfNotNull(got.song) + got.next.map { it.song }).lastOrNull() ?: return null
        return ids.last()?.let { Face(Start(it, cn + ids.lastIndex), song.durationMs) }
    }

    // The search

    private fun Profile.start(): World {
        val songs = SONGS.mapIndexed { at, card -> Entry(at + 1L, card, hash = "h-${at + 1}".takeIf { at + 1L !in cold }) }
        val room = Room(songs.map { Song(it.id, it.card.title, it.card.durationMs, it.hash) }, Spot(Start(playing + 1L, 1), 1_000, 0), starts = 1, nextId = songs.size + 1L)
        val world = World(now = 0, host = ROOK, timeline = Timeline.started(ROOK, songs, playing, positionMs = 1_000, serverNow = 0), room = room, phones = listOf(ROOK, WREN, KIT).associateWith { Phone() })
        var started = world.step(Event.Host(Doing.SEND))
        for (to in listOf(WREN, KIT)) started = started.step(Event.Deliver(ROOK, to))
        return started.copy(used = emptyMap())
    }

    /**
     * What [event] reads and writes of the room, as (reads, writes): the clock, the host's side (its timeline, the oracle's
     * room and every tap's truth), each phone, each queue. Appending to a queue is left out: it commutes with taking the
     * head off it, since that head was there before (an asleep event was possible when it fell asleep and stays so).
     */
    private fun World.footprint(event: Event): Pair<Set<String>, Set<String>> = when (event) {
        is Event.Tap -> when {
            // The host's pause or play never leaves its phone and changes nothing (18.14).
            event.kind.own && event.phone == host -> emptySet<String>() to emptySet()
            event.phone == host -> setOf("now", "host", "phone ${event.phone}") to setOf("host", "phone ${event.phone}")
            else -> setOf("now", "phone ${event.phone}") to setOf("phone ${event.phone}")
        }
        is Event.Deliver -> setOf("down ${event.from} ${event.to}", "phone ${event.to}").let { it to it }
        is Event.Post -> if (event.late) setOf("up ${event.phone}").let { it to it } else setOf("now", "host", "up ${event.phone}") to setOf("host", "up ${event.phone}")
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
        // The gate's memo fits a default test fork; past its depth (the full run, its JVM given 2 GB) it is 8 times larger.
        val bits = if (depth > GATE_DEPTH) MEMO_BITS else GATE_MEMO_BITS
        val memo = AtomicLongArray(1 shl bits)
        val rooms = AtomicLong()
        val ranOut = AtomicLong()
        val found = ConcurrentLinkedQueue<String>()
        var frontier: MutableList<Triple<World, List<Event>, Set<Event>>>? = mutableListOf()

        /** Whether [print] is new with [left] events to go, or was walked with fewer: its top 60 bits and [left] share a slot. */
        fun fresh(print: Long, left: Int): Boolean {
            val key = (print and 0xfL.inv()).takeIf { it != 0L } ?: 0x10L
            var slot = (print * -7046029254386353131L ushr (64 - bits)).toInt()
            while (true) {
                val had = memo.get(slot)
                when {
                    had == 0L -> if (memo.compareAndSet(slot, 0, key or left.toLong())) {
                        check(rooms.incrementAndGet() < (1L shl bits) / 4 * 3) { "the room memo is full, raise MEMO_BITS" }
                        return true
                    }
                    had and 0xfL.inv() != key -> slot = (slot + 1) and ((1 shl bits) - 1)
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
            if (world.timeline.mode == Timeline.Mode.RAN_OUT) ranOut.incrementAndGet()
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
        println("${profile.name}: ${rooms.get()} rooms to $depth events, ${ranOut.get()} run out")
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
            val face = shows(event.phone)?.let { "${title(it.start.entryId)}#${it.start.n} at ${it.positionMs} ms" } ?: "nothing"
            val what = when (event.kind) {
                Kind.PICK, Kind.REMOVE -> "${event.kind.name.lowercase()}s ${title(target(event.phone, event.kind))}"
                Kind.PLAY_NOW -> "plays Fern now for everyone"
                Kind.SKIP -> "asks to skip"
                Kind.PAUSE -> if (event.phone == host) "pauses on its own phone" else "pauses, its older KJB sending a PAUSE CONTROL"
                Kind.PLAY -> if (event.phone == host) "plays again on its own phone, at the live place" else "plays again, its older KJB sending a PLAY CONTROL"
                else -> "taps ${event.kind.name.lowercase()}"
            }
            "${event.phone.cap()} $what, showing $face (state ${phone.got?.seq}${unanswered(event.phone)?.let { ", tap $it unanswered" } ?: ""})"
        }
        is Event.Deliver -> down.getValue(event.from to event.to).first().let { sent ->
            val said = "state ${sent.state.seq} (${title(sent.c)}#${sent.cn} at ${sent.state.positionMs} ms${if (sent.state.startMs != null) ", starts at ${sent.state.startMs}" else ""}, k ${sent.k[event.to]})"
            if (event.lost) "$said to ${event.to.cap()} is lost" else "${event.to.cap()} gets $said from ${event.from.cap()}"
        }
        is Event.Post -> if (event.late) up.getValue(event.phone).let { "${event.phone.cap()}'s tap ${it[0].by.t} is lost on the way, its resend behind its tap ${it[1].by.t}" } else up.getValue(event.phone).first().let { "${if (event.forwarded) "${host.cap()} gets, sent to ${it.to.cap()} who left," else "${it.to.cap()} gets"} ${event.phone.cap()}'s ${if (it.signal.type == CampSignalType.ASK_SKIP) "ask to skip, and answers Skip" else "tap ${it.by.t}"}${if (event.again) ", and its resend comes again later" else ""}" }
        is Event.Host -> when (event.doing) {
            Doing.SEND -> "${host.cap()} sends state ${seq + 1}"
            Doing.SHORT -> "100 ms pass"
            Doing.LONG -> "4 s pass"
            Doing.NEAR_END -> "to 500 ms before ${title(room.at(now).sent?.start?.entryId)} ends"
            Doing.BOUNDARY -> "past the end of ${title(room.at(now).sent?.start?.entryId)}"
            Doing.HASH_READY -> "${title(unhashed())} is read"
            Doing.HASH_FAILS, Doing.PLAYING_FAILS -> "${title(failing(event.doing))} cannot be read"
            Doing.PLAY_NEXT -> "${host.cap()} adds Gorse with Play next (unread)"
            Doing.PLAY_NEXT_READ -> "${host.cap()} adds Heath (2 s) with Play next (read)"
            Doing.MOVE_NEXT -> "${host.cap()} moves ${title(nextAfterCursor())} to the end"
            Doing.SHUFFLE -> "${host.cap()} shuffles the songs to come (seed $now)"
            Doing.UNSHUFFLE -> "${host.cap()} turns shuffle off"
            Doing.REMOVE_HELD -> "${host.cap()} removes ${title(room.at(now).held?.start?.entryId)}, the held target"
            Doing.END_NOW -> "a length report ends ${title(room.at(now).on?.start?.entryId)} now"
            Doing.HAND_OVER -> "${host.cap()} hands the Camp over to Wren"
            Doing.HOST_ONLY -> "${host.cap()} switches control to ${if (control == CampControl.EVERYONE) "Host only" else "Everyone"}"
            Doing.LET_WREN -> "${host.cap()} turns Wren's control ${if (WREN in controls) "off" else "on"}"
            else -> "${host.cap()} ${event.doing.name.lowercase().replace('_', ' ')}"
        }
    }

    private fun World.say(by: Tapped): String = truths[by]?.let { "${by.phone.cap()}'s tap ${by.t} (${it.kind.name.lowercase()}${it.face?.let { face -> " on ${title(face.start.entryId)}#${face.start.n} at ${face.positionMs} ms" } ?: ""})" } ?: "${by.phone}'s tap ${by.t}"

    private fun World.title(id: Long?): String = when (id) {
        null -> "nothing"
        in 1L..SONGS.size -> SONGS[id.toInt() - 1].title
        else -> timeline.entries.firstOrNull { it.id == id }?.card?.title ?: "song $id"
    }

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

    /** [sent] as [to] takes it: the send with [to]'s own `k` through Messages, each `by` a phone's self on the wire, back as it went. Each one once a test, up to [WIRED_MAX] kept: the search meets the same send in many orders. */
    private fun wired(sent: Timeline.Sent, to: String): Message.CampState = states.also { if (it.size > WIRED_MAX) it.clear() }.getOrPut(sent to to) {
        val out = sent.wire(sent.k[to]).let { it.copy(by = it.by?.let(::self), next = it.next.map { song -> song.copy(by = song.by?.let(::self)) }) }
        val back = Messages.decode(Messages.encode(out)) as? Message.CampState ?: broken("codec", "state ${out.seq} did not decode")
        if (back != out) broken("codec", "state ${out.seq} came back as $back, sent as $out")
        back.copy(by = back.by?.trimEnd('-'), next = back.next.map { it.copy(by = it.by?.trimEnd('-')) })
    }

    private val states = ConcurrentHashMap<Pair<Timeline.Sent, String>, Message.CampState>()

    /** A member's [post] as its host takes it, through Messages, back as it went. */
    private fun wired(post: Message.CampSignal): Message.CampSignal = posts.also { if (it.size > WIRED_MAX) it.clear() }.getOrPut(post) {
        val back = Messages.decode(Messages.encode(post)) as? Message.CampSignal ?: broken("codec", "${post.type} ${post.t} did not decode")
        if (back != post) broken("codec", "${post.type} ${post.t} came back as $back, sent as $post")
        back
    }

    private val posts = ConcurrentHashMap<Message.CampSignal, Message.CampSignal>()

    /** A phone's name as a self on the wire (22 characters). */
    private fun self(name: String): String = name.padEnd(22, '-')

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
    fun `taps and pauses onto a song still being read break no promise`() = exhaustive(Profile("cold", setOf(2L), setOf(ROOK, WREN), setOf(Kind.NEXT, Kind.PREVIOUS, Kind.SEEK, Kind.PAUSE, Kind.PLAY), setOf(Doing.SEND, Doing.HASH_READY, Doing.HASH_FAILS, Doing.PLAYING_FAILS, Doing.REMOVE_HELD, Doing.BOUNDARY)))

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
    fun `picks, removes and a playNow racing taps break no promise`() = exhaustive(Profile("picks", setOf(3L), setOf(WREN, KIT), setOf(Kind.PICK, Kind.REMOVE), setOf(Doing.SEND, Doing.PLAY_NOW, Doing.HASH_READY, Doing.NEAR_END, Doing.BOUNDARY)))

    @Test
    fun `the host's edits racing taps break no promise`() = exhaustive(Profile("edits", setOf(3L), setOf(WREN, KIT), setOf(Kind.NEXT), setOf(Doing.SEND, Doing.PLAY_NEXT, Doing.MOVE_NEXT, Doing.END_NOW, Doing.HASH_READY, Doing.BOUNDARY)))

    @Test
    fun `run out, then adds, a play now, reads, removes and taps break no promise`() = exhaustive(
        Profile(
            "run out", emptySet(), setOf(ROOK, WREN), setOf(Kind.NEXT, Kind.PREVIOUS, Kind.SEEK, Kind.PICK, Kind.REMOVE),
            setOf(Doing.SEND, Doing.PLAY_NEXT, Doing.PLAY_NOW, Doing.HASH_READY, Doing.HASH_FAILS, Doing.REMOVE_HELD, Doing.BOUNDARY), playing = SONGS.lastIndex,
        ),
    )

    @Test
    fun `run out, then songs added already read, played to their end, and taps from the run-out face break no promise (18_23 item 4, 18_25 item 1)`() = exhaustive(
        Profile("read adds", emptySet(), setOf(ROOK, KIT), setOf(Kind.NEXT, Kind.PREVIOUS), setOf(Doing.SEND, Doing.PLAY_NEXT_READ, Doing.LONG, Doing.BOUNDARY), playing = SONGS.lastIndex),
    )

    @Test
    fun `the host's gate turned off and on, and asks to skip, racing taps break no promise`() = exhaustive(Profile("gate", setOf(2L), setOf(WREN, KIT), setOf(Kind.NEXT, Kind.SEEK, Kind.PICK, Kind.REMOVE, Kind.SKIP), setOf(Doing.SEND, Doing.HOST_ONLY, Doing.LET_WREN, Doing.HASH_READY, Doing.BOUNDARY)))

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
        var out = 0
        for (seed in 0 until traces) {
            val random = Random(seed)
            val profile = EVERYTHING.copy(cold = (1L..SONGS.size).filter { it > 1 && random.nextInt(3) == 0 }.toSet())
            var world = profile.start()
            val trace = mutableListOf<Event>()
            var ranOut = false
            try {
                repeat(TRACE_EVENTS) {
                    val events = world.enabled(profile)
                    if (events.isEmpty()) return@repeat
                    val event = events.random(random)
                    trace += event
                    world = world.step(event)
                    if (world.timeline.mode == Timeline.Mode.RAN_OUT) ranOut = true
                }
                if (ranOut) out++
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
        println("random: $traces traces of $TRACE_EVENTS events in ${(System.nanoTime() - began) / 1_000_000} ms, $three with 3 taps or more, $four with 4 or more, $chain with $TAPS_MAX from one phone, $short with a short step, $out that ran out")
        assertEquals("", found.joinToString("\n\n"))
    }

    private companion object {
        const val ROOK = "rook"
        const val WREN = "wren"
        const val KIT = "kit"

        /** A start's lead (ss1), as one phone's would be. */
        const val LEAD: Long = 300

        /** Where a pick starts its song (pk1): past the 3 s rule, so a duplicate of a pick, or a tap chained on it, carries a place a Previous restarts from. */
        const val PICK_MS: Long = 7_000

        /** The most sends and posts kept decoded at once ([wired]). */
        const val WIRED_MAX = 100_000

        /** The gate's search depth and random traces; TIMELINE_DEPTH=10 TIMELINE_TRACES=1000000 is the full run (17.4). */
        const val GATE_DEPTH = 7
        const val GATE_TRACES = 20_000
        const val TRACE_EVENTS = 30
        const val TAPS_MAX = 3
        const val FOUND_MAX = 3

        /** Time stops here, inside the log's minute (17.3) with a start's lead to spare, so a trace never outlives the log. */
        const val TIME_MAX: Long = 50_000

        /** The search walks the rooms this many events in on [SEARCH_THREADS] threads; its memo has 2^[GATE_MEMO_BITS] slots (64 MB) at the gate, 2^[MEMO_BITS] (512 MB) past it. */
        const val SPLIT = 4
        const val SEARCH_THREADS = 8
        const val GATE_MEMO_BITS = 23
        const val MEMO_BITS = 26

        /**
         * The search's default bounds besides its depth, per trace: taps in all, and how often time moves, the host sends,
         * fails a read, or flips its gate. A short step changes no position class (18.10: 0, under 3 s,
         * past 3 s, past the end), so only "three taps" and the random run take it; the random run keeps only [TAPS_MAX]
         * and [DOINGS_MAX].
         */
        const val SEARCH_TAPS = 2
        val SEARCH_MAX = mapOf(Doing.SEND to 2, Doing.SHORT to 0, Doing.LONG to 2, Doing.NEAR_END to 1, Doing.BOUNDARY to 1, Doing.HASH_FAILS to 1, Doing.PLAYING_FAILS to 1, Doing.HOST_ONLY to 1, Doing.LET_WREN to 1)

        val DOINGS_MAX = mapOf(
            Doing.PLAY_NOW to 1, Doing.PLAY_NEXT to 1, Doing.PLAY_NEXT_READ to 2, Doing.MOVE_NEXT to 1, Doing.REMOVE_HELD to 1, Doing.END_NOW to 1, Doing.SHUFFLE to 2, Doing.UNSHUFFLE to 1, Doing.HASH_FAILS to 2, Doing.PLAYING_FAILS to 1,
            Doing.HOST_ONLY to 2, Doing.LET_WREN to 2, Doing.HAND_OVER to 1,
        )

        // Each song its own length, so a send that gives one song another's card fails (18.25 item 2).
        val SONGS = listOf("Alder" to 20_000L, "Birch" to 23_000L, "Cedar" to 17_000L, "Driftwood" to 26_000L, "Ember" to 21_000L).map { (title, ms) -> CardSong(title, "Juniper Vale", "Low Tide", ms) }
        val FERN = CardSong("Fern", "Rook Avery", "Low Tide", 20_000)
        val GORSE = CardSong("Gorse", "Rook Avery", "Low Tide", 19_000)
        val HEATH = CardSong("Heath", "Rook Avery", "Low Tide", 2_000)

        val CAMP = "c".repeat(22)

        val TEMPLATE = Message.CampState(id = "s", at = 0, campId = CAMP, seq = 0, serverMs = 0, positionMs = 0, playing = true, song = null, hash = null)

        val EVERYTHING = Profile("everything", emptySet(), setOf(ROOK, WREN, KIT), Kind.entries.toSet() - Kind.PLAY_NOW, Doing.entries.toSet(), resends = true, losses = true)
    }
}
