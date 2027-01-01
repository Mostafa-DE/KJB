package app.lyrify.stats

import app.lyrify.audio.OutputKind
import app.lyrify.library.SongRef
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import java.sql.SQLException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * `plays.db`'s own SQL ([PlaysSchema]) on the laptop's SQLite ([JdbcPlayLog]): a new file, a 3.1.0 file brought up to
 * date, the step run again after a downgrade, what a play keeps when written again, what a backup reads, the totals
 * every list and count reads, which leave the short plays out as 3.1.0 had none, and the interaction log. Made-up
 * names only.
 */
class PlaysSqlTest {
    private val stores = mutableListOf<JdbcPlayLog>()

    private fun store(version: Int = PlaysSchema.VERSION): JdbcPlayLog = JdbcPlayLog(version).also(stores::add)

    @After
    fun close() = stores.forEach(JdbcPlayLog::close)

    private val salt = SongRef("$MUSIC/Salt Lattice.mp3", 12)
    private val ember = SongRef("$MUSIC/Ember Ledger.mp3", 14)
    private val alder = SongRef("$MUSIC/Alder Smoke.mp3")

    private val picked = PlayStart(StartedBy.PICKED, SourceKind.ALBUM, shuffled = false, songKey = "salt lattice|kjb test band|harbour glass|105")

    /** A play as 3.1.0 wrote it: its statement, word for word. */
    private fun JdbcPlayLog.put310(play: LoggedPlay) =
        update(PUT_310, play.song.path, play.startedAt, play.song.mediaStoreId, play.heardMs, if (play.counted) 1L else 0L)

    /** 3.1.0's totals of this file, word for word. */
    private fun JdbcPlayLog.totals310(from: Long = Long.MIN_VALUE, until: Long = Long.MAX_VALUE): Set<SongPlays> =
        query(TOTALS_310, from.toString(), until.toString()) { rows ->
            buildSet {
                while (rows.next()) {
                    val number = { at: Int -> (rows.getObject(at) as Number?)?.toLong() }
                    songPlaysOf(rows.getString(1), number(2), number(3), number(4), number(5))?.let(::add)
                }
            }
        }

    // Versions

    @Test
    fun `a new file has every column a play keeps`() {
        assertEquals(PLAYS_310 + NEW_COLUMNS, store().columns("plays"))
        assertEquals(OPEN_PLAYS_310, store().columns("open_plays"))
    }

    @Test
    fun `a 3_1_0 file keeps every play as it was, and gains the new columns empty`() = runBlocking {
        val store = store(version = 2)
        val heard = LoggedPlay(salt, T0, 200_000, counted = true)
        val skipped = LoggedPlay(ember, T0 + 1, 20_000, counted = false)
        store.put310(heard)
        store.put310(skipped)

        store.upgrade(2, PlaysSchema.VERSION)

        assertEquals(PLAYS_310 + NEW_COLUMNS, store.columns("plays"))
        assertEquals(listOf(heard, skipped), store.all())
    }

    @Test
    fun `the upgrade marks the plays an import made, nothing heard and counted, and only those`() = runBlocking {
        val store = store(version = 2)
        // ImportPlan's shape: counted, nothing heard, a millisecond apart.
        val imports = listOf(LoggedPlay(salt, T0 - 1, 0, counted = true), LoggedPlay(salt, T0, 0, counted = true))
        val heard = LoggedPlay(salt, T0 + 1, 180_000, counted = true)
        val uncounted = LoggedPlay(ember, T0 + 2, 0, counted = false)
        (imports + heard + uncounted).forEach { store.put310(it) }

        store.upgrade(2, PlaysSchema.VERSION)

        assertEquals(imports.map { it.copy(imported = true) } + heard + uncounted, store.all())
    }

    @Test
    fun `the step runs again after a downgrade without harm, and marks the imports 3_1_0 made meanwhile`() = runBlocking {
        val store = store()
        val kept = LoggedPlay(salt, T0, 200_000, counted = true, start = picked, zoneOffsetMinutes = 180, end = PlayEnded(PlayEnd.FINISHED, 210_000))
        store.put(kept)
        // 3.1.0 keeps the file as it is (its version set back to 2) and writes an import's plays as it always did.
        val imported = LoggedPlay(ember, T0 + 5, 0, counted = true)
        store.put310(imported)

        store.upgrade(2, PlaysSchema.VERSION)

        assertEquals(PLAYS_310 + NEW_COLUMNS, store.columns("plays"))
        assertEquals(listOf(kept, imported.copy(imported = true)), store.all())
    }

    @Test
    fun `a 3_1_1 file keeps every play as it was, without real minutes, so Insights fall back on the time heard`() = runBlocking {
        val store = store(version = 3)
        store.update(
            "INSERT INTO plays (path, started_at, media_id, heard_ms, counted, zone_offset_min) VALUES (?, ?, ?, ?, ?, ?)",
            salt.path, T0, 12, 200_000, 1, 180,
        )

        store.upgrade(3, PlaysSchema.VERSION)

        assertEquals(PLAYS_310 + NEW_COLUMNS, store.columns("plays"))
        assertEquals(listOf(LoggedPlay(salt, T0, 200_000, counted = true, zoneOffsetMinutes = 180)), store.all())
    }

