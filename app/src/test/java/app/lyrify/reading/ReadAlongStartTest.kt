package app.lyrify.reading

import android.app.Application
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.lyrify.BuildConfig
import app.lyrify.overnight.AiLyrics
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI

/**
 * Read-along's run policy: the user-started run starts only with the model here and the battery not low, in the service
 * type of the phone's Android; with no model it starts the download and waits, and a release without the model fails
 * that download cleanly; the system's time limit stops the run and writes the cap marker the AI shares. Read-along is on
 * in debug builds only until the held-out accuracy run passes: off, nothing starts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadAlongStartTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun battery(low: Boolean, plugged: Int = 0) =
        app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_BATTERY_LOW, low).putExtra(BatteryManager.EXTRA_PLUGGED, plugged))

    private fun log() = File(app.filesDir, "readalong/run.log").readLines()

    @After
    fun cleanUp() {
        ReadAlong.modelFile(app).delete()
        AiLyrics.appOpened(app)
        ReadAlong.on = BuildConfig.READ_ALONG
    }

    @Test
    fun `read-along is on in debug builds and off in release ones, the bench builds included`() {
        // nonMinifiedRelease and benchmarkRelease start from release and keep its value.
        assertEquals(BuildConfig.DEBUG, ReadAlong.on)
        val gradle = File("build.gradle.kts").readText()
        assertTrue(gradle.substringAfter("\n        debug {").substringBefore("\n        }\n").contains("buildConfigField(\"boolean\", \"READ_ALONG\", \"true\")"))
        assertTrue(gradle.substringAfter("\n        release {").substringBefore("\n        }\n").contains("buildConfigField(\"boolean\", \"READ_ALONG\", \"false\")"))
        assertEquals(2, Regex("\"READ_ALONG\"").findAll(gradle).count())
        assertTrue(File("src/main/java/app/lyrify/reading/ReadAlong.kt").readText().contains("internal var on = BuildConfig.READ_ALONG"))
    }

    @Test
    fun `with read-along off a start starts no run and fetches no model, with the model here or not`() {
        WorkManager.getInstance(app).cancelUniqueWork("readalong-models").result.get()
        ReadAlong.on = false
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        battery(low = false)
        assertFalse(ReadAlong.start(app, ShelfId("ab"), 2))
        ReadAlong.modelFile(app).delete()
        assertFalse(ReadAlong.start(app, ShelfId("ab"), 2))

        assertNull(shadowOf(app).nextStartedService)
        assertTrue(WorkManager.getInstance(app).getWorkInfosForUniqueWork("readalong-models").get().none { it.state == WorkInfo.State.ENQUEUED })
    }

    @Test
    fun `with the model here the run starts in the foreground for the book and part, and on a low battery nothing starts`() {
        ReadAlong.modelFile(app).apply { parentFile?.mkdirs() }.writeText("model")
        battery(low = true)
        ReadAlong.start(app, ShelfId("ab"), 2)
        assertNull(shadowOf(app).nextStartedService)

        battery(low = false)
        ReadAlong.start(app, ShelfId("ab"), 2)
        val started = shadowOf(app).nextStartedService
        assertEquals(ReadAlongRun::class.java.name, started?.component?.className)
        assertEquals(ShelfId("ab") to 2, ReadAlong.book(started))
    }

    @Test
    fun `with no model a start enqueues its download, starts nothing and logs that it waits for the model`() {
        battery(low = false)
        ReadAlong.start(app, ShelfId("ab"), 0)
        assertNull(shadowOf(app).nextStartedService)
        assertTrue(log().last().endsWith("read-along: waiting for the model"))
        assertEquals(1, WorkManager.getInstance(app).getWorkInfosForUniqueWork("readalong-models").get().size)
    }

    @Test
    fun `a release without the model fails its download cleanly, and the run log says the runs wait for the model`() = runBlocking {
        assertEquals(ListenableWorker.Result.failure(), ReadAlongModelsWorker.fetch(app) { NotFound(it) })
        assertFalse(ReadAlong.modelFile(app).exists())
        assertTrue(log().last(), log().last().endsWith("waiting for the model"))
    }

    @Test
    fun `the system's time limit stops the run at once and writes the cap marker the AI shares`() {
        val run = Robolectric.buildService(ReadAlongRun::class.java).create().get()
        run.onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
        assertTrue(shadowOf(run).isStoppedBySelf)
        assertTrue(AiLyrics.limitHolds(app, System.currentTimeMillis()))
        assertFalse(ReadAlong.held.value)
    }

    @Test
    fun `the run is a mediaProcessing service on Android 15`() = assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING, ReadAlong.foregroundType())

    @Test
    @Config(sdk = [34])
    fun `the run is a dataSync service before Android 15`() = assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, ReadAlong.foregroundType())

    @Test
    @Config(sdk = [30])
    fun `the charging windows read the cable on Android 11 as on 13`() = runBlocking {
        // Below 13 ContextCompat checks KJB's own signature permission, which the phone grants at install.
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        battery(low = false, plugged = BatteryManager.BATTERY_PLUGGED_AC)
        assertTrue(AiLyrics.pluggedIn(app).first())
        battery(low = false, plugged = 0)
        assertFalse(AiLyrics.pluggedIn(app).first())
    }

    /** A release with no such file. */
    private class NotFound(uri: URI) : HttpURLConnection(uri.toURL()) {
        override fun getResponseCode(): Int = HTTP_NOT_FOUND

        override fun getHeaderField(name: String?): String? = null

        override fun getInputStream(): InputStream = throw FileNotFoundException()

        override fun disconnect() = Unit

        override fun usingProxy(): Boolean = false

        override fun connect() = Unit
    }
}
