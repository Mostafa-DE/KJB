package app.lyrify.addon

import android.content.Context
import android.content.pm.PackageInstaller
import android.os.storage.StorageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.io.IOException
import java.util.UUID

/** What an install asks of the phone (Robolectric's): its installer's sessions, as KJB leaves them or waits on them, and room. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InstallReceiverTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val installer: PackageInstaller = context.packageManager.packageInstaller

    private fun session(packageName: String): Int =
        installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(packageName) })

    @Test
    fun `a new install abandons the sessions a killed KJB left for that package, not one it waits on or another package's`() {
        val left = session(ADDON)
        val waitedOn = session(ADDON)
        val other = session(DOWNLOADS)
        InstallReceiver.expect(waitedOn, InstallTarget.Addon(KjbAddons.AI))
        try {
            InstallReceiver.abandonLeftBehind(installer, ADDON)

            assertEquals("$left abandoned", setOf(waitedOn, other), installer.mySessions.map { it.sessionId }.toSet())
        } finally {
            InstallReceiver.forget(waitedOn)
        }
    }

    @Test
    @Config(shadows = [InstallerRoom::class])
    fun `room is the installer's own measure, reserve taken off, and a folder Android cannot measure leaves it to Android`() {
        InstallerRoom.allocatable = 100L * 1024 * 1024
        ShadowStatFs.registerStats(context.cacheDir, 1_000_000, 1_000_000, 1_000_000)

        assertEquals(false, noRoomFor(context, context.cacheDir, 99L * 1024 * 1024))
        assertEquals(true, noRoomFor(context, context.cacheDir, 101L * 1024 * 1024))
        assertEquals(false, noRoomFor(context, File(context.cacheDir, "gone/kjb-update"), 101L * 1024 * 1024))
    }

    @Test
    @Config(shadows = [InstallerRoom::class])
    fun `cache Android may clear is no room for the install, the APK waiting in KJB's cache is some of it`() {
        // Grok's review of c6fix round 2: clearing cache for the session can delete the downloaded APK itself.
        InstallerRoom.allocatable = 500L * 1024 * 1024
        ShadowStatFs.registerStats(context.cacheDir, 1_000, 100, 100)

        assertEquals(true, noRoomFor(context, context.cacheDir, 101L * 4096))
        assertEquals(false, noRoomFor(context, context.cacheDir, 99L * 4096))
    }

    private companion object {
        val ADDON = KjbAddons.AI.packageName
        val DOWNLOADS = KjbAddons.DOWNLOADS.packageName
    }
}

/** Android's StorageManager with a made-up allocatable room: Robolectric's own cannot measure a path. */
@Implements(StorageManager::class)
class InstallerRoom {
    @Implementation
    fun getUuidForPath(path: File): UUID = if (path.exists()) StorageManager.UUID_DEFAULT else throw IOException("not mounted")

    @Implementation
    fun getAllocatableBytes(@Suppress("UNUSED_PARAMETER") uuid: UUID): Long = allocatable

    companion object {
        var allocatable = 0L
    }
}
