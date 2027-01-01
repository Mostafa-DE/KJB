package app.lyrify.settings

import app.lyrify.syncFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.FileHandle
import okio.FileMetadata
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Source
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The iPhone's settings.json ([OkioSettingsFiles]), held to what SettingsRepository and SettingsSerializer do on Android
 * (:app's SettingsStoreTest, which holds SettingsJson too). Made-up names only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OkioSettingsFilesTest {
    private val files = FileSystem.SYSTEM
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-settings-${Random.nextLong().toULong()}").also { files.createDirectories(it) }
    private val file = folder / "datastore" / "settings.json"
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val log = MutableStateFlow<List<String>>(emptyList())
    private val logged: List<String> get() = log.value

    @AfterTest
    fun close() = runBlocking {
        scope.coroutineContext.job.cancelAndJoin()
        files.deleteRecursively(folder)
    }

    private fun store(at: Path = file, scope: CoroutineScope = this.scope, fileSystem: FileSystem = files, sync: (Path) -> Unit = ::syncFile) =
        OkioSettingsFiles(fileSystem, at, folder, scope, clock = { 1_800_000_000_000L }, sync) { line -> log.update { it + line } }

    /** The file as a phone locked since its restart has it: no read of it works while [refuses] throws; each is told to [asked]. */
    private inner class Locked(private val asked: () -> Unit = {}, var refuses: (() -> Throwable)?) : ForwardingFileSystem(files) {
        override fun source(file: Path): Source {
            asked()
            refuses?.let { throw it() }
            return super.source(file)
        }
    }

    private fun write(path: Path, text: String) {
        files.createDirectories(checkNotNull(path.parent))
        files.write(path) { writeUtf8(text) }
    }

    private fun read(path: Path): String? = if (files.exists(path)) files.read(path) { readUtf8() } else null

    private fun names(): Set<String> = files.list(folder).map { it.name }.toSet()

    private fun asked(settings: Settings) = settings.copy(nav = settings.nav.copy(huddleNotificationsAsked = true), huddle = settings.huddle.copy(wifiOnly = true))

    @Test
    fun `no settings_json reads as the defaults and writes nothing`() = runBlocking {
        assertEquals(Settings(), store().settings.first())
        assertEquals(null, read(file))
        assertEquals(emptyList(), logged)
    }

    @Test
    fun `a change is kept as the JSON Android writes and a new store over the same file reads it back`() = runBlocking {
        val first = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val store = store(scope = first)
        assertTrue(store.update(::asked))
        assertEquals(asked(Settings()), store.settings.first())
        assertEquals(SettingsJson.encode(asked(Settings())), read(file))
        first.coroutineContext.job.cancelAndJoin()

        assertEquals(asked(Settings()), store().settings.first())
    }

    @Test
    fun `a settings_json Android wrote reads back the same and a change keeps the rest of it`() = runBlocking {
        write(file, ANDROID_SETTINGS)
        val android = checkNotNull(SettingsJson.decode(ANDROID_SETTINGS))
        assertEquals(ANDROID_SETTINGS, SettingsJson.encode(android))
        val store = store()
        assertEquals(android, store.settings.first())
        assertEquals(ANDROID_SETTINGS, read(file))
        assertTrue(store.update { it.copy(huddle = it.huddle.copy(wifiOnly = false)) })
        assertEquals(ANDROID_SETTINGS.replace("\"wifiOnly\":true", "\"wifiOnly\":false"), read(file))
    }

    @Test
    fun `a settings_json from a newer KJB gives what this version knows and a change writes it as this version's`() = runBlocking {
        val newer = """{"version":99,"huddle":{"wifiOnly":true,"later":1},"later":{}}"""
        write(file, newer)
        val store = store()
        assertEquals(Settings(huddle = HuddleSettings(wifiOnly = true)), store.settings.first())
        assertEquals(newer, read(file))
        assertEquals(setOf("datastore"), names())
        assertTrue(store.update(::asked))
        assertEquals(SettingsJson.encode(asked(Settings())), read(file))
    }

    @Test
    fun `a settings_json that is not settings is copied aside with its note as the one copy kept and the defaults start over`() = runBlocking {
        write(folder / "settings-corrupt-1.json", "an older copy")
        write(file, "not settings")
        val store = store()
        assertEquals(Settings(), store.settings.first())
        assertEquals(setOf("datastore", "settings-started-over", "settings-corrupt-1800000000000.json"), names())
        assertEquals("not settings", read(folder / "settings-corrupt-1800000000000.json"))
        assertEquals(listOf("settings unreadable: kept as settings-corrupt-1800000000000.json (12 bytes), starting over"), logged)
        assertEquals(SettingsJson.encode(Settings()), read(file))
        assertTrue(store.update(::asked))
        assertEquals(SettingsJson.encode(asked(Settings())), read(file))
    }

    @Test
    fun `an empty settings_json is copied aside with its note and the defaults start over`() = runBlocking {
        write(file, "")
        assertEquals(Settings(), store().settings.first())
        assertEquals(setOf("datastore", "settings-started-over", "settings-corrupt-1800000000000.json"), names())
        assertEquals("", read(folder / "settings-corrupt-1800000000000.json"))
        assertEquals(SettingsJson.encode(Settings()), read(file))
    }

    @Test
    fun `a screen open while settings_json cannot be read shows the defaults and then the kept settings once it can`() = runTest {
        write(file, ANDROID_SETTINGS)
        val reads = mutableListOf<Long>()
        val locked = Locked({ reads += currentTime }) { IOException("not permitted") }
        val shown = mutableListOf<Settings>()
        val store = store(scope = backgroundScope, fileSystem = locked)
        backgroundScope.launch { store.settings.toList(shown) }
        runCurrent()
        assertEquals(listOf(Settings()), shown)

        advanceTimeBy(100_000)
        assertEquals(listOf<Long>(0, 1_000, 3_000, 7_000, 15_000, 31_000, 61_000, 91_000), reads)
        assertEquals(listOf(Settings()), shown)
        assertEquals(listOf("settings unreadable: IOException, using the defaults"), logged)

        locked.refuses = null
        advanceTimeBy(30_000)
        assertEquals(listOf(Settings(), SettingsJson.decode(ANDROID_SETTINGS)), shown)
        assertEquals(ANDROID_SETTINGS, read(file))
    }

    @Test
    fun `the iPhone's setup reads nothing while settings_json cannot be read and then the kept settings once it can`() = runTest {
        // U1g: the defaults standing in must not show Welcome to someone who finished it.
        write(file, ANDROID_SETTINGS)
        val locked = Locked { IOException("not permitted") }
        val read = mutableListOf<Settings>()
        val store = store(scope = backgroundScope, fileSystem = locked)
        backgroundScope.launch { store.read.toList(read) }
        advanceTimeBy(10_000)
        assertEquals(emptyList(), read)

        locked.refuses = null
        advanceTimeBy(30_000)
        assertEquals(listOf(SettingsJson.decode(ANDROID_SETTINGS)), read)
    }

    @Test
    fun `what settings_json holds is there at once for the first frame and nothing where the store has to say`() {
        val locked = Locked { IOException("not permitted") }
        val store = store(fileSystem = locked)
        assertEquals(null, store.now(), "it can't be read")
        locked.refuses = null
        assertEquals(null, store.now(), "there is none")
        write(file, "not settings")
        assertEquals(null, store.now(), "it is not settings")
        // Only the store copies it aside and starts over.
        assertEquals("not settings" to setOf("datastore"), read(file) to names())
        write(file, ANDROID_SETTINGS)
        assertEquals(SettingsJson.decode(ANDROID_SETTINGS), store.now())
        assertEquals(emptyList(), logged)
    }

    @Test
    fun `a change made as soon as settings_json can be read shows at once on a screen still waiting to read it`() = runTest {
        write(file, ANDROID_SETTINGS)
        val locked = Locked { IOException("not permitted") }
        val shown = mutableListOf<Settings>()
        val store = store(scope = backgroundScope, fileSystem = locked)
        backgroundScope.launch { store.settings.toList(shown) }
        advanceTimeBy(8_000)
        locked.refuses = null
        assertTrue(store.update { it.copy(huddle = it.huddle.copy(wifiOnly = false)) })
        runCurrent()
        assertEquals(8_000, currentTime)
        assertEquals(SettingsJson.decode(ANDROID_SETTINGS)?.let { it.copy(huddle = it.huddle.copy(wifiOnly = false)) }, shown.last())
    }

    @Test
    fun `a failure that is no failed read is thrown`() = runTest {
        write(file, ANDROID_SETTINGS)
        val store = store(scope = backgroundScope, fileSystem = Locked { IllegalStateException("a bug") })
        assertIs<IllegalStateException>(runCatching { store.settings.first() }.exceptionOrNull())
        assertEquals(emptyList(), logged)
    }

    /** What catches a sync at DataStore's flush: the file is not whole yet then. */
    @Test
    fun `each write of settings_json is on storage before it takes the old one's place`() = runBlocking {
        val did = MutableStateFlow<List<String>>(emptyList())
        val moves = object : ForwardingFileSystem(files) {
            override fun atomicMove(source: Path, target: Path) {
                did.update { it + "move ${source.name} ${target.name}" }
                super.atomicMove(source, target)
            }
        }
        val store = store(fileSystem = moves, sync = { path -> did.update { it + "sync ${path.name} ${files.read(path) { readUtf8() }}" } })
        assertTrue(store.update { asked(Settings()) })
        assertEquals(listOf("sync settings.json.tmp ${SettingsJson.encode(asked(Settings()))}", "move settings.json.tmp settings.json"), did.value)
    }

    /** DataStore's memory is what the second first() reads. */
    @Test
    fun `a write of settings_json that cannot be put on storage is a failed one and the file and the settings before stay`() = runBlocking {
        write(file, ANDROID_SETTINGS)
        val store = store(fileSystem = files, sync = { throw IOException("not synced") })
        val before = store.settings.first()
        assertFalse(store.update { asked(Settings()) })
        assertEquals(before, store.settings.first())
        assertEquals(4, logged.count { it == "settings not written: IOException" })
        assertEquals(ANDROID_SETTINGS, files.read(file) { readUtf8() })
        assertEquals(listOf("settings.json"), files.list(checkNotNull(file.parent)).map { it.name })
    }

    @Test
    fun `an unreadable settings_json that cannot be started over yet stays while the defaults stand in`() = runTest {
        write(file, "not settings")
        var full = true
        val store = store(scope = backgroundScope, sync = { if (full) throw IOException("not synced") })
        assertEquals(Result.success(Settings()), runCatching { store.settings.first() })
        assertEquals("not settings", read(file))

        full = false
        assertEquals(Settings(), store.settings.first())
        assertEquals(SettingsJson.encode(Settings()), read(file))
    }

    @Test
    fun `a screen open while an unreadable settings_json cannot be started over shows the defaults and then the store once it can`() = runTest {
        write(file, "not settings")
        var full = true
        val shown = mutableListOf<Settings>()
        val store = store(scope = backgroundScope, sync = { if (full) throw IOException("not synced") })
        backgroundScope.launch { store.settings.toList(shown) }
        advanceTimeBy(2_000)
        assertEquals(listOf(Settings()), shown)
        assertEquals("not settings", read(file))

        full = false
        advanceTimeBy(2_000)
        assertEquals(listOf(Settings(), Settings()), shown)
        assertEquals(SettingsJson.encode(Settings()), read(file))
        assertTrue(store.update(::asked))
        runCurrent()
        assertEquals(listOf(Settings(), Settings(), asked(Settings())), shown)
    }

    @Test
    fun `a change while an unreadable settings_json cannot be started over gives false and never throws`() = runTest {
        write(file, "not settings")
        var full = true
        val store = store(scope = backgroundScope, sync = { if (full) throw IOException("not synced") })
        assertEquals(Result.success(false), runCatching { store.update(::asked) })
        assertEquals(4, logged.count { it.startsWith("settings not written: ") })
        assertEquals("not settings", read(file))

        full = false
        assertTrue(store.update(::asked))
        assertEquals(SettingsJson.encode(asked(Settings())), read(file))
    }

    @Test
    fun `changes made at the same time all stay`() = runBlocking {
        val store = store()
        listOf("Rips", "Calls").map { name ->
            scope.async { repeat(25) { n -> assertTrue(store.update { it.copy(library = it.library.copy(foldersToSkip = it.library.foldersToSkip + "$name $n")) }) } }
        }.awaitAll()
        val expected = listOf("Rips", "Calls").flatMap { name -> (0..<25).map { "$name $it" } }.toSet()
        assertEquals(expected, SettingsJson.decode(checkNotNull(read(file)))?.library?.foldersToSkip?.toSet())
    }

    @Test
    fun `an unreadable settings_json that cannot be copied stays as it is while the defaults stand in`() = runBlocking {
        write(file, "not settings")
        // A folder where the note goes: it cannot be made.
        files.createDirectory(folder / "settings-started-over")
        val store = store()
        assertEquals(Settings(), runCatching { store.settings.first() }.getOrNull())
        assertFalse(store.update(::asked))
        assertEquals("not settings", read(file))
        assertEquals(setOf("datastore", "settings-started-over"), names())
        assertTrue(logged.first().startsWith("settings unreadable: ") && logged.first().endsWith(", using the defaults"), "$logged")
    }

    @Test
    fun `a copy of an unreadable settings_json that the full disk cuts short is removed again`() = runBlocking {
        write(file, "not settings")
        val full = object : ForwardingFileSystem(files) {
            override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle =
                super.openReadWrite(file, mustCreate, mustExist).let { if (file.name.startsWith("settings-corrupt-")) Full(it) else it }
        }
        assertEquals(Settings(), store(fileSystem = full).settings.first())
        assertEquals("not settings", read(file))
        assertEquals(setOf("datastore", "settings-started-over"), names())
    }

    @Test
    fun `a copy made in the same millisecond before is never written over nor removed`() = runBlocking {
        val before = folder / "settings-corrupt-1800000000000.json"
        write(before, "from before")
        write(file, "not settings")
        assertEquals(Settings(), store().settings.first())
        assertEquals("not settings" to "from before", read(file) to read(before))
    }

    @Test
    fun `a copy from before stays when the folder cannot be listed whether or not the copy can be asked for`() = runBlocking {
        val before = folder / "settings-corrupt-1800000000000.json"
        write(before, "from before")
        write(file, "not settings")
        for (asked in listOf(true, false)) {
            val unlisted = object : ForwardingFileSystem(files) {
                override fun listOrNull(dir: Path): List<Path>? = null
                override fun metadataOrNull(path: Path): FileMetadata? = if (path == before && !asked) throw IOException("not permitted") else super.metadataOrNull(path)
            }
            // One store per file at a time.
            val own = CoroutineScope(Dispatchers.Default + SupervisorJob())
            assertEquals(Settings(), store(scope = own, fileSystem = unlisted).settings.first())
            own.coroutineContext.job.cancelAndJoin()
            assertEquals("not settings" to "from before", read(file) to read(before))
        }
    }

    /** [file] on a disk that takes its first 4 bytes. */
    private class Full(private val file: FileHandle) : FileHandle(true) {
        override fun protectedWrite(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) {
            file.write(fileOffset, array, arrayOffset, 4)
            throw IOException("no space left")
        }
        override fun protectedRead(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int): Int = file.read(fileOffset, array, arrayOffset, byteCount)
        override fun protectedFlush() = file.flush()
        override fun protectedResize(size: Long) = file.resize(size)
        override fun protectedSize(): Long = file.size()
        override fun protectedClose() = file.close()
    }

    @Test
    fun `two screens open while settings_json cannot be read both get the kept settings by the first read that works`() = runTest {
        write(file, ANDROID_SETTINGS)
        val locked = Locked { IOException("not permitted") }
        val store = store(scope = backgroundScope, fileSystem = locked)
        val shown = List(2) { mutableListOf<Settings>() }
        backgroundScope.launch { store.settings.toList(shown[0]) }
        advanceTimeBy(500)
        backgroundScope.launch { store.settings.toList(shown[1]) }
        advanceTimeBy(7_500)
        assertEquals(List(2) { listOf(Settings()) }, shown)
        locked.refuses = null
        // The first's next try is at 15 s, the second's at 15.5 s.
        advanceTimeBy(7_001)
        assertEquals(List(2) { listOf(Settings(), SettingsJson.decode(ANDROID_SETTINGS)) }, shown)
    }

    @Test
    fun `a settings_json that cannot be written is tried 4 times in all and then gives false and never throws`() = runBlocking {
        write(folder / "taken", "a file where the folder should be")
        assertFalse(store(folder / "taken" / "settings.json").update(::asked))
        assertEquals(4, logged.count { it.startsWith("settings not written: ") })
    }

    @Test
    fun `a change that leaves the settings as they are writes no file so one that cannot be written does not fail it`() = runBlocking {
        write(file, SettingsJson.encode(asked(Settings())))
        val unwritable = object : ForwardingFileSystem(files) {
            override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle = throw IOException("made up")
        }
        val store = store(fileSystem = unwritable)
        assertTrue(store.update { it.copy() })
        assertEquals(emptyList(), logged)
        assertFalse(store.update { Settings() })
        assertEquals(4, logged.count { it.startsWith("settings not written: ") })
    }

    private companion object {
        /** Every setting away from its default, as :app's SettingsStoreTest pins Android's text of it. TEST CHANGED: with fromPlaysCard (4.7.1), as there. */
        val ANDROID_SETTINGS: String =
            """{"version":7,""" +
            """"playback":{"rememberPlace":"ALL_SONGS","headsetButtons":false,"skipShortClips":false,"countPlayAfterPercent":70,"skipBackSeconds":15,"skipForwardSeconds":5,"connectDevices":[{"id":4,"name":"Example Buds"},{"id":9,"name":"Car Kit Demo"}]},""" +
            """"audio":{"levelling":"ALBUM","crossfadeSeconds":6},""" +
            """"library":{"tabs":[{"tab":"ALBUMS","shown":true},{"tab":"SONGS","shown":true},{"tab":"GENRES","shown":true},{"tab":"ARTISTS","shown":false},{"tab":"FOLDERS","shown":true},{"tab":"BOOKS","shown":false},{"tab":"PLAYLISTS","shown":false}],"foldersToSkip":["Recordings/Calls","Music/Voice Notes"],"showFileNames":true,"songSort":"RECENTLY_ADDED","songReversed":true,"songFilter":"PLAIN","albumSort":"YEAR","albumReversed":true,"artistSort":"MOST_SONGS","artistReversed":true,"listSorts":{"ALBUM":{"key":"FILE_NAME","reversed":true},"PLAYLIST":{"key":"PLAY_COUNT","reversed":false},"MOST_PLAYED":{"key":"TITLE","reversed":false},"FAVOURITES":{"key":"OWN","reversed":false}},"listPeriods":{"RECENTLY_ADDED":"ALL_TIME","RECENTLY_PLAYED":"DAYS_365","MOST_PLAYED":"DAYS_60"},"hiddenSongs":[{"path":"/storage/emulated/0/Music/Odds/Glass Steps.mp3","id":13},{"path":"/storage/emulated/0/Music/Singles/Copper Moon.mp3"}],"leftOutOfInsights":[{"path":"/storage/emulated/0/Music/Sleep/Rain on Tin.mp3","id":21},{"path":"/storage/emulated/0/Music/Kids/Paper Boats.mp3"}],"artistSplit":{"enabled":false,"separators":[";","&","with"],"exceptions":["Rowan & Fennick"]},"opensOn":"ALBUMS","findSimilarOnline":false},""" +
            """"lyrics":{"showWhenLocked":true,"textSize":"XL","textWeight":"REGULAR","textAlign":"CENTRE"},""" +
            """"playerUi":{"showLyrics":true,"flipHintShown":true,"recentQueueHintShown":true},""" +
            """"backup":{"automatic":true,"folderUri":"content://com.android.externalstorage.documents/tree/primary%3ABackups","made":["primary:Backups/KJB backup 2026-11-10.zip"]},""" +
            """"advanced":{"gaplessPlayback":false,"audioOffload":true,"notificationButtons":"SHUFFLE_REPEAT","levellingBoostDb":-4,"keepAlbumsGapless":false},""" +
            """"nav":{"favouritesTab":"ARTISTS","setupDone":false,"tourSeen":false,"whatsNewSeen":0,"notificationsDenied":false,"notificationDenials":0,"huddleNotificationsAsked":false,"settingsSections":{"LYRICS":true,"PLAYBACK":false},"recapSeen":"2026-10","recapRead":null,"recapDue":false},""" +
            """"display":{"theme":"DARK","pureBlack":true,"dock":[{"tab":"FAVOURITES","shown":true},{"tab":"LIBRARY","shown":true},{"tab":"QUEUES","shown":true},{"tab":"PLAYLISTS","shown":false},{"tab":"BOOKS","shown":true},{"tab":"DOWNLOADS","shown":false},{"tab":"TOOLS","shown":false},{"tab":"INSIGHTS","shown":true},{"tab":"HUDDLE","shown":false},{"tab":"SEARCH","shown":true}],"dockStyle":"SLIM","hideDockOnScroll":true},""" +
            """"widget":{"theme":"SYSTEM","transparency":35,"cover":false,"controls":["ADD","SHUFFLE"]},""" +
            """"suggestions":{"autoplay":false,"adventure":"DISCOVER","showReasons":false,"forYouCard":false,"fromPlaysCard":false,"soundPaused":true,"forYouHiddenUntil":1800003600000,"never":[{"path":"/storage/emulated/0/Music/Odds/Glass Steps.mp3","id":13,"at":1799913600000}],"notNow":[{"path":"/storage/emulated/0/Music/Singles/Copper Moon.mp3","at":1802592000000}],"weeklyMix":false,"weeklyDay":"THURSDAY","weeklyNotify":true,"weeklyHiddenUntil":1800604800000},""" +
            """"camp":{"control":"EVERYONE","membersAdd":true,"autoSend":false,"membersKeep":false,"lateMs":{"bluetooth:Harbour Buds":180,"wired":20},"keep":false,"join":"INVITE","reactionsSent":{"${"\uD83C\uDFB8"}":4,"${"\u2764\uFE0F"}":2,"${"\uD83D\uDC9C"}":1},"cleanWords":true,"membersInvite":true},""" +
            """"huddle":{"wifiOnly":true,"sendNoteSeen":true,"sendFile":false,"askFirst":false,"autoDownload":false,"received":"ASK_FIRST","openCamps":false}}"""
    }
}
