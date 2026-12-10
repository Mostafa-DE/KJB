package app.lyrify.huddle

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ForkJoinPool
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray

/**
 * The tap checker's search, on [TimelineModel] and the JVM's pool and atomics: every trace of up to [GATE_DEPTH] events of
 * each [Profile] within its bounds, by default [SEARCH_TAPS] and [SEARCH_MAX] (bounded exhaustive, reduced by sleep sets
 * and a room memo, see [search]); "three taps" takes 3 taps and short steps two events shallower. TIMELINE_DEPTH
 * (environment) raises the depth, and TIMELINE_TRACES runs that many seeded random traces, for the full run (17.4: 10 and
 * 10^6).
 */
class TimelineSearchTest : TimelineModel() {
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
    fun `the full run's random traces break no promise`() {
        randomRun(System.getenv("TIMELINE_TRACES")?.toIntOrNull() ?: return)
    }

    private companion object {
        /** The search walks the rooms this many events in on [SEARCH_THREADS] threads; its memo has 2^[GATE_MEMO_BITS] slots (64 MB) at the gate, 2^[MEMO_BITS] (512 MB) past it. */
        const val SPLIT = 4
        const val SEARCH_THREADS = 8
        const val GATE_MEMO_BITS = 23
        const val MEMO_BITS = 26
    }
}
