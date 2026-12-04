package app.lyrify.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import androidx.core.content.edit
import app.lyrify.BuildConfig
import app.lyrify.LOG_TAG
import app.lyrify.USER_AGENT
import app.lyrify.addon.AddonApk
import app.lyrify.addon.AddonInstaller
import app.lyrify.addon.ApkSigning
import app.lyrify.addon.GitHubReleases
import app.lyrify.addon.InstallOutcome
import app.lyrify.addon.InstallPort
import app.lyrify.addon.InstallReceiver
import app.lyrify.addon.InstallTarget
import app.lyrify.addon.KjbAddon
import app.lyrify.addon.KjbAddons
import app.lyrify.addon.archiveSigning
import app.lyrify.addon.copyVerified
import app.lyrify.addon.noRoomFor
import app.lyrify.addon.roomFor
import app.lyrify.addon.signed
import app.lyrify.addon.signedByPin
import app.lyrify.addon.signers
import app.lyrify.addon.wholeFileIs
import app.lyrify.logFailures
import app.lyrify.models.Download
import app.lyrify.models.ModelDownloader
import app.lyrify.models.ModelSpec
import app.lyrify.models.ModelStore
import app.lyrify.models.fullDisk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

// KJB's own update check (features-2026-11-15, item 2; every hour since 3.1): when KJB comes to the front and each hour
// it stays there, at most once an hour, and from Settings > About > Check for updates at any time, one small request to
// KJB's latest release on GitHub. A newer KJB shows "KJB <ver> is out" with its notes; Install downloads its APK (GitHub
// only, https, its published size and SHA-256), checks it is KJB's own package, a higher version and signed exactly like
// the KJB running, then installs it with Android's installer, the add-on's way (addon/). Installed add-ons older than the
// one this KJB brings are offered too. The check is always on: 3.1 took its switch away (user).

/** KJB's latest release on GitHub: its [version] ("3.0.1"), its notes as plain text, and its APK (null: none KJB can check). */
@Serializable
data class Release(val version: String, val notes: String, val apk: ReleaseApk?)

/** The release's `KJB-<version>.apk`: its address on github.com, its size, and the SHA-256 GitHub publishes for it (hex). */
@Serializable
data class ReleaseApk(val url: String, val bytes: Long, val sha256: String)

/** GitHub's answer about a release, read leniently, and the versions compared. */
object Releases {
    /** No KJB is anywhere near this; a bigger file is not taken for one. */
    const val MAX_APK_BYTES: Long = 300L * 1024 * 1024

    /** Release notes past this are cut: the sheet is no place for more. */
    private const val MAX_NOTES: Int = 4000

    private val JSON = Json { ignoreUnknownKeys = true }
    private val TAG = Regex("""v?(\d+(?:\.\d+)*)""")
    private val LEADING = Regex("""^v?(\d+(?:\.\d+)*)""")
    private val HEX64 = Regex("[0-9a-fA-F]{64}")
    private val BULLET = Regex("""^\s*[-*+]\s+""")
    private val HEADING = Regex("""^\s*#{1,6}\s*""")

