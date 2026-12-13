package app.lyrify.reading

import android.app.Application
import android.content.Intent
import android.os.BatteryManager
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Read-along's user-started run (run policy): it starts only with the model here and the battery not low. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReadAlongStartTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun battery(low: Boolean) = app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_BATTERY_LOW, low))

    @After
    fun cleanUp() {
        ReadAlong.modelFile(app).delete()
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
}
