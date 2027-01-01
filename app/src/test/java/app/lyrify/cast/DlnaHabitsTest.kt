package app.lyrify.cast

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DlnaWatch] against thousands of TVs with habits of their own, drawn by a seed each, on a clock that waits for nobody. What
 * it should say comes from what really happened to the song; what its table gives up on purpose is counted.
 */
class DlnaHabitsTest {
    private enum class Event { PAUSE, SEEK, JUMP, STOP, FAIL, OFF, TAKEOVER }

    /** One TV and the song on it, from Play on. All times and places are ms. */
    private class Tv(seed: Int) {
        private val random = Random(seed)
        private val length = if (random.nextInt(4) == 0) random.nextLong(3_000, 30_000) else random.nextLong(30_000, 360_000)

        /** Whether it names ours: always, in its own spelling, never, or the last song for good. Without a silence a song needs its name, or none and places told in time. */
        private val names = random.nextInt(4)
        private val quiet = random.nextInt(5) > 0 || names == 3 || names == 2 && length < 60_000

        /** Null is a TV that never tells where the song is; else how old a place is when told, and how seldom it is told anew. */
        private val late = if (random.nextInt(4) == 0 && (quiet || names < 2)) null else random.nextLong(0, if (quiet) 5_001 else 3_001)
        private val each = random.nextLong(1, if (quiet) 9 else 4) * 1_000

        /** The length it finds: 0 none, 1 the right one, 2 and 3 a shorter and a longer one, 4 a second at first and then the right one. KJB's own is none on a third of them all, and a bit off only where the TV's is right. */
        private val finds = random.nextInt(5)
        private val wrongLength = if (finds == 2) random.nextLong(1_000, length) else random.nextLong(length, 2 * length)
        val phones = if (random.nextInt(3) == 0) null else if (finds == 1 && names < 3 && length > 30_000) length + random.nextLong(-6_000, 6_001) else length

        /** The last song goes on without a silence, for a while, or for good on a TV that ignores all it is told; and how many looks its name and length outlast it. */
        private val lastFor = if (quiet || names > 1) 0 else if (random.nextInt(4) == 0) Long.MAX_VALUE else random.nextLong(0, 30_000)
        private val lastLength = random.nextLong(10_000, 100_000)
        private var stale = if (quiet && names < 2) random.nextInt(6) else 0

        /** While it loads it may say once that it plays, and then that it is stopped. */
        private val loading = if (quiet) List(random.nextInt(2)) { "PLAYING" } + List(random.nextInt(25)) { "STOPPED" } else emptyList()
        private var buffering = if (quiet && random.nextBoolean()) random.nextLong(0, 10_001) else 0

        /** Where it runs dry once, for how long, and whether it says that it plays then: near its end it looks like one that stands there. */
        private val dryAt = if (random.nextInt(3) == 0 && length > 10_000) random.nextLong(3_000, length) else -1
        private var dry = random.nextLong(0, 20_001)
        private val dryAsPlaying = late != null && random.nextBoolean() && dryAt < length - 25_000

        /** At the song's end: 0 and 1 say so; the others still say that it plays, and 2 stands at its end, 3 tells no place, 4 stands at 0, 5 begins again. */
        private val atEnd = random.nextInt(if (length > 15_000) 6 else 5)
        private val events = List(random.nextInt(3)) { Event.entries.random(random) }
        private val eventsAt = events.runningFold(random.nextLong(if (quiet || names < 2) 3_000 else 25_000, length + 3_000)) { at, _ -> at + random.nextLong(20_000, 60_000) }
        private var next = 0
        private val misses = random.nextInt(4) == 0

        private var now = 0L
        private var place = 0L
        private var played = 0L
        private var overAt: Long? = null
        private var pausedFor = 0L
        private val places = ArrayDeque<Long>()

        /** The place it tells, since when it is another one than before, and the last length it told. */
        private var tells = 0L
        private var toldAt = 0L
        private var toldLength: Long? = null

        /** Whether it has named ours, when the song was last sent somewhere, and whether a new place was told that it reached after that. */
        private var named = false
        private var sentAt = 0L
        private var toldPlace = false
        private var number = 0L

        /** What ended the song before its end, and until when somebody's jump at the TV may not be known yet, or looks like the song begun again. */
        private var ended: Event? = null
        private var unknownTo = 0L
        private var againTo = 0L
        private var unknownFor = 0L
        private var jumpedFrom = 0L

        /** How much it has played when somebody who jumped at the TV stops it too. */
        private var stopsAt = Long.MAX_VALUE
        private var byHand = false

        /** Until when the TV says that it plays, and then that it is stopped, while it loads that. */
        private var playsTo = 0L
        private var stopsTo = 0L

