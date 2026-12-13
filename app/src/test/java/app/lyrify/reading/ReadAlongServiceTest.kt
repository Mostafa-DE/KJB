package app.lyrify.reading

import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import app.lyrify.ai.BookText
import app.lyrify.ai.Ctc
import app.lyrify.ai.Emissions
import app.lyrify.ai.MixSource
import app.lyrify.ai.Rates
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowProcess
import java.io.IOException
import java.util.Collections
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sin

/**
 * `:readalong`'s service with a fake model and audio: each reply carries the run of the step it answers; a step that
 * throws answers FAILED at once and the next still runs; a session that never opens answers each step FAILED at once;
 * unbound, it waits up to 5 s for the step to stop, then ends its process.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadAlongServiceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val model = ReadAlongService.model
    private val audio = ReadAlongService.audio
    private val words = List(200) { "W" + ('A' + it % 26) + ('A' + it / 26 % 26) }
    private val got: MutableList<Message> = Collections.synchronizedList(mutableListOf())
    private val client = Messenger(Handler(Looper.getMainLooper()) { got += Message.obtain(it); true })

    /** [sec] seconds at 44.1 kHz whose samples depend only on their place. */
    private class Part(sec: Int) : MixSource {
        private val frames = sec.toLong() * Rates.MIX
        private var at = 0L

        override val expectedFrames: Int get() = frames.toInt()

        override fun read(left: FloatArray, right: FloatArray, offset: Int, count: Int): Int {
            val n = min(count.toLong(), frames - at).toInt()
            for (i in 0 until n) {
                left[offset + i] = (0.5 * sin((at + i) * 0.0021)).toFloat()
                right[offset + i] = left[offset + i]
            }
            at += n
            return n
        }

        override fun close() = Unit
    }

    private fun emissions(x: FloatArray): Emissions {
        val frames = if (x.size < 400) 0 else (x.size - 400) / 320 + 1
        return Emissions(frames, Ctc.CLASSES, DoubleArray(frames * Ctc.CLASSES) { ln(1.5 + x[it / Ctc.CLASSES * 320 + it % Ctc.CLASSES]) })
    }

    private fun locate(book: String, path: String, kind: BookText.Step.Kind = BookText.Step.Kind.LOCATE) =
        ReadAlong.writeJob(app, ReadAlongJob(book, "hash", listOf(path), listOf(600_000L), 0, words, listOf(words.size), starts = mapOf(0 to 0), step = JobStep(kind, 0, 0, words.size)))

    private fun bound(): Pair<ReadAlongService, IBinder> = Robolectric.buildService(ReadAlongService::class.java).create().get().let { it to it.onBind(Intent()) }

    private fun step(binder: IBinder, run: Int, book: String) =
        Messenger(binder).send(Message.obtain(null, ReadAlongService.STEP, run, 0).apply { replyTo = client; data = Bundle().apply { putString(ReadAlongService.BOOK, book) } })

    /** The replies' kinds and runs, beats left out, once [count] have come or 20 s went by. */
    private fun ends(count: Int): List<Pair<Int, Int>> {
        val until = System.currentTimeMillis() + 20_000
        fun ended() = synchronized(got) { got.filter { it.what != ReadAlongService.BEAT }.map { it.what to it.data.getInt(ReadAlongService.RUN) } }
        while (ended().size < count && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        return ended()
    }

    @After
    fun cleanUp() {
        ReadAlongService.model = model
        ReadAlongService.audio = audio
        ShadowProcess.clearKilledProcesses()
    }

    @Test
    fun `a step that throws answers FAILED at once with its run, and the next step still runs`() {
        ReadAlongService.model = { ::emissions to AutoCloseable {} }
        ReadAlongService.audio = { path -> if (path == "bad") throw IOException("unreadable") else Part(60) }
        locate("aa", "bad")
        locate("bb", "good")
        val (service, binder) = bound()
        try {
            step(binder, 41, "aa")
            step(binder, 42, "bb")

            assertEquals(listOf(ReadAlongService.FAILED to 41, ReadAlongService.DONE to 42), ends(2))
            assertTrue(ReadAlong.greedyFile(app).isFile)
        } finally {
            service.onUnbind(Intent())
        }
    }

    @Test
    fun `a session that does not open answers each step FAILED at once, not after main's silence wait`() {
        ReadAlongService.model = { throw IllegalStateException("no session") }
        locate("aa", "good")
        val (service, binder) = bound()
        try {
            Thread.sleep(200)
            step(binder, 7, "aa")
            step(binder, 8, "aa")

            assertEquals(listOf(ReadAlongService.FAILED to 7, ReadAlongService.FAILED to 8), ends(2))
        } finally {
            service.onUnbind(Intent())
        }
    }

    @Test
    fun `unbound, it stops the step and waits for it to end, its process left running`() {
        ReadAlongService.model = { { x: FloatArray -> Thread.sleep(100); emissions(x) } to AutoCloseable {} }
        ReadAlongService.audio = { Part(600) }
        locate("aa", "good", BookText.Step.Kind.TIME)
        val (service, binder) = bound()
        step(binder, 1, "aa")
        while (synchronized(got) { got.count { it.what == ReadAlongService.BEAT } } < 3) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        val at = System.currentTimeMillis()
        service.onUnbind(Intent())

        assertTrue(System.currentTimeMillis() - at < 5_000)
        assertFalse(ShadowProcess.wasKilled(Process.myPid()))
    }

    @Test
    fun `unbound with a step that does not stop, it waits 5 s, then ends its process`() {
        ReadAlongService.model = { { x: FloatArray -> Thread.sleep(7_000); emissions(x) } to AutoCloseable {} }
        ReadAlongService.audio = { Part(600) }
        locate("aa", "good")
        val (service, binder) = bound()
        step(binder, 1, "aa")
        while (synchronized(got) { got.none { it.what == ReadAlongService.BEAT && it.arg1 == -1 } }) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        // Past the lock's beats: the model is on the step's first window.
        Thread.sleep(500)
        val at = System.currentTimeMillis()
        service.onUnbind(Intent())

        assertTrue(System.currentTimeMillis() - at >= 5_000)
        assertTrue(ShadowProcess.wasKilled(Process.myPid()))
    }
}
