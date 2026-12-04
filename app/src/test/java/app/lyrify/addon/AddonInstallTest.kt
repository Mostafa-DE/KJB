package app.lyrify.addon

import android.content.pm.PackageInstaller
import app.lyrify.models.Download
import app.lyrify.models.fullDisk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Get AI: the add-on's APK downloaded, checked and installed, against a fake phone. */
@OptIn(ExperimentalCoroutinesApi::class)
class AddonInstallTest {
    /** Each test ends within this or fails: a try that waits for good would hang the run. */
    @get:Rule
    val timeout: Timeout = Timeout.seconds(30)

    private class FakePhone : InstallPort {
        val calls = mutableListOf<String>()
        var downloaded: Download = Download.Done
        var progress: List<Long> = listOf(0, 30, 69)
        var verified = true
        var allowed = false
        var outcome = CompletableDeferred<InstallOutcome>()
        var downloadWaits: CompletableDeferred<Unit>? = null

        /** The next download's network read, blocking: it does not notice Cancel until it returns. */
        var blockingRead: CompletableDeferred<Unit>? = null
        var onDisk = false

        /** What happens while the file is checked (a blocking hash that does not notice cancelling): the user's Cancel, say. */
        var duringVerify: () -> Unit = {}

        override suspend fun download(progress: suspend (Long, Long) -> Unit): Download {
            calls += "download"
            this.progress.forEach { progress(it, 69) }
            blockingRead?.let { read ->
                blockingRead = null
                withContext(NonCancellable) { read.await() }
            }
            downloadWaits?.await()
            if (downloaded == Download.Done) onDisk = true
            return downloaded
        }

        override fun verified(): Boolean = verified.also {
            calls += "verify"
            duringVerify()
        }

        override fun discard() {
            calls += "discard"
            onDisk = false
        }

        override fun canInstall(): Boolean = allowed

        /** What happens while the file is copied into the session, before its commit: the user's Cancel, say. */
        var duringCopy: () -> Unit = {}

        /** Android throwing something KJB does not expect from its installer, say. */
        var installThrows: RuntimeException? = null

        /** The copy into the session failing (a write error): the port ends the try failed, never committed. */
        var copyFails = false

        /** KJB came back to the front while Android's dialog had no answer yet: told once. */
        var unanswered = false

        override fun unanswered(): Boolean = unanswered.also { unanswered = false }

        override fun askAgain() {
            calls += "ask again"
        }

        override suspend fun install(mayCommit: () -> Boolean): InstallOutcome {
            calls += "install"
            installThrows?.let { throw it }
            duringCopy()
            if (copyFails) return InstallOutcome.Failed(PackageInstaller.STATUS_FAILURE)
            if (!mayCommit()) {
                calls += "abandon"
                currentCoroutineContext().ensureActive()
            }
            calls += "commit"
            return outcome.await()
        }
    }

    private val phone = FakePhone()
    private val states = mutableListOf<InstallState>()

    /** The failed tries the installer reported (KJB's own update counts them, update/Updates.kt). */
    private var failures = 0

    /** The installer in the test's background scope, with every state it passes through gathered in [states]. */
    private fun TestScope.installer(pinned: Boolean = true) = AddonInstaller(phone, pinned, backgroundScope, onFailed = { failures++ }).also { installer ->
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { installer.state.collect { states += it } }
    }

    @Test
    fun `a build without a pinned add-on downloads nothing and says so`() = runTest {
        val installer = installer(pinned = false)

        installer.start()
        runCurrent()

        assertEquals(InstallState.Failed(InstallFailure.NOT_PUBLISHED), installer.state.value)
        assertTrue(phone.calls.isEmpty())
    }

    @Test
    fun `downloads with its progress, checks the file, then asks to allow installs from KJB`() = runTest {
        val installer = installer()

        installer.start()
        runCurrent()

        assertTrue(states.toString(), InstallState.Downloading(30, 69) in states)
        assertEquals(InstallState.NeedsPermission, installer.state.value)
        assertEquals(listOf("download", "verify"), phone.calls)
    }

