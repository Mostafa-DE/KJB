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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Main's binding of `:readalong` against a fake service: the job file holds the step before the service hears it, each
 * beat and slice comes back, and a step ends with DONE; a reply for another step's run is dropped, never saved; a service
 * silent for the no-progress bound, or gone, fails it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadAlongPortTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val name = ComponentName(app, ReadAlongService::class.java)
    private val job = ReadAlongJob("ab", "hash", listOf("part"), listOf(600_000L), 0, List(5) { "W$it" }, listOf(5), step = JobStep(BookText.Step.Kind.TIME, 0, 0, 5))
    private val heard = mutableListOf<JobStep?>()
    private val slices = mutableListOf<BookTiming.Slice>()

    /** A `:readalong` that answers each STEP with [replies] for its run, or [other] runs, after reading the step from the book's job file. */
    private fun serve(vararg replies: Message, other: Int = 0) {
        val service = Messenger(Handler(Looper.getMainLooper()) { message ->
            if (message.what == ReadAlongService.STEP) {
                heard += message.data.getString(ReadAlongService.BOOK)?.let { ReadAlong.readJob(app, it) }?.step
                replies.forEach { message.replyTo.send(Message.obtain(it).apply { data = Bundle(it.data).apply { putInt(ReadAlongService.RUN, message.arg1 + other) } }) }
            }
            true
        })
        shadowOf(app).setComponentNameAndServiceForBindService(name, service.binder)
    }

    private fun hand(port: ReadAlongPort): Boolean {
        assertTrue(port.bind())
        val step = CoroutineScope(Dispatchers.IO).async { port.hand(job) { slices += it } }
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
    fun `a step goes through the job file, its beats and slices come back, and DONE ends it`() {
        val slice = Message.obtain(null, ReadAlongService.SLICE, 40, 4).apply { data = Bundle().apply { putIntArray(ReadAlongService.TIMES, intArrayOf(3, 10, 20)) } }
        serve(Message.obtain(null, ReadAlongService.BEAT, 7, 0), slice, Message.obtain(null, ReadAlongService.DONE))
        val beats = mutableListOf<Int>()
        assertTrue(hand(ReadAlongPort(app) { beats += it }))
        assertEquals(listOf(job.step), heard)
        assertEquals(listOf(7), beats)
        assertEquals(listOf(BookTiming.Slice(mapOf(3 to BookTiming.WordTime(10, 20)), BookTiming.Cursor(40, 4))), slices)
    }

    @Test
    fun `replies for another step's run are dropped, never saved`() {
        val slice = Message.obtain(null, ReadAlongService.SLICE, 40, 4).apply { data = Bundle().apply { putIntArray(ReadAlongService.TIMES, intArrayOf(3, 10, 20)) } }
        serve(slice, Message.obtain(null, ReadAlongService.DONE), other = 1)
        assertFalse(hand(ReadAlongPort(app, silentMs = 300) {}))
        assertEquals(emptyList<BookTiming.Slice>(), slices)
    }

    @Test
    fun `a step with no word from the service for the no-progress bound fails`() {
        serve()
        assertFalse(hand(ReadAlongPort(app, silentMs = 300) {}))
        assertEquals(listOf(job.step), heard)
    }

    @Test
    fun `a step whose service process dies fails`() {
        serve(Message.obtain(null, ReadAlongService.BEAT, 1, 0))
        lateinit var port: ReadAlongPort
        port = ReadAlongPort(app, silentMs = 10_000) { port.onServiceDisconnected(name) }
        assertFalse(hand(port))
    }
}
