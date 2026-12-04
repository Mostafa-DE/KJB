package app.lyrify.addon

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.Settings
import android.util.Log
import app.lyrify.LOG_TAG
import app.lyrify.USER_AGENT
import app.lyrify.addon.shared.AddonPins
import app.lyrify.logFailures
import app.lyrify.models.AllowedHosts
import app.lyrify.models.Download
import app.lyrify.models.ModelDownloader
import app.lyrify.models.ModelHosts
import app.lyrify.models.ModelStore
import app.lyrify.overnight.AiLyrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Where getting an add-on stands (Get AI or Get Downloads, Update, Try again). */
sealed interface InstallState {
    data object Idle : InstallState

    data class Downloading(val doneBytes: Long, val totalBytes: Long) : InstallState

    /** The phone does not let KJB install apps yet: the user turns on "Install unknown apps" for KJB, once. */
    data object NeedsPermission : InstallState

    /**
     * Waiting for the user to confirm in Android's install dialog; [unanswered]: KJB came back to the front with no answer
     * yet, so the dialog may be gone (Home on it): Try again asks for it again.
     */
    data class Installing(val unanswered: Boolean = false) : InstallState

    data class Failed(val reason: InstallFailure) : InstallState
}

enum class InstallFailure {
    /** This build pins no add-on to download (the release value is still a placeholder). */
    NOT_PUBLISHED,

    /** The download stopped (the network, a busy server); trying again goes on from where it stopped. */
    NETWORK,

    /** Not enough free space on the phone for the download and its install: the user frees some and tries again. */
    NO_ROOM,

    /** The file is gone from the release, or is not the pinned one (its size or SHA-256): deleted. */
    DOWNLOAD,

    /** The file is not KJB's add-on (its package or signing certificate): deleted, never installed. */
    NOT_KJBS,

    /** Android's installer did not install it. */
    INSTALL,
}

/** What Android's installer said. */
sealed interface InstallOutcome {
    data object Installed : InstallOutcome

    /** The user said no in the dialog. */
    data object Aborted : InstallOutcome

    /** A PackageInstaller status. */
    data class Failed(val status: Int) : InstallOutcome
}

/** What getting the add-on needs from the phone. */
interface InstallPort {
    /** Downloads the pinned APK unless it is on the phone already, going on from a part; [progress] hears the bytes. */
    suspend fun download(progress: suspend (Long, Long) -> Unit): Download

    /** The downloaded APK is KJB's add-on: its package and signing certificate. */
    fun verified(): Boolean

    /** Deletes the downloaded APK and its part. */
    fun discard()

    /** Android lets KJB install apps ("Install unknown apps" on for KJB). */
    fun canInstall(): Boolean

    /**
     * Installs the downloaded APK and waits for Android's installer; cancelled, the install is abandoned. The session is
     * committed only when [mayCommit] says so (the try was not cancelled); once it is, only Android's dialog stops it.
     */
    suspend fun install(mayCommit: () -> Boolean): InstallOutcome

    /** KJB came back to the front while Android's dialog for this install had no answer yet; told once. */
    fun unanswered(): Boolean

    /** Starts Android's dialog for this install again (Try again), the same session, which stays as it is. */
    fun askAgain()
}

/**
 * What Android's installer reported in a status broadcast, as KJB reads it: [ourSession] is the session KJB put in its
 * own pending intent, [session] the one the installer names (EXTRA_SESSION_ID), [packageName] the package it names, and
 * for STATUS_PENDING_USER_ACTION the confirmation it hands over (its action, package and session).
 */
