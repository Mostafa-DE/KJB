package app.lyrify.addon

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.os.PowerManager
import android.os.Process
import android.os.storage.StorageManager
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import app.lyrify.models.Download
import app.lyrify.ui.MainActivity
import app.lyrify.update.ReleaseApk
import app.lyrify.update.SelfInstallPort
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowEnvironment
import org.robolectric.shadows.ShadowPackageInstaller
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

/** What an install asks of the phone (Robolectric's): its installer's sessions, as KJB leaves them or waits on them, and room. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InstallReceiverTest {
    /** Each test ends within this or fails: an install that waits on Android's answer for good would hang the run. */
    @get:Rule
    val timeout: Timeout = Timeout.seconds(60)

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
    fun `cache Android may clear is room for the install's copy, the APK waiting outside the cache`() {
        // Round 2 counted only free space, the APK being in the cache then; Grok's review of round 3: no longer so.
        InstallerRoom.allocatable = 500L * 1024 * 1024
        ShadowStatFs.registerStats(context.cacheDir, 1_000, 100, 100)

        assertEquals(false, noRoomFor(context, context.cacheDir, 101L * 4096))
        assertEquals(true, noRoomFor(context, context.cacheDir, 501L * 1024 * 1024))
    }

    /** An add-on and an update pinned to [APK]'s bytes, at an address the download refuses, so no test goes online. */
    private val apkSha = MessageDigest.getInstance("SHA-256").digest(APK).joinToString("") { "%02x".format(it) }
    private val addon = KjbAddons.AI.copy(apk = AddonApk("KJB-AI", OFFLINE, apkSha, APK.size.toLong()))
    private val release = ReleaseApk(OFFLINE, APK.size.toLong(), apkSha)

    /** Where each port keeps its APK, and the port. */
    private fun ports(): List<Pair<File, InstallPort>> = listOf(
        File(context.noBackupFilesDir, "ai-addon/${addon.apk.spec.name}") to AndroidInstallPort(context, addon),
        File(context.noBackupFilesDir, "kjb-update/$apkSha/KJB.apk") to SelfInstallPort(context, release),
    )

    @Test
    fun `the downloaded APK is kept where Android's low-storage cache clearing cannot reach, and what is left in the cache goes`() = runBlocking {
        // Opus's council round 3: Android clears app caches when space runs low, the APK waiting there included.
        val oldAddon = File(context.cacheDir, "ai-addon/KJB-AI-0123456789abcdef.apk").apply { parentFile!!.mkdirs(); writeText("old") }
        val oldUpdate = File(context.cacheDir, "kjb-update/${"0".repeat(64)}/KJB.apk").apply { parentFile!!.mkdirs(); writeText("old") }
        val otherRelease = File(context.noBackupFilesDir, "kjb-update/${"1".repeat(64)}").apply { mkdirs() }
        val otherPin = File(context.noBackupFilesDir, "ai-addon/KJB-AI-fedcba9876543210.apk").apply { parentFile!!.mkdirs(); writeText("old") }
        for ((apk, port) in ports()) {
            apk.parentFile!!.mkdirs()
            apk.writeBytes(APK)

            assertEquals(apk.path, Download.Done, port.download { _, _ -> })
        }
        assertEquals(listOf(false, false, false, false), listOf(oldAddon, oldUpdate, otherRelease, otherPin).map { it.exists() })
        assertEquals(listOf(false, false), listOf("ai-addon", "kjb-update").map { File(context.cacheDir, it).exists() })
    }

    @Test
    @Config(shadows = [InstallerRoom::class])
    fun `an APK download that the install would find no room for fails before it starts, by the installer's measure`() = runBlocking {
        // Opus's council round 3: plain free space let the APK download and the install then say there was no room.
        InstallerRoom.allocatable = APK.size * 2L - 1
        for ((apk, port) in ports()) {
            ShadowStatFs.registerStats(apk.parentFile!!, 1_000_000, 1_000_000, 1_000_000)

            assertEquals(apk.path, Download.Interrupted("not enough free space: ${APK.size * 2L} bytes needed", noRoom = true), port.download { _, _ -> })
        }

        // Grok's review of round 3: the download itself needs free space, the install's copy may come from cache cleared.
        InstallerRoom.allocatable = 500L * 1024 * 1024
        for ((apk, port) in ports()) {
            ShadowStatFs.registerStats(apk.parentFile!!, 1_000, 0, 0)
            assertEquals(apk.path, Download.Interrupted("not enough free space: ${APK.size * 2L} bytes needed", noRoom = true), port.download { _, _ -> })

            ShadowStatFs.registerStats(apk.parentFile!!, 1_000, 1, 1)
            assertEquals(apk.path, Download.Failed("${apk.name}: not an allowed address"), port.download { _, _ -> })
        }
    }

    @Test
    @Config(shadows = [ApkClearedOnWrite::class])
    fun `the APK is open before the install session takes its room, so Android clearing space then cannot take it from the copy`() = runBlocking {
        // Opus's council round 3: the session's room can come from deleting the APK that is still to be copied.
        for ((apk, port) in ports()) {
            apk.parentFile!!.mkdirs()
            apk.writeBytes(APK)
            ApkClearedOnWrite.apk = apk
            val copied = CompletableDeferred<Unit>()
            val install = async(Dispatchers.IO) { port.install { copied.complete(Unit).let { false } } }
            try {
                withTimeout(10_000) { select { copied.onAwait {}; install.onAwait {} } }

                assertTrue("${apk.path}: copied whole, then asked to commit (${install.isCompleted})", copied.isCompleted)
                assertFalse(apk.exists())
            } finally {
                install.cancelAndJoin()
            }
        }
    }

    @Test
    fun `Android's dialog asked for while KJB is not in front starts once KJB is back, one shown before only on Try again`() {
        // Opus's council round 3: with no Cancel once committed, a dialog that is not on screen held the sheet 10 minutes.
        installerOnPhone(context)
        val started = shadowOf(context as Application)
        val session = session(ADDON)
        InstallReceiver.expect(session, InstallTarget.Addon(KjbAddons.AI))
        try {
            inFront(context, false)
            InstallReceiver().onReceive(context, asking(session))
            assertNull("Android would not show it", started.nextStartedActivity)

            inFront(context, true)
            InstallReceiver.back(context)
            assertEquals(session, started.nextStartedActivity?.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1))
            InstallReceiver.back(context)
            assertNull("once", started.nextStartedActivity)

            // Lead's call, round 3: a return never starts a shown dialog by itself, Try again does.
            InstallReceiver.left()
            InstallReceiver.back(context)
            assertNull("never by itself", started.nextStartedActivity)
            assertEquals(true, InstallReceiver.unanswered(InstallTarget.Addon(KjbAddons.AI)))
            InstallReceiver.askAgain(context, InstallTarget.Addon(KjbAddons.AI))
            assertEquals(PHONE_INSTALLER, started.nextStartedActivity?.`package`)
        } finally {
            InstallReceiver.forget(session)
        }
    }

    private companion object {
        val ADDON = KjbAddons.AI.packageName
        val DOWNLOADS = KjbAddons.DOWNLOADS.packageName
        const val OFFLINE = "https://example.invalid/KJB.apk"
        val APK = ByteArray(4_096) { it.toByte() }
    }
}

