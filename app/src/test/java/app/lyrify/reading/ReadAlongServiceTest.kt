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
import app.lyrify.sound.ModelLock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.util.Collections
import kotlin.math.ln
import kotlin.math.min
import kotlin.concurrent.thread
import kotlin.math.sin

/**
 * `:readalong`'s service with a fake model and audio: each reply carries the run of the step it answers; a step that
 * throws answers FAILED at once and the next still runs; a session that never opens answers each step MODEL at once (r3);
 * unbound, it waits up to 5 s for the step to stop, then ends its process. Council r2: while another holder has the
 * model lock it beats to the step waiting, with its run, and past its bound answers BUSY with no kill; bound again after
 * an unbind it serves steps; DONE carries the frame its decode reached and the audio's end.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadAlongServiceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val model = ReadAlongService.model
    private val audio = ReadAlongService.audio
    private val lockBeatMs = ReadAlongService.lockBeatMs
    private val lockWaitMs = ReadAlongService.lockWaitMs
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

    /** The model lock held by another holder (the AI night) until [free] completes. */
    private fun heldElsewhere(free: CompletableDeferred<Unit>): CompletableDeferred<Unit> {
        val holding = CompletableDeferred<Unit>()
        thread { runBlocking { ModelLock.of(app).holding(wait = true) { holding.complete(Unit); runBlocking { free.await() } } } }
        runBlocking { holding.await() }
        return holding
    }

    @After
    fun cleanUp() {
        ReadAlongService.model = model
        ReadAlongService.audio = audio
        ReadAlongService.lockBeatMs = lockBeatMs
        ReadAlongService.lockWaitMs = lockWaitMs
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
            // Each book's greedy words in a file of its own (r3 S7).
            assertEquals(listOf(false, true), listOf("aa", "bb").map { ReadAlong.greedyFile(app, it).isFile })
        } finally {
            service.onUnbind(Intent())
        }
    }

    @Test
    fun `a session that does not open answers each step MODEL at once, not after main's silence wait`() {
        ReadAlongService.model = { throw IllegalStateException("no session") }
        locate("aa", "good")
        val (service, binder) = bound()
        try {
            Thread.sleep(200)
            step(binder, 7, "aa")
            step(binder, 8, "aa")

            assertEquals(listOf(ReadAlongService.MODEL to 7, ReadAlongService.MODEL to 8), ends(2))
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

    @Test
    fun `while another holder has the model lock past main's silence bound, it beats to the step waiting, then runs it`() {
        ReadAlongService.model = { ::emissions to AutoCloseable {} }
        ReadAlongService.audio = { Part(60) }
        ReadAlongService.lockBeatMs = 50
        val free = CompletableDeferred<Unit>()
        heldElsewhere(free)
        locate("aa", "good")
        val (service, binder) = bound()
        try {
            step(binder, 9, "aa")
            val until = System.currentTimeMillis() + 10_000
            fun waitBeats() = synchronized(got) { got.count { it.what == ReadAlongService.BEAT && it.arg1 == -1 && it.data.getInt(ReadAlongService.RUN) == 9 } }
            while (waitBeats() < 5 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertTrue("beats ${waitBeats()}", waitBeats() >= 5)
            assertEquals(emptyList<Pair<Int, Int>>(), ends(0))
            free.complete(Unit)

            assertEquals(listOf(ReadAlongService.DONE to 9), ends(1))
        } finally {
            free.complete(Unit)
            service.onUnbind(Intent())
        }
    }

    @Test
    fun `a lock not had within its bound answers BUSY, and unbound it ends with no kill`() {
        ReadAlongService.model = { ::emissions to AutoCloseable {} }
        ReadAlongService.lockBeatMs = 50
        ReadAlongService.lockWaitMs = 400
        val free = CompletableDeferred<Unit>()
        heldElsewhere(free)
        locate("aa", "good")
        val (service, binder) = bound()
        try {
            step(binder, 3, "aa")

            assertEquals(listOf(ReadAlongService.BUSY to 3), ends(1))
            step(binder, 4, "aa")
            assertEquals(listOf(ReadAlongService.BUSY to 3, ReadAlongService.BUSY to 4), ends(2))
        } finally {
            free.complete(Unit)
            service.onUnbind(Intent())
        }
        assertFalse(ShadowProcess.wasKilled(Process.myPid()))
    }

    @Test
    fun `bound again after an unbind, it serves steps again`() {
        ReadAlongService.model = { ::emissions to AutoCloseable {} }
        ReadAlongService.audio = { Part(60) }
        locate("aa", "good")
        val (service, binder) = bound()
        step(binder, 1, "aa")
        assertEquals(listOf(ReadAlongService.DONE to 1), ends(1))
        service.onUnbind(Intent())

        val again = service.onBind(Intent())
        try {
            step(again, 2, "aa")
            assertEquals(listOf(ReadAlongService.DONE to 1, ReadAlongService.DONE to 2), ends(2))
        } finally {
            service.onUnbind(Intent())
        }
    }

    @Test
    fun `DONE carries the frame the decode reached, and 1 only where the part's audio ended, whose last slice says so`() {
        ReadAlongService.model = { ::emissions to AutoCloseable {} }
        ReadAlongService.audio = { path -> Part(if (path == "short") 40 else 600) }
        fun timing(book: String, path: String, until: Int) =
            ReadAlong.writeJob(app, ReadAlongJob(book, "hash", listOf(path), listOf(0L), 0, words, listOf(words.size), starts = mapOf(0 to 0), step = JobStep(BookText.Step.Kind.TIME, 0, 0, words.size, until)))
        timing("aa", "short", Int.MAX_VALUE)
        timing("bb", "long", 5_000)
        val (service, binder) = bound()
        try {
            fun done() = synchronized(got) { got.filter { it.what == ReadAlongService.DONE }.map { it.arg1 to it.arg2 } }
            step(binder, 1, "aa")
            step(binder, 2, "bb")
            val until = System.currentTimeMillis() + 30_000
            while (done().size < 2 && System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            val done = done()

            assertEquals(1, done[0].second)
            assertTrue("short part reached ${done[0].first}", done[0].first in 1_900..2_000)
            assertEquals(0, done[1].second)
            assertTrue("long part reached ${done[1].first}", done[1].first in 5_000..5_001)
            val finals = synchronized(got) { got.filter { it.what == ReadAlongService.SLICE }.groupBy({ it.data.getInt(ReadAlongService.RUN) }, { it.data.getBoolean(ReadAlongService.FINAL) }) }
            assertEquals(true, finals.getValue(1).last())
            assertEquals(listOf(false), finals.getValue(2).distinct())
        } finally {
            service.onUnbind(Intent())
        }
    }
}
