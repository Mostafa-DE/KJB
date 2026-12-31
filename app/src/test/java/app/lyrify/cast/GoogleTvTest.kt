package app.lyrify.cast

import android.content.Context
import android.content.pm.PackageManager
import android.os.Looper
import app.lyrify.SHARED_SOURCE_ROOTS
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Google's Cast library in KJB: what its merged manifest brings, KJB's options for it, and that it starts only when KJB
 * asks, never on a phone without Google Play services.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GoogleTvTest {
    private val app = RuntimeEnvironment.getApplication()
    private val packages = app.packageManager

    @Test
    fun `the manifest names KJB's options, with Google's own player on the TV and no session or notification of Google's`() {
        val name = packages.getApplicationInfo(app.packageName, PackageManager.GET_META_DATA).metaData.getString(CastContext.OPTIONS_PROVIDER_CLASS_NAME_KEY)
        assertEquals(GoogleTvOptions::class.java.name, name)
        // Made as the library makes it.
        val options = (GoogleTvOptions::class.java.getDeclaredConstructor().newInstance() as OptionsProvider).getCastOptions(app)
        assertEquals("CC1AD845", options.receiverApplicationId)
        assertEquals("a media session of Google's", false, options.castMediaOptions?.mediaSessionEnabled)
        assertEquals("a notification of Google's", null, options.castMediaOptions?.notificationOptions)
        assertEquals("a connection of an earlier run taken up", false, options.resumeSavedSession)
        assertEquals("a connection lost to the Wi-Fi brought back", true, options.enableReconnectionService)
    }

    @Test
    fun `nothing of Google's starts with KJB`() {
        val providers = packages.getPackageInfo(app.packageName, PackageManager.GET_PROVIDERS or PackageManager.GET_META_DATA).providers.orEmpty().associateBy { it.name }
        assertEquals(
            setOf(STARTUP, "app.lyrify.auto.CarCovers", "app.lyrify.ui.ShareProvider", "org.jetbrains.compose.resources.AndroidContextProvider"),
            providers.keys,
        )
        assertEquals(
            setOf(
                "androidx.emoji2.text.EmojiCompatInitializer", "androidx.lifecycle.ProcessLifecycleInitializer",
                "androidx.profileinstaller.ProfileInstallerInitializer", "okhttp3.internal.platform.PlatformInitializer",
            ),
            providers.getValue(STARTUP).metaData.keySet(),
        )
    }

    @Test
    fun `the Cast library brings two parts, neither open to other apps, and no permission`() {
        val merged = packages.getPackageInfo(
            app.packageName,
            PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_PERMISSIONS,
        )
        val parts = merged.activities.orEmpty().toList() + merged.services.orEmpty() + merged.receivers.orEmpty()
        assertEquals(
            mapOf("com.google.android.gms.cast.framework.ReconnectionService" to false, "com.google.android.gms.cast.framework.media.MediaIntentReceiver" to false),
            parts.filter { it.name.startsWith("com.google.android.gms.cast.") || it.name.startsWith("androidx.mediarouter.") }.associate { it.name to it.exported },
        )
        val own = Regex("""<uses-permission android:name="([^"]+)"""").findAll(File("src/main/AndroidManifest.xml").readText()).map { it.groupValues[1] }.toSet()
        assertEquals(
            "what KJB's own manifest doesn't ask for: WorkManager's and Firebase's",
            setOf("android.permission.RECEIVE_BOOT_COMPLETED", "com.google.android.c2dm.permission.RECEIVE"),
            merged.requestedPermissions.orEmpty().filterNot { it.startsWith("app.lyrify.") }.toSet() - own,
        )
    }

    @Test
    @Config(shadows = [Play::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `on a phone without Google Play services, or with old or disabled ones, Google's library is not asked to start`() {
        for (services in listOf(
            ConnectionResult.SERVICE_MISSING, ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED, ConnectionResult.SERVICE_DISABLED,
            ConnectionResult.SERVICE_INVALID, ConnectionResult.SERVICE_UPDATING,
        )) {
            Play.services = services
            var starts = 0
            assertEquals("Google Play services: $services", asked { googleCast(app) { starts++; TaskCompletionSource<CastContext>().task } })
            assertEquals("starts with $services", 0, starts)
        }
    }

    @Test
    @Config(shadows = [Play::class], instrumentedPackages = ["com.google.android.gms.common"])
    fun `with Google Play services it is started, and a start that throws, fails or never ends is told in the log and gives none`() {
        Play.services = ConnectionResult.SUCCESS
        // Without the options' name in the manifest Google's own start throws (CastContext's reference), so one tried shows.
        shadowOf(packages).getInternalMutablePackageInfo(app.packageName).applicationInfo!!.metaData.remove(CastContext.OPTIONS_PROVIDER_CLASS_NAME_KEY)
        assertEquals("IllegalStateException", asked { googleCast(app) })
        assertEquals("IOException", asked { googleCast(app) { Tasks.forException(IOException("made up")) } })
        assertEquals("off the main thread", IllegalStateException::class.java, runBlocking(Dispatchers.IO) { runCatching { googleCast(app) } }.exceptionOrNull()?.javaClass)
        assertEquals("no answer in 10000 ms", asked(afterS = 10) { googleCast(app) { TaskCompletionSource<CastContext>().task } })
    }

    @Test
    fun `one file of KJB's names Google's library`() {
        val naming = (listOf("src/main/java", "src/debug/java") + SHARED_SOURCE_ROOTS).flatMap { root ->
            File(root).walkTopDown().filter { it.extension == "kt" && "com.google.android.gms.cast" in it.readText() }.map { it.name }
        }
        assertEquals(listOf("GoogleTv.kt"), naming)
    }

    @Test
    fun `Google's library is started from no place yet, and never as KJB starts`() {
        val calls = (listOf("src/main/java", "src/debug/java") + SHARED_SOURCE_ROOTS).flatMap { root ->
            File(root).walkTopDown().filter { it.extension == "kt" }.flatMap { file -> Regex("(?<!fun )\\bgoogleCast\\(").findAll(file.readText()).map { file.name } }
        }
        assertEquals(emptyList<String>(), calls)
        assertEquals("KJB's own start names casting", false, "app.lyrify.cast" in File("src/main/java/app/lyrify/Lyrify.kt").readText())
    }

    /** Why [ask] gave none, as its one line in the log says it, [afterS] seconds later. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun asked(afterS: Long = 0, ask: suspend () -> CastContext?): String {
        ShadowLog.clear()
        val answer = CoroutineScope(Dispatchers.Main.immediate).async { ask() }
        shadowOf(Looper.getMainLooper()).idleFor(afterS, TimeUnit.SECONDS)
        assertEquals("answered", true, answer.isCompleted)
        assertEquals("thrown", null, answer.getCompletionExceptionOrNull())
        assertEquals(null, answer.getCompleted())
        val lines = ShadowLog.getLogs().map { it.msg }.filter { it.startsWith("cast: ") }
        assertEquals("lines in the log: $lines", 1, lines.size)
        return lines.single().substringAfter("cast: Google's library did not start (").removeSuffix(")")
    }

    /** Google Play services on the phone, as [services] says. */
    @Implements(GoogleApiAvailability::class)
    class Play {
        @Implementation
        fun isGooglePlayServicesAvailable(@Suppress("UNUSED_PARAMETER") context: Context): Int = services

        companion object {
            var services = ConnectionResult.SUCCESS
        }
    }

    private companion object {
        const val STARTUP = "androidx.startup.InitializationProvider"
    }
}