internal data class InstallReport(
    val ourSession: Int,
    val session: Int,
    val status: Int,
    val packageName: String?,
    val confirmAction: String?,
    val confirmPackage: String?,
    val confirmSession: Int,
) {
    /**
     * Only a session KJB created and still waits on ([waiting]) is heard. A confirmation is started only when it is the
     * installer's own (PackageInstallerSession builds it from CONFIRM_INSTALL, the system installer's package and the
     * session id, nothing else), and it is rebuilt from those three; anything else asking for the user, or a result
     * for another package than [expectedPackage] (the add-on's, or KJB's own for its update), ends the install as
     * failed, so it never waits on a dialog that cannot come.
     */
    fun verdict(waiting: (Int) -> Boolean, expectedPackage: String): InstallVerdict {
        if (session < 0 || session != ourSession || !waiting(session)) return InstallVerdict.Ignore
        val failed = InstallVerdict.End(InstallOutcome.Failed(PackageInstaller.STATUS_FAILURE))
        if (packageName != null && packageName != expectedPackage) return failed
        return when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                if (confirmAction == CONFIRM_INSTALL && confirmSession == session && !confirmPackage.isNullOrEmpty()) {
                    InstallVerdict.Confirm(confirmPackage, session)
                } else {
                    failed
                }
            PackageInstaller.STATUS_SUCCESS -> InstallVerdict.End(InstallOutcome.Installed)
            PackageInstaller.STATUS_FAILURE_ABORTED -> InstallVerdict.End(InstallOutcome.Aborted)
            else -> InstallVerdict.End(InstallOutcome.Failed(status))
        }
    }

    companion object {
        /** PackageInstaller.ACTION_CONFIRM_INSTALL, a system API (so not in the SDK), unchanged since Android 5. */
        const val CONFIRM_INSTALL: String = "android.content.pm.action.CONFIRM_INSTALL"
    }
}

/** What KJB does with an installer's report. */
internal sealed interface InstallVerdict {
    data object Ignore : InstallVerdict

    data class Confirm(val installer: String, val session: Int) : InstallVerdict

    data class End(val outcome: InstallOutcome) : InstallVerdict
}

/**
 * [verdict] as KJB acts on it: a confirmation ([InstallReport.verdict] has checked its action and session) starts only
 * when [isSystemInstaller] says its package is the phone's own installer; any other ends the install as failed.
 */
internal fun confirmFrom(verdict: InstallVerdict, isSystemInstaller: (String) -> Boolean): InstallVerdict =
    if (verdict is InstallVerdict.Confirm && !isSystemInstaller(verdict.installer)) InstallVerdict.End(InstallOutcome.Failed(PackageInstaller.STATUS_FAILURE)) else verdict

/** What an install session installs: KJB itself (its own update, update/Updates.kt) or one of its add-ons. */
internal sealed interface InstallTarget {
    /** Names it in logcat. */
    val label: String

    data object Kjb : InstallTarget {
        override val label: String = "update"
    }

    data class Addon(val addon: KjbAddon) : InstallTarget {
        override val label: String get() = addon.label
    }
}

/**
 * The installs waiting for Android's installer's word, by session, each with what it installs ([InstallTarget]). A
 * report is heard only for the session's own package (KJB's for its update), and its confirmation only when it is the
 * phone's own installer's; [InstallReceiver] holds the one of the process.
 */
internal class InstallSessions {
    private class Pending(val target: InstallTarget, val outcome: CompletableDeferred<InstallOutcome>) {
        /** Android's dialog for it, once asked for; [lost] while Android could not show it, [unanswered] see [left]. */
        @Volatile
        var dialog: InstallVerdict.Confirm? = null

        @Volatile
        var lost = false

        @Volatile
        var unanswered = false
    }

    private val pending = ConcurrentHashMap<Int, Pending>()

    fun expect(session: Int, target: InstallTarget): CompletableDeferred<InstallOutcome> =
        CompletableDeferred<InstallOutcome>().also { pending[session] = Pending(target, it) }

    fun forget(session: Int) {
        pending.remove(session)
    }

    /** What [session] installs; null when no install waits on it. */
    fun target(session: Int): InstallTarget? = pending[session]?.target

    /**
     * What KJB does with [report]: [InstallReport.verdict] for its session's package, KJB's own ([ownPackage]) for its
     * update, and then [confirmFrom].
     */
    fun verdict(report: InstallReport, ownPackage: String, isSystemInstaller: (String) -> Boolean): InstallVerdict {
        val expected = when (val target = target(report.ourSession)) {
            null -> return InstallVerdict.Ignore
            InstallTarget.Kjb -> ownPackage
            is InstallTarget.Addon -> target.addon.packageName
        }
        return confirmFrom(report.verdict(pending::containsKey, expected), isSystemInstaller)
    }

    /** Android asked the user about [confirm]'s session; [shown]: its dialog was started, KJB being in front. */
    fun asked(confirm: InstallVerdict.Confirm, shown: Boolean) {
        pending[confirm.session]?.let { it.dialog = confirm; it.lost = !shown }
    }

