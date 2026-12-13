package app.lyrify.llama

import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.DataInputStream
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Design D, "Stopping a read" and "The stop is latched", on libnuqta.so built for this machine (gate h only: build.gradle.kts
 * runs it when -PnuqtaHost names that build). A stop during the image encode, the image's decode into the model or the
 * text ends the read as STOPPED with no text, the encode's stop within one encoder layer; a stop during either load makes
 * the load return false and keeps no model. The native callbacks never call into Kotlin: pieces come only from the read's
 * own thread, one a token. A read left alone ends at its end with the text and token counts the scored host harness
 * wrote for the same page.
 */
class NuqtaCancelTest {
    @get:Rule
    val timeout: Timeout = Timeout.seconds(300)

    @Test
    fun `a read left alone ends at its end with the host harness's text`() {
        val expected = File(System.getProperty("nuqtaHostText") ?: error("gate h passes -PnuqtaHostText")).readText()
        val (tokens, imageTokens) = File(System.getProperty("nuqtaHostTokens") ?: error("gate h passes -PnuqtaHostTokens"))
            .readText().trim().split(" ").map(String::toInt)
        val pieces = mutableListOf<String>()
        val read = Nuqta.read(handle, page.rgb, page.width, page.height) { pieces += it } ?: error(Nuqta.lastError())
        assertEquals(Nuqta.End.EOS, read.end)
        assertEquals(expected, read.text)
        assertEquals(pieces.joinToString(""), read.text)
        assertEquals(tokens, read.tokens)
        assertEquals(read.tokens, pieces.size)
        assertEquals(imageTokens, read.imageTokens)
    }

    @Test
    fun `a stop during the image encode ends the read within one encoder layer, with no text`() {
        val pieces = mutableListOf<String>()
        var at = -1L
        val read = readStoppingWhen({ it[YIELDS] >= 3 }, { at = it[YIELDS] }) { pieces += it }
        assertEquals(Nuqta.End.STOPPED, read.end)
        assertEquals("", read.text)
        assertEquals(emptyList<String>(), pieces)
        assertTrue("stopped at yield $at, ended at ${Nuqta.counts(handle)[YIELDS]}", Nuqta.counts(handle)[YIELDS] <= at + 1)
    }

    @Test
    fun `a stop during the image's decode into the model ends the read with no text`() {
        var encoded = -1L
        val pieces = mutableListOf<String>()
        val read = readStoppingWhen({ counts ->
            if (encoded < 0 && counts[YIELDS] == LAYERS) encoded = counts[DECODES]
            encoded >= 0 && counts[DECODES] > encoded + 8
        }) { pieces += it }
        assertEquals(Nuqta.End.STOPPED, read.end)
        assertEquals("", read.text)
        assertEquals(emptyList<String>(), pieces)
        assertEquals(LAYERS, Nuqta.counts(handle)[YIELDS])
    }

    @Test
    fun `a stop during the text ends the read with no text, and the next read starts clear of it`() {
        val pieces = mutableListOf<String>()
        val read = Nuqta.read(handle, page.rgb, page.width, page.height) { pieces += it; Nuqta.stop(handle) } ?: error(Nuqta.lastError())
        assertEquals(Nuqta.End.STOPPED, read.end)
        assertEquals("", read.text)
        assertEquals(1, pieces.size)

        val again = mutableListOf<String>()
        val next = Nuqta.read(handle, page.rgb, page.width, page.height) { again += it; if (again.size == 3) Nuqta.stop(handle) } ?: error(Nuqta.lastError())
        assertEquals(Nuqta.End.STOPPED, next.end)
        assertEquals(3, again.size)
    }

    @Test
    fun `pieces come only from the read's thread, and the progress count rises through the read`() {
        val threads = Collections.synchronizedSet(mutableSetOf<Thread>())
        val seen = mutableListOf<Long>()
        val reader = thread {
            Nuqta.read(handle, page.rgb, page.width, page.height) { threads += Thread.currentThread(); if (it.isNotEmpty()) Nuqta.stop(handle) }
        }
        while (reader.isAlive) {
            seen += Nuqta.progress(handle)
            Thread.sleep(20)
        }
        reader.join()
        assertEquals(setOf(reader), threads)
        assertEquals(seen.sorted(), seen)
        assertTrue(seen.last() > seen.first())
    }

    @Test
    fun `a stop during the model's load or the image model's load returns false and keeps no model`() {
        listOf(MODEL_TICKS, VISION_TICKS).forEach { phase ->
            val fresh = Nuqta.create()
            try {
                val stopper = thread {
                    while (Nuqta.counts(fresh)[phase] == 0L) Thread.sleep(1)
                    Nuqta.stop(fresh)
                }
                assertFalse(Nuqta.load(fresh, HostFiles.model, HostFiles.mmproj, 4))
                stopper.join()
                assertNotEquals("", Nuqta.lastError())
                assertEquals(0L, Nuqta.counts(fresh)[HAS_MODEL])
                assertFalse(Nuqta.loading(fresh))
            } finally {
                Nuqta.free(fresh)
            }
        }
    }

    @Test
    fun `a freed handle is refused, and a second free does nothing`() {
        val gone = Nuqta.create()
        Nuqta.free(gone)
        Nuqta.free(gone)
        Nuqta.stop(gone)
        assertEquals(0L, Nuqta.progress(gone))
        assertFalse(Nuqta.loading(gone))
        assertFalse(Nuqta.load(gone, HostFiles.model, HostFiles.mmproj, 4))
        assertEquals("no session", Nuqta.lastError())
        assertNull(Nuqta.read(gone, page.rgb, page.width, page.height) { })
        assertEquals("no session", Nuqta.lastError())
    }

