package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.lyrify.books.IosBooks
import app.lyrify.data.IosStartedOver
import app.lyrify.data.StartedOver
import app.lyrify.huddle.Accepted
import app.lyrify.huddle.HttpAnswer
import app.lyrify.huddle.HttpPort
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.library.search.RecentSearchesFile
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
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
        befriended()
        refused = true
        val phone = Phone()
        settings(phone)
        waitFor(hasText("Notifications are off", substring = true))
        onNodeWithText("Friends can't reach you while KJB is closed.", substring = true).assertExists()
        assertFalse(told(), "a file not read")
        onNode(hasText("Turn on") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals(1, turnedOn)
        runOnIdle { phone.outAndBack() }
        waitUntil("KJB came back and Settings did not ask again", 10_000) { looks == 2 }
        waitForIdle()
        assertTrue(toldOff(), "back with them still off, the row is gone")
        refused = false
        runOnIdle { phone.outAndBack() }
        waitUntil("the row stays", 10_000) { !toldOff() }
    }

    @Test
    fun anAnswerToAnOlderLookThatComesLastIsNotTaken() = anOlderAnswerComesLast(newer = true)

    @Test
    fun aRefusalFromAnOlderLookThatComesLastIsNotTaken() = anOlderAnswerComesLast(newer = false)

    /** Two looks: the second says whether they are refused, [newer], and then the first says the opposite. */
    private fun anOlderAnswerComesLast(newer: Boolean) = runComposeUiTest {
        befriended()
        val asked = mutableListOf<Continuation<Boolean>>()
        answer = { suspendCoroutine { asked += it } }
        val phone = Phone()
        settings(phone)
        waitUntil("Settings never asked", 10_000) { asked.size == 1 }
        runOnIdle { phone.outAndBack() }
        waitUntil("KJB came back and Settings did not ask again", 10_000) { asked.size == 2 }
        asked[1].resume(newer)
        waitUntil("the newer look does not end", 10_000) { asked[1].context.job.isCompleted }
        if (newer) waitFor(hasText("Notifications are off", substring = true)) else waitForIdle()
        val before = huddleAsked
        asked[0].resume(!newer)
        // Over once its answer was taken or dropped.
        waitUntil("the older look does not end", 10_000) { asked[0].context.job.isCompleted }
        waitForIdle()
        // A refusal taken asks Huddle for the friends at once, and its row comes only once they are read.
        assertEquals(before to newer, huddleAsked to toldOff(), "the older look's answer was taken over the newer one's")
    }

    @Test
    fun notificationsRefusedAreNotToldOfWithoutAFriend() = runComposeUiTest {
        keepHuddle(folder, HuddleState(name = "Auk"))
        assertFalse(runBlocking { huddle().huddle.state.first() }.standIn)
        refused = true
        settings()
        waitUntil("Settings never asked", 10_000) { looks > 0 }
        waitForIdle()
        assertFalse(toldOff(), "it speaks of friends to someone who has none")
        // The first friend while Settings is open, and the last one gone: the row follows, with no new look.
        val huddle = huddle().huddle
        val wren = runBlocking { assertIs<Accepted.Joined>(huddle.accept(checkNotNull(huddle.parse(inviteLink("Wren"))))) }.friend
        waitFor(hasText("Notifications are off", substring = true))
        runBlocking { assertTrue(huddle.remove(wren.id)) }
        waitUntil("the row stays with the last friend gone", 10_000) { !toldOff() }
        assertEquals(1, looks)
    }

    @Test
    fun notificationsRefusedAreNotToldOfWhileHuddleCannotBeRead() = runComposeUiTest {
        keepHuddle(folder, HuddleState(name = "Auk", friends = listOf(IosShellTest.wren)))
        allowHuddle(folder, read = false)
        assertTrue(runBlocking { huddle().huddle.state.first() }.standIn)
        refused = true
        settings()
        waitUntil("Settings never asked", 10_000) { looks > 0 }
        waitForIdle()
        assertFalse(toldOff(), "it speaks of friends KJB cannot read")
        allowHuddle(folder, read = true)
        // Read again on its backoff, up to 30 s between two tries (ReadAgain).
        waitFor(hasText("Notifications are off", substring = true), timeout = 40_000)
        assertEquals(1, looks)
    }

    @Test
    fun aFileNotReadAndNotificationsRefusedAreToldOfTogetherWithALineBetween() = runComposeUiTest {
        befriended()
        playlists.mark()
        refused = true
        openSettings()
        waitFor(hasText("Notifications are off", substring = true))
        assertEquals(listOf(false, true), listOf("Some of your data could not be read", "Notifications are off").map { title ->
            val row = onNode(hasText(title, substring = true)).captureToImage().toPixelMap()
            // The line starts after the icon.
            val (before, after) = with(density) { 48.dp.roundToPx() to 120.dp.roundToPx() }
            row[before, 0] != row[after, 0]
        }, "a line over each row")
        startFresh()
        waitUntil("the notice stays", 10_000) { !told() }
        assertTrue(toldOff(), "Start fresh took the other row too")
    }

    @Test
    fun notificationsAllowedAreNotToldOf() = runComposeUiTest {
        befriended()
        settings()
        waitUntil("Settings never asked", 10_000) { looks > 0 }
        waitForIdle()
        assertFalse(toldOff())
    }

    /** The note of [store], where it leaves it. */
    private fun note(store: String) = StartedOver(FileSystem.SYSTEM, if (store == "huddle") folder / "huddle" else folder, store)

    /** A Huddle with a friend, read by its store. */
    private fun befriended() {
        keepHuddle(folder, HuddleState(name = "Auk", friends = listOf(IosShellTest.wren)))
        assertEquals(1, runBlocking { huddle().huddle.state.first() }.friends.size)
    }

    /** The process's Huddle over its real files, with no network but a yes to an invite it joins. */
    private fun huddle(): IosHuddleGraph {
        val plist = mapOf("KJBHuddleHost" to "kjb-huddle.test", "KJBHuddleDomain" to "kjb.test", "CFBundleShortVersionString" to "4.6.0")
        val server = HttpPort { request -> if (request.url.endsWith("/invites/accept")) HttpAnswer.Answered(200, emptyMap(), "{}".encodeToByteArray()) else HttpAnswer.Unsent }
        return IosHuddleGraph.graph({ folder }, plist::get, { server }, documents = { own.songs }) { false }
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
    private var huddleAsked = 0
    private var turnedOn = 0
    private var answer: suspend () -> Boolean = { refused.also { looks++ } }
    private val graph = object : UiGraph by IosUiGraph {
        override val huddle get() = this@SettingsIosTest.huddle().huddle.also { huddleAsked++ }
        override suspend fun noticesRefused() = answer()
    }

    /** KJB in front, and out to the phone's settings and back. */
    private class Phone : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }

        fun outAndBack() {
            lifecycle.currentState = Lifecycle.State.CREATED
            lifecycle.currentState = Lifecycle.State.RESUMED
        }
    }

    private fun ComposeUiTest.settings(owner: LifecycleOwner? = null) = setContent {
        CompositionLocalProvider(
            LocalToasts provides rememberToastState(null), LocalUiGraph provides graph, LocalNavigator provides Navigator(NavState.start(DockTab.TOOLS)),
            LocalLifecycleOwner provides (owner ?: LocalLifecycleOwner.current),
        ) {
            LyrifyTheme { IosSettingsScreen(Settings(), null, onTurnOn = { turnedOn++ }) }
        }
    }

    private fun ComposeUiTest.toldOff() = onAllNodes(hasText("Notifications are off", substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.told() = onAllNodes(hasText("Some of your data could not be read")).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.startFresh() = onNode(hasText("Start fresh") and hasClickAction()).performClick()
}