    /**
     * KJB left the front, the screen on: a dialog shown before may be gone with it (Home on it), or may be up or just
     * answered (a confirm screen that covers KJB whole). It is never started again by itself; on return the user taps
     * Try again ([unanswered]).
     */
    fun left() {
        pending.values.forEach { if (it.dialog != null && !it.lost) it.unanswered = true }
    }

    /** [target]'s install had no answer when KJB left the front ([left]); told once. */
    fun unanswered(target: InstallTarget): Boolean =
        pending.values.filter { it.target == target && it.unanswered }.onEach { it.unanswered = false }.isNotEmpty()

    /** [target]'s dialog, to start again: null while its session has none (still copying) or none waits. */
    fun askAgain(target: InstallTarget): InstallVerdict.Confirm? = pending.values.firstOrNull { it.target == target }?.dialog

    /** The dialogs to start again now that KJB is back in front, each once. */
    fun lost(): List<InstallVerdict.Confirm> = pending.values.mapNotNull { waiting -> waiting.dialog?.takeIf { waiting.lost }?.also { waiting.lost = false } }

    /** Ends [session] with [outcome]: what it installed, or null when no install waited on it (any more). */
    fun end(session: Int, outcome: InstallOutcome): InstallTarget? =
        pending.remove(session)?.let { ended -> ended.outcome.complete(outcome); ended.target }
}

// An APK's identity, read the same way for KJB's own update (update/Updates.kt) and for each add-on

/** An APK as KJB checks it before an install: its package, version code and signing certificates (SHA-256, hex). */
data class ApkSigning(val packageName: String, val versionCode: Long, val signers: Set<String>)

/**
 * The flags that read an APK file's signing certificates ([PackageManager.getPackageArchiveInfo]) on [sdk]. Before
 * Android 13 the deprecated GET_SIGNATURES is asked for too, so the certificates are there for [signerDigests]' older
 * field on any build of those versions. (AOSP's own Android 11 and 12 collect them for either flag and fill signingInfo
 * for GET_SIGNING_CERTIFICATES, android11-release PackageManager.getPackageArchiveInfo and android12-release
 * ApplicationPackageManager.getPackageArchiveInfo; the review of lane F1 found builds that do not, 2026-11-15.)
 */
fun archiveSigningFlags(sdk: Int): Int =
    @Suppress("DEPRECATION")
    if (sdk < Build.VERSION_CODES.TIRAMISU) PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES else PackageManager.GET_SIGNING_CERTIFICATES

/**
 * The SHA-256 (hex) of each signing certificate: [current] (SigningInfo's, the certificates the APK is signed with now),
 * else, when a build leaves SigningInfo empty, [legacy] (PackageInfo.signatures). Empty without either, which no check passes.
 */
fun signerDigests(current: List<ByteArray>?, legacy: List<ByteArray>?): Set<String> =
    (current?.takeIf { it.isNotEmpty() } ?: legacy.orEmpty()).map { cert -> hex(MessageDigest.getInstance("SHA-256").digest(cert)) }.toSet()

/**
 * All of [file] is [sha256] (hex, any case): hashed whole, whether it was downloaded now or found from before. False when
 * it cannot be read. Blocking.
 */
fun wholeFileIs(file: File, sha256: String): Boolean = try {
    file.inputStream().use { hashed(it, null) }.sha256.equals(sha256, ignoreCase = true)
} catch (_: IOException) {
    false
}

/**
 * Copies all of [input] to [out] (an install session's file) while hashing and counting it: true when what went is exactly
 * [bytes] long and [sha256] (hex, any case). The install commits only then, so a file changed after its check
 * ([wholeFileIs]) never reaches the installer. Blocking.
 */
fun copyVerified(input: InputStream, out: OutputStream, sha256: String, bytes: Long): Boolean {
    val read = hashed(input, out)
    return read.bytes == bytes && read.sha256.equals(sha256, ignoreCase = true)
}

/** What [hashed] read: its SHA-256 (hex) and its length. */
private class Hashed(val sha256: String, val bytes: Long)

/** Reads all of [input], hashing and counting it, and writes it on to [out] when there is one. Blocking. */
private fun hashed(input: InputStream, out: OutputStream?): Hashed {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(HASH_BUFFER_BYTES)
    var total = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
        out?.write(buffer, 0, read)
        total += read
    }
    return Hashed(hex(digest.digest()), total)
}

