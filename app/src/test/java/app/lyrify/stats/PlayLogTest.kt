package app.lyrify.stats

import app.lyrify.data.StartedOver
import app.lyrify.library.SongRef
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The play log's rows as `plays.db` gives them back, whatever wrote them, and the store's rules. Made-up names only. */
class PlayLogTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val path = "/storage/emulated/0/Music/KJB test/Salt Lattice.mp3"

    @Test
    fun `a song's row reads as written`() {
        assertEquals(SongPlays(SongRef(path, 12), 3, T0, 540_000), songPlaysOf(path, 12, 3, T0, 540_000))
    }

    @Test
    fun `an old or damaged row reads leniently, and one without a song is dropped`() {
        // Missing values: no plays, never played, nothing heard, no id hint.
        assertEquals(SongPlays(SongRef(path), 0, null, 0), songPlaysOf(path, null, null, null, null))
        // Out of range: a negative count or time heard, a last play at 0 or before, a MediaStore id below 1.
        assertEquals(SongPlays(SongRef(path), 0, null, 0), songPlaysOf(path, 0, -2, -5, -1))
        assertEquals(SongPlays(SongRef(path), 2, null, 0), songPlaysOf(path, -3, 2, 0, null))
        // A last play without any play that counted is no last play.
        assertEquals(SongPlays(SongRef(path), 0, null, 9_000), songPlaysOf(path, null, 0, T0, 9_000))
        // A count past what an Int holds stays the largest.
        assertEquals(Int.MAX_VALUE, songPlaysOf(path, null, Long.MAX_VALUE, T0, 0)?.count)

        assertNull(songPlaysOf(null, 12, 3, T0, 540_000))
        assertNull(songPlaysOf("", 12, 3, T0, 540_000))
        assertNull(songPlaysOf("  ", 12, 3, T0, 540_000))
    }

    @Test
    fun `the store replaces a play of the same song and start, and totals a period's plays per song`() = runBlocking {
        val store = FakePlayLog()
        val other = "/storage/emulated/0/Music/KJB test/Ember Ledger.mp3"
        store.put(LoggedPlay(SongRef(path, 12), T0, 50_000, counted = true))
        store.put(LoggedPlay(SongRef(path, 12), T0, 180_000, counted = true))
        store.put(LoggedPlay(SongRef(path, 14), T0 + 1_000, 20_000, counted = false))
        store.put(LoggedPlay(SongRef(other), T0 + 2_000, 90_000, counted = true))

        assertEquals(
            setOf(SongPlays(SongRef(path, 14), 1, T0, 200_000), SongPlays(SongRef(other), 1, T0 + 2_000, 90_000)),
            store.totals().toSet(),
        )
        // From inclusive, until exclusive.
        assertEquals(listOf(SongPlays(SongRef(path, 14), 0, null, 20_000)), store.totals(T0 + 1_000, T0 + 2_000))
    }

    @Test
    fun `a play written again never loses its count or the time it heard`() = runBlocking {
        val store = FakePlayLog()
        store.put(LoggedPlay(SongRef(path, 12), T0, 120_000, counted = true))
        // The same song and start told again, from scratch: a player that started one play twice.
        store.put(LoggedPlay(SongRef(path), T0, 5_000, counted = false))

        assertEquals(listOf(LoggedPlay(SongRef(path, 12), T0, 120_000, counted = true)), store.plays)
    }

    @Test
    fun `a play still going is kept with where it stood, and a closed one is not`() = runBlocking {
        val store = FakePlayLog()
        val open = OpenState(200_000, 60_000, listOf(HeardSpan(0, 60_000)))
        store.put(LoggedPlay(SongRef(path), T0, 60_000, counted = false), open)
        assertEquals(listOf(StoredPlay(LoggedPlay(SongRef(path), T0, 60_000, counted = false), open)), store.openPlays())

        store.put(LoggedPlay(SongRef(path), T0, 70_000, counted = false))
        assertEquals(emptyList<StoredPlay>(), store.openPlays())
        assertEquals(listOf(LoggedPlay(SongRef(path), T0, 70_000, counted = false)), store.plays)
    }

    @Test
    fun `the parts heard are kept as text and read back leniently`() {
        val spans = listOf(HeardSpan(0, 5_000), HeardSpan(8_000, 12_000))
        assertEquals("0-5000,8000-12000", spansText(spans))
        assertEquals(spans, spansOf("0-5000,8000-12000"))
        // Damaged parts are dropped: not numbers, backwards, empty, negative.
        assertEquals(spans, spansOf("0-5000,junk,9-3,4-4,-4-7,,8000-12000, "))
        assertEquals(emptyList<HeardSpan>(), spansOf(null))
        assertEquals(emptyList<HeardSpan>(), spansOf(""))
    }

    @Test
    fun `a kept play reads leniently, and one without a song or a start is dropped`() {
        val open = OpenState(200_000, 60_000, listOf(HeardSpan(0, 60_000)))
        assertEquals(StoredPlay(LoggedPlay(SongRef(path, 12), T0, 60_000, counted = true), open), storedPlayOf(path, T0, 12, 60_000, 1, 200_000, 60_000, "0-60000"))
        assertEquals(
            StoredPlay(LoggedPlay(SongRef(path), T0, 0, counted = false), OpenState(0, 0, emptyList())),
            storedPlayOf(path, T0, -1, -5, null, null, -3, "junk", clockMs = null),
        )
        // Its real minutes when kept (none from before they were: 3.1.1's), none below 0.
        assertEquals(45_000L, storedPlayOf(path, T0, 12, 60_000, 1, 200_000, 60_000, "0-60000", clockMs = 45_000)?.play?.clockMs)
        assertEquals(0L, storedPlayOf(path, T0, 12, 60_000, 1, 200_000, 60_000, "0-60000", clockMs = -4)?.play?.clockMs)
        // How much of the song it covered, the same way.
        assertEquals(50_000L, storedPlayOf(path, T0, 12, 60_000, 1, 200_000, 60_000, "0-60000", coveredMs = 50_000)?.play?.coveredMs)
        assertEquals(0L, storedPlayOf(path, T0, 12, 60_000, 1, 200_000, 60_000, "0-60000", coveredMs = -4)?.play?.coveredMs)
        assertNull(storedPlayOf(" ", T0, 12, 60_000, 1, 200_000, 60_000, "0-60000"))
        assertNull(storedPlayOf(path, null, 12, 60_000, 1, 200_000, 60_000, "0-60000"))
        assertNull(storedPlayOf(path, 0, 12, 60_000, 1, 200_000, 60_000, "0-60000"))
    }

    // plays.db's versions (the SQL itself runs in PlaysDbDeviceTest)

    @Test
    fun `a new file runs every step, and an upgrade only the steps after its version`() {
        val steps = PlaysSchema.STEPS
        assertEquals(steps.size, PlaysSchema.VERSION)
        assertEquals(steps.flatten(), PlaysSchema.upgrade(0, PlaysSchema.VERSION))
        (0..PlaysSchema.VERSION).forEach { version -> assertEquals("from $version", steps.drop(version).flatten(), PlaysSchema.upgrade(version, PlaysSchema.VERSION)) }
        // A newer KJB's file is kept as it is.
        assertEquals(emptyList<String>(), PlaysSchema.upgrade(PlaysSchema.VERSION + 1, PlaysSchema.VERSION))
    }

    @Test
    fun `every step only adds, and runs safely again after a downgrade`() {
        PlaysSchema.STEPS.flatten().forEach { sql ->
            val words = sql.uppercase()
            // Nothing goes but step 14's trigger, which the statement after it makes again.
            assertFalse(sql, ("DROP " in words && words != "DROP TRIGGER IF EXISTS PLAYS_WRITTEN_CHANGED") || "DELETE " in words)
            if (words.startsWith("CREATE ")) assertTrue(sql, "IF NOT EXISTS" in words)
            // A column added is left out where the table has it ([PlaysSchema.upgrade] with what it has): the plays', and
            // since version 9 the offers' (the similarity each came from, KJB 4.2 sa1), and since version 11 a Camp's host,
            // others and time in it (KJB 4.5), and since version 13 whether a friend's card was played.
            if (words.startsWith("ALTER ")) {
                assertTrue(sql, words.startsWith("ALTER TABLE PLAYS ADD COLUMN ") || words.startsWith("ALTER TABLE MOOD_OFFERS ADD COLUMN ") || words in CAMP_COLUMNS || words == "ALTER TABLE HUDDLE_CARDS ADD COLUMN PLAYED INTEGER NOT NULL DEFAULT 1")
            }
            // The only change to rows there are: an import's plays marked, which a new import does too.
            if (words.startsWith("UPDATE ")) assertEquals("UPDATE PLAYS SET IMPORTED = 1 WHERE HEARD_MS = 0 AND COUNTED != 0", words)
        }
    }

    @Test
    fun `an upgrade leaves out the columns a table has already, and adds those it lacks`() {
        val added = PlaysSchema.upgrade(2, PlaysSchema.VERSION).filter { it.startsWith("ALTER ") }
        // Steps 3, 4, 7 and 8 (seeks, replay, suggested: KJB 4.2) add 14 columns to the plays, step 9 one to the offers, step
        // 11 three to the Camps, step 13 one to the cards, steps 14 and 15 one each to the plays.
        assertEquals(21, added.size)
        // A file a newer KJB left, then 3.1.0 kept: every column there, so no column is added twice.
        val all = setOf("path", "started_at", "started_by", "source", "shuffled", "zone_offset_min", "song_key", "ended_how", "ended_at_ms", "imported", "clock_ms", "output", "playlist_id", "seeks", "replay", "suggested", "written", "covered_ms")
        assertEquals(
            PlaysSchema.upgrade(2, PlaysSchema.VERSION) - added.toSet(),
            PlaysSchema.upgrade(2, PlaysSchema.VERSION) {
                when (it) {
                    "plays" -> all
                    "mood_offers" -> setOf("sim")
                    "camp_visits" -> setOf("host", "others", "in_ms")
                    "huddle_cards" -> setOf("played")
                    else -> emptySet()
                }
            },
        )
        // One column there: only the others are added.
        assertEquals(PlaysSchema.upgrade(2, PlaysSchema.VERSION).filterNot { it.contains(" song_key ") }, PlaysSchema.upgrade(2, PlaysSchema.VERSION) { if (it == "plays") setOf("song_key") else emptySet() })
        // A new file: every step, every statement.
        assertEquals(PlaysSchema.upgrade(0, PlaysSchema.VERSION), PlaysSchema.upgrade(0, PlaysSchema.VERSION) { emptySet() })
    }

    @Test
    fun `step 4 adds the real minutes, an empty column on the plays from before, and nothing else`() {
        assertEquals(listOf("ALTER TABLE plays ADD COLUMN clock_ms INTEGER"), PlaysSchema.STEPS.getOrNull(3))
        // 3.1.1's file (version 3) gets only that; a file that has it already (a newer KJB's, kept by 3.1.1) nothing.
        assertEquals(listOf("ALTER TABLE plays ADD COLUMN clock_ms INTEGER"), PlaysSchema.upgrade(3, 4))
        assertEquals(emptyList<String>(), PlaysSchema.upgrade(3, 4) { if (it == "plays") setOf("clock_ms") else emptySet() })
    }

    @Test
    fun `step 7 adds where each play was heard and its playlist, empty columns on the plays from before, and nothing else`() {
        val step = listOf("ALTER TABLE plays ADD COLUMN output TEXT", "ALTER TABLE plays ADD COLUMN playlist_id TEXT")
        assertEquals(step, PlaysSchema.STEPS.getOrNull(6))
        // test-v4-r7's file (version 6) gets only that; a file that has them already (a newer KJB's, kept by r7) nothing.
        assertEquals(step, PlaysSchema.upgrade(6, 7))
        assertEquals(emptyList<String>(), PlaysSchema.upgrade(6, 7) { if (it == "plays") setOf("output", "playlist_id") else emptySet() })
    }

    @Test
    fun `step 11 makes the Camp recaps' tables and adds a Camp's host and others, rewriting no row, and runs safely again`() {
        val step = PlaysSchema.STEPS.getOrNull(10).orEmpty()
        step.forEach { sql ->
            val words = sql.uppercase()
            assertTrue(sql, words.startsWith("CREATE TABLE IF NOT EXISTS ") || words.startsWith("CREATE INDEX IF NOT EXISTS ") || words in CAMP_COLUMNS)
        }
        val db = JdbcPlayLog(version = 10)
        try {
            db.update("INSERT INTO plays (path, started_at, heard_ms, counted) VALUES (?, 1, 60000, 1)", path)
            db.update("INSERT INTO camp_visits (camp_id, started_at, hosted, ended_at, last_seen, together_ms) VALUES ('c-1', 5, 1, 9, 9, 4)")
            db.update("INSERT INTO camp_friends (camp_id, friend, together_ms) VALUES ('c-1', 'f-Wren', 4)")
            db.update("INSERT INTO camp_reactions (id, camp_id, at, emoji, sent, friend, hash) VALUES ('r1', 'c-1', 6, '🔥', 1, NULL, 'h')")
            db.update("INSERT INTO camp_songs (camp_id, at, hash, title, artist, album, duration_ms) VALUES ('c-1', 6, 'h', 'Orbit Song', 'Auk', NULL, 200000)")
            val rows = { tables(db).associateWith { table -> db.query("SELECT * FROM $table") { all -> buildList { while (all.next()) add((1..all.metaData.columnCount).map(all::getObject)) } } } }
            val before = rows()

            db.upgrade(10, 11)
            db.upgrade(10, 11)

            val after = rows()
            assertEquals(before.keys + setOf("camp_moments", "camp_recaps"), after.keys)
            // Every row is still there, a Camp's with no host or others yet.
            before.forEach { (table, kept) -> assertEquals(table, kept.map { if (table == "camp_visits") it + listOf(null, null) else it }, after[table]) }
            assertEquals(setOf("camp_id", "at", "kind", "friend", "code", "note", "hash"), db.columns("camp_moments"))
            assertEquals(setOf("camp_id", "started_at", "ended_at", "hosted", "recap"), db.columns("camp_recaps"))
            val indexes = db.query("SELECT name FROM sqlite_master WHERE type = 'index'") { names -> buildSet { while (names.next()) add(names.getString(1)) } }
            assertTrue(indexes.toString(), indexes.containsAll(setOf("camp_moments_by_camp", "camp_recaps_by_start")))
        } finally {
            db.close()
        }
    }

    @Test
    fun `step 12 adds a Camp's time in it, so a file an earlier 4_5 build left at version 11 gains it, and every way ends at one schema`() {
        assertEquals(listOf("ALTER TABLE camp_visits ADD COLUMN in_ms INTEGER"), PlaysSchema.STEPS.getOrNull(11))
        val fresh = JdbcPlayLog()
        val from10 = JdbcPlayLog(version = 10)
        val from11 = JdbcPlayLog(version = 11)
        try {
            // Step 11 as the 4.5 builds from 180c2a42 to 4e708a14 ran it.
            assertFalse("in_ms" in from11.columns("camp_visits"))
            from10.upgrade(10, PlaysSchema.VERSION)
            from11.upgrade(11, PlaysSchema.VERSION)
            from11.upgrade(11, PlaysSchema.VERSION)
            assertTrue("in_ms" in fresh.columns("camp_visits"))
            assertEquals(schema(fresh), schema(from10))
            assertEquals(schema(fresh), schema(from11))
        } finally {
            listOf(fresh, from10, from11).forEach(JdbcPlayLog::close)
        }
    }

    @Test
    fun `step 13 adds whether a friend's card was played, the cards from before reading played, and every way ends at one schema`() {
        assertEquals(listOf("ALTER TABLE huddle_cards ADD COLUMN played INTEGER NOT NULL DEFAULT 1"), PlaysSchema.STEPS.getOrNull(12))
        val fresh = JdbcPlayLog()
        val from12 = JdbcPlayLog(version = 12)
        try {
            assertFalse("played" in from12.columns("huddle_cards"))
            from12.upgrade(12, PlaysSchema.VERSION)
            from12.upgrade(12, PlaysSchema.VERSION)
            assertTrue("played" in fresh.columns("huddle_cards"))
            assertEquals(schema(fresh), schema(from12))
        } finally {
            listOf(fresh, from12).forEach(JdbcPlayLog::close)
        }
    }

    @Test
    fun `step 14 numbers each play with the log's write that last changed it, never a number used before, and every way ends at one schema`() = runBlocking {
        val fresh = JdbcPlayLog()
        val from13 = JdbcPlayLog(version = 13)
        try {
            from13.update("INSERT INTO plays (path, started_at, heard_ms, counted) VALUES (?, ?, ?, ?)", path, T0, 60_000, 1)
            from13.upgrade(13, PlaysSchema.VERSION)
            assertEquals("a play from before is written before any write", 0L, from13.writes())
            assertEquals(emptyList<LoggedPlay>(), from13.written(0, 0))
            from13.update("UPDATE plays SET heard_ms = ? WHERE path = ? AND started_at = ?", 90_000, path, T0)
            assertEquals(1L, from13.writes())
            // The step again, as after a downgrade: the count goes on from where it was.
            from13.upgrade(13, PlaysSchema.VERSION)
            assertEquals(1L, from13.writes())
            assertEquals(schema(fresh), schema(from13))
            assertEquals(setOf("plays_written_new", "plays_written_changed"), schema(fresh)["triggers"])

            val salt = LoggedPlay(SongRef(path), T0, 60_000, counted = false)
            val kettle = LoggedPlay(SongRef("/storage/emulated/0/Music/KJB test/Kettle.mp3"), T0 + 1, 60_000, counted = true)
            fresh.put(salt, OpenState(200_000, 60_000, emptyList()))
            fresh.put(kettle)
            assertEquals(2L, fresh.writes())
            assertTrue(fresh.removeAll(listOf(kettle)))
            // Changed in place (counted, then ended as the app starts again): written again, after the one taken out.
            fresh.put(salt.copy(heardMs = 120_000, counted = true, end = PlayEnded(PlayEnd.STOPPED, 120_000)))
            assertEquals(3L, fresh.writes())
            assertEquals(listOf(T0), fresh.written(2, 0)!!.map { it.startedAt })
            assertEquals("and from a start on", emptyList<LoggedPlay>(), fresh.written(2, T0 + 1))
            assertTrue(fresh.putAll(listOf(kettle, salt)))
            assertEquals("a restore numbers each play", 5L, fresh.writes())
            assertEquals(listOf(T0, T0 + 1), fresh.written(3, 0)!!.map { it.startedAt })
        } finally {
            listOf(fresh, from13).forEach(JdbcPlayLog::close)
        }
    }

    @Test
    fun `plays an older KJB writes to the file, naming no write, are numbered too, each change again`() = runBlocking {
        JdbcPlayLog().use { log ->
            log.update("INSERT INTO plays (path, started_at, heard_ms, counted) VALUES (?, ?, ?, ?)", path, T0, 20_000, 0)
            assertEquals(1L, log.writes())
            log.update("UPDATE plays SET heard_ms = ?, counted = ? WHERE path = ? AND started_at = ?", 90_000, 1, path, T0)
            assertEquals(2L, log.writes())
            log.update("UPDATE plays SET heard_ms = ?, counted = ? WHERE path = ? AND started_at = ?", 120_000, 1, path, T0)
            assertEquals(3L, log.writes())
            assertEquals(listOf(120_000L), log.written(2, 0)!!.map { it.heardMs })
        }
    }

    @Test
    fun `step 15 adds how much of the song each play covered, none on the plays from before, numbers its change too, and every way ends at one schema`() = runBlocking {
        val fresh = JdbcPlayLog()
        val from14 = JdbcPlayLog(version = 14)
        try {
            from14.update("INSERT INTO plays (path, started_at, heard_ms, counted, clock_ms) VALUES (?, ?, ?, ?, ?)", path, T0, 60_000, 1, 58_000)
            from14.upgrade(14, PlaysSchema.VERSION)
            assertEquals(listOf(LoggedPlay(SongRef(path), T0, 60_000, counted = true, clockMs = 58_000)), from14.all())
            assertEquals("the step itself writes no play", 1L, from14.writes())
            from14.update("UPDATE plays SET covered_ms = ? WHERE path = ? AND started_at = ?", 40_000, path, T0)
            assertEquals(2L, from14.writes())
            assertEquals(listOf(40_000L), from14.written(1, 0)!!.map { it.coveredMs })
            // The step again, as after a downgrade.
            from14.upgrade(14, PlaysSchema.VERSION)
            assertEquals(2L, from14.writes())
            assertEquals(listOf(40_000L), from14.all().map { it.coveredMs })
            from14.update("UPDATE plays SET covered_ms = ?, heard_ms = ? WHERE path = ? AND started_at = ?", 50_000, 70_000, path, T0)
            assertEquals("one change, one write", 3L, from14.writes())
            assertEquals(schema(fresh), schema(from14))

            fresh.put(LoggedPlay(SongRef(path), T0, 60_000, counted = false))
            fresh.update("UPDATE plays SET covered_ms = ? WHERE path = ? AND started_at = ?", 40_000, path, T0)
            assertEquals(2L, fresh.writes())
        } finally {
            listOf(fresh, from14).forEach(JdbcPlayLog::close)
        }
    }

    @Test
    fun `step 16 keeps every row of a 4_6_0 and a 4_7_0 file and of one at 15, once more after a downgrade too, and every way ends at one schema`() {
        assertEquals(16, PlaysSchema.VERSION)
        assertEquals("one at 15 gets step 16 alone", PlaysSchema.STEPS[15], PlaysSchema.upgrade(15, 16))
        for (version in listOf(12, 14, 15)) JdbcPlayLog(version = version).use { old ->
            val columns = (tables(old) - "sqlite_sequence").associateWith { old.columns(it).toList() }
            assertEquals("at $version: what a play covered, what was offered", (version == 15) to false, ("covered_ms" in columns.getValue("plays")) to ("offers" in columns))
            fun rows() = columns.mapValues { (table, names) -> old.query("SELECT ${names.joinToString()} FROM $table") { rows -> buildList { while (rows.next()) add(names.indices.map { rows.getString(it + 1) }) } } }
            (columns - "play_writes").forEach { (table, names) -> old.update("INSERT INTO $table (${names.joinToString()}) VALUES (${names.joinToString { "1" }})") }
            // It has its one row from the start.
            if ("play_writes" in columns) old.update("UPDATE play_writes SET n = 7")
            val before = rows()
            assertEquals("a row in each", columns.mapValues { 1 }, before.mapValues { it.value.size })
            repeat(2) {
                old.upgrade(version, PlaysSchema.VERSION)
                assertEquals("from $version", before, rows())
            }
            assertEquals(JdbcPlayLog().use(::schema), schema(old))
        }
    }

    private fun schema(db: JdbcPlayLog): Map<String, Set<String>> =
        tables(db).associateWith(db::columns) + listOf("index", "trigger").associate { type ->
            "${type}s" to db.query("SELECT name FROM sqlite_master WHERE type = '$type'") { names -> buildSet { while (names.next()) add(names.getString(1)) } }
        }

    private fun tables(db: JdbcPlayLog): Set<String> = db.query("SELECT name FROM sqlite_master WHERE type = 'table'") { names -> buildSet { while (names.next()) add(names.getString(1)) } }

    // An unreadable plays.db (the open that finds it runs in PlaysDbDeviceTest)

    @Test
    fun `an unreadable file is moved aside with its journal files, never deleted, and nothing else moves`() {
        val dir = folder.root
        val file = File(dir, PlaysSchema.NAME).apply { writeBytes(JUNK) }
        File(dir, "plays.db-wal").writeBytes(byteArrayOf(1, 2))
        File(dir, "plays.db-shm").writeBytes(byteArrayOf(3))
        File(dir, "other.db").writeBytes(byteArrayOf(4))

        assertEquals(File(dir, "plays-unreadable-$NOW.db"), keepAside(file, NOW, StartedOver(folder.newFolder("files"), PlaysSchema.NAME)))
        assertEquals(listOf("files", "other.db", "plays-unreadable-$NOW.db", "plays-unreadable-$NOW.db-shm", "plays-unreadable-$NOW.db-wal"), dir.list()?.sorted())
        assertArrayEquals(JUNK, File(dir, "plays-unreadable-$NOW.db").readBytes())
        assertArrayEquals(byteArrayOf(1, 2), File(dir, "plays-unreadable-$NOW.db-wal").readBytes())
    }

    @Test
    fun `a file kept aside before is never overwritten, even at the same millisecond`() {
        val dir = folder.root
        File(dir, "plays-unreadable-$NOW.db").writeBytes(byteArrayOf(9))
        File(dir, "plays-unreadable-${NOW + 1}.db-wal").writeBytes(byteArrayOf(8))
        val file = File(dir, PlaysSchema.NAME).apply { writeBytes(JUNK) }

        assertEquals(File(dir, "plays-unreadable-${NOW + 2}.db"), keepAside(file, NOW, StartedOver(folder.newFolder("files"), PlaysSchema.NAME)))
        assertArrayEquals(byteArrayOf(9), File(dir, "plays-unreadable-$NOW.db").readBytes())
        assertArrayEquals(byteArrayOf(8), File(dir, "plays-unreadable-${NOW + 1}.db-wal").readBytes())
        assertArrayEquals(JUNK, File(dir, "plays-unreadable-${NOW + 2}.db").readBytes())
        assertFalse(file.exists())
    }

    @Test
    fun `with no file there, nothing is kept aside`() {
        val note = StartedOver(folder.root, PlaysSchema.NAME)
        assertNull(keepAside(File(folder.root, PlaysSchema.NAME), NOW, note))
        assertEquals(emptyList<String>(), folder.root.list()?.toList())
        assertFalse(note.pending)
    }

    @Test
    fun `a file kept aside leaves the log's started-over note, so backups keep the ones that still hold its plays`() {
        val dir = folder.newFolder("databases")
        val file = File(dir, "book-plays.db").apply { writeBytes(JUNK) }
        val note = StartedOver(folder.newFolder("files"), "book-plays.db")

        assertEquals(File(dir, "plays-unreadable-$NOW.db"), keepAside(file, NOW, note))
        assertTrue(note.pending)
    }

    @Test
    fun `a note that cannot be made keeps nothing aside, and the file stays as it is`() {
        val file = File(folder.root, PlaysSchema.NAME).apply { writeBytes(JUNK) }
        val noFolder = File(folder.root, "not-a-folder").apply { writeText("") }

        assertNull(keepAside(file, NOW, StartedOver(noFolder, PlaysSchema.NAME)))
        assertArrayEquals(JUNK, file.readBytes())
    }

    private companion object {
        const val T0: Long = 1_800_000_000_000L
        const val NOW: Long = 1_762_800_000_000L
        val JUNK = ByteArray(8_192) { (it * 31 + 7).toByte() }

        /** Step 11's columns (KJB 4.5): a Camp's host and how many in it were no friend. */
        val CAMP_COLUMNS = setOf("ALTER TABLE CAMP_VISITS ADD COLUMN HOST TEXT", "ALTER TABLE CAMP_VISITS ADD COLUMN OTHERS INTEGER", "ALTER TABLE CAMP_VISITS ADD COLUMN IN_MS INTEGER")
    }
}
