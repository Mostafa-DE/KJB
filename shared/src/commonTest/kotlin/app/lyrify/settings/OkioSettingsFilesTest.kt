package app.lyrify.settings

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The iPhone's settings.json ([OkioSettingsFiles]), held to what SettingsRepository and SettingsSerializer do on Android
 * (:app's SettingsStoreTest, which holds SettingsJson too). Made-up names only.
 */
class OkioSettingsFilesTest {
    private val files = FileSystem.SYSTEM
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-settings-${Random.nextLong().toULong()}").also { files.createDirectories(it) }
    private val file = folder / "datastore" / "settings.json"
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val log = MutableStateFlow<List<String>>(emptyList())
    private val logged: List<String> get() = log.value

    @AfterTest
    fun close() {
        scope.cancel()
        files.deleteRecursively(folder)
    }

    private fun store(at: Path = file, scope: CoroutineScope = this.scope) = OkioSettingsFiles(files, at, folder, scope, clock = { 1_800_000_000_000L }) { line -> log.update { it + line } }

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
        assertTrue(store.update(::asked))
        assertEquals(SettingsJson.encode(asked(Settings())), read(file))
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
    fun `a settings_json that cannot be written is tried 4 times in all and then gives false and never throws`() = runBlocking {
        write(folder / "taken", "a file where the folder should be")
        assertFalse(store(folder / "taken" / "settings.json").update(::asked))
        assertEquals(4, logged.count { it.startsWith("settings not written: ") })
    }

    private companion object {
        /** Every setting away from its default, as :app's SettingsStoreTest pins Android's text of it. */
        val ANDROID_SETTINGS: String =
            """{"version":6,""" +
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
            """"suggestions":{"autoplay":false,"adventure":"DISCOVER","showReasons":false,"forYouCard":false,"soundPaused":true,"forYouHiddenUntil":1800003600000,"never":[{"path":"/storage/emulated/0/Music/Odds/Glass Steps.mp3","id":13,"at":1799913600000}],"notNow":[{"path":"/storage/emulated/0/Music/Singles/Copper Moon.mp3","at":1802592000000}],"weeklyMix":false,"weeklyDay":"THURSDAY","weeklyNotify":true,"weeklyHiddenUntil":1800604800000},""" +
            """"camp":{"control":"EVERYONE","membersAdd":true,"autoSend":false,"membersKeep":false,"lateMs":{"bluetooth:Harbour Buds":180,"wired":20},"keep":false,"join":"INVITE","reactionsSent":{"${"\uD83C\uDFB8"}":4,"${"\u2764\uFE0F"}":2,"${"\uD83D\uDC9C"}":1},"cleanWords":true,"membersInvite":true},""" +
            """"huddle":{"wifiOnly":true,"sendNoteSeen":true,"sendFile":false,"askFirst":false,"autoDownload":false,"openCamps":false}}"""
    }
}