    @Test
    fun `a freed handle stays refused after a new create, and freeing it again leaves the new session alone`() {
        val stale = Nuqta.create()
        Nuqta.free(stale)
        val fresh = Nuqta.create()
        try {
            assertNotEquals(stale, fresh)
            assertFalse(Nuqta.load(stale, HostFiles.model, HostFiles.mmproj, 4))
            assertEquals("no session", Nuqta.lastError())
            Nuqta.free(stale)
            assertTrue(Nuqta.lastError(), Nuqta.load(fresh, HostFiles.model, HostFiles.mmproj, 4))
            assertEquals(1L, Nuqta.counts(fresh)[HAS_MODEL])
        } finally {
            Nuqta.free(fresh)
        }
    }

    @Test
    fun `an error is cleared when the next load or read starts`() {
        val fresh = Nuqta.create()
        val idle = Nuqta.create()
        try {
            assertNull(Nuqta.read(fresh, page.rgb, page.width, page.height) { })
            assertEquals("no model loaded", Nuqta.lastError())
            assertTrue(Nuqta.load(fresh, HostFiles.model, HostFiles.mmproj, 4))
            assertEquals("", Nuqta.lastError())
            assertNull(Nuqta.read(0L, page.rgb, page.width, page.height) { })
            assertEquals("no session", Nuqta.lastError())
            assertNull(Nuqta.read(idle, page.rgb, page.width, page.height) { })
            assertEquals("no model loaded", Nuqta.lastError())
            assertEquals(Nuqta.End.STOPPED, Nuqta.read(fresh, page.rgb, page.width, page.height) { Nuqta.stop(fresh) }?.end)
            assertEquals("", Nuqta.lastError())
        } finally {
            Nuqta.free(idle)
            Nuqta.free(fresh)
        }
    }

    @Test
    fun `model files under a path with characters outside the BMP load`() {
        val dir = Files.createTempDirectory("nuqta-\u0646\u0642\u0637\u0629-\uD83D\uDCD6-").toFile()
        try {
            val model = File(dir, "model.gguf").toPath().also { Files.createSymbolicLink(it, File(HostFiles.model).toPath()) }
            val mmproj = File(dir, "mmproj.gguf").toPath().also { Files.createSymbolicLink(it, File(HostFiles.mmproj).toPath()) }
            val fresh = Nuqta.create()
            try {
                assertTrue(Nuqta.lastError(), Nuqta.load(fresh, model.toString(), mmproj.toString(), 4))
            } finally {
                Nuqta.free(fresh)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    /** A read of the page that calls [Nuqta.stop] from another thread once [whenCounts] holds for this read's [Nuqta.counts]. */
    private fun readStoppingWhen(whenCounts: (LongArray) -> Boolean, stopped: (LongArray) -> Unit = {}, text: Nuqta.Text): Nuqta.Read {
        val done = AtomicBoolean(false)
        val stopper = thread {
            // The handle is shared, so the counts first read as the last read left them, until this read sets them to 0.
            var fresh = false
            while (!done.get()) {
                val counts = Nuqta.counts(handle)
                fresh = fresh || counts[YIELDS] == 0L
                if (fresh && whenCounts(counts)) {
                    Nuqta.stop(handle)
                    stopped(counts)
                    return@thread
                }
                Thread.sleep(1)
            }
        }
        try {
            return Nuqta.read(handle, page.rgb, page.width, page.height, text) ?: error(Nuqta.lastError())
        } finally {
            done.set(true)
            stopper.join()
        }
    }

    companion object {
        private var handle = 0L
        private lateinit var page: HostFiles.Page

        @BeforeClass
        @JvmStatic
        fun load() {
            page = HostFiles.page()
            handle = HostFiles.loaded(4)
        }

        @AfterClass
        @JvmStatic
        fun free() {
            if (handle != 0L) Nuqta.free(handle)
        }
    }
}

/** [Nuqta.counts]' entries. */
internal const val YIELDS = 0
internal const val MODEL_TICKS = 1
internal const val VISION_TICKS = 2
internal const val DECODES = 3
internal const val HAS_MODEL = 4

/** Nuqta's mmproj: 12 encoder layers (clip.vision.block_count), so 12 yields. */
internal const val LAYERS = 12L

/** Gate h's inputs, from lyrify-bench/data and never in the repo: the model files and a page rendered at 1920 as a PPM. */
internal object HostFiles {
    private val models = File(System.getProperty("nuqtaModels") ?: error("gate h passes -PnuqtaModels"))
    val model: String = File(models, "nuqta-ocr-0.8b-Q4_K_M.gguf").path
    val mmproj: String = File(models, "nuqta-ocr-0.8b-mmproj-f16.gguf").path

    class Page(val width: Int, val height: Int, val rgb: ByteArray)

    /** The P6 PPM gate h renders (8-bit RGB, rows top to bottom), which is the rgb [Nuqta.read] takes. */
    fun page(): Page = DataInputStream(File(System.getProperty("nuqtaPage") ?: error("gate h passes -PnuqtaPage")).inputStream().buffered()).use { input ->
        fun token(): String = buildString {
            var c = input.read()
            while (c.toChar().isWhitespace()) c = input.read()
            while (c >= 0 && !c.toChar().isWhitespace()) { append(c.toChar()); c = input.read() }
        }
        check(token() == "P6")
        val width = token().toInt()
        val height = token().toInt()
        check(token() == "255")
        Page(width, height, ByteArray(width * height * 3).also(input::readFully))
    }

    fun loaded(threads: Int): Long = Nuqta.create().also { check(Nuqta.load(it, model, mmproj, threads)) { Nuqta.lastError() } }
}
