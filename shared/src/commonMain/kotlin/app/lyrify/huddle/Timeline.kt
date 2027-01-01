package app.lyrify.huddle

import app.lyrify.audio.READS_AHEAD_MS
import kotlin.math.abs
import kotlin.random.Random

/**
 * A Camp's one authoritative timeline (KJB 4.4, camp-timeline/design-v11.md): a pure value the hosting phone's Camp owns.
 * Every phone, the host's too, plays the Camp from what the host sends of it ([at]); people change it only with
 * [Command]s, folded here ([apply]); no player is ever read. A new file: nothing before 4.4 is a pure timeline (the host's
 * Camp reads its own player, Camp.kt:1016), and tl1 builds it, with the checker that proves its tap rule
 * (TimelineCheckTest), before any wire or player uses it.
 *
 * [entries] in play order, the ones played kept for Previous; [current] the place playing (ran out, the last song's end;
 * none while a start waits with nothing playing); [pending] a stamped start; [held] the one held-move slot (section 4, 13.1),
 * a move whose song is not hashed yet, waiting for its hash. [rev] rises with every change to the place, the
 * order or the mode; [seq] with every send. [starts] is the last start number given (18.1). [taps] is the log of every tap
 * folded (17.3, 18.2), from [logFrom] on, the seq the log is whole from. [host] is the hosting phone's id.
 *
 * There is no pause for everyone (18.14): the Camp always runs on by the clock. A Pause on any phone, the host's too, only
 * silences that phone, and its Play rejoins at the live place ([at]), silence once run out (18.15); no pause or play is
 * ever a command here.
 */
