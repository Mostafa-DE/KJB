package app.lyrify.huddle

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

    /** The move in the one held-move slot (section 4): its [place] waits for its song's hash; [by] the tap that made it; [cut] a removed song's move on, which pauseAll keeps. */
    data class Held(val place: Place, val by: Tapped? = null, val cut: Boolean = false)

    /** A tap of [phone]'s, its [t]th (18.2). */
    data class Tapped(val phone: String, val t: Long)

    /** What came of a tap (17.3, 18.3): held or applied, a no-op with its reason, or dropped with its reason. */
    enum class Outcome {
        HELD, APPLIED,
        DUPLICATE, NOT_NAMED, ALREADY_THERE, GONE, STALE, LAST,
        PAUSE_ALL, READ_FAILED, REPLACED, HAND_OVER, CHAIN;

        val noOp: Boolean get() = this in DUPLICATE..LAST
        val dropped: Boolean get() = this >= PAUSE_ALL
    }

    /**
     * A folded tap in the log ([taps]): its [outcome], the [base] it was judged from (at [baseMs]), and the [target] it moved
     * the room to (at [targetMs]; a duplicate's, the winner's). [move] while it is a user move another phone's tap on the
     * same base duplicates (17.3); [shownAt] the seq of the first send that showed it.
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
    )

    /** A phone's last folded tap and its outcome, as every send tells it (`k`, 17.3). */
    data class Answer(val t: Long, val outcome: Outcome)

    /**
     * One send of the timeline (section 6): [state] in today's wire form, the entry it names ([c], `c`) in its start [cn],
     * the ids of its next songs ([ids], `i`), [rev], and each phone's last answer ([k]). tl2a puts the four on the wire.
     */
    data class Sent(val state: Message.CampState, val c: Long?, val cn: Long, val ids: List<Long>, val rev: Long, val k: Map<String, Answer>)

    /** A change to the timeline (section 3); a tap carries [Tapped] and `a`, the tap before it still unanswered (18.2). */
    sealed interface Command {
        /** A Next, Previous or SEEK ([action]) from [c] at [positionMs] (a SEEK's, where it was dragged) of the state [o] its phone saw. */
        data class Tap(val by: Tapped, val a: Long?, val action: CampAction, val o: Long, val c: Start?, val positionMs: Long) : Command

        data class Pick(val by: Tapped, val a: Long?, val id: Long, val positionMs: Long = 0) : Command

        data class PlayNow(val by: Tapped, val a: Long?, val songs: List<Entry>) : Command

        data class Remove(val by: Tapped, val a: Long?, val id: Long) : Command

        /** [songs] (their ids are given here) after the cursor's earlier Play next ones ([next]), else at the end. */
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

    /** This timeline with [command] folded at the server's time [serverNow], a start [lead] ahead of its stamp. */
    fun apply(command: Command, serverNow: Long, lead: Long): Timeline = this

    /** What a send at [serverNow] says (section 6), the rest of [template] as it is. */
    fun at(serverNow: Long, template: Message.CampState): Sent = Sent(template, null, 0, emptyList(), rev, emptyMap())

    /** The timeline once a send went: [seq] one higher, and every move it shows stamped shown. */
    fun sent(): Timeline = copy(seq = seq + 1)

    /** This timeline moved on to [serverNow]: a start whose time came begun, natural walks walked, a last song's end ran out. */
    fun rebased(serverNow: Long): Timeline = this

    /** The place this timeline names (17.3): the held target, the pending start, else the current place; rebased first. */
    val named: Place? get() = null

    /** Where the [named] place is at [serverNow]: running only while it plays. */
    fun namedMs(serverNow: Long): Long = 0

    companion object {
        /** A Camp started on [songs], [playing] the one playing at [positionMs] at [serverNow]; none: ran out. */
        fun started(host: String, songs: List<Entry>, playing: Int, positionMs: Long, serverNow: Long): Timeline = Timeline(host)

        /** A new host's timeline from the [last] send it took (5.2): ids kept, the log empty from [seq] on. */
        fun rebuilt(host: String, last: Sent, seq: Long, rev: Long, serverNow: Long): Timeline = Timeline(host, seq = seq, rev = rev)
    }
}
