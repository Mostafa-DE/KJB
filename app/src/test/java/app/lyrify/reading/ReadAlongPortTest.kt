package app.lyrify.reading

import android.app.Application
import android.content.ComponentName
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import androidx.test.core.app.ApplicationProvider
import app.lyrify.ai.BookText
import app.lyrify.ai.BookTiming
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Main's binding of `:readalong` against a fake service: the job file holds the step before the service hears it, each
 * beat and slice comes back, and a step ends with DONE, the frame its decode reached and the audio's end; a reply for
 * another step's run is dropped, never saved, and the step's own still ends it; a service silent for the no-progress
 * bound, or gone, gives null, as does a slice whose save is refused (council r3), the step's later replies not taken.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadAlongPortTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val name = ComponentName(app, ReadAlongService::class.java)
    private val job = ReadAlongJob("ab", "hash", listOf("part"), listOf(600_000L), 0, List(5) { "W$it" }, listOf(5), step = JobStep(BookText.Step.Kind.TIME, 0, 0, 5))
    private val heard = mutableListOf<JobStep?>()
    private val slices = mutableListOf<BookTiming.Slice>()

    /** A `:readalong` that answers each STEP with [replies] for its run, or [other] runs, then [then] for its run, after reading the step from the book's job file. */
    private fun serve(vararg replies: Message, other: Int = 0, then: List<Message> = emptyList()) {
        val service = Messenger(Handler(Looper.getMainLooper()) { message ->
            if (message.what == ReadAlongService.STEP) {
                heard += message.data.getString(ReadAlongService.BOOK)?.let { ReadAlong.readJob(app, it) }?.step
                replies.forEach { message.replyTo.send(Message.obtain(it).apply { data = Bundle(it.data).apply { putInt(ReadAlongService.RUN, message.arg1 + other) } }) }
                then.forEach { message.replyTo.send(Message.obtain(it).apply { data = Bundle(it.data).apply { putInt(ReadAlongService.RUN, message.arg1) } }) }
            }
            true
        })
        shadowOf(app).setComponentNameAndServiceForBindService(name, service.binder)
    }

    private fun hand(port: ReadAlongPort, keep: Boolean = true): Handed? {
        assertTrue(port.bind())
        val step = CoroutineScope(Dispatchers.IO).async { port.hand(job) { slices += it; keep } }
        val deadline = System.currentTimeMillis() + 15_000
        while (!step.isCompleted) {
            if (System.currentTimeMillis() > deadline) {
                step.cancel()
                fail("the step did not end")
            }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        port.close()
        return runBlocking { step.await() }
    }

    @Test
    fun `a step goes through the job file, its beats and slices come back, the part's last marked, and DONE ends it`() {
        val slice = Message.obtain(null, ReadAlongService.SLICE, 40, 4).apply {
            data = Bundle().apply {
                putIntArray(ReadAlongService.TIMES, intArrayOf(3, 10, 20))
                putBoolean(ReadAlongService.FINAL, true)
            }
        }
        serve(Message.obtain(null, ReadAlongService.BEAT, 7, 0), slice, Message.obtain(null, ReadAlongService.DONE, 30_001, 1))
        val beats = mutableListOf<Int>()
        assertEquals(Handed(ReadAlongService.DONE, 30_001, true), hand(ReadAlongPort(app) { beats += it }))
        assertEquals(listOf(job.step), heard)
        assertEquals(listOf(7), beats)
        assertEquals(listOf(BookTiming.Slice(mapOf(3 to BookTiming.WordTime(10, 20)), BookTiming.Cursor(40, 4), final = true)), slices)
    }

    @Test
    fun `replies for another step's run are dropped, never saved, and the step's own are applied`() {
        val slice = Message.obtain(null, ReadAlongService.SLICE, 40, 4).apply { data = Bundle().apply { putIntArray(ReadAlongService.TIMES, intArrayOf(3, 10, 20)) } }
        val own = Message.obtain(null, ReadAlongService.SLICE, 50, 5).apply { data = Bundle().apply { putIntArray(ReadAlongService.TIMES, intArrayOf(4, 30, 40)) } }
        serve(slice, Message.obtain(null, ReadAlongService.FAILED), other = 1, then = listOf(own, Message.obtain(null, ReadAlongService.DONE, 900, 0)))
        assertEquals(Handed(ReadAlongService.DONE, 900, false), hand(ReadAlongPort(app, silentMs = 3_000) {}))
        assertEquals(listOf(BookTiming.Slice(mapOf(4 to BookTiming.WordTime(30, 40)), BookTiming.Cursor(50, 5))), slices)
    }

    @Test
    fun `a slice whose save is refused ends the step there, its later replies not taken`() {
        val slice = Message.obtain(null, ReadAlongService.SLICE, 40, 4).apply { data = Bundle().apply { putIntArray(ReadAlongService.TIMES, intArrayOf(3, 10, 20)) } }
        val later = Message.obtain(null, ReadAlongService.SLICE, 50, 5).apply { data = Bundle().apply { putIntArray(ReadAlongService.TIMES, intArrayOf(4, 30, 40)) } }
        serve(slice, later, Message.obtain(null, ReadAlongService.DONE, 900, 1))
        assertNull(hand(ReadAlongPort(app, silentMs = 3_000) {}, keep = false))
        assertEquals(listOf(BookTiming.Slice(mapOf(3 to BookTiming.WordTime(10, 20)), BookTiming.Cursor(40, 4))), slices)
    }

    @Test
    fun `a step with no word from the service for the no-progress bound fails`() {
        serve()
        assertNull(hand(ReadAlongPort(app, silentMs = 300) {}))
        assertEquals(listOf(job.step), heard)
    }

    @Test
    fun `a step whose service process dies fails`() {
        serve(Message.obtain(null, ReadAlongService.BEAT, 1, 0))
        lateinit var port: ReadAlongPort
        port = ReadAlongPort(app, silentMs = 10_000) { port.onServiceDisconnected(name) }
        assertNull(hand(port))
    }
}