data class Timeline(
    val host: String,
    val entries: List<Entry> = emptyList(),
    val mode: Mode = Mode.RAN_OUT,
    val current: Place? = null,
    val pending: Place? = null,
    val held: Place? = null,
    val rev: Long = 0,
    val seq: Long = 0,
    val starts: Long = 0,
    val nextId: Long = 1,
    val taps: List<Record> = emptyList(),
    val logFrom: Long = 0,
    val unshuffled: List<Long>? = null,
) {
    enum class Mode { PLAYING, RAN_OUT, ENDED }

    /**
     * One song of the Camp: its [id] for the Camp's life (never reused), its [card] (its length included), its audio's
     * [hash] once read (null till then), who added it ([by]) and whether it is their [favourite], [fed] by Autoplay,
     * [playNext] while a Play next song still waits its turn, [gone] while a removed song still plays as the current, and
     * [measured] once a phone's player named its length (section 7); its [dedication] (4.5, social). [own], where [by] does
     * not tell whether this phone's user chose it: false for one others chose in the queue their Camp began with, true for
     * a friend's they played next. Never sent.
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
        val measured: Boolean = false,
        val dedication: CampDedication? = null,
        val own: Boolean? = null,
    ) {
        /** Whether the user of this phone ([self]) chose it. */
        fun chosenBy(self: String): Boolean = own ?: (by == self && !fed)
    }

    /** One beginning of an entry (17.1, 18.1): its [entryId] and its start number [n]. */
    data class Start(val entryId: Long, val n: Long)

    /**
     * A place on the timeline: entry [entryId] in its start [n], at [positionMs] at the server's time [atMs] and running from
     * then (a pending start, from then on). [from] is the start it was reached from by a natural walk, null for a stamped
     * one; [fromOut] when that start is the one the room ran out on, the walk an add started (18.23 item 4).
     */
    data class Place(val entryId: Long, val n: Long, val positionMs: Long, val atMs: Long, val from: Start? = null, val fromOut: Boolean = false) {
        val start: Start get() = Start(entryId, n)
    }

    /** A tap of [phone]'s, its [t]th (18.2). */
    data class Tapped(val phone: String, val t: Long)

    /**
     * What came of a tap (17.3, 18.3): held or applied, a no-op with its reason, or dropped with its reason. A tap that rode a
     * start (a scrub of it) takes the fate of that start, even after it moved the room, and a move a remove ends with nothing
     * after it keeps LAST (P7; 18.13 Q3, 18.26 item 3).
     */
    enum class Outcome {
        HELD, APPLIED,
        DUPLICATE, NOT_NAMED, ALREADY_THERE, GONE, STALE, NOT_ALLOWED, LAST,
        READ_FAILED, REPLACED, HAND_OVER, CHAIN;

        val noOp: Boolean get() = this in DUPLICATE..LAST
        val dropped: Boolean get() = this >= READ_FAILED
    }

    /**
     * A folded tap in the log ([taps]): its [outcome], the [base] it was judged from (at [baseMs]), and the [target] it moved
     * the room to (at [targetMs]; a duplicate's, the winner's). [move] while it is a user move another phone's tap on the
     * same base duplicates (17.3); [shownAt] the seq of the first send that showed it; [toward] the song a tap that changed
     * nothing (STALE, ALREADY_THERE) would have led to on a phone alone, for a tap chained on it (18.16).
     */
    data class Record(
        val by: Tapped,
        val outcome: Outcome,
        val base: Start? = null,
        val baseMs: Long = 0,
        val target: Start? = null,
        val targetMs: Long = 0,
        val move: Boolean = false,
        val foldedAt: Long = 0,
        val shownAt: Long? = null,
        val toward: Long? = null,
    )

    /** A phone's last folded tap and its outcome, HELD while a move of that phone is held, as every send tells it (`k`, 17.3, 18.18). */
    data class Answer(val t: Long, val outcome: Outcome)

    /**
     * One send of the timeline (section 6): [state] in today's wire form, the entry it names ([c], `c`) in its start [cn],
     * the ids of its next songs ([ids], `i`), [rev], and each phone's last answer ([k]), on the wire as [wire] puts them.
     */
    data class Sent(val state: Message.CampState, val c: Long?, val cn: Long, val ids: List<Long>, val rev: Long, val k: Map<String, Answer>) {
        /** This send as it goes to a phone whose last answer is [answer] (tl2a): its entry, start, ids and rev on the state. */
        fun wire(answer: Answer?): Message.CampState =
            state.copy(c = c, cn = cn.takeIf { c != null }, rev = rev, k = answer, next = state.next.zip(ids) { song, id -> song.copy(id = id) })
    }

    /** A change to the timeline (section 3). */
    sealed interface Command {
        /** A tap (17.3, 18.2): [by] its phone's tap, [a] that phone's tap before it, still unanswered when this one was made. */
        sealed interface Tapping : Command {
            val by: Tapped
            val a: Long?
        }

        /**
         * A Next, Previous or SEEK ([action]) from [c] at [positionMs] (a SEEK's, where it was dragged) of the state [o] its
         * phone saw; [allowed] whether the host's gate ([campControls]) lets its phone in at the fold (18.11). A PAUSE or
         * PLAY, an older KJB member's CONTROL, is never let in (18.14). A tap with [a] may show a guess: [c] is then the
         * guessed entry, with no start number of its own, at its guessed place, so only its entry counts (18.21 item 6).
         */
        data class Tap(override val by: Tapped, override val a: Long?, val action: CampAction, val o: Long, val c: Start?, val positionMs: Long, val allowed: Boolean = true) : Tapping

        /** A pick of [id] at [positionMs]; [allowed] as a [Tap]'s. */
        data class Pick(override val by: Tapped, override val a: Long?, val id: Long, val positionMs: Long = 0, val allowed: Boolean = true) : Tapping

        /**
         * The host's Skip answer to a member's ask (18.11): its own Next from [asked], the start playing when the member asked. A
         * host tap with its `t` and [a] like any (18.19 item 2), a later tap may chain on it; [a] never moves its base off [asked] (18.17).
         */
        data class Skip(override val by: Tapped, override val a: Long?, val asked: Start) : Tapping

        data class PlayNow(override val by: Tapped, override val a: Long?, val songs: List<Entry>) : Tapping

        /**
         * A remove of entry [id] from a face showing [c] (only its entry counts, as a [Tap]'s; null from an older KJB, 18.24 item 1); [allowed] as a [Tap]'s,
         * for every remove: the song playing or any other (18.20 items 3 and 8).
         */
        data class Remove(override val by: Tapped, override val a: Long?, val id: Long, val c: Start?, val allowed: Boolean = true) : Tapping

        /** [songs] (the timeline gives their ids) after the cursor's earlier Play next ones ([next]), else at the end before Autoplay's. */
        data class Add(val songs: List<Entry>, val next: Boolean) : Command

        data class Move(val id: Long, val beforeId: Long?) : Command

        data class Shuffle(val seed: Long) : Command

        data object Unshuffle : Command


        data object End : Command

        /** [id]'s length named by the host's player, or by a [member]'s (section 7, tl2b 1b). */
        data class Length(val id: Long, val ms: Long, val member: Boolean = false) : Command

        data class Hashed(val id: Long, val hash: String) : Command

        /** Entry [id]'s read failed or stuck past HASH_STUCK_MS. */
        data class Unreadable(val id: Long) : Command
    }

    /**
     * This timeline with [command] folded at the server's time [serverNow] (section 3), a start stamped [lead] past
     * COALESCE_MS, [seekLead] for a seek in the song playing (a tap's seek, or a Previous back to its start, sync441): moved on to [serverNow] first ([rebased]), then changed, then [settled]. A tap is folded once (a resend is
     * answered as before, 18.2), its phone's taps in order, so one at or below the phone's last logged counter is a resend
     * even once the log dropped its record, or a tap that came after a later one and was never folded: either changes nothing
     * and leaves no record (18.21 item 3); any other is logged with its outcome. [rev] rises when the place, the order, a hash, a length, the
     * mode or who chose a song changed. Once ENDED nothing changes.
     */
    fun apply(command: Command, serverNow: Long, lead: Long, seekLead: Long = lead): Timeline {
        if (mode == Mode.ENDED || command is Command.Tapping && taps.any { it.by.phone == command.by.phone && it.by.t >= command.by.t }) return this
        val now = rebased(serverNow)
        val stamp = serverNow + Camp.COALESCE_MS + lead
        val changed = when (command) {
            is Command.Tapping -> now.tapped(command, serverNow, stamp, serverNow + Camp.COALESCE_MS + seekLead)
            is Command.Add -> now.added(command.songs, command.next).let { (added, first) ->
                // Run out with nothing held, the room plays on from the first added (section 3): a read one is walked to from the song
                // that ended, a walk from run out (18.23 item 4); an unread one, or any with no song before, is a start, held as any cold start (18.19 item 4).
                val entry = first?.takeIf { now.mode == Mode.RAN_OUT && now.held == null }?.let { added.entry(it) }
                when {
                    entry == null -> added
                    now.current == null || entry.hash == null -> added.movedTo(entry, 0, serverNow, stamp)
                    else -> added.copy(mode = Mode.PLAYING, pending = Place(entry.id, now.starts + 1, 0, stamp, from = now.current.start, fromOut = true), starts = now.starts + 1)
                }
            }
            is Command.Move -> now.reordered(command.id, command.beforeId)
            is Command.Shuffle -> now.shuffled(command.seed)
            Command.Unshuffle -> now.restored()
            Command.End -> now.copy(mode = Mode.ENDED, pending = null, held = null)
            is Command.Length -> now.lengthened(command.id, command.ms, command.member, serverNow)
            is Command.Hashed -> now.hashed(command.id, command.hash)
            is Command.Unreadable -> now.unreadable(command.id, serverNow, stamp)
        }
        val settled = if (changed.mode == Mode.ENDED) changed else changed.settled(now, serverNow, stamp, lead)
        val moved = settled.entries != now.entries || settled.mode != now.mode || settled.current != now.current || settled.pending != now.pending
        return settled.copy(rev = if (moved) rev + 1 else rev).pruned(serverNow)
    }

    /**
     * What a send at [serverNow] says (section 6), the rest of [template] as it is, always playing (18.14): with a start waiting, its
     * target at its place and its start time, as today's wire has it (Camp.kt:62-69); else the current song at its place now. After it, the
     * contiguous run of hashed songs, never past one not hashed yet (section 4). A song that ended with none to walk into
     * (a boundary wait, the last one, a removed song no move runs behind, 15.3) goes pinned at its end with none after it, so every phone
     * waits silent past it.
     */
    fun at(serverNow: Long, template: Message.CampState): Sent {
        val now = rebased(serverNow)
        val place = now.pending ?: now.current
        val entry = place?.let { now.entry(it.entryId) }
        // A phone's latest folded tap, HELD while a move of that phone waits in the held slot, so its guess and its next tap's chain keep the hold (18.18).
        val k = taps.groupBy { it.by.phone }.mapValues { (_, records) -> Answer(records.last().by.t, if (records.any { it.outcome == Outcome.HELD }) Outcome.HELD else records.last().outcome) }
        val stopped = template.copy(seq = seq, serverMs = serverNow, startMs = null, positionMs = 0, playing = true, ended = now.mode == Mode.ENDED)
        if (place == null || entry == null) return Sent(stopped.copy(song = null, hash = null, fileId = null, next = emptyList(), dedication = null), null, 0, emptyList(), rev, k)
        val positionMs = now.msOf(place, serverNow)
        // A removed song sounds on only while it runs behind a move held (14.3); else it stands at its end like a boundary wait.
        val ended = now.mode == Mode.RAN_OUT || entry.gone && (now.mode != Mode.PLAYING || now.held == null || place.atMs > serverNow) || entry.card.durationMs in 1..positionMs
        // A removed song lists no next songs: a move waits in the held slot, and no phone walks on alone into a song the host has not started (13.5, 18.16).
        val window = if (ended || entry.gone) emptyList() else now.entries.dropWhile { it.id != entry.id }.drop(1).filterNot { it.gone }.takeWhile { it.hash != null }.take(Messages.CAMP_NEXT_MAX)
        val state = stopped.copy(
            startMs = place.atMs.takeIf { now.mode == Mode.PLAYING && it > serverNow },
            positionMs = if (ended) entry.card.durationMs else positionMs,
            song = entry.card,
            hash = entry.hash,
            fileId = null,
            by = entry.by,
            favourite = entry.favourite,
            dedication = entry.dedication,
            next = window.mapNotNull { next -> next.hash?.let { CampSong(next.card, it, next.by, next.favourite, dedication = next.dedication) } },
        )
        return Sent(state, entry.id, place.n, window.map { it.id }, rev, k)
    }

    /** The timeline once a send went: [seq] one higher, and every tap folded and out of the held-move slot shown at it (17.3). */
    fun sent(): Timeline = copy(seq = seq + 1, taps = taps.map { if (it.shownAt == null && it.outcome != Outcome.HELD) it.copy(shownAt = seq + 1) else it })

    /**
     * How long a send of this timeline, changed from [before] at [serverNow], may wait (14.4): none, unless only songs past the
     * one right after the song playing changed (a later song's hash read); then [HASH_BATCH_MS] at most, and never past the song
     * playing's end, where a walk makes the next of them that song.
     */
    fun sendWithin(before: Timeline, serverNow: Long, template: Message.CampState): Long {
        val was = before.at(serverNow, template)
        val now = at(serverNow, template)
        if (was.state.copy(next = was.state.next.take(1)) != now.state.copy(next = now.state.next.take(1)) || listOf(was.c, was.cn, was.ids.take(1), was.k) != listOf(now.c, now.cn, now.ids.take(1), now.k)) return 0
        val song = now.state.song ?: return 0
        // A song of no known length never ends, and no walk comes.
        if (song.durationMs <= 0) return HASH_BATCH_MS
        return minOf(HASH_BATCH_MS, (now.state.startMs ?: serverNow) - serverNow + song.durationMs - now.state.positionMs).coerceAtLeast(0)
    }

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
    val named: Place? get() = held ?: pending ?: current

    /**
     * The song the host's hasher reads next (section 4): the first not hashed from the one the room names on (the held move's
     * target, a start waiting, or the song playing), at most CAMP_NEXT_MAX + 2 after it; null for none or once ENDED.
     */
    val unread: Entry? get() = if (mode == Mode.ENDED) null else entries.drop(cursor().coerceAtLeast(0)).filterNot { it.gone }.take(Messages.CAMP_NEXT_MAX + 3).firstOrNull { it.hash == null }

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

    /** Place [x] on this song's bar, which ends 1 ms before the song does (section 3); any place from 0 while its length is unknown. */
    private fun Entry.bar(x: Long): Long = card.durationMs.let { if (it > 0) x.coerceIn(0, it - 1) else x.coerceAtLeast(0) }

    /** What a move to this song is at its fold: held till its hash, else applied. */
    private val Entry.outcome: Outcome get() = if (hash == null) Outcome.HELD else Outcome.APPLIED

    /** Tap [command] folded (17.3, 18.2-18.5, 18.9): its base, then the checks in their order; its outcome logged with it. */
    private fun tapped(command: Command.Tapping, serverNow: Long, stamp: Long, seekStamp: Long): Timeline {
        val named = named
        val namedAt = namedMs(serverNow)
        fun Timeline.logged(outcome: Outcome, base: Start? = named?.start, baseMs: Long = namedAt, target: Start? = null, targetMs: Long = 0, move: Boolean = false, toward: Long? = null) =
            copy(taps = taps + Record(command.by, outcome, base, baseMs, target, targetMs, move, serverNow, toward = toward))
        return when (command) {
            // A pick, a playNow and a remove are based on the start the room names at the fold, never duplicates (18.5).
            is Command.Pick -> {
                if (!command.allowed) return logged(Outcome.NOT_ALLOWED)
                val entry = live(command.id) ?: return logged(Outcome.GONE)
                // On the song's bar by the length known now, as a seek's place (18.20 item 9).
                val x = entry.bar(command.positionMs)
                movedTo(entry, x, serverNow, stamp).logged(entry.outcome, target = Start(entry.id, starts + 1), targetMs = x, move = true)
            }
            is Command.PlayNow -> {
                val (added, first) = added(command.songs, next = true)
                // One that adds nothing (no songs, the queue full) changes nothing, and says so (18.13).
                val entry = first?.let { added.entry(it) } ?: return logged(Outcome.ALREADY_THERE)
                added.movedTo(entry, 0, serverNow, stamp).logged(entry.outcome, target = Start(entry.id, added.starts + 1), move = true)
            }
            is Command.Remove -> {
                // The host's gate for every remove: of the song playing a move as a Next is, of any other a queue edit no member makes unless let control (18.20 items 3 and 8).
                if (!command.allowed) return logged(Outcome.NOT_ALLOWED)
                val entry = live(command.id) ?: return logged(Outcome.GONE)
                val current = current
                // A move waiting on the song goes on to the song after it (18.9).
                val waited = waitingOn(entry.id)
                if (waited != null) {
                    val moved = retargeted(waited, Outcome.LAST, serverNow, stamp).without(entry.id)
                    // A move waiting (the held one, a tap's start, or a stamped walk with no move held, removed from a face showing its song) sent on to a new
                    // start: the remove is a move there, a tap chained on it based there (18.19 item 3, 18.23 item 3, 18.24 item 1). One that ended the move,
                    // a walk sent on behind a held move, or one removed from the queue list or by an older KJB with no face, is no move.
                    val move = waited === held || held == null && command.c?.entryId == entry.id || taps.any { it.move && it.target == waited.start }
                    val landed = listOfNotNull(moved.held, moved.pending).firstOrNull { move && moved.starts > starts && it.n == moved.starts }
                    return landed?.let { moved.logged(if (it === moved.held) Outcome.HELD else Outcome.APPLIED, target = it.start, move = true) } ?: moved.logged(Outcome.APPLIED)
                }
                // The song playing removed is a move from the start named (section 3, 17.3); any other song, or the song playing behind a move
                // (it sounds on behind a held one, 14.3), goes with a seek of it stamped.
                val cut = cutOff(entry, serverNow, stamp) ?: return without(entry.id).copy(pending = pending?.takeUnless { it.entryId == entry.id }).logged(Outcome.APPLIED)
                cut.logged(if (cut.held != null) Outcome.HELD else Outcome.APPLIED, target = (cut.held ?: cut.pending)?.start, move = true)
            }
            // Ask to skip is no tap; the host's Skip is a duplicate of another phone's move from the start asked about not shown
            // yet (18.18 item 4), else its own Next from that start, from its beginning, while the room still sends it, stamped or
            // sounding (18.11, 18.16 item 3, 18.17).
            is Command.Skip -> {
                winner(command.by.phone, command.asked, seq)?.let { return logged(Outcome.DUPLICATE, command.asked, 0, it.target, it.targetMs) }
                if (command.asked != (pending ?: current)?.start) return logged(Outcome.STALE, command.asked, 0, toward = live(command.asked.entryId)?.let { solo(it, CampAction.NEXT, 0) }?.id)
                tapped(Command.Tap(command.by, null, CampAction.NEXT, seq, command.asked, 0), serverNow, stamp, seekStamp)
            }
            is Command.Tap -> {
                // A tap made before its phone's tap [Command.Tapping.a] was answered goes on from that tap's record (18.2): where it,
                // or the winner it lost to, moved the room; for one that changed nothing, the start the room names now if it came
                // from that tap's base to where it would have led (18.16); else where that phone's face shows: that tap's base at its
                // place while the room still names it (18.20 item 1, a NOT_ALLOWED tap too, item 2), or this phone's own move, held,
                // stamped or playing unseen (18.19 item 1), at that move's target as a chain on the move itself (item 6), that move
                // too for a tap with no record here (a lost post, a hand-over, 18.20 item 4). Else it is dropped and never pulls the
                // room back.
                val record = command.a?.let { a -> taps.lastOrNull { it.by == Tapped(command.by.phone, a) } }
                val (base, recordedMs) = when {
                    command.a == null -> command.c to command.positionMs
                    record?.outcome?.dropped == true -> return logged(Outcome.CHAIN, null, 0)
                    record != null && (record.outcome == Outcome.HELD || record.outcome == Outcome.APPLIED || record.outcome == Outcome.DUPLICATE) ->
                        (record.target ?: record.base) to if (record.target != null) record.targetMs else record.baseMs
                    else -> record?.base?.let { reached(command.by.phone, it, record.toward) }?.to(0L)
                        // One that found the room already there rode that start's retarget, as a duplicate does (18.26 item 2): on from where it went while the room names it.
                        ?: record?.takeIf { it.outcome == Outcome.ALREADY_THERE }?.target?.takeIf { it == named?.start }?.to(0L)
                        ?: record?.base?.takeIf { it == named?.start }?.to(record.baseMs)
                        ?: named?.let { place ->
                            taps.lastOrNull {
                                it.by.phone == command.by.phone && it.move && (it.outcome == Outcome.HELD || it.outcome == Outcome.APPLIED) && it.target == place.start &&
                                    (held != null || pending != null || (it.shownAt ?: Long.MAX_VALUE) > command.o)
                            }
                        }?.let { it.target to it.targetMs }
                        ?: return logged(Outcome.CHAIN, null, 0)
                }
                // At its own place when its face shows that song, a guess too, as a phone alone runs on; else at the place tap `a` left it. A scrub is at its drag
                // (18.21 items 2 and 6, 18.20 item 10).
                val baseMs = if (command.action == CampAction.SEEK || base?.entryId == command.c?.entryId) command.positionMs else recordedMs
                fun no(outcome: Outcome) = logged(outcome, base, baseMs)
                // The host's gate at the fold, once its base is resolved (18.11, 18.21 item 1): a tap it does not let in changes nothing, and no pause or play is for everyone (18.14).
                if (!command.allowed || command.action == CampAction.PAUSE || command.action == CampAction.PLAY) return no(Outcome.NOT_ALLOWED)
                if (base == null) return no(Outcome.GONE)
                // Run out on a song removed, a Next or Previous from it goes on from the last song still in the Camp, at its end (17.3 nit 12, 18.21 item 4).
                val out = entries.lastOrNull { !it.gone }?.takeIf { mode == Mode.RAN_OUT && base == named?.start && command.action != CampAction.SEEK && live(base.entryId) == null }
                val entry = live(base.entryId) ?: out ?: return no(Outcome.GONE)
                // A base neither named nor walked from into the one named is stale (18.4), chained or not (18.16); the log's gate is for unchained taps only (18.2).
                val stale = base != named?.start && base != named?.from
                if (command.action == CampAction.SEEK) {
                    if (command.a == null && command.o < logFrom && stale) return no(Outcome.STALE)
                    // Only the song whose bar was dragged seeks (P3): chained on a move that went to another song, it is not named (18.22 item 1). Run out, only
                    // a song added and held there is named to seek; the ended one never replays (18.15).
                    if (base != named?.start || base.entryId != command.c?.entryId || mode == Mode.RAN_OUT && held == null) return no(Outcome.NOT_NAMED)
                    val x = entry.bar(command.positionMs)
                    return seeked(x, serverNow, stamp, seekStamp).logged(Outcome.APPLIED, base, baseMs, base, x)
                }
                // P1, before any staleness (18.16).
                winner(command.by.phone, base, command.o)?.let { return logged(Outcome.DUPLICATE, base, baseMs, it.target, it.targetMs) }
                // From the song the room ran out on, the walk an add started is the one song on: no song waited there to pass over (18.23 item 4).
                val solo = named?.takeIf { it.fromOut && it.from?.entryId == base.entryId && command.action == CampAction.NEXT }?.let { live(it.entryId) }
                    ?: solo(entry, command.action, out?.card?.durationMs ?: baseMs)
                if (stale) return logged(Outcome.STALE, base, baseMs, toward = solo?.id)
                val to = solo ?: return no(Outcome.LAST)
                // Where the room already is, walked there from this tap's base (P4): a tap chained on this one goes on from there (18.16).
                reached(command.by.phone, base, to.id)?.let { return logged(Outcome.ALREADY_THERE, base, baseMs, it, 0, toward = to.id) }
                movedTo(to, 0, serverNow, if (named == current && to.id == current?.entryId) seekStamp else stamp).logged(to.outcome, base, baseMs, Start(to.id, starts + 1), move = true)
            }
        }
    }

    /** P1: the first move from [base] by another phone than [phone], one it had not seen by seq [o], wins. */
    private fun winner(phone: String, base: Start, o: Long): Record? =
        taps.firstOrNull { it.by.phone != phone && it.move && it.base == base && (it.outcome == Outcome.HELD || it.outcome == Outcome.APPLIED) && (it.shownAt ?: Long.MAX_VALUE) > o }

    /** The start the room names if it is song [to]'s and came from [base], walked or by another phone's same move than [phone]'s (P4, 18.16): where a tap on [base] toward [to] already is. */
    private fun reached(phone: String, base: Start, to: Long?): Start? =
        named?.takeIf { it.entryId == to && (it.from == base || taps.any { tap -> tap.by.phone != phone && tap.move && tap.base == base && tap.target == it.start }) }?.start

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

    /**
     * The named place at [positionMs], its start kept (18.1): a held one still held, a running or waiting one stamped, at
     * [seekStamp] in the song playing.
     */
    private fun seeked(positionMs: Long, serverNow: Long, stamp: Long, seekStamp: Long): Timeline {
        val held = held
        val pending = pending
        return when {
            held != null -> copy(held = held.copy(positionMs = positionMs))
            pending != null -> copy(pending = pending.copy(positionMs = positionMs, atMs = if (pending.entryId == current?.entryId) seekStamp else stamp))
            else -> copy(pending = current?.copy(positionMs = positionMs, atMs = seekStamp))
        }
    }

    /**
     * A user move to [entry] at [positionMs] (section 3, 4): its start numbered now (18.1), the move held before it replaced
     * (18.3); a hashed song a stamped start, one not hashed yet the held move while the song playing plays on (a stamped
     * move to another song called off; a stamped seek of the song playing kept).
     */
    private fun movedTo(entry: Entry, positionMs: Long, serverNow: Long, stamp: Long): Timeline {
        val place = Place(entry.id, starts + 1, positionMs, serverNow)
        val numbered = (held?.let { answered(it.start, Outcome.REPLACED) } ?: this).copy(starts = place.n, held = null)
        return if (entry.hash != null) numbered.began(place, stamp) else numbered.copy(held = place, pending = pending?.takeIf { it.start == current?.start })
    }

    /** [place] begun: a start stamped for [stamp]. */
    private fun began(place: Place, stamp: Long): Timeline = copy(mode = Mode.PLAYING, pending = place.copy(atMs = stamp))

    /**
     * A length for [id] (section 7, 14.8), kept on its card. For the song playing with no start stamped: at or below its live
     * place it ends now ([settled] starts the song after it); a later one only before its last BOUNDARY_MS, so the place
     * never jumps back. A [member]'s only while the room plays (tl2b 1b): the first named for the song playing or the start
     * waiting, never after the host's; one more than EARLY_END_MS short of the song's length only as its player's end at the
     * live place, so no member shortens a song ahead or cuts it back.
     */
    private fun lengthened(id: Long, ms: Long, member: Boolean, serverNow: Long): Timeline {
        // The song sounding counts though removed: it plays till the room moves on from it (section 3).
        val entry = entry(id)?.takeIf { ms > 0 } ?: return this
        val place = current?.takeIf { it.entryId == id && pending == null && mode == Mode.PLAYING }
        val liveMs = place?.let { msOf(it, serverNow) }
        val lengthMs = entry.card.durationMs
        val ends = lengthMs > 0 && ms < lengthMs - Camp.EARLY_END_MS
        val taken = !member || mode == Mode.PLAYING && if (ends) liveMs != null && abs(ms - liveMs) <= CampFollower.BOUNDARY_MS else !entry.measured && (id == current?.entryId || id == pending?.entryId)
        if (!taken) return this
        val relengthed = copy(entries = entries.map { if (it.id == id) it.copy(card = it.card.copy(durationMs = ms), measured = true) else it })
        if (place == null || liveMs == null) return relengthed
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
        val drop = if (later.id == held?.entryId || later.id == pending?.entryId) twins[0].id else later.id
        return read.copy(entries = read.entries.filterNot { it.id == drop })
    }

    /** [id] cannot be read (section 4, 18.9): the held move on it moves on to the song after it; the song playing ends now; any other leaves. */
    private fun unreadable(id: Long, serverNow: Long, stamp: Long): Timeline {
        val entry = live(id) ?: return this
        // A move waiting on it goes on to the song after it (18.9); the song playing ends now as a remove of it does, or behind a move plays on with a seek of it
        // waiting dropped (section 4, 18.20 item 6).
        waitingOn(id)?.let { return retargeted(it, Outcome.READ_FAILED, serverNow, stamp).without(id) }
        return cutOff(entry, serverNow, stamp) ?: without(id).copy(pending = pending?.takeUnless { it.entryId == id })
    }

    /** The move waiting on entry [id]: held, or a start stamped to it, never a seek of the song playing. */
    private fun waitingOn(id: Long): Place? = held?.takeIf { it.entryId == id } ?: pending?.takeIf { it.entryId == id && it.start != current?.start }

    /**
     * The song playing, [entry], gone with no move waiting past it (section 3, 4, 17.3): a seek of it stamped dropped, the room on
     * to the song after it from 0 (a stamped start if read, else held), or run out with none. Null while it sounds behind a move,
     * or once the room ran out.
     */
    private fun cutOff(entry: Entry, serverNow: Long, stamp: Long): Timeline? {
        val current = current?.takeIf { it.entryId == entry.id && held == null && pending?.let { waiting -> waiting.start != it.start } != true && mode != Mode.RAN_OUT } ?: return null
        val next = after(entry.id) ?: return without(entry.id).copy(mode = Mode.RAN_OUT, pending = null, current = current.copy(positionMs = entry.card.durationMs, atMs = serverNow))
        val start = Place(next.id, starts + 1, 0, serverNow)
        val cut = without(entry.id).copy(starts = start.n, pending = null)
        return if (next.hash == null) cut.copy(held = start) else cut.began(start, stamp)
    }

    /**
     * The move waiting on [place] (held, or a stamped start) once its song is removed or cannot be read (section 3, 4, 13.1,
     * 18.9): on to the song after it from 0, a stamped start keeping its time, the move's record going with it; with none
     * after it the move ends, its record [why]. A start no tap made (a move on after one ended) only goes on to a song
     * already read; else it is called off and [settled] finds the wait.
     */
    private fun retargeted(place: Place, why: Outcome, serverNow: Long, stamp: Long): Timeline {
        val next = after(place.entryId)
        val slot = held?.takeIf { it === place }
        val cleared = copy(held = held?.takeUnless { it === slot }, pending = pending?.takeUnless { it === place })
        val tapped = slot != null || taps.any { it.move && it.target == place.start }
        if (next == null || next.hash == null && !tapped) return cleared.answered(place.start, why)
        val to = Place(next.id, starts + 1, 0, if (place === pending) place.atMs else serverNow)
        val numbered = cleared.copy(starts = to.n).answered(place.start, next.outcome, to.start)
        return when {
            next.hash == null -> numbered.copy(held = to)
            place === pending -> numbered.copy(pending = to)
            else -> numbered.began(to, stamp)
        }
    }

    /**
     * The log once the move to [start] came to [outcome] (and on to [to], a retarget, 18.9): its record, and the duplicates
     * of it and the taps that found the room already there (they chain from its target, 18.2, 18.26 item 2), follow; so
     * does a tap applied on it, a scrub of it, whatever stamped it (a phone's move or a walk), which takes the move's
     * outcome once it ends with nowhere to go, GONE for a remove's LAST: its song is gone, and LAST is a Next's (P5; 18.23
     * item 1, 18.25 item 3).
     */
    private fun answered(start: Start, outcome: Outcome, to: Start? = null): Timeline = copy(
        taps = taps.map {
            when {
                it.target != start -> it
                it.move && (it.outcome == Outcome.HELD || it.outcome == Outcome.APPLIED) -> it.copy(outcome = outcome, target = to ?: start, targetMs = if (to != null) 0 else it.targetMs)
                it.outcome == Outcome.DUPLICATE || it.outcome == Outcome.ALREADY_THERE -> it.copy(target = to ?: start, targetMs = if (to != null) 0 else it.targetMs)
                it.outcome == Outcome.APPLIED -> if (to != null) it.copy(target = to, targetMs = 0) else it.copy(outcome = if (outcome == Outcome.LAST) Outcome.GONE else outcome)
                else -> it
            }
        },
    )

    /** The entries without [id]; the song playing, removed, stays as a gone one until the room moves on from it (section 3). */
    private fun without(id: Long): Timeline =
        if (id == current?.entryId) copy(entries = entries.map { if (it.id == id) it.copy(gone = true) else it }) else copy(entries = entries.filterNot { it.id == id })

    /**
     * [songs] added (section 3, 5.6), ids given from [nextId]: with Play next ([next]) after the cursor and its earlier Play
     * next songs, a song already coming moving there. A member's or a dedicated add takes it over as the adder's, no more
     * Autoplay's, its favourite kept (4.5: with the add's dedication); the host's plain one moves it, its credit kept, the host's choice now ([Entry.own]). One already
     * coming with a dedication keeps it, moving up as it is, and a dedicated add goes in as its own entry right after it.
     * Else at the end before the songs Autoplay fed, a song already coming staying where it is. Up to CAMP_QUEUE_MAX, but a
     * member's song always fits: the songs played go first, the oldest first, then Autoplay's still to come, the last
     * first, never a song someone picked; with none of them, it goes past it up to CAMP_QUEUE_CEILING, and past that
     * nowhere. With the id of the first song placed.
     */
    private fun added(songs: List<Entry>, next: Boolean): Pair<Timeline, Long?> {
        val cursor = cursor()
        val coming = entries.drop(cursor + 1).filterNot { it.gone }
        var id = nextId
        val size = entries.count { !it.gone }
        var room = CAMP_QUEUE_MAX - size
        var over = CAMP_QUEUE_CEILING - maxOf(size, CAMP_QUEUE_MAX)
        val standing = listOfNotNull(current, pending, held).map { it.entryId }
        val spare = (entries.take(cursor.coerceAtLeast(0)) + coming.filter { it.fed }.reversed())
            .filter { entry -> !entry.gone && entry.id !in standing && songs.none { it.hash != null && it.hash == entry.hash } }.iterator()
        val dropped = HashSet<Long>()
        // Each song placed, with the song already coming it goes right after, if any.
        val placed = songs.mapNotNull { song ->
            val twin = coming.firstOrNull { song.hash != null && it.hash == song.hash }
            when {
                twin != null && !next -> null
                twin != null && twin.dedication == null && (song.by != host || song.dedication != null) -> twin.copy(by = song.by, dedication = song.dedication, fed = false, playNext = true, own = null) to null
                twin != null && song.dedication == null -> twin.copy(playNext = true, fed = twin.fed && song.fed, own = if (song.by == host) true else twin.own) to null
                room-- > 0 || song.by != null && song.by != host && !song.fed && (spare.hasNext() && dropped.add(spare.next().id) || over-- > 0) -> song.copy(id = id++, playNext = next, gone = false) to twin?.id
                else -> null
            }
        }
        val first = placed.firstOrNull()?.first ?: return this to null
        val going = placed.filter { it.second == null }.map { it.first }
        val rest = entries.filterNot { entry -> entry.id in dropped || going.any { it.id == entry.id } }
        val from = rest.indexOfFirst { it.id == named?.entryId }
        val fed = rest.drop(from + 1).indexOfFirst { it.fed }.takeIf { it >= 0 && songs.none { song -> song.fed } }
        val at = if (next) from + 1 + rest.drop(from + 1).takeWhile { it.playNext }.size else fed?.let { from + 1 + it } ?: rest.size
        val lined = placed.filter { it.second != null }.fold(rest.take(at) + going + rest.drop(at)) { line, (song, twin) ->
            (line.indexOfFirst { it.id == twin } + 1).let { after -> line.take(after) + song + line.drop(after) }
        }
        return copy(entries = lined, nextId = id) to first.id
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

    /** The songs still to come shuffled by [seed], Play next ones first, the order before kept to undo (section 3; unlike Queues.toggleShuffle, the songs before the cursor stay). */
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
     * boundary) moves on to the song after it: a stamped start, silent till that song is read, or run out when a removed one
     * has none after it. A change to the song after the one playing inside the last max([lead] + COALESCE_MS, READS_AHEAD_MS)
     * before its boundary makes that boundary a stamped start, never a walk the players may already have read past.
     */
    private fun settled(before: Timeline, serverNow: Long, stamp: Long, lead: Long): Timeline {
        held?.takeIf { entry(it.entryId)?.hash != null }?.let { read ->
            return copy(held = null).answered(read.start, Outcome.APPLIED).began(read, stamp).settled(before, serverNow, stamp, lead)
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
                return copy(pending = start.copy(atMs = stamp), starts = start.n).settled(before, serverNow, stamp, lead)
            }
            if (next == null && entry.gone) return copy(mode = Mode.RAN_OUT, current = place.copy(positionMs = lengthMs, atMs = serverNow))
        }
        val boundary = place.atMs + lengthMs - place.positionMs
        val was = before.after(entry.id)
        val late = !entry.gone && lengthMs > 0 && before.current?.entryId == entry.id && serverNow < boundary &&
            serverNow >= boundary - maxOf(lead + Camp.COALESCE_MS, READS_AHEAD_MS)
        if (late && next?.hash != null && (was?.id != next.id || was.hash == null)) {
            return copy(pending = Place(next.id, starts + 1, 0, maxOf(stamp, boundary), from = place.start), starts = starts + 1)
        }
        return rebased(serverNow)
    }

    /** The log past LOG_MS dropped (16.1), each phone's last answer kept for `k`; [logFrom] rises to the last send that showed one dropped, the log whole for a tap that saw it. */
    private fun pruned(serverNow: Long): Timeline {
        val last = taps.groupBy { it.by.phone }.values.map { it.last() }
        val (old, kept) = taps.partition { it.foldedAt + LOG_MS <= serverNow && it.shownAt != null && it !in last }
        if (old.isEmpty()) return this
        return copy(taps = kept, logFrom = maxOf(logFrom, old.maxOf { it.shownAt ?: 0 }))
    }

    companion object {
        /** The most songs a Camp holds (5.6); an add past it keeps what fits. */
        const val CAMP_QUEUE_MAX: Int = 500

        /** A member's songs nothing can make room for go past [CAMP_QUEUE_MAX] up to this, then nowhere. */
        const val CAMP_QUEUE_CEILING: Int = 600

        /** The most songs before the one playing a Camp starts with (5.1), so Previous at its start still goes back. */
        const val CAMP_BEFORE_MAX: Int = 100

        /** A folded tap stays in the log this long (16.1), enough for any tap still on its way. */
        const val LOG_MS: Long = 60_000

        /** Hashes read past the song right after the one playing go together, within this (14.4). */
        const val HASH_BATCH_MS: Long = 1_000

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
         * with nothing after it ran out (16.4). Playing either way: there is no pause for everyone (18.14).
         */
        fun rebuilt(host: String, last: Sent, seq: Long, rev: Long, serverNow: Long): Timeline {
            val state = last.state
            val c = last.c
            val entries = if (state.song == null || c == null) {
                emptyList()
            } else {
                listOf(Entry(c, state.song, state.hash, state.by, state.favourite, dedication = state.dedication)) + state.next.zip(last.ids) { next, id -> Entry(id, next.song, next.hash, next.by, next.favourite, dedication = next.dedication) }
            }
            val rebuilt = Timeline(host, entries, rev = rev, seq = seq, starts = last.cn, nextId = (entries.maxOfOrNull { it.id } ?: 0) + 1, logFrom = seq + 1)
            if (c == null) return rebuilt
            state.startMs?.takeIf { serverNow < it }?.let { return rebuilt.copy(mode = Mode.PLAYING, pending = Place(c, last.cn, state.positionMs, it)) }
            val place = campPlace(state, serverNow)
            if (place == null) {
                val end = entries.last()
                return rebuilt.copy(mode = Mode.RAN_OUT, current = Place(end.id, last.cn + entries.lastIndex, end.card.durationMs, serverNow), starts = last.cn + entries.lastIndex)
            }
            val n = last.cn + place.index
            val from = entries.getOrNull(place.index - 1)?.let { Start(it.id, n - 1) }
            return rebuilt.copy(mode = Mode.PLAYING, current = Place(entries[place.index].id, n, place.positionMs, serverNow, from), starts = n)
        }
    }
}
