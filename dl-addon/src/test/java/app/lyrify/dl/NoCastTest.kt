package app.lyrify.dl

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Google's Cast library is KJB's alone (app/, cast/GoogleTv.kt): the add-on's GPL programs give no permission to be
 * combined with it. Read from what the add-on is built with, its libraries' own libraries too.
 */
class NoCastTest {
    @Test
    fun `the add-on is built without Google's Cast library, Play services and MediaRouter`() {
        val google = listOf(
            "com/google/android/gms/cast/framework/CastContext.class", "com/google/android/gms/cast/CastMediaControlIntent.class",
            "com/google/android/gms/common/GoogleApiAvailability.class", "com/google/android/gms/common/ConnectionResult.class",
            "com/google/android/gms/tasks/Task.class", "androidx/mediarouter/media/MediaRouter.class",
        )
        val own = "com/yausername/youtubedl_android/YoutubeDL.class"
        assertEquals("only what it is built with", listOf(own), (google + own).filter { javaClass.classLoader!!.getResource(it) != null })
    }

    @Test
    fun `no build of the add-on alone has a library this test isn't built with`() {
        val asked = Regex("""(?m)^\s*(\w+)\((?:project|libs|platform|files|")""").findAll(File("build.gradle.kts").readText().substringAfter("\ndependencies {")).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("implementation", "testImplementation", "androidTestImplementation"), asked)
    }
}
