package app.lyrify.cast

import kotlin.math.abs

/** What KJB does next about the song on the TV. All but [NEXT], [LOST] and [BACK] let the queue stand: KJB sends nothing, and shows the song paused where it was. */
enum class DlnaEnd {
    /** The song is over, for certain: the next one. */
    NEXT,

    /** Something else plays on the TV. */
    TAKEN,

    /** The TV reports an error. */
    FAILED,

    /** The TV doesn't say that this song plays. */
    UNHEARD,

    /** Stopped on the TV. */
    STOPPED,

    /** The TV stopped loading. */
    STUCK,

    /** The TV doesn't say when a song ends; it may still play. */
    UNTOLD,

    /** The TV no longer answers: look for the same one. */
    LOST,

    /** After any of those but [NEXT]: the song plays on the TV again, though KJB sent nothing. */
    BACK,
}

/**
 * Reads one song on the TV out of what the TV says about once a second, as UPnP gives no reason why a player stopped. The
 * song is at [url] and lasts [durationMs] by KJB; the TV said yes to its Play at [sent], on the clock in ms that all times
 * come from. [quiet]: the TV has stopped since the song before, or said anything but PLAYING in a look, so what plays now
 * is this one. Only what is certain is [DlnaEnd.NEXT]; whatever is not lets the queue stand.
 */
internal class DlnaWatch(url: String, durationMs: Long?, private var quiet: Boolean, private val sent: Long) {
    /** The long random part of its address, which is there however the TV writes the rest. */
    private val own = url.substringAfterLast('/')

    /** Whether the TV has named the song, and whether it has said that it plays or is paused. */
    private var seen = false
    var sounds = false
        private set

    /** The last sure place: one the TV told and that was believed, or where KJB had the song start or go to; [at] is its time. */
    private var sure = 0L
    private var sureAt = sent

    /** Where the song is: from the last sure place on with the clock while the TV plays, until an end; and how long it played on past the longer length. */
    @Volatile
    var place = 0L
        private set
    private var over = 0L

    /** How long it played on since the last sure place, at most [AHEAD_MS] from look to look. */
    private var ran = 0L
    private var at = sent
    private var played = false

    /** Whether a place was believed in this song, since it was last sent somewhere, and since KJB's last start, jump or Play. */
    private var everBelieved = false
    private var believed = false
    private var believedSince = false

    /** KJB's last start or jump, and its last start, jump or Play after a pause. */
    private var movedAt = sent
    private var movedTo = 0L
    private var saidAt = sent

    /** The last place told, how many in a row moved on with the clock, and the first of them. */
    private var last: Long? = null
    private var row = 0
    private var rowFrom = 0L
    private var rowAt = sent

    /** The lengths KJB and the TV find, and whether the song went on past them. */
    private val kjbs = durationMs?.takeIf { it > 0 }
    private var tvs: Long? = null
    private var kjbsPassed = false
    private var tvsPassed = false

    /** What the TV said last of a pause. */
    private var paused = false

    /** The person's press on Pause, or the TV's yes to it: counts until the TV agrees to Play, or a look asked for more than [PRESS_MS] later says PLAYING; [playsAt] is the last one that did. */
    @Volatile
    private var pressedAt: Long? = null

    /** Until when the TV may still do a Pause that it didn't answer, whatever it says meanwhile. */
    @Volatile
    private var mayPauseTo = 0L
    private var playsAt = sent

    /** Looks in a row: others' songs, stops, stops near the end, since when it loads, since when it plays with one number for its place, and since when there is no answer. */
    private var others = 0
    private var afterOther = false
    private var stops = 0
    private var stopsAtEnd = 0
    private var loadsFrom: Long? = null
    private var standsFrom: Long? = null
    private var number: Long? = null
    private var unanswered = 0
    private var unansweredFrom = 0L
    var ended: DlnaEnd? = null
        private set

    /** The TV agreed at [now] to go to [positionMs]. No look runs between its yes and this. */
    fun moved(positionMs: Long, now: Long) {
        sureAt(positionMs, now)
        at = now
        believed = false
        believedSince = false
        movedAt = now
        movedTo = positionMs
        saidAt = now
        row = 0
        stopsAtEnd = 0
        standsFrom = null
    }

    /** The person pressed Pause at [now], whatever the TV answers; told anew when it says yes. */
    fun pressed(now: Long) {
        pressedAt = now
    }