/**
 * [signers] (SHA-256, hex) are exactly [addon]'s pinned certificate, no other key besides: an add-on downloaded
 * ([verifiedAddon]) or installed (the update check) is KJB's only so. No pin trusts nobody.
 */
fun signedByPin(addon: KjbAddon, signers: Set<String>): Boolean {
    val pin = AddonPins.bytes(addon.certSha256)?.let(::hex) ?: return false
    return signers == setOf(pin)
}

/**
 * The downloaded [file] is [addon]'s APK: all of it is the SHA-256 this KJB pins for it ([wholeFileIs]), and only then its
 * signing, read by [archive], is checked: [addon]'s package, signed with its pinned certificate and no other. Blocking.
 */
fun verifiedAddon(file: File, addon: KjbAddon, archive: (File) -> ApkSigning?): Boolean {
    if (!wholeFileIs(file, addon.apk.sha256)) return false
    val apk = archive(file) ?: return false
    return apk.packageName == addon.packageName && signedByPin(addon, apk.signers)
}

/**
 * Room on [folder]'s volume for an APK's install: all of it by the measure Android's installer uses for its session
 * (getAllocatableBytes: free space less the phone's low-storage reserve, plus cache it may clear), and beyond the
 * session's [copy] in free space itself, as KJB's own writes (the download) get no cache cleared for them.
 * Long.MAX_VALUE when Android cannot tell: it decides.
 */
internal fun roomFor(context: Context, folder: File, copy: Long): Long = runCatching {
    val storage = context.getSystemService(StorageManager::class.java)
    minOf(storage.getAllocatableBytes(storage.getUuidForPath(folder)), StatFs(folder.path).availableBytes + copy)
}.getOrDefault(Long.MAX_VALUE)

/** The install session's copy of [bytes] does not fit on [folder]'s volume ([roomFor]). False when Android cannot tell. */
internal fun noRoomFor(context: Context, folder: File, bytes: Long): Boolean = roomFor(context, folder, bytes) < bytes

/** A full disk, by what Android's write says (ENOSPC), as the Downloads add-on reads it (dl-addon DlRuns.noRoom). */
internal fun fullDisk(e: Throwable): Boolean =
    generateSequence(e) { it.cause }.any { cause -> cause.message?.let { "ENOSPC" in it || "No space left" in it } == true }

private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

private const val HASH_BUFFER_BYTES = 1024 * 1024

/** The SHA-256 (hex) of each of [info]'s signing certificates ([signerDigests]); empty without them. */
internal fun signers(info: PackageInfo?): Set<String> =
    @Suppress("DEPRECATION")
    signerDigests(info?.signingInfo?.apkContentsSigners?.map { it.toByteArray() }, info?.signatures?.map { it.toByteArray() })

/** An installed package with its signing certificates, read the same way as an APK file's ([archiveSigningFlags]). */
internal fun PackageManager.signed(packageName: String): PackageInfo? = try {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(archiveSigningFlags(Build.VERSION.SDK_INT).toLong()))
    } else {
        @Suppress("DEPRECATION")
        getPackageInfo(packageName, archiveSigningFlags(Build.VERSION.SDK_INT))
    }
} catch (_: PackageManager.NameNotFoundException) {
    null
}

/** The APK [file]'s package, version code and signers ([archiveSigningFlags], [signers]); null when Android cannot read it. */
internal fun PackageManager.archiveSigning(file: File): ApkSigning? {
    val archive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getPackageArchiveInfo(file.path, PackageManager.PackageInfoFlags.of(archiveSigningFlags(Build.VERSION.SDK_INT).toLong()))
    } else {
        @Suppress("DEPRECATION")
        getPackageArchiveInfo(file.path, archiveSigningFlags(Build.VERSION.SDK_INT))
    }
    return archive?.let { ApkSigning(it.packageName, it.longVersionCode, signers(it)) }
}

/**
 * Get AI or Get Downloads, Update, Try again: download, check, install, one at a time, in [scope]; [pinned]: this build
 * pins the add-on. [onFailed] hears each try that ends failed (not the user's own no or Cancel), and each trip to the
 * install switch that came back without it.
 * The APK is checked twice before Android sees it: the download against the pinned size and SHA-256, then the file's
 * package and signing certificate. What fails a check is deleted; a download that stops keeps its part.
 */
