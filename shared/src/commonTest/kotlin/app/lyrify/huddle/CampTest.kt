package app.lyrify.huddle

import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.settings.CampSettings
import app.lyrify.stats.DriverSql
import app.lyrify.stats.testSqlDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.math.ln
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A Camp (spec 2 and Amendments 1 and 2): the shared timeline, the clock, drift, the filler, and the host's and members'
 * machines on phones joined by a fake Huddle, each with a fake player and fake song files, in virtual time. Made-up names
 * only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CampTest {
    // The shared timeline

    private val ferry = CardSong("Night Ferry", "Kit Calloway", "Harbour Glass", 240_000)
    private val camp = "c".repeat(22)

    private fun state(
        positionMs: Long = 0,
        serverMs: Long = SERVER,
        playing: Boolean = true,
        seq: Long = 1,
        song: CardSong? = lantern,
        next: List<CampSong> = listOf(CampSong(bell, "h-bell"), CampSong(ferry, "h-ferry")),
        members: List<CampMember> = emptyList(),
        control: CampControl = CampControl.HOST,
        membersAdd: Boolean = false,
        autoSend: Boolean = true,
        startMs: Long? = null,
    ) = Message.CampState("s$seq", 0, camp, seq, serverMs, positionMs, playing, song, song?.let { "h-lantern" }, next = next, members = members, control = control, membersAdd = membersAdd, autoSend = autoSend, startMs = startMs)

    @Test
    fun `any phone works out the song and place from the state across song ends and nothing past the last song`() {
        val start = state(positionMs = 190_000)
        assertEquals(CampPlace(0, lantern, "h-lantern", 190_000, SERVER - 190_000), campPlace(start, SERVER))
        assertEquals(CampPlace(0, lantern, "h-lantern", 200_999, SERVER - 190_000), campPlace(start, SERVER + 10_999))
        // The lantern is 201,000 ms long: 11 s on, the bell has just begun.
        assertEquals(CampPlace(1, bell, "h-bell", 0, SERVER + 11_000), campPlace(start, SERVER + 11_000))
        assertEquals(CampPlace(2, ferry, "h-ferry", 1_000, SERVER + 11_000 + 187_500), campPlace(start, SERVER + 11_000 + 188_500))
        assertNull(campPlace(start, SERVER + 11_000 + 187_500 + 240_000), "past the last song the Camp waits for a new state")
        // Paused for everyone: the place stands.
        assertEquals(190_000L, campPlace(state(positionMs = 190_000, playing = false), SERVER + 60_000)!!.positionMs)
        assertNull(campPlace(state(song = null), SERVER), "the host plays something else")
        // A phone whose clock reads a little before the state's time stays at the state's place.
        assertEquals(190_000L, campPlace(start, SERVER - 500)!!.positionMs)
    }

    @Test
    fun `a state moved on to now names the song playing then with the songs after it`() {
        val moved = state(positionMs = 190_000).rebased(SERVER + 12_000)
        assertEquals(bell, moved.song)
        assertEquals("h-bell", moved.hash)
        assertEquals(1_000L, moved.positionMs)
        assertEquals(SERVER + 12_000, moved.serverMs)
        assertEquals(listOf(CampSong(ferry, "h-ferry")), moved.next)
        assertEquals(campPlace(state(positionMs = 190_000), SERVER + 99_000)!!.copy(index = 0), campPlace(moved, SERVER + 99_000)!!.copy(index = 0))
        // Paused, it stays; past the end, nothing plays.
        assertEquals(190_000L, state(positionMs = 190_000, playing = false).rebased(SERVER + 99_000).positionMs)
        assertNull(state(positionMs = 190_000).rebased(SERVER + 900_000).song)
    }

    @Test
    fun `a state moved on names who added the song playing then as its next song told it 4_3`() {
        val told = state(positionMs = 190_000, next = listOf(CampSong(bell, "h-bell", by = "s-kit", favourite = true), CampSong(ferry, "h-ferry"))).copy(by = "s-wren")
        assertEquals("s-wren", told.rebased(SERVER + 1_000).by, "still the first song")
        val moved = told.rebased(SERVER + 12_000)
        assertEquals("s-kit", moved.by)
        assertTrue(moved.favourite)
        val last = told.rebased(SERVER + 12_000 + 187_000)
        assertEquals(ferry, last.song)
        assertNull(last.by, "a song no one is known to have added")
        assertFalse(last.favourite)
    }

    // The clock

    /** A clock sample at [atMs] of the phone's monotonic clock: [rttMs] there and back, [upMs] of it on the way there. */
    private fun sample(atMs: Long, rttMs: Long, upMs: Long, offsetMs: Long = OFFSET) =
        ClockSample(atMs * 1_000_000, (atMs + upMs + offsetMs).toDouble(), (atMs + rttMs) * 1_000_000)

    @Test
    fun `the clock takes the middle of where the bounds of its last 16 samples meet and jitter moves it no more than half the best trip`() {
        val clock = CampClock()
        assertFalse(clock.ready)
        assertNull(clock.serverNow(0))
        // Round trips of 80 to 290 ms, each split unevenly: the best has 20 ms, 12 of them on the way there. Each sample's
        // reading is within half its trip of the true offset; they all meet from 1 ms under it to 5 ms over (ck1).
        val trips = listOf(80L to 70L, 150L to 10L, 20L to 12L, 290L to 280L, 120L to 5L, 60L to 50L, 200L to 20L, 90L to 89L)
        trips.forEachIndexed { i, (rtt, up) -> assertTrue(clock.add(sample(i * 250L, rtt, up))) }
        assertTrue(clock.ready)
        // The round trip now: the best of the newest 3 (60, 200 and 90 ms), not the best kept.
        assertEquals(60L, clock.rttMs)
        assertEquals(OFFSET + 2, clock.offsetMs)
        assertTrue(abs(clock.offsetMs!! - OFFSET) <= 20 / 2)
        assertEquals(5_000 + OFFSET + 2, clock.serverNow(5_000 * 1_000_000L))
        assertFalse(clock.weak)
        // A round trip over a second is dropped. Over 16 samples, the widest goes, never the newest 3 (council round 4, Fable
        // P3-9, fx6 item 4): 16 slow ones after, the best sample stays the clock.
        assertFalse(clock.add(sample(3_000, 1_001, 500)))
        repeat(16) { assertTrue(clock.add(sample(10_000L + it * 250, 310, 160, OFFSET + 7))) }
        assertEquals(310L, clock.rttMs)
        assertEquals(OFFSET + 2, clock.offsetMs)
        assertTrue(clock.weak, "over 300 ms: a weak connection")
    }

    @Test
    fun `under jittered round trips the clock comes within half the best trip of the true offset nearer than the fastest sample alone a fast reading off by more than its trip dropped`() {
        // ck1 (ss1-spec 3): the offset was the fastest sample's own reading, however unevenly its trip was split, and one
        // fast reading off by more than its trip (stamped late on its way) was the clock. 50 bursts of 16, each way 10 ms
        // and a jitter of 30 ms on average, one such reading 150 ms off somewhere in each.
        var error = 0L
        var fastestError = 0L
        repeat(50) { seed ->
            val random = Random(seed)
            val clock = CampClock()
            val trips = List(16) { (10 + (-ln(1 - random.nextDouble()) * 30).toLong()) to (10 + (-ln(1 - random.nextDouble()) * 30).toLong()) }
            val late = random.nextInt(trips.size + 1)
            trips.forEachIndexed { i, (up, down) ->
                if (i == late) clock.add(sample(i * 125L - 60, 4, 2, OFFSET + 150))
                clock.add(sample(i * 125L, up + down, up))
            }
            if (late == trips.size) clock.add(sample(trips.size * 125L, 4, 2, OFFSET + 150))
            val off = abs(clock.offsetMs!! - OFFSET)
            val best = trips.minOf { (up, down) -> up + down }
            assertTrue(off * 2 <= best + 1, "burst $seed: $off ms off, best trip $best ms")
            error += off
            fastestError += trips.minBy { (up, down) -> up + down }.let { (up, down) -> abs(up - down) / 2 }
        }
        assertTrue(error < fastestError, "$error ms off in all, the fastest samples alone $fastestError ms")
    }

    @Test
    fun `the round trip and a weak connection go by the newest 3 samples so a link gone slow shows at once`() {
        // ck1 review (Grok): the round trip was the best kept, and once steady the window spans 10 minutes, so a member's
        // guess waited for an answer as on the fast link long after it went slow, and Weak connection never showed.
        val clock = CampClock()
        repeat(16) { assertTrue(clock.add(sample(it * 125L, 40, 20))) }
        assertEquals(40L, clock.rttMs)
        repeat(3) { assertTrue(clock.add(sample(30_000L + it * 125, 600, 300))) }
        assertEquals(600L, clock.rttMs)
        assertTrue(clock.weak)
        assertEquals(OFFSET, clock.offsetMs, "the fast samples still tell the offset")
    }

    @Test
    fun `a fast sample minutes old gives way to a fresh one as the phone's clock drifts`() {
        // ck1: once steady the Camp samples every 2 minutes, so the window holds samples up to 10 minutes old, and a phone's
        // clock drifts tens of ppm off the server's. The fastest sample was the clock however old it was.
        val clock = CampClock()
        assertTrue(clock.add(sample(0, 10, 5)))
        assertTrue(clock.add(sample(125, 40, 20)))
        assertTrue(clock.add(sample(250, 40, 20)))
        assertEquals(OFFSET, clock.offsetMs)
        // 10 minutes on, the phone's clock 50 ppm slow: the server is 30 ms further ahead. The old samples' bounds grew by
        // up to 100 ppm of their age (60 ms), so the first fresh one meets them, and it is the clock.
        assertTrue(clock.add(sample(600_000, 40, 20, OFFSET + 30)))
        assertFalse(clock.doubted)
        assertEquals(OFFSET + 30, clock.offsetMs)
    }

    @Test
    fun `the clock settles on 3 samples never on one and one sample far off is doubted 3 agreeing far off start it over`() {
        // cs1 item 8 (Grok #4b): one sample under 300 ms settled the clock, and after a network change the best sample of
        // up to two minutes before stayed the authority. ck1: one good sample far off was the clock at once, though one
        // reading off by more than its trip (stamped late) is all it takes; now it is doubted till 3 agree.
        val clock = CampClock()
        assertTrue(clock.add(sample(0, 250, 125)))
        assertFalse(clock.settled, "one sample")
        assertTrue(clock.add(sample(250, 80, 40)))
        assertFalse(clock.settled)
        assertTrue(clock.add(sample(500, 120, 60)))
        assertTrue(clock.settled)
        assertEquals(OFFSET, clock.offsetMs)
        assertFalse(clock.doubted)
        // A weak sample far off moves nothing: the samples before stay the clock.
        assertTrue(clock.add(sample(750, 600, 300, offsetMs = OFFSET + 2_000)))
        assertEquals(OFFSET, clock.offsetMs)
        assertTrue(clock.settled)
        assertTrue(clock.doubted)
        // A good one 500 ms off moves nothing either, and one that meets the clock ends the doubt.
        assertTrue(clock.add(sample(1_000, 200, 100, offsetMs = OFFSET + 500)))
        assertEquals(OFFSET, clock.offsetMs)
        assertTrue(clock.doubted)
        assertTrue(clock.add(sample(1_250, 100, 50)))
        assertFalse(clock.doubted)
        assertEquals(OFFSET, clock.offsetMs)
        // 3 in a row 500 ms off that agree: the samples before go, and the clock is settled on them.
        assertTrue(clock.add(sample(1_500, 200, 100, offsetMs = OFFSET + 500)))
        assertTrue(clock.add(sample(1_750, 200, 100, offsetMs = OFFSET + 500)))
        assertEquals(OFFSET, clock.offsetMs)
        assertTrue(clock.add(sample(2_000, 200, 100, offsetMs = OFFSET + 500)))
        assertFalse(clock.doubted)
        assertEquals(OFFSET + 500, clock.offsetMs)
        assertTrue(clock.settled)
    }

    // Drift

    @Test
    fun `drift under 60 ms is left 60 to 400 ms runs 2 or 4 percent slower or faster for as long as closing it takes over 400 ms seeks ahead of the aim`() {
        assertEquals(Drift(1f), drift(59, AIM, 120))
        assertEquals(Drift(1f), drift(-59, AIM, 120))
        assertEquals(Drift(0.98f, forMs = 3_000), drift(60, AIM, 120))
        assertEquals(Drift(1.02f, forMs = 3_000), drift(-60, AIM, 120))
        assertEquals(Drift(0.98f, forMs = 7_450), drift(149, AIM, 120))
        assertEquals(Drift(0.96f, forMs = 3_750), drift(150, AIM, 120))
        assertEquals(Drift(1.04f, forMs = 5_000), drift(-200, AIM, 120))
        assertEquals(Drift(1.04f, forMs = 10_000), drift(-400, AIM, 120))
        assertEquals(Drift(1f, AIM + 120), drift(401, AIM, 120))
        assertEquals(Drift(1f, AIM + 300), drift(-401, AIM, 300))
    }

    /**
     * A member following [minutes] of one long song, its player's place [startOffMs] off the aim, each read of it off by up
     * to [jitterMs] either way at random and by the speed's own bias as in a phone's capture (sync441): (1 - speed) x 3.45 s
     * while at a speed (+138 ms at 0.96), and after each change a part of it fading over 1.5 s (+249 ms at first from 1 to
     * 0.96). [slipMs] behind every 2 minutes (an underrun). The speeds it played, a step each, and its place off the aim
     * after each. No step seeks.
     */
    private fun noisyFollow(minutes: Int, jitterMs: Long, startOffMs: Long = 0, slipMs: Long = 0): List<Pair<Float, Long>> {
        val noise = Random(7)
        val copies = mapOf("h-lantern" to lanternCopy)
        val long = lantern.copy(durationMs = 3_600_000)
        var t = 0L
        val follower = CampFollower { t * 1_000_000 }
        var heard = 60_000.0 + startOffMs
        var speed = 1f
        var was = 1f
        var changedAt = Long.MIN_VALUE / 2
        return List(minutes * 60_000 / CampFollower.STEP_MS.toInt()) {
            if (t > 0 && t % 120_000 == 0L) heard -= slipMs
            val bias = (1 - speed) * 3_450 + (was - speed) * 2_775 * (1 - (t - changedAt) / 1_500.0).coerceAtLeast(0.0)
            val read = heard.toLong() + bias.toLong() + noise.nextLong(-jitterMs, jitterMs + 1)
            val step = follower.step(state(positionMs = 60_000, song = long, next = emptyList()), SERVER + t, 0, at(lanternCopy.path, read, speed = speed), copies::get) { _, _ -> null }
            assertNull(step.seekTo, "no seek at $t")
            if (step.speed != speed) {
                was = speed
                changedAt = t
            }
            speed = step.speed
            t += CampFollower.STEP_MS
            heard += speed * CampFollower.STEP_MS
            speed to (heard.toLong() - (60_000 + t))
        }
    }

    @Test
    fun `reads off by up to 60 ms either way leave a steady member at 1 at least 95 percent of the time changing speed at most twice a minute and only through 1 sync441`() {
        val speeds = noisyFollow(minutes = 10, jitterMs = 60).map { it.first }
        val changes = (listOf(1f) + speeds).zipWithNext().filter { (a, b) -> a != b }
        assertTrue(changes.size <= 20, "speed changes: ${changes.size}")
        assertTrue(changes.all { (a, b) -> a == 1f || b == 1f }, "no direction flipped without a rest at 1: $changes")
        assertTrue(speeds.count { it == 1f } >= speeds.size * 95 / 100, "at 1: ${speeds.count { it == 1f }} of ${speeds.size}")
    }

    @Test
    fun `a 200 ms underrun every 2 minutes under reads off by up to 60 ms and by each speed change is closed by speed each time in step before the next sync441`() {
        val follow = noisyFollow(minutes = 10, jitterMs = 60, slipMs = 200)
        val speeds = follow.map { it.first }
        val changes = (listOf(1f) + speeds).zipWithNext().filter { (a, b) -> a != b }
        val beforeEach = (1..5).map { follow[it * 240 - 1].second }
        assertTrue(changes.size <= 4 * 4, "at most two corrections an underrun: $changes")
        assertTrue(changes.all { (a, b) -> a == 1f || b == 1f }, "no direction flipped without a rest at 1: $changes")
        assertTrue(speeds.count { it == 1f } >= speeds.size * 90 / 100, "at 1: ${speeds.count { it == 1f }} of ${speeds.size}")
        assertTrue(beforeEach.all { abs(it) <= 40 }, "off before each underrun and at the end: $beforeEach")
    }

    @Test
    fun `a member 200 ms behind under reads off by up to 30 ms is in step within 15 s by speed alone sync441`() {
        val follow = noisyFollow(minutes = 1, jitterMs = 30, startOffMs = -200)
        val at15 = follow[(15_000 / CampFollower.STEP_MS).toInt() - 1].second
        assertTrue(abs(at15) <= 40, "off at 15 s: $at15 ms")
        assertTrue(follow.none { it.first < 1f }, "it went faster, never slower")
    }

    @Test
    fun `a member 100 ms off either way runs 2 percent slower or faster for the whole 5 s that closes it unbroken then 1 sync441`() {
        for ((offMs, speed) in listOf(100L to 0.98f, -100L to 1.02f)) {
            val follow = noisyFollow(minutes = 1, jitterMs = 0, startOffMs = offMs)
            val speeds = follow.map { it.first }
            val from = speeds.indexOf(speed)
            assertEquals(List(10) { speed } + 1f, speeds.subList(from, from + 11), "$offMs ms: $speeds")
            assertEquals(10, speeds.count { it != 1f }, "$offMs ms, that run alone: $speeds")
            assertTrue(abs(follow[from + 10].second) <= 10, "$offMs ms, in step after it: ${follow[from + 10].second} ms")
        }
    }

    @Test
    fun `a member 300 ms ahead under reads the slowing itself biases over 400 ms runs 4 percent slower for its whole correction never sought and never faster sync441`() {
        val follow = noisyFollow(minutes = 1, jitterMs = 30, startOffMs = 300)
        val speeds = follow.map { it.first }
        assertTrue(speeds.none { it > 1f }, "it went slower, never faster: $speeds")
        assertEquals(1, (listOf(1f) + speeds).zipWithNext().count { (a, b) -> a == 1f && b == 0.96f }, "one run at 0.96, unbroken: $speeds")
        val at15 = follow[(15_000 / CampFollower.STEP_MS).toInt() - 1].second
        assertTrue(abs(at15) <= 40, "off at 15 s: $at15 ms")
    }

    /**
     * A member 200 ms ahead, its reads at rest slowing it 4 percent at 3.5 s for 5 s: the follower, and a step of it at a
     * time (ms) with its player as it is then.
     */
    private fun slowed(timeline: (Long) -> Message.CampState = { state(positionMs = 60_000) }): Pair<CampFollower, (Long, CampAt) -> CampStep> {
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy)
        val step = { t: Long, at: CampAt ->
            now = t
            follower.step(timeline(t), SERVER + t, 0, at, copies::get) { _, _ -> null }
        }
        for (t in 0L..3_000L step CampFollower.STEP_MS) step(t, at(lanternCopy.path, 60_200 + t))
        assertEquals(CampStep(speed = 0.96f), step(3_500, at(lanternCopy.path, 63_700)))
        assertEquals(CampStep(speed = 0.96f), step(4_000, at(lanternCopy.path, 64_180, speed = 0.96f)))
        return follower to step
    }

    @Test
    fun `the output moving ends a speed correction at 1 at once never run on after the route settles sync441`() {
        val (follower, step) = slowed()
        follower.rerouted()
        assertEquals(CampStep(), step(4_500, at(lanternCopy.path, 64_660, speed = 0.96f)))
        assertEquals(CampStep(), step(4_500 + CampFollower.ROUTE_SETTLE_MS, at(lanternCopy.path, 66_660)))
    }

    @Test
    fun `a hold by the phone ends a speed correction at 1 at once never run on after it sync441`() {
        val (_, step) = slowed()
        assertEquals(CampStep(), step(4_500, at(lanternCopy.path, 64_660, speed = 0.96f, suppressed = true)))
        assertEquals(CampStep(), step(5_000, at(lanternCopy.path, 65_160)))
    }

    @Test
    fun `reads in the 2 s after a correction's speed is back at 1 are off by the change itself and are never decided on sync441`() {
        val (_, step) = slowed()
        for (t in 4_500L..8_000L step CampFollower.STEP_MS) step(t, at(lanternCopy.path, 60_000 + t + 200 - (t - 3_500) * 4 / 100, speed = 0.96f))
        assertEquals(CampStep(), step(8_500, at(lanternCopy.path, 68_500, speed = 0.96f)), "the correction over, in step")
        // Its first reads at 1 read 200 ms ahead for 2 s, as a change can (a phone's capture: up to 249 ms), so a settle any
        // shorter decides on them.
        for (t in 9_000L..11_000L step CampFollower.STEP_MS) assertEquals(CampStep(), step(t, at(lanternCopy.path, 60_000 + t + 200)), "a read off by the change at $t")
        for (t in 11_500L..16_000L step CampFollower.STEP_MS) assertEquals(CampStep(), step(t, at(lanternCopy.path, 60_000 + t)), "a read at rest at $t")
    }

    @Test
    fun `buffering ends a speed correction at 1 at once never run on after it sync441`() {
        val (_, step) = slowed()
        assertEquals(CampStep(), step(4_500, at(lanternCopy.path, 64_660, speed = 0.96f, buffering = true)))
        assertEquals(CampStep(), step(5_000, at(lanternCopy.path, 65_160)))
    }

    @Test
    fun `a pause for everyone ends a speed correction so a Play before its end plays at 1 a pause that seeks the player too sync441 r2`() {
        // Opus r2, Grok r2: the pause kept the correction's end, and a Play before then ran the old speed again.
        // Paused 160 ms behind the player, which stays there; 660 ms behind, which seeks it there.
        for ((pausedAt, sought) in listOf(64_500L to null, 64_000L to 64_000L)) {
            val (follower, step) = slowed { t ->
                when {
                    t < 4_500 -> state(positionMs = 60_000)
                    t < 5_000 -> state(positionMs = pausedAt, serverMs = SERVER + 4_500, seq = 2, playing = false)
                    else -> state(positionMs = pausedAt, serverMs = SERVER + 5_000, seq = 3)
                }
            }
            assertEquals(CampStep(seekTo = sought, playing = false), step(4_500, at(lanternCopy.path, 64_660, speed = 0.96f)), "paused at $pausedAt")
            val held = sought ?: 64_660
            assertEquals(CampStep(), step(5_000, at(lanternCopy.path, held, playing = false)), "played from $pausedAt")
            follower.ready()
            assertEquals(CampStep(), step(6_500, at(lanternCopy.path, held + 1_500)), "at 1 after the settle, from $pausedAt")
        }
    }

    @Test
    fun `a slip over 400 ms against the bias a correction's speed reads is sought at once and one with it runs the correction out sync441 r2`() {
        // Opus r2: a real slip waited for the correction's end, up to 10 s. Slowing reads ahead, so a read 500 ms behind is
        // no bias of it.
        // Its first read keeps the correction's speed till a second confirms it (Opus r3: 0.96, 1.04, 0.96 on reads hovering
        // around -400).
        val (_, behind) = slowed()
        assertEquals(CampStep(speed = 0.96f), behind(4_500, at(lanternCopy.path, 64_000, speed = 0.96f)))
        assertEquals(CampStep(seekTo = 65_000 + 120 + CampFollower.DIP_OUT_MS, dip = true), behind(5_000, at(lanternCopy.path, 64_480, speed = 0.96f)))
        val (_, hovering) = slowed()
        assertEquals(CampStep(speed = 0.96f), hovering(4_500, at(lanternCopy.path, 64_090, speed = 0.96f)))
        assertEquals(CampStep(speed = 0.96f), hovering(5_000, at(lanternCopy.path, 64_610, speed = 0.96f)))
        assertEquals(CampStep(speed = 0.96f), hovering(5_500, at(lanternCopy.path, 65_090, speed = 0.96f)))
        val (_, ahead) = slowed()
        assertEquals(CampStep(speed = 0.96f), ahead(4_500, at(lanternCopy.path, 65_000, speed = 0.96f)))
        assertEquals(CampStep(speed = 0.96f), ahead(5_000, at(lanternCopy.path, 65_480, speed = 0.96f)))
    }

    @Test
    fun `the seek lead starts at 120 ms and moves three tenths toward each seek's time within 0 to 600 ms`() {
        assertEquals(120L, CampFollower { 0 }.leadMs(CampSeek.IN_SONG))
        assertEquals(180L, seekLead(120, 320))
        assertEquals(84L, seekLead(120, 0))
        assertEquals(600L, seekLead(590, 5_000))
        assertEquals(0L, seekLead(0, -50))
    }

    // The filler

    private fun song(title: String, artist: String?, lengthMs: Long, genre: String? = null, book: Boolean = false) =
        Song(SongRef("/storage/emulated/0/Music/$title.mp3"), title, artist, null, null, lengthMs, null, null, null, genre, "Music/", null, null, 1, null, isAudiobook = book)

    @Test
    fun `a filler is the member's song by the same artist nearest the length left else of the Camp's genres else any`() {
        val sameArtistLong = song("Tin Roof", "Kit Calloway", 300_000)
        val sameArtistNear = song("Copper Moon", "kit calloway ", 150_000)
        val genreNear = song("Glass Steps", "Rook Avery", 121_000, genre = "Folk")
        val anyNear = song("Loose Thread", "Juniper Hale", 120_000)
        val bookNear = song("Lantern Keeper 01", "Kit Calloway", 120_000, book = true)
        val all = listOf(sameArtistLong, sameArtistNear, genreNear, anyNear, bookNear)
        assertEquals(sameArtistNear, filler(ferry, 120_000, all, setOf("Folk")))
        assertEquals(genreNear, filler(ferry, 120_000, all - sameArtistLong - sameArtistNear, setOf("Folk")))
        assertEquals(anyNear, filler(ferry, 120_000, all - sameArtistLong - sameArtistNear, emptySet()))
        assertNull(filler(ferry, 120_000, listOf(bookNear), emptySet()))
    }

    // Following the timeline

    private fun at(path: String?, positionMs: Long, playing: Boolean = true, buffering: Boolean = false, speed: Float = 1f, suppressed: Boolean = false, durationMs: Long = 0, ended: Boolean = false, nextPath: String? = null) =
        CampAt(path, positionMs, playing, buffering, speed, suppressed, durationMs, ended, nextPath)

    private val lanternCopy = SongRef("/storage/emulated/0/Music/Paper Lantern.flac")
    private val bellCopy = SongRef("/storage/emulated/0/Music/Brass Bell.mp3")
    private val fillerSong = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")

    @Test
    fun `a named song playing past its end keeps the follower awake for a stuck read and a start's longest lead at most then lets it sleep till a new state 14_6 tl2a`() {
        val copies = mapOf("h-lantern" to lanternCopy)
        // The host lost and the Camp run out by time: its last song named, playing, past its end.
        val ranOut = state(positionMs = 0, next = emptyList())
        val end = SERVER + lantern.durationMs
        fun step(state: Message.CampState, serverNow: Long) = CampFollower { 0 }.step(state, serverNow, 0, at(lanternCopy.path, lantern.durationMs, playing = false, durationMs = lantern.durationMs, ended = true), copies::get) { _, _ -> null }
        assertEquals(CampStep(playing = false, wakeMs = CampFollower.PAST_END_WAKE_MS - 1_000), step(ranOut, end + 1_000))
        assertEquals(Camp.HASH_STUCK_MS + 1_500, CampFollower.PAST_END_WAKE_MS)
        assertEquals(CampStep(playing = false), step(ranOut, end + CampFollower.PAST_END_WAKE_MS), "past the bound: no wake")
        assertEquals(CampStep(playing = false), step(ranOut, end + 60_000))
        // A boundary wait the host sent later, pinned at the song's end: the bound runs from that.
        assertEquals(CampStep(playing = false, wakeMs = CampFollower.PAST_END_WAKE_MS - 500), step(ranOut.copy(serverMs = end + 60_000, positionMs = lantern.durationMs), end + 60_500))
        assertEquals(CampStep(playing = false), step(state(positionMs = lantern.durationMs, playing = false, next = emptyList()), end), "paused, nothing to wake for")
        assertEquals(CampStep(playing = false), step(state(song = null), end), "no song named")
    }

    @Test
    fun `a Camp ran out on a Timeline host its last start pinned at its end in every heartbeat wakes the follower for the bound from the first and then lets it sleep 14_6 tl2a council 1`() {
        val follower = CampFollower { 0 }
        val end = SERVER + lantern.durationMs
        fun beat(serverMs: Long, cn: Long = 4) = follower.step(state(positionMs = lantern.durationMs, serverMs = serverMs, next = emptyList()).copy(c = 4, cn = cn), serverMs + 100, 0, at(lanternCopy.path, lantern.durationMs, playing = false, durationMs = lantern.durationMs, ended = true), mapOf("h-lantern" to lanternCopy)::get) { _, _ -> null }
        assertEquals(CampStep(playing = false, wakeMs = CampFollower.PAST_END_WAKE_MS - 100), beat(end))
        assertEquals(CampStep(playing = false, wakeMs = CampFollower.PAST_END_WAKE_MS - 5_100), beat(end + 5_000))
        for (at in listOf(15_000L, 30_000L, 45_000L, 60_000L)) assertEquals(CampStep(playing = false), beat(end + at), "at $at")
        assertEquals(CampStep(playing = false, wakeMs = CampFollower.PAST_END_WAKE_MS - 100), beat(end + 75_000, cn = 5), "another start pinned: its own bound")
        // A host on its own queue names no start: its song past its end again, after the Camp played on, is another wait.
        fun own(serverMs: Long, positionMs: Long) = follower.step(state(positionMs = positionMs, serverMs = serverMs, next = emptyList()), serverMs + 100, 0, at(lanternCopy.path, positionMs, durationMs = lantern.durationMs), mapOf("h-lantern" to lanternCopy)::get) { _, _ -> null }.wakeMs
        assertEquals(CampFollower.PAST_END_WAKE_MS - 100, own(end + 90_000, lantern.durationMs))
        assertNull(own(end + 120_000, lantern.durationMs))
        own(end + 130_000, 0)
        assertEquals(CampFollower.PAST_END_WAKE_MS - 100, own(end + 400_000, lantern.durationMs))
    }

    @Test
    fun `a new Camp whose first state names the same start past its end as the last Camp did wakes the follower for its own bound 14_6 tl2b N4`() {
        val follower = CampFollower { 0 }
        val end = SERVER + lantern.durationMs
        fun beat(campId: String, serverMs: Long) = follower.step(state(positionMs = lantern.durationMs, serverMs = serverMs, next = emptyList()).copy(campId = campId, c = 1, cn = 1), serverMs + 100, 0, at(lanternCopy.path, lantern.durationMs, playing = false, durationMs = lantern.durationMs, ended = true), mapOf("h-lantern" to lanternCopy)::get) { _, _ -> null }
        assertEquals(CampFollower.PAST_END_WAKE_MS - 100, beat(camp, end).wakeMs)
        assertNull(beat(camp, end + 60_000).wakeMs)
        assertEquals(CampFollower.PAST_END_WAKE_MS - 100, beat("$camp-2", end + 120_000).wakeMs, "another Camp: its own bound")
    }

    @Test
    fun `a member puts the Camp's song on at the aim plus the seek lead with the next one queued then corrects drift`() {
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        val start = follower.step(state(positionMs = 60_000), SERVER + 1_000, 0, at(null, 0), copies::get) { _, _ -> null }
        assertEquals(CampStep(play = lanternCopy, seekTo = 61_120, next = bellCopy), start)
        // The speaker is 180 ms late: the aim is that much ahead.
        assertEquals(61_300L, CampFollower { 0 }.step(state(positionMs = 60_000), SERVER + 1_000, 180, at(null, 0), copies::get) { _, _ -> null }.seekTo)
        // Within a second of a seek, and while buffering, nothing moves.
        now = 500
        assertEquals(CampStep(next = bellCopy), follower.step(state(positionMs = 60_000), SERVER + 1_500, 0, at(lanternCopy.path, 60_900), copies::get) { _, _ -> null })
        now = 1_100
        assertEquals(CampStep(next = bellCopy), follower.step(state(positionMs = 60_000), SERVER + 2_100, 0, at(lanternCopy.path, 61_000, buffering = true), copies::get) { _, _ -> null })
        // It plays (its put-on timed to its first sound, never to this callback: fx6-F2); a second on, 100 ms ahead: the
        // put-on's landing over 50 ms off is dipped to the aim at once, never left to speed (fx6 item 7).
        follower.ready()
        assertEquals(120L, follower.leadMs(CampSeek.PUT_ON))
        val lead = follower.leadMs(CampSeek.IN_SONG)
        now = 2_100
        assertEquals(CampStep(seekTo = 62_100 + lead + CampFollower.DIP_OUT_MS, next = bellCopy, dip = true), follower.step(state(positionMs = 60_000), SERVER + 2_100, 0, at(lanternCopy.path, 62_200), copies::get) { _, _ -> null })
        // Played after it; a second on, 100 ms ahead: one read at rest, no speed till enough agree (sync441); 500 ms behind:
        // its speed held (no change for a read that may pass), and a seek once a step half a second on still finds it so
        // (cs1 item 5), with the in-song lead.
        now = 2_300
        follower.ready()
        now = 3_300
        assertEquals(CampStep(next = bellCopy), follower.step(state(positionMs = 60_000), SERVER + 3_300, 0, at(lanternCopy.path, 63_400), copies::get) { _, _ -> null })
        now = 4_300
        assertEquals(CampStep(next = bellCopy), follower.step(state(positionMs = 60_000), SERVER + 4_300, 0, at(lanternCopy.path, 63_800), copies::get) { _, _ -> null })
        now = 4_800
        assertEquals(CampStep(seekTo = 64_800 + follower.leadMs(CampSeek.IN_SONG) + CampFollower.DIP_OUT_MS, next = bellCopy, dip = true), follower.step(state(positionMs = 60_000), SERVER + 4_800, 0, at(lanternCopy.path, 64_300), copies::get) { _, _ -> null })
    }

    @Test
    fun `a song put on is not put on again till it plays though the player is not on it yet or not playing yet`() {
        // cs1 item 3 (Grok #2): a second state while the load was on its way (a coalesced change, a guess's answer) put
        // the song on again, from a jump the bridge took for a new move: a restart of a song already sounding.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        fun step(serverMs: Long, at: CampAt, positionMs: Long = 60_000, seq: Long = 1) = follower.step(state(positionMs = positionMs, seq = seq), SERVER + serverMs, 0, at, copies::get) { _, _ -> null }
        assertEquals(lanternCopy, step(0, at(null, 0, playing = false)).play)
        now = 50
        assertEquals(CampStep(next = bellCopy), step(0, at(null, 0, playing = false), positionMs = 60_050, seq = 2), "the host's state 50 ms on, the player not there yet")
        now = 300
        assertEquals(CampStep(next = bellCopy), step(250, at(lanternCopy.path, 60_120, playing = false), positionMs = 60_050, seq = 2), "there, not playing yet")
        // It plays: a real mismatch after that is put on again.
        follower.ready()
        now = 2_000
        assertEquals(lanternCopy, step(1_950, at(null, 0, playing = false), positionMs = 60_050, seq = 2).play)
        // One that never plays (its file failed) goes on again once it stalled; paused for everyone, the same.
        val stuck = CampFollower { now * 1_000_000 }
        now = 0
        assertEquals(lanternCopy, stuck.step(state(positionMs = 60_000), SERVER, 0, at(null, 0, playing = false), copies::get) { _, _ -> null }.play)
        now = 1_000
        assertNull(stuck.step(state(positionMs = 60_000), SERVER + 1_000, 0, at(null, 0, playing = false), copies::get) { _, _ -> null }.play)
        now = 1_600
        assertEquals(lanternCopy, stuck.step(state(positionMs = 60_000), SERVER + 1_600, 0, at(null, 0, playing = false), copies::get) { _, _ -> null }.play)
        val paused = CampFollower { now * 1_000_000 }
        assertEquals(lanternCopy, paused.step(state(positionMs = 60_000, playing = false), SERVER, 0, at(null, 0, playing = false), copies::get) { _, _ -> null }.play)
        assertEquals(CampStep(playing = false), paused.step(state(positionMs = 60_000, playing = false, seq = 2), SERVER, 0, at(null, 0, playing = false), copies::get) { _, _ -> null })
    }

    // Scheduled starts (ss1, the owner's option C): each move a host makes starts at one time on every phone, the state's
    // start; what plays fades out over the wait, the move is made ready silent, and it plays at the start.

    private val ferryCopy = SongRef("/storage/emulated/0/Music/Night Ferry.mp3")

    @Test
    fun `a start ahead fades what plays out within 300 ms silent for the rest of the wait then puts its song on held silent and plays it a start's lead before the start ss1 sync441`() {
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        // The host's Next: the lantern from its start, a second ahead on the Camp's clock; this phone still plays the ferry.
        fun step(at: CampAt) = follower.step(state(positionMs = 0, startMs = SERVER + 1_000), SERVER + now, 0, at, copies::get) { _, _ -> null }
        // A phone that timed its loads: 120 ms to be ready (untimed, it gives one 600; council round 5, Opus F1).
        follower.prepared(120)
        val start = follower.leadMs(CampSeek.START)
        val prepare = follower.leadMs(CampSeek.PREPARE)
        val fade = 1_000 - start - prepare
        assertEquals(CampStep(next = bellCopy, wakeMs = fade, fadeOutMs = CampFollower.TAP_FADE_MS), step(at(ferryCopy.path, 30_000)))
        // Woken in the wait (the player stirred): silent on.
        now = 300
        assertEquals(CampStep(next = bellCopy, wakeMs = fade - 300, fadeOutMs = minOf(fade - 300, CampFollower.TAP_FADE_MS)), step(at(ferryCopy.path, 30_300)))
        // Faded out: the lantern on, held at its start, a slow load's time before the start's.
        now = fade
        assertEquals(CampStep(play = lanternCopy, seekTo = 0, playing = false, next = bellCopy, wakeMs = prepare, held = true), step(at(ferryCopy.path, 30_000 + fade)))
        // The queue's change on its way, then there, loading, then ready: it waits, held, never put on again.
        now = fade + 30
        assertEquals(CampStep(playing = false, next = bellCopy, wakeMs = prepare - 30, held = true), step(at(ferryCopy.path, 30_000 + fade)))
        now = fade + 60
        assertEquals(CampStep(playing = false, next = bellCopy, wakeMs = prepare - 60, held = true), step(at(lanternCopy.path, 0, playing = false, buffering = true)))
        now = fade + 100
        assertEquals(CampStep(playing = false, next = bellCopy, wakeMs = prepare - 100, held = true), step(at(lanternCopy.path, 0, playing = false)))
        // A start's lead before the start: it plays from where it is, no seek, no load, measured as a start.
        now = 1_000 - start
        assertEquals(CampStep(next = bellCopy), step(at(lanternCopy.path, 0, playing = false)))
        now = 1_000 - start + 40
        assertEquals(CampStep(next = bellCopy), step(at(lanternCopy.path, 0, playing = false)))
        // A turn past the start, the player still starting, is no start again (council round 3): its time is from the first.
        now = 1_020
        assertEquals(CampStep(next = bellCopy), step(at(lanternCopy.path, 0, playing = false)))
        // Media3 tells a ready player as playing inside the Play: no start's time; its first sound is (campSound; council
        // round 4, fx6 item 1).
        now = 1_060
        follower.ready()
        assertEquals(start, follower.leadMs(CampSeek.START))
        follower.sounded(CampSeek.START, 0, start + 60, follower.moves)
        assertEquals(start + 60, follower.leadMs(CampSeek.START))
    }

    @Test
    fun `a dip for a start too near to hold for to a song's very start never seeks before the song's start fx6 item 4 P3-4`() {
        // Council round 4 (Fable P3-4): a move to a song's start arriving with less time left than a start's lead dipped to
        // the start less that time, a seek before the song's start.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        follower.started()
        follower.sounded(CampSeek.START, 0, 300, follower.moves)
        now = 5_000
        val back = state(positionMs = 0, startMs = SERVER + 250)
        assertEquals(CampStep(seekTo = 0, next = bellCopy, dip = true), follower.step(back, SERVER, 0, at(lanternCopy.path, 30_000), copies::get) { _, _ -> null })
    }

    @Test
    fun `the wait for a start is no move of the timeline so a dip on its way is kept and nothing is placed again in2 cs1 item 18 with ss1`() {
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        // A seek in the lantern to 60 s, starting 1.4 s ahead on the Camp's clock; the player plays the lantern at 30 s.
        val seek = state(positionMs = 60_000, startMs = SERVER + 1_400)
        fun step(at: CampAt, state: Message.CampState = seek) = follower.step(state, SERVER + now, 0, at, copies::get) { _, _ -> null }
        step(at(lanternCopy.path, 30_000), state(positionMs = 30_000))
        // The seek arrives: the timeline moved.
        step(at(lanternCopy.path, 30_000))
        assertTrue(follower.moved)
        // Steps over the wait, 600 ms apart: before its start the place stands, and the song's start time is the start's.
        now = 600
        step(at(lanternCopy.path, 30_600))
        assertFalse(follower.moved, "the wait is no move")
        now = 1_200
        step(at(lanternCopy.path, 60_000, playing = false))
        assertFalse(follower.moved)
        // After the start, played on: still none.
        now = 2_000
        step(at(lanternCopy.path, 60_600))
        assertFalse(follower.moved)
        assertFalse(follower.placing, "in step, nothing to place")
    }

    @Test
    fun `a held move's time to be ready and its start's time are taken at once when slower then come back a part of the way at most 1_5 s and 600 ms ss1 council round 3`() {
        // Council round 3: from 120 ms, three tenths of the way at a time, a phone that takes 400 ms started late for many
        // moves.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val first = follower.leadMs(CampSeek.START)
        follower.prepared(400)
        assertEquals(400L, follower.leadMs(CampSeek.PREPARE))
        follower.prepared(200)
        assertEquals(seekLead(400, 200, 1_500), follower.leadMs(CampSeek.PREPARE))
        follower.prepared(9_000)
        assertEquals(1_500L, follower.leadMs(CampSeek.PREPARE))
        // A start that took 300 ms to sound, then one of 100, then one of a second (council round 4, fx6 item 1: its time
        // to its first sound, campSound; a stall over 1.5 s is never told).
        follower.started()
        now = 300
        follower.ready()
        assertEquals(first, follower.leadMs(CampSeek.START), "the playing callback is no start's time")
        follower.sounded(CampSeek.START, 0, 300, follower.moves)
        assertEquals(300L, follower.leadMs(CampSeek.START))
        follower.started()
        follower.sounded(CampSeek.START, 0, 100, follower.moves)
        assertEquals(seekLead(300, 100), follower.leadMs(CampSeek.START))
        follower.started()
        follower.sounded(CampSeek.START, 0, 1_000, follower.moves)
        assertEquals(600L, follower.leadMs(CampSeek.START))
        // Only a start still timed (Grok review, fx6): none open, or one the output's move ended, moves nothing.
        follower.sounded(CampSeek.START, 0, 100, follower.moves)
        follower.started()
        follower.rerouted()
        follower.sounded(CampSeek.START, 0, 100, follower.moves)
        assertEquals(600L, follower.leadMs(CampSeek.START))
        assertEquals(first, follower.leadMs(CampSeek.PUT_ON), "the other leads as they were")
    }

    @Test
    fun `a phone's first own start is taken at once as its start's lead a put-on's stand-in too then a part of the way decision 31`() {
        // fx7's finding: the host's first start moved its untimed START lead (120) only three tenths of the way to its 40 ms,
        // so its second start was let go ~56 ms early.
        val host = CampFollower { 0 }
        host.started()
        host.sounded(CampSeek.START, 0, 40, host.moves)
        assertEquals(40L, host.leadMs(CampSeek.START), "its own first, at once")
        host.started()
        host.sounded(CampSeek.START, 0, 20, host.moves)
        assertEquals(seekLead(40, 20), host.leadMs(CampSeek.START))
        // A member's put-on stood in for it: its own first start replaces that at once too.
        val member = CampFollower { 0 }
        member.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)::get) { _, _ -> null }
        member.sounded(CampSeek.PUT_ON, 420, 110, member.moves)
        member.started()
        member.sounded(CampSeek.START, 0, 60, member.moves)
        assertEquals(60L, member.leadMs(CampSeek.START))
    }

    @Test
    fun `a song put on held for a start and still loading at its time to play waits held and once ready past the start is sought to the live place council round 5 the member's twin of Opus F1`() {
        // Council round 5: a member whose start came with less time than its load (in2-2, 11a) put its song on held, and at
        // its time to play let it go still loading, so it was heard from its held place once loaded, 325 ms behind.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        fun step(at: CampAt) = follower.step(state(positionMs = 0, startMs = SERVER + 300), SERVER + now, 0, at, copies::get) { _, _ -> null }
        assertEquals(CampStep(play = lanternCopy, seekTo = 0, playing = false, next = bellCopy, wakeMs = 300 - follower.leadMs(CampSeek.START), held = true), step(at(ferryCopy.path, 30_000)))
        now = 300 - follower.leadMs(CampSeek.START)
        assertEquals(CampStep(playing = false, next = bellCopy, wakeMs = 10, held = true), step(at(lanternCopy.path, 0, playing = false, buffering = true)), "still loading at its time to play: held, looked at again a frame on")
        now = 330
        assertEquals(CampStep(playing = false, next = bellCopy, wakeMs = 10, held = true), step(at(lanternCopy.path, 0, playing = false, buffering = true)), "still loading past its start: held, never let go to play from there")
        now = 600
        assertEquals(CampStep(seekTo = 300 + follower.leadMs(CampSeek.IN_SONG) + follower.leadMs(CampSeek.START), next = bellCopy), step(at(lanternCopy.path, 0, playing = false)), "ready past the start: at the live place, as it sounds there")
    }

    @Test
    fun `a song put on held for a start that still loads past a stalled put-on's time is held no more but sought to the live place fx7 Grok review`() {
        // Grok review (fx7): a held put-on that never left buffering stayed held for good under a face that reads
        // playing, the loop woken every frame for it. After a stalled put-on's time (1.5 s) it goes as before the fix.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        fun step(at: CampAt) = follower.step(state(positionMs = 0, startMs = SERVER + 300), SERVER + now, 0, at, copies::get) { _, _ -> null }
        step(at(ferryCopy.path, 30_000))
        now = 1_400
        assertEquals(CampStep(playing = false, next = bellCopy, wakeMs = 10, held = true), step(at(lanternCopy.path, 0, playing = false, buffering = true)), "loading within a put-on's time: held")
        now = 1_600
        assertEquals(CampStep(seekTo = 1_300 + follower.leadMs(CampSeek.IN_SONG) + follower.leadMs(CampSeek.START), next = bellCopy), step(at(lanternCopy.path, 0, playing = false, buffering = true)), "loading past it: sought to the live place")
    }

    @Test
    fun `a song put on too near its start for a hold is never sought before the song's start whatever its leads council round 5 Grok P3`() {
        // Grok round 5 (P3): a start too near to hold for falls through to a put-on at the timeline as it is now, the time to
        // the start off its place; with a start's lead timed slower than a put-on's, that seek went before 0.
        val follower = CampFollower { 0 }
        follower.started()
        follower.sounded(CampSeek.START, 0, 500, follower.moves)
        val step = follower.step(state(positionMs = 0, startMs = SERVER + 400), SERVER, 0, at(ferryCopy.path, 30_000), mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)::get) { _, _ -> null }
        assertEquals(lanternCopy, step.play)
        assertEquals(0L, step.seekTo)
    }

    @Test
    fun `a phone that never timed a load gives a held move 600 ms to be ready till a put-on's load or its own first one stands for it council round 5 Opus F1`() {
        // Council round 5 (Opus F1): a host never puts a song on, so its time to be ready stayed the default 120 ms, and a
        // host slower to load than that sounded late at each start.
        val host = CampFollower { 0 }
        assertEquals(600L, host.leadMs(CampSeek.PREPARE))
        assertEquals(listOf(120L, 120L, 120L), listOf(host.leadMs(CampSeek.PUT_ON), host.leadMs(CampSeek.IN_SONG), host.leadMs(CampSeek.START)), "the others as before")
        host.prepared(180)
        assertEquals(180L, host.leadMs(CampSeek.PREPARE), "its own first, at once: the 600 was no measure")
        host.prepared(100)
        assertEquals(seekLead(180, 100, 1_500), host.leadMs(CampSeek.PREPARE))
        // A member's first put-on stands in, as before (fx6-F1).
        val member = CampFollower { 0 }
        member.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)::get) { _, _ -> null }
        member.sounded(CampSeek.PUT_ON, 420, 110, member.moves)
        assertEquals(420L, member.leadMs(CampSeek.PREPARE))
    }

    @Test
    fun `a song put on is timed to its first sound at once when slower and till the phone timed its own its load and its sound stand for a held move's readiness and a start's fx6-F1 to F3 item 7c`() {
        // Findings fx6-F1 to F3 (council round 4): PUT_ON was the time to Media3's playing callback, which comes before any
        // sound, moved a part of the way; and the first start ahead after a join had no readiness nor start of its own.
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        assertEquals(CampStep(play = lanternCopy, seekTo = 60_000 + follower.leadMs(CampSeek.PUT_ON), next = bellCopy), follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null })
        now = 420
        follower.ready()
        assertEquals(120L, follower.leadMs(CampSeek.PUT_ON), "the playing callback is no put-on's time")
        follower.sounded(CampSeek.PUT_ON, 420, 110, follower.moves)
        assertEquals(listOf(530L, 420L, 110L), listOf(follower.leadMs(CampSeek.PUT_ON), follower.leadMs(CampSeek.PREPARE), follower.leadMs(CampSeek.START)))
        // Its own held move's readiness and start: a put-on no longer stands in for them.
        follower.prepared(300)
        follower.started()
        follower.sounded(CampSeek.START, 0, 60, follower.moves)
        val prepare = follower.leadMs(CampSeek.PREPARE)
        val start = follower.leadMs(CampSeek.START)
        now = 10_000
        follower.step(state(positionMs = 0, serverMs = SERVER + 10_000, seq = 2, song = bell).copy(hash = "h-bell"), SERVER + 10_000, 0, at(lanternCopy.path, 70_000), copies::get) { _, _ -> null }
        follower.sounded(CampSeek.PUT_ON, 600, 200, follower.moves)
        assertEquals(listOf(600L, prepare, start), listOf(follower.leadMs(CampSeek.PUT_ON), follower.leadMs(CampSeek.PREPARE), follower.leadMs(CampSeek.START)))
    }

    @Test
    fun `a put-on's landing look is for its own song so a song run on into after it is never dipped at its first look fx6 Grok review round 2`() {
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        // The lantern (201 s) put on 1.6 s from its end; it plays, and runs on into the bell before its first look.
        assertEquals(lanternCopy, follower.step(state(positionMs = 199_400), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }.play)
        now = 100
        follower.ready()
        now = 1_700
        // On the bell 100 ms behind the timeline (100 ms in): left to the drift's reads at rest, never the lantern's landing dip.
        assertEquals(CampStep(), follower.step(state(positionMs = 199_400), SERVER + 1_700, 0, at(bellCopy.path, 0, durationMs = 187_500), copies::get) { _, _ -> null })
    }

    @Test
    fun `a song put on is timed only by its own first sound never by a hold let go that was no start fx6 Grok review round 2`() {
        // Grok review: a put-on never heard (timed out, held by a call) left PUT_ON open, and a hold let go after it (a member
        // stepping out mid-hold) was taken as the put-on's time.
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        val follower = CampFollower { 0 }
        follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
        follower.sounded(CampSeek.START, 0, 300, follower.moves)
        assertEquals(listOf(120L, 120L), listOf(follower.leadMs(CampSeek.PUT_ON), follower.leadMs(CampSeek.START)))
        follower.sounded(CampSeek.PUT_ON, 400, 100, follower.moves)
        assertEquals(500L, follower.leadMs(CampSeek.PUT_ON))
    }

    @Test
    fun `a seek ahead fades out is sought held at its place and "My speaker is late" starts it that much sooner its first notes all heard ss1`() {
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
        now = 100
        follower.ready()
        now = 3_000
        val start = follower.leadMs(CampSeek.START)
        val inSong = follower.leadMs(CampSeek.IN_SONG)
        // The host's seek to 1:30, a second ahead; this phone plays the lantern at 1:03, its speaker 180 ms late.
        val seek = state(positionMs = 90_000, serverMs = SERVER + 3_000, seq = 2, startMs = SERVER + 4_000)
        fun step(at: CampAt) = follower.step(seek, SERVER + now, 180, at, copies::get) { _, _ -> null }
        val fade = 1_000 - start - 180 - inSong
        assertEquals(CampStep(next = bellCopy, wakeMs = fade, fadeOutMs = CampFollower.TAP_FADE_MS), step(at(lanternCopy.path, 63_000)))
        // Faded out: sought to 1:30 itself (not 1:30.18: the speaker's lateness starts it sooner, nothing cut), held.
        now = 3_000 + fade
        assertEquals(CampStep(seekTo = 90_000, playing = false, next = bellCopy, wakeMs = inSong, held = true), step(at(lanternCopy.path, 63_000 + fade)))
        now = 3_000 + fade + 50
        assertEquals(CampStep(playing = false, next = bellCopy, wakeMs = inSong - 50, held = true), step(at(lanternCopy.path, 90_000, playing = false)))
        // 180 ms and a start's lead before the start, it plays 1:30.
        now = 4_000 - 180 - start
        assertEquals(CampStep(next = bellCopy), step(at(lanternCopy.path, 90_000, playing = false)))
    }

    /**
     * A start ahead as a member plays it (ss1), its song playing at 1:03: the host's seek to [targetMs] at server [SERVER] +
     * [startAt] (stamped at +3 s), the music faded out, held at its place, then let go a start's lead (and [lateMs]) before
     * it, as [step] steps it. After it, [now] is the time it was let go. A put-on's sound of [putOnSoundMs] stands for its
     * start's lead first (a phone whose first start is still to be timed: decision 31).
     */
    private class HeldStart(val lateMs: Long, putOnSoundMs: Long? = null, private val targetMs: Long = 90_000, startAt: Long = 5_000, c: Long? = null, cn: Long? = null) {
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        private val copies = mapOf("h-lantern" to SongRef("/storage/emulated/0/Music/Paper Lantern.flac"), "h-bell" to SongRef("/storage/emulated/0/Music/Brass Bell.mp3"))
        val lantern: String = copies.getValue("h-lantern").path
        val bell: SongRef = copies.getValue("h-bell")
        val startMs = SERVER + startAt

        fun state(positionMs: Long, serverMs: Long = SERVER, seq: Long = 1, startMs: Long? = null, c: Long? = null, cn: Long? = null) = Message.CampState(
            "s$seq", 0, "c".repeat(22), seq, serverMs, positionMs, true, CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000), "h-lantern",
            next = listOf(CampSong(CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 180_000), "h-bell")), startMs = startMs, c = c, cn = cn,
        )

        val seek = state(positionMs = targetMs, serverMs = SERVER + 3_000, seq = 2, startMs = startMs, c = c, cn = cn)

        fun step(state: Message.CampState, at: CampAt, nudgeMs: Long = 0) = follower.step(state, SERVER + now - nudgeMs, lateMs, at, copies::get) { _, _ -> null }

        fun step(at: CampAt, nudgeMs: Long = 0) = step(seek, at, nudgeMs)

        fun at(positionMs: Long, playing: Boolean = true, buffering: Boolean = false) = CampAt(lantern, positionMs, playing, buffering, 1f)

        init {
            follower.step(state(positionMs = 60_000), SERVER, 0, CampAt(null, 0, false, false, 1f), copies::get) { _, _ -> null }
            putOnSoundMs?.let { follower.sounded(CampSeek.PUT_ON, 100, it, follower.moves) }
            now = 100
            follower.ready()
            now = 3_000
            val start = follower.leadMs(CampSeek.START)
            val inSong = follower.leadMs(CampSeek.IN_SONG)
            val fade = startAt - 3_000 - start - lateMs - inSong
            assertEquals(CampStep(next = bell, wakeMs = fade, fadeOutMs = minOf(fade, CampFollower.TAP_FADE_MS)), step(at(63_000)))
            now = 3_000 + fade
            assertEquals(CampStep(seekTo = targetMs, playing = false, next = bell, wakeMs = inSong, held = true), step(at(63_000 + fade)))
            now = startAt - lateMs - start
            assertEquals(CampStep(next = bell), step(at(targetMs, playing = false)), "let go a start's lead before its start")
        }
    }

    @Test
    fun `a held start that played plays on into its start never faded out or held again by a step woken before it start re-hold`() {
        // Once a held start was let go, ready() let its hold go, but the start's fade stayed
        // and nothing said it had started. A step woken before the start (a song decoded, a state sent) found the time to
        // the start longer than a start's lead again, once [CampFollower.sounded] timed the lead shorter (a phone's first
        // start, or one after a slow start) or a clock sample moved the server's clock a few ms back: it faded the music out,
        // or held it and sought it back to its place, its first notes cut and heard twice.
        data class Case(val name: String, val lateMs: Long, val shorter: Boolean, val nudgeMs: Long, val putOnSoundMs: Long? = null)
        for (case in listOf(
            Case("its lead timed shorter", lateMs = 0, shorter = true, nudgeMs = 0),
            Case("the clock 30 ms back", lateMs = 0, shorter = false, nudgeMs = 30),
            Case("a Bluetooth speaker 400 ms late, lead shorter, clock back", lateMs = 400, shorter = true, nudgeMs = 30),
            Case("its first start, a slow put-on's sound standing for its lead", lateMs = 0, shorter = true, nudgeMs = 0, putOnSoundMs = 400),
        )) {
            val held = HeldStart(case.lateMs, case.putOnSoundMs)
            held.now += 5
            held.follower.ready()
            if (case.shorter) held.follower.sounded(CampSeek.START, 0, 20, held.follower.moves)
            held.now += 5
            assertTrue(held.startMs > SERVER + held.now - case.nudgeMs, "${case.name}: the start still ahead")
            assertEquals(CampStep(next = held.bell), held.step(held.at(90_010), case.nudgeMs), case.name)
            held.now += 20
            assertEquals(CampStep(next = held.bell), held.step(held.at(90_020, playing = false, buffering = true), case.nudgeMs), "${case.name}, buffering a moment")
            held.now += 20
            assertEquals(CampStep(next = held.bell), held.step(held.at(90_040), case.nudgeMs), case.name)
        }
    }

    @Test
    fun `a held start let go before its player is on the queue's song is let go again and kept from its hold only once it plays start re-hold`() {
        // Not on the queue's song yet (CampHands keeps the hold, campPlay's onQueueSong): no start is noted as played on the
        // let go alone, so the next step lets it go again.
        val held = HeldStart(lateMs = 0)
        held.now += 16
        assertEquals(CampStep(next = held.bell), held.step(held.at(90_000, playing = false)), "still held a frame on: let go again")
        held.now += 4
        held.follower.ready()
        held.follower.sounded(CampSeek.START, 0, 20, held.follower.moves)
        held.now += 5
        assertEquals(CampStep(next = held.bell), held.step(held.at(90_005)))
    }

    @Test
    fun `a start that played is kept from its hold by its entry start number time and place so a move retargeted to the same time is a start of its own start re-hold`() {
        // Timeline.retargeted keeps a stamped start's time as it goes on to the song after the one removed, at 0.
        val held = HeldStart(lateMs = 0, putOnSoundMs = 400, c = 7, cn = 3)
        held.now += 5
        held.follower.ready()
        held.follower.sounded(CampSeek.START, 0, 20, held.follower.moves)
        held.now += 5
        assertEquals(CampStep(next = held.bell), held.step(held.at(90_010)), "the start that played")
        // The same song queued again after it, retargeted at the same time from 0: a start of its own.
        val retargeted = held.state(positionMs = 0, serverMs = SERVER + 3_000, seq = 3, startMs = held.startMs, c = 8, cn = 4)
        val step = held.step(retargeted, held.at(90_010))
        assertTrue(step.fadeOutMs != null || step.held || step.seekTo != null, "moved for the new start: $step")
    }

    @Test
    fun `a song put on that a host's player carried on is never dipped at its landing though its speaker is late nor put on again host adopts`() {
        // Camp.start stamps the host's place without "My speaker is late", the follower aims
        // that much ahead, and its put-on's landing dipped the host's own song 370 ms a moment into the Camp.
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        fun follow(adopted: Boolean): List<CampStep> {
            var now = 0L
            val follower = CampFollower { now * 1_000_000 }
            fun step(at: CampAt) = follower.step(state(positionMs = 60_000), SERVER + now, 150, at, copies::get) { _, _ -> null }
            // Its own song playing at 1:00 (off the Camp's queue, so no path yet): put on, carried on by CampHands.
            assertEquals(lanternCopy, step(at(null, 60_000)).play)
            if (adopted) follower.adopted()
            now = 200
            assertNull(step(at(null, 60_200)).play, "its put-on not on the player yet: not put on again")
            return (1_000L..4_000L step CampFollower.STEP_MS).map { t ->
                now = t
                step(at(lanternCopy.path, 60_000 + t))
            }
        }
        assertTrue(follow(adopted = false).any { it.dip }, "put on and loaded, its landing dips")
        val carried = follow(adopted = true)
        assertTrue(carried.none { it.dip || it.seekTo != null || it.play != null }, "carried on: no dip, no seek: $carried")
    }

    @Test
    fun `one read over 400 ms at rest changes no speed slip wait`() {
        // The wait for a second read flipped speed to 4% for half a second and back, two
        // drains of the speed stage for at most 20 ms.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy)
        var speed = 1f
        val speeds = mutableListOf<Float>()
        fun step(serverMs: Long, positionMs: Long) = follower.step(state(positionMs = 60_000), SERVER + serverMs, 0, at(lanternCopy.path, positionMs, speed = speed), copies::get) { _, _ -> null }.also {
            if (it.speed != speed) speeds += it.speed
            speed = it.speed
        }
        follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
        now = 100
        follower.ready()
        for (t in 1_100L..4_000L step CampFollower.STEP_MS) {
            now = t
            step(t, 60_000 + t)
        }
        now = 4_500
        assertNull(step(4_500, 64_000).seekTo)
        now = 5_000
        step(5_000, 65_000)
        assertEquals(emptyList<Float>(), speeds, "no speed change for a passing slip")
    }

    @Test
    fun `a seek in the song playing waits for its start by the time a seek takes so a phone with no load timed yet fades and holds with one whose load is timed sync441`() {
        var now = 0L
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        // Wren's load not timed yet (the most a load takes), Auk's timed at 120 ms; both play the lantern at 1:03.
        val wren = CampFollower { now * 1_000_000 }
        val auk = CampFollower { now * 1_000_000 }
        for (follower in listOf(wren, auk)) follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
        now = 100
        wren.ready()
        auk.ready()
        auk.prepared(120)
        // The host's seek to 1:30, 690 ms ahead: a seek's start, its members' time to seek in the song.
        now = 3_000
        val seek = state(positionMs = 90_000, serverMs = SERVER + 3_000, seq = 2, startMs = SERVER + 3_690)
        val start = wren.leadMs(CampSeek.START)
        val inSong = wren.leadMs(CampSeek.IN_SONG)
        val fade = 690 - start - inSong
        for (follower in listOf(wren, auk)) {
            fun step(at: CampAt) = follower.step(seek, SERVER + now, 0, at, copies::get) { _, _ -> null }
            now = 3_000
            assertEquals(CampStep(next = bellCopy, wakeMs = fade, fadeOutMs = CampFollower.TAP_FADE_MS), step(at(lanternCopy.path, 63_000)))
            now = 3_000 + fade
            assertEquals(CampStep(seekTo = 90_000, playing = false, next = bellCopy, wakeMs = inSong, held = true), step(at(lanternCopy.path, 63_000 + fade)))
            now = 3_690 - start
            assertEquals(CampStep(next = bellCopy), step(at(lanternCopy.path, 90_000, playing = false)))
        }
    }

    @Test
    fun `a seek in a streamed song playing waits for its start by the time a seek takes never an arrive's so it fades and holds with a phone on its own copy sync441 r2`() {
        // Grok r2: a phone on a streamed copy took the arrive's lead for a seek in it, its wait went below 0, and it dipped
        // at once and played the new place while the others held.
        var now = 0L
        val stream = SongRef("kjbfile://" + "f".repeat(22))
        val wren = CampFollower { now * 1_000_000 }
        val auk = CampFollower { now * 1_000_000 }
        val pairs = listOf(wren to stream, auk to lanternCopy)
        for ((follower, copy) in pairs) follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), mapOf("h-lantern" to copy)::get) { _, _ -> null }
        now = 100
        auk.ready()
        // Wren's stream took 2 s to play.
        now = 2_000
        wren.ready()
        assertTrue(wren.leadMs(CampSeek.ARRIVING) > 690 - wren.leadMs(CampSeek.START), "an arrive's lead past the seek's wait")
        val seek = state(positionMs = 90_000, serverMs = SERVER + 3_000, seq = 2, startMs = SERVER + 3_690)
        for ((follower, copy) in pairs) {
            val copies = mapOf("h-lantern" to copy, "h-bell" to bellCopy)
            fun step(at: CampAt) = follower.step(seek, SERVER + now, 0, at, copies::get) { _, _ -> null }
            val start = follower.leadMs(CampSeek.START)
            val inSong = follower.leadMs(CampSeek.IN_SONG)
            val fade = 690 - start - inSong
            now = 3_000
            assertEquals(CampStep(next = bellCopy, wakeMs = fade, fadeOutMs = CampFollower.TAP_FADE_MS), step(at(copy.path, 63_000)), copy.path)
            now = 3_000 + fade
            assertEquals(CampStep(seekTo = 90_000, playing = false, next = bellCopy, wakeMs = inSong, held = true), step(at(copy.path, 63_000 + fade)), copy.path)
            now = 3_690 - start
            assertEquals(CampStep(next = bellCopy), step(at(copy.path, 90_000, playing = false)), copy.path)
        }
    }

    @Test
    fun `a Next onto a streamed song fades out over its arrive's time puts it on held and plays it at the start as one on its own copy does over a load's sync441 r2`() {
        var now = 0L
        val stream = SongRef("kjbfile://" + "f".repeat(22))
        val bellStream = SongRef("kjbfile://" + "g".repeat(22))
        val wren = CampFollower { now * 1_000_000 }
        val auk = CampFollower { now * 1_000_000 }
        val wrenCopies = mapOf("h-lantern" to stream, "h-bell" to bellStream)
        val aukCopies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        val phones = listOf(Triple(wren, wrenCopies, CampSeek.ARRIVING), Triple(auk, aukCopies, CampSeek.PREPARE))
        for ((follower, copies) in phones) follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
        now = 100
        auk.ready()
        now = 2_000
        wren.ready()
        val skip = state(positionMs = 0, serverMs = SERVER + 3_000, seq = 2, song = bell, next = emptyList(), startMs = SERVER + 4_500).copy(hash = "h-bell")
        for ((follower, copies, kind) in phones) {
            fun step(at: CampAt) = follower.step(skip, SERVER + now, 0, at, copies::get) { _, _ -> null }
            val start = follower.leadMs(CampSeek.START)
            val fade = 1_500 - start - follower.leadMs(kind)
            val lanternOn = copies.getValue("h-lantern").path
            val bellOn = copies.getValue("h-bell")
            now = 3_000
            assertEquals(CampStep(wakeMs = fade, fadeOutMs = CampFollower.TAP_FADE_MS), step(at(lanternOn, 63_000)), lanternOn)
            now = 3_000 + fade
            assertEquals(CampStep(play = bellOn, seekTo = 0, playing = false, wakeMs = follower.leadMs(kind), held = true), step(at(lanternOn, 63_000 + fade)), lanternOn)
            now = 4_500 - start
            assertEquals(CampStep(), step(at(bellOn.path, 0, playing = false)), lanternOn)
        }
    }

    @Test
    fun `paused for everyone on a streamed song a member waits at the Camp's place and Resume holds it there and plays it at the start as on its own copy sync441 r2`() {
        for (copy in listOf(SongRef("kjbfile://" + "f".repeat(22)), lanternCopy)) {
            var now = 0L
            val follower = CampFollower { now * 1_000_000 }
            val copies = mapOf("h-lantern" to copy, "h-bell" to bellCopy)
            val paused = state(positionMs = 60_000, playing = false)
            assertEquals(CampStep(play = copy, seekTo = 60_000, playing = false), follower.step(paused, SERVER + 9_000, 0, at(null, 0), copies::get) { _, _ -> null }, copy.path)
            assertEquals(CampStep(playing = false), follower.step(paused, SERVER + 9_000, 0, at(copy.path, 60_000, playing = false), copies::get) { _, _ -> null }, copy.path)
            now = 1_000
            val resumed = state(positionMs = 60_000, serverMs = SERVER + 10_000, seq = 2, startMs = SERVER + 10_500)
            val go = 500 - follower.leadMs(CampSeek.START)
            assertEquals(CampStep(playing = false, next = bellCopy, wakeMs = go, held = true), follower.step(resumed, SERVER + 10_000, 0, at(copy.path, 60_000, playing = false), copies::get) { _, _ -> null }, copy.path)
            now = 1_000 + go
            assertEquals(CampStep(next = bellCopy), follower.step(resumed, SERVER + 10_000 + go, 0, at(copy.path, 60_000, playing = false), copies::get) { _, _ -> null }, copy.path)
        }
    }

    @Test
    fun `a seek ahead in a streamed song not here at the new place yet leaves what plays playing unfaded and once it can play there it fades out and comes in held for the start sync441 r2`() {
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val stream = SongRef("kjbfile://" + "f".repeat(22))
        val copies = mapOf("h-lantern" to stream, "h-bell" to bellCopy)
        var readyThere = false
        val asked = mutableListOf<Long>()
        fun step(state: Message.CampState, serverMs: Long) = follower.step(state, SERVER + serverMs, 0, at(ferryCopy.path, 30_000 + serverMs), copies::get, { _, fromMs, _ -> asked += fromMs; readyThere }) { _, _ -> fillerSong }
        assertEquals(CampStep(filling = true), step(state(positionMs = 60_000), 0))
        // The host's seek to 2:30, a second and a half ahead: not here there either, the ferry plays on.
        now = 1_000
        val seek = state(positionMs = 150_000, serverMs = SERVER + 1_000, seq = 2, startMs = SERVER + 2_500)
        assertEquals(CampStep(filling = true), step(seek, 1_000))
        assertEquals(150_000L, asked.last())
        // There now, before the start: the ferry fades out over the wait and the stream is put on held at 2:30.
        readyThere = true
        val start = follower.leadMs(CampSeek.START)
        val arrive = follower.leadMs(CampSeek.ARRIVING)
        val fade = 1_500 - start - arrive
        assertEquals(CampStep(next = bellCopy, wakeMs = fade, fadeOutMs = CampFollower.TAP_FADE_MS), step(seek, 1_000))
        now = 1_000 + fade
        assertEquals(CampStep(play = stream, seekTo = 150_000, playing = false, next = bellCopy, wakeMs = arrive, held = true), step(seek, 1_000 + fade))
    }

    @Test
    fun `a start ahead on a phone already silent its music at its end or held by a call fades nothing and is put on held at once ss1`() {
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        val ahead = state(positionMs = 0, startMs = SERVER + 1_000)
        val go = 1_000 - CampFollower { 0 }.leadMs(CampSeek.START)
        // Its old song ended before the start: it waits at its end (no next song of its own), and the new one is made ready.
        assertEquals(CampStep(play = lanternCopy, seekTo = 0, playing = false, next = bellCopy, wakeMs = go, held = true), CampFollower { 0 }.step(ahead, SERVER, 0, at(ferryCopy.path, 240_000, playing = false, ended = true), copies::get) { _, _ -> null })
        assertEquals(CampStep(play = lanternCopy, seekTo = 0, playing = false, next = bellCopy, wakeMs = go, held = true), CampFollower { 0 }.step(ahead, SERVER, 0, at(ferryCopy.path, 30_000, playing = false, suppressed = true), copies::get) { _, _ -> null })
    }

    @Test
    fun `a start ahead for a song already on its way fades what plays out first never silencing it at once ss1 Grok review`() {
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        // The lantern put on as the live place (no start), the ferry still playing as its load goes.
        assertEquals(lanternCopy, follower.step(state(positionMs = 60_000), SERVER, 0, at(ferryCopy.path, 30_000), copies::get) { _, _ -> null }.play)
        // Then the host's seek in it, a second ahead: the ferry fades out over the wait.
        now = 50
        val fade = 1_000 - follower.leadMs(CampSeek.START) - follower.leadMs(CampSeek.PREPARE)
        assertEquals(CampStep(next = bellCopy, wakeMs = fade, fadeOutMs = fade), follower.step(state(positionMs = 90_000, serverMs = SERVER + 50, seq = 2, startMs = SERVER + 1_050), SERVER + 50, 0, at(ferryCopy.path, 30_050), copies::get) { _, _ -> null })
    }

    @Test
    fun `a start too near to wait for goes on at once that much further in a seek lands at the start as a dip one gone by joins at the live place and a player in step plays on ss1`() {
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        val lead = CampFollower { 0 }.leadMs(CampSeek.PUT_ON)
        // 50 ms ahead, less than a start's lead: on now, so it sounds at the timeline's place.
        assertEquals(CampStep(play = lanternCopy, seekTo = lead - 50, next = bellCopy), CampFollower { 0 }.step(state(positionMs = 0, startMs = SERVER + 50), SERVER, 0, at(ferryCopy.path, 30_000), copies::get) { _, _ -> null })
        // 2 s gone by when it came: the live place, as a phone that joins; the Camp never waits for it.
        assertEquals(CampStep(play = lanternCopy, seekTo = 2_000 + lead, next = bellCopy), CampFollower { 0 }.step(state(positionMs = 0, serverMs = SERVER - 2_100, startMs = SERVER - 2_000), SERVER, 0, at(ferryCopy.path, 30_000), copies::get) { _, _ -> null })
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
        now = 100
        follower.ready()
        now = 2_000
        // Opus review (ss1): a seek 100 ms ahead went through the drift's slip check and landed half a second late. A dip
        // now, its seek that much further on, so it plays 1:30 at the start.
        val seek = follower.leadMs(CampSeek.IN_SONG)
        assertEquals(CampStep(seekTo = 90_000 - 100 + seek + CampFollower.DIP_OUT_MS, next = bellCopy, dip = true), follower.step(state(positionMs = 90_000, serverMs = SERVER + 1_990, seq = 2, startMs = SERVER + 2_100), SERVER + 2_000, 0, at(lanternCopy.path, 62_000), copies::get) { _, _ -> null })
        // Grok review (ss1): read again before it plays, its landing still a lead ahead of the timeline, it dipped again.
        now = 2_050
        assertEquals(CampStep(next = bellCopy), follower.step(state(positionMs = 90_000, serverMs = SERVER + 1_990, seq = 2, startMs = SERVER + 2_100), SERVER + 2_050, 0, at(lanternCopy.path, 90_500), copies::get) { _, _ -> null })
        // A state a moment ahead of this phone's reading of the clock (its error, no move), the player in step: it plays on.
        val steady = CampFollower { now * 1_000_000 }
        now = 0
        steady.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
        now = 100
        steady.ready()
        now = 2_000
        assertEquals(CampStep(next = bellCopy), steady.step(state(positionMs = 62_030, serverMs = SERVER + 1_990, seq = 2, startMs = SERVER + 2_030), SERVER + 2_000, 0, at(lanternCopy.path, 62_000), copies::get) { _, _ -> null })
    }

    @Test
    fun `right after the output moved a start a moment ahead with the player in step is no dip its place read off the new route fx2 item 5`() {
        // Council round 3 (Grok P2): the too-near dip read the player's place inside ol1's route settle, when Media3 has no
        // audio timestamp for the new route yet and the place reads off: a dip heard for nothing.
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
        now = 100
        follower.ready()
        now = 1_900
        follower.rerouted()
        now = 2_000
        // In step, but read 600 ms ahead on the new route.
        assertEquals(CampStep(next = bellCopy), follower.step(state(positionMs = 62_030, serverMs = SERVER + 1_990, seq = 2, startMs = SERVER + 2_030), SERVER + 2_000, 0, at(lanternCopy.path, 62_600), copies::get) { _, _ -> null })
        // The host's seek, a real move of the timeline, is placed all the same, as a dip landing at its start.
        now = 2_050
        val seek = follower.leadMs(CampSeek.IN_SONG)
        assertEquals(CampStep(seekTo = 90_000 - 100 + seek + CampFollower.DIP_OUT_MS, next = bellCopy, dip = true), follower.step(state(positionMs = 90_000, serverMs = SERVER + 2_040, seq = 3, startMs = SERVER + 2_150), SERVER + 2_050, 0, at(lanternCopy.path, 62_650), copies::get) { _, _ -> null })
    }

    @Test
    fun `a start too near to fade for to a place near the song's start is held there for its start never a dip landing before the song fx2 item 3`() {
        // Council round 3 (Opus P2-4): the too-near dip aimed at the timeline as it is now, the place less the time to the
        // start: for a Previous to the song's start that is before the song, a seek ExoPlayer clamps to 0, heard ahead.
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
        now = 100
        follower.ready()
        // A slow phone: its starts take half a second to sound, so a seek in its song has no time left to fade (sync441: a
        // seek's time to be ready is a seek's, no load's).
        follower.started()
        follower.sounded(CampSeek.START, 0, 500, follower.moves)
        now = 2_000
        val go = 600 - follower.leadMs(CampSeek.START)
        assertTrue(go - follower.leadMs(CampSeek.IN_SONG) <= 0, "no time to fade")
        val back = state(positionMs = 0, serverMs = SERVER + 1_990, seq = 2, startMs = SERVER + 2_600)
        assertEquals(CampStep(seekTo = 0, playing = false, next = bellCopy, wakeMs = go, held = true), follower.step(back, SERVER + 2_000, 0, at(lanternCopy.path, 62_000), copies::get) { _, _ -> null })
    }

    @Test
    fun `a phone held for a start it woke after plays on from where it is within 50 ms of the live place else is sought there never put on again ss1 fx2 item 2`() {
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        val ahead = state(positionMs = 0, startMs = SERVER + 1_000)
        // [held] a phone held at the lantern's start for the start ahead (silent when the state came).
        fun held(clock: () -> Long): CampFollower = CampFollower(clock).also { it.step(ahead, SERVER, 0, at(null, 0, playing = false), copies::get) { _, _ -> null } }
        var now = 0L
        // Woken 30 ms after the start (a step a moment late): it plays from there, speed takes the rest.
        val moment = held { now * 1_000_000 }
        now = 1_030
        assertEquals(CampStep(next = bellCopy), moment.step(ahead, SERVER + 1_030, 0, at(lanternCopy.path, 0, playing = false), copies::get) { _, _ -> null })
        // Council round 3 (Opus P2-3): woken 300 ms after it (a late step, a phone dozing) it played from there, 300 ms behind
        // every other phone for seconds. Silent as it is held, it is sought to the live place, as far on as the seek takes
        // to be ready and then to sound from its hold (council round 4, Grok: a start's lead too, fx6 item 6).
        now = 0
        val late = held { now * 1_000_000 }
        late.started()
        late.sounded(CampSeek.START, 0, 200, late.moves)
        now = 1_300
        assertEquals(CampStep(seekTo = 300 + late.leadMs(CampSeek.IN_SONG) + 200, next = bellCopy), late.step(ahead, SERVER + 1_300, 0, at(lanternCopy.path, 0, playing = false), copies::get) { _, _ -> null })
        // Opus review (ss1): a held follower woken after the start put its song on again from its start.
        now = 0
        val later = held { now * 1_000_000 }
        now = 3_000
        assertEquals(CampStep(seekTo = 2_000 + later.leadMs(CampSeek.IN_SONG) + later.leadMs(CampSeek.START), next = bellCopy), later.step(ahead, SERVER + 3_000, 0, at(lanternCopy.path, 0, playing = false), copies::get) { _, _ -> null })
        // Its put-on still on its way after the start: it waits for it, held.
        now = 0
        val loading = held { now * 1_000_000 }
        now = 1_100
        assertEquals(CampStep(playing = false, next = bellCopy, held = true), loading.step(ahead, SERVER + 1_100, 0, at(ferryCopy.path, 30_000, playing = false), copies::get) { _, _ -> null })
    }

    @Test
    fun `a move held for its start replaced by another near it in the same song is sought to the new place and never starts at the old one fx6 item 2`() {
        // Council round 4 (GPT P2): a held move was known by its song alone, so a second seek ahead within 400 ms of the
        // first was taken for the first's hold and started at the first's place.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        fun step(state: Message.CampState, at: CampAt) = follower.step(state, SERVER + now, 0, at, copies::get) { _, _ -> null }
        val start = follower.leadMs(CampSeek.START)
        // Silent on the lantern at 1:03 (paused at its place): the host's seek to 1:30 a second ahead is sought and held.
        val first = state(positionMs = 90_000, seq = 2, startMs = SERVER + 1_000)
        assertEquals(CampStep(seekTo = 90_000, playing = false, next = bellCopy, wakeMs = 1_000 - start, held = true), step(first, at(lanternCopy.path, 63_000, playing = false)))
        // Held there, the host seeks again, to 1:30.3, its start 1.5 s ahead: sought there, held for the new start.
        now = 100
        val second = state(positionMs = 90_300, seq = 3, startMs = SERVER + 1_500)
        assertEquals(CampStep(seekTo = 90_300, playing = false, next = bellCopy, wakeMs = 1_400 - start, held = true), step(second, at(lanternCopy.path, 90_000, playing = false)))
        // There now: it waits for the new start, held, and plays from there.
        now = 200
        assertEquals(CampStep(playing = false, next = bellCopy, wakeMs = 1_300 - start, held = true), step(second, at(lanternCopy.path, 90_300, playing = false)))
        now = 1_500 - start
        assertEquals(CampStep(next = bellCopy), step(second, at(lanternCopy.path, 90_300, playing = false)))
    }

    @Test
    fun `a state whose start is ahead stays at its place till then moved on to before then it is as it was and from its start it plays on ss1`() {
        val ahead = state(positionMs = 0, serverMs = SERVER, startMs = SERVER + 700)
        assertEquals(ahead, ahead.rebased(SERVER + 200))
        assertEquals(0L, campPlace(ahead, SERVER + 200)!!.positionMs)
        assertEquals(300L, campPlace(ahead, SERVER + 1_000)!!.positionMs)
        val moved = ahead.rebased(SERVER + 1_000)
        assertEquals(Triple(SERVER + 1_000, null, 300L), Triple(moved.serverMs, moved.startMs, moved.positionMs))
    }

    @Test
    fun `paused for everyone a member waits at the Camp's place`() {
        val follower = CampFollower { 0 }
        val copies = mapOf("h-lantern" to lanternCopy)
        assertEquals(CampStep(play = lanternCopy, seekTo = 60_000, playing = false), follower.step(state(positionMs = 60_000, playing = false), SERVER + 9_000, 0, at(null, 0), copies::get) { _, _ -> null })
        assertEquals(CampStep(playing = false), follower.step(state(positionMs = 60_000, playing = false), SERVER + 9_000, 0, at(lanternCopy.path, 60_100, playing = false), copies::get) { _, _ -> null })
        assertEquals(CampStep(playing = false), follower.step(state(song = null), SERVER, 0, at(lanternCopy.path, 60_100), copies::get) { _, _ -> null })
    }

    // No silence, no waiting (owner, 2026-11-30): a Camp song not here yet

    @Test
    fun `a member's own music plays on while the Camp's song arrives and the Camp's song comes in over it at the live place once it can play there`() {
        // KJB 4.2 put a filler on at once (or silence), and a song not here within its first 30 s waited for the next song.
        val follower = CampFollower { 0 }
        val copies = mutableMapOf<String, SongRef>()
        var readyThere = false
        val asked = mutableListOf<Triple<String, Long, Long>>()
        fun step(serverMs: Long, at: CampAt) = follower.step(state(positionMs = 60_000), SERVER + serverMs, 0, at, copies::get, { hash, fromMs, lengthMs -> asked += Triple(hash, fromMs, lengthMs); readyThere }) { _, _ -> fillerSong }
        // Their own music plays (off the Camp's queue: no path).
        assertEquals(CampStep(filling = true), step(0, at(null, 5_000)))
        // The song begins to arrive, its records at the live place not yet here: their music plays on.
        val stream = SongRef("kjbfile://" + "f".repeat(22))
        copies["h-lantern"] = stream
        assertEquals(CampStep(filling = true), step(20_000, at(null, 25_000)))
        assertEquals(Triple("h-lantern", 80_000L, lantern.durationMs), asked.last())
        // Now it can play there, 40 s into it: in over their music, at the live place.
        readyThere = true
        assertEquals(CampStep(play = stream, seekTo = 100_000 + 120, crossfade = true), step(40_000, at(null, 45_000)))
    }

    @Test
    fun `with nothing playing a filler plays while the Camp's song is not here another when it ends and the song comes in live however late`() {
        val follower = CampFollower { 0 }
        val copies = mutableMapOf<String, SongRef>()
        val other = SongRef("/storage/emulated/0/Music/Copper Moon.mp3")
        val fillers = ArrayDeque(listOf(fillerSong, other))
        val asked = mutableListOf<Long>()
        fun step(serverMs: Long, at: CampAt) = follower.step(state(positionMs = 1_000), SERVER + serverMs, 0, at, copies::get) { _, left -> asked += left; fillers.removeFirst() }
        assertEquals(CampStep(play = fillerSong, seekTo = 0, filling = true), step(0, at(null, 0, playing = false)))
        assertEquals(listOf(200_000L), asked, "the one nearest the time left")
        assertEquals(CampStep(filling = true), step(1_000, at(fillerSong.path, 1_000)))
        // It ended before the Camp's song came: another.
        assertEquals(CampStep(play = other, seekTo = 0, filling = true), step(150_000, at(fillerSong.path, 149_000, playing = false)))
        // The lantern is here 2 minutes and a half in: no 30 s limit, no waiting for the next song.
        copies["h-lantern"] = lanternCopy
        assertEquals(CampStep(play = lanternCopy, seekTo = 151_000 + 120, crossfade = true), step(150_000, at(other.path, 500)))
    }

    @Test
    fun `a Camp song still looked for on this phone starts no filler and keeps what plays without filling in then comes in as found`() {
        // cs1 item 7 (Codex #3): while its hash was read the song counted as missing: a filler started, or the old song
        // played on as filling in, and the song came in over a 3 s crossfade.
        val follower = CampFollower { 0 }
        val copies = mutableMapOf<String, SongRef>()
        var looking = true
        fun step(serverMs: Long, at: CampAt) = follower.step(state(positionMs = 60_000), SERVER + serverMs, 0, at, copies::get, pending = { looking }) { _, _ -> fillerSong }
        assertEquals(CampStep(playing = false), step(0, at(null, 0, playing = false)), "nothing playing: it waits, no filler")
        assertEquals(CampStep(), step(100, at(null, 5_000)), "what plays plays on, not filling in")
        // Found: on at the live place over the short fade, not a filler's crossfade.
        copies["h-lantern"] = lanternCopy
        looking = false
        assertEquals(CampStep(play = lanternCopy, seekTo = 60_300 + 120), step(300, at(null, 5_300)))
        // Known missing: a filler, as ever.
        val missing = CampFollower { 0 }
        assertEquals(CampStep(play = fillerSong, seekTo = 0, filling = true), missing.step(state(positionMs = 60_000), SERVER, 0, at(null, 0, playing = false), { null }, pending = { false }) { _, _ -> fillerSong })
    }

    @Test
    fun `the follower knows the Camp song its player is on the same audio as it arrived too and none on other music cs2 item 1`() {
        val follower = CampFollower { 0 }
        val stream = SongRef("kjbfile://" + "f".repeat(22))
        val copies = mutableMapOf("h-lantern" to stream)
        fun step(path: String?) = follower.step(state(positionMs = 60_000), SERVER, 0, at(path, 60_000), copies::get) { _, _ -> null }
        step(stream.path)
        assertEquals("h-lantern", follower.onSong)
        // Saved meanwhile: the player plays on what arrived, the same audio.
        copies["h-lantern"] = lanternCopy
        step(stream.path)
        assertEquals("h-lantern", follower.onSong)
        step(fillerSong.path)
        assertNull(follower.onSong, "other music")
        step(null)
        assertNull(follower.onSong, "off the Camp's queue")
    }

    @Test
    fun `with no music at all the member waits in silence while the song arrives and it comes in the moment it can`() {
        val follower = CampFollower { 0 }
        val copies = mutableMapOf<String, SongRef>()
        assertEquals(CampStep(playing = false, filling = true), follower.step(state(positionMs = 0), SERVER, 0, at(null, 0, playing = false), copies::get) { _, _ -> null })
        copies["h-lantern"] = lanternCopy
        assertEquals(CampStep(play = lanternCopy, seekTo = 30_000 + 120), follower.step(state(positionMs = 0), SERVER + 30_000, 0, at(null, 0, playing = false), copies::get) { _, _ -> null })
    }

    @Test
    fun `a song change mid-Camp to a song not here yet plays on what plays a filler once it ends then the song comes in over it`() {
        val follower = CampFollower { 0 }
        val copies = mutableMapOf("h-lantern" to lanternCopy)
        fun step(state: Message.CampState, at: CampAt) = follower.step(state, SERVER, 0, at, copies::get) { _, _ -> fillerSong }
        follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> fillerSong }
        // The host skips to the bell, which is not here: the lantern plays on.
        val skipped = state(positionMs = 0, seq = 2, song = bell, next = emptyList()).copy(hash = "h-bell")
        assertEquals(CampStep(filling = true), step(skipped, at(lanternCopy.path, 61_000)))
        // The lantern ended: a filler.
        assertEquals(CampStep(play = fillerSong, seekTo = 0, filling = true), step(skipped, at(lanternCopy.path, 201_000, playing = false)))
        // The bell came: in over the filler.
        copies["h-bell"] = bellCopy
        assertEquals(CampStep(play = bellCopy, seekTo = 120, crossfade = true), step(skipped, at(fillerSong.path, 3_000)))
    }

    @Test
    fun `a Camp song whose file fails or expires mid-song plays out what it has then a filler so its pill says Filling in and never stays on Getting`() {
        // fx14: in the app a file that fails or expires leaves nothing playable (SongFiles drops it).
        val follower = CampFollower { 0 }
        val stream = SongRef("kjbfile://" + "f".repeat(22))
        val copies = mutableMapOf("h-lantern" to stream)
        assertEquals(CampStep(play = stream, seekTo = 1_000 + 120, next = null), follower.step(state(), SERVER + 1_000, 0, at(null, 0), copies::get) { _, _ -> fillerSong })
        copies.remove("h-lantern")
        assertEquals(CampStep(filling = true), follower.step(state(), SERVER + 90_000, 0, at(stream.path, 90_000), copies::get) { _, _ -> fillerSong })
        assertEquals(CampStep(play = fillerSong, seekTo = 0, filling = true), follower.step(state(), SERVER + 95_000, 0, at(stream.path, 92_000, playing = false), copies::get) { _, _ -> fillerSong })
        assertEquals(CampStep(playing = false, filling = true), CampFollower { 0 }.step(state(), SERVER + 90_000, 0, at(stream.path, 90_000, playing = false), { null }) { _, _ -> null }, "and with no filler, silence, still filling in")
    }

    @Test
    fun `the Camp's song comes in over the music played meanwhile with the member's Crossfade else 3 s at most 6 s`() {
        assertEquals(3_000L, campCrossfadeMs(0))
        assertEquals(2_000L, campCrossfadeMs(2))
        assertEquals(6_000L, campCrossfadeMs(12))
    }

    @Test
    fun `catch-up seeks that miss back off 1 2 and 4 s from when the song plays and after 3 in a song the member follows by speed till within 60 ms`() {
        // Audit issue 1: on a song still arriving each seek lands late, and KJB 4.2 sought again each second, for ever. Each
        // seek waits for a step half a second on that still finds the player off (cs1 item 5).
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy)
        fun step(serverMs: Long, positionMs: Long, speed: Float = 1f) = follower.step(state(positionMs = 60_000), SERVER + serverMs, 0, at(lanternCopy.path, positionMs, speed = speed), copies::get) { _, _ -> null }
        assertNotNull(follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }.play)
        now = 100
        follower.ready()
        // In step at the put-on's first look, its landing looked at (fx6 item 7).
        now = 1_100
        follower.step(state(positionMs = 60_000), SERVER + 1_100, 0, at(lanternCopy.path, 61_100), copies::get) { _, _ -> null }
        now = 1_200
        assertNull(step(1_200, 60_000).seekTo, "1.2 s behind: faster first")
        now = 1_700
        assertNotNull(step(1_700, 60_500).seekTo, "still so half a second on: a seek")
        now = 2_000
        follower.ready()
        now = 2_900
        assertNull(step(2_900, 61_200).seekTo, "settling 1 s from when it played, not from the seek")
        now = 3_100
        assertNull(step(3_100, 61_400).seekTo, "it missed: faster first")
        now = 3_700
        assertNull(step(3_700, 62_000).seekTo, "2 s now")
        now = 4_100
        assertNotNull(step(4_100, 62_400).seekTo, "a second seek")
        now = 4_300
        follower.ready()
        now = 6_400
        assertNull(step(6_400, 64_400).seekTo, "it missed again: faster first")
        now = 8_000
        assertNull(step(8_000, 66_000).seekTo, "4 s now")
        now = 8_400
        assertNotNull(step(8_400, 66_400).seekTo, "a third")
        now = 8_500
        follower.ready()
        now = 12_600
        val speed = step(12_600, 70_600)
        assertNull(speed.seekTo, "a third miss: no more seeks in this song")
        assertEquals(1.04f, speed.speed, "it catches up by speed")
        now = 15_000
        assertNull(step(15_000, 73_000).seekTo)
        // Under 400 ms off it keeps catching up by speed till within 60 ms, never left behind at 1 for a settle and reads
        // (Grok r2).
        now = 16_600
        assertEquals(1.04f, step(16_600, 76_300, speed = 1.04f).speed, "300 ms behind")
        now = 17_100
        assertEquals(1.04f, step(17_100, 77_020, speed = 1.04f).speed, "80 ms behind")
        now = 17_600
        assertEquals(1f, step(17_600, 77_560, speed = 1.04f).speed, "40 ms behind")
        // In step again for 20 s: seeks are back.
        now = 36_700
        step(36_700, 96_700)
        now = 37_000
        assertNull(step(37_000, 95_000).seekTo)
        now = 37_500
        assertNotNull(step(37_500, 95_500).seekTo)
    }

    @Test
    fun `a song put on a seek in it and a song still arriving each have their own lead and a stall moves none`() {
        // Audit issues 5 and 1: KJB 4.2 had one lead for loads and seeks, at most 600 ms, so a seek after slow loads overshot
        // and one on a song arriving always landed late.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy)
        assertEquals(CampStep(play = lanternCopy, seekTo = 60_000 + 120), follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null })
        now = 500
        follower.ready()
        // A put-on is timed to its first sound (campSound), never to the playing callback (fx6-F2).
        assertEquals(120L, follower.leadMs(CampSeek.PUT_ON))
        assertEquals(120L, follower.leadMs(CampSeek.IN_SONG))
        // In step at the put-on's first look, its landing looked at (fx6 item 7).
        now = 1_500
        follower.step(state(positionMs = 60_000), SERVER + 1_500, 0, at(lanternCopy.path, 61_500), copies::get) { _, _ -> null }
        now = 2_000
        assertNull(follower.step(state(positionMs = 60_000), SERVER + 2_000, 0, at(lanternCopy.path, 61_000), copies::get) { _, _ -> null }.seekTo, "a step half a second on first (cs1 item 5)")
        now = 2_500
        assertNotNull(follower.step(state(positionMs = 60_000), SERVER + 2_500, 0, at(lanternCopy.path, 61_500), copies::get) { _, _ -> null }.seekTo)
        // It played 2 s later: a stall, not a seek's time.
        now = 4_700
        follower.ready()
        assertEquals(120L, follower.leadMs(CampSeek.IN_SONG))
        assertEquals(120L, follower.leadMs(CampSeek.PUT_ON))

        val stream = SongRef("kjbfile://" + "f".repeat(22))
        val arriving = CampFollower { now * 1_000_000 }
        val streamed = mapOf("h-lantern" to stream)
        now = 0
        assertEquals(60_120L, arriving.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), streamed::get) { _, _ -> null }.seekTo)
        now = 3_000
        arriving.ready()
        assertEquals(seekLead(120, 3_000, 5_000), arriving.leadMs(CampSeek.ARRIVING), "up to 5 s")
        assertEquals(120L, arriving.leadMs(CampSeek.PUT_ON))
        assertEquals(120L, arriving.leadMs(CampSeek.IN_SONG))
        now = 4_500
        assertNull(arriving.step(state(positionMs = 60_000), SERVER + 4_500, 0, at(stream.path, 62_000), streamed::get) { _, _ -> null }.seekTo)
        now = 5_000
        val again = arriving.step(state(positionMs = 60_000), SERVER + 5_000, 0, at(stream.path, 62_500), streamed::get) { _, _ -> null }
        assertTrue(again.seekTo!! >= 65_000 + arriving.leadMs(CampSeek.ARRIVING), "its next seek lands with its own lead")
    }

    @Test
    fun `a player held by a call is never sought and the call never counts as a seek's time`() {
        // Audit issue 4: KJB 4.2 sought a player paused by a call every second, and the call's length pushed the lead up.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy)
        follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
        now = 2_000
        assertEquals(CampStep(), follower.step(state(positionMs = 60_000), SERVER + 2_000, 0, at(lanternCopy.path, 60_120, playing = false, suppressed = true), copies::get) { _, _ -> null })
        now = 30_000
        assertNull(follower.step(state(positionMs = 60_000), SERVER + 30_000, 0, at(lanternCopy.path, 60_120, playing = false, suppressed = true), copies::get) { _, _ -> null }.seekTo)
        // The call ends and it plays, 30 s after it was put on: no load's time.
        follower.ready()
        assertEquals(120L, follower.leadMs(CampSeek.PUT_ON))
        // Its first step after the call places it at once, no settle and no second read (cs1 item 14).
        now = 30_100
        assertEquals(CampStep(seekTo = 90_100 + follower.leadMs(CampSeek.IN_SONG) + CampFollower.DIP_OUT_MS, dip = true), follower.step(state(positionMs = 60_000), SERVER + 30_100, 0, at(lanternCopy.path, 60_200), copies::get) { _, _ -> null })
    }

    @Test
    fun `back after a Pause the player is placed at the live place at once never after a settle and a second read cs1 item 14`() {
        // Council round 2: paused at 30 s, a Play with the Camp at 45 s played 30 s on for about 1.6 s (the settle after
        // the player played, then a second read, then the dip).
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy)
        fun step(serverMs: Long, at: CampAt) = follower.step(state(positionMs = 0), SERVER + serverMs, 0, at, copies::get) { _, _ -> null }
        step(0, at(null, 0))
        now = 100
        follower.ready()
        now = 30_000
        assertEquals(CampStep(), step(30_000, at(lanternCopy.path, 30_000)))
        // Paused at 30 s: the loop leaves the follower. A Play 15 s on: the player plays from 30 s.
        now = 45_000
        follower.back()
        follower.ready()
        assertTrue(follower.placing, "not placed yet")
        val lead = follower.leadMs(CampSeek.IN_SONG)
        assertEquals(CampStep(seekTo = 45_000 + lead + CampFollower.DIP_OUT_MS, dip = true), step(45_000, at(lanternCopy.path, 30_010)))
        assertFalse(follower.placing)
        // Buffering at its first step back: placed once it plays, whatever the settle says.
        now = 60_000
        follower.back()
        assertEquals(CampStep(), step(60_000, at(lanternCopy.path, 45_000, playing = false, buffering = true)))
        assertTrue(follower.placing)
        now = 60_200
        follower.ready()
        assertEquals(CampStep(seekTo = 60_200 + lead + CampFollower.DIP_OUT_MS, dip = true), step(60_200, at(lanternCopy.path, 45_010)))
        // In step at its first step back: nothing to place.
        now = 70_000
        follower.back()
        assertEquals(CampStep(), step(70_000, at(lanternCopy.path, 70_020)))
        assertFalse(follower.placing)
    }

    @Test
    fun `a timeline that moves while a dip is on its way lets the dip go and the player is placed at the new place at once cs1 item 18`() {
        // Council round 2: a host's seek during a dip's fade out found the follower settling after the dip, so the dip
        // sought the old place and the new one waited for another correction.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        fun step(state: Message.CampState, serverMs: Long, positionMs: Long) = follower.step(state, SERVER + serverMs, 0, at(lanternCopy.path, positionMs), copies::get) { _, _ -> null }
        follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
        now = 100
        follower.ready()
        // In step at the put-on's first look, its landing looked at (fx6 item 7).
        now = 1_100
        follower.step(state(positionMs = 60_000), SERVER + 1_100, 0, at(lanternCopy.path, 61_100), copies::get) { _, _ -> null }
        now = 2_000
        assertNull(step(state(positionMs = 60_000), 2_000, 61_000).seekTo)
        now = 2_500
        assertTrue(step(state(positionMs = 60_000), 2_500, 61_500).dip, "a dip")
        assertFalse(follower.moved)
        // The host seeks to 150 s as the dip fades out.
        now = 2_550
        val sought = step(state(positionMs = 150_000, serverMs = SERVER + 2_550, seq = 2), 2_550, 61_550)
        assertTrue(follower.moved)
        assertEquals(CampStep(seekTo = 150_000 + follower.leadMs(CampSeek.IN_SONG) + CampFollower.DIP_OUT_MS, next = bellCopy, dip = true), sought)
        // The host's next state on the same timeline moves nothing; paused for everyone and played again, nothing either.
        now = 3_000
        step(state(positionMs = 150_450, serverMs = SERVER + 3_000, seq = 3), 3_000, 150_450)
        assertFalse(follower.moved)
        now = 4_000
        step(state(positionMs = 151_450, serverMs = SERVER + 4_000, seq = 4, playing = false), 4_000, 151_450)
        now = 9_000
        step(state(positionMs = 151_450, serverMs = SERVER + 9_000, seq = 5), 9_000, 151_450)
        assertFalse(follower.moved)
        // Another song moves it; that song is placed by its own start (a put-on, or played on in step), so nothing waits
        // to be placed that would keep a dip cut short from coming back up (Grok review, round 2).
        // Here the lantern has under a second left: it plays out first.
        val playsOut = follower.step(state(positionMs = 0, serverMs = SERVER + 9_000, seq = 6, song = bell, next = emptyList()).copy(hash = "h-bell"), SERVER + 9_000, 0, at(lanternCopy.path, 200_200, durationMs = 201_000), copies::get) { _, _ -> null }
        assertEquals(CampStep(next = bellCopy), playsOut)
        assertTrue(follower.moved)
        assertFalse(follower.placing)
    }

    @Test
    fun `at a song's end the player a moment ahead of or behind the timeline is left to move on by itself`() {
        // Audit issue 3: KJB 4.2 put the old song back on past its end, a stutter and a jump at the next song's start.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        fun step(serverMs: Long, at: CampAt) = follower.step(state(positionMs = 199_000), SERVER + serverMs, 0, at, copies::get) { _, _ -> null }
        step(0, at(null, 0))
        now = 100
        follower.ready()
        now = 1_500
        // 500 ms of the lantern left on the timeline; the player went on to the bell 100 ms early by itself (before its
        // pause at a song's end held it, cs1 item 1): it waits there silent, its start heard, till the timeline is there.
        assertEquals(CampStep(playing = false, next = bellCopy, wakeMs = 500), step(1_500, at(bellCopy.path, 100, durationMs = 187_500)))
        // The timeline's bell 300 ms in, the player 200 ms from the lantern's end: the lantern plays out, the bell next.
        now = 2_300
        assertEquals(CampStep(next = bellCopy), step(2_300, at(lanternCopy.path, 200_800, durationMs = 201_000)))
        // A host's Next is no song's end: far from it, the bell is put on.
        now = 2_500
        assertEquals(bellCopy, step(2_500, at(lanternCopy.path, 150_000, durationMs = 201_000)).play)
    }

    @Test
    fun `a file seconds shorter than its card waits silent at its end for the timeline never putting the old song back each step`() {
        // Grok review: a VBR file whose length in the library is seconds too long had the old song put back every step;
        // KJB 4.3 let it go on early to the next song, then sought back in it (cs1 item 1).
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mutableMapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        fun step(serverMs: Long, at: CampAt) = follower.step(state(positionMs = 190_000), SERVER + serverMs, 0, at, copies::get) { _, _ -> null }
        step(0, at(null, 0))
        now = 100
        follower.ready()
        now = 7_000
        // 4 s of the lantern left on the timeline; the file ended 5 s early and paused there.
        assertEquals(CampStep(playing = false, next = bellCopy, wakeMs = 4_000), step(7_000, at(lanternCopy.path, 196_000, playing = false, durationMs = 196_000, ended = true)))
        now = 9_000
        assertEquals(CampStep(playing = false, next = bellCopy, wakeMs = 2_000), step(9_000, at(lanternCopy.path, 196_000, playing = false, durationMs = 196_000, ended = true)))
        // The timeline at the bell, 500 ms in: put on there, with a load's lead.
        now = 11_500
        assertEquals(CampStep(play = bellCopy, seekTo = 500 + follower.leadMs(CampSeek.PUT_ON)), step(11_500, at(lanternCopy.path, 196_000, playing = false, durationMs = 196_000, ended = true)))
        // The host's Previous is no early end: the lantern from the start, the player well into the bell.
        assertEquals(lanternCopy, follower.step(state(positionMs = 0, seq = 2), SERVER + 7_000, 0, at(bellCopy.path, 60_000), copies::get) { _, _ -> null }.play)
    }

    @Test
    fun `in step at its song's end the player only plays on into the Camp's next song once the aim is there and woken late it is put on cs1 item 16`() {
        // Council round 2: every natural song change on a member was a pause at the end, then a load of the next song at
        // the aim plus a load's lead: a gap, and the next song's first moment cut.
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        // The lantern is 201 s long: the timeline at 200.7 s, the player at its end by itself, the bell next in its queue.
        val ended = at(lanternCopy.path, 201_000, playing = false, durationMs = 201_000, ended = true, nextPath = bellCopy.path)
        fun step(serverMs: Long, at: CampAt = ended, lateMs: Long = 0, follower: CampFollower = CampFollower { 0 }) =
            follower.step(state(positionMs = 200_700), SERVER + serverMs, lateMs, at, copies::get) { _, _ -> null }
        assertEquals(CampStep(playing = false, next = bellCopy, wakeMs = 300), step(0))
        assertEquals(CampStep(playing = false, next = bellCopy, wakeMs = 180), step(0, lateMs = 120), "the speaker 120 ms late: 120 ms sooner")
        // There: it only plays on, nothing put on, nothing sought, as the place crosses or (late speaker) a moment before.
        assertEquals(CampStep(next = bellCopy), step(300))
        assertEquals(CampStep(next = bellCopy), step(180, lateMs = 120))
        assertEquals(CampStep(next = bellCopy), step(340))
        assertEquals(CampStep(next = bellCopy), step(220, lateMs = 120))
        // Grok review (fx2): woken 70 ms past the lantern's end with the speaker 120 ms late, the place still in the lantern,
        // it waited silent till the place got there, then put the bell on: put on now at its place instead.
        val lateSpeaker = CampFollower { 0 }
        assertEquals(CampStep(play = bellCopy, seekTo = 70 + lateSpeaker.leadMs(CampSeek.PUT_ON)), step(250, lateMs = 120, follower = lateSpeaker))
        // Council round 3 (Opus P2-3): woken 200 ms past the bell's start it played on from the start, 200 ms behind; over 50
        // ms it is put on at the live place, silent as it waits there anyway.
        val behind = CampFollower { 0 }
        assertEquals(CampStep(play = bellCopy, seekTo = 200 + behind.leadMs(CampSeek.PUT_ON)), step(500, follower = behind))
        // Gone on that way while the place is still in the lantern (late speaker): the bell plays on, the ferry queued after it.
        assertEquals(CampStep(next = null), step(200, at(bellCopy.path, 80, durationMs = 187_500), lateMs = 120))
        // Woken late, 600 ms past the bell's start: put on at the live place.
        val late = CampFollower { 0 }
        assertEquals(CampStep(play = bellCopy, seekTo = 600 + late.leadMs(CampSeek.PUT_ON)), step(900, follower = late))
        // Its queue's next not the Camp's: put on, as before.
        val other = CampFollower { 0 }
        assertEquals(bellCopy, step(300, ended.copy(nextPath = fillerSong.path), follower = other).play)
    }

    @Test
    fun `in step near its song's end with the Camp's next queued after it the player runs on into it with no pause out of step it pauses there and gone on a moment ahead it plays on fx2 item 4`() {
        // Council round 3 (Opus P2-7): every natural song change on a member was a pause at the end and a Play after it, a gap
        // of the player's start each time.
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy, "h-ferry" to SongRef("/storage/emulated/0/Music/Night Ferry.mp3"))
        var now = 0L
        fun settled() = CampFollower { now * 1_000_000 }.also {
            now = 0
            it.step(state(positionMs = 100_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
            now = 100
            it.ready()
            now = 5_000
        }
        // The lantern is 201 s long, the timeline at 200 s, the bell queued next in the player's queue.
        fun step(follower: CampFollower, positionMs: Long, nextPath: String? = bellCopy.path) =
            follower.step(state(positionMs = 200_000, serverMs = SERVER + 5_000), SERVER + 5_000, 0, at(lanternCopy.path, positionMs, durationMs = 201_000, nextPath = nextPath), copies::get) { _, _ -> null }
        assertTrue(step(settled(), 200_020).runsOn, "in step")
        // Decided seconds before the song's end, well before ExoPlayer reads its last samples, so the pause at the end is let
        // go before then (council round 4, Fable P3-8, fx6 item 4: let go after, the change is no gapless one).
        val ahead = settled().step(state(positionMs = 197_000, serverMs = SERVER + 5_000), SERVER + 5_000, 0, at(lanternCopy.path, 197_020, durationMs = 201_000, nextPath = bellCopy.path), copies::get) { _, _ -> null }
        assertTrue(ahead.runsOn, "4 s before its end")
        // A song of no known length is never run on (Grok review, fx6): its time left reads below 0 all through it.
        val unknown = settled().step(state(positionMs = 100_000, serverMs = SERVER + 5_000).copy(song = lantern.copy(durationMs = 0)), SERVER + 5_000, 0, at(lanternCopy.path, 100_020, durationMs = 0, nextPath = bellCopy.path), copies::get) { _, _ -> null }
        assertFalse(unknown.runsOn, "no known length")
        assertFalse(step(settled(), 200_120).runsOn, "out of step: it pauses at its end")
        assertFalse(step(settled(), 200_020, fillerSong.path).runsOn, "another song queued next")
        val early = settled()
        assertFalse(early.step(state(positionMs = 100_000, serverMs = SERVER + 5_000), SERVER + 5_000, 0, at(lanternCopy.path, 100_020, durationMs = 201_000, nextPath = bellCopy.path), copies::get) { _, _ -> null }.runsOn, "mid-song")
        // Run on into the bell 30 ms ahead of the timeline, still 10 ms in the lantern: it plays on, the ferry queued after it.
        assertEquals(CampStep(next = copies["h-ferry"]), CampFollower { 0 }.step(state(positionMs = 200_990), SERVER, 0, at(bellCopy.path, 20, durationMs = 187_500), copies::get) { _, _ -> null })
    }

    @Test
    fun `the Camp's song queued next to itself the player at the end of the one before goes on into it with no load once the timeline is there fx2 item 4 finding in2-1`() {
        // The same file twice in a row: the player at the first one's end is on the Camp's song by its path too, so cs1 item
        // 16's play-on was skipped and the song put on again with a load's lead, landing ahead.
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        val twice = state(positionMs = 200_990, next = listOf(CampSong(lantern, "h-lantern"), CampSong(bell, "h-bell")))
        val ended = at(lanternCopy.path, 201_000, playing = false, durationMs = 201_000, ended = true, nextPath = lanternCopy.path)
        assertEquals(CampStep(next = lanternCopy), CampFollower { 0 }.step(twice, SERVER + 30, 0, ended, copies::get) { _, _ -> null })
    }

    @Test
    fun `a song queued next to itself plays to its end its last second and a half not cut for the next one cs1 item 13`() {
        // Council round 2: the wait for the next song took the player still on the song for the next one, the same file.
        val copies = mapOf("h-lantern" to lanternCopy)
        val again = state(positionMs = 199_800, next = listOf(CampSong(lantern, "h-lantern"), CampSong(bell, "h-bell")))
        val step = CampFollower { 0 }.step(again, SERVER, 0, at(lanternCopy.path, 199_800, durationMs = 201_000), copies::get) { _, _ -> null }
        assertTrue(step.playing, "plays on: $step")
        assertNull(step.play)
        assertEquals(lanternCopy, step.next)
    }

    @Test
    fun `the same song queued next to itself waits at its end till the aim is at the repeat then is sought to its start in the song it has nothing put on in2-1`() {
        // in2's simulation (in2-1): at the repeat the player, on the same file, was put on again with a load's lead and
        // landed 0.12 s ahead of the Camp. The lead's ruling: the natural continuation (cs1 item 16), no load and no lead.
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        val twice = state(positionMs = 200_700, next = listOf(CampSong(lantern, "h-lantern"), CampSong(bell, "h-bell")))
        // The player at the lantern's end by itself, nothing after it: the Camp's queue holds no file twice in a row.
        val ended = at(lanternCopy.path, 201_000, playing = false, durationMs = 201_000, ended = true)
        val follower = CampFollower { 0 }
        val seekLead = follower.leadMs(CampSeek.IN_SONG)
        fun step(serverMs: Long, lateMs: Long = 0, follower: CampFollower = CampFollower { 0 }) = follower.step(twice, SERVER + serverMs, lateMs, ended, copies::get) { _, _ -> null }
        // It waits at the end, woken as the aim gets to the repeat's start: "My speaker is late" 120 ms, that much sooner.
        assertEquals(CampStep(playing = false, next = lanternCopy, wakeMs = 300), step(0, follower = follower))
        assertEquals(CampStep(playing = false, next = lanternCopy, wakeMs = 180), step(0, lateMs = 120))
        // There: sought to the repeat's start a seek's lead on and played, the bell queued after it.
        assertEquals(CampStep(seekTo = seekLead, next = bellCopy), step(300, follower = follower))
        assertEquals(CampStep(seekTo = seekLead, next = lanternCopy), step(180, lateMs = 120), "the speaker late, the place still at the lantern's end")
        assertEquals(CampStep(seekTo = 200 + seekLead, next = bellCopy), step(500))
        // Woken late, over 400 ms past the repeat's start: put on at the live place, as for another song.
        val late = CampFollower { 0 }
        assertEquals(CampStep(play = lanternCopy, seekTo = 600 + late.leadMs(CampSeek.PUT_ON), next = bellCopy), step(900, follower = late))
        // The timeline gone back far in the song (a seek) while the player waits at its end: put on there, no wait.
        val back = CampFollower { 0 }.step(twice.copy(positionMs = 90_000, seq = 2), SERVER, 0, ended, copies::get) { _, _ -> null }
        assertEquals(CampStep(play = lanternCopy, seekTo = 90_000 + late.leadMs(CampSeek.PUT_ON), next = lanternCopy), back)
        // Another song before the lantern on the timeline (the host's Previous to its start is cs1's): put on, as before.
        val other = state(positionMs = 187_000, song = bell, next = listOf(CampSong(lantern, "h-lantern"))).copy(hash = "h-bell")
        assertEquals(lanternCopy, CampFollower { 0 }.step(other, SERVER + 600, 0, ended, copies::get) { _, _ -> null }.play)
    }

    @Test
    fun `a player waiting at its song's end plays that song again when the timeline goes back in it or plays it again`() {
        // Grok review (cs1 item 1): the wait at a song's end held for as long as the timeline was in that song, so a
        // Previous to its start, a seek back or the same song next stayed silent for the whole song.
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        val ended = at(lanternCopy.path, 196_000, playing = false, durationMs = 196_000, ended = true)
        val follower = CampFollower { 0 }
        val back = follower.step(state(positionMs = 0, seq = 2), SERVER, 0, ended, copies::get) { _, _ -> null }
        assertEquals(lanternCopy, back.play)
        assertEquals(follower.leadMs(CampSeek.PUT_ON), back.seekTo)
        assertEquals(lanternCopy, CampFollower { 0 }.step(state(positionMs = 90_000, seq = 2), SERVER, 0, ended, copies::get) { _, _ -> null }.play)
        val again = state(positionMs = 200_500, next = listOf(CampSong(lantern, "h-lantern"), CampSong(bell, "h-bell")))
        assertEquals(lanternCopy, CampFollower { 0 }.step(again, SERVER + 1_000, 0, ended, copies::get) { _, _ -> null }.play)
        assertEquals(false, CampFollower { 0 }.step(state(positionMs = 195_500), SERVER, 0, ended, copies::get) { _, _ -> null }.playing, "still at its end on the timeline: it waits")
    }

    @Test
    fun `a player that ends its song a moment before the timeline waits there and a moment behind it the next song goes on at the live place`() {
        // cs1 item 1: KJB 4.3's player went on to the next song from its start by itself and was sought back or ahead.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy, "h-ferry" to SongRef("/storage/emulated/0/Music/Night Ferry.mp3"))
        fun step(serverMs: Long, at: CampAt) = follower.step(state(positionMs = 199_000), SERVER + serverMs, 0, at, copies::get) { _, _ -> null }
        step(0, at(null, 0))
        now = 100
        follower.ready()
        // The player ended the lantern 300 ms before the timeline: silent, the next step as the timeline gets to the bell.
        now = 1_700
        assertEquals(CampStep(playing = false, next = bellCopy, wakeMs = 300), step(1_700, at(lanternCopy.path, 201_000, playing = false, durationMs = 201_000, ended = true)))
        // There: the bell goes on at the live place, with the ferry after it.
        now = 2_010
        assertEquals(CampStep(play = bellCopy, seekTo = 10 + follower.leadMs(CampSeek.PUT_ON), next = copies["h-ferry"]), step(2_010, at(lanternCopy.path, 201_000, playing = false, durationMs = 201_000, ended = true)))
    }

    @Test
    fun `a player held at the next song's start a moment ahead of the timeline plays on from there nothing heard twice`() {
        // cs1 item 1: the bell's first 150 ms played before the player's pause held it; KJB 4.3 sought back over them.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        fun step(serverMs: Long, at: CampAt) = follower.step(state(positionMs = 199_000), SERVER + serverMs, 0, at, copies::get) { _, _ -> null }
        step(0, at(null, 0))
        now = 100
        follower.ready()
        now = 1_800
        assertEquals(CampStep(playing = false, next = bellCopy, wakeMs = 200), step(1_800, at(bellCopy.path, 150, durationMs = 187_500)))
        // The timeline 30 ms into the bell: it plays on, no seek, drift taking the 120 ms ahead by speed.
        now = 2_030
        assertEquals(CampStep(), step(2_030, at(bellCopy.path, 150, playing = false, durationMs = 187_500)))
        // 600 ms ahead (held too long) is more than drift takes: put on at the live place.
        assertEquals(bellCopy, step(2_030, at(bellCopy.path, 630, playing = false, durationMs = 187_500)).play)
    }

    @Test
    fun `a song the timeline left counts as played once the next one is 2 s in so a flip back keeps its file`() {
        val follower = CampFollower { 0 }
        val copies = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        fun step(serverMs: Long, path: String?, positionMs: Long) = follower.step(state(positionMs = 199_000), SERVER + serverMs, 0, at(path, positionMs), copies::get) { _, _ -> null }
        step(0, null, 0)
        assertNull(step(2_500, lanternCopy.path, 201_000).done)
        assertEquals("h-lantern", step(4_100, bellCopy.path, 2_100).done)
        assertNull(step(4_600, bellCopy.path, 2_600).done, "once")
    }

    @Test
    fun `a song kept as it arrives plays on once its download is saved and only a player that stopped takes the saved copy`() {
        // Audit issue 9: KJB 4.2 put the song on again from its saved path mid-song, a gap and a jump once per song kept.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val stream = SongRef("kjbfile://" + "f".repeat(22))
        val copies = mutableMapOf("h-lantern" to stream)
        assertEquals(stream, follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }.play)
        now = 300
        follower.ready()
        copies["h-lantern"] = lanternCopy
        now = 2_000
        assertEquals(CampStep(), follower.step(state(positionMs = 60_000), SERVER + 2_000, 0, at(stream.path, 62_000), copies::get) { _, _ -> null })
        // Its player stopped (a record that never came): the saved copy goes on.
        now = 3_000
        assertEquals(lanternCopy, follower.step(state(positionMs = 60_000), SERVER + 3_000, 0, at(stream.path, 62_100, playing = false), copies::get) { _, _ -> null }.play)
    }

    @Test
    fun `a catch-up seek dips the music out over 120 ms lands that much further on and comes back over 250 ms once it plays`() = runTest {
        // Owner, 2026-11-30: "natural, smooth"; KJB 4.2 jumped hard.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy)
        follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
        now = 100
        follower.ready()
        // In step at the put-on's first look, its landing looked at (fx6 item 7).
        now = 1_100
        follower.step(state(positionMs = 60_000), SERVER + 1_100, 0, at(lanternCopy.path, 61_100), copies::get) { _, _ -> null }
        now = 1_200
        follower.step(state(positionMs = 60_000), SERVER + 1_200, 0, at(lanternCopy.path, 60_000), copies::get) { _, _ -> null }
        now = 1_700
        val seek = follower.step(state(positionMs = 60_000), SERVER + 1_700, 0, at(lanternCopy.path, 60_500), copies::get) { _, _ -> null }
        assertEquals(CampStep(seekTo = 61_700 + 120 + CampFollower.DIP_OUT_MS, dip = true), seek)
        // The seek goes as the dip ends: its time to play counts from there.
        now = 1_700 + CampFollower.DIP_OUT_MS + 200
        follower.ready()
        assertEquals(seekLead(120, 200), follower.leadMs(CampSeek.IN_SONG))

        val gains = mutableListOf<Pair<Long, Float>>()
        var moved = -1L
        val played = CompletableDeferred<Unit>()
        val start = currentTime
        val dip = launch { campDip({ gains += currentTime - start to it }, { moved = currentTime - start }) { played.await() } }
        runCurrent()
        assertEquals(1f, gains.first().second, 0.01f)
        advanceTimeBy(CampFollower.DIP_OUT_MS + 1)
        runCurrent()
        assertEquals(CampFollower.DIP_OUT_MS, moved, "the seek at the dip's end")
        assertEquals(0f, gains.last().second)
        assertTrue(gains.zipWithNext().all { (a, b) -> b.second <= a.second }, "down all the way")
        advanceTimeBy(500)
        runCurrent()
        assertEquals(0f, gains.last().second, "silent till it plays")
        played.complete(Unit)
        advanceTimeBy(CampFollower.DIP_IN_MS / 2)
        runCurrent()
        assertTrue(gains.last().second in 0.3f..0.95f, "on its way back")
        advanceTimeBy(CampFollower.DIP_IN_MS)
        runCurrent()
        assertEquals(1f, gains.last().second)
        assertTrue(dip.isCompleted)
        // A player that never says it plays: back in after 2 s anyway.
        gains.clear()
        launch { campDip({ gains += currentTime to it }, {}) { awaitCancellation() } }
        advanceTimeBy(CampFollower.DIP_OUT_MS + 2_000 + CampFollower.DIP_IN_MS + 50)
        runCurrent()
        assertEquals(1f, gains.last().second)
    }

    @Test
    fun `a dip cut short by a song put on comes back up from where it was over 250 ms never at once`() = runTest {
        // cs1 item 5 (Claude R5): a put-on mid-dip set the gain to full at once on the song going out, then faded it.
        val gains = mutableListOf<Float>()
        launch { campRamp({ gains += it }, up = true, CampFollower.DIP_IN_MS, fromGain = 0.3f) }
        runCurrent()
        assertEquals(0.3f, gains.first(), 0.01f)
        advanceTimeBy(CampFollower.DIP_IN_MS / 2)
        runCurrent()
        assertTrue(gains.last() in 0.4f..0.95f, "on its way: ${gains.last()}")
        advanceTimeBy(CampFollower.DIP_IN_MS)
        runCurrent()
        assertEquals(1f, gains.last())
        assertTrue(gains.zipWithNext().all { (a, b) -> b >= a }, "up all the way")
    }

    @Test
    fun `a slip over 400 ms is sought only once a step half a second on still finds it a passing one changing no speed`() {
        // cs1 item 5: KJB 4.3 dipped and sought at the first step that found the player 400 ms off, though a slip (another
        // app opening, an underrun) can be gone by the next.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy)
        fun step(serverMs: Long, positionMs: Long) = follower.step(state(positionMs = 60_000), SERVER + serverMs, 0, at(lanternCopy.path, positionMs), copies::get) { _, _ -> null }
        follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
        now = 100
        follower.ready()
        // In step at the put-on's first look, its landing looked at (fx6 item 7).
        now = 1_100
        follower.step(state(positionMs = 60_000), SERVER + 1_100, 0, at(lanternCopy.path, 61_100), copies::get) { _, _ -> null }
        now = 2_000
        // Its speed held meanwhile: a passing slip changes no speed (each change drains the speed stage, twice for nothing).
        assertEquals(CampStep(), step(2_000, 61_500), "a slip: no seek, no speed change yet")
        now = 2_500
        assertEquals(CampStep(), step(2_500, 62_480), "gone by the next step")
        now = 3_000
        assertEquals(CampStep(), step(3_000, 62_500))
        now = 3_200
        assertEquals(CampStep(), step(3_200, 62_700), "a step woken sooner confirms nothing")
        now = 3_500
        assertEquals(CampStep(seekTo = 63_500 + follower.leadMs(CampSeek.IN_SONG) + CampFollower.DIP_OUT_MS, dip = true), step(3_500, 63_000))
    }

    @Test
    fun `a slip read stays through buffering so a flapping buffer still seeks and the timeline paused confirms nothing after it`() {
        // Grok review (cs1 item 5): the first read of a slip stayed through a pause, so the first read after it alone
        // dipped and sought. Council round 2 (cs1 item 14): dropped on buffering too, a buffer flapping each step never let
        // the second read come, and the player played on at the wrong place.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy)
        fun step(serverMs: Long, positionMs: Long, buffering: Boolean = false) = follower.step(state(positionMs = 60_000), SERVER + serverMs, 0, at(lanternCopy.path, positionMs, playing = !buffering, buffering = buffering), copies::get) { _, _ -> null }
        follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
        now = 100
        follower.ready()
        // In step at the put-on's first look, its landing looked at (fx6 item 7).
        now = 1_100
        follower.step(state(positionMs = 60_000), SERVER + 1_100, 0, at(lanternCopy.path, 61_100), copies::get) { _, _ -> null }
        now = 2_000
        assertEquals(CampStep(), step(2_000, 61_500), "a first read: no seek, no speed change")
        now = 2_500
        assertEquals(CampStep(), step(2_500, 61_500, buffering = true), "buffering: no drift read")
        now = 3_000
        assertNotNull(step(3_000, 62_000).seekTo, "off again after it: the second read, a seek")

        val paused = CampFollower { now * 1_000_000 }
        now = 0
        paused.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
        now = 100
        paused.ready()
        // In step at the put-on's first look, its landing looked at (fx6 item 7).
        now = 1_100
        paused.step(state(positionMs = 60_000), SERVER + 1_100, 0, at(lanternCopy.path, 61_100), copies::get) { _, _ -> null }
        now = 2_000
        assertEquals(CampStep(), paused.step(state(positionMs = 60_000), SERVER + 2_000, 0, at(lanternCopy.path, 61_500), copies::get) { _, _ -> null })
        now = 2_500
        assertEquals(CampStep(playing = false), paused.step(state(positionMs = 62_500, serverMs = SERVER + 2_500, playing = false), SERVER + 2_500, 0, at(lanternCopy.path, 62_500), copies::get) { _, _ -> null })
        now = 3_500
        assertEquals(CampStep(), paused.step(state(positionMs = 62_500, serverMs = SERVER + 3_000), SERVER + 3_500, 0, at(lanternCopy.path, 62_500), copies::get) { _, _ -> null }, "playing again, off: a first read")
    }

    @Test
    fun `after the output moves the player's place is not read for 2 s so a reading off by the route change never seeks ol1`() {
        // ol1: right after headphones go in or out, or a Bluetooth device connects, Media3 has no audio timestamp for up to
        // 2 s and then smooths its position to the new route's: a read then is no slip of the music.
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy)
        fun step(serverMs: Long, positionMs: Long, speed: Float = 1f) = follower.step(state(positionMs = 60_000), SERVER + serverMs, 0, at(lanternCopy.path, positionMs, speed = speed), copies::get) { _, _ -> null }
        follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
        now = 100
        follower.ready()
        // In step at the put-on's first look, its landing looked at (fx6 item 7).
        now = 1_100
        follower.step(state(positionMs = 60_000), SERVER + 1_100, 0, at(lanternCopy.path, 61_100), copies::get) { _, _ -> null }
        now = 2_000
        assertEquals(CampStep(), step(2_000, 61_500), "off before the move: a first read")
        follower.rerouted()
        now = 2_500
        assertEquals(CampStep(speed = 0.98f), step(2_500, 61_900, speed = 0.98f), "the output moved: no read, the speed it had")
        now = 3_000
        assertEquals(CampStep(speed = 1f), step(3_000, 63_700))
        now = 3_900
        assertEquals(CampStep(speed = 1f), step(3_900, 63_000), "still within 2 s of the move")
        now = 4_100
        assertEquals(CampStep(), step(4_100, 63_600), "then read again, a slip first read afresh")
        now = 4_600
        assertNotNull(step(4_600, 64_100).seekTo, "still off half a second on: a seek")
    }

    @Test
    fun `a put-on that plays across an output move teaches no lead the move's time is no start's ol1 Grok review`() {
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy)
        follower.step(state(positionMs = 60_000), SERVER, 0, at(null, 0), copies::get) { _, _ -> null }
        now = 300
        follower.rerouted()
        now = 1_200
        follower.ready()
        assertEquals(120L, follower.leadMs(CampSeek.PUT_ON), "the start's lead as it was")
    }

    @Test
    fun `back in the Camp right after the output moved the player is still placed at once but that seek teaches no lead in2 cs1 item 14 with ol1`() {
        // Headphones in, then Play after a Pause: the place it stopped at is seconds off, far more than a route's delay, so
        // it is placed at once (cs1 item 14); the route's first readings make that seek's time no measure of a seek (ol1).
        var now = 0L
        val follower = CampFollower { now * 1_000_000 }
        val copies = mapOf("h-lantern" to lanternCopy)
        fun step(serverMs: Long, at: CampAt) = follower.step(state(positionMs = 0), SERVER + serverMs, 0, at, copies::get) { _, _ -> null }
        step(0, at(null, 0))
        now = 100
        follower.ready()
        now = 30_000
        step(30_000, at(lanternCopy.path, 30_000))
        now = 45_000
        follower.rerouted()
        follower.back()
        follower.ready()
        val lead = follower.leadMs(CampSeek.IN_SONG)
        assertEquals(CampStep(seekTo = 45_000 + lead + CampFollower.DIP_OUT_MS, dip = true), step(45_000, at(lanternCopy.path, 30_010)), "placed at once")
        now = 45_000 + CampFollower.DIP_OUT_MS + 900
        follower.ready()
        assertEquals(lead, follower.leadMs(CampSeek.IN_SONG), "no lead learnt from it")
    }

    private val playing = CampNow(lantern, "h-lantern", 60_000, true, listOf(CampSong(bell, "h-bell"), CampSong(ferry, "h-ferry")))

    /** Wren hosts for [members] (each joined, its clock samples taking [rttMs] there and back), Kit and Auk listen; the clock samples taken. */
    private suspend fun TestScope.camped(members: List<String> = listOf("kit", "auk"), settings: CampSettings = CampSettings(), v43: Set<String> = emptySet(), rttMs: Long = 40, now: CampNow = playing, iphones: Set<String> = emptySet(), beforeJoins: (Net) -> Unit = {}): Net {
        val net = Net(this, listOf("wren") + members + listOfNotNull("rook".takeIf { "rook" !in members }), v43 = v43, iphones = iphones)
        members.forEach { net[it].link.rttMs = rttMs }
        net["wren"].player.now = now
        net["wren"].player.mine = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy, "h-ferry" to SongRef("/storage/emulated/0/Music/Night Ferry.mp3"))
        members.forEach { net[it].player.mine = mapOf("h-bell" to bellCopy) }
        assertTrue(net["wren"].camp.start(members.map { "f-$it" }, settings))
        runCurrent()
        beforeJoins(net)
        members.forEach { member ->
            assertTrue(net[member].camp.join(camp(net)))
            advanceTimeBy(2_000)
            runCurrent()
        }
        return net
    }

    private fun camp(net: Net): String = net["wren"].view.campId!!

    @Test
    fun `a host starts a Camp for friends at level 2 each invited with a wake-up and the song and nothing starts without a song`() = runTest {
        val net = Net(this, listOf("wren", "kit", "auk", "rook"), old = setOf("rook"))
        val host = net["wren"]
        assertFalse(host.camp.start(listOf("f-kit"), CampSettings()), "nothing plays")
        assertEquals(CampPhase.NONE, host.view.phase)
        host.player.now = playing
        assertTrue(host.camp.start(listOf("f-kit", "f-auk", "f-rook"), CampSettings(CampControl.EVERYONE, membersAdd = true, autoSend = false)))
        runCurrent()
        assertEquals(CampPhase.HOSTING, host.view.phase)
        assertFalse(host.view.ownQueue, "it writes through its Timeline from its start (tl2b)")
        assertEquals(22, host.view.campId!!.length)
        val invites = net.signals(CampSignalType.INVITE)
        assertEquals(listOf("kit", "auk"), invites.map { it.to })
        assertTrue(invites.all { it.wake })
        assertEquals(lantern, (invites.first().message as Message.CampSignal).song)
        assertEquals(SERVER, (invites.first().message as Message.CampSignal).startedAt)
        assertEquals(CampControl.EVERYONE, host.view.state!!.control)
        assertTrue(host.view.state!!.membersAdd)
        assertFalse(host.view.state!!.autoSend)
        assertTrue(host.link.holds.single().isActive, "the live link is held")
        // Each invited friend has the invite to join.
        assertEquals(CampPhase.INVITED, net["kit"].view.phase)
        assertEquals(CampInvite(host.view.campId!!, "f-wren", "wren", lantern, SERVER), net["kit"].view.invites.single())
        assertEquals(CampPhase.NONE, net["rook"].view.phase)
    }

    @Test
    fun `a founding host's states carry its Timeline from the start the songs of its queue with their ids and each member's own answer tl2b 5_1`() = runTest {
        val net = camped(listOf("kit"), CampSettings(CampControl.EVERYONE))
        val host = net["wren"]
        assertNotNull(host.camp.timeline, "its Timeline")
        assertEquals(lanternCopy, host.view.copies["h-lantern"], "it plays its own file of the song playing")
        net["kit"].camp.control(CampAction.NEXT)
        wait(1_000)
        val state = net.states("kit").last()
        assertNotNull(state.c, "the entry playing")
        assertNotNull(state.cn)
        assertNotNull(state.rev)
        assertEquals(listOf("h-ferry"), state.next.map { it.hash }, "the songs after it, with their ids")
        assertTrue(state.next.all { it.id != null })
        assertNotNull(state.k, "Kit's own answer")
        assertEquals("h-bell", state.hash, "the bell, for everyone")
    }

    @Test
    fun `a founding host plays and sends the file it queued of a song it has two encodes of the matcher only for songs with no file of their own tl2b 5_5`() = runTest {
        val bellQueued = SongRef("/storage/emulated/0/Music/Brass Bell.flac")
        val ferryCopy = SongRef("/storage/emulated/0/Music/Night Ferry.mp3")
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val net = Net(this, listOf("wren", "kit"))
        val host = net["wren"]
        host.player.now = playing.copy(queue = listOf(lantern to lanternCopy, bell to bellQueued, ferry to ferryCopy, tin to tinRoof))
        host.player.mine = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy, "h-ferry" to ferryCopy, "h-tin" to SongRef("/storage/emulated/0/Music/Tin Roof (demo).mp3"))
        host.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"))
        assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        assertTrue(net["kit"].camp.join(camp(net)))
        wait(3_000)
        assertEquals(bellQueued, host.view.copies["h-bell"], "the bell it queued")
        assertEquals(tinRoof, host.view.copies["h-tin"], "the tin it queued, once read")
        assertEquals(listOf(lanternCopy, bellQueued), net["wren"].files.sent.map { it.first }, "Kit lacks the lantern and the bell: the files queued go")
    }

    @Test
    fun `a founding host that ends its Camp plays on with the Camp's songs from the one playing and away on its own music keeps its music and the Camp's songs go to Recent tl2b 5_2 council 1 Grok P2 B`() = runTest {
        val net = camped(listOf("kit"))
        val host = net["wren"]
        host.camp.end()
        runCurrent()
        assertEquals(listOf(listOf(lanternCopy, bellCopy, SongRef("/storage/emulated/0/Music/Night Ferry.mp3"))), host.player.nexts)
        assertTrue(host.player.kept.isEmpty())
        val away = camped(listOf("kit"))
        val campId = camp(away)
        assertTrue(away["wren"].camp.stepOut(StepOut.OWN))
        away["wren"].camp.end()
        runCurrent()
        assertEquals(emptyList<List<SongRef>>(), away["wren"].player.nexts, "its own music as it is")
        assertEquals(listOf(campId to listOf(lanternCopy, bellCopy, SongRef("/storage/emulated/0/Music/Night Ferry.mp3"))), away["wren"].player.kept)
    }

    @Test
    fun `a founding host that ends its Camp while its tap's start is still to come plays on from that start's song never behind it tl2b council 1 Grok P2 A`() = runTest {
        val net = camped(listOf("kit"))
        val host = net["wren"]
        host.camp.control(CampAction.NEXT, null)
        runCurrent()
        assertNotNull(host.camp.timeline!!.let { it.pending ?: it.held }, "a start to come")
        host.camp.end()
        runCurrent()
        assertEquals(listOf(listOf(bellCopy, SongRef("/storage/emulated/0/Music/Night Ferry.mp3"))), host.player.nexts)
    }

    @Test
    fun `a founding host's music picked in the car or by voice plays now for everyone from its own file tl2b council 1 Grok P2 C`() = runTest {
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val net = camped(listOf("kit"))
        val host = net["wren"]
        host.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"))
        assertTrue(host.camp.playNow(listOf(tinRoof)))
        wait(2_000)
        assertEquals("h-tin", net.states("kit").last().hash)
        assertEquals(tinRoof, host.view.copies["h-tin"])
    }

    @Test
    fun `a founding host's car pick plays at once from its first song's read the songs after it follow as read and one whose first song cannot be read is not taken tl2b council 2 Opus P3-2`() = runTest {
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val copper = CardSong("Copper Moon", "Rook Ellery", null, 201_000)
        val net = camped(listOf("kit"))
        val host = net["wren"]
        host.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"), copperMoon.path to CampSong(copper, "h-copper"))
        host.player.songMs = mapOf(copperMoon.path to 5_000)
        assertFalse(host.camp.playNow(listOf(reedSong, tinRoof)))
        assertTrue(host.camp.timeline!!.entries.none { it.hash == "h-tin" })
        val at = currentTime
        assertTrue(host.camp.playNow(listOf(tinRoof, copperMoon)))
        assertTrue(currentTime - at < 1_000, "at once: ${currentTime - at}")
        wait(2_000)
        assertEquals("h-tin", net.states("kit").last().hash)
        wait(5_000)
        assertEquals("h-copper", net.states("kit").last().next.first().hash)
    }

    @Test
    fun `a founding host's car pick its Camp cannot take is not taken the Camp full or its first song's read stuck past HASH_STUCK_MS tl2b council 2 Grok review`() = runTest {
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val full = minutes(Timeline.CAMP_QUEUE_MAX)["wren"]
        full.player.songs += tinRoof.path to CampSong(tin, "h-tin")
        assertFalse(full.camp.playNow(listOf(tinRoof)))
        val stuck = camped(listOf("kit"))["wren"]
        stuck.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"))
        stuck.player.songMs = mapOf(tinRoof.path to Camp.HASH_STUCK_MS + 5_000)
        val at = currentTime
        assertFalse(stuck.camp.playNow(listOf(tinRoof)))
        assertEquals(Camp.HASH_STUCK_MS, currentTime - at)
    }

    @Test
    fun `a founding host's next car pick lets go of the songs still to follow the one before tl2b council 2 Grok review`() = runTest {
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val copper = CardSong("Copper Moon", "Rook Ellery", null, 201_000)
        val reed = CardSong("Reed", "Rook Ellery", null, 180_000)
        val net = camped(listOf("kit"))
        val host = net["wren"]
        host.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"), copperMoon.path to CampSong(copper, "h-copper"), reedSong.path to CampSong(reed, "h-reed"))
        host.player.songMs = mapOf(copperMoon.path to 5_000)
        assertTrue(host.camp.playNow(listOf(tinRoof, copperMoon)))
        wait(1_000)
        assertTrue(host.camp.playNow(listOf(reedSong)))
        wait(8_000)
        assertEquals("h-reed", net.states("kit").last().hash)
        assertTrue(host.camp.timeline!!.entries.none { it.hash == "h-copper" })
    }

    @Test
    fun `a founding host's next car pick lets go of the songs still to follow the one before as it starts while its own first song is read tl2b council 3 Grok P2`() = runTest {
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val copper = CardSong("Copper Moon", "Rook Ellery", null, 201_000)
        val reed = CardSong("Reed", "Rook Ellery", null, 180_000)
        val songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"), copperMoon.path to CampSong(copper, "h-copper"), reedSong.path to CampSong(reed, "h-reed"))
        // The earlier pick's next song read while the later pick's first is.
        val net = camped(listOf("kit"))
        val host = net["wren"]
        host.player.songs = songs
        host.player.songMs = mapOf(copperMoon.path to 2_000, reedSong.path to 5_000)
        assertTrue(host.camp.playNow(listOf(tinRoof, copperMoon)))
        wait(1_000)
        val later = async { host.camp.playNow(listOf(reedSong)) }
        wait(8_000)
        assertTrue(later.await())
        assertEquals("h-reed", net.states("kit").last().hash)
        assertTrue(host.camp.timeline!!.entries.none { it.hash == "h-copper" })
        // The earlier pick's first song read only after the later pick began: its songs after it never join.
        val slow = camped(listOf("kit"))
        val first = slow["wren"]
        first.player.songs = songs
        first.player.songMs = mapOf(tinRoof.path to 3_000, reedSong.path to 5_000)
        val earlier = async { first.camp.playNow(listOf(tinRoof, copperMoon)) }
        wait(1_000)
        val after = async { first.camp.playNow(listOf(reedSong)) }
        wait(8_000)
        assertTrue(earlier.await())
        assertTrue(after.await())
        assertEquals("h-reed", slow.states("kit").last().hash)
        assertTrue(first.camp.timeline!!.entries.none { it.hash == "h-copper" })
    }

    /** What happens while a car pick reads (camp-timeline/car-pick-design.md, E0-E7). */
    private enum class During { NOTHING, NEWER_PICK, END, END_AND_START, HAND_OVER, OWN, PAUSED, DETACHED }

    @Test
    fun `a founding host's car pick each of its states against each event during its reads is decided by its one token tl2b car-pick design`() = runTest {
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val copper = CardSong("Copper Moon", "Rook Ellery", null, 201_000)
        val reed = CardSong("Reed", "Rook Ellery", null, 180_000)
        // A pick that lost: to a newer pick, or this phone no longer writing this Camp, or the host on its own music.
        val lost = setOf(During.NEWER_PICK, During.END, During.END_AND_START, During.HAND_OVER, During.OWN)
        val wrong = mutableListOf<String>()
        for (row in listOf("read", "full", "null", "stuck", "tail")) for (event in During.entries) {
            val net = if (row == "full") minutes(Timeline.CAMP_QUEUE_MAX) else camped(listOf("kit"))
            val host = net["wren"]
            host.player.songs += mapOf(tinRoof.path to CampSong(tin, "h-tin"), copperMoon.path to CampSong(copper, "h-copper"), reedSong.path to CampSong(reed, "h-reed"))
            host.player.songMs = when (row) {
                "stuck" -> mapOf(tinRoof.path to Camp.HASH_STUCK_MS + 5_000)
                "tail" -> mapOf(copperMoon.path to 5_000)
                else -> mapOf(tinRoof.path to 5_000)
            }
            if (row == "null") host.player.songFails[tinRoof.path] = 1
            val pick = async { host.camp.playNow(if (row == "tail") listOf(tinRoof, copperMoon) else listOf(tinRoof)) }
            wait(1_000)
            when (event) {
                During.NOTHING -> Unit
                During.NEWER_PICK -> async { host.camp.playNow(listOf(reedSong)) }
                During.END -> host.camp.end()
                During.END_AND_START -> {
                    host.camp.end()
                    runCurrent()
                    assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
                }
                During.HAND_OVER -> assertTrue(host.camp.leave(handTo = "f-kit"))
                During.OWN -> assertTrue(host.camp.stepOut(StepOut.OWN))
                During.PAUSED -> assertTrue(host.camp.stepOut(StepOut.PAUSED))
                During.DETACHED -> host.camp.attach(null)
            }
            runCurrent()
            wait(Camp.HASH_STUCK_MS + 6_000)
            val answer = pick.await()
            val lines = listOf("wren", "kit").mapNotNull { net[it].camp.timeline }
            val named = lines.mapNotNull { line -> line.entries.firstOrNull { it.id == line.named?.entryId }?.hash }
            val inLine = { hash: String -> lines.any { line -> line.entries.any { it.hash == hash } } }
            val expected = when {
                row == "tail" -> if (event in lost) "NONE" else "ADD"
                event in lost -> "DROP"
                row == "read" -> "OK"
                else -> "HERE"
            }
            val right = when (expected) {
                "OK" -> answer && "h-tin" in named
                "HERE" -> !answer && !inLine("h-tin")
                "DROP" -> answer && !inLine("h-tin")
                "ADD" -> answer && inLine("h-copper")
                else -> answer && !inLine("h-copper")
            }
            if (!right) wrong += "$row x $event: $expected wanted, answer $answer, named $named, tin in ${inLine("h-tin")}, copper in ${inLine("h-copper")}"
        }
        // The event before the pick takes its token: after End no Camp takes it, after a new start the new one does, and
        // on its own music the host plays it here (as campIntents says).
        for (event in listOf(During.END, During.END_AND_START, During.OWN)) {
            val net = camped(listOf("kit"))
            val host = net["wren"]
            host.player.songs += tinRoof.path to CampSong(tin, "h-tin")
            when (event) {
                During.END -> host.camp.end()
                During.END_AND_START -> {
                    host.camp.end()
                    runCurrent()
                    assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
                }
                else -> assertTrue(host.camp.stepOut(StepOut.OWN))
            }
            runCurrent()
            val answer = host.camp.playNow(listOf(tinRoof))
            wait(2_000)
            val tinIn = host.camp.timeline?.entries?.any { it.hash == "h-tin" } == true
            if (answer != (event == During.END_AND_START) || tinIn != answer) wrong += "before x $event: answer $answer, tin in $tinIn"
        }
        // A host by take-over that hears its host played on goes back to listening: a pick still reading loses its token.
        val back = camped()
        val kit = back["kit"]
        back["wren"].link.online = false
        advanceTimeBy(Camp.HAND_OVER_MS + 2_000)
        runCurrent()
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        kit.player.songs += tinRoof.path to CampSong(tin, "h-tin")
        kit.player.songMs = mapOf(tinRoof.path to 5_000)
        val pick = async { kit.camp.playNow(listOf(tinRoof)) }
        wait(1_000)
        back["wren"].link.online = true
        back["wren"].camp.changed(player = false)
        advanceTimeBy(Camp.COALESCE_MS + 100)
        runCurrent()
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        wait(6_000)
        val answer = pick.await()
        if (!answer || back["wren"].camp.timeline!!.entries.any { it.hash == "h-tin" }) wrong += "read x YIELDED: DROP wanted, answer $answer"
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `a founding host's car pick whose first song is read after End and a new start leaves the new Camp as it is tl2b council 4 Grok P2`() = runTest {
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val net = camped(listOf("kit"))
        val host = net["wren"]
        host.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"))
        host.player.songMs = mapOf(tinRoof.path to 5_000)
        val pick = async { host.camp.playNow(listOf(tinRoof)) }
        wait(1_000)
        host.camp.end()
        runCurrent()
        assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        val again = host.view.campId
        wait(6_000)
        assertTrue(pick.await(), "the car leaves the player to the new Camp")
        assertEquals(again, host.view.campId)
        assertTrue(host.camp.timeline!!.entries.none { it.hash == "h-tin" })
    }

    @Test
    fun `a founding host's earlier car pick whose first song is read last does not play over the later one tl2b council 4 Grok P3 Opus P3-A`() = runTest {
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val copper = CardSong("Copper Moon", "Rook Ellery", null, 201_000)
        val reed = CardSong("Reed", "Rook Ellery", null, 180_000)
        val net = camped(listOf("kit"))
        val host = net["wren"]
        host.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"), copperMoon.path to CampSong(copper, "h-copper"), reedSong.path to CampSong(reed, "h-reed"))
        host.player.songMs = mapOf(tinRoof.path to 5_000, reedSong.path to 1_000)
        val earlier = async { host.camp.playNow(listOf(tinRoof)) }
        wait(1_000)
        val later = async { host.camp.playNow(listOf(reedSong, copperMoon)) }
        wait(8_000)
        assertTrue(later.await())
        assertTrue(earlier.await(), "the car leaves the player to the later pick")
        assertEquals("h-reed", net.states("kit").last().hash)
        assertEquals("h-copper", net.states("kit").last().next.first().hash)
        assertTrue(host.camp.timeline!!.entries.none { it.hash == "h-tin" })
    }

    @Test
    fun `a founding host's car pick reads each song after the first within HASH_STUCK_MS so a stuck one does not keep the rest out tl2b council 3 Grok P3 Opus P3-3`() = runTest {
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val copper = CardSong("Copper Moon", "Rook Ellery", null, 201_000)
        val reed = CardSong("Reed", "Rook Ellery", null, 180_000)
        val net = camped(listOf("kit"))
        val host = net["wren"]
        host.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"), copperMoon.path to CampSong(copper, "h-copper"), reedSong.path to CampSong(reed, "h-reed"))
        host.player.songMs = mapOf(copperMoon.path to 60 * 60_000L)
        assertTrue(host.camp.playNow(listOf(tinRoof, copperMoon, reedSong)))
        wait(Camp.HASH_STUCK_MS + 2_000)
        assertEquals("h-tin", net.states("kit").last().hash)
        assertEquals("h-reed", net.states("kit").last().next.first().hash)
        assertTrue(host.camp.timeline!!.entries.none { it.hash == "h-copper" })
    }

    @Test
    fun `a host playing a podcast with music after it starts its Camp at that music on its own and its podcast untouched tl2b council 1 Grok P2 D`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        val host = net["wren"]
        host.player.now = playing.copy(playing = false, away = true)
        assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        assertEquals(StepOut.OWN, host.view.away)
        assertTrue(host.player.controls.isEmpty(), "its podcast left as it is")
        assertTrue(net["kit"].camp.join(camp(net)))
        wait(2_000)
        assertEquals("h-lantern", net.states("kit").last().hash)
        assertTrue(net.states("kit").last().playing)
    }

    @Test
    fun `a member whose Camp stands past its last song longer than it stays awake for waits for its host and the host's next start clears it never on the host 14_6 tl3`() = runTest {
        val net = minutes(2)
        val host = net["wren"]
        val kit = net["kit"]
        wait(120_000 + 2_000)
        assertFalse(kit.view.waiting)
        wait(CampFollower.PAST_END_WAKE_MS)
        assertTrue(kit.view.waiting)
        // Wren's heartbeats send it again, pinned there: still waiting.
        wait(Camp.HEARTBEAT_MS)
        assertTrue(kit.view.waiting)
        assertFalse(host.view.waiting)
        host.player.songs = host.player.songs + (tinRoof.path to CampSong(CardSong("Tin Roof", "Rook Ellery", null, 199_000), "h-tin"))
        assertTrue(host.camp.add(listOf(tinRoof)))
        wait(2_000)
        assertEquals("h-tin", net.states("kit").last().hash)
        assertFalse(kit.view.waiting)
    }

    @Test
    fun `a founding host whose Camp ran out of songs sees so and an add clears it 5_7 tl3`() = runTest {
        val net = minutes(2)
        val host = net["wren"]
        wait(60_000)
        assertFalse(host.camp.ranOutAt())
        wait(60_000 + 2_000)
        assertTrue(host.camp.ranOutAt())
        host.player.songs = host.player.songs + (tinRoof.path to CampSong(CardSong("Tin Roof", "Rook Ellery", null, 199_000), "h-tin"))
        assertTrue(host.camp.add(listOf(tinRoof)))
        runCurrent()
        assertFalse(host.camp.ranOutAt())
        assertFalse(net["kit"].camp.ranOutAt())
    }

    @Test
    fun `a founding host's Camp queue and its run out follow the shared clock past a song's own end with no send between tl3`() = runTest {
        val net = minutes(2, lengthMs = 50_000)
        val host = net["wren"]
        wait(48_000)
        assertEquals(listOf("h-0", "h-1"), host.camp.queue().map { it.first.hash })
        val sends = net.states("kit").size
        wait(4_000)
        assertEquals(sends, net.states("kit").size, "no send since")
        assertEquals(listOf("h-1"), host.camp.queue().map { it.first.hash })
        assertFalse(host.camp.ranOutAt())
        wait(45_000)
        assertFalse(host.camp.ranOutAt())
        val ended = net.states("kit").size
        wait(4_000)
        assertEquals(ended, net.states("kit").size, "no send since")
        assertTrue(host.camp.ranOutAt())
    }

    @Test
    fun `a founding host's Take out on the row it saw playing after that song ended on its own is answered STALE and changes nothing tl3`() = runTest {
        val (host, playing) = ownEnd()
        assertTrue(host.camp.remove(1L, now = true))
        runCurrent()
        stale(host, playing)
    }

    @Test
    fun `a founding host's Take out on the row it saw next once that song came to play on its own is answered STALE and does not skip it tl3`() = runTest {
        val (host, playing) = ownEnd()
        assertTrue(host.camp.remove(2L, now = false))
        runCurrent()
        stale(host, playing)
    }

    @Test
    fun `a founding host's tap on the row it saw next once that song came to play on its own is answered STALE and one on a row still to come plays it tl3`() = runTest {
        val (host, playing) = ownEnd()
        assertTrue(host.camp.pick(2L))
        runCurrent()
        stale(host, playing)
        wait(1_000)
        assertTrue(host.camp.pick(3L))
        wait(2_000)
        assertEquals(3L, host.camp.timeline!!.rebased(host.camp.serverNow()!!).current?.entryId, "Song 2 plays")
    }

    @Test
    fun `a founding host's drag above the row it saw next once that song came to play on its own is answered STALE and changes nothing tl3`() = runTest {
        val (host, playing) = ownEnd()
        assertTrue(host.camp.move(3L, 2L))
        runCurrent()
        stale(host, playing)
    }

    /**
     * Wren's Camp of four 50-second songs (entries 1 to 4) whose first ended on its own, with no send since: its Camp queue
     * showed Song 0 playing, then 1, 2 and 3. Wren, and the place playing now (Song 1's).
     */
    private suspend fun TestScope.ownEnd(): Pair<Phone, Timeline.Place> {
        val net = minutes(4, lengthMs = 50_000)
        val host = net["wren"]
        wait(48_000)
        val sends = net.states("kit").size
        wait(4_000)
        assertEquals(sends, net.states("kit").size, "no send since")
        val playing = host.camp.timeline!!.rebased(host.camp.serverNow()!!).current!!
        assertEquals(2L, playing.entryId)
        return host to playing
    }

    /** [host]'s tap answered STALE: Song 1 plays on from the same start, its Camp queue as it was. */
    private fun stale(host: Phone, playing: Timeline.Place) {
        assertEquals(Timeline.Outcome.STALE, host.view.answer?.outcome)
        assertEquals(playing.start, host.camp.timeline!!.rebased(host.camp.serverNow()!!).current?.start, "Song 1 plays on")
        assertEquals(listOf("h-1", "h-2", "h-3"), host.camp.queue().map { it.first.hash })
    }

    @Test
    fun `a founding host's own Next on its Camp's last song is answered LAST once per tap 18_26 item 3 tl3`() = runTest {
        val net = minutes(1)
        val host = net["wren"]
        wait(2_000)
        host.camp.control(CampAction.NEXT)
        runCurrent()
        val first = host.view.answer
        assertEquals(Timeline.Outcome.LAST, first?.outcome)
        wait(Camp.HEARTBEAT_MS)
        assertEquals(first, host.view.answer)
        host.camp.control(CampAction.NEXT)
        runCurrent()
        assertEquals(Timeline.Outcome.LAST, host.view.answer?.outcome)
        assertTrue(host.view.answer!!.t > first!!.t)
    }

    /** Wren founding a Camp with Kit from a queue of [count] songs [lengthMs] long, its own files, the first 20 after the first read with it; [before] its start. */
    private suspend fun TestScope.minutes(count: Int, lengthMs: Long = 60_000, before: (Phone) -> Unit = {}): Net {
        val songs = List(count) { CardSong("Song $it", "Rook Ellery", null, lengthMs) }
        val net = Net(this, listOf("wren", "kit"))
        val host = net["wren"]
        host.player.now = CampNow(songs[0], "h-0", 0, true, (1 until count).take(Messages.CAMP_NEXT_MAX).map { CampSong(songs[it], "h-$it") }, queue = songs.zip(minuteRefs(count)))
        host.player.songs = minuteRefs(count).withIndex().associate { (at, ref) -> ref.path to CampSong(songs[at], "h-$at") }
        before(host)
        assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        assertTrue(net["kit"].camp.join(camp(net)))
        runCurrent()
        return net
    }

    private fun minuteRefs(count: Int) = List(count) { SongRef("/storage/emulated/0/Music/Song $it.mp3") }

    @Test
    fun `a founding host takes a next song out of its Camp queue gone from its sends the song playing on with no new start tl3`() = runTest {
        val net = camped(listOf("kit"))
        val host = net["wren"]
        wait(1_000)
        val before = net.states("kit").last()
        val ferry = before.next.first { it.hash == "h-ferry" }.id!!
        assertTrue(host.camp.remove(ferry, now = false))
        wait(1_000)
        val after = net.states("kit").last()
        assertEquals(listOf("h-bell"), after.next.map { it.hash })
        assertEquals(before.c, after.c, "the lantern plays on")
        assertNull(after.startMs, "no new start")
        assertTrue(after.rev!! > before.rev!!, "rev up: ${before.rev} to ${after.rev}")
        assertTrue(host.camp.queue().none { it.first.id == ferry })
    }

    @Test
    fun `a founding host that takes the song playing out of its Camp queue starts the song after it for everyone a move tl3`() = runTest {
        val net = camped(listOf("kit"))
        val host = net["wren"]
        wait(1_000)
        assertTrue(host.camp.remove(net.states("kit").last().c!!, now = true))
        wait(2_000)
        assertEquals("h-bell", net.states("kit").last().hash)
        assertTrue(host.camp.taps.last().move, "a move")
        assertEquals(listOf("h-bell", "h-ferry"), host.camp.queue().map { it.first.hash })
    }

    @Test
    fun `a founding host that takes out the song its tap waits for moves on to the song after it tl3 18_19 item 3`() = runTest {
        val net = minutes(40) { it.player.songMs = mapOf(minuteRefs(40)[30].path to 10_000, minuteRefs(40)[31].path to 10_000) }
        val host = net["wren"]
        wait(1_000)
        assertTrue(host.camp.pick(31L))
        runCurrent()
        assertEquals(31L, host.camp.timeline!!.held?.entryId)
        assertTrue(host.camp.remove(31L, now = true))
        runCurrent()
        assertEquals(32L, host.camp.timeline!!.held?.entryId, "the song after it, held till read")
        assertEquals(32L, host.camp.queue().first().first.id, "first in its queue")
    }

    @Test
    fun `a founding host moves a song of its Camp queue before another the new order in its sends the song playing on with no new start tl3`() = runTest {
        val net = camped(listOf("kit"))
        val host = net["wren"]
        wait(1_000)
        val before = net.states("kit").last()
        val (bell, ferry) = before.next.map { it.id!! }
        assertTrue(host.camp.move(ferry, bell))
        wait(1_000)
        val after = net.states("kit").last()
        assertEquals(listOf("h-ferry", "h-bell"), after.next.map { it.hash })
        assertEquals(before.c, after.c)
        assertNull(after.startMs, "no new start")
        assertEquals(listOf(ferry, bell), host.camp.queue().drop(1).map { it.first.id })
    }

    @Test
    fun `a founding host's Camp queue lists every song to come with its file and a tap on one past the sends' 20 not read yet holds it then plays it for everyone tl3`() = runTest {
        val net = minutes(40) { it.player.songMs = mapOf(minuteRefs(40)[30].path to 2_000) }
        val host = net["wren"]
        wait(1_000)
        assertEquals(minuteRefs(40), host.camp.queue().map { it.second }, "every song to come, with its file")
        assertTrue(net["kit"].camp.queue().isEmpty(), "none for a member")
        assertTrue(host.camp.pick(31L))
        runCurrent()
        assertEquals(31L, host.camp.timeline!!.held?.entryId, "held till read")
        assertEquals("h-0", net.states("kit").last().hash)
        wait(4_000)
        assertEquals("h-30", net.states("kit").last().hash, "then plays for everyone")
    }

    @Test
    fun `a member's and a host on its own queue's Camp queue edits change nothing and say so tl3`() = runTest {
        val net = camped(listOf("kit"))
        wait(1_000)
        val ferry = net.states("kit").last().next.last().id!!
        val kit = net["kit"].camp
        assertFalse(kit.pick(ferry))
        assertFalse(kit.remove(ferry, now = false))
        assertFalse(kit.move(ferry, null))
        val host = net["wren"]
        host.camp.putView(host.view.copy(ownQueue = true))
        assertFalse(host.camp.pick(ferry))
        assertFalse(host.camp.remove(ferry, now = false))
        assertFalse(host.camp.move(ferry, null))
    }

    @Test
    fun `a founding host's Camp of 30 songs with no tap and no length change plays on past its first 23 each song read before its time tl2b council 1 P1`() = runTest {
        val net = minutes(30)
        val host = net["wren"]
        val start = currentTime
        wait(26 * 60_000L + 30_000)
        assertEquals("h-26", campPlace(host.view.state!!, host.camp.serverNow()!!)?.hash)
        assertTrue(host.camp.timeline!!.entries.none { it.hash == null }, "no song unread")
        val late = host.player.songReads.filter { (at, path) -> at >= start + minuteRefs(30).indexOfFirst { it.path == path } * 60_000L }
        assertEquals(emptyList<Pair<Long, String>>(), late, "each read before its song")
    }

    @Test
    fun `a founding host's Camp with Autoplay gets its songs again each time fewer than three are left with no tap tl2b council 1 P1`() = runTest {
        val first = CardSong("Tin Roof", "Rook Ellery", null, 60_000)
        val second = CardSong("Copper Moon", "Rook Ellery", null, 60_000)
        val net = minutes(3) {
            it.player.autoplays = listOf(first to tinRoof)
            it.player.songs += mapOf(tinRoof.path to CampSong(first, "h-tin"), copperMoon.path to CampSong(second, "h-copper"))
        }
        val host = net["wren"]
        wait(2_000)
        host.player.autoplays = listOf(second to copperMoon)
        wait(80_000)
        assertEquals(2, host.player.autoplayed.size)
        assertEquals(listOf("h-2", "h-tin", "h-copper"), net.states("kit").last().next.map { it.hash })
    }

    @Test
    fun `a founding host that ends or hands over its Camp two songs in plays on from the live song and on the last one once the Camp ran out tl2b council 1 P1`() = runTest {
        val ended = minutes(5)
        wait(150_000)
        ended["wren"].camp.end()
        runCurrent()
        assertEquals(listOf(minuteRefs(5).drop(2)), ended["wren"].player.nexts)
        val handed = minutes(5)
        wait(150_000)
        assertTrue(handed["wren"].camp.leave(handTo = "f-kit"))
        runCurrent()
        assertEquals(listOf(minuteRefs(5).drop(2)), handed["wren"].player.nexts)
        val ranOut = minutes(5)
        wait(330_000)
        ranOut["wren"].camp.end()
        runCurrent()
        assertEquals(listOf(minuteRefs(5).takeLast(1)), ranOut["wren"].player.nexts, "at the last one, stopped")
    }

    @Test
    fun `a founding host paused away that ends its Camp is on the Camp's songs from the one it paused on not from the live one tl2b council 1 P2`() = runTest {
        // Songs 50 s long: the Pause comes after the first song's end and before the next heartbeat, so the last state sent names the song before.
        val net = minutes(6, lengthMs = 50_000)
        val host = net["wren"]
        wait(52_000)
        assertTrue(host.camp.stepOut(StepOut.PAUSED))
        wait(120_000)
        host.camp.end()
        runCurrent()
        assertEquals(listOf(minuteRefs(6).drop(1)), host.player.nexts)
    }

    @Test
    fun `a founding host that ends its Camp plays on with the songs it added its own files none dropped tl2b council 1 P3`() = runTest {
        val net = camped(listOf("kit"))
        val host = net["wren"]
        host.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"), copperMoon.path to CampSong(bell, "h-copper"), reedSong.path to CampSong(lantern, "h-reed"))
        assertTrue(host.camp.add(listOf(tinRoof, copperMoon, reedSong)))
        runCurrent()
        assertEquals(tinRoof, host.view.copies["h-tin"])
        host.camp.end()
        runCurrent()
        assertEquals(listOf(listOf(lanternCopy, tinRoof, copperMoon, reedSong, bellCopy, SongRef("/storage/emulated/0/Music/Night Ferry.mp3"))), host.player.nexts)
    }

    @Test
    fun `a host that ends its Camp plays on with every member's song added it has in its library not only the next one tl2b council 1 Grok review`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(membersAdd = true))
        val host = net["wren"]
        val tinMine = SongRef("/storage/emulated/0/Music/Mine/Tin Roof.mp3")
        val copperMine = SongRef("/storage/emulated/0/Music/Mine/Copper Moon.mp3")
        net["kit"].player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"), copperMoon.path to CampSong(bell, "h-copper"))
        host.player.mine += mapOf("h-tin" to tinMine, "h-copper" to copperMine)
        assertTrue(net["kit"].camp.add(listOf(tinRoof, copperMoon)))
        wait(2_000)
        host.camp.end()
        runCurrent()
        assertEquals(listOf(listOf(lanternCopy, tinMine, copperMine, bellCopy, SongRef("/storage/emulated/0/Music/Night Ferry.mp3"))), host.player.nexts)
        assertEquals(listOf(setOf(tinMine.path, copperMine.path)), host.player.theirs, "the ones Kit chose")
    }

    @Test
    fun `a member's song its host plays next is the host's choice too and its other songs are not`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(membersAdd = true))
        val host = net["wren"]
        net["kit"].player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"), copperMoon.path to CampSong(bell, "h-copper"))
        host.player.mine += mapOf("h-tin" to tinRoof, "h-copper" to copperMoon)
        host.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        assertTrue(net["kit"].camp.add(listOf(tinRoof, copperMoon)))
        wait(2_000)
        assertFalse(host.camp.chose(tinRoof.path))
        assertTrue(host.camp.add(listOf(tinRoof)))
        runCurrent()
        assertEquals(listOf(true, false), listOf(tinRoof, copperMoon).map { host.camp.chose(it.path) })
        host.camp.end()
        runCurrent()
        assertEquals(listOf(setOf(copperMoon.path)), host.player.theirs)
        assertEquals(listOf(true, false), listOf(tinRoof, copperMoon).map { host.camp.chose(it.path) }, "still known as its player lets go")
    }

    @Test
    fun `a song twice in a Camp is its host's choice where they chose it and not where they did not`() = runTest {
        for (theirs in listOf(1, 3)) {
            val net = Net(this, listOf("wren", "kit"))
            val host = net["wren"]
            val ferryCopy = SongRef("/storage/emulated/0/Music/Night Ferry.mp3")
            host.player.now = playing.copy(queue = listOf(lantern to lanternCopy, bell to bellCopy, ferry to ferryCopy, bell to bellCopy), theirs = setOf(theirs))
            assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
            runCurrent()
            assertEquals(theirs != 1, host.camp.chose(bellCopy.path), "to come")
            host.camp.control(CampAction.NEXT)
            wait(2_000)
            assertEquals("h-bell", host.view.state?.hash)
            assertEquals(theirs != 1, host.camp.chose(bellCopy.path), "playing")
            host.camp.control(CampAction.NEXT)
            wait(2_000)
            assertEquals("h-ferry", host.view.state?.hash)
            assertEquals(theirs != 3, host.camp.chose(bellCopy.path), "to come again")
            host.camp.end()
            runCurrent()
            assertEquals(if (theirs == 3) setOf(bellCopy.path) else emptySet(), host.player.theirs.last(), "left at the end")
        }
    }

    @Test
    fun `a friend that takes a Camp over chose what they add and not what was there`() = runTest {
        val net = camped(members = listOf("kit"))
        val kit = net["kit"]
        val copperMoon = SongRef("/storage/emulated/0/Music/Copper Moon.mp3")
        kit.player.mine = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy, "h-copper" to copperMoon)
        kit.player.songs = mapOf(copperMoon.path to CampSong(bell, "h-copper"))
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        assertTrue(kit.camp.add(listOf(copperMoon)))
        wait(2_000)
        assertEquals(listOf(false, true), listOf(bellCopy, copperMoon).map { kit.camp.chose(it.path) })
        kit.camp.end()
        runCurrent()
        assertEquals(setOf(lanternCopy.path, bellCopy.path), kit.player.theirs.last())
    }

    @Test
    fun `a host that hands its Camp over and hosts it again still knows the songs it did not choose`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        val host = net["wren"]
        val ferryCopy = SongRef("/storage/emulated/0/Music/Night Ferry.mp3")
        host.player.now = playing.copy(theirs = setOf(1))
        host.player.mine = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy, "h-ferry" to ferryCopy, "h-tin" to tinRoof)
        host.player.autoplays = listOf(CardSong("Tin Roof", "Rook Ellery", null, 199_000) to tinRoof)
        host.player.songs = mapOf(tinRoof.path to CampSong(host.player.autoplays.single().first, "h-tin"))
        assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        val id = camp(net)
        assertTrue(net["kit"].camp.join(id))
        wait(2_000)
        assertTrue(host.camp.leave(handTo = "f-kit"))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        assertTrue(host.camp.join(id))
        wait(2_000)
        assertTrue(net["kit"].camp.leave(handTo = "f-wren"))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, host.view.phase)
        host.camp.end()
        runCurrent()
        assertEquals(listOf(lanternCopy, bellCopy, ferryCopy, tinRoof), host.player.nexts.last())
        assertEquals(setOf(bellCopy.path, tinRoof.path), host.player.theirs.last())
    }

    @Test
    fun `a founding host's Camp with fewer than three songs to come gets Autoplay's songs at its end read and sent like any other tl2b 5_6`() = runTest {
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val net = Net(this, listOf("wren", "kit"))
        val host = net["wren"]
        host.player.now = playing
        host.player.mine = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy, "h-ferry" to SongRef("/storage/emulated/0/Music/Night Ferry.mp3"))
        host.player.autoplays = listOf(tin to tinRoof)
        host.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"))
        assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        assertTrue(net["kit"].camp.join(camp(net)))
        wait(2_000)
        assertEquals(listOf(lanternCopy, bellCopy, SongRef("/storage/emulated/0/Music/Night Ferry.mp3")), host.player.autoplayed.first(), "asked after the Camp's songs")
        assertEquals(listOf("h-bell", "h-ferry", "h-tin"), net.states("kit").last().next.map { it.hash })
    }

    @Test
    fun `a host on 4_4 invites and lets in only friends on 4_4 and tells one on 4_3 that asks to join anyway Not in ss1`() = runTest {
        val net = Net(this, listOf("wren", "kit", "juniper", "rook"), levels = mapOf("juniper" to Messages.LYRICS_LEVEL, "rook" to Messages.FILE_LEVEL))
        val host = net["wren"]
        host.player.now = playing
        assertTrue(host.camp.start(listOf("f-kit", "f-juniper", "f-rook"), CampSettings()))
        runCurrent()
        assertEquals(listOf("kit"), net.signals(CampSignalType.INVITE).map { it.to })
        assertFalse(host.camp.invite("f-juniper"), "Invite a friend (cj1) neither")
        // A join from a KJB before 4.4 all the same (an invite it kept, a face): 4.3 hears Not in at once, as a host's Not now,
        // and 4.2, which cannot open one, waits its join out; neither is in the Camp.
        listOf("juniper", "rook").forEach { name -> host.camp.received(host.state.friends.first { it.name == name }, Message.CampSignal("j-$name", 0, camp(net), CampSignalType.JOIN)) }
        advanceTimeBy(500)
        runCurrent()
        assertEquals(listOf("juniper"), net.signals(CampSignalType.NOT_IN).map { it.to })
        assertTrue(host.view.state!!.members.isEmpty())
        assertTrue(net.states("juniper").isEmpty() && net.states("rook").isEmpty())
        // Open to every friend: those on 4.4 only.
        host.camp.changeRules(CampSettings(join = CampJoin.FREE))
        runCurrent()
        assertEquals(listOf("kit"), net.signals(CampSignalType.INVITE).map { it.to })
        assertEquals(setOf("f-kit"), host.view.invitedFriends)
    }

    @Test
    fun `a member whose KJB reads as before 4_4 is out of the host's Camp with its next state and told it is over ss1`() = runTest {
        // An older KJB installed over 4.4 tells its level in a profile: it cannot stay in a Camp whose moves start at one time.
        val net = camped()
        net.relevel("auk", Messages.LYRICS_LEVEL)
        net["wren"].camp.changed(player = false)
        advanceTimeBy(500)
        runCurrent()
        assertEquals(listOf("kit"), net["wren"].view.state!!.members.map { it.name })
        assertEquals(CampPhase.ENDED, net["auk"].view.phase)
        assertEquals(CampPhase.LISTENING, net["kit"].view.phase)
    }

    @Test
    fun `a phone on 4_4 invited by a host before 4_4 keeps the invite to show but never joins it ss1`() = runTest {
        val net = Net(this, listOf("wren", "kit"), levels = mapOf("wren" to Messages.LYRICS_LEVEL))
        val kit = net["kit"]
        // The host's invite, as KJB 4.3 sends it.
        kit.camp.received(kit.state.friends.single(), Message.CampSignal("i1", 0, camp, CampSignalType.INVITE, song = lantern, startedAt = SERVER))
        runCurrent()
        val invite = kit.view.invites.single()
        assertEquals(CampPhase.INVITED, kit.view.phase)
        assertFalse(campJoins(invite, kit.state))
        assertFalse(kit.camp.join(camp))
        runCurrent()
        assertEquals(CampPhase.INVITED, kit.view.phase)
        assertTrue(net.signals(CampSignalType.JOIN).isEmpty())
        net.relevel("wren", Messages.CAMP_LEVEL)
        assertTrue(campJoins(invite, kit.state), "its host on 4.4")
        assertTrue(kit.camp.join(camp))
    }

    @Test
    fun `a member joins with a JOIN and 16 clock samples listens once the state and the clock are here and the host lists them`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        net["wren"].player.now = playing
        net["wren"].camp.start(listOf("f-kit"), CampSettings())
        runCurrent()
        val kit = net["kit"]
        assertTrue(kit.camp.join(camp(net)))
        runCurrent()
        assertEquals(CampPhase.JOINING, kit.view.phase)
        assertEquals(1, net.signals(CampSignalType.JOIN, to = "wren").size)
        // The host's state comes at once (within its 150 ms), the clock after its third sample, 500 ms on (cs1 item 8).
        advanceTimeBy(200)
        runCurrent()
        assertEquals(CampPhase.JOINING, kit.view.phase, "one sample does not settle the clock")
        advanceTimeBy(400)
        runCurrent()
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertEquals(listOf(CampMember("kit", CampMemberState.LISTENING, "s-kit", meets = true)), net["wren"].view.state!!.members)
        assertEquals(listOf(CampMember("kit", CampMemberState.LISTENING, "s-kit", meets = true)), kit.view.state!!.members)
        assertEquals("wren", kit.view.hostName)
        advanceTimeBy(2_000)
        // ck1: 16 in the first 2 s (8 before), each narrowing the clock.
        assertEquals(16, kit.link.clockReads)
        assertEquals(SERVER + currentTime, kit.camp.serverNow())
        // 3 more 30 s on.
        advanceTimeBy(30_000)
        runCurrent()
        advanceTimeBy(600)
        assertEquals(19, kit.link.clockReads)
        assertTrue(kit.link.holds.single().isActive)
    }

    @Test
    fun `a join that hears no state in 15 s goes back to the invite and says the host could not be reached`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        net["wren"].player.now = playing
        net["wren"].camp.start(listOf("f-kit"), CampSettings())
        runCurrent()
        net["wren"].link.online = false
        val kit = net["kit"]
        kit.camp.join(camp(net))
        advanceTimeBy(14_000)
        assertEquals(CampPhase.JOINING, kit.view.phase)
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(CampPhase.INVITED, kit.view.phase)
        assertEquals(listOf<CampSaid>(CampSaid.CouldNotReach("wren")), kit.said)
        assertTrue(kit.link.holds.single().isCancelled)
    }

    @Test
    fun `a join that hears no state lets go of its Camp's songs council r8f`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        net["wren"].player.now = playing
        net["wren"].camp.start(listOf("f-kit"), CampSettings())
        runCurrent()
        net["wren"].link.online = false
        val kit = net["kit"]
        kit.camp.join(camp(net))
        advanceTimeBy(16_000)
        runCurrent()
        assertEquals(CampPhase.INVITED, kit.view.phase)
        assertEquals(1, kit.files.ended)
    }

    @Test
    fun `a join turned away or ended before it is in lets go of its Camp's songs council r8f`() = runTest {
        val net = Net(this, listOf("wren", "kit", "rook"), v43 = setOf("wren", "kit", "rook"))
        val host = net["wren"]
        host.player.now = playing
        assertTrue(host.camp.start(emptyList(), CampSettings(join = CampJoin.ASK)))
        runCurrent()
        assertTrue(net["rook"].camp.join(camp(net)))
        assertTrue(net["kit"].camp.join(camp(net)))
        runCurrent()
        // Not now while Rook asks.
        host.camp.letIn("f-rook", false)
        runCurrent()
        assertEquals(CampPhase.INVITED, net["rook"].view.phase)
        assertEquals(1, net["rook"].files.ended)
        // The End while Kit still asks.
        assertEquals(CampPhase.JOINING, net["kit"].view.phase)
        host.camp.end()
        runCurrent()
        assertTrue(net["kit"].view.phase != CampPhase.JOINING)
        assertEquals(1, net["kit"].files.ended)
    }

    @Test
    fun `a state that got no answer goes again to that member alone the same state half a second on and once it goes no more rt1`() = runTest {
        // F1 (sim1): a state whose send never reached the server waited for the heartbeat, 15 s, so that member played the
        // old song, or a join answered by it gave up.
        val net = camped()
        val host = net["wren"]
        wait(1_000)
        val (kitBefore, aukBefore) = net.states("kit").size to net.states("auk").size
        host.link.failStates["f-kit"] = 1
        host.camp.control(CampAction.NEXT)
        wait(Camp.COALESCE_MS + 100)
        val sent = host.view.state!!
        assertEquals("h-bell", sent.hash)
        assertEquals(listOf(sent.seq), host.link.failed.map { it.second.seq })
        assertEquals(kitBefore, net.states("kit").size, "not yet again")
        assertEquals(aukBefore + 1, net.states("auk").size, "auk had it at once")
        wait(500)
        val again = net.states("kit").drop(kitBefore)
        assertEquals(1, again.size)
        assertEquals(sent.copy(id = "", at = 0), again.single().copy(id = "", at = 0), "the same state, its timeline's anchor and all")
        assertEquals("h-bell", net["kit"].view.state!!.hash)
        wait(5_000)
        assertEquals(kitBefore + 1, net.states("kit").size, "nothing more till the heartbeat")
        assertEquals(aukBefore + 1, net.states("auk").size)
        assertEquals(1, host.link.failed.size)
    }

    @Test
    fun `a host's move that got no answer goes again with its own start and send time so the member starts it at the same moment as everyone in2 rt1 with ss1`() = runTest {
        // rt1 sends again the state as it was made; ss1's start ("st") is in it, so the member that got it late still
        // starts the move at the host's start, never at the resend's time.
        val net = camped()
        val host = net["wren"]
        wait(1_000)
        val kitBefore = net.states("kit").size
        host.link.failStates["f-kit"] = 1
        host.camp.control(CampAction.NEXT)
        wait(Camp.COALESCE_MS + 100)
        val sent = host.link.failed.single().second
        val start = sent.startMs!!
        assertEquals("h-bell", sent.hash)
        assertEquals(start, net.states("auk").last().startMs, "auk has the start at once")
        assertEquals(kitBefore, net.states("kit").size, "kit not yet")
        wait(500)
        val again = net.states("kit").drop(kitBefore).single()
        assertEquals(sent.copy(id = "", at = 0), again.copy(id = "", at = 0), "the same state, its start and its send time")
        assertEquals(start, net["kit"].view.state!!.startMs)
        // A second after the start, kit's timeline is a second into the bell, as auk's is.
        assertEquals(1_000L, campPlace(net["kit"].view.state!!, start + 1_000)!!.positionMs)
        assertEquals(1_000L, campPlace(net["auk"].view.state!!, start + 1_000)!!.positionMs)
    }

    @Test
    fun `a state that keeps getting no answer goes again after 0_5 1 and 2 s then waits for the next and a newer state takes its place rt1`() = runTest {
        val net = camped(members = listOf("kit"))
        val host = net["wren"]
        wait(1_000)
        host.link.failStates["f-kit"] = 100
        host.player.now = playing.copy(positionMs = 100_000)
        host.camp.changed()
        wait(Camp.COALESCE_MS + 10)
        val first = host.view.state!!.seq
        val tries = mutableListOf<Int>()
        repeat(8) {
            wait(500)
            tries += host.link.failed.size
        }
        assertEquals(listOf(2, 2, 3, 3, 3, 3, 4, 4), tries, "tried at once, then after 0.5, 1 and 2 s")
        assertTrue(host.link.failed.all { it.second.seq == first }, "the same state each time")
        wait(8_000)
        assertEquals(4, host.link.failed.size, "none till the next state")
        // A newer state's send replaces a state waiting to go again: only the newest goes again, and once it goes, none.
        host.link.failed.clear()
        host.link.failStates["f-kit"] = 2
        host.player.now = playing.copy(positionMs = 120_000)
        host.camp.changed()
        wait(Camp.COALESCE_MS + 10)
        val older = host.view.state!!.seq
        wait(200)
        host.player.now = playing.copy(positionMs = 140_000)
        host.camp.changed()
        wait(Camp.COALESCE_MS + 10)
        val newer = host.view.state!!.seq
        val heard = net.states("kit").size
        wait(3_000)
        assertEquals(listOf(older, newer), host.link.failed.map { it.second.seq })
        assertEquals(listOf(newer), net.states("kit").drop(heard).map { it.seq }, "the newer one, once")
        assertEquals(newer, net["kit"].view.state!!.seq)
    }

    @Test
    fun `a newer state sent while an older one is on its way again goes after it so the member's mailbox keeps the newer rt1 Grok review`() = runTest {
        // The server keeps the last Camp state to arrive in a mailbox (huddle-server messages.ts), and a cancel does not
        // take back a send already made: an older state sent again must never land after a newer one.
        val net = camped(members = listOf("kit"))
        val host = net["wren"]
        wait(1_000)
        host.link.failStates["f-kit"] = 1
        host.player.now = playing.copy(positionMs = 100_000)
        host.camp.changed()
        wait(Camp.COALESCE_MS + 10)
        val older = host.view.state!!.seq
        // The older one goes again 0.5 s on, over a slow network: a second on its way.
        host.link.sentMs = 1_000
        wait(600)
        host.link.sentMs = 0
        host.player.now = playing.copy(positionMs = 140_000)
        host.camp.changed()
        wait(3_000)
        val newer = host.view.state!!.seq
        assertTrue(newer > older)
        assertEquals(newer, net.states("kit").last().seq, "the last to arrive is the newer")
        assertEquals(newer, net["kit"].view.state!!.seq)
    }

    @Test
    fun `a state waiting to go again goes to no member who left nor after the Camp ended rt1`() = runTest {
        val net = camped()
        val host = net["wren"]
        wait(1_000)
        host.link.failStates["f-kit"] = 100
        host.camp.changed()
        wait(Camp.COALESCE_MS + 10)
        assertEquals(1, host.link.failed.size)
        net["kit"].camp.leave()
        wait(5_000)
        assertEquals(1, host.link.failed.size, "kit left: no state again")
        host.link.failStates["f-auk"] = 100
        host.camp.end()
        runCurrent()
        val ended = host.link.failed.filter { it.first == "f-auk" }
        assertTrue(ended.single().second.ended)
        wait(5_000)
        assertEquals(ended, host.link.failed.filter { it.first == "f-auk" }, "ended: no state again")
    }

    @Test
    fun `the states sent again to one member stay well under the server's 1200 Camp states an hour into its mailbox rt1`() = runTest {
        // Every state to kit for an hour gets no answer (a phone whose sends never get there): heartbeats every 15 s, each
        // sent again at most 3 times, the ones sent again held to about 2 a minute.
        val net = camped(members = listOf("kit"))
        val host = net["wren"]
        net["kit"].link.online = false
        host.link.failStates["f-kit"] = Int.MAX_VALUE
        host.link.failed.clear()
        wait(3_600_000)
        val tried = host.link.failed.filter { it.first == "f-kit" }
        val states = tried.map { it.second.seq }.distinct().size
        assertTrue(states in 235..245, "heartbeats: $states")
        assertTrue(tried.size - states in 100..130, "sent again: ${tried.size - states}")
        assertTrue(tried.size <= 400, "into kit's mailbox: ${tried.size}")
    }

    @Test
    fun `a join that heard no state asks again at 5 and 10 s so a host back by then lets it in once and still gives up at 15 s rt1`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        val host = net["wren"]
        host.player.now = playing
        host.camp.start(listOf("f-kit"), CampSettings())
        runCurrent()
        val kit = net["kit"]
        // The host's phone is away as the JOIN goes: it never gets it.
        host.link.online = false
        kit.camp.join(camp(net))
        wait(4_000)
        assertEquals(1, net.signals(CampSignalType.JOIN, to = "wren").size)
        wait(2_000)
        assertEquals(2, net.signals(CampSignalType.JOIN, to = "wren").size, "asked again at 5 s")
        assertEquals(CampPhase.JOINING, kit.view.phase)
        host.link.online = true
        wait(5_000)
        assertEquals(3, net.signals(CampSignalType.JOIN, to = "wren").size, "asked again at 10 s")
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertEquals(listOf(CampMember("kit", CampMemberState.LISTENING, "s-kit", meets = true)), host.view.state!!.members)
        wait(10_000)
        assertEquals(3, net.signals(CampSignalType.JOIN, to = "wren").size, "no more once in")
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertTrue(kit.said.isEmpty())

        // A host never back: three JOINs, and the same 15 s wait as before.
        val away = Net(this, listOf("wren", "kit"))
        away["wren"].player.now = playing
        away["wren"].camp.start(listOf("f-kit"), CampSettings())
        runCurrent()
        away["wren"].link.online = false
        away["kit"].camp.join(camp(away))
        wait(14_000)
        assertEquals(CampPhase.JOINING, away["kit"].view.phase)
        wait(2_000)
        assertEquals(CampPhase.INVITED, away["kit"].view.phase)
        assertEquals(listOf<CampSaid>(CampSaid.CouldNotReach("wren")), away["kit"].said)
        assertEquals(3, away.signals(CampSignalType.JOIN, to = "wren").size)
    }

    @Test
    fun `asking to join an Ask to join Camp the join asks once and waits for the host's Let in rt1`() = runTest {
        // Asked again, the host's ask would run on past the joining phone's minute (its knock lasts from each JOIN).
        val net = Net(this, listOf("wren", "kit"), v43 = setOf("wren", "kit"))
        val host = net["wren"]
        host.player.now = playing
        assertTrue(host.camp.start(emptyList(), CampSettings(join = CampJoin.ASK)))
        runCurrent()
        assertTrue(net["kit"].camp.join(camp(net)))
        wait(30_000)
        assertEquals(CampPhase.JOINING, net["kit"].view.phase)
        assertEquals(1, net.signals(CampSignalType.JOIN, to = "wren").size)
    }

    @Test
    fun `stepping out rejoining and leaving each tell the host whose next state lists it at once`() = runTest {
        val net = camped()
        val kit = net["kit"]
        kit.camp.stepOut(StepOut.OWN)
        advanceTimeBy(200)
        assertEquals(CampPhase.STEPPED_OUT, kit.view.phase)
        assertEquals(StepOut.OWN, kit.view.away)
        assertEquals(CampMemberState.STEPPED_OUT, net.listed("kit").state)
        // Play after Listen on my own is the member's own music: no rejoin.
        kit.camp.played()
        assertEquals(CampPhase.STEPPED_OUT, kit.view.phase)
        kit.camp.rejoin()
        advanceTimeBy(200)
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertNull(kit.view.away)
        assertEquals(CampMemberState.LISTENING, net.listed("kit").state)
        // A member's Pause is their own, and Play rejoins.
        kit.camp.paused()
        advanceTimeBy(200)
        assertEquals(StepOut.PAUSED, kit.view.away)
        kit.camp.played()
        advanceTimeBy(200)
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        val told = net.sent.filter { it.from == "kit" }.mapNotNull { (it.message as? Message.CampSignal)?.type }.filter { it == CampSignalType.STEP_OUT || it == CampSignalType.REJOIN }
        assertEquals(listOf(CampSignalType.STEP_OUT, CampSignalType.REJOIN, CampSignalType.STEP_OUT, CampSignalType.REJOIN), told)
        kit.camp.leave()
        advanceTimeBy(200)
        assertEquals(CampPhase.LEFT, kit.view.phase)
        assertTrue(kit.link.holds.single().isCancelled)
        assertEquals(listOf("auk"), net["wren"].view.state!!.members.map { it.name })
    }

    @Test
    fun `the host's End ends the Camp for everyone invited and the song plays on`() = runTest {
        val net = camped(members = listOf("kit"))
        net["wren"].camp.invite("f-rook")
        runCurrent()
        assertEquals(CampPhase.INVITED, net["rook"].view.phase)
        net["wren"].camp.end()
        runCurrent()
        assertEquals(CampPhase.ENDED, net["wren"].view.phase)
        assertEquals(setOf("kit", "rook"), net.signals(CampSignalType.END).map { it.to }.toSet())
        assertTrue(net.states("kit").last().ended)
        assertEquals(CampPhase.ENDED, net["kit"].view.phase)
        assertEquals(CampPhase.NONE, net["rook"].view.phase)
        assertTrue(net["rook"].view.invites.isEmpty())
        assertTrue(net["wren"].link.holds.single().isCancelled)
        assertTrue(net["kit"].player.controls.isEmpty())
    }

    // A Camp with no one in it ends (cp1)

    /** Wren hosts a Camp for Kit, who has not joined, and pauses. */
    private suspend fun TestScope.alonePaused(): Net {
        val net = Net(this, listOf("wren", "kit"))
        val host = net["wren"]
        host.feedsLong()
        host.player.now = playing
        assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        pause(host)
        return net
    }

    /** Autoplay gives this phone one song four hours long: a Camp it hosts plays on past every wait here, never run out (5.6, 5.7). */
    private fun Phone.feedsLong() {
        val long = SongRef("/storage/emulated/0/Music/Long Night.mp3")
        val card = CardSong("Long Night", "Rook Ellery", null, 4 * 3_600_000)
        player.autoplays = listOf(card to long)
        player.songs += long.path to CampSong(card, "h-long")
    }

    /** The host's player pauses, as CampPart tells the Camp. */
    private suspend fun TestScope.pause(host: Phone) {
        host.player.now = playing.copy(playing = false)
        host.camp.paused()
        runCurrent()
    }

    /** The timers tick each second, so 15 minutes paused end the Camp within 2 s after them. */
    private fun TestScope.wait(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun `a Camp with no one else in it its host paused for 15 minutes ends as the host's End does and says why`() = runTest {
        val net = alonePaused()
        val host = net["wren"]
        wait(Camp.EMPTY_PAUSED_MS - 1_000)
        assertEquals(CampPhase.HOSTING, host.view.phase, "14:59 in, it still runs")
        assertTrue(host.said.isEmpty())
        wait(3_000)
        assertEquals(CampPhase.ENDED, host.view.phase)
        // The same End as the host's own: the invited friend's invite goes, the live link is let go, its files go.
        assertEquals(listOf("kit"), net.signals(CampSignalType.END).map { it.to })
        assertEquals(CampPhase.NONE, net["kit"].view.phase)
        assertTrue(net["kit"].view.invites.isEmpty())
        assertTrue(host.link.holds.single().isCancelled)
        assertEquals(1, host.files.ended)
        assertEquals(listOf<CampSaid>(CampSaid.EndedEmpty), host.said)
    }

    @Test
    fun `a host whose player stopped with no one in the Camp ends it after 15 minutes too`() = runTest {
        val net = Net(this, listOf("wren", "kit", "auk"))
        val wren = net["wren"]
        wren.player.now = playing
        assertTrue(wren.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        wren.camp.attach(null)
        wait(Camp.EMPTY_PAUSED_MS + 2_000)
        assertEquals(CampPhase.ENDED, wren.view.phase, "its player stopped")
    }

    @Test
    fun `a phone asleep through the 15 minutes ends the empty Camp at its first moment awake`() = runTest {
        val net = alonePaused()
        wait(60_000)
        // The phone sleeps 15 minutes: its monotonic clock and its timers stand, its clock since boot runs on.
        net.asleepMs = Camp.EMPTY_PAUSED_MS
        wait(1_000)
        assertEquals(CampPhase.ENDED, net["wren"].view.phase)
    }

    @Test
    fun `a host playing alone never ends its Camp`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        val host = net["wren"]
        host.feedsLong()
        host.player.now = playing
        assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
        wait(3 * 3_600_000L)
        assertEquals(CampPhase.HOSTING, host.view.phase)
        assertTrue(net.signals(CampSignalType.END).isEmpty())
    }

    @Test
    fun `a join resets the 15 minutes and they run from the start again once the member leaves`() = runTest {
        val net = alonePaused()
        val host = net["wren"]
        val kit = net["kit"]
        wait(14 * 60_000L)
        assertTrue(kit.camp.join(camp(net)))
        wait(30_000)
        assertEquals(1, host.view.state!!.members.size)
        // With Kit in, the Camp stays however long the host is paused.
        wait(Camp.EMPTY_PAUSED_MS)
        assertEquals(CampPhase.HOSTING, host.view.phase)
        kit.camp.leave()
        wait(Camp.EMPTY_PAUSED_MS - 1_000)
        assertEquals(CampPhase.HOSTING, host.view.phase, "a member leaving starts the 15 minutes")
        wait(3_000)
        assertEquals(CampPhase.ENDED, host.view.phase)
        assertEquals(listOf<CampSaid>(CampSaid.EndedEmpty), host.said)
    }

    @Test
    fun `the host's Play resets the 15 minutes`() = runTest {
        val net = alonePaused()
        val host = net["wren"]
        wait(14 * 60_000L)
        host.player.now = playing
        host.camp.played()
        wait(60_000)
        assertEquals(CampPhase.HOSTING, host.view.phase)
        pause(host)
        wait(Camp.EMPTY_PAUSED_MS - 1_000)
        assertEquals(CampPhase.HOSTING, host.view.phase)
        wait(3_000)
        assertEquals(CampPhase.ENDED, host.view.phase)
    }

    /** Kit, Wren's only member, hosts once Wren goes quiet: alone, on Wren's timeline, playing; [paused] Kit's own Pause first. */
    private suspend fun TestScope.handedOver(paused: Boolean, feedsLong: Boolean = false): Phone {
        val net = camped(members = listOf("kit"))
        val kit = net["kit"]
        if (feedsLong) kit.feedsLong()
        if (paused) kit.camp.paused()
        net["wren"].link.online = false
        wait(Camp.HAND_OVER_MS + 2_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        assertTrue(kit.view.follows)
        return kit
    }

    @Test
    fun `a member who paused and then hosts follows the playing timeline so its Camp alone does not end until it pauses again`() = runTest {
        // Its player follows the timeline from the hand-over, playing: its old Pause is over (Grok review, cp1). There is no
        // pause for everyone on its Timeline (18.14): its own Pause is what counts.
        val kit = handedOver(paused = true, feedsLong = true)
        wait(2 * Camp.EMPTY_PAUSED_MS)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        kit.camp.pauseForEveryone()
        wait(2 * Camp.EMPTY_PAUSED_MS)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        kit.camp.paused()
        wait(Camp.EMPTY_PAUSED_MS - 1_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        wait(3_000)
        assertEquals(CampPhase.ENDED, kit.view.phase)
        assertEquals(listOf<CampSaid>(CampSaid.HostingNow(null), CampSaid.EndedEmpty), kit.said)
    }

    @Test
    fun `a handed-over host who paused and taps Rejoin follows the playing timeline again so its empty Camp does not end`() = runTest {
        val kit = handedOver(paused = false, feedsLong = true)
        kit.camp.paused()
        runCurrent()
        assertEquals(StepOut.PAUSED, kit.view.away)
        // The Rejoin bar, not Play: CampPart's follower plays the timeline, with no Play of the user's.
        kit.camp.rejoin()
        wait(2 * Camp.EMPTY_PAUSED_MS)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
    }

    @Test
    fun `a handed-over host's songs added once its timeline ran out start a start's lead ahead its own player and its members at one time fx4`() = runTest {
        val kit = handedOver(paused = false)
        wait(700_000)
        assertNull(campPlace(kit.view.state!!, kit.camp.serverNow()!!), "the timeline ran out")
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        kit.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        val tap = kit.camp.serverNow()!!
        assertTrue(kit.camp.add(listOf(tinRoof)))
        val state = kit.view.state!!
        assertEquals("h-tin", state.hash)
        assertEquals(0L, state.positionMs)
        assertNotNull(state.startMs, "its own player follows a start ahead")
        assertTrue(state.startMs - tap >= Camp.COALESCE_MS, "at least the coalescing ahead: ${state.startMs - tap}")
        assertEquals(0L, campPlace(state, tap)?.positionMs, "its own player holds at the song's start till then")
    }

    @Test
    fun `a host's own Pause steps it out and songs added once the timeline ran out play for the Camp leaving it paused 18_14 item 1 cs1 item 12`() = runTest {
        val net = camped(members = listOf("kit"))
        val wren = net["wren"]
        pause(wren)
        assertEquals(StepOut.PAUSED, wren.view.away, "the host's own Pause")
        wait(700_000)
        assertNull(campPlace(wren.view.state!!, wren.camp.serverNow()!!), "the timeline ran out")
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        wren.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        assertTrue(wren.camp.add(listOf(tinRoof)))
        wait(1_000)
        assertEquals("h-tin", campPlace(wren.view.state!!, wren.camp.serverNow()!!)?.hash)
        assertEquals(StepOut.PAUSED, wren.view.away, "an add never pulls the host back")
        assertFalse(wren.view.follows)
        assertTrue(net.signals(CampSignalType.REJOIN).none { it.from == "wren" })
    }

    @Test
    fun `a Camp with no one else in it ends 15 minutes after its timeline ran out its host in it with no Pause 5_7 cs1 item 12`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        val host = net["wren"]
        // 6 s from the lantern's end, nothing after it.
        host.player.now = playing.copy(positionMs = 195_000, next = emptyList())
        assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        wait(6_000 + Camp.EMPTY_PAUSED_MS - 2_000)
        assertEquals(CampPhase.HOSTING, host.view.phase)
        assertNull(host.view.away)
        wait(4_000)
        assertEquals(CampPhase.ENDED, host.view.phase)
    }

    @Test
    fun `a founding host alone that goes to a book or a podcast ends its empty Camp 15 minutes on though it plays 18_14 item 2 5_7`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        val host = net["wren"]
        host.player.now = playing
        assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        assertTrue(host.camp.stepOut(StepOut.OWN))
        wait(Camp.EMPTY_PAUSED_MS - 2_000)
        assertEquals(CampPhase.HOSTING, host.view.phase)
        wait(4_000)
        assertEquals(CampPhase.ENDED, host.view.phase)
    }

    @Test
    fun `a handed-over host on its own music stays on it when songs are added once the timeline ran out cs1 item 12 Grok review`() = runTest {
        val kit = handedOver(paused = false)
        assertTrue(kit.camp.stepOut(StepOut.OWN))
        wait(700_000)
        assertNull(campPlace(kit.view.state!!, kit.camp.serverNow()!!), "the timeline ran out")
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        kit.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        assertTrue(kit.camp.add(listOf(tinRoof)))
        wait(1_000)
        assertEquals("h-tin", campPlace(kit.view.state!!, kit.camp.serverNow()!!)?.hash)
        assertEquals(StepOut.OWN, kit.view.away, "only Rejoin brings it back")
    }

    @Test
    fun `a handed-over host on its own music ends its empty Camp 15 minutes after it stepped out its music playing or not 18_14 item 2`() = runTest {
        val kit = handedOver(paused = false)
        assertTrue(kit.camp.stepOut(StepOut.OWN))
        wait(Camp.EMPTY_PAUSED_MS - 1_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase, "its own music plays")
        wait(3_000)
        assertEquals(CampPhase.ENDED, kit.view.phase)
    }

    @Test
    fun `the host sends its state every 15 s while live its own Pause too`() = runTest {
        val net = camped(members = listOf("kit"))
        val before = net.states("kit").size
        advanceTimeBy(15_500)
        assertEquals(before + 1, net.states("kit").size)
        pause(net["wren"])
        advanceTimeBy(15_500)
        assertEquals(before + 2, net.states("kit").size)
        assertTrue(net.states("kit").last().playing, "the Camp plays on (18.14)")
    }

    @Test
    fun `a member hearing nothing for 45 s shows waiting the Camp plays on and after 3 minutes it is over`() = runTest {
        val net = camped(members = listOf("kit", "auk"))
        net["wren"].link.online = false
        val auk = net["auk"]
        advanceTimeBy(46_000)
        assertTrue(auk.view.waiting)
        assertEquals(CampPhase.LISTENING, auk.view.phase)
        // Kit, the longest present, takes over at 60 s, but reaches no one.
        net["kit"].link.online = false
        advanceTimeBy(140_000)
        assertEquals(CampPhase.ENDED, auk.view.phase)
    }

    @Test
    fun `the host's Pause is its own the timeline runs on and its Play takes its player to the Camp's place`() = runTest {
        val net = camped(members = listOf("kit"))
        val host = net["wren"]
        host.camp.paused()
        host.player.now = playing.copy(playing = false)
        advanceTimeBy(15_500)
        assertEquals(StepOut.PAUSED, host.view.away)
        val beat = net.states("kit").last()
        assertTrue(beat.playing, "the Camp plays on")
        assertEquals(campPlace(beat, beat.serverMs)!!.positionMs, campPlace(net.states("kit").first(), beat.serverMs)!!.positionMs)
        // 160 s on, the bell plays 19 s in.
        advanceTimeBy(160_000 - currentTime)
        host.camp.played()
        runCurrent()
        assertNull(host.view.away)
        assertTrue(host.view.follows, "its player follows the timeline")
        val place = campPlace(host.view.state!!, host.camp.serverNow()!!)!!
        assertEquals("h-bell", place.hash)
        assertTrue(place.positionMs in 19_000..20_000)
    }

    @Test
    fun `a paused host's Next moves its Camp for everyone at once and the host stays silent till its Play 18_14 item 3`() = runTest {
        val net = camped(members = listOf("kit"))
        val host = net["wren"]
        host.camp.paused()
        host.player.now = playing.copy(playing = false)
        advanceTimeBy(2_000)
        host.camp.control(CampAction.NEXT)
        advanceTimeBy(200)
        val moved = net.states("kit").last()
        assertEquals("h-bell", moved.hash, "every phone on the bell")
        assertTrue(moved.playing, "the Camp plays on")
        assertEquals(StepOut.PAUSED, host.view.away)
        assertFalse(host.view.follows, "its player stays out")
        assertTrue(host.player.controls.none { it.first == CampAction.PLAY }, "no Play on its player")
    }

    @Test
    fun `under Everyone controls a member's skip moves the host's Camp and under Only I control it does not`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
        net["kit"].camp.control(CampAction.NEXT)
        advanceTimeBy(200)
        assertEquals("h-bell", net["wren"].view.state!!.hash)
        val only = camped(members = listOf("kit"))
        only["kit"].camp.control(CampAction.NEXT)
        advanceTimeBy(200)
        assertEquals("h-lantern", only["wren"].view.state!!.hash)
    }

    @Test
    fun `Ask to skip shows the host who asks for 10 s and Skip moves the Camp on`() = runTest {
        val net = camped(members = listOf("kit"))
        val seen = net["kit"].view.state!!.seq
        net["kit"].camp.askSkip()
        runCurrent()
        val ask = net.signals(CampSignalType.ASK_SKIP).single().message as Message.CampSignal
        assertEquals(seen, ask.seq)
        assertEquals(CampAsk("f-kit", "kit", ask.seq!!, CampSong(lantern, "h-lantern")), net["wren"].view.asking)
        assertEquals(listOf<CampSaid>(CampSaid.AsksToSkip("kit")), net["wren"].said)
        advanceTimeBy(10_500)
        assertNull(net["wren"].view.asking)
        net["kit"].camp.askSkip()
        runCurrent()
        net["wren"].camp.answerSkip(true)
        assertEquals("h-bell", net["wren"].view.state!!.hash)
        assertNull(net["wren"].view.asking)
    }

    @Test
    fun `Add to Camp puts a member's song after earlier additions when the host has it else the host asks for its file`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(membersAdd = true))
        val kit = net["kit"]
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        val copper = SongRef("/storage/emulated/0/Music/Copper Moon.mp3")
        kit.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"), copper.path to CampSong(bell, "h-copper"))
        net["wren"].player.mine = mapOf("h-tin" to SongRef("/storage/emulated/0/Music/Mine/Tin Roof.mp3"))
        assertTrue(kit.camp.add(listOf(tinRoof)))
        runCurrent()
        assertEquals(listOf("h-tin", "h-bell", "h-ferry"), net["wren"].view.state!!.next.map { it.hash })
        assertEquals(listOf<CampSaid>(CampSaid.Added("kit", ferry)), net["wren"].said)
        // One the host lacks: it asks Kit for the file, which goes with the Camp's id.
        assertTrue(kit.camp.add(listOf(copper)))
        runCurrent()
        assertEquals("h-copper", (net.signals(CampSignalType.NEED, to = "kit").single().message as Message.CampSignal).hash)
        assertEquals(Triple(copper, listOf("f-wren"), camp(net)), kit.files.sent.single())
        // Members add nothing when the host does not let them.
        val closed = camped(members = listOf("kit"))
        closed["kit"].player.songs = kit.player.songs
        assertFalse(closed["kit"].camp.add(listOf(tinRoof)))
    }

    @Test
    fun `the host adds up to 10 songs at once in the order chosen in one step and one state its timeline too ma1`() = runTest {
        val net = camped(members = listOf("kit"))
        val host = net["wren"]
        val songs = List(12) { SongRef("/storage/emulated/0/Music/Song $it.mp3") }
        host.player.songs = songs.withIndex().associate { (at, song) -> song.path to CampSong(bell, "h-$at") }
        advanceTimeBy(1_000)
        val before = net.states("kit").size
        assertTrue(host.camp.add(songs))
        advanceTimeBy(1_000)
        assertEquals(List(Messages.CAMP_ADD_MAX) { "h-$it" } + listOf("h-bell", "h-ferry"), net.states("kit").last().next.map { it.hash })
        assertEquals(before + 1, net.states("kit").size)
        // A host on a handed-over timeline: after its earlier additions, in their order, in one change; one it cannot read is left out.
        val handed = camped()
        handed["wren"].camp.leave(handTo = "f-kit")
        advanceTimeBy(200)
        val kit = handed["kit"]
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        val copper = SongRef("/storage/emulated/0/Music/Copper Moon.mp3")
        val reed = SongRef("/storage/emulated/0/Music/Reed Song.mp3")
        kit.player.songs = mapOf(tinRoof.path to CampSong(lantern, "h-tin"), copper.path to CampSong(bell, "h-copper"), reed.path to CampSong(ferry, "h-reed"))
        assertTrue(kit.camp.add(listOf(tinRoof)))
        advanceTimeBy(1_000)
        val sent = handed.states("auk").size
        assertTrue(kit.camp.add(listOf(copper, SongRef("/storage/emulated/0/Music/Unread.mp3"), reed)))
        advanceTimeBy(1_000)
        assertEquals(listOf("h-tin", "h-copper", "h-reed", "h-bell", "h-ferry"), handed.states("auk").last().next.map { it.hash })
        assertEquals(listOf("s-kit", "s-kit", "s-kit"), handed.states("auk").last().next.take(3).map { it.by })
        assertEquals(sent + 1, handed.states("auk").size)
    }

    @Test
    fun `a member's songs go in one ADD to a host on 4_3 which puts them in in their order one it lacks holding back those after it ma1`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(membersAdd = true), v43 = setOf("wren", "kit"))
        val host = net["wren"]
        val kit = net["kit"]
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        val copper = SongRef("/storage/emulated/0/Music/Copper Moon.mp3")
        val reed = SongRef("/storage/emulated/0/Music/Reed Song.mp3")
        val gale = SongRef("/storage/emulated/0/Music/Gale.mp3")
        val moss = SongRef("/storage/emulated/0/Music/Moss Hollow.mp3")
        kit.player.songs = mapOf(
            tinRoof.path to CampSong(ferry, "h-tin"),
            copper.path to CampSong(bell, "h-copper", favourite = true),
            reed.path to CampSong(lantern, "h-reed"),
            gale.path to CampSong(bell, "h-gale"),
            moss.path to CampSong(ferry, "h-moss"),
        )
        host.player.mine = host.player.mine + mapOf("h-tin" to SongRef("/storage/emulated/0/Music/Mine/Tin Roof.mp3"), "h-reed" to SongRef("/storage/emulated/0/Music/Mine/Reed Song.mp3"), "h-moss" to SongRef("/storage/emulated/0/Music/Mine/Moss Hollow.mp3"))
        assertTrue(kit.camp.add(listOf(tinRoof, copper, reed)))
        runCurrent()
        val add = net.signals(CampSignalType.ADD, to = "wren").single().message as Message.CampSignal
        assertEquals(listOf(CampSong(ferry, "h-tin"), CampSong(bell, "h-copper", favourite = true), CampSong(lantern, "h-reed")), add.songs)
        // Tin Roof goes in at once; Copper Moon is asked of Kit, and Reed Song waits behind it.
        assertEquals(listOf("h-tin", "h-bell", "h-ferry"), host.view.state!!.next.map { it.hash })
        assertEquals(listOf("h-copper"), net.signals(CampSignalType.NEED, to = "kit").map { (it.message as Message.CampSignal).hash })
        assertEquals(Triple(copper, listOf("f-wren"), camp(net)), kit.files.sent.single())
        host.files.here["h-copper"] = SongRef("/storage/emulated/0/Music/Camp/Copper Moon.mp3")
        advanceTimeBy(2_000)
        val next = host.view.state!!.next.map { it.copy(id = null) }
        assertEquals(listOf("h-tin", "h-copper", "h-reed", "h-bell", "h-ferry"), next.map { it.hash })
        assertEquals(listOf<CampSaid>(CampSaid.Added("kit", ferry), CampSaid.Added("kit", bell, more = 1)), host.said)
        assertEquals(listOf(CampSong(bell, "h-copper", "s-kit", true), CampSong(lantern, "h-reed", "s-kit")), next.subList(1, 3))
        // A file that never comes holds the songs after it back for a while only.
        assertTrue(kit.camp.add(listOf(gale, moss)))
        advanceTimeBy(Camp.ADD_ORDER_MS - 2_000)
        assertFalse("h-moss" in host.view.state!!.next.map { it.hash })
        advanceTimeBy(3_000)
        assertTrue("h-moss" in host.view.state!!.next.map { it.hash })
    }

    @Test
    fun `the same song added again while it is on its way still holds back the songs after it and two members' songs keep the order they came in ma1 Grok review`() = runTest {
        val net = camped(members = listOf("kit", "juniper"), settings = CampSettings(membersAdd = true), v43 = setOf("wren", "kit", "juniper"))
        val host = net["wren"]
        val kit = net["kit"]
        val gale = SongRef("/storage/emulated/0/Music/Gale.mp3")
        val moss = SongRef("/storage/emulated/0/Music/Moss Hollow.mp3")
        val reed = SongRef("/storage/emulated/0/Music/Reed Song.mp3")
        val tide = SongRef("/storage/emulated/0/Music/Tide Glass.mp3")
        kit.player.songs = mapOf(gale.path to CampSong(bell, "h-gale"), moss.path to CampSong(ferry, "h-moss"), reed.path to CampSong(lantern, "h-reed"))
        net["juniper"].player.songs = mapOf(tide.path to CampSong(ferry, "h-tide"))
        host.player.mine = host.player.mine + ("h-moss" to SongRef("/storage/emulated/0/Music/Mine/Moss Hollow.mp3"))
        assertTrue(kit.camp.add(listOf(gale, moss)))
        runCurrent()
        // Gale again, still on its way: Moss Hollow still waits for the first.
        assertTrue(kit.camp.add(listOf(gale)))
        runCurrent()
        advanceTimeBy(2_000)
        assertEquals(listOf("h-bell", "h-ferry"), host.view.state!!.next.map { it.hash })
        host.files.here["h-gale"] = SongRef("/storage/emulated/0/Music/Camp/Gale.mp3")
        advanceTimeBy(2_000)
        assertEquals(listOf("h-gale", "h-moss", "h-gale", "h-bell", "h-ferry"), host.view.state!!.next.map { it.hash })
        // Kit's Reed Song, then Juniper's Tide Glass, both on their way, come in together: in the order they were added.
        assertTrue(kit.camp.add(listOf(reed)))
        runCurrent()
        assertTrue(net["juniper"].camp.add(listOf(tide)))
        runCurrent()
        host.files.here["h-reed"] = SongRef("/storage/emulated/0/Music/Camp/Reed Song.mp3")
        host.files.here["h-tide"] = SongRef("/storage/emulated/0/Music/Camp/Tide Glass.mp3")
        advanceTimeBy(2_000)
        assertEquals(listOf("h-gale", "h-moss", "h-gale", "h-reed", "h-tide", "h-bell", "h-ferry"), host.view.state!!.next.map { it.hash })
    }

    @Test
    fun `songs a member added still waiting on the host as it hands over go to the new host in the order picked and none placed goes twice cf2`() = runTest {
        val net = camped(settings = CampSettings(membersAdd = true), v43 = setOf("wren", "kit", "auk"))
        val auk = net["auk"]
        val gale = SongRef("/storage/emulated/0/Music/Gale.mp3")
        val moss = SongRef("/storage/emulated/0/Music/Moss Hollow.mp3")
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        auk.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"), gale.path to CampSong(bell, "h-gale"), moss.path to CampSong(lantern, "h-moss"))
        net["wren"].player.mine = net["wren"].player.mine + mapOf("h-tin" to SongRef("/storage/emulated/0/Music/Mine/Tin Roof.mp3"), "h-moss" to SongRef("/storage/emulated/0/Music/Mine/Moss Hollow.mp3"))
        // Tin Roof, which Wren has, goes in at once.
        assertTrue(auk.camp.add(listOf(tinRoof)))
        advanceTimeBy(1_000)
        assertEquals(listOf("h-tin", "h-bell", "h-ferry"), net.states("auk").last().next.map { it.hash })
        // Gale's file is on its way to Wren, Moss Hollow waits behind it, as Wren hands the Camp to Kit.
        assertTrue(auk.camp.add(listOf(gale, moss)))
        advanceTimeBy(1_000)
        assertEquals(listOf("h-tin", "h-bell", "h-ferry"), net.states("auk").last().next.map { it.hash })
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        advanceTimeBy(2_000)
        val kit = net["kit"]
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        assertEquals(listOf(listOf("h-gale", "h-moss")), net.signals(CampSignalType.ADD, to = "kit").map { (it.message as Message.CampSignal).songs.map { song -> song.hash } })
        // Kit has neither: it asks Auk for both, and they go in as picked once both are here.
        assertEquals(listOf("h-gale", "h-moss"), net.signals(CampSignalType.NEED, to = "auk").filter { it.from == "kit" }.map { (it.message as Message.CampSignal).hash })
        kit.files.here["h-moss"] = SongRef("/storage/emulated/0/Music/Camp/Moss Hollow.mp3")
        advanceTimeBy(2_000)
        assertEquals(listOf("h-tin", "h-bell", "h-ferry"), net.states("auk").last().next.map { it.hash })
        kit.files.here["h-gale"] = SongRef("/storage/emulated/0/Music/Camp/Gale.mp3")
        advanceTimeBy(2_000)
        // After Tin Roof, the addition Wren had already put in (Grok review, cf2).
        val next = net.states("auk").last().next
        assertEquals(listOf("h-tin", "h-gale", "h-moss", "h-bell", "h-ferry"), next.map { it.hash })
        assertEquals(listOf("s-auk", "s-auk", "s-auk"), next.take(3).map { it.by })
        assertTrue(CampSaid.Added("auk", bell, more = 1) in kit.said)
        // Placed: Auk, hosting next, puts none of them in again.
        assertTrue(kit.camp.leave(handTo = "f-auk"))
        advanceTimeBy(2_000)
        assertEquals(CampPhase.HOSTING, auk.view.phase)
        assertEquals(listOf("h-tin", "h-gale", "h-moss", "h-bell", "h-ferry"), auk.view.state!!.next.map { it.hash })
    }

    @Test
    fun `songs a member added still waiting as the Camp is handed to that member go on its own timeline in the order picked cf2`() = runTest {
        val net = camped(settings = CampSettings(membersAdd = true), v43 = setOf("wren", "kit", "auk"))
        val kit = net["kit"]
        val gale = SongRef("/storage/emulated/0/Music/Gale.mp3")
        val moss = SongRef("/storage/emulated/0/Music/Moss Hollow.mp3")
        kit.player.songs = mapOf(gale.path to CampSong(bell, "h-gale"), moss.path to CampSong(lantern, "h-moss"))
        net["wren"].player.mine = net["wren"].player.mine + ("h-moss" to SongRef("/storage/emulated/0/Music/Mine/Moss Hollow.mp3"))
        assertTrue(kit.camp.add(listOf(gale, moss)))
        advanceTimeBy(1_000)
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        advanceTimeBy(2_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        val next = net.states("auk").last().next
        assertEquals(listOf("h-gale", "h-moss", "h-bell", "h-ferry"), next.map { it.hash })
        assertEquals(listOf("s-kit", "s-kit"), next.take(2).map { it.by })
    }

    @Test
    fun `a host on a handed-over timeline puts members' songs in while its player is gone ma1 Grok review 2`() = runTest {
        val net = camped(settings = CampSettings(membersAdd = true), v43 = setOf("wren", "kit", "auk"))
        net["wren"].camp.leave(handTo = "f-kit")
        advanceTimeBy(200)
        val kit = net["kit"]
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        kit.camp.attach(null)
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        net["auk"].player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        kit.files.here["h-tin"] = SongRef("/storage/emulated/0/Music/Camp/Tin Roof.mp3")
        assertTrue(net["auk"].camp.add(listOf(tinRoof)))
        advanceTimeBy(2_000)
        assertEquals("h-tin", net.states("auk").last().next.first().hash)
    }

    @Test
    fun `toward a host on 4_2 a member adds one song at a time as before ma1`() = runTest {
        // Its host's KJB read as 4.2 once in the Camp: a 4.4 phone joins no host before 4.4 (ss1).
        val net = camped(members = listOf("kit"), settings = CampSettings(membersAdd = true))
        net.relevel("wren", Messages.FILE_LEVEL)
        val kit = net["kit"]
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        val copper = SongRef("/storage/emulated/0/Music/Copper Moon.mp3")
        kit.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"), copper.path to CampSong(bell, "h-copper"))
        assertFalse(campAddsMany(kit.view, kit.state))
        assertTrue(campAddsMany(net["wren"].view, net["wren"].state))
        assertFalse(kit.camp.add(listOf(tinRoof, copper)))
        runCurrent()
        assertTrue(net.signals(CampSignalType.ADD).isEmpty())
        assertTrue(kit.camp.add(listOf(tinRoof)))
        runCurrent()
        val add = net.signals(CampSignalType.ADD, to = "wren").single().message as Message.CampSignal
        assertEquals(Triple(ferry, "h-tin", emptyList<CampSong>()), Triple(add.song, add.hash, add.songs))
        val newer = camped(members = listOf("kit"), v43 = setOf("wren"))
        assertTrue(campAddsMany(newer["kit"].view, newer["kit"].state))
    }

    @Test
    fun `the host takes the first 10 of a longer list all or none as its rules say each its sender's and a member sends 10 at most ma1`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(membersAdd = true), v43 = setOf("wren", "kit"))
        val host = net["wren"]
        val songs = List(12) { CampSong(ferry.copy(title = "Song $it"), "h-$it", by = "s-wren") }
        host.player.mine = host.player.mine + songs.associate { it.hash to SongRef("/storage/emulated/0/Music/Mine/Song ${it.hash}.mp3") }
        val kitFriend = host.state.friends.first { it.id == "f-kit" }
        host.camp.received(kitFriend, Message.CampSignal("m-add", 1, camp(net), CampSignalType.ADD, songs = songs))
        runCurrent()
        assertEquals(songs.take(10).map { it.copy(by = "s-kit") }, host.view.state!!.next.take(10).map { it.copy(id = null) })
        assertEquals(listOf("h-bell", "h-ferry"), host.view.state!!.next.drop(10).map { it.hash })
        // A Camp whose members do not add: none of them goes in, and none is asked for.
        val closed = camped(members = listOf("kit"), v43 = setOf("wren", "kit"))
        closed["wren"].camp.received(closed["wren"].state.friends.first { it.id == "f-kit" }, Message.CampSignal("m-add", 1, camp(closed), CampSignalType.ADD, songs = songs))
        runCurrent()
        advanceTimeBy(2_000)
        assertEquals(listOf("h-bell", "h-ferry"), closed["wren"].view.state!!.next.map { it.hash })
        assertTrue(closed.signals(CampSignalType.NEED, to = "kit").isEmpty())
        // A member's own add of 12 sends the first 10.
        val kit = net["kit"]
        val refs = List(12) { SongRef("/storage/emulated/0/Music/Kit $it.mp3") }
        kit.player.songs = refs.withIndex().associate { (i, ref) -> ref.path to CampSong(bell.copy(title = "Kit $i"), "h-kit-$i") }
        assertTrue(kit.camp.add(refs))
        runCurrent()
        assertEquals((0 until 10).map { "h-kit-$it" }, (net.signals(CampSignalType.ADD, to = "wren").single().message as Message.CampSignal).songs.map { it.hash })
    }

    @Test
    fun `a member whose library is not read yet looks for the Camp's song again once it is never asking the host for a song it has`() = runTest {
        // cs1 item 7 (Codex #3): a library not read yet answered "none here", and the hash was never looked for again.
        val net = Net(this, listOf("wren", "kit"))
        val kit = net["kit"]
        net["wren"].player.now = playing
        net["wren"].player.mine = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        kit.player.mine = mapOf("h-lantern" to lanternCopy)
        kit.player.libraryRead = false
        assertTrue(net["wren"].camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        assertTrue(kit.camp.join(camp(net)))
        advanceTimeBy(2_000)
        runCurrent()
        assertFalse("h-lantern" in kit.view.lookedUp, "still to look for, not missing")
        kit.player.libraryRead = true
        advanceTimeBy(1_100)
        runCurrent()
        assertEquals(lanternCopy, kit.view.copies["h-lantern"])
        assertTrue("h-lantern" in kit.view.lookedUp)
        assertTrue("h-bell" in kit.view.lookedUp, "the bell, next, looked for too")
        assertTrue(net.signals(CampSignalType.NEED, to = "wren").none { (it.message as Message.CampSignal).hash == "h-lantern" }, "never asked for a song it has")
    }

    @Test
    fun `a host whose library is not read yet holds a member's songs till it is never asking for a song it has cs2 item 2`() = runTest {
        // Council round 2: a library not read yet answered "none here", so the host asked the member for a song it had.
        val net = camped(members = listOf("kit"), settings = CampSettings(membersAdd = true), v43 = setOf("wren", "kit"))
        val host = net["wren"]
        val kit = net["kit"]
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        val copper = SongRef("/storage/emulated/0/Music/Copper Moon.mp3")
        kit.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"), copper.path to CampSong(bell, "h-copper"))
        host.player.mine = host.player.mine + ("h-tin" to SongRef("/storage/emulated/0/Music/Mine/Tin Roof.mp3"))
        host.player.libraryRead = false
        assertTrue(kit.camp.add(listOf(tinRoof, copper)))
        wait(3_000)
        assertEquals(emptyList<String>(), net.signals(CampSignalType.NEED, to = "kit").map { (it.message as Message.CampSignal).hash }, "nothing asked of the member yet")
        assertEquals(listOf("h-bell", "h-ferry"), host.view.state!!.next.map { it.hash }, "nothing in yet")
        // Read: the song it has goes in, and only the one it lacks is asked for.
        host.player.libraryRead = true
        wait(1_000)
        assertEquals(listOf("h-tin", "h-bell", "h-ferry"), host.view.state!!.next.map { it.hash })
        assertEquals(listOf("h-copper"), net.signals(CampSignalType.NEED, to = "kit").map { (it.message as Message.CampSignal).hash })
        assertEquals(listOf<CampSaid>(CampSaid.Added("kit", ferry)), host.said)
    }

    @Test
    fun `a member's ADD that comes while a held one is looked at goes in after it cs2 item 2 Grok review`() = runTest {
        // Grok review: the tick took the held ADDs off the list before looking at them again, so one that came meanwhile
        // went in first.
        val net = camped(members = listOf("kit"), settings = CampSettings(membersAdd = true), v43 = setOf("wren", "kit"))
        val host = net["wren"]
        val kit = net["kit"]
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        val copper = SongRef("/storage/emulated/0/Music/Copper Moon.mp3")
        kit.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"), copper.path to CampSong(bell, "h-copper"))
        host.player.mine = host.player.mine + mapOf("h-tin" to SongRef("/storage/emulated/0/Music/Mine/Tin Roof.mp3"), "h-copper" to SongRef("/storage/emulated/0/Music/Mine/Copper Moon.mp3"))
        host.player.libraryRead = false
        assertTrue(kit.camp.add(listOf(tinRoof)))
        wait(1_500)
        // Read now, the held song's hash takes 3 s; Copper Moon comes meanwhile.
        host.player.copyMs = mapOf("h-tin" to 3_000L)
        host.player.libraryRead = true
        wait(1_000)
        assertTrue(kit.camp.add(listOf(copper)))
        wait(6_000)
        assertEquals(listOf("h-tin", "h-copper", "h-bell", "h-ferry"), host.view.state!!.next.map { it.hash })
        assertTrue(net.signals(CampSignalType.NEED, to = "kit").isEmpty())
    }

    @Test
    fun `a Camp file deleted after an earlier look is asked for by a member at its look and by the host of a member's addition u6fix round 10`() = runTest {
        val stale = SongRef("kjbfile://h-old")
        val net = camped(members = listOf("kit"), settings = CampSettings(membersAdd = true), beforeJoins = {
            it["kit"].files.here["h-lantern"] = stale
            it["kit"].files.gone += "h-lantern"
        })
        advanceTimeBy(5_000)
        assertEquals(listOf("h-lantern"), net.signals(CampSignalType.NEED, to = "wren").map { (it.message as Message.CampSignal).hash })
        val host = net["wren"]
        val kit = net["kit"]
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        val copper = SongRef("/storage/emulated/0/Music/Copper Moon.mp3")
        kit.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"), copper.path to CampSong(bell, "h-copper"))
        host.files.here += mapOf("h-tin" to stale, "h-copper" to stale)
        host.files.gone += "h-copper"
        assertTrue(kit.camp.add(listOf(tinRoof, copper)))
        runCurrent()
        assertEquals(listOf("h-copper"), net.signals(CampSignalType.NEED, to = "kit").map { (it.message as Message.CampSignal).hash })
    }

    @Test
    fun `a member without the song asks the host for it once the host sends its file and with sending off the member is told`() = runTest {
        // Changed on purpose: the host's card comes, as from a real one; without it a member asks again now.
        val net = camped(members = listOf("kit")) { it.cards("wren") }
        runCurrent()
        // Kit has the bell, not the lantern: the lantern is asked for at once, the bell is Kit's own.
        advanceTimeBy(20_000)
        val needs = net.signals(CampSignalType.NEED, to = "wren").map { (it.message as Message.CampSignal).hash }
        assertEquals(listOf("h-lantern"), needs)
        assertEquals(bellCopy, net["kit"].view.copies["h-bell"])
        val hostCopy = SongRef("/storage/emulated/0/Music/Paper Lantern.flac")
        assertEquals(listOf(Triple(hostCopy, listOf("f-kit"), camp(net))), net["wren"].files.sent.filter { it.first == hostCopy })
        val off = Net(this, listOf("wren", "kit"))
        off["wren"].player.now = playing
        off["wren"].camp.start(listOf("f-kit"), CampSettings(autoSend = false))
        runCurrent()
        off["kit"].camp.join(off["wren"].view.campId!!)
        advanceTimeBy(500)
        assertTrue(off.signals(CampSignalType.NEED).isEmpty())
        assertTrue(CampSaid.NotSending("wren") in off["kit"].said)
    }

    @Test
    fun `a Camp song's file comes in kept on a disk with room else streamed into a small cache that goes once it played`() = runTest {
        val net = camped(members = listOf("kit"))
        val kit = net["kit"]
        val file = SongFile("h-lantern", "flac", "f".repeat(22), "files.example", 30_000_000, 30, 1, campId = camp(net))
        kit.camp.received(friendOf("wren"), Message.Share("card-1", 1, Card(CardKind.SONG, listOf(lantern), file = file)))
        kit.files.room = false
        kit.camp.received(friendOf("wren"), Message.Share("card-2", 1, Card(CardKind.SONG, listOf(lantern), file = file.copy(fileId = "g".repeat(22)))))
        // Another Camp's or no Camp's file is lane A2's alone.
        kit.camp.received(friendOf("wren"), Message.Share("card-3", 1, Card(CardKind.SONG, listOf(lantern), file = file.copy(campId = null))))
        assertEquals(listOf(CampFetch.KEEP, CampFetch.STREAM), kit.files.fetched.map { it.second })
        // Streamed, it plays from where lane A2 has it, and goes once the Camp moved past it.
        kit.files.here["h-lantern"] = SongRef("kjbfile://" + "g".repeat(22))
        val follower = CampFollower { 0 }
        val copyOf = { hash: String -> kit.view.copies[hash] ?: kit.files.playable(hash) }
        val step = follower.step(kit.view.state!!, kit.camp.serverNow()!!, 0, at(null, 0), copyOf) { _, _ -> null }
        assertEquals(SongRef("kjbfile://" + "g".repeat(22)), step.play)
        val later = follower.step(kit.view.state!!, kit.camp.serverNow()!! + 200_000, 0, at(step.play!!.path, 200_000), copyOf) { _, _ -> null }
        assertEquals("h-lantern", later.done)
    }

    private fun share(file: SongFile) = Message.Share("card-${file.fileId}", 1, Card(CardKind.SONG, listOf(lantern), file = file))

    @Test
    fun `with Friends can keep the songs on a member keeps the songs sent off they come as temporary copies from the next song`() = runTest {
        // fx14: the host's choice, on at first; a change while the Camp runs reaches the members with the next state and
        // applies to the next song that comes.
        val net = camped(members = listOf("kit"))
        val host = net["wren"]
        val kit = net["kit"]
        val file = SongFile("h-lantern", "flac", "f".repeat(22), "files.example", 30_000_000, 30, 1, campId = camp(net))
        assertTrue(host.view.state!!.membersKeep)
        kit.camp.received(friendOf("wren"), share(file))
        host.camp.changeRules(CampSettings(membersKeep = false))
        assertFalse(host.view.state!!.membersKeep, "the host's Camp screen shows it at once")
        advanceTimeBy(200)
        assertFalse(net.states("kit").last().membersKeep)
        assertFalse(kit.view.state!!.membersKeep)
        kit.camp.keep(true)
        kit.camp.received(friendOf("wren"), share(file.copy(hash = "h-bell", fileId = "g".repeat(22))))
        assertEquals(listOf(CampFetch.KEEP, CampFetch.TEMPORARY), kit.files.fetched.map { it.second }, "kept, then temporary whatever the member answered, on a disk with room")
        // The host keeps a member's song it lacks as it always did: the choice is about the host's songs on friends' phones.
        host.camp.received(friendOf("kit"), share(file.copy(hash = "h-moss", fileId = "m".repeat(22))))
        assertEquals(listOf(CampFetch.KEEP), host.files.fetched.map { it.second })
        // On again: the next song is kept.
        host.camp.changeRules(CampSettings(membersKeep = true))
        advanceTimeBy(200)
        kit.camp.received(friendOf("wren"), share(file.copy(hash = "h-ferry", fileId = "n".repeat(22))))
        assertEquals(listOf(CampFetch.KEEP, CampFetch.TEMPORARY, CampFetch.KEEP), kit.files.fetched.map { it.second })
    }

    @Test
    fun `a member who keeps nothing still asks for the song playing and the next one and both come whole as temporary copies`() = runTest {
        // fx14 (lead): a temporary copy downloads as a kept one does, so the next song has the playing song's length of head start.
        val net = Net(this, listOf("wren", "kit"))
        net.keeps["kit"] = false
        net["wren"].player.now = playing
        net["wren"].player.mine = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        assertTrue(net["wren"].camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        assertTrue(net["kit"].camp.join(camp(net)))
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(listOf("h-lantern", "h-bell"), net.signals(CampSignalType.NEED, to = "wren").map { (it.message as Message.CampSignal).hash })
        assertEquals(listOf(lanternCopy, bellCopy), net["wren"].files.sent.map { it.first })
        val file = SongFile("h-lantern", "flac", "f".repeat(22), "files.example", 30_000_000, 30, 1, campId = camp(net))
        net["kit"].camp.received(friendOf("wren"), share(file))
        net["kit"].camp.received(friendOf("wren"), share(file.copy(hash = "h-bell", fileId = "g".repeat(22))))
        assertEquals(listOf(CampFetch.TEMPORARY, CampFetch.TEMPORARY), net["kit"].files.fetched.map { it.second })
    }

    @Test
    fun `a song comes again after leaving and joining a Camp also when the host never heard of the leave`() = runTest {
        for (heard in listOf(true, false)) {
            val net = camped(members = listOf("kit", "auk")) { it.cards("wren") }
            val kit = net["kit"]
            val sent = { net["wren"].files.sent.filter { it.first == lanternCopy }.map { it.second.single() } }
            assertEquals(listOf("f-kit", "f-auk"), sent())
            wait(Huddle.UNDO_MS)
            assertEquals(1, kit.files.fetched.count { it.first.hash == "h-lantern" }, "the first card taken")
            kit.files.here["h-lantern"] = SongRef("$SONG_FILE_SCHEME://file-lantern")

            kit.link.online = heard
            assertTrue(kit.camp.leave())
            // The Camp's copies go with it.
            kit.files.here.clear()
            wait(1_000)
            kit.link.online = true
            assertEquals(heard, "kit" !in net["wren"].view.state!!.members.map { it.name })
            assertTrue(kit.camp.join(camp(net)))
            wait(2_000)
            assertEquals(CampPhase.LISTENING, kit.view.phase)
            assertEquals(2, net.signals(CampSignalType.NEED, to = "wren").count { it.from == "kit" }, "asked anew")
            assertEquals(listOf("f-kit", "f-auk", "f-kit"), sent(), "the leave heard: $heard")
            wait(Huddle.UNDO_MS)
            assertEquals(2, kit.files.fetched.count { it.first.hash == "h-lantern" }, "the second card taken, the leave heard: $heard")
            net["wren"].camp.end()
            runCurrent()
        }
    }

    @Test
    fun `a song comes again after leaving and joining a Camp when the host heard neither`() = runTest {
        val net = camped(members = listOf("kit", "auk")) { it.cards("wren") }
        val kit = net["kit"]
        wait(Huddle.UNDO_MS)
        assertEquals(1, kit.files.fetched.count { it.first.hash == "h-lantern" }, "the first card taken")
        kit.link.online = false
        assertTrue(kit.camp.leave())
        wait(1_000)
        val reads = kit.link.clockReads
        assertTrue(kit.camp.join(camp(net)))
        wait(2_000)
        assertEquals(CampPhase.JOINING, kit.view.phase, "their JOIN was lost")
        kit.link.online = true
        // The host still lists them: its state puts them in before their JOIN goes again.
        net["wren"].camp.changed(player = false)
        wait(10_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase, "the host's state put them in")
        assertEquals(16 + 3, kit.link.clockReads - reads, "its first 16 lost, three more settled the clock")
        assertEquals(1, net.signals(CampSignalType.JOIN, to = "wren").count { it.from == "kit" }, "the host heard their first JOIN alone")
        assertEquals(listOf("f-kit", "f-auk", "f-kit"), net["wren"].files.sent.filter { it.first == lanternCopy }.map { it.second.single() }, "asked for again and sent again")
        wait(Huddle.UNDO_MS)
        assertEquals(2, kit.files.fetched.count { it.first.hash == "h-lantern" }, "the second card taken")
    }

    @Test
    fun `a join given up as each reading of the clock was too slow leaves Join pressed at once its own samples`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        val kit = net["kit"]
        net["wren"].player.now = playing
        assertTrue(net["wren"].camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        kit.link.rttMs = 2_000
        assertTrue(kit.camp.join(camp(net)))
        wait(Camp.JOIN_WAIT_MS + 1_000)
        assertEquals(CampPhase.INVITED, kit.view.phase, "given up")
        kit.link.rttMs = 40
        assertTrue(kit.camp.join(camp(net)))
        wait(2_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase, "Join pressed at once on a good network")
    }

    @Test
    fun `Join pressed at once after a join given up still has its own samples past its first 16`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        val kit = net["kit"]
        net["wren"].player.now = playing
        assertTrue(net["wren"].camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        kit.link.rttMs = 2_000
        assertTrue(kit.camp.join(camp(net)))
        wait(Camp.JOIN_WAIT_MS + 1_000)
        assertEquals(CampPhase.INVITED, kit.view.phase, "given up")
        assertTrue(kit.camp.join(camp(net)))
        wait(2_000)
        assertNotNull(kit.view.state, "the host answered")
        kit.link.rttMs = 40
        wait(4_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase, "its first 16 too slow, the next ones not")
    }

    @Test
    fun `a join whose clock never settles takes 5 samples past its first 16 also while it waits as an ask to join`() = runTest {
        // The ask to join waits a minute: a round of 3 at 32 s is in it too.
        for ((how, reads) in listOf(CampJoin.INVITE to 21, CampJoin.ASK to 24)) {
            val net = Net(this, listOf("wren", "kit"))
            val kit = net["kit"]
            net["wren"].player.now = playing
            assertTrue(net["wren"].camp.start(listOf("f-kit"), CampSettings(join = how)))
            runCurrent()
            kit.link.rttMs = 2_000
            assertTrue(kit.camp.join(camp(net)))
            runCurrent()
            if (how == CampJoin.ASK) net["wren"].camp.letIn("f-kit", true)
            wait(if (how == CampJoin.ASK) Camp.ASK_JOIN_MS - 1_000 else Camp.JOIN_WAIT_MS - 1_000)
            assertEquals(CampPhase.JOINING, kit.view.phase)
            assertNotNull(kit.view.state, "the host answered")
            assertEquals(reads, kit.link.clockReads, "samples of one join, $how")
            wait(2_000)
            assertEquals(CampPhase.INVITED, kit.view.phase, "given up")
            net["wren"].camp.end()
            runCurrent()
        }
    }

    @Test
    fun `a third join after two given up takes the sample that comes back while it waits`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        val kit = net["kit"]
        net["wren"].player.now = playing
        assertTrue(net["wren"].camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        kit.link.rttMs = 2_000
        repeat(2) {
            assertTrue(kit.camp.join(camp(net)))
            wait(Camp.JOIN_WAIT_MS + 1_000)
            assertEquals(CampPhase.INVITED, kit.view.phase, "given up")
        }
        // 42 of the clock's 40 and the 3 that came back went: one is left, the next comes back at second 8 or so.
        assertEquals(42, kit.link.clockReads)
        assertTrue(kit.camp.join(camp(net)))
        wait(7_000)
        assertEquals(43, kit.link.clockReads, "the one left")
        wait(7_000)
        assertEquals(CampPhase.JOINING, kit.view.phase)
        assertEquals(44, kit.link.clockReads, "the one that came back")
    }

    @Test
    fun `a third join 5 s after two given up gets in on the samples that come back while it waits`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        val kit = net["kit"]
        net["wren"].player.now = playing
        assertTrue(net["wren"].camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        kit.link.rttMs = 2_000
        repeat(2) {
            assertTrue(kit.camp.join(camp(net)))
            wait(Camp.JOIN_WAIT_MS + 1_000)
            assertEquals(CampPhase.INVITED, kit.view.phase, "given up")
        }
        wait(5_000)
        kit.link.rttMs = 40
        assertTrue(kit.camp.join(camp(net)))
        wait(10_000)
        assertEquals(CampPhase.JOINING, kit.view.phase, "two samples settle no clock")
        assertEquals(42 + 2, kit.link.clockReads)
        wait(4_500)
        assertEquals(CampPhase.LISTENING, kit.view.phase, "in on the third")
        assertEquals(42 + 3, kit.link.clockReads)
    }

    @Test
    fun `a join whose network changes takes 16 anew and then only what is left of its 5 more which are enough to get in`() = runTest {
        for (good in listOf(false, true)) {
            val net = Net(this, listOf("wren", "kit"))
            val kit = net["kit"]
            net["wren"].player.now = playing
            assertTrue(net["wren"].camp.start(listOf("f-kit"), CampSettings()))
            runCurrent()
            kit.link.rttMs = 2_000
            assertTrue(kit.camp.join(camp(net)))
            wait(4_000)
            assertEquals(16 + 2, kit.link.clockReads)
            kit.camp.networkChanged()
            wait(2_500)
            assertEquals(18 + 16, kit.link.clockReads, "none beside the new 16")
            if (good) kit.link.rttMs = 40
            wait(7_500)
            assertEquals(if (good) CampPhase.LISTENING else CampPhase.JOINING, kit.view.phase)
            assertEquals(34 + 3, kit.link.clockReads, "5 more in all")
            net["wren"].camp.end()
            runCurrent()
        }
    }

    @Test
    fun `a join takes no samples beside its first 16 while each read of the clock takes long`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        val kit = net["kit"]
        net["wren"].player.now = playing
        assertTrue(net["wren"].camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        kit.link.rttMs = 1_500
        kit.link.clockMs = 1_500
        assertTrue(kit.camp.join(camp(net)))
        wait(14_500)
        assertEquals(CampPhase.JOINING, kit.view.phase)
        // One each 1,625 ms: the 9th of the 16 is under way.
        assertEquals(9, kit.link.clockReads, "one at a time")
    }

    @Test
    fun `a member who joins again and has no network from the host's state till second 9 gets in on the new network's samples`() = runTest {
        val net = camped(members = listOf("kit"))
        val kit = net["kit"]
        // 16 of the clock's 40 went on the first join.
        assertEquals(16, kit.link.clockReads)
        assertTrue(kit.camp.leave())
        // Weak already: its first readings are too slow to keep.
        kit.link.rttMs = 2_000
        assertTrue(kit.camp.join(camp(net)))
        wait(Camp.COALESCE_MS)
        assertNotNull(kit.view.state, "the host's state got through")
        kit.link.online = false
        wait(9_000)
        assertEquals(CampPhase.JOINING, kit.view.phase)
        kit.link.rttMs = 40
        kit.link.online = true
        kit.camp.networkChanged()
        wait(2_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase, "in on the new network")
    }

    @Test
    fun `a member back from a pause or a while with no network asks for no song twice and one who left and joined asks again`() = runTest {
        // Changed on purpose: the host's card comes, as from a real one; without it a member asks again now.
        val net = camped(members = listOf("kit", "auk")) { it.cards("wren") }
        val kit = net["kit"]
        kit.camp.paused()
        wait(2_000)
        kit.camp.played()
        wait(2_000)
        kit.link.online = false
        wait(30_000)
        kit.link.online = true
        wait(20_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        val asked = { net.signals(CampSignalType.NEED, to = "wren").count { it.from == "kit" && (it.message as Message.CampSignal).hash == "h-lantern" } }
        val sent = { net["wren"].files.sent.count { it.first == lanternCopy && it.second == listOf("f-kit") } }
        val joins = { net.signals(CampSignalType.JOIN, to = "wren").count { it.from == "kit" } }
        assertEquals(1, joins(), "a pause and a lost connection are no new join")
        assertEquals(1 to 1, asked() to sent(), "asked once and sent once")

        assertTrue(kit.camp.leave())
        assertTrue(kit.camp.join(camp(net)))
        wait(2_000)
        assertEquals(2, joins(), "joined again")
        assertEquals(2 to 2, asked() to sent(), "the song still missing: asked again and sent again")
    }

    /** How often Kit asked Wren for the song of [hash], as far as the asks reached Wren. */
    private fun asked(net: Net, hash: String = "h-lantern") = net.signals(CampSignalType.NEED, to = "wren").count { it.from == "kit" && (it.message as Message.CampSignal).hash == hash }

    @Test
    fun `a member whose ask for a song got lost asks again and no more once the song's card came`() = runTest {
        val net = camped(members = listOf("kit")) {
            it.cards("wren")
            it["kit"].link.signalsLost[CampSignalType.NEED] = 1
        }
        assertEquals(0 to 0, asked(net) to net["wren"].files.sent.size, "the ask lost")
        wait(Camp.NEED_AGAIN_MS)
        assertEquals(1 to 1, asked(net) to net["wren"].files.sent.size, "asked again and sent")
        wait(Huddle.UNDO_MS)
        assertEquals(1, net["kit"].files.fetched.size, "its card came")
        // Its download can take long: the card is enough.
        wait(5 * Camp.NEED_AGAIN_MS)
        assertEquals(1, asked(net))
    }

    @Test
    fun `a song whose file the host could not send goes at the member's next ask`() = runTest {
        val net = camped(members = listOf("kit")) {
            it.cards("wren")
            it["wren"].files.sendsLost = 1
        }
        assertEquals(1 to 0, asked(net) to net["wren"].files.sent.size, "asked but the server gave the host no answer")
        wait(Camp.NEED_AGAIN_MS + Huddle.UNDO_MS)
        assertEquals(2 to 1, asked(net) to net["wren"].files.sent.size)
        assertEquals(1, net["kit"].files.fetched.size)
        wait(5 * Camp.NEED_AGAIN_MS)
        assertEquals(2, asked(net))
    }

    @Test
    fun `a member asks for a song that never comes 3 times at most as for one too big to send`() = runTest {
        // The host tells nobody that a song is over the size a file may have: the member's own limit ends its asks.
        val net = camped(members = listOf("kit")) { it["wren"].files.sendsLost = Int.MAX_VALUE }
        assertEquals(1, asked(net))
        wait(Camp.NEED_AGAIN_MS - 3_000)
        assertEquals(1, asked(net), "not before its time")
        wait(3_000)
        assertEquals(2, asked(net))
        wait(Camp.NEED_AGAIN_MS)
        assertEquals(3, asked(net))
        wait(5 * Camp.NEED_AGAIN_MS)
        assertEquals(3, asked(net))
    }

    @Test
    fun `a member asks no more for a song once a card of it came with its file or without`() = runTest {
        // A host on an older KJB whose song has an ending no KJB plays sends the song's card alone, each time it is asked.
        val file = SongFile("h-lantern", "flac", "f".repeat(22), "files.example", 30_000_000, 30, 1)
        for (withFile in listOf(false, true)) {
            val net = camped(members = listOf("kit"))
            val kit = net["kit"]
            kit.camp.received(friendOf("wren"), if (withFile) share(file.copy(campId = camp(net))) else Message.Share("card-alone", 1, Card(CardKind.SONG, listOf(lantern))))
            wait(5 * Camp.NEED_AGAIN_MS)
            assertEquals(1, asked(net), "with a file: $withFile")
        }
        // Another song's card, the same one from someone else, or its file sent for no Camp or another, answers nothing.
        val net = camped(members = listOf("kit", "auk"))
        net["kit"].camp.received(friendOf("wren"), Message.Share("card-other", 1, Card(CardKind.SONG, listOf(ferry))))
        net["kit"].camp.received(friendOf("auk"), Message.Share("card-auk", 1, Card(CardKind.SONG, listOf(lantern))))
        net["kit"].camp.received(friendOf("wren"), share(file))
        net["kit"].camp.received(friendOf("wren"), share(file.copy(campId = "n".repeat(22))))
        wait(Camp.NEED_AGAIN_MS)
        assertEquals(2, asked(net))
    }

    @Test
    fun `a song that comes as its card alone comes once though the library's length is not the player's`() = runTest {
        // The second host's library names it otherwise: no card of the song asked for, so the asks go on.
        for ((title, cards) in listOf(lantern.title to 1, "Paper Lantern (Live)" to 3)) {
            val net = camped(members = listOf("kit")) {
                it.cards("wren")
                it["wren"].files.alone = lantern.copy(title = title, durationMs = lantern.durationMs + 480)
            }
            wait(5 * Camp.NEED_AGAIN_MS)
            assertEquals(cards, net.sent.count { it.to == "kit" && it.message is Message.Share }, "cards of $title")
        }
    }

    @Test
    fun `a member whose look for its own copy was cut short looks again and asks`() = runTest {
        val net = camped(members = listOf("kit")) { it["kit"].player.copyCuts = 1 }
        wait(2_000)
        assertEquals(0 to 1, net["kit"].player.copyCuts to asked(net))
    }

    @Test
    fun `a song whose card came while the member's library was still being read is not asked for`() = runTest {
        val net = camped(members = listOf("kit")) {
            it["kit"].player.libraryRead = false
            it["kit"].player.copyMs = mapOf("h-lantern" to 5_000L)
        }
        net["kit"].camp.received(friendOf("wren"), share(SongFile("h-lantern", "flac", "f".repeat(22), "files.example", 30_000_000, 30, 1, campId = camp(net))))
        wait(4_000)
        net["kit"].player.libraryRead = true
        net["kit"].player.copyMs = emptyMap()
        wait(5 * Camp.NEED_AGAIN_MS)
        assertEquals(0, asked(net))
    }

    @Test
    fun `a phone started again names another stay though its clock says the same`() {
        val stays = List(2) {
            var stay: Long? = null
            runTest { stay = stays(camped(members = listOf("kit"))).single() }
            assertNotNull(stay)
        }
        assertEquals(2, stays.distinct().size, "$stays")
    }

    /** The stays Kit's asks say they are from, each once. */
    private fun stays(net: Net) = net.signals(CampSignalType.NEED).filter { it.from == "kit" }.map { (it.message as Message.CampSignal).startedAt }.distinct()

    /** The songs Kit asked Auk for, as far as the asks reached Auk. */
    private fun askedAuk(net: Net) = net.signals(CampSignalType.NEED, to = "auk").filter { it.from == "kit" }.map { (it.message as Message.CampSignal).hash }

    @Test
    fun `a new host is asked for a song its dead host was asked for three times in vain`() = runTest {
        val net = camped(members = listOf("auk", "kit"), now = playing.copy(positionMs = 190_000)) {
            it["auk"].player.mine = it["wren"].player.mine
            it.cards("auk")
        }
        // Wren's phone dies in the lantern: the bell plays on without it, and the ferry is next.
        net["wren"].link.online = false
        wait(Camp.HAND_OVER_MS - 5_000)
        assertEquals(3, asked(net, "h-ferry"), "asked of a phone that is off")
        for (tenth in 1..200) if (net["kit"].view.hostId != "f-auk") wait(100)
        assertEquals("f-auk", net["kit"].view.hostId)
        wait(500)
        assertEquals(listOf<String?>("h-ferry"), askedAuk(net), "asked though three asks went to Wren")
        assertEquals(1, stays(net).size, "one stay with both hosts")
        wait(Huddle.UNDO_MS)
        assertEquals(listOf("h-ferry"), net["kit"].files.fetched.map { it.first.hash })
        wait(4 * Camp.NEED_AGAIN_MS)
        assertEquals(listOf<String?>("h-ferry"), askedAuk(net), "its card came")
    }

    @Test
    fun `the old host's card that comes after a hand-over ends a member's asks and the new host is not asked for it`() = runTest {
        val net = camped(members = listOf("auk", "kit")) {
            it["auk"].player.mine = it["wren"].player.mine
            it.cards("wren")
            it.cards("auk")
        }
        assertTrue(net["wren"].camp.leave(handTo = "f-auk"))
        wait(1_000)
        assertEquals("f-auk", net["kit"].view.hostId)
        assertTrue(net["kit"].files.fetched.isEmpty(), "its card still held")
        wait(Huddle.UNDO_MS)
        assertEquals(listOf("h-lantern"), net["kit"].files.fetched.map { it.first.hash })
        wait(4 * Camp.NEED_AGAIN_MS)
        assertTrue("h-lantern" !in askedAuk(net), "asked for ${askedAuk(net)}")
        assertEquals(1, listOf("wren", "auk").sumOf { host -> net[host].files.sent.count { it.first == lanternCopy && it.second == listOf("f-kit") } }, "one upload for Kit")
    }

    @Test
    fun `a host asked again while its first send is on its way sends the same card once more and no second file`() = runTest {
        // Its card reaches Kit, or is lost once all of Kit's asks are made.
        for (lost in listOf(false, true)) {
            val net = camped(members = listOf("kit")) {
                if (!lost) it.cards("wren")
                it["wren"].files.sendMs = SLOW_SEND_MS
            }
            wait(2 * Camp.NEED_AGAIN_MS + 8_000)
            assertEquals(Triple(3, 1, 1), net["wren"].files.let { Triple(asked(net), it.sent.size, it.tries) }, "all asks made in the first send, and no card again at once, lost: $lost")
            // 49 s after Kit joined and 51: the send took 35, the wait after it is 15.
            wait(9_000)
            assertEquals(1, net["wren"].files.tries, "still waiting, lost: $lost")
            net.cards("wren")
            wait(2_000)
            assertEquals(2, net["wren"].files.tries, "waited, lost: $lost")
            wait(4 * Camp.NEED_AGAIN_MS)
            assertEquals(3 to 2, asked(net) to net["wren"].files.tries, "lost: $lost")
            assertEquals(1 to 1, net["wren"].files.sent.size to net["wren"].files.again.size, "lost: $lost")
            assertEquals(if (lost) 1 else 2, net["kit"].files.fetched.size, "lost: $lost")
        }
    }

    @Test
    fun `a host whose slow send fails sends once more a while later for the asks that came meanwhile`() = runTest {
        for (lost in listOf(1, 2)) {
            val net = camped(members = listOf("kit")) {
                it.cards("wren")
                it["wren"].files.sendMs = SLOW_SEND_MS
                it["wren"].files.sendsLost = lost
            }
            val files = net["wren"].files
            wait(SLOW_SEND_MS + Camp.NEED_AGAIN_MS - 5_000)
            assertEquals(3 to 1, asked(net) to files.tries, "all asks made in the first send, and none sent at once")
            wait(5_000)
            assertEquals(2, files.tries, "$lost sends lost")
            // Long enough for a third send, and over before the song is: the ferry's comes then.
            wait(4 * Camp.NEED_AGAIN_MS)
            assertEquals(2, files.tries, "$lost sends lost")
            assertEquals(2 - lost, files.sent.size, "$lost sends lost")
            assertEquals(2 - lost, net["kit"].files.fetched.size, "$lost sends lost")
        }
    }

    @Test
    fun `a host whose slow card again fails sends it once more for the ask that came meanwhile`() = runTest {
        val net = camped(members = listOf("kit"))
        val files = net["wren"].files
        assertEquals(1, files.sent.size, "its card got lost")
        net.cards("wren")
        files.sendMs = Camp.NEED_AGAIN_MS + 5_000
        files.sendsLost = 1
        wait(6 * Camp.NEED_AGAIN_MS)
        assertEquals(3 to 3, asked(net) to files.tries)
        assertEquals(1 to 1, files.sent.size to files.again.size)
        assertEquals(1, net["kit"].files.fetched.size)
    }

    @Test
    fun `a host asked again in a slow send sends no more once the Camp is over or handed on or sends no songs or the member is gone`() = runTest {
        val ways = mapOf<String, suspend (Net) -> Unit>(
            "ended" to { it["wren"].camp.end() },
            "handed to Kit" to { it["wren"].camp.leave(handTo = "f-kit") },
            "being handed to Kit, who says nothing" to {
                it["kit"].link.online = false
                it["wren"].camp.handOver("f-kit")
            },
            "no songs sent" to { it["wren"].camp.changeRules(CampSettings(autoSend = false)) },
            "Kit left" to { it["kit"].camp.leave() },
            "Kit no friend any more" to {
                it["wren"].link.nullAnswers["f-kit"] = 1
                it["wren"].camp.changeRules(CampSettings(membersAdd = true))
            },
        )
        // In the first send, which then fails, and in the wait after one that went.
        for ((at, lost) in listOf(2 * Camp.NEED_AGAIN_MS - 1_000 to 1, SLOW_SEND_MS + 7_000 to 0)) for ((way, over) in ways) {
            val net = camped(members = listOf("kit", "auk"), iphones = setOf("wren")) {
                it["auk"].player.mine = it["wren"].player.mine
                it["wren"].files.sendMs = SLOW_SEND_MS
                it["wren"].files.sendsLost = lost
            }
            // Auk joined after Kit.
            wait(at)
            assertEquals(3 to 1, asked(net) to net["wren"].files.tries, "$way at $at")
            backgroundScope.launch { over(net) }
            wait(4 * Camp.NEED_AGAIN_MS)
            assertEquals(1, net["wren"].files.tries, "$way at $at")
        }
    }

    @Test
    fun `an ask that comes while the host waits to send a card once more starts no send of its own and one card goes`() = runTest {
        val net = camped(members = listOf("kit")) { it["wren"].files.sendMs = Camp.NEED_AGAIN_MS + 5_000 }
        val files = net["wren"].files
        // Kit's second ask came in the first send, as the host waits only for one that did, the third in the wait.
        wait(2 * Camp.NEED_AGAIN_MS + 2_000)
        assertEquals(3 to 1, asked(net) to files.tries, "it waits")
        wait(5 * Camp.NEED_AGAIN_MS)
        assertEquals(1 to 1, files.sent.size to files.again.size)
    }

    @Test
    fun `a member's three asks bring three cards of one file at most though every card is lost`() = runTest {
        // How long the first send takes, then each card again, and the cards that makes. In the second row the last ask comes
        // while a card again is on its way: one more for it, and no fourth.
        val slow = Camp.NEED_AGAIN_MS + 5_000
        for ((first, again, cards) in listOf(Triple(0L, 0L, 3), Triple(0L, slow, 3), Triple(slow, slow, 2), Triple(SLOW_SEND_MS, SLOW_SEND_MS, 2))) {
            val net = camped(members = listOf("kit")) { it["wren"].files.sendMs = first }
            val files = net["wren"].files
            files.sendMs = again
            wait(7 * Camp.NEED_AGAIN_MS)
            assertEquals(3, asked(net), "sends of $first and $again ms")
            assertEquals(1 to cards - 1, files.sent.size to files.again.size, "sends of $first and $again ms")
        }
    }

    @Test
    fun `a Camp whose host only waits to send a card once more ends and goes to another host at once`() = runTest {
        for (handTo in listOf(null, "f-auk")) {
            val net = camped(members = listOf("kit", "auk"), iphones = setOf("wren")) {
                it["auk"].player.mine = it["wren"].player.mine
                it["wren"].files.sendMs = SLOW_SEND_MS
            }
            wait(SLOW_SEND_MS + 2_000)
            assertEquals(3 to 1, asked(net) to net["wren"].files.sent.size, "it waits")
            val from = currentTime
            if (handTo == null) net["wren"].camp.end() else assertTrue(net["wren"].camp.leave(handTo = handTo))
            assertTrue(currentTime - from < 2_000, "over after ${currentTime - from} ms, to $handTo")
        }
    }

    @Test
    fun `a host asked again in a slow send sends nothing for that ask once the member left and joined again`() = runTest {
        val net = camped(members = listOf("kit")) { it["wren"].files.sendMs = SLOW_SEND_MS }
        val files = net["wren"].files
        wait(SLOW_SEND_MS + 2_000)
        assertEquals(3 to 1, asked(net) to files.sent.size)
        net.cards("wren")
        files.sendMs = 0
        assertTrue(net["kit"].camp.leave())
        assertTrue(net["kit"].camp.join(camp(net)))
        wait(3 * Camp.NEED_AGAIN_MS)
        assertEquals(2 to 0, files.sent.size to files.again.size, "the new stay's own file alone")
    }

    @Test
    fun `a member whose card got lost gets the same card again and a new file only after a leave and a join`() = runTest {
        val net = camped(members = listOf("kit"))
        val files = net["wren"].files
        assertEquals(1 to 0, files.sent.size to files.again.size)
        net.cards("wren")
        wait(Camp.NEED_AGAIN_MS + Huddle.UNDO_MS)
        assertEquals(1 to 1, files.sent.size to files.again.size, "the card alone again")
        assertEquals(1, net["kit"].files.fetched.size)
        assertTrue(net["kit"].camp.leave())
        wait(1_000)
        assertTrue(net["kit"].camp.join(camp(net)))
        wait(2_000)
        assertEquals(2 to 1, files.sent.size to files.again.size, "another stay")
        assertEquals(2, stays(net).filterNotNull().size, "each stay its own")
    }

    @Test
    fun `a host serves each ask of KJB 4_6_0 anew as it names no stay and comes once in each`() = runTest {
        val net = camped(members = listOf("kit"))
        val files = net["wren"].files
        val before = files.sent.size
        repeat(2) {
            net["wren"].camp.received(net.friend("wren", "kit"), Message.CampSignal("m-old$it", 0, camp(net), CampSignalType.NEED, hash = "h-lantern"))
            runCurrent()
        }
        assertEquals(before + 2 to 0, files.sent.size to files.again.size)
    }

    @Test
    fun `a host asked twice in one stay sends the card alone again and asked in another sends the file anew`() = runTest {
        val net = camped(members = listOf("kit"))
        val files = net["wren"].files
        val before = files.sent.size
        val made = listOf(1L, 1L, 2L).mapIndexed { n, stay ->
            net["wren"].camp.received(net.friend("wren", "kit"), Message.CampSignal("m-stay$n", 0, camp(net), CampSignalType.NEED, hash = "h-lantern", startedAt = stay))
            runCurrent()
            files.sent.size - before to files.again.size
        }
        assertEquals(listOf(1 to 0, 1 to 1, 2 to 1), made)
    }

    @Test
    fun `a host whose send was cut short as it looked for its copy sends the file once for the member's next ask`() = runTest {
        // Handed to Auk, as a host that began its Camp knows where all its songs are. The bell plays by then and the ferry is
        // next: Auk's own look for it takes long, so a send looks for it too.
        val net = camped(members = listOf("auk", "kit"), now = playing.copy(positionMs = 170_000)) {
            it["auk"].player.mine = it["wren"].player.mine
            it["auk"].player.copyMs = mapOf("h-ferry" to SLOW_SEND_MS)
            it["kit"].player.mine = it["wren"].player.mine - "h-ferry"
            it["kit"].player.copyMs = mapOf("h-ferry" to 10_000L)
        }
        assertTrue(net["wren"].camp.leave(handTo = "f-auk"))
        // 5 s into the bell.
        wait(32_000)
        val auk = net["auk"]
        auk.player.copyMs = mapOf("h-ferry" to Camp.NEED_AGAIN_MS + 5_000)
        auk.player.copyCuts = 1
        wait(28_000)
        assertEquals(Triple(2, 0, 0), Triple(askedAuk(net).size, auk.player.copyCuts, auk.files.tries), "asked again in the look and the look cut short")
        auk.player.copyMs = emptyMap()
        wait(3 * Camp.NEED_AGAIN_MS)
        assertEquals(CampPhase.HOSTING to List(3) { "h-ferry" }, auk.view.phase to askedAuk(net))
        assertEquals(1 to 0, auk.files.sent.size to auk.files.again.size, "one send for the last ask and none for the one before the cut")
    }

    @Test
    fun `a member back from a freeze first reads what came and only then asks for a song that became next meanwhile`() = runTest {
        for (over in listOf(false, true)) {
            val net = camped(members = listOf("kit"), iphones = setOf("kit"))
            net.freeze("kit")
            // The lantern ended and the bell plays: the ferry is next and was never looked for.
            wait(150_000)
            if (over) net["wren"].camp.end()
            // No state comes after the thaw.
            net["wren"].link.online = false
            net["kit"].link.syncMs = 5_000
            net.thaw("kit")
            wait(3_000)
            assertEquals(0, asked(net, "h-ferry"), "its sync still out, the Camp over: $over")
            wait(5_000)
            assertEquals(if (over) CampPhase.ENDED else CampPhase.LISTENING, net["kit"].view.phase)
            assertEquals(if (over) 0 else 1, asked(net, "h-ferry"), "its sync read, the Camp over: $over")
        }
    }

    @Test
    fun `a member who left while its own library was read for a song does not ask for it`() = runTest {
        val net = camped(members = listOf("kit")) { it["kit"].player.copyMs = mapOf("h-lantern" to 5_000L) }
        assertTrue(net["kit"].camp.leave())
        wait(5 * Camp.NEED_AGAIN_MS)
        assertEquals(0, asked(net))
    }

    @Test
    fun `a member that hosts now looks at the disk no more for a song it once asked for`() = runTest {
        val net = camped()
        assertEquals(1, asked(net))
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(Camp.NEED_AGAIN_MS + 2_000)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        val looks = net["kit"].files.looks
        wait(10_000)
        assertEquals(0, net["kit"].files.looks - looks)
    }

    @Test
    fun `a member looks at the disk for a missing song only as it asks for it`() = runTest {
        // The host's second try reaches Kit, or none does.
        for ((lost, asks) in listOf(1 to 2, Int.MAX_VALUE to 3)) {
            val net = camped(members = listOf("kit")) {
                it.cards("wren")
                it["wren"].files.sendsLost = lost
            }
            assertEquals(1 to 1, asked(net) to net["kit"].files.looks)
            wait(5 * Camp.NEED_AGAIN_MS)
            assertEquals(asks to asks, asked(net) to net["kit"].files.looks, "asks and looks, $lost sends lost")
        }
    }

    @Test
    fun `a song missing while the host sent none is asked for once the host sends songs`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(autoSend = false))
        wait(3_000)
        assertEquals(0 to 1, asked(net) to net["kit"].files.looks, "asks, and looks at the disk")
        net["wren"].camp.changeRules(CampSettings())
        wait(3_000)
        assertEquals(1, asked(net))
        assertEquals(1, net["kit"].said.count { it == CampSaid.NotSending("wren") }, "said once")
    }

    @Test
    fun `a member keeps a friend's copy of the Camp's song once a stay and never one its own library may have`() = runTest {
        for (sends in listOf(true, false)) {
            val net = camped(members = listOf("kit"), settings = CampSettings(autoSend = sends)) { it["kit"].player.copyMs = mapOf("h-lantern" to 10_000L) }
            val files = net["kit"].files
            wait(5_000)
            assertEquals(emptyList(), files.keepAsks.toList(), "$sends, its library not looked through yet")
            wait(10_000)
            assertTrue(files.keepAsks.size > 2 && files.keepAsks.all { it == "h-lantern" }, "$sends, none here yet: ${files.keepAsks}")
            files.listenFirst += "h-lantern"
            wait(3_000)
            val asks = files.keepAsks.size
            wait(20_000)
            assertEquals(asks, files.keepAsks.size, "$sends, once it is to be kept")
            net["kit"].camp.leave()
            wait(2_000)
            assertTrue(net["kit"].camp.join(camp(net)))
            wait(20_000)
            assertEquals(asks + 1, files.keepAsks.size, "$sends, once more in a new stay")
        }
    }

    @Test
    fun `a member who took the Camp over still keeps a friend's copy of its songs and a host who started it does not`() = runTest {
        val net = camped(members = listOf("kit"))
        wait(5_000)
        val kit = net["kit"]
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        val asks = kit.files.keepAsks.size
        wait(5_000)
        assertTrue(kit.files.keepAsks.size > asks, "hosting now, none here yet")
        // The song looked for and not there, as on the phone that took over.
        val starter = camped(members = listOf("kit"))["wren"]
        starter.player.mine = emptyMap()
        starter.camp.putView(starter.view.copy(copies = emptyMap(), lookedUp = emptySet()))
        wait(5_000)
        assertEquals(CampPhase.HOSTING to false, starter.view.phase to starter.view.ownQueue)
        assertTrue("h-lantern" in starter.view.lookedUp && "h-lantern" !in starter.view.copies)
        assertEquals(emptyList(), starter.files.keepAsks.toList(), "the host who started it")
    }

    @Test
    fun `a friend's copy asked for by the Camp's card counts for the looks and one from the stay before is still asked for`() = runTest {
        for (anew in listOf(false, true)) {
            val net = camped(members = listOf("kit")) { it.cards("wren") }
            val kit = net["kit"]
            wait(10_000)
            val keep = kit.files.keeps.single()
            if (anew) {
                kit.camp.leave()
                wait(2_000)
                assertTrue(kit.camp.join(camp(net)))
                wait(10_000)
            }
            val asks = kit.files.keepAsks.size
            kit.files.listenFirst += "h-lantern"
            keep()
            assertEquals(asks + 1, kit.files.keepAsks.size, "joined anew $anew, asked for by the card")
            wait(20_000)
            assertEquals(asks + if (anew) 2 else 1, kit.files.keepAsks.size, "joined anew $anew, then once a stay by a look")
            kit.files.keeps.last()()
            assertEquals(asks + if (anew) 2 else 1, kit.files.keepAsks.size, "joined anew $anew, then no more by a card")
        }
    }

    @Test
    fun `a Camp left or ended while its song is looked for says no more that its host sends none`() = runTest {
        val said = listOf("left", "ended").associateWith { way ->
            val net = camped(members = listOf("kit"), settings = CampSettings(autoSend = false)) { it["kit"].player.copyMs = mapOf("h-lantern" to 5_000L) }
            assertEquals(CampPhase.LISTENING to false, net["kit"].view.phase to ("h-lantern" in net["kit"].view.lookedUp), way)
            net[if (way == "left") "kit" else "wren"].camp.leave()
            wait(10_000)
            assertTrue("h-lantern" in net["kit"].view.lookedUp, "$way, the look is over")
            net["kit"].said.filterIsInstance<CampSaid.NotSending>()
        }
        assertEquals(mapOf("left" to emptyList(), "ended" to emptyList()), said)
    }

    @Test
    fun `a host that sends no songs is named as the Camp is once the look for its song ends`() = runTest {
        val ways = mapOf<String, suspend (Net) -> Unit>(
            "another Camp" to {
                assertTrue(it["kit"].camp.leave())
                // The first Camp's next song is looked for after its first, by then in Rook's Camp, which has no such song.
                it["kit"].player.mine = emptyMap()
                it["rook"].player.now = playing.copy(next = emptyList())
                assertTrue(it["rook"].camp.start(listOf("f-kit"), CampSettings(autoSend = false)))
                runCurrent()
                assertTrue(it["kit"].camp.join(it["rook"].view.campId!!))
            },
            "the same Camp again" to {
                assertTrue(it["kit"].camp.leave())
                assertTrue(it["kit"].camp.join(camp(it)))
            },
            "a new host" to { assertTrue(it["wren"].camp.leave(handTo = "f-auk")) },
            "hosted here" to { assertTrue(it["wren"].camp.leave(handTo = "f-kit")) },
            "sent by then" to { it["wren"].camp.changeRules(CampSettings()) },
        )
        val said = ways.mapValues { (way, goes) ->
            val net = camped(settings = CampSettings(autoSend = false), members = listOf("auk", "kit")) {
                it["auk"].player.mine = it["wren"].player.mine
                it["kit"].player.copyMs = mapOf("h-lantern" to 5_000L)
            }
            goes(net)
            wait(2_000)
            val phase = if (way == "hosted here") CampPhase.HOSTING else CampPhase.LISTENING
            assertEquals(Triple(phase, false, emptyList()), net["kit"].let { kit -> Triple(kit.view.phase, "h-lantern" in kit.view.lookedUp, kit.said.filterIsInstance<CampSaid.NotSending>()) }, "$way, the look still on")
            wait(10_000)
            assertTrue("h-lantern" in net["kit"].view.lookedUp, "$way, the look is over")
            net["kit"].said.filterIsInstance<CampSaid.NotSending>().map { it.name }
        }
        assertEquals(mapOf("another Camp" to listOf("rook"), "the same Camp again" to listOf("wren"), "a new host" to listOf("auk"), "hosted here" to emptyList(), "sent by then" to emptyList()), said)
    }

    @Test
    fun `each song missing is said once in a new stay by its own look whatever a look left from the stay before does`() = runTest {
        val rooks: suspend (Net) -> Unit = {
            it["rook"].player.now = playing
            assertTrue(it["rook"].camp.start(listOf("f-kit"), CampSettings(autoSend = false)))
            runCurrent()
            assertTrue(it["kit"].camp.join(it["rook"].view.campId!!))
        }
        val slowLook: (Net) -> Unit = { it["kit"].player.copyMs = mapOf("h-lantern" to 5_000L) }
        val ways = mapOf<String, Triple<Boolean, (Net) -> Unit, suspend (Net) -> Unit>>(
            "another Camp" to Triple(false, slowLook, rooks),
            "the same Camp again" to Triple(false, slowLook) { assertTrue(it["kit"].camp.join(camp(it))) },
            // The first Camp's look is past its first song, its ask for it on the way, as Rook's looks for that song.
            "another Camp from an ask" to Triple(true, { it["kit"].link.slowTo["f-wren"] = 5_000 }) {
                slowLook(it)
                rooks(it)
            },
        )
        // The look left over ends before the new stay, as it begins (its own look not yet at the next song), or later.
        val gaps = (0L..4_000L step 250).toList()
        val said = ways.flatMap { (name, way) -> gaps.map { name to it to way } }.associate { (at, way) ->
            val (sends, before, goes) = way
            val net = camped(settings = CampSettings(autoSend = sends), members = listOf("kit")) {
                it["kit"].player.mine = emptyMap()
                before(it)
            }
            val kit = net["kit"]
            val told = kit.said.filterIsInstance<CampSaid.NotSending>()
            backgroundScope.launch { kit.camp.leave() }
            wait(at.second)
            assertEquals(told, kit.said.filterIsInstance<CampSaid.NotSending>(), "$at, between the stays")
            goes(net)
            wait(4_000)
            // The look left over has ended by now; the new stay's own is still on.
            val early = "h-lantern" in kit.view.lookedUp
            wait(10_000)
            at to (early to kit.said.filterIsInstance<CampSaid.NotSending>().drop(told.size).map { it.name })
        }
        val hosts = mapOf("another Camp" to "rook", "the same Camp again" to "wren", "another Camp from an ask" to "rook")
        assertEquals(emptyMap(), said.filter { (at, heard) -> heard != (false to List(2) { hosts.getValue(at.first) }) }, "a look over early, or not each song once")
    }

    @Test
    fun `a look that reads the disk as its stay ends says nothing in the new stay of the same Camp`() = runTest {
        val net = camped(settings = CampSettings(autoSend = false), members = listOf("kit")) {
            it["kit"].player.mine = emptyMap()
            it["kit"].files.looksMs = 5_000
        }
        val kit = net["kit"]
        assertTrue(kit.camp.leave())
        assertTrue(kit.camp.join(camp(net)))
        val said = listOf(4_900L, 10_000L).map {
            wait(it)
            kit.said.filterIsInstance<CampSaid.NotSending>().map { told -> told.name }
        }
        assertEquals(listOf(emptyList(), listOf("wren", "wren")), said, "the looks left over ended, and the new stay's own")
    }

    @Test
    fun `a host that sends no songs is named once for a song though its state comes again and a new host goes on with it`() = runTest {
        val net = camped(settings = CampSettings(autoSend = false), members = listOf("auk", "kit")) { it["auk"].player.mine = it["wren"].player.mine }
        val kit = net["kit"]
        assertEquals(listOf("wren"), kit.said.filterIsInstance<CampSaid.NotSending>().map { it.name })
        net["wren"].camp.changeRules(CampSettings(autoSend = false, membersAdd = true))
        wait(2_000)
        assertTrue(kit.view.state!!.membersAdd, "its state came again")
        assertTrue(net["wren"].camp.leave(handTo = "f-auk"))
        wait(10_000)
        assertEquals(Triple("f-auk", "h-lantern", listOf("wren")), Triple(kit.view.hostId, kit.view.state?.hash, kit.said.filterIsInstance<CampSaid.NotSending>().map { it.name }))
        // The lantern ended and the bell plays: the ferry is next, and not here either.
        wait(150_000)
        assertEquals(listOf("wren", "auk"), kit.said.filterIsInstance<CampSaid.NotSending>().map { it.name }, "the next song missing")
    }

    @Test
    fun `a member back from a freeze reads what came meanwhile before it asks for a song again`() = runTest {
        for (lost in listOf(0, 1)) {
            val net = camped(members = listOf("kit"), iphones = setOf("kit")) {
                it.cards("wren")
                it["wren"].files.sendsLost = lost
            }
            assertEquals(1, asked(net))
            net.freeze("kit")
            wait(2 * Camp.NEED_AGAIN_MS)
            net.thaw("kit")
            wait(3_000)
            assertEquals(1 + lost, asked(net), "$lost cards lost")
            wait(Huddle.UNDO_MS)
            assertEquals(listOf("h-lantern"), net["kit"].files.fetched.map { it.first.hash }, "$lost cards lost")
            wait(5 * Camp.NEED_AGAIN_MS)
            assertEquals(1 + lost, asked(net), "$lost cards lost")
        }
    }

    @Test
    fun `a member who left asks for nothing more`() = runTest {
        val net = camped(members = listOf("kit"))
        assertEquals(1, asked(net))
        assertTrue(net["kit"].camp.leave())
        wait(5 * Camp.NEED_AGAIN_MS)
        assertEquals(1, asked(net))
    }

    @Test
    fun `a member asks no more for a song the Camp has played past`() = runTest {
        val net = camped(members = listOf("kit"))
        assertEquals(1, asked(net))
        net["wren"].camp.control(CampAction.NEXT)
        wait(2_000)
        assertEquals("h-bell", net["kit"].view.state!!.hash)
        wait(5 * Camp.NEED_AGAIN_MS)
        assertEquals(1, asked(net))
        assertEquals(3, asked(net, "h-ferry"), "the next one is asked for in its place")
    }

    @Test
    fun `a member who lacks every song asks for the one playing and the next one and never more than those at once`() = runTest {
        val net = camped(members = listOf("kit")) { it["kit"].player.mine = emptyMap() }
        val asks = { listOf("h-lantern", "h-bell", "h-ferry").map { asked(net, it) } }
        assertEquals(listOf(1, 1, 0), asks())
        repeat(6 * (Camp.NEED_AGAIN_MS / 1_000).toInt()) {
            val before = asks().sum()
            wait(1_000)
            assertTrue(asks().sum() - before <= 2, "${asks().sum() - before} asks in one second")
        }
        assertEquals(listOf(3, 3, 0), asks())
    }

    @Test
    fun `a song file that comes after this phone left the Camp or after it ended is not fetched`() = runTest {
        // Grok review of fx14: the Camp's id stays after Leave and End, so a late card downloaded a whole song nothing deletes.
        val net = camped(members = listOf("kit", "auk"))
        val file = SongFile("h-lantern", "flac", "f".repeat(22), "files.example", 30_000_000, 30, 1, campId = camp(net))
        net["kit"].camp.leave()
        runCurrent()
        net["kit"].camp.received(friendOf("wren"), share(file))
        net["wren"].camp.end()
        runCurrent()
        assertEquals(CampPhase.ENDED, net["auk"].view.phase)
        net["auk"].camp.received(friendOf("wren"), share(file))
        assertTrue(net["kit"].files.fetched.isEmpty())
        assertTrue(net["auk"].files.fetched.isEmpty())
    }

    @Test
    fun `a Camp started with Friends can keep the songs off says so in every state also once it is handed over`() = runTest {
        val net = camped(members = listOf("kit", "auk"), settings = CampSettings(membersKeep = false))
        assertFalse(net["wren"].view.state!!.membersKeep)
        assertFalse(net.states("kit").first().membersKeep)
        net["wren"].camp.leave(handTo = "f-kit")
        advanceTimeBy(200)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        assertFalse(net.states("auk").last().membersKeep, "the new host keeps the old host's choice")
    }

    @Test
    fun `a member keeps the Camp's songs as they answered as last time till they answer and a change from the next song`() = runTest {
        // fx14: "Keep this Camp's songs on your phone?", once per join; its default is the last answer.
        val net = camped(members = listOf("kit"))
        val kit = net["kit"]
        val file = SongFile("h-lantern", "flac", "f".repeat(22), "files.example", 30_000_000, 30, 1, campId = camp(net))
        assertNull(kit.view.keep, "not answered yet")
        net.keeps["kit"] = false
        kit.camp.received(friendOf("wren"), share(file))
        kit.camp.keep(true)
        assertEquals(true, kit.view.keep)
        kit.camp.received(friendOf("wren"), share(file.copy(hash = "h-bell", fileId = "g".repeat(22))))
        // A full disk only streams, as before (fx12): not a temporary copy by choice.
        kit.files.room = false
        kit.camp.received(friendOf("wren"), share(file.copy(hash = "h-ferry", fileId = "n".repeat(22))))
        kit.files.room = true
        kit.camp.keep(false)
        kit.camp.received(friendOf("wren"), share(file.copy(hash = "h-moss", fileId = "m".repeat(22))))
        assertEquals(listOf(CampFetch.TEMPORARY, CampFetch.KEEP, CampFetch.STREAM, CampFetch.TEMPORARY), kit.files.fetched.map { it.second })
        // Joined again: asked again.
        kit.camp.leave()
        runCurrent()
        assertTrue(kit.camp.join(camp(net)))
        assertNull(kit.view.keep)
        // A card from before the first state (whether the host lets members keep songs not known yet): temporary (Grok).
        net.keeps["kit"] = true
        kit.camp.received(friendOf("wren"), share(file.copy(hash = "h-reed", fileId = "r".repeat(22))))
        assertEquals(CampFetch.TEMPORARY, kit.files.fetched.last().second)
        // The host answers nothing: its own songs play from its phone.
        net["wren"].camp.keep(false)
        assertNull(net["wren"].view.keep)
    }

    @Test
    fun `a phone that leaves the Camp or whose Camp ends lets go of the songs streamed for it`() = runTest {
        val net = camped(members = listOf("kit", "auk"))
        assertEquals(listOf(0, 0, 0), listOf("wren", "kit", "auk").map { net[it].files.ended })
        net["kit"].camp.leave()
        advanceTimeBy(200)
        assertEquals(1, net["kit"].files.ended)
        assertEquals(0, net["auk"].files.ended)
        net["wren"].camp.end()
        runCurrent()
        assertEquals(CampPhase.ENDED, net["auk"].view.phase)
        assertEquals(1, net["auk"].files.ended)
        assertEquals(1, net["wren"].files.ended)
    }

    @Test
    fun `a hand-over to a member who left a moment ago keeps the Camp the host's never ends it for everyone`() = runTest {
        // The 4.2 release review's finding 9 (fx17): Leave's heirs are the last state's members, while a LEAVE takes one out
        // at once and the state saying so goes out a little later. A Hand over in between ended the Camp for everyone, and
        // the toast said it was handed over.
        val net = camped()
        net["kit"].camp.leave()
        runCurrent()
        assertEquals(listOf("kit", "auk"), net["wren"].view.state!!.members.map { it.name }, "the sheet still lists Kit")

        assertFalse(net["wren"].camp.leave(handTo = "f-kit"))
        assertEquals(listOf(false, true), listOf("f-kit", "f-auk").map { net["wren"].camp.has(it) })
        advanceTimeBy(200)
        assertEquals(CampPhase.HOSTING, net["wren"].view.phase)
        assertEquals(CampPhase.LISTENING, net["auk"].view.phase)
        assertTrue(net.signals(CampSignalType.END).isEmpty())
        assertTrue(net.signals(CampSignalType.HAND_OVER).isEmpty())
        // To a member still there, as before.
        assertTrue(net["wren"].camp.leave(handTo = "f-auk"))
        advanceTimeBy(200)
        assertEquals(CampPhase.HOSTING, net["auk"].view.phase)
    }

    @Test
    fun `Leave with a hand-over makes the chosen member host who invites the old host back and the others hear who hosts now`() = runTest {
        val net = camped()
        val host = net["wren"]
        host.camp.leave(handTo = "f-kit")
        assertEquals(CampPhase.LEFT, host.view.phase)
        assertTrue(host.link.holds.single().isCancelled)
        advanceTimeBy(200)
        assertEquals(1, net.signals(CampSignalType.HAND_OVER, to = "kit").size)
        val kit = net["kit"]
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        assertFalse(kit.view.ownQueue, "the new host plays the Camp's timeline, not a queue of its own")
        assertTrue(CampSaid.HostingNow(null) in kit.said)
        // The new host keeps the old host's settings and the timeline, one change on.
        val handed = net.states("auk").last()
        assertEquals(listOf("auk"), handed.members.map { it.name })
        assertEquals(campPlace(net.states("auk").first { it.seq < handed.seq }, handed.serverMs)!!.song, campPlace(handed, handed.serverMs)!!.song)
        assertEquals("f-kit", net["auk"].view.hostId)
        assertTrue(CampSaid.HostingNow("kit") in net["auk"].said)
        assertEquals(CampPhase.INVITED, host.view.phase)
        assertEquals("f-kit", host.view.invites.single().hostId)
    }

    /** [name]'s own name for [friend], as Huddle.rename keeps it. */
    private fun Net.rename(name: String, friend: String, to: String) =
        change(name) { it.copy(friends = it.friends.map { one -> if (one.id == "f-$friend") one.copy(rename = to) else one }) }

    @Test
    fun `a Camp's list names people as they named themselves or by the stand-in the host keeps for them`() = runTest {
        val net = camped { net ->
            net.rename("wren", "kit", "Captain")
            net.change("wren") { it.copy(friends = it.friends.map { one -> if (one.id == "f-auk") one.copy(taken = "auk 2", rename = "Boss") else one }) }
        }
        listOf("kit", "auk").forEach { assertEquals(setOf("kit", "auk 2"), net.from("wren", it).flatMap { state -> state.members.map { member -> member.name } }.toSet(), "every list $it got") }
    }

    @Test
    fun `a member's new name while in a Camp reaches its list`() = runTest {
        val net = camped()
        net.rename("wren", "kit", "Captain")
        net.change("wren") { it.copy(friends = it.friends.map { one -> if (one.id == "f-kit") one.copy(name = "Kestrel") else one }) }
        wait(2_000)
        assertEquals(listOf("Kestrel", "auk"), net.states("auk").last().members.map { it.name })
    }

    @Test
    fun `a member that takes a Camp over lists the others as they named themselves whatever the old host's list called them`() = runTest {
        val net = camped()
        val kit = net["kit"]
        net.rename("kit", "auk", "Boss")
        val last = net.states("kit").last()
        val older = last.copy(id = "m-older", seq = last.seq + 1, members = last.members.map { if (it.self == "s-auk") it.copy(name = "Mate") else it })
        kit.camp.received(net.friend("kit", "wren"), older)
        runCurrent()
        assertEquals(listOf("kit", "Mate"), kit.view.state!!.members.map { it.name })
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(1_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        assertEquals(setOf("auk"), net.from("kit", "auk").flatMap { state -> state.members.map { it.name } }.toSet())
    }

    @Test
    fun `the host's own words call its members what the host does and nothing it sends does`() = runTest {
        val net = camped { net ->
            net.rename("wren", "kit", "Captain")
            net.rename("wren", "rook", "Cook")
        }
        val (wren, kit) = listOf(net["wren"], net["kit"])
        kit.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"), copperMoon.path to CampSong(bell, "h-copper"))
        wren.player.mine = wren.player.mine + mapOf("h-tin" to SongRef("/storage/emulated/0/Music/Mine/Tin Roof.mp3"), "h-copper" to SongRef("/storage/emulated/0/Music/Mine/Copper Moon.mp3"))
        assertTrue(kit.camp.askSkip())
        runCurrent()
        assertEquals("Captain", wren.view.asking?.name)
        assertTrue(CampSaid.AsksToSkip("Captain") in wren.said, "${wren.said}")
        kit.camp.bring(listOf("f-rook"))
        runCurrent()
        assertEquals(listOf(CampBring("f-kit", "Captain", "f-rook", "Cook")), wren.view.brings)
        assertEquals(CampSuggested.SENT, kit.camp.suggest(tinRoof))
        runCurrent()
        assertEquals("Captain", wren.view.suggestions.single().name)
        wren.camp.answerSuggestion(add = true)
        runCurrent()
        assertTrue(CampSaid.Added("Captain", ferry) in wren.said, "${wren.said}")
        assertTrue(wren.camp.changeRules(CampSettings(membersAdd = true)))
        wait(1_000)
        assertTrue(kit.camp.add(listOf(copperMoon)), "the rule has come to Kit")
        wait(1_000)
        assertTrue(CampSaid.Added("Captain", bell) in wren.said, "${wren.said}")
        assertEquals(emptyList(), net.sent.filter { sent -> listOf("Captain", "Cook").any { it in sent.message.toString() } })
    }

    @Test
    fun `a host silent for 60 s hands over to the longest-present member and only that one`() = runTest {
        val net = camped()
        net["wren"].link.online = false
        advanceTimeBy(59_000)
        assertEquals(CampPhase.LISTENING, net["kit"].view.phase)
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        assertEquals(CampPhase.LISTENING, net["auk"].view.phase)
        assertEquals("f-kit", net["auk"].view.hostId)
        assertFalse(net["auk"].view.waiting)
        assertTrue(CampSaid.HostingNow("kit") in net["auk"].said)
        // The Camp went on without its host: the same song and place.
        val now = net["auk"].camp.serverNow()!!
        val before = campPlace(net.states("auk").first(), now)!!
        val after = campPlace(net["auk"].view.state!!, now)!!
        assertEquals(before.song, after.song)
        assertTrue(abs(before.positionMs - after.positionMs) <= 5)
    }

    @Test
    fun `a host lists its listening members first each group in join order so one stepped out or quiet goes to the back Q14`() = runTest {
        val net = camped(listOf("kit", "auk", "rook"), v43 = setOf("wren", "kit", "auk", "rook"))
        fun names(to: String) = net.states(to).last().members.map { it.name }
        assertEquals(listOf("kit", "auk", "rook"), names("auk"))
        net["kit"].camp.stepOut(StepOut.OWN)
        wait(1_000)
        assertEquals(listOf("auk", "rook", "kit"), names("auk"))
        assertEquals(listOf("auk", "rook", "kit"), names("kit"))
        net["rook"].camp.stepOut(StepOut.OWN)
        wait(1_000)
        assertEquals(listOf("auk", "kit", "rook"), names("kit"), "the away ones in join order too")
        net["kit"].camp.rejoin()
        net["rook"].camp.rejoin()
        wait(1_000)
        assertEquals(listOf("kit", "auk", "rook"), names("rook"), "back in join order")
        // Auk's phone dies without Leave: quiet for three HEREs, it goes to the back.
        net["auk"].link.online = false
        wait(95_000)
        assertEquals(CampMemberState.STEPPED_OUT, net.listed("auk").state)
        assertEquals(listOf("kit", "rook", "auk"), names("kit"))
        assertEquals(listOf("kit", "rook", "auk"), net["wren"].view.state!!.members.map { it.name })
    }

    @Test
    fun `a member first on its list but stepped out of its own the list naming a listening member hosts 30 s after it would have if no one did Q14`() = runTest {
        val net = camped()
        val kit = net["kit"]
        val auk = net["auk"]
        // The host's phone dies, then Kit pauses: its STEP_OUT reaches no one, so both still list Kit first and listening.
        net["wren"].link.online = false
        kit.camp.paused()
        wait(Camp.HAND_OVER_MS + 5_000)
        assertEquals(CampPhase.STEPPED_OUT, kit.view.phase, "kit waits for a listener's take-over")
        assertEquals(listOf("kit", "auk"), kit.view.state!!.members.map { it.name })
        assertEquals(CampPhase.LISTENING, auk.view.phase, "auk is not first")
        wait(Camp.DEFER_MS)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        assertEquals(CampPhase.LISTENING, auk.view.phase)
        assertEquals("f-kit", auk.view.hostId)
    }

    @Test
    fun `a stepped-out first member that missed its host's reorder follows the listener that takes over and never hosts Q14`() = runTest {
        val net = camped()
        val kit = net["kit"]
        val auk = net["auk"]
        net["wren"].link.failStates["f-kit"] = 1_000
        kit.camp.paused()
        wait(1_000)
        assertEquals(listOf("auk", "kit"), auk.view.state!!.members.map { it.name }, "auk heard the new order")
        assertEquals(listOf("kit", "auk"), kit.view.state!!.members.map { it.name }, "kit holds the old one")
        net["wren"].link.online = false
        wait(Camp.HAND_OVER_MS + 2_000)
        assertEquals(CampPhase.HOSTING, auk.view.phase)
        assertEquals("f-auk", kit.view.hostId)
        assertEquals(CampPhase.STEPPED_OUT, kit.view.phase)
        wait(Camp.DEFER_MS + 10_000)
        assertEquals(CampPhase.HOSTING, auk.view.phase)
        assertEquals(CampPhase.STEPPED_OUT, kit.view.phase)
        assertTrue(net.sent.none { it.from == "kit" && it.message is Message.CampState }, "kit sent no state of its own")
    }

    @Test
    fun `a stepped-out first member whose list names no one listening takes over at 60 s as before Q14`() = runTest {
        val net = camped()
        val kit = net["kit"]
        kit.camp.paused()
        net["auk"].camp.paused()
        wait(1_000)
        assertEquals(listOf(CampMemberState.STEPPED_OUT, CampMemberState.STEPPED_OUT), kit.view.state!!.members.map { it.state })
        assertEquals(listOf("kit", "auk"), kit.view.state!!.members.map { it.name })
        net["wren"].link.online = false
        wait(Camp.HAND_OVER_MS + 2_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        assertEquals("f-kit", net["auk"].view.hostId)
    }

    @Test
    fun `a take-over keeps its host's listening-first order as the new join order Q14`() = runTest {
        val net = camped(listOf("kit", "auk", "rook"), v43 = setOf("wren", "kit", "auk", "rook"))
        val kit = net["kit"]
        val auk = net["auk"]
        kit.camp.paused()
        wait(1_000)
        assertEquals(listOf("auk", "rook", "kit"), auk.view.state!!.members.map { it.name })
        net["wren"].link.online = false
        wait(Camp.HAND_OVER_MS + 2_000)
        assertEquals(CampPhase.HOSTING, auk.view.phase)
        assertEquals("f-auk", kit.view.hostId)
        // Kit back: listening again, after Rook now, as Wren's last list had them.
        kit.camp.played()
        wait(1_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertEquals(listOf(CampMember("rook", CampMemberState.LISTENING, "s-rook", meets = true), CampMember("kit", CampMemberState.LISTENING, "s-kit", meets = true)), auk.view.state!!.members.map { it.copy(getting = false, controls = false) })
        assertEquals(listOf("rook", "kit"), net.states("rook").last().members.map { it.name })
    }

    @Test
    fun `a listener silent for over a HERE period still listed listening goes behind the ones on time so one on time takes over Q14 3 members`() = runTest {
        // Grok round 1, P2: a silent listener in front blocked every take-over until it was listed away.
        val net = camped(listOf("kit", "auk", "rook"), v43 = setOf("wren", "kit", "auk", "rook"))
        net["kit"].camp.paused()
        wait(1_000)
        assertEquals(listOf("auk", "rook", "kit"), net["wren"].view.state!!.members.map { it.name })
        // Auk's phone dies without Leave: its last HERE between 55 and 85 s old, one 30 s period and three.
        net["auk"].link.online = false
        wait(55_000)
        assertEquals(listOf("rook", "kit", "auk"), net.states("rook").last().members.map { it.name })
        assertEquals(CampMemberState.LISTENING, net.listed("auk").state, "not shown away yet")
        net["wren"].link.online = false
        wait(Camp.HAND_OVER_MS + 2_000)
        assertEquals(CampPhase.HOSTING, net["rook"].view.phase)
        assertEquals("f-rook", net["kit"].view.hostId)
    }

    @Test
    fun `a listener silent for over a HERE period still listed listening goes behind the ones on time so one on time takes over Q14 9 members`() = runTest {
        // A 90 s HERE period: listed away only at 270 s, past GONE_MS.
        val members = listOf("kit", "rook", "juniper", "bramble", "fennel", "quill", "sable", "thistle", "moss")
        val net = camped(members, v43 = setOf("wren") + members)
        net["kit"].camp.paused()
        wait(1_000)
        net["rook"].link.online = false
        // Its last HERE between 150 and 240 s old.
        wait(150_000)
        assertEquals(listOf("juniper", "bramble", "fennel", "quill", "sable", "thistle", "moss", "kit", "rook"), net.states("juniper").last().members.map { it.name })
        assertEquals(CampMemberState.LISTENING, net.listed("rook").state, "not shown away yet")
        net["wren"].link.online = false
        wait(Camp.HAND_OVER_MS + 2_000)
        assertEquals(CampPhase.HOSTING, net["juniper"].view.phase)
        assertEquals("f-juniper", net["moss"].view.hostId)
        assertEquals("f-juniper", net["kit"].view.hostId)
    }

    @Test
    fun `a first member dying with its host still ends the Camp at GONE_MS and one dead long enough before to be listed away lets the second host T-A11-9 Q14`() = runTest {
        // T-A11-9 pinned R20 as it was: only the first member takes over. With the listening ones first, a member its host saw
        // go quiet no longer blocks the take-over; one gone at the same moment as its host still does.
        val members = listOf("kit", "auk", "rook")
        val net = camped(members, v43 = setOf("wren") + members)
        net["kit"].link.online = false
        net["wren"].link.online = false
        wait(Camp.GONE_MS + 5_000)
        assertEquals(CampPhase.ENDED, net["auk"].view.phase)
        assertEquals(CampPhase.ENDED, net["rook"].view.phase)
        assertTrue(net.sent.none { it.from != "wren" && it.message is Message.CampState }, "no one took over")
        val again = camped(members, v43 = setOf("wren") + members)
        again["kit"].link.online = false
        wait(95_000)
        assertEquals(listOf("auk", "rook", "kit"), again["wren"].view.state!!.members.map { it.name })
        again["wren"].link.online = false
        wait(Camp.HAND_OVER_MS + 2_000)
        assertEquals(CampPhase.HOSTING, again["auk"].view.phase)
        assertEquals("f-auk", again["rook"].view.hostId)
        wait(Camp.GONE_MS)
        assertEquals(CampPhase.HOSTING, again["auk"].view.phase)
        assertEquals(CampPhase.LISTENING, again["rook"].view.phase)
    }

    @Test
    fun `a member that heard nothing from the server itself for a while never takes the Camp over however long its host is silent fx3 item 6`() = runTest {
        // Council round 3 (Fable P2-3, a 4.3 rule): a member offline for 60 s took the Camp over with no way back, though
        // its host played on for everyone else.
        val net = camped()
        net["kit"].link.online = false
        advanceTimeBy(Camp.HAND_OVER_MS + 10_000)
        runCurrent()
        assertNotEquals(CampPhase.HOSTING, net["kit"].view.phase)
        assertTrue(net.sent.none { it.from == "kit" && it.message is Message.CampState }, "no state of kit's own")
        assertEquals(CampPhase.HOSTING, net["wren"].view.phase, "wren still hosts auk")
        assertEquals("f-wren", net["auk"].view.hostId)
    }

    @Test
    fun `a member that took the Camp over steps back to listening once it hears its host's newer state fx3 item 6`() = runTest {
        // Its host was only out of its reach: the host's Camp went on, its states newer than this phone's own.
        val net = camped()
        net["wren"].link.online = false
        advanceTimeBy(Camp.HAND_OVER_MS + 2_000)
        runCurrent()
        val kit = net["kit"]
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        net["wren"].link.online = true
        net["wren"].camp.changed(player = false)
        advanceTimeBy(Camp.COALESCE_MS + 100)
        runCurrent()
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertEquals("f-wren", kit.view.hostId)
        assertEquals(net.states("kit").last(), kit.view.state)
        // A host's state not newer than its own changes nothing.
        val again = camped()
        again["wren"].link.online = false
        advanceTimeBy(Camp.HAND_OVER_MS + 2_000)
        runCurrent()
        val old = again.states("kit").last()
        again["kit"].camp.received(friendOf("wren"), old.copy(seq = again["kit"].view.state!!.seq))
        runCurrent()
        assertEquals(CampPhase.HOSTING, again["kit"].view.phase)
    }

    @Test
    fun `a live host whose states stopped reaching one member keeps its Camp when that member takes it over and the member listens again one host fx3 item 9`() = runTest {
        // Lead, council round 3: the member's invite back demoted a host that was alive all along, while the member stepped
        // back on its newer state, and no one hosted.
        val net = camped()
        val wren = net["wren"]
        val kit = net["kit"]
        wren.link.failStates["f-kit"] = 1_000
        advanceTimeBy(Camp.HAND_OVER_MS + 2_000)
        runCurrent()
        assertEquals(CampPhase.HOSTING, kit.view.phase, "kit took over")
        assertEquals(1, net.signals(CampSignalType.INVITE, to = "wren").size, "kit's invite reached wren")
        assertEquals(CampPhase.HOSTING, wren.view.phase, "wren keeps its Camp")
        wren.link.failStates.clear()
        advanceTimeBy(Camp.HEARTBEAT_MS + 1_000)
        runCurrent()
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertEquals("f-wren", kit.view.hostId)
        assertEquals("f-wren", net["auk"].view.hostId)
        assertEquals(1, net.phones.values.count { it.view.phase == CampPhase.HOSTING }, "one host")
    }

    @Test
    fun `a host behind the member that took its Camp over asleep its states stopped is invited back as a member one host fx3 item 9`() = runTest {
        val net = camped()
        val wren = net["wren"]
        val kit = net["kit"]
        val seq = wren.view.state!!.seq
        // The member's invite back, newer than anything the host sent: the Camp went on without it.
        val invite = Message.CampSignal("i1", 1, camp(net), CampSignalType.INVITE, song = lantern, startedAt = 5, seq = seq + 1)
        wren.camp.received(friendOf("kit"), invite.copy(seq = seq))
        runCurrent()
        assertEquals(CampPhase.HOSTING, wren.view.phase, "an invite not newer than the host's own state: no demotion")
        assertEquals(0, wren.files.ended)
        wren.camp.received(friendOf("kit"), invite)
        runCurrent()
        assertEquals(CampPhase.INVITED, wren.view.phase)
        assertEquals(1, wren.files.ended, "the demoted host lets go of its Camp's songs (council r9)")
        assertEquals(CampPhase.LISTENING, kit.view.phase)
    }

    @Test
    fun `a member that took the Camp over while away on a Pause of its own steps back stepped out and Play brings it in fx3 item 6 Grok review`() = runTest {
        val net = camped()
        net["wren"].link.online = false
        advanceTimeBy(Camp.HAND_OVER_MS + 2_000)
        runCurrent()
        val kit = net["kit"]
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        kit.camp.paused()
        runCurrent()
        assertEquals(StepOut.PAUSED, kit.view.away)
        net["wren"].link.online = true
        net["wren"].camp.changed(player = false)
        advanceTimeBy(Camp.COALESCE_MS + 100)
        runCurrent()
        assertEquals(CampPhase.STEPPED_OUT, kit.view.phase)
        assertEquals(StepOut.PAUSED, kit.view.away)
        kit.camp.played()
        runCurrent()
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertNull(kit.view.away)
    }

    @Test
    fun `a new host skips on the shared timeline and adds a song after earlier additions`() = runTest {
        val net = camped()
        net["wren"].camp.leave(handTo = "f-kit")
        advanceTimeBy(200)
        val kit = net["kit"]
        kit.camp.control(CampAction.NEXT)
        advanceTimeBy(200)
        assertEquals(bell, net.states("auk").last().song)
        assertTrue(net.states("auk").last().positionMs < 500, "from its start, sent within 150 ms")
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        val copper = SongRef("/storage/emulated/0/Music/Copper Moon.mp3")
        kit.player.songs = mapOf(tinRoof.path to CampSong(lantern, "h-tin"), copper.path to CampSong(lantern, "h-copper"))
        assertTrue(kit.camp.add(listOf(tinRoof)))
        assertTrue(kit.camp.add(listOf(copper)))
        advanceTimeBy(200)
        assertEquals(listOf("h-tin", "h-copper", "h-ferry"), net.states("auk").last().next.map { it.hash })
    }

    @Test
    fun `a member on their own music pauses and plays it as their own and only Rejoin brings them back`() = runTest {
        val net = camped(members = listOf("kit"))
        val kit = net["kit"]
        kit.camp.stepOut(StepOut.OWN)
        kit.camp.paused()
        kit.camp.played()
        advanceTimeBy(200)
        assertEquals(CampPhase.STEPPED_OUT, kit.view.phase)
        assertEquals(StepOut.OWN, kit.view.away)
        assertEquals(1, net.signals(CampSignalType.STEP_OUT, to = "wren").size)
        assertTrue(net.signals(CampSignalType.REJOIN).isEmpty())
    }

    @Test
    fun `the player follows the timeline while listening and as a host only on a handed-over timeline it is not away from`() {
        assertTrue(CampView(CampPhase.LISTENING).follows)
        assertFalse(CampView(CampPhase.JOINING).follows)
        assertFalse(CampView(CampPhase.STEPPED_OUT, away = StepOut.PAUSED).follows)
        assertFalse(CampView(CampPhase.HOSTING, ownQueue = true).follows)
        assertTrue(CampView(CampPhase.HOSTING, ownQueue = false).follows)
        assertFalse(CampView(CampPhase.HOSTING, ownQueue = false, away = StepOut.PAUSED).follows)
        assertFalse(CampView(CampPhase.ENDED).follows)
    }

    @Test
    fun `a host on a handed-over timeline pauses and plays other music as its own and Rejoin follows the timeline again`() = runTest {
        val net = camped()
        net["wren"].camp.leave(handTo = "f-kit")
        advanceTimeBy(200)
        val kit = net["kit"]
        kit.camp.paused()
        assertEquals(StepOut.PAUSED, kit.view.away)
        assertFalse(kit.view.follows)
        kit.camp.played()
        assertNull(kit.view.away)
        assertTrue(kit.view.follows)
        assertTrue(kit.player.jumps.isEmpty(), "its follower finds the Camp's place, not a jump in a queue of its own")
        // Play just for me: its own music's Pause and Play keep it away.
        kit.camp.stepOut(StepOut.OWN)
        kit.camp.paused()
        kit.camp.played()
        assertEquals(StepOut.OWN, kit.view.away)
        advanceTimeBy(15_500)
        assertTrue(net.states("auk").last().playing, "the Camp plays on for the others")
        kit.camp.rejoin()
        assertNull(kit.view.away)
        assertTrue(kit.view.follows)
    }

    @Test
    fun `the Camp shows a member filling in while a filler plays until it stops or the Camp is left`() = runTest {
        val net = camped(members = listOf("kit"))
        val kit = net["kit"]
        kit.camp.filling(true)
        assertTrue(kit.view.filling)
        kit.camp.filling(false)
        assertFalse(kit.view.filling)
        kit.camp.filling(true)
        kit.camp.leave()
        assertFalse(kit.view.filling)
    }

    @Test
    fun `the host's own Pause shows it away to every member also to one who joins meanwhile and its Play clears it`() = runTest {
        val net = camped(members = listOf("kit"))
        val host = net["wren"]
        host.camp.paused()
        runCurrent()
        assertTrue(net["kit"].view.hostAway)
        assertEquals(CampPhase.LISTENING, net["kit"].view.phase)
        assertTrue(host.camp.invite("f-rook"))
        runCurrent()
        assertTrue(net["rook"].camp.join(camp(net)))
        advanceTimeBy(600)
        assertEquals(CampPhase.LISTENING, net["rook"].view.phase)
        assertTrue(net["rook"].view.hostAway)
        host.camp.played()
        runCurrent()
        assertFalse(net["kit"].view.hostAway)
        assertFalse(net["rook"].view.hostAway)
    }

    @Test
    fun `a member asks for the song after the one playing on the timeline now not after the state's first`() = runTest {
        val net = camped(members = listOf("kit"))
        val kit = net["kit"]
        // A state from 300 s ago at the lantern's start: the bell (Kit's own) plays now, and the ferry is next.
        kit.camp.received(friendOf("wren"), state(seq = 99, serverMs = SERVER + currentTime - 300_000).copy(campId = camp(net)))
        runCurrent()
        assertEquals(listOf("h-lantern", "h-ferry"), net.signals(CampSignalType.NEED, to = "wren").map { (it.message as Message.CampSignal).hash })
    }

    @Test
    fun `while the host is away a skip and an addition change the Camp's timeline and the host follows that timeline after`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
        val host = net["wren"]
        host.camp.paused()
        runCurrent()
        net["kit"].camp.control(CampAction.NEXT)
        advanceTimeBy(200)
        assertEquals(bell, net.states("kit").last().song)
        assertTrue(net.states("kit").last().positionMs < 500, "from its start")
        assertTrue(host.player.controls.isEmpty(), "the host's paused player is left alone")
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        host.player.songs = mapOf(tinRoof.path to CampSong(lantern, "h-tin"))
        assertTrue(host.camp.add(listOf(tinRoof)))
        advanceTimeBy(200)
        assertEquals(listOf("h-tin", "h-ferry"), net.states("kit").last().next.map { it.hash })
        assertTrue(host.player.playedNext.isEmpty())
        host.camp.played()
        runCurrent()
        assertNull(host.view.away)
        assertFalse(host.view.ownQueue, "the Camp's timeline leads the host now")
        assertTrue(host.view.follows)
        assertTrue(host.player.jumps.isEmpty())
    }

    @Test
    fun `the host's player paused before its Pause is heard is no pause of the Camp and a Camp started on a paused player plays`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        val host = net["wren"]
        host.player.now = playing.copy(playing = false)
        assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        assertEquals(listOf<Pair<CampAction, Long?>>(CampAction.PLAY to null), host.player.controls)
        assertTrue(host.view.state!!.playing)
        net["kit"].camp.join(camp(net))
        advanceTimeBy(2_000)
        // The host's player pauses; its Pause is not heard yet when the heartbeat goes.
        host.player.now = host.player.now!!.copy(playing = false)
        advanceTimeBy(15_000)
        val beat = net.states("kit").last()
        assertTrue(beat.playing, "the Camp plays on its timeline")
        assertTrue(campPlace(beat, beat.serverMs)!!.positionMs > 60_000 + 15_000)
    }

    @Test
    fun `a change while the host's state is on its way goes in a state right after it not at the heartbeat`() = runTest {
        val net = camped(members = listOf("kit"))
        val host = net["wren"]
        host.link.slowMs = 1_000
        host.camp.control(CampAction.SEEK, 100_000)
        advanceTimeBy(500)
        host.camp.control(CampAction.SEEK, 150_000)
        advanceTimeBy(3_000)
        val last = net.states("kit").last()
        assertTrue(campPlace(last, last.serverMs)!!.positionMs >= 150_000)
    }

    @Test
    fun `the host changes who controls adding and sending while the Camp runs members hear it at once and only the host can`() = runTest {
        val net = camped()
        val host = net["wren"]
        host.camp.changeRules(CampSettings(CampControl.EVERYONE, membersAdd = true, autoSend = false))
        // The host's own Camp screen shows it before the state goes.
        assertEquals(CampControl.EVERYONE, host.view.state!!.control)
        assertTrue(host.view.state!!.membersAdd)
        assertFalse(host.view.state!!.autoSend)
        advanceTimeBy(200)
        val heard = net.states("kit").last()
        assertEquals(CampControl.EVERYONE, heard.control)
        assertTrue(heard.membersAdd)
        assertFalse(heard.autoSend)
        assertEquals(CampControl.EVERYONE, net["kit"].view.state!!.control)
        // Everyone controls now: a member's Next moves the Camp.
        net["kit"].camp.control(CampAction.NEXT)
        runCurrent()
        assertEquals("h-bell", host.view.state!!.hash)
        // A member cannot change them.
        net["kit"].camp.changeRules(CampSettings())
        advanceTimeBy(200)
        assertEquals(CampControl.EVERYONE, net["kit"].view.state!!.control)
        assertEquals(CampControl.EVERYONE, net.states("auk").last().control)
        // Back to Only I control: a member's control is not heard.
        host.camp.changeRules(CampSettings())
        advanceTimeBy(200)
        net["kit"].camp.control(CampAction.NEXT)
        runCurrent()
        assertEquals("h-bell", host.view.state!!.hash)
    }

    @Test
    fun `the host's state names who added each song the host its own with its favourites a member theirs as their add told 4_3`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(membersAdd = true), now = playing.copy(favourite = true, next = listOf(CampSong(bell, "h-bell", favourite = true), CampSong(ferry, "h-ferry"))))
        val host = net["wren"]
        val kit = net["kit"]
        // The host's queue: each song the host's, a favourite of its own as its player tells, from the first state on.
        val own = net.states("kit").first()
        assertEquals("s-wren", own.by)
        assertTrue(own.favourite)
        assertEquals(listOf(CampSong(bell, "h-bell", "s-wren", true), CampSong(ferry, "h-ferry", "s-wren")), own.next.map { it.copy(id = null) })
        // Kit adds one of their favourites: their add tells it, and the host's state names Kit, whatever the host thinks of it.
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        kit.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin", favourite = true))
        host.player.mine = host.player.mine + ("h-tin" to SongRef("/storage/emulated/0/Music/Mine/Tin Roof.mp3"))
        assertTrue(kit.camp.add(listOf(tinRoof)))
        runCurrent()
        assertTrue((net.signals(CampSignalType.ADD, to = "wren").single().message as Message.CampSignal).favourite)
        advanceTimeBy(200)
        assertEquals(listOf(CampSong(tin, "h-tin", "s-kit", true), CampSong(bell, "h-bell", "s-wren", true), CampSong(ferry, "h-ferry", "s-wren")), net.states("kit").last().next.map { it.copy(id = null) })
        assertEquals(net.states("kit").last().next, kit.view.state!!.next)
    }

    @Test
    fun `a member's add the host waits a file for keeps who added it and their heart 4_3`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(membersAdd = true))
        val host = net["wren"]
        val copper = SongRef("/storage/emulated/0/Music/Copper Moon.mp3")
        net["kit"].player.songs = mapOf(copper.path to CampSong(ferry, "h-copper", favourite = true))
        assertTrue(net["kit"].camp.add(listOf(copper)))
        runCurrent()
        assertEquals(listOf("h-bell", "h-ferry"), host.view.state!!.next.map { it.hash })
        // The file Kit sent arrives: it goes in, and the host's state names Kit with their heart.
        host.files.here["h-copper"] = SongRef("/storage/emulated/0/Music/Camp/Copper Moon.mp3")
        advanceTimeBy(2_000)
        assertEquals(CampSong(ferry, "h-copper", "s-kit", true), net.states("kit").last().next.first().copy(id = null))
    }

    @Test
    fun `a member's Next shows the next song's adder and their heart at once 4_3`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        kit.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin", favourite = true))
        net["wren"].player.mine = net["wren"].player.mine + ("h-tin" to SongRef("/storage/emulated/0/Music/Mine/Tin Roof.mp3"))
        assertTrue(kit.camp.add(listOf(tinRoof)))
        runCurrent()
        net["wren"].player.now = playing.copy(next = listOf(CampSong(tin, "h-tin")) + playing.next)
        net["wren"].camp.changed()
        advanceTimeBy(200)
        kit.camp.control(CampAction.NEXT)
        val shown = kit.view.state!!
        assertEquals(Triple("h-tin", "s-kit", true), Triple(shown.hash, shown.by, shown.favourite))
    }

    @Test
    fun `a new host's timeline keeps who added each song its own additions its own a member's theirs and a skip takes it along 4_3`() = runTest {
        val net = camped(members = listOf("kit", "juniper"), settings = CampSettings(membersAdd = true))
        net["wren"].camp.leave(handTo = "f-kit")
        advanceTimeBy(200)
        val kit = net["kit"]
        assertEquals(listOf("s-wren", "s-wren"), net.states("juniper").last().next.map { it.by }, "the old host's songs stay the old host's")
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        val copper = SongRef("/storage/emulated/0/Music/Copper Moon.mp3")
        kit.player.songs = mapOf(tinRoof.path to CampSong(lantern, "h-tin", favourite = true))
        net["juniper"].player.songs = mapOf(copper.path to CampSong(ferry, "h-copper", favourite = true))
        kit.player.mine = kit.player.mine + ("h-copper" to SongRef("/storage/emulated/0/Music/Copper Moon.mp3"))
        assertTrue(kit.camp.add(listOf(tinRoof)))
        assertTrue(net["juniper"].camp.add(listOf(copper)))
        advanceTimeBy(200)
        assertEquals(
            listOf(CampSong(lantern, "h-tin", "s-kit", true), CampSong(ferry, "h-copper", "s-juniper", true), CampSong(bell, "h-bell", "s-wren"), CampSong(ferry, "h-ferry", "s-wren")),
            net.states("juniper").last().next.map { it.copy(id = null) },
        )
        kit.camp.control(CampAction.NEXT)
        advanceTimeBy(200)
        val skipped = net.states("juniper").last()
        assertEquals("h-tin", skipped.hash)
        assertEquals("s-kit", skipped.by)
        assertTrue(skipped.favourite)
    }

    @Test
    fun `a member's other version of a Camp song is listed once and goes from the list once they chose Delete mine or Keep both`() = runTest {
        val net = Net(this, listOf("wren", "kit"))
        net["wren"].player.now = playing
        net["wren"].camp.start(listOf("f-kit"), CampSettings())
        runCurrent()
        val kit = net["kit"]
        val theirs = SongRef("/storage/emulated/0/Music/Paper Lantern (Live).mp3")
        kit.player.others = mapOf("h-lantern" to theirs)
        kit.camp.join(camp(net))
        advanceTimeBy(2_000)
        assertEquals(mapOf("h-lantern" to theirs), kit.view.duplicates)
        kit.camp.settled("h-lantern")
        assertEquals(emptyMap<String, SongRef>(), kit.view.duplicates)
        // The next states do not list it again.
        advanceTimeBy(16_000)
        assertEquals(emptyMap<String, SongRef>(), kit.view.duplicates)
    }

    @Test
    fun `an ask to skip is for the song asked about gone once another plays so Skip no longer skips`() = runTest {
        val net = camped(members = listOf("kit"))
        val host = net["wren"]
        net["kit"].camp.askSkip()
        runCurrent()
        assertEquals(CampSong(lantern, "h-lantern"), host.view.asking!!.song)
        // The host's song moves on before it answers.
        host.camp.control(CampAction.NEXT)
        advanceTimeBy(200)
        assertNull(host.view.asking)
        host.camp.answerSkip(true)
        assertEquals("h-bell", host.view.state!!.hash)
        // The song ends with no new state yet (5 s left when asked): Skip does not skip the next one either.
        advanceTimeBy(bell.durationMs - 5_200)
        net["kit"].camp.askSkip()
        runCurrent()
        advanceTimeBy(6_000)
        assertNotNull(host.view.asking)
        host.camp.answerSkip(true)
        assertEquals("h-ferry", campPlace(host.view.state!!, host.camp.serverNow()!!)!!.hash)
        assertNull(host.view.asking)
    }

    @Test
    fun `Listen on my own Play just for me and Ask to skip say whether they did anything never before a join or after the end`() = runTest {
        val net = camped(members = listOf("kit"))
        val kit = net["kit"]
        // Rook was never invited.
        assertFalse(net["rook"].camp.stepOut(StepOut.OWN))
        assertFalse(net["rook"].camp.askSkip())
        assertTrue(kit.camp.askSkip())
        assertTrue(kit.camp.stepOut(StepOut.PAUSED))
        // Play just for me while paused: own music, which Play then keeps (no rejoin).
        assertTrue(kit.camp.stepOut(StepOut.OWN))
        kit.camp.played()
        runCurrent()
        assertEquals(CampPhase.STEPPED_OUT, kit.view.phase)
        assertEquals(StepOut.OWN, kit.view.away)
        net["wren"].camp.end()
        runCurrent()
        assertEquals(CampPhase.ENDED, kit.view.phase)
        assertFalse(kit.camp.stepOut(StepOut.OWN))
        assertFalse(kit.camp.askSkip())
    }

    // The social side (4.5): cues, dedications, suggestions, skip votes and moments

    /** [name]'s friend [friend] as [name]'s phone knows them. */
    private fun Net.friend(name: String, friend: String): Friend = this[name].state.friends.first { it.id == "f-$friend" }

    /** The moments of [type] [name]'s phone told, in order. */
    private inline fun <reified T : CampMoment> Net.moments(name: String): List<T> = this[name].moments.filterIsInstance<T>()

    @Test
    fun `a member's cue shows at once goes through the host to every member with who sent it once each and only a known code goes`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val id = camp(net)
        assertFalse(net["auk"].camp.cue("encore"))
        assertFalse(net["auk"].camp.cue("drink"), "a drink is its own toggle")
        assertTrue(net["auk"].camp.cue("riff"))
        runCurrent()
        assertEquals(listOf(CampMoment.Said(id, "s-auk", "riff")), net.moments<CampMoment.Said>("auk"))
        wait(1_500)
        val react = net.sent.single { it.message is Message.CampReact }
        assertEquals("auk" to "wren", react.from to react.to)
        assertEquals(listOf("riff" to null), (react.message as Message.CampReact).cues.map { it.code to it.self })
        listOf("wren", "auk", "kit").forEach { assertEquals(listOf(CampMoment.Said(id, "s-auk", "riff")), net.moments<CampMoment.Said>(it), it) }
        assertTrue(net.states("kit").any { state -> state.cues.any { it.code == "riff" && it.self == "s-auk" } })
        assertTrue(net["kit"].view.state!!.cues.isEmpty(), "what a member keeps of a state carries none")
        assertTrue(net["rook"].moments.isEmpty())
    }

    /** Who moved the song as [name]'s phone told it (who moved): each mover, action, place and song's title. */
    private fun Net.moved(name: String): List<List<Any?>> = moments<CampMoment.Moved>(name).map { listOf(it.self, it.action, it.positionMs, it.song?.title) }

    @Test
    fun `a Next a seek a Previous and a pick from the Camp queue show on every other phone named by who did it never on their own who moved`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE))
        val auk = net["auk"]
        auk.camp.control(CampAction.NEXT)
        wait(3_000)
        auk.camp.control(CampAction.SEEK, 83_000)
        wait(3_000)
        auk.camp.control(CampAction.PREVIOUS)
        wait(3_000)
        assertTrue(auk.camp.pick("h-ferry", 0))
        wait(3_000)
        val told = listOf(
            listOf("s-auk", CampAction.NEXT, 0L, null),
            listOf("s-auk", CampAction.SEEK, 83_000L, null),
            // 83 s into Brass Bell, the Previous starts it again: its start, no song changed.
            listOf("s-auk", CampAction.SEEK, 0L, null),
            listOf("s-auk", null, 0L, "Night Ferry"),
        )
        assertEquals(told, net.moved("kit"))
        assertEquals(told, net.moved("wren"), "the host hears its members' moves")
        assertEquals(emptyList(), net.moved("auk"), "your own shows nothing")
        // Night Ferry, picked, is the last song: a Next there moves nothing (LAST) and names no one; the host's seek does.
        net["wren"].camp.control(CampAction.NEXT)
        wait(3_000)
        net["wren"].camp.control(CampAction.SEEK, 30_000)
        wait(3_000)
        assertEquals(listOf(listOf("s-wren", CampAction.SEEK, 30_000L, null)), net.moved("auk"))
        assertEquals(told + listOf(listOf("s-wren", CampAction.SEEK, 30_000L, null)), net.moved("kit"))
        assertEquals(told, net.moved("wren"))
        assertTrue(net["rook"].moments.isEmpty())
    }

    @Test
    fun `an older KJB member's Next a CONTROL with only the fields 4_6_0 and the first iPhone build send shows on the other phones named by them who moved`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE))
        // KJB 4.6.0 and the iPhone's first test build (80d820892) speak level 7 as this one does and write a CONTROL as this
        // one does (Cards.kt): Auk's holds what v4.6.0's control() puts in one (Camp.kt:2807 at v4.6.0) and nothing more, so
        // the host gets an older member's tap.
        net["auk"].camp.control(CampAction.NEXT)
        wait(3_000)
        val tap = net.signals(CampSignalType.CONTROL, to = "wren").single().message as Message.CampSignal
        assertEquals(Message.CampSignal(tap.id, tap.at, tap.campId, CampSignalType.CONTROL, action = tap.action, positionMs = tap.positionMs, seq = tap.seq, t = tap.t, a = tap.a, face = tap.face), tap)
        assertEquals<Message?>(tap, Messages.decode(Messages.encode(tap)))
        assertEquals(listOf(listOf("s-auk", CampAction.NEXT, 0L, null)), net.moved("kit"))
        assertEquals(listOf(listOf("s-auk", CampAction.NEXT, 0L, null)), net.moved("wren"))
    }

    @Test
    fun `a member's scrub shows once where it ended and a song change shows over a seek right before or after it who moved`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE))
        val auk = net["auk"]
        listOf(30_000L, 60_000L, 90_000L).forEach {
            auk.camp.control(CampAction.SEEK, it)
            wait(500)
        }
        wait(3_000)
        assertEquals(listOf(listOf("s-auk", CampAction.SEEK, 90_000L, null)), net.moved("kit"))
        auk.camp.control(CampAction.NEXT)
        wait(700)
        auk.camp.control(CampAction.SEEK, 20_000)
        wait(3_000)
        assertEquals(listOf("s-auk", CampAction.NEXT, 0L, null), net.moved("kit").drop(1).single())
        auk.camp.control(CampAction.SEEK, 40_000)
        wait(700)
        auk.camp.control(CampAction.NEXT)
        wait(3_000)
        assertEquals(listOf("s-auk", CampAction.NEXT, 0L, null), net.moved("kit").drop(2).single())
        assertEquals(net.moved("kit"), net.moved("wren"))
    }

    @Test
    fun `two members' moves within the quiet both show in their order who moved`() = runTest {
        val net = camped(listOf("auk", "kit", "rook"), CampSettings(CampControl.EVERYONE))
        net["auk"].camp.control(CampAction.SEEK, 30_000)
        wait(700)
        net["kit"].camp.control(CampAction.NEXT)
        wait(3_000)
        val told = listOf(listOf("s-auk", CampAction.SEEK, 30_000L, null), listOf("s-kit", CampAction.NEXT, 0L, null))
        assertEquals(told, net.moved("rook"))
        assertEquals(told, net.moved("wren"))
    }

    @Test
    fun `a Previous in a song's first 3 s goes back a song and says so one later or on the first song starts it again and says that who moved`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE))
        val auk = net["auk"]
        // Paper Lantern, the first song, 60 s in.
        auk.camp.control(CampAction.PREVIOUS)
        wait(3_000)
        auk.camp.control(CampAction.NEXT)
        wait(3_000)
        auk.camp.control(CampAction.SEEK, 1_000)
        wait(500)
        auk.camp.control(CampAction.PREVIOUS)
        wait(3_000)
        assertEquals("h-lantern", campPlace(net["kit"].view.state!!, net["kit"].camp.serverNow()!!)!!.hash)
        val told = listOf(
            listOf("s-auk", CampAction.SEEK, 0L, null),
            listOf("s-auk", CampAction.NEXT, 0L, null),
            listOf("s-auk", CampAction.PREVIOUS, 0L, null),
        )
        assertEquals(told, net.moved("kit"))
        assertEquals(told, net.moved("wren"))
    }

    @Test
    fun `a move a phone's first state brings as it joins or heard while out on its own music never shows after the join or the Rejoin who moved`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        kit.camp.leave()
        runCurrent()
        net["auk"].camp.control(CampAction.NEXT)
        wait(600)
        val joined = net.states("kit").size
        assertTrue(kit.camp.join(camp(net)))
        wait(3_000)
        assertEquals("s-auk", net.states("kit")[joined].moved?.self, "its first state carried it")
        assertEquals(emptyList(), net.moved("kit"))
        kit.camp.stepOut(StepOut.OWN)
        advanceTimeBy(200)
        net["auk"].camp.control(CampAction.SEEK, 30_000)
        wait(600)
        val back = net.states("kit").size
        kit.camp.rejoin()
        wait(3_000)
        assertEquals(30_000L, net.states("kit")[back].moved?.positionMs, "the Rejoin's state carried it")
        assertEquals(emptyList(), net.moved("kit"))
        assertEquals(listOf(listOf("s-auk", CampAction.NEXT, 0L, null), listOf("s-auk", CampAction.SEEK, 30_000L, null)), net.moved("wren"))
    }

    @Test
    fun `a move still in its quiet as this phone leaves never shows after it who moved`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE))
        net["auk"].camp.control(CampAction.NEXT)
        repeat(40) { if (net.states("kit").none { it.moved != null }) advanceTimeBy(50) }
        assertTrue(net.states("kit").any { it.moved != null }, "Kit hears it first")
        advanceTimeBy(100)
        net["kit"].camp.leave()
        wait(3_000)
        assertEquals(emptyList(), net.moved("kit"))
        assertEquals(listOf(listOf("s-auk", CampAction.NEXT, 0L, null)), net.moved("wren"))
    }

    @Test
    fun `a tap the host refuses names no one and of two Nexts at once only the one that moved the Camp shows once on each phone who moved`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE))
        val auk = net["auk"]
        auk.link.slowMs = 1_000
        launch { auk.camp.control(CampAction.NEXT) }
        runCurrent()
        net["wren"].camp.changeRules(CampSettings(CampControl.HOST))
        wait(3_000)
        assertEquals(Timeline.Outcome.NOT_ALLOWED, net.from("wren", "auk").last().k?.outcome)
        listOf("wren", "kit").forEach { assertEquals(emptyList(), net.moved(it), it) }
        auk.link.slowMs = 0
        net["wren"].camp.changeRules(CampSettings(CampControl.EVERYONE))
        wait(3_000)
        auk.camp.control(CampAction.NEXT)
        net["kit"].camp.control(CampAction.NEXT)
        wait(3_000)
        assertEquals(1, net.moved("wren").size, "${net.moved("wren")}")
        val won = net.moved("wren").single()
        assertEquals(CampAction.NEXT, won[1])
        val (mover, other) = if (won[0] == "s-auk") "auk" to "kit" else "kit" to "auk"
        assertEquals("s-$mover", won[0])
        assertEquals(emptyList(), net.moved(mover))
        assertEquals(listOf(won), net.moved(other))
    }

    @Test
    fun `a skip the host lets a member have is the host's Next naming who asked and none once they left who moved`() = runTest {
        val net = camped(listOf("auk", "kit"))
        net["kit"].camp.askSkip()
        runCurrent()
        net["wren"].camp.answerSkip(true)
        wait(3_000)
        assertEquals("h-bell", campPlace(net["kit"].view.state!!, net["kit"].camp.serverNow()!!)!!.hash)
        listOf("auk", "kit").forEach { assertEquals(listOf(listOf("s-wren", CampAction.NEXT, 0L, null)), net.moved(it), it) }
        listOf("auk", "kit").forEach { assertEquals(listOf<String?>("s-kit"), net.moments<CampMoment.Moved>(it).map { moved -> moved.asked }, it) }
        assertEquals(emptyList(), net.moved("wren"))
        // Kit asks and leaves before the host says yes: the skip is the host's alone.
        wait(10_000)
        net["kit"].camp.askSkip()
        runCurrent()
        net["kit"].camp.leave()
        wait(1_000)
        net["wren"].camp.answerSkip(true)
        wait(3_000)
        assertEquals(listOf<String?>(null), net.moments<CampMoment.Moved>("auk").drop(1).map { it.asked })
        assertEquals("s-wren", net.moments<CampMoment.Moved>("auk").last().self)
    }

    @Test
    fun `a Next held for its song's file then a Previous by its mover folded by the host never shows the skip it took back who moved`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE))
        val wren = net["wren"]
        // The song after the one playing not hashed yet, its read longer than the test: Auk's Next is held.
        wren.player.songs = mapOf(tinSong.path to CampSong(ferry, "h-tin"))
        wren.player.songMs = mapOf(tinSong.path to 600_000L)
        val line = wren.camp.timeline!!
        val now = wren.camp.serverNow()!!
        val added = line.apply(Timeline.Command.Add(listOf(Timeline.Entry(0, ferry)), next = false), now, 0)
        wren.camp.putLine(added.apply(Timeline.Command.Move(line.nextId, added.entries.first { it.hash == "h-bell" }.id), now, 0), mapOf(line.nextId to tinSong))
        wait(5_000)
        net["auk"].camp.control(CampAction.NEXT)
        wait(500)
        net["auk"].camp.control(CampAction.PREVIOUS)
        wait(3_000)
        // The Previous goes on from the held Next: from Tin Roof back to the song before, the one playing, at its start, the
        // Next replaced. So a Previous to the others, never the skip.
        val (next, previous) = wren.camp.timeline!!.taps.takeLast(2)
        assertEquals(listOf(Timeline.Outcome.REPLACED, Timeline.Outcome.APPLIED), listOf(next.outcome, previous.outcome))
        assertEquals(listOf(next.target, line.current!!.entryId), listOf(previous.base, previous.target!!.entryId))
        assertEquals(listOf(listOf("s-auk", CampAction.PREVIOUS, 0L, null)), net.moved("kit"))
        assertEquals(emptyList(), net.moved("auk"))
    }

    /** Wren's Camp with Auk, Kit and Rook, all let control, whose next song's file takes [readMs] more to read. */
    private suspend fun TestScope.slowNext(readMs: Long): Net {
        val net = camped(listOf("auk", "kit", "rook"), CampSettings(CampControl.EVERYONE))
        val wren = net["wren"]
        wren.player.songs = mapOf(tinSong.path to CampSong(ferry, "h-tin"))
        wren.player.songMs = mapOf(tinSong.path to readMs)
        val line = wren.camp.timeline!!
        val now = wren.camp.serverNow()!!
        val added = line.apply(Timeline.Command.Add(listOf(Timeline.Entry(0, ferry)), next = false), now, 0)
        wren.camp.putLine(added.apply(Timeline.Command.Move(line.nextId, added.entries.first { it.hash == "h-bell" }.id), now, 0), mapOf(line.nextId to tinSong))
        return net
    }

    /** [slowNext], Auk's Next held for that song. */
    private suspend fun TestScope.heldNext(readMs: Long): Net {
        val net = slowNext(readMs)
        net["auk"].camp.control(CampAction.NEXT)
        wait(500)
        assertEquals(Timeline.Outcome.HELD, net["wren"].camp.timeline!!.taps.last().outcome)
        return net
    }

    @Test
    fun `a Next held for its song's file shows once as that song starts and states stop naming it 2 s on who moved`() = runTest {
        val net = heldNext(readMs = 8_000)
        // Later than a drag that goes with its Next, Auk drags the bar of the song they wait for: nothing moves yet.
        wait(2_000)
        val held = net["wren"].camp.timeline!!.taps.last()
        net["wren"].camp.received(net["wren"].state.friends.first { it.id == "f-auk" }, Message.CampSignal("tap-seek", 0, camp(net), CampSignalType.CONTROL, action = CampAction.SEEK, positionMs = 20_000, seq = 0, a = held.by.t, face = held.target))
        assertEquals(Timeline.Outcome.APPLIED, net["wren"].camp.timeline!!.taps.last().outcome)
        wait(3_000)
        listOf("wren", "kit").forEach { assertEquals(emptyList(), net.moved(it), "$it, nothing moved yet") }
        assertTrue(net.states("kit").none { it.moved != null })
        wait(9_000)
        assertEquals("h-tin", campPlace(net["kit"].view.state!!, net["kit"].camp.serverNow()!!)!!.hash)
        listOf("wren", "kit").forEach { assertEquals(listOf(listOf("s-auk", CampAction.NEXT, 0L, null)), net.moved(it), it) }
        assertEquals(emptyList(), net.moved("auk"))
        val sent = net.states("kit").size
        net["wren"].camp.changeRules(CampSettings(CampControl.HOST))
        wait(1_000)
        val later = net.states("kit").drop(sent)
        assertTrue(later.isNotEmpty() && later.all { it.moved == null }, "$later")
    }

    @Test
    fun `a Next held for its song's file then another's pick shows the pick alone never a skip that didn't happen who moved`() = runTest {
        for ((kits, told) in listOf(true to listOf(listOf<Any?>("s-kit", null, 0L, "Brass Bell")), false to emptyList())) {
            val net = heldNext(readMs = 8_000)
            val wren = net["wren"]
            if (kits) {
                // Tapped on the list as it was before Tin Roof came in.
                val id = wren.camp.timeline!!.entries.first { it.hash == "h-bell" }.id
                wren.camp.received(wren.state.friends.first { it.id == "f-kit" }, Message.CampSignal("tap-bell", 0, camp(net), CampSignalType.PICK, hash = "h-bell", nth = 0, entry = id))
            } else {
                // The host's Play now names no one, so it leaves the skip the last move by name.
                wren.player.songs += bellCopy.path to CampSong(bell, "h-bell")
                assertTrue(wren.camp.playNow(listOf(bellCopy)))
            }
            wait(12_000)
            assertEquals("h-bell", campPlace(net["rook"].view.state!!, net["rook"].camp.serverNow()!!)!!.hash, "Kit's pick $kits")
            listOf("wren", "auk", "rook").forEach { assertEquals(told, net.moved(it), "$it, Kit's pick $kits") }
        }
    }

    @Test
    fun `a song the host picks that never plays its file gone or taken out a second later is told to no one who moved`() = runTest {
        val told = listOf(true, false).associateWith { gone ->
            val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE))
            val wren = net["wren"]
            // The song before it is still read, so its own read starts with the pick. The song after it has its title.
            wren.player.songMs = mapOf(reedSong.path to 60_000L) + if (gone) emptyMap() else mapOf(tinSong.path to 60_000L)
            val line = wren.camp.timeline!!
            val now = wren.camp.serverNow()!!
            val tin = line.nextId + 1
            val songs = listOf(Timeline.Entry(0, ferry), Timeline.Entry(0, ferry.copy(title = "Tin Roof")), Timeline.Entry(0, ferry.copy(title = "Tin Roof"), "h-twin"))
            wren.camp.putLine(line.apply(Timeline.Command.Add(songs, next = false), now, 0), mapOf(line.nextId to reedSong, tin to tinSong))
            // Past the bell and the ferry, which come first.
            assertTrue(wren.camp.pick(tin))
            assertEquals(Timeline.Outcome.HELD, wren.camp.timeline!!.taps.last().outcome, "gone $gone")
            if (!gone) {
                wait(1_000)
                assertTrue(wren.camp.remove(tin, now = true))
            }
            wait(5_000)
            assertEquals("h-twin", campPlace(net["kit"].view.state!!, net["kit"].camp.serverNow()!!)!!.hash, "gone $gone")
            listOf("wren", "auk", "kit").flatMap { net.moved(it) }
        }
        assertEquals(mapOf(true to emptyList(), false to emptyList()), told, "by whether its file was gone")
    }

    @Test
    fun `a song the host picks before its file is read is told once to every member as it starts who moved`() = runTest {
        val net = camped(listOf("auk", "kit", "rook"), CampSettings(CampControl.EVERYONE))
        val wren = net["wren"]
        wren.player.songs = mapOf(tinSong.path to CampSong(ferry, "h-tin"))
        wren.player.songMs = mapOf(tinSong.path to 8_000L)
        val line = wren.camp.timeline!!
        val tin = line.nextId
        wren.camp.putLine(line.apply(Timeline.Command.Add(listOf(Timeline.Entry(0, ferry.copy(title = "Tin Roof"))), next = false), wren.camp.serverNow()!!, 0), mapOf(tin to tinSong))
        assertTrue(wren.camp.pick(tin))
        wait(5_000)
        assertEquals(Timeline.Outcome.HELD, wren.camp.timeline!!.taps.last().outcome)
        listOf("auk", "kit", "rook").forEach { assertEquals(emptyList(), net.moved(it), "$it, not read yet") }
        wait(9_000)
        assertEquals("h-tin", campPlace(net["kit"].view.state!!, net["kit"].camp.serverNow()!!)!!.hash)
        listOf("auk", "kit", "rook").forEach { assertEquals(listOf(listOf("s-wren", null, 0L, "Tin Roof")), net.moved(it), it) }
        assertEquals(emptyList(), net.moved("wren"))
    }

    @Test
    fun `a Previous to a song whose file can't be read is told as the song that starts the one playing again or the one before it who moved`() = runTest {
        // A Camp started past its queue's first songs, which are read only once someone goes back to them.
        val before = listOf(ferry.copy(title = "Reed") to reedSong, ferry.copy(title = "Tin Roof") to tinSong)
        val told = listOf(1, 2).associateWith { back ->
            val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE), now = playing.copy(queue = before.takeLast(back) + listOf(lantern to lanternCopy, bell to bellCopy), at = back)) {
                // Back one song, Tin Roof's file is gone; back two, Reed's is, and Tin Roof after it can be read.
                it["wren"].player.songs = if (back == 2) mapOf(tinSong.path to CampSong(ferry, "h-tin")) else emptyMap()
                it["wren"].player.songMs = mapOf(tinSong.path to 400L)
            }
            net["auk"].camp.control(CampAction.SEEK, 500)
            // Told by itself, then a Previous still in the song's first 3 s.
            wait(1_500)
            repeat(back) {
                net["auk"].camp.control(CampAction.PREVIOUS)
                wait(200)
            }
            assertEquals(Timeline.Outcome.HELD, net["wren"].camp.timeline!!.taps.last().outcome, "back $back")
            wait(4_000)
            assertEquals(if (back == 1) "h-lantern" else "h-tin", campPlace(net["kit"].view.state!!, net["kit"].camp.serverNow()!!)!!.hash, "back $back")
            listOf("wren", "kit").map { net.moved(it) }
        }
        assertEquals(mapOf(1 to CampAction.SEEK, 2 to CampAction.PREVIOUS).mapValues { (_, action) -> List(2) { listOf(listOf<Any?>("s-auk", CampAction.SEEK, 500L, null), listOf("s-auk", action, 0L, null)) } }, told, "by the songs gone back")
    }

    @Test
    fun `a pick folded in the same millisecond as the held Next it takes the place of is told to every member who moved`() = runTest {
        val net = slowNext(readMs = 8_000)
        val wren = net["wren"]
        val id = wren.camp.timeline!!.entries.first { it.hash == "h-bell" }.id
        val seq = net.states("auk").last().seq
        wren.camp.received(wren.state.friends.first { it.id == "f-auk" }, Message.CampSignal("tap-next", 0, camp(net), CampSignalType.CONTROL, action = CampAction.NEXT, positionMs = 0, seq = seq))
        wren.camp.received(wren.state.friends.first { it.id == "f-kit" }, Message.CampSignal("tap-bell", 0, camp(net), CampSignalType.PICK, hash = "h-bell", nth = 0, entry = id))
        val (next, pick) = wren.camp.timeline!!.taps.takeLast(2)
        assertEquals(listOf(Timeline.Outcome.REPLACED, Timeline.Outcome.APPLIED), listOf(next.outcome, pick.outcome))
        assertEquals(next.foldedAt, pick.foldedAt)
        wait(3_000)
        listOf("wren", "auk", "rook").forEach { assertEquals(listOf(listOf("s-kit", null, 0L, "Brass Bell")), net.moved(it), it) }
    }

    @Test
    fun `a drag by the mover of a held Next another move took the place of is told who moved`() = runTest {
        val net = heldNext(readMs = 8_000)
        val wren = net["wren"]
        wren.player.songs += bellCopy.path to CampSong(bell, "h-bell")
        assertTrue(wren.camp.playNow(listOf(bellCopy)))
        wait(500)
        net["auk"].camp.control(CampAction.SEEK, 20_000)
        wait(3_000)
        assertEquals(20_000L, wren.camp.timeline!!.taps.last().targetMs)
        listOf("wren", "kit", "rook").forEach { assertEquals(listOf(listOf("s-auk", CampAction.SEEK, 20_000L, null)), net.moved(it), it) }
    }

    @Test
    fun `a picked song whose file can't be read names no one for the song after it and a Next past it still does who moved`() = runTest {
        for ((pick, told) in listOf(true to emptyList(), false to listOf(listOf<Any?>("s-auk", CampAction.NEXT, 0L, null)))) {
            val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE))
            val wren = net["wren"]
            // Read for 6 s, then found to be no song.
            wren.player.songs = emptyMap()
            wren.player.songMs = mapOf(tinSong.path to 6_000L)
            val line = wren.camp.timeline!!
            val now = wren.camp.serverNow()!!
            val added = line.apply(Timeline.Command.Add(listOf(Timeline.Entry(0, ferry.copy(title = "Tin Roof"))), next = false), now, 0)
            val tin = line.nextId
            val ready = added.apply(Timeline.Command.Move(tin, added.entries.first { it.hash == "h-bell" }.id), now, 0)
            wren.camp.putLine(ready, mapOf(tin to tinSong))
            if (pick) {
                wren.camp.received(wren.state.friends.first { it.id == "f-auk" }, Message.CampSignal("tap-tin", 0, camp(net), CampSignalType.PICK, hash = "h-tin", nth = 0, entry = tin))
            } else {
                net["auk"].camp.control(CampAction.NEXT)
            }
            wait(1_000)
            assertEquals(Timeline.Outcome.HELD, wren.camp.timeline!!.taps.last().outcome, "pick $pick")
            wait(12_000)
            assertEquals("h-bell", campPlace(net["kit"].view.state!!, net["kit"].camp.serverNow()!!)!!.hash, "pick $pick")
            assertEquals(told, net.moved("kit"), "pick $pick")
        }
    }

    @Test
    fun `a Next and its mover's drag in one send show the skip on every other phone never the place alone who moved`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE))
        val sent = net.states("kit").size
        net["wren"].camp.control(CampAction.NEXT)
        net["wren"].camp.control(CampAction.SEEK, 20_000)
        wait(3_000)
        assertEquals(List(2) { Timeline.Outcome.APPLIED }, net["wren"].camp.timeline!!.taps.takeLast(2).map { it.outcome })
        val states = net.states("kit").drop(sent).filter { it.moved != null }
        assertEquals(listOf(20_000L), states.map { it.positionMs }.distinct().take(1), "one send for both: $states")
        listOf("auk", "kit").forEach { assertEquals(listOf(listOf("s-wren", CampAction.NEXT, 0L, null)), net.moved(it), it) }
    }

    @Test
    fun `a member paused just for itself sees who moved once and not again after its Play one out on its own music never does who moved`() = runTest {
        for ((why, told) in listOf(StepOut.PAUSED to listOf(listOf<Any?>("s-auk", CampAction.NEXT, 0L, null)), StepOut.OWN to emptyList())) {
            val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE))
            val kit = net["kit"]
            assertTrue(kit.camp.stepOut(why))
            wait(500)
            net["auk"].camp.control(CampAction.NEXT)
            wait(1_750)
            assertEquals(CampPhase.STEPPED_OUT, kit.view.phase)
            assertEquals(told, net.moved("kit"), "$why, still out")
            // Back while the host's states still carry it.
            val back = net.states("kit").size
            kit.camp.rejoin()
            wait(5_000)
            assertEquals("s-auk", net.states("kit")[back].moved?.self, "$why")
            assertEquals(CampPhase.LISTENING, kit.view.phase)
            assertEquals(told, net.moved("kit"), "$why")
        }
    }

    @Test
    fun `a move a phone heard just before it slept two minutes never shows as it wakes who moved`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE))
        net["auk"].camp.control(CampAction.NEXT)
        repeat(40) { if (net.states("kit").none { it.moved != null }) advanceTimeBy(50) }
        runCurrent()
        assertNotNull(net.states("kit").last().moved)
        net.asleepMs = 120_000
        wait(3_000)
        assertEquals(emptyList(), net.moved("kit"))
    }

    @Test
    fun `a move a phone heard just before it slept two minutes never shows as another's move wakes it who moved`() = runTest {
        val net = camped(listOf("auk", "kit", "rook"), CampSettings(CampControl.EVERYONE))
        net["auk"].camp.control(CampAction.NEXT)
        repeat(40) { if (net.states("kit").none { it.moved != null }) advanceTimeBy(50) }
        runCurrent()
        assertNotNull(net.states("kit").last().moved)
        net.asleepMs = 120_000
        net["rook"].camp.control(CampAction.SEEK, 30_000)
        wait(1_000)
        assertEquals("s-rook", net.states("kit").last().moved?.self, "heard inside the wait")
        wait(3_000)
        assertEquals(listOf(listOf("s-rook", CampAction.SEEK, 30_000L, null)), net.moved("kit"))
    }

    @Test
    fun `the state a phone keeps never holds who moved as it holds no reactions and no cues who moved`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE))
        net["auk"].camp.control(CampAction.NEXT)
        repeat(40) { if (net.states("kit").none { it.moved != null }) advanceTimeBy(50) }
        runCurrent()
        assertNotNull(net.states("kit").last().moved)
        assertNull(net["kit"].view.state!!.moved)
        net["wren"].camp.end()
        wait(1_000)
        assertTrue(net.states("kit").last().ended)
        assertEquals(CampPhase.ENDED, net["kit"].view.phase)
        assertNull(net["kit"].view.state!!.moved)
    }

    @Test
    fun `a move heard over 5 s after it was made moves the Camp and shows no one who moved`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        kit.link.online = false
        net["auk"].camp.control(CampAction.NEXT)
        wait(1_000)
        val state = net.states("kit").last()
        val move = assertNotNull(state.moved)
        kit.camp.received(net.friend("kit", "wren"), state.copy(moved = move.copy(at = move.at - 6_000)))
        wait(3_000)
        assertEquals("h-bell", campPlace(kit.view.state!!, kit.camp.serverNow()!!)!!.hash)
        assertEquals(emptyList(), net.moved("kit"))
    }

    @Test
    fun `a song change then a drag to the start within the quiet shows the song change never the start who moved`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE))
        net["auk"].camp.control(CampAction.NEXT)
        wait(700)
        net["auk"].camp.control(CampAction.SEEK, 0)
        wait(3_000)
        assertEquals(listOf(listOf("s-auk", CampAction.NEXT, 0L, null)), net.moved("kit"))
    }

    @Test
    fun `a state that names no mover as an older KJB's host sends moves the Camp as before and shows no one who moved`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        kit.link.online = false
        net["auk"].camp.control(CampAction.NEXT)
        wait(1_000)
        val state = net.states("kit").last()
        assertEquals("s-auk", state.moved?.self)
        val before = net["kit"].moments.size
        kit.camp.received(net.friend("kit", "wren"), state.copy(moved = null))
        wait(3_000)
        assertEquals("h-bell", campPlace(kit.view.state!!, kit.camp.serverNow()!!)!!.hash)
        assertEquals(before, net["kit"].moments.size, "no notice of any kind")
        assertEquals(listOf<Any?>("s-auk"), net.moved("wren").map { it.first() }, "the host knows who")
    }

    @Test
    fun `a member listed as no one moves the Camp and shows no one nor the one they claim to be who moved`() = runTest {
        // Kit's KJB says it is Auk, so the list names Kit as no one: their Next is neither Auk's nor the reader's own.
        val net = camped(listOf("auk", "kit", "rook"), CampSettings(CampControl.EVERYONE), beforeJoins = { it.change("wren", kitIs("s-auk")) })
        net["kit"].camp.control(CampAction.NEXT)
        wait(3_000)
        assertEquals("h-bell", campPlace(net["rook"].view.state!!, net["rook"].camp.serverNow()!!)!!.hash)
        listOf("wren", "auk", "rook").forEach { assertEquals(emptyList(), net.moved(it), it) }
        assertTrue(net.states("rook").none { it.moved != null })
        // Rook, listed by their own self, is named.
        net["rook"].camp.control(CampAction.SEEK, 30_000)
        wait(3_000)
        listOf("wren", "auk").forEach { assertEquals(listOf(listOf("s-rook", CampAction.SEEK, 30_000L, null)), net.moved(it), it) }
    }

    @Test
    fun `a move shows once though a member takes the Camp over right after it and their states carry it on to no one who moved`() = runTest {
        val net = camped(listOf("kit", "auk", "rook"), CampSettings(CampControl.EVERYONE))
        net["auk"].camp.control(CampAction.NEXT)
        repeat(40) { if (net.states("kit").none { it.moved != null }) advanceTimeBy(50) }
        assertEquals("s-auk", net.states("kit").last().moved?.self)
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(3_000)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        assertTrue(net.from("kit", "rook").isNotEmpty() && net.from("kit", "rook").none { it.moved != null }, "the new host's states name no move of the old one's")
        assertEquals(listOf(listOf("s-auk", CampAction.NEXT, 0L, null)), net.moved("rook"))
        // The new host names the moves made in its own Camp.
        net["rook"].camp.control(CampAction.SEEK, 30_000)
        wait(3_000)
        assertEquals<List<Any?>>(listOf("s-rook", CampAction.SEEK, 30_000L, null), net.moved("auk").last())
        assertEquals<List<Any?>>(listOf("s-rook", CampAction.SEEK, 30_000L, null), net.moved("kit").last())
    }

    @Test
    fun `lines go three at once a sender and one more each 2 s on the sender and on the host`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val auk = net["auk"]
        assertEquals(listOf(true, true, true, false), List(4) { auk.camp.cue("solo") })
        wait(2_100)
        assertTrue(auk.camp.cue("who"))
        assertFalse(auk.camp.cue("who"))
        wait(1_500)
        assertEquals(4, net.moments<CampMoment.Said>("wren").size)
        // Five at once from Auk, as a KJB that held no limit would send them: the host shows three and sends three on.
        wait(10_000)
        val cues = List(5) { CampCue("Y3VlLWxpbmUtMTIzNDU2N${'A' + it}", "wait", net["wren"].camp.serverNow()!!) }
        net["wren"].camp.received(net.friend("wren", "auk"), Message.CampReact("m-five", 0, camp(net), emptyList(), cues))
        wait(1_500)
        assertEquals(3, net.moments<CampMoment.Said>("wren").count { it.code == "wait" })
        assertEquals(3, net.moments<CampMoment.Said>("kit").count { it.code == "wait" })
    }

    @Test
    fun `Celebrate goes once a sender each 30 s and once in the Camp each 10 s`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val id = camp(net)
        assertTrue(net["auk"].camp.cue("cheers"))
        assertFalse(net["auk"].camp.cue("rockout"))
        wait(1_500)
        assertFalse(net["kit"].camp.cue("rockout"), "one rain at a time in the Camp")
        wait(9_000)
        assertTrue(net["kit"].camp.cue("rockout"))
        wait(1_500)
        assertFalse(net["auk"].camp.cue("cheers"))
        wait(20_000)
        assertTrue(net["auk"].camp.cue("cheers"))
        wait(1_500)
        val rains = listOf(CampMoment.Celebrated(id, "s-auk", "cheers"), CampMoment.Celebrated(id, "s-kit", "rockout"), CampMoment.Celebrated(id, "s-auk", "cheers"))
        assertEquals(rains, net.moments<CampMoment.Celebrated>("wren"))
        assertEquals(rains, net.moments<CampMoment.Celebrated>("auk"))
    }

    @Test
    fun `the heart row is for a Camp whose host is on 4_5`() = runTest {
        val net = camped(listOf("auk"))
        assertTrue(net["auk"].camp.react(Messages.CAMP_HEARTS.first()))
        assertTrue(net["wren"].camp.react(Messages.CAMP_HEARTS.last()))
        net.relevel("wren", Messages.CAMP_LEVEL)
        assertFalse(net["auk"].camp.react(Messages.CAMP_HEARTS.first()))
        assertTrue(net["auk"].camp.react("🔥"))
    }

    @Test
    fun `a member the host lets add nothing suggests a song past the gate Add puts it in through the member's ADD and Not now does not each answered in that member's state`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val (wren, auk) = listOf(net["wren"], net["auk"])
        auk.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"), copperMoon.path to CampSong(bell, "h-copper"))
        wren.player.mine = wren.player.mine + ("h-tin" to SongRef("/storage/emulated/0/Music/Mine/Tin Roof.mp3"))
        assertFalse(auk.camp.add(listOf(tinRoof)))
        assertEquals(CampSuggested.SENT, auk.camp.suggest(tinRoof))
        runCurrent()
        val ask = net.signals(CampSignalType.ADD, to = "wren").single()
        assertTrue((ask.message as Message.CampSignal).suggest)
        assertEquals(listOf(CampSuggestion(ask.message.id, "f-auk", "auk", CampSong(ferry, "h-tin", by = "s-auk"))), wren.view.suggestions)
        assertEquals(CampSuggested.WAIT, auk.camp.suggest(copperMoon), "one waits at a time")
        // A plain ADD from Auk is still kept out by the gate.
        wren.camp.received(net.friend("wren", "auk"), Message.CampSignal("m-plain", 0, camp(net), CampSignalType.ADD, song = bell, hash = "h-copper"))
        runCurrent()
        assertEquals(listOf("h-bell", "h-ferry"), wren.view.state!!.next.map { it.hash })
        wren.camp.answerSuggestion(add = true)
        wait(1_000)
        assertTrue(wren.view.suggestions.isEmpty())
        assertEquals(listOf("h-tin", "h-bell", "h-ferry"), wren.view.state!!.next.map { it.hash })
        assertEquals("s-auk", wren.view.state!!.next.first().by)
        assertEquals(CampSuggestAnswer(ask.message.id, added = true), net.states("auk").last().suggestAnswer)
        assertEquals(CampSuggestAnswer(ask.message.id, added = true), auk.view.suggestAnswer)
        assertTrue(net.states("kit").none { it.suggestAnswer != null }, "on Auk's state only")
        // The next waits 2 min after an answer; Not now leaves the queue as it was.
        assertEquals(CampSuggested.WAIT, auk.camp.suggest(copperMoon))
        wait(120_000)
        assertEquals(CampSuggested.SENT, auk.camp.suggest(copperMoon))
        runCurrent()
        val second = net.signals(CampSignalType.ADD, to = "wren").last().message.id
        wren.camp.answerSuggestion(add = false)
        wait(1_000)
        assertFalse(wren.view.state!!.next.any { it.hash == "h-copper" })
        assertEquals(CampSuggestAnswer(second, added = false), auk.view.suggestAnswer)
        assertTrue(net.signals(CampSignalType.NEED, to = "auk").isEmpty(), "no file asked of Auk")
    }

    @Test
    fun `a member who leaves with a suggestion waiting is off the host's list at once and no file is asked of them`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val (wren, auk) = listOf(net["wren"], net["auk"])
        auk.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        assertEquals(CampSuggested.SENT, auk.camp.suggest(tinRoof))
        runCurrent()
        assertEquals(1, wren.view.suggestions.size)
        assertTrue(auk.camp.leave(bye = "peace"))
        runCurrent()
        assertTrue(wren.view.suggestions.isEmpty())
        wren.camp.answerSuggestion(add = true)
        wait(5_000)
        assertTrue(net.signals(CampSignalType.NEED, to = "auk").isEmpty())
        assertFalse(wren.view.state!!.next.any { it.hash == "h-tin" })
    }

    @Test
    fun `the host lists three suggestions a fourth answered Not now at once and a member's next replaces its last and its answer`() = runTest {
        val members = listOf("auk", "kit", "rook", "moss")
        val net = camped(members)
        members.forEach { name -> net[name].player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin")) }
        members.forEach { name ->
            assertEquals(CampSuggested.SENT, net[name].camp.suggest(tinRoof))
            runCurrent()
        }
        assertEquals(listOf("f-auk", "f-kit", "f-rook"), net["wren"].view.suggestions.map { it.friendId })
        wait(1_000)
        val fourth = net.signals(CampSignalType.ADD, to = "wren").last().message.id
        assertEquals(CampSuggestAnswer(fourth, added = false), net["moss"].view.suggestAnswer)
        assertTrue(net.states("auk").none { it.suggestAnswer != null })
        net["wren"].camp.answerSuggestion(add = false)
        wait(1_000)
        assertEquals(listOf("f-kit", "f-rook"), net["wren"].view.suggestions.map { it.friendId })
        assertNotNull(net.states("auk").last().suggestAnswer)
        // Auk's next, 2 min on, clears its answer on the host.
        wait(120_000)
        assertEquals(CampSuggested.SENT, net["auk"].camp.suggest(tinRoof))
        wait(16_000)
        assertNull(net.states("auk").last().suggestAnswer)
        assertEquals(listOf("f-kit", "f-rook", "f-auk"), net["wren"].view.suggestions.map { it.friendId })
    }

    @Test
    fun `an answer to another suggestion of the same song is passed over and the host keeps an answer 10 min`() = runTest {
        val net = camped(listOf("auk"))
        val auk = net["auk"]
        auk.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        assertEquals(CampSuggested.SENT, auk.camp.suggest(tinRoof))
        runCurrent()
        val last = net.states("auk").last()
        auk.camp.received(net.friend("auk", "wren"), last.copy(id = "m-old", seq = last.seq + 1, suggestAnswer = CampSuggestAnswer("an-earlier-suggestion1", added = true)))
        runCurrent()
        assertNull(auk.view.suggestAnswer)
        assertEquals(CampSuggested.WAIT, auk.camp.suggest(tinRoof))
        net["wren"].camp.answerSuggestion(add = false)
        wait(1_000)
        assertNotNull(net.states("auk").last().suggestAnswer)
        wait(620_000)
        assertNull(net.states("auk").last().suggestAnswer)
    }

    @Test
    fun `a suggestion with no answer is let go after 10 min and one waiting is cleared on a host change`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val auk = net["auk"]
        auk.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        assertEquals(CampSuggested.SENT, auk.camp.suggest(tinRoof))
        wait(599_000)
        assertEquals(CampSuggested.WAIT, auk.camp.suggest(tinRoof))
        wait(2_000)
        assertEquals(CampSuggested.SENT, auk.camp.suggest(tinRoof))
        runCurrent()
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        assertEquals(CampSuggested.SENT, auk.camp.suggest(tinRoof), "Suggest shows again, to the new host")
        runCurrent()
        assertEquals(listOf("f-auk"), net["kit"].view.suggestions.map { it.friendId })
    }

    @Test
    fun `asks to skip count once a member for the song playing the banner at two Keep clears them and Skip moves on`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val wren = net["wren"]
        assertTrue(net["auk"].camp.askSkip())
        assertFalse(net["auk"].camp.askSkip(), "one ask a song")
        runCurrent()
        assertTrue(wren.view.skipAsks.isEmpty(), "one of two listening")
        assertEquals(1, net.signals(CampSignalType.ASK_SKIP).count { it.from == "auk" })
        assertTrue(net["kit"].camp.askSkip())
        runCurrent()
        assertEquals(listOf("f-auk", "f-kit"), wren.view.skipAsks.map { it.friendId })
        wren.camp.answerSkip(false)
        assertTrue(wren.view.skipAsks.isEmpty())
        assertEquals("h-lantern", wren.view.state!!.hash)
        wait(1_500)
        assertTrue(net.moments<CampMoment.Said>("wren").any { it.code == "skip" }, "its cue Skip? too")
        // The next song: each may ask again, and Skip skips it from the start they saw.
        wren.camp.control(CampAction.NEXT)
        wait(1_000)
        assertTrue(net["auk"].camp.askSkip())
        assertTrue(net["kit"].camp.askSkip())
        runCurrent()
        assertEquals(2, wren.view.skipAsks.size)
        wren.camp.answerSkip(true)
        wait(1_000)
        assertEquals("h-ferry", wren.view.state!!.hash)
        assertTrue(wren.view.skipAsks.isEmpty())
    }

    @Test
    fun `an ask made on another song is not counted and the count goes once another song plays`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val wren = net["wren"]
        val before = net.states("auk").last().seq
        wren.camp.control(CampAction.NEXT)
        wait(1_000)
        wren.camp.received(net.friend("wren", "auk"), Message.CampSignal("m-late", 0, camp(net), CampSignalType.ASK_SKIP, seq = before))
        wren.camp.received(net.friend("wren", "kit"), Message.CampSignal("m-late2", 0, camp(net), CampSignalType.ASK_SKIP, seq = before))
        runCurrent()
        assertTrue(wren.view.skipAsks.isEmpty())
        assertTrue(net["auk"].camp.askSkip())
        assertTrue(net["kit"].camp.askSkip())
        runCurrent()
        assertEquals(2, wren.view.skipAsks.size)
        wren.camp.control(CampAction.NEXT)
        wait(1_000)
        assertTrue(wren.view.skipAsks.isEmpty())
    }

    @Test
    fun `a lone ask from a 4_4 member in a Camp of four shows the banner at once`() = runTest {
        val net = camped(listOf("auk", "kit", "rook", "moss"))
        net.relevel("auk", Messages.CAMP_LEVEL)
        assertTrue(net["auk"].camp.askSkip())
        runCurrent()
        assertEquals(listOf("f-auk"), net["wren"].view.skipAsks.map { it.friendId })
    }

    @Test
    fun `a dedication rides its song through the host's fold and a hand-over's rebuild and is told on every phone as the song starts`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val id = camp(net)
        val note = CampDedication("s-kit", "this solo is yours")
        auk.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"), copperMoon.path to CampSong(bell, "h-copper"))
        net["wren"].player.mine = net["wren"].player.mine + ("h-tin" to SongRef("/storage/emulated/0/Music/Mine/Tin Roof.mp3"))
        assertFalse(auk.camp.add(listOf(tinRoof), CampDedication("s-rook")), "to one in the Camp")
        assertFalse(auk.camp.add(listOf(tinRoof), CampDedication("s-auk")), "not to themselves")
        assertFalse(auk.camp.add(listOf(tinRoof, copperMoon), note), "one song's")
        assertTrue(auk.camp.add(listOf(tinRoof), note))
        wait(1_000)
        assertEquals(note, net["wren"].camp.timeline!!.entries.first { it.hash == "h-tin" }.dedication)
        assertEquals(note, net.states("kit").last().next.first().dedication)
        assertFalse(auk.camp.add(listOf(copperMoon), CampDedication("s-wren")), "one waiting a member")
        assertTrue(net.moments<CampMoment.Dedicated>("kit").isEmpty())
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertEquals(note, net["kit"].camp.timeline!!.entries.first { it.hash == "h-tin" }.dedication)
        assertEquals(note, net.from("kit", "auk").last().next.first().dedication)
        net["kit"].camp.control(CampAction.NEXT)
        wait(2_000)
        val told = CampMoment.Dedicated(id, "s-auk", "s-kit", "this solo is yours", "h-tin")
        assertEquals(note, net.from("kit", "auk").last().dedication)
        assertEquals(listOf(told), net.moments<CampMoment.Dedicated>("kit"))
        assertEquals(listOf(told), net.moments<CampMoment.Dedicated>("auk"))
    }

    @Test
    fun `a dedicated song already coming in the Camp goes next as the adder's its dedication with it on every phone`() = runTest {
        val net = camped(listOf("auk"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val note = CampDedication("s-wren", "the ferry, for you")
        auk.player.songs = mapOf(ferryCopy.path to CampSong(ferry, "h-ferry"))
        assertTrue(auk.camp.add(listOf(ferryCopy), note))
        wait(1_000)
        val next = net.states("auk").last().next
        assertEquals(listOf("h-ferry", "h-bell"), next.map { it.hash }, "moved up, not twice")
        assertEquals("s-auk", next.first().by)
        assertEquals(note, next.first().dedication)
        assertEquals(note, net["wren"].camp.timeline!!.entries.first { it.hash == "h-ferry" }.dedication)
        assertFalse(auk.camp.add(listOf(ferryCopy), note), "Auk's dedication is still to come")
        net["wren"].camp.control(CampAction.NEXT)
        wait(2_000)
        val told = CampMoment.Dedicated(camp(net), "s-auk", "s-wren", "the ferry, for you", "h-ferry")
        assertEquals(listOf(told), net.moments<CampMoment.Dedicated>("wren"))
        assertEquals(listOf(told), net.moments<CampMoment.Dedicated>("auk"))
    }

    @Test
    fun `a member's song no state of the host's has after a while is said not added and frees a dedication`() = runTest {
        val net = camped(listOf("auk"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        auk.player.songs = mapOf(ferryCopy.path to CampSong(ferry, "h-ferry"), tinRoof.path to CampSong(tin, "h-tin"), copperMoon.path to CampSong(bell, "h-copper"))
        assertTrue(auk.camp.add(listOf(ferryCopy)))
        // Wren lacks the tin roof, and its file never comes.
        assertTrue(auk.camp.add(listOf(tinRoof), CampDedication("s-wren")))
        wait(1_000)
        assertEquals(listOf("h-ferry", "h-bell"), net.states("auk").last().next.map { it.hash })
        assertFalse(auk.camp.add(listOf(copperMoon), CampDedication("s-wren")), "its dedication still to come")
        wait(Camp.UNPLACED_MS - 2_000)
        assertTrue(auk.said.none { it is CampSaid.NotAdded })
        wait(2_000)
        assertEquals(listOf(CampSaid.NotAdded(tin)), auk.said.filterIsInstance<CampSaid.NotAdded>())
        assertTrue(auk.camp.add(listOf(copperMoon), CampDedication("s-wren")))
    }

    @Test
    fun `a member's songs placed past the window of next songs its host's states carry are never said not added and free a dedication after a while`() = runTest {
        val net = camped(listOf("auk"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val refs = List(Messages.CAMP_NEXT_MAX + 5) { SongRef("/storage/emulated/0/Music/Mine $it.mp3") }
        auk.player.songs = refs.withIndex().associate { (at, ref) -> ref.path to CampSong(CardSong("Mine $at", "Rook Ellery", null, 600_000), "h-mine-$at") } + (copperMoon.path to CampSong(bell, "h-copper"))
        net["wren"].player.mine = net["wren"].player.mine + refs.withIndex().associate { (at, ref) -> "h-mine-$at" to ref }
        refs.dropLast(1).chunked(Messages.CAMP_ADD_MAX).forEach { songs ->
            assertTrue(auk.camp.add(songs))
            wait(1_000)
        }
        assertTrue(auk.camp.add(refs.takeLast(1), CampDedication("s-wren")))
        wait(1_000)
        assertEquals(Messages.CAMP_NEXT_MAX, net.states("auk").last().next.size)
        assertFalse(auk.camp.add(listOf(copperMoon), CampDedication("s-wren")), "its dedication still to come")
        wait(Camp.UNPLACED_MS + 2_000)
        assertTrue(auk.said.none { it is CampSaid.NotAdded })
        assertTrue(auk.camp.add(listOf(copperMoon), CampDedication("s-wren")))
    }

    @Test
    fun `a member's song whose file it still uploads waits for it however long one placed after 20 minutes is never said not added one whose upload stalled frees a dedication`() = runTest {
        val net = camped(listOf("auk"), CampSettings(membersAdd = true))
        val wren = net["wren"]
        val auk = net["auk"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val copper = CardSong("Copper Moon", "Rook Ellery", null, 201_000)
        auk.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"), copperMoon.path to CampSong(copper, "h-copper"), ferryCopy.path to CampSong(ferry, "h-ferry"))
        auk.files.uploading += listOf("h-tin", "h-copper")
        assertTrue(auk.camp.add(listOf(tinRoof)))
        assertTrue(auk.camp.add(listOf(copperMoon), CampDedication("s-wren")))
        wait(20 * 60_000)
        assertTrue(auk.said.none { it is CampSaid.NotAdded })
        assertFalse(auk.camp.add(listOf(ferryCopy), CampDedication("s-wren")), "its dedication still to come")
        // The tin roof's upload ends as its file is here; the copper moon's stalls, its file never here.
        wren.files.here["h-tin"] = tinRoof
        auk.files.uploading.clear()
        wait(2_000)
        assertTrue(wren.camp.timeline!!.entries.any { it.hash == "h-tin" })
        wait(Camp.UNPLACED_MS - 4_000)
        assertTrue(auk.said.none { it is CampSaid.NotAdded })
        wait(4_000)
        assertEquals(listOf(CampSaid.NotAdded(copper)), auk.said.filterIsInstance<CampSaid.NotAdded>())
        assertTrue(auk.camp.add(listOf(ferryCopy), CampDedication("s-wren")))
    }

    @Test
    fun `a member's dedicated song whose upload stalled past a full window of next songs is never said not added and frees a dedication after a while`() = runTest {
        val net = camped(listOf("auk"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val copper = CardSong("Copper Moon", "Rook Ellery", null, 201_000)
        val refs = List(Messages.CAMP_NEXT_MAX + 4) { SongRef("/storage/emulated/0/Music/Mine $it.mp3") }
        auk.player.songs = refs.withIndex().associate { (at, ref) -> ref.path to CampSong(CardSong("Mine $at", "Rook Ellery", null, 600_000), "h-mine-$at") } +
            mapOf(copperMoon.path to CampSong(copper, "h-copper"), ferryCopy.path to CampSong(ferry, "h-ferry"))
        net["wren"].player.mine = net["wren"].player.mine + refs.withIndex().associate { (at, ref) -> "h-mine-$at" to ref }
        refs.chunked(Messages.CAMP_ADD_MAX).forEach { songs ->
            assertTrue(auk.camp.add(songs))
            wait(1_000)
        }
        auk.files.uploading += "h-copper"
        assertTrue(auk.camp.add(listOf(copperMoon), CampDedication("s-wren")))
        wait(5 * 60_000)
        assertFalse(auk.camp.add(listOf(ferryCopy), CampDedication("s-wren")), "its dedication still to come")
        // Its upload stalls, its file never here, with the window still full.
        auk.files.uploading.clear()
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(Messages.CAMP_NEXT_MAX, net.states("auk").last().next.size)
        assertTrue(auk.said.none { it is CampSaid.NotAdded })
        assertTrue(auk.camp.add(listOf(ferryCopy), CampDedication("s-wren")))
    }

    @Test
    fun `a member's song still waiting as its host hands over has its time again from the hand-over`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        auk.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"))
        // Neither host has the tin roof, and its file never comes.
        assertTrue(auk.camp.add(listOf(tinRoof), CampDedication("s-kit")))
        wait(Camp.UNPLACED_MS - 10_000)
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(Camp.UNPLACED_MS - 4_000)
        assertTrue(auk.said.none { it is CampSaid.NotAdded })
        wait(6_000)
        assertEquals(listOf(CampSaid.NotAdded(tin)), auk.said.filterIsInstance<CampSaid.NotAdded>())
    }

    @Test
    fun `a member's dedicated song placed past the window of next songs and let go still goes to a new host as it hands over with its dedication and who added it`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val kit = net["kit"]
        val refs = List(Messages.CAMP_NEXT_MAX + 5) { SongRef("/storage/emulated/0/Music/Mine $it.mp3") }
        auk.player.songs = refs.withIndex().associate { (at, ref) -> ref.path to CampSong(CardSong("Mine $at", "Rook Ellery", null, 600_000), "h-mine-$at") }
        val theirs = refs.withIndex().associate { (at, ref) -> "h-mine-$at" to ref }
        net["wren"].player.mine = net["wren"].player.mine + theirs
        kit.player.mine = kit.player.mine + theirs
        refs.dropLast(1).chunked(Messages.CAMP_ADD_MAX).forEach { songs ->
            assertTrue(auk.camp.add(songs))
            wait(1_000)
        }
        assertTrue(auk.camp.add(refs.takeLast(1), CampDedication("s-kit")))
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(Messages.CAMP_NEXT_MAX, net.states("auk").last().next.size)
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        val entries = kit.camp.timeline!!.entries
        assertTrue((Messages.CAMP_NEXT_MAX until refs.size).all { at -> entries.any { it.hash == "h-mine-$at" } }, "the songs past the window too")
        val deep = entries.firstOrNull { it.hash == "h-mine-${refs.size - 1}" }
        assertEquals("s-auk" to CampDedication("s-kit"), deep?.by to deep?.dedication)
    }

    @Test
    fun `a member's dedicated song placed past the window of next songs and let go goes on its own timeline as the Camp is handed to that member`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val refs = List(Messages.CAMP_NEXT_MAX + 5) { SongRef("/storage/emulated/0/Music/Mine $it.mp3") }
        auk.player.songs = refs.withIndex().associate { (at, ref) -> ref.path to CampSong(CardSong("Mine $at", "Rook Ellery", null, 600_000), "h-mine-$at") }
        net["wren"].player.mine = net["wren"].player.mine + refs.withIndex().associate { (at, ref) -> "h-mine-$at" to ref }
        refs.dropLast(1).chunked(Messages.CAMP_ADD_MAX).forEach { songs ->
            assertTrue(auk.camp.add(songs))
            wait(1_000)
        }
        assertTrue(auk.camp.add(refs.takeLast(1), CampDedication("s-kit")))
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(Messages.CAMP_NEXT_MAX, net.states("auk").last().next.size)
        assertTrue(net["wren"].camp.leave(handTo = "f-auk"))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, auk.view.phase)
        val deep = auk.camp.timeline!!.entries.firstOrNull { it.hash == "h-mine-${refs.size - 1}" }
        assertEquals("s-auk" to CampDedication("s-kit"), deep?.by to deep?.dedication)
    }

    @Test
    fun `a member's dedication of the song playing placed past a full window of next songs still waits and goes to a new host as it hands over`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val kit = net["kit"]
        val refs = List(Messages.CAMP_NEXT_MAX + 4) { SongRef("/storage/emulated/0/Music/Mine $it.mp3") }
        val lanternMine = SongRef("/storage/emulated/0/Music/Mine/Paper Lantern.flac")
        auk.player.songs = refs.withIndex().associate { (at, ref) -> ref.path to CampSong(CardSong("Mine $at", "Rook Ellery", null, 600_000), "h-mine-$at") } +
            mapOf(lanternMine.path to CampSong(lantern, "h-lantern"), copperMoon.path to CampSong(bell, "h-copper"))
        val theirs = refs.withIndex().associate { (at, ref) -> "h-mine-$at" to ref }
        net["wren"].player.mine = net["wren"].player.mine + theirs
        kit.player.mine = kit.player.mine + theirs + ("h-lantern" to lanternCopy)
        refs.chunked(Messages.CAMP_ADD_MAX).forEach { songs ->
            assertTrue(auk.camp.add(songs))
            wait(1_000)
        }
        assertEquals("h-lantern", net.states("auk").last().hash)
        assertTrue(auk.camp.add(listOf(lanternMine), CampDedication("s-kit")))
        wait(1_000)
        assertEquals(Messages.CAMP_NEXT_MAX, net.states("auk").last().next.size)
        assertFalse(auk.camp.add(listOf(copperMoon), CampDedication("s-kit")), "its dedication still to come")
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        val again = kit.camp.timeline!!.entries.filter { it.hash == "h-lantern" }.map { it.by to it.dedication }
        assertTrue("s-auk" to CampDedication("s-kit") in again, again.toString())
    }

    @Test
    fun `a member's song let go and added again goes once to a new host as it hands over`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val kit = net["kit"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        auk.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"))
        kit.player.mine = kit.player.mine + ("h-tin" to tinRoof)
        // Wren lacks the tin roof, and its file never comes.
        assertTrue(auk.camp.add(listOf(tinRoof)))
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(listOf(CampSaid.NotAdded(tin)), auk.said.filterIsInstance<CampSaid.NotAdded>())
        assertTrue(auk.camp.add(listOf(tinRoof)))
        wait(1_000)
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        assertEquals(1, kit.camp.timeline!!.entries.count { it.hash == "h-tin" && !it.gone })
    }

    @Test
    fun `a member's songs still waiting go to a new host as it hands over with only its newest dedication the one the member means as a host keeps one at a time the others plain`() = runTest {
        val net = camped(listOf("auk", "kit", "rook"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val kit = net["kit"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val copper = CardSong("Copper Moon", "Rook Ellery", null, 205_000)
        auk.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"), copperMoon.path to CampSong(copper, "h-copper"))
        kit.player.mine = kit.player.mine + mapOf("h-tin" to tinRoof, "h-copper" to copperMoon)
        val toRook = CampDedication("s-rook", "for the drive")
        val toKit = CampDedication("s-kit")
        // Wren lacks both, and their files never come.
        assertTrue(auk.camp.add(listOf(tinRoof), toRook))
        wait(Camp.UNPLACED_MS + 2_000)
        assertTrue(auk.camp.add(listOf(tinRoof), toKit))
        wait(Camp.UNPLACED_MS + 2_000)
        assertTrue(auk.camp.add(listOf(copperMoon), toKit))
        wait(1_000)
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        // The plain ones first in the order picked, the dedicated one last in an ADD of its own, each as a 4.5.0 host reads it.
        val adds = net.signals(CampSignalType.ADD, "kit").filter { it.from == "auk" }.map { it.message as Message.CampSignal }
        assertEquals(listOf(listOf("h-tin" to null), listOf("h-copper" to toKit)), adds.map { add -> add.songs.ifEmpty { listOf(CampSong(add.song!!, add.hash!!, dedication = add.dedication)) }.map { it.hash to it.dedication } })
        assertTrue(adds.last().songs.isEmpty())
        val entries = kit.camp.timeline!!.entries.filter { !it.gone && it.hash in setOf("h-tin", "h-copper") }.map { Triple(it.hash, it.by, it.dedication) }
        assertEquals(listOf(Triple("h-tin", "s-auk", null), Triple("h-copper", "s-auk", toKit)), entries.sortedBy { it.third != null })
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(listOf(CampSaid.NotAdded(tin), CampSaid.NotAdded(tin)), auk.said.filterIsInstance<CampSaid.NotAdded>(), "only the two let go before")
        // All placed as Auk keeps them: nothing goes again to the next host.
        assertTrue(kit.camp.leave(handTo = "f-rook"))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, net["rook"].view.phase)
        assertTrue(net.signals(CampSignalType.ADD, "rook").none { it.from == "auk" })
    }

    @Test
    fun `a member's dedication a new host adds plain as the one it was for has left waits no more never said not added and nothing goes again to the next host`() = runTest {
        val net = camped(listOf("auk", "kit", "rook"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val kit = net["kit"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val copper = CardSong("Copper Moon", "Rook Ellery", null, 205_000)
        auk.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"), copperMoon.path to CampSong(copper, "h-copper"))
        kit.player.mine = kit.player.mine + mapOf("h-tin" to tinRoof, "h-copper" to copperMoon)
        // Wren lacks the tin roof; Kit has it.
        assertTrue(auk.camp.add(listOf(tinRoof), CampDedication("s-wren")))
        wait(1_000)
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        assertEquals(listOf("s-auk" to null), kit.camp.timeline!!.entries.filter { it.hash == "h-tin" && !it.gone }.map { it.by to it.dedication })
        assertTrue(auk.camp.add(listOf(copperMoon), CampDedication("s-rook")), "Auk may dedicate again")
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(emptyList<CampSaid.NotAdded>(), auk.said.filterIsInstance<CampSaid.NotAdded>())
        assertTrue(kit.camp.leave(handTo = "f-rook"))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, net["rook"].view.phase)
        assertTrue(net.signals(CampSignalType.ADD, "rook").none { it.from == "auk" })
    }

    @Test
    fun `a member's dedication its host adds plain as an earlier one of theirs still waits for its file waits no more with no hand-over never said not added and not sent again to the next host`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val kit = net["kit"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val copper = CardSong("Copper Moon", "Rook Ellery", null, 205_000)
        auk.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"), copperMoon.path to CampSong(copper, "h-copper"))
        net["wren"].player.mine = net["wren"].player.mine + ("h-copper" to copperMoon)
        kit.player.mine = kit.player.mine + mapOf("h-tin" to tinRoof, "h-copper" to copperMoon)
        // Wren lacks the tin roof, and its file never comes: its dedication stays to come there.
        assertTrue(auk.camp.add(listOf(tinRoof), CampDedication("s-kit")))
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(listOf(CampSaid.NotAdded(tin)), auk.said.filterIsInstance<CampSaid.NotAdded>())
        assertTrue(auk.camp.add(listOf(copperMoon), CampDedication("s-kit")))
        wait(1_000)
        assertEquals(listOf("s-auk" to null), net.states("auk").last().next.filter { it.hash == "h-copper" }.map { it.by to it.dedication })
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(listOf(CampSaid.NotAdded(tin)), auk.said.filterIsInstance<CampSaid.NotAdded>())
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        val adds = net.signals(CampSignalType.ADD, "kit").filter { it.from == "auk" }.map { it.message as Message.CampSignal }
        assertTrue(adds.none { add -> add.hash == "h-copper" || add.songs.any { it.hash == "h-copper" } })
    }

    @Test
    fun `a member's dedication of their own song already queued plain on its way as the Camp is handed over still goes once to the new host`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val kit = net["kit"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val toKit = CampDedication("s-kit")
        auk.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"))
        net["wren"].player.mine = net["wren"].player.mine + ("h-tin" to tinRoof)
        kit.player.mine = kit.player.mine + ("h-tin" to tinRoof)
        assertTrue(auk.camp.add(listOf(tinRoof)))
        wait(1_000)
        assertEquals(listOf("s-auk" to null), net.states("auk").last().next.filter { it.hash == "h-tin" }.map { it.by to it.dedication })
        // The dedication never reaches Wren, who hands over with no state after it: the new host's first state has the song plain.
        net["wren"].link.online = false
        assertTrue(auk.camp.add(listOf(tinRoof), toKit))
        runCurrent()
        net["wren"].link.online = true
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        val adds = net.signals(CampSignalType.ADD, "kit").filter { it.from == "auk" }.map { it.message as Message.CampSignal }
        assertEquals(listOf("h-tin" to toKit), adds.map { it.hash to it.dedication })
        assertEquals(listOf("s-auk" to toKit), kit.camp.timeline!!.entries.filter { it.hash == "h-tin" && !it.gone }.map { it.by to it.dedication })
    }

    @Test
    fun `two dedications of one song still waiting go to a new host that lacks its file as one song with the newest dedication so it plays once when the file comes`() = runTest {
        val net = camped(listOf("auk", "kit", "rook"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val kit = net["kit"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val toKit = CampDedication("s-kit")
        auk.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"))
        // Wren lacks the tin roof, and its file never comes; Kit gets it only after the hand-over.
        assertTrue(auk.camp.add(listOf(tinRoof), CampDedication("s-rook", "for the drive")))
        wait(Camp.UNPLACED_MS + 2_000)
        assertTrue(auk.camp.add(listOf(tinRoof), toKit))
        wait(1_000)
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        kit.files.here["h-tin"] = SongRef("/storage/emulated/0/Music/Camp/Tin Roof.mp3")
        wait(5_000)
        assertEquals(listOf("s-auk" to toKit), kit.camp.timeline!!.entries.filter { it.hash == "h-tin" && !it.gone }.map { it.by to it.dedication })
    }

    @Test
    fun `a member's dedication let go and added again that send failing still goes to a new host as it hands over`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val kit = net["kit"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val toKit = CampDedication("s-kit")
        auk.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"))
        kit.player.mine = kit.player.mine + ("h-tin" to tinRoof)
        // Wren lacks the tin roof, and its file never comes.
        assertTrue(auk.camp.add(listOf(tinRoof), toKit))
        wait(Camp.UNPLACED_MS + 2_000)
        auk.link.nullAnswers["f-wren"] = 1
        assertFalse(auk.camp.add(listOf(tinRoof), toKit), "not sent")
        wait(1_000)
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        assertEquals(listOf("s-auk" to toKit), kit.camp.timeline!!.entries.filter { it.hash == "h-tin" && !it.gone }.map { it.by to it.dedication })
    }

    @Test
    fun `a member's song let go plain and then dedicated goes on its own timeline once dedicated as the Camp is handed to that member`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        auk.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"))
        // Wren lacks the tin roof, and its file never comes.
        assertTrue(auk.camp.add(listOf(tinRoof)))
        wait(Camp.UNPLACED_MS + 2_000)
        assertTrue(auk.camp.add(listOf(tinRoof), CampDedication("s-kit")))
        wait(1_000)
        assertTrue(net["wren"].camp.leave(handTo = "f-auk"))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, auk.view.phase)
        assertEquals(listOf("s-auk" to CampDedication("s-kit")), auk.camp.timeline!!.entries.filter { it.hash == "h-tin" && !it.gone }.map { it.by to it.dedication })
    }

    @Test
    fun `a member's dedication its host adds plain to a Camp that ran out plays at once and waits no more never said not added and not sent again to the next host`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val kit = net["kit"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val copper = CardSong("Copper Moon", "Rook Ellery", null, 600_000)
        auk.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"), copperMoon.path to CampSong(copper, "h-copper"))
        net["wren"].player.mine = net["wren"].player.mine + ("h-copper" to copperMoon)
        kit.player.mine = kit.player.mine + mapOf("h-tin" to tinRoof, "h-copper" to copperMoon)
        wait(700_000)
        assertTrue(net["wren"].camp.ranOutAt(), "the Camp ran out")
        // Wren lacks the tin roof, and its file never comes: its dedication stays to come there.
        assertTrue(auk.camp.add(listOf(tinRoof), CampDedication("s-kit")))
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(listOf(CampSaid.NotAdded(tin)), auk.said.filterIsInstance<CampSaid.NotAdded>())
        assertTrue(auk.camp.add(listOf(copperMoon), CampDedication("s-kit")))
        wait(1_000)
        val playing = net.states("auk").last()
        assertEquals(Triple("h-copper", "s-auk", null), Triple(playing.hash, playing.by, playing.dedication))
        assertTrue(playing.next.isEmpty())
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(listOf(CampSaid.NotAdded(tin)), auk.said.filterIsInstance<CampSaid.NotAdded>())
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        val adds = net.signals(CampSignalType.ADD, "kit").filter { it.from == "auk" }.map { it.message as Message.CampSignal }
        assertTrue(adds.none { add -> add.hash == "h-copper" || add.songs.any { it.hash == "h-copper" } })
    }

    @Test
    fun `a member's dedication of their own song already playing placed past a full window of next songs still waits and goes to a new host as it hands over`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val kit = net["kit"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val refs = List(Messages.CAMP_NEXT_MAX + 4) { SongRef("/storage/emulated/0/Music/Mine $it.mp3") }
        auk.player.songs = refs.withIndex().associate { (at, ref) -> ref.path to CampSong(CardSong("Mine $at", "Rook Ellery", null, 600_000), "h-mine-$at") } +
            (tinRoof.path to CampSong(tin, "h-tin"))
        val theirs = refs.withIndex().associate { (at, ref) -> "h-mine-$at" to ref } + ("h-tin" to tinRoof)
        net["wren"].player.mine = net["wren"].player.mine + theirs
        kit.player.mine = kit.player.mine + theirs
        assertTrue(auk.camp.add(listOf(tinRoof)))
        wait(1_000)
        net["wren"].camp.control(CampAction.NEXT)
        wait(1_000)
        assertEquals(Triple("h-tin", "s-auk", null), net.states("auk").last().let { Triple(it.hash, it.by, it.dedication) })
        refs.chunked(Messages.CAMP_ADD_MAX).forEach { songs ->
            assertTrue(auk.camp.add(songs))
            wait(1_000)
        }
        assertTrue(auk.camp.add(listOf(tinRoof), CampDedication("s-kit")))
        wait(1_000)
        assertEquals(Messages.CAMP_NEXT_MAX, net.states("auk").last().next.size)
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        val again = kit.camp.timeline!!.entries.filter { it.hash == "h-tin" && !it.gone }.map { it.by to it.dedication }
        assertTrue("s-auk" to CampDedication("s-kit") in again, again.toString())
    }

    @Test
    fun `a member's dedication its host adds plain onto another member's dedication of the song waits no more never said not added`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val kit = net["kit"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val copper = CardSong("Copper Moon", "Rook Ellery", null, 205_000)
        auk.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"), copperMoon.path to CampSong(copper, "h-copper"))
        kit.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"))
        net["wren"].player.mine = net["wren"].player.mine + ("h-tin" to tinRoof)
        // Wren lacks the copper moon, and its file never comes: Auk's dedication stays to come there.
        assertTrue(auk.camp.add(listOf(copperMoon), CampDedication("s-kit")))
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(listOf(CampSaid.NotAdded(copper)), auk.said.filterIsInstance<CampSaid.NotAdded>())
        assertTrue(kit.camp.add(listOf(tinRoof), CampDedication("s-auk")))
        wait(1_000)
        assertTrue(auk.camp.add(listOf(tinRoof), CampDedication("s-kit")))
        wait(1_000)
        assertEquals(listOf("s-kit" to CampDedication("s-auk")), net.states("auk").last().next.filter { it.hash == "h-tin" }.map { it.by to it.dedication })
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(listOf(CampSaid.NotAdded(copper)), auk.said.filterIsInstance<CampSaid.NotAdded>())
    }

    @Test
    fun `a member's dedication its host adds plain of the song a Camp ran out on plays again at once and waits no more never said not added and not sent again to the next host`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val kit = net["kit"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val copper = CardSong("Copper Moon", "Rook Ellery", null, 205_000)
        auk.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"), copperMoon.path to CampSong(copper, "h-copper"))
        net["wren"].player.mine = net["wren"].player.mine + ("h-copper" to copperMoon)
        kit.player.mine = kit.player.mine + mapOf("h-tin" to tinRoof, "h-copper" to copperMoon)
        wait(700_000)
        // Wren lacks the tin roof, and its file never comes: its dedication stays to come there.
        assertTrue(auk.camp.add(listOf(tinRoof), CampDedication("s-kit")))
        assertTrue(auk.camp.add(listOf(copperMoon)))
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(listOf(CampSaid.NotAdded(tin)), auk.said.filterIsInstance<CampSaid.NotAdded>())
        assertTrue(net["wren"].camp.ranOutAt(), "the Camp ran out on the copper moon")
        val ended = net.states("auk").last()
        assertEquals("h-copper", ended.hash)
        assertTrue(auk.camp.add(listOf(copperMoon), CampDedication("s-kit")))
        wait(1_000)
        val playing = net.states("auk").last()
        assertEquals(Triple("h-copper", "s-auk", null), Triple(playing.hash, playing.by, playing.dedication))
        assertNotEquals(ended.c, playing.c, "a new entry")
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(listOf(CampSaid.NotAdded(tin)), auk.said.filterIsInstance<CampSaid.NotAdded>())
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        val adds = net.signals(CampSignalType.ADD, "kit").filter { it.from == "auk" }.map { it.message as Message.CampSignal }
        assertTrue(adds.none { add -> add.hash == "h-copper" || add.songs.any { it.hash == "h-copper" } })
    }

    @Test
    fun `a member's dedication of their own song queued plain still unread as that song starts placed past a full window of next songs still waits and goes to a new host as it hands over`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val kit = net["kit"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val refs = List(Messages.CAMP_NEXT_MAX + 4) { SongRef("/storage/emulated/0/Music/Mine $it.mp3") }
        auk.player.songs = refs.withIndex().associate { (at, ref) -> ref.path to CampSong(CardSong("Mine $at", "Rook Ellery", null, 600_000), "h-mine-$at") } +
            (tinRoof.path to CampSong(tin, "h-tin"))
        val theirs = refs.withIndex().associate { (at, ref) -> "h-mine-$at" to ref } + ("h-tin" to tinRoof)
        net["wren"].player.mine = net["wren"].player.mine + theirs
        kit.player.mine = kit.player.mine + theirs
        assertTrue(auk.camp.add(listOf(tinRoof)))
        wait(1_000)
        refs.chunked(Messages.CAMP_ADD_MAX).forEach { songs ->
            assertTrue(auk.camp.add(songs))
            wait(1_000)
        }
        assertEquals(listOf("s-auk" to null), net.states("auk").last().next.filter { it.hash == "h-tin" }.map { it.by to it.dedication })
        // Its ADD on its way while Wren plays the tin roof, queued plain, next.
        auk.link.slowTo["f-wren"] = 3_000
        val adding = async { auk.camp.add(listOf(tinRoof), CampDedication("s-kit")) }
        runCurrent()
        net["wren"].camp.control(CampAction.NEXT)
        wait(1_000)
        assertEquals(Triple("h-tin", "s-auk", null), net.states("auk").last().let { Triple(it.hash, it.by, it.dedication) })
        wait(5_000)
        assertTrue(adding.await())
        assertEquals(Messages.CAMP_NEXT_MAX, net.states("auk").last().next.size)
        assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
        wait(5_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        val again = kit.camp.timeline!!.entries.filter { it.hash == "h-tin" && !it.gone }.map { it.by to it.dedication }
        assertTrue("s-auk" to CampDedication("s-kit") in again, again.toString())
    }

    @Test
    fun `a member's add whose ADD is not sent while its file still uploads waits no more so it frees a dedication at once and is never said not added`() = runTest {
        val net = camped(listOf("auk"), CampSettings(membersAdd = true))
        val auk = net["auk"]
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val copper = CardSong("Copper Moon", "Rook Ellery", null, 201_000)
        auk.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"), copperMoon.path to CampSong(copper, "h-copper"))
        // An earlier upload of the tin roof still goes on as this ADD hangs, then gets no answer.
        auk.files.uploading += "h-tin"
        auk.link.slowTo["f-wren"] = 10_000
        auk.link.nullAnswers["f-wren"] = 1
        val first = async { auk.camp.add(listOf(tinRoof), CampDedication("s-wren")) }
        runCurrent()
        auk.link.slowTo.clear()
        wait(10_000)
        assertFalse(first.await())
        assertTrue(auk.camp.add(listOf(copperMoon), CampDedication("s-wren")))
        auk.files.uploading.clear()
        wait(Camp.UNPLACED_MS + 2_000)
        assertFalse(CampSaid.NotAdded(tin) in auk.said)
    }

    @Test
    fun `a member's add to a Camp at its ceiling goes nowhere said nothing and frees a dedication after a while`() = runTest {
        val net = camped(listOf("kit", "auk"), CampSettings(membersAdd = true))
        val wren = net["wren"]
        val kit = net["kit"]
        val auk = net["auk"]
        val refs = List(Timeline.CAMP_QUEUE_CEILING) { SongRef("/storage/emulated/0/Music/Kit $it.mp3") }
        kit.player.songs = refs.withIndex().associate { (at, ref) -> ref.path to CampSong(CardSong("Kit $at", "Rook Ellery", null, 600_000), "h-kit-$at") }
        wren.player.mine = wren.player.mine + refs.withIndex().associate { (at, ref) -> "h-kit-$at" to ref } + ("h-tin" to tinRoof)
        refs.chunked(Messages.CAMP_ADD_MAX).forEach { songs ->
            assertTrue(kit.camp.add(songs))
            wait(1_000)
        }
        assertEquals(Timeline.CAMP_QUEUE_CEILING, wren.camp.timeline!!.entries.count { !it.gone }, "past 500, as nothing could go")
        val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
        val copper = CardSong("Copper Moon", "Rook Ellery", null, 201_000)
        auk.player.songs = mapOf(tinRoof.path to CampSong(tin, "h-tin"), copperMoon.path to CampSong(copper, "h-copper"))
        assertTrue(auk.camp.add(listOf(tinRoof), CampDedication("s-wren")))
        wait(1_000)
        assertFalse(wren.camp.timeline!!.entries.any { it.hash == "h-tin" })
        assertFalse(auk.camp.add(listOf(copperMoon), CampDedication("s-wren")), "its dedication still to come")
        wait(Camp.UNPLACED_MS)
        assertTrue(auk.said.none { it is CampSaid.NotAdded })
        assertTrue(auk.camp.add(listOf(copperMoon), CampDedication("s-wren")))
    }

    @Test
    fun `the gone list holds each goodbye 2 min four at most the oldest out first`() = runTest {
        val leavers = listOf("auk", "kit", "rook", "moss", "fern")
        val net = camped(leavers + "sage")
        val id = camp(net)
        val byes = listOf("rock", "cheers", "peace", "night", null)
        leavers.zip(byes).forEach { (name, bye) ->
            assertTrue(net[name].camp.leave(bye = bye))
            wait(1_000)
        }
        val gone = net.states("sage").last().gone
        assertEquals(listOf("s-kit", "s-rook", "s-moss", "s-fern"), gone.map { it.self })
        assertEquals(listOf("cheers", "peace", "night", null), gone.map { it.bye })
        assertEquals(leavers.zip(byes).map { (name, bye) -> CampMoment.Left(id, "s-$name", bye) }, net.moments<CampMoment.Left>("sage"))
        assertEquals(leavers.zip(byes).map { (name, bye) -> CampMoment.Left(id, "s-$name", bye) }, net.moments<CampMoment.Left>("wren"))
        wait(125_000)
        assertTrue(net.states("sage").last().gone.isEmpty())
        assertEquals(5, net.moments<CampMoment.Left>("sage").size)
    }

    @Test
    fun `after a hand-over every phone shows the old host's goodbye once with the new host`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val id = camp(net)
        assertTrue(net["wren"].camp.leave("f-kit", bye = "rock"))
        wait(60_000)
        listOf("wren", "kit", "auk").forEach { name ->
            assertEquals(listOf(CampMoment.Left(id, "s-wren", "rock")), net.moments<CampMoment.Left>(name), name)
            assertEquals(listOf(CampMoment.NewHost(id, "s-kit", "rock")), net.moments<CampMoment.NewHost>(name), name)
        }
        assertEquals("rock", (net.signals(CampSignalType.HAND_OVER).single().message as Message.CampSignal).bye)
        assertEquals(listOf("s-wren" to "rock"), net.from("kit", "auk").first().gone.map { it.self to it.bye })
        assertEquals(listOf("s-kit"), net.moments<CampMoment.Joined>("auk").map { it.self }, "no join from the new host's first list")
    }

    @Test
    fun `a goodbye from before a phone came in never shows joining again after a Leave too and one made while it stepped out does`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val id = camp(net)
        assertTrue(net["auk"].camp.leave(bye = "peace"))
        wait(30_000)
        net["wren"].camp.invite("f-rook")
        wait(1_000)
        assertTrue(net["rook"].camp.join(id))
        wait(5_000)
        assertTrue(net.moments<CampMoment.Left>("rook").isEmpty(), "Auk left before Rook came in")
        assertEquals(listOf(CampMoment.Left(id, "s-auk", "peace")), net.moments<CampMoment.Left>("kit"))
        // Kit leaves and comes back within 2 min: Auk's goodbye shows no second time.
        assertTrue(net["kit"].camp.leave())
        wait(2_000)
        assertTrue(net["kit"].camp.join(id))
        wait(5_000)
        assertEquals(listOf(CampMoment.Left(id, "s-auk", "peace"), CampMoment.Left(id, "s-kit", null)), net.moments<CampMoment.Left>("kit"), "Auk's, then Kit's own")
        // Rook steps out; Kit's goodbye meanwhile shows to Rook, back or not.
        assertTrue(net["rook"].camp.stepOut(StepOut.PAUSED))
        wait(1_000)
        assertTrue(net["kit"].camp.leave(bye = "night"))
        wait(2_000)
        net["rook"].camp.rejoin()
        wait(20_000)
        assertEquals(listOf(CampMoment.Left(id, "s-kit", null), CampMoment.Left(id, "s-kit", "night")), net.moments<CampMoment.Left>("rook"))
    }

    @Test
    fun `joins are told against a baseline none from a first list or a hand-over's and one who came while a member stepped out is`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val id = camp(net)
        assertEquals(listOf(CampMoment.Joined(id, "s-auk"), CampMoment.Joined(id, "s-kit")), net.moments<CampMoment.Joined>("wren"))
        assertEquals(listOf(CampMoment.Joined(id, "s-kit")), net.moments<CampMoment.Joined>("auk"))
        assertTrue(net.moments<CampMoment.Joined>("kit").isEmpty(), "Auk was in before Kit")
        assertTrue(net["auk"].camp.stepOut(StepOut.PAUSED))
        net["wren"].camp.invite("f-rook")
        wait(1_000)
        assertTrue(net["rook"].camp.join(id))
        wait(3_000)
        net["auk"].camp.rejoin()
        wait(16_000)
        assertEquals(listOf(CampMoment.Joined(id, "s-kit"), CampMoment.Joined(id, "s-rook")), net.moments<CampMoment.Joined>("auk"))
        // Auk leaves and joins again: a Join on every phone, none on Auk's own from its new first list.
        val before = net["auk"].moments.size
        assertTrue(net["auk"].camp.leave())
        wait(2_000)
        assertTrue(net["auk"].camp.join(id))
        wait(16_000)
        assertEquals(1, net.moments<CampMoment.Joined>("kit").count { it.self == "s-auk" })
        assertEquals(2, net.moments<CampMoment.Joined>("wren").count { it.self == "s-auk" })
        assertTrue(net["auk"].moments.drop(before).none { it is CampMoment.Joined })
    }

    @Test
    fun `a member quiet for three HEREs is listed lost still away to a 4_4 phone and found once heard again`() = runTest {
        val net = camped(listOf("auk", "kit"), v43 = setOf("auk", "kit"))
        val id = camp(net)
        // Auk's HEREs take 100 s to reach the host from now: quiet there, while Auk still hears every state.
        wait(31_000)
        net["auk"].link.slowTo["f-wren"] = 100_000
        wait(95_000)
        val listed = net.states("kit").last().members.first { it.self == "s-auk" }
        assertTrue(listed.lost)
        assertEquals(CampMemberState.STEPPED_OUT, listed.state)
        assertEquals(listOf(CampMoment.Lost(id, "s-auk")), net.moments<CampMoment.Lost>("wren"))
        assertEquals(listOf(CampMoment.Lost(id, "s-auk")), net.moments<CampMoment.Lost>("kit"))
        net["auk"].link.slowTo.clear()
        wait(40_000)
        assertFalse(net.states("kit").last().members.first { it.self == "s-auk" }.lost)
        assertEquals(listOf(CampMoment.Found(id, "s-auk")), net.moments<CampMoment.Found>("wren"))
        assertEquals(listOf(CampMoment.Found(id, "s-auk")), net.moments<CampMoment.Found>("kit"))
    }

    @Test
    fun `a drink toggle shows at once as a cue and its HERE waits for the gap a song change waits for`() = runTest {
        val net = camped(listOf("auk"), v43 = setOf("auk"))
        val id = camp(net)
        val auk = net["auk"]
        val heres = { net.signals(CampSignalType.HERE, to = "wren").map { it.message as Message.CampSignal } }
        // Right after a HERE: the toggle's waits its gap.
        val count = heres().size
        while (heres().size == count) wait(1_000)
        val last = heres().last()
        assertTrue(auk.camp.drink(true))
        assertFalse(auk.camp.drink(false), "one toggle each 30 s")
        runCurrent()
        assertEquals(CampMoment.Break(id, "s-auk"), auk.moments.last())
        wait(30_000)
        val told = heres().first { it.drink }
        assertTrue(told.at - last.at >= 10_000)
        assertTrue(net.states("auk").last().members.single().drink)
        assertEquals(listOf(CampMoment.Break(id, "s-auk")), net.moments<CampMoment.Break>("wren"))
        assertTrue(auk.camp.drink(false))
        wait(30_000)
        assertFalse(net.states("auk").last().members.single().drink)
        assertEquals(listOf(CampMoment.Back(id, "s-auk")), net.moments<CampMoment.Back>("wren"))
    }

    @Test
    fun `End's closing line goes with its last state and its END and is told on every phone`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val id = camp(net)
        net["wren"].camp.end("goodnight")
        runCurrent()
        assertEquals("goodnight", net.states("auk").last().closing)
        assertEquals(listOf("goodnight"), net.signals(CampSignalType.END).map { (it.message as Message.CampSignal).closing }.distinct())
        listOf("wren", "auk", "kit").forEach { assertEquals(listOf(CampMoment.Closed(id, "goodnight")), net.moments<CampMoment.Closed>(it), it) }
        // Not one of the lines: none.
        val plain = camped(listOf("auk"))
        plain["wren"].camp.end("bye now")
        runCurrent()
        assertNull(plain.states("auk").last().closing)
        assertTrue(plain["auk"].moments.none { it is CampMoment.Closed })
    }

    @Test
    fun `a member of a 4_4 host gets today's Camp sending it no suggestion and no cue and a 4_4 member of a 4_5 host still joins`() = runTest {
        val net = camped(listOf("auk", "kit"))
        net.relevel("wren", Messages.CAMP_LEVEL)
        val auk = net["auk"]
        auk.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        assertFalse(campSocial(auk.view, auk.state))
        assertTrue(campSocial(net["wren"].view, net["wren"].state))
        assertFalse(auk.camp.cue("riff"))
        assertEquals(CampSuggested.NOT_SENT, auk.camp.suggest(tinRoof))
        assertFalse(auk.camp.drink(true))
        assertTrue(auk.camp.askSkip())
        assertTrue(auk.camp.askSkip(), "asked again as before")
        wait(2_000)
        assertTrue(net.sent.none { (it.message as? Message.CampReact)?.cues?.isNotEmpty() == true || (it.message as? Message.CampSignal)?.suggest == true })
        // A 4.4 member of a 4.5 host.
        val mixed = camped(listOf("auk"), beforeJoins = { it.relevel("auk", Messages.CAMP_LEVEL) })
        assertEquals(CampPhase.LISTENING, mixed["auk"].view.phase)
        assertTrue(mixed["auk"].camp.react("🔥"))
        wait(1_500)
        assertEquals(listOf("🔥"), mixed["wren"].shown.map { it.emoji })
        assertTrue(mixed.states("auk").all { it.suggestAnswer == null })
    }

    @Test
    fun `a 4_4 host handing over to a 4_5 heir turns the social side on with a baseline and a 4_5 host handing to a 4_4 heir turns it off`() = runTest {
        val net = camped(listOf("kit", "auk"))
        net.relevel("wren", Messages.CAMP_LEVEL)
        assertFalse(net["auk"].camp.cue("riff"))
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertTrue(net["auk"].camp.cue("riff"))
        assertTrue(net.moments<CampMoment.Joined>("auk").isEmpty(), "Kit was in before Auk, and a hand-over's first list tells none")
        val off = camped(listOf("kit", "auk"))
        off["auk"].player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        assertEquals(CampSuggested.SENT, off["auk"].camp.suggest(tinRoof))
        off.relevel("kit", Messages.CAMP_LEVEL)
        assertTrue(off["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertFalse(campSocial(off["auk"].view, off["auk"].state))
        assertFalse(off["auk"].camp.cue("riff"))
        assertEquals(CampSuggested.NOT_SENT, off["auk"].camp.suggest(tinRoof))
    }

    @Test
    fun `nine members joining at once are nine joins on the host and no phone tells one twice`() = runTest {
        val members = listOf("auk", "kit", "rook", "moss", "fern", "sage", "teal", "lark", "dune")
        val net = camped(members)
        val id = camp(net)
        assertEquals(members.map { CampMoment.Joined(id, "s-$it") }, net.moments<CampMoment.Joined>("wren"))
        wait(30_000)
        members.forEachIndexed { at, name -> assertEquals(members.drop(at + 1).map { CampMoment.Joined(id, "s-$it") }, net.moments<CampMoment.Joined>(name), name) }
    }

    @Test
    fun `a member lost on the host stays lost on the heir with no Found till heard however the Camp grows and one grabbing a drink keeps it`() = runTest {
        val growers = listOf("moss", "fern", "sage")
        val net = camped(listOf("auk", "kit", "rook") + growers, v43 = setOf("auk", "kit", "rook"))
        val id = camp(net)
        // Out at once, to come back to the heir.
        growers.forEach { assertTrue(net[it].camp.leave()) }
        wait(31_000)
        assertTrue(net["rook"].camp.drink(true))
        // Auk's HEREs take 100 s to reach either host: quiet there, while Auk still hears every state.
        net["auk"].link.slowTo["f-wren"] = 100_000
        net["auk"].link.slowTo["f-kit"] = 100_000
        wait(95_000)
        assertTrue(net.listed("auk").lost)
        assertTrue(net.listed("rook").drink)
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        val first = net.from("kit", "rook").first().members
        assertTrue(first.single { it.self == "s-auk" }.lost)
        assertTrue(first.single { it.self == "s-rook" }.drink)
        assertTrue(net.moments<CampMoment.Found>("kit").isEmpty())
        // Three more on the heir: its longer wait between HEREs never makes Auk heard.
        growers.forEach { name ->
            assertTrue(net["kit"].camp.invite("f-$name"))
            wait(1_000)
            assertTrue(net[name].camp.join(id))
            wait(2_000)
        }
        assertTrue(net.from("kit", "rook").last().members.single { it.self == "s-auk" }.lost)
        assertTrue(net.moments<CampMoment.Found>("kit").isEmpty())
        net["auk"].link.slowTo.clear()
        wait(40_000)
        val back = net.from("kit", "rook").last().members.single { it.self == "s-auk" }
        assertFalse(back.lost)
        assertEquals(CampMemberState.LISTENING, back.state, "its REJOIN, once heard listed away")
        assertEquals(listOf(CampMoment.Found(id, "s-auk")), net.moments<CampMoment.Found>("kit"))
    }

    @Test
    fun `asks to skip count against the members heard and still in so a lost member's place and a leaver's ask go`() = runTest {
        val net = camped(listOf("auk", "kit"), v43 = setOf("auk", "kit"))
        wait(31_000)
        net["kit"].link.slowTo["f-wren"] = 100_000
        wait(95_000)
        assertTrue(net.listed("kit").lost)
        assertTrue(net["auk"].camp.askSkip())
        runCurrent()
        assertEquals(listOf("f-auk"), net["wren"].view.skipAsks.map { it.friendId }, "one listening, so one ask")
        val three = camped(listOf("auk", "kit", "rook"))
        assertTrue(three["auk"].camp.askSkip())
        runCurrent()
        assertTrue(three["auk"].camp.leave())
        runCurrent()
        assertTrue(three["kit"].camp.askSkip())
        runCurrent()
        assertTrue(three["wren"].view.skipAsks.isEmpty(), "Auk's ask went with them: one of two listening")
    }

    @Test
    fun `the host takes no suggestion from a member within 2 min of its last answer to them`() = runTest {
        val net = camped(listOf("auk"))
        val (wren, auk) = listOf(net["wren"], net["auk"])
        auk.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        assertEquals(CampSuggested.SENT, auk.camp.suggest(tinRoof))
        runCurrent()
        wren.camp.answerSuggestion(add = false)
        wait(1_000)
        wren.camp.received(net.friend("wren", "auk"), Message.CampSignal("m-soon", 0, camp(net), CampSignalType.ADD, song = bell, hash = "h-copper", suggest = true))
        runCurrent()
        assertTrue(wren.view.suggestions.isEmpty())
        wait(120_000)
        wren.camp.received(net.friend("wren", "auk"), Message.CampSignal("m-later", 0, camp(net), CampSignalType.ADD, song = bell, hash = "h-copper", suggest = true))
        runCurrent()
        assertEquals(listOf("m-later"), wren.view.suggestions.map { it.id })
    }

    @Test
    fun `the host's own dedication note is cut to one line and cleaned as everyone else reads it`() = runTest {
        val net = camped(listOf("auk"))
        val wren = net["wren"]
        wren.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        assertTrue(wren.camp.add(listOf(tinRoof), CampDedication("s-auk", "this solo\nis yours \u202E" + "🎸".repeat(40))))
        wait(1_000)
        val own = wren.camp.timeline!!.entries.first { it.hash == "h-tin" }.dedication!!
        assertEquals(net.states("auk").last().next.first { it.hash == "h-tin" }.dedication, own)
        assertTrue(own.note!!.length <= Messages.CAMP_NOTE_MAX && '\n' !in own.note && '\u202E' !in own.note)
    }

    @Test
    fun `a 4_5 member sees a 4_4 member's join and goodbye`() = runTest {
        val net = camped(listOf("kit", "auk"), beforeJoins = { it.relevel("auk", Messages.CAMP_LEVEL) })
        val id = camp(net)
        assertEquals(listOf(CampMoment.Joined(id, "s-auk")), net.moments<CampMoment.Joined>("kit"))
        // As a 4.4 phone leaves: no goodbye line.
        assertTrue(net["auk"].camp.leave())
        wait(2_000)
        assertEquals(listOf(CampMoment.Left(id, "s-auk", null)), net.moments<CampMoment.Left>("kit"))
    }

    @Test
    fun `a 4_4 heir's states carry no gone list so its members show no goodbye from the old host`() = runTest {
        val net = camped(listOf("kit", "auk"))
        val id = camp(net)
        net.relevel("kit", Messages.CAMP_LEVEL)
        net["auk"].link.online = false
        assertTrue(net["wren"].camp.leave("f-kit", bye = "rock"))
        wait(2_000)
        // The heir's first state as a 4.4 phone sends it: without the keys it does not know.
        val first = net.from("kit", "auk").first().copy(gone = emptyList())
        net["auk"].link.online = true
        net["auk"].camp.received(net.friend("auk", "kit"), first)
        runCurrent()
        assertTrue(net.moments<CampMoment.Left>("auk").isEmpty())
        assertEquals(listOf(CampMoment.NewHost(id, "s-kit", null)), net.moments<CampMoment.NewHost>("auk"))
    }

    @Test
    fun `a suggestion's answer goes when its member leaves and back in the Camp they find none`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val (wren, auk) = listOf(net["wren"], net["auk"])
        val id = camp(net)
        auk.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        assertEquals(CampSuggested.SENT, auk.camp.suggest(tinRoof))
        runCurrent()
        wren.camp.answerSuggestion(add = false)
        wait(1_000)
        assertNotNull(net.states("auk").last().suggestAnswer)
        assertTrue(auk.camp.leave())
        wait(2_000)
        val before = net.states("auk").size
        assertTrue(auk.camp.join(id))
        wait(16_000)
        assertTrue(net.states("auk").drop(before).isNotEmpty())
        assertTrue(net.states("auk").drop(before).all { it.suggestAnswer == null })
    }

    @Test
    fun `a host who passes the mic keeps the new host's name till its next Camp or Not now and a member who leaves has none`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val id = camp(net)
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertEquals(CampPhase.INVITED, net["wren"].view.phase, "out, and asked back in by Kit")
        assertEquals("kit", net["wren"].view.micTo)
        assertTrue(net["auk"].camp.leave())
        runCurrent()
        assertNull(net["auk"].view.micTo)
        assertTrue(net["wren"].camp.join(id))
        wait(2_000)
        assertNull(net["wren"].view.micTo, "in again")
        val away = camped(listOf("kit"))
        assertTrue(away["wren"].camp.leave("f-kit"))
        wait(2_000)
        away["wren"].camp.notNow(away["wren"].view.invites.single().campId)
        assertEquals(CampPhase.NONE, away["wren"].view.phase)
        away["rook"].player.now = playing
        assertTrue(away["rook"].camp.start(listOf("f-wren"), CampSettings()))
        runCurrent()
        assertEquals(CampPhase.INVITED, away["wren"].view.phase, "asked into Rook's Camp")
        assertNull(away["wren"].view.micTo)
        val own = camped(listOf("kit"))
        assertTrue(own["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertTrue(own["wren"].camp.start(listOf("f-rook"), CampSettings()))
        assertNull(own["wren"].view.micTo, "hosting its own")
    }

    @Test
    fun `a suggestion that does not reach the host says so apart from one the wait holds and may go again`() = runTest {
        val net = camped(listOf("auk"))
        val auk = net["auk"]
        auk.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        auk.link.online = false
        assertEquals(CampSuggested.NOT_SENT, auk.camp.suggest(tinRoof))
        auk.link.online = true
        assertEquals(CampSuggested.SENT, auk.camp.suggest(tinRoof))
        assertEquals(CampSuggested.WAIT, auk.camp.suggest(tinRoof))
    }

    @Test
    fun `a suggestion still on its way when the host hands over holds nothing and the new host's answer comes back`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val auk = net["auk"]
        auk.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        auk.link.slowTo["f-wren"] = 10_000
        val first = async { auk.camp.suggest(tinRoof) }
        runCurrent()
        auk.link.slowTo.clear()
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        wait(10_000)
        assertEquals(CampSuggested.NOT_SENT, first.await(), "held for a host gone")
        assertEquals(CampSuggested.SENT, auk.camp.suggest(tinRoof))
        runCurrent()
        val ask = net.signals(CampSignalType.ADD, to = "kit").single().message.id
        net["kit"].camp.answerSuggestion(add = false)
        wait(1_000)
        assertEquals(CampSuggestAnswer(ask, added = false), auk.view.suggestAnswer)
    }

    @Test
    fun `a suggestion that fails late leaves a newer one to the new host waiting`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val auk = net["auk"]
        auk.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        auk.link.slowTo["f-wren"] = 10_000
        auk.link.nullAnswers["f-wren"] = 1
        val first = async { auk.camp.suggest(tinRoof) }
        runCurrent()
        auk.link.slowTo.clear()
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertEquals(CampSuggested.SENT, auk.camp.suggest(tinRoof))
        wait(10_000)
        assertEquals(CampSuggested.NOT_SENT, first.await())
        assertEquals(CampSuggested.WAIT, auk.camp.suggest(tinRoof), "the newer one still waits")
        val ask = net.signals(CampSignalType.ADD, to = "kit").single().message.id
        net["kit"].camp.answerSuggestion(add = true)
        wait(1_000)
        assertEquals(CampSuggestAnswer(ask, added = true), auk.view.suggestAnswer)
    }

    @Test
    fun `a suggestion still on its way when its member joins another Camp holds nothing there`() = runTest {
        val net = camped(listOf("auk"))
        val auk = net["auk"]
        auk.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        auk.link.slowTo["f-wren"] = 10_000
        val first = async { auk.camp.suggest(tinRoof) }
        runCurrent()
        auk.link.slowTo.clear()
        assertTrue(auk.camp.leave())
        net["rook"].player.now = playing
        assertTrue(net["rook"].camp.start(listOf("f-auk"), CampSettings()))
        runCurrent()
        assertTrue(auk.camp.join(net["rook"].view.campId!!))
        wait(2_000)
        assertEquals(CampPhase.LISTENING, auk.view.phase)
        wait(10_000)
        assertEquals(CampSuggested.NOT_SENT, first.await())
        assertEquals(CampSuggested.SENT, auk.camp.suggest(tinRoof), "Rook's Camp waits on nothing")
    }

    @Test
    fun `a suggestion whose song is still being read when the host hands over goes to no old host`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val auk = net["auk"]
        auk.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        auk.player.songMs = mapOf(tinRoof.path to 5_000)
        val first = async { auk.camp.suggest(tinRoof) }
        runCurrent()
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertEquals("f-kit", auk.view.hostId)
        wait(5_000)
        assertEquals(CampSuggested.NOT_SENT, first.await())
        assertTrue(net.signals(CampSignalType.ADD, to = "wren").isEmpty(), "nothing asked of the old host")
        auk.player.songMs = emptyMap()
        assertEquals(CampSuggested.SENT, auk.camp.suggest(tinRoof))
        runCurrent()
        val ask = net.signals(CampSignalType.ADD, to = "kit").single().message.id
        net["kit"].camp.answerSuggestion(add = false)
        wait(1_000)
        assertEquals(CampSuggestAnswer(ask, added = false), auk.view.suggestAnswer)
    }

    @Test
    fun `a suggestion called off on its way lets the next one go`() = runTest {
        val net = camped(listOf("auk"))
        val auk = net["auk"]
        auk.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        auk.link.slowTo["f-wren"] = 10_000
        val first = launch { auk.camp.suggest(tinRoof) }
        runCurrent()
        auk.link.slowTo.clear()
        first.cancel()
        runCurrent()
        assertEquals(CampSuggested.SENT, auk.camp.suggest(tinRoof))
    }

    @Test
    fun `a host who passed the mic has no name left once the new host's Camp ends with no other invite`() = runTest {
        val net = camped(listOf("kit"))
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertEquals("kit", net["wren"].view.micTo)
        net["kit"].camp.end()
        runCurrent()
        assertEquals(CampPhase.NONE, net["wren"].view.phase)
        assertNull(net["wren"].view.micTo)
    }

    @Test
    fun `two suggestions held in the same millisecond each keep only their own hold`() = runTest {
        val net = camped(listOf("auk", "kit"))
        val auk = net["auk"]
        auk.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"))
        auk.link.slowTo["f-wren"] = 10_000
        auk.link.slowTo["f-kit"] = 20_000
        val first = async { auk.camp.suggest(tinRoof) }
        runCurrent()
        val at = currentTime
        assertTrue(net["wren"].camp.leave("f-kit"))
        runCurrent()
        assertEquals("f-kit", auk.view.hostId)
        val second = async { auk.camp.suggest(tinRoof) }
        runCurrent()
        assertEquals(at, currentTime, "both held at one time")
        auk.link.slowTo.clear()
        wait(10_000)
        assertEquals(CampSuggested.NOT_SENT, first.await())
        assertEquals(CampSuggested.WAIT, auk.camp.suggest(tinRoof), "the second still held")
        wait(10_000)
        assertEquals(CampSuggested.SENT, second.await())
    }

    // Reactions (4.3, rx1)

    @Test
    fun `a reaction floats on your own screen at once before any answer and none waits for a screen that opens later`() = runTest {
        val net = camped(listOf("kit", "juniper"), v43 = setOf("wren", "kit", "juniper"))
        val kit = net["kit"]
        kit.link.online = false
        assertTrue(kit.camp.react("🔥"))
        runCurrent()
        assertEquals(listOf("🔥" to "s-kit"), kit.shown.map { it.emoji to it.self })
        assertTrue(net.sent.none { it.message is Message.CampReact }, "nothing went: the link is down")
        assertTrue(net["wren"].shown.isEmpty())
        assertTrue(kit.camp.reactions.replayCache.isEmpty(), "a Camp screen opened later finds none waiting")
        // Not one of the six, or out of a Camp: nothing.
        assertFalse(kit.camp.react("💩"))
        assertFalse(net["rook"].camp.react("🔥"))
        runCurrent()
        assertEquals(1, kit.shown.size)
    }

    @Test
    fun `a reaction goes through the host to every member with who sent it`() = runTest {
        // A member on 4.2, which its reactions never reached, is in no Camp of 4.4 (ss1).
        val net = camped(members = listOf("kit", "juniper"), v43 = setOf("wren", "kit", "juniper"))
        val (wren, kit, juniper) = listOf("wren", "kit", "juniper").map { net[it] }
        assertTrue(kit.camp.react("❤️"))
        assertTrue(wren.camp.react("🤘"))
        advanceTimeBy(1_500)
        runCurrent()
        // Kit's goes to the host only, in a Camp message: nothing to acknowledge, nothing kept, no signal.
        val reacts = net.sent.filter { it.message is Message.CampReact }
        assertEquals(setOf("kit" to "wren"), reacts.map { it.from to it.to }.toSet())
        assertTrue(reacts.all { sent -> (sent.message as Message.CampReact).reactions.all { it.self == null } })
        val both = setOf("s-kit" to "❤️", "s-wren" to "🤘")
        assertEquals(both, wren.shown.map { it.self to it.emoji }.toSet())
        assertEquals(2, wren.shown.size)
        // Kit's own first, at once, and not again when the host sends it on.
        assertEquals(listOf("s-kit" to "❤️", "s-wren" to "🤘"), kit.shown.map { it.self to it.emoji })
        assertEquals(both, juniper.shown.map { it.self to it.emoji }.toSet())
        assertEquals(2, juniper.shown.size)
        assertTrue(net.states("juniper").any { it.reactions.isNotEmpty() })
        // What a member keeps of a state carries none, so one who comes to host sends none of them on.
        assertTrue(juniper.view.state!!.reactions.isEmpty())
        assertTrue(wren.view.state!!.reactions.isEmpty())
    }

    @Test
    fun `members who are not each other's friends see each other's reactions each by who the members' list says sent it`() = runTest {
        val net = meeting()
        val (kit, auk) = listOf("kit", "auk").map { net[it] }
        assertTrue(kit.state.friends.none { it.name == "auk" } && auk.state.friends.none { it.name == "kit" })
        assertTrue(kit.camp.react("❤️"))
        assertTrue(auk.camp.react("🔥"))
        wait(1_500)
        assertEquals(listOf("s-auk" to "🔥"), kit.shown.filter { it.self != "s-kit" }.map { it.self to it.emoji })
        assertEquals(listOf("s-kit" to "❤️"), auk.shown.filter { it.self != "s-auk" }.map { it.self to it.emoji })
        // The Camp screen finds the face by the member entry with that self (campReactor).
        assertTrue(kit.view.state!!.members.any { it.self == "s-auk" })
        assertTrue(auk.view.state!!.members.any { it.self == "s-kit" })
    }

    @Test
    fun `members who are not each other's friends see each other's reactions under the member who takes the Camp over`() = runTest {
        val net = meeting(listOf("kit", "auk", "rook"), apart = listOf("auk", "rook"))
        val (auk, rook) = listOf("auk", "rook").map { net[it] }
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        assertEquals(listOf<String?>("f-kit", "f-kit"), listOf(auk.view.hostId, rook.view.hostId))
        assertTrue(auk.camp.react("❤️"))
        assertTrue(rook.camp.react("🔥"))
        wait(1_500)
        assertEquals(listOf("s-rook" to "🔥"), auk.shown.filter { it.self != "s-auk" }.map { it.self to it.emoji })
        assertEquals(listOf("s-auk" to "❤️"), rook.shown.filter { it.self != "s-rook" }.map { it.self to it.emoji })
        assertTrue(auk.view.state!!.members.any { it.self == "s-rook" })
        assertTrue(rook.view.state!!.members.any { it.self == "s-auk" })
    }

    @Test
    fun `a member's reactions name them as the members' list does listed from when the host knows who they are`() = runTest {
        val net = camped(beforeJoins = { it.change("wren", kitIs(null)) })
        val (kit, auk) = listOf("kit", "auk").map { net[it] }
        val hostListed = mutableListOf<String?>()
        backgroundScope.launch { net["wren"].camp.reactions.collect { hostListed += net["wren"].view.state!!.members.single { it.name == "kit" }.self } }
        runCurrent()
        assertTrue(kit.camp.react("❤️"))
        wait(1_500)
        assertNull(auk.view.state!!.members.single { it.name == "kit" }.self, "no one knows who they are yet")
        // Kit's profile reaches the host mid-Camp, after their join.
        net.change("wren", kitIs("s-kit"))
        assertTrue(kit.camp.react("🔥"))
        assertTrue(kit.camp.cue("riff"))
        wait(1_500)
        assertEquals("s-kit", auk.view.state!!.members.single { it.name == "kit" }.self)
        for (name in listOf("wren", "auk")) assertEquals(listOf(CampMoment.Said(camp(net), "s-kit", "riff")), net.moments<CampMoment.Said>(name), name)
        assertEquals(listOf(CampMoment.Joined(camp(net), "s-kit")), net.moments<CampMoment.Joined>("auk"), "one note that they came in, the first any phone could give")
        // Never through a profile today (Huddle sets who they are once): a record that says otherwise later renames no one.
        net.change("wren", kitIs("s-other"))
        assertTrue(kit.camp.react("👏"))
        assertTrue(kit.camp.cue("solo"))
        wait(1_500)
        for (name in listOf("wren", "auk")) assertEquals(listOf("s-kit" to "riff", "s-kit" to "solo"), net.moments<CampMoment.Said>(name).map { it.self to it.code }, name)
        val expected = listOf(null to "❤️", "s-kit" to "🔥", "s-kit" to "👏")
        assertEquals(expected, auk.shown.map { it.self to it.emoji })
        assertEquals(expected, net["wren"].shown.map { it.self to it.emoji })
        assertEquals("s-kit", auk.view.state!!.members.single { it.name == "kit" }.self)
        assertEquals(listOf(null, "s-kit", "s-kit"), hostListed, "the host's own list names them before their float shows")
    }

    @Test
    fun `a member's song and goodbye are theirs once the host knows who they are though they never reacted`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true), beforeJoins = { it.change("wren", kitIs(null)) })
        val (wren, kit, auk) = listOf("wren", "kit", "auk").map { net[it] }
        net.change("wren", kitIs("s-kit"))
        val note = CampDedication("s-auk", "for you")
        kit.player.songs = mapOf(tinSong.path to CampSong(tin, "h-tin"))
        wren.player.mine = wren.player.mine + ("h-tin" to tinSong)
        assertTrue(kit.camp.add(listOf(tinSong), note))
        wait(1_000)
        assertEquals("s-kit", auk.view.state!!.members.single { it.name == "kit" }.self, "listed by the song they sent")
        assertEquals("s-kit" to note, wren.camp.timeline!!.entries.single { it.hash == "h-tin" }.let { it.by to it.dedication })
        assertTrue(kit.camp.leave())
        wait(2_000)
        assertEquals(listOf("s-kit"), net.moments<CampMoment.Left>("auk").map { it.self })
    }

    @Test
    fun `a member is listed by who they are at the next word from them once the host knows`() = runTest {
        val net = camped(beforeJoins = { it.change("wren", kitIs(null)) })
        net.change("wren", kitIs("s-kit"))
        net["wren"].camp.received(net.friend("wren", "kit"), Message.CampSignal("m-here", 0, camp(net), CampSignalType.HERE))
        // Well before the next heartbeat.
        wait(Camp.COALESCE_MS + 100)
        assertEquals("s-kit", net["auk"].view.state!!.members.single { it.name == "kit" }.self)
    }

    @Test
    fun `a member who says they are the host is listed and floats as no one never as the host`() = runTest {
        // Two phones of one person: a backup of the first restored on the second gives both one self (HuddleState.restored).
        val net = camped(listOf("auk", "kit"), beforeJoins = {
            it.change("wren", kitIs("s-wren"))
            it.change("kit") { huddle -> huddle.copy(self = "s-wren") }
        })
        assertTrue(net["kit"].camp.react("❤️"))
        wait(1_500)
        assertEquals(listOf("s-auk", null), net["auk"].view.state!!.members.sortedBy { it.name }.map { it.self })
        for (name in listOf("wren", "auk")) assertEquals(listOf(null to "❤️"), net[name].shown.map { it.self to it.emoji }, name)
    }

    @Test
    fun `a member listed as no one has their phrases celebrations thanks and drinks passed on to no phone and their hearts to every one`() = runTest {
        // A KJB on 4.6.0 reads one that names no one as its own ("You start a celebration").
        val net = camped(listOf("auk", "kit"), beforeJoins = { it.change("wren", kitIs("s-auk")) })
        val kit = net["kit"]
        assertTrue(kit.camp.react("❤️"))
        listOf("riff", "cheers", "thanks").forEach { assertTrue(kit.camp.cue(it), it) }
        assertTrue(kit.camp.drink(true))
        wait(1_500)
        assertEquals(setOf("riff", "cheers", "thanks", "drink"), net.sent.mapNotNull { it.message as? Message.CampReact }.flatMap { it.cues }.mapTo(HashSet()) { it.code }, "Kit's phone sends them")
        for (name in listOf("wren", "auk")) {
            assertEquals(emptyList(), net[name].moments.filter { it is CampMoment.Said || it is CampMoment.Celebrated || it is CampMoment.Thanked || it is CampMoment.Break }, name)
            assertEquals(listOf(null to "❤️"), net[name].shown.map { it.self to it.emoji }, name)
        }
        assertTrue(net.states("auk").all { it.cues.isEmpty() }, "none on the way to Auk")
        assertTrue(net["auk"].camp.cue("rockout"), "Kit's celebration, seen by no one, holds back no other")
    }

    @Test
    fun `a member who claims another member's self at their join or the host's later is listed and floats as no one`() = runTest {
        // Another's from their join on, or the host's by the first profile that says who they are, after it.
        for ((atJoin, later) in listOf("s-auk" to "s-auk", null to "s-wren")) {
            val net = camped(listOf("auk", "kit"), beforeJoins = { it.change("wren", kitIs(atJoin)) })
            val (kit, auk) = listOf("kit", "auk").map { net[it] }
            assertNull(auk.view.state!!.members.single { it.name == "kit" }.self, later)
            net.change("wren", kitIs(later))
            assertTrue(kit.camp.react("❤️"))
            wait(1_500)
            assertEquals(listOf(null to "❤️"), auk.shown.map { it.self to it.emoji }, later)
            assertEquals(listOf(null to "❤️"), net["wren"].shown.map { it.self to it.emoji }, later)
            assertEquals(listOf("s-auk", null), auk.view.state!!.members.sortedBy { it.name }.map { it.self }, later)
        }
    }

    @Test
    fun `a member who claims another member's self after their join floats as no one and the next host lists each friend once`() = runTest {
        val net = camped(listOf("kit", "auk", "rook"), beforeJoins = { it.change("wren", kitIs(null)) })
        val (kit, auk, rook) = listOf("kit", "auk", "rook").map { net[it] }
        net.change("wren", kitIs("s-auk"))
        assertTrue(kit.camp.react("❤️"))
        wait(1_500)
        assertEquals(listOf(null to "❤️"), auk.shown.map { it.self to it.emoji })
        assertEquals(1, auk.view.state!!.members.count { it.self == "s-auk" })
        assertTrue(net["wren"].camp.leave("f-rook"))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, rook.view.phase)
        assertEquals(listOf<String?>("s-auk"), rook.view.state!!.members.map { it.self })
    }

    @Test
    fun `a member who takes over from a host that listed two by one self lists that friend once`() = runTest {
        // A host on 4.6.0 lists each member by whoever their KJB says they are.
        val net = camped(listOf("rook", "auk", "kit"))
        val rook = net["rook"]
        val listed = rook.view.state!!
        net["wren"].link.online = false
        rook.camp.received(net.friend("rook", "wren"), listed.copy(seq = listed.seq + 10, members = listed.members.map { if (it.name == "kit") it.copy(self = "s-auk") else it }))
        wait(Camp.HAND_OVER_MS + 2_000)
        assertEquals(CampPhase.HOSTING, rook.view.phase)
        assertEquals(listOf("auk" to "s-auk"), rook.view.state!!.members.map { it.name to it.self })
    }

    @Test
    fun `a member who takes over from a host that listed another by its own self lists that host no more`() = runTest {
        val net = camped(listOf("rook", "auk", "kit"))
        val rook = net["rook"]
        val listed = rook.view.state!!
        // As a host on 4.6.0 lists Kit when Kit's KJB says it is Wren, the host.
        rook.camp.received(net.friend("rook", "wren"), listed.copy(seq = listed.seq + 10, members = listed.members.map { if (it.name == "kit") it.copy(self = "s-wren") else it }))
        net["wren"].link.online = false
        wait(Camp.HAND_OVER_MS + 2_000)
        assertEquals(CampPhase.HOSTING, rook.view.phase)
        assertEquals(listOf("auk" to "s-auk"), rook.view.state!!.members.map { it.name to it.self })
    }

    @Test
    fun `a member listed as no one who claims another member's self leaves with no goodbye under it`() = runTest {
        val net = camped(listOf("auk", "kit", "rook"), beforeJoins = { it.change("wren", kitIs("s-auk")) })
        assertTrue(net["kit"].camp.leave())
        wait(2_000)
        assertTrue(net["wren"].view.state!!.members.none { it.name == "kit" })
        assertEquals(List(3) { emptyList<Any>() }, listOf(net.moments<CampMoment.Left>("wren"), net.moments<CampMoment.Left>("rook"), net["rook"].view.state!!.gone), "the host's goodbyes, Rook's, the gone list")
    }

    @Test
    fun `a member listed as no one dedicates nothing and their song still goes in as the add rules say`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true), beforeJoins = { it.change("wren", kitIs(null)) })
        val wren = net["wren"]
        wren.player.mine = wren.player.mine + ("h-tin" to tinSong)
        // Straight to the host's Camp, as Huddle hands it on, so what it throws is seen here.
        val failed = runCatching { wren.camp.received(net.friend("wren", "kit"), Message.CampSignal("m-add", 1, camp(net), CampSignalType.ADD, song = tin, hash = "h-tin", dedication = CampDedication("s-auk", "for you"))) }.exceptionOrNull()
        assertNull(failed, "the host's Camp fails on their song")
        wait(1_000)
        val entry = wren.camp.timeline!!.entries.single { it.hash == "h-tin" && !it.gone }
        wren.camp.control(CampAction.NEXT)
        wait(2_000)
        assertEquals(listOf(null, null, "h-tin", emptyList<Any>()), listOf(entry.by, entry.dedication, wren.view.state!!.hash, net.moments<CampMoment.Dedicated>("auk")), "the song's credit and dedication, the song playing, the dedications told")
    }

    @Test
    fun `a member listed as no one who claims another member's self adds and dedicates nothing in their name`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true), beforeJoins = { it.change("wren", kitIs("s-auk")) })
        val (wren, kit) = listOf("wren", "kit").map { net[it] }
        kit.player.songs = mapOf(tinSong.path to CampSong(tin, "h-tin"))
        wren.player.mine = wren.player.mine + ("h-tin" to tinSong)
        assertTrue(kit.camp.add(listOf(tinSong), CampDedication("s-wren", "for you")))
        wait(1_000)
        assertEquals(null to null, wren.camp.timeline!!.entries.single { it.hash == "h-tin" }.let { it.by to it.dedication })
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(emptyList(), kit.said.filterIsInstance<CampSaid.NotAdded>(), "their song went in, plain")
    }

    @Test
    fun `a member listed as no one whose dedicated song plays at once in a Camp that ran out is never told it was not added`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true), beforeJoins = { it.change("wren", kitIs("s-auk")) })
        val (wren, kit) = listOf("wren", "kit").map { net[it] }
        kit.player.songs = mapOf(tinSong.path to CampSong(tin.copy(durationMs = 600_000), "h-tin"))
        wren.player.mine = wren.player.mine + ("h-tin" to tinSong)
        wait(700_000)
        assertTrue(wren.camp.ranOutAt(), "the Camp ran out")
        assertTrue(kit.camp.add(listOf(tinSong), CampDedication("s-wren", "for you")))
        wait(1_000)
        assertEquals(Triple("h-tin", null, null), kit.view.state!!.let { Triple(it.hash, it.by, it.dedication) })
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(emptyList(), kit.said.filterIsInstance<CampSaid.NotAdded>())
    }

    @Test
    fun `a member's dedicated song that was lost is said not added and goes to a new host though one listed as no one has it queued`() = runTest {
        val net = camped(listOf("auk", "kit", "rook"), CampSettings(membersAdd = true), beforeJoins = { it.change("wren", kitIs("s-auk")) })
        val (wren, kit, auk) = listOf("wren", "kit", "auk").map { net[it] }
        listOf(kit, auk).forEach { it.player.songs = mapOf(tinSong.path to CampSong(tin, "h-tin")) }
        wren.player.mine = wren.player.mine + ("h-tin" to tinSong)
        assertTrue(kit.camp.add(listOf(tinSong)))
        wait(1_000)
        assertEquals(listOf<String?>(null), auk.view.state!!.next.filter { it.hash == "h-tin" }.map { it.by })
        auk.link.signalsLost[CampSignalType.ADD] = 1
        val note = CampDedication("s-rook", "for you")
        assertTrue(auk.camp.add(listOf(tinSong), note))
        wait(Camp.UNPLACED_MS + 2_000)
        val told = auk.said.filterIsInstance<CampSaid.NotAdded>()
        assertTrue(wren.camp.leave("f-rook"))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, net["rook"].view.phase)
        val again = net.signals(CampSignalType.ADD, "rook").filter { it.from == "auk" }.map { (it.message as Message.CampSignal).dedication }
        assertEquals(listOf(CampSaid.NotAdded(tin)) to listOf<CampDedication?>(note), told to again)
    }

    @Test
    fun `a member's dedicated song that was lost is said not added though one listed as no one has it playing at once in a Camp that ran out`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true), beforeJoins = { it.change("wren", kitIs("s-auk")) })
        val (wren, kit, auk) = listOf("wren", "kit", "auk").map { net[it] }
        val long = tin.copy(durationMs = 600_000)
        listOf(kit, auk).forEach { it.player.songs = mapOf(tinSong.path to CampSong(long, "h-tin")) }
        wren.player.mine = wren.player.mine + ("h-tin" to tinSong)
        wait(700_000)
        assertTrue(wren.camp.ranOutAt(), "the Camp ran out")
        auk.link.signalsLost[CampSignalType.ADD] = 1
        assertTrue(auk.camp.add(listOf(tinSong), CampDedication("s-wren", "for you")))
        wait(1_000)
        assertTrue(kit.camp.add(listOf(tinSong)))
        wait(1_000)
        assertEquals("h-tin" to null, auk.view.state!!.let { it.hash to it.by })
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(listOf(CampSaid.NotAdded(long)), auk.said.filterIsInstance<CampSaid.NotAdded>())
    }

    @Test
    fun `a member listed as no one as they dedicate a song and named while it waits is not told it was not added and sends a new host nothing again`() = runTest {
        // It waits for its file or for Wren's library, or its file comes to a Camp that ran out, which plays it at once.
        val ends = listOf(false to false, true to false, false to true).map { (library, ranOut) ->
            val case = "library $library, ran out $ranOut"
            val net = camped(listOf("auk", "kit", "rook"), CampSettings(membersAdd = true), beforeJoins = { it.change("wren", kitIs(null)) })
            val (wren, kit) = listOf("wren", "kit").map { net[it] }
            kit.player.songs = mapOf(tinSong.path to CampSong(tin.copy(durationMs = 600_000), "h-tin"))
            if (ranOut) wait(700_000)
            assertEquals(ranOut, wren.camp.ranOutAt(), case)
            if (library) {
                wren.player.mine = wren.player.mine + ("h-tin" to tinSong)
                wren.player.libraryRead = false
            }
            assertTrue(kit.camp.add(listOf(tinSong), CampDedication("s-auk", "for you")), case)
            wait(1_000)
            net.change("wren", kitIs("s-kit"))
            wren.camp.received(net.friend("wren", "kit"), Message.CampSignal("m-here", 0, camp(net), CampSignalType.HERE))
            wait(1_000)
            assertEquals("s-kit" to true, kit.view.state!!.let { state -> state.members.single { it.name == "kit" }.self to (state.next.none { it.hash == "h-tin" } && state.hash != "h-tin") }, "named, the song still waiting: $case")
            if (library) wren.player.libraryRead = true else wren.files.here["h-tin"] = tinSong
            wait(2_000)
            assertEquals(null to null, wren.camp.timeline!!.entries.single { it.hash == "h-tin" }.let { it.by to it.dedication }, case)
            wait(Camp.UNPLACED_MS + 2_000)
            val told = kit.said.filterIsInstance<CampSaid.NotAdded>()
            assertTrue(wren.camp.leave("f-rook"), case)
            wait(2_000)
            assertEquals(CampPhase.HOSTING, net["rook"].view.phase, case)
            told to net.signals(CampSignalType.ADD, "rook").count { it.from == "kit" }
        }
        assertEquals(List(3) { emptyList<CampSaid>() to 0 }, ends, "told not added, sent again: by its file, the library, after the Camp ran out")
    }

    @Test
    fun `a member listed as no one as they dedicate a song to one just gone and named by it is not told it was not added`() = runTest {
        for (ranOut in listOf(false, true)) {
            val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true), beforeJoins = { it.change("wren", kitIs(null)) })
            val (wren, kit) = listOf("wren", "kit").map { net[it] }
            kit.player.songs = mapOf(tinSong.path to CampSong(tin.copy(durationMs = 600_000), "h-tin"))
            wren.player.mine = wren.player.mine + ("h-tin" to tinSong)
            if (ranOut) wait(700_000)
            assertEquals(ranOut, wren.camp.ranOutAt())
            net.change("wren", kitIs("s-kit"))
            // Kit's list still has Rook, whom Wren's has no more: Wren adds the song plain.
            val listed = kit.view.state!!
            kit.camp.received(net.friend("kit", "wren"), listed.copy(seq = listed.seq + 1, members = listed.members + listed.members.single { it.name == "auk" }.copy(self = "s-rook", name = "rook")))
            assertTrue(kit.camp.add(listOf(tinSong), CampDedication("s-rook", "for you")))
            wait(1_000)
            assertEquals("s-kit" to null, wren.camp.timeline!!.entries.single { it.hash == "h-tin" }.let { it.by to it.dedication })
            wait(Camp.UNPLACED_MS + 2_000)
            assertEquals(emptyList(), kit.said.filterIsInstance<CampSaid.NotAdded>(), "ran out: $ranOut")
        }
    }

    @Test
    fun `a member's dedicated song its host added by no one is not said not added when a new host that names them never gets it`() = runTest {
        val net = camped(listOf("rook", "auk", "kit"), CampSettings(membersAdd = true), beforeJoins = { it.change("wren", kitIs(null)) })
        val (wren, kit, rook) = listOf("wren", "kit", "rook").map { net[it] }
        kit.player.songs = mapOf(tinSong.path to CampSong(tin, "h-tin"))
        assertTrue(kit.camp.add(listOf(tinSong), CampDedication("s-auk", "for you")))
        wait(1_000)
        net.change("wren", kitIs("s-kit"))
        wren.camp.received(net.friend("wren", "kit"), Message.CampSignal("m-here", 0, camp(net), CampSignalType.HERE))
        wait(1_000)
        assertEquals("s-kit", kit.view.state!!.members.single { it.name == "kit" }.self)
        // The song goes in, no state with it reaches Kit, and Wren is heard no more.
        wren.link.failStates["f-kit"] = 100
        wren.files.here["h-tin"] = tinSong
        wait(2_000)
        assertEquals(listOf(listOf<String?>(null), emptyList()), listOf(rook, kit).map { phone -> phone.view.state!!.next.filter { it.hash == "h-tin" }.map { it.by } }, "in Rook's list of songs, not in Kit's")
        wren.link.online = false
        kit.link.signalsLost[CampSignalType.ADD] = 1
        wait(Camp.HAND_OVER_MS + 5_000)
        assertEquals(CampPhase.HOSTING to "f-rook", rook.view.phase to kit.view.hostId)
        assertEquals(0, kit.link.signalsLost[CampSignalType.ADD], "Kit's song went to Rook, and was lost")
        assertEquals(listOf("s-kit") to listOf<String?>(null), kit.view.state!!.let { state -> state.members.filter { it.name == "kit" }.map { it.self } to state.next.filter { it.hash == "h-tin" }.map { it.by } })
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(emptyList(), kit.said.filterIsInstance<CampSaid.NotAdded>())
    }

    @Test
    fun `a named member's dedicated song lost at both hosts is said not added though the song by no one is in at the new host`() = runTest {
        val net = camped(listOf("rook", "kit", "auk"), CampSettings(membersAdd = true), beforeJoins = { it.change("wren") { huddle -> huddle.copy(friends = huddle.friends.map { friend -> if (friend.name == "auk") friend.copy(self = null) else friend }) } })
        val (wren, kit, auk) = listOf("wren", "kit", "auk").map { net[it] }
        listOf(kit, auk).forEach { it.player.songs = mapOf(tinSong.path to CampSong(tin, "h-tin")) }
        wren.player.mine = wren.player.mine + ("h-tin" to tinSong)
        assertTrue(auk.camp.add(listOf(tinSong)))
        wait(1_000)
        // To Wren, then to Rook.
        kit.link.signalsLost[CampSignalType.ADD] = 2
        assertTrue(kit.camp.add(listOf(tinSong), CampDedication("s-rook", "for you")))
        wait(1_000)
        assertEquals(1, kit.link.signalsLost[CampSignalType.ADD])
        wren.link.online = false
        wait(Camp.HAND_OVER_MS + 5_000)
        assertEquals(CampPhase.HOSTING to "f-rook", net["rook"].view.phase to kit.view.hostId)
        assertEquals(0, kit.link.signalsLost[CampSignalType.ADD], "Kit's song went to Rook, and was lost")
        assertEquals(true to listOf<String?>(null), kit.view.state!!.let { state -> state.members.any { it.self == "s-kit" } to state.next.filter { it.hash == "h-tin" }.map { it.by } }, "Kit named, Auk's song by no one")
        wait(Camp.UNPLACED_MS + 2_000)
        assertEquals(listOf(CampSaid.NotAdded(tin)), kit.said.filterIsInstance<CampSaid.NotAdded>())
    }

    @Test
    fun `a named member's dedicated song still waiting is placed by no one at a new host whose list does not name them`() = runTest {
        val net = camped(listOf("auk", "kit", "rook"), CampSettings(membersAdd = true))
        val kit = net["kit"]
        val note = CampDedication("s-auk", "for you")
        kit.player.songs = mapOf(tinSong.path to CampSong(tin, "h-tin"), copperMoon.path to CampSong(bell, "h-copper"))
        assertTrue(kit.camp.add(listOf(tinSong), note))
        wait(1_000)
        // Handed to Kit straight: a member who takes over lists no one without a self.
        val listed = kit.view.state!!
        val first = listed.copy(seq = listed.seq + 10, members = listed.members.map { if (it.name == "kit") it.copy(self = null) else it })
        val rook = net.friend("kit", "rook")
        kit.camp.received(rook, first)
        assertEquals(listOf<CampDedication?>(note), net.signals(CampSignalType.ADD, "rook").map { (it.message as Message.CampSignal).dedication }, "Kit's song goes to Rook")
        kit.camp.received(rook, first.copy(seq = first.seq + 1, next = listOf(CampSong(tin, "h-tin")) + first.next))
        assertEquals("f-rook", kit.view.hostId)
        assertTrue(kit.camp.add(listOf(copperMoon), CampDedication("s-auk", "and this")), "Kit may dedicate again, the first one placed")
    }

    @Test
    fun `a member's lost dedication of their own song playing at a new host is said not added whether they saw it play before or not`() = runTest {
        for (seen in listOf(true, false)) {
            val net = camped(listOf("rook", "auk", "kit"), CampSettings(membersAdd = true))
            val (wren, kit, rook) = listOf("wren", "kit", "rook").map { net[it] }
            // It plays till past the test's end.
            val long = tin.copy(durationMs = 600_000)
            kit.player.songs = mapOf(tinSong.path to CampSong(long, "h-tin"))
            wren.player.mine = wren.player.mine + ("h-tin" to tinSong)
            if (!seen) wren.link.failStates["f-kit"] = 100
            assertTrue(kit.camp.add(listOf(tinSong)))
            wait(1_000)
            wren.camp.control(CampAction.NEXT)
            wait(1_000)
            assertEquals(listOf("h-tin" to "s-kit", seen), listOf(rook.view.state!!.let { it.hash to it.by }, kit.view.state!!.hash == "h-tin"))
            // The dedication is lost to Wren, then to Rook.
            kit.link.signalsLost[CampSignalType.ADD] = 2
            assertTrue(kit.camp.add(listOf(tinSong), CampDedication("s-auk", "for you")))
            wait(1_000)
            wren.link.online = false
            wait(Camp.HAND_OVER_MS + 5_000)
            assertEquals(CampPhase.HOSTING to "f-rook", rook.view.phase to kit.view.hostId)
            assertEquals(0, kit.link.signalsLost[CampSignalType.ADD], "it went to Rook, and was lost: seen $seen")
            assertEquals(Triple("h-tin", "s-kit", null), kit.view.state!!.let { Triple(it.hash, it.by, it.dedication) })
            wait(Camp.UNPLACED_MS + 2_000)
            assertEquals(listOf(CampSaid.NotAdded(long)), kit.said.filterIsInstance<CampSaid.NotAdded>(), "seen $seen")
        }
    }

    @Test
    fun `two members listed as no one and by one name whose songs go in together are each said to have added their own`() = runTest {
        val net = camped(listOf("auk", "kit"), CampSettings(membersAdd = true), beforeJoins = { it.change("wren") { huddle -> huddle.copy(friends = huddle.friends.map { friend -> friend.copy(name = "Kit", self = null) }) } })
        val (wren, kit, auk) = listOf("wren", "kit", "auk").map { net[it] }
        auk.player.songs = mapOf(copperMoon.path to CampSong(bell, "h-copper"))
        kit.player.songs = mapOf(tinSong.path to CampSong(tin, "h-tin"))
        // Wren lacks both; their files are here by the same second.
        assertTrue(auk.camp.add(listOf(copperMoon)))
        assertTrue(kit.camp.add(listOf(tinSong)))
        runCurrent()
        wren.files.here += mapOf("h-copper" to copperMoon, "h-tin" to tinSong)
        wait(2_000)
        assertEquals(listOf<CampSaid>(CampSaid.Added("Kit", bell), CampSaid.Added("Kit", tin)), wren.said.filterIsInstance<CampSaid.Added>())
    }

    @Test
    fun `a member listed as no one who claims another member's self gets none of their song credit controls or friend requests`() = runTest {
        val net = camped(listOf("auk", "kit", "rook"), beforeJoins = { it.change("wren", kitIs("s-auk")) })
        val (wren, kit) = listOf("wren", "kit").map { net[it] }
        kit.player.songs = mapOf(tinSong.path to CampSong(tin, "h-tin"))
        assertEquals(CampSuggested.SENT, kit.camp.suggest(tinSong))
        runCurrent()
        val credit = wren.view.suggestions.map { it.song.by }
        assertTrue(wren.camp.letControl("f-auk", true))
        wait(1_000)
        // Kit's own phone says it is Auk too, so it sends the Next that Auk may make.
        net.change("kit") { it.copy(self = "s-auk") }
        wren.player.mine = wren.player.mine + ("h-tin" to tinSong)
        kit.camp.control(CampAction.NEXT)
        assertTrue(kit.camp.add(listOf(tinSong)))
        wait(1_000)
        assertTrue(kit.camp.pick("h-ferry", 0))
        assertEquals(listOf(1, 2, 1), listOf(CampSignalType.CONTROL, CampSignalType.ADD, CampSignalType.PICK).map { net.signals(it, to = "wren").size }, "their Next, their suggestion and their song, their pick go out")
        wren.camp.received(net.friend("wren", "kit"), Message.CampSignal("m-meet", 0, camp(net), CampSignalType.MEET_ASK, who = "s-rook", code = "iv-1"))
        wait(1_000)
        val state = wren.view.state!!
        assertEquals(listOf(listOf(null), "h-lantern", listOf("h-bell", "h-ferry"), emptyList<Any>()), listOf(credit, state.hash, state.next.map { it.hash }, net.signals(CampSignalType.MEET, to = "rook")), "their suggestion's credit, the song after their Next and their pick under Auk's controls, the songs next after their add, requests passed on")
    }

    @Test
    fun `a member whose host is on 4_2 sends no reaction and sees only their own`() = runTest {
        // Its host's KJB read as 4.2 once in the Camp: a 4.4 phone joins no host before 4.4 (ss1).
        val net = camped(listOf("kit", "juniper"), v43 = setOf("kit", "juniper"))
        net.relevel("wren", Messages.FILE_LEVEL)
        assertTrue(net["kit"].camp.react("👏"))
        advanceTimeBy(1_500)
        runCurrent()
        assertTrue(net.sent.none { it.message is Message.CampReact })
        assertEquals(listOf("👏"), net["kit"].shown.map { it.emoji })
        assertTrue(net["wren"].shown.isEmpty())
        assertTrue(net["juniper"].shown.isEmpty())
    }

    @Test
    fun `a phone sends 5 reactions a second at most one more each fifth of a second after and a tap past that shows nothing`() = runTest {
        val net = camped(listOf("kit", "juniper"), v43 = setOf("wren", "kit", "juniper"))
        val kit = net["kit"]
        repeat(5) { assertTrue(kit.camp.react("👏")) }
        assertFalse(kit.camp.react("👏"))
        advanceTimeBy(200)
        assertTrue(kit.camp.react("👏"))
        assertFalse(kit.camp.react("👏"))
        runCurrent()
        assertEquals(6, kit.shown.size)
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(6, net["wren"].shown.size)
        assertEquals(6, net["juniper"].shown.size)
    }

    @Test
    fun `reactions go at most once a second each way each send with those of the last 2 seconds`() = runTest {
        val net = camped(listOf("kit", "juniper"), v43 = setOf("wren", "kit", "juniper"))
        val kit = net["kit"]
        val start = net.sent.size
        val states = net.states("juniper").size
        // Kit taps every 250 ms for 3 s.
        repeat(12) {
            assertTrue(kit.camp.react("🔥"))
            advanceTimeBy(250)
        }
        runCurrent()
        val reacts = net.sent.drop(start).mapNotNull { it.message as? Message.CampReact }
        assertTrue(reacts.size in 3..4, "${reacts.size}")
        assertTrue(reacts.all { it.reactions.size <= 8 })
        assertEquals(12, reacts.flatMap { it.reactions }.map { it.id }.toSet().size)
        // The states bringing new ones: other states go too (cm1's members getting the song), with the same ones riding.
        val carried = HashSet<String>()
        val relayed = net.states("juniper").drop(states).count { state -> state.reactions.map { it.id }.filter(carried::add).isNotEmpty() }
        assertTrue(relayed in 3..4, "$relayed")
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(12, net["wren"].shown.size)
        assertEquals(12, net["juniper"].shown.size)
    }

    @Test
    fun `on arrival a reaction over 5 s old one seen already your own and a sender's past 5 at once are dropped`() = runTest {
        val net = camped(listOf("kit", "juniper"), v43 = setOf("wren", "kit", "juniper"))
        val kit = net["kit"]
        val now = kit.camp.serverNow()!!
        fun reaction(n: Int, agoMs: Long, self: String = "s-juniper", at: Long = now) = CampReaction("cmVhY3Qtb25lLTEyMzQ1N${'A' + n}", "🔥", at - agoMs, self)
        val base = kit.view.state!!
        val host = friendOf("wren", Messages.LYRICS_LEVEL)
        kit.camp.received(host, base.copy(seq = base.seq + 10, reactions = listOf(reaction(0, 5_001), reaction(1, 100, "s-kit")) + List(7) { reaction(2 + it, 100) }))
        runCurrent()
        assertEquals((2..6).map { "cmVhY3Qtb25lLTEyMzQ1N${'A' + it}" }, kit.shown.map { it.id })
        // The same again in the next state: none twice, nor those past the 5.
        kit.camp.received(host, base.copy(seq = base.seq + 11, reactions = List(7) { reaction(2 + it, 100) }))
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(5, kit.shown.size)
        // A second on, Juniper's next one shows; one in an older state does not.
        kit.camp.received(host, base.copy(seq = base.seq + 12, reactions = listOf(reaction(20, 50, at = kit.camp.serverNow()!!))))
        kit.camp.received(host, base.copy(seq = base.seq + 5, reactions = listOf(reaction(21, 50, at = kit.camp.serverNow()!!))))
        runCurrent()
        assertEquals(6, kit.shown.size)
        // The host drops the same from a member, and anything from a friend not in its Camp.
        val wren = net["wren"]
        val hostNow = wren.camp.serverNow()!!
        val from = List(7) { CampReaction("cmVhY3QtdHdvLTEyMzQ1N${'A' + it}", "👏", hostNow - if (it == 0) 6_000 else 10) }
        wren.camp.received(friendOf("kit", Messages.LYRICS_LEVEL), Message.CampReact("x1", 0, camp(net), from))
        wren.camp.received(friendOf("rook", Messages.LYRICS_LEVEL), Message.CampReact("x2", 0, camp(net), listOf(CampReaction("cmVhY3QtdGhyZWUtMTIzNA", "👏", hostNow))))
        wren.camp.received(friendOf("juniper", Messages.LYRICS_LEVEL), Message.CampReact("x3", 0, "d".repeat(22), listOf(CampReaction("cmVhY3QtZm91ci0xMjM0NQ", "👏", hostNow))))
        runCurrent()
        assertEquals(5, wren.shown.size)
        assertTrue(wren.shown.all { it.self == "s-kit" })
        // A member listed with who they are, though the host's record of them now tells no self (never through a profile):
        // theirs float as listed.
        wren.camp.received(friendOf("juniper", Messages.LYRICS_LEVEL).copy(self = null), Message.CampReact("x4", 0, camp(net), listOf(CampReaction("cmVhY3QtZml2ZS0xMjM0NQ", "👏", hostNow))))
        runCurrent()
        assertEquals(6, wren.shown.size)
        assertEquals("s-juniper", wren.shown.last().self)
    }

    @Test
    fun `tapping on for 20 minutes each mailbox gets well under the server's Camp messages an hour and reactions still come`() = runTest {
        val net = camped(listOf("kit", "juniper"), v43 = setOf("wren", "kit", "juniper"))
        val start = net.sent.size
        repeat(20 * 60 * 5) {
            net["kit"].camp.react("🔥")
            net["juniper"].camp.react("👏")
            advanceTimeBy(200)
        }
        runCurrent()
        val sent = net.sent.drop(start)
        // huddle-server takes 1,200 Camp messages an hour into one mailbox (limits.ts mailboxCamps): a third of an hour here.
        for ((from, to) in listOf("kit" to "wren", "juniper" to "wren", "wren" to "kit", "wren" to "juniper")) {
            val count = sent.count { it.from == from && it.to == to && (it.message is Message.CampState || it.message is Message.CampReact) }
            assertTrue(count < 1_200 / 3, "$from to $to: $count")
        }
        // Past the first minutes' burst, some still come.
        assertTrue(net["juniper"].shown.filter { it.self == "s-kit" }.size > 150)
        assertEquals(CampPhase.LISTENING, net["juniper"].view.phase)
    }

    @Test
    fun `a member's send of 2 seconds' taps counts each on its own time on arrival so 10 taps 200 ms apart all float`() = runTest {
        // Grok's review: the limit took a send as one instant, kept 5 of its 10 and never showed the others.
        val net = camped(listOf("kit"), v43 = setOf("wren", "kit"))
        val wren = net["wren"]
        val hostNow = wren.camp.serverNow()!!
        val taps = List(10) { CampReaction("cmVhY3Qtc2l4LTEyMzQ1N${'A' + it}", "👏", hostNow - 2_000 + it * 200L) }
        wren.camp.received(friendOf("kit", Messages.LYRICS_LEVEL), Message.CampReact("x1", 0, camp(net), taps.reversed()))
        runCurrent()
        assertEquals(taps.map { it.id }, wren.shown.map { it.id }, "all ten, oldest first")
    }

    @Test
    fun `End's last state stays the Camp's last and a tap while it is on its way sends no newer state`() = runTest {
        // Grok's review: a reaction's state could go out after End's, the Camp live again in it.
        val net = camped(listOf("kit"), v43 = setOf("wren", "kit"))
        val wren = net["wren"]
        wren.link.slowMs = 500
        backgroundScope.launch { wren.camp.end() }
        runCurrent()
        wren.link.slowMs = 0
        assertTrue(wren.camp.react("🔥"))
        advanceTimeBy(2_000)
        runCurrent()
        val last = net.states("kit").maxBy { it.seq }
        assertTrue(last.ended, "seq ${last.seq}")
        assertEquals(CampPhase.ENDED, net["kit"].view.phase)
    }

    @Test
    fun `a reaction's state while the host's player waits for its song's data carries the timeline never the stalled place`() = runTest {
        // A reaction is no change of the host's (sy2, audit issue 7): its state goes as a heartbeat's does.
        val net = camped(listOf("kit"), v43 = setOf("wren", "kit"))
        val wren = net["wren"]
        wren.player.now = playing
        wren.camp.changed()
        advanceTimeBy(1_000)
        runCurrent()
        val timeline = net.states("kit").last()
        wren.player.buffering = true
        advanceTimeBy(3_000)
        runCurrent()
        assertTrue(wren.camp.react("🔥"))
        advanceTimeBy(500)
        runCurrent()
        val reacted = net.states("kit").last { it.reactions.isNotEmpty() }
        assertEquals(campPlace(timeline, SERVER + currentTime), campPlace(reacted, SERVER + currentTime), "the timeline, not the stalled place")
    }

    @Test
    fun `a reaction's state still reading the player when End comes is dropped never laid on the next Camp and End's state keeps no reactions`() = runTest {
        // Grok's round 2: the reaction's send was no longer the Camp's to stop, and wrote the old Camp's place on the next one.
        val net = camped(listOf("kit"), v43 = setOf("wren", "kit"))
        val wren = net["wren"]
        wren.player.hashMs = 500
        assertTrue(wren.camp.react("🔥"))
        advanceTimeBy(100)
        runCurrent()
        wren.player.hashMs = 0
        wren.camp.end()
        assertTrue(wren.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        val fresh = wren.view.state
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(fresh, wren.view.state)
        // Kit's view of the ended Camp holds the state without the reactions it carried.
        assertTrue(net.states("kit").last().let { it.ended && it.reactions.isNotEmpty() })
        assertTrue(net["kit"].view.state!!.reactions.isEmpty())
    }

    @Test
    fun `a host held by a call sends its timeline played on never the place the call holds its player at cs1 item 15`() = runTest {
        // Council round 2 (Fable P1): the host's state had no hold, so every heartbeat stamped the place the call froze as
        // playing, and the members went back to it each time.
        val net = camped(listOf("kit"))
        val wren = net["wren"]
        wren.player.now = playing
        wren.camp.changed()
        advanceTimeBy(1_000)
        runCurrent()
        val from = campPlace(wren.view.state!!, SERVER + currentTime)!!.positionMs
        val heldAt = currentTime
        wren.player.held = true
        advanceTimeBy(Camp.HEARTBEAT_MS + 1_000)
        runCurrent()
        val heartbeat = net.states("kit").last()
        assertTrue(heartbeat.serverMs > SERVER + heldAt, "a heartbeat while held")
        assertEquals((from + currentTime - heldAt).toDouble(), campPlace(heartbeat, SERVER + currentTime)!!.positionMs.toDouble(), 50.0, "the timeline played on")
        // A change while held, the same.
        wren.camp.changed()
        advanceTimeBy(Camp.COALESCE_MS + 100)
        runCurrent()
        assertEquals((from + currentTime - heldAt).toDouble(), campPlace(net.states("kit").last(), SERVER + currentTime)!!.positionMs.toDouble(), 50.0)
    }

    @Test
    fun `letting a member control and changing the rules while the host's player waits for its song's data go with the timeline never the stalled place`() = runTest {
        // Grok's review of hb1: they went as a change of the host's player (changed()), as cm1's members' list did.
        val net = camped(listOf("kit"), v43 = setOf("wren", "kit"))
        val wren = net["wren"]
        wren.player.now = playing
        wren.camp.changed()
        advanceTimeBy(1_000)
        runCurrent()
        val timeline = net.states("kit").last()
        wren.player.buffering = true
        advanceTimeBy(3_000)
        runCurrent()
        assertTrue(wren.camp.letControl("f-kit", true))
        advanceTimeBy(500)
        runCurrent()
        val let = net.states("kit").last()
        assertTrue(let.members.single { it.name == "kit" }.controls)
        assertEquals(campPlace(timeline, SERVER + currentTime), campPlace(let, SERVER + currentTime), "the timeline, not the stalled place")
        wren.camp.changeRules(CampSettings(CampControl.EVERYONE))
        advanceTimeBy(500)
        runCurrent()
        val rules = net.states("kit").last()
        assertEquals(CampControl.EVERYONE, rules.control)
        assertEquals(campPlace(timeline, SERVER + currentTime), campPlace(rules, SERVER + currentTime), "the timeline, not the stalled place")
    }

    @Test
    fun `a member the host let control keeps it through Everyone and back to Only me for Take back`() = runTest {
        val net = camped(listOf("kit"), v43 = setOf("wren", "kit"))
        val wren = net["wren"]
        assertTrue(wren.camp.letControl("f-kit", true))
        wren.camp.changeRules(CampSettings(CampControl.EVERYONE))
        advanceTimeBy(500)
        runCurrent()
        wren.camp.changeRules(CampSettings(CampControl.HOST))
        advanceTimeBy(500)
        runCurrent()
        val back = net.states("kit").last()
        assertEquals(CampControl.HOST, back.control)
        assertTrue(back.members.single { it.name == "kit" }.controls)
        assertTrue(wren.view.state!!.members.single { it.name == "kit" }.controls)
    }

    @Test
    fun `the host back in its Camp while its player waits for the Camp's place sends the timeline never the place it left`() = runTest {
        // Grok's round 2 of hb1: the host's rejoin went as a move of its player, and sent the stalled place.
        val net = camped(listOf("kit"))
        val wren = net["wren"]
        wren.camp.paused()
        wren.player.now = playing.copy(playing = false)
        advanceTimeBy(20_000)
        runCurrent()
        val timeline = net.states("kit").last()
        // Its jump to the Camp's place: the player waits for that place's data.
        wren.player.now = playing
        wren.player.buffering = true
        wren.camp.played()
        advanceTimeBy(500)
        runCurrent()
        assertNull(wren.view.away)
        val back = net.states("kit").last()
        assertEquals(campPlace(timeline, SERVER + currentTime), campPlace(back, SERVER + currentTime), "the timeline, not the stalled place")
    }

    // The sync audit (camp-sync-audit.md), on phones

    @Test
    fun `the Camp reads the server's clock off the clock since boot so a phone that slept knows where the Camp is`() = runTest {
        // Audit issue 2: KJB 4.2 read it off the monotonic clock, which stands in deep sleep: after Pause for everyone with
        // the screens off, the host stamped its states that much early and every member played that much ahead.
        val net = camped(listOf("kit"))
        assertEquals(SERVER + currentTime, net["kit"].camp.serverNow())
        net.asleepMs = 120_000
        assertEquals(SERVER + currentTime + 120_000, net["kit"].camp.serverNow())
        assertEquals(SERVER + currentTime + 120_000, net["wren"].camp.serverNow())
    }

    @Test
    fun `ten minutes asleep move the server's clock on but no lead and no quiet timer which count the time awake only`() = runTest {
        // T-A6-3: the timers and leads read the awake-only clock, the clock samples the clock since boot (section 5, Time).
        // A song four hours long: the Camp plays on in it through the sleep, on the server's clock.
        val net = camped(v43 = setOf("wren", "kit", "auk"), now = playing.copy(song = lantern.copy(durationMs = 4 * 3_600_000)))
        val host = net["wren"]
        net["auk"].camp.prepares(400 + 120, 120 + 120)
        wait(31_000)
        val lead = listOf("kit", "auk").maxOf { net.heres(it).last().seekLeadMs!! } + Camp.COALESCE_MS
        val awake = host.camp.serverNow()!!
        net.asleepMs = 600_000
        val at = host.camp.serverNow()!!
        assertEquals(awake + 600_000, at)
        assertEquals(awake + 600_000, net["kit"].camp.serverNow())
        host.camp.control(CampAction.SEEK, 10_000)
        runCurrent()
        val seek = net.states("kit").last()
        assertEquals(at, seek.serverMs)
        assertEquals(lead, seek.startMs!! - at, "the members' seek leads, heard just now")
        assertEquals(listOf(CampMemberState.LISTENING, CampMemberState.LISTENING), seek.members.map { it.state })
        assertFalse(seek.members.any { it.lost })
    }

    // Back from a freeze (state table F-26, design row A11): the phones in iphones build their Camp with the iPhone's resumeGapMs

    @Test
    fun `a member frozen 4 minutes reads its live host's newer states by its own sync and is never ended T-A11-1`() = runTest {
        val net = camped(iphones = setOf("kit"))
        val kit = net["kit"]
        net.freeze("kit")
        wait(240_000)
        kit.link.syncMs = 10_000
        net.thaw("kit")
        wait(9_000)
        // The closed gate is checked on every tick meanwhile, and ends nothing before WAITING_MS of syncs with no answer.
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertEquals(listOf("drop", "sync"), kit.link.thawCalls)
        wait(2_000)
        assertEquals(net.states("kit").last().seq, kit.view.state!!.seq, "the host's newest state")
        wait(Camp.GONE_MS)
        assertEquals(CampPhase.LISTENING, kit.view.phase)
    }

    @Test
    fun `a first member frozen 90 s never takes over its live host whose newer state the gate's sync brings first T-A11-2`() = runTest {
        val net = camped(iphones = setOf("kit"))
        val kit = net["kit"]
        net.freeze("kit")
        wait(90_000)
        net.thaw("kit")
        wait(Camp.HAND_OVER_MS)
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertEquals(CampPhase.HOSTING, net["wren"].view.phase)
        assertTrue(net.sent.none { it.from == "kit" && it.message is Message.CampState }, "kit never hosted")
        assertEquals(listOf("drop", "sync"), kit.link.thawCalls)
    }

    @Test
    fun `a first member whose host went quiet takes nothing over while its gate's sync is out and takes over once it answered T-A11-2`() = runTest {
        val net = hostSilent(55_000)
        val kit = net["kit"]
        net.freeze("kit")
        wait(30_000)
        kit.link.syncMs = 20_000
        net.thaw("kit", awakeMs = 0)
        wait(15_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase, "quiet 70 s, its gate closed")
        wait(8_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
    }

    /** Wren, an iPhone host, frozen [ms] right after a state of its own, its members on Android; Kit hosts from 60 s on. */
    private suspend fun TestScope.hostFrozen(ms: Long, awakeMs: Long? = null): Pair<Net, Int> {
        val net = camped(iphones = setOf("wren"))
        net["wren"].camp.changed(player = false)
        wait(1_000)
        net.freeze("wren")
        wait(ms)
        val before = net.sent.size
        net.thaw("wren", awakeMs)
        return net to before
    }

    @Test
    fun `an old host whose Camp was taken over while frozen sends nothing and ends invited the invite read before a tick T-A11-3`() = runTest {
        val (net, before) = hostFrozen(90_000)
        val host = net["wren"]
        host.camp.resumed()
        runCurrent()
        assertEquals(CampPhase.INVITED, host.view.phase)
        assertEquals("f-kit", host.view.invites.single().hostId)
        wait(30_000)
        assertTrue(net.sent.drop(before).none { it.from == "wren" }, "nothing went from wren")
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        assertEquals("f-kit", net["auk"].view.hostId)
    }

    @Test
    fun `an old host whose Camp was taken over while frozen sends nothing and ends invited the invite read after a tick T-A11-3`() = runTest {
        val (net, before) = hostFrozen(90_000)
        val host = net["wren"]
        wait(2_000)
        assertEquals(CampPhase.INVITED, host.view.phase)
        assertEquals(listOf("drop", "sync"), host.link.thawCalls)
        wait(30_000)
        assertTrue(net.sent.drop(before).none { it.from == "wren" }, "nothing went from wren")
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
    }

    @Test
    fun `an old host back before GONE_MS whose invite comes late waits for it up to WAITING_MS sending nothing T-A11-4`() = runTest {
        val (net, before) = hostFrozen(50_000)
        val host = net["wren"]
        wait(2_000)
        assertEquals(CampPhase.HOSTING, host.view.phase, "no invite yet")
        assertEquals(CampPhase.LISTENING, net["kit"].view.phase)
        wait(13_000)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase, "kit took over at 60 s")
        assertEquals(CampPhase.INVITED, host.view.phase)
        assertEquals("f-kit", host.view.invites.single().hostId)
        assertTrue(net.sent.drop(before).none { it.from == "wren" }, "nothing went from wren")
    }

    @Test
    fun `the gap check runs resumed before the quiet checks so a member frozen past GONE_MS is not ended by its first tick T-A11-5`() = runTest {
        val net = camped(iphones = setOf("kit"))
        val kit = net["kit"]
        kit.link.syncMs = 2_000
        net.freeze("kit")
        wait(Camp.GONE_MS + 1_000)
        net.thaw("kit")
        wait(1_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertEquals(listOf("drop", "sync"), kit.link.thawCalls)
    }

    @Test
    fun `a member's HERE that takes 10 s is no freeze and 10 s frozen is one`() = runTest {
        val net = camped(listOf("kit"), v43 = setOf("wren", "kit"), iphones = setOf("kit"))
        val kit = net["kit"]
        kit.link.slowTo["f-wren"] = 10_000
        val before = net.signals(CampSignalType.HERE, to = "wren").size
        wait(90_000)
        assertTrue(net.signals(CampSignalType.HERE, to = "wren").size > before)
        assertEquals(emptyList(), kit.link.thawCalls)
        net.freeze("kit")
        wait(10_000)
        net.thaw("kit")
        wait(2_000)
        assertEquals(listOf("drop", "sync"), kit.link.thawCalls)
        assertEquals(CampPhase.LISTENING, kit.view.phase)
    }

    @Test
    fun `a member frozen while its HERE is out drops its old socket at once though no answer came yet`() = runTest {
        val net = camped(listOf("kit"), v43 = setOf("wren", "kit"), iphones = setOf("kit"))
        val kit = net["kit"]
        kit.link.slowTo["f-wren"] = 100_000
        wait(40_000)
        assertEquals(emptyList(), kit.link.thawCalls)
        net.freeze("kit")
        wait(10_000)
        net.thaw("kit")
        wait(2_000)
        assertEquals(listOf("drop", "sync"), kit.link.thawCalls)
    }

    @Test
    fun `with no resumeGapMs a freeze changes nothing and the Camp never syncs T-A11-6`() = runTest {
        val net = camped()
        net.freeze("kit")
        wait(Camp.GONE_MS + 1_000)
        net.thaw("kit")
        wait(1_000)
        assertEquals(CampPhase.ENDED, net["kit"].view.phase, "its first tick finds its host gone, as on Android today")
        net["wren"].camp.changed(player = false)
        wait(1_000)
        net.freeze("wren")
        wait(Camp.WAITING_MS + 5_000)
        val before = net.sent.size
        net.thaw("wren")
        wait(1_000)
        assertTrue(net.sent.drop(before).any { it.from == "wren" && it.to == "auk" && it.message is Message.CampState }, "its heartbeat at once")
        assertTrue(net.phones.values.all { it.link.thawCalls.isEmpty() })
    }

    @Test
    fun `a host asleep 10 minutes in a frozen process sends no state from a send path before its gate's sync reads the stored invite T-A11-7`() = runTest {
        val (net, before) = hostFrozen(600_000, awakeMs = 0)
        val host = net["wren"]
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        // A send path first: the awake clock stood, so no heartbeat is due on a tick.
        host.camp.changed(player = false)
        wait(1_000)
        assertEquals(CampPhase.INVITED, host.view.phase)
        assertTrue(net.sent.drop(before).none { it.from == "wren" }, "nothing went from wren")
    }

    @Test
    fun `a host asleep 10 minutes in a frozen process sends nothing while its first sync gets no answer and reads the invite on the next T-A11-7`() = runTest {
        val net = camped(iphones = setOf("wren"))
        val host = net["wren"]
        host.camp.changed(player = false)
        wait(1_000)
        net.freeze("wren")
        wait(600_000)
        host.link.syncAnswers += false
        val before = net.sent.size
        net.thaw("wren", awakeMs = 0)
        wait(1_000)
        assertEquals(listOf("drop", "sync"), host.link.thawCalls)
        assertEquals(CampPhase.HOSTING, host.view.phase, "the invite stored, not read yet")
        host.camp.changed(player = false)
        wait(1_000)
        assertTrue(net.sent.drop(before).none { it.from == "wren" }, "a failed sync sends nothing")
        wait(2_000)
        assertEquals(listOf("drop", "sync", "sync"), host.link.thawCalls)
        assertEquals(CampPhase.INVITED, host.view.phase)
        assertTrue(net.sent.drop(before).none { it.from == "wren" }, "nothing went from wren")
    }

    @Test
    fun `a host frozen 61 s 5 of them awake its invite not in yet waits WAITING_MS for it then hosts on T-A11-8`() = runTest {
        val net = camped(iphones = setOf("wren"))
        val host = net["wren"]
        // Its members frozen too: none takes over, and what goes to them is kept.
        listOf("wren", "kit", "auk").forEach(net::freeze)
        wait(61_000)
        val before = net.sent.size
        net.thaw("wren", awakeMs = 5_000)
        wait(Camp.WAITING_MS - 2_000)
        assertTrue(net.sent.drop(before).none { it.from == "wren" }, "it waits for a late invite")
        wait(5_000)
        assertEquals(CampPhase.HOSTING, host.view.phase)
        assertTrue(net.sent.drop(before).any { it.from == "wren" && it.to == "kit" && it.message is Message.CampState }, "then hosts on")
    }

    @Test
    fun `three members the first frozen the host silent the Camp ends at GONE_MS on the other two as on Android today T-A11-9`() = runTest {
        val net = camped(listOf("kit", "auk", "rook"), iphones = setOf("kit"))
        net["wren"].camp.changed(player = false)
        wait(1_000)
        net["wren"].link.online = false
        net.freeze("kit")
        wait(Camp.GONE_MS - 2_000)
        assertEquals(listOf(CampPhase.LISTENING, CampPhase.LISTENING), listOf("auk", "rook").map { net[it].view.phase })
        wait(4_000)
        assertEquals(listOf(CampPhase.ENDED, CampPhase.ENDED), listOf("auk", "rook").map { net[it].view.phase })
        assertTrue(net.phones.values.none { it.view.phase == CampPhase.HOSTING && it.name != "wren" }, "nobody took over")
    }

    @Test
    fun `only resumed's own sync opens the gate not a held read from before it and a sync with no answer keeps the host silent T-A11-10`() = runTest {
        val net = camped(iphones = setOf("wren"))
        val host = net["wren"]
        host.camp.changed(player = false)
        wait(1_000)
        net.freeze("wren")
        wait(Camp.HAND_OVER_MS + 10_000)
        // A held read from before the freeze, answered and empty after resumed(): the gate's sync queues behind it.
        launch { host.link.fetching.withLock { delay(4_000) } }
        runCurrent()
        host.link.syncAnswers += false
        val before = net.sent.size
        net.thaw("wren")
        wait(5_000)
        assertEquals(CampPhase.HOSTING, host.view.phase)
        assertEquals(listOf("drop", "sync"), host.link.thawCalls)
        assertTrue(net.sent.drop(before).none { it.from == "wren" }, "nothing went from wren")
        wait(3_000)
        assertEquals(listOf("drop", "sync", "sync"), host.link.thawCalls)
        assertEquals(CampPhase.INVITED, host.view.phase)
        assertTrue(net.sent.drop(before).none { it.from == "wren" }, "nothing went from wren")
    }

    @Test
    fun `a new Camp an hour after the last sends its first state at once its gap baseline set as it goes live T-A11-11`() = runTest {
        val net = Net(this, listOf("wren", "kit"), iphones = setOf("wren", "kit"))
        val host = net["wren"]
        host.player.now = playing
        assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        host.camp.end()
        runCurrent()
        net.asleepMs = 3_600_000
        wait(60_000)
        assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        assertTrue(net["kit"].camp.join(camp(net)))
        wait(1_000)
        assertTrue(net.states("kit").isNotEmpty(), "its first state at once")
        wait(1_000)
        assertEquals(CampPhase.LISTENING, net["kit"].view.phase)
        assertTrue(net.phones.values.all { it.link.thawCalls.isEmpty() })
    }

    /**
     * Kit alone in Wren's Camp, the one of them [who] on an iPhone, frozen about [ms] after 90 s of its Camp log
     * ([watchCamp]) on its own clock, its next look [lookMs] after the thaw; [meanwhile] is what comes about first.
     */
    private suspend fun TestScope.loggedFrozen(ms: Long, lookMs: Long, who: String = "kit", meanwhile: (Net) -> Unit = {}): Pair<Net, SqlHuddleLog> {
        val net = camped(listOf("kit"), iphones = setOf(who))
        val phone = net[who]
        val log = SqlHuddleLog(DriverSql(testSqlDriver(), ":memory:"), Dispatchers.Unconfined)
        val startedMs = currentTime
        watchCamp(phone.camp.view, phone.camp.reactions, MutableStateFlow(phone.state), log, backgroundScope, RESUME_GAP_MS, { phone.camp.gapCheck() }) { phone.bootMs() }
        runCurrent()
        wait(90_000)
        net.freeze(who)
        meanwhile(net)
        // A look each minute since the start, [ms] in whole ones.
        wait(startedMs + 120_000 + ms - lookMs - currentTime)
        net.thaw(who)
        return net to log
    }

    @Test
    fun `a Camp over while an iPhone was frozen ends in its history at the look before with none of the hours since`() = runTest {
        // The look that finds it over is the first one, or one after it, the gate's sync still out as the first came; its host
        // gone, or its end told by that sync.
        val gone: (Net) -> Unit = { it["wren"].link.online = false }
        val ended: (Net) -> Unit = { net -> backgroundScope.launch { net["wren"].camp.end() } }
        for ((lookMs, syncMs, over) in listOf(Triple(20_000L, 0L, gone), Triple(1_000L, 10_000L, gone), Triple(1_000L, 10_000L, ended))) {
            val (net, log) = loggedFrozen(18_000_000, lookMs, meanwhile = over)
            val kit = net["kit"]
            kit.link.syncMs = syncMs
            wait(5_000)
            if (syncMs > 0) {
                assertEquals(CampPhase.LISTENING, kit.view.phase)
                val open = checkNotNull(log.campHistorySince(0)).visits.single()
                assertEquals(listOf(null, 90_000L), listOf(open.endedAt, open.lastSeen - open.startedAt), "where a kill now would end it")
            }
            wait(15_000)
            assertEquals(CampPhase.ENDED, kit.view.phase)
            val kept = checkNotNull(log.recapOf(camp(net)))
            assertEquals(listOf(90_000L, 90_000L, 90_000L), listOf(checkNotNull(kept.endedAt) - kept.startedAt, kept.inMs, kept.togetherMs), "the gate's sync took $syncMs ms")
            assertEquals(mapOf("f-wren" to 90_000L), kept.friends)
        }
    }

    @Test
    fun `a Camp that goes on after an iPhone was frozen counts on without the time frozen and ends when it ends`() = runTest {
        // Heard again 1 s after the thaw, then left by the person or ended by its host, soon and late.
        for ((afterMs, left) in listOf(10_000L to true, 10_000L to false, 130_000L to false)) {
            val (net, log) = loggedFrozen(240_000, lookMs = 30_000)
            val kit = net["kit"]
            wait(afterMs)
            assertEquals(CampPhase.LISTENING, kit.view.phase)
            if (left) kit.camp.leave() else net["wren"].camp.end()
            runCurrent()
            assertEquals(if (left) CampPhase.LEFT else CampPhase.ENDED, kit.view.phase)
            val kept = checkNotNull(log.recapOf(camp(net)))
            assertEquals(listOf(kit.bootMs(), 90_000 + afterMs - 1_000), listOf(kept.endedAt, kept.inMs), "$afterMs ms after the thaw")
        }
    }

    @Test
    fun `an end an iPhone back from a freeze reads before it has seen the freeze is at the look before`() = runTest {
        // By its host's last state, or by an END.
        for (byState in listOf(true, false)) {
            val (net, log) = loggedFrozen(18_000_000, lookMs = 30_000) { backgroundScope.launch { it["wren"].camp.end() } }
            val kit = net["kit"]
            assertEquals(emptyList(), kit.link.thawCalls, "no check yet")
            val end = if (byState) net.states("kit").last().also { assertTrue(it.ended) } else Message.CampSignal("end", 0, camp(net), CampSignalType.END)
            kit.camp.received(net.friend("kit", "wren"), end)
            runCurrent()
            assertEquals(if (byState) listOf("drop") else emptyList(), kit.link.thawCalls.take(1), "only a state checks first")
            assertEquals(CampPhase.ENDED, kit.view.phase)
            val kept = checkNotNull(log.recapOf(camp(net)))
            assertEquals(listOf(90_000L, 90_000L), listOf(checkNotNull(kept.endedAt) - kept.startedAt, kept.inMs), "by its state: $byState")
        }
    }

    @Test
    fun `a hand-over an iPhone back from a freeze reads before it has seen the freeze is taken only once its sync answered`() = runTest {
        val (net, log) = loggedFrozen(18_000_000, lookMs = 30_000) {
            backgroundScope.launch { it["wren"].camp.leave(handTo = "f-kit") }
            runCurrent()
        }
        val kit = net["kit"]
        assertEquals(emptyList(), kit.link.thawCalls, "no check yet")
        kit.camp.received(net.friend("kit", "wren"), net.signals(CampSignalType.HAND_OVER, to = "kit").single().message)
        runCurrent()
        assertNotEquals(CampPhase.HOSTING, kit.view.phase, "five hours late")
        wait(5_000)
        assertEquals(CampPhase.ENDED, kit.view.phase)
        val kept = checkNotNull(log.recapOf(camp(net)))
        assertEquals(90_000L, checkNotNull(kept.endedAt) - kept.startedAt)
    }

    @Test
    fun `an old state an iPhone back from a freeze reads before it has seen the freeze does not keep a Camp that is gone`() = runTest {
        // Wren plays on a while, then is gone with no End; its states still come off Kit's socket from before the freeze.
        val (net, log) = loggedFrozen(18_000_000, lookMs = 30_000) {
            wait(200_000)
            it["wren"].link.online = false
        }
        val kit = net["kit"]
        assertEquals(emptyList(), kit.link.thawCalls, "no check yet")
        kit.camp.received(net.friend("kit", "wren"), net.states("kit").last())
        runCurrent()
        assertEquals(bell, kit.view.state?.song)
        wait(5_000)
        assertEquals(CampPhase.ENDED, kit.view.phase)
        val kept = checkNotNull(log.recapOf(camp(net)))
        assertEquals(listOf(90_000L, 90_000L), listOf(checkNotNull(kept.endedAt) - kept.startedAt, kept.inMs))
        assertEquals(listOf("h-lantern"), kept.songs.map { it.hash })
    }

    @Test
    fun `an iPhone that hosts counts on with no network after a freeze too short for anyone to take its Camp over`() = runTest {
        val (net, log) = loggedFrozen(-20_000, lookMs = 1, who = "wren")
        val host = net["wren"]
        // Asleep 35 s right after a state of its own, 65 s and more since the last look, and back with no network.
        wait(15_000)
        host.camp.changed(player = false)
        wait(1_000)
        host.link.online = false
        host.link.thawCalls.clear()
        net.asleepMs = 35_000
        wait(5_000)
        assertEquals(listOf("drop", "sync", "sync"), host.link.thawCalls)
        assertEquals(CampPhase.HOSTING to false, host.view.phase to host.view.thawing)
        // Past its next look.
        wait(60_000)
        host.camp.control(CampAction.NEXT)
        wait(2_000)
        val song = checkNotNull(log.campHistorySince(0)).songs.last()
        assertEquals(host.view.state?.hash, song.hash)
        assertTrue(host.bootMs() - song.at <= 2_000, "${host.bootMs() - song.at} ms ago")
        host.camp.end()
        runCurrent()
        assertEquals(host.bootMs(), checkNotNull(log.recapOf(camp(net))).endedAt)
    }

    @Test
    fun `an iPhone that took a Camp over and gives it back to its host while it waits for a late invite counts on`() = runTest {
        val (net, log) = loggedFrozen(240_000, lookMs = 30_000)
        val kit = net["kit"]
        val wren = net["wren"]
        wait(5_000)
        wren.link.online = false
        wait(Camp.HAND_OVER_MS + 2_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        net.freeze("kit")
        wait(Camp.WAITING_MS + 5_000)
        net.thaw("kit")
        wait(5_000)
        assertEquals(CampPhase.HOSTING to true, kit.view.phase to kit.view.thawing)
        // Its host was only out of reach.
        wren.link.online = true
        wren.camp.changed(player = false)
        wait(1_000)
        assertEquals(CampPhase.LISTENING to false, kit.view.phase to kit.view.thawing)
        kit.camp.leave()
        runCurrent()
        assertEquals(kit.bootMs(), checkNotNull(log.recapOf(camp(net))).endedAt)
    }

    @Test
    fun `an iPhone given its Camp back while its gate's sync is out waits for that sync to know whether the Camp goes on`() = runTest {
        // Its host is there again, or was so for a moment only, minutes ago, and is gone.
        for (live in listOf(true, false)) {
            val (net, log) = loggedFrozen(240_000, lookMs = 30_000)
            val kit = net["kit"]
            val wren = net["wren"]
            wait(5_000)
            wren.link.online = false
            wait(Camp.HAND_OVER_MS + 2_000)
            assertEquals(CampPhase.HOSTING, kit.view.phase)
            net.freeze("kit")
            val over = kit.bootMs()
            wren.link.online = true
            wren.camp.changed(player = false)
            wait(1_000)
            wren.link.online = live
            wait(300_000)
            kit.link.syncMs = 10_000
            kit.link.thawCalls.clear()
            net.thaw("kit")
            kit.camp.received(net.friend("kit", "wren"), net.states("kit").last())
            wait(5_000)
            assertEquals(listOf("drop", "sync"), kit.link.thawCalls)
            assertEquals(CampPhase.LISTENING to true, kit.view.phase to kit.view.thawing, "its host there: $live")
            wait(10_000)
            if (live) {
                assertEquals(CampPhase.LISTENING to false, kit.view.phase to kit.view.thawing)
            } else {
                assertEquals(CampPhase.ENDED, kit.view.phase)
                assertEquals(over, checkNotNull(log.recapOf(camp(net))).endedAt)
            }
        }
    }

    @Test
    fun `an iPhone given its Camp back while it hands it on hosts it again once its host hands it over`() = runTest {
        val net = camped(iphones = setOf("kit"))
        val kit = net["kit"]
        val wren = net["wren"]
        wren.link.online = false
        wait(Camp.HAND_OVER_MS + 2_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        // Auk does not hear of it.
        net["auk"].link.online = false
        backgroundScope.launch { kit.camp.handOver() }
        runCurrent()
        assertTrue(kit.view.handing)
        net.freeze("kit")
        wait(6_000)
        net.thaw("kit")
        kit.camp.resumed()
        runCurrent()
        assertEquals(listOf("drop", "sync") to true, kit.link.thawCalls to kit.view.handing, "answered before the hand-over is over")
        wren.link.online = true
        wren.camp.changed(player = false)
        wait(1_000)
        assertEquals(CampPhase.LISTENING to false, kit.view.phase to kit.view.thawing)
        kit.camp.received(net.friend("kit", "wren"), Message.CampSignal("hand", 0, camp(net), CampSignalType.HAND_OVER))
        wait(1_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
    }

    @Test
    fun `an iPhone given its Camp back by a state a replaced gate's sync hands on late counts its host's quiet from that state`() = runTest {
        val net = camped(listOf("kit"), iphones = setOf("kit"))
        val kit = net["kit"]
        val wren = net["wren"]
        wren.link.online = false
        wait(Camp.HAND_OVER_MS + 2_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        net.freeze("kit")
        wait(Camp.WAITING_MS + 5_000)
        wren.link.online = true
        wren.camp.changed(player = false)
        wait(1_000)
        wren.link.online = false
        // The first gate's sync reads that state and hands it on 20 s later; the second gate's has answered by then.
        kit.link.handMs += 20_000
        net.thaw("kit")
        wait(1_000)
        net.freeze("kit")
        wait(8_000)
        net.thaw("kit")
        wait(1_500)
        assertEquals(listOf("drop", "sync", "drop", "sync"), kit.link.thawCalls)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        // 23.5 s after that state, then 57.5 s.
        for (ms in listOf(12_000L, 34_000L)) {
            wait(ms)
            assertEquals(CampPhase.LISTENING to false, kit.view.phase to kit.view.thawing, "$ms ms on")
        }
        wait(5_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase, "a minute without its host")
    }

    @Test
    fun `an iPhone given its Camp back by a replaced gate's sync once the newer gate is open too counts its host's quiet from that state`() = runTest {
        val net = camped(listOf("kit"), iphones = setOf("kit"))
        val kit = net["kit"]
        val wren = net["wren"]
        wren.link.online = false
        wait(Camp.HAND_OVER_MS + 2_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        net.freeze("kit")
        wait(Camp.WAITING_MS + 5_000)
        wren.link.online = true
        wren.camp.changed(player = false)
        wait(1_000)
        wren.link.online = false
        // The first gate's sync hands that state on 57 s after it; the second gate has waited for a late invite and is open.
        kit.link.handMs += 55_500
        net.thaw("kit")
        wait(1_000)
        net.freeze("kit")
        wait(8_000)
        net.thaw("kit")
        wait(1_000)
        assertEquals(listOf("drop", "sync", "drop", "sync"), kit.link.thawCalls)
        assertEquals(CampPhase.HOSTING to true, kit.view.phase to kit.view.thawing)
        wait(45_250)
        assertEquals(CampPhase.HOSTING to false, kit.view.phase to kit.view.thawing, "its gate open")
        // Handed on by now, then 59 s after that state.
        for (ms in listOf(1_500L, 1_250L)) {
            wait(ms)
            assertEquals(CampPhase.LISTENING to false, kit.view.phase to kit.view.thawing, "$ms ms on")
        }
        wait(5_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase, "a minute without its host")
    }

    @Test
    fun `an iPhone handing its Camp over as it freezes too short to hold its sends ends it at the look before also with no network`() = runTest {
        // End tapped two minutes on, or the network back by then.
        for (tapped in listOf(true, false)) {
            val (net, log) = loggedFrozen(-20_000, lookMs = 1, who = "wren")
            val host = net["wren"]
            wait(15_000)
            host.camp.changed(player = false)
            wait(1_000)
            net["kit"].link.slowTo["f-wren"] = 700_000
            backgroundScope.launch { host.camp.handOver() }
            runCurrent()
            assertTrue(host.view.handing)
            host.link.online = false
            net.asleepMs = 35_000
            wait(120_000)
            assertEquals(CampPhase.HOSTING, host.view.phase)
            if (tapped) host.camp.end() else host.link.online = true
            wait(5_000)
            assertEquals(CampPhase.ENDED, host.view.phase)
            val kept = checkNotNull(log.recapOf(camp(net)))
            assertEquals(60_000L, checkNotNull(kept.endedAt) - kept.startedAt, "End tapped: $tapped")
        }
    }

    @Test
    fun `a Camp an iPhone was handing over as it froze ends in its history at the look before`() = runTest {
        // Kit takes it over at once; its invite reaches Wren's mailbox during the freeze, or is still on its way as the gate's
        // sync answers, and the hand-over then ends the Camp here by itself.
        for ((inviteMs, phase) in listOf(1_000L to CampPhase.INVITED, 700_000L to CampPhase.ENDED)) {
            val (net, log) = loggedFrozen(-20_000, lookMs = 1, who = "wren")
            val host = net["wren"]
            wait(3_000)
            net["kit"].link.slowTo["f-wren"] = inviteMs
            backgroundScope.launch { host.camp.handOver() }
            runCurrent()
            assertTrue(host.view.handing)
            net.freeze("wren")
            val over = host.bootMs()
            wait(600_000)
            assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
            net.thaw("wren")
            wait(5_000)
            assertEquals(phase, host.view.phase)
            assertEquals(over, checkNotNull(log.recapOf(camp(net))).endedAt, "its invite after $inviteMs ms")
        }
    }

    @Test
    fun `an iPhone that hosts counts on once no one took its Camp over while it was frozen`() = runTest {
        // Frozen a moment, its sends not held; and longer, when it waits for a late invite first. Kit, frozen too, takes nothing over.
        // A look right after the thaw: the time from there on counts, wherever in its second the Camp's own check stands.
        for ((ms, heldMs, inMs) in listOf(Triple(-20_000L, 0L, 102_999L), Triple(60_000L, Camp.WAITING_MS, 137_999L))) {
            val (net, log) = loggedFrozen(ms, lookMs = 1, who = "wren") { it.freeze("kit") }
            val host = net["wren"]
            wait(heldMs)
            assertEquals(heldMs > 0, host.view.thawing)
            wait(3_000)
            assertEquals(CampPhase.HOSTING to false, host.view.phase to host.view.thawing)
            host.camp.end()
            runCurrent()
            val kept = checkNotNull(log.recapOf(camp(net)))
            assertEquals(listOf(host.bootMs(), inMs), listOf(kept.endedAt, kept.inMs))
        }
    }

    @Test
    fun `a Camp the person leaves before an iPhone back from a freeze heard of it again ends at the look before`() = runTest {
        val (net, log) = loggedFrozen(18_000_000, lookMs = 1_000)
        val kit = net["kit"]
        kit.link.syncMs = 10_000
        wait(5_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        kit.camp.leave()
        runCurrent()
        assertEquals(CampPhase.LEFT, kit.view.phase)
        val kept = checkNotNull(log.recapOf(camp(net)))
        assertEquals(listOf(90_000L, 90_000L), listOf(checkNotNull(kept.endedAt) - kept.startedAt, kept.inMs))
    }

    @Test
    fun `an iPhone frozen again before it heard of its Camp ends a Camp gone at the look before the first freeze`() = runTest {
        for (againMs in listOf(25_000L, 18_000_000L)) {
            val (net, log) = loggedFrozen(18_000_000, lookMs = 1_000) { it["wren"].link.online = false }
            val kit = net["kit"]
            kit.link.online = false
            wait(5_000)
            net.freeze("kit")
            wait(againMs)
            net.thaw("kit")
            // Past a minute since the first look back.
            wait(Camp.WAITING_MS - 5_000)
            assertEquals(CampPhase.LISTENING, kit.view.phase)
            wait(10_000)
            assertEquals(CampPhase.ENDED, kit.view.phase)
            val kept = checkNotNull(log.recapOf(camp(net)))
            assertEquals(listOf(90_000L, 90_000L), listOf(checkNotNull(kept.endedAt) - kept.startedAt, kept.inMs), "frozen $againMs ms the second time")
        }
    }

    @Test
    fun `each short visit an iPhone hears its Camp in counts however long it was frozen between`() = runTest {
        val (net, log) = loggedFrozen(3_600_000, lookMs = 30_000)
        val kit = net["kit"]
        wait(40_000)
        repeat(2) {
            net.freeze("kit")
            wait(3_600_000)
            net.thaw("kit")
            wait(40_000)
        }
        net["wren"].camp.end()
        runCurrent()
        assertEquals(CampPhase.ENDED, kit.view.phase)
        val kept = checkNotNull(log.recapOf(camp(net)))
        // Heard again 1 s into each.
        assertEquals(listOf(kit.bootMs(), 90_000L + 3 * 39_000), listOf(kept.endedAt, kept.inMs))
    }

    @Test
    fun `a song that starts soon after an iPhone heard its Camp again is in its history at once`() = runTest {
        val (net, log) = loggedFrozen(120_000, lookMs = 30_000)
        val kit = net["kit"]
        // Heard again after 1 s, in the Camp's second song; its host's Next 5 s later.
        wait(6_000)
        assertEquals(bell, kit.view.state?.song)
        net["wren"].camp.control(CampAction.NEXT)
        wait(2_000)
        assertEquals(ferry, kit.view.state?.song)
        val song = checkNotNull(log.campHistorySince(0)).songs.last()
        assertEquals("h-ferry", song.hash)
        assertTrue(kit.bootMs() - song.at <= 2_000, "${kit.bootMs() - song.at} ms ago")
    }

    @Test
    fun `a song an iPhone hears of only as it comes back to a Camp already over is not in its history`() = runTest {
        // Wren plays on into the next song, then is gone; its states wait for Kit.
        val (net, log) = loggedFrozen(18_000_000, lookMs = 1_000) {
            wait(200_000)
            it["wren"].link.online = false
        }
        val kit = net["kit"]
        kit.link.syncMs = 10_000
        wait(5_000)
        // A read of the mailbox from before the gate's own.
        kit.link.mailbox.last()()
        runCurrent()
        assertEquals(CampPhase.LISTENING to bell, kit.view.phase to kit.view.state?.song)
        wait(15_000)
        assertEquals(CampPhase.ENDED, kit.view.phase)
        val kept = checkNotNull(log.recapOf(camp(net)))
        assertEquals(listOf("h-lantern" to 90_000L), kept.songs.map { it.hash to it.heardMs })
        assertEquals(90_000L, kept.inMs, "with a look in between")
    }

    /** Kit, first of Wren's members on an iPhone, its host gone silent [quietMs] ago. */
    private suspend fun TestScope.hostSilent(quietMs: Long): Net {
        val net = camped(iphones = setOf("kit"))
        net["wren"].camp.changed(player = false)
        wait(1_000)
        net["wren"].link.online = false
        wait(quietMs - 1_000)
        return net
    }

    @Test
    fun `a doze on the clock since boot alone moves no quiet timer and the next awake time takes over once the gate's sync answered T-A11-12`() = runTest {
        val net = hostSilent(50_000)
        val kit = net["kit"]
        net.freeze("kit")
        wait(10_000)
        net.thaw("kit", awakeMs = 1_000)
        wait(1_000)
        assertEquals(listOf("drop", "sync"), kit.link.thawCalls)
        wait(6_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase, "quiet about 58 s")
        wait(4_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
    }

    @Test
    fun `a tick 6 s late on the awake clock moves its member's quiet on by 5 s not to now T-A11-12`() = runTest {
        val net = hostSilent(50_000)
        val kit = net["kit"]
        net.freeze("kit")
        wait(6_000)
        net.thaw("kit")
        wait(6_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase, "quiet about 57 s, not 62 s")
        wait(6_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
    }

    /** Wren hosts Kit (an iPhone, first), Auk and Rook; Wren goes silent and Kit freezes; [during] runs 20 s before Kit is back 10 minutes on. */
    private suspend fun TestScope.firstFrozen(during: suspend (Net) -> Unit = {}): Pair<Net, Int> {
        val net = camped(listOf("kit", "auk", "rook"), iphones = setOf("kit"))
        net["wren"].camp.changed(player = false)
        wait(1_000)
        net["wren"].link.online = false
        net.freeze("kit")
        wait(580_000)
        assertEquals(listOf(CampPhase.ENDED, CampPhase.ENDED), listOf("auk", "rook").map { net[it].view.phase })
        during(net)
        wait(20_000)
        val before = net.sent.size
        net.thaw("kit")
        return net to before
    }

    @Test
    fun `a first member back 10 minutes on with an empty answered sync ends where it is and posts nothing T-A11-13`() = runTest {
        val (net, before) = firstFrozen()
        wait(2_000)
        assertEquals(CampPhase.ENDED, net["kit"].view.phase)
        assertTrue(net.sent.drop(before).none { it.from == "kit" }, "no INVITE, no state")
    }

    @Test
    fun `a first member back 10 minutes on whose mailbox holds a state 10 minutes old ends where it is T-A11-13`() = runTest {
        val net = camped(listOf("kit", "auk", "rook"), iphones = setOf("kit"))
        net.freeze("kit")
        net["wren"].camp.changed(player = false)
        wait(1_000)
        net["wren"].link.online = false
        wait(600_000)
        val before = net.sent.size
        net.thaw("kit")
        wait(2_000)
        assertEquals(CampPhase.ENDED, net["kit"].view.phase)
        assertTrue(net.sent.drop(before).none { it.from == "kit" }, "no INVITE, no state")
    }

    @Test
    fun `a first member back 10 minutes on whose mailbox holds its host's state 20 s old follows it T-A11-13`() = runTest {
        val (net, before) = firstFrozen { net ->
            net["wren"].link.online = true
            net["wren"].camp.changed(player = false)
        }
        wait(2_000)
        assertEquals(CampPhase.LISTENING, net["kit"].view.phase)
        assertEquals(net.states("kit").last().seq, net["kit"].view.state!!.seq)
        wait(Camp.HAND_OVER_MS)
        assertEquals(CampPhase.LISTENING, net["kit"].view.phase)
        assertTrue(net.sent.drop(before).none { it.from == "kit" && it.message is Message.CampState }, "kit never hosted")
    }

    @Test
    fun `a first member back 10 minutes on with no network is not ended at 20 s and is once 45 s of syncs got no answer T-A11-13`() = runTest {
        val (net, _) = firstFrozen()
        val kit = net["kit"]
        kit.link.online = false
        wait(20_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        wait(Camp.WAITING_MS - 20_000 + 2_000)
        assertEquals(CampPhase.ENDED, kit.view.phase)
        assertTrue(kit.link.thawCalls.count { it == "sync" } > 10, "one each 3 s")
    }

    @Test
    fun `a HAND_OVER read after a freeze is taken only while its host's newest state is younger than HAND_OVER_MS T-A11-13`() = runTest {
        for (frozenMs in listOf(20_000L, 600_000L)) {
            val net = camped(listOf("kit", "auk", "rook"), iphones = setOf("kit"))
            net["wren"].camp.changed(player = false)
            wait(1_000)
            net.freeze("kit")
            assertTrue(net["wren"].camp.leave(handTo = "f-kit"))
            wait(frozenMs)
            val before = net.sent.size
            net.thaw("kit")
            wait(2_000)
            if (frozenMs < Camp.HAND_OVER_MS) {
                assertEquals(CampPhase.HOSTING, net["kit"].view.phase, "20 s on: taken")
            } else {
                // The GONE_MS check first: the held HAND_OVER is dropped with the Camp.
                assertEquals(CampPhase.ENDED, net["kit"].view.phase, "10 minutes on: dropped")
                assertTrue(net.sent.drop(before).none { it.from == "kit" }, "no INVITE, no state")
            }
        }
    }

    @Test
    fun `a HAND_OVER followed in the same sync by its host's ended state is dropped and the member ends posting nothing T-A11-13`() = runTest {
        val net = camped(iphones = setOf("kit"))
        val kit = net["kit"]
        net.freeze("kit")
        wait(20_000)
        val last = net.states("kit").last()
        val wren = net.friend("kit", "wren")
        kit.link.mailbox += { kit.camp.received(wren, Message.CampSignal("m-hand", 0, last.campId, CampSignalType.HAND_OVER)) }
        kit.link.mailbox += { kit.camp.received(wren, last.copy(id = "m-end", seq = last.seq + 1_000, ended = true)) }
        val before = net.sent.size
        net.thaw("kit")
        wait(2_000)
        assertEquals(CampPhase.ENDED, kit.view.phase)
        assertTrue(net.sent.drop(before).none { it.from == "kit" }, "no INVITE, no state")
    }

    @Test
    fun `a host back 10 minutes on with an empty answered sync ends where it is with no END and a member's later take-over is an invite card T-A11-14`() = runTest {
        val net = camped(iphones = setOf("wren"))
        val host = net["wren"]
        listOf("wren", "kit", "auk").forEach(net::freeze)
        wait(600_000)
        val before = net.sent.size
        net.thaw("wren")
        wait(2_000)
        assertEquals(CampPhase.ENDED, host.view.phase)
        assertTrue(net.sent.drop(before).none { it.from == "wren" }, "no END, no state")
        // Kit, an Android member that dozed past it, takes over and invites it: an ordinary invite card.
        net.thaw("kit", awakeMs = 0)
        wait(Camp.HAND_OVER_MS + 5_000)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        assertEquals(CampPhase.INVITED, host.view.phase)
        assertEquals("f-kit", host.view.invites.single().hostId)
        assertTrue(net.sent.drop(before).none { it.from == "wren" })
    }

    @Test
    fun `a host back 10 minutes on with a member's invite in its mailbox ends invited T-A11-14`() = runTest {
        val (net, before) = hostFrozen(600_000)
        wait(2_000)
        assertEquals(CampPhase.INVITED, net["wren"].view.phase)
        assertTrue(net.sent.drop(before).none { it.from == "wren" })
    }

    @Test
    fun `a host back after 2 minutes with no network ends where it is once its last send is GONE_MS old T-A11-14`() = runTest {
        val net = camped(iphones = setOf("wren"))
        val host = net["wren"]
        host.camp.changed(player = false)
        wait(1_000)
        listOf("wren", "kit", "auk").forEach(net::freeze)
        wait(120_000)
        host.link.online = false
        net.thaw("wren")
        wait(Camp.WAITING_MS + 2_000)
        assertEquals(CampPhase.HOSTING, host.view.phase, "its last send 168 s old")
        wait(15_000)
        assertEquals(CampPhase.ENDED, host.view.phase)
        assertTrue(net.signals(CampSignalType.END).isEmpty())
    }

    @Test
    fun `the gate's sync with no answer goes again 3 s later and at once when the network is back T-A11-15`() = runTest {
        val net = camped(iphones = setOf("kit"))
        val kit = net["kit"]
        net.freeze("kit")
        wait(90_000)
        kit.link.syncAnswers += false
        net.thaw("kit")
        wait(1_000)
        assertEquals(listOf("drop", "sync"), kit.link.thawCalls)
        wait(3_000)
        assertEquals(listOf("drop", "sync", "sync"), kit.link.thawCalls, "3 s on, not RETRY_MS's 30 s")
        assertEquals(net.states("kit").last().seq, kit.view.state!!.seq)
        kit.link.thawCalls.clear()
        net.freeze("kit")
        wait(90_000)
        kit.link.syncAnswers += listOf(false, false)
        net.thaw("kit")
        wait(1_000)
        assertEquals(listOf("drop", "sync"), kit.link.thawCalls)
        kit.camp.networkChanged()
        runCurrent()
        assertEquals(listOf("drop", "sync", "sync"), kit.link.thawCalls, "at once")
    }

    @Test
    fun `a host whose clock since boot jumps 6 s sends on time with its last send 10 s old and is gated with it 50 s old T-A11-16`() = runTest {
        val net = camped(iphones = setOf("wren"))
        val host = net["wren"]
        host.camp.changed(player = false)
        wait(10_000)
        net.freeze("wren")
        wait(6_000)
        net.thaw("wren", awakeMs = 0)
        var before = net.sent.size
        wait(6_000)
        assertTrue(net.sent.drop(before).any { it.from == "wren" && it.message is Message.CampState }, "its heartbeat on time")
        assertEquals(listOf("drop", "sync"), host.link.thawCalls)
        host.camp.changed(player = false)
        wait(10_000)
        net.freeze("wren")
        wait(40_000)
        net.thaw("wren", awakeMs = 0)
        before = net.sent.size
        wait(6_000)
        assertTrue(net.sent.drop(before).none { it.from == "wren" }, "gated: no heartbeat")
    }

    // Council r1 on A11a: a freeze while the gate is closed, a held host's posts, resumed()'s gap baseline, the awake GONE_MS
    // under a closed gate, a frozen join

    @Test
    fun `a member frozen again while its gate's sync is out drops its socket again and follows its live host's newest state by a new sync T-A11-5`() = runTest {
        val net = camped(iphones = setOf("kit"))
        val kit = net["kit"]
        net.freeze("kit")
        wait(180_000)
        kit.link.syncAnswers += false
        net.thaw("kit")
        wait(1_000)
        net.freeze("kit")
        wait(60_000)
        kit.link.syncMs = 5_000
        net.thaw("kit")
        wait(1_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase, "no sync of this thaw has answered yet")
        wait(10_000)
        assertEquals(listOf("drop", "sync", "sync", "drop", "sync"), kit.link.thawCalls)
        assertEquals(net.states("kit").last().seq, kit.view.state!!.seq, "the host's newest state")
        wait(Camp.GONE_MS)
        assertEquals(CampPhase.LISTENING, kit.view.phase)
    }

    @Test
    fun `an old host frozen again while its gate's sync is out reads the new host's invite and ends invited not ended T-A11-5`() = runTest {
        val (net, before) = hostFrozen(90_000)
        val host = net["wren"]
        host.link.syncAnswers += false
        wait(1_000)
        net.freeze("wren")
        wait(100_000)
        host.link.syncMs = 5_000
        net.thaw("wren")
        wait(1_000)
        assertEquals(CampPhase.HOSTING, host.view.phase, "no sync of this thaw has answered yet")
        wait(10_000)
        assertEquals(CampPhase.INVITED, host.view.phase)
        assertEquals("f-kit", host.view.invites.single().hostId)
        assertTrue(net.sent.drop(before).none { it.from == "wren" }, "nothing went from wren")
    }

    @Test
    fun `a sync answered across a second freeze opens no gate so the old host reads the invite that came meanwhile T-A11-5`() = runTest {
        val net = camped(iphones = setOf("wren"))
        val host = net["wren"]
        listOf("wren", "kit", "auk").forEach(net::freeze)
        wait(200_000)
        host.link.syncMs = 2_000
        net.thaw("wren")
        host.camp.resumed()
        runCurrent()
        wait(1_000)
        net.freeze("wren")
        // Kit, an Android member that dozed, takes over meanwhile and invites it.
        net.thaw("kit", awakeMs = 0)
        wait(Camp.HAND_OVER_MS + 5_000)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        val before = net.sent.size
        net.thaw("wren")
        wait(5_000)
        assertEquals(CampPhase.INVITED, host.view.phase)
        assertEquals("f-kit", host.view.invites.single().hostId)
        assertEquals(listOf("drop", "sync", "drop", "sync"), host.link.thawCalls)
        assertTrue(net.sent.drop(before).none { it.from == "wren" })
    }

    @Test
    fun `a member's sync answered across a second freeze runs the gap check before any tick and its old read dates nothing T-A11-5`() = runTest {
        val net = camped(iphones = setOf("kit"))
        val kit = net["kit"]
        net.freeze("kit")
        wait(200_000)
        kit.link.syncMs = 2_000
        net.thaw("kit")
        kit.camp.resumed()
        runCurrent()
        wait(1_000)
        net.freeze("kit")
        wait(200_000)
        // Between two of its ticks (a member's come each second), so the old sync's answer is the first to run.
        advanceTimeBy(500)
        net.thaw("kit")
        runCurrent()
        assertEquals(CampPhase.LISTENING, kit.view.phase, "not dated by the read from before the second freeze")
        wait(5_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertEquals(net.states("kit").last().seq, kit.view.state!!.seq, "the host's newest state")
    }

    @Test
    fun `an old host's End while its gate's sync is out ends it here alone and the member following the new host stays T-A11-4`() = runTest {
        val (net, before) = hostFrozen(90_000)
        val host = net["wren"]
        host.link.syncMs = 5_000
        wait(1_000)
        host.camp.end()
        runCurrent()
        assertEquals(CampPhase.ENDED, host.view.phase)
        wait(10_000)
        assertTrue(net.sent.drop(before).none { it.from == "wren" }, "no END, no state")
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        assertEquals(CampPhase.LISTENING, net["auk"].view.phase)
        assertEquals("f-kit", net["auk"].view.hostId)
    }

    @Test
    fun `an old host waiting for a late invite posts nothing for its Pause Play rules or invite and hands the Camp to no one T-A11-4`() = runTest {
        val (net, before) = hostFrozen(50_000)
        val host = net["wren"]
        wait(2_000)
        assertTrue(host.camp.stepOut(StepOut.PAUSED))
        host.camp.rejoin()
        assertFalse(host.camp.changeRules(CampSettings(join = CampJoin.FREE)), "no change, so the sheet keeps the old rules")
        assertFalse(host.camp.invite("f-rook"))
        assertFalse(host.camp.leave(handTo = "f-auk"))
        runCurrent()
        assertEquals(CampPhase.HOSTING, host.view.phase)
        wait(13_000)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase, "kit took over at 60 s")
        assertEquals(CampPhase.INVITED, host.view.phase)
        assertEquals("f-kit", net["auk"].view.hostId)
        assertTrue(net.sent.drop(before).none { it.from == "wren" }, "nothing went from wren")
    }

    @Test
    fun `a Camp that ended while its rules sheet was open still keeps the rules picked for the next Camp T-A11-4`() = runTest {
        val net = camped(listOf("kit"))
        val host = net["wren"]
        host.camp.end()
        runCurrent()
        assertTrue(host.camp.changeRules(CampSettings(join = CampJoin.FREE)), "only a gate that holds keeps the old rules, as on Android")
    }

    @Test
    fun `an old host held by its gate ticks once a second while it waits and not each ms for a heartbeat it may not send T-A11-4`() = runTest {
        val (net, _) = hostFrozen(50_000)
        val host = net["wren"]
        wait(2_000)
        val before = host.link.huddleReads
        wait(5_000)
        assertEquals(CampPhase.HOSTING, host.view.phase, "kit takes over at 60 s")
        assertTrue(host.link.huddleReads - before < 100, "read ${host.link.huddleReads - before} times in 5 s")
    }

    @Test
    fun `an empty paused Camp whose host was frozen past its 15 minutes ends here alone with no END while its gate's sync gets no answer T-A11-14`() = runTest {
        val net = Net(this, listOf("wren", "kit"), iphones = setOf("wren"))
        val host = net["wren"]
        host.feedsLong()
        host.player.now = playing
        assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        pause(host)
        net.freeze("wren")
        wait(Camp.EMPTY_PAUSED_MS)
        host.link.syncAnswers += false
        net.thaw("wren")
        wait(2_000)
        assertEquals(CampPhase.ENDED, host.view.phase)
        assertTrue(net.signals(CampSignalType.END).isEmpty(), "no END")
        assertEquals(CampPhase.INVITED, net["kit"].view.phase)
    }

    @Test
    fun `a member frozen awake whose resumed and sync come before its next tick counts the freeze once and takes over on time T-A11-12`() = runTest {
        val net = camped(iphones = setOf("kit"))
        val kit = net["kit"]
        val host = net["wren"]
        net.freeze("kit")
        wait(100_000)
        host.camp.changed(player = false)
        wait(1_000)
        host.link.online = false
        wait(19_000)
        net.thaw("kit")
        kit.camp.resumed()
        runCurrent()
        assertEquals(net.states("kit").last().seq, kit.view.state!!.seq)
        wait(Camp.HAND_OVER_MS - 25_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase, "quiet about 55 s")
        wait(8_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        assertEquals(listOf("drop", "sync"), kit.link.thawCalls)
    }

    @Test
    fun `a member back from a doze whose resumed comes before its next tick has one gate one socket drop and one sync T-A11-12`() = runTest {
        val net = camped(iphones = setOf("kit"))
        val kit = net["kit"]
        net.freeze("kit")
        wait(30_000)
        net.thaw("kit", awakeMs = 0)
        kit.camp.resumed()
        runCurrent()
        wait(3_000)
        assertEquals(listOf("drop", "sync"), kit.link.thawCalls)
        assertEquals(CampPhase.LISTENING, kit.view.phase)
    }

    @Test
    fun `a member quiet 170 s then frozen whose slow sync brings its host's newer states inside WAITING_MS is never ended T-A11-1`() = runTest {
        val net = camped(iphones = setOf("auk"))
        val auk = net["auk"]
        auk.link.online = false
        wait(170_000)
        net.freeze("auk")
        auk.link.online = true
        wait(20_000)
        // Its host's states wait in its mailbox; back, only its sync reads them.
        auk.link.online = false
        auk.link.syncAnswers += true
        auk.link.syncMs = 15_000
        net.thaw("auk")
        wait(14_000)
        assertEquals(CampPhase.LISTENING, auk.view.phase, "quiet past GONE_MS on the awake clock, its gate closed")
        wait(3_000)
        assertEquals(CampPhase.LISTENING, auk.view.phase)
        auk.link.online = true
        wait(Camp.GONE_MS)
        assertEquals(CampPhase.LISTENING, auk.view.phase)
        assertEquals(net.states("auk").last().seq, auk.view.state!!.seq)
    }

    @Test
    fun `a joining phone asleep past GONE_MS waits its join out after its gate's sync and goes back to the invite T-A11-13`() = runTest {
        val net = Net(this, listOf("wren", "kit"), iphones = setOf("kit"))
        net["wren"].player.now = playing
        net["wren"].camp.start(listOf("f-kit"), CampSettings())
        runCurrent()
        net["wren"].link.online = false
        val kit = net["kit"]
        kit.camp.join(camp(net))
        wait(2_000)
        net.freeze("kit")
        wait(Camp.GONE_MS + 10_000)
        net.thaw("kit", awakeMs = 0)
        wait(2_000)
        assertEquals(CampPhase.JOINING, kit.view.phase)
        wait(Camp.JOIN_WAIT_MS)
        assertEquals(CampPhase.INVITED, kit.view.phase)
        assertEquals(listOf<CampSaid>(CampSaid.CouldNotReach("wren")), kit.said)
    }

    // Council r2 on A11a: a replaced gate's late hand-on, a freeze inside the End's posts, Not now and Invite while held, an
    // awake frozen join

    @Test
    fun `a replaced gate's sync that hands its old state on after the new gate opened is no news of now so its gone host still ends it T-A11-5`() = runTest {
        val net = camped(members = listOf("auk", "kit"), iphones = setOf("kit"))
        val kit = net["kit"]
        val host = net["wren"]
        // Auk, listed first, takes nothing over: it hears neither its host nor the server.
        net["auk"].link.online = false
        host.camp.changed(player = false)
        wait(1_000)
        net.freeze("kit")
        host.camp.changed(player = false)
        wait(1_000)
        host.link.online = false
        wait(19_000)
        // The first gate's sync reads that state, then hands it on 30 s later.
        kit.link.handMs += 30_000
        net.thaw("kit", awakeMs = 0)
        wait(1_000)
        net.freeze("kit")
        wait(20_000)
        net.thaw("kit", awakeMs = 0)
        wait(5_000)
        assertEquals(listOf("drop", "sync", "drop", "sync"), kit.link.thawCalls)
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        wait(10_000)
        assertEquals(net.states("kit").last().seq, kit.view.state!!.seq, "the old sync's state, handed on")
        wait(Camp.GONE_MS - 18_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase, "quiet under 179 s since the state before the freeze")
        wait(4_000)
        assertEquals(CampPhase.ENDED, kit.view.phase)
    }

    @Test
    fun `a replaced gate's sync that hands on a state posted earlier than the one before it leaves the quiet to count from the later post T-A11-5`() = runTest {
        val net = camped(listOf("kit"), iphones = setOf("kit"))
        val kit = net["kit"]
        val host = net["wren"]
        net.freeze("kit")
        wait(5_000)
        host.camp.changed(player = false)
        wait(1_000)
        // The host's clock steps back, so its next state names an earlier time.
        host.link.skewMs = -30_000
        host.camp.networkChanged()
        wait(3_000)
        host.camp.changed(player = false)
        wait(1_000)
        host.link.online = false
        val later = net.states("kit").maxOf { it.serverMs }
        assertTrue(net.states("kit").last().serverMs < later - 20_000, "${net.states("kit").map { it.serverMs - later }}")
        // The first gate's sync hands both on 10 s later; the second gate's never answers, so it stays shut.
        kit.link.online = false
        kit.link.syncAnswers += true
        kit.link.handMs += 10_000
        net.thaw("kit", awakeMs = 0)
        wait(1_000)
        net.freeze("kit")
        wait(8_000)
        net.thaw("kit", awakeMs = 0)
        wait(4_000)
        assertEquals(net.states("kit").last().seq, kit.view.state!!.seq, "both handed on")
        wait(later + Camp.GONE_MS - 5_000 - SERVER - currentTime)
        assertEquals(CampPhase.LISTENING to true, kit.view.phase to kit.view.thawing, "175 s since the later post, its gate shut")
        wait(10_000)
        assertEquals(CampPhase.ENDED, kit.view.phase)
    }

    @Test
    fun `a host frozen while its End's last state is still going out sends no END once back with its gate holding T-A11-14`() = runTest {
        val net = camped(iphones = setOf("wren"))
        val host = net["wren"]
        // Auk's KJB now reads as before 4.4: the End's state would tell it the Camp is over with an END (ss1).
        net.relevel("auk", Messages.LYRICS_LEVEL)
        host.link.slowTo["f-kit"] = 20_000
        launch { host.camp.end() }
        runCurrent()
        wait(1_000)
        assertEquals(CampPhase.HOSTING, host.view.phase, "its End waits on the last state to kit")
        net.freeze("wren")
        wait(90_000)
        net.thaw("wren")
        wait(5_000)
        assertNotEquals(CampPhase.HOSTING, host.view.phase)
        // Kit, which took over meanwhile, tells Auk itself.
        assertTrue(net.signals(CampSignalType.END).none { it.from == "wren" }, "no END from wren")
    }

    @Test
    fun `an old host back from a freeze answers no ask to join while its gate holds T-A11-4`() = runTest {
        val net = Net(this, listOf("wren", "kit", "moss"), iphones = setOf("wren"))
        val host = net["wren"]
        host.player.now = playing
        assertTrue(host.camp.start(emptyList(), CampSettings(join = CampJoin.ASK)))
        runCurrent()
        assertTrue(net["kit"].camp.join(camp(net)))
        assertTrue(net["moss"].camp.join(camp(net)))
        runCurrent()
        assertEquals(setOf("kit", "moss"), host.view.knocks.map { it.name }.toSet())
        net.freeze("wren")
        wait(60_000)
        net.thaw("wren", awakeMs = 0)
        host.camp.letIn("f-kit", true)
        host.camp.letIn("f-moss", false)
        runCurrent()
        assertEquals(CampPhase.HOSTING, host.view.phase)
        assertTrue(net.signals(CampSignalType.NOT_IN).isEmpty(), "no Not now")
        assertTrue(host.view.state!!.members.isEmpty(), "no one let in")
        assertEquals(setOf("kit", "moss"), host.view.knocks.map { it.name }.toSet(), "still asking")
    }

    @Test
    fun `an old host's Invite right after a thaw before any tick runs the gap check and sends nothing T-A11-4`() = runTest {
        val (net, before) = hostFrozen(90_000)
        assertFalse(net["wren"].camp.invite("f-rook"))
        runCurrent()
        assertTrue(net.sent.drop(before).none { it.from == "wren" }, "nothing went from wren")
        assertEquals(listOf("drop"), net["wren"].link.thawCalls.take(1))
    }

    @Test
    fun `a joining phone frozen awake past its join wait follows the host's answer its gate's sync brings T-A11-13`() = runTest {
        val net = Net(this, listOf("wren", "kit"), iphones = setOf("kit"))
        net["wren"].player.now = playing
        assertTrue(net["wren"].camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        val kit = net["kit"]
        assertTrue(kit.camp.join(camp(net)))
        net.freeze("kit")
        wait(30_000)
        net.thaw("kit")
        wait(3_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertTrue(kit.said.none { it is CampSaid.CouldNotReach })
    }

    /** Kit joins Wren's Camp, its clock read at once; Wren hosts. */
    private suspend fun TestScope.joined(): Net {
        val net = Net(this, listOf("wren", "kit"))
        net["wren"].player.now = playing
        assertTrue(net["wren"].camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        assertTrue(net["kit"].camp.join(camp(net)))
        runCurrent()
        return net
    }

    @Test
    fun `a held host's state that got no answer before its freeze is not sent again while its gate holds T-A11-23`() = runTest {
        val net = camped(listOf("kit"), iphones = setOf("wren"))
        val host = net["wren"]
        host.link.failStates["f-kit"] = 1
        host.link.slowTo["f-kit"] = 5_000
        host.camp.changed(player = false)
        wait(1_000)
        net.freeze("wren")
        wait(70_000)
        repeat(5) { host.link.syncAnswers.add(false) }
        // Only the state in flight is slow, so a resend would come within the wait.
        host.link.slowTo.remove("f-kit")
        val before = net.sent.size
        net.thaw("wren")
        host.camp.resumed()
        wait(3_000)
        assertEquals(1, host.link.failed.size, "the state in flight got no answer once back")
        assertTrue(net.sent.drop(before).none { it.from == "wren" && it.message is Message.CampState }, "not sent again while its gate holds")
    }

    @Test
    fun `a host frozen while a state waits behind a post in flight sends it after the thaw only past the gap check T-A11-23`() = runTest {
        val net = camped(listOf("kit"), iphones = setOf("wren"))
        val host = net["wren"]
        host.link.slowTo["f-kit"] = 20_000
        host.camp.changed(player = false)
        wait(1_000)
        host.camp.changed(player = false)
        wait(1_000)
        net.freeze("wren")
        wait(60_000)
        val before = net.sent.size
        net.thaw("wren")
        wait(25_000)
        assertEquals(1, net.sent.drop(before).count { it.from == "wren" && it.message is Message.CampState }, "only the post in flight, not the state behind it")
    }

    @Test
    fun `a host back from a freeze runs the gap check before a state's resend that comes before its first tick T-A11-23`() = runTest {
        val net = camped(listOf("kit"), iphones = setOf("wren"))
        val host = net["wren"]
        net.freeze("wren")
        wait(70_000)
        // Sent while frozen, it gets no answer at once, and its resend is due just after the thaw.
        host.camp.changed(player = false)
        wait(499)
        net.thaw("wren")
        assertEquals(emptyList(), host.link.thawCalls, "no tick since the thaw")
        val before = net.sent.size
        wait(2_000)
        assertTrue(net.sent.drop(before).none { it.from == "wren" && it.message is Message.CampState }, "not sent again while its gate holds")
    }

    @Test
    fun `a JOIN and a REJOIN sent again that take 10 s are no freeze`() = runTest {
        val net = camped(listOf("kit"), iphones = setOf("rook"))
        val rook = net["rook"]
        assertTrue(net["wren"].camp.invite("f-rook"))
        runCurrent()
        rook.link.slowTo["f-wren"] = 10_000
        launch { rook.camp.join(camp(net)) }
        wait(30_000)
        assertTrue(net.signals(CampSignalType.JOIN, to = "wren").count { it.from == "rook" } > 1)
        assertEquals(CampPhase.LISTENING, rook.view.phase)
        assertEquals(emptyList(), rook.link.thawCalls)

        rook.link.slowTo.clear()
        assertTrue(rook.camp.stepOut(StepOut.PAUSED))
        wait(1_000)
        rook.link.online = false
        rook.camp.rejoin()
        rook.link.online = true
        rook.link.slowTo["f-wren"] = 10_000
        wait(60_000)
        assertTrue(net.signals(CampSignalType.REJOIN, to = "wren").any { it.from == "rook" }, "the first was lost")
        assertEquals(emptyList(), rook.link.thawCalls)
    }

    @Test
    fun `a host whose End's posts are slow but never frozen still sends every END T-A11-23`() = runTest {
        val net = camped(iphones = setOf("wren"))
        val host = net["wren"]
        assertTrue(host.camp.invite("f-rook"))
        runCurrent()
        listOf("f-kit", "f-auk", "f-rook").forEach { host.link.slowTo[it] = 15_000 }
        launch { host.camp.end() }
        wait(90_000)
        assertEquals(setOf("kit", "auk", "rook"), net.signals(CampSignalType.END).filter { it.from == "wren" }.map { it.to }.toSet(), "slow posts are no freeze")
    }

    @Test
    fun `a host frozen inside its End's first END posts no END after it once back T-A11-23`() = runTest {
        val net = camped(listOf("kit"), iphones = setOf("wren"))
        val host = net["wren"]
        assertTrue(host.camp.invite("f-rook"))
        runCurrent()
        // Every post slow, so the freeze is inside the first END whichever member it is for.
        host.link.slowTo["f-rook"] = 20_000
        host.link.slowTo["f-kit"] = 20_000
        launch { host.camp.end() }
        wait(25_000)
        assertEquals(CampPhase.ENDED, host.view.phase, "its ENDs go out after the Camp ended here")
        net.freeze("wren")
        wait(70_000)
        net.thaw("wren")
        wait(30_000)
        assertEquals(1, net.signals(CampSignalType.END).count { it.from == "wren" }, "the END in flight went, none after it")
    }

    @Test
    fun `a host frozen inside the first END its End's last state sends older members posts no END after it once back T-A11-23`() = runTest {
        val net = camped(iphones = setOf("wren"))
        val host = net["wren"]
        net.relevel("kit", Messages.LYRICS_LEVEL)
        net.relevel("auk", Messages.LYRICS_LEVEL)
        host.link.slowTo["f-kit"] = 20_000
        host.link.slowTo["f-auk"] = 20_000
        launch { host.camp.end() }
        wait(10_000)
        net.freeze("wren")
        wait(70_000)
        net.thaw("wren")
        wait(30_000)
        assertEquals(1, net.signals(CampSignalType.END).count { it.from == "wren" }, "the END in flight went, none after it")
    }

    @Test
    fun `an iPhone member whose gate holds after a freeze keeps the rules its sheet picked as it is not hosting T-A11-23`() = runTest {
        val net = camped(listOf("kit"), iphones = setOf("kit"))
        val kit = net["kit"]
        net.freeze("kit")
        wait(70_000)
        repeat(5) { kit.link.syncAnswers.add(false) }
        net.thaw("kit")
        kit.camp.resumed()
        runCurrent()
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertTrue(kit.camp.changeRules(CampSettings(join = CampJoin.FREE)), "not hosting, the sheet keeps the rules picked, gate or not")
    }

    @Test
    fun `a host whose gate holds after a freeze acks no member's ask to invite and lists none T-A11-24`() = runTest {
        val net = bringing(iphones = setOf("wren"))
        val host = net["wren"]
        host.camp.changed(player = false)
        wait(1_000)
        net.freeze("wren")
        net["kit"].camp.bring(listOf("f-auk"))
        runCurrent()
        wait(50_000)
        val before = net.sent.size
        net.thaw("wren")
        wait(2_000)
        assertTrue(net.sent.drop(before).none { it.from == "wren" && (it.message as? Message.CampSignal)?.type == CampSignalType.HEARD }, "no ack while its gate held")
        assertEquals(emptyList(), host.view.brings)
    }

    @Test
    fun `a host whose gate holds after a freeze with no member taking over keeps a friend request and passes it on once its gate clears past the member's last try T-A11-24`() = runTest {
        // The member first on the list is frozen too, so none takes over, and the asking one is not first.
        val net = meeting(members = listOf("kit", "auk", "rook"), iphones = setOf("wren"))
        val auk = net["auk"]
        net["wren"].camp.changed(player = false)
        wait(1_000)
        net.freeze("wren")
        net.freeze("kit")
        assertTrue(auk.camp.addFriend("s-rook"))
        runCurrent()
        wait(50_000)
        net.thaw("wren")
        wait(2_000)
        assertTrue(net.signals(CampSignalType.MEET).none { it.from == "wren" }, "not passed on while its gate holds")
        wait(100_000)
        assertEquals(CampPhase.HOSTING, net["wren"].view.phase)
        assertEquals(listOf("rook"), net.signals(CampSignalType.MEET).filter { it.from == "wren" }.map { it.to }, "passed on once its gate cleared")
        assertEquals(emptyList(), auk.said.filterIsInstance<CampSaid.NoAnswer>(), "the request did not end unanswered")
    }

    @Test
    fun `a held host whose kept friend request loses its answer as its gate clears passes it on again and its friend sees it once T-A11-24`() = runTest {
        val net = meeting(members = listOf("kit", "auk", "rook"), iphones = setOf("wren"))
        val auk = net["auk"]
        net["wren"].camp.changed(player = false)
        wait(1_000)
        net.freeze("wren")
        net.freeze("kit")
        assertTrue(auk.camp.addFriend("s-rook"))
        runCurrent()
        wait(50_000)
        net["wren"].link.answersLost["f-rook"] = 1
        net.thaw("wren")
        wait(100_000)
        assertEquals(listOf("wren", "wren"), net.signals(CampSignalType.MEET).filter { it.to == "rook" }.map { it.from }, "passed on again once its answer was lost")
        assertEquals(1, net["rook"].view.meets.size, "seen once")
        wait(40_000)
        assertEquals(2, net.signals(CampSignalType.MEET_ASK).count { it.from == "auk" }, "passed on, so not asked again")
        assertEquals(emptyList(), auk.said.filterIsInstance<CampSaid.NoAnswer>())
    }

    @Test
    fun `a member whose kept friend request is never passed on asks its host again once past the wait and then ends unanswered T-A11-24`() = runTest {
        val net = meeting(members = listOf("kit", "auk", "rook"), iphones = setOf("wren"))
        val auk = net["auk"]
        net["wren"].camp.changed(player = false)
        wait(1_000)
        net.freeze("wren")
        net.freeze("kit")
        assertTrue(auk.camp.addFriend("s-rook"))
        runCurrent()
        wait(50_000)
        net["wren"].link.answersLost["f-rook"] = 100
        net.thaw("wren")
        wait(Camp.KEPT_WAIT_MS - 10_000)
        assertEquals(2, net.signals(CampSignalType.MEET_ASK).count { it.from == "auk" }, "not asked again within the wait")
        wait(15_000)
        assertEquals(3, net.signals(CampSignalType.MEET_ASK).count { it.from == "auk" }, "asked again once past it")
        assertEquals(emptyList(), auk.said.filterIsInstance<CampSaid.NoAnswer>())
        wait(100_000)
        assertEquals(1, auk.said.filterIsInstance<CampSaid.NoAnswer>().size, "its tries anew ran out")
    }

    @Test
    fun `a member whose friend request a held host kept asks the member that takes over which passes it on T-A11-24`() = runTest {
        val net = meeting(listOf("kit", "auk", "rook"), iphones = setOf("wren"), apart = listOf("auk", "rook"))
        val auk = net["auk"]
        net["wren"].camp.changed(player = false)
        wait(1_000)
        net.freeze("wren")
        assertTrue(auk.camp.addFriend("s-rook"))
        runCurrent()
        wait(50_000)
        net.thaw("wren")
        wait(60_000)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        assertEquals("f-kit", auk.view.hostId)
        assertEquals(listOf("kit"), net.signals(CampSignalType.MEET).filter { it.to == "rook" }.map { it.from }, "passed on once, by the member that took over")
        assertEquals(emptyList(), auk.said.filterIsInstance<CampSaid.NoAnswer>())
    }

    @Test
    fun `a member asking a new host again after a takeover has all its tries anew T-A11-24`() = runTest {
        val net = meeting(listOf("kit", "auk", "rook"), iphones = setOf("wren"), apart = listOf("auk", "rook"))
        val auk = net["auk"]
        net["wren"].camp.changed(player = false)
        wait(1_000)
        net.freeze("wren")
        assertTrue(auk.camp.addFriend("s-rook"))
        runCurrent()
        wait(50_000)
        net.thaw("wren")
        // Kit frozen as soon as Auk follows it, so the request asked of it again stays unanswered.
        repeat(3_000) { if (auk.view.hostId != "f-kit") wait(10) }
        assertEquals("f-kit", auk.view.hostId)
        net.freeze("kit")
        wait(45_000)
        assertTrue(net.signals(CampSignalType.MEET).none { it.to == "rook" }, "not passed on by the frozen Kit")
        assertEquals(emptyList(), auk.said.filterIsInstance<CampSaid.NoAnswer>(), "three tries again, not what was left")
    }

    @Test
    fun `a member whose friend request its host passed on asks no member that takes over again T-A11-24`() = runTest {
        val net = meeting(listOf("kit", "auk", "rook"), iphones = setOf("wren"), apart = listOf("auk", "rook"))
        val auk = net["auk"]
        assertTrue(auk.camp.addFriend("s-rook"))
        wait(2_000)
        assertEquals(listOf("wren"), net.signals(CampSignalType.MEET).filter { it.to == "rook" }.map { it.from })
        net.freeze("wren")
        wait(70_000)
        assertEquals("f-kit", auk.view.hostId)
        wait(5_000)
        assertTrue(net.signals(CampSignalType.MEET_ASK).none { it.from == "auk" && it.to == "kit" }, "not asked again")
        assertEquals(listOf("wren"), net.signals(CampSignalType.MEET).filter { it.to == "rook" }.map { it.from })
    }

    @Test
    fun `a member that hears the same friend request twice shows it once and keeps it declined T-A11-24`() = runTest {
        val net = meeting(iphones = setOf("wren"))
        val auk = net["auk"]
        meet(net, "auk", "kit")
        auk.camp.declineRequest("s-kit")
        meet(net, "auk", "kit")
        assertTrue(auk.view.meets.single().declined, "the same request, not a new one")
    }

    @Test
    fun `a host back from a freeze runs the gap check before a friend request it hears before its first tick T-A11-24`() = runTest {
        val net = meeting(iphones = setOf("wren"))
        val host = net["wren"]
        host.camp.changed(player = false)
        wait(1_000)
        net.freeze("wren")
        wait(50_000)
        net.thaw("wren")
        assertEquals(emptyList(), host.link.thawCalls, "no tick since the thaw")
        host.camp.received(net.friend("wren", "kit"), Message.CampSignal("ask-auk", 1, host.view.campId, CampSignalType.MEET_ASK, who = "s-auk", code = "iv-s-kit.1"))
        wait(2_000)
        assertTrue(net.signals(CampSignalType.MEET).none { it.from == "wren" }, "not passed on while its gate holds")
    }

    @Test
    fun `a host back from a freeze runs the gap check before a member's ask to invite it hears before its first tick T-A11-24`() = runTest {
        val net = bringing(iphones = setOf("wren"))
        val host = net["wren"]
        host.camp.changed(player = false)
        wait(1_000)
        net.freeze("wren")
        wait(50_000)
        net.thaw("wren")
        assertEquals(emptyList(), host.link.thawCalls, "no tick since the thaw")
        val before = net.sent.size
        host.camp.received(net.friend("wren", "kit"), Message.CampSignal("bring-auk", 1, camp(net), CampSignalType.BRING, who = "s-auk"))
        wait(2_000)
        assertTrue(net.sent.drop(before).none { it.from == "wren" && (it.message as? Message.CampSignal)?.type == CampSignalType.HEARD }, "no ack while its gate holds")
    }

    @Test
    fun `a member back from a freeze runs the gap check before its ask to invite which still goes T-A11-24`() = runTest {
        val net = bringing(iphones = setOf("kit"))
        val kit = net["kit"]
        net.freeze("kit")
        wait(50_000)
        net.thaw("kit")
        kit.camp.bring(listOf("f-auk"))
        assertEquals(listOf("drop"), kit.link.thawCalls.take(1), "the gap check before the ask")
        runCurrent()
        assertEquals("kit", net.signals(CampSignalType.BRING).single().from)
    }

    @Test
    fun `a member back from a freeze runs the gap check before its friend request which still goes T-A11-24`() = runTest {
        val net = meeting(iphones = setOf("kit"))
        val kit = net["kit"]
        net.freeze("kit")
        wait(50_000)
        net.thaw("kit")
        assertTrue(kit.camp.addFriend("s-auk"))
        assertEquals(listOf("drop"), kit.link.thawCalls.take(1), "the gap check before the request")
        runCurrent()
        assertEquals("kit", net.signals(CampSignalType.MEET_ASK).single().from)
    }

    @Test
    fun `once the clock holds steady its rounds of samples come twice as far apart each time up to every 2 minutes`() = runTest {
        // ck1: 3 samples every 30 s as long as the Camp lived, the clock steady or not.
        val kit = joined()["kit"]
        val joinedAt = currentTime
        // 16 in the first 2 s; rounds of 3, 125 ms apart, at 32 s, then 60 s, then 120 s after each.
        advanceTimeBy(32_000 - 1)
        assertEquals(16, kit.link.clockReads)
        advanceTimeBy(1_000)
        assertEquals(19, kit.link.clockReads)
        val rounds = listOf(60_000L, 120_000L, 120_000L)
        var roundAt = joinedAt + 32_000 + 375
        rounds.forEachIndexed { i, gap ->
            roundAt += gap
            advanceTimeBy(roundAt - currentTime - 1)
            assertEquals(19 + 3 * i, kit.link.clockReads, "before round ${i + 2}")
            advanceTimeBy(1_000)
            assertEquals(22 + 3 * i, kit.link.clockReads, "round ${i + 2}")
            roundAt += 375
        }
        assertEquals(SERVER + currentTime, kit.camp.serverNow())
    }

    @Test
    fun `a round that got no sample is not steady so the next comes 30 s on`() = runTest {
        // ck1 review (Grok): a round that reached no server read as a steady clock, and the rounds backed off to 2 minutes.
        val kit = joined()["kit"]
        advanceTimeBy(92_000)
        assertEquals(19, kit.link.clockReads)
        kit.link.online = false
        advanceTimeBy(1_000)
        assertEquals(22, kit.link.clockReads)
        kit.link.online = true
        advanceTimeBy(30_500)
        assertEquals(25, kit.link.clockReads)
    }

    @Test
    fun `a new Camp's clock starts empty never settled on the Camp before's samples`() = runTest {
        // ck1 review (Grok): the samples of a Camp before stayed the clock, so a join listened before a sample of its own
        // and a reading far off them was only doubted, the new Camp followed on the old offset.
        val net = joined()
        val kit = net["kit"]
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(SERVER + currentTime, kit.camp.serverNow())
        net["wren"].camp.end()
        runCurrent()
        kit.link.skewMs = 500
        net["wren"].player.now = playing
        assertTrue(net["wren"].camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        assertTrue(kit.camp.join(camp(net)))
        advanceTimeBy(200)
        runCurrent()
        assertEquals(CampPhase.JOINING, kit.view.phase, "2 samples of its own")
        advanceTimeBy(400)
        runCurrent()
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertEquals(SERVER + currentTime + 500, kit.camp.serverNow())
    }

    @Test
    fun `a network change samples the clock afresh at once as at a join and its rounds go back to every 30 s`() = runTest {
        // ck1 (ss1-spec 3): a phone moved to another network went on with its samples of the one before, every 30 s at best.
        val kit = joined()["kit"]
        advanceTimeBy(4 * 60_000)
        runCurrent()
        val reads = kit.link.clockReads
        kit.camp.networkChanged()
        advanceTimeBy(2_100)
        assertEquals(reads + 16, kit.link.clockReads, "16 at once")
        // The next round 30 s after them, not 2 minutes after the last.
        advanceTimeBy(29_800)
        assertEquals(reads + 16, kit.link.clockReads)
        advanceTimeBy(500)
        assertEquals(reads + 19, kit.link.clockReads)
        // Not live: a network change samples nothing.
        val left = Net(this, listOf("rook"))["rook"]
        left.camp.networkChanged()
        advanceTimeBy(5_000)
        assertEquals(0, left.link.clockReads)
    }

    @Test
    fun `network changes over and over sample the clock at most 100 times in 10 minutes under the server's 120 a socket`() = runTest {
        // ck1: the server answers at most 120 clock frames a socket in 10 minutes (huddle-server API.md, Socket limits).
        val net = joined()
        val kit = net["kit"]
        repeat(120) {
            kit.camp.networkChanged()
            advanceTimeBy(5_000)
        }
        assertTrue(kit.link.clockReads in 98..100, "${kit.link.clockReads} samples")
        // The room fills on the clock since boot, as the server's window runs: after 10 minutes asleep it is full again.
        val reads = kit.link.clockReads
        net.asleepMs = 600_000
        kit.camp.networkChanged()
        advanceTimeBy(2_100)
        assertEquals(reads + 16, kit.link.clockReads)
    }

    @Test
    fun `a sample far off the clock takes a few more at once and 3 that agree move it`() = runTest {
        // ck1: a reading doubted ([CampClock.doubted]) waited for the next round, 30 s or more, to be dropped or taken.
        val kit = joined()["kit"]
        advanceTimeBy(5_000)
        runCurrent()
        val reads = kit.link.clockReads
        kit.link.skewMs = 500
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(reads + 6, kit.link.clockReads, "the round's 3, and 3 more at once from its first, doubted")
        assertEquals(SERVER + currentTime + 500, kit.camp.serverNow())
    }

    @Test
    fun `a member on a slow link listens once 3 clock samples are here not on the first`() = runTest {
        // Audit issue 10: KJB 4.2 followed on its first sample; a better one 250 ms later moved the Camp, a seek right after joining.
        val net = Net(this, listOf("wren", "kit"))
        net["wren"].player.now = playing
        net["wren"].camp.start(listOf("f-kit"), CampSettings())
        runCurrent()
        val kit = net["kit"]
        kit.link.rttMs = 900
        assertTrue(kit.camp.join(camp(net)))
        advanceTimeBy(200)
        runCurrent()
        assertNotNull(kit.view.state)
        assertEquals(CampPhase.JOINING, kit.view.phase, "one sample of 900 ms")
        advanceTimeBy(400)
        runCurrent()
        assertEquals(CampPhase.LISTENING, kit.view.phase)
    }

    @Test
    fun `a host whose player waits for its song's data sends the timeline meanwhile never its stalled place and looks each second`() = runTest {
        // Audit issue 7: KJB 4.2 stamped the stalled place every 15 s, and every member jumped back by the stall. Grok review:
        // sending nothing instead let a long stall hand the Camp over (60 s) or end it (3 min) on the members.
        val net = camped(listOf("kit"))
        val wren = net["wren"]
        wren.player.now = playing
        wren.camp.changed()
        advanceTimeBy(1_000)
        runCurrent()
        val timeline = net.states("kit").last()
        wren.player.buffering = true
        val reads = wren.player.reads
        advanceTimeBy(Camp.HEARTBEAT_MS * 5)
        runCurrent()
        val during = net.states("kit").last()
        assertTrue(during.seq > timeline.seq + 3, "heartbeats go on")
        assertEquals(campPlace(timeline, SERVER + currentTime), campPlace(during, SERVER + currentTime), "the timeline, not the stalled place")
        assertTrue(wren.player.reads - reads <= 100, "it looks again each second, never in a spin: ${wren.player.reads - reads} reads")
        assertEquals(CampPhase.LISTENING, net["kit"].view.phase)
        assertFalse(net["kit"].view.waiting)
    }

    @Test
    fun `under Everyone controls a member's Next shows at once keeping the real seq and the host's state takes over`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        val seq = kit.view.state!!.seq
        kit.camp.control(CampAction.NEXT)
        // Before the host heard it: the bell, from its start, and the host's seq, so its next state is taken.
        assertEquals(CampPlace(0, bell, "h-bell", 0, SERVER + currentTime), campPlace(kit.view.state!!, kit.camp.serverNow()!!))
        assertEquals(seq, kit.view.state!!.seq)
        runCurrent()
        assertEquals("h-bell", net["wren"].view.state!!.hash)
        advanceTimeBy(Camp.COALESCE_MS + 50)
        runCurrent()
        assertEquals(net.states("kit").last().copy(moved = null), kit.view.state)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals("h-bell", campPlace(kit.view.state!!, kit.camp.serverNow()!!)!!.hash, "no roll back")
    }

    @Test
    fun `a member's Next shows at once while its player follows the host's real timeline never the guess till the host's start ss1`() = runTest {
        // The tapper waits for the start like everyone else: no song of its own guess is heard, only seen.
        val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        val real = kit.view.state
        kit.camp.control(CampAction.NEXT)
        assertEquals("h-bell", kit.view.state!!.hash)
        assertEquals(real, kit.view.timeline)
        runCurrent()
        net["wren"].player.now = CampNow(bell, "h-bell", 0, playing = true, listOf(CampSong(ferry, "h-ferry")), move = 1)
        advanceTimeBy(Camp.COALESCE_MS + 50)
        runCurrent()
        val answer = net.states("kit").last()
        assertEquals(answer.copy(moved = null), kit.view.timeline)
        assertEquals(answer.copy(moved = null), kit.view.state)
        assertTrue(answer.startMs!! > kit.camp.serverNow()!!, "its start ahead")
    }

    @Test
    fun `a move starts as far ahead as the listening member slowest to get and play it says and a coalescing's margin the host's own time at least at most 1_5 s and a quiet member's word drops out ss1 in2-2`() = runTest {
        val net = camped(v43 = setOf("wren", "kit", "auk"))
        val host = net["wren"]
        // The host's states take 300 ms to reach each member; each one's player, till it measures, takes 2 x 120 ms from a
        // move to its sound.
        host.link.slowMs = 300
        var moves = 0L
        // How far ahead of a tap the move starts, past its state's coalescing.
        suspend fun lead(): Long = host.camp.serverNow()!!.let { tap -> host.camp.startOf(++moves)!! - tap - Camp.COALESCE_MS }
        wait(31_000)
        assertEquals(300L + 240, net.heres("kit").last().leadMs)
        // in2's simulation (in2-2): a member's word is its states' smoothed time to come, and one a little slower than that
        // came after the start; a coalescing's time more leaves room for it.
        assertEquals(300L + 240 + Camp.COALESCE_MS, lead())
        // Auk's player takes 900 ms: its next HERE says so, and the next move waits for it; past 1.5 s it waits no more.
        net["auk"].camp.prepares(900, 240)
        wait(31_000)
        assertEquals(300L + 900 + Camp.COALESCE_MS, lead())
        net["auk"].camp.prepares(2_000, 240)
        wait(31_000)
        assertEquals(1_500L, lead())
        // Auk goes quiet just after a HERE (its phone out of reach): its word stands for 2 HEREs' time (30 s each), then a
        // guess stands in for it (2 x the clock's round trip and the host's own time), and once it is away (3 HEREs'
        // time), it counts for nothing. The host's own time from a move to its sound is the least.
        val told = net.heres("auk").size
        while (net.heres("auk").size == told) wait(1_000)
        net["auk"].link.online = false
        host.camp.prepares(700, 240)
        wait(50_000)
        assertEquals(1_500L, lead())
        wait(20_000)
        assertEquals(2 * 40L + 700 + Camp.COALESCE_MS, lead())
        wait(25_000)
        assertEquals(700L, lead())
    }

    @Test
    fun `a host's seek starts as far ahead as its members take to seek in the song a Next as they take to load one and a 4_4_0 member's load time stands for both sync441`() = runTest {
        val net = camped(v43 = setOf("wren", "kit", "auk"))
        val host = net["wren"]
        host.link.slowMs = 300
        // Auk's player takes 400 ms to load a song and 120 ms to seek in one, then 120 ms to start.
        net["auk"].camp.prepares(400 + 120, 120 + 120)
        wait(31_000)
        assertEquals(300L + 240, net.heres("auk").last().seekLeadMs)
        // How far ahead of a tap its move starts: its state goes at once, with no coalescing in its start (sync441).
        suspend fun lead(tap: suspend () -> Unit): Long {
            val at = host.camp.serverNow()!!
            tap()
            advanceTimeBy(1_000)
            runCurrent()
            return net.states("kit").last().startMs!! - at
        }
        assertEquals(300L + 240 + Camp.COALESCE_MS, lead { host.camp.control(CampAction.SEEK, 100_000) })
        wait(3_000)
        assertEquals(300L + 520 + Camp.COALESCE_MS, lead { host.camp.control(CampAction.NEXT) })
        net["auk"].link.noSeekLead = true
        wait(31_000)
        assertEquals(300L + 520 + Camp.COALESCE_MS, lead { host.camp.control(CampAction.SEEK, 50_000) }, "a 4.4.0 member waited for by its load time")
    }

    @Test
    fun `a host's tap goes to its members at once its start its lead from the tap with no coalescing in it sync441`() = runTest {
        val net = camped(v43 = setOf("wren", "kit", "auk"))
        val host = net["wren"]
        wait(31_000)
        val lead = listOf("kit", "auk").maxOf { net.heres(it).last().leadMs!! } + Camp.COALESCE_MS
        val before = net.states("kit").size
        val at = host.camp.serverNow()!!
        host.camp.control(CampAction.NEXT)
        runCurrent()
        assertEquals(before + 1, net.states("kit").size, "at once")
        val next = net.states("kit").last()
        assertEquals("h-bell", next.hash)
        assertEquals(at, next.serverMs)
        assertEquals(lead, next.startMs!! - at)
    }

    @Test
    fun `a member's states' time to come counts only those that name no start and come within 1_5 s and a move that came after its start is told to the host at once ss1`() = runTest {
        val net = camped(v43 = setOf("wren", "kit", "auk"))
        val host = net["wren"]
        host.link.slowMs = 300
        wait(31_000)
        assertEquals(300L + 240, net.heres("kit").last().leadMs)
        // Opus review (ss1): a state that took 2 s (a mailbox let go after a doze) pinned the lead at its most for minutes.
        host.link.slowMs = 2_000
        host.camp.changed(player = false)
        wait(Camp.COALESCE_MS + 2_000)
        host.link.slowMs = 300
        wait(31_000)
        assertEquals(300L + 240, net.heres("kit").last().leadMs)
        // A move that took a second to come, past its start: Kit's HERE goes at once, its lead raised to it.
        host.link.slowMs = 1_000
        val told = net.heres("kit").size
        host.camp.control(CampAction.NEXT)
        advanceTimeBy(Camp.COALESCE_MS + 1_000)
        runCurrent()
        assertTrue(net.states("kit").last().startMs!! < net["kit"].camp.serverNow()!!)
        assertEquals(told + 1, net.heres("kit").size)
        assertEquals(1_000L + 240, net.heres("kit").last().leadMs)
        assertEquals(1_000L + 240 + Camp.COALESCE_MS, host.camp.serverNow()!!.let { tap -> host.camp.startOf(2)!! - tap - Camp.COALESCE_MS }, "the next move waits for it")
    }

    @Test
    fun `a member whose posts hang holds no one else back the host's next changes reach the others at once and that member the newest after fx1 council round 3`() = runTest {
        // Council round 3: the host's state waited for every member's post, so one member's answer taking 15 s (a socket's
        // time out) held every later change back for everyone.
        val net = camped()
        val host = net["wren"]
        host.link.slowTo["f-auk"] = 15_000
        host.camp.control(CampAction.NEXT)
        advanceTimeBy(Camp.COALESCE_MS + 10)
        runCurrent()
        assertEquals("h-bell", net["kit"].view.state!!.hash)
        host.camp.control(CampAction.NEXT)
        advanceTimeBy(Camp.COALESCE_MS + 10)
        runCurrent()
        assertEquals("h-ferry", net["kit"].view.state!!.hash, "the second change too")
        host.camp.control(CampAction.SEEK, 100_000)
        advanceTimeBy(Camp.COALESCE_MS + 10)
        runCurrent()
        assertTrue(net["kit"].view.state!!.positionMs >= 100_000)
        // Auk's first post comes back 15 s on; then only the newest goes to it, in order, none in between.
        val before = net.states("auk").size
        advanceTimeBy(31_000)
        runCurrent()
        val (first, newest) = net.states("auk").drop(before).take(2)
        assertEquals(listOf("h-bell", "h-ferry"), listOf(first.hash, newest.hash))
        assertTrue(newest.positionMs >= 100_000, "the seek's, none in between")
        assertTrue(net.states("auk").map { it.seq }.zipWithNext().all { (a, b) -> a < b })
    }

    @Test
    fun `a state the host sent again after no answer is no time to come its wait for the resend not the network's fx1 council round 3`() = runTest {
        // Council round 3: a state sent again half a second on counted that half second as its time to come.
        val net = camped(v43 = setOf("wren", "kit", "auk"))
        val host = net["wren"]
        host.link.slowMs = 300
        wait(31_000)
        assertEquals(300L + 240, net.heres("kit").last().leadMs)
        host.link.failStates["f-kit"] = 1
        host.camp.changed(player = false)
        wait(Camp.COALESCE_MS + 300 + 500 + 300)
        assertEquals(1, net.states("kit").count { it.seq == host.link.failed.single().second.seq }, "sent again, it came")
        val told = net.heres("kit").size
        while (net.heres("kit").size == told) wait(1_000)
        assertEquals(300L + 240, net.heres("kit").last().leadMs)
    }

    @Test
    fun `a host's own clock stepping on is a wait for one state only and the states after it are times to come again fx1 Grok review`() = runTest {
        // Grok review: a host's clock stepped by a time sync (or a new host's clock) read as a wait on every state after it.
        val net = camped(v43 = setOf("wren", "kit", "auk"))
        val host = net["wren"]
        host.link.slowMs = 300
        wait(31_000)
        host.link.wallMs = 2_000
        host.camp.changed(player = false)
        wait(Camp.COALESCE_MS + 300)
        host.link.slowMs = 900
        host.camp.changed(player = false)
        wait(Camp.COALESCE_MS + 900)
        host.link.slowMs = 300
        val told = net.heres("kit").size
        while (net.heres("kit").size == told) wait(1_000)
        assertEquals(900L + 240, net.heres("kit").last().leadMs)
    }

    @Test
    fun `a member's first state sent again after no answer is no time to come either fx1 Grok review`() = runTest {
        // Grok review: with no state before it, a join's first state that came half a second late counted that half second.
        val net = camped(v43 = setOf("wren", "kit", "auk")) { it["wren"].link.failStates["f-kit"] = 1 }
        assertEquals(1, net["wren"].link.failed.count { it.first == "f-kit" }, "sent again")
        // Its lead is its clock's round trip twice and its own time to its sound, no delivery yet (fx6-F4): never the half
        // second the state waited counted as its time to come.
        assertTrue(net.heres("kit").first().leadMs!! < 500 + 240, "${net.heres("kit").first().leadMs}")
    }

    /**
     * Wren's post of its Camp's state to Kit hangs 3 s (its answer null when [gone]: Kit's key read no more); meanwhile Kit
     * leaves, Wren ends that Camp and starts another for Kit, who joins it. The two Camps' ids.
     */
    private suspend fun TestScope.newCampWhilePosting(gone: Boolean): Pair<Net, Pair<String, String>> {
        val net = camped()
        val host = net["wren"]
        val first = camp(net)
        host.link.slowTo["f-kit"] = 3_000
        if (gone) host.link.nullAnswers["f-kit"] = 1
        host.camp.changed(player = false)
        wait(Camp.COALESCE_MS + 10)
        host.link.slowTo.clear()
        net["kit"].camp.leave()
        wait(200)
        host.camp.end()
        wait(200)
        assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
        wait(200)
        val second = camp(net)
        assertTrue(net["kit"].camp.join(second))
        wait(5_000)
        return net to (first to second)
    }

    @Test
    fun `a state of the Camp before still on its way to a member never lands after the new Camp's own council round 4 GPT P2`() = runTest {
        // Council round 4 (GPT P2): the server keeps a mailbox's newest Camp state whatever its Camp, and a new Camp's posts
        // did not wait for one of the Camp before still on its way.
        val (net, ids) = newCampWhilePosting(gone = false)
        val (first, second) = ids
        val states = net.states("kit")
        val from = states.indexOfFirst { it.campId == second }
        assertTrue(from >= 0, "kit has the new Camp's state")
        assertEquals(emptyList<Long>(), states.drop(from).filter { it.campId == first }.map { it.seq }, "none of the Camp before after it")
    }

    @Test
    fun `the answer to a post of the Camp before never takes a member out of the new Camp council round 4 GPT P2`() = runTest {
        val (net, _) = newCampWhilePosting(gone = true)
        assertEquals(CampPhase.LISTENING, net["kit"].view.phase)
        assertTrue(net["wren"].view.state!!.members.any { it.name == "kit" }, "kit is in the new Camp: ${net["wren"].view.state!!.members}")
    }

    @Test
    fun `two states in a row sent again after no answer are no clock step their wait no time to come council round 4 P3`() = runTest {
        // Council round 4 (P3): the second of two states sent again read as the host's clock stepped, and its wait for the
        // resend counted as its time to come.
        val net = camped(v43 = setOf("wren", "kit", "auk"))
        val host = net["wren"]
        host.link.slowMs = 300
        wait(31_000)
        assertEquals(300L + 240, net.heres("kit").last().leadMs)
        repeat(2) {
            host.link.failStates["f-kit"] = 1
            host.camp.changed(player = false)
            wait(Camp.COALESCE_MS + 300 + 500 + 300 + 100)
        }
        assertEquals(2, host.link.failed.count { it.first == "f-kit" }, "both sent again")
        val told = net.heres("kit").size
        while (net.heres("kit").size == told) wait(1_000)
        assertEquals(300L + 240, net.heres("kit").last().leadMs)
    }

    @Test
    fun `a member's lead is the slowest time to come of its states over its last HERE period its last 5 at least and its own time to play ruling 12`() = runTest {
        // fx1's sim data (in2-2): on a jittery link one state can come 400 ms slower than a smoothed lead says, after it.
        val net = camped(v43 = setOf("wren", "kit", "auk"))
        val host = net["wren"]
        host.link.slowMs = 300
        wait(31_000)
        assertEquals(300L + 240, net.heres("kit").last().leadMs)
        // One state takes 900 ms, the ones after it 300 again: the next HERE says 900.
        host.link.slowMs = 900
        host.camp.changed(player = false)
        wait(Camp.COALESCE_MS + 900)
        host.link.slowMs = 300
        val told = net.heres("kit").size
        while (net.heres("kit").size == told) wait(1_000)
        assertEquals(900L + 240, net.heres("kit").last().leadMs)
        // A HERE on, one of its last 5, it still counts; past its period and with 5 states after it (a heartbeat each 15 s),
        // it counts no more.
        while (net.heres("kit").size < told + 2) wait(1_000)
        assertEquals(900L + 240, net.heres("kit").last().leadMs)
        while (net.heres("kit").size < told + 4) wait(1_000)
        assertEquals(300L + 240, net.heres("kit").last().leadMs)
    }

    @Test
    fun `a move that comes before its start but with less time left than the member's own to play it is late too and told to the host at once in2-2`() = runTest {
        // in2's simulation (in2-2): a Next came 111 ms before its start, too late for the member's player, and only a move
        // past its start was told, so the host's next move was as short.
        val net = camped(v43 = setOf("wren", "kit", "auk"))
        val host = net["wren"]
        host.link.slowMs = 300
        wait(31_000)
        assertEquals(300L + 240, net.heres("kit").last().leadMs)
        // The move starts 540 + 150 ms after its send, at once (sync441), and takes 600 ms: it comes 90 ms before its start,
        // under Kit's 240.
        host.link.slowMs = 600
        val told = net.heres("kit").size
        host.camp.control(CampAction.NEXT)
        advanceTimeBy(10)
        runCurrent()
        // Grok review: another state naming the same start, on its way slower still, tells nothing more of that start.
        host.link.slowMs = 700
        host.camp.changed(player = false)
        advanceTimeBy(590)
        runCurrent()
        val left = net.states("kit").first { it.startMs != null }.startMs!! - net["kit"].camp.serverNow()!!
        assertTrue(left in 1 until 240, "it came before its start, under 240 ms: $left")
        assertEquals(told + 1, net.heres("kit").size)
        assertEquals(600L + 240, net.heres("kit").last().leadMs)
        advanceTimeBy(Camp.COALESCE_MS + 700)
        runCurrent()
        assertEquals(2, net.states("kit").count { it.startMs == net.states("kit").last { s -> s.startMs != null }.startMs })
        assertEquals(told + 1, net.heres("kit").size)
        assertEquals(600L + 240 + Camp.COALESCE_MS, host.camp.serverNow()!!.let { tap -> host.camp.startOf(2)!! - tap - Camp.COALESCE_MS }, "the next move waits for it")
        // One with that time left and more comes in time: nothing told.
        host.link.slowMs = 600
        host.camp.control(CampAction.NEXT)
        advanceTimeBy(Camp.COALESCE_MS + 600)
        runCurrent()
        assertEquals(told + 1, net.heres("kit").size)
    }

    @Test
    fun `a handed-over host's Next seek and tap on a queued song each start ahead of their send and an addition starts nothing ss1`() = runTest {
        val net = camped(listOf("kit", "auk"), settings = CampSettings(CampControl.EVERYONE))
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        val kit = net["kit"]
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        // Each one stamped as it is made and sent at once (sync441), its start ahead of its send (Fable review: it was sent
        // after its start); an addition goes within a coalescing.
        suspend fun sent(move: suspend () -> Unit): Pair<Long, Message.CampState> {
            val at = kit.camp.serverNow()!!
            move()
            advanceTimeBy(Camp.COALESCE_MS)
            runCurrent()
            return at to net.states("auk").last()
        }
        val (seekAt, seek) = sent { kit.camp.control(CampAction.SEEK, 100_000) }
        assertEquals(100_000L, seek.positionMs)
        assertEquals(seekAt, seek.serverMs)
        val (nextAt, next) = sent { kit.camp.control(CampAction.NEXT) }
        assertEquals("h-bell", next.hash)
        assertEquals(nextAt, next.serverMs)
        wait(3_000)
        val (pickAt, pick) = sent { assertTrue(kit.camp.pick("h-ferry", 0)) }
        assertEquals("h-ferry", pick.hash)
        assertEquals(pickAt, pick.serverMs)
        // Each its lead ahead of its send: a member not heard yet waited for, this phone's own time to play a move at least
        // (2 x 120 ms till timed).
        for (state in listOf(seek, next, pick)) assertTrue(state.startMs!! - state.serverMs >= 2 * 120, "${state.startMs - state.serverMs} ms ahead")
        // A song added after it: the ferry plays on, no start.
        wait(3_000)
        kit.player.songs = mapOf("/storage/emulated/0/Music/Tin Roof.mp3" to CampSong(ferry.copy(title = "Tin Roof"), "h-tin"))
        val (addAt, added) = sent { assertTrue(kit.camp.add(listOf(SongRef("/storage/emulated/0/Music/Tin Roof.mp3")))) }
        assertEquals("h-tin", added.next.first().hash)
        assertNull(added.startMs)
        assertEquals(addAt + Camp.COALESCE_MS, added.serverMs)
    }

    @Test
    fun `on a slow connection a state the host sent before a member's Next got there is not its answer and the guess holds`() = runTest {
        // cs1 item 6: on a slow uplink a state the host sent a second after the tap, before it heard the Next, counted as
        // its answer: the old song came back for a moment, then the Next.
        val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE), rttMs = 600)
        val kit = net["kit"]
        val wren = net["wren"]
        kit.link.slowMs = 1_300
        launch { kit.camp.control(CampAction.NEXT) }
        runCurrent()
        assertEquals("h-bell", kit.view.state!!.hash)
        advanceTimeBy(950)
        runCurrent()
        wren.camp.changed(player = false)
        advanceTimeBy(Camp.COALESCE_MS + 50)
        runCurrent()
        assertEquals("h-lantern", net.states("kit").last().hash, "the host's state 1.15 s on, before the Next got there")
        assertEquals("h-bell", kit.view.state!!.hash, "the guess holds")
        advanceTimeBy(300)
        runCurrent()
        assertEquals("h-bell", wren.view.state!!.hash)
        advanceTimeBy(Camp.COALESCE_MS + 50)
        runCurrent()
        assertEquals(net.states("kit").last().copy(moved = null), kit.view.state)
    }

    @Test
    fun `a member's Previous shows the song's start at once past its first 3 s and nothing shows for one not let control`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        kit.camp.control(CampAction.PREVIOUS)
        assertEquals(0L, campPlace(kit.view.state!!, kit.camp.serverNow()!!)!!.positionMs)
        val only = camped(members = listOf("kit"))
        val shown = only["kit"].view.state
        only["kit"].camp.control(CampAction.NEXT)
        assertEquals(shown, only["kit"].view.state)
        // The host's own Next moves its Camp at once, before its state goes.
        only["wren"].camp.control(CampAction.NEXT)
        assertEquals("h-bell", only["wren"].view.state!!.hash)
    }

    @Test
    fun `a member's control whose post is not answered rolls back at once`() = runTest {
        // Grok review: only a friend gone rolled back; a server that did not answer kept the guess 2.5 s.
        val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        val before = kit.view.state
        kit.link.online = false
        kit.camp.control(CampAction.NEXT)
        assertEquals(before, kit.view.state)
    }

    @Test
    fun `a small seek shown at once stays shown through an older state still on its way`() = runTest {
        // Grok review: a state sent before the tap, its place within 2 s of a 1.5 s seek, was taken as the host's answer.
        val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        val older = net.states("kit").last()
        val at = campPlace(kit.view.state!!, kit.camp.serverNow()!!)!!.positionMs
        net["wren"].link.online = false
        kit.camp.control(CampAction.SEEK, at + 1_500)
        kit.camp.received(friendOf("wren"), older.copy(id = "late", seq = older.seq + 1))
        assertEquals(at + 1_500, campPlace(kit.view.state!!, kit.camp.serverNow()!!)!!.positionMs)
    }

    @Test
    fun `a member's Previous it cannot show undoes a Next it showed and is sent all the same`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        val before = kit.view.state
        net["wren"].link.online = false
        kit.camp.control(CampAction.NEXT)
        kit.camp.control(CampAction.PREVIOUS)
        assertEquals(before, kit.view.state)
        assertEquals(2, net.signals(CampSignalType.CONTROL, to = "wren").size)
    }

    // A member reads a Timeline host's answers (4.4, tl2a, design-v11 17.3, 18.3, 18.10, 18.22 item 2)

    /** Kit's last state from Wren as a Timeline host sends it, past Wren's own heartbeats: entry ids, a start number, a rev, and Kit's last answer [k]. */
    private fun Net.timelined(n: Int, k: Timeline.Answer? = null): Message.CampState {
        val last = states("kit").last()
        return last.copy(id = "tl-$n", seq = last.seq + 100L * n, rev = n.toLong(), c = 1, cn = 1, k = k, next = last.next.mapIndexed { i, song -> song.copy(id = i + 2L) })
    }

    @Test
    fun `a member's Next a Timeline host holds stands at the song's start past every wait and the state takes over once it applies tl2a`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        net["wren"].link.online = false
        kit.camp.received(friendOf("wren"), net.timelined(1))
        kit.camp.control(CampAction.NEXT)
        runCurrent()
        assertEquals("h-bell", kit.view.state!!.hash)
        advanceTimeBy(1_500)
        kit.camp.received(friendOf("wren"), net.timelined(2, Timeline.Answer(net.lastTap("kit").t!!, Timeline.Outcome.HELD)))
        advanceTimeBy(Camp.HASH_STUCK_MS)
        runCurrent()
        val place = campPlace(kit.view.state!!, kit.camp.serverNow()!!)!!
        assertEquals("h-bell", place.hash, "the guess holds")
        assertEquals(0L, place.positionMs, "standing at its start, as a held move stands silent")
        val applied = net.timelined(3, Timeline.Answer(net.lastTap("kit").t!!, Timeline.Outcome.APPLIED)).copy(song = bell, hash = "h-bell", positionMs = 0, c = 2, cn = 2)
        kit.camp.received(friendOf("wren"), applied)
        assertEquals(applied, kit.view.state)
        assertNull(kit.view.real)
    }

    @Test
    fun `a member's Next a Timeline host answers with a no-op or a drop snaps back at once tl2a`() = runTest {
        for (outcome in listOf(Timeline.Outcome.NOT_ALLOWED, Timeline.Outcome.GONE, Timeline.Outcome.CHAIN)) {
            val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
            val kit = net["kit"]
            net["wren"].link.online = false
            kit.camp.received(friendOf("wren"), net.timelined(1))
            kit.camp.control(CampAction.NEXT)
            runCurrent()
            val answer = net.timelined(2, Timeline.Answer(net.lastTap("kit").t!!, outcome))
            kit.camp.received(friendOf("wren"), answer)
            assertEquals(answer, kit.view.state, "$outcome")
            assertNull(kit.view.real)
        }
    }

    @Test
    fun `a member's tap a Timeline host folds STALE is answered once its heartbeat after it adding nothing 18_26 item 3 tl3`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        val answers = mutableListOf<Timeline.Answer?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { kit.camp.view.map { it.answer }.distinctUntilChanged().collect { answers += it } }
        net["wren"].link.online = false
        kit.camp.received(friendOf("wren"), net.timelined(1))
        kit.camp.control(CampAction.NEXT)
        runCurrent()
        val stale = Timeline.Answer(net.lastTap("kit").t!!, Timeline.Outcome.STALE)
        kit.camp.received(friendOf("wren"), net.timelined(2, stale))
        kit.camp.received(friendOf("wren"), net.timelined(3, stale))
        assertEquals(stale, kit.view.answer)
        // Never cleared and given again: one change, to it.
        assertEquals(listOf(null, stale), answers)
    }

    @Test
    fun `a member's tap someone else's made that was already there or a hand-over cut off says nothing tl3`() = runTest {
        for (outcome in listOf(Timeline.Outcome.HAND_OVER, Timeline.Outcome.DUPLICATE, Timeline.Outcome.ALREADY_THERE, Timeline.Outcome.APPLIED, Timeline.Outcome.HELD)) {
            val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
            val kit = net["kit"]
            net["wren"].link.online = false
            kit.camp.received(friendOf("wren"), net.timelined(1))
            kit.camp.control(CampAction.NEXT)
            runCurrent()
            kit.camp.received(friendOf("wren"), net.timelined(2, Timeline.Answer(net.lastTap("kit").t!!, outcome)))
            assertNull(kit.view.answer, "$outcome")
        }
        // An answer to a tap before a new host's first state, which ended it (18.3): none.
        val net = camped(members = listOf("kit", "auk"), settings = CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        net["wren"].link.online = false
        kit.camp.received(friendOf("wren"), net.timelined(1))
        kit.camp.control(CampAction.NEXT)
        runCurrent()
        val t = net.lastTap("kit").t!!
        kit.camp.received(friendOf("auk"), net.timelined(2).copy(id = "auk-1"))
        kit.camp.received(friendOf("auk"), net.timelined(3, Timeline.Answer(t, Timeline.Outcome.GONE)).copy(id = "auk-2"))
        assertNull(kit.view.answer)
    }

    @Test
    fun `with no answer yet from a Timeline host a member's guess runs on through its states and goes only after the longest hold tl2a`() = runTest {
        // 17.3: no state sent GUESS_ANSWER_MS later drops it any more; a missing outcome is given up after HASH_STUCK_MS + GUESS_MS.
        val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        net["wren"].link.online = false
        kit.camp.received(friendOf("wren"), net.timelined(1))
        kit.camp.control(CampAction.NEXT)
        runCurrent()
        advanceTimeBy(1_500)
        // An answer to an earlier tap of Kit's, none to this one.
        val later = net.timelined(2, Timeline.Answer(1, Timeline.Outcome.APPLIED))
        kit.camp.received(friendOf("wren"), later)
        advanceTimeBy(Camp.HASH_STUCK_MS + Camp.GUESS_MS - 1_600)
        runCurrent()
        val place = campPlace(kit.view.state!!, kit.camp.serverNow()!!)!!
        assertEquals("h-bell", place.hash)
        assertTrue(place.positionMs > Camp.HASH_STUCK_MS, "running on: ${place.positionMs}")
        advanceTimeBy(200)
        runCurrent()
        assertEquals(later, kit.view.state, "given up")
    }

    @Test
    fun `a new host's first state ends a member's guess at once never after a wait 18_3 tl2a`() = runTest {
        val net = camped(members = listOf("kit", "auk"), settings = CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        net["wren"].link.online = false
        val last = net.states("kit").last()
        kit.camp.control(CampAction.NEXT)
        runCurrent()
        assertEquals("h-bell", kit.view.state!!.hash)
        // Auk's first state as the new host, its place from before the Next: no answer to it can come from Auk.
        val handed = last.copy(id = "auk-1", seq = last.seq + 10)
        kit.camp.received(friendOf("auk"), handed)
        assertEquals(handed, kit.view.state)
        assertNull(kit.view.real)
    }

    @Test
    fun `an ended state drops a member's guess and nothing rolls back after it tl2a`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        net["wren"].link.online = false
        kit.camp.received(friendOf("wren"), net.timelined(1))
        kit.camp.control(CampAction.NEXT)
        runCurrent()
        val ended = net.timelined(2, Timeline.Answer(net.lastTap("kit").t!!, Timeline.Outcome.HELD)).copy(ended = true)
        kit.camp.received(friendOf("wren"), ended)
        advanceTimeBy(Camp.HASH_STUCK_MS + Camp.GUESS_MS)
        runCurrent()
        assertEquals(CampPhase.ENDED, kit.view.phase)
        assertEquals(ended, kit.view.state)
        assertNull(kit.view.real)
    }

    @Test
    fun `a state run forward names the entry and the start it walked into one start a walk 17_1 tl2a`() {
        val state = Message.CampState(
            "m1", 1, "Y2FtcC1vbmUtMTIzNDU2Nw", seq = 3, serverMs = 0, positionMs = 0, playing = true, song = lantern, hash = "h-lantern",
            next = listOf(CampSong(bell, "h-bell", id = 8), CampSong(ferry, "h-ferry", id = 9)), c = 7, cn = 4,
        )
        val walked = state.rebased(lantern.durationMs + bell.durationMs + 1_000)
        assertEquals(listOf(9L, 6L), listOf(walked.c, walked.cn))
        assertEquals(listOf(7L, 4L), state.rebased(1_000).let { listOf(it.c, it.cn) })
        // A founding host's state has none, run forward or not.
        assertEquals(listOf(null, null), state.copy(c = null, cn = null, next = state.next.map { it.copy(id = null) }).rebased(lantern.durationMs + 1_000).let { listOf(it.c, it.cn) })
    }

    /** Kit's CONTROLs and PICKs to Wren, in the order they got there. */
    private fun Net.taps(): List<Message.CampSignal> = sent.filter { it.from == "kit" && it.to == "wren" }.mapNotNull { (it.message as? Message.CampSignal)?.takeIf { signal -> signal.type == CampSignalType.CONTROL || signal.type == CampSignalType.PICK } }

    @Test
    fun `a member's Next carries its tap the tap before it still unanswered the face it showed and the state it saw tl2a`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        net["wren"].link.online = false
        val state = net.timelined(1)
        kit.camp.received(friendOf("wren"), state)
        val at = campPlace(state, kit.camp.serverNow()!!)!!.positionMs
        kit.camp.control(CampAction.NEXT)
        runCurrent()
        val first = net.taps().single()
        assertTrue(first.t!! >= 1)
        assertNull(first.a, "none unanswered before it")
        assertEquals(Timeline.Start(1, 1), first.face, "the song it showed, in the start the state named")
        assertEquals(state.seq, first.seq, "the state it saw")
        assertEquals(at, first.positionMs, "where its face was")
        // Its second, on the guess (the bell, entry 2): chained on the first, at the guess's place.
        advanceTimeBy(400)
        kit.camp.control(CampAction.NEXT)
        runCurrent()
        val second = net.taps().last()
        assertTrue(second.t!! > first.t)
        assertEquals(first.t, second.a)
        assertEquals(2L, second.face!!.entryId)
        assertEquals(400L, second.positionMs)
        assertEquals(state.seq, second.seq, "the state it saw, never its guess's")
        // Answered, the tap before it is none again; the counter never starts over, a step out and back in too.
        kit.camp.received(friendOf("wren"), net.timelined(2, Timeline.Answer(second.t, Timeline.Outcome.APPLIED)))
        kit.camp.stepOut(StepOut.PAUSED)
        kit.camp.rejoin()
        runCurrent()
        kit.camp.control(CampAction.SEEK, 30_000)
        runCurrent()
        val seek = net.taps().last()
        assertTrue(seek.t!! > second.t)
        assertNull(seek.a)
        assertEquals(30_000L, seek.positionMs, "the dragged song's place")
    }

    @Test
    fun `a member's pick carries its tap and the picked song's entry with its hash and copy as before tl2a`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        net["wren"].link.online = false
        kit.camp.received(friendOf("wren"), net.timelined(1))
        assertTrue(kit.camp.pick("h-ferry", 0))
        runCurrent()
        val pick = net.taps().single()
        assertEquals(listOf("h-ferry", 0, 3L), listOf(pick.hash, pick.nth, pick.entry))
        assertTrue(pick.t!! >= 1)
    }

    @Test
    fun `a member's taps get to its host in their order a slow post first 18_2 tl2a`() = runTest {
        val net = camped(members = listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
        val kit = net["kit"]
        net["wren"].link.online = false
        kit.camp.received(friendOf("wren"), net.timelined(1))
        kit.link.slowMs = 1_000
        launch { kit.camp.control(CampAction.NEXT) }
        runCurrent()
        kit.link.slowMs = 0
        launch { kit.camp.control(CampAction.NEXT) }
        advanceTimeBy(1_500)
        runCurrent()
        val taps = net.taps()
        assertEquals(2, taps.size)
        assertTrue(taps[0].t!! < taps[1].t!!)
        assertEquals(taps[0].t, taps[1].a)
    }

    // Every host off its own queue writes through the Timeline (4.4, tl2a step 4, design-v11 18.27 item 2)

    /** Wren hands its Camp to Kit; Auk and Rook listen, and everyone controls. */
    private suspend fun TestScope.handed(): Net {
        val net = camped(listOf("kit", "auk", "rook"), settings = CampSettings(CampControl.EVERYONE))
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        return net
    }

    /** The states [host] sent [to]. */
    private fun Net.from(host: String, to: String): List<Message.CampState> = sent.filter { it.from == host && it.to == to }.mapNotNull { it.message as? Message.CampState }

    /** [name]'s last tap to its host, as it went. */
    private fun Net.lastTap(name: String): Message.CampSignal = sent.last { it.from == name && (it.message as? Message.CampSignal)?.t != null }.message as Message.CampSignal

    @Test
    fun `a new host sends its Timeline ids in play order seq a gap past the old host's and each member's own answer two hand-overs in a row too 5_2 tl2a`() = runTest {
        val net = camped(listOf("kit", "auk", "rook"), settings = CampSettings(CampControl.EVERYONE))
        assertNotNull(net.states("auk").last().rev, "a founding host sends its Timeline too (tl2b)")
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        val first = net.from("kit", "auk").first()
        assertEquals(net.from("wren", "kit").last().seq + Camp.SEQ_HANDOVER_GAP + 1, first.seq, "its gap past the last state Kit held")
        assertEquals(listOf(1L, 1L), listOf(first.c, first.cn))
        assertEquals(listOf(2L, 3L), first.next.map { it.id })
        assertNotNull(first.rev)
        net["auk"].camp.control(CampAction.NEXT)
        wait(2_000)
        val answered = net.from("kit", "auk").last()
        assertEquals(Timeline.Answer(net.lastTap("auk").t!!, Timeline.Outcome.APPLIED), answered.k)
        assertNull(net.from("kit", "rook").last().k, "Rook's own answer: none")
        assertEquals(listOf("h-bell", 2L), listOf(answered.hash, answered.c))
        // Kit hands on to Auk: the ids and the seq keep rising.
        assertTrue(net["kit"].camp.leave("f-auk"))
        wait(2_000)
        val again = net.from("auk", "rook").first()
        assertEquals(net.from("kit", "auk").last().seq + Camp.SEQ_HANDOVER_GAP + 1, again.seq)
        assertEquals(2L, again.c)
        assertEquals(listOf(3L), again.next.map { it.id })
    }

    @Test
    fun `after a hand-over a member's fast double Next starts once two songs on and two members' Nexts in one coalescing skip one tl2a`() = runTest {
        val net = handed()
        net["auk"].camp.control(CampAction.NEXT)
        advanceTimeBy(100)
        net["auk"].camp.control(CampAction.NEXT)
        wait(3_000)
        val states = net.from("kit", "rook")
        assertTrue(states.none { it.hash == "h-bell" }, "never a start of the song between")
        assertEquals("h-ferry", states.last().hash)
        val two = handed()
        two["auk"].camp.control(CampAction.NEXT)
        advanceTimeBy(50)
        two["rook"].camp.control(CampAction.NEXT)
        wait(3_000)
        assertEquals("h-bell", two.from("kit", "auk").last().hash, "one skip")
        assertEquals(Timeline.Outcome.DUPLICATE, two.from("kit", "rook").last().k?.outcome)
    }

    @Test
    fun `after a hand-over a member's fast double Previous in a song's first 3 s goes back two songs tl2a`() = runTest {
        val net = handed()
        net["kit"].camp.control(CampAction.NEXT)
        wait(3_000)
        net["kit"].camp.control(CampAction.NEXT)
        wait(2_000)
        assertEquals("h-ferry", net.from("kit", "auk").last().hash)
        net["auk"].camp.control(CampAction.PREVIOUS)
        advanceTimeBy(100)
        net["auk"].camp.control(CampAction.PREVIOUS)
        wait(3_000)
        assertEquals("h-lantern", net.from("kit", "rook").last().hash)
    }

    @Test
    fun `control turned off while a member's Next is on its way leaves the song playing and snaps its guess back and turned on again lets it in 18_11 tl2a`() = runTest {
        val net = handed()
        val auk = net["auk"]
        auk.link.slowMs = 1_000
        launch { auk.camp.control(CampAction.NEXT) }
        runCurrent()
        assertEquals("h-bell", auk.view.state!!.hash)
        net["kit"].camp.changeRules(CampSettings(CampControl.HOST))
        wait(3_000)
        assertEquals("h-lantern", net.from("kit", "rook").last().hash)
        assertEquals(Timeline.Outcome.NOT_ALLOWED, net.from("kit", "auk").last().k?.outcome)
        assertEquals("h-lantern", auk.view.state!!.hash, "snapped back")
        val on = handed()
        on["auk"].link.slowMs = 1_000
        launch { on["auk"].camp.control(CampAction.NEXT) }
        runCurrent()
        on["kit"].camp.changeRules(CampSettings(CampControl.HOST))
        advanceTimeBy(300)
        on["kit"].camp.changeRules(CampSettings(CampControl.EVERYONE))
        wait(3_000)
        assertEquals("h-bell", on.from("kit", "rook").last().hash)
    }

    @Test
    fun `an ask to skip another member's Next then the host's Skip skips one song 18_11 tl2a`() = runTest {
        val net = handed()
        assertTrue(net["auk"].camp.askSkip())
        wait(500)
        assertNotNull(net["kit"].view.asking)
        net["rook"].camp.control(CampAction.NEXT)
        advanceTimeBy(60)
        runCurrent()
        net["kit"].camp.answerSkip(true)
        wait(3_000)
        assertEquals("h-bell", net.from("kit", "rook").last().hash)
    }

    @Test
    fun `a member's control sent again a pause or play and a tap on the old host's state each change nothing on a Timeline host 18_2 18_14 18_27 item 6`() = runTest {
        val net = handed()
        net["auk"].camp.control(CampAction.NEXT)
        wait(2_000)
        net["kit"].camp.received(friendOf("auk"), net.lastTap("auk").copy(id = "again"))
        wait(2_000)
        assertEquals("h-bell", net.from("kit", "rook").last().hash, "applied once")
        net["rook"].camp.control(CampAction.PAUSE)
        wait(2_000)
        val paused = net.from("kit", "rook").last()
        assertTrue(paused.playing, "the Camp plays on")
        assertEquals(Timeline.Outcome.NOT_ALLOWED, paused.k?.outcome)
        // Made on Wren's state, with no ids: it names no song the Timeline has.
        val old = Message.CampSignal("m-old", 1, net["kit"].view.campId, CampSignalType.CONTROL, action = CampAction.NEXT, positionMs = 0, seq = 3, t = Long.MAX_VALUE / 2)
        net["kit"].camp.received(friendOf("rook"), old)
        wait(2_000)
        val gone = net.from("kit", "rook").last()
        assertEquals("h-bell", gone.hash)
        assertEquals(Timeline.Outcome.GONE, gone.k?.outcome)
    }

    @Test
    fun `a member's remove takes the song out of a Timeline host's queue and one not let control is not allowed 18_27 item 4`() = runTest {
        val net = handed()
        val ferry = net.from("kit", "auk").last().next.first { it.hash == "h-ferry" }.id!!
        val remove = Message.CampSignal("m-rm", 1, net["kit"].view.campId, CampSignalType.REMOVE, entry = ferry, t = Long.MAX_VALUE / 2, face = Timeline.Start(1, 1))
        net["kit"].camp.received(friendOf("auk"), remove)
        wait(1_000)
        val after = net.from("kit", "auk").last()
        assertTrue(after.next.none { it.hash == "h-ferry" })
        assertEquals(Timeline.Outcome.APPLIED, after.k?.outcome)
        net["kit"].camp.changeRules(CampSettings(CampControl.HOST))
        val bell = after.next.first().id!!
        net["kit"].camp.received(friendOf("rook"), remove.copy(id = "m-rm2", entry = bell))
        wait(1_000)
        val kept = net.from("kit", "rook").last()
        assertEquals("h-bell", kept.next.first().hash)
        assertEquals(Timeline.Outcome.NOT_ALLOWED, kept.k?.outcome)
    }

    @Test
    fun `a Timeline host's states name the same start time across 25 changes and their heartbeats tl2a r7`() = runTest {
        val net = handed()
        repeat(26) { at ->
            net["kit"].camp.changeRules(CampSettings(CampControl.EVERYONE, membersAdd = at % 2 == 0))
            wait(400)
        }
        wait(40_000)
        val starts = net.from("kit", "rook").map { campPlace(it, it.serverMs)!!.startedAt }.distinct()
        assertEquals(1, starts.size, "one start: $starts")
    }

    @Test
    fun `a founding host stepped out folds a member's Next with no seq gap and a late hand-over from it leaves one host 18_27 item 2`() = runTest {
        val net = camped(listOf("kit", "auk"), settings = CampSettings(CampControl.EVERYONE))
        val wren = net["wren"]
        assertTrue(wren.camp.stepOut(StepOut.PAUSED))
        wait(1_000)
        val before = net.states("kit").last()
        net["auk"].camp.control(CampAction.NEXT)
        wait(2_000)
        val after = net.states("kit").last()
        assertEquals("h-bell", after.hash)
        assertNotNull(after.rev)
        assertTrue(after.seq - before.seq < Camp.SEQ_HANDOVER_GAP, "no gap: ${before.seq} to ${after.seq}")
        // Kit takes over silently; Wren's hand-over to Auk that comes after leaves Kit the one host.
        wren.link.online = false
        wait(62_000)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        net["auk"].camp.received(friendOf("wren"), Message.CampSignal("m-late", 1, wren.view.campId, CampSignalType.HAND_OVER))
        wait(1_000)
        assertEquals(CampPhase.LISTENING, net["auk"].view.phase)
        assertEquals("f-kit", net["auk"].view.hostId)
    }

    /** The Timeline this host writes, as it keeps it. */
    private val Camp.timeline: Timeline? get() = lines.value

    /** The taps this host's Timeline logged (17.3), as it keeps them. */
    private val Camp.taps: List<Timeline.Record> get() = timeline?.taps.orEmpty()

    @Test
    fun `on a founding host a member's fast double Next starts once two songs on and two members' Nexts in one coalescing skip one tl2a council 1 tl2b`() = runTest {
        val net = camped(listOf("kit", "auk"), settings = CampSettings(CampControl.EVERYONE))
        net["auk"].camp.control(CampAction.NEXT)
        advanceTimeBy(100)
        net["auk"].camp.control(CampAction.NEXT)
        wait(3_000)
        val states = net.states("kit")
        assertTrue(states.none { it.hash == "h-bell" }, "never a start of the song between")
        assertEquals("h-ferry", states.last().hash)
        val two = camped(listOf("kit", "auk"), settings = CampSettings(CampControl.EVERYONE))
        two["auk"].camp.control(CampAction.NEXT)
        advanceTimeBy(50)
        two["kit"].camp.control(CampAction.NEXT)
        wait(3_000)
        assertEquals("h-bell", two.from("wren", "auk").last().hash, "one skip")
        assertEquals(Timeline.Outcome.DUPLICATE, two.from("wren", "kit").last().k?.outcome)
    }

    @Test
    fun `on a founding host a member's fast double Previous in a song's first 3 s goes back two songs tl2a council 1 tl2b`() = runTest {
        val net = camped(listOf("kit", "auk"), settings = CampSettings(CampControl.EVERYONE))
        net["wren"].camp.control(CampAction.NEXT)
        wait(3_000)
        net["wren"].camp.control(CampAction.NEXT)
        wait(2_000)
        assertEquals("h-ferry", net.states("auk").last().hash)
        net["auk"].camp.control(CampAction.PREVIOUS)
        advanceTimeBy(100)
        net["auk"].camp.control(CampAction.PREVIOUS)
        wait(3_000)
        assertEquals("h-lantern", net.states("kit").last().hash)
    }

    // Who is in the Camp (cm1)

    /** [name] as the host's last state lists them. */
    private fun Net.listed(name: String): CampMember = this["wren"].view.state!!.members.single { it.name == name }

    /** The HEREs [from] sent. */
    private fun Net.heres(from: String): List<Message.CampSignal> = sent.filter { it.from == from }.mapNotNull { (it.message as? Message.CampSignal)?.takeIf { signal -> signal.type == CampSignalType.HERE } }

    @Test
    fun `a 4_3 member tells a 4_3 host it is here at once and every 30 s with the song it is getting and never a host on 4_2_0`() = runTest {
        val net = camped(listOf("kit"), v43 = setOf("wren", "kit"))
        wait(92_000)
        // At its first second in the Camp, then 30, 60 and 90 s on; Kit lacks the lantern playing, and gets it.
        val heres = net.heres("kit")
        assertEquals(4, heres.size)
        assertTrue(heres.all { it.hash == "h-lantern" && it.campId == camp(net) })
        // A host on KJB 4.2.0 could not open a HERE, and would hold back what Kit sends after it: once its KJB reads as
        // 4.2.0 it gets none more (a 4.4 phone joins no host before 4.4, ss1).
        val older = camped(listOf("kit"), v43 = setOf("kit"))
        older.relevel("wren", Messages.FILE_LEVEL)
        val told = older.heres("kit").size
        wait(92_000)
        assertEquals(told, older.heres("kit").size)
    }

    @Test
    fun `a member whose time to its sound grows tells its host at once not at its next HERE 30 s on fx6-F4`() = runTest {
        // Finding fx6-F4 (council round 4): a slow phone's first put-on timed after its first HERE left its host starting the
        // next move on its old word, too soon for it.
        val net = camped(listOf("kit"), v43 = setOf("wren", "kit"))
        wait(5_000)
        val told = net.heres("kit").size
        val was = net.heres("kit").last().leadMs!!
        net["kit"].camp.prepares(240 + 400, 240)
        wait(1_500)
        assertEquals(told + 1, net.heres("kit").size, "one HERE at once")
        assertTrue(net.heres("kit").last().leadMs!! >= 240 + 400, "its new time in it: ${net.heres("kit").last().leadMs} (was $was)")
        // Down again, or up by no more than a coalescing: nothing till the next one due.
        net["kit"].camp.prepares(240 + 500, 240)
        wait(5_000)
        assertEquals(told + 1, net.heres("kit").size)
    }

    @Test
    fun `a 4_3 member gone quiet shows away to everyone after 90 s stays in the Camp and is back once heard from`() = runTest {
        val net = camped(listOf("auk", "kit"), v43 = setOf("wren", "auk", "kit"))
        val kit = net["kit"]
        // Kit's phone dies without Leave: nothing comes from it, nothing reaches it.
        kit.link.online = false
        wait(55_000)
        assertEquals(CampMemberState.LISTENING, net.listed("kit").state)
        wait(38_000)
        assertEquals(CampMemberState.STEPPED_OUT, net.listed("kit").state)
        assertFalse(net.listed("kit").getting, "away, not getting the song")
        assertEquals(CampMemberState.STEPPED_OUT, net.states("auk").last().members.single { it.name == "kit" }.state)
        assertEquals(CampMemberState.LISTENING, net.listed("auk").state)
        // Never taken out: still in the Camp, in its place, and the host's End or hand-over still counts them.
        assertEquals(listOf("auk", "kit"), net["wren"].view.state!!.members.map { it.name })
        assertEquals(CampPhase.HOSTING, net["wren"].view.phase)
        // Back: its next HERE (within 30 s) lists it listening again, on every phone.
        kit.link.online = true
        wait(32_000)
        assertEquals(CampMemberState.LISTENING, net.listed("kit").state)
        assertEquals(CampMemberState.LISTENING, net.states("auk").last().members.single { it.name == "kit" }.state)
        // A member stepped out of their own stays stepped out once heard from again (Kit: Auk, first in line, would host).
        kit.camp.stepOut(StepOut.OWN)
        runCurrent()
        kit.link.online = false
        wait(95_000)
        kit.link.online = true
        wait(32_000)
        assertEquals(CampMemberState.STEPPED_OUT, net.listed("kit").state)
        assertEquals(CampPhase.STEPPED_OUT, kit.view.phase)
        assertEquals(CampMemberState.LISTENING, net.listed("auk").state)
    }

    @Test
    fun `a member on KJB 4_2_0 who sends no HERE is never shown away for being quiet`() = runTest {
        val net = camped(listOf("kit"), v43 = setOf("wren"))
        wait(5 * 60_000)
        assertEquals(CampMemberState.LISTENING, net.listed("kit").state)
        assertTrue(net.heres("kit").isEmpty())
    }

    @Test
    fun `a listener shown away for being quiet when the Camp is handed over is listening again on the new host once heard Grok review`() = runTest {
        val net = camped(listOf("auk", "kit"), v43 = setOf("wren", "auk", "kit"))
        val kit = net["kit"]
        kit.link.online = false
        wait(93_000)
        assertEquals(CampMemberState.STEPPED_OUT, net.listed("kit").state)
        // Wren hands the Camp to Auk, whose list starts from Wren's last state: Kit away.
        assertTrue(net["wren"].camp.leave("f-auk"))
        runCurrent()
        assertEquals(CampPhase.HOSTING, net["auk"].view.phase)
        kit.link.online = true
        wait(35_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertEquals(CampMemberState.LISTENING, net["auk"].view.state!!.members.single { it.name == "kit" }.state)
    }

    @Test
    fun `a host sends no state a second while a member gets the song its own queue just played past Grok review`() = runTest {
        val net = Net(this, listOf("wren", "kit"), v43 = setOf("wren", "kit"))
        val wren = net["wren"]
        // Two seconds before the lantern's end; the host's player reports it on past its length until it moves on.
        wren.player.now = playing.copy(positionMs = lantern.durationMs - 2_000)
        wren.player.mine = mapOf("h-lantern" to lanternCopy, "h-bell" to bellCopy)
        assertTrue(wren.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        // Kit has neither song: it gets the lantern, then the bell.
        assertTrue(net["kit"].camp.join(camp(net)))
        wait(3_000)
        val before = net.states("kit").size
        wait(8_000)
        assertTrue(net.states("kit").size - before <= 1, "${net.states("kit").size - before} states in 8 s")
    }

    @Test
    fun `the members' list gone out of date while the host's player waits for its song's data goes with the timeline never the stalled place`() = runTest {
        // hb1: cm1's list went as a change of the host's (changed()), so a member getting the song moved everyone back by the stall.
        val net = camped(listOf("kit"), v43 = setOf("wren", "kit"))
        wait(2_000)
        assertTrue(net.listed("kit").getting)
        val timeline = net.states("kit").last()
        net["wren"].player.buffering = true
        net["kit"].files.here["h-lantern"] = lanternCopy
        wait(12_000)
        val listed = net.states("kit").last()
        assertFalse(listed.members.single { it.name == "kit" }.getting)
        assertEquals(campPlace(timeline, SERVER + currentTime), campPlace(listed, SERVER + currentTime), "the timeline, not the stalled place")
    }

    @Test
    fun `a member getting the song shows so on every phone until it is here telling the host at once but at most every 10 s a member`() = runTest {
        val net = camped(listOf("kit", "auk"), v43 = setOf("wren", "kit", "auk"))
        wait(2_000)
        // Both lack the lantern playing.
        assertTrue(net.listed("kit").getting)
        assertTrue(net.listed("auk").getting)
        assertTrue(net.states("kit").last().members.single { it.name == "auk" }.getting)
        // The lantern arrives on Kit's phone: listening, without waiting for its 30 s (20 s at most, two members).
        net["kit"].files.here["h-lantern"] = lanternCopy
        wait(22_000)
        assertFalse(net.listed("kit").getting)
        assertTrue(net.listed("auk").getting)
        assertFalse(net.states("auk").last().members.single { it.name == "kit" }.getting)
        // A song that comes and goes each second says so at most every 20 s: all the members' HEREs stay under 360 an hour.
        val before = net.heres("kit").size
        repeat(60) { second ->
            if (second % 2 == 0) net["kit"].files.here.remove("h-lantern") else net["kit"].files.here["h-lantern"] = lanternCopy
            wait(1_000)
        }
        assertTrue(net.heres("kit").size - before <= 4, "${net.heres("kit").size - before} HEREs in a minute")
    }

    @Test
    fun `nine 4_3 members their songs coming and going keep the host's mailbox under 600 signals an hour and one gone quiet still shows away Grok review`() = runTest {
        val members = listOf("kit", "rook", "juniper", "bramble", "fennel", "quill", "sable", "thistle", "moss")
        val net = camped(members, v43 = members.toSet() + "wren")
        wait(10_000)
        val before = net.sent.count { it.to == "wren" && it.message is Message.CampSignal }
        repeat(3_600) { second ->
            members.forEach { if (second % 2 == 0) net[it].files.here.remove("h-lantern") else net[it].files.here["h-lantern"] = lanternCopy }
            wait(1_000)
        }
        val signals = net.sent.count { it.to == "wren" && it.message is Message.CampSignal } - before
        assertTrue(signals < 600, "$signals signals into the host's mailbox in an hour")
        // Moss's phone dies: away within three of its HEREs, all the same.
        net["moss"].link.online = false
        wait(5 * 60_000)
        assertEquals(CampMemberState.STEPPED_OUT, net.listed("moss").state)
        assertEquals(CampMemberState.LISTENING, net.listed("kit").state)
    }

    // Who can join (cm1, item 2)

    @Test
    fun `a Free to join Camp invites every friend whose KJB can join each with a wake-up and the mode and one joins without a pick cm1`() = runTest {
        val net = Net(this, listOf("wren", "kit", "juniper", "rook"), old = setOf("rook"), v43 = setOf("wren", "kit"))
        val host = net["wren"]
        host.player.now = playing
        assertTrue(host.camp.start(emptyList(), CampSettings(join = CampJoin.FREE)))
        runCurrent()
        val invites = net.signals(CampSignalType.INVITE)
        // Rook's KJB (before 4.2) cannot join; Juniper's (4.2.0) gets the same invite, its notification as today.
        assertEquals(setOf("kit", "juniper"), invites.map { it.to }.toSet())
        assertTrue(invites.all { it.wake && (it.message as Message.CampSignal).join == CampJoin.FREE })
        assertEquals(CampJoin.FREE, host.view.state!!.join)
        assertEquals(CampJoin.FREE, net["juniper"].view.invites.single().join)
        assertTrue(net["juniper"].camp.join(camp(net)))
        wait(2_000)
        assertEquals(CampPhase.LISTENING, net["juniper"].view.phase)
        assertEquals(listOf("juniper"), host.view.state!!.members.map { it.name })
        // An Invite only Camp still needs a friend picked.
        val picked = Net(this, listOf("wren", "kit"))
        picked["wren"].player.now = playing
        assertFalse(picked["wren"].camp.start(emptyList(), CampSettings()))
    }

    @Test
    fun `an Ask to join Camp lets in whom the host lets in and a friend it does not hears the host's Not now cm1`() = runTest {
        // A 4.2.0 friend, which could not open a Not now and waited its join out, is in no Camp of 4.4 (ss1).
        val net = Net(this, listOf("wren", "kit", "moss"), v43 = setOf("wren", "kit", "moss"))
        val host = net["wren"]
        host.player.now = playing
        assertTrue(host.camp.start(emptyList(), CampSettings(join = CampJoin.ASK)))
        runCurrent()
        // Kit asks: not in until let in, and still asking past the 15 s a join waits on an invite.
        assertTrue(net["kit"].camp.join(camp(net)))
        runCurrent()
        assertEquals(listOf("kit"), host.view.knocks.map { it.name })
        assertTrue(CampSaid.AsksToJoin("kit") in host.said)
        assertTrue(host.view.state!!.members.isEmpty())
        wait(30_000)
        assertEquals(CampPhase.JOINING, net["kit"].view.phase)
        // The host's ask waits as long, for every KJB that can ask (sense M-4).
        assertEquals(listOf("kit"), host.view.knocks.map { it.name })
        host.camp.letIn("f-kit", true)
        wait(2_000)
        assertEquals(CampPhase.LISTENING, net["kit"].view.phase)
        assertTrue(host.view.knocks.isEmpty())
        assertEquals(listOf("kit"), host.view.state!!.members.map { it.name })
        // Moss hears Not now at once and is back at the invite.
        assertTrue(net["moss"].camp.join(camp(net)))
        runCurrent()
        host.camp.letIn("f-moss", false)
        runCurrent()
        assertEquals(listOf("moss"), net.signals(CampSignalType.NOT_IN).map { it.to })
        assertEquals(CampPhase.INVITED, net["moss"].view.phase)
        assertTrue(CampSaid.NotLetIn("wren") in net["moss"].said)
        assertEquals(listOf("kit"), host.view.state!!.members.map { it.name })
        // An ask no one answers goes after a minute, on both phones; asked again, it shows again.
        assertTrue(net["moss"].camp.join(camp(net)))
        runCurrent()
        assertEquals(listOf("moss"), host.view.knocks.map { it.name })
        wait(61_000)
        assertTrue(host.view.knocks.isEmpty())
        assertEquals(CampPhase.INVITED, net["moss"].view.phase)
        assertEquals(listOf("kit"), host.view.state!!.members.map { it.name })
    }

    @Test
    fun `a Camp turned Invite only takes its open invites back and lets none of them in opened again invites them again and its End reaches all cm1`() = runTest {
        val net = Net(this, listOf("wren", "kit", "juniper", "moss"), v43 = setOf("wren", "kit", "juniper", "moss"))
        val host = net["wren"]
        host.player.now = playing
        assertTrue(host.camp.start(emptyList(), CampSettings(join = CampJoin.FREE)))
        runCurrent()
        assertTrue(net["kit"].camp.join(camp(net)))
        wait(2_000)
        // Moss's phone is away as the invites are taken back: its invite stays, and its join later is not let in.
        net["moss"].link.online = false
        host.camp.changeRules(CampSettings(join = CampJoin.INVITE))
        wait(2_000)
        assertEquals(setOf("juniper", "moss"), net.signals(CampSignalType.END).map { it.to }.toSet())
        assertTrue(net["juniper"].view.invites.isEmpty())
        assertEquals(CampPhase.LISTENING, net["kit"].view.phase)
        assertEquals(CampJoin.INVITE, net.states("kit").last().join)
        net["moss"].link.online = true
        assertTrue(net["moss"].camp.join(camp(net)))
        wait(16_000)
        assertEquals(listOf("kit"), host.view.state!!.members.map { it.name })
        assertTrue(host.view.knocks.isEmpty())
        // Free again: the friends not in it are invited again; the End takes every invite away.
        host.camp.changeRules(CampSettings(join = CampJoin.FREE))
        runCurrent()
        assertEquals(CampJoin.FREE, net["juniper"].view.invites.single().join)
        val before = net.signals(CampSignalType.END).size
        host.camp.end()
        runCurrent()
        assertEquals(setOf("kit", "juniper", "moss"), net.signals(CampSignalType.END).drop(before).map { it.to }.toSet())
    }

    @Test
    fun `a full open Camp lets no one more in nor marks them let in and a Let in it has no room for is a Not now Grok review cm1`() = runTest {
        val members = listOf("kit", "rook", "juniper", "bramble", "fennel", "quill", "sable", "thistle", "moss")
        val net = Net(this, listOf("wren") + members + "sorrel", v43 = members.toSet() + setOf("wren", "sorrel"))
        val host = net["wren"]
        host.player.now = playing
        assertTrue(host.camp.start(emptyList(), CampSettings(join = CampJoin.FREE)))
        runCurrent()
        members.forEach { net[it].camp.join(camp(net)) }
        wait(2_000)
        assertEquals(9, host.view.state!!.members.size)
        // Sorrel is the tenth: not in, and once the Camp is Invite only its open invite goes like the others'.
        assertTrue(net["sorrel"].camp.join(camp(net)))
        wait(2_000)
        assertEquals(9, host.view.state!!.members.size)
        host.camp.changeRules(CampSettings(join = CampJoin.INVITE))
        runCurrent()
        assertTrue(net.signals(CampSignalType.END).any { it.to == "sorrel" })
        // Asking a full Camp: Let in has no room, so Sorrel hears Not now.
        host.camp.changeRules(CampSettings(join = CampJoin.ASK))
        runCurrent()
        assertTrue(net["sorrel"].camp.join(camp(net)))
        runCurrent()
        host.camp.letIn("f-sorrel", true)
        runCurrent()
        assertEquals(listOf("sorrel"), net.signals(CampSignalType.NOT_IN).map { it.to })
        assertEquals(9, host.view.state!!.members.size)
    }

    @Test
    fun `asking a friend is let in when the Camp turns Free to join and an ask taken back by Invite only puts the invite away not ending Grok review cm1`() = runTest {
        val net = Net(this, listOf("wren", "kit", "moss"), v43 = setOf("wren", "kit", "moss"))
        val host = net["wren"]
        host.player.now = playing
        assertTrue(host.camp.start(emptyList(), CampSettings(join = CampJoin.ASK)))
        runCurrent()
        assertTrue(net["kit"].camp.join(camp(net)))
        wait(20_000)
        // Past the 15 s a Free invite's join waits: Kit still asks, and Free lets it in without a tap.
        host.camp.changeRules(CampSettings(join = CampJoin.FREE))
        wait(2_000)
        assertEquals(CampPhase.LISTENING, net["kit"].view.phase)
        assertTrue(host.view.knocks.isEmpty())
        // Moss asks; the host makes it Invite only: Moss's invite goes, back to no Camp, not a Camp ended.
        host.camp.changeRules(CampSettings(join = CampJoin.ASK))
        runCurrent()
        assertTrue(net["moss"].camp.join(camp(net)))
        runCurrent()
        host.camp.changeRules(CampSettings(join = CampJoin.INVITE))
        runCurrent()
        assertEquals(CampPhase.NONE, net["moss"].view.phase)
        assertTrue(net["moss"].view.invites.isEmpty())
    }

    @Test
    fun `a phone still joining hears once that its host's Camp is not open any more and one only invited hears nothing`() = runTest {
        val overs = listOf<Pair<String, suspend (Camp) -> Unit>>(
            "End" to { it.end() },
            "End with a closing line" to { it.end(closing = "goodnight") },
            "Invite only" to { assertTrue(it.changeRules(CampSettings(join = CampJoin.INVITE))) },
        )
        for ((over, does) in overs) for (join in listOf(CampJoin.ASK, CampJoin.FREE)) {
            val what = "$over, $join"
            val net = Net(this, listOf("wren", "kit", "moss"), v43 = setOf("wren", "kit", "moss"))
            val host = net["wren"]
            val kit = net["kit"]
            host.player.now = playing
            assertTrue(host.camp.start(emptyList(), CampSettings(join = join)))
            runCurrent()
            assertTrue(kit.camp.join(camp(net)))
            // Asked and waiting; or let in by itself, the JOIN not at its host yet.
            if (join == CampJoin.ASK) wait(5_000)
            assertEquals(CampPhase.JOINING, kit.view.phase, what)
            does(host.camp)
            runCurrent()
            val end = net.signals(CampSignalType.END, to = "kit").single().message
            assertEquals(CampPhase.NONE, kit.view.phase, what)
            assertEquals(listOf<CampSaid>(CampSaid.NotOpen("wren")), kit.said, what)
            kit.camp.received(net.friend("kit", "wren"), end)
            wait(90_000)
            assertEquals(listOf<CampSaid>(CampSaid.NotOpen("wren")), kit.said, "$what, once")
            assertEquals(CampPhase.NONE to emptyList<CampSaid>(), net["moss"].view.phase to net["moss"].said.toList(), "$what, only invited")
        }
    }

    @Test
    fun `a phone still joining is told of its Camp's end once whichever of the END and the ended state comes first`() = runTest {
        for (stateFirst in listOf(true, false)) {
            val net = Net(this, listOf("wren", "kit", "moss"))
            val host = net["wren"]
            val kit = net["kit"]
            host.player.now = playing
            assertTrue(host.camp.start(emptyList(), CampSettings(join = CampJoin.ASK)))
            runCurrent()
            for (phone in listOf(net["moss"], kit)) assertTrue(phone.camp.join(camp(net)))
            runCurrent()
            // Moss is let in, and so hears the ended state too.
            host.camp.letIn("f-moss", true)
            wait(5_000)
            assertEquals(CampPhase.JOINING, kit.view.phase)
            kit.link.online = false
            host.camp.end()
            runCurrent()
            val told = listOf(net.states("moss").last().also { assertTrue(it.ended) }, net.signals(CampSignalType.END, to = "kit").single().message)
            for (message in if (stateFirst) told else told.reversed()) kit.camp.received(net.friend("kit", "wren"), message)
            runCurrent()
            // The ended phase is said by the screen.
            assertEquals(if (stateFirst) CampPhase.ENDED else CampPhase.NONE, kit.view.phase)
            assertEquals(if (stateFirst) emptyList() else listOf<CampSaid>(CampSaid.NotOpen("wren")), kit.said)
        }
    }

    @Test
    fun `an END says nothing to a phone that let its join go nor one for another Camp to a phone that joins`() = runTest {
        val net = Net(this, listOf("wren", "kit", "moss"))
        net["wren"].player.now = playing
        assertTrue(net["wren"].camp.start(emptyList(), CampSettings(join = CampJoin.ASK)))
        runCurrent()
        for (name in listOf("kit", "moss")) assertTrue(net[name].camp.join(camp(net)))
        wait(5_000)
        net["moss"].camp.received(net.friend("moss", "wren"), Message.CampSignal("end", 0, "camp-other", CampSignalType.END))
        assertEquals(CampPhase.JOINING to emptyList<CampSaid>(), net["moss"].view.phase to net["moss"].said.toList())
        assertTrue(net["kit"].camp.leave())
        net["wren"].camp.end()
        runCurrent()
        assertEquals(1, net.signals(CampSignalType.END, to = "kit").size)
        assertEquals(emptyList(), net["kit"].said)
    }

    @Test
    fun `a Camp handed over keeps who can join cm1`() = runTest {
        val net = camped(listOf("kit", "juniper"), settings = CampSettings(join = CampJoin.FREE))
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        assertEquals(CampJoin.FREE, net.states("juniper").last().join)
    }

    @Test
    fun `an open Camp handed over invites its friends again from the new host so a friend's one card joins through it cf2`() = runTest {
        val net = camped(listOf("kit"), settings = CampSettings(join = CampJoin.FREE))
        val rook = net["rook"]
        val campId = camp(net)
        assertEquals(listOf("f-wren"), rook.view.invites.map { it.hostId })
        val startedAt = rook.view.invites.single().startedAt
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        val kit = net["kit"]
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        // Kit invites the friends not in the Camp with the way in, a wake-up and the song; Wren gets its own invite back only.
        val again = net.signals(CampSignalType.INVITE).filter { it.from == "kit" }
        assertEquals(setOf("rook", "wren"), again.map { it.to }.toSet())
        val toRook = again.single { it.to == "rook" }
        assertTrue(toRook.wake)
        assertEquals(CampJoin.FREE, (toRook.message as Message.CampSignal).join)
        assertEquals(1, again.count { it.to == "wren" })
        // Rook's card is the one for this Camp, now through Kit, as old as the Camp; Kit lists who has an invite.
        assertEquals(listOf(CampInvite(campId, "f-kit", "kit", lantern, startedAt, CampJoin.FREE)), rook.view.invites)
        assertEquals(setOf("f-wren", "f-rook"), kit.view.invitedFriends)
        assertTrue(rook.camp.join(campId))
        wait(2_000)
        assertEquals(CampPhase.LISTENING, rook.view.phase)
        assertEquals("f-kit", rook.view.hostId)
        assertEquals(listOf("rook"), kit.view.state!!.members.map { it.name })
    }

    @Test
    fun `a new host whose timeline ran out of songs still invites again with the Camp's song and a member who left rejoins through it Grok review cf2`() = runTest {
        val net = Net(this, listOf("wren", "kit", "auk", "rook"), v43 = setOf("wren", "kit", "auk", "rook"))
        net["wren"].player.now = playing.copy(positionMs = 195_000, next = emptyList())
        assertTrue(net["wren"].camp.start(emptyList(), CampSettings(join = CampJoin.FREE)))
        runCurrent()
        listOf("kit", "auk").forEach { member ->
            assertTrue(net[member].camp.join(camp(net)))
            wait(2_000)
        }
        // The Camp's last song has ended on the timeline as Wren hands it over.
        wait(4_000)
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        // Run out: the Timeline names the last song at its end (section 6).
        assertNull(campPlace(net["kit"].view.state!!, net["kit"].camp.serverNow()!!))
        assertEquals(listOf("f-kit"), net["rook"].view.invites.map { it.hostId })
        // Auk leaves and rejoins from its card: through Kit, not Wren who is gone.
        val auk = net["auk"]
        assertEquals("f-kit", auk.view.invites.single().hostId)
        assertTrue(auk.camp.leave())
        runCurrent()
        assertTrue(auk.camp.join(camp(net)))
        wait(2_000)
        assertEquals(CampPhase.LISTENING, auk.view.phase)
        assertEquals("f-kit", auk.view.hostId)
    }

    @Test
    fun `songs added to a timeline that ran out play from now the first as the Camp's song for the host and its members cs1 item 11`() = runTest {
        // cf2 review: insert() put them after the song playing, with none playing, so they never played.
        val net = Net(this, listOf("wren", "kit", "auk"), v43 = setOf("wren", "kit", "auk"))
        net["wren"].player.now = playing.copy(positionMs = 195_000, next = emptyList())
        assertTrue(net["wren"].camp.start(emptyList(), CampSettings(join = CampJoin.FREE)))
        runCurrent()
        listOf("kit", "auk").forEach { member ->
            assertTrue(net[member].camp.join(camp(net)))
            wait(2_000)
        }
        wait(4_000)
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        val kit = net["kit"]
        assertNull(campPlace(kit.view.state!!, kit.camp.serverNow()!!))
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        val copper = SongRef("/storage/emulated/0/Music/Copper Moon.mp3")
        kit.player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin"), copper.path to CampSong(bell, "h-copper"))
        assertTrue(kit.camp.add(listOf(tinRoof, copper)))
        wait(1_000)
        val state = kit.view.state!!
        assertEquals("h-tin", state.hash)
        assertEquals("s-kit", state.by, "added by its host")
        assertEquals(listOf("h-copper"), state.next.map { it.hash })
        assertTrue(state.playing)
        val place = campPlace(state, kit.camp.serverNow()!!)!!
        assertEquals("h-tin", place.hash)
        assertTrue(place.positionMs in 0..1_000, "from now: ${place.positionMs}")
        assertEquals("h-tin", campPlace(net["auk"].view.state!!, net["auk"].camp.serverNow()!!)?.hash, "its members have it")
    }

    @Test
    fun `a handed-over host's timeline names each song as long as its player decoded it so its members move on where it does cs2 item 1`() = runTest {
        // Council round 2: only a host on its own queue named its song's decoded length (cs1 item 4). A handed-over host's
        // timeline, and the next songs on it, kept the library's, so the phones waited silent past a shorter file's end, or
        // cut a longer one.
        val net = camped()
        net["wren"].camp.leave(handTo = "f-kit")
        wait(1_000)
        val kit = net["kit"]
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        assertFalse(kit.view.ownQueue)
        kit.camp.decoded("h-bell", 180_000)
        wait(1_000)
        assertEquals(listOf(lantern.durationMs, bell.durationMs), net.states("auk").last().let { listOf(it.song!!.durationMs, it.next.first().song.durationMs) }, "not a song before it plays")
        kit.camp.decoded("h-lantern", 205_000)
        wait(1_000)
        val state = net.states("auk").last()
        assertEquals("h-lantern", state.hash)
        assertEquals(205_000L, state.song!!.durationMs)
        // 2 s past the library's end of it the members still play it, as the host's player does.
        val now = net["auk"].camp.serverNow()!!
        val left = lantern.durationMs - campPlace(state, now)!!.positionMs
        assertEquals("h-lantern", campPlace(state, now + left + 2_000)?.hash)
        // The bell, once the timeline is on it, as the host's player decoded it.
        wait(left + 5_000)
        assertEquals("h-bell", campPlace(kit.view.state!!, kit.camp.serverNow()!!)?.hash)
        kit.camp.decoded("h-bell", 180_000)
        wait(1_000)
        assertEquals("h-bell", net.states("auk").last().hash)
        assertEquals(180_000L, net.states("auk").last().song!!.durationMs)
    }

    @Test
    fun `a decoded length goes to the entry the timeline shows only while that entry is still the song decoded`() {
        // Camp.decoded reads the song before it takes the lock: a timeline moved on meanwhile never takes an old song's length.
        val line = Timeline("f-kit", entries = listOf(Timeline.Entry(1, lantern, "h-lantern"), Timeline.Entry(2, bell, "h-bell")), mode = Timeline.Mode.PLAYING)
        val onLantern = state(positionMs = 10_000).copy(c = 1, cn = 4)
        assertEquals(Timeline.Command.Length(1, 205_000), decodedLength(line, onLantern, SERVER, "h-lantern", 205_000))
        assertNull(decodedLength(line, onLantern, SERVER, "h-bell", 180_000), "another song decoded")
        val onBell = state(positionMs = 1_000, song = bell, next = emptyList()).copy(hash = "h-bell", c = 2, cn = 5)
        assertNull(decodedLength(line, onBell, SERVER, "h-lantern", 205_000), "the timeline moved on to the bell meanwhile")
        assertNull(decodedLength(line, null, SERVER, "h-lantern", 205_000))
    }

    @Test
    fun `a decoded length shorter than where the timeline is starts the next song from its start not that far in cs2 item 1 Grok review`() = runTest {
        // Grok review: the place past the new end was spent in the next song, so the phones began it a minute in.
        val net = camped()
        net["wren"].camp.leave(handTo = "f-kit")
        wait(1_000)
        val kit = net["kit"]
        assertTrue(campPlace(kit.view.state!!, kit.camp.serverNow()!!)!!.positionMs > 60_000)
        kit.camp.decoded("h-lantern", 30_000)
        wait(1_000)
        val place = campPlace(net.states("auk").last(), net["auk"].camp.serverNow()!!)!!
        assertEquals("h-bell", place.hash)
        assertTrue(place.positionMs < 1_500, "from its start: ${place.positionMs}")
    }

    @Test
    fun `a member names its song's length to a Timeline host once and an end more than EARLY_END_MS early starts the next song for everyone 14_8 tl2a`() = runTest {
        val net = camped(v43 = setOf("kit", "auk"))
        net["wren"].camp.leave(handTo = "f-kit")
        wait(1_000)
        val auk = net["auk"]
        assertFalse(net["kit"].view.ownQueue)
        fun told() = net.signals(CampSignalType.HERE, to = "kit").mapNotNull { (it.message as Message.CampSignal).length }
        auk.camp.decoded("h-lantern", 205_000)
        wait(1_000)
        auk.camp.decoded("h-lantern", 205_000)
        wait(1_000)
        val lanternId = net.states("auk").last().c!!
        assertEquals(listOf(Timeline.Command.Length(lanternId, 205_000)), told(), "once")
        assertEquals(205_000L, net.states("auk").last().song!!.durationMs)
        // Its player ended the song a minute before the Timeline's end (a VBR file with no header): all go on together.
        val endedMs = campPlace(auk.view.state!!, auk.camp.serverNow()!!)!!.positionMs - 100
        val before = net.states("auk").size
        auk.camp.decoded("h-lantern", endedMs)
        wait(2_000)
        assertEquals(Timeline.Command.Length(lanternId, endedMs), told().last())
        assertTrue(net.states("auk").drop(before).any { it.hash == "h-bell" && it.startMs != null }, "a start stamped")
        val place = campPlace(net.states("auk").last(), auk.camp.serverNow()!!)!!
        assertEquals("h-bell", place.hash)
        assertTrue(place.positionMs < 1_500, "from its start: ${place.positionMs}")
    }

    @Test
    fun `a member's length whose HERE got no answer goes in its next one tl2a Grok 2`() = runTest {
        val net = camped(v43 = setOf("kit", "auk"))
        net["wren"].camp.leave(handTo = "f-kit")
        wait(1_000)
        val auk = net["auk"]
        auk.link.online = false
        auk.camp.decoded("h-lantern", 205_000)
        wait(1_500)
        auk.link.online = true
        wait(1_500)
        val lanternId = net.states("auk").last().c!!
        assertEquals(listOf(Timeline.Command.Length(lanternId, 205_000)), net.signals(CampSignalType.HERE, to = "kit").mapNotNull { (it.message as Message.CampSignal).length })
        assertEquals(205_000L, net.states("auk").last().song!!.durationMs)
    }

    @Test
    fun `a member's player that ended its song EARLY_END_MS or less before a Timeline host's end only drifts with no start stamped 14_8 tl2a`() = runTest {
        val net = camped(v43 = setOf("kit", "auk"))
        net["wren"].camp.leave(handTo = "f-kit")
        wait(1_000)
        val kit = net["kit"]
        val left = lantern.durationMs - campPlace(kit.view.state!!, kit.camp.serverNow()!!)!!.positionMs
        wait(left - 100)
        val before = net.states("auk").size
        net["auk"].camp.decoded("h-lantern", lantern.durationMs - Camp.EARLY_END_MS)
        wait(1_000)
        assertTrue(net.signals(CampSignalType.HERE, to = "kit").none { (it.message as Message.CampSignal).length != null })
        assertTrue(net.states("auk").drop(before).none { it.startMs != null }, "no start")
        val place = campPlace(kit.view.state!!, kit.camp.serverNow()!!)!!
        assertEquals("h-bell", place.hash)
        assertTrue(place.positionMs in 500..1_500, "walked on at the end: ${place.positionMs}")
    }

    private val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
    private val copperMoon = SongRef("/storage/emulated/0/Music/Copper Moon.mp3")
    private val reedSong = SongRef("/storage/emulated/0/Music/Reed.mp3")

    /**
     * Kit, handed Wren's Camp with Auk listening, its Timeline given Tin Roof, Copper Moon and Reed not hashed yet, after the
     * ferry, Tin Roof moved right after the lantern with [next], each read in [readMs] (section 4, tl2b).
     */
    private suspend fun TestScope.unread(readMs: Long = 300, next: Boolean = false, attached: Boolean = true): Net {
        val net = camped(v43 = setOf("kit", "auk"))
        net["wren"].camp.leave(handTo = "f-kit")
        wait(1_000)
        val kit = net["kit"]
        val songs = listOf(tinRoof to CampSong(ferry, "h-tin"), copperMoon to CampSong(bell, "h-copper"), reedSong to CampSong(lantern, "h-reed"))
        kit.player.songs = songs.associate { (ref, song) -> ref.path to song }
        kit.player.songMs = songs.associate { (ref, _) -> ref.path to readMs }
        val line = kit.camp.timeline!!
        val now = kit.camp.serverNow()!!
        val added = line.apply(Timeline.Command.Add(songs.map { (_, song) -> Timeline.Entry(0, song.song) }, next = false), now, 0)
        val moved = if (next) added.apply(Timeline.Command.Move(line.nextId, added.entries.first { it.hash == "h-bell" }.id), now, 0) else added
        if (!attached) kit.camp.attach(null)
        kit.camp.putLine(moved, songs.indices.associate { line.nextId + it to songs[it].first })
        return net
    }

    @Test
    fun `a Timeline host reads its songs not hashed yet one at a time from the song playing on and the hashes past the first next song go together within HASH_BATCH_MS section 4 14_4 step 8 tl2b`() = runTest {
        val net = unread()
        val kit = net["kit"]
        val offset = kit.camp.serverNow()!! - currentTime
        wait(3_000)
        assertEquals(listOf(tinRoof.path, copperMoon.path, reedSong.path), kit.player.songReads.map { it.second })
        assertEquals(listOf(300L, 300L), kit.player.songReads.zipWithNext { a, b -> b.first - a.first }, "one at a time")
        val first = net.states("auk").first { state -> state.next.any { it.hash == "h-tin" } }
        assertEquals(listOf("h-bell", "h-ferry", "h-tin", "h-copper", "h-reed"), first.next.map { it.hash }, "in one send")
        val tinRead = kit.player.songReads.first().first + 300 + offset
        assertTrue(first.serverMs - tinRead in Camp.COALESCE_MS..Timeline.HASH_BATCH_MS + Camp.COALESCE_MS, "within HASH_BATCH_MS: ${first.serverMs - tinRead}")
    }

    @Test
    fun `a Timeline host's song not hashed yet right after the one playing goes to its members at once once read 14_4 tl2b`() = runTest {
        val net = unread(next = true)
        val kit = net["kit"]
        val offset = kit.camp.serverNow()!! - currentTime
        wait(800)
        val first = net.states("auk").first { it.next.firstOrNull()?.hash == "h-tin" }
        val tinRead = kit.player.songReads.first().first + 300 + offset
        assertTrue(first.serverMs - tinRead in 0..Camp.COALESCE_MS + 100, "at once: ${first.serverMs - tinRead}")
    }

    @Test
    fun `a Timeline host tries a song whose read failed once more drops one that fails again or stays stuck past HASH_STUCK_MS and reads on section 4 tl2b`() = runTest {
        val net = unread()
        val kit = net["kit"]
        kit.player.songFails += mapOf(tinRoof.path to 1, copperMoon.path to 2)
        wait(3_000)
        assertEquals(listOf(tinRoof.path, tinRoof.path, copperMoon.path, copperMoon.path, reedSong.path), kit.player.songReads.map { it.second })
        assertEquals(300 + Camp.HASH_RETRY_MS, kit.player.songReads[1].first - kit.player.songReads[0].first, "once more a moment later")
        assertEquals(listOf("h-bell", "h-ferry", "h-tin", "h-reed"), kit.view.state!!.next.map { it.hash })
        assertTrue(kit.camp.timeline!!.entries.none { it.hash == null })
        val stuck = unread()["kit"]
        stuck.player.songMs += copperMoon.path to Camp.HASH_STUCK_MS + 5_000
        wait(Camp.HASH_STUCK_MS + 2_000)
        assertEquals(listOf(tinRoof.path, copperMoon.path, reedSong.path), stuck.player.songReads.map { it.second })
        assertEquals(Camp.HASH_STUCK_MS, stuck.player.songReads[2].first - stuck.player.songReads[1].first, "dropped at HASH_STUCK_MS")
        assertEquals(listOf("h-bell", "h-ferry", "h-tin", "h-reed"), stuck.view.state!!.next.map { it.hash })
    }

    @Test
    fun `a Timeline host with no player when a song needs its read reads it once its player is back with no tap tl2b council 1 P3`() = runTest {
        val net = unread(attached = false)
        val kit = net["kit"]
        wait(2_000)
        assertTrue(kit.player.songReads.isEmpty())
        kit.camp.attach(kit.player)
        wait(Camp.HEARTBEAT_MS + 3_000)
        assertEquals(listOf(tinRoof.path, copperMoon.path, reedSong.path), kit.player.songReads.map { it.second })
    }

    @Test
    fun `a Timeline host whose player goes while a song's read fails drops no song and reads it again once its player is back tl2b council 1 Grok review`() = runTest {
        val net = unread()
        val kit = net["kit"]
        kit.player.songFails += tinRoof.path to 2
        wait(400)
        kit.camp.attach(null)
        wait(Camp.HEARTBEAT_MS + 2_000)
        assertNotNull(kit.camp.timeline!!.entries.firstOrNull { it.card == ferry && it.hash == null }, "not dropped")
        kit.camp.attach(kit.player)
        wait(Camp.HEARTBEAT_MS + 3_000)
        assertEquals(listOf("h-bell", "h-ferry", "h-tin", "h-copper", "h-reed"), kit.view.state!!.next.map { it.hash })
    }

    @Test
    fun `a Timeline host whose player is replaced while a song's read fails reads it from the new one at once with no send needed tl2b council 2 Grok P2`() = runTest {
        val net = unread()
        val kit = net["kit"]
        kit.player.songFails += tinRoof.path to 2
        wait(400)
        val again = FakePlayer({ currentTime }).apply {
            songs = kit.player.songs
            mine = kit.player.mine
            now = kit.player.now
        }
        kit.camp.attach(null)
        kit.camp.attach(again)
        wait(3_000)
        assertEquals(listOf(tinRoof.path, copperMoon.path, reedSong.path), again.songReads.map { it.second })
        assertEquals(listOf("h-bell", "h-ferry", "h-tin", "h-copper", "h-reed"), kit.view.state!!.next.map { it.hash })
    }

    @Test
    fun `a move held for a song not hashed yet has its read at once the read under way let go 14_2 tl2b`() = runTest {
        val net = unread(readMs = 3_000)
        val kit = net["kit"]
        wait(500)
        val line = kit.camp.timeline!!
        val reed = line.entries.first { it.card == lantern && it.hash == null }.id
        kit.camp.putLine(line.apply(Timeline.Command.Pick(Timeline.Tapped("s-kit", 1), null, reed), kit.camp.serverNow()!!, 0), emptyMap())
        wait(4_000)
        assertEquals(listOf(tinRoof.path, reedSong.path), kit.player.songReads.map { it.second })
        assertEquals(500L, kit.player.songReads[1].first - kit.player.songReads[0].first, "at once")
        assertEquals("h-reed", campPlace(kit.view.state!!, kit.camp.serverNow()!!)!!.hash)
    }

    @Test
    fun `a Timeline host takes no member's length that ends its song ahead of the live place or names a later song and none from a member stepped out section 7 tl2b 1b`() = runTest {
        val net = camped(v43 = setOf("kit", "auk"))
        net["wren"].camp.leave(handTo = "f-kit")
        wait(1_000)
        val kit = net["kit"]
        val auk = kit.state.friends.first { it.id == "f-auk" }
        val shown = net.states("auk").last()
        fun live() = campPlace(kit.view.state!!, kit.camp.serverNow()!!)!!
        suspend fun told(id: Long, ms: Long, n: Int) = kit.camp.received(auk, Message.CampSignal("dl-$n", 0, camp(net), CampSignalType.HERE, length = Timeline.Command.Length(id, ms)))
        told(shown.c!!, live().positionMs + 10_000, 1)
        told(shown.next.first().id!!, 1_000, 2)
        wait(1_000)
        assertEquals(lantern.durationMs, kit.view.state!!.song!!.durationMs)
        assertEquals(bell.durationMs, kit.view.state!!.next.first().song.durationMs)
        assertTrue(net["auk"].camp.stepOut(StepOut.PAUSED))
        wait(1_000)
        told(shown.c, live().positionMs, 3)
        wait(1_000)
        assertEquals("h-lantern", live().hash)
        assertEquals(lantern.durationMs, kit.view.state!!.song!!.durationMs)
    }

    @Test
    fun `an Ask to join Camp taken over after its host went quiet asks the new host and an Invite only one invites no one new cf2`() = runTest {
        val net = camped(listOf("kit", "auk"), settings = CampSettings(join = CampJoin.FREE))
        net["wren"].camp.changeRules(CampSettings(join = CampJoin.ASK))
        wait(1_000)
        net["wren"].link.online = false
        wait(61_000)
        val kit = net["kit"]
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        val rook = net["rook"]
        assertEquals(listOf("f-kit"), rook.view.invites.map { it.hostId })
        assertEquals(CampJoin.ASK, rook.view.invites.single().join)
        assertTrue(net.signals(CampSignalType.INVITE).none { it.from == "kit" && it.to == "auk" }, "no member is invited again")
        assertTrue(rook.camp.join(camp(net)))
        runCurrent()
        assertEquals(listOf("rook"), kit.view.knocks.map { it.name })
        kit.camp.letIn("f-rook", true)
        wait(2_000)
        assertEquals(CampPhase.LISTENING, rook.view.phase)
        // Invite only: the new host invites only its old host back.
        val closed = camped(listOf("kit"))
        assertTrue(closed["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertEquals(listOf("wren"), closed.signals(CampSignalType.INVITE).filter { it.from == "kit" }.map { it.to })
    }

    @Test
    fun `the host invites a friend while its Camp runs in any way in its view lists who has an invite and no member can invite cj1`() = runTest {
        val net = Net(this, listOf("wren", "kit", "juniper", "moss", "rook"), old = setOf("rook"), v43 = setOf("wren", "kit", "juniper", "moss"))
        val host = net["wren"]
        host.player.now = playing
        assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        assertEquals(setOf("f-kit"), host.view.invitedFriends)
        assertTrue(net["kit"].camp.join(camp(net)))
        wait(2_000)
        // Juniper, invited now, gets the invite with a wake-up and joins at once.
        assertTrue(host.camp.invite("f-juniper"))
        runCurrent()
        val juniper = net.signals(CampSignalType.INVITE, to = "juniper").single()
        assertTrue(juniper.wake)
        assertEquals(lantern, (juniper.message as Message.CampSignal).song)
        assertEquals(setOf("f-kit", "f-juniper"), host.view.invitedFriends)
        assertTrue(net["juniper"].camp.join(camp(net)))
        wait(2_000)
        assertEquals(CampPhase.LISTENING, net["juniper"].view.phase)
        // A member invites no one, nor does its view list anyone; Rook's KJB (before 4.2) cannot join.
        assertFalse(net["kit"].camp.invite("f-moss"))
        assertFalse(host.camp.invite("f-rook"))
        runCurrent()
        assertTrue(net.signals(CampSignalType.INVITE, to = "moss").isEmpty())
        assertTrue(net["kit"].view.invitedFriends.isEmpty())
        // An invite the server never took is no invite: Moss stays to invite again (Grok review, cj1).
        host.link.online = false
        assertFalse(host.camp.invite("f-moss"))
        assertEquals(setOf("f-kit", "f-juniper"), host.view.invitedFriends)
        host.link.online = true
        assertTrue(host.camp.invite("f-moss"))
        assertEquals(setOf("f-kit", "f-juniper", "f-moss"), host.view.invitedFriends)
        // An Ask to join Camp: its open invite went to every friend whose KJB can join; one invited by name joins without asking.
        val open = Net(this, listOf("wren", "kit", "rook"), old = setOf("rook"), v43 = setOf("wren", "kit"))
        open["wren"].player.now = playing
        assertTrue(open["wren"].camp.start(emptyList(), CampSettings(join = CampJoin.ASK)))
        runCurrent()
        assertEquals(setOf("f-kit"), open["wren"].view.invitedFriends)
        assertTrue(open["wren"].camp.invite("f-kit"))
        runCurrent()
        assertTrue(open["kit"].camp.join(camp(open)))
        wait(2_000)
        assertTrue(open["wren"].view.knocks.isEmpty())
        assertEquals(CampPhase.LISTENING, open["kit"].view.phase)
    }

    @Test
    fun `the host and a member of an open Camp name it for their now never one Invite only nor before the join is in cj1`() = runTest {
        val net = Net(this, listOf("wren", "kit", "juniper"), v43 = setOf("wren", "kit", "juniper"))
        val host = net["wren"]
        host.player.now = playing
        assertTrue(host.camp.start(emptyList(), CampSettings(join = CampJoin.ASK)))
        runCurrent()
        assertEquals(camp(net), host.camp.openCampId())
        // Asking: not in it yet.
        assertTrue(net["kit"].camp.join(camp(net)))
        runCurrent()
        assertNull(net["kit"].camp.openCampId())
        host.camp.letIn("f-kit", true)
        wait(2_000)
        assertEquals(camp(net), net["kit"].camp.openCampId())
        assertNull(net["juniper"].camp.openCampId(), "only invited")
        // Turned Invite only: no longer, on both phones once the state came.
        host.camp.changeRules(CampSettings(join = CampJoin.INVITE))
        wait(1_000)
        assertNull(host.camp.openCampId())
        assertNull(net["kit"].camp.openCampId())
        // Left, it is not theirs to name.
        host.camp.changeRules(CampSettings(join = CampJoin.FREE))
        wait(1_000)
        assertEquals(camp(net), net["kit"].camp.openCampId())
        net["kit"].camp.leave()
        runCurrent()
        assertNull(net["kit"].camp.openCampId())
    }

    @Test
    fun `a member playing the Camp's file of a song tells friends it as the Camp's song and none of its other paths nor once out cj1`() = runTest {
        val net = camped(listOf("kit"))
        val kit = net["kit"]
        // Kit's copies came from the host: no song of the library, a file of the Camp's own.
        kit.files.here["h-lantern"] = SongRef("$SONG_FILE_SCHEME://file-lantern")
        kit.files.here["h-bell"] = SongRef("/storage/emulated/0/Music/kjb/Kit Calloway - Brass Bell.mp3")
        assertEquals(lantern, kit.camp.playingSong("$SONG_FILE_SCHEME://file-lantern"))
        assertEquals(bell, kit.camp.playingSong("/storage/emulated/0/Music/kjb/Kit Calloway - Brass Bell.mp3"), "the next song, as the player moves on first")
        assertNull(kit.camp.playingSong("$SONG_FILE_SCHEME://file-other"))
        kit.camp.leave()
        runCurrent()
        assertNull(kit.camp.playingSong("$SONG_FILE_SCHEME://file-lantern"))
    }

    // Controllers (cm1, item 3)

    @Test
    fun `the host lets a member control and takes it back their Next and their songs go through the others still ask cm1`() = runTest {
        // A 4.2.0 member, which sends no control and was never one who controls, is in no Camp of 4.4 (ss1).
        val net = camped(listOf("kit", "moss"), v43 = setOf("wren", "kit", "moss"))
        val host = net["wren"]
        val tinRoof = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")
        net["wren"].player.mine = net["wren"].player.mine + ("h-tin" to SongRef("/storage/emulated/0/Music/Mine/Tin Roof.mp3"))
        listOf("kit", "moss").forEach { net[it].player.songs = mapOf(tinRoof.path to CampSong(ferry, "h-tin")) }
        assertTrue(host.camp.letControl("f-kit", true))
        wait(1_000)
        assertTrue(net.listed("kit").controls)
        assertFalse(net.listed("moss").controls)
        assertTrue(net.states("moss").last().members.single { it.name == "kit" }.controls)
        assertTrue(campControls(net["kit"].view.state, "s-kit"))
        assertFalse(campControls(net["moss"].view.state, "s-moss"))
        // Kit's Next and its song go through; Moss's Next is not sent, and its song is not let in.
        net["kit"].camp.control(CampAction.NEXT)
        net["moss"].camp.control(CampAction.NEXT)
        advanceTimeBy(200)
        assertEquals("h-bell", host.view.state!!.hash, "one Next")
        assertTrue(net["kit"].camp.add(listOf(tinRoof)))
        assertFalse(net["moss"].camp.add(listOf(tinRoof)))
        runCurrent()
        assertEquals(listOf("h-tin", "h-ferry"), host.view.state!!.next.map { it.hash })
        // Taken back: Kit asks like the others; a control sent before its state came is not taken either.
        assertTrue(host.camp.letControl("f-kit", false))
        host.camp.received(net["wren"].state.friends.first { it.id == "f-kit" }, Message.CampSignal("c1", 1, camp(net), CampSignalType.CONTROL, action = CampAction.NEXT))
        wait(1_000)
        assertFalse(net.listed("kit").controls)
        assertFalse(campControls(net["kit"].view.state, "s-kit"))
        assertEquals("h-bell", host.view.state!!.hash)
    }

    @Test
    fun `one who controls still does after a hand-over and Everyone controls lets everyone as before cm1`() = runTest {
        val net = camped(listOf("kit", "moss"), v43 = setOf("wren", "kit", "moss"))
        assertTrue(net["wren"].camp.letControl("f-moss", true))
        wait(1_000)
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, net["kit"].view.phase)
        assertTrue(net.states("moss").last().members.single { it.name == "moss" }.controls)
        assertTrue(campControls(Message.CampState("s", 0, "c", 1, 1, 0, true, lantern, "h", control = CampControl.EVERYONE), "s-rook"))
        assertFalse(campControls(null, "s-rook"))
    }

    // A tap on a song of the Camp queue (pk1)

    /** Wren hosts Kit and Moss, all on 4.3, Brass Bell twice in its queue (Bell, Ferry, Bell), and lets Kit control. */
    private suspend fun TestScope.picking(): Net {
        val net = camped(listOf("kit", "moss"), v43 = setOf("wren", "kit", "moss"), now = playing.copy(next = playing.next + CampSong(bell, "h-bell")))
        assertTrue(net["wren"].camp.letControl("f-kit", true))
        wait(1_000)
        assertEquals(listOf("h-bell", "h-ferry", "h-bell"), net.states("kit").last().next.map { it.hash })
        return net
    }

    @Test
    fun `a member who controls taps the second of a song queued twice it plays at once on their phone the host plays that one and its state takes over pk1`() = runTest {
        val net = picking()
        val kit = net["kit"]
        val seq = kit.view.state!!.seq
        assertTrue(campQueueTaps(kit.view, kit.state))
        // The second Brass Bell: none of it after it.
        assertTrue(kit.camp.pick("h-bell", 0))
        // Before the host heard it: the second Brass Bell from its start, nothing after it, and the host's seq kept.
        assertEquals(CampPlace(0, bell, "h-bell", 0, SERVER + currentTime), campPlace(kit.view.state!!, kit.camp.serverNow()!!))
        assertEquals(emptyList<CampSong>(), kit.view.state!!.next)
        assertEquals(seq, kit.view.state!!.seq)
        runCurrent()
        val pick = net.signals(CampSignalType.PICK).single()
        assertEquals("wren", pick.to)
        assertEquals("h-bell" to 0, (pick.message as Message.CampSignal).let { it.hash to it.nth })
        assertEquals("h-bell" to emptyList<CampSong>(), net["wren"].view.state!!.let { it.hash to it.next })
        advanceTimeBy(Camp.COALESCE_MS + 50)
        runCurrent()
        assertEquals(net.states("kit").last().copy(moved = null), kit.view.state)
        assertEquals(emptyList<CampSong>(), kit.view.state!!.next, "the host plays the second one, nothing after it")
        assertEquals("h-bell", campPlace(net.states("moss").last(), net["moss"].camp.serverNow()!!)!!.hash)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals("h-bell", campPlace(kit.view.state!!, kit.camp.serverNow()!!)!!.hash, "no roll back")
    }

    @Test
    fun `a member not let control or whose host is on 4_2_0 has no tap on the Camp queue and sends nothing pk1`() = runTest {
        val net = picking()
        val moss = net["moss"]
        val shown = moss.view.state
        assertFalse(campQueueTaps(moss.view, moss.state))
        assertFalse(moss.camp.pick("h-bell", 0))
        assertEquals(shown, moss.view.state)
        assertTrue(campQueueTaps(net["wren"].view, net["wren"].state), "the host's own")
        // Everyone controls, the host's KJB read as 4.2.0 once in the Camp (a 4.4 phone joins no host before 4.4, ss1): its
        // rows stay as they were and nothing goes, as 4.2.0 cannot open a PICK.
        val old = camped(listOf("kit"), settings = CampSettings(CampControl.EVERYONE))
        old.relevel("wren", Messages.FILE_LEVEL)
        val kit = old["kit"]
        assertTrue(campControls(kit.view.state, "s-kit"))
        assertFalse(campQueueTaps(kit.view, kit.state))
        val before = kit.view.state
        assertFalse(kit.camp.pick("h-bell", 0))
        assertEquals(before, kit.view.state)
        runCurrent()
        assertEquals(0, net.signals(CampSignalType.PICK).size + old.signals(CampSignalType.PICK).size)
    }

    @Test
    fun `the host plays no pick of a member not let control nor of a song its Camp does not have next pk1`() = runTest {
        val net = picking()
        val host = net["wren"]
        fun from(name: String) = host.state.friends.first { it.id == "f-$name" }
        val ids = host.view.state!!.next.associate { it.hash to it.id }
        fun pick(hash: String, nth: Int) = Message.CampSignal("p-$hash-$nth", 1, camp(net), CampSignalType.PICK, hash = hash, nth = nth, entry = ids[hash].takeIf { nth == 0 })
        host.camp.received(from("moss"), pick("h-bell", 0))
        host.camp.received(from("kit"), pick("h-bell", 2))
        host.camp.received(from("kit"), pick("h-tin", 0))
        // Taken back: Kit's pick sent before its state came is not played either.
        assertTrue(host.camp.letControl("f-kit", false))
        host.camp.received(from("kit"), pick("h-ferry", 0))
        wait(1_000)
        assertEquals("h-lantern", host.view.state!!.hash)
        // Let control again, Kit's pick plays.
        assertTrue(host.camp.letControl("f-kit", true))
        host.camp.received(from("kit"), pick("h-ferry", 0))
        runCurrent()
        assertEquals("h-ferry", host.view.state!!.hash)
    }

    @Test
    fun `a pick of the second of a song queued twice still plays that one once the first started playing before the host heard it pk1 Grok review`() = runTest {
        val net = picking()
        val host = net["wren"]
        val kit = net["kit"]
        // The first Brass Bell came to play on the host as Kit tapped the second; the state saying so had not reached Kit.
        kit.link.online = false
        host.camp.control(CampAction.NEXT)
        wait(Camp.COALESCE_MS + 50)
        assertEquals(listOf("h-ferry", "h-bell"), host.view.state!!.next.map { it.hash })
        assertEquals(listOf("h-bell", "h-ferry", "h-bell"), kit.view.state!!.next.map { it.hash })
        kit.link.online = true
        // The second Brass Bell as Kit's queue shows it: none of it after it.
        assertTrue(kit.camp.pick("h-bell", 0))
        assertEquals(emptyList<CampSong>(), kit.view.state!!.next)
        wait(1_000)
        assertEquals("h-bell" to emptyList<CampSong>(), host.view.state!!.let { it.hash to it.next })
        assertEquals(emptyList<CampSong>(), kit.view.state!!.next)
    }

    @Test
    fun `a member's pick no state confirms rolls back after the longest hold and one whose post is not answered at once pk1 tl2a`() = runTest {
        val net = picking()
        val kit = net["kit"]
        val before = kit.view.state
        net["wren"].link.online = false
        assertTrue(kit.camp.pick("h-ferry", 0))
        assertEquals("h-ferry", campPlace(kit.view.state!!, kit.camp.serverNow()!!)!!.hash)
        advanceTimeBy(Camp.HASH_STUCK_MS + Camp.GUESS_MS - 200)
        runCurrent()
        assertEquals("h-ferry", campPlace(kit.view.state!!, kit.camp.serverNow()!!)!!.hash)
        advanceTimeBy(400)
        runCurrent()
        assertEquals(before, kit.view.state, "rolled back")
        kit.link.online = false
        assertFalse(kit.camp.pick("h-ferry", 0))
        assertEquals(before, kit.view.state)
        // Not sent, so no double tap's first: a tap again goes at once (Grok review).
        kit.link.online = true
        assertTrue(kit.camp.pick("h-ferry", 0))
    }

    @Test
    fun `a double tap on a queued song sends one pick and a tap a second on sends again pk1`() = runTest {
        val net = picking()
        val kit = net["kit"]
        // The first Brass Bell (one more after it); the second tap would find the other one.
        assertTrue(kit.camp.pick("h-bell", 1))
        assertFalse(kit.camp.pick("h-bell", 0), "the second tap of a double tap")
        runCurrent()
        assertEquals(listOf("h-bell" to 1), net.signals(CampSignalType.PICK).map { (it.message as Message.CampSignal).let { pick -> pick.hash to pick.nth } })
        assertEquals(listOf("h-ferry", "h-bell"), net["wren"].view.state!!.next.map { it.hash })
        wait(1_000)
        assertTrue(kit.camp.pick("h-bell", 0))
        runCurrent()
        assertEquals(2, net.signals(CampSignalType.PICK).size)
        assertEquals(emptyList<CampSong>(), net["wren"].view.state!!.next)
    }

    @Test
    fun `a host on a handed-over timeline taps a queued song and the Camp plays it from its start the songs before it passed over pk1`() = runTest {
        val net = picking()
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        val kit = net["kit"]
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        assertFalse(kit.view.ownQueue)
        assertTrue(campQueueTaps(kit.view, kit.state))
        assertTrue(kit.camp.pick("h-bell", 0))
        wait(1_000)
        val state = net.states("moss").last().rebased(kit.camp.serverNow()!!)
        assertEquals("h-bell", state.hash)
        assertTrue(state.positionMs < 2_000)
        assertEquals(emptyList<CampSong>(), state.next)
        assertEquals(emptyList<Pair<String, Int>>(), kit.player.picks)
    }

    // A member asks the host to invite a friend (F1, level 6)

    /** Wren hosts an Invite only Camp with [settings] for Kit; Auk and Rook, everyone's friends, are not in it; each at its [levels] (F1); [iphones] pass RESUME_GAP_MS. */
    private suspend fun TestScope.bringing(settings: CampSettings = CampSettings(), levels: Map<String, Int> = emptyMap(), iphones: Set<String> = emptySet()): Net {
        val net = Net(this, listOf("wren", "kit", "auk", "rook"), v43 = setOf("wren", "kit", "auk", "rook"), levels = levels, iphones = iphones)
        net["wren"].player.now = playing
        assertTrue(net["wren"].camp.start(listOf("f-kit"), settings))
        runCurrent()
        assertTrue(net["kit"].camp.join(camp(net)))
        wait(2_000)
        return net
    }

    /** [from]'s ask to Wren to invite [who], as any phone could send it, whatever [from]'s own Camp says (F1). */
    private suspend fun Net.bring(from: String, who: String) {
        val campId = this["wren"].view.campId
        this[from].link.post("f-wren") { id, at -> Message.CampSignal(id, at, campId, CampSignalType.BRING, who = who) }
    }

    @Test
    fun `a member asks the host to invite a friend the host acks it naming them and asks its owner and Invite sends the host's own invite the member told nothing more F1`() = runTest {
        val net = bringing()
        val host = net["wren"]
        val kit = net["kit"]
        val before = net.sent.size
        assertTrue(campBrings(kit.view, kit.state))
        kit.camp.bring(listOf("f-auk"))
        runCurrent()
        val ask = net.signals(CampSignalType.BRING).single()
        assertEquals("wren", ask.to)
        assertEquals("s-auk", (ask.message as Message.CampSignal).who)
        assertEquals("s-auk", (net.signals(CampSignalType.HEARD, to = "kit").single().message as Message.CampSignal).who)
        assertNull((net.signals(CampSignalType.HEARD, to = "kit").single().message as Message.CampSignal).code)
        assertEquals(setOf("s-auk"), kit.view.brought)
        assertEquals(listOf<CampSaid>(CampSaid.Asked("wren")), kit.said.filterIsInstance<CampSaid.Asked>())
        assertEquals(listOf(CampBring("f-kit", "kit", "f-auk", "auk")), host.view.brings)
        assertTrue(net.sent.none { it.to == "auk" }, "nothing goes to Auk before the host's Invite")
        // Auk asked for already: no second ask goes.
        kit.camp.bring(listOf("f-auk"))
        runCurrent()
        assertEquals(1, net.signals(CampSignalType.BRING).size)
        assertTrue(host.camp.answerBring("f-auk", true))
        runCurrent()
        assertTrue(host.view.brings.isEmpty())
        assertTrue(net.signals(CampSignalType.INVITE, to = "auk").single().wake)
        assertEquals("f-wren", net["auk"].view.invites.single().hostId, "the host's own invite, naming no one else")
        assertTrue(net["auk"].camp.join(camp(net)))
        wait(2_000)
        assertEquals(listOf("kit", "auk"), host.view.state!!.members.map { it.name })
        // Kit heard only the ack and the Camp's states.
        assertEquals(listOf(CampSignalType.HEARD), net.sent.drop(before).filter { it.to == "kit" }.mapNotNull { (it.message as? Message.CampSignal)?.type })
    }

    @Test
    fun `Friends can invite sends the host's invite at once and says who invited whom nothing with no song playing and off Not now sends nothing F1`() = runTest {
        val on = bringing(CampSettings(membersInvite = true))
        assertTrue(on["wren"].view.state!!.membersInvite)
        assertTrue(on.states("kit").last().membersInvite)
        on["kit"].camp.bring(listOf("f-auk"))
        runCurrent()
        assertEquals(1, on.signals(CampSignalType.INVITE, to = "auk").size)
        assertTrue(CampSaid.Brought("kit", "auk") in on["wren"].said)
        assertTrue(on["wren"].view.brings.isEmpty())
        // A book plays: an invite carries the Camp's song, so none goes, nothing is said, and the ask is spent.
        val book = bringing(CampSettings(membersInvite = true))
        book["wren"].camp.putView(book["wren"].view.copy(state = book["wren"].view.state!!.copy(song = null)))
        book["kit"].camp.bring(listOf("f-auk"))
        runCurrent()
        assertEquals(setOf("s-auk"), book["kit"].view.brought)
        assertTrue(book.signals(CampSignalType.INVITE, to = "auk").isEmpty())
        assertTrue(book["wren"].said.none { it is CampSaid.Brought })
        assertTrue(book["wren"].view.brings.isEmpty())
        // Off: Not now sends nothing, and the ask is gone.
        val off = bringing()
        off["kit"].camp.bring(listOf("f-auk"))
        runCurrent()
        assertEquals(1, off["wren"].view.brings.size)
        assertTrue(off["wren"].camp.answerBring("f-auk", false))
        runCurrent()
        assertTrue(off["wren"].view.brings.isEmpty())
        assertTrue(off.signals(CampSignalType.INVITE, to = "auk").isEmpty())
    }

    @Test
    fun `the host acks an ask before it looks at its own friends and every refusal after is silent for no friend of its a KJB before 4_4 one in the Camp or invited F1`() = runTest {
        val net = bringing(levels = mapOf("rook" to Messages.LYRICS_LEVEL))
        val host = net["wren"]
        net.bring("kit", "AAECAwQFBgcICQoLDA0ODw")
        net.bring("kit", "s-rook")
        net.bring("kit", "s-kit")
        host.camp.invite("f-auk")
        runCurrent()
        net.bring("kit", "s-auk")
        runCurrent()
        assertEquals(listOf("AAECAwQFBgcICQoLDA0ODw", "s-rook", "s-kit", "s-auk"), net.signals(CampSignalType.HEARD, to = "kit").map { (it.message as Message.CampSignal).who })
        assertTrue(host.view.brings.isEmpty())
        assertEquals(1, net.signals(CampSignalType.INVITE, to = "auk").size, "the host's own invite only")
        assertTrue(net.signals(CampSignalType.INVITE, to = "rook").isEmpty())
        // An ask with no one in it reads as one (a hostile one holds no mailbox): no ack, nothing.
        net["kit"].link.post("f-wren") { id, at -> Message.CampSignal(id, at, camp(net), CampSignalType.BRING) }
        runCurrent()
        assertEquals(4, net.signals(CampSignalType.HEARD, to = "kit").size)
    }

    @Test
    fun `a full Camp acks and counts no ask a member asks no one in it and an Invite it has no room for by then sends nothing and says so F1`() = runTest {
        val members = listOf("kit", "rook", "juniper", "bramble", "fennel", "quill", "sable", "thistle", "moss")
        val net = Net(this, listOf("wren") + members + "auk")
        val host = net["wren"]
        host.player.now = playing
        assertTrue(host.camp.start(members.map { "f-$it" }, CampSettings()))
        runCurrent()
        members.dropLast(1).forEach { net[it].camp.join(camp(net)) }
        wait(2_000)
        net["kit"].camp.bring(listOf("f-auk"))
        runCurrent()
        assertEquals(1, host.view.brings.size)
        net["moss"].camp.join(camp(net))
        wait(2_000)
        assertEquals(9, host.view.state!!.members.size)
        assertFalse(host.camp.answerBring("f-auk", true), "full")
        runCurrent()
        assertTrue(host.view.brings.isEmpty())
        assertTrue(net.signals(CampSignalType.INVITE, to = "auk").isEmpty())
        // Full: a member asks no one, and an ask that comes anyway is neither acked nor counted.
        net["juniper"].camp.bring(listOf("f-auk"))
        runCurrent()
        assertEquals(1, net.signals(CampSignalType.BRING).size, "Kit's only")
        listOf("s-one", "s-two", "s-three", "s-four", "s-five").forEach { net.bring("juniper", it.padEnd(22, 'x')) }
        runCurrent()
        assertTrue(net.signals(CampSignalType.HEARD, to = "juniper").isEmpty())
        assertTrue(net["moss"].camp.leave())
        wait(2_000)
        listOf("s-one", "s-two", "s-three", "s-four", "s-five").forEach { net.bring("juniper", it.padEnd(22, 'x')) }
        runCurrent()
        assertEquals(5, net.signals(CampSignalType.HEARD, to = "juniper").size, "none of the five counted while full")
    }

    @Test
    fun `five asks a member in a Camp one a friend counted once acked a lost one costing nothing a repeat acked again and never twice and a mode switch keeps the count F1`() = runTest {
        val net = bringing()
        val host = net["wren"]
        val kit = net["kit"]
        // The host's phone is away: sent, never acked, so Auk is still to ask for.
        host.link.online = false
        kit.camp.bring(listOf("f-auk"))
        runCurrent()
        assertTrue(kit.view.brought.isEmpty())
        assertTrue(kit.said.none { it is CampSaid.Asked })
        host.link.online = true
        kit.camp.bring(listOf("f-auk"))
        runCurrent()
        assertEquals(setOf("s-auk"), kit.view.brought)
        // Four more acked; a sixth none; Auk again acked again, listed once, and still one of the five.
        val more = listOf("s-one", "s-two", "s-three", "s-four").map { it.padEnd(22, 'x') }
        more.forEach { net.bring("kit", it) }
        net.bring("kit", "s-six".padEnd(22, 'x'))
        net.bring("kit", "s-auk")
        runCurrent()
        assertEquals(listOf("s-auk") + more + "s-auk", net.signals(CampSignalType.HEARD, to = "kit").map { (it.message as Message.CampSignal).who })
        assertEquals(setOf("s-auk") + more, kit.view.brought)
        assertEquals(5, kit.said.count { it is CampSaid.Asked }, "Asked once each, never for a repeat")
        assertEquals(0, campBringRoom(kit.view))
        assertEquals(1, host.view.brings.size)
        // Kit asks no more.
        kit.camp.bring(listOf("f-rook"))
        runCurrent()
        assertTrue(net.signals(CampSignalType.BRING).none { (it.message as Message.CampSignal).who == "s-rook" })
        // Ask to join refuses an ask with no ack; back to Invite only, the listed ask is gone and the count stays.
        host.camp.changeRules(CampSettings(join = CampJoin.ASK))
        runCurrent()
        assertTrue(host.view.brings.isEmpty())
        net.bring("kit", "s-one".padEnd(22, 'x'))
        runCurrent()
        assertEquals(6, net.signals(CampSignalType.HEARD, to = "kit").size)
        host.camp.changeRules(CampSettings())
        runCurrent()
        net.bring("kit", "s-seven".padEnd(22, 'x'))
        net.bring("kit", "s-one".padEnd(22, 'x'))
        runCurrent()
        assertEquals("s-one".padEnd(22, 'x'), (net.signals(CampSignalType.HEARD, to = "kit").drop(6).single().message as Message.CampSignal).who)
    }

    @Test
    fun `a member asks only a host on 4_6 in an Invite only Camp and a host acks no KJB before 4_6 so a 4_5 phone never gets either signal F1`() = runTest {
        val old = bringing(levels = mapOf("wren" to Messages.SOCIAL_LEVEL))
        assertFalse(campBrings(old["kit"].view, old["kit"].state))
        old["kit"].camp.bring(listOf("f-auk"))
        runCurrent()
        assertTrue(old.signals(CampSignalType.BRING).isEmpty())
        // A 4.5 member's ask, as a newer phone could send it: no ack, nothing listed.
        val net = bringing(levels = mapOf("kit" to Messages.SOCIAL_LEVEL))
        net.bring("kit", "s-auk")
        runCurrent()
        assertTrue(net.signals(CampSignalType.HEARD).isEmpty())
        assertTrue(net["wren"].view.brings.isEmpty())
        // An open Camp invited every friend who can join: no ask goes, and one that comes is neither acked nor listed.
        val open = bringing()
        open["wren"].camp.changeRules(CampSettings(join = CampJoin.ASK))
        wait(1_000)
        assertFalse(campBrings(open["kit"].view, open["kit"].state))
        open["kit"].camp.bring(listOf("f-auk"))
        runCurrent()
        assertTrue(open.signals(CampSignalType.BRING).isEmpty())
        open.bring("kit", "s-auk")
        runCurrent()
        assertTrue(open.signals(CampSignalType.HEARD).isEmpty())
        assertTrue(open["wren"].view.brings.isEmpty())
        assertEquals(1, open.signals(CampSignalType.INVITE, to = "auk").size, "Auk's open invite only")
    }

    @Test
    fun `asks end as the member leaves or the Camp ends on both phones the host counts a member's asks for the whole Camp a rejoin too and a new Camp counts afresh F1`() = runTest {
        val net = bringing()
        val host = net["wren"]
        val kit = net["kit"]
        kit.camp.bring(listOf("f-auk"))
        runCurrent()
        assertEquals(setOf("s-auk"), kit.view.brought)
        assertEquals(1, host.view.brings.size)
        kit.camp.leave()
        runCurrent()
        assertTrue(kit.view.brought.isEmpty())
        assertTrue(host.view.brings.isEmpty())
        assertTrue(kit.camp.join(camp(net)))
        wait(2_000)
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertTrue(kit.view.brought.isEmpty())
        // Auk asked for again this Camp is acked again, never listed again; Rook is new.
        kit.camp.bring(listOf("f-auk", "f-rook"))
        runCurrent()
        assertEquals(setOf("s-auk", "s-rook"), kit.view.brought)
        assertEquals(listOf("f-rook"), host.view.brings.map { it.friendId })
        host.camp.end()
        runCurrent()
        assertEquals(CampPhase.ENDED, kit.view.phase)
        assertTrue(kit.view.brought.isEmpty())
        assertTrue(host.view.brings.isEmpty())
        // Wren's next Camp: Kit's asks count from none.
        assertTrue(host.camp.start(listOf("f-kit"), CampSettings()))
        runCurrent()
        assertTrue(kit.camp.join(camp(net)))
        wait(2_000)
        kit.camp.bring(listOf("f-auk"))
        runCurrent()
        assertEquals(listOf("f-auk"), host.view.brings.map { it.friendId })
    }

    @Test
    fun `only the host's ack counts and only a member's ask is heard and a member who takes the Camp over hosts with no asks F1`() = runTest {
        val net = bringing()
        val host = net["wren"]
        val kit = net["kit"]
        // Auk is in no Camp of Wren's: no ack.
        net.bring("auk", "s-rook")
        runCurrent()
        assertTrue(net.signals(CampSignalType.HEARD).isEmpty())
        // An ack from Auk, no host of Kit's, is dropped; the host's counts.
        net["auk"].link.post("f-kit") { id, at -> Message.CampSignal(id, at, camp(net), CampSignalType.HEARD, who = "s-auk") }
        runCurrent()
        assertTrue(kit.view.brought.isEmpty())
        assertTrue(kit.said.none { it is CampSaid.Asked })
        host.link.post("f-kit") { id, at -> Message.CampSignal(id, at, camp(net), CampSignalType.HEARD, who = "s-auk") }
        runCurrent()
        assertEquals(setOf("s-auk"), kit.view.brought)
        // An ask to a phone that only listens is no host's: nothing.
        net["auk"].link.post("f-kit") { id, at -> Message.CampSignal(id, at, camp(net), CampSignalType.BRING, who = "s-rook") }
        runCurrent()
        assertTrue(net.signals(CampSignalType.HEARD, to = "auk").isEmpty())
        assertTrue(host.camp.leave("f-kit"))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        assertTrue(kit.view.brought.isEmpty())
        assertTrue(kit.view.brings.isEmpty())
    }

    @Test
    fun `a member that took the Camp over and steps back drops the asks it heard as host and hosting it again counts them afresh F1`() = runTest {
        val net = camped()
        val kit = net["kit"]
        net["wren"].link.online = false
        advanceTimeBy(Camp.HAND_OVER_MS + 2_000)
        runCurrent()
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        val campId = kit.view.campId
        net["auk"].link.post("f-kit") { id, at -> Message.CampSignal(id, at, campId, CampSignalType.BRING, who = "s-rook") }
        runCurrent()
        assertEquals(listOf("f-rook"), kit.view.brings.map { it.friendId })
        net["wren"].link.online = true
        net["wren"].camp.changed(player = false)
        advanceTimeBy(Camp.COALESCE_MS + 100)
        runCurrent()
        assertEquals(CampPhase.LISTENING, kit.view.phase)
        assertTrue(kit.view.brings.isEmpty())
        net["wren"].link.online = false
        advanceTimeBy(Camp.HAND_OVER_MS + 2_000)
        runCurrent()
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        net["auk"].link.post("f-kit") { id, at -> Message.CampSignal(id, at, campId, CampSignalType.BRING, who = "s-rook") }
        runCurrent()
        assertEquals(listOf("f-rook"), kit.view.brings.map { it.friendId })
    }

    @Test
    fun `an ask whose ack is still on its way as its member leaves is counted and acked never listed or invited F1 council r1`() = runTest {
        for (settings in listOf(CampSettings(), CampSettings(membersInvite = true))) {
            val net = bringing(settings)
            val host = net["wren"]
            host.link.slowTo["f-kit"] = 5_000
            net["kit"].camp.bring(listOf("f-auk"))
            runCurrent()
            assertTrue(net["kit"].camp.leave())
            runCurrent()
            assertEquals(CampPhase.HOSTING, host.view.phase)
            wait(6_000)
            assertEquals(1, net.signals(CampSignalType.HEARD, to = "kit").size)
            assertTrue(host.view.brings.isEmpty())
            assertTrue(net.signals(CampSignalType.INVITE, to = "auk").isEmpty())
            assertTrue(host.said.none { it is CampSaid.Brought })
        }
    }

    @Test
    fun `acks past five from a host leave a member no room never less and its Ask sends nothing F1 council r1`() = runTest {
        val net = bringing()
        val kit = net["kit"]
        List(Messages.CAMP_BRINGS_MAX + 1) { "s-$it".padEnd(22, 'x') }.forEach { who ->
            net["wren"].link.post("f-kit") { id, at -> Message.CampSignal(id, at, camp(net), CampSignalType.HEARD, who = who) }
        }
        runCurrent()
        assertEquals(Messages.CAMP_BRINGS_MAX + 1, kit.view.brought.size)
        assertEquals(0, campBringRoom(kit.view))
        kit.camp.bring(listOf("f-auk"))
        runCurrent()
        assertTrue(net.signals(CampSignalType.BRING).isEmpty())
    }

    @Test
    fun `Invite on an ask for a friend already invited or in the Camp sends no second invite and the ask goes F1 council r1`() = runTest {
        val net = bringing()
        val host = net["wren"]
        assertTrue(host.camp.invite("f-auk"))
        runCurrent()
        host.camp.putView(host.view.copy(brings = listOf(CampBring("f-kit", "kit", "f-auk", "auk"))))
        assertTrue(host.camp.answerBring("f-auk", true))
        runCurrent()
        assertTrue(host.view.brings.isEmpty())
        assertEquals(1, net.signals(CampSignalType.INVITE, to = "auk").size)
        assertTrue(net["auk"].camp.join(camp(net)))
        wait(2_000)
        host.camp.putView(host.view.copy(brings = listOf(CampBring("f-kit", "kit", "f-auk", "auk"))))
        assertTrue(host.camp.answerBring("f-auk", true))
        runCurrent()
        assertTrue(host.view.brings.isEmpty())
        assertEquals(1, net.signals(CampSignalType.INVITE, to = "auk").size)
    }

    @Test
    fun `the host's own invite to a friend a member asked for takes the ask off its list F1 council r1`() = runTest {
        val net = bringing()
        val host = net["wren"]
        net["kit"].camp.bring(listOf("f-auk"))
        runCurrent()
        assertEquals(listOf("f-auk"), host.view.brings.map { it.friendId })
        assertTrue(host.camp.invite("f-auk"))
        runCurrent()
        assertTrue(host.view.brings.isEmpty())
        assertFalse(host.camp.answerBring("f-auk", true))
        assertEquals(1, net.signals(CampSignalType.INVITE, to = "auk").size)
    }

    @Test
    fun `a member who takes the Camp over keeps Friends can invite as its host had it F1 council r1`() = runTest {
        val net = bringing(CampSettings(membersInvite = true))
        val kit = net["kit"]
        assertTrue(net["wren"].camp.leave("f-kit"))
        wait(2_000)
        assertEquals(CampPhase.HOSTING, kit.view.phase)
        assertTrue(kit.view.state!!.membersInvite)
    }

    /** A Huddle whose record of Kit says they are [self], as a profile of theirs would. */
    private fun kitIs(self: String?): (HuddleState) -> HuddleState = { huddle -> huddle.copy(friends = huddle.friends.map { if (it.name == "kit") it.copy(self = self) else it }) }

    private val tin = CardSong("Tin Roof", "Rook Ellery", null, 199_000)
    private val tinSong = SongRef("/storage/emulated/0/Music/Tin Roof.mp3")

    /** Wren hosts [members] (Kit and Auk unless said), none of [apart] (all unless said) a friend of another (F2), the clock samples taken. */
    private suspend fun TestScope.meeting(members: List<String> = listOf("kit", "auk"), iphones: Set<String> = emptySet(), apart: List<String> = members): Net {
        val net = camped(members, iphones = iphones)
        apart.forEach { name -> net.change(name) { it.copy(friends = it.friends.filterNot { friend -> friend.name in apart }) } }
        return net
    }

    /** The host Wren passes [from]'s friend request with [code] on to [to] (F2), as its relay does. */
    private suspend fun TestScope.meet(net: Net, to: String, from: String, code: String = "iv-s-$from.1") {
        net[to].camp.received(net.friend(to, "wren"), Message.CampSignal("meet-$code", 1, net["wren"].view.campId, CampSignalType.MEET, who = "s-$from", code = code))
        runCurrent()
    }

    private fun Phone.row(self: String): MeetState? = campMeet(view, state, view.state!!.members.single { it.self == self })

    @Test
    fun `a member's Add friend makes the request and asks the host which passes it on byte for byte without a wake-up and acks it once the post is taken F2`() = runTest {
        val net = meeting()
        val kit = net["kit"]
        assertEquals("end null", kit.link.calls.firstOrNull(), "every phone ends the requests left from before as it starts")
        assertEquals(MeetState.ADD, kit.row("s-auk"))
        assertTrue(kit.camp.addFriend("s-auk"))
        runCurrent()
        assertEquals(MeetState.REQUESTED, kit.row("s-auk"))
        val ask = net.signals(CampSignalType.MEET_ASK).single()
        val asked = ask.message as Message.CampSignal
        assertEquals("wren", ask.to)
        assertEquals("s-auk", asked.who)
        val meet = net.signals(CampSignalType.MEET).single()
        assertEquals("auk", meet.to)
        assertFalse(meet.wake)
        assertEquals("s-kit", (meet.message as Message.CampSignal).who)
        assertEquals(asked.code, (meet.message as Message.CampSignal).code)
        val heard = net.signals(CampSignalType.HEARD).single()
        assertEquals("kit", heard.to)
        assertEquals("s-auk", (heard.message as Message.CampSignal).who)
        assertEquals(asked.code, (heard.message as Message.CampSignal).code)
        assertTrue(net.sent.indexOf(heard) > net.sent.indexOf(meet), "acked after the post was taken")
        assertEquals(listOf(CampSaid.RequestSent("auk")), kit.said.filterIsInstance<CampSaid.RequestSent>())
        assertEquals(MeetState.ACCEPT, net["auk"].row("s-kit"))
        wait(Camp.ASK_HEARD_MS * Camp.ASK_TRIES + 1_000)
        assertEquals(1, net.signals(CampSignalType.MEET_ASK).size, "acked: never sent again")

        // The same code again (its ack lost) is acked only; a new one from the pair is passed on.
        val host = net["wren"]
        host.camp.received(net.friend("wren", "kit"), asked.copy(id = "again"))
        runCurrent()
        assertEquals(1, net.signals(CampSignalType.MEET).size)
        assertEquals(2, net.signals(CampSignalType.HEARD).size)
        assertEquals(1, kit.said.count { it is CampSaid.RequestSent }, "said once")
        host.camp.received(net.friend("wren", "kit"), asked.copy(id = "new", code = "iv-s-kit.9"))
        runCurrent()
        assertEquals(listOf(asked.code, "iv-s-kit.9"), net.signals(CampSignalType.MEET).map { (it.message as Message.CampSignal).code })
        assertEquals(3, net.signals(CampSignalType.HEARD).size)
        // A post not taken is no relay: no ack, and the same code goes on next time.
        host.link.nullAnswers["f-auk"] = 1
        host.camp.received(net.friend("wren", "kit"), asked.copy(id = "lost", code = "iv-s-kit.10"))
        runCurrent()
        assertEquals(3, net.signals(CampSignalType.HEARD).size)
        host.camp.received(net.friend("wren", "kit"), asked.copy(id = "lost again", code = "iv-s-kit.10"))
        runCurrent()
        assertEquals("iv-s-kit.10", (net.signals(CampSignalType.MEET).last().message as Message.CampSignal).code)
        assertEquals(4, net.signals(CampSignalType.HEARD).size)
    }

    @Test
    fun `the host's ack naming the code of a friend request reaches that request only said once and never once its member left and an unmarked one is an ask to invite that never touches a request F1 F2`() = runTest {
        val net = meeting(listOf("kit", "auk", "rook"))
        val kit = net["kit"]
        // The host passes on none to a member before 4.7: no ack but the ones made here.
        listOf("auk", "rook").forEach { net.relevel(it, 6) }
        assertTrue(kit.camp.addFriend("s-auk"))
        assertTrue(kit.camp.addFriend("s-rook"))
        runCurrent()
        val heard = Message.CampSignal("heard", 1, net["wren"].view.campId, CampSignalType.HEARD, who = "s-auk")
        kit.camp.received(net.friend("kit", "wren"), heard)
        runCurrent()
        assertEquals(setOf("s-auk"), kit.view.brought)
        assertEquals(listOf<CampSaid>(CampSaid.Asked("wren")), kit.said.filter { it is CampSaid.RequestSent || it is CampSaid.Asked })
        wait(Camp.ASK_HEARD_MS + 1_000)
        assertEquals(2, net.signals(CampSignalType.MEET_ASK).count { (it.message as Message.CampSignal).who == "s-auk" }, "the request to Auk still unacked: sent again")
        val codes = net.signals(CampSignalType.MEET_ASK).associate { (it.message as Message.CampSignal).let { ask -> ask.who to ask.code } }
        kit.camp.received(net.friend("kit", "wren"), heard.copy(id = "meet", code = codes["s-auk"]))
        kit.camp.received(net.friend("kit", "wren"), heard.copy(id = "again", code = codes["s-auk"]))
        runCurrent()
        assertEquals(listOf(CampSaid.Asked("wren"), CampSaid.RequestSent("auk")), kit.said.filter { it is CampSaid.RequestSent || it is CampSaid.Asked })
        wait(Camp.ASK_HEARD_MS + 1_000)
        assertEquals(2, net.signals(CampSignalType.MEET_ASK).count { (it.message as Message.CampSignal).who == "s-auk" }, "acked: never sent again")

        // Rook leaves before the host's ack of the request to them: it ends, and the late ack is still a request's.
        assertTrue(net["rook"].camp.leave())
        wait(2_000)
        assertTrue("cancel s-rook" in kit.link.calls)
        kit.camp.received(net.friend("kit", "wren"), heard.copy(id = "late", who = "s-rook", code = codes["s-rook"]))
        runCurrent()
        assertEquals(setOf("s-auk"), kit.view.brought)
        assertEquals(listOf(CampSaid.Asked("wren"), CampSaid.RequestSent("auk")), kit.said.filter { it is CampSaid.RequestSent || it is CampSaid.Asked })
    }

    @Test
    fun `a late ack of a request that gave up never acks a newer request to the same member as it names the code it acks F2`() = runTest {
        val net = meeting()
        val kit = net["kit"]
        net.relevel("auk", 6)
        assertTrue(kit.camp.addFriend("s-auk"))
        runCurrent()
        val first = (net.signals(CampSignalType.MEET_ASK).single().message as Message.CampSignal).code
        wait(Camp.ASK_HEARD_MS * Camp.ASK_TRIES + 1_000)
        assertEquals(MeetState.ADD, kit.row("s-auk"))
        assertTrue(kit.camp.addFriend("s-auk"))
        runCurrent()
        val heard = Message.CampSignal("late", 1, net["wren"].view.campId, CampSignalType.HEARD, who = "s-auk", code = first)
        kit.camp.received(net.friend("kit", "wren"), heard)
        runCurrent()
        assertTrue(kit.said.none { it is CampSaid.RequestSent || it is CampSaid.Asked })
        wait(Camp.ASK_HEARD_MS + 1_000)
        val second = net.signals(CampSignalType.MEET_ASK).map { (it.message as Message.CampSignal).code }.filter { it != first }
        assertEquals(2, second.size, "the newer one still unacked: sent again")
        kit.camp.received(net.friend("kit", "wren"), heard.copy(id = "now", code = second.first()))
        runCurrent()
        assertEquals(listOf(CampSaid.RequestSent("auk")), kit.said.filterIsInstance<CampSaid.RequestSent>())
    }

    @Test
    fun `the host passes on no friend request below 4-7 from or to one not in its Camp to its sender or without a code F2`() = runTest {
        val net = camped(listOf("kit", "auk"), beforeJoins = { it.relevel("auk", 6) })
        val host = net["wren"]
        assertEquals(listOf(true, false), host.view.state!!.members.map { it.meets }, "a member at 4.7 takes requests")
        val ask = Message.CampSignal("ask", 1, host.view.campId, CampSignalType.MEET_ASK, who = "s-auk", code = "iv-s-kit.1")
        listOf(
            "kit" to ask,
            "kit" to ask.copy(id = "to rook", who = "s-rook"),
            "kit" to ask.copy(id = "to kit", who = "s-kit"),
            "kit" to ask.copy(id = "no code", code = null),
            "rook" to ask.copy(id = "from rook"),
        ).forEach { (from, signal) -> host.camp.received(net.friend("wren", from), signal) }
        runCurrent()
        assertEquals(emptyList<Delivered>(), net.signals(CampSignalType.MEET))
        assertEquals(emptyList<Delivered>(), net.signals(CampSignalType.HEARD))
        net.relevel("auk", Messages.MEET_LEVEL)
        net.relevel("kit", 6)
        host.camp.received(net.friend("wren", "kit"), ask.copy(id = "kit at 6"))
        runCurrent()
        assertEquals(emptyList<Delivered>(), net.signals(CampSignalType.MEET))
        net.relevel("kit", Messages.MEET_LEVEL)
        host.camp.received(net.friend("wren", "kit"), ask.copy(id = "both at 7"))
        runCurrent()
        assertEquals(listOf("auk"), net.signals(CampSignalType.MEET).map { it.to })
    }

    @Test
    fun `a member takes a friend request and its ack from its host only none naming itself and a host passes on none F2 R-HOST`() = runTest {
        val net = camped(listOf("kit", "auk", "rook"))
        listOf("kit" to "auk", "auk" to "kit").forEach { (name, other) -> net.change(name) { it.copy(friends = it.friends.filterNot { friend -> friend.name == other }) } }
        val auk = net["auk"]
        val campId = net["wren"].view.campId
        val meet = Message.CampSignal("meet", 1, campId, CampSignalType.MEET, who = "s-kit", code = "iv-s-kit.1")
        auk.camp.received(net.friend("auk", "rook"), meet)
        auk.camp.received(net.friend("auk", "wren"), meet.copy(id = "self", who = "s-auk", code = "iv-s-auk.1"))
        runCurrent()
        assertEquals(emptyList<CampMeet>(), auk.view.meets)
        auk.camp.received(net.friend("auk", "wren"), meet)
        runCurrent()
        assertEquals(listOf(CampMeet("s-kit", "kit", "iv-s-kit.1")), auk.view.meets)

        // Kit's ack from Rook says nothing; the host's says it once.
        val kit = net["kit"]
        net["wren"].link.online = false
        assertTrue(kit.camp.addFriend("s-auk"))
        runCurrent()
        val heard = Message.CampSignal("heard", 1, campId, CampSignalType.HEARD, who = "s-auk", code = (net.signals(CampSignalType.MEET_ASK).single().message as Message.CampSignal).code)
        kit.camp.received(net.friend("kit", "rook"), heard)
        runCurrent()
        assertEquals(emptyList<CampSaid>(), kit.said.filterIsInstance<CampSaid.RequestSent>())
        kit.camp.received(net.friend("kit", "wren"), heard)
        runCurrent()
        assertEquals(listOf(CampSaid.RequestSent("auk")), kit.said.filterIsInstance<CampSaid.RequestSent>())

        // The host: a MEET is no ask, so nothing goes on and nothing shows.
        net["wren"].link.online = true
        val host = net["wren"]
        host.camp.received(net.friend("wren", "kit"), meet.copy(id = "to host", who = "s-auk", code = "iv-s-kit.2"))
        runCurrent()
        assertEquals(emptyList<Delivered>(), net.signals(CampSignalType.MEET))
        assertEquals(emptyList<CampMeet>(), host.view.meets)
    }

    @Test
    fun `a member is offered each member's friend request the newest from one replacing its older and none from a friend of another's code or carrying a song F2`() = runTest {
        val strangers = listOf("auk", "kit", "rook", "moss", "fern")
        val net = meeting(strangers + "sage")
        net.change("auk") { it.copy(friends = it.friends + friendOf("sage")) }
        val auk = net["auk"]
        listOf("kit", "rook", "moss", "fern").forEach { meet(net, "auk", it) }
        assertEquals(listOf("s-kit", "s-rook", "s-moss", "s-fern"), auk.view.meets.map { it.self })
        assertTrue(listOf("s-kit", "s-rook", "s-moss", "s-fern").all { auk.row(it) == MeetState.ACCEPT })
        meet(net, "auk", "kit", "iv-s-kit.2")
        assertEquals(listOf("iv-s-rook.1", "iv-s-moss.1", "iv-s-fern.1", "iv-s-kit.2"), auk.view.meets.map { it.code })
        meet(net, "auk", "sage")
        meet(net, "auk", "moss", "iv-s-rook.5")
        auk.link.parsed["iv-s-kit.3"] = Invite(ByteArray(32), ByteArray(16), "", Card(CardKind.SONG, listOf(lantern)), self = "s-kit")
        meet(net, "auk", "kit", "iv-s-kit.3")
        auk.link.parsed["iv-s-kit.4"] = null
        meet(net, "auk", "kit", "iv-s-kit.4")
        assertEquals(listOf("iv-s-rook.1", "iv-s-moss.1", "iv-s-fern.1", "iv-s-kit.2"), auk.view.meets.map { it.code }, "a friend's, another's code, a song or no invite change nothing")
        assertNull(auk.row("s-sage"))
    }

    @Test
    fun `a friend request before the state listing its sender is offered with that state else goes and one whose sender leaves goes with them F2`() = runTest {
        val net = meeting()
        listOf("kit", "auk").forEach { name -> net.change(name) { it.copy(friends = it.friends.filterNot { friend -> friend.name == "rook" }) } }
        val auk = net["auk"]
        // Before a state that lists Rook, then one that does not: gone.
        meet(net, "auk", "rook")
        wait(Camp.HEARTBEAT_MS + 1_000)
        assertEquals(emptyList<CampMeet>(), auk.view.meets)
        // Before Rook's join, then the state with Rook: offered.
        assertTrue(net["wren"].camp.invite("f-rook"))
        runCurrent()
        meet(net, "auk", "rook", "iv-s-rook.2")
        assertEquals(emptyList<CampMeet>(), auk.view.meets)
        assertTrue(net["rook"].camp.join(net["wren"].view.campId!!))
        wait(2_000)
        assertEquals(listOf(CampMeet("s-rook", "rook", "iv-s-rook.2")), auk.view.meets)
        // Rook leaves: their request goes, and so does a request to them.
        assertTrue(net["kit"].camp.addFriend("s-rook"))
        runCurrent()
        assertTrue(net["rook"].camp.leave())
        wait(2_000)
        assertEquals(emptyList<CampMeet>(), auk.view.meets)
        assertEquals(listOf(CampSaid.RequestLeft("rook")), auk.said.filterIsInstance<CampSaid.RequestLeft>())
        assertEquals(listOf("end null", "request s-rook", "cancel s-rook"), net["kit"].link.calls)
        // A later request from one dropped is offered again.
        meet(net, "auk", "kit")
        assertEquals(listOf("s-kit"), auk.view.meets.map { it.self })
    }

    @Test
    fun `friend requests go at every way out of a Camp stay the phone's own ended and none at its start F2 R-LIFE`() = runTest {
        listOf("leave", "end", "hand-over to it", "other Camp").forEach { exit ->
            val net = meeting()
            val auk = net["auk"]
            meet(net, "auk", "kit")
            assertEquals(listOf("end null"), auk.link.calls, exit)
            when (exit) {
                "leave" -> assertTrue(auk.camp.leave())
                "end" -> net["wren"].camp.end()
                "hand-over to it" -> assertTrue(net["wren"].camp.leave(handTo = "f-auk"))
                else -> auk.camp.putView(auk.view.copy(campId = "other"))
            }
            wait(2_000)
            assertEquals(emptyList<CampMeet>(), auk.view.meets, exit)
            assertEquals(listOf("end null", "end null"), auk.link.calls, exit)
        }
        // A join that gives up (JOINING to INVITED), and one whose Camp ends meanwhile (JOINING to NONE).
        listOf(CampPhase.INVITED, CampPhase.NONE).forEach { to ->
            val net = Net(this, listOf("wren", "kit", "auk"))
            net["wren"].player.now = playing
            assertTrue(net["wren"].camp.start(listOf("f-kit", "f-auk"), CampSettings()))
            runCurrent()
            net["wren"].link.online = false
            val auk = net["auk"]
            assertTrue(auk.camp.join(net["wren"].view.campId!!))
            runCurrent()
            assertEquals(CampPhase.JOINING, auk.view.phase)
            if (to == CampPhase.INVITED) wait(Camp.JOIN_WAIT_MS + 1_000) else {
                net["wren"].link.online = true
                net["wren"].camp.end()
                runCurrent()
            }
            assertEquals(to, auk.view.phase)
            assertEquals(listOf("end null", "end null"), auk.link.calls, "$to")
        }
    }

    @Test
    fun `a friend request its host does not ack goes again each 30 s with a new id three in all then is taken back with no answer said F2`() = runTest {
        val net = meeting()
        val kit = net["kit"]
        kit.link.noCodes = true
        assertFalse(kit.camp.addFriend("s-auk"))
        runCurrent()
        assertEquals(listOf(CampSaid.NoAnswer), kit.said.filterIsInstance<CampSaid.NoAnswer>())
        assertEquals(emptyList<Delivered>(), net.signals(CampSignalType.MEET_ASK))
        kit.link.noCodes = false
        // The host passes on none to a member before 4.7 (whose row it listed at 4.7): no ack.
        net.relevel("auk", 6)
        assertTrue(kit.camp.addFriend("s-auk"))
        runCurrent()
        assertEquals(1, net.signals(CampSignalType.MEET_ASK).size)
        wait(Camp.ASK_HEARD_MS + 1_000)
        assertEquals(2, net.signals(CampSignalType.MEET_ASK).size)
        wait(Camp.ASK_HEARD_MS + 1_000)
        val asks = net.signals(CampSignalType.MEET_ASK).map { it.message as Message.CampSignal }
        assertEquals(3, asks.size)
        assertEquals(3, asks.map { it.id }.toSet().size)
        assertEquals(1, asks.map { it.code }.toSet().size)
        assertEquals(MeetState.REQUESTED, kit.row("s-auk"))
        assertEquals(listOf("end null", "request s-auk", "request s-auk"), kit.link.calls)
        wait(Camp.ASK_HEARD_MS + 1_000)
        assertEquals(listOf("end null", "request s-auk", "request s-auk", "cancel s-auk"), kit.link.calls)
        assertEquals(2, kit.said.count { it == CampSaid.NoAnswer })
        assertEquals(MeetState.ADD, kit.row("s-auk"))
        wait(Camp.ASK_HEARD_MS * 2)
        assertEquals(3, net.signals(CampSignalType.MEET_ASK).size)
    }

    @Test
    fun `a second Add friend tap while its request is being made asks nothing and says nothing the row Requested from the first tap F2 council r2`() = runTest {
        val net = meeting()
        val kit = net["kit"]
        kit.link.requesting = CompletableDeferred()
        val first = async { kit.camp.addFriend("s-auk") }
        runCurrent()
        assertEquals(MeetState.REQUESTED, kit.row("s-auk"))
        assertFalse(kit.camp.addFriend("s-auk"))
        kit.link.requesting.complete(Unit)
        assertTrue(first.await())
        runCurrent()
        assertEquals(listOf("end null", "request s-auk"), kit.link.calls)
        assertEquals(emptyList<CampSaid>(), kit.said.filterIsInstance<CampSaid.NoAnswer>())
        assertEquals(1, net.signals(CampSignalType.MEET_ASK).size)
        assertEquals(MeetState.REQUESTED, kit.row("s-auk"))
    }

    @Test
    fun `a burst of Add friend taps past three open requests says the fourth waits for one to be answered never no answer F2 council r2`() = runTest {
        val net = meeting(listOf("kit", "auk", "rook", "moss", "fern"))
        val kit = net["kit"]
        kit.link.requesting = CompletableDeferred()
        val taps = listOf("s-auk", "s-rook", "s-moss", "s-fern").map { async { kit.camp.addFriend(it) } }
        runCurrent()
        kit.link.requesting.complete(Unit)
        assertEquals(listOf(true, true, true, false), taps.map { it.await() })
        runCurrent()
        assertEquals(listOf(CampSaid.RequestsFull), kit.said.filter { it == CampSaid.RequestsFull || it == CampSaid.NoAnswer })
        assertEquals(3, net.signals(CampSignalType.MEET_ASK).size)
    }

    @Test
    fun `an Add friend whose caller goes while its request is made a turned screen still asks the host F2 council r2`() = runTest {
        val net = meeting()
        val kit = net["kit"]
        kit.link.requesting = CompletableDeferred()
        val tap = launch { kit.camp.addFriend("s-auk") }
        runCurrent()
        tap.cancel()
        kit.link.requesting.complete(Unit)
        runCurrent()
        assertEquals(1, net.signals(CampSignalType.MEET_ASK).size)
        assertEquals(MeetState.REQUESTED, kit.row("s-auk"))
    }

    @Test
    fun `a request given up while its take-back waits for the server is taken back once and says no answer only once that answer is in F2 council r2`() = runTest {
        val net = meeting()
        val kit = net["kit"]
        // Kit (s-kit) is the higher self; the host passes on nothing to Auk before 4.7, so no ack.
        net.relevel("auk", 6)
        assertTrue(kit.camp.addFriend("s-auk"))
        kit.link.cancelling = CompletableDeferred()
        wait(Camp.ASK_HEARD_MS * Camp.ASK_TRIES + 3_000)
        assertEquals(listOf("end null", "request s-auk", "cancel s-auk"), kit.link.calls)
        // Auk's request comes in while that take-back waits (R-CROSS would take it back too).
        meet(net, "kit", "auk")
        wait(Camp.HEARTBEAT_MS + 1_000)
        assertEquals(listOf("end null", "request s-auk", "cancel s-auk"), kit.link.calls)
        assertEquals(emptyList<CampSaid>(), kit.said.filterIsInstance<CampSaid.NoAnswer>())
        kit.link.cancelling.complete(Unit)
        runCurrent()
        assertEquals(listOf(CampSaid.NoAnswer), kit.said.filterIsInstance<CampSaid.NoAnswer>())
        assertEquals(MeetState.ACCEPT, kit.row("s-auk"))
        assertEquals(listOf("end null", "request s-auk", "cancel s-auk"), kit.link.calls)
    }

    @Test
    fun `crossing requests - the higher self takes its own back and shows theirs as also asked the lower holds theirs till it gives up F2 R-CROSS`() = runTest {
        val net = meeting()
        val kit = net["kit"]
        val auk = net["auk"]
        // Kit (s-kit) is higher than Auk (s-auk). Its own request first, then Auk's: taken back, theirs shown.
        net.change("kit") { it.copy(invites = listOf(PendingInvite("pk", "sk", "t", "o", 0, forSelf = "s-auk", campId = net["wren"].view.campId))) }
        kit.link.cancels += Cancelled.NoAnswer
        meet(net, "kit", "auk")
        assertEquals(listOf("end null", "cancel s-auk"), kit.link.calls)
        assertTrue(kit.view.meets.single().held)
        assertEquals(MeetState.REQUESTED, kit.row("s-auk"), "held: never Accept")
        wait(Camp.HEARTBEAT_MS + 1_000)
        assertEquals(listOf("end null", "cancel s-auk", "cancel s-auk"), kit.link.calls, "tried again at the next state")
        assertEquals(listOf(CampMeet("s-auk", "auk", "iv-s-auk.1", also = true)), kit.view.meets)
        assertEquals(MeetState.ACCEPT, kit.row("s-auk"))
        // Accepted meanwhile: friends, theirs goes.
        net.change("kit") { it.copy(invites = listOf(PendingInvite("pk", "sk", "t", "o", 0, forSelf = "s-auk"))) }
        kit.link.cancels += Cancelled.Joined(friendOf("auk"))
        meet(net, "kit", "auk", "iv-s-auk.2")
        assertEquals(emptyList<CampMeet>(), kit.view.meets)
        // Stopped, still taken back first.
        net.change("kit") { it.copy(invites = listOf(PendingInvite("pk", "sk", "t", "o", 0, forSelf = "s-auk")), stopped = listOf("s-auk")) }
        meet(net, "kit", "auk", "iv-s-auk.3")
        assertEquals(4, kit.link.calls.count { it == "cancel s-auk" })
        assertEquals(emptyList<CampMeet>(), kit.view.meets)

        // Auk is the lower: its own stays and Kit's is held, till its own gives up unacked; then Kit's shows.
        net.relevel("kit", 6)
        assertTrue(auk.camp.addFriend("s-kit"))
        runCurrent()
        meet(net, "auk", "kit")
        assertEquals(listOf("end null", "request s-kit"), auk.link.calls)
        assertEquals(MeetState.REQUESTED, auk.row("s-kit"))
        wait(Camp.ASK_HEARD_MS * Camp.ASK_TRIES + 3_000)
        assertEquals(listOf("end null", "request s-kit", "cancel s-kit"), auk.link.calls)
        assertEquals(listOf(CampMeet("s-kit", "kit", "iv-s-kit.1", also = true)), auk.view.meets)
        assertEquals(MeetState.ACCEPT, auk.row("s-kit"))
    }

    @Test
    fun `Accept Decline and Stop requests on a member's friend request F2`() = runTest {
        val net = meeting()
        val auk = net["auk"]
        meet(net, "auk", "kit")
        auk.camp.acceptRequest("s-kit")
        runCurrent()
        assertEquals(1, auk.view.meets.size, "no answer: kept for another tap")
        assertEquals(listOf(CampSaid.NoAnswer), auk.said.filterIsInstance<CampSaid.NoAnswer>())
        auk.link.accepts += Accepted.Taken
        auk.camp.acceptRequest("s-kit")
        assertEquals(emptyList<CampMeet>(), auk.view.meets)
        meet(net, "auk", "kit", "iv-s-kit.2")
        auk.link.accepts += Accepted.Expired
        auk.camp.acceptRequest("s-kit")
        meet(net, "auk", "kit", "iv-s-kit.3")
        auk.link.accepts += Accepted.Already(friendOf("kit"))
        auk.camp.acceptRequest("s-kit")
        meet(net, "auk", "kit", "iv-s-kit.4")
        auk.camp.declineRequest("s-kit")
        assertTrue(auk.view.meets.single().declined)
        assertEquals(MeetState.ACCEPT, auk.row("s-kit"), "its row opens it again")
        auk.link.accepts += Accepted.Joined(friendOf("kit"))
        auk.camp.acceptRequest("s-kit")
        runCurrent()
        assertEquals(emptyList<CampMeet>(), auk.view.meets)
        assertEquals(listOf("iv-s-kit.1", "iv-s-kit.1", "iv-s-kit.2", "iv-s-kit.3", "iv-s-kit.4"), auk.link.calls.filter { it.startsWith("accept") }.map { it.removePrefix("accept ") })
        assertEquals(listOf(CampSaid.NoAnswer, CampSaid.RequestTaken, CampSaid.RequestEnded, CampSaid.Friends("kit")), auk.said.filter { it is CampSaid.NoAnswer || it == CampSaid.RequestTaken || it == CampSaid.RequestEnded || it is CampSaid.Friends })

        meet(net, "auk", "kit", "iv-s-kit.5")
        assertTrue(auk.camp.stopRequests("s-kit", on = true))
        runCurrent()
        assertEquals(emptyList<CampMeet>(), auk.view.meets)
        assertEquals(listOf(CampSaid.RequestsStopped("s-kit", "kit")), auk.said.filterIsInstance<CampSaid.RequestsStopped>())
        meet(net, "auk", "kit", "iv-s-kit.6")
        assertEquals(emptyList<CampMeet>(), auk.view.meets, "stopped")
        assertTrue(auk.camp.stopRequests("s-kit", on = false))
        assertEquals(emptyList<CampMeet>(), auk.view.meets, "Undo opens nothing")
        meet(net, "auk", "kit", "iv-s-kit.7")
        assertEquals(listOf("iv-s-kit.7"), auk.view.meets.map { it.code })
        assertEquals(listOf("stop s-kit true", "stop s-kit false"), auk.link.calls.filter { it.startsWith("stop") })
    }

    @Test
    fun `a member's row offers Add friend Requested or Accept by design 1-5's order F2`() {
        val kit = CampMember("Kit", CampMemberState.LISTENING, "s-kit", meets = true)
        val view = CampView(CampPhase.LISTENING, "camp", hostId = "f-wren")
        val huddle = HuddleState(self = "s-auk", friends = listOf(friendOf("wren")))
        val slot = PendingInvite("pk", "sk", "t", "o", 0, forSelf = "s-kit")
        val join = PendingJoin("j", "d", "o", "i", "ok", "ik", "Kit", self = "s-kit", code = "iv-s-kit.1")
        val asked = view.copy(meets = listOf(CampMeet("s-kit", "Kit", "iv-s-kit.1")))
        assertEquals(MeetState.ADD, campMeet(view, huddle, kit))
        assertNull(campMeet(asked, huddle.copy(friends = huddle.friends + friendOf("kit")), kit), "a friend")
        assertNull(campMeet(view, huddle, CampMember("Wren", CampMemberState.LISTENING, "s-wren", meets = true)), "the host")
        assertNull(campMeet(view, huddle, kit.copy(self = "s-auk")), "this phone")
        assertEquals(MeetState.ACCEPT, campMeet(asked, huddle.copy(joins = listOf(join), invites = listOf(slot)), kit), "an accept in flight, its code here")
        assertEquals(MeetState.REQUESTED, campMeet(view, huddle.copy(joins = listOf(join)), kit), "an accept in flight, its code gone")
        assertEquals(MeetState.REQUESTED, campMeet(asked, huddle.copy(joins = listOf(join.copy(code = "iv-s-kit.0"))), kit), "an accept in flight of another code")
        assertEquals(MeetState.REQUESTED, campMeet(asked, huddle.copy(invites = listOf(slot)), kit), "an own request")
        assertEquals(MeetState.ACCEPT, campMeet(asked, huddle, kit), "theirs")
        assertEquals(MeetState.ADD, campMeet(view.copy(meets = listOf(CampMeet("s-kit", "Kit", "iv-s-kit.1", held = true))), huddle, kit), "theirs held")
        assertNull(campMeet(view, huddle.copy(invites = List(Camp.REQUESTS_MAX) { slot.copy(forSelf = "s-$it") }), kit), "three open")
        assertNull(campMeet(view, huddle, kit.copy(meets = false)), "no requests on their KJB")
        assertNull(campMeet(view, huddle.copy(friends = listOf(friendOf("wren", 6))), kit), "a host before 4.7")
        assertNull(campMeet(view.copy(phase = CampPhase.HOSTING), huddle, kit), "hosting")
    }

    private companion object {
        /** The server's clock at the test's start. */
        const val SERVER: Long = SERVER_START_MS

        /** The server's clock ahead of a phone's monotonic clock. */
        const val OFFSET: Long = 1_764_000_000_000

        const val AIM: Long = 90_000

        /** A host's send that is still under way at a member's last ask for the song. */
        const val SLOW_SEND_MS: Long = 2 * Camp.NEED_AGAIN_MS + 5_000
    }
}

private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000)
private val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 187_500)
