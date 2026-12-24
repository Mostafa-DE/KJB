package app.lyrify.ui

import app.lyrify.settings.HuddleSettings
import app.lyrify.settings.IosSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSHomeDirectory
import platform.posix.chmod
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The settings the iPhone's screens read and change ([IosUiGraph]), over a folder of their own, each KJB started again a
 * new store over the same file. OkioSettingsFilesTest (:shared) holds the file itself.
 */
class IosSettingsTest {
    private val files = FileSystem.SYSTEM
    private val own = OwnSettings()

    private fun read(path: Path): String = files.read(path) { readUtf8() }

    @BeforeTest
    fun open() = own.start()

    @AfterTest
    fun close() = own.close()

    @Test
    fun askedToNotifyAndWifiOnlyAreStillSetWhenKjbStartsAgain() = runBlocking {
        val asked = Settings().let { it.copy(nav = it.nav.copy(huddleNotificationsAsked = true), huddle = it.huddle.copy(wifiOnly = true)) }
        assertTrue(IosUiGraph.settings.update { asked })
        own.start()
        assertEquals(asked, IosUiGraph.settings.settings.first())
    }

    @Test
    fun twoChangesMadeAtTheSameTimeAreBothKept() = runBlocking {
        repeat(20) {
            own.start(SettingsJson.encode(Settings()))
            listOf<(Settings) -> Settings>(
                { it.copy(nav = it.nav.copy(huddleNotificationsAsked = true)) },
                { it.copy(huddle = it.huddle.copy(wifiOnly = true)) },
            ).map { change -> async(Dispatchers.Default) { IosUiGraph.settings.update(change) } }.awaitAll()
            own.start()
            val kept = IosUiGraph.settings.settings.first()
            assertEquals(true to true, kept.nav.huddleNotificationsAsked to kept.huddle.wifiOnly)
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun aScreenOpenBeforeTheFileCanBeReadShowsTheKeptSettingsOnceItCan() = runBlocking {
        val kept = Settings(huddle = HuddleSettings(wifiOnly = true))
        own.start(SettingsJson.encode(kept))
        // As the phone has it before its first unlock after a restart: there, but not to be read. The graph's own store reads
        // it again in real time, so the waits here are real too.
        chmod(own.file.toString(), 0u)
        val shown = MutableStateFlow<Settings?>(null)
        val screen = launch(Dispatchers.Default) { IosUiGraph.settings.settings.collect { shown.value = it } }
        assertEquals(Settings(), withTimeoutOrNull(5_000) { shown.first { it != null } })
        chmod(own.file.toString(), 0x180u) // 0600
        assertEquals(SettingsJson.encode(kept), read(own.file))
        assertEquals(kept, withTimeoutOrNull(10_000) { shown.first { it == kept } })
        screen.cancel()
    }

    @Test
    fun everyScreenHasTheOneStore() = assertSame(IosUiGraph.settings, IosUiGraph.settings)

    @Test
    fun anUnreadableFileGivesTheDefaultsAndIsKeptAside() = runBlocking {
        own.start("not settings")
        assertEquals(Settings(), IosUiGraph.settings.settings.first())
        val copy = files.listOrNull(own.folder).orEmpty().filter { it.name.startsWith("settings-corrupt-") }
        assertEquals(listOf("not settings"), copy.map(::read))
        assertTrue(files.exists(own.folder / "settings-started-over"))
    }

    @Test
    fun aFileAndroidWroteReadsTheSame() = runBlocking {
        val android = Settings(huddle = HuddleSettings(wifiOnly = true, sendFile = false)).let { it.copy(display = it.display.copy(pureBlack = true)) }
        // What Android's SettingsSerializer writes.
        own.start(SettingsJson.encode(android))
        assertEquals(android, IosUiGraph.settings.settings.first())
    }

    @Test
    fun withNoFolderNamedTheyAreInApplicationSupportsKjbFolder() = runBlocking {
        IosSettings.close()
        val kept = NSHomeDirectory().toPath() / "Library" / "Application Support" / "KJB" / "datastore" / "settings.json"
        files.delete(kept, mustExist = false)
        try {
            assertTrue(IosUiGraph.settings.update { it.copy(huddle = it.huddle.copy(wifiOnly = true)) })
            assertTrue(files.exists(kept), "$kept")
        } finally {
            IosSettings.close()
            files.delete(kept, mustExist = false)
        }
    }
}