    /** The TV gave no answer to that Pause, and at [now] KJB waits for it no longer. */
    fun pauseUnanswered(now: Long) {
        mayPauseTo = now + PAUSE_MS
    }

    /** The person pressed Play, whatever the TV answers. The press on Pause stands until the TV agrees or is seen to play. */
    fun playPressed() {
        mayPauseTo = 0
    }

    /** The TV agreed at [now] to play on after a pause. */
    fun resumed(now: Long) {
        paused = false
        pressedAt = null
        believedSince = false
        saidAt = now
        stopsAtEnd = 0
        standsFrom = null
    }

    /** Whether the TV has had the time to load. */
    fun settled(now: Long) = now - sent >= SETTLE_MS

    /** What to do after [look], which was asked for at [asked] and is null without an answer; null is to wait and go on. */
    fun see(look: DlnaLook?, now: Long, asked: Long = now): DlnaEnd? {
        if (look == null) {
            if (unanswered++ == 0) unansweredFrom = now
            standsFrom = null
            return if (ended != null || now - unansweredFrom < LOST_MS || unanswered < 3) null else end(DlnaEnd.LOST)
        }
        unanswered = 0
        runOn(now)
        val plays = look.state == "PLAYING"
        val pauses = look.state == "PAUSED_PLAYBACK"
        val stopped = look.state in DlnaLook.STOPPED
        if (!plays) quiet = true
        val ours = look.url?.contains(own, ignoreCase = true)
        if (ours == true) seen = true
        val counts = plays && (ours == true || !seen && quiet || ours == null)
        val told = look.positionMs?.takeIf { counts && it > 0 && it != last && (ours == true || !seen || it >= sure) }
        if (told != null) {
            if (row == 0 || told <= (last ?: 0) || abs(told - rowFrom - (now - rowAt)) > PACE_MS) {
                row = 0
                rowFrom = told
                rowAt = now
            }
            row++
            last = told
        }
        if (!plays) row = 0
        played = plays

        if (ended != null) {
            if (ended == DlnaEnd.NEXT || !plays || ours != true || ended == DlnaEnd.UNTOLD && told == null) return null
            back(look.positionMs?.takeIf { it > 0 } ?: if (ended == DlnaEnd.LOST) place else 0, now)
            return DlnaEnd.BACK
        }

        if (counts && look.durationMs != null && look.durationMs > 0) {
            if (abs(look.durationMs - (tvs ?: 0)) > BACK_MS) tvsPassed = false
            tvs = look.durationMs
        }
        if (!sounds) sounds = (plays || pauses) && (quiet || ours == true) || told != null && row >= 3 && reaches(told, now)
        val before = place
        val believedBefore = believed
        val new = told?.takeIf { sounds && (reaches(it, now) || row >= 3 && now - movedAt >= SETTLE_MS) }
        if (new != null) {
            sureAt(new, now)
            everBelieved = true
            believed = true
            believedSince = true
            passed(new)
        }

        if (plays) playsAt = asked
        val pressed = now < mayPauseTo || pressedAt?.let { playsAt - it <= PRESS_MS } ?: false
        paused = pauses || paused && !plays
        loadsFrom = if (plays || pauses || stopped) null else loadsFrom ?: now
        val moves = look.positionMs != null && look.positionMs != number
        number = look.positionMs ?: number
        standsFrom = if (!plays) null else if (moves) now else standsFrom ?: now
        val other = ours == false && seen && !stopped
        if (ours == true) others = 0 else if (other) others++
        val rightAfter = ours == null && afterOther
        afterOther = other
        val stopsBefore = stops
        stops = 0
        val atEndBefore = stopsAtEnd
        stopsAtEnd = 0

        val sinceSent = now - sent
        val mayLoad = !believedSince && now - saidAt < SETTLE_MS
        val whole = lengths.firstOrNull()
        // The numbers are the rows of WATCH-TABLE.md; 1 is DlnaPlayer's, 2 and 3 stand above.
        return when {
            other && others >= 2 -> end(DlnaEnd.TAKEN) // 4
            other || rightAfter -> null // 5
            !sounds && sinceSent < START_MS && (!look.failed || sinceSent < SETTLE_MS) -> null // 6
            !sounds -> end(if (look.failed) DlnaEnd.FAILED else DlnaEnd.UNHEARD) // 7, 8
            pauses -> null // 9
            stopped && nearEnd() && !paused && !pressed -> if (mayLoad && atEndBefore < 2) null.also { stopsAtEnd = atEndBefore + 1 } else end(DlnaEnd.NEXT) // 10
            stopped && (!everBelieved && sinceSent < START_MS || mayLoad) -> null // 11
            stopped && look.failed -> end(DlnaEnd.FAILED) // 12
            stopped && stopsBefore > 0 -> end(DlnaEnd.STOPPED) // 13
            stopped -> null.also { stops = 1 } // 13
            !plays -> if (now - (loadsFrom ?: now) < START_MS) null else end(DlnaEnd.STUCK) // 14, 15
            believedBefore && whole != null && before >= whole - BACK_MS && new != null && new < SETTLE_MS && new <= before - BACK_MS -> end(DlnaEnd.NEXT) // 16
            believed && nearEnd() && now - (standsFrom ?: now) >= STANDS_MS -> end(DlnaEnd.NEXT) // 17
            !believed && over > STANDS_MS || !nearEnd() && sure + ran - STANDS_MS > (longer ?: Long.MAX_VALUE) -> end(DlnaEnd.UNTOLD) // 18
            else -> null // 19
        }
    }