class AddonInstaller(
    private val port: InstallPort,
    private val pinned: Boolean,
    private val scope: CoroutineScope,
    private val onFailed: () -> Unit = {},
    /**
     * The installer this one replaces (another release's, cancelled): its try, or the try of the one it replaced in turn,
     * ends before this one's first starts.
     */
    private var after: AddonInstaller? = null,
) {
    private val _state = MutableStateFlow<InstallState>(InstallState.Idle)
    val state: StateFlow<InstallState> = _state.asStateFlow()

    @Volatile
    private var work: Job? = null

    companion object {
        /**
         * How long Android's install dialog may wait for the user before the install is abandoned as failed: a dialog
         * the user never answers, nor asks for again with Try again, must not hold the page for good.
         */
        const val CONFIRM_TIMEOUT_MS: Long = 10 * 60_000
    }

    /** Try again asked for Android's dialog again: the wait for it starts over. */
    private val askedAgain = Channel<Unit>(Channel.CONFLATED)

    /**
     * Starts getting the add-on, unless that is under way. A try just cancelled may still be ending (a blocking read or
     * check): this one starts once it has, so the two never write the same part, and its last Idle never hides this one.
     * The wait goes on through a Cancel, so a try cancelled while it waits still holds the next one back until that ends.
     */
    @Synchronized
    fun start() {
        if (work?.isActive == true) {
            // Try again while Android's dialog may be gone: the same dialog, the install itself goes on.
            if (_state.compareAndSet(InstallState.Installing(unanswered = true), InstallState.Installing())) {
                port.askAgain()
                askedAgain.trySend(Unit)
            }
            return
        }
        val before = work ?: generateSequence(after) { it.after }.firstNotNullOfOrNull { it.work }
        after = null
        work = scope.launch {
            withContext(NonCancellable) { before?.join() }
            currentCoroutineContext().ensureActive()
            run()
        }
    }

    /** The user is on the way to the phone's install switch from this install ([toSwitch]), and not back yet. */
    @Volatile
    private var atSwitch = false

    /** Off to the phone's install switch: coming back without it on ([resume]) is a failed try ([onFailed]). */
    fun toSwitch() {
        atSwitch = true
    }

    /**
     * Back from the phone's settings: goes on to the install once KJB may install apps. Back in front with Android's
     * dialog unanswered: Try again, never the dialog by itself.
     */
    fun resume() {
        if (port.unanswered()) _state.compareAndSet(InstallState.Installing(), InstallState.Installing(unanswered = true))
        val back = atSwitch
        atSwitch = false
        if (state.value != InstallState.NeedsPermission) return
        if (port.canInstall()) start() else if (back) onFailed()
    }

    /** This try's install is committed: from then on only Android's dialog stops it, Cancel no longer does. */
    private var committed = false

    /** Cancel: stops the download (what it got stays) or abandons the install before its commit; back to the start. */
    @Synchronized
    fun cancel() {
        if (committed) return
        atSwitch = false
        work?.cancel()
        _state.value = InstallState.Idle
    }

    private suspend fun run() {
        try {
            _state.value = next().also { if (it is InstallState.Failed) onFailed() }
        } catch (e: CancellationException) {
            _state.value = InstallState.Idle
            throw e
        } catch (e: Exception) {
            // Unexpected (Android throwing): a failed try, never stuck; the scope still logs it.
            _state.value = InstallState.Failed(InstallFailure.INSTALL)
            onFailed()
            throw e
        } finally {
            synchronized(this) { committed = false }
        }
    }

    /** The whole way, to where it stops: the state it ends in. */
    private suspend fun next(): InstallState {
        if (!pinned) return InstallState.Failed(InstallFailure.NOT_PUBLISHED)
        _state.value = InstallState.Downloading(0, 0)
        when (val end = port.download { done, total -> _state.value = InstallState.Downloading(done, total) }) {
            Download.Done -> Unit
            is Download.Interrupted -> return InstallState.Failed(if (end.noRoom) InstallFailure.NO_ROOM else InstallFailure.NETWORK)
            // The downloader deleted a file that was not the pinned one.
            is Download.Failed -> return InstallState.Failed(InstallFailure.DOWNLOAD)
        }
        val verified = port.verified()
        // The check is a blocking hash that does not notice Cancel: a run cancelled meanwhile ends here, at the start.
        currentCoroutineContext().ensureActive()
        if (!verified) {
            port.discard()
            return InstallState.Failed(InstallFailure.NOT_KJBS)
        }
        if (!port.canInstall()) return InstallState.NeedsPermission
        _state.value = InstallState.Installing()
        // A Try again of the try before is not this one's.
        askedAgain.tryReceive()
        // Past the timeout, with no Try again in it, the install is cancelled, which abandons Android's session.
        return when (val outcome = coroutineScope {
            val install = async {
                val attempt = currentCoroutineContext().job
                port.install { synchronized(this@AddonInstaller) { attempt.isActive.also { committed = it } } }
            }
            while (withTimeoutOrNull(CONFIRM_TIMEOUT_MS) { select { install.onJoin { false }; askedAgain.onReceive { true } } } == true) continue
            if (install.isCompleted) install.await() else null.also { install.cancel() }
        }) {
            null -> InstallState.Failed(InstallFailure.INSTALL)
            InstallOutcome.Installed -> {
                port.discard()
                InstallState.Idle
            }
            // The user said no: the file stays for the next try.
            InstallOutcome.Aborted -> InstallState.Idle
            // No room for the install's own copy (a file from before skipped the download's room check).
            is InstallOutcome.Failed ->
                InstallState.Failed(if (outcome.status == PackageInstaller.STATUS_FAILURE_STORAGE) InstallFailure.NO_ROOM else InstallFailure.INSTALL)
        }
    }
}