    @Test
    fun `back from the phone's settings with installs allowed, it installs, and the file goes once installed`() = runTest {
        val installer = installer()
        installer.start()
        runCurrent()

        installer.resume() // not allowed yet: stays
        runCurrent()
        assertEquals(InstallState.NeedsPermission, installer.state.value)
        phone.allowed = true
        installer.resume()
        runCurrent()
        assertEquals(InstallState.Installing(), installer.state.value)

        phone.outcome.complete(InstallOutcome.Installed)
        runCurrent()

        assertEquals(InstallState.Idle, installer.state.value)
        assertEquals(listOf("download", "verify", "download", "verify", "install", "commit", "discard"), phone.calls)
    }

    @Test
    fun `installs at once when KJB may already install apps`() = runTest {
        phone.allowed = true
        val installer = installer()

        installer.start()
        runCurrent()

        assertEquals(InstallState.Installing(), installer.state.value)
    }

    @Test
    fun `a download that stops is a failure to try again, and the part stays`() = runTest {
        phone.downloaded = Download.Interrupted("connection closed")
        val installer = installer()

        installer.start()
        runCurrent()

        assertEquals(InstallState.Failed(InstallFailure.NETWORK), installer.state.value)
        assertFalse("discard" in phone.calls)
        phone.downloaded = Download.Done
        phone.allowed = true
        installer.start()
        runCurrent()
        assertEquals(InstallState.Installing(), installer.state.value)
    }

    @Test
    fun `a download without room on the phone is its own failure, not the network's, and the part stays`() = runTest {
        phone.downloaded = Download.Interrupted("not enough free space", noRoom = true)
        val installer = installer()

        installer.start()
        runCurrent()

        assertEquals(InstallState.Failed(InstallFailure.NO_ROOM), installer.state.value)
        assertFalse("discard" in phone.calls)
        assertEquals(1, failures)
    }

    @Test
    fun `a file that is not the pinned one is a failure, and nothing is installed`() = runTest {
        phone.downloaded = Download.Failed("checksum mismatch, download deleted")
        val installer = installer()

        installer.start()
        runCurrent()

        assertEquals(InstallState.Failed(InstallFailure.DOWNLOAD), installer.state.value)
        assertFalse("install" in phone.calls)
    }

    @Test
    fun `an APK that is not KJB's add-on (its package or certificate) is deleted, never installed`() = runTest {
        phone.verified = false
        phone.allowed = true
        val installer = installer()

        installer.start()
        runCurrent()

        assertEquals(InstallState.Failed(InstallFailure.NOT_KJBS), installer.state.value)
        assertEquals(listOf("download", "verify", "discard"), phone.calls)
    }

    @Test
    fun `the user saying no in Android's dialog goes back to the start, and the file stays for the next try`() = runTest {
        phone.allowed = true
        val installer = installer()
        installer.start()
        runCurrent()

        phone.outcome.complete(InstallOutcome.Aborted)
        runCurrent()

        assertEquals(InstallState.Idle, installer.state.value)
        assertFalse("discard" in phone.calls)
    }

    @Test
    fun `Android's installer failing is a failure to try again`() = runTest {
        phone.allowed = true
        val installer = installer()
        installer.start()
        runCurrent()

        phone.outcome.complete(InstallOutcome.Failed(status = 4))
        runCurrent()

        assertEquals(InstallState.Failed(InstallFailure.INSTALL), installer.state.value)
    }

    @Test
    fun `Cancel during the download stops it and goes back to the start`() = runTest {
        phone.downloadWaits = CompletableDeferred()
        val installer = installer()
        installer.start()
        runCurrent()
        assertTrue(installer.state.value is InstallState.Downloading)

        installer.cancel()
        runCurrent()

        assertEquals(InstallState.Idle, installer.state.value)
        assertFalse("discard" in phone.calls) // what it got stays, for the next try to go on from
    }

    @Test
    fun `Cancel while the file is copied into the install never commits it, and goes back to the start`() = runTest {
        phone.allowed = true
        val installer = installer()
        phone.duringCopy = { installer.cancel() }

        installer.start()
        runCurrent()

        assertEquals(InstallState.Idle, installer.state.value)
        assertTrue(phone.calls.toString(), "abandon" in phone.calls && "commit" !in phone.calls)
    }

    @Test
    fun `once the install is committed Cancel waits for Android's answer, which alone ends it`() = runTest {
        phone.allowed = true
        val installer = installer()
        installer.start()
        runCurrent()

        installer.cancel()
        runCurrent()
        assertEquals(InstallState.Installing(), installer.state.value)

        phone.outcome.complete(InstallOutcome.Installed)
        runCurrent()
        assertEquals(InstallState.Idle, installer.state.value)
        assertTrue("installed, its file deleted", "discard" in phone.calls)
    }

