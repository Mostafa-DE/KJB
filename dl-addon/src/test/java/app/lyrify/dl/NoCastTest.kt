package app.lyrify.dl

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Google's Cast library is KJB's alone (app/, cast/GoogleTv.kt): the add-on's GPL programs give no permission to be
 * combined with it. Read from what the add-on is built with, its libraries' own libraries too.
 */
class NoCastTest {
    @Test
    fun `the add-on is built without Google's Cast library, Play services and MediaRouter`() {
        val google = listOf(
            "com/google/android/gms/cast/framework/CastContext.class", "com/google/android/gms/cast/CastMediaControlIntent.class",
            "com/google/android/gms/common/GoogleApiAvailability.class", "androidx/mediarouter/media/MediaRouter.class",
        )
        assertEquals(emptyList<String>(), google.filter { javaClass.classLoader!!.getResource(it) != null })
    }
}
