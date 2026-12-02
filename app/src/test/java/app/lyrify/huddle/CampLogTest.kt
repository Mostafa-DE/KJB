package app.lyrify.huddle

import app.lyrify.stats.JdbcPlayLog
import app.lyrify.stats.PlaysSchema
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Camp log (KJB 4.4, ci1): its tables in plays.db (their SQL on the laptop's SQLite, [JdbcHuddleLog]), what it takes
 * from a look at the Camp ([campSeenOf]), and the watch that keeps it from the Camp's view and reactions as they come
 * ([watchCamp]), Camp.kt untouched. Made-up names only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CampLogTest {
    private val logs = ArrayList<JdbcHuddleLog>()

    private fun log(): JdbcHuddleLog = JdbcHuddleLog().also(logs::add)

    @After
    fun close() = logs.forEach(JdbcHuddleLog::close)

    private fun friend(name: String) = Friend("f-$name", name, "o-$name", "i-$name", "ok", "ik", "j-$name", addedAt = 1, self = "s-$name")

    private val kit = friend("Kit")
    private val rook = friend("Rook")
    private val you = HuddleState(name = "Wren", self = "s-wren", friends = listOf(kit, rook))

    private fun state(song: CardSong? = lantern, hash: String? = "h-lantern", members: List<CampMember> = emptyList()) =
        Message.CampState("s1", 0, CAMP, 1, 0, 0, true, song, hash, members = members)

    private fun hosting(members: List<CampMember> = emptyList(), song: CardSong? = lantern, hash: String? = "h-lantern", away: StepOut? = null) =
        CampView(CampPhase.HOSTING, CAMP, state = state(song, hash, members), away = away)

    private fun listening(members: List<CampMember> = emptyList(), phase: CampPhase = CampPhase.LISTENING, hostAway: Boolean = false) =
        CampView(phase, CAMP, hostId = kit.id, hostName = kit.name, state = state(members = members), hostAway = hostAway)

    private fun member(friend: Friend?, state: CampMemberState = CampMemberState.LISTENING, self: String? = friend?.self) = CampMember(friend?.name ?: "Juniper", state, self)

    // The tables

    @Test
    fun `a file at version 9 gains the Camp log's tables empty, and running the step again changes nothing`() = runBlocking {
        val db = JdbcPlayLog(version = 9)
        try {
            db.upgrade(9, PlaysSchema.VERSION)
            assertEquals(setOf("camp_id", "started_at", "hosted", "ended_at", "last_seen", "together_ms"), db.columns("camp_visits"))
            assertEquals(setOf("camp_id", "friend", "together_ms"), db.columns("camp_friends"))
            assertEquals(setOf("id", "camp_id", "at", "emoji", "sent", "friend", "hash"), db.columns("camp_reactions"))
            assertEquals(setOf("camp_id", "at", "hash", "title", "artist", "album", "duration_ms"), db.columns("camp_songs"))
            db.upgrade(9, PlaysSchema.VERSION)
            assertEquals(CampHistory(), JdbcHuddleLog(db).campsSince(0))
        } finally {
            db.close()
        }
    }

    @Test
    fun `a Camp written again keeps its first start and who started it, adds the time together, and reads back with each friend's time`() = runBlocking {
        val log = log()
        assertTrue(log.keepCamp(CampVisit(CAMP, T0, hosted = false, endedAt = null, lastSeen = T0)))
        assertTrue(log.keepCamp(CampVisit(CAMP, T0, hosted = false, endedAt = null, lastSeen = T0 + 60_000, togetherMs = 60_000, friends = mapOf(kit.id to 60_000L))))
        // Handed over: it hosts now, but it joined this Camp.
        assertTrue(log.keepCamp(CampVisit(CAMP, T0 + 60_000, hosted = true, endedAt = T0 + 90_000, lastSeen = T0 + 90_000, togetherMs = 30_000, friends = mapOf(kit.id to 30_000L, rook.id to 30_000L))))
        // Another Camp, alone.
        assertTrue(log.keepCamp(CampVisit("c-2", T0 + HOUR, hosted = true, endedAt = T0 + 2 * HOUR, lastSeen = T0 + 2 * HOUR)))

        assertEquals(
            listOf(
                CampVisit(CAMP, T0, hosted = false, endedAt = T0 + 90_000, lastSeen = T0 + 90_000, togetherMs = 90_000, friends = mapOf(kit.id to 90_000L, rook.id to 30_000L)),
                CampVisit("c-2", T0 + HOUR, hosted = true, endedAt = T0 + 2 * HOUR, lastSeen = T0 + 2 * HOUR),
            ),
            log.campsSince(0)?.visits,
        )
        // From a time on: the Camps started then.
        assertEquals(listOf("c-2"), log.campsSince(T0 + 1)?.visits?.map { it.campId })
    }

    @Test
    fun `a Camp rejoined after Leave is the same Camp, going on again`() = runBlocking {
        val log = log()
        log.keepCamp(CampVisit(CAMP, T0, hosted = false, endedAt = T0 + 60_000, lastSeen = T0 + 60_000, togetherMs = 60_000, friends = mapOf(kit.id to 60_000L)))
        log.keepCamp(CampVisit(CAMP, T0 + HOUR, hosted = false, endedAt = null, lastSeen = T0 + HOUR))

        assertEquals(listOf(CampVisit(CAMP, T0, hosted = false, endedAt = null, lastSeen = T0 + HOUR, togetherMs = 60_000, friends = mapOf(kit.id to 60_000L))), log.campsSince(0)?.visits)
    }

    @Test
    fun `reactions and songs are kept once each and read from a time on, the oldest first`() = runBlocking {
        val log = log()
        val sent = KeptReaction("r1", CAMP, T0, "🔥", sent = true, friend = null, hash = "h-lantern")
        val got = KeptReaction("r2", CAMP, T0 + 5, "❤️", sent = false, friend = kit.id, hash = null)
        listOf(got, sent, sent).forEach { assertTrue(log.keepReaction(it)) }
        val first = KeptCampSong(CAMP, T0, "h-lantern", lantern)
        val second = KeptCampSong(CAMP, T0 + 200_000, "h-bell", bell)
        listOf(second, first, first).forEach { assertTrue(log.keepCampSong(it)) }

        assertEquals(CampHistory(emptyList(), listOf(sent, got), listOf(first, second)), log.campsSince(0))
        assertEquals(CampHistory(emptyList(), listOf(got), listOf(second)), log.campsSince(T0 + 1))
    }

    @Test
    fun `a Camp a crash or a kill left going ends at its last look, an ended one keeps its end`() = runBlocking {
        val log = log()
        log.keepCamp(CampVisit(CAMP, T0, hosted = true, endedAt = null, lastSeen = T0 + 120_000))
        log.keepCamp(CampVisit("c-2", T0 + HOUR, hosted = false, endedAt = T0 + HOUR + 5, lastSeen = T0 + HOUR + 1))

        assertTrue(log.closeCamps())

        assertEquals(listOf(T0 + 120_000, T0 + HOUR + 5), log.campsSince(0)?.visits?.map { it.endedAt })
    }

    @Test
    fun `letting a friend go takes their time in Camps and their reactions with their cards, the Camps and the others kept`() = runBlocking {
        val log = log()
        log.keepCamp(CampVisit(CAMP, T0, hosted = true, endedAt = null, lastSeen = T0, togetherMs = 60_000, friends = mapOf(kit.id to 60_000L, rook.id to 60_000L)))
        log.keepReaction(KeptReaction("r1", CAMP, T0, "🔥", sent = false, friend = kit.id, hash = null))
        log.keepReaction(KeptReaction("r2", CAMP, T0 + 1, "🔥", sent = false, friend = rook.id, hash = null))
        log.keepReaction(KeptReaction("r3", CAMP, T0 + 2, "🔥", sent = true, friend = null, hash = null))

        assertTrue(log.forget(kit.id))

        val left = log.campsSince(0)
        assertEquals(mapOf(rook.id to 60_000L), left?.visits?.single()?.friends)
        assertEquals(listOf("r2", "r3"), left?.reactions?.map { it.id })
    }

    @Test
    fun `a damaged row reads leniently, one without what it is dropped`() = runBlocking {
        val log = log()
        log.db.update("INSERT INTO camp_visits (camp_id, started_at, hosted, ended_at, last_seen, together_ms) VALUES ('c-bad', 5, 'yes', NULL, 4, -9)")
        log.db.update("INSERT INTO camp_friends (camp_id, friend, together_ms) VALUES ('c-bad', 'f-Kit', -3)")
        log.db.update("INSERT INTO camp_reactions (id, camp_id, at, emoji, sent, friend, hash) VALUES ('r', 'c-bad', 6, '', 1, NULL, NULL)")
        log.db.update("INSERT INTO camp_songs (camp_id, at, hash, title, artist, album, duration_ms) VALUES ('c-bad', 7, 'h', 'Paper Lantern', NULL, NULL, -1)")

        val read = log.campsSince(0)

        assertEquals(listOf(CampVisit("c-bad", 5, hosted = false, endedAt = null, lastSeen = 4, togetherMs = 0, friends = mapOf("f-Kit" to 0L))), read?.visits)
        assertEquals(emptyList<KeptReaction>(), read?.reactions)
        assertEquals(listOf(KeptCampSong("c-bad", 7, "h", CardSong("Paper Lantern", null, null, 0))), read?.songs)
    }

    // A look at the Camp

    @Test
    fun `a host is together with its members listening who are friends, never one stepped out or a stranger, and plays its song`() {
        val seen = campSeenOf(hosting(listOf(member(kit), member(rook, CampMemberState.STEPPED_OUT), member(null, self = "s-stranger"))), you)

        assertEquals(CampSeen(CAMP, hosts = true, together = setOf(kit.id), hash = "h-lantern", song = lantern), seen)
    }

    @Test
    fun `a host away is in its Camp but with no one, and nothing plays there`() {
        assertEquals(CampSeen(CAMP, hosts = true, together = emptySet(), hash = null, song = null), campSeenOf(hosting(listOf(member(kit)), away = StepOut.OWN), you))
    }

    @Test
    fun `a member is together with its host and the other friends listening, itself never counted`() {
        val seen = campSeenOf(listening(listOf(member(rook), CampMember("Wren", CampMemberState.LISTENING, "s-wren"))), you)

        assertEquals(CampSeen(CAMP, hosts = false, together = setOf(kit.id, rook.id), hash = "h-lantern", song = lantern), seen)
        // The host away: the others are still together.
        assertEquals(setOf(rook.id), campSeenOf(listening(listOf(member(rook)), hostAway = true), you)?.together)
    }

    @Test
    fun `a member stepped out is in its Camp but with no one, and nothing plays there`() {
        assertEquals(CampSeen(CAMP, hosts = false, together = emptySet(), hash = null, song = null), campSeenOf(listening(listOf(member(rook)), CampPhase.STEPPED_OUT), you))
    }

    @Test
    fun `an invite, a join not answered yet, a Camp left or ended is no Camp to log`() {
        listOf(CampPhase.NONE, CampPhase.INVITED, CampPhase.JOINING, CampPhase.LEFT, CampPhase.ENDED).forEach { phase ->
            assertNull("$phase", campSeenOf(listening(phase = phase), you))
        }
        assertNull(campSeenOf(CampView(CampPhase.HOSTING), you))
    }

    // The watch

    private class Watched(val views: MutableStateFlow<CampView>, val reactions: MutableSharedFlow<CampReaction>, val huddle: MutableStateFlow<HuddleState>, val log: JdbcHuddleLog)

    private fun TestScope.watched(log: JdbcHuddleLog = log()): Watched {
        val watched = Watched(MutableStateFlow(CampView()), MutableSharedFlow(extraBufferCapacity = 8), MutableStateFlow(you), log)
        watchCamp(watched.views, watched.reactions, watched.huddle, log, backgroundScope) { T0 + testScheduler.currentTime }
        runCurrent()
        return watched
    }

    private fun TestScope.after(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun `a Camp hosted keeps its start, end, time with each friend and its songs, looked at every minute and at each change`() = runTest {
        val watched = watched()
        watched.views.value = hosting()
        runCurrent()
        after(30_000)
        watched.views.value = hosting(listOf(member(kit)))
        after(100_000)
        // A new song, then Rook joins too.
        watched.views.value = hosting(listOf(member(kit)), song = bell, hash = "h-bell")
        after(20_000)
        watched.views.value = hosting(listOf(member(kit), member(rook)), song = bell, hash = "h-bell")
        after(150_000)
        watched.views.value = CampView(CampPhase.ENDED, CAMP)
        runCurrent()

        val history = watched.log.campsSince(0)
        assertEquals(
            listOf(CampVisit(CAMP, T0, hosted = true, endedAt = T0 + 300_000, lastSeen = T0 + 300_000, togetherMs = 270_000, friends = mapOf(kit.id to 270_000L, rook.id to 150_000L))),
            history?.visits,
        )
        assertEquals(listOf(KeptCampSong(CAMP, T0, "h-lantern", lantern), KeptCampSong(CAMP, T0 + 130_000, "h-bell", bell)), history?.songs)
    }

    @Test
    fun `a Camp still going is written at every minute's look, so a crash loses a minute at most`() = runTest {
        val watched = watched()
        watched.views.value = listening(listOf(member(rook)))
        runCurrent()
        after(150_000)

        assertEquals(listOf(CampVisit(CAMP, T0, hosted = false, endedAt = null, lastSeen = T0 + 120_000, togetherMs = 120_000, friends = mapOf(kit.id to 120_000L, rook.id to 120_000L))), watched.log.campsSince(0)?.visits)
    }

    @Test
    fun `reactions are kept as sent or received, from which friend, with the song playing then`() = runTest {
        val watched = watched()
        watched.views.value = listening()
        runCurrent()
        after(5_000)
        watched.reactions.emit(CampReaction("r1", "🔥", 99, "s-wren"))
        watched.reactions.emit(CampReaction("r2", "❤️", 99, kit.self))
        watched.reactions.emit(CampReaction("r3", "😂", 99, "s-stranger"))
        runCurrent()

        assertEquals(
            listOf(
                KeptReaction("r1", CAMP, T0 + 5_000, "🔥", sent = true, friend = null, hash = "h-lantern"),
                KeptReaction("r2", CAMP, T0 + 5_000, "❤️", sent = false, friend = kit.id, hash = "h-lantern"),
                KeptReaction("r3", CAMP, T0 + 5_000, "😂", sent = false, friend = null, hash = "h-lantern"),
            ),
            watched.log.campsSince(0)?.reactions,
        )
    }

    @Test
    fun `a Camp a crash left going ends at its last look as the watch starts, before any new Camp`() = runTest {
        val log = log()
        log.keepCamp(CampVisit("c-old", T0 - HOUR, hosted = true, endedAt = null, lastSeen = T0 - HOUR + 60_000))

        val watched = watched(log)
        watched.views.value = hosting()
        runCurrent()

        assertEquals(listOf(T0 - HOUR + 60_000, null), watched.log.campsSince(0)?.visits?.map { it.endedAt })
    }

    @Test
    fun `a Camp left and rejoined counts once, its time going on from the rejoin`() = runTest {
        val watched = watched()
        watched.views.value = listening()
        runCurrent()
        after(60_000)
        watched.views.value = listening(phase = CampPhase.LEFT)
        after(600_000)
        watched.views.value = listening()
        after(60_000)

        assertEquals(listOf(CampVisit(CAMP, T0, hosted = false, endedAt = null, lastSeen = T0 + 720_000, togetherMs = 120_000, friends = mapOf(kit.id to 120_000L))), watched.log.campsSince(0)?.visits)
    }

    @Test
    fun `a song still playing after stepping out, the host away or a rejoin is kept once, a song played again after another kept again`() = runTest {
        val watched = watched()
        watched.views.value = hosting()
        runCurrent()
        after(10_000)
        watched.views.value = hosting(away = StepOut.PAUSED)
        after(10_000)
        watched.views.value = hosting()
        after(10_000)
        watched.views.value = listening(phase = CampPhase.STEPPED_OUT)
        after(10_000)
        watched.views.value = listening()
        after(10_000)
        watched.views.value = listening(phase = CampPhase.LEFT)
        after(10_000)
        watched.views.value = listening()
        after(10_000)
        watched.views.value = hosting(song = bell, hash = "h-bell")
        after(10_000)
        watched.views.value = hosting()
        runCurrent()

        assertEquals(
            listOf(KeptCampSong(CAMP, T0, "h-lantern", lantern), KeptCampSong(CAMP, T0 + 70_000, "h-bell", bell), KeptCampSong(CAMP, T0 + 80_000, "h-lantern", lantern)),
            watched.log.campsSince(0)?.songs,
        )
    }

    private companion object {
        const val CAMP: String = "c-1"
        const val T0: Long = 1_800_000_000_000L
        const val HOUR: Long = 3_600_000L
    }
}