    @Test
    fun `Cancel while the file is checked goes back to the start, the check's end asks for nothing`() = runTest {
        val installer = installer()
        phone.duringVerify = { installer.cancel() }

        installer.start()
        runCurrent()

        assertEquals(InstallState.Idle, installer.state.value)
    }

    @Test
    fun `Cancel while a file that is not KJB's is checked counts no failed try`() = runTest {
        phone.verified = false
        val installer = installer()
        phone.duringVerify = { installer.cancel() }

        installer.start()
        runCurrent()

        assertEquals(InstallState.Idle, installer.state.value)
        assertEquals(0, failures)
    }

    @Test
    fun `Cancel then Get again waits for the old try to end, and the old one's end never hides the new one`() = runTest {
        val read = CompletableDeferred<Unit>()
        phone.blockingRead = read
        val installer = installer()
        installer.start()
        runCurrent()

        installer.cancel()
        installer.start()
        runCurrent()
        assertEquals("one download at a time on the part", listOf("download"), phone.calls)

        read.complete(Unit)
        runCurrent()
        assertEquals(InstallState.NeedsPermission, installer.state.value)
    }

    @Test
    fun `Cancel and Get twice while the first try still ends keeps one try at a time`() = runTest {
        // Grok's review of c6fix: the second Cancel hit only the waiter, and the third Get ran beside the first try.
        val read = CompletableDeferred<Unit>()
        phone.blockingRead = read
        val installer = installer()
        installer.start()
        runCurrent()

        installer.cancel()
        installer.start()
        runCurrent()
        installer.cancel()
        installer.start()
        runCurrent()
        assertEquals("one download at a time on the part", listOf("download"), phone.calls)

        read.complete(Unit)
        runCurrent()
        assertEquals(InstallState.NeedsPermission, installer.state.value)
        assertEquals("the first try and the last, not the one cancelled while it waited", 2, phone.calls.count { it == "download" })
    }

    @Test
    fun `no room for the install's own copy, the file already here, says no room too`() = runTest {
        // Grok's review of c6fix: a file from before skips the download's room check, the install still copies it.
        phone.allowed = true
        val installer = installer()
        installer.start()
        runCurrent()

        phone.outcome.complete(InstallOutcome.Failed(PackageInstaller.STATUS_FAILURE_STORAGE))
        runCurrent()

        assertEquals(InstallState.Failed(InstallFailure.NO_ROOM), installer.state.value)
    }

    @Test
    fun `an installer that replaces a cancelled one starts once the old try has ended, never beside it`() = runTest {
        // Grok's council round 2: the update sheet's next release deleted the folder the old try still read.
        val read = CompletableDeferred<Unit>()
        phone.blockingRead = read
        val old = installer()
        old.start()
        runCurrent()
        old.cancel()

        val next = FakePhone().apply { allowed = true }
        val installer = AddonInstaller(next, pinned = true, backgroundScope, after = old)
        installer.start()
        runCurrent()
        assertEquals(emptyList<String>(), next.calls)

        read.complete(Unit)
        runCurrent()
        assertEquals("download", next.calls.firstOrNull())
    }

    @Test
    fun `a second replacement still waits for the first installer's try, never beside it`() = runTest {
        // Opus's council round 3: the replaced installer never started, so the join looked back to nothing.
        val read = CompletableDeferred<Unit>()
        phone.blockingRead = read
        val first = installer()
        first.start()
        runCurrent()
        first.cancel()
        val second = AddonInstaller(FakePhone(), pinned = true, backgroundScope, after = first)
        second.cancel()

        val third = FakePhone().apply { allowed = true }
        AddonInstaller(third, pinned = true, backgroundScope, after = second).start()
        runCurrent()
        assertEquals(emptyList<String>(), third.calls)

        read.complete(Unit)
        runCurrent()
        assertEquals("download", third.calls.firstOrNull())
    }

    @Test
    fun `a copy into the install that hits a full disk is told apart from other write failures`() {
        assertTrue(fullDisk(IOException("write failed: ENOSPC (No space left on device)")))
        assertTrue(fullDisk(IOException("install not written", IOException("No space left on device"))))
        assertFalse(fullDisk(IOException("write failed: EIO (I/O error)")))
        assertFalse(fullDisk(IOException()))
    }

