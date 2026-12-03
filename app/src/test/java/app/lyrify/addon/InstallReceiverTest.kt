package app.lyrify.addon

import android.content.Context
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Install sessions on the phone's installer (Robolectric's), as KJB leaves them behind or waits on them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InstallReceiverTest {
    private val installer: PackageInstaller = ApplicationProvider.getApplicationContext<Context>().packageManager.packageInstaller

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

    private companion object {
        val ADDON = KjbAddons.AI.packageName
        val DOWNLOADS = KjbAddons.DOWNLOADS.packageName
    }
}
