package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.lyrify.books.IosBooks
import app.lyrify.data.IosStartedOver
import app.lyrify.data.StartedOver
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.library.search.RecentSearchesFile
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

/** Settings as the iPhone draws it: what it says of a file KJB could not read (u-plan.md A18), and of notifications that are off. */
@OptIn(ExperimentalTestApi::class)
class SettingsIosTest {
    private val own = OwnSettings()

    /** KJB's own folder, where all its stores but Huddle's leave their notes. */
    private val folder = IosHuddleGraph.launchFolder()
    private val playlists = StartedOver(FileSystem.SYSTEM, folder, "playlists")
    private val searches = StartedOver(FileSystem.SYSTEM, folder, RecentSearchesFile.NOTE)

    @BeforeTest
    fun open() {
        FileSystem.SYSTEM.createDirectories(folder)
        letGo()
        own.start()
    }

    @AfterTest
    fun close() {
        letGo()
        own.close()
    }

    @Test
    fun aFileKjbCouldNotReadIsToldOfOverPlaybackUntilStartFresh() {
        playlists.mark()
        toldOfUntilStartFresh()
        assertFalse(playlists.pending)
    }

    @Test
    fun nothingIsSaidOfRecentSearchesWhichKeepNoCopy() = runTest {
        searches.mark()
        assertFalse(IosStartedOver.told())
        playlists.mark()
        assertTrue(IosStartedOver.told(), "beside another's")
    }

    @Test
    fun aHuddleKjbCouldNotReadIsToldOfAndStartFreshClearsItsNote() {
        FileSystem.SYSTEM.createDirectories(folder / "huddle")
        FileSystem.SYSTEM.write(folder / "huddle" / "huddle.json") { writeUtf8("not a huddle") }
        // Read by its real store, which starts over and leaves the note where it does.
        assertFalse(runBlocking { huddle().huddle.state.first() }.standIn)
        toldOfUntilStartFresh()
        assertFalse(note("huddle").pending)
    }

    @Test
    fun startFreshLeavesTheNoticeForAStoreThatStillCannotBeReadAndTheNextOneClearsIt() = runComposeUiTest {
        // A folder in the file's place.
        val file = own.folder / "datastore" / "playlists.json"
        FileSystem.SYSTEM.createDirectories(file)
        // KJB's own notes are empty, so one made again is told from this.
        val left = folder / "playlists-started-over"
        FileSystem.SYSTEM.write(left) { writeUtf8("before") }
        openSettings()
        startFresh()
        waitUntil("the note of playlists that cannot be read is not made again", 10_000) { FileSystem.SYSTEM.metadataOrNull(left)?.size == 0L }
        assertTrue(told(), "the notice is gone")
        FileSystem.SYSTEM.delete(file)
        startFresh()
        waitUntil("the notice stays", 10_000) { !told() }
        assertFalse(playlists.pending)
    }

    @Test
    fun startFreshTappedBeforeTheBooksAreReadNeedsNoSecondTap() = runComposeUiTest {
        // Started over a launch ago. Nothing has asked for the books in this one, so their read begins with the tap's own question:
        // in KJB's own folder, where another test may have left some.
        FileSystem.SYSTEM.deleteRecursively(folder / "datastore" / "books.json")
        note("books").mark()
        openSettings()
        startFresh()
        waitUntil("Start fresh asked no store", 10_000) { !note("books").pending }
        // They are asked on the main queue, which each wait here runs too. A store's first read may be slow on a busy Mac.
        assertTrue(mainUntil(30.seconds) { !told() }, "one tap was not enough")
        assertFalse(note("books").pending)
        // Had the tap asked no store, the one made by the next line would not have read them yet. A tap that asks and does not
        // wait for the read is caught by the test of the one store that cannot be read.
        assertTrue(IosBooks.store().readable, "the notice went and no one read the books")
    }