/**
 * Getting KJB's add-ons on this phone, process-wide: one [AddonInstaller] per add-on over Android ([AndroidInstallPort]),
 * for the release this KJB pins ([KjbAddon.apk]: its URL, SHA-256 and size). A build whose pin is still the placeholder
 * downloads nothing.
 */
object AddonInstalls {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + logFailures)

    private val installers = ConcurrentHashMap<String, AddonInstaller>()

    fun installer(context: Context, addon: KjbAddon = KjbAddons.AI): AddonInstaller = installers.getOrPut(addon.packageName) {
        AddonInstaller(AndroidInstallPort(context.applicationContext, addon), pinned = addon.apk.pinned, scope)
    }

    /** The phone's "Install unknown apps" switch for KJB. */
    fun installSettings(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null))

    /** The add-on's app info, where one that is not KJB's can be uninstalled. */
    fun addonInfo(addon: KjbAddon = KjbAddons.AI): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", addon.packageName, null))
}

/**
 * GitHub's release downloads only, over https on the default port: github.com, which redirects to its asset host
 * (ModelStore's [AllowedHosts] for the same two).
 */
internal object GitHubReleases : ModelHosts {
    override fun isSource(uri: URI): Boolean = AllowedHosts.isSource(uri) && uri.host.equals(AllowedHosts.GITHUB, ignoreCase = true)

    override fun isRedirect(uri: URI): Boolean =
        AllowedHosts.isRedirect(uri) && uri.host?.lowercase() in setOf(AllowedHosts.GITHUB, AllowedHosts.GITHUB_ASSETS)
}

/**
 * An add-on's APK through Android, the same way for each add-on: downloaded into KJB's no-backup files with the models' verified
 * downloader ([ModelDownloader]: the pinned size and SHA-256, resumed with HTTP Range, GitHub only), checked again whole
 * and for the add-on's package and KJB's certificate ([verifiedAddon], the older signatures field too before Android 13),
 * and installed with a PackageInstaller session. The result comes back to [InstallReceiver]. Get AI and Get Downloads
 * install this way, and so does the update sheet's Update for either add-on.
 */
internal class AndroidInstallPort(private val context: Context, private val addon: KjbAddon) : InstallPort {
    // Not the cache: Android clears that when space runs low, the APK waiting to be installed included.
    private val folder = File(context.noBackupFilesDir, addon.folder)
    // Room for the APK twice: the install session copies it.
    private val store get() = ModelStore(folder, listOf(addon.apk.spec), folder, spareBytes = addon.apk.bytes)
    private val apk: File get() = store.file(addon.apk.spec)

    override suspend fun download(progress: suspend (Long, Long) -> Unit): Download {
        // What an earlier KJB downloaded for another pin goes first.
        val keep = setOf(apk.name, store.part(addon.apk.spec).name)
        withContext(Dispatchers.IO) {
            folder.listFiles()?.filter { it.name !in keep }?.forEach { it.delete() }
            File(context.cacheDir, addon.folder).deleteRecursively()
        }
        // The install's measure of room, so a download it would find no room for never starts.
        return ModelDownloader(store, USER_AGENT, hosts = GitHubReleases, freeBytes = { roomFor(context, it, addon.apk.bytes) }, log = { Log.d(LOG_TAG, "${addon.label}: $it") })
            .downloadAll(progress)
    }