        /** When and where somebody ended the song, and how far from there the watch says; and the last look without an answer. */
        private var endedAt = 0L
        private var stoodAt = 0L
        private var missedAt = 0L
        private var off = 0L
        private var backDue = false
        private var playedOn = false
        val happened = mutableListOf<Event>()

        /** What the watch said that the table gives up on purpose. */
        var givenUp: String? = null
            private set

        private val url = "http://10.0.0.5:4000/Kq3xRandomPart"
        private val watch = DlnaWatch(url, phones, quiet, 0)

        override fun toString() = "length $length, phone's $phones, late $late, each $each, names $names, finds $finds $wrongLength, last for $lastFor of $lastLength, quiet $quiet, loading ${loading.size}, dry at $dryAt as playing $dryAsPlaying, " +
            "at end $atEnd, events ${events.zip(eventsAt)}, happened $happened, at $place over $overAt, off $off, $now ms"

        private fun happens(event: Event) {
            stoodAt = place
            endedAt = now
            when (event) {
                Event.PAUSE -> {
                    pausedFor = random.nextLong(1_000, 600_001)
                    if (random.nextBoolean()) watch.pressed(now)
                }
                Event.SEEK -> {
                    // Where it was before is too near for a late TV.
                    if (length < 30_000) return
                    place = random.nextLong(0, length)
                    watch.moved(place, now)
                    sentAt = now
                    toldPlace = false
                    if (quiet && random.nextBoolean()) {
                        playsTo = now + random.nextLong(0, 1_500)
                        stopsTo = playsTo + random.nextLong(0, 8_000)
                    }
                }
                Event.JUMP -> {
                    // Nobody could know of it.
                    if (late == null) return
                    val to = random.nextLong(0, length)
                    unknown(late + 4 * each + 6_000)
                    byHand = false
                    jumpedFrom = place
                    if (random.nextInt(3) == 0) stopsAt = played + random.nextLong(500, 10_000)
                    if (to < 12_000) againTo = unknownTo
                    place = to
                }
                Event.TAKEOVER -> if (!named) return else {
                    ended = event
                    place = 0
                }
                else -> ended = event
            }
            happened += event
        }

        private fun unknown(forMs: Long) {
            unknownFor = forMs
            unknownTo = maxOf(unknownTo, now + forMs)
        }

        private fun playedByHand(unknownFor: Long) {
            unknown(unknownFor)
            byHand = true
        }

        /** Lets [TICK] pass. */
        private fun tick() {
            now += TICK
            if (ended == Event.STOP || ended == Event.FAIL || ended == Event.OFF) return
            // Its places are in a row no more, or stand.
            if (now < unknownTo && (state() != "PLAYING" || dryAt in 0..place && dry > 0)) unknownTo = now + unknownFor
            when {
                pausedFor > 0 -> {
                    pausedFor -= TICK
                    // Played on with the remote it may be over before a look.
                    if (pausedFor <= 0) if (random.nextBoolean()) watch.resumed(now) else playedByHand(3_000)
                }
                now < stopsTo -> Unit
                buffering > 0 -> buffering -= TICK
                place >= dryAt && dryAt >= 0 && dry > 0 -> dry -= TICK
                else -> {
                    if (overAt == null && ended == null && next < events.size && played >= eventsAt[next]) happens(events[next++])
                    if (overAt == null && ended == null && played >= stopsAt) {
                        happens(Event.STOP)
                        stopsAt = Long.MAX_VALUE
                    }
                    played += TICK
                    if (overAt == null || atEnd == 5) place += TICK
                    if (place >= length && ended == null) {
                        overAt = overAt ?: now
                        place = if (atEnd > 3) 0 else length
                    }
                }
            }
            places.addLast(place)
            if (places.size > 60) places.removeFirst()
            if (now % each == 0L && late != null) {
                val at = places[maxOf(0, places.size - 1 - (late / TICK).toInt())]
                if (at / 1_000 != tells / 1_000) toldAt = now
                tells = at
            }
        }

        private fun found() = when (finds) {
            0 -> null
            1 -> length
            4 -> if (played < 5_000) 1_000 else length
            else -> wrongLength
        }

        private fun look(state: String): DlnaLook {
            val taken = ended == Event.TAKEOVER
            val last = names == 3 || stale > 0
            if (state == "PLAYING" && stale > 0) stale--
            val finds = if (taken) null else if (last) lastLength else found()?.let { it / 1_000 * 1_000 }
            if (state == "PLAYING" && finds != null) toldLength = finds
            if (!last && names < 2) named = true
            val at = if (late == null) listOf(0L, null).random(random) else if (overAt != null && atEnd == 3) null else tells / 1_000 * 1_000
            if (state == "PLAYING" && at != null && at > 0) {
                if (at != number && now / each * each - late!! > sentAt) toldPlace = true
                number = at
            }
            return DlnaLook(
                state,
                failed = ended == Event.FAIL,
                url = if (taken) listOf("http://10.0.0.9/other", null).random(random) else if (last) "http://10.0.0.5:4000/last" else listOf(url, "HTTP://10.0.0.5:4000//KQ3XRANDOMPART?x=1", null)[names],
                positionMs = at,
                durationMs = finds ?: listOf(0L, null).random(random),
            )
        }