    private fun end(end: DlnaEnd): DlnaEnd {
        ended = end
        return end
    }

    /** Somebody started the song again on the TV, at [positionMs]. */
    private fun back(positionMs: Long, now: Long) {
        sureAt(positionMs, now)
        ended = null
        sounds = true
        believed = false
        believedSince = false
        paused = false
        pressedAt = null
        mayPauseTo = 0
        others = 0
        afterOther = false
        stops = 0
        loadsFrom = null
        standsFrom = null
    }

    private fun sureAt(positionMs: Long, now: Long) {
        sure = positionMs
        sureAt = now
        place = positionMs
        over = 0
        ran = 0
    }

    /** Lets the time since the last look pass, where that one said that the TV plays. */
    private fun runOn(now: Long) {
        val gap = minOf(now - at, AHEAD_MS)
        at = now
        if (!played || !sounds || ended != null) return
        ran += gap
        val before = place
        val end = longer ?: Long.MAX_VALUE
        place = minOf(before + gap, maxOf(before, end), if (everBelieved) maxOf(before, sure + AHEAD_MS) else Long.MAX_VALUE)
        if (place >= end) over += gap - (place - before)
    }

    /** Whether the song can have got to [told] by [now]. */
    private fun reaches(told: Long, now: Long) = told <= sure + (now - sureAt) + SLACK_MS && (now - movedAt >= SETTLE_MS || told >= movedTo - BACK_MS)

    /** The song is at [positionMs]: a length more than 2 seconds before it is wrong, unless it is the only one left; of two at once the longer stays. */
    private fun passed(positionMs: Long) {
        for (length in lengths.sorted().dropLast(1)) {
            if (positionMs <= length + BACK_MS) continue
            if (length == kjbs) kjbsPassed = true else tvsPassed = true
        }
    }

    /** KJB's first. */
    private val lengths get() = listOfNotNull(kjbs?.takeIf { !kjbsPassed }, tvs?.takeIf { !tvsPassed })
    private val longer get() = lengths.maxOrNull()

    /** A TV may name another length while it loads. */
    private fun nearEnd(): Boolean {
        val tvsCounts = if (everBelieved) at - sent >= SETTLE_MS else kjbs == null && at - sent >= START_MS
        val shorter = (if (tvsCounts) lengths.minOrNull() else kjbs?.takeIf { !kjbsPassed }) ?: return false
        return place >= if (shorter < SHORT_MS) shorter / 2 else shorter - NEAR_MS
    }

    private companion object {
        const val START_MS = 40_000L
        const val LOST_MS = 15_000L
        const val STANDS_MS = 15_000L
        const val SETTLE_MS = 10_000L
        const val AHEAD_MS = 10_000L
        const val SHORT_MS = 10_000L
        const val NEAR_MS = 5_000L
        const val SLACK_MS = 5_000L
        const val PACE_MS = 3_000L
        const val BACK_MS = 2_000L
        const val PRESS_MS = 2_000L
        const val PAUSE_MS = 15_000L
    }
}