    @Test
    fun `anything else the install throws ends the try as failed, never stuck on Installing, and is still logged`() = runTest {
        phone.allowed = true
        phone.installThrows = IllegalArgumentException("statvfs failed")
        val logged = mutableListOf<Throwable>()
        val scope = backgroundScope + SupervisorJob(backgroundScope.coroutineContext.job) + CoroutineExceptionHandler { _, e -> logged += e }
        val installer = AddonInstaller(phone, pinned = true, scope, onFailed = { failures++ })

        installer.start()
        runCurrent()

        assertEquals(InstallState.Failed(InstallFailure.INSTALL), installer.state.value)
        assertEquals(1, failures)
        assertEquals(listOf("statvfs failed"), logged.map { it.message })
    }

    @Test
    fun `a copy that fails after Cancel ends at the start, no failed try counted`() = runTest {
        // Grok's review of c6fix round 2.
        phone.allowed = true
        phone.copyFails = true
        val installer = installer()
        phone.duringCopy = { installer.cancel() }

        installer.start()
        runCurrent()

        assertEquals(InstallState.Idle, installer.state.value)
        assertEquals(0, failures)
    }

    @Test
    fun `Android never answering does not hang the page, after a while the install is abandoned as a failure`() = runTest {
        phone.allowed = true
        val installer = installer()
        installer.start()
        runCurrent()
        assertEquals(InstallState.Installing(), installer.state.value)

        advanceTimeBy(AddonInstaller.CONFIRM_TIMEOUT_MS + 1)
        runCurrent()

        assertEquals(InstallState.Failed(InstallFailure.INSTALL), installer.state.value)
    }

    @Test
    fun `Try again gives Android's dialog the whole wait again, so a late tap is not abandoned under it`() = runTest {
        // Opus's council round 4: the wait ran from the first dialog, so Try again near its end abandoned the install.
        phone.allowed = true
        val installer = installer()
        installer.start()
        runCurrent()
        advanceTimeBy(AddonInstaller.CONFIRM_TIMEOUT_MS - 60_000)
        phone.unanswered = true
        installer.resume()
        installer.start()
        runCurrent()

        advanceTimeBy(AddonInstaller.CONFIRM_TIMEOUT_MS - 1)
        runCurrent()
        assertEquals(InstallState.Installing(), installer.state.value)
        advanceTimeBy(2)
        runCurrent()
        assertEquals("the whole wait after Try again", InstallState.Failed(InstallFailure.INSTALL), installer.state.value)
    }

    @Test
    fun `each failed try is reported once, the user's no in Android's dialog and Cancel are not`() = runTest {
        val installer = installer()
        phone.allowed = true

        phone.downloaded = Download.Interrupted("connection closed")
        installer.start()
        runCurrent()
        phone.downloaded = Download.Failed("checksum mismatch, download deleted")
        installer.start()
        runCurrent()
        phone.downloaded = Download.Done
        phone.verified = false
        installer.start()
        runCurrent()
        assertEquals("download stopped, wrong file, not KJB's", 3, failures)

        phone.verified = true
        installer.start()
        runCurrent()
        phone.outcome.complete(InstallOutcome.Failed(status = 4))
        runCurrent()
        assertEquals("the installer failing", 4, failures)

        phone.outcome = CompletableDeferred()
        installer.start()
        runCurrent()
        phone.outcome.complete(InstallOutcome.Aborted)
        runCurrent()
        phone.outcome = CompletableDeferred()
        phone.duringCopy = { installer.cancel() }
        installer.start()
        runCurrent()
        phone.duringCopy = {}
        assertEquals("the user's own Cancel", 4, failures)

        installer.start()
        runCurrent()
        advanceTimeBy(AddonInstaller.CONFIRM_TIMEOUT_MS + 1)
        runCurrent()
        assertEquals("no answer from Android, abandoned", 5, failures)
    }

    @Test
    fun `coming back from the install switch without turning it on is a failed try, only after going there`() = runTest {
        val installer = installer()
        installer.start()
        runCurrent()

        installer.resume()
        runCurrent()
        assertEquals("back to KJB from elsewhere", 0, failures)

        installer.toSwitch()
        installer.resume()
        runCurrent()
        assertEquals(1, failures)
        assertEquals(InstallState.NeedsPermission, installer.state.value)
        installer.resume()
        runCurrent()
        assertEquals("counted once for each trip", 1, failures)

        installer.toSwitch()
        phone.allowed = true
        installer.resume()
        runCurrent()
        assertEquals(InstallState.Installing(), installer.state.value)
        assertEquals(1, failures)
    }

