package app.lyrify.huddle

import app.lyrify.library.SongRef
import app.lyrify.stats.JdbcPlayLog
import app.lyrify.stats.LoggedPlay
import app.lyrify.stats.PlaysSchema
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
            assertEquals(setOf("camp_id", "started_at", "hosted", "ended_at", "last_seen", "together_ms", "host", "others", "in_ms"), db.columns("camp_visits"))
            assertEquals(setOf("camp_id", "friend", "together_ms"), db.columns("camp_friends"))
            assertEquals(setOf("id", "camp_id", "at", "emoji", "sent", "friend", "hash"), db.columns("camp_reactions"))
            assertEquals(setOf("camp_id", "at", "hash", "title", "artist", "album", "duration_ms"), db.columns("camp_songs"))
            db.upgrade(9, PlaysSchema.VERSION)
            assertEquals(CampHistory(), JdbcHuddleLog(db).campHistorySince(0))
        } finally {
            db.close()
        }
    }

    @Test
    fun `a Camp written again keeps its first start and who started it, adds the time in it and together, and reads back with each friend's time`() = runBlocking {
        val log = log()
        assertTrue(log.keepCamp(CampVisit(CAMP, T0, hosted = false, endedAt = null, lastSeen = T0)))
        assertTrue(log.keepCamp(CampVisit(CAMP, T0, hosted = false, endedAt = null, lastSeen = T0 + 60_000, togetherMs = 60_000, friends = mapOf(wren.id to 60_000L), inMs = 60_000)))
        // Handed over: it hosts now, but it joined this Camp.
        assertTrue(log.keepCamp(CampVisit(CAMP, T0 + 60_000, hosted = true, endedAt = T0 + 90_000, lastSeen = T0 + 90_000, togetherMs = 30_000, friends = mapOf(wren.id to 30_000L, auk.id to 30_000L), inMs = 30_000)))
        // Another Camp, alone.
        assertTrue(log.keepCamp(CampVisit("c-2", T0 + HOUR, hosted = true, endedAt = T0 + 2 * HOUR, lastSeen = T0 + 2 * HOUR)))

        assertEquals(
            listOf(
                CampVisit(CAMP, T0, hosted = false, endedAt = T0 + 90_000, lastSeen = T0 + 90_000, togetherMs = 90_000, friends = mapOf(wren.id to 90_000L, auk.id to 30_000L), inMs = 90_000),
                CampVisit("c-2", T0 + HOUR, hosted = true, endedAt = T0 + 2 * HOUR, lastSeen = T0 + 2 * HOUR),
            ),
            log.campHistorySince(0)?.visits,
        )
        // From a time on: the Camps started then.
        assertEquals(listOf("c-2"), log.campHistorySince(T0 + 1)?.visits?.map { it.campId })
    }

    @Test
    fun `a Camp rejoined after Leave is the same Camp, going on again`() = runBlocking {
        val log = log()
        log.keepCamp(CampVisit(CAMP, T0, hosted = false, endedAt = T0 + 60_000, lastSeen = T0 + 60_000, togetherMs = 60_000, friends = mapOf(kit.id to 60_000L)))
        log.keepCamp(CampVisit(CAMP, T0 + HOUR, hosted = false, endedAt = null, lastSeen = T0 + HOUR))

        assertEquals(listOf(CampVisit(CAMP, T0, hosted = false, endedAt = null, lastSeen = T0 + HOUR, togetherMs = 60_000, friends = mapOf(kit.id to 60_000L))), log.campHistorySince(0)?.visits)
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

        assertEquals(CampHistory(emptyList(), listOf(sent, got), listOf(first, second)), log.campHistorySince(0))
        assertEquals(CampHistory(emptyList(), listOf(got), listOf(second)), log.campHistorySince(T0 + 1))
    }

    @Test
    fun `a Camp a crash or a kill left going ends at its last look, an ended one keeps its end`() = runBlocking {
        val log = log()
        log.keepCamp(CampVisit(CAMP, T0, hosted = true, endedAt = null, lastSeen = T0 + 120_000))
        log.keepCamp(CampVisit("c-2", T0 + HOUR, hosted = false, endedAt = T0 + HOUR + 5, lastSeen = T0 + HOUR + 1))

        assertTrue(log.closeCamps())

        assertEquals(listOf(T0 + 120_000, T0 + HOUR + 5), log.campHistorySince(0)?.visits?.map { it.endedAt })
    }

    @Test
    fun `letting a friend go takes their time in Camps and who reacted, their reactions and their place in the Camp still counted`() = runBlocking {
        val log = log()
        log.keepCamp(CampVisit(CAMP, T0, hosted = true, endedAt = null, lastSeen = T0, togetherMs = 60_000, friends = mapOf(wren.id to 60_000L, auk.id to 60_000L)))
        log.keepReaction(KeptReaction("r1", CAMP, T0, "🔥", sent = false, friend = wren.id, hash = null))
        log.keepReaction(KeptReaction("r2", CAMP, T0 + 1, "🔥", sent = false, friend = auk.id, hash = null))
        log.keepReaction(KeptReaction("r3", CAMP, T0 + 2, "🔥", sent = true, friend = null, hash = null))

        assertTrue(log.forget(wren.id))
        // Asked again (a forget that failed part way): Wren is counted once.
        assertTrue(log.forget(wren.id))

        val left = log.campHistorySince(0)
        assertEquals(mapOf(auk.id to 60_000L), left?.visits?.single()?.friends)
        assertEquals(1, left?.visits?.single()?.others)
        assertEquals(listOf("r1" to null, "r2" to auk.id, "r3" to null), left?.reactions?.map { it.id to it.friend })
    }

    @Test
    fun `a damaged row reads leniently, one without what it is dropped`() = runBlocking {
        val log = log()
        log.db.update("INSERT INTO camp_visits (camp_id, started_at, hosted, ended_at, last_seen, together_ms) VALUES ('c-bad', 5, 'yes', NULL, 4, -9)")
        log.db.update("INSERT INTO camp_friends (camp_id, friend, together_ms) VALUES ('c-bad', 'f-Kit', -3)")
        log.db.update("INSERT INTO camp_reactions (id, camp_id, at, emoji, sent, friend, hash) VALUES ('r', 'c-bad', 6, '', 1, NULL, NULL)")
        log.db.update("INSERT INTO camp_songs (camp_id, at, hash, title, artist, album, duration_ms) VALUES ('c-bad', 7, 'h', 'Paper Lantern', NULL, NULL, -1)")

        val read = log.campHistorySince(0)

        assertEquals(listOf(CampVisit("c-bad", 5, hosted = false, endedAt = null, lastSeen = 4, togetherMs = 0, friends = mapOf("f-Kit" to 0L))), read?.visits)
        assertEquals(emptyList<KeptReaction>(), read?.reactions)
        assertEquals(listOf(KeptCampSong("c-bad", 7, "h", CardSong("Paper Lantern", null, null, 0))), read?.songs)
    }

    // The recap (KJB 4.5)

    private val wren = friend("Wren")
    private val auk = friend("Auk")

    private fun moment(kind: String, friend: String?, at: Long = T0, code: String? = null, note: String? = null, hash: String? = null, campId: String = CAMP) =
        KeptMoment(campId, at, kind, friend, code, note, hash)

    /** Wren and Auk's Camp, hosted here for 10 minutes: three songs, four reactions, a stranger in it and its moments. */
    private val rows = CampHistory(
        visits = listOf(CampVisit(CAMP, T0, hosted = true, endedAt = T0 + 600_000, lastSeen = T0 + 600_000, togetherMs = 600_000, friends = mapOf(wren.id to 600_000L, auk.id to 300_000L), others = 1)),
        reactions = listOf(
            KeptReaction("r1", CAMP, T0 + 1, "🔥", sent = true, friend = null, hash = "h-lantern"),
            KeptReaction("r2", CAMP, T0 + 2, "🔥", sent = true, friend = null, hash = "h-lantern"),
            KeptReaction("r3", CAMP, T0 + 70_000, "❤️", sent = false, friend = wren.id, hash = "h-bell"),
            KeptReaction("r4", CAMP, T0 + 70_001, "😂", sent = false, friend = null, hash = null),
        ),
        songs = listOf(KeptCampSong(CAMP, T0 + 300_000, "h-lantern", lantern), KeptCampSong(CAMP, T0, "h-lantern", lantern), KeptCampSong(CAMP, T0 + 60_000, "h-bell", bell)),
        moments = listOf(
            moment("joined", auk.id),
            moment("dedicated", HuddlePhotos.OWN, code = wren.id, note = "this solo is yours 🎸", hash = "h-bell"),
            moment("thanked", wren.id, hash = "h-bell"),
            moment("dedicated", null, code = auk.id, hash = "h-lantern"),
            moment("break", wren.id),
            moment("lost", null),
            moment("celebrated", wren.id, code = "cheers"),
            moment("left", auk.id, code = "rock"),
            moment("left", null, code = "peace"),
            moment("new_host", auk.id),
            moment("closed", HuddlePhotos.OWN, code = "goodnight"),
        ),
    )

    private val recap = CampRecap(
        CAMP, T0, T0 + 600_000, hosted = true, host = null, togetherMs = 600_000, friends = mapOf(wren.id to 600_000L, auk.id to 300_000L), others = 1,
        sent = mapOf("🔥" to 2), received = mapOf("❤️" to 1, "😂" to 1), loved = mapOf("h-lantern" to 2, "h-bell" to 1),
        // Each until the next song or the Camp's end, never more than the song: a minute, then the bell and the lantern whole.
        songs = listOf(RecapSong("h-lantern", lantern, T0, 60_000), RecapSong("h-bell", bell, T0 + 60_000, bell.durationMs), RecapSong("h-lantern", lantern, T0 + 300_000, lantern.durationMs)),
        dedications = listOf(RecapDedication(HuddlePhotos.OWN, wren.id, "h-bell", "this solo is yours 🎸", thanked = true)),
        otherDedications = 1,
        goodbyes = listOf(RecapGoodbye(auk.id, "rock")),
        joins = 1, breaks = 1, lost = 1, celebrations = 1, newHost = auk.id, closing = "goodnight",
    )

    @Test
    fun `a Camp's raw rows make its recap, each Insights figure and each moment kept, a stranger's goodbye and dedication counted only`() {
        assertEquals(listOf(recap), campRecapsOf(rows))
    }

    @Test
    fun `a recap with the rows of a rejoin adds them up, the song still playing one play capped by its length, a replay after it its own`() {
        val before = CampRecap(CAMP, T0, T0 + 120_000, hosted = false, host = wren.id, togetherMs = 120_000, friends = mapOf(wren.id to 120_000L), others = 2, sent = mapOf("🔥" to 1), songs = listOf(RecapSong("h-lantern", lantern, T0, 120_000)))
        // Back at 2:30, Paper Lantern (3:21) still playing: one play, 2:00 and the 4:10 since capped at its length.
        val rejoin = CampHistory(
            visits = listOf(CampVisit(CAMP, T0 + 150_000, hosted = false, endedAt = T0 + 400_000, lastSeen = T0 + 400_000, togetherMs = 250_000, friends = mapOf(wren.id to 250_000L, auk.id to 100_000L), others = 1)),
            reactions = listOf(KeptReaction("r9", CAMP, T0 + 160_000, "🔥", sent = true, friend = null, hash = "h-lantern")),
            songs = listOf(KeptCampSong(CAMP, T0 + 150_000, "h-lantern", lantern)),
        )
        assertEquals(
            before.copy(
                endedAt = T0 + 400_000, togetherMs = 370_000, friends = mapOf(wren.id to 370_000L, auk.id to 100_000L), sent = mapOf("🔥" to 2), loved = mapOf("h-lantern" to 1),
                songs = listOf(RecapSong("h-lantern", lantern, T0, lantern.durationMs)),
            ),
            before + rejoin,
        )
        // Back at 3:30, past the lantern's end: played again, its own play.
        val replay = rejoin.copy(visits = rejoin.visits.map { it.copy(startedAt = T0 + 210_000) }, reactions = emptyList(), songs = listOf(KeptCampSong(CAMP, T0 + 210_000, "h-lantern", lantern)))
        assertEquals(listOf(RecapSong("h-lantern", lantern, T0, 120_000), RecapSong("h-lantern", lantern, T0 + 210_000, 190_000)), (before + replay).songs)
    }

    @Test
    fun `a rejoin with the clock set back keeps the Camp's first start`() {
        val before = CampRecap(CAMP, T0, T0 + 120_000, hosted = false, host = wren.id, togetherMs = 120_000)
        val back = CampHistory(listOf(CampVisit(CAMP, T0 - HOUR, hosted = false, endedAt = T0 - HOUR + 60_000, lastSeen = T0 - HOUR + 60_000, togetherMs = 60_000)))

        assertEquals(T0, (before + back).startedAt)
    }

    @Test
    fun `a rejoin with the clock set back before any sweep keeps the Camp's first start`() = runBlocking {
        val log = log()
        assertTrue(log.keepCamp(CampVisit(CAMP, T0, hosted = false, endedAt = T0 + 60_000, lastSeen = T0 + 60_000, togetherMs = 60_000, host = wren.id)))
        assertTrue(log.keepCamp(CampVisit(CAMP, T0 - HOUR, hosted = false, endedAt = null, lastSeen = T0 - HOUR, host = wren.id)))

        assertEquals(listOf(T0), log.campHistorySince(0)?.visits?.map { it.startedAt })
        assertTrue(log.foldCamps(emptySet()))
        assertEquals(T0, log.recapOf(CAMP)?.startedAt)
    }

    @Test
    fun `each Camp is one recap, its recap with its later rows, and moments of a Camp neither kept nor folded are left out`() {
        val folded = recap.copy(closing = null)
        val other = CampVisit("c-2", T0 + HOUR, hosted = false, endedAt = T0 + 2 * HOUR, lastSeen = T0 + 2 * HOUR, host = auk.id)
        val history = CampHistory(visits = listOf(other), moments = listOf(moment("closed", HuddlePhotos.OWN, at = T0 + 700_000, code = "goodnight"), moment("closed", wren.id, code = "show", campId = "c-3")), recaps = listOf(folded))

        assertEquals(listOf(recap, CampRecap("c-2", T0 + HOUR, T0 + 2 * HOUR, hosted = false, host = auk.id)), campRecapsOf(history))
    }

    @Test
    fun `a recap is kept as JSON and read back whole, keys it does not know passed over, one that cannot be read dropped`() = runBlocking {
        val db = log().db
        db.update(PlaysSchema.CAMP_RECAP, *campRecapArgs(recap))
        db.update("INSERT INTO camp_recaps (camp_id, started_at, ended_at, hosted, recap) VALUES ('c-new', 5, 6, 0, '{\"campId\":\"c-new\",\"startedAt\":5,\"endedAt\":6,\"hosted\":false,\"mood\":\"loud\"}')")
        db.update("INSERT INTO camp_recaps (camp_id, started_at, ended_at, hosted, recap) VALUES ('c-bad', 7, 8, 0, 'not a recap')")

        val read = db.query(PlaysSchema.CAMP_RECAPS, "0", "0") { rows ->
            val at = JdbcPlayLog.ResultRow(rows)
            buildList { while (rows.next()) campRecapOf(at)?.let(::add) }
        }

        assertEquals(listOf(CampRecap("c-new", 5, 6, hosted = false), recap), read)
    }

    @Test
    fun `a recap naming a friend forgotten that cannot be read goes, and the forget is done`() = runBlocking {
        val log = log()
        log.db.update("INSERT INTO camp_recaps (camp_id, started_at, ended_at, hosted, recap) VALUES ('c-bad', 7, 8, 0, ?)", "{\"campId\":\"c-bad\",\"friends\":{\"${wren.id}\":1")

        assertTrue(log.forget(wren.id))

        assertEquals(0, log.db.query("SELECT count(*) FROM camp_recaps WHERE instr(recap, ?) > 0", wren.id) { it.next(); it.getInt(1) })
    }

    // The sweep (KJB 4.5): each Camp ended is folded into its recap, its raw rows deleted

    /** How many raw rows [log] keeps of the Camp [campId], in all its tables. */
    private fun raw(log: JdbcHuddleLog, campId: String = CAMP): Int =
        listOf("camp_visits", "camp_friends", "camp_reactions", "camp_songs", "camp_moments").sumOf { table -> log.db.query("SELECT count(*) FROM $table WHERE camp_id = ?", campId) { it.next(); it.getInt(1) } }

    /** Keeps [rows], Wren and Auk's Camp: what [watchCamp] wrote of it, and its moments. */
    private suspend fun keep(log: JdbcHuddleLog, rows: CampHistory) {
        rows.visits.forEach { assertTrue(log.keepCamp(it)) }
        rows.reactions.forEach { assertTrue(log.keepReaction(it)) }
        rows.songs.forEach { assertTrue(log.keepCampSong(it)) }
        rows.moments.forEach { assertTrue(log.keepMoment(it)) }
    }

    @Test
    fun `a Camp a 4_4 file kept folds after the upgrade into a recap with no time in it, its span and time together kept`() = runBlocking {
        val log = JdbcHuddleLog(JdbcPlayLog(version = 10)).also(logs::add)
        log.db.update("INSERT INTO camp_visits (camp_id, started_at, hosted, ended_at, last_seen, together_ms) VALUES ('c-old', ?, 0, ?, ?, 600000)", T0, T0 + 12 * HOUR, T0 + 12 * HOUR)
        log.db.update("INSERT INTO camp_friends (camp_id, friend, together_ms) VALUES ('c-old', ?, 600000)", wren.id)
        log.db.upgrade(10, PlaysSchema.VERSION)

        assertTrue(log.foldCamps(emptySet()))

        assertEquals(CampRecap("c-old", T0, T0 + 12 * HOUR, hosted = false, togetherMs = 600_000, friends = mapOf(wren.id to 600_000L)), log.recapOf("c-old"))
    }

    @Test
    fun `a file an earlier 4_5 build left at version 11 logs, folds and forgets Camps once step 12 gives it the time in them`() = runBlocking {
        val db = JdbcPlayLog(version = 11)
        val log = JdbcHuddleLog(db).also(logs::add)
        assertFalse("in_ms" in db.columns("camp_visits"))
        db.upgrade(11, PlaysSchema.VERSION)

        assertTrue(log.keepCamp(CampVisit(CAMP, T0, hosted = false, endedAt = T0 + 600_000, lastSeen = T0 + 600_000, togetherMs = 600_000, friends = mapOf(wren.id to 600_000L), inMs = 600_000)))
        assertEquals(listOf(600_000L), log.campHistorySince(0)?.visits?.map { it.inMs })
        assertTrue(log.foldCamps(emptySet()))
        assertEquals(CampRecap(CAMP, T0, T0 + 600_000, hosted = false, togetherMs = 600_000, inMs = 600_000, friends = mapOf(wren.id to 600_000L)), log.recapOf(CAMP))
        assertTrue(log.forget(wren.id))
        assertEquals(emptyMap<String, Long>(), log.recapOf(CAMP)?.friends)
    }

    @Test
    fun `three Camps ended fold into three recaps and leave no raw row, read back whole`() = runBlocking {
        val log = log()
        keep(log, rows)
        keep(log, CampHistory(listOf(CampVisit("c-2", T0 + HOUR, hosted = false, endedAt = T0 + 2 * HOUR, lastSeen = T0 + 2 * HOUR, host = auk.id))))
        keep(log, CampHistory(listOf(CampVisit("c-3", T0 + 3 * HOUR, hosted = true, endedAt = T0 + 4 * HOUR, lastSeen = T0 + 4 * HOUR))))

        assertTrue(log.foldCamps(emptySet()))

        assertEquals(0, listOf(CAMP, "c-2", "c-3").sumOf { raw(log, it) })
        assertEquals(recap, log.recapOf(CAMP))
        assertEquals(listOf(CAMP, "c-2", "c-3"), log.campHistorySince(0)?.recaps?.map { it.campId })
        assertEquals(CampHistory(), log.campHistorySince(0)?.copy(recaps = emptyList()))
    }

    @Test
    fun `a fold that fails on one Camp leaves plays_db usable and the others folded, and folds it on the next sweep`() = runBlocking {
        val log = log()
        listOf("c-a", "c-b", "c-c").forEachIndexed { i, id -> keep(log, CampHistory(listOf(CampVisit(id, T0 + i * HOUR, hosted = true, endedAt = T0 + i * HOUR + 60_000, lastSeen = T0 + i * HOUR + 60_000)))) }
        // A full or damaged file: the second Camp's recap cannot be written.
        log.db.update("CREATE TRIGGER no_room BEFORE INSERT ON camp_recaps WHEN NEW.camp_id = 'c-b' BEGIN SELECT RAISE(ABORT, 'no room'); END")

        assertEquals(false, log.foldCamps(emptySet()))

        assertEquals(listOf("c-a", "c-c"), log.campHistorySince(0)?.recaps?.map { it.campId })
        assertEquals(listOf("c-b"), log.campHistorySince(0)?.visits?.map { it.campId })
        // Plays and the Camp log are still written.
        assertTrue(log.db.put(LoggedPlay(SongRef("/storage/emulated/0/Music/KJB test/Orbit Song.mp3"), T0, 60_000, counted = true)))
        assertTrue(log.keepCamp(CampVisit("c-d", T0 + 5 * HOUR, hosted = false, endedAt = null, lastSeen = T0 + 5 * HOUR)))

        log.db.update("DROP TRIGGER no_room")
        assertTrue(log.foldCamps(setOf("c-d")))

        assertEquals(listOf("c-a", "c-b", "c-c"), log.campHistorySince(0)?.recaps?.map { it.campId })
        assertEquals(0, raw(log, "c-b"))
    }

    @Test
    fun `a closing line kept after its Camp was folded goes into its recap at the next sweep, and moments of no Camp are deleted`() = runBlocking {
        val log = log()
        keep(log, rows.copy(moments = rows.moments.filter { it.kind != "closed" }))
        assertTrue(log.foldCamps(emptySet()))
        assertTrue(log.keepMoment(moment("closed", HuddlePhotos.OWN, at = T0 + 700_000, code = "goodnight")))
        assertTrue(log.keepMoment(moment("closed", wren.id, code = "show", campId = "c-gone")))

        assertTrue(log.foldCamps(emptySet()))

        assertEquals(recap, log.recapOf(CAMP))
        assertEquals(0, raw(log) + raw(log, "c-gone"))
        assertNull(log.recapOf("c-gone"))
    }

    @Test
    fun `a Camp left and rejoined folds into one recap, the song playing across the rejoin one play`() = runBlocking {
        val log = log()
        keep(log, CampHistory(listOf(CampVisit(CAMP, T0, hosted = false, endedAt = T0 + 120_000, lastSeen = T0 + 120_000, togetherMs = 120_000, friends = mapOf(wren.id to 120_000L), host = wren.id)), songs = listOf(KeptCampSong(CAMP, T0, "h-lantern", lantern))))
        assertTrue(log.foldCamps(emptySet()))
        keep(log, CampHistory(listOf(CampVisit(CAMP, T0 + 150_000, hosted = false, endedAt = T0 + 400_000, lastSeen = T0 + 400_000, togetherMs = 250_000, friends = mapOf(wren.id to 250_000L), host = wren.id)), songs = listOf(KeptCampSong(CAMP, T0 + 150_000, "h-lantern", lantern), KeptCampSong(CAMP, T0 + 300_000, "h-bell", bell))))
        // Insights reads the recap of a Camp rejoined in its window, though it started before.
        assertEquals(listOf(CAMP), log.campHistorySince(T0 + 150_000)?.recaps?.map { it.campId })

        assertTrue(log.foldCamps(emptySet()))

        assertEquals(
            CampRecap(
                CAMP, T0, T0 + 400_000, hosted = false, host = wren.id, togetherMs = 370_000, friends = mapOf(wren.id to 370_000L),
                songs = listOf(RecapSong("h-lantern", lantern, T0, lantern.durationMs), RecapSong("h-bell", bell, T0 + 300_000, 100_000)),
            ),
            log.recapOf(CAMP),
        )
        assertEquals(emptyList<CampRecap>(), log.campHistorySince(T0 + 1)?.recaps)
    }

    @Test
    fun `a sweep leaves the Camp this phone is in alone, even with no visit row`() = runBlocking {
        val log = log()
        keep(log, rows.copy(visits = emptyList()))

        assertTrue(log.foldCamps(setOf(CAMP)))

        assertEquals(rows.reactions.size + rows.songs.size + rows.moments.size, raw(log))
    }

    @Test
    fun `a Camp a crash left going is folded as the watch starts`() = runTest {
        val log = log()
        log.keepCamp(CampVisit("c-old", T0 - HOUR, hosted = true, endedAt = null, lastSeen = T0 - HOUR + 60_000))

        val watched = watched(log)

        assertEquals(CampRecap("c-old", T0 - HOUR, T0 - HOUR + 60_000, hosted = true), watched.log.recapOf("c-old"))
        assertEquals(0, raw(log, "c-old"))
    }

    @Test
    fun `a Camp left or ended is folded though the view keeps its id, and a closing line after it shows in its recap before the next sweep`() = runTest {
        val watched = watched()
        watched.views.value = listening()
        after(60_000)
        watched.views.value = listening(phase = CampPhase.ENDED)
        runCurrent()
        assertEquals(0, raw(watched.log))
        watched.log.keepMoment(moment("closed", kit.id, at = T0 + 61_000, code = "encore"))

        assertEquals("encore", watched.log.recapOf(CAMP)?.closing)
        after(FOLD_AGAIN_MS)
        assertEquals(0, raw(watched.log))
        assertEquals("encore", watched.log.recapOf(CAMP)?.closing)
    }

    @Test
    fun `a Camp still joining keeps its moments through a sweep, and through one queued before the look that finds it`() = runTest {
        val watched = watched()
        watched.views.value = listening()
        after(60_000)
        // Off to another Camp: the first is swept as this one joins, its first moment written already.
        watched.log.keepMoment(moment("joined", auk.id, at = T0 + 60_000, campId = "c-next"))
        watched.views.value = CampView(CampPhase.JOINING, "c-next")
        runCurrent()
        assertEquals(0, raw(watched.log))
        assertEquals(1, raw(watched.log, "c-next"))
        // The sweep 10 s on comes before the look at the Camp now listened to.
        watched.log.keepMoment(moment("joined", wren.id, at = T0 + 65_000, campId = "c-next"))
        advanceTimeBy(FOLD_AGAIN_MS)
        watched.views.value = CampView(CampPhase.LISTENING, "c-next", hostId = kit.id, hostName = kit.name, state = state())
        runCurrent()

        assertEquals(2, watched.log.recapOf("c-next")?.joins)
    }

    @Test
    fun `a song playing at a leave and still at the rejoin is logged again, so its recap has it once with both times`() = runTest {
        val watched = watched()
        watched.views.value = listening()
        after(60_000)
        watched.views.value = listening(phase = CampPhase.LEFT)
        after(30_000)
        watched.views.value = listening()
        after(60_000)
        watched.views.value = listening(phase = CampPhase.ENDED)
        runCurrent()

        assertEquals(listOf(RecapSong("h-lantern", lantern, T0, 120_000)), watched.log.recapOf(CAMP)?.songs)
    }

    @Test
    fun `a sweep keeps the songs and reactions of a Camp with no visit and no recap, and deletes only its moments`() = runBlocking {
        val log = log()
        // The look's visit could not be written, its song and reaction were.
        assertTrue(log.keepCampSong(KeptCampSong("c-lost", T0, "h-lantern", lantern)))
        assertTrue(log.keepReaction(KeptReaction("r1", "c-lost", T0 + 1, "🔥", sent = true, friend = null, hash = "h-lantern")))
        assertTrue(log.keepMoment(moment("joined", wren.id, campId = "c-lost")))

        assertTrue(log.foldCamps(emptySet()))

        assertEquals(listOf("h-lantern"), log.campHistorySince(0)?.songs?.map { it.hash })
        assertEquals(listOf("r1"), log.campHistorySince(0)?.reactions?.map { it.id })
        assertEquals(0, log.db.query("SELECT count(*) FROM camp_moments WHERE camp_id = ?", "c-lost") { it.next(); it.getInt(1) })
        assertNull(log.recapOf("c-lost"))
    }

    @Test
    fun `forgetting a friend scrubs them from every recap and from the Camp's rows, the counts kept`() = runBlocking {
        val log = log()
        keep(log, rows)
        keep(log, CampHistory(listOf(CampVisit("c-2", T0 + HOUR, hosted = false, endedAt = T0 + 2 * HOUR, lastSeen = T0 + 2 * HOUR, togetherMs = 60_000, friends = mapOf(wren.id to 60_000L), host = wren.id))))
        keep(log, CampHistory(listOf(CampVisit("c-live", T0 + 3 * HOUR, hosted = false, endedAt = null, lastSeen = T0 + 3 * HOUR, host = wren.id)), moments = listOf(moment("break", wren.id, campId = "c-live"), moment("dedicated", HuddlePhotos.OWN, code = wren.id, note = "for the drive home", campId = "c-live"), moment("dedicated", wren.id, code = HuddlePhotos.OWN, note = "this solo is yours", campId = "c-live"))))
        assertTrue(log.foldCamps(setOf("c-live")))

        assertTrue(log.forget(wren.id))

        // Wren's time and dedication go; the people, time together and dedications still count.
        assertEquals(recap.copy(friends = mapOf(auk.id to 300_000L), others = 2, dedications = emptyList(), otherDedications = 2), log.recapOf(CAMP))
        assertEquals(CampRecap("c-2", T0 + HOUR, T0 + 2 * HOUR, hosted = false, togetherMs = 60_000, others = 1), log.recapOf("c-2"))
        assertEquals(0, log.db.query("SELECT count(*) FROM camp_recaps WHERE instr(recap, ?) > 0", wren.id) { it.next(); it.getInt(1) })
        assertEquals(listOf(null), log.campHistorySince(0)?.visits?.map { it.host })
        assertEquals(0, log.db.query("SELECT count(*) FROM camp_moments WHERE friend = ? OR code = ?", wren.id, wren.id) { it.next(); it.getInt(1) })
        assertEquals(3, log.db.query("SELECT count(*) FROM camp_moments WHERE camp_id = ?", "c-live") { it.next(); it.getInt(1) })
        // Their dedications' notes go with who they were.
        assertEquals(0, log.db.query("SELECT count(*) FROM camp_moments WHERE note IS NOT NULL") { it.next(); it.getInt(1) })
    }

    @Test
    fun `Insights reads the recaps with the Camps not folded yet in one read, and nothing when it fails`() = runBlocking {
        val log = log()
        keep(log, rows)
        assertTrue(log.foldCamps(emptySet()))
        val live = CampVisit("c-live", T0 + HOUR, hosted = true, endedAt = null, lastSeen = T0 + HOUR)
        assertTrue(log.keepCamp(live))

        assertEquals(CampHistory(visits = listOf(live), recaps = listOf(recap)), log.campHistorySince(0))
        log.readsFail = true
        assertNull(log.campHistorySince(0))
    }

    // A look at the Camp

    @Test
    fun `a host is together with its members listening who are friends, never one stepped out or a stranger, and plays its song`() {
        val seen = campSeenOf(hosting(listOf(member(kit), member(rook, CampMemberState.STEPPED_OUT), member(null, self = "s-stranger"))), you)

        assertEquals(CampSeen(CAMP, hosts = true, together = setOf(kit.id), hash = "h-lantern", song = lantern, others = 1), seen)
    }

    @Test
    fun `a host away is in its Camp but with no one, and nothing plays there`() {
        assertEquals(CampSeen(CAMP, hosts = true, together = emptySet(), hash = null, song = null), campSeenOf(hosting(listOf(member(kit)), away = StepOut.OWN), you))
    }

    @Test
    fun `a member is together with its host and the other friends listening, itself never counted`() {
        val seen = campSeenOf(listening(listOf(member(rook), CampMember("Wren", CampMemberState.LISTENING, "s-wren"))), you)

        assertEquals(CampSeen(CAMP, hosts = false, together = setOf(kit.id, rook.id), hash = "h-lantern", song = lantern, host = kit.id), seen)
        // The host away: the others are still together.
        assertEquals(setOf(rook.id), campSeenOf(listening(listOf(member(rook)), hostAway = true), you)?.together)
    }

    @Test
    fun `a member stepped out is in its Camp but with no one, and nothing plays there`() {
        assertEquals(CampSeen(CAMP, hosts = false, together = emptySet(), hash = null, song = null, host = kit.id), campSeenOf(listening(listOf(member(rook)), CampPhase.STEPPED_OUT), you))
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

        // Ended, it is folded into its recap.
        assertEquals(
            CampRecap(
                CAMP, T0, T0 + 300_000, hosted = true, togetherMs = 270_000, inMs = 300_000, friends = mapOf(kit.id to 270_000L, rook.id to 150_000L),
                songs = listOf(RecapSong("h-lantern", lantern, T0, 130_000), RecapSong("h-bell", bell, T0 + 130_000, 170_000)),
            ),
            watched.log.recapOf(CAMP),
        )
        assertEquals(CampHistory(), watched.log.campHistorySince(0)?.copy(recaps = emptyList()))
    }

    @Test
    fun `a Camp still going is written at every minute's look, so a crash loses a minute at most`() = runTest {
        val watched = watched()
        watched.views.value = listening(listOf(member(rook)))
        runCurrent()
        after(150_000)

        assertEquals(listOf(CampVisit(CAMP, T0, hosted = false, endedAt = null, lastSeen = T0 + 120_000, togetherMs = 120_000, friends = mapOf(kit.id to 120_000L, rook.id to 120_000L), host = kit.id, inMs = 120_000)), watched.log.campHistorySince(0)?.visits)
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
            watched.log.campHistorySince(0)?.reactions,
        )
    }

    @Test
    fun `a reaction under a self that two friends hold is kept from no friend`() = runTest {
        val watched = watched()
        watched.huddle.value = you.copy(friends = you.friends.map { if (it == rook) it.copy(self = kit.self) else it })
        watched.views.value = listening()
        runCurrent()
        after(5_000)
        watched.reactions.emit(CampReaction("r1", "❤️", 99, kit.self))
        runCurrent()
        assertEquals(listOf(null), watched.log.campHistorySince(0)?.reactions?.map { it.friend })
    }

    @Test
    fun `a Camp a crash left going ends at its last look as the watch starts, before any new Camp`() = runTest {
        val log = log()
        log.keepCamp(CampVisit("c-old", T0 - HOUR, hosted = true, endedAt = null, lastSeen = T0 - HOUR + 60_000))

        val watched = watched(log)
        watched.views.value = hosting()
        runCurrent()

        assertEquals(T0 - HOUR + 60_000, watched.log.recapOf("c-old")?.endedAt)
        assertEquals(listOf(null), watched.log.campHistorySince(0)?.visits?.map { it.endedAt })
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

        // The song played again long after its length: a play of its own.
        assertEquals(
            CampRecap(
                CAMP, T0, null, hosted = false, host = kit.id, togetherMs = 120_000, inMs = 120_000, friends = mapOf(kit.id to 120_000L),
                songs = listOf(RecapSong("h-lantern", lantern, T0, 60_000), RecapSong("h-lantern", lantern, T0 + 660_000, 60_000)),
            ),
            watched.log.recapOf(CAMP),
        )
    }

    @Test
    fun `a Camp's recap length is the time this phone was in it, for one stay`() = runTest {
        val watched = watched()
        watched.views.value = listening()
        runCurrent()
        after(150_000)
        watched.views.value = listening(phase = CampPhase.ENDED)
        runCurrent()

        assertEquals(150_000L, watched.log.recapOf(CAMP)?.inMs)
    }

    @Test
    fun `a Camp left and rejoined hours later counts the two stays, not the hours between`() = runTest {
        val watched = watched()
        watched.views.value = listening()
        runCurrent()
        after(600_000)
        watched.views.value = listening(phase = CampPhase.LEFT)
        after(10 * HOUR)
        watched.views.value = listening()
        runCurrent()
        after(600_000)
        watched.views.value = listening(phase = CampPhase.ENDED)
        runCurrent()

        val recap = watched.log.recapOf(CAMP)
        assertEquals(1_200_000L, recap?.inMs)
        assertEquals(10 * HOUR + 1_200_000, recap?.let { it.endedAt!! - it.startedAt })
    }

    @Test
    fun `a Camp rejoined while it goes on counts the stay before and the one going on, up to its latest look`() = runTest {
        val watched = watched()
        watched.views.value = listening()
        runCurrent()
        after(60_000)
        watched.views.value = listening(phase = CampPhase.LEFT)
        after(600_000)
        watched.views.value = listening()
        runCurrent()
        after(90_000)

        assertEquals(120_000L, watched.log.recapOf(CAMP)?.inMs)
    }

    @Test
    fun `a Camp the app was killed in ends at its last look, its time in it counted up to that look`() = runTest {
        val log = log()
        val killed = Watched(MutableStateFlow(CampView()), MutableSharedFlow(extraBufferCapacity = 8), MutableStateFlow(you), log)
        val app = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]))
        watchCamp(killed.views, killed.reactions, killed.huddle, log, app) { T0 + testScheduler.currentTime }
        runCurrent()
        killed.views.value = listening()
        runCurrent()
        after(150_000)
        app.cancel()
        after(HOUR)

        watched(log)

        val recap = log.recapOf(CAMP)
        assertEquals(T0 + 120_000, recap?.endedAt)
        assertEquals(120_000L, recap?.inMs)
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

        // The leave folded the Camp; the rejoin logged the song again, and its recap joins the two.
        val songs = watched.log.recapOf(CAMP)?.songs
        assertEquals(listOf("h-lantern" to T0, "h-bell" to T0 + 70_000, "h-lantern" to T0 + 80_000), songs?.map { it.hash to it.at })
        assertEquals(60_000L, songs?.first()?.heardMs)
    }

    @Test
    fun `a host let go and forgotten in their Camp is never written back by the next look, nor folded into its recap`() = runTest {
        val watched = watched()
        watched.huddle.value = you.copy(friends = listOf(wren, auk))
        watched.views.value = CampView(CampPhase.LISTENING, CAMP, hostId = wren.id, hostName = wren.name, state = state(members = listOf(member(auk))))
        runCurrent()
        after(30_000)
        // Wren removed (a past friend), then Delete history on their page.
        watched.huddle.value = you.copy(friends = listOf(auk))
        runCurrent()
        assertTrue(watched.log.forget(wren.id))
        after(LOOK_MS)

        val visit = watched.log.campHistorySince(0)?.visits?.single()
        assertNull(visit?.host)
        assertEquals(setOf(auk.id), visit?.friends?.keys)
        watched.views.value = CampView(CampPhase.ENDED, CAMP)
        runCurrent()
        assertEquals(0, watched.log.db.query("SELECT count(*) FROM camp_recaps WHERE instr(recap, ?) > 0", wren.id) { it.next(); it.getInt(1) })
    }

    @Test
    fun `a look taken before a host was forgotten never writes them back`() = runBlocking {
        val log = log()
        val look = CampVisit(CAMP, T0, hosted = false, endedAt = null, lastSeen = T0, host = wren.id)
        assertTrue(log.keepCamp(look))
        assertTrue(log.forget(wren.id))

        assertTrue(log.keepCamp(look.copy(lastSeen = T0 + LOOK_MS)))

        assertEquals(listOf(null), log.campHistorySince(0)?.visits?.map { it.host })
    }

    private companion object {
        const val CAMP: String = "c-1"
        const val T0: Long = 1_800_000_000_000L
        const val HOUR: Long = 3_600_000L
    }
}
