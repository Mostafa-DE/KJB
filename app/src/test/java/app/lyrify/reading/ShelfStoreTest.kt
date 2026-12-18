package app.lyrify.reading

import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import androidx.test.core.app.ApplicationProvider
import app.lyrify.SecureRandom
import app.lyrify.backup.BackupBundle
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** `shelf.db` (reader-design-r12a.md 2.5, 13.1, 13.6): what a store writes reads back unchanged, a newer KJB's fields included. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShelfStoreTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val opened = mutableListOf<ShelfDb>()
    private val clock = ShelfClock(PHONE, T0, { T0 })

    @After
    fun close() = opened.forEach(ShelfDb::close)

    @Test
    fun `schema 1 has every table of 2_5, nullable places, and format and extra on the synced rows only`() {
        val db = memory()
        val tables = db.readableDatabase.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { rows -> buildSet { while (rows.moveToNext()) add(rows.getString(0)) } }
        val columns = tables.filter { it != "android_metadata" }.associateWith { table ->
            db.readableDatabase.rawQuery("PRAGMA table_info($table)", null).use { rows -> buildMap { while (rows.moveToNext()) put(rows.getString(1), rows.getInt(3) == 1) } }
        }
        assertEquals(
            setOf("records", "parts", "text_hashes", "places", "devices", "key_aliases", "annotations", "ink", "sessions", "tombstones", "prints", "picks", "pairs", "opaque", "cover_files", "anchors_here", "meta"),
            columns.keys,
        )
        assertEquals(listOf("record_id", "device", "place", "saved_at", "file_here", "reported_at", "stamp"), columns.getValue("places").keys.toList().take(7))
        assertEquals(false to false, columns.getValue("places").let { it.getValue("place") to it.getValue("saved_at") })
        assertTrue(columns.getValue("parts").containsKey("stamps"))
        assertTrue(columns.getValue("sessions").containsKey("stamp"))
        assertEquals(listOf("part_key", "layer", "hash", "letters"), columns.getValue("text_hashes").keys.toList())
        assertEquals(listOf("cover_sha", "file_sha", "at"), columns.getValue("cover_files").keys.toList())
        val unsynced = setOf("prints", "picks", "cover_files", "anchors_here", "text_hashes", "opaque", "meta")
        columns.forEach { (table, names) -> assertEquals(table, table !in unsynced, names.containsKey("format") && names.containsKey("extra")) }
        assertEquals(1, db.readableDatabase.version)
    }

    @Test
    fun `the device id is born with its devices row, once`() {
        val store = ShelfStore(memory())
        val id = store.device(SecureRandom(), "Wren's phone", "PHONE", T0)

        assertNotNull(id)
        assertEquals(id, store.device(SecureRandom(), "Wren's other name", "TABLET", T0 + 1))
        assertEquals(ShelfDevice(id!!, "Wren's phone", "PHONE", Stamp(T0, id)), store.load()?.devices?.get(id))
    }

    @Test
    fun `a corrupt shelf_db is kept aside, never deleted, and the new file has a new device id and devices row`() {
        val first = file()
        val old = ShelfStore(first).device(SecureRandom(), "Wren's phone", "PHONE", T0)!!
        first.close()
        val path = File(context.filesDir, "shelf/shelf.db")
        listOf("-wal", "-shm", "-journal").forEach { File(path.path + it).delete() }
        path.writeBytes(JUNK)

        val store = ShelfStore(file())
        val new = store.device(SecureRandom(), "Wren's phone", "PHONE", T0 + 1)

        assertNotNull(new)
        assertNotEquals(old, new)
        assertEquals(setOf(new), store.load()?.devices?.keys)
        val aside = path.parentFile!!.listFiles()!!.single { it.name.startsWith("shelf-unreadable-") && it.name.endsWith(".db") }
        assertArrayEquals(JUNK, aside.readBytes())
    }

    @Test
    fun `a newer KJB's file is never written, and its version stays`() {
        val first = file()
        val store = ShelfStore(first)
        assertTrue(store.save(Shelf(records = mapOf(BOOK to record(BOOK, "title" to "Salt Lattice"))), clock))
        first.writableDatabase.version = 2
        first.close()

        val older = ShelfStore(file())
        assertFalse(older.save(Shelf(records = mapOf(BOOK to record(BOOK, "title" to "Changed"))), clock))
        assertNull(older.update(clock) { it })
        assertNull(older.clock(PHONE) { T0 })
        assertNull(older.load())
        assertFalse(older.putCover("c0", "f0", T0))

        SQLiteDatabase.openDatabase(File(context.filesDir, "shelf/shelf.db").path, null, SQLiteDatabase.OPEN_READONLY).use { raw ->
            assertEquals(2, raw.version)
            assertEquals("Salt Lattice", raw.rawQuery("SELECT title FROM records", null).use { it.moveToFirst(); it.getString(0) })
        }
    }

    @Test
    fun `1,000 audiobooks with their parts, places, highlights, sessions and hashes read back as written`() {
        val shelf = (1..1000).fold(Shelf()) { shelf, n ->
            val id = ShelfId("%032x".format(n))
            shelf.copy(
                records = shelf.records + (id to record(id, "kind" to "AUDIOBOOK", "title" to "Book $n", "addedAt" to T0 + n, "removed" to (n % 7 == 0))),
                parts = shelf.parts + (0 until 20).associate { i -> (id to "audio:$n-$i") to part(id, "audio:$n-$i", i, 600_000L + n) },
                places = shelf.places + listOf(PHONE, TABLET).associate { device -> (id to device) to DevicePlace(id, device, Place.Audio("audio:$n-3", 1_000L * n, 3), Stamp(T0 + n, device), device == PHONE, T0, Stamp(T0 + n, device)) },
                annotations = shelf.annotations + (0 until 5).associate { i ->
                    val note = ShelfId("%016x%016x".format(n, i))
                    note to Annotation(note, id, JsonObject(mapOf("kind" to JsonPrimitive("HIGHLIGHT"), "colour" to JsonPrimitive("yellow"), "createdAt" to JsonPrimitive(T0))), mapOf("colour" to Stamp(T0, PHONE)))
                },
                sessions = shelf.sessions + (0 until 10).associate { i ->
                    val run = ShelfId("%016x%016x".format(i, n))
                    run to ReadSession(run, id, PHONE, T0 + i, T0 + i + 60_000, 60_000, 0, 60_000, Stamp(T0 + i + 60_000, PHONE))
                },
                textHashes = shelf.textHashes + TextHash("audio:$n-0", "tags", "h$n", 1_200),
            )
        }

        assertEquals(shelf, roundTrip(shelf))
    }

    @Test
    fun `one place moved at 1,000 audiobooks with their parts is one read-modify-write in under two seconds`() {
        val store = ShelfStore(memory())
        val ids = (1..1000).map { ShelfId("%032x".format(it)) }
        assertTrue(store.save(Shelf(records = ids.associateWith { record(it, "kind" to "AUDIOBOOK") }, parts = ids.flatMap { id -> (0 until 20).map { (id to "audio:$id-$it") to part(id, "audio:$id-$it", it, 600_000) } }.toMap()), clock))

        val started = System.nanoTime()
        val moved = store.update(clock) { it.moved(listOf(ids[500]), ids[500], Place.Audio("audio:${ids[500]}-3", 42_000), clock) }
        val ms = (System.nanoTime() - started) / 1_000_000

        assertEquals(Place.Audio("audio:${ids[500]}-3", 42_000), moved?.groupPlace(listOf(ids[500]))?.place)
        assertTrue("$ms ms", ms < 2_000)
    }

    @Test
    fun `a stored cover's row keeps the local ms it was written at`() {
        val store = ShelfStore(memory())
        assertTrue(store.putCover("c1", "f1", T0))
        assertEquals("f1" to T0, store.coverFile("c1"))
        assertTrue(store.putCover("c1", "f2", T0 + DAY_MS))
        assertEquals("f2" to T0 + DAY_MS, store.coverFile("c1"))
        assertNull(store.coverFile("c2"))
    }

    @Test
    fun `a page takes a new stroke while its live ink stays within 2 MB, an erased stroke frees its room, and a merge past it still saves`() {
        val half = "x".repeat(1024 * 1024)
        val full = Shelf(ink = listOf(stroke(1, half), stroke(2, half)).associateBy { it.id })
        assertFalse(full.inkFits(stroke(3, "y")))
        assertTrue(full.inkFits(stroke(4, "y", page = 2)))
        val erased = stroke(1, half).copy(deleted = true, deletedStamp = Stamp(T0 + 1_000, PHONE))
        assertTrue(full.copy(ink = full.ink + (erased.id to erased)).inkFits(stroke(3, "y")))

        val store = ShelfStore(memory())
        assertTrue(store.save(full.mergedWith(Shelf(ink = listOf(stroke(5, "z")).associateBy { it.id })), clock))
        assertEquals(setOf(1, 2, 5), store.load()?.ink?.keys?.map { it.hex.takeLast(1).toInt() }?.toSet())
    }

    @Test
    fun `a saved part keeps the paths and sketch written under it, and a saved session its pages`() {
        val db = memory()
        val store = ShelfStore(db)
        val part = part(BOOK, "audio:1", 0, 600_000)
        val run = ReadSession(ShelfId("30".repeat(16)), BOOK, PHONE, T0, T0, 0, stamp = Stamp(T0, PHONE))
        assertTrue(store.save(Shelf(parts = mapOf((BOOK to "audio:1") to part), sessions = mapOf(run.id to run)), clock))
        db.writableDatabase.execSQL("UPDATE parts SET paths = '[\"/b/part 1.m4a\"]', sketch = 's1'")
        db.writableDatabase.execSQL("UPDATE sessions SET pages = '[3,4]'")

        val titled = part.edited("title", JsonPrimitive("Part one"), Stamp(T0 + 1_000, PHONE))
        assertTrue(store.save(Shelf(parts = mapOf((BOOK to "audio:1") to titled), sessions = mapOf(run.id to run.copy(end = T0 + 60_000, stamp = Stamp(T0 + 60_000, PHONE)))), clock))

        assertEquals(listOf("[\"/b/part 1.m4a\"]", "s1", "[3,4]"), db.readableDatabase.rawQuery("SELECT paths, sketch, sessions.pages FROM parts, sessions", null).use { it.moveToFirst(); (0..2).map(it::getString) })
        assertEquals("Part one" to T0 + 60_000, store.load()!!.let { it.parts.getValue(BOOK to "audio:1").title to it.sessions.getValue(run.id).end })
    }

    @Test
    fun `a reading run's pages are kept, and a later save of the run with none keeps them`() {
        val store = ShelfStore(memory())
        val run = ShelfId("31".repeat(16))
        assertTrue(store.update(clock) { it.ran(run, BOOK, T0, T0 + 60_000, 60_000, null, null, clock, listOf(2, 3, 5)) } != null)
        assertEquals(listOf(2, 3, 5), store.load()!!.sessions.getValue(run).pages)
        assertTrue(store.update(clock) { it.ran(run, BOOK, T0, T0 + 90_000, 90_000, null, null, clock) } != null)
        assertEquals(listOf(2, 3, 5) to T0 + 90_000, store.load()!!.sessions.getValue(run).let { it.pages to it.end })
    }

    @Test
    fun `this device's re-anchor results say which highlights were not found, by layer`() {
        val store = ShelfStore(memory())
        val found = ShelfId("41".repeat(16))
        val lost = ShelfId("42".repeat(16))
        assertTrue(store.anchorsHere(mapOf(found to PageWords(2, 4, 2, 6), lost to null), "text:a"))
        assertEquals(setOf(lost), store.unplaced("text:a"))
        assertEquals(emptySet<ShelfId>(), store.unplaced("text:b"))
        assertTrue(store.anchorsHere(mapOf(lost to PageWords(3, 0, 3, 1)), "text:a"))
        assertEquals(emptySet<ShelfId>(), store.unplaced("text:a"))
    }

    @Test
    fun `a part keeps its last 20 known paths, newest first, through a save of the part`() {
        val store = ShelfStore(memory())
        val part = part(BOOK, "audio:1", 0, 600_000)
        assertTrue(store.save(Shelf(parts = mapOf((BOOK to "audio:1") to part)), clock))
        (1..22).forEach { assertTrue(store.notePaths(mapOf("/b/$it/part 1.m4a" to (BOOK to "audio:1")))) }
        assertTrue(store.notePaths(mapOf("/b/5/part 1.m4a" to (BOOK to "audio:1"))))
        val expected = listOf("/b/5/part 1.m4a") + (22 downTo 3).filter { it != 5 }.map { "/b/$it/part 1.m4a" }
        assertEquals(mapOf((BOOK to "audio:1") to expected), store.paths())

        assertTrue(store.save(Shelf(parts = mapOf((BOOK to "audio:1") to part.edited("title", JsonPrimitive("Part one"), Stamp(T0 + 1_000, PHONE)))), clock))
        assertEquals(expected, store.paths()?.get(BOOK to "audio:1"))
    }

    @Test
    fun `Wren's picks read back by book path and record, a later answer replacing an earlier one`() {
        val store = ShelfStore(memory())
        assertTrue(store.pick(mapOf(("/Music/Salt Lattice" to BOOK) to true, ("/Download/Salt Lattice" to BOOK) to false)))
        assertTrue(store.pick(mapOf(("/Download/Salt Lattice" to BOOK) to true)))
        assertEquals(mapOf(("/Music/Salt Lattice" to BOOK) to true, ("/Download/Salt Lattice" to BOOK) to true), store.picks())
    }

    @Test
    fun `a file's key holds while its size and change time do, and the mirror's first run is written once`() {
        val store = ShelfStore(memory())
        assertTrue(store.putKey("/b/part 1.m4a", 100, 5, "audio:1", T0))
        assertEquals(mapOf("/b/part 1.m4a" to "audio:1"), store.keys(mapOf("/b/part 1.m4a" to (100L to 5L), "/b/part 2.m4a" to (100L to 5L))))
        assertEquals(emptyMap<String, String>(), store.keys(mapOf("/b/part 1.m4a" to (100L to 6L))))
        assertEquals(emptyMap<String, String>(), store.keys(mapOf("/b/part 1.m4a" to (101L to 5L))))
        assertEquals(T0, store.since(T0))
        assertEquals(T0, store.since(T0 + 1_000))
    }

    @Test
    fun `two writers interleaved on one file keep the newer place, and hlc never goes back`() {
        val store = ShelfStore(memory())
        val player = ShelfClock(PHONE, T0 + 5_000, { T0 })
        val stale = DevicePlace(BOOK, PHONE, Place.Audio("audio:1", 1_000), Stamp(T0, PHONE), true, T0 - 8 * DAY_MS, Stamp(T0, PHONE))
        assertTrue(store.save(Shelf(records = mapOf(BOOK to record(BOOK, "title" to "Salt Lattice"))).added(stale), clock))

        val started = CountDownLatch(1)
        var turned: Thread? = null
        val read = store.update(clock) { shelf ->
            turned = thread {
                started.countDown()
                store.update(player) { it.moved(listOf(BOOK), BOOK, Place.Audio("audio:2", 9_000), player) }
            }
            started.await()
            Thread.sleep(300)
            shelf.reported(listOf(BOOK), BOOK, clock)
        }
        turned!!.join(10_000)

        assertEquals(true, read?.places?.getValue(BOOK to PHONE)?.fileHere)
        assertEquals(Place.Audio("audio:2", 9_000), store.load()!!.places.getValue(BOOK to PHONE).place)
        assertTrue(store.save(Shelf(), ShelfClock(PHONE, T0, { T0 })))
        assertTrue(store.clock(PHONE) { T0 }!!.highest >= player.highest)
    }

    @Test
    fun `a stroke's points read back byte for byte, bytes that are not UTF-8 text included`() {
        val points = byteArrayOf(-1, 0, -128, 0x7f, -62)
        val drawn = stroke(1, "").copy(points = points)
        assertArrayEquals(points, roundTrip(Shelf(ink = mapOf(drawn.id to drawn))).ink.getValue(drawn.id).points)
    }

    @Test
    fun `a pair stored with its ids reversed reads back turned round`() {
        val db = memory()
        val other = ShelfId("02".repeat(16))
        db.writableDatabase.execSQL("INSERT INTO pairs (a, b, auto, stamps, format, extra) VALUES (?, ?, 1, ?, 1, '{}')", arrayOf<Any?>(other.hex, BOOK.hex, "{\"auto\":\"$T0:${PHONE.hex}\"}"))

        val pairs = ShelfStore(db).load()!!.pairs
        assertEquals(listOf(BOOK to other), pairs.keys.toList())
        assertEquals(Triple(BOOK, other, true), pairs.getValue(BOOK to other).let { Triple(it.a, it.b, it.auto) })
    }

    // 13.6, one per kind of row: each copy is stored and read back before and after the merge.

    @Test
    fun `annotations, Auk's tablet on a newer KJB edits a field this KJB does not know, the phone offline edits the colour, and both edits survive on both devices in either order`() {
        val note = ShelfId("10".repeat(16))
        val first = Annotation(note, BOOK, JsonObject(mapOf("kind" to JsonPrimitive("HIGHLIGHT"), "colour" to JsonPrimitive("yellow"))), mapOf("colour" to Stamp(T0, PHONE)))
        val tablet = Shelf(annotations = mapOf(note to first.edited("underline", JsonPrimitive("wavy"), Stamp(T0 + 1_000, TABLET))))
        val phone = Shelf(annotations = mapOf(note to first.edited("colour", JsonPrimitive("green"), Stamp(T0 + 2_000, PHONE))))

        eitherOrder(phone, tablet) { merged ->
            val fields = merged.annotations.getValue(note).fields
            assertEquals(JsonPrimitive("green") to JsonPrimitive("wavy"), fields["colour"] to fields["underline"])
        }
    }

    @Test
    fun `records, a key on one copy only survives a merge with a copy that lacks it`() {
        val phone = Shelf(records = mapOf(BOOK to record(BOOK, "title" to "Salt Lattice")))
        val tablet = Shelf(records = mapOf(BOOK to record(BOOK, "title" to "Salt Lattice").edited("series", JsonPrimitive("Tides"), Stamp(T0 + 1_000, TABLET))))

        eitherOrder(phone, tablet) { merged -> assertEquals(JsonPrimitive("Tides"), merged.records.getValue(BOOK).fields["series"]) }
    }

    @Test
    fun `parts, a later KJB's null-with-stamp deletes the field on an older device`() {
        val phone = Shelf(parts = mapOf((BOOK to "audio:1") to part(BOOK, "audio:1", 0, 600_000).edited("title", JsonPrimitive("Part one"), Stamp(T0, PHONE))))
        val tablet = Shelf(parts = mapOf((BOOK to "audio:1") to part(BOOK, "audio:1", 0, 600_000).edited("title", JsonNull, Stamp(T0 + 1_000, TABLET))))

        eitherOrder(phone, tablet) { merged ->
            val part = merged.parts.getValue(BOOK to "audio:1")
            assertEquals(JsonNull to null, part.fields["title"] to part.title)
        }
    }

    @Test
    fun `pairs, a newer KJB's key on one copy survives beside this KJB's auto`() {
        val other = ShelfId("02".repeat(16))
        val pair = RecordPair(BOOK, other, JsonObject(mapOf("auto" to JsonPrimitive(true))), mapOf("auto" to Stamp(T0, PHONE)))
        val tablet = Shelf(pairs = mapOf((BOOK to other) to pair.edited("reason", JsonPrimitive("cover"), Stamp(T0 + 1_000, TABLET))))

        eitherOrder(Shelf(pairs = mapOf((BOOK to other) to pair)), tablet) { merged ->
            val fields = merged.pairs.getValue(BOOK to other).fields
            assertEquals(JsonPrimitive(true) to JsonPrimitive("cover"), fields["auto"] to fields["reason"])
        }
    }

    @Test
    fun `places, the tablet's newer place with a field this KJB does not know wins whole over the phone's older copy`() {
        val older = DevicePlace(BOOK, TABLET, Place.Audio("audio:1", 1_000), Stamp(T0, TABLET), true, T0, Stamp(T0, TABLET))
        val newer = DevicePlace(BOOK, TABLET, Place.Audio("audio:2", 5_000, 4, extra("rate" to 1.25)), Stamp(T0 + 1_000, TABLET), true, T0 + 1_000, Stamp(T0 + 1_000, TABLET), extra = extra("listening" to "car"))

        eitherOrder(Shelf().added(older), Shelf().added(newer)) { merged -> assertEquals(newer, merged.places.getValue(BOOK to TABLET)) }
    }

    @Test
    fun `sessions, a session saved at the start and extended later merges to the extended copy, its extra with it, in either order`() {
        val run = ShelfId("30".repeat(16))
        val start = ReadSession(run, BOOK, PHONE, T0, T0, 0, stamp = Stamp(T0, PHONE))
        val extended = start.copy(end = T0 + 600_000, activeMs = 590_000, stamp = Stamp(T0 + 600_000, PHONE), extra = extra("speed" to 1.5))

        eitherOrder(Shelf(sessions = mapOf(run to start)), Shelf(sessions = mapOf(run to extended))) { merged -> assertEquals(extended, merged.sessions.getValue(run)) }
    }

    @Test
    fun `tombstones, Remove on the phone with a newer field, Undo on the tablet later, and the Undo wins whole`() {
        val removed = RecordTombstone("audio:1", true, Stamp(T0, PHONE), extra = extra("reason" to "duplicate"))
        val undo = RecordTombstone("audio:1", false, Stamp(T0 + 1_000, TABLET))

        eitherOrder(Shelf(tombstones = mapOf("audio:1" to removed)), Shelf(tombstones = mapOf("audio:1" to undo))) { merged -> assertEquals(undo, merged.tombstones.getValue("audio:1")) }
    }

    @Test
    fun `devices, the tablet's newer row with a field this KJB does not know wins whole in either order, and a rename keeps that field`() {
        val older = ShelfDevice(TABLET, "Auk's tablet", "TABLET", Stamp(T0, TABLET))
        val newer = older.copy(stamp = Stamp(T0 + 1_000, TABLET), extra = extra("screen" to "e-ink"))

        eitherOrder(Shelf(devices = mapOf(TABLET to older)), Shelf(devices = mapOf(TABLET to newer))) { merged ->
            assertEquals(newer, merged.devices.getValue(TABLET))
            val renamed = roundTrip(merged.renamed("Auk's reader", ShelfClock(TABLET, T0 + 1_000, { T0 + 2_000 }))).devices.getValue(TABLET)
            assertEquals("Auk's reader" to extra("screen" to "e-ink"), renamed.name to renamed.extra)
        }
    }

    @Test
    fun `key aliases, a newer KJB's row with a field this KJB does not know wins whole in either order, and this KJB's re-key of the same file writes none`() {
        val older = KeyAlias("audio:old", "audio:new", Stamp(T0, PHONE))
        val newer = KeyAlias("audio:old", "audio:new", Stamp(T0 + 1_000, TABLET), extra = extra("why" to "retag"))

        eitherOrder(Shelf(aliases = mapOf("audio:old" to older)), Shelf(aliases = mapOf("audio:old" to newer))) { merged ->
            assertEquals(newer, merged.aliases.getValue("audio:old"))
            assertEquals(merged, merged.aliased("audio:old", "audio:new", ShelfClock(PHONE, T0, { T0 + 2_000 })))
        }
    }

    @Test
    fun `ink, a recolour writes a new stroke and deletes the old one, and the old stroke's extra is unchanged on both devices`() {
        val old = stroke(1, "1,2;3,4").copy(extra = extra("colour" to "red", "tilt" to 3))
        val new = stroke(2, "1,2;3,4", createdAt = T0 + 1_000).copy(extra = extra("colour" to "blue", "tilt" to 3))
        val phone = Shelf(ink = mapOf(old.id to old.copy(deleted = true, deletedStamp = Stamp(T0 + 1_000, PHONE)), new.id to new))

        eitherOrder(phone, Shelf(ink = mapOf(old.id to old))) { merged ->
            assertEquals(extra("colour" to "red", "tilt" to 3), merged.ink.getValue(old.id).extra)
            assertEquals(listOf(new), merged.strokesOf(listOf(BOOK)))
        }
    }

    @Test
    fun `a Place of an unknown type survives a read-modify-write of its record unchanged, and the record opens at its newest known place`() {
        val spoken = JsonObject(mapOf("type" to JsonPrimitive("spoken"), "sentence" to JsonPrimitive(12)))
        val known = DevicePlace(BOOK, PHONE, Place.Audio("audio:1", 9_000), Stamp(T0, PHONE), true, T0, Stamp(T0, PHONE))
        val unknown = DevicePlace(BOOK, TABLET, Place.of(spoken), Stamp(T0 + 1_000, TABLET), true, T0, Stamp(T0 + 1_000, TABLET))
        val store = ShelfStore(memory())
        assertTrue(store.save(Shelf(records = mapOf(BOOK to record(BOOK, "title" to "Salt Lattice"))).added(known).added(unknown), clock))

        val edited = store.load()!!.edited(listOf(BOOK), "title", JsonPrimitive("Salt Lattice, read aloud"), ShelfClock(PHONE, T0 + 1_000, { T0 + 2_000 }))
        assertTrue(store.save(edited, clock))
        val read = store.load()!!

        assertEquals(Place.Unknown(spoken), read.places.getValue(BOOK to TABLET).place)
        assertEquals(spoken, read.places.getValue(BOOK to TABLET).place?.toJson())
        assertEquals(Place.Audio("audio:1", 9_000), read.groupPlace(listOf(BOOK))?.place)
    }

    @Test
    fun `a row already kept in opaque merges and is stored unchanged, the routing of a newer format to opaque coming with the first decoder`() {
        val row = OpaqueRow("annotation", "1f".repeat(16), 2, """{"type":"annotation","format":2,"spot":{"type":"glyph","n":4}}""")

        eitherOrder(Shelf(opaque = mapOf((row.type to row.id) to row)), Shelf()) { merged -> assertEquals(row, merged.opaque.getValue(row.type to row.id)) }
    }

    @Test
    fun `an unknown enum value is kept`() {
        val shelf = Shelf(records = mapOf(BOOK to record(BOOK, "kind" to "TXT")), devices = mapOf(TABLET to ShelfDevice(TABLET, "Auk's watch", "WATCH", Stamp(T0, TABLET))))

        val read = roundTrip(shelf)
        assertEquals("TXT" to "WATCH", read.records.getValue(BOOK).kind to read.devices.getValue(TABLET).kind)
    }


    @Test
    @Config(sdk = [34, 35])
    fun `export then import into an empty store gives back every row of every table with the original stamps`() {
        val source = ShelfStore(folder("round-source"))
        val shelf = everyRow()
        assertTrue(source.save(shelf, clock))
        val parts = source.export()?.parts
        val dest = ShelfStore(folder("round-dest"))
        val read = imported(dest, parts, ShelfClock(TABLET, 0, { T0 }))

        assertEquals(shelf, read)
        assertEquals(PHONE, read.records.get(BOOK)?.stamps?.get("title")?.device)
        assertArrayEquals(byteArrayOf(-1, 0, -128), read.ink.get(STROKE)?.points)
    }

    @Test
    @Config(sdk = [34, 35])
    fun `a shelf of 1,000 records exports and imports back equal`() {
        val shelf = (1..1000).fold(Shelf()) { shelf, n ->
            val id = ShelfId("%032x".format(n))
            shelf.copy(
                records = shelf.records + (id to record(id, "kind" to "AUDIOBOOK", "title" to "Book $n", "addedAt" to T0 + n)),
                parts = shelf.parts + ((id to "audio:$n") to part(id, "audio:$n", 0, 600_000L + n)),
            )
        }
        val source = ShelfStore(folder("thousand-source"))
        assertTrue(source.save(shelf, clock))
        val dest = ShelfStore(folder("thousand-dest"))

        assertEquals(shelf, imported(dest, source.export()?.parts, clock))
    }

    @Test
    @Config(sdk = [34, 35])
    fun `export holds none of the left-out items, and every part is at most the limit`() {
        val db = folder("left-out")
        val store = ShelfStore(db)
        assertTrue(store.save(Shelf(records = mapOf(BOOK to record(BOOK, "title" to "Salt Lattice")), parts = mapOf((BOOK to "audio:1") to part(BOOK, "audio:1", 0, 600_000))), clock))
        db.writableDatabase.execSQL("UPDATE parts SET paths = '[\"/wren/secret-path.m4b\"]', sketch = 'secret-sketch'")
        assertTrue(store.pick(mapOf(("secret-pick" to BOOK) to true)))
        assertTrue(store.putKey("secret-print", 1, 1, "audio:1", T0))
        assertTrue(store.anchorsHere(mapOf(ShelfId("41".repeat(16)) to null), "secret-anchor"))
        db.writableDatabase.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('deviceId', 'secret-device')")
        db.writableDatabase.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('hlc', 'secret-hlc')")
        db.writableDatabase.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('mirrorSince', 'secret-since')")
        assertTrue(store.putCover("secret-cover", "secret-cover-file", T0))

        val parts = store.export()?.parts
        assertNotNull(parts)
        val json = parts.orEmpty().joinToString { it() }
        assertTrue(json.contains("Salt Lattice"))
        parts.orEmpty().map { it() }.forEach { assertTrue("${it.encodeToByteArray().size}", it.encodeToByteArray().size <= BackupBundle.PART_BYTES) }
        listOf("secret-path", "secret-sketch", "secret-pick", "secret-print", "secret-anchor", "secret-device", "secret-hlc", "secret-since", "secret-cover", "secret-cover-file").forEach {
            assertFalse(it, json.contains(it))
        }
    }

    @Test
    @Config(sdk = [34, 35])
    fun `import twice changes nothing the second time`() {
        val source = ShelfStore(folder("idem-source"))
        assertTrue(source.save(everyRow(), clock))
        val parts = source.export()?.parts
        val dest = ShelfStore(folder("idem-dest"))
        val once = imported(dest, parts, clock)
        val again = ShelfClock(PHONE, 0, { T0 })

        parts.orEmpty().forEach { assertEquals(0, dest.import(it(), again)) }
        assertEquals(once, dest.load())
    }

    @Test
    @Config(sdk = [34, 35])
    fun `import into a store with a newer local copy keeps the newer, and a row the part does not name stays`() {
        val dest = ShelfStore(folder("newer"))
        val newer = record(BOOK, "title" to "Newer").edited("title", JsonPrimitive("Newer"), Stamp(T0 + 5_000, PHONE))
        val kept = record(OTHER, "title" to "Kept here")
        assertTrue(dest.save(Shelf(records = mapOf(BOOK to newer, OTHER to kept)), clock))
        val source = ShelfStore(folder("older"))
        val older = record(BOOK, "title" to "Older")
        val added = record(ShelfId("03".repeat(16)), "title" to "Added")
        assertTrue(source.save(Shelf(records = mapOf(BOOK to older, added.id to added)), clock))

        imported(dest, source.export()?.parts, clock)
        val read = dest.load()

        assertEquals("Newer", read?.records?.get(BOOK)?.title)
        assertEquals("Kept here", read?.records?.get(OTHER)?.title)
        assertEquals("Added", read?.records?.get(added.id)?.title)
    }

    @Test
    @Config(sdk = [34, 35])
    fun `no imported row carries this device's id in a stamp, and the clock's highest moves past the imported stamps`() {
        val destDb = folder("clock")
        val dest = ShelfStore(destDb)
        val local = dest.device(SecureRandom(), "Wren's phone", "PHONE", T0)
        assertNotNull(local)
        val far = T0 + 10 * DAY_MS
        val source = ShelfStore(folder("clock-source"))
        val row = ShelfRecord(BOOK, extra("title" to "Salt Lattice"), mapOf("title" to Stamp(far, TABLET)))
        assertTrue(source.save(Shelf(records = mapOf(BOOK to row)), clock))
        val clock = ShelfClock(local ?: PHONE, 0, { T0 })

        imported(dest, source.export()?.parts, clock)
        val read = dest.load()

        assertEquals(TABLET, read?.records?.get(BOOK)?.stamps?.get("title")?.device)
        assertEquals(far, read?.records?.get(BOOK)?.stamps?.get("title")?.at)
        assertEquals(T0 + DAY_MS, clock.highest)
        assertTrue(read?.records?.get(BOOK)?.stamps?.values?.none { it.device == local } == true)
        val mine = dest.update(clock) { it.edited(listOf(BOOK), "title", JsonPrimitive("Mine"), clock) }
        assertEquals(Stamp(far + 1, local ?: PHONE), mine?.records?.get(BOOK)?.stamps?.get("title"))
        assertEquals("Mine", mine?.mergedWith(read ?: Shelf())?.records?.get(BOOK)?.title)
    }

    @Test
    @Config(sdk = [34, 35])
    fun `a shelf bigger than one part splits into parts of at most 16 MB and imports back whole`() {
        // Each title stays under SQLite's cursor window; together the JSON is over one 16 MB part.
        val shelf = Shelf(records = (1..180).associate { n ->
            val id = ShelfId("%032x".format(n))
            id to ShelfRecord(id, JsonObject(mapOf("title" to JsonPrimitive("x".repeat(100_000)))), mapOf("title" to Stamp(T0, PHONE)))
        })
        val source = ShelfStore(folder("split-source"))
        assertTrue(source.save(shelf, clock))
        val parts = source.export()?.parts

        assertNotNull(parts)
        assertTrue((parts?.size ?: 0) > 1)
        parts.orEmpty().map { it() }.forEach { assertTrue("${it.encodeToByteArray().size}", it.encodeToByteArray().size <= 16 * 1024 * 1024) }
        assertEquals(BackupBundle.PART_BYTES, 16 * 1024 * 1024)
        assertEquals(shelf, imported(ShelfStore(folder("split-dest")), parts, clock))
    }

    @Test
    @Config(sdk = [34, 35])
    fun `a cover received recompressed comes back as the cover after an import, and the next clean-up keeps it`() {
        val bytes = "recompressed-jpeg".encodeToByteArray()
        val coverSha = "c0".repeat(32)
        val fileSha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertNotEquals(coverSha, fileSha)
        val sourceDb = folder("cover-source")
        val source = ShelfStore(sourceDb)
        assertEquals(coverSha, source.storeCover(bytes, coverSha, T0))
        assertTrue(source.save(Shelf(records = mapOf(BOOK to record(BOOK, "title" to "Salt Lattice", "coverSha" to coverSha))), clock))
        val parts = source.export()?.parts
        assertNotNull(parts)
        val covers = parts.orEmpty().flatMap { ShelfJson.decode(it())?.covers.orEmpty() }
        assertEquals(1, covers.size)
        assertArrayEquals(bytes, covers.singleOrNull()?.bytes?.invoke())

        val dest = ShelfStore(folder("cover-dest"))
        imported(dest, parts, clock)

        assertArrayEquals(bytes, dest.coverOf(coverSha)?.readBytes())
        assertEquals(fileSha to T0, dest.coverFile(coverSha))
        assertEquals(true, dest.cleanCovers(T0 + DAY_MS + 1, pulling = false))
        assertArrayEquals(bytes, dest.coverOf(coverSha)?.readBytes())
    }

    // At 35 only: before API 35 export holds the write lock, so there it waits for the write by design.
    @Test
    fun `an export taken while another write happens reads one consistent snapshot`() {
        val db = folder("snapshot")
        val store = ShelfStore(db)
        assertTrue(store.save(Shelf(records = mapOf(BOOK to record(BOOK, "title" to "Before"))), clock))
        val hold = CountDownLatch(1)
        val release = CountDownLatch(1)
        val writer = thread {
            db.writableDatabase.beginTransaction()
            try {
                db.writableDatabase.execSQL("UPDATE records SET title = 'After' WHERE id = ?", arrayOf<Any?>(BOOK.hex))
                db.writableDatabase.execSQL("INSERT INTO records (id, title, stamps, format, extra) VALUES (?, 'Added', '{}', 1, '{}')", arrayOf<Any?>(OTHER.hex))
                hold.countDown()
                release.await(15, TimeUnit.SECONDS)
                db.writableDatabase.setTransactionSuccessful()
            } finally {
                db.writableDatabase.endTransaction()
            }
        }
        assertTrue(hold.await(10, TimeUnit.SECONDS))
        var parts: List<() -> String>? = null
        val exporter = thread { parts = store.export()?.parts }
        exporter.join(10_000)
        val blocked = exporter.isAlive
        release.countDown()
        writer.join(10_000)
        exporter.join(10_000)

        assertFalse("export waited on the open write", blocked)
        val exported = shelfOf(parts)
        assertEquals(setOf(BOOK), exported.records.keys)
        assertEquals("Before", exported.records.get(BOOK)?.title)
        assertEquals("After", store.load()?.records?.get(BOOK)?.title)
        assertEquals("Added", store.load()?.records?.get(OTHER)?.title)
    }

    @Test
    @Config(sdk = [34, 35])
    fun `an export while commits land reads one snapshot`() = snapshotUnderCommits("commits")

    @Test
    @Config(sdk = [34, 35])
    fun `an export that meets a corrupt page is null and keeps the file aside, never deleting it`() {
        val dir = File(context.filesDir, "shelf-u1/corrupt-export").also { it.mkdirs() }
        val path = File(dir, "shelf.db")
        val first = ShelfDb(context, path.path, clock = { T0 }, covers = File(dir, "covers"))
        assertTrue(ShelfStore(first).save(Shelf(records = (1..300).associate { n -> ShelfId("%032x".format(n)).let { it to record(it, "title" to "x".repeat(2_000)) } }), clock))
        first.close()
        listOf("-wal", "-shm", "-journal").forEach { File(path.path + it).delete() }
        val good = path.readBytes()
        path.writeBytes(good.copyOf(good.size / 2) + ByteArray(good.size - good.size / 2) { 0x5a })
        val logged = mutableListOf<String>()
        val store = ShelfStore(ShelfDb(context, path.path, clock = { T0 }, covers = File(dir, "covers")).also(opened::add), logged::add)

        assertNull(store.export())
        assertTrue(logged.toString(), "shelf: not exported (SQLiteDatabaseCorruptException)" in logged)
        val kept = dir.listFiles().orEmpty().filter { it.name == "shelf.db" || it.name.startsWith("shelf-unreadable-") && it.name.endsWith(".db") }
        assertTrue(kept.map { it.name }.toString(), kept.any { it.length() == good.size.toLong() })
    }

    @Test
    @Config(sdk = [34, 35])
    fun `parts at a limit count the comma between two tables`() {
        val store = ShelfStore(folder("comma"))
        assertTrue(store.save(Shelf(records = mapOf(BOOK to record(BOOK, "title" to "Salt Lattice")), devices = mapOf(TABLET to ShelfDevice(TABLET, "Auk's tablet", "TABLET", Stamp(T0, TABLET)))), clock))
        val whole = store.export(Int.MAX_VALUE)?.parts?.single()?.invoke().orEmpty()
        val limit = whole.encodeToByteArray().size - 1
        val parts = store.export(limit)?.parts

        parts.orEmpty().map { it() }.forEach { assertTrue("${it.encodeToByteArray().size} over $limit", it.encodeToByteArray().size <= limit) }
        assertEquals(store.load(), imported(ShelfStore(folder("comma-dest")), parts, clock))
    }

    @Test
    @Config(sdk = [34, 35])
    fun `a row too big for SQLite's cursor window fails the export, logged, and never leaves the row out`() {
        val logged = mutableListOf<String>()
        val store = ShelfStore(folder("window"), logged::add)
        assertTrue(store.save(Shelf(records = mapOf(BOOK to record(BOOK, "title" to "x".repeat(3 * 1024 * 1024)), OTHER to record(OTHER, "title" to "Kept"))), clock))

        assertNull(store.export())
        assertTrue(logged.toString(), logged.any { it.startsWith("shelf: not exported") })
    }

    @Test
    @Config(sdk = [34, 35])
    fun `a newer KJB's record kept opaque keeps its cover, the next export carries it and clean-up a day later keeps it`() {
        val bytes = "newer-jpeg".encodeToByteArray()
        val coverSha = "d0".repeat(32)
        val part = """{"records":[{"id":"${BOOK.hex}","format":2,"fields":{"title":"Later","coverSha":"$coverSha"},"stamps":{"title":"$T0:${TABLET.hex}"}}],""" +
            """"covers":[{"coverSha":"$coverSha","bytes":"${java.util.Base64.getEncoder().encodeToString(bytes)}"}]}"""
        val store = ShelfStore(folder("opaque-cover"))
        assertEquals(0, store.import(part, clock))
        assertEquals("record", store.load()?.opaque?.values?.single()?.type)

        val covers = store.export()?.parts.orEmpty().flatMap { ShelfJson.decode(it())?.covers.orEmpty() }
        assertEquals(listOf(coverSha), covers.map { it.coverSha })
        assertEquals(true, store.cleanCovers(T0 + 2 * DAY_MS, pulling = false))
        assertArrayEquals(bytes, store.coverOf(coverSha)?.readBytes())
    }

    @Test
    @Config(sdk = [34, 35])
    fun `a cover_files read that fails during export fails the export, never a backup without the cover`() {
        val logged = mutableListOf<String>()
        val db = folder("cover-read")
        val store = ShelfStore(db, logged::add)
        val coverSha = checkNotNull(store.storeCover("jpeg".encodeToByteArray(), null, T0))
        assertTrue(store.save(Shelf(records = mapOf(BOOK to record(BOOK, "title" to "Salt Lattice", "coverSha" to coverSha))), clock))
        db.writableDatabase.execSQL("DROP TABLE cover_files")

        assertNull(store.export())
        assertTrue(logged.toString(), logged.any { it.startsWith("shelf: not exported") })
    }

    @Test
    @Config(sdk = [34, 35])
    fun `a cover's bytes are read only when its part is built, and a cover gone by then fails that build`() {
        val db = folder("lazy-covers")
        val store = ShelfStore(db)
        val shas = (1..6).map { n -> checkNotNull(store.storeCover(ByteArray(3_000) { (it * n).toByte() }, null, T0)) }
        assertTrue(store.save(Shelf(records = shas.withIndex().associate { (n, sha) -> ShelfId("%032x".format(n + 1)).let { it to record(it, "title" to "Book $n", "coverSha" to sha) } }), clock))
        val limit = 10_000
        val parts = checkNotNull(store.export(limit)?.parts)

        val built = parts.map { it() }
        built.forEach { assertTrue("${it.encodeToByteArray().size} over $limit", it.encodeToByteArray().size <= limit) }
        val dest = ShelfStore(folder("lazy-covers-dest"))
        built.forEach { assertEquals(0, dest.import(it, clock)) }
        shas.forEach { assertNotNull(it, dest.coverOf(it)) }
        db.covers.listFiles().orEmpty().forEach(File::delete)
        assertThrows(IOException::class.java) { parts.forEach { it() } }
    }

    @Test
    @Config(sdk = [34, 35])
    fun `a named cover whose file cannot be looked at fails the export, logged, never a backup without it`() {
        val logged = mutableListOf<String>()
        val db = folder("cover-stat")
        val store = ShelfStore(db, logged::add)
        val coverSha = checkNotNull(store.storeCover("jpeg".encodeToByteArray(), null, T0))
        assertTrue(store.save(Shelf(records = mapOf(BOOK to record(BOOK, "title" to "Salt Lattice", "coverSha" to coverSha))), clock))
        // A link to itself: every look at it fails (ELOOP), so the file is neither known here nor known gone.
        val file = checkNotNull(store.coverOf(coverSha)).toPath()
        Files.delete(file)
        Files.createSymbolicLink(file, file.fileName)

        assertNull(store.export())
        assertTrue(logged.toString(), logged.any { it.startsWith("shelf: not exported") })
    }

    @Test
    @Config(sdk = [34, 35])
    fun `a cover whose bytes change size after the export fails its part's build`() {
        val db = folder("cover-size")
        val store = ShelfStore(db)
        val coverSha = checkNotNull(store.storeCover("jpeg".encodeToByteArray(), null, T0))
        assertTrue(store.save(Shelf(records = mapOf(BOOK to record(BOOK, "title" to "Salt Lattice", "coverSha" to coverSha))), clock))
        val parts = checkNotNull(store.export()?.parts)
        checkNotNull(store.coverOf(coverSha)).writeBytes("a longer jpeg".encodeToByteArray())

        assertThrows(IOException::class.java) { parts.forEach { it() } }
    }

    @Test
    @Config(sdk = [34, 35])
    fun `named covers with no bytes on this phone are left out, every row kept, and the export says how many`() {
        val store = ShelfStore(folder("cover-missing"))
        val kept = checkNotNull(store.storeCover("kept".encodeToByteArray(), null, T0))
        val gone = checkNotNull(store.storeCover("gone".encodeToByteArray(), null, T0))
        assertTrue(checkNotNull(store.coverOf(gone)).delete())
        val shelf = Shelf(records = listOf(kept, gone, "e0".repeat(32)).withIndex().associate { (n, sha) -> ShelfId("%032x".format(n + 1)).let { it to record(it, "title" to "Book $n", "coverSha" to sha) } })
        assertTrue(store.save(shelf, clock))
        val export = checkNotNull(store.export())

        assertEquals(2, export.missingCovers)
        assertEquals(shelf, shelfOf(export.parts))
        assertEquals(listOf(kept), export.parts.flatMap { ShelfJson.decode(it())?.covers.orEmpty() }.map { it.coverSha })
    }

    @Test
    @Config(sdk = [34, 35])
    fun `a part from a newer KJB with a table this KJB does not know imports the rest, logged, and says how many rows it left out`() {
        val logged = mutableListOf<String>()
        val store = ShelfStore(folder("newer-table"), logged::add)
        val part = """{"records":[{"id":"${BOOK.hex}","format":1,"fields":{"title":"Salt Lattice"},"stamps":{"title":"$T0:${PHONE.hex}"}}],"glyphs":[{"n":1},{"n":2}]}"""

        assertEquals(2, store.import(part, clock))
        assertEquals("Salt Lattice", store.load()?.records?.get(BOOK)?.title)
        assertTrue(logged.toString(), logged.any { it.startsWith("shelf: left out from a newer KJB") && "glyphs 2" in it })
    }

    @Test
    @Config(sdk = [34, 35])
    fun `an opaque row whose json is not an object is left out as damaged, not as from a newer KJB, and export and clean-up still run`() {
        val logged = mutableListOf<String>()
        val store = ShelfStore(folder("opaque-array"), logged::add)
        val part = """{"records":[{"id":"${BOOK.hex}","format":1,"fields":{"title":"Salt Lattice"},"stamps":{}}],"opaque":[{"type":"record","id":"${OTHER.hex}","format":2,"json":"[]"}]}"""

        assertEquals(0, store.import(part, clock))
        assertTrue(logged.toString(), "shelf: damaged opaque rows left out: 1" in logged)
        assertFalse(logged.toString(), logged.any { "newer KJB" in it })
        assertTrue(store.load()?.opaque.orEmpty().isEmpty())
        assertNotNull(store.export())
        assertEquals(true, store.cleanCovers(T0, pulling = false))
    }

    @Test
    @Config(sdk = [34, 35])
    fun `a part that fails mid-write leaves the store as it was, and a cover that cannot be stored keeps the rows, each import saying so`() {
        val source = ShelfStore(folder("atomic-source"))
        assertTrue(source.save(everyRow(), clock))
        val parts = checkNotNull(source.export()?.parts).map { it() }
        val db = folder("atomic")
        val dest = ShelfStore(db)
        assertTrue(dest.save(Shelf(records = mapOf(OTHER to record(OTHER, "title" to "Kept here"))), clock))
        val before = dest.load()
        db.writableDatabase.execSQL("CREATE TRIGGER no_sessions BEFORE INSERT ON sessions BEGIN SELECT RAISE(ABORT, 'no'); END")

        parts.forEach { assertNull(dest.import(it, clock)) }
        assertEquals(before, dest.load())

        db.writableDatabase.execSQL("DROP TRIGGER no_sessions")
        db.covers.parentFile?.mkdirs()
        db.covers.writeText("not a folder")
        val withCover = ShelfJson.parts(Shelf(records = mapOf(BOOK to record(BOOK, "title" to "Salt Lattice", "coverSha" to "c0".repeat(32)))), listOf(ShelfJson.Cover("c0".repeat(32), 4) { byteArrayOf(1, 2, 3, 4) }), Int.MAX_VALUE).single()()
        assertNull(dest.import(withCover, clock))
        assertEquals("Salt Lattice", dest.load()?.records?.get(BOOK)?.title)
    }

    @Test
    @Config(sdk = [34, 35])
    fun `two exports of the same rows stored in another order are byte-identical`() {
        val rows = (1..5).map { n -> ShelfId("%032x".format(n)) }
        val sessions = rows.map { ReadSession(ShelfId("9".repeat(31) + rows.indexOf(it)), it, PHONE, T0, T0 + 1, 1, stamp = Stamp(T0, PHONE)) }
        fun stored(name: String, order: (List<ShelfId>) -> List<ShelfId>) = ShelfStore(folder(name)).also { store ->
            order(rows).forEach { id -> assertTrue(store.save(Shelf(records = mapOf(id to record(id, "title" to "Book ${id.hex}")), sessions = sessions.filter { it.recordId == id }.associateBy { it.id }), clock)) }
        }

        val forward = stored("order-a") { it }.export()?.parts.orEmpty().map { it() }
        val backward = stored("order-b") { it.reversed() }.export()?.parts.orEmpty().map { it() }
        assertTrue(forward.isNotEmpty())
        assertEquals(forward, backward)
    }

    /** A writer commits a title and a session together, again and again, while the store exports: each export holds as many sessions as its title says. */
    private fun snapshotUnderCommits(name: String) {
        val db = folder(name)
        val store = ShelfStore(db)
        assertTrue(store.save(Shelf(records = mapOf(BOOK to record(BOOK, "title" to "0")), parts = (1..2_000).associate { n -> (BOOK to "audio:$n") to part(BOOK, "audio:$n", n, 600_000L) }), clock))
        val stop = AtomicBoolean(false)
        val committed = AtomicInteger()
        val writer = thread {
            while (!stop.get()) {
                val n = committed.get() + 1
                db.writableDatabase.transaction {
                    execSQL("UPDATE records SET title = ? WHERE id = ?", arrayOf<Any?>("$n", BOOK.hex))
                    execSQL("INSERT INTO sessions (id, record_id, device, start, end, active_ms, stamp, format, extra) VALUES (?, ?, ?, 0, 1, 1, ?, 1, '{}')", arrayOf<Any?>("%032x".format(n), BOOK.hex, PHONE.hex, "$T0:${PHONE.hex}"))
                }
                committed.set(n)
            }
        }
        val exports = try {
            (1..5).map {
                val seen = committed.get()
                while (committed.get() == seen) Thread.yield()
                shelfOf(store.export()?.parts)
            }
        } finally {
            stop.set(true)
            writer.join(10_000)
        }

        exports.forEach { assertEquals(it.records.getValue(BOOK).title, it.sessions.size.toString()) }
    }

    private fun everyRow(): Shelf {
        val stamp = Stamp(T0, PHONE)
        val stroke = InkStroke(STROKE, BOOK, 1, T0, byteArrayOf(-1, 0, -128), false, stamp, extra = JsonObject(mapOf("tool" to JsonPrimitive("pen"))))
        val run = ReadSession(RUN, BOOK, PHONE, T0, T0 + 60_000, 60_000, stamp = stamp, pages = listOf(2, 3, 5))
        return Shelf(
            records = mapOf(BOOK to ShelfRecord(BOOK, JsonObject(mapOf("kind" to JsonPrimitive("AUDIOBOOK"), "title" to JsonPrimitive("Salt Lattice"), "spine" to JsonPrimitive("kept"))), mapOf("title" to stamp, "spine" to stamp))),
            places = mapOf((BOOK to TABLET) to DevicePlace(BOOK, TABLET, Place.Audio("audio:1", 9_000, 3), stamp, false, T0, stamp)),
            devices = mapOf(TABLET to ShelfDevice(TABLET, "Auk's tablet", "TABLET", Stamp(T0, TABLET))),
            parts = mapOf((BOOK to "audio:1") to RecordPart(BOOK, "audio:1", JsonObject(mapOf("index" to JsonPrimitive(0), "title" to JsonPrimitive("Part one"), "length" to JsonPrimitive(600_000))), mapOf("title" to stamp))),
            annotations = mapOf(NOTE to Annotation(NOTE, BOOK, JsonObject(mapOf("kind" to JsonPrimitive("BOOKMARK"), "note" to JsonPrimitive("here"), "deleted" to JsonPrimitive(false))), mapOf("note" to stamp))),
            ink = mapOf(STROKE to stroke),
            sessions = mapOf(RUN to run),
            tombstones = mapOf("audio:1" to RecordTombstone("audio:1", true, stamp)),
            aliases = mapOf("bytes:1:ab" to KeyAlias("bytes:1:ab", "audio:1", stamp)),
            textHashes = setOf(TextHash("audio:1", "text:pdfbox:f1", "abc", 1_200)),
            pairs = mapOf((BOOK to OTHER) to RecordPair(BOOK, OTHER, JsonObject(mapOf("answer" to JsonPrimitive(false))), mapOf("answer" to stamp))),
            opaque = mapOf(("annotation" to "5".repeat(32)) to OpaqueRow("annotation", "5".repeat(32), 2, """{"type":"annotation","format":2}""")),
        )
    }

    private fun imported(store: ShelfStore, parts: List<() -> String>?, clock: ShelfClock): Shelf {
        assertNotNull(parts)
        val list = parts.orEmpty()
        assertTrue(list.isNotEmpty())
        list.forEach { assertEquals(0, store.import(it(), clock)) }
        return store.load() ?: Shelf()
    }

    private fun shelfOf(parts: List<() -> String>?): Shelf {
        assertNotNull(parts)
        val list = parts.orEmpty()
        assertTrue(list.isNotEmpty())
        val shelves = list.mapNotNull { ShelfJson.decode(it())?.shelf }
        assertEquals(list.size, shelves.size)
        return shelves.reduce(Shelf::mergedWith)
    }

    private fun folder(name: String): ShelfDb {
        val dir = File(context.filesDir, "shelf-u1/$name")
        dir.mkdirs()
        return ShelfDb(context, File(dir, "shelf.db").path, clock = { T0 }, covers = File(dir, "covers")).also(opened::add)
    }

    /** [check]s the merge of both copies in each order, each copy and each merge stored and read back first. */
    private fun eitherOrder(a: Shelf, b: Shelf, check: (Shelf) -> Unit) {
        val storedA = roundTrip(a)
        val storedB = roundTrip(b)
        assertEquals(a to b, storedA to storedB)
        val merged = listOf(roundTrip(storedA.mergedWith(storedB)), roundTrip(storedB.mergedWith(storedA)))
        assertEquals(merged[0], merged[1])
        merged.forEach(check)
    }

    private fun roundTrip(shelf: Shelf): Shelf = ShelfStore(memory()).let { store ->
        assertTrue(store.save(shelf, clock))
        store.load()!!
    }

    private fun memory() = ShelfDb(context, null).also(opened::add)

    private fun file() = ShelfDb(context, clock = { T0 }).also(opened::add)

    private fun record(id: ShelfId, vararg fields: Pair<String, Any>) =
        ShelfRecord(id, extra(*fields), fields.associate { it.first to Stamp(T0, PHONE) })

    private fun part(id: ShelfId, key: String, index: Int, length: Long) =
        RecordPart(id, key, JsonObject(mapOf("index" to JsonPrimitive(index), "length" to JsonPrimitive(length))), emptyMap())

    private fun stroke(n: Int, points: String, page: Int = 1, createdAt: Long = T0) =
        InkStroke(ShelfId("2".repeat(31) + n), BOOK, page, createdAt, points.encodeToByteArray(), false, Stamp(createdAt, PHONE))

    private fun extra(vararg fields: Pair<String, Any>) = JsonObject(
        fields.associate { (key, value) ->
            key to when (value) {
                is String -> JsonPrimitive(value)
                is Boolean -> JsonPrimitive(value)
                else -> JsonPrimitive(value as Number)
            }
        },
    )

    private companion object {
        const val T0: Long = 1_800_000_000_000L
        val PHONE = ShelfId("a1".repeat(16))
        val TABLET = ShelfId("a3".repeat(16))
        val BOOK = ShelfId("01".repeat(16))
        val OTHER = ShelfId("02".repeat(16))
        val NOTE = ShelfId("4".repeat(32))
        val STROKE = ShelfId("2".repeat(32))
        val RUN = ShelfId("3".repeat(32))
        val JUNK = "not a database at all, just Wren's notes".toByteArray()
    }
}