    @Test
    fun `Cancel after going to the install switch forgets the trip`() = runTest {
        // Grok's review of fu1: a trip that never left KJB (no settings screen) then Cancel still counted later.
        val installer = installer()
        installer.start()
        runCurrent()
        installer.toSwitch()
        installer.cancel()
        runCurrent()

        installer.start()
        runCurrent()
        installer.resume()
        runCurrent()

        assertEquals(InstallState.NeedsPermission, installer.state.value)
        assertEquals(0, failures)
    }

    // What Android's installer reports

    private val ours = 41

    private fun report(
        session: Int = ours,
        status: Int = PackageInstaller.STATUS_PENDING_USER_ACTION,
        packageName: String? = null,
        confirmAction: String? = InstallReport.CONFIRM_INSTALL,
        confirmPackage: String? = "com.android.packageinstaller",
        confirmSession: Int = ours,
    ) = InstallReport(ourSession = ours, session = session, status = status, packageName = packageName, confirmAction = confirmAction, confirmPackage = confirmPackage, confirmSession = confirmSession)

    private val waiting: (Int) -> Boolean = { it == ours }

    @Test
    fun `a report for a session KJB is not waiting on is ignored`() {
        assertEquals(InstallVerdict.Ignore, report(session = 7).verdict(waiting, ADDON))
        assertEquals(InstallVerdict.Ignore, report(session = -1).verdict(waiting, ADDON))
        assertEquals(InstallVerdict.Ignore, report().verdict({ false }, ADDON))
    }

    @Test
    fun `only the installer's own confirmation for this session is started, rebuilt from its action, package and session`() {
        assertEquals(InstallVerdict.Confirm("com.android.packageinstaller", ours), report().verdict(waiting, ADDON))
        // Anything else asking for the user ends the install as failed, so it never waits on a dialog that cannot come.
        val failed = InstallVerdict.End(InstallOutcome.Failed(PackageInstaller.STATUS_FAILURE))
        assertEquals(failed, report(confirmAction = "android.intent.action.VIEW").verdict(waiting, ADDON))
        assertEquals(failed, report(confirmSession = 7).verdict(waiting, ADDON))
        assertEquals(failed, report(confirmPackage = null).verdict(waiting, ADDON))
    }

    @Test
    fun `the installer's ends are the install's, and a result for another package is a failure`() {
        assertEquals(InstallVerdict.End(InstallOutcome.Installed), report(status = PackageInstaller.STATUS_SUCCESS, packageName = ADDON).verdict(waiting, ADDON))
        assertEquals(InstallVerdict.End(InstallOutcome.Aborted), report(status = PackageInstaller.STATUS_FAILURE_ABORTED).verdict(waiting, ADDON))
        assertEquals(InstallVerdict.End(InstallOutcome.Failed(PackageInstaller.STATUS_FAILURE_INVALID)), report(status = PackageInstaller.STATUS_FAILURE_INVALID).verdict(waiting, ADDON))
        assertEquals(
            InstallVerdict.End(InstallOutcome.Failed(PackageInstaller.STATUS_FAILURE)),
            report(status = PackageInstaller.STATUS_SUCCESS, packageName = "com.example.other").verdict(waiting, ADDON),
        )
    }

    @Test
    fun `a second tap while it works starts nothing more`() = runTest {
        phone.downloadWaits = CompletableDeferred()
        val installer = installer()

        installer.start()
        installer.start()
        runCurrent()

        assertEquals(listOf("download"), phone.calls)
    }

    @Test
    fun `a session KJB started for one add-on takes no result for the other`() {
        // The Downloads add-on's session hears an install of the AI add-on's package: a failure, never an install.
        assertEquals(
            InstallVerdict.End(InstallOutcome.Failed(PackageInstaller.STATUS_FAILURE)),
            report(status = PackageInstaller.STATUS_SUCCESS, packageName = ADDON).verdict(waiting, DOWNLOADS),
        )
        assertEquals(InstallVerdict.End(InstallOutcome.Installed), report(status = PackageInstaller.STATUS_SUCCESS, packageName = DOWNLOADS).verdict(waiting, DOWNLOADS))
    }

    // The APK this KJB pins for each add-on