/** KJB itself (its activity, made again by Android) leaving Android's install dialog and coming back to it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InstallDialogReturnTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val installer: PackageInstaller = context.packageManager.packageInstaller

    private fun session(packageName: String): Int =
        installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(packageName) })

    /** KJB's screen drawn, its settings read: every hook of its shell is in. */
    private fun drawn() = compose.waitUntil(10_000) { compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }

    @Before
    fun phone() {
        // A shared storage for KJB's All files access to be asked about.
        ShadowEnvironment.addExternalDir("music")
        // Checked a moment ago: the shell's update check does not ask GitHub from a test.
        context.getSharedPreferences("updates", Context.MODE_PRIVATE).edit().putLong("lastCheck", System.currentTimeMillis()).commit()
    }

    @Test
    fun `KJB made again while away from Android's dialog hears it unanswered on its first return`() {
        // Grok's council round 4: the new KJB's resume read the dialog before its start hook marked it, so no Try again.
        installerOnPhone(context)
        inFront(context, true)
        val update = session(context.packageName)
        val ai = session(KjbAddons.AI.packageName)
        InstallReceiver.expect(update, InstallTarget.Kjb)
        InstallReceiver.expect(ai, InstallTarget.Addon(KjbAddons.AI))
        try {
            drawn()
            InstallReceiver().onReceive(context, asking(update))
            InstallReceiver().onReceive(context, asking(ai))
            val kjb = compose.activityRule.scenario
            // Home on the dialog, and Android makes KJB again while it is away.
            kjb.moveToState(Lifecycle.State.CREATED)
            kjb.recreate()
            kjb.moveToState(Lifecycle.State.RESUMED)
            drawn()

            assertEquals(
                "the AI page's install hears it as KJB comes back; the update's waits for its sheet",
                listOf(false, true),
                listOf(InstallReceiver.unanswered(InstallTarget.Addon(KjbAddons.AI)), InstallReceiver.unanswered(InstallTarget.Kjb)),
            )
        } finally {
            InstallReceiver.forget(update)
            InstallReceiver.forget(ai)
        }
    }

    @Test
    fun `a turn or the screen going off behind Android's dialog is no leaving it, so no Try again`() {
        // Opus's council round 4: Try again showed for seconds over a dialog still up, and during the install it started.
        installerOnPhone(context)
        inFront(context, true)
        val update = session(context.packageName)
        InstallReceiver.expect(update, InstallTarget.Kjb)
        val screen = shadowOf(context.getSystemService(PowerManager::class.java))
        try {
            drawn()
            InstallReceiver().onReceive(context, asking(update))
            val kjb = compose.activityRule.scenario
            kjb.recreate()
            drawn()
            assertFalse("a turn", InstallReceiver.unanswered(InstallTarget.Kjb))

            screen.setIsInteractive(false)
            kjb.moveToState(Lifecycle.State.CREATED)
            screen.setIsInteractive(true)
            kjb.moveToState(Lifecycle.State.RESUMED)
            drawn()
            assertFalse("the screen off and on", InstallReceiver.unanswered(InstallTarget.Kjb))

            kjb.moveToState(Lifecycle.State.CREATED)
            kjb.moveToState(Lifecycle.State.RESUMED)
            assertTrue("Home on it", InstallReceiver.unanswered(InstallTarget.Kjb))
        } finally {
            InstallReceiver.forget(update)
        }
    }
}