        private fun state() = when {
            ended == Event.STOP || ended == Event.FAIL -> "STOPPED"
            pausedFor > 0 -> "PAUSED_PLAYBACK"
            now < stopsTo -> if (now < playsTo) "PLAYING" else "STOPPED"
            buffering > 0 || dryAt in 0..place && dry > 0 && !dryAsPlaying -> "TRANSITIONING"
            overAt == null || atEnd > 1 || ended != null -> "PLAYING"
            else -> listOf("STOPPED", "NO_MEDIA_PRESENT")[atEnd]
        }

        private val lengths get() = listOfNotNull(phones, toldLength)

        /** Whether the song could seem to be in its last seconds: a place is up to 10 s behind the clock where the TV was silent about it, and a second or two always. */
        private fun mayBeNearEnd(): Boolean {
            val ahead = if (late == null) lastFor.coerceAtMost(40_000) + 5_000 else minOf(now - toldAt, 10_000) + 3_000
            // A length told too short is known once a place is told that is past it.
            return lengths.any { place + ahead >= nearEnd(it) && (it == lengths.max() || late == null || tells < it + 4_000 || now - toldAt < 3_000) }
        }

        private fun nearEnd(length: Long) = if (length < 10_000) length / 2 else length - 5_000

        /** Which line of the table gives up on [end], or on no end at all; null when none does. */
        private fun line(end: DlnaEnd?): String? {
            val over = overAt
            val whole = phones ?: toldLength
            val slow = (late ?: 0) + 2_300
            return when {
                over == null && phones == null && whole != null && whole < length - 2_000 && maxOf(place, stoodAt) + 12_000 >= nearEnd(whole) && (end == DlnaEnd.NEXT || end == DlnaEnd.UNTOLD) -> "the only length too short"
                over == null && end == DlnaEnd.STOPPED && now < stopsTo + 3_000 -> "KJB's own jump, a place, and then two stops while it loads"
                over == null && end == DlnaEnd.NEXT -> when {
                    now < stopsTo + 3_000 && lengths.any { place + 2_000 >= nearEnd(it) } -> "KJB's own jump into the last 5 seconds, and stops while it loads"
                    ended != null -> if (now < unknownTo && !byHand && lengths.any { jumpedFrom + 10_000 >= nearEnd(it) }) "a jump back with the remote, and a stop before it was told" else if (mayBeNearEnd()) "stopped in the last 5 seconds, or a few more" else null
                    whole == null -> null
                    now < againTo && jumpedFrom + 6_500 >= whole -> "from the last seconds back into the first 10"
                    dryAsPlaying && place >= dryAt && lengths.any { dryAt in it - 16_000..it + 8_000 } -> "stands still for 15 seconds in the last 15"
                    whole < 16_000 && place > whole - 2_300 -> "up to 2 seconds early in a song of 12"
                    else -> null
                }
                over != null -> when {
                    whole == null -> "no length from phone or TV"
                    over < unknownTo -> if (byHand) "played on with the remote in the last seconds" else "a jump ahead with the remote into the last seconds"
                    phones == null && end != null && (over < 12_000 || !toldPlace) -> "no length on the phone, and under 10 seconds or no place"
                    phones == null && length < nearEnd(whole) + slow -> if (whole > length + 1_000) "the only length too long" else "a late place"
                    late == null && playedOn -> "played on with the remote where no place is told"
                    phones != null && phones > length + 3_000 && (late == null || atEnd == 5) -> "the phone's length too long"
                    atEnd == 5 && over - sentAt < slow + 2 * each -> "KJB's own jump just before the end of a song that the TV repeats"
                    !toldPlace && Event.SEEK in happened -> "no place after KJB's jump"
                    late != null && lengths.any { it > length - 4_000 && length < nearEnd(it) + slow } -> "a late place"
                    else -> null
                }
                else -> null
            }
        }