    @Test
    fun `an add-on is pinned only with a whole SHA-256 and a size`() {
        val sha = "0123456789abcdef".repeat(4)
        assertTrue(AddonApk("KJB-Downloads", "https://github.com/x/y/releases/download/v1/KJB-Downloads-1.apk", sha, 54_000_000).pinned)
        assertFalse(AddonApk("KJB-Downloads", "https://github.com/x", "", 54_000_000).pinned)
        assertFalse(AddonApk("KJB-Downloads", "https://github.com/x", sha.drop(1), 54_000_000).pinned)
        assertFalse(AddonApk("KJB-Downloads", "https://github.com/x", sha, 0).pinned)
        assertFalse("not hex", AddonApk("KJB-Downloads", "https://github.com/x", "zz".repeat(32), 54_000_000).pinned)
    }

    // The downloaded APK

    @get:Rule
    val temp = TemporaryFolder()

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun `a downloaded add-on is checked whole against its pin before its signing, downloaded now or found from before`() {
        val file = temp.newFile("KJB-Downloads.apk").apply { writeBytes(byteArrayOf(5, 5, 5)) }
        val right = hex(MessageDigest.getInstance("SHA-256").digest(byteArrayOf(5, 5, 5)))
        val cert = "C0".repeat(32)
        // The pins come as the build writes them: hex in capitals.
        val addon = KjbAddons.DOWNLOADS.copy(packageName = DOWNLOADS, certSha256 = cert, apk = AddonApk("KJB-Downloads", "https://github.com/x/d.apk", right.uppercase(), 3))
        var read = 0
        val signed: (File) -> ApkSigning? = { read++; ApkSigning(DOWNLOADS, 2, setOf(cert.lowercase())) }

        assertFalse("same size, other bytes", verifiedAddon(file, addon.copy(apk = addon.apk.copy(sha256 = "00".repeat(32))), signed))
        assertEquals("the signing is not even read", 0, read)
        assertTrue(verifiedAddon(file, addon, signed))
        assertFalse("not read", verifiedAddon(file, addon) { null })
        assertFalse("another package", verifiedAddon(file, addon) { ApkSigning(ADDON, 2, setOf(cert.lowercase())) })
        assertFalse("another key", verifiedAddon(file, addon) { ApkSigning(DOWNLOADS, 2, setOf("d0".repeat(32))) })
        assertFalse("another key besides", verifiedAddon(file, addon) { ApkSigning(DOWNLOADS, 2, setOf(cert.lowercase(), "d0".repeat(32))) })
        assertFalse("unsigned", verifiedAddon(file, addon) { ApkSigning(DOWNLOADS, 2, emptySet()) })
        assertFalse("no pin trusts nobody", verifiedAddon(file, addon.copy(certSha256 = "")) { ApkSigning(DOWNLOADS, 2, emptySet()) })
        assertFalse("gone", verifiedAddon(File(temp.root, "gone.apk"), addon, signed))
    }

    @Test
    fun `each add-on's download is kept under a name of its own pin, so neither is taken for the other or for an older one`() {
        val ai = AddonApk("KJB-AI", "https://github.com/x/a.apk", "AB".repeat(32), 70_000_000).spec
        val downloads = AddonApk("KJB-Downloads", "https://github.com/x/d.apk", "AB".repeat(32), 54_000_000).spec
        val newer = AddonApk("KJB-Downloads", "https://github.com/x/d.apk", "CD".repeat(32), 54_000_000).spec

        assertEquals("KJB-Downloads-abababababababab.apk", downloads.name)
        assertEquals("ab".repeat(32), downloads.sha256)
        assertEquals(54_000_000, downloads.bytes)
        assertEquals(3, setOf(ai.name, downloads.name, newer.name).size)
    }

    @Test
    fun `an add-on is signed as KJB's only by its pinned certificate and no other key`() {
        val cert = "C0".repeat(32)
        // The pins come as the build writes them: hex in capitals.
        val addon = KjbAddons.DOWNLOADS.copy(packageName = DOWNLOADS, certSha256 = cert)

        assertTrue(signedByPin(addon, setOf(cert.lowercase())))
        assertFalse("another key besides", signedByPin(addon, setOf(cert.lowercase(), "d0".repeat(32))))
        assertFalse("another key", signedByPin(addon, setOf("d0".repeat(32))))
        assertFalse("unsigned", signedByPin(addon, emptySet()))
        assertFalse("no pin trusts nobody", signedByPin(addon.copy(certSha256 = ""), setOf("")))
    }