    override fun verified(): Boolean = verifiedAddon(apk, addon, context.packageManager::archiveSigning)

    override fun discard() {
        if (!store.delete()) Log.w(LOG_TAG, "${addon.label}: the downloaded file could not be deleted")
    }

    override fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    override fun unanswered(): Boolean = InstallReceiver.unanswered(InstallTarget.Addon(addon))

    override fun askAgain() = InstallReceiver.askAgain(context, InstallTarget.Addon(addon))

    override suspend fun install(mayCommit: () -> Boolean): InstallOutcome = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        InstallReceiver.abandonLeftBehind(installer, addon.packageName)
        if (noRoomFor(context, folder, apk.length())) return@withContext InstallOutcome.Failed(PackageInstaller.STATUS_FAILURE_STORAGE)
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(addon.packageName)
            setSize(apk.length())
            // An update of the add-on KJB installed may go through without asking (Android 12+, with
            // UPDATE_PACKAGES_WITHOUT_USER_ACTION); the first install always asks, and so may any other.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val session = try {
            installer.createSession(params)
        } catch (e: IOException) {
            Log.w(LOG_TAG, "${addon.label}: no install session (${e.javaClass.simpleName})")
            return@withContext InstallOutcome.Failed(if (noRoomFor(context, folder, apk.length()) || fullDisk(e)) PackageInstaller.STATUS_FAILURE_STORAGE else PackageInstaller.STATUS_FAILURE)
        }
        val outcome = InstallReceiver.expect(session, InstallTarget.Addon(addon))
        try {
            val whole = installer.openSession(session).use { open ->
                // The bytes the installer gets are the pinned ones: hashed and counted as they go, else never committed.
                // Open first: room Android clears for the write can never take the APK from under the copy.
                val copied = apk.inputStream().use { input ->
                    open.openWrite(INSTALL_NAME, 0, apk.length()).use { out ->
                        copyVerified(input, out, addon.apk.sha256, addon.apk.bytes).also { if (it) open.fsync(out) }
                    }
                }
                if (copied && mayCommit()) {
                    val status = Intent(context, InstallReceiver::class.java).putExtra(InstallReceiver.EXTRA_SESSION, session)
                    // Mutable: the installer adds its status. Explicit, to KJB's own receiver, which is not exported.
                    val pending = PendingIntent.getBroadcast(context, session, status, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                    open.commit(pending.intentSender)
                } else {
                    open.abandon()
                }
                copied
            }
            // Not committed because Cancel came during the copy: abandoned above, this try ends.
            currentCoroutineContext().ensureActive()
            if (whole) {
                outcome.await()
            } else {
                // Changed after its check: deleted, so the next try downloads it again.
                Log.w(LOG_TAG, "${addon.label}: the file changed after its check, not installed")
                discard()
                InstallOutcome.Failed(PackageInstaller.STATUS_FAILURE_INVALID)
            }
        } catch (e: CancellationException) {
            runCatching { installer.abandonSession(session) }
            throw e
        } catch (e: IOException) {
            Log.w(LOG_TAG, "${addon.label}: install not written (${e.javaClass.simpleName})")
            runCatching { installer.abandonSession(session) }
            InstallOutcome.Failed(if (fullDisk(e)) PackageInstaller.STATUS_FAILURE_STORAGE else PackageInstaller.STATUS_FAILURE)
        } catch (e: SecurityException) {
            Log.w(LOG_TAG, "${addon.label}: install refused (${e.javaClass.simpleName})")
            runCatching { installer.abandonSession(session) }
            InstallOutcome.Failed(PackageInstaller.STATUS_FAILURE_BLOCKED)
        } finally {
            InstallReceiver.forget(session)
        }
    }

    private companion object {
        /** The APK's name in the install session. */
        const val INSTALL_NAME = "addon.apk"
    }
}