    // Writing a play again

    @Test
    fun `a play keeps the most real minutes written, and a write without them takes none away`() = runBlocking {
        val store = store()
        val begun = LoggedPlay(salt, T0, 30_000, counted = false, clockMs = 15_000)
        store.put(begun, OpenState(210_000, 30_000, listOf(HeardSpan(0, 30_000))))
        // Kept as still going with them, so a restart goes on from them.
        assertEquals(listOf(begun), store.openPlays().map { it.play })

        store.put(begun.copy(heardMs = 60_000, clockMs = 45_000))
        assertEquals(listOf(45_000L), store.all().map { it.clockMs })
        // A restore of a backup from before (3.1.1's) or the same play told again from scratch.
        store.putAll(listOf(begun.copy(clockMs = null), begun.copy(clockMs = 2_000)))
        assertEquals(listOf(45_000L), store.all().map { it.clockMs })

        // A play from before, without them, gets them from a later write.
        store.put(LoggedPlay(ember, T0 + 1, 20_000, counted = false))
        store.put(LoggedPlay(ember, T0 + 1, 20_000, counted = false, clockMs = 20_000))
        assertEquals(listOf(45_000L, 20_000L), store.all().map { it.clockMs })
    }

    @Test
    fun `a play keeps the most of its song covered, and a write without it takes none away, by every read`() = runBlocking {
        val store = store()
        val begun = LoggedPlay(salt, T0, 30_000, counted = false, coveredMs = 25_000)
        store.put(begun, OpenState(210_000, 30_000, listOf(HeardSpan(0, 25_000))))
        assertEquals(listOf(begun), store.openPlays().map { it.play })

        store.put(begun.copy(heardMs = 60_000, coveredMs = 45_000))
        // A restore of a backup from before, or the same play told again from scratch.
        store.putAll(listOf(begun.copy(coveredMs = null), begun.copy(coveredMs = 2_000)))
        // A play from before, without it, gets it from a later write.
        store.put(LoggedPlay(ember, T0 + 1, 20_000, counted = false))
        store.put(LoggedPlay(ember, T0 + 1, 20_000, counted = false, coveredMs = 20_000))

        val covered = listOf(45_000L, 20_000L)
        assertEquals(covered, store.all().map { it.coveredMs })
        assertEquals(covered, store.since(T0)!!.map { it.coveredMs })
        assertEquals(covered, store.written(0, T0)!!.map { it.coveredMs })
    }

    @Test
    fun `in an updated file too, a play is a changed one when only what it covered changes`() = runBlocking {
        val store = store(version = 14)
        store.update("INSERT INTO plays (path, started_at, media_id, heard_ms, counted) VALUES (?, ?, ?, ?, ?)", salt.path, T0, 12, 200_000, 1)
        store.upgrade(14, PlaysSchema.VERSION)
        val before = store.writes()

        store.update("UPDATE plays SET covered_ms = ? WHERE path = ?", 60_000, salt.path)

        assertEquals(listOf(60_000L), store.written(before, T0).map { it.coveredMs })
    }

    @Test
    fun `a play keeps how it began and its time zone as first written, and how it ended as last written`() = runBlocking {
        val store = store()
        val begun = LoggedPlay(salt, T0, 15_000, counted = false, start = picked, zoneOffsetMinutes = 120)
        store.put(begun, OpenState(210_000, 15_000, listOf(HeardSpan(0, 15_000))))
        // After a restart it goes on as the play kept, though the player now says less of how it began, and it ends.
        val ended = begun.copy(heardMs = 200_000, counted = true, end = PlayEnded(PlayEnd.FINISHED, 210_000))
        store.put(ended.copy(start = PlayStart(StartedBy.UNKNOWN, null, shuffled = true, songKey = null), zoneOffsetMinutes = 180))
        assertEquals(listOf(ended), store.all())

        // A restore of a backup that kept less (3.1.0's) takes nothing away; a later end is the one kept.
        store.putAll(listOf(LoggedPlay(SongRef(salt.path), T0, 10_000, counted = false)))
        assertEquals(listOf(ended), store.all())
        store.put(ended.copy(end = PlayEnded(PlayEnd.STOPPED, 1_000)))
        assertEquals(listOf(ended.copy(end = PlayEnded(PlayEnd.STOPPED, 1_000))), store.all())
    }

    @Test
    fun `a song key the first write lacked is filled in by a later one, the rest of how the play began kept`() = runBlocking {
        val store = store()
        // Kept before the library was read, so without the song's key; after a restart the play goes on, the key known.
        store.put(LoggedPlay(salt, T0, 15_000, counted = false, start = picked.copy(songKey = null), zoneOffsetMinutes = 120))
        store.put(LoggedPlay(salt, T0, 200_000, counted = true, start = PlayStart(StartedBy.UNKNOWN, SourceKind.SEARCH, shuffled = true, songKey = picked.songKey)))

        assertEquals(listOf(picked), store.all().map { it.start })
    }