    /**
     * The release in [json] (GitHub's `releases/latest`); null when it is not one, a draft or a pre-release, or its tag
     * is not a version ("v3.0.1"). Its APK is the asset named `KJB-<version>.apk` (the build's own name for it), uploaded,
     * of a size up to [MAX_APK_BYTES], with a published SHA-256, a release download of [repo] ("owner/name") on github.com
     * over https; else none.
     */
    fun parse(json: String, repo: String): Release? {
        val root = try {
            JSON.parseToJsonElement(json) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: return null
        if (root.flag("draft") || root.flag("prerelease")) return null
        val version = root.text("tag_name")?.let(TAG::matchEntire)?.groupValues?.get(1) ?: return null
        val assets = (root["assets"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val apk = assets.firstOrNull { it.text("name") == "KJB-$version.apk" }?.let { apkOf(it, repo) }
        return Release(version, plainNotes(root.text("body").orEmpty()), apk)
    }

    private fun apkOf(asset: JsonObject, repo: String): ReleaseApk? {
        if (asset.text("state") != "uploaded") return null
        val bytes = (asset["size"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it in 1..MAX_APK_BYTES } ?: return null
        val sha = sha256(asset.text("digest")) ?: return null
        val url = asset.text("browser_download_url")?.takeIf { onGitHub(it, repo) } ?: return null
        return ReleaseApk(url, bytes, sha)
    }

    /** A release download of [repo] on github.com over https (the downloader checks every redirect again). */
    private fun onGitHub(url: String, repo: String): Boolean = try {
        val uri = URI(url)
        uri.scheme == "https" && uri.host.equals("github.com", ignoreCase = true) && (uri.port == -1 || uri.port == HTTPS_PORT) &&
            uri.rawUserInfo == null && uri.rawPath.orEmpty().startsWith("/$repo/releases/download/", ignoreCase = true) && "/../" !in uri.rawPath
    } catch (_: URISyntaxException) {
        false
    }

    /** The numbers of [name]: "v3.0.1" and "3.0.1-dev" are 3, 0, 1; null when it does not start with one. */
    fun version(name: String): List<Int>? = LEADING.find(name)?.groupValues?.get(1)?.split('.')?.map { it.toIntOrNull() ?: return null }

    /** [candidate] is a higher version than [installed], number by number (3.0 is 3.0.0); never when either is no version. */
    fun newer(candidate: String, installed: String): Boolean {
        val new = version(candidate) ?: return false
        val old = version(installed) ?: return false
        for (i in 0 until maxOf(new.size, old.size)) {
            val a = new.getOrElse(i) { 0 }
            val b = old.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    /** GitHub's asset digest ("sha256:<hex>") as lowercase hex; null for none or any other kind. */
    fun sha256(digest: String?): String? = digest?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.takeIf(HEX64::matches)?.lowercase()

    /** The add-on version this KJB pins in [apk], from its file's name (`<stem>-<version>.apk`); null for another name. */
    fun pinnedVersion(apk: AddonApk): String? = Regex("""/${Regex.escape(apk.stem)}-(\d+(?:\.\d+)*)\.apk$""").find(apk.url)?.groupValues?.get(1)

    /** Release notes (Markdown) as the sheet shows them: headings without their marks, bullets as "•", short. */
    fun plainNotes(body: String): String = body.replace("\r\n", "\n").lines()
        .joinToString("\n") { line -> line.replace(HEADING, "").replace(BULLET, "• ").trimEnd() }
        .replace(Regex("\n{3,}"), "\n\n").trim().take(MAX_NOTES)

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == true

    private const val HTTPS_PORT = 443
}

/**
 * The downloaded [file] may be installed over the KJB running ([own]): all of it is the release's [sha256] (hex, any case),
 * whether it was downloaded now or found from before ([wholeFileIs]), and only then its signing, read by [archive], is
 * checked ([isKjbUpdate]). A file that cannot be read is no update. Blocking.
 */
fun verifiedUpdate(file: File, sha256: String, own: ApkSigning, archive: (File) -> ApkSigning?): Boolean =
    wholeFileIs(file, sha256) && isKjbUpdate(own, archive(file))

/**
 * One update install at a time: the one for [key] (a release's APK), the same while it is asked for again; another
 * release's cancels the one before ([cancel]) and is made with it ([make]), to start once its try has ended, so two never
 * share the download folder.
 */
internal class SingleInstall<K : Any, T : Any>(private val make: (K, T?) -> T, private val cancel: (T) -> Unit) {
    private var current: Pair<K, T>? = null

    @Synchronized
    fun get(key: K): T {
        val before = current?.let { (held, installer) -> if (held == key) return installer else installer.also(cancel) }
        return make(key, before).also { current = key to it }
    }
}

/** An hour, the check's spacing: GitHub answers 60 requests an hour from one address without an account. */
private const val HOUR_MS: Long = 60 * 60_000L

/** The failed installs of a newer KJB after which its sheet offers Try later. */
const val INSTALL_TRIES: Int = 2

/** The shortest wait in front before the time is looked at again, should the last check's time not have been kept. */
private const val MIN_WAIT_MS: Long = 60_000L

/** The check is due: never done, or done an hour ago or more (or the clock went back since). */
fun checkDue(lastCheck: Long?, now: Long): Boolean = lastCheck == null || now < lastCheck || now - lastCheck >= HOUR_MS

/**
 * [apk] may replace the KJB running ([own]): the same package, a higher version code, and exactly the same signing
 * certificates. Android refuses another key anyway; KJB checks first, so a file that is not its own is never offered to
 * the installer.
 */
fun isKjbUpdate(own: ApkSigning, apk: ApkSigning?): Boolean =
    apk != null && own.signers.isNotEmpty() && apk.packageName == own.packageName && apk.versionCode > own.versionCode && apk.signers == own.signers

/** An add-on update this KJB brings: the [version] of the file it pins for [addon] (its [KjbAddon.apk]). */
data class AddonUpdate(val addon: KjbAddon, val version: String)

/** The add-on updates this KJB brings: each of [addons] whose file it pins ([AddonApk.pinned]), at that file's version. */
fun offeredAddons(addons: List<KjbAddon>): List<AddonUpdate> =
    addons.mapNotNull { addon -> Releases.pinnedVersion(addon.apk)?.takeIf { addon.apk.pinned }?.let { AddonUpdate(addon, it) } }

/** What asking GitHub gave. */
sealed interface Fetched {
    /** GitHub answered with the latest [release]. */
    data class Answer(val release: Release) : Fetched

    /**
     * No answer: no network, a busy or refusing server, an answer that is not a release, or no release at all (a 404:
     * the repository is missing or renamed, or has none yet), which must never read as KJB being up to date.
     */
    data object NoAnswer : Fetched
}

/**
 * KJB's latest release from GitHub's API (`api.github.com/repos/<repo>/releases/latest`): one GET, https only, redirects
 * followed only within api.github.com (a renamed repository answers with one), at most [MAX_ANSWER_BYTES] read. Blocking.
 */
class GitHubLatest(
    private val repo: String,
    private val userAgent: String,
    private val open: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
) {
    fun fetch(): Fetched {
        var uri = try {
            URI("https", API, "/repos/$repo/releases/latest", null)
        } catch (_: URISyntaxException) {
            return Fetched.NoAnswer
        }
        repeat(MAX_REDIRECTS + 1) {
            if (!allowed(uri)) return Fetched.NoAnswer
            val connection = try {
                open(uri)
            } catch (_: IOException) {
                return Fetched.NoAnswer
            }
            try {
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = TIMEOUT_MS
                connection.useCaches = false
                connection.instanceFollowRedirects = false
                connection.setRequestProperty("User-Agent", userAgent)
                connection.setRequestProperty("Accept", "application/vnd.github+json")
                connection.setRequestProperty("X-GitHub-Api-Version", API_VERSION)
                when (connection.responseCode) {
                    HttpURLConnection.HTTP_OK -> return body(connection)?.let { Releases.parse(it, repo) }?.let { Fetched.Answer(it) } ?: Fetched.NoAnswer
                    HttpURLConnection.HTTP_MOVED_PERM, HttpURLConnection.HTTP_MOVED_TEMP, TEMPORARY_REDIRECT, PERMANENT_REDIRECT -> {
                        uri = connection.getHeaderField("Location")?.let { resolve(uri, it) } ?: return Fetched.NoAnswer
                    }
                    else -> return Fetched.NoAnswer
                }
            } catch (_: IOException) {
                return Fetched.NoAnswer
            } finally {
                connection.disconnect()
            }
        }
        return Fetched.NoAnswer
    }

    /** The answer's text; null when it is longer than [MAX_ANSWER_BYTES]. */
    private fun body(connection: HttpURLConnection): String? {
        if (connection.contentLengthLong > MAX_ANSWER_BYTES) return null
        val out = ByteArrayOutputStream()
        connection.inputStream.use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (out.size() + read > MAX_ANSWER_BYTES) return null
                out.write(buffer, 0, read)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun allowed(uri: URI): Boolean =
        uri.scheme == "https" && uri.host.equals(API, ignoreCase = true) && (uri.port == -1 || uri.port == HTTPS_PORT) && uri.rawUserInfo == null

    private fun resolve(base: URI, location: String): URI? = try {
        base.resolve(location)
    } catch (_: IllegalArgumentException) {
        null
    }

    companion object {
        /** A release's JSON is a few kB; its notes would have to be a book to come near this. */
        const val MAX_ANSWER_BYTES: Int = 1024 * 1024
        private const val API = "api.github.com"
        private const val API_VERSION = "2022-11-28"
        private const val MAX_REDIRECTS = 3
        private const val TIMEOUT_MS = 15_000
        private const val BUFFER_BYTES = 16 * 1024
        private const val HTTPS_PORT = 443
        private const val TEMPORARY_REDIRECT = 307
        private const val PERMANENT_REDIRECT = 308
    }
}

/** Where KJB's update check stands. */
sealed interface UpdateState {
    /** Not checked since KJB started. */
    data object Idle : UpdateState

    data object Checking : UpdateState

    /**
     * Checked: [release] is a newer KJB (null: KJB is up to date), [addons] the add-ons this KJB brings newer ones of than
     * those installed, in [UpdateChecker]'s order. [ask]: the update sheet shows them now.
     */
    data class Checked(val release: Release?, val addons: List<AddonUpdate>, val ask: Boolean, val failures: Int = 0) : UpdateState

    /** GitHub did not answer. */
    data object Failed : UpdateState
}

/** The failed installs of KJB [version] ([count]), and the day ([LocalDate.toEpochDay]) Try later put its sheet off on. */
@Serializable
data class FailedInstalls(val version: String, val count: Int, val laterDay: Long? = null)

/** What the update check needs from the phone. */
interface UpdatePort {
    /** KJB's latest release, from GitHub. */
    suspend fun latest(): Fetched

    /** When KJB last asked GitHub; null never. */
    suspend fun lastCheck(): Long?

    suspend fun setLastCheck(at: Long)

    /** The offer the user last put off with Not now. */
    suspend fun dismissed(): String?

    suspend fun setDismissed(offer: String)

    /** The newer KJB with an APK the last answer found, for the next start to show at once; null: none. */
    suspend fun found(): Release?

    suspend fun setFound(release: Release?)

    /** The failed installs kept, of one KJB version. */
    suspend fun failedInstalls(): FailedInstalls?

    suspend fun setFailedInstalls(failed: FailedInstalls)

    /** The version of [addon] installed, when it is KJB's own (signed with its pinned certificate); null when there is none. */
    fun addonInstalled(addon: KjbAddon): String?

    /** Deletes the update APKs KJB downloaded. */
    suspend fun deleteDownloads()
}

/**
 * The update check, one at a time in [scope]: [checkWhileInFront] while KJB is in front (at most once an hour, and
 * quietly: an offer the user put off is not shown again, and what the last check found stays shown while it asks and
 * when no answer comes), [checkNow] from Settings (always asks, and shows any offer). [installed] is this KJB's version,
 * [addonsOffered] the add-on versions it pins ([offeredAddons]). The time of a check is kept before it asks, so a check
 * without an answer (no network, or GitHub's rate limit) still counts for the hour, and Check for updates counts too.
 */
class UpdateChecker(
    private val port: UpdatePort,
    private val installed: String,
    private val addonsOffered: List<AddonUpdate>,
    private val clock: () -> Long,
    private val scope: CoroutineScope,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val one = Mutex()

    /**
     * KJB is in front, until the job returned is cancelled (KJB went to the back): checks when due ([checkDue]), then
     * again an hour after the last check, whichever asked, and looks again at local midnight (Try later's end). Each
     * check is a job of its own in [scope], so one under way runs on when KJB goes.
     */
    fun checkWhileInFront(): Job = scope.launch {
        while (true) {
            scope.launch {
                one.withLock {
                    // The newer KJB the last check found shows at once: at a start (before the next check is due, and
                    // offline), after a Check for updates without an answer, and from midnight after Try later.
                    when (val shown = _state.value) {
                        is UpdateState.Checked -> if (shown.release?.apk != null) _state.value = asked(shown, manual = false)
                        else -> port.found()?.takeIf { Releases.newer(it.version, installed) }?.let { _state.value = asked(UpdateState.Checked(it, emptyList(), ask = false), manual = false) }
                    }
                    if (checkDue(port.lastCheck(), clock())) check(manual = false)
                }
            }.join()
            val now = clock()
            val midnight = LocalDate.ofEpochDay(today() + 1).atStartOfDay(zone()).toInstant().toEpochMilli()
            delay((minOf((port.lastCheck() ?: now) + HOUR_MS, midnight) - now).coerceIn(MIN_WAIT_MS, HOUR_MS))
        }
    }

    /** Check now: asks GitHub whatever the time; the sheet shows any offer. It runs on when the screen that asked closes. */
    suspend fun checkNow(): UpdateState = scope.async { one.withLock { check(manual = true) } }.await()

    /** Not now, or the sheet put away: it closes, and the check in front does not show this offer again (but a newer KJB). */
    fun dismiss() {
        val shown = _state.value as? UpdateState.Checked ?: return
        _state.value = shown.copy(ask = false)
        offerOf(shown)?.let { offer -> scope.launch { port.setDismissed(offer) } }
    }

    /**
     * An install of KJB [version] failed (its download, its check, Android's installer, or the install switch left off):
     * one more kept for that version; the sheet showing it says so, and offers Try later after [INSTALL_TRIES].
     */
    fun failed(version: String) {
        scope.launch {
            one.withLock {
                val failed = failedToday(version).let { it.copy(count = it.count + 1) }
                port.setFailedInstalls(failed)
                (_state.value as? UpdateState.Checked)?.takeIf { it.release?.version == version }?.let { _state.value = it.copy(failures = failed.count) }
            }
        }
    }

    /**
     * Try later, once KJB's install failed [INSTALL_TRIES] times: its sheet closes for the rest of the day (local time).
     * Kept first, then closed, after any check under way: that check would show the sheet again.
     */
    fun tryLater() {
        scope.launch {
            one.withLock {
                val shown = _state.value as? UpdateState.Checked ?: return@withLock
                val version = shown.release?.version ?: return@withLock
                if (shown.failures < INSTALL_TRIES) return@withLock
                port.setFailedInstalls(failedToday(version).copy(laterDay = today()))
                _state.value = shown.copy(ask = false)
            }
        }
    }

    private suspend fun check(manual: Boolean): UpdateState {
        // The check in front shows no Checking: an update sheet open over KJB would close under the user while it asks.
        if (manual) _state.value = UpdateState.Checking
        port.setLastCheck(clock())
        val result = when (val fetched = port.latest()) {
            // In front, no answer keeps what the last one found, its sheet too (back the day after Try later); the next
            // hour asks again.
            Fetched.NoAnswer -> (_state.value as? UpdateState.Checked)?.takeIf { !manual }?.let { asked(it, manual = false) } ?: UpdateState.Failed
            is Fetched.Answer -> {
                val release = fetched.release.takeIf { Releases.newer(it.version, installed) }
                // The APK of the update that made this KJB stays otherwise: the install ended KJB before it could delete it.
                if (release == null) port.deleteDownloads()
                port.setFound(release?.takeIf { it.apk != null })
                val addons = addonsOffered.filter { offered -> port.addonInstalled(offered.addon)?.let { Releases.newer(offered.version, it) } == true }
                asked(UpdateState.Checked(release, addons, ask = false), manual)
            }
        }
        _state.value = result
        return result
    }

    /**
     * [checked] as the sheet takes it: whether it shows ([UpdateState.Checked.ask]), and the failed installs of a newer
     * KJB with its file. That KJB always shows (everyone runs the latest KJB, 4.3): Not now never puts it off, Try later
     * does for the day it was tapped on. Any other offer shows unless Not now put it off. Check for updates shows any
     * offer, and the offer the sheet shows stays shown, even one put off that Check for updates showed again.
     */
    private suspend fun asked(checked: UpdateState.Checked, manual: Boolean): UpdateState.Checked {
        val offer = offerOf(checked) ?: return checked.copy(ask = false)
        val showing = (_state.value as? UpdateState.Checked)?.takeIf { it.ask }?.let(::offerOf)
        val kept = manual || offer == showing
        val release = checked.release?.takeIf { it.apk != null } ?: return checked.copy(ask = kept || offer != port.dismissed())
        val failed = failedToday(release.version)
        return checked.copy(ask = kept || failed.laterDay == null, failures = failed.count)
    }

    /** The failed installs kept for KJB [version]: none of another version, and none once the day of Try later is over. */
    private suspend fun failedToday(version: String): FailedInstalls =
        port.failedInstalls()?.takeIf { it.version == version && (it.laterDay == null || it.laterDay == today()) } ?: FailedInstalls(version, 0)

    /** Today on the phone's calendar ([LocalDate.toEpochDay]): Try later lasts until its midnight. */
    private fun today(): Long = Instant.ofEpochMilli(clock()).atZone(zone()).toLocalDate().toEpochDay()

    /** What [checked] offers, as one key: what Not now puts off. */
    private fun offerOf(checked: UpdateState.Checked): String? =
        if (checked.release == null && checked.addons.isEmpty()) null else "kjb:${checked.release?.version}" + checked.addons.joinToString("") { "/${it.addon.packageName}:${it.version}" }
}

/** The update check through Android: GitHub on the network, its times in app-private preferences, the add-ons' packages. */
private class AndroidUpdatePort(private val context: Context) : UpdatePort {
    private val prefs by lazy { context.getSharedPreferences("updates", Context.MODE_PRIVATE) }

    override suspend fun latest(): Fetched = withContext(Dispatchers.IO) {
        GitHubLatest(BuildConfig.UPDATE_REPO, USER_AGENT).fetch().also { if (it == Fetched.NoAnswer) Log.w(LOG_TAG, "update: no answer from GitHub") }
    }

    override suspend fun lastCheck(): Long? = withContext(Dispatchers.IO) { prefs.getLong(LAST_CHECK, -1).takeIf { it >= 0 } }

    override suspend fun setLastCheck(at: Long) = withContext(Dispatchers.IO) { prefs.edit { putLong(LAST_CHECK, at) } }

    override suspend fun dismissed(): String? = withContext(Dispatchers.IO) { prefs.getString(DISMISSED, null) }

    override suspend fun setDismissed(offer: String) = withContext(Dispatchers.IO) { prefs.edit { putString(DISMISSED, offer) } }

    override suspend fun found(): Release? = withContext(Dispatchers.IO) { prefs.getString(FOUND, null)?.let { decoded<Release>(it) } }

    override suspend fun setFound(release: Release?) = withContext(Dispatchers.IO) {
        prefs.edit { if (release == null) remove(FOUND) else putString(FOUND, Json.encodeToString(release)) }
    }

    override suspend fun failedInstalls(): FailedInstalls? = withContext(Dispatchers.IO) { prefs.getString(FAILED, null)?.let { decoded<FailedInstalls>(it) } }

    override suspend fun setFailedInstalls(failed: FailedInstalls) = withContext(Dispatchers.IO) { prefs.edit { putString(FAILED, Json.encodeToString(failed)) } }

    /** What KJB kept as JSON; null when it is not (any more) what this KJB reads. */
    private inline fun <reified T> decoded(json: String): T? = try {
        Json.decodeFromString<T>(json)
    } catch (_: IllegalArgumentException) {
        null
    }

    /** The add-on's version, when it is installed and signed with KJB's key (an add-on that is not KJB's is never updated). */
    override fun addonInstalled(addon: KjbAddon): String? {
        val info = context.packageManager.signed(addon.packageName) ?: return null
        return info.versionName?.takeIf { signedByPin(addon, signers(info)) }
    }

    override suspend fun deleteDownloads() = withContext(Dispatchers.IO) {
        val updates = File(context.noBackupFilesDir, SelfInstallPort.FOLDER)
        if (!updates.deleteRecursively()) Log.w(LOG_TAG, "update: a downloaded update could not be deleted")
    }

    private companion object {
        const val LAST_CHECK = "lastCheck"
        const val DISMISSED = "dismissed"
        const val FOUND = "found"
        const val FAILED = "failedInstalls"
    }
}

/**
 * A newer KJB's APK through Android, the add-on's way: downloaded into KJB's no-backup files with the models' downloader
 * (the release's size and SHA-256, resumed with HTTP Range, github.com and its asset host only), checked against the KJB
 * running ([isKjbUpdate]), and installed with a PackageInstaller session; Android's word comes back to [InstallReceiver].
 * The install replaces KJB, so a successful one ends this process.
 */
internal class SelfInstallPort(private val context: Context, private val apk: ReleaseApk) : InstallPort {
    /** Each release in a folder of its own, named by its whole SHA-256 ([Updates.installer] runs one at a time). */
    private val root = File(context.noBackupFilesDir, FOLDER)
    private val folder = File(root, apk.sha256)
    private val spec = ModelSpec(APK, apk.url, apk.sha256, apk.bytes)
    // Room for the APK twice: the install session copies it.
    private val store = ModelStore(folder, listOf(spec), folder, spareBytes = apk.bytes)
    private val file: File get() = store.file(spec)

    override suspend fun download(progress: suspend (Long, Long) -> Unit): Download {
        // What was downloaded for another release goes first: its install was cancelled when this one began.
        withContext(Dispatchers.IO) {
            root.listFiles()?.filter { it != folder }?.forEach { it.deleteRecursively() }
            File(context.cacheDir, FOLDER).deleteRecursively()
        }
        // The install's measure of room, so a download it would find no room for never starts.
        return ModelDownloader(store, USER_AGENT, hosts = GitHubReleases, freeBytes = { roomFor(context, it, apk.bytes) }, log = { Log.d(LOG_TAG, "update: $it") })
            .downloadAll(progress)
    }

    override fun verified(): Boolean {
        val packages = context.packageManager
        val own = packages.signed(context.packageName) ?: return false
        return verifiedUpdate(file, apk.sha256, ApkSigning(own.packageName, own.longVersionCode, signers(own)), packages::archiveSigning)
    }

    override fun discard() {
        if (!store.delete()) Log.w(LOG_TAG, "update: the downloaded file could not be deleted")
    }

    override fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    override fun unanswered(): Boolean = InstallReceiver.unanswered(InstallTarget.Kjb)

    override fun askAgain() = InstallReceiver.askAgain(context, InstallTarget.Kjb)

    override suspend fun install(mayCommit: () -> Boolean): InstallOutcome = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        InstallReceiver.abandonLeftBehind(installer, context.packageName)
        if (noRoomFor(context, folder, file.length())) return@withContext InstallOutcome.Failed(PackageInstaller.STATUS_FAILURE_STORAGE)
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            // Once KJB installed itself, its next update may go through without asking (Android 12+, with
            // UPDATE_PACKAGES_WITHOUT_USER_ACTION); else Android asks the user to confirm.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val session = try {
            installer.createSession(params)
        } catch (e: IOException) {
            Log.w(LOG_TAG, "update: no install session (${e.javaClass.simpleName})")
            return@withContext InstallOutcome.Failed(if (noRoomFor(context, folder, file.length()) || fullDisk(e)) PackageInstaller.STATUS_FAILURE_STORAGE else PackageInstaller.STATUS_FAILURE)
        }
        val outcome = InstallReceiver.expect(session, InstallTarget.Kjb)
        try {
            val whole = installer.openSession(session).use { open ->
                // The bytes the installer gets are the release's: hashed and counted as they go, else never committed.
                // Open first: room Android clears for the write can never take the APK from under the copy.
                val copied = file.inputStream().use { input ->
                    open.openWrite(INSTALL_NAME, 0, file.length()).use { out ->
                        copyVerified(input, out, apk.sha256, apk.bytes).also { if (it) open.fsync(out) }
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
                Log.w(LOG_TAG, "update: the file changed after its check, not installed")
                discard()
                InstallOutcome.Failed(PackageInstaller.STATUS_FAILURE_INVALID)
            }
        } catch (e: CancellationException) {
            runCatching { installer.abandonSession(session) }
            throw e
        } catch (e: IOException) {
            Log.w(LOG_TAG, "update: install not written (${e.javaClass.simpleName})")
            runCatching { installer.abandonSession(session) }
            InstallOutcome.Failed(if (fullDisk(e)) PackageInstaller.STATUS_FAILURE_STORAGE else PackageInstaller.STATUS_FAILURE)
        } catch (e: SecurityException) {
            Log.w(LOG_TAG, "update: install refused (${e.javaClass.simpleName})")
            runCatching { installer.abandonSession(session) }
            InstallOutcome.Failed(PackageInstaller.STATUS_FAILURE_BLOCKED)
        } finally {
            InstallReceiver.forget(session)
        }
    }

    companion object {
        /** Where the releases' folders are, in KJB's no-backup files. */
        const val FOLDER = "kjb-update"
        private const val APK = "KJB.apk"
        private const val INSTALL_NAME = "kjb.apk"
    }
}

/**
 * KJB's updates, process-wide: one [UpdateChecker] for KJB's repository ([BuildConfig.UPDATE_REPO]), and one installer
 * per release's APK, each the add-on's [AddonInstaller] over [SelfInstallPort].
 */
object Updates {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + logFailures)

    @Volatile
    private var checker: UpdateChecker? = null

    @Volatile
    private var installs: SingleInstall<Pair<String, ReleaseApk>, AddonInstaller>? = null

    fun checker(context: Context): UpdateChecker = checker ?: synchronized(this) {
        checker ?: UpdateChecker(AndroidUpdatePort(context.applicationContext), BuildConfig.VERSION_NAME, offeredAddons(KjbAddons.ALL), System::currentTimeMillis, scope)
            .also { checker = it }
    }

    /**
     * Installs [apk], KJB [version]: the same installer for the same file, so its download and state carry on; another
     * release's cancels the one before. Each failed try counts for that version ([UpdateChecker.failed]).
     */
    fun installer(context: Context, version: String, apk: ReleaseApk): AddonInstaller {
        val app = context.applicationContext
        val one = installs ?: synchronized(this) {
            installs ?: SingleInstall<Pair<String, ReleaseApk>, AddonInstaller>(
                make = { (release, file), before ->
                    AddonInstaller(SelfInstallPort(app, file), pinned = true, scope, onFailed = { checker(app).failed(release) }, after = before)
                },
                cancel = AddonInstaller::cancel,
            ).also { installs = it }
        }
        return one.get(version to apk)
    }
}