    @Test
    fun `the bytes copied into an install are hashed and counted on the way, so a file changed after its check is not installed`() {
        val file = temp.newFile("KJB-Downloads.apk").apply { writeBytes(byteArrayOf(5, 5, 5)) }
        val pin = hex(MessageDigest.getInstance("SHA-256").digest(byteArrayOf(5, 5, 5)))
        assertTrue("checked before the install", wholeFileIs(file, pin))
        fun copied(sha256: String = pin, bytes: Long = 3, out: ByteArrayOutputStream = ByteArrayOutputStream()) = file.inputStream().use { copyVerified(it, out, sha256, bytes) }

        file.writeBytes(byteArrayOf(6, 6, 6))
        assertFalse("changed since its check: same size, other bytes", copied())
        file.writeBytes(byteArrayOf(5, 5, 5, 5))
        assertFalse("longer than the pin", copied())
        file.writeBytes(byteArrayOf(5, 5))
        assertFalse("shorter than the pin", copied())

        file.writeBytes(byteArrayOf(5, 5, 5))
        val out = ByteArrayOutputStream()
        assertTrue(copied(sha256 = pin.uppercase(), out = out))
        assertArrayEquals("every byte goes to the session", byteArrayOf(5, 5, 5), out.toByteArray())
    }

    // One receiver for every install: KJB's own update and both add-ons

    private val sessions = InstallSessions()
    private val update = InstallTarget.Kjb
    private val ai = InstallTarget.Addon(KjbAddons.AI.copy(packageName = ADDON))
    private val dl = InstallTarget.Addon(KjbAddons.DOWNLOADS.copy(packageName = DOWNLOADS))
    private val failure = InstallVerdict.End(InstallOutcome.Failed(PackageInstaller.STATUS_FAILURE))

    /** The installer's report for KJB's [session], naming [packageName]. */
    private fun reportFor(session: Int, status: Int = PackageInstaller.STATUS_SUCCESS, packageName: String? = null, confirmPackage: String? = "com.android.packageinstaller") =
        InstallReport(session, session, status, packageName, InstallReport.CONFIRM_INSTALL, confirmPackage, session)

    private fun verdict(report: InstallReport, systemInstaller: (String) -> Boolean = { it == "com.android.packageinstaller" }) =
        sessions.verdict(report, KJB, systemInstaller)

    @Test
    fun `each session is heard for what it installs, KJB's own package or its add-on's`() {
        sessions.expect(1, update)
        sessions.expect(2, ai)
        sessions.expect(3, dl)

        assertEquals(InstallVerdict.End(InstallOutcome.Installed), verdict(reportFor(1, packageName = KJB)))
        assertEquals(InstallVerdict.End(InstallOutcome.Installed), verdict(reportFor(2, packageName = ADDON)))
        assertEquals(InstallVerdict.End(InstallOutcome.Installed), verdict(reportFor(3, packageName = DOWNLOADS)))
        assertEquals("KJB's update hears no add-on", failure, verdict(reportFor(1, packageName = DOWNLOADS)))
        assertEquals("an add-on hears no KJB", failure, verdict(reportFor(3, packageName = KJB)))
        assertEquals("nor the other add-on", failure, verdict(reportFor(2, packageName = DOWNLOADS)))
        assertEquals(update, sessions.target(1))
        assertEquals(dl, sessions.target(3))
    }

    @Test
    fun `the install dialog starts only from the phone's own installer, for KJB's update and the add-ons alike`() {
        sessions.expect(1, update)
        sessions.expect(3, dl)
        val asks = PackageInstaller.STATUS_PENDING_USER_ACTION

        assertEquals(InstallVerdict.Confirm("com.android.packageinstaller", 1), verdict(reportFor(1, asks)))
        assertEquals(InstallVerdict.Confirm("com.android.packageinstaller", 3), verdict(reportFor(3, asks)))
        assertEquals(failure, verdict(reportFor(1, asks, confirmPackage = "com.example.installer")))
        assertEquals(failure, verdict(reportFor(3, asks, confirmPackage = "com.example.installer")))
    }

