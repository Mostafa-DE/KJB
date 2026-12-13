package app.lyrify.reading

import app.lyrify.SecureRandom
import app.lyrify.books.BookState
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.player.SongState
import app.lyrify.settings.Settings
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.ZoneOffset

/** 3.2's find of a re-downloaded PDF anywhere, and Open with KJB's record by the file's key (4.1). Made-up names. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RelinkTest {
    private val clock = ShelfClock(PHONE, T0, { T0 })
    private val key = "bytes:" + "5e".repeat(32)
    private val size = 482_113L
    private val old = "/storage/emulated/0/Books/Salt Lattice.pdf"
    private val again = "/storage/emulated/0/Download/Salt Lattice (1).pdf"

    @Test
    fun `Wren's deleted PDF re-downloaded to Download attaches with highlights`() = runBlocking {
        val (opened, id) = Shelf().ebookOpened(PDF, key, size, "Salt Lattice", SecureRandom(), clock)
        val marked = opened.copy(annotations = opened.annotations + (MARK to highlight(id)))
        val gone = mirror(marked, mapOf((id to key) to listOf(old)), onDisk = emptySet())
        assertEquals(emptySet<ShelfId>(), gone.here)

        val asked = mutableListOf<Set<Long>>()
        val files = listOf(again to size, "/storage/emulated/0/Download/Brass Bell.pdf" to size, "/storage/emulated/0/Download/Big.pdf" to size + 1)
        val paths = found(gone.read.shelf, gone.read.shelf.identity(), gone.here, { asked += it; files }) { if (it == again) key else "bytes:" + "77".repeat(32) }
        assertEquals(listOf(setOf(size)), asked)
        assertEquals(mapOf(again to (id to key)), paths)

        val back = mirror(gone.read.shelf, mapOf((id to key) to listOf(again, old)), onDisk = setOf(again))
        assertEquals(setOf(id), back.here)
        assertEquals(setOf(id), back.read.shelf.records.keys)
        assertEquals(listOf(MARK), back.read.shelf.annotationsOf(listOf(id)).map { it.id })
    }

    @Test
    fun `the same file opened again is the same record, and opening a removed book's file brings it back`() {
        val (first, id) = Shelf().ebookOpened(PDF, key, size, "Salt Lattice", SecureRandom(), clock)
        val (twice, same) = first.ebookOpened(PDF, key, size, "Salt Lattice (1)", SecureRandom(), clock)
        assertEquals(id, same)
        assertEquals(setOf(id), twice.records.keys)
        assertEquals("Salt Lattice", (twice.groupField(listOf(id), "title") as JsonPrimitive).content)

        val removed = twice.removal(listOf(id), true, clock)
        val (back, again) = removed.ebookOpened(PDF, key, size, "Salt Lattice", SecureRandom(), clock)
        assertEquals(id, again)
        assertFalse(back.shownRemoved(id))

        val (other, otherId) = back.ebookOpened(PDF, "bytes:" + "77".repeat(32), 9_000, "Brass Bell", SecureRandom(), clock)
        assertNotEquals(id, otherId)
        assertEquals(2, other.records.size)
    }

    @Test
    fun `nothing is looked for while the book is here or removed, and a file of its size with another key stays`() = runBlocking {
        val (shelf, id) = Shelf().ebookOpened(PDF, key, size, "Salt Lattice", SecureRandom(), clock)
        val never = { _: Set<Long> -> error("looked") }
        assertEquals(emptyMap<String, Pair<ShelfId, String>>(), found(shelf, shelf.identity(), setOf(id), never) { key })
        val removed = shelf.removal(listOf(id), true, clock)
        assertEquals(emptyMap<String, Pair<ShelfId, String>>(), found(removed, removed.identity(), emptySet(), never) { key })
        assertEquals(emptyMap<String, Pair<ShelfId, String>>(), found(shelf, shelf.identity(), emptySet(), { listOf(again to size) }) { "bytes:" + "77".repeat(32) })
    }

    @Test
    fun `the find runs after a library pass and when KJB comes to the front, at most once an hour between them`() {
        // Far past any find another test ran in this process.
        val now = 4_000_000_000_000L
        assertTrue(ShelfGraph.findDue(now))
        assertFalse(ShelfGraph.findDue(now + 59 * MINUTE))
        assertTrue(ShelfGraph.findDue(now + 60 * MINUTE))
        assertFalse(ShelfGraph.findDue(now + 61 * MINUTE))
        val mirror = File("src/main/java/app/lyrify/reading/AudiobookMirror.kt").readText()
        assertTrue(mirror.substringAfter("private suspend fun pass(").substringBefore("\n    }\n").contains("if (findDue(System.currentTimeMillis())) find(app)"))
        assertTrue(mirror.substringAfter("fun front(context: Context) {").substringBefore("\n    }\n").contains("findDue(System.currentTimeMillis())) Lyrify.background.launch { find("))
        assertTrue(File("src/main/java/app/lyrify/ui/MainActivity.kt").readText().substringAfter("override fun onStart() {").substringBefore("\n    }\n").contains("ShelfGraph.front(this)"))
    }

    private fun mirror(shelf: Shelf, paths: Map<Pair<ShelfId, String>, List<String>>, onDisk: Set<String>): Mirrored =
        shelf.mirrored(MirrorInput(LibraryState.Ready(Library.of(emptyList(), Settings())), BookState(), SongState(), emptyMap(), paths, onDisk::contains, emptyMap(), emptyList(), T0, ZoneOffset.UTC), SecureRandom(), clock)!!

    /** Wren's yellow highlight on page 3 of [id]. */
    private fun highlight(id: ShelfId): Annotation {
        val stamp = Stamp(T0, PHONE)
        val anchor = JsonObject(mapOf("quote" to TextQuote("the sea remembers", "", "").toJson(), "spot" to PageWords(2, 4, 2, 6).toJson(), "layer" to JsonPrimitive(PdfText.LAYER)))
        val fields = mapOf("kind" to JsonPrimitive("HIGHLIGHT"), "colour" to JsonPrimitive("yellow"), "anchor" to anchor, "createdAt" to JsonPrimitive(T0), "deleted" to JsonPrimitive(false))
        return Annotation(MARK, id, JsonObject(fields), mapOf("colour" to stamp, "anchor" to stamp, "deleted" to stamp))
    }

    private companion object {
        const val T0: Long = 1_800_000_000_000L
        val PHONE = ShelfId("a1".repeat(16))
        val MARK = ShelfId("c3".repeat(16))
        const val MINUTE: Long = 60_000
    }
}