    @Test
    fun `a play an import made stays marked when written again`() = runBlocking {
        val store = store()
        store.put(LoggedPlay(salt, T0, 0, counted = true, imported = true))
        store.put(LoggedPlay(salt, T0, 0, counted = true))
        assertEquals(listOf(LoggedPlay(salt, T0, 0, counted = true, imported = true)), store.all())
    }

    @Test
    fun `a backup reads every play with all it keeps, the short ones too, the oldest first`() = runBlocking {
        val store = store()
        val plays = listOf(
            LoggedPlay(salt, T0, 200_000, counted = true, start = picked, zoneOffsetMinutes = 180, end = PlayEnded(PlayEnd.FINISHED, 210_000), clockMs = 100_000),
            LoggedPlay(
                ember, T0 + 1_000, 400, counted = false,
                start = PlayStart(StartedBy.AUTO, SourceKind.PLAYLIST, shuffled = true, songKey = "ember ledger||night ferry|90"),
                zoneOffsetMinutes = -300, end = PlayEnded(PlayEnd.NEXT, 400),
            ),
            LoggedPlay(alder, T0 + 2_000, 0, counted = false, start = PlayStart(StartedBy.SUGGESTED, null, shuffled = false, songKey = null), zoneOffsetMinutes = 0, end = PlayEnded(PlayEnd.JUMP, 0)),
            LoggedPlay(alder, T0 + 3_000, 0, counted = true, imported = true),
            LoggedPlay(salt, T0 + 4_000, 30_000, counted = false),
        )
        store.putAll(plays.reversed())
        assertEquals(plays, store.all())
    }

    @Test
    fun `suggestions read the plays from a start on, the short ones too, the oldest first, with all they keep, as the whole log and the fake log do`() = runBlocking {
        val store = store()
        val plays = listOf(
            LoggedPlay(salt, T0, 200_000, counted = true, start = picked, zoneOffsetMinutes = 180, end = PlayEnded(PlayEnd.FINISHED, 210_000), clockMs = 200_000),
            LoggedPlay(ember, T0 + 1_000, 400, counted = false, start = picked.copy(by = StartedBy.AUTO), zoneOffsetMinutes = 180, end = PlayEnded(PlayEnd.NEXT, 400), clockMs = 400),
            LoggedPlay(alder, T0 + 2_000, 90_000, counted = true, start = picked.copy(by = StartedBy.SUGGESTED), zoneOffsetMinutes = 180, end = PlayEnded(PlayEnd.FINISHED, 95_000), clockMs = 45_000),
            LoggedPlay(salt, T0 + 3_000, 0, counted = true, imported = true),
        )
        store.putAll(plays.reversed())
        assertEquals(plays.drop(1), store.since(T0 + 1_000))
        // The same plays as the whole log reads them (real minutes too), so Suggestions see no change where there is none.
        assertEquals(store.all().drop(1), store.since(T0 + 1_000))
        assertEquals(emptyList<LoggedPlay>(), store.since(T0 + 3_001))
        assertEquals(plays.drop(2), FakePlayLog(plays).since(T0 + 2_000))
    }

    @Test
    fun `a damaged row reads leniently`() = runBlocking {
        val store = store()
        store.update(
            "INSERT INTO plays (path, started_at, media_id, heard_ms, counted, started_by, source, shuffled, zone_offset_min, song_key, ended_how, ended_at_ms, imported) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            salt.path, T0, 12, 5_000, 0, "sideways", "NOWHERE", "yes", 99_999, "k", "later", -40, 7,
        )
        store.update("INSERT INTO plays (path, started_at, heard_ms, counted, ended_how) VALUES (?, ?, ?, ?, ?)", ember.path, T0 + 1, 5_000, 0, "next")

        assertEquals(
            listOf(
                // A code this version does not know is unknown, a list's kind none, a time zone past 18 hours none, and
                // an end before the song's start its start.
                LoggedPlay(salt, T0, 5_000, counted = false, start = PlayStart(StartedBy.UNKNOWN, null, shuffled = false, songKey = "k"), end = PlayEnded(PlayEnd.UNKNOWN, 0), imported = true),
                // How it ended without where: no end.
                LoggedPlay(SongRef(ember.path), T0 + 1, 5_000, counted = false),
            ),
            store.all(),
        )
    }

    // Several threads (Sql's contract, PlayLog.kt)

    /** Returns once this thread is seen waiting for [lock]'s monitor; fails if it ends first or 5 s go by. */
    private fun Thread.seenWaitingFor(lock: Any) {
        val until = System.nanoTime() + 5_000_000_000L
        while (ManagementFactory.getThreadMXBean().getThreadInfo(threadId())?.lockInfo?.identityHashCode != System.identityHashCode(lock)) {
            assertTrue("$name never waited for $lock", isAlive && System.nanoTime() < until)
            Thread.sleep(1)
        }
    }