    @Test
    fun `a session no install waits on is ignored`() {
        sessions.expect(2, ai)
        sessions.forget(2)

        assertEquals(InstallVerdict.Ignore, verdict(reportFor(2, packageName = ADDON)))
        assertEquals(InstallVerdict.Ignore, verdict(reportFor(9, packageName = KJB)))
        assertNull(sessions.target(2))
    }

    @Test
    fun `an install's end reaches its own session only, once`() = runTest {
        val kjb = sessions.expect(1, update)
        val addon = sessions.expect(3, dl)

        assertEquals(dl, sessions.end(3, InstallOutcome.Aborted))
        assertNull("ended already", sessions.end(3, InstallOutcome.Installed))

        assertEquals(InstallOutcome.Aborted, addon.await())
        assertFalse(kjb.isCompleted)
        assertEquals(update, sessions.end(1, InstallOutcome.Installed))
        assertEquals(InstallOutcome.Installed, kjb.await())
    }

    @Test
    fun `a dialog asked for while KJB was not in front is started once KJB is back, and only once`() {
        // Opus's council round 3: with no Cancel once committed, a dialog Android dropped held the sheet for 10 minutes.
        sessions.expect(1, update)
        val dialog = InstallVerdict.Confirm("com.android.packageinstaller", 1)
        sessions.asked(dialog, shown = false)

        assertEquals(listOf(dialog), sessions.lost())
        assertEquals(emptyList<InstallVerdict.Confirm>(), sessions.lost())
    }

    @Test
    fun `KJB leaving the front leaves each shown dialog unanswered for Try again on return, never starting one by itself`() {
        // Lead's call, round 3: a full-screen confirm also stops KJB, so a return never starts a dialog by itself.
        sessions.expect(1, update)
        sessions.expect(2, ai)
        sessions.expect(3, dl)
        val updateDialog = InstallVerdict.Confirm("com.android.packageinstaller", 1)
        val aiDialog = InstallVerdict.Confirm("com.android.packageinstaller", 2)
        sessions.asked(updateDialog, shown = true)
        sessions.asked(aiDialog, shown = true)

        sessions.left()
        sessions.end(2, InstallOutcome.Aborted)

        assertEquals(emptyList<InstallVerdict.Confirm>(), sessions.lost())
        assertEquals(listOf(true, false, false), listOf(update, ai, dl).map(sessions::unanswered))
        assertEquals("told once", false, sessions.unanswered(update))
        assertEquals(updateDialog, sessions.askAgain(update))
        assertEquals("ended", null, sessions.askAgain(ai))
        assertEquals("still copying, no dialog yet", null, sessions.askAgain(dl))
    }

    @Test
    fun `a dialog started again after a dropped start is not unanswered on the same return`() {
        sessions.expect(1, update)
        sessions.asked(InstallVerdict.Confirm("com.android.packageinstaller", 1), shown = false)

        sessions.left()

        assertEquals(1, sessions.lost().size)
        assertEquals(false, sessions.unanswered(update))
    }

    @Test
    fun `back in front with Android's dialog unanswered offers Try again, which asks again and never abandons the install`() = runTest {
        phone.allowed = true
        val installer = installer()
        installer.start()
        runCurrent()
        assertEquals(InstallState.Installing(), installer.state.value)

        phone.unanswered = true
        installer.resume()
        assertEquals(InstallState.Installing(unanswered = true), installer.state.value)
        assertEquals("never by itself", listOf("download", "verify", "install", "commit"), phone.calls)

        installer.start()
        runCurrent()
        assertEquals(InstallState.Installing(), installer.state.value)
        assertEquals(listOf("download", "verify", "install", "commit", "ask again"), phone.calls)
        installer.start()
        assertEquals("once per tap on Try again", 1, phone.calls.count { it == "ask again" })

        phone.outcome.complete(InstallOutcome.Installed)
        runCurrent()
        assertEquals(InstallState.Idle, installer.state.value)
        assertEquals(0, failures)
    }

    @Test
    fun `an install that ended as KJB came back shows no Try again`() = runTest {
        phone.allowed = true
        val installer = installer()
        installer.start()
        runCurrent()
        phone.outcome.complete(InstallOutcome.Aborted)
        runCurrent()

        phone.unanswered = true
        installer.resume()

        assertEquals(InstallState.Idle, installer.state.value)
    }

    private companion object {
        const val KJB = "app.lyrify"
        const val ADDON = "app.lyrify.ai"
        const val DOWNLOADS = "app.lyrify.dl"
    }
}