/** The phone's own installer, a system app with Android's install dialog. */
private const val PHONE_INSTALLER = "com.android.packageinstaller"

/** [PHONE_INSTALLER] on the phone, the installer KJB starts Android's dialog from. */
private fun installerOnPhone(context: Context) {
    val dialog = ComponentName(PHONE_INSTALLER, "$PHONE_INSTALLER.InstallStart")
    val packages = shadowOf(context.packageManager)
    packages.installPackage(PackageInfo().apply {
        packageName = PHONE_INSTALLER
        applicationInfo = ApplicationInfo().apply { packageName = PHONE_INSTALLER; flags = ApplicationInfo.FLAG_SYSTEM }
    })
    packages.addActivityIfNotPresent(dialog)
    packages.addIntentFilterForActivity(dialog, IntentFilter(InstallReport.CONFIRM_INSTALL).apply { addCategory(Intent.CATEGORY_DEFAULT) })
}

/** KJB in [front], or behind with only its media service, as its receiver reads it. */
private fun inFront(context: Context, front: Boolean) =
    shadowOf(context.getSystemService(ActivityManager::class.java)).setProcesses(listOf(ActivityManager.RunningAppProcessInfo(context.packageName, Process.myPid(), null).apply {
        importance = if (front) ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND else ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
    }))

/** [PHONE_INSTALLER] asking the user about [session]'s install, as KJB's receiver hears it. */
private fun asking(session: Int): Intent = Intent()
    .putExtra(InstallReceiver.EXTRA_SESSION, session)
    .putExtra(PackageInstaller.EXTRA_SESSION_ID, session)
    .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
    .putExtra(Intent.EXTRA_INTENT, Intent(InstallReport.CONFIRM_INSTALL).setPackage(PHONE_INSTALLER).putExtra(PackageInstaller.EXTRA_SESSION_ID, session))

/** An install session whose write makes room the way Android may: by deleting [apk], the file still to be copied. */
@Implements(PackageInstaller.Session::class)
class ApkClearedOnWrite : ShadowPackageInstaller.ShadowSession() {
    @Implementation
    override fun openWrite(name: String, offsetBytes: Long, lengthBytes: Long): OutputStream {
        apk?.delete()
        return super.openWrite(name, offsetBytes, lengthBytes)
    }

    companion object {
        var apk: File? = null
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
