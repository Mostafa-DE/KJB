package app.lyrify.cast

import android.content.pm.PackageManager
import app.lyrify.SHARED_SOURCE_ROOTS
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * Google's Cast library in KJB: what its merged manifest brings, KJB's options for it, and that it starts only when KJB
 * asks, never on a phone without Google Play services, as Robolectric's is.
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
    fun `on a phone without Google Play services Google's library is not asked to start`() {
        assertNotEquals(ConnectionResult.SUCCESS, GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(app))
        // Without the options' name in the manifest every start throws (CastContext's reference), so one tried would show.
        shadowOf(packages).getInternalMutablePackageInfo(app.packageName).applicationInfo!!.metaData.remove(CastContext.OPTIONS_PROVIDER_CLASS_NAME_KEY)
        val asked = runCatching { runBlocking { withTimeout(10_000) { googleCast(app) } } }
        assertEquals("a start tried", null, asked.exceptionOrNull())
        assertEquals(null, asked.getOrNull())
    }

    @Test
    fun `one file of KJB's names Google's library`() {
        val naming = (listOf("src/main/java", "src/debug/java") + SHARED_SOURCE_ROOTS).flatMap { root ->
            File(root).walkTopDown().filter { it.extension == "kt" && "com.google.android.gms.cast" in it.readText() }.map { it.name }
        }
        assertEquals(listOf("GoogleTv.kt"), naming)
    }

    private companion object {
        const val STARTUP = "androidx.startup.InitializationProvider"
    }
}