    @Test
    fun `a transaction holds the log to its end, so another thread's waits and both are kept whole, as plays_db's do`() {
        val store = store(version = 2)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failed = CopyOnWriteArrayList<Throwable>()
        val first = thread(name = "first") {
            runCatching {
                store.transaction {
                    store.put310(LoggedPlay(salt, T0, 200_000, counted = true))
                    entered.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
            }.onFailure(failed::add)
        }
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        val second = thread(name = "second") { runCatching { store.transaction { store.put310(LoggedPlay(ember, T0 + 1, 200_000, counted = true)) } }.onFailure(failed::add) }
        try {
            second.seenWaitingFor(store.connection)
        } finally {
            release.countDown()
        }
        listOf(first, second).forEach { it.join(10_000); assertFalse("${it.name} still runs", it.isAlive) }

        assertEquals(emptyList<String>(), failed.map { it.stackTraceToString() })
        assertEquals(setOf(salt.path, ember.path), store.totals310().map { it.song.path }.toSet())
    }

    @Test
    fun `a read or write on another thread waits for a transaction, and sees only what it committed`() {
        val store = store(version = 2)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failed = CopyOnWriteArrayList<Throwable>()
        val first = thread(name = "first") {
            runCatching {
                store.transaction {
                    store.put310(LoggedPlay(salt, T0, 200_000, counted = true))
                    entered.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    throw SQLException("rolled back")
                }
            }.onFailure(failed::add)
        }
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        val write = thread(name = "write") { runCatching { store.put310(LoggedPlay(ember, T0 + 1, 200_000, counted = true)) }.onFailure(failed::add) }
        val read = CopyOnWriteArrayList<String>()
        val reader = thread(name = "reader") { runCatching { read += store.totals310().map { it.song.path } }.onFailure(failed::add) }
        try {
            write.seenWaitingFor(store.connection)
            reader.seenWaitingFor(store.connection)
        } finally {
            release.countDown()
        }
        listOf(first, write, reader).forEach { it.join(10_000); assertFalse("${it.name} still runs", it.isAlive) }

        assertEquals(listOf("rolled back"), failed.map { if (it is SQLException && it.message == "rolled back") it.message else it.stackTraceToString() })
        assertFalse("read the open transaction's play: $read", salt.path in read)
        assertEquals(setOf(ember.path), store.totals310().map { it.song.path }.toSet())
    }

    // What reads the log

    @Test
    fun `the totals leave out the short plays, so every list and count reads as 3_1_0's did`() = runBlocking {
        val logged = listOf(
            LoggedPlay(salt, T0, 200_000, counted = true, end = PlayEnded(PlayEnd.FINISHED, 210_000)),
            LoggedPlay(salt, T0 + 1_000, 2_000, counted = false, end = PlayEnded(PlayEnd.NEXT, 2_000)),
            LoggedPlay(ember, T0 + 2_000, 0, counted = true, imported = true),
            LoggedPlay(ember, T0 + 3_000, 1_000, counted = false),
        )
        val short = listOf(
            // The latest play of a song, with another id hint: the hint stays the one of its last logged play.
            LoggedPlay(SongRef(salt.path, 99), T0 + 4_000, 999, counted = false, end = PlayEnded(PlayEnd.NEXT, 999)),
            LoggedPlay(ember, T0 + 5_000, 0, counted = false, end = PlayEnded(PlayEnd.JUMP, 0)),
            // A song only ever skipped has no totals at all.
            LoggedPlay(alder, T0 + 6_000, 300, counted = false, end = PlayEnded(PlayEnd.BACK, 300)),
        )
        val now = store()
        now.putAll(logged + short)
        val before = store(version = 2)
        logged.forEach { before.put310(it) }

        assertEquals(before.totals310(), now.totals().toSet())
        assertEquals(before.totals310(T0 + 1_000, T0 + 4_000), now.totals(T0 + 1_000, T0 + 4_000).toSet())
        assertEquals(setOf(salt.path, ember.path), now.totals().map { it.song.path }.toSet())
    }

    @Test
    fun `the fake log keeps plays as plays_db does`() = runBlocking {
        val writes = listOf(
            LoggedPlay(salt, T0, 15_000, counted = false, start = picked, zoneOffsetMinutes = 120, clockMs = 7_500) to OpenState(210_000, 15_000, emptyList()),
            LoggedPlay(SongRef(salt.path), T0, 200_000, counted = true, start = PlayStart(StartedBy.UNKNOWN, null, true, null), zoneOffsetMinutes = 60, end = PlayEnded(PlayEnd.FINISHED, 210_000), clockMs = 100_000) to null,
            LoggedPlay(ember, T0 + 1_000, 500, counted = false, end = PlayEnded(PlayEnd.NEXT, 500)) to null,
            LoggedPlay(ember, T0 + 2_000, 0, counted = true, imported = true) to null,
            LoggedPlay(ember, T0 + 2_000, 0, counted = true) to null,
            LoggedPlay(SongRef(alder.path, 5), T0 + 3_000, 300, counted = false) to null,
            // The song's key, missing at first, is filled in by a later write; how it began is not.
            LoggedPlay(alder, T0 + 4_000, 20_000, counted = false, start = PlayStart(StartedBy.NEXT, SourceKind.FOLDER, false, null)) to OpenState(200_000, 20_000, emptyList()),
            LoggedPlay(alder, T0 + 4_000, 30_000, counted = false, start = PlayStart(StartedBy.UNKNOWN, null, true, "alder smoke||harbour glass|100"), clockMs = 30_000) to null,
            // Real minutes told again without them.
            LoggedPlay(alder, T0 + 4_000, 30_000, counted = false) to null,
            // Where it was heard, missing at first, is filled in by a later write; its playlist is not replaced.
            LoggedPlay(salt, T0 + 5_000, 20_000, counted = false, start = fromPlaylist.copy(output = null)) to OpenState(200_000, 20_000, emptyList()),
            LoggedPlay(salt, T0 + 5_000, 90_000, counted = true, start = fromPlaylist.copy(playlistId = "another", output = OutputKind.WIRED)) to null,
        )
        val fake = FakePlayLog()
        val sql = store()
        writes.forEach { (play, open) ->
            fake.put(play, open)
            sql.put(play, open)
        }

        assertEquals(sql.all(), fake.all())
        assertEquals(sql.totals().toSet(), fake.totals().toSet())
        assertEquals(sql.totals(T0 + 1_000, T0 + 3_000).toSet(), fake.totals(T0 + 1_000, T0 + 3_000).toSet())
        assertEquals(sql.since(T0 + 1_000), fake.since(T0 + 1_000))
    }

    // Where you listen and Top playlists (version 7, KJB v4)

    private val fromPlaylist = picked.copy(source = SourceKind.PLAYLIST, output = OutputKind.BLUETOOTH, playlistId = "4f1c2a90-0d1e-4c3b-9a55-made0up00001")

    @Test
    fun `an r7 file keeps every play as it was, and gains where each was heard and its playlist empty`() = runBlocking {
        val store = store(version = 6)
        val play = LoggedPlay(salt, T0, 200_000, counted = true, start = picked, zoneOffsetMinutes = 180, end = PlayEnded(PlayEnd.FINISHED, 210_000), clockMs = 190_000)
        // Written as test-v4-r7 writes it: its columns only.
        store.update(
            "INSERT INTO plays (path, started_at, media_id, heard_ms, counted, started_by, source, shuffled, zone_offset_min, song_key, ended_how, ended_at_ms, imported, clock_ms) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            salt.path, T0, 12, 200_000, 1, "picked", "album", 0, 180, picked.songKey, "finished", 210_000, 0, 190_000,
        )

        store.upgrade(6, PlaysSchema.VERSION)

        assertEquals(PLAYS_310 + NEW_COLUMNS, store.columns("plays"))
        assertEquals(listOf(play), store.all())
        // A downgrade keeps the file; the next upgrade runs the step again without harm.
        store.upgrade(6, PlaysSchema.VERSION)
        assertEquals(listOf(play), store.all())
    }

    @Test
    fun `a play keeps where it was heard and its playlist as first written, a part the first write lacked filled in later`() = runBlocking {
        val store = store()
        store.put(LoggedPlay(salt, T0, 15_000, counted = false, start = fromPlaylist.copy(output = null), zoneOffsetMinutes = 180), OpenState(210_000, 15_000, emptyList()))
        // After a restart it goes on as the play kept, the phone on its speaker now and the player in another queue.
        store.put(LoggedPlay(salt, T0, 200_000, counted = true, start = PlayStart(StartedBy.UNKNOWN, SourceKind.SEARCH, shuffled = true, songKey = null, output = OutputKind.SPEAKER)))
        store.put(LoggedPlay(ember, T0 + 1_000, 90_000, counted = true, start = fromPlaylist))
        // Written again with another output and another playlist (a resume after a restart): the first ones stay.
        store.put(LoggedPlay(ember, T0 + 1_000, 120_000, counted = true, start = fromPlaylist.copy(output = OutputKind.WIRED, playlistId = "0b9e-made-up-other")))

        assertEquals(listOf(fromPlaylist.copy(output = OutputKind.SPEAKER), fromPlaylist), store.all().map { it.start })
        assertEquals(store.all(), store.since(T0))
        // A restore of a backup that kept less (r7's) takes nothing away.
        store.putAll(listOf(LoggedPlay(ember, T0 + 1_000, 90_000, counted = true, start = picked)))
        assertEquals(fromPlaylist, store.all().last().start)
    }

    @Test
    fun `where a play was heard and its playlist read leniently, a playlist's id only for a play from a playlist`() = runBlocking {
        val store = store()
        val insert = "INSERT INTO plays (path, started_at, heard_ms, counted, started_by, source, shuffled, output, playlist_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"
        store.update(insert, salt.path, T0, 5_000, 0, "picked", "album", 0, "jetpack", "Harbour Glass")
        store.update(insert, ember.path, T0 + 1, 5_000, 0, "auto", "playlist", 1, "wired", " ")
        store.update(insert, alder.path, T0 + 2, 5_000, 0, "next", "playlist", 0, "car", fromPlaylist.playlistId)
        store.update(insert, alder.path, T0 + 3, 5_000, 0, "picked", "playlist", 0, "speaker", fromPlaylist.playlistId + "#q12")

        assertEquals(
            listOf(
                // An output this version does not know is none, and an album's key (which holds names) is never a playlist's.
                PlayStart(StartedBy.PICKED, SourceKind.ALBUM, shuffled = false, songKey = null),
                PlayStart(StartedBy.AUTO, SourceKind.PLAYLIST, shuffled = true, songKey = null, output = OutputKind.WIRED),
                PlayStart(StartedBy.NEXT, SourceKind.PLAYLIST, shuffled = false, songKey = null, output = OutputKind.CAR, playlistId = fromPlaylist.playlistId),
                // A saved queue made from a playlist (New queue in Add to): its own key, so no playlist's.
                PlayStart(StartedBy.PICKED, SourceKind.PLAYLIST, shuffled = false, songKey = null, output = OutputKind.SPEAKER),
            ),
            store.all().map { it.start },
        )
    }

    @Test
    fun `a play keeps a playlist's own id only, never a saved queue's made from it, another list's key or a blank one`() {
        val id = fromPlaylist.playlistId
        assertEquals(id, playlistIdOf(SourceKind.PLAYLIST, id))
        // New queue in Add to keeps the list's kind and gives the queue a key of its own (QueueBook.newQueue): its songs
        // are its own (more can be added from anywhere), so its plays name no playlist; saved again, the same.
        assertEquals(null, playlistIdOf(SourceKind.PLAYLIST, "$id#q3"))
        assertEquals(null, playlistIdOf(SourceKind.PLAYLIST, "$id#q3#q7"))
        // An album's or a folder's key holds names or paths; a blank one or none is no id.
        assertEquals(null, playlistIdOf(SourceKind.ALBUM, """["Kit Calloway","Harbour Glass"]"""))
        assertEquals(null, playlistIdOf(SourceKind.FOLDER, "Music/Rips"))
        assertEquals(null, playlistIdOf(SourceKind.PLAYLIST, " "))
        assertEquals(null, playlistIdOf(null, id))
        assertEquals(null, playlistIdOf(SourceKind.PLAYLIST, null))
    }

    // The interaction log (version 5)

    private val searched = Interaction(T0, InteractionKind.SEARCH, 180, words = "Harbour Glass")
    private val album = Interaction(T0 + 1_000, InteractionKind.OPEN, 180, Target(TargetKind.ALBUM, """["KJB Test Band","Harbour Glass"]"""))
    private val lyrics = Interaction(T0 + 2_000, InteractionKind.LYRICS, -300, Target(TargetKind.SONG, salt.path))

    @Test
    fun `a 3_1_1 file gains the interaction log empty, every play kept`() = runBlocking {
        val store = store(version = 3)
        val play = LoggedPlay(salt, T0, 200_000, counted = true, start = picked, zoneOffsetMinutes = 180, end = PlayEnded(PlayEnd.FINISHED, 210_000))
        // Written as 3.1.1 writes it: its columns only (no real minutes there yet, step 4).
        store.update(
            "INSERT INTO plays (path, started_at, media_id, heard_ms, counted, started_by, source, shuffled, zone_offset_min, song_key, ended_how, ended_at_ms) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            salt.path, T0, 12, 200_000, 1, "picked", "album", 0, 180, picked.songKey, "finished", 210_000,
        )

        store.upgrade(3, PlaysSchema.VERSION)

        assertEquals(INTERACTION_COLUMNS, store.columns("interactions"))
        assertEquals(listOf(play), store.all())
        assertEquals(emptyList<Interaction>(), store.interactions())
        // A downgrade keeps the file; the next upgrade runs the step again without harm.
        store.note(album)
        store.upgrade(3, PlaysSchema.VERSION)
        assertEquals(listOf(album), store.interactions())
    }

    @Test
    fun `the interaction log is a step of its own after version 4, so a file at version 4 gains it too`() = runBlocking {
        val store = store(version = 4)
        assertEquals(emptySet<String>(), store.columns("interactions"))

        store.upgrade(4, PlaysSchema.VERSION)

        assertEquals(INTERACTION_COLUMNS, store.columns("interactions"))
    }

    @Test
    fun `an interaction reads back as noted, and a search noted again at its time takes the result tapped`() = runBlocking {
        val store = store()
        listOf(lyrics, searched, album).forEach { store.note(it) }
        assertEquals(listOf(searched, album, lyrics), store.interactions())

        val tapped = searched.copy(target = Target(TargetKind.SONG, ember.path))
        store.note(tapped)
        // Another kind at the same time is another interaction.
        val opened = Interaction(T0, InteractionKind.OPEN, 180, Target(TargetKind.PLAYLIST, "list-7"))
        store.note(opened)

        assertEquals(listOf(opened, tapped, album, lyrics), store.interactions())
    }

    @Test
    fun `the interactions between two bounds, from inclusive until exclusive`() = runBlocking {
        val store = store()
        listOf(searched, album, lyrics).forEach { store.note(it) }

        assertEquals(listOf(album), store.interactions(T0 + 1_000, T0 + 2_000))
        assertEquals(listOf(album, lyrics), store.interactions(from = T0 + 1))
        assertEquals(listOf(searched), store.interactions(until = T0 + 1_000))
    }

    @Test
    fun `forgetting a search's words keeps the search and its result, and touches nothing else`() = runBlocking {
        val store = store()
        val tapped = searched.copy(target = Target(TargetKind.ARTIST, "Kit Calloway"))
        val other = Interaction(T0 + 5_000, InteractionKind.SEARCH, 180, words = "Salt Lattice")
        val opened = Interaction(T0 + 5_000, InteractionKind.OPEN, 180, Target(TargetKind.ARTIST, "Kit Calloway"))
        listOf(tapped, other, opened).forEach { store.note(it) }

        store.forget(listOf(T0, T0 + 5_000))

        assertEquals(listOf(tapped.copy(words = null), opened, other.copy(words = null)), store.interactions())
    }

    @Test
    fun `a restore adds the interactions not there, one there kept as the phone has it`() = runBlocking {
        val store = store()
        // Removed from Recent searches on this phone since the backup was made.
        store.note(searched.copy(words = null))

        store.putAll(emptyList(), listOf(searched, album))
        store.putAll(emptyList(), listOf(searched, album))

        assertEquals(listOf(searched.copy(words = null), album), store.interactions())
    }

    @Test
    fun `a damaged interaction reads leniently, and one without a time or of an unknown kind is dropped`() = runBlocking {
        val store = store()
        val insert = "INSERT INTO interactions (at, kind, zone_offset_min, words, target, target_key) VALUES (?, ?, ?, ?, ?, ?)"
        store.update(insert, T0, "search", 99_999, "   ", "shelf", "x")
        store.update(insert, T0, "open", "east", null, "album", null)
        store.update(insert, T0 + 1, "lyrics", 60, null, "song", salt.path)
        store.update(insert, T0 + 2, "share", 60, null, "song", salt.path)
        store.update(insert, 0, "open", 60, null, "album", "a")
        store.update(insert, -5, "open", 60, null, "album", "a")

        assertEquals(
            listOf(
                // Blank words and a time zone past 18 hours are none; a target of a kind unknown here, or without its key, is none.
                Interaction(T0, InteractionKind.OPEN, null),
                Interaction(T0, InteractionKind.SEARCH, null),
                Interaction(T0 + 1, InteractionKind.LYRICS, 60, Target(TargetKind.SONG, salt.path)),
            ),
            store.interactions(),
        )
    }

    @Test
    fun `the fake log keeps interactions as plays_db does`() = runBlocking {
        val tapped = searched.copy(target = Target(TargetKind.FOLDER, "Music/Rips"))
        val fake = FakePlayLog()
        val sql = store()
        listOf(fake, sql).forEach { store ->
            listOf(lyrics, searched, album, tapped).forEach { store.note(it) }
            store.forget(listOf(T0, T0 + 1_000))
            store.putAll(emptyList(), listOf(searched, Interaction(T0 + 9_000, InteractionKind.OPEN, 0, Target(TargetKind.SONG, ember.path))))
        }

        assertEquals(sql.interactions(), fake.interactions())
        assertEquals(sql.interactions(T0 + 1_000, T0 + 9_000), fake.interactions(T0 + 1_000, T0 + 9_000))
    }

    // Seeks, replays and the suggestion behind a play; Keep this mood's offers (version 8, KJB 4.2)

    @Test
    fun `an r8 file keeps every play as it was, and gains seeks, replays, the suggestion behind a play and the offers table empty`() = runBlocking {
        val store = store(version = 7)
        val play = LoggedPlay(salt, T0, 200_000, counted = true, start = fromPlaylist, zoneOffsetMinutes = 180, end = PlayEnded(PlayEnd.FINISHED, 210_000), clockMs = 190_000)
        // Written as KJB 4.1 writes it: its columns only.
        store.update(
            "INSERT INTO plays (path, started_at, media_id, heard_ms, counted, started_by, source, shuffled, zone_offset_min, song_key, ended_how, ended_at_ms, imported, clock_ms, " +
                "output, playlist_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            salt.path, T0, 12, 200_000, 1, "picked", "playlist", 0, 180, picked.songKey, "finished", 210_000, 0, 190_000, "bluetooth", fromPlaylist.playlistId,
        )

        store.upgrade(7, PlaysSchema.VERSION)

        assertEquals(PLAYS_310 + NEW_COLUMNS, store.columns("plays"))
        assertEquals(OFFER_COLUMNS, store.columns("mood_offers"))
        assertEquals(listOf(play), store.all())
        store.upgrade(7, PlaysSchema.VERSION)
        assertEquals(listOf(play), store.all())
    }

    @Test
    fun `a play keeps its seeks as last written, a replay once marked, and the suggestion behind it as first written`() = runBlocking {
        val store = store()
        val mood = picked.copy(by = StartedBy.SUGGESTED, suggested = Suggested.MOOD)
        store.put(LoggedPlay(salt, T0, 15_000, counted = false, start = mood, seeks = listOf(PlaySeek(10_000, 2_000, 11_000))), OpenState(210_000, 15_000, emptyList()))
        val closed = LoggedPlay(salt, T0, 200_000, counted = true, start = mood.copy(suggested = Suggested.AUTOPLAY), seeks = listOf(PlaySeek(10_000, 2_000, 11_000), PlaySeek(90_000, 120_000, 99_000)), replay = true)
        store.put(closed)
        // A restore of a backup that kept less takes nothing away.
        store.putAll(listOf(LoggedPlay(salt, T0, 200_000, counted = true, start = picked)))

        val read = store.all().single()
        assertEquals(Suggested.MOOD, read.start?.suggested)
        assertEquals(closed.seeks, read.seeks)
        assertTrue(read.replay)
        assertEquals(store.all(), store.since(T0))
    }

    @Test
    fun `seeks read leniently, a damaged one dropped`() {
        assertEquals(listOf(PlaySeek(10_000, 2_000, 11_000), PlaySeek(5, 9, 0)), seeksOf("10000>2000@11000,junk,5>9@0,-1>4@2, 7>@1"))
        assertEquals(emptyList<PlaySeek>(), seeksOf(null))
        assertEquals("10000>2000@11000,5>9@0", seeksText(listOf(PlaySeek(10_000, 2_000, 11_000), PlaySeek(5, 9, 0))))
    }

    @Test
    fun `an offer is kept once, its outcome added when it comes, read back between two times`() = runBlocking {
        val store = store()
        val offer = MoodOffer(session = T0, at = T0 + 5, song = salt.path, slot = 2, chance = 0.25, explore = false, reason = "kept")
        assertTrue(store.offer(offer))
        assertTrue(store.offer(offer.copy(chance = 0.9, outcome = "early_skip", outcomeAt = T0 + 9)))
        // An outcome written again without one keeps it.
        assertTrue(store.offer(offer))
        store.offer(offer.copy(at = T0 + 20, song = ember.path, explore = true, reason = "explore"))

        assertEquals(listOf(offer.copy(outcome = "early_skip", outcomeAt = T0 + 9), offer.copy(at = T0 + 20, song = ember.path, explore = true, reason = "explore")), store.offers())
        assertEquals(listOf(offer.copy(outcome = "early_skip", outcomeAt = T0 + 9)), store.offers(T0, T0 + 10))
    }

    // Which similarity each offer came from (version 9, KJB 4.2 sa1)

    @Test
    fun `an r9 file keeps every offer as it was, and gains the side each came from, empty`() = runBlocking {
        val store = store(version = 8)
        // Written as km1's KJB writes it: its columns only.
        store.update(
            "INSERT INTO mood_offers (session, at, path, slot, chance, explore, reason, outcome, outcome_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            T0, T0 + 5, salt.path, 2, 0.25, 0, "kept", "kept", T0 + 9,
        )

        store.upgrade(8, PlaysSchema.VERSION)

        assertEquals(OFFER_COLUMNS, store.columns("mood_offers"))
        assertEquals(listOf(MoodOffer(T0, T0 + 5, salt.path, 2, 0.25, false, "kept", "kept", T0 + 9)), store.offers())
        store.upgrade(8, PlaysSchema.VERSION)
        assertEquals(1, store.offers()!!.size)
    }

    @Test
    fun `an offer keeps the side it came from as first noted`() = runBlocking {
        val store = store()
        val offer = MoodOffer(session = T0, at = T0 + 5, song = salt.path, slot = 1, chance = 0.5, explore = false, reason = "started", sim = "sound")
        assertTrue(store.offer(offer))
        assertTrue(store.offer(offer.copy(sim = null, outcome = "kept", outcomeAt = T0 + 9)))
        assertEquals(listOf(offer.copy(outcome = "kept", outcomeAt = T0 + 9)), store.offers())
    }

    private companion object {
        const val MUSIC: String = "/storage/emulated/0/Music/KJB test"
        const val T0: Long = 1_800_000_000_000L

        val PLAYS_310: Set<String> = setOf("path", "started_at", "media_id", "heard_ms", "counted")
        val OPEN_PLAYS_310: Set<String> = setOf("path", "started_at", "duration_ms", "position_ms", "spans")
        val NEW_COLUMNS: Set<String> = setOf("started_by", "source", "shuffled", "zone_offset_min", "song_key", "ended_how", "ended_at_ms", "imported", "clock_ms", "output", "playlist_id", "seeks", "replay", "suggested", "written", "covered_ms")
        val OFFER_COLUMNS: Set<String> = setOf("session", "at", "path", "slot", "chance", "explore", "reason", "outcome", "outcome_at", "sim")
        val INTERACTION_COLUMNS: Set<String> = setOf("at", "kind", "zone_offset_min", "words", "target", "target_key")

        /** 3.1.0's PlaysSchema.PUT. */
        const val PUT_310: String = "INSERT INTO plays (path, started_at, media_id, heard_ms, counted) VALUES (?, ?, ?, ?, ?) " +
            "ON CONFLICT (path, started_at) DO UPDATE SET media_id = coalesce(excluded.media_id, media_id), " +
            "heard_ms = max(heard_ms, excluded.heard_ms), counted = max(counted, excluded.counted)"

        /** 3.1.0's PlaysSchema.TOTALS. */
        const val TOTALS_310: String = "SELECT path, " +
            "(SELECT media_id FROM plays AS latest WHERE latest.path = plays.path ORDER BY started_at DESC LIMIT 1), " +
            "COUNT(CASE WHEN counted != 0 THEN 1 END), MAX(CASE WHEN counted != 0 THEN started_at END), SUM(heard_ms) " +
            "FROM plays WHERE started_at >= CAST(? AS INTEGER) AND started_at < CAST(? AS INTEGER) GROUP BY path"
    }
}
