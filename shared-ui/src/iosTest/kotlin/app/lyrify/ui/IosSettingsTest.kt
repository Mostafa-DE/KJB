package app.lyrify.ui

import app.lyrify.settings.HuddleSettings
import app.lyrify.settings.IosSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import platform.Foundation.NSHomeDirectory
import kotlin.random.Random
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
    private val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-settings-${Random.nextLong().toULong()}"
    private val file = folder / "datastore" / "settings.json"

    /** KJB started (again): the store before let go, and the next one over [folder]. */
    private suspend fun start() {
        IosSettings.close()
        IosSettings.store { folder }
    }

    private fun write(text: String) {
        files.createDirectories(checkNotNull(file.parent))
        files.write(file) { writeUtf8(text) }
    }

    private fun read(path: Path): String = files.read(path) { readUtf8() }

    @BeforeTest
    fun open() = runBlocking { start() }

    @AfterTest
    fun close() = runBlocking {
        IosSettings.close()
        files.deleteRecursively(folder)
    }

    @Test
    fun askedToNotifyAndWifiOnlyAreStillSetWhenKjbStartsAgain() = runBlocking {
        val asked = Settings().let { it.copy(nav = it.nav.copy(huddleNotificationsAsked = true), huddle = it.huddle.copy(wifiOnly = true)) }
        assertTrue(IosUiGraph.settings.update { asked })
        start()
        assertEquals(asked, IosUiGraph.settings.settings.first())
    }

    @Test
    fun everyScreenHasTheOneStore() = assertSame(IosUiGraph.settings, IosUiGraph.settings)

    @Test
    fun anUnreadableFileGivesTheDefaultsAndIsKeptAside() = runBlocking {
        write("not settings")
        assertEquals(Settings(), IosUiGraph.settings.settings.first())
        val copy = files.listOrNull(folder).orEmpty().filter { it.name.startsWith("settings-corrupt-") }
        assertEquals(listOf("not settings"), copy.map(::read))
        assertTrue(files.exists(folder / "settings-started-over"))
    }

    @Test
    fun aFileAndroidWroteReadsTheSame() = runBlocking {
        val android = Settings(huddle = HuddleSettings(wifiOnly = true, sendFile = false)).let { it.copy(display = it.display.copy(pureBlack = true)) }
        // What Android's SettingsSerializer writes.
        write(SettingsJson.encode(android))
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