/**
 * Android's installer's word on every install KJB starts: its own update ([app.lyrify.update.SelfInstallPort]) and each
 * add-on's ([AndroidInstallPort]), through their pending intents (not exported, so only those reach it). It asks the user
 * (its dialog is started from here, only for the phone's own installer), or it is done, refused or failed. Each session
 * is heard only for what KJB started it for ([InstallSessions]).
 */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_INTENT)
        }
        val report = InstallReport(
            ourSession = intent.getIntExtra(EXTRA_SESSION, -1),
            session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1),
            status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE),
            packageName = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME),
            confirmAction = confirm?.action,
            confirmPackage = confirm?.`package`,
            confirmSession = confirm?.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) ?: -1,
        )
        when (val verdict = sessions.verdict(report, context.packageName) { systemInstaller(context, it) }) {
            InstallVerdict.Ignore -> Log.w(LOG_TAG, "install: a report for no session of KJB's, ignored")
            is InstallVerdict.Confirm -> {
                // Only in front does Android show it (KJB left during the copy: a call, a notification); else on return.
                val front = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance <=
                    ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
                sessions.asked(verdict, shown = front)
                if (front) confirm(context, verdict)
            }
            is InstallVerdict.End -> {
                val target = sessions.end(report.session, verdict.outcome) ?: return
                if (verdict.outcome is InstallOutcome.Failed) Log.w(LOG_TAG, "${target.label}: not installed, status ${verdict.outcome.status}")
                if (verdict.outcome == InstallOutcome.Installed && (target as? InstallTarget.Addon)?.addon == KjbAddons.AI) AiLyrics.addonInstalled(context)
            }
        }
    }

    /**
     * [packageName] is the phone's own package installer: a system app with the activity for Android's confirm action
     * (KJB's manifest queries it, so the installer is visible whatever its name on this phone).
     */
    private fun systemInstaller(context: Context, packageName: String): Boolean {
        val confirm = Intent(InstallReport.CONFIRM_INSTALL).setPackage(packageName)
        val found = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.resolveActivity(confirm, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_SYSTEM_ONLY.toLong()))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.resolveActivity(confirm, PackageManager.MATCH_SYSTEM_ONLY)
        }
        return found?.activityInfo?.packageName == packageName
    }

    companion object {
        const val EXTRA_SESSION: String = "app.lyrify.addon.session"

        /** The installs of this process waiting for the installer's word. */
        private val sessions = InstallSessions()

        /** KJB left the front, the screen on, not made again: a dialog it showed gets Try again on return ([InstallSessions.left]). */
        fun left() = sessions.left()

        internal fun unanswered(target: InstallTarget): Boolean = sessions.unanswered(target)

        internal fun askAgain(context: Context, target: InstallTarget) {
            sessions.askAgain(target)?.let { confirm(context, it) }
        }

        /**
         * KJB is back in front: each dialog Android could not show (KJB was not in front) starts now, once, so an install
         * that offers no Cancel any more never waits on a dialog that never came.
         */
        fun back(context: Context) = sessions.lost().forEach { confirm(context, it) }

        /** Android's dialog, rebuilt from what was checked, nothing else; when it cannot start, the install ends here. */
        private fun confirm(context: Context, verdict: InstallVerdict.Confirm) {
            val dialog = Intent(InstallReport.CONFIRM_INSTALL).setPackage(verdict.installer)
                .putExtra(PackageInstaller.EXTRA_SESSION_ID, verdict.session).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(dialog)
            } catch (e: ActivityNotFoundException) {
                end(verdict.session, e)
            } catch (e: SecurityException) {
                end(verdict.session, e)
            }
        }

        private fun end(session: Int, e: Exception) {
            val target = sessions.end(session, InstallOutcome.Failed(PackageInstaller.STATUS_FAILURE))
            Log.w(LOG_TAG, "${target?.label ?: "install"}: the install dialog did not open (${e.javaClass.simpleName})")
        }

        internal fun expect(session: Int, target: InstallTarget): CompletableDeferred<InstallOutcome> = sessions.expect(session, target)

        internal fun forget(session: Int) = sessions.forget(session)

        /**
         * Abandons [packageName]'s install sessions this KJB made and waits on no more: a KJB killed while it copied the
         * file or while Android asked left them, each holding an APK's bytes until Android's own clean-up. Before each install.
         */
        internal fun abandonLeftBehind(installer: PackageInstaller, packageName: String) {
            installer.mySessions.filter { it.appPackageName == packageName && sessions.target(it.sessionId) == null }
                .forEach { runCatching { installer.abandonSession(it.sessionId) } }
        }
    }
}