    @Test
    fun startFreshKeepsTheNoteOfTheOneStoreThatCannotBeRead() {
        val files = mapOf(
            "settings" to own.file,
            "playlists" to own.folder / "datastore" / "playlists.json",
            "books" to own.folder / "datastore" / "books.json",
            RecentSearchesFile.NOTE to own.folder / "search-history.json",
            "huddle" to folder / "huddle" / "huddle.json",
        )
        // Every store's answer in one failure.
        val kept = files.mapValues { (store, file) ->
            own.start(SettingsJson.encode(Settings()))
            FileSystem.SYSTEM.delete(file, mustExist = false)
            // A folder in the file's place.
            FileSystem.SYSTEM.createDirectories(file)
            own.start()
            val books = IosBooks.store { own.folder }
            assertTrue(mainUntil(30.seconds) { books.ready.value }, "with $store not to be read, the books' first read does not end")
            huddle()
            files.keys.forEach { note(it).mark() }
            // Off the main thread: books are asked on it. Five stores are read, which may be slow on a busy Mac.
            val left = CoroutineScope(Dispatchers.Default).async { IosStartedOver.startFresh() }
            assertTrue(mainUntil(30.seconds) { left.isCompleted }, "with $store not to be read, Start fresh does not end")
            files.keys.filter { note(it).pending }.also {
                letGo()
                own.close()
            }
        }
        assertEquals(files.keys.associateWith { listOf(it) }, kept, "the notes kept with each store not to be read")
    }

    @Test
    fun notificationsRefusedAreToldOfUntilKjbComesBackWithThemAllowed() = runComposeUiTest {
        refused = true
        lateinit var front: LifecycleRegistry
        val owner = object : LifecycleOwner {
            override val lifecycle: Lifecycle get() = front
        }
        front = LifecycleRegistry.createUnsafe(owner).apply { currentState = Lifecycle.State.RESUMED }
        settings(owner)
        waitFor(hasText("Notifications are off", substring = true))
        onNodeWithText("Friends can't reach you while KJB is closed.", substring = true).assertExists()
        assertFalse(told(), "a file not read")
        onNode(hasText("Turn on") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals(1, turnedOn)
        // Out to the phone's settings, and back.
        runOnIdle { front.currentState = Lifecycle.State.CREATED }
        refused = false
        runOnIdle { front.currentState = Lifecycle.State.RESUMED }
        waitUntil("the row stays", 10_000) { !silent() }
    }

    @Test
    fun notificationsAllowedAreNotToldOf() = runComposeUiTest {
        settings()
        waitUntil("Settings never asked", 10_000) { looks > 0 }
        waitForIdle()
        assertFalse(silent())
    }

    /** The note of [store], where it leaves it. */
    private fun note(store: String) = StartedOver(FileSystem.SYSTEM, if (store == "huddle") folder / "huddle" else folder, store)

    /** The process's Huddle over its real files, with no network. */
    private fun huddle(): IosHuddleGraph {
        val plist = mapOf("KJBHuddleHost" to "kjb-huddle.test", "KJBHuddleDomain" to "kjb.test", "CFBundleShortVersionString" to "4.6.0")
        return IosHuddleGraph.graph({ folder }, plist::get, { Offline }, documents = { own.songs }) { false }
    }

    /** Huddle and the books, which [own] does not let go, and every note. */
    private fun letGo() {
        runBlocking { IosHuddleGraph.close() }
        FileSystem.SYSTEM.deleteRecursively(folder / "huddle")
        IosBooks.close()?.let { work -> assertTrue(mainUntil { work.isCompleted }, "books not closed") }
        StartedOver.all(FileSystem.SYSTEM, folder).forEach { it.clear() }
    }

    /** Settings opened, its notice over Playback, and none after Start fresh. */
    private fun toldOfUntilStartFresh() = runComposeUiTest {
        openSettings()
        onNodeWithText("KJB kept a copy and started over.", substring = true).assertExists()
        startFresh()
        waitUntil("the notice stays", 10_000) { !told() }
    }

    private fun ComposeUiTest.openSettings() {
        settings()
        waitUntil("no notice", 10_000) { told() }
    }

    /** iOS's own answer ends a process with no app bundle, as the tests' is. */
    private var refused = false
    private var looks = 0
    private var turnedOn = 0
    private val graph = object : UiGraph by IosUiGraph {
        override suspend fun noticesRefused() = refused.also { looks++ }
    }

    private fun ComposeUiTest.settings(owner: LifecycleOwner? = null) = setContent {
        CompositionLocalProvider(
            LocalToasts provides rememberToastState(null), LocalUiGraph provides graph, LocalNavigator provides Navigator(NavState.start(DockTab.TOOLS)),
            LocalLifecycleOwner provides (owner ?: LocalLifecycleOwner.current),
        ) {
            LyrifyTheme { IosSettingsScreen(Settings(), null, onTurnOn = { turnedOn++ }) }
        }
    }

    private fun ComposeUiTest.silent() = onAllNodes(hasText("Notifications are off", substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.told() = onAllNodes(hasText("Some of your data could not be read")).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.startFresh() = onNode(hasText("Start fresh") and hasClickAction()).performClick()
}