        /** What is wrong with [end], with when it came or with where the song is said to be; null when nothing is. */
        private fun wrong(end: DlnaEnd, state: String): String? {
            val over = overAt
            val expected = when {
                backDue -> DlnaEnd.BACK
                state == "PAUSED_PLAYBACK" && ended != Event.OFF -> null
                ended == Event.TAKEOVER -> DlnaEnd.TAKEN
                ended == Event.STOP -> DlnaEnd.STOPPED
                ended == Event.FAIL -> DlnaEnd.FAILED
                ended == Event.OFF -> DlnaEnd.LOST
                over == null -> null
                !toldPlace && atEnd > 1 -> DlnaEnd.UNTOLD
                else -> DlnaEnd.NEXT
            }
            if (end != expected) {
                givenUp = if (expected == DlnaEnd.UNTOLD) null else line(end)
                return if (givenUp != null) null else "$end, not $expected"
            }
            if (end == DlnaEnd.NEXT) {
                // One that stands has 15 seconds from its last place on, or from a look it didn't answer.
                val limit = 20_000 + if (atEnd > 1) (late ?: 0) + each else 0
                if (now - maxOf(over!!, missedAt) <= limit) return null
                givenUp = line(end)
                return if (givenUp != null) null else "NEXT, too late"
            }
            if (end == DlnaEnd.BACK || end == DlnaEnd.UNTOLD || endedAt < unknownTo || late == null && (playedOn || phones == null && (toldLength ?: length) < length - 2_000)) return null
            off = watch.place - stoodAt
            val ahead = 4_000 + (if (dryAsPlaying) 10_000 else 0) + if (ended == Event.TAKEOVER) now - endedAt else 0
            val behind = 6_000 + (late ?: 0) + if (phones == null) 10_000 else 0
            return if (off in -behind..ahead) null else "$end, its place ${if (off > 0) "ahead" else "behind"}"
        }

        /** What is wrong with what the watch says of this song; null when nothing is. */
        fun run(): String? {
            while (now < lastFor) {
                repeat(random.nextInt(10, 14)) { now += TICK }
                val state = if (now + 5_000 < lastLength || lastFor == Long.MAX_VALUE) "PLAYING" else "TRANSITIONING"
                val end = watch.see(DlnaLook(state, url = "http://10.0.0.5:4000/last", positionMs = (now + 5_000) / 1_000 * 1_000, durationMs = lastLength), now) ?: continue
                return if (end == DlnaEnd.UNHEARD && lastFor == Long.MAX_VALUE) null else "$end of the last song"
            }
            for (state in loading) {
                repeat(random.nextInt(10, 14)) { now += TICK }
                watch.see(look(state), now)?.let { return "$it while loading" }
            }
            while (now < 3_000_000) {
                repeat(random.nextInt(10, 14)) { tick() }
                val state = state()
                val missed = ended == Event.OFF || misses && random.nextInt(20) == 0
                if (missed) missedAt = now
                val end = watch.see(if (missed) null else look(state), now) ?: continue
                wrong(end, state)?.let { return it }
                if (givenUp != null) return null
                if (backDue) {
                    backDue = false
                    continue
                }
                val again = (ended == Event.STOP || ended == Event.OFF) && names < 2 && place < length - 5_000 && random.nextBoolean()
                repeat(if (again) random.nextInt(60) else 60) {
                    repeat(10) { tick() }
                    watch.see(if (ended == Event.OFF) null else look(state()), now)?.let { return "$it after $end" }
                }
                if (!again) return null
                // Somebody plays on with the remote.
                ended = null
                backDue = true
                playedOn = true
                sentAt = now
                toldPlace = false
                playedByHand((late ?: 0) + 2 * each + 4_000)
            }
            givenUp = line(null)
            return if (givenUp != null) null else "no end"
        }
    }

    @Test
    fun `whatever its habits, a TV's song ends once, at its end, or as somebody ended it`() {
        val wrong = mutableListOf<Pair<String, String>>()
        val happened = mutableListOf<Event>()
        val givenUp = mutableListOf<String>()
        var known = 0
        for (seed in 0..<SEEDS) {
            val tv = Tv(seed)
            tv.run()?.let { wrong += it to "seed $seed: $it; $tv" }
            happened += tv.happened
            tv.givenUp?.let(givenUp::add)
            if (tv.givenUp != null && tv.phones != null) known++
        }
        val kinds = wrong.groupBy({ it.first }, { it.second })
        assertEquals("${wrong.size} seeds read wrongly: ${kinds.mapValues { it.value.size }}, given up: ${givenUp.groupingBy { it }.eachCount()}", "", kinds.values.joinToString("\n") { it.take(4).joinToString("\n") })
        for (event in Event.entries) assertTrue("$event is drawn often enough", happened.count { it == event } > SEEDS / 40)
        assertTrue("given up ${givenUp.size} times, $known where the phone knows the length", givenUp.size < SEEDS / 6 && known < SEEDS / 24)
    }

    private companion object {
        const val SEEDS = 20_000
        const val TICK = 100L
    }
}
