package app.lyrify

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.cancelChildren
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.internal.ClassTracker
import org.robolectric.internal.ShadowProvider
import java.lang.ref.WeakReference

/**
 * What the app started on Lyrify.background ends with each Robolectric test, or it would keep every test's application in memory.
 * It brings no shadows: Robolectric finds it through META-INF/services and resets it after each test, in the test's own class loader.
 */
class EndsBackgroundWork : ShadowProvider {
    override fun reset(classTracker: ClassTracker) = Lyrify.background.coroutineContext.cancelChildren()

    override fun getProvidedPackageNames(): Array<String> = emptyArray()

    override fun getShadows(): Collection<Map.Entry<String, String>> = emptyList()
}

/** A few objects made once per process keep the application they were made with; without [EndsBackgroundWork] all are kept. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35])
class FinishedTestsTest(private val start: Int) {
    @Test
    fun theApplicationsOfFinishedTestsAreLetGo() {
        if (start == STARTS) {
            assertEquals("run the whole class", STARTS - 1, finished.size)
            val until = System.nanoTime() + 20_000_000_000
            while (held() > STARTS / 2 && System.nanoTime() < until) {
                System.gc()
                Thread.sleep(50)
            }
            assertTrue("${held()} of ${finished.size} finished tests' applications are still held", held() <= STARTS / 2)
        }
        finished += WeakReference(ApplicationProvider.getApplicationContext())
    }

    companion object {
        private const val STARTS = 8
        private val finished = mutableListOf<WeakReference<Application>>()

        private fun held() = finished.count { it.get() != null }

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "start {0}")
        fun starts() = (1..STARTS).toList()
    }
}
