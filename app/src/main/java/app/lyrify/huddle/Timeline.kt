package app.lyrify.huddle

import app.lyrify.audio.READS_AHEAD_MS
import kotlin.random.Random

/**
 * A Camp's one authoritative timeline (KJB 4.4, camp-timeline/design-v11.md): a pure value the hosting phone's Camp owns.
 * Every phone, the host's too, plays the Camp from what the host sends of it ([at]); people change it only with
 * [Command]s, folded here ([apply]); no player is ever read. A new file: nothing before 4.4 is a pure timeline (the host's
 * Camp reads its own player, Camp.kt:1016), and tl1 builds it, with the checker that proves its tap rule
 * (TimelineCheckTest), before any wire or player uses it.
 *
 * [entries] in play order, the ones played kept for Previous; [current] the place playing (paused for everyone, the
 * paused place; ran out, the last song's end; none while a start waits with nothing playing); [pending] a stamped start;
 * [held] the one held-move slot, a move whose song is not hashed yet. [rev] rises with every change to the place, the
 * order or the mode; [seq] with every send. [starts] is the last start number given (18.1). [taps] is the log of every tap
 * folded (17.3, 18.2), from [logFrom] on, the seq the log is whole from. [host] is the hosting phone's id.
 */
data class Timeline(
    val host: String,
    val entries: List<Entry> = emptyList(),
    val mode: Mode = Mode.RAN_OUT,
    val current: Place? = null,
    val pending: Place? = null,
    val held: Held? = null,
    val resumes: Boolean = false,
    val rev: Long = 0,
    val seq: Long = 0,
    val starts: Long = 0,
    val nextId: Long = 1,
    val taps: List<Record> = emptyList(),
    val logFrom: Long = 0,
    val unshuffled: List<Long>? = null,
) {
    enum class Mode { PLAYING, PAUSED_ALL, RAN_OUT, ENDED }

    /**
     * One song of the Camp: its [id] for the Camp's life (never reused), its [card] (its length included), its audio's
     * [hash] once read (null till then), who added it ([by]) and whether it is their [favourite], [fed] by Autoplay,
     * [playNext] while a Play next song still waits its turn, and [gone] while a removed song still plays as the current.
     */
    data class Entry(
        val id: Long,
        val card: CardSong,
        val hash: String? = null,
        val by: String? = null,
        val favourite: Boolean = false,
        val fed: Boolean = false,
        val playNext: Boolean = false,
        val gone: Boolean = false,
    )

    /** One beginning of an entry (17.1, 18.1): its [entryId] and its start number [n]. */
    data class Start(val entryId: Long, val n: Long)

    /**
     * A place on the timeline: entry [entryId] in its start [n], at [positionMs] at the server's time [atMs] and running from
     * then (paused for everyone, standing; a pending start, from then on). [from] is the start it was reached from by a
     * natural walk, null for a stamped one.
     */
    data class Place(val entryId: Long, val n: Long, val positionMs: Long, val atMs: Long, val from: Start? = null) {
        val start: Start get() = Start(entryId, n)
    }

    /**
     * The move in the one held-move slot (section 4, 13.1): its [place] waits for its song's hash. [cut] for a removed
     * song's move on to the song after it, a system move pauseAll keeps; a tap's move else, which pauseAll drops.
     */
    data class Held(val place: Place, val cut: Boolean = false)

    /** A tap of [phone]'s, its [t]th (18.2). */
    data class Tapped(val phone: String, val t: Long)

    /** What came of a tap (17.3, 18.3): held or applied, a no-op with its reason, or dropped with its reason. */
    enum class Outcome {
        HELD, APPLIED,
        DUPLICATE, NOT_NAMED, ALREADY_THERE, GONE, STALE, NOT_ALLOWED, LAST,
        PAUSE_ALL, READ_FAILED, REPLACED, HAND_OVER, CHAIN;

        val noOp: Boolean get() = this in DUPLICATE..LAST
        val dropped: Boolean get() = this >= PAUSE_ALL
    }

    /**
     * A folded tap in the log ([taps]): its [outcome], the [base] it was judged from (at [baseMs]), and the [target] it moved
     * the room to (at [targetMs]; a duplicate's, the winner's). [move] while it is a user move another phone's tap on the
     * same base duplicates (17.3); [cut] for a remove of the song playing, whose move on pauseAll keeps (13.1), wherever it
     * waits; [shownAt] the seq of the first send that showed it.
     */
    data class Record(
        val by: Tapped,
        val outcome: Outcome,
        val base: Start? = null,
        val baseMs: Long = 0,
        val target: Start? = null,
        val targetMs: Long = 0,
        val move: Boolean = false,
        val cut: Boolean = false,
        val foldedAt: Long = 0,
        val shownAt: Long? = null,
    )

    /** A phone's last folded tap and its outcome, as every send tells it (`k`, 17.3). */
    data class Answer(val t: Long, val outcome: Outcome)

    /**
     * One send of the timeline (section 6): [state] in today's wire form, the entry it names ([c], `c`) in its start [cn],
     * the ids of its next songs ([ids], `i`), [rev], and each phone's last answer ([k]). tl2a puts the four on the wire.
     */
    data class Sent(val state: Message.CampState, val c: Long?, val cn: Long, val ids: List<Long>, val rev: Long, val k: Map<String, Answer>)

    /** A change to the timeline (section 3). */
    sealed interface Command {
        /** A tap (17.3, 18.2): [by] its phone's tap, [a] that phone's tap before it, still unanswered when this one was made. */
        sealed interface Tapping : Command {
            val by: Tapped
            val a: Long?
        }

        /**
         * A Next, Previous or SEEK ([action]) from [c] at [positionMs] (a SEEK's, where it was dragged) of the state [o] its
         * phone saw; [allowed] whether the host's gate ([campControls]) lets its phone in at the fold (18.11).
         */
        data class Tap(override val by: Tapped, override val a: Long?, val action: CampAction, val o: Long, val c: Start?, val positionMs: Long, val allowed: Boolean = true) : Tapping

        /** A pick of [id] at [positionMs]; [allowed] as a [Tap]'s. */
        data class Pick(override val by: Tapped, override val a: Long?, val id: Long, val positionMs: Long = 0, val allowed: Boolean = true) : Tapping

        /** The host's Skip answer to a member's ask (18.11): its own Next from [asked], the start playing when the member asked. */
        data class Skip(override val by: Tapped, override val a: Long?, val asked: Start) : Tapping

        data class PlayNow(override val by: Tapped, override val a: Long?, val songs: List<Entry>) : Tapping

        data class Remove(override val by: Tapped, override val a: Long?, val id: Long) : Tapping

        /** [songs] (the timeline gives their ids) after the cursor's earlier Play next ones ([next]), else at the end before Autoplay's. */
        data class Add(val songs: List<Entry>, val next: Boolean) : Command

        data class Move(val id: Long, val beforeId: Long?) : Command

        data class Shuffle(val seed: Long) : Command

        data object Unshuffle : Command

        data object PauseAll : Command

        data object ResumeAll : Command

    /** The host's Play, or a member's CONTROL PLAY. */
        data object Play : Command

        data object End : Command

        data class Length(val id: Long, val ms: Long) : Command

        data class Hashed(val id: Long, val hash: String) : Command

        /** Entry [id]'s read failed or stuck past HASH_STUCK_MS. */
        data class Unreadable(val id: Long) : Command
    }

    /**
     * This timeline with [command] folded at the server's time [serverNow] (section 3), a start stamped [lead] past
     * COALESCE_MS: moved on to [serverNow] first ([rebased]), then changed, then [settled]. A tap is folded once (a resend is
     * answered as before, 18.2) and logged with its outcome. [rev] rises when the place, the order, a hash, a length or the
     * mode changed. Once ENDED nothing changes.
     */
    fun apply(command: Command, serverNow: Long, lead: Long): Timeline {
        if (mode == Mode.ENDED || command is Command.Tapping && taps.any { it.by == command.by }) return this
        val now = rebased(serverNow)
        val stamp = serverNow + Camp.COALESCE_MS + lead
        val changed = when (command) {
            is Command.Tapping -> now.tapped(command, serverNow, stamp)
            is Command.Add -> now.added(command.songs, command.next, serverNow, stamp).first
            is Command.Move -> now.reordered(command.id, command.beforeId)
            is Command.Shuffle -> now.shuffled(command.seed)
            Command.Unshuffle -> now.restored()
            Command.PauseAll -> now.paused(serverNow)
            Command.ResumeAll -> if (now.mode == Mode.PAUSED_ALL) now.resumed(stamp) else now
            Command.Play -> when (now.mode) {
                Mode.PAUSED_ALL -> now.resumed(stamp)
                Mode.RAN_OUT -> now.entries.lastOrNull { !it.gone }?.let { now.movedTo(it, 0, serverNow, stamp) } ?: now
                else -> now
            }
            Command.End -> now.copy(mode = Mode.ENDED, pending = null, held = null, resumes = false)
            is Command.Length -> now.lengthened(command.id, command.ms, serverNow)
            is Command.Hashed -> now.hashed(command.id, command.hash)
            is Command.Unreadable -> now.unreadable(command.id, serverNow, stamp)
        }
        val settled = if (changed.mode == Mode.ENDED) changed else changed.settled(now, serverNow, stamp, lead)
        val moved = settled.entries != now.entries || settled.mode != now.mode || settled.current != now.current || settled.pending != now.pending
        return settled.copy(rev = if (moved) rev + 1 else rev).pruned(serverNow)
    }

    /**
     * What a send at [serverNow] says (section 6), the rest of [template] as it is: with a start waiting (a resume's too), its
     * target at its place and its start time, as today's wire has it (Camp.kt:62-69); else the current song at its place now. After it, the
     * contiguous run of hashed songs, never past one not hashed yet (section 4). A song that ended with none to walk into
     * (a boundary wait, the last one, a removed song paused, 15.3) goes pinned at its end with none after it, so every phone
     * waits silent past it.
     */
    fun at(serverNow: Long, template: Message.CampState): Sent {
        val now = rebased(serverNow)
        val place = now.pending ?: now.current
        val entry = place?.let { now.entry(it.entryId) }
        val k = taps.groupBy { it.by.phone }.mapValues { (_, records) -> records.last().let { Answer(it.by.t, it.outcome) } }
        val stopped = template.copy(seq = seq, serverMs = serverNow, startMs = null, positionMs = 0, playing = now.mode != Mode.PAUSED_ALL, ended = now.mode == Mode.ENDED)
        if (place == null || entry == null) return Sent(stopped.copy(song = null, hash = null, fileId = null, next = emptyList()), null, 0, emptyList(), rev, k)
        val positionMs = now.msOf(place, serverNow)
        // A removed song sounds on only while it runs behind a move held (14.3); else it stands at its end like a boundary wait.
        val ended = now.mode == Mode.RAN_OUT || entry.gone && (now.mode != Mode.PLAYING || now.held == null || place.atMs > serverNow) || entry.card.durationMs in 1..positionMs
        val window = if (ended) emptyList() else now.entries.dropWhile { it.id != entry.id }.drop(1).filterNot { it.gone }.takeWhile { it.hash != null }.take(Messages.CAMP_NEXT_MAX)
        val state = stopped.copy(
            startMs = place.atMs.takeIf { now.mode == Mode.PLAYING && it > serverNow },
            positionMs = if (ended) entry.card.durationMs else positionMs,
            song = entry.card,
            hash = entry.hash,
            fileId = null,
            by = entry.by,
            favourite = entry.favourite,
            next = window.mapNotNull { next -> next.hash?.let { CampSong(next.card, it, next.by, next.favourite) } },
        )
        return Sent(state, entry.id, place.n, window.map { it.id }, rev, k)
    }

    /** The timeline once a send went: [seq] one higher, and every tap folded and out of the held-move slot shown at it (17.3). */
    fun sent(): Timeline = copy(seq = seq + 1, taps = taps.map { if (it.shownAt == null && it.outcome != Outcome.HELD) it.copy(shownAt = seq + 1) else it })

    /**
     * This timeline moved on to [serverNow]: a start whose time came begun, then natural walks from the current place, each
     * song starting as the one before it ends, one start more each (18.1). The walk stops at a song not hashed yet (the
     * boundary wait, section 4) and at a removed song (its move on waits in the slot); past the last song the Camp runs out,
     * pinned at its end. Only while playing; a removed song no longer current leaves the entries.
     */
    fun rebased(serverNow: Long): Timeline {
        if (mode != Mode.PLAYING) return this
        var now = pending?.takeIf { serverNow >= it.atMs }?.let { copy(current = it, pending = null) } ?: this
        while (now.pending == null) {
            val place = now.current ?: break
            val entry = now.entry(place.entryId) ?: break
            val lengthMs = entry.card.durationMs
            val endsAt = place.atMs + lengthMs - place.positionMs
            if (lengthMs <= 0 || serverNow < endsAt || entry.gone) break
            val next = now.after(entry.id)
            if (next == null) {
                now = now.copy(mode = Mode.RAN_OUT, current = place.copy(positionMs = lengthMs, atMs = endsAt))
                break
            }
            if (next.hash == null) break
            now = now.copy(current = Place(next.id, place.n + 1, 0, endsAt, from = place.start), starts = maxOf(now.starts, place.n + 1))
        }
        return now.copy(entries = now.entries.filterNot { it.gone && it.id != now.current?.entryId })
    }

    /** The place this timeline names (17.3): the held target, else the pending start, else the current place. Read it rebased. */
    val named: Place? get() = held?.place ?: pending ?: current

    /** Where the [named] place is at [serverNow]: running only for the current place while playing. */
    fun namedMs(serverNow: Long): Long = named?.let { msOf(it, serverNow) } ?: 0

    /** Where [place] is at [serverNow]: the current place runs from its time while playing (standing till a time to come); any other stands. */
    private fun msOf(place: Place, serverNow: Long): Long = if (place === current && mode == Mode.PLAYING) place.positionMs + (serverNow - place.atMs).coerceAtLeast(0) else place.positionMs

    private fun entry(id: Long): Entry? = entries.firstOrNull { it.id == id }

    /** Entry [id] while it is still in the Camp (not removed). */
    private fun live(id: Long): Entry? = entries.firstOrNull { it.id == id && !it.gone }

    /** The song after [id] in play order, removed ones passed over. */
    private fun after(id: Long): Entry? = entries.dropWhile { it.id != id }.drop(1).firstOrNull { !it.gone }

    /** Where the cursor stands in [entries] (section 3): at the song the room names; -1 with none. */
    private fun cursor(): Int = entries.indexOfFirst { it.id == named?.entryId }

    /** What a move to this song is at its fold: held till its hash, else applied. */
    private val Entry.outcome: Outcome get() = if (hash == null) Outcome.HELD else Outcome.APPLIED

    /** Tap [command] folded (17.3, 18.2-18.5, 18.9): its base, then the checks in their order; its outcome logged with it. */
    private fun tapped(command: Command.Tapping, serverNow: Long, stamp: Long): Timeline {
        val named = named
        val namedAt = namedMs(serverNow)
        fun Timeline.logged(outcome: Outcome, base: Start? = named?.start, baseMs: Long = namedAt, target: Start? = null, targetMs: Long = 0, move: Boolean = false, cut: Boolean = false) =
            copy(taps = taps + Record(command.by, outcome, base, baseMs, target, targetMs, move, cut, serverNow))
        return when (command) {
            // A pick, a playNow and a remove are based on the start the room names at the fold, never duplicates (18.5).
            is Command.Pick -> {
                if (!command.allowed) return logged(Outcome.NOT_ALLOWED)
                val entry = live(command.id) ?: return logged(Outcome.GONE)
                movedTo(entry, command.positionMs, serverNow, stamp).logged(entry.outcome, target = Start(entry.id, starts + 1), move = true)
            }
            is Command.PlayNow -> {
                val (added, first) = added(command.songs, next = true, serverNow, stamp)
                // One that adds nothing (no songs, the queue full) changes nothing, and says so (18.13).
                val entry = first?.let { added.entry(it) } ?: return logged(Outcome.ALREADY_THERE)
                val picked = added.movedTo(entry, 0, serverNow, stamp)
                (if (picked.mode == Mode.PAUSED_ALL) picked.resumed(stamp) else picked).logged(entry.outcome, target = Start(entry.id, added.starts + 1), move = true)
            }
            is Command.Remove -> {
                val entry = live(command.id) ?: return logged(Outcome.GONE)
                val waited = held?.place?.takeIf { it.entryId == entry.id } ?: pending?.takeIf { it.entryId == entry.id }
                if (waited != null) return retargeted(waited, Outcome.LAST, serverNow, stamp).without(entry.id).logged(Outcome.APPLIED)
                val current = current
                if (current?.entryId != entry.id || pending != null || held != null || mode == Mode.RAN_OUT) return without(entry.id).logged(Outcome.APPLIED)
                // The song playing removed: the room moves on to the song after it, a move from the start named (section 3, 17.3).
                val next = after(entry.id) ?: return without(entry.id).copy(mode = Mode.RAN_OUT, current = current.copy(positionMs = entry.card.durationMs, atMs = serverNow)).logged(Outcome.APPLIED, move = true, cut = true)
                val start = Place(next.id, starts + 1, 0, serverNow)
                val cut = without(entry.id).copy(starts = start.n)
                (if (next.hash == null) cut.copy(held = Held(start, cut = true)) else cut.began(start, serverNow, stamp)).logged(next.outcome, target = start.start, move = true, cut = true)
            }
            // Ask to skip is no tap; the host's Skip is its own Next from the start playing when asked, while that one plays (18.11).
            is Command.Skip -> {
                val playing = current
                if (playing == null || command.asked != playing.start) return logged(Outcome.STALE, command.asked, 0)
                tapped(Command.Tap(command.by, null, CampAction.NEXT, seq, command.asked, msOf(playing, serverNow)), serverNow, stamp)
            }
            is Command.Tap -> {
                if (command.action == CampAction.PLAY || command.action == CampAction.PAUSE) return this
                // The host's gate at the fold (18.11): a tap it does not let in changes nothing.
                if (!command.allowed) return logged(Outcome.NOT_ALLOWED, command.c, command.positionMs)
                // A tap made before its phone's tap [Command.Tapping.a] was answered goes on from that tap's record (18.2),
                // or from its own face when that tap was not let in (18.11).
                val record = command.a?.let { a -> taps.lastOrNull { it.by == Tapped(command.by.phone, a) } }
                if (command.a != null && (record == null || record.outcome.dropped)) return logged(Outcome.CHAIN, null, 0)
                val chained = record?.takeUnless { it.outcome == Outcome.NOT_ALLOWED }
                val went = chained?.target?.takeIf { chained.outcome == Outcome.HELD || chained.outcome == Outcome.APPLIED || chained.outcome == Outcome.DUPLICATE }
                val base = if (chained == null) command.c else went ?: chained.base
                val baseMs = if (chained == null) command.positionMs else if (went != null) chained.targetMs else chained.baseMs
                fun no(outcome: Outcome) = logged(outcome, base, baseMs)
                if (base == null) return no(Outcome.GONE)
                val stale = base != named?.start && base != named?.from
                if (chained == null && command.o < logFrom && stale) return no(Outcome.STALE)
                val entry = live(base.entryId) ?: return no(Outcome.GONE)
                if (command.action == CampAction.SEEK) {
                    if (mode == Mode.RAN_OUT || base != named?.start) return no(Outcome.NOT_NAMED)
                    val lengthMs = entry.card.durationMs
                    val x = if (lengthMs > 0) command.positionMs.coerceIn(0, lengthMs - 1) else command.positionMs.coerceAtLeast(0)
                    return seeked(x, serverNow, stamp).logged(Outcome.APPLIED, base, baseMs, base, x)
                }
                // P1: the first move from this start by another phone, one this phone had not seen yet, wins.
                taps.firstOrNull { it.by.phone != command.by.phone && it.move && it.base == base && (it.outcome == Outcome.HELD || it.outcome == Outcome.APPLIED) && (it.shownAt ?: Long.MAX_VALUE) > command.o }
                    ?.let { return logged(Outcome.DUPLICATE, base, baseMs, it.target, it.targetMs) }
                if (chained == null && stale) return no(Outcome.STALE)
                val to = solo(entry, command.action, baseMs) ?: return no(Outcome.LAST)
                if (to.id == named?.entryId && named.from == base) return no(Outcome.ALREADY_THERE)
                movedTo(to, 0, serverNow, stamp).logged(to.outcome, base, baseMs, Start(to.id, starts + 1), move = true)
            }
        }
    }

    /** Where a phone alone goes (P2): Next to the song after [entry] (an ended one's waiting song passed over too), Previous to [entry]'s start past 3 s, else to the song before. */
    private fun solo(entry: Entry, action: CampAction, positionMs: Long): Entry? {
        val songs = entries.filterNot { it.gone }
        val at = songs.indexOf(entry)
        val ended = entry.card.durationMs in 1..positionMs
        return when {
            action == CampAction.NEXT -> songs.getOrNull(at + if (ended) 2 else 1)
            ended || positionMs > Camp.PREVIOUS_RESTARTS_MS -> entry
            else -> songs.getOrNull(at - 1) ?: entry
        }
    }

    /** The named place at [positionMs], its start kept (18.1): a held one still held, a running or waiting one stamped, a paused one paused there. */
    private fun seeked(positionMs: Long, serverNow: Long, stamp: Long): Timeline {
        val held = held
        val pending = pending
        return when {
            held != null -> copy(held = held.copy(place = held.place.copy(positionMs = positionMs)))
            pending != null -> copy(pending = pending.copy(positionMs = positionMs, atMs = stamp))
            mode == Mode.PAUSED_ALL -> copy(current = current?.copy(positionMs = positionMs, atMs = serverNow))
            else -> copy(pending = current?.copy(positionMs = positionMs, atMs = stamp))
        }
    }

    /**
     * A user move to [entry] at [positionMs] (section 3, 4): its start numbered now (18.1), the move held before it replaced
     * (18.3); a hashed song a stamped start (the paused place while paused), one not hashed yet the held move while the song
     * playing plays on (a stamped move to another song called off; a stamped seek or resume of the song playing kept).
     */
    private fun movedTo(entry: Entry, positionMs: Long, serverNow: Long, stamp: Long): Timeline {
        val place = Place(entry.id, starts + 1, positionMs, serverNow)
        val numbered = (held?.let { answered(it.place.start, Outcome.REPLACED) } ?: this).copy(starts = place.n, held = null)
        return if (entry.hash != null) numbered.began(place, serverNow, stamp) else numbered.copy(held = Held(place), pending = pending?.takeIf { it.start == current?.start })
    }

    /** [place] begun: a start stamped for [stamp] (a resume waiting on it too, the paused song standing till then), or the paused place while paused for everyone. */
    private fun began(place: Place, serverNow: Long, stamp: Long): Timeline =
        if (mode == Mode.PAUSED_ALL && !resumes) {
            copy(current = place.copy(atMs = serverNow), pending = null)
        } else {
            copy(mode = Mode.PLAYING, current = if (mode == Mode.PAUSED_ALL) current?.copy(atMs = stamp) else current, pending = place.copy(atMs = stamp), resumes = false)
        }

    /** resumeAll (section 3, 4): the paused place stamped; with a move held, it waits for that move, so one start plays it. */
    private fun resumed(stamp: Long): Timeline = if (held != null) copy(resumes = true) else copy(mode = Mode.PLAYING, current = current?.copy(atMs = stamp), resumes = false)

    /**
     * pauseAll (section 3, 4, 13.1, 15.3): paused for everyone at the live place (a song past its end at its end), or on a
     * stamped start's target; a tap's held move dropped, a removed song's move on kept. Paused already, a resume waiting
     * is called off.
     */
    private fun paused(serverNow: Long): Timeline {
        if (mode != Mode.PLAYING) return copy(resumes = false)
        val held = held
        val kept = if (held == null || held.cut) this else copy(held = null).answered(held.place.start, Outcome.PAUSE_ALL)
        val place = pending ?: current?.let { place ->
            val lengthMs = entry(place.entryId)?.card?.durationMs ?: 0
            place.copy(positionMs = msOf(place, serverNow).let { if (lengthMs > 0) minOf(it, lengthMs) else it })
        }
        return kept.copy(mode = Mode.PAUSED_ALL, current = place?.copy(atMs = serverNow), pending = null)
    }

    /**
     * A length for [id] (section 7, 14.8), kept on its card. For the song playing with no start stamped: at or below its live
     * place it ends now ([settled] starts the song after it); a later one only before its last BOUNDARY_MS, so the place
     * never jumps back.
     */
    private fun lengthened(id: Long, ms: Long, serverNow: Long): Timeline {
        val entry = live(id)?.takeIf { ms > 0 } ?: return this
        val relengthed = copy(entries = entries.map { if (it.id == id) it.copy(card = it.card.copy(durationMs = ms)) else it })
        val place = current?.takeIf { it.entryId == id && pending == null && mode == Mode.PLAYING } ?: return relengthed
        val liveMs = msOf(place, serverNow)
        val lengthMs = entry.card.durationMs
        return when {
            ms <= liveMs -> relengthed.copy(current = place.copy(positionMs = ms, atMs = serverNow))
            lengthMs <= 0 || liveMs < lengthMs - CampFollower.BOUNDARY_MS -> relengthed
            else -> this
        }
    }

    /**
     * [id]'s hash read (section 4), on its card. One equal to a song after the one playing that a member added later drops that
     * later one, or this one when the later one is the move the room waits on (F3 N-11, O4 N6). What it starts, [settled]
     * says.
     */
    private fun hashed(id: Long, hash: String): Timeline {
        live(id) ?: return this
        val read = copy(entries = entries.map { if (it.id == id) it.copy(hash = hash) else it })
        val twins = read.entries.dropWhile { it.id != current?.entryId }.drop(1).filter { !it.gone && it.hash == hash }
        val later = twins.getOrNull(1)?.takeIf { twins.any { it.id == id } && it.by != null && it.by != host } ?: return read
        val drop = if (later.id == held?.place?.entryId || later.id == pending?.entryId) twins[0].id else later.id
        return read.copy(entries = read.entries.filterNot { it.id == drop })
    }

    /** [id] cannot be read (section 4, 18.9): the held move on it moves on to the song after it; the song playing ends now; any other leaves. */
    private fun unreadable(id: Long, serverNow: Long, stamp: Long): Timeline {
        live(id) ?: return this
        val place = held?.place?.takeIf { it.entryId == id } ?: return without(id)
        return retargeted(place, Outcome.READ_FAILED, serverNow, stamp).without(id)
    }

    /**
     * The move waiting on [place] (held, or a stamped start) once its song is removed or cannot be read (section 3, 4, 13.1,
     * 18.9): on to the song after it from 0, a stamped start keeping its time, the move's record going with it; with none
     * after it the move ends, its record [why]. A start no tap made (a seek or resume of the song playing, a move on after
     * one ended) only goes on to a song already read; else it is called off and [settled] finds the wait.
     */
    private fun retargeted(place: Place, why: Outcome, serverNow: Long, stamp: Long): Timeline {
        val next = after(place.entryId)
        val moving = place.start != current?.start
        val slot = held?.takeIf { it.place === place }
        val cleared = copy(held = held?.takeUnless { it === slot }, pending = pending?.takeUnless { it === place })
        val tapped = slot != null || moving && taps.any { it.move && it.target == place.start }
        if (next == null || next.hash == null && !tapped) return if (moving) cleared.answered(place.start, why) else cleared
        val to = Place(next.id, starts + 1, 0, if (place === pending) place.atMs else serverNow)
        val numbered = cleared.copy(starts = to.n).let { if (moving) it.answered(place.start, next.outcome, to.start) else it }
        return when {
            next.hash == null -> numbered.copy(held = Held(to, slot?.cut ?: taps.any { it.cut && it.target == place.start }))
            place === pending -> numbered.copy(pending = to)
            else -> numbered.began(to, serverNow, stamp)
        }
    }

    /**
     * The log once the move to [start] came to [outcome] (and on to [to], a retarget, 18.9): its record, and the duplicates
     * of it (they chain from its target, 18.2), follow.
     */
    private fun answered(start: Start, outcome: Outcome, to: Start? = null): Timeline = copy(
        taps = taps.map {
            when {
                it.target != start -> it
                it.move && (it.outcome == Outcome.HELD || it.outcome == Outcome.APPLIED) -> it.copy(outcome = outcome, target = to ?: start)
                it.outcome == Outcome.DUPLICATE -> it.copy(target = to ?: start)
                else -> it
            }
        },
    )

    /** The entries without [id]; the song playing, removed, stays as a gone one until the room moves on from it (section 3). */
    private fun without(id: Long): Timeline =
        if (id == current?.entryId) copy(entries = entries.map { if (it.id == id) it.copy(gone = true) else it }) else copy(entries = entries.filterNot { it.id == id })

    /**
     * [songs] added (section 3, 5.6), ids given from [nextId]: with Play next ([next]) after the cursor and its earlier Play
     * next songs, a song already coming moving there; else at the end before the songs Autoplay fed, a song already coming
     * staying where it is. Up to CAMP_QUEUE_MAX. Run out, the room plays on from the first added ([settled]; with none
     * before, its first start). With the id of the first song placed.
     */
    private fun added(songs: List<Entry>, next: Boolean, serverNow: Long, stamp: Long): Pair<Timeline, Long?> {
        val cursor = cursor()
        val coming = entries.drop(cursor + 1).filterNot { it.gone }
        var id = nextId
        var room = CAMP_QUEUE_MAX - entries.count { !it.gone }
        val going = songs.mapNotNull { song ->
            val twin = coming.firstOrNull { song.hash != null && it.hash == song.hash }
            when {
                twin != null -> twin.takeIf { next }?.copy(playNext = true)
                room-- > 0 -> song.copy(id = id++, playNext = next, gone = false)
                else -> null
            }
        }
        val first = going.firstOrNull() ?: return this to null
        val rest = entries.filterNot { entry -> going.any { it.id == entry.id } }
        val fed = rest.drop(cursor + 1).indexOfFirst { it.fed }.takeIf { it >= 0 && songs.none { song -> song.fed } }
        val at = if (next) cursor + 1 + rest.drop(cursor + 1).takeWhile { it.playNext }.size else fed?.let { cursor + 1 + it } ?: rest.size
        val placed = copy(entries = rest.take(at) + going + rest.drop(at), nextId = id)
        val playing = when {
            mode != Mode.RAN_OUT -> placed
            current == null -> placed.movedTo(first, 0, serverNow, stamp)
            else -> placed.copy(mode = Mode.PLAYING)
        }
        return playing to first.id
    }

    /** [id] moved before [beforeId] (to the end with none), among the songs still to come only (section 3): never the song named. */
    private fun reordered(id: Long, beforeId: Long?): Timeline {
        val cursor = cursor()
        val at = entries.indexOfFirst { it.id == id && !it.gone }
        if (at <= cursor) return this
        val rest = entries - entries[at]
        val to = if (beforeId == null) rest.size else rest.indexOfFirst { it.id == beforeId }
        if (to <= cursor) return this
        return copy(entries = rest.take(to) + entries[at] + rest.drop(to))
    }

    /** The songs still to come shuffled by [seed], Play next ones first, the order before kept to undo (section 3, as Queues.toggleShuffle). */
    private fun shuffled(seed: Long): Timeline {
        if (mode == Mode.RAN_OUT) return this
        val cursor = cursor()
        val (waiting, rest) = entries.drop(cursor + 1).partition { it.playNext }
        return copy(entries = entries.take(cursor + 1) + waiting + rest.shuffled(Random(seed)), unshuffled = unshuffled ?: entries.map { it.id })
    }

    /** Shuffle undone (section 3, as Queues.toggleShuffle): the order before for the songs in it; ones added since after the cursor if Play next, else at the end. */
    private fun restored(): Timeline {
        val order = unshuffled?.takeIf { mode != Mode.RAN_OUT } ?: return this
        val extras = entries.filterNot { it.id in order }
        val list = order.mapNotNull { entry(it) } + extras.filterNot { it.playNext }
        val at = list.indexOfFirst { it.id == named?.entryId }
        return copy(entries = list.take(at + 1) + extras.filter { it.playNext } + list.drop(at + 1), unshuffled = null)
    }

    /**
     * After a command (section 4, 13.1, 14.3): a held move whose song is read now begins. With no start stamped, a removed
     * song (no tap's move held behind it) or one that ended now (a short length; a song read, or edited in, past its
     * boundary) moves on to the song after it: a stamped start (the paused place while paused), silent till that song is
     * read, or run out when a removed one has none after it. A change to the song after the one playing inside the last
     * max([lead] + COALESCE_MS, READS_AHEAD_MS) before its boundary makes that boundary a stamped start, never a walk the
     * players may already have read past. A resume waiting on a move that was dropped resumes.
     */
    private fun settled(before: Timeline, serverNow: Long, stamp: Long, lead: Long): Timeline {
        held?.takeIf { entry(it.place.entryId)?.hash != null }?.let { read ->
            return copy(held = null).answered(read.place.start, Outcome.APPLIED).began(read.place, serverNow, stamp).settled(before, serverNow, stamp, lead)
        }
        val place = current
        val entry = place?.let { entry(it.entryId) }
        if (place == null || entry == null || pending != null || mode == Mode.RAN_OUT) return rebased(serverNow)
        val lengthMs = entry.card.durationMs
        val next = after(entry.id)
        if (entry.gone && held == null || !entry.gone && lengthMs in 1..msOf(place, serverNow)) {
            if (next?.hash != null) {
                // A natural walk, read late or onto a removed song's successor: it names where it walked from (18.4).
                val start = Place(next.id, starts + 1, 0, serverNow, from = place.start)
                val moved = if (mode == Mode.PAUSED_ALL) copy(current = start) else copy(pending = start.copy(atMs = stamp))
                return moved.copy(starts = start.n).settled(before, serverNow, stamp, lead)
            }
            if (next == null && entry.gone) return copy(mode = Mode.RAN_OUT, current = place.copy(positionMs = lengthMs, atMs = serverNow), resumes = false)
        }
        if (resumes && held == null) return resumed(stamp)
        val boundary = place.atMs + lengthMs - place.positionMs
        val was = before.after(entry.id)
        val late = mode == Mode.PLAYING && !entry.gone && lengthMs > 0 && before.current?.entryId == entry.id && serverNow < boundary &&
            serverNow >= boundary - maxOf(lead + Camp.COALESCE_MS, READS_AHEAD_MS)
        if (late && next?.hash != null && (was?.id != next.id || was.hash == null)) {
            return copy(pending = Place(next.id, starts + 1, 0, maxOf(stamp, boundary), from = place.start), starts = starts + 1)
        }
        return rebased(serverNow)
    }

    /** The log past LOG_MS dropped (16.1), each phone's last answer kept for `k`; [logFrom] rises past every send that showed one dropped. */
    private fun pruned(serverNow: Long): Timeline {
        val last = taps.groupBy { it.by.phone }.values.map { it.last() }
        val (old, kept) = taps.partition { it.foldedAt + LOG_MS <= serverNow && it.shownAt != null && it !in last }
        if (old.isEmpty()) return this
        return copy(taps = kept, logFrom = maxOf(logFrom, old.maxOf { it.shownAt ?: 0 }))
    }

    companion object {
        /** The most songs a Camp holds (5.6); an add past it keeps what fits. */
        const val CAMP_QUEUE_MAX: Int = 500

        /** A folded tap stays in the log this long (16.1), enough for any tap still on its way. */
        const val LOG_MS: Long = 60_000

        /** A Camp started on [songs], the one at [playing] playing at [positionMs] at [serverNow], its first start (5.1); none: it has run out. */
        fun started(host: String, songs: List<Entry>, playing: Int, positionMs: Long, serverNow: Long): Timeline {
            val ids = (songs.maxOfOrNull { it.id } ?: 0) + 1
            val first = songs.getOrNull(playing) ?: return Timeline(host, songs, nextId = ids)
            return Timeline(host, songs, Mode.PLAYING, Place(first.id, 1, positionMs, serverNow), starts = 1, nextId = ids)
        }

        /**
         * A new host's timeline from the [last] send it took (5.2): its songs and their ids, start numbers going on from
         * its `cn`, new ids above the highest; [rev] and [seq] as the new host goes on from them, the log empty and whole
         * from its first own seq. A start still waiting stays as the wire had it, with nothing running; a song that ended
         * with nothing after it ran out, or stays paused on it when paused for everyone (16.4).
         */
        fun rebuilt(host: String, last: Sent, seq: Long, rev: Long, serverNow: Long): Timeline {
            val state = last.state
            val c = last.c
            val entries = if (state.song == null || c == null) {
                emptyList()
            } else {
                listOf(Entry(c, state.song, state.hash, state.by, state.favourite)) + state.next.zip(last.ids) { next, id -> Entry(id, next.song, next.hash, next.by, next.favourite) }
            }
            val rebuilt = Timeline(host, entries, rev = rev, seq = seq, starts = last.cn, nextId = (entries.maxOfOrNull { it.id } ?: 0) + 1, logFrom = seq + 1)
            if (c == null) return rebuilt
            state.startMs?.takeIf { serverNow < it }?.let { return rebuilt.copy(mode = Mode.PLAYING, pending = Place(c, last.cn, state.positionMs, it)) }
            val place = campPlace(state, serverNow)
            if (place == null) {
                val end = entries.last()
                return rebuilt.copy(mode = if (state.playing) Mode.RAN_OUT else Mode.PAUSED_ALL, current = Place(end.id, last.cn + entries.lastIndex, end.card.durationMs, serverNow), starts = last.cn + entries.lastIndex)
            }
            val n = last.cn + place.index
            val from = entries.getOrNull(place.index - 1)?.let { Start(it.id, n - 1) }
            return rebuilt.copy(mode = if (state.playing) Mode.PLAYING else Mode.PAUSED_ALL, current = Place(entries[place.index].id, n, place.positionMs, serverNow, from), starts = n)
        }
    }
}
