package app.lyrify.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.lyrify.huddle.Arrival
import app.lyrify.huddle.FileSeal
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.random.Random

/**
 * A song file still arriving, as the player reads it (spec 3.5): `kjbfile://<fileId>` through KJB's data source, which
 * Media3's own routes to it for that scheme and to its file source for a file; a record not here yet waits, asked for
 * first, and one that never comes is an IOException Media3 retries. Made-up bytes only. Plays nothing and starts no screen.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class ReceivedFilesDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.cacheDir, "received-test")
    private val bytes = Random(1).nextBytes(3 * FileSeal.RECORD_BYTES + 99)

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun arrival(waitMs: Long = 5_000) = Arrival(File(dir.apply { mkdirs() }, "f.mp3"), bytes.size.toLong(), keep = true, waitMs = waitMs)

    private fun Arrival.put(record: Int) = put(record, bytes.copyOfRange(record * FileSeal.RECORD_BYTES, minOf(bytes.size, (record + 1) * FileSeal.RECORD_BYTES)))

    @Test
    fun aPartialFileReadsWhereItIsHereAndWaitsForTheRest() {
        val arrival = arrival().apply {
            put(0)
            put(2)
        }
        val source = DefaultDataSource.Factory(context, ReceivedFileDataSource.Factory { id -> arrival.takeIf { id == "F1" } }).createDataSource()
        assertEquals(bytes.size - 10L, source.open(DataSpec.Builder().setUri(Uri.parse("kjbfile://F1")).setPosition(10).build()))
        val first = ByteArray(100)
        assertEquals(100, source.read(first, 0, 100))
        assertArrayEquals(bytes.copyOfRange(10, 110), first)
        source.close()

        val got = AtomicReference<ByteArray?>()
        val reader = thread {
            val later = DefaultDataSource.Factory(context, ReceivedFileDataSource.Factory { arrival }).createDataSource()
            later.open(DataSpec.Builder().setUri(Uri.parse("kjbfile://F1")).setPosition(FileSeal.RECORD_BYTES + 1L).build())
            got.set(ByteArray(32).also { later.read(it, 0, 32) })
            later.close()
        }
        Thread.sleep(300)
        assertNull("record 1 is not here yet", got.get())
        assertEquals("asked for first", 1, arrival.next())
        arrival.put(1)
        reader.join(5_000)
        assertArrayEquals(bytes.copyOfRange(FileSeal.RECORD_BYTES + 1, FileSeal.RECORD_BYTES + 33), got.get())
    }

    @Test
    fun theEndReadsAsTheEndAndAFileStillGoesToMedia3sOwnSource() {
        val arrival = arrival().apply { (0..3).forEach { put(it) } }
        val source = DefaultDataSource.Factory(context, ReceivedFileDataSource.Factory { arrival }).createDataSource()
        source.open(DataSpec.Builder().setUri(Uri.parse("kjbfile://F1")).setPosition(bytes.size - 5L).build())
        assertEquals(5, source.read(ByteArray(10), 0, 10))
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(10), 0, 10))
        source.close()

        val plain = File(dir, "plain.mp3").apply { writeBytes(bytes) }
        val file = DefaultDataSource.Factory(context, ReceivedFileDataSource.Factory { error("not asked") }).createDataSource()
        assertEquals(bytes.size.toLong(), file.open(DataSpec(Uri.fromFile(plain))))
        file.close()
    }

    @Test
    fun aRecordThatNeverComesOrAFileNotKnownIsAnIOException() {
        val source = DefaultDataSource.Factory(context, ReceivedFileDataSource.Factory { id -> arrival(waitMs = 200).takeIf { id == "F1" } }).createDataSource()
        source.open(DataSpec(Uri.parse("kjbfile://F1")))
        assertTrue(runCatching { source.read(ByteArray(10), 0, 10) }.exceptionOrNull() is IOException)
        source.close()
        assertTrue(runCatching { source.open(DataSpec(Uri.parse("kjbfile://F2"))) }.exceptionOrNull() is IOException)
    }
}
