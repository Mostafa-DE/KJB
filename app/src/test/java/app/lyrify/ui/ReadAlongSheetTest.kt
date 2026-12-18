package app.lyrify.ui

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.lyrify.BuildConfig
import app.lyrify.books.Book
import app.lyrify.books.BookKind
import app.lyrify.books.BookState
import app.lyrify.data.LedgerState
import app.lyrify.library.Library
import app.lyrify.library.song
import app.lyrify.models.NpuChips
import app.lyrify.reading.PdfText
import app.lyrify.reading.ReadAlong
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.reading.Shelf
import app.lyrify.reading.ShelfClock
import app.lyrify.reading.ShelfGraph
import app.lyrify.reading.ShelfId
import app.lyrify.reading.ShelfRecord
import app.lyrify.reading.ShelfView
import app.lyrify.reading.Stamp
import app.lyrify.reading.answered
import app.lyrify.reading.groupField
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Read-along's pairing on an audiobook's sheet (Q5): the shelf's PDFs, the book's own group's first and then by title;
 * a pick pairs it and, while battery use is not Unrestricted, shows Keep running with read-along's line; a paired book
 * shows why its run waits, Change PDF and Stop read-along. Tools' AI page shows read-along's run log. The book's sheet
 * offers Read along, and Tools its log, only while read-along is on: debug builds, until the held-out accuracy run passes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class ReadAlongSheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val clock = ShelfClock(PHONE, T0, { T0 })

    private fun record(id: ShelfId, kind: String, title: String, removed: Boolean = false) = id to ShelfRecord(
        id,
        JsonObject(listOfNotNull("kind" to JsonPrimitive(kind), "title" to JsonPrimitive(title), ("removed" to JsonPrimitive(true)).takeIf { removed }).toMap()),
        mapOf("title" to Stamp(T0, PHONE), "removed" to Stamp(T0, PHONE)),
    )

    /** An audiobook, its own PDF (answered the same book), and three other PDFs, one removed. */
    private val shelf = Shelf(
        records = mapOf(
            record(BOOK, "AUDIOBOOK", "Salt Lattice"),
            record(OWN, "PDF", "Zinc Notes"),
            record(MANGO, "PDF", "Mango Grove"),
            record(APPLE, "PDF", "apple orchard"),
            record(GONE, "PDF", "Brass Bell", removed = true),
        ),
    ).answered(BOOK, OWN, true, clock)

    private fun view(shelf: Shelf = this.shelf) = ShelfView(shelf, PHONE, emptyMap(), emptySet(), emptyList())

    private val members get() = view().identity.groupOf(BOOK)

    /** The activity's toasts, which a sheet's window needs. */
    @Composable
    private fun Toasts(content: @Composable () -> Unit) = CompositionLocalProvider(LocalToasts provides remember { ToastState() }) { LyrifyTheme(content = content) }

    @After
    fun cleanUp() {
        ReadAlong.on = BuildConfig.READ_ALONG
        ReadAlong.unread.value = emptyMap()
        ReadAlong.modelFile(ApplicationProvider.getApplicationContext()).delete()
    }

    @Test
    fun `a book's sheet offers Read along while read-along is on`() {
        ReadAlong.on = true
        compose.setContent {
            CompositionLocalProvider(LocalNavigator provides remember { Navigator(NavState.start(DockTab.LIBRARY)) }) {
                Toasts { BookActionsSheet(Book(PATH, BookKind.SINGLE, "Salt Lattice", null, listOf(song(PATH, isAudiobook = true))), BookState(), Library.of(listOf(song(PATH, isAudiobook = true)), Settings()), members, onBookPage = null) {} }
            }
        }
        compose.onNodeWithText("Read along").assertIsDisplayed()
    }

    @Test
    fun `with read-along off a book's sheet has no Read along`() {
        ReadAlong.on = false
        compose.setContent {
            CompositionLocalProvider(LocalNavigator provides remember { Navigator(NavState.start(DockTab.LIBRARY)) }) {
                Toasts { BookActionsSheet(Book(PATH, BookKind.SINGLE, "Salt Lattice", null, listOf(song(PATH, isAudiobook = true))), BookState(), Library.of(listOf(song(PATH, isAudiobook = true)), Settings()), members, onBookPage = null) {} }
            }
        }
        compose.onNodeWithText("Remove from shelf").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Read along").fetchSemanticsNodes().size)
    }

    @Test
    fun `the PDFs to pair are the book's own group's first, then the rest by title, never a removed one`() {
        assertEquals(listOf(OWN, APPLE, MANGO), ReadAlong.pdfs(view(), members))
    }

    @Test
    fun `another group's PDFs show once, as their first by title`() {
        val grouped = shelf.copy(records = shelf.records + record(KIWI, "PDF", "Kiwi Field")).answered(MANGO, APPLE, true, clock)
        assertEquals(listOf(OWN, APPLE, KIWI), ReadAlong.pdfs(view(grouped), view(grouped).identity.groupOf(BOOK)))
    }

    @Test
    fun `a pick pairs the PDF, then asks to keep running while battery use is not Unrestricted`() {
        val picked = mutableListOf<ShelfId?>()
        var dismissed = false
        compose.setContent {
            Toasts { ReadAlongSheet(view(), members, hold = null, keepRunning = true, onPair = { picked += it }, onOpenAppInfo = {}) { dismissed = true } }
        }
        compose.onNodeWithText("Mango Grove").performClick()
        assertEquals(listOf<ShelfId?>(MANGO), picked)
        compose.onNodeWithText("Keep running").assertIsDisplayed()
        compose.onNodeWithText("Your phone may stop read-along at night. Set battery use to Unrestricted so it can finish.").assertIsDisplayed()
        compose.onNodeWithText("Not now").performClick()
        compose.waitForIdle()
        assertEquals(true, dismissed)
    }

    @Test
    fun `a pick with battery use Unrestricted pairs it and closes`() {
        var dismissed = false
        compose.setContent { Toasts { ReadAlongSheet(view(), members, hold = null, keepRunning = false, onPair = {}, onOpenAppInfo = {}) { dismissed = true } } }
        compose.onNodeWithText("apple orchard").performClick()
        compose.waitForIdle()
        assertEquals(true, dismissed)
        assertEquals(0, compose.onAllNodesWithText("Keep running").fetchSemanticsNodes().size)
    }

    @Test
    fun `a paired book shows why its run waits, and Change PDF and Stop read-along`() {
        val paired = shelf.edited(members, ReadAlong.EBOOK, JsonPrimitive(APPLE.hex), clock)
        val picked = mutableListOf<ShelfId?>()
        var opened = 0
        compose.setContent {
            Toasts { ReadAlongSheet(view(paired), members, hold = ReadAlong.Hold.BATTERY, keepRunning = false, onPair = { picked += it }, onOpenAppInfo = { opened++ }) {} }
        }
        compose.onNodeWithText("Waiting for battery settings").assertIsDisplayed()
        compose.onNodeWithText("Your phone didn't let read-along run in the background. Set battery use to Unrestricted.").assertIsDisplayed()
        compose.onNodeWithText("Open App info").performClick()
        assertEquals(1, opened)
        compose.onNodeWithText("Stop read-along").performClick()
        assertEquals(listOf<ShelfId?>(null), picked)
    }

    @Test
    fun `a stuck book's sheet says read-along stopped and how to start it again`() {
        val paired = shelf.edited(members, ReadAlong.EBOOK, JsonPrimitive(APPLE.hex), clock)
        compose.setContent { Toasts { ReadAlongSheet(view(paired), members, hold = ReadAlong.Hold.STUCK, keepRunning = false, onPair = {}, onOpenAppInfo = {}) {} } }
        compose.onNodeWithText("Read-along stopped").assertIsDisplayed()
        compose.onNodeWithText("Read-along couldn't read this book's audio. Play the book to try again.").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Open App info").fetchSemanticsNodes().size)
    }

    @Test
    fun `a book whose run ended before its PDF was read says so, and that playing the book tries again`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val paired = shelf.edited(members, ReadAlong.EBOOK, JsonPrimitive(APPLE.hex), clock)
        ReadAlong.modelFile(context).apply { parentFile?.mkdirs() }.writeText("model")
        // As the run's make leaves the book when its PDF's read ended to try again.
        ReadAlong.unread.value = mapOf(BOOK.hex to PdfText.Refusal.RETRY)
        // The hold the book's sheet reads (BookActionsSheet).
        val hold = ReadAlong.hold(context, members)
        compose.setContent { Toasts { ReadAlongSheet(view(paired), members, hold = hold, keepRunning = false, onPair = {}, onOpenAppInfo = {}) {} } }
        compose.onNodeWithText("PDF not read yet").assertIsDisplayed()
        compose.onNodeWithText("KJB couldn't read the PDF last time. Read-along tries again when you play the book.").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Open App info").fetchSemanticsNodes().size)
    }

    @Test
    fun `a PDF KJB can't read says why and that Change PDF picks another, never that a play tries again`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val paired = shelf.edited(members, ReadAlong.EBOOK, JsonPrimitive(APPLE.hex), clock)
        ReadAlong.modelFile(context).apply { parentFile?.mkdirs() }.writeText("model")
        var hold by mutableStateOf<ReadAlong.Hold?>(null)
        compose.setContent { Toasts { ReadAlongSheet(view(paired), members, hold = hold, keepRunning = false, onPair = {}, onOpenAppInfo = {}) {} } }
        for ((refusal, why) in listOf(
            PdfText.Refusal.LOCKED to "This PDF is locked. Choose another PDF with Change PDF.",
            PdfText.Refusal.DRM to "This PDF is locked. Choose another PDF with Change PDF.",
            PdfText.Refusal.TOO_BIG to "This PDF is too big for KJB to read its words. Choose another PDF with Change PDF.",
            PdfText.Refusal.UNREADABLE to "KJB couldn't open this PDF. Choose another PDF with Change PDF.",
        )) {
            // As the run's make leaves the book when its PDF was refused.
            ReadAlong.unread.value = mapOf(BOOK.hex to refusal)
            hold = ReadAlong.hold(context, members)
            compose.waitForIdle()

            compose.onNodeWithText("KJB can't read this PDF").assertIsDisplayed()
            compose.onNodeWithText(why).assertIsDisplayed()
            assertEquals(0, compose.onAllNodesWithText("PDF not read yet").fetchSemanticsNodes().size)
        }
    }

    @Test
    fun `the open sheet says so when the book's run ends before its PDF was read`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ReadAlong.on = true
        ReadAlong.modelFile(context).apply { parentFile?.mkdirs() }.writeText("model")
        // The shelf's view as its pass shows it, which no pass in this test makes.
        val shown = ShelfGraph::class.java.getDeclaredField("_view").apply { isAccessible = true }.get(ShelfGraph) as MutableStateFlow<*>
        val show = MutableStateFlow::class.java.getMethod("setValue", Any::class.java)
        show.invoke(shown, view(shelf.edited(members, ReadAlong.EBOOK, JsonPrimitive(APPLE.hex), clock)))
        try {
            compose.setContent {
                CompositionLocalProvider(LocalNavigator provides remember { Navigator(NavState.start(DockTab.LIBRARY)) }) {
                    Toasts { BookActionsSheet(Book(PATH, BookKind.SINGLE, "Salt Lattice", null, listOf(song(PATH, isAudiobook = true))), BookState(), Library.of(listOf(song(PATH, isAudiobook = true)), Settings()), members, onBookPage = null) {} }
                }
            }
            compose.onNodeWithText("Read along · apple orchard").performClick()
            compose.onNodeWithText("Change PDF").assertIsDisplayed()
            assertEquals(0, compose.onAllNodesWithText("PDF not read yet").fetchSemanticsNodes().size)
            // As the run's make leaves the book when its read ends to try again.
            ReadAlong.unread.value = mapOf(BOOK.hex to PdfText.Refusal.RETRY)
            val until = System.currentTimeMillis() + 10_000
            while (compose.onAllNodesWithText("PDF not read yet").fetchSemanticsNodes().isEmpty() && System.currentTimeMillis() < until) {
                compose.waitForIdle()
                Thread.sleep(10)
            }

            assertEquals(1, compose.onAllNodesWithText("PDF not read yet").fetchSemanticsNodes().size)
        } finally {
            show.invoke(shown, null)
        }
    }

    @Test
    fun `a model here that did not load says read-along can't start on this phone right now`() {
        val paired = shelf.edited(members, ReadAlong.EBOOK, JsonPrimitive(APPLE.hex), clock)
        compose.setContent { Toasts { ReadAlongSheet(view(paired), members, hold = ReadAlong.Hold.UNABLE, keepRunning = false, onPair = {}, onOpenAppInfo = {}) {} } }
        compose.onNodeWithText("Read-along can't start").assertIsDisplayed()
        compose.onNodeWithText("Read-along can't start on this phone right now. KJB tries again the next time it opens.").assertIsDisplayed()
    }

    @Test
    fun `Change PDF lists the PDFs again`() {
        val paired = shelf.edited(members, ReadAlong.EBOOK, JsonPrimitive(APPLE.hex), clock)
        compose.setContent { Toasts { ReadAlongSheet(view(paired), members, hold = null, keepRunning = false, onPair = {}, onOpenAppInfo = {}) {} } }
        compose.onNodeWithText("Change PDF").performClick()
        compose.onNodeWithText("Mango Grove").assertIsDisplayed()
    }

    @Test
    fun `Change PDF pairs the new pick and closes, Keep running is asked once, after the first pairing`() {
        val paired = shelf.edited(members, ReadAlong.EBOOK, JsonPrimitive(APPLE.hex), clock)
        val picked = mutableListOf<ShelfId?>()
        var dismissed = false
        compose.setContent { Toasts { ReadAlongSheet(view(paired), members, hold = null, keepRunning = true, onPair = { picked += it }, onOpenAppInfo = {}) { dismissed = true } } }
        compose.onNodeWithText("Change PDF").performClick()
        compose.onNodeWithText("Mango Grove").performClick()
        compose.waitForIdle()

        assertEquals(listOf<ShelfId?>(MANGO), picked)
        assertEquals(true, dismissed)
        assertEquals(0, compose.onAllNodesWithText("Keep running").fetchSemanticsNodes().size)
    }

    @Test
    fun `Tools' AI page has Read-along log, which shows read-along's run log`() {
        ReadAlong.on = true
        val ledger = LedgerState()
        compose.setContent {
            CompositionLocalProvider(
                LocalNavigator provides remember { Navigator(NavState.start(DockTab.LIBRARY)) },
                LocalLyrics provides LyricsUi(ledger, PlainTiming.NO_AI, RemovalState({ emptySet() }, {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {}),
            ) {
                Toasts {
                    AiPage(
                        AiState(null, newEnough = true, models = null, enabled = false, progress = null, hold = null, pluggedIn = true, unrestricted = true, stopping = false),
                        emptyMap(),
                        waiting = null,
                        doneToday = 0,
                        AiActions({}, {}, {}, {}, { "" }, readAlongLog = { "read-along: stopped" }),
                        onOpenStatus = {},
                        onBack = {},
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Read-along log").performClick()
        compose.onNodeWithText("read-along: stopped").assertIsDisplayed()
    }

    @Test
    fun `with read-along off Tools' AI page has no Read-along log`() {
        ReadAlong.on = false
        val ledger = LedgerState()
        compose.setContent {
            CompositionLocalProvider(
                LocalNavigator provides remember { Navigator(NavState.start(DockTab.LIBRARY)) },
                LocalLyrics provides LyricsUi(ledger, PlainTiming.NO_AI, RemovalState({ emptySet() }, {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {}),
            ) {
                Toasts {
                    AiPage(
                        AiState(NpuChips.ALL.first(), newEnough = true, models = null, enabled = false, progress = null, hold = null, pluggedIn = true, unrestricted = true, stopping = false),
                        emptyMap(),
                        waiting = null,
                        doneToday = 0,
                        AiActions({}, {}, {}, {}, { "" }, readAlongLog = { "read-along: stopped" }),
                        onOpenStatus = {},
                        onBack = {},
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Run log").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("Read-along log").fetchSemanticsNodes().size)
    }

    @Test
    fun `stopping read-along leaves the field empty on every member`() {
        val stopped = shelf.edited(members, ReadAlong.EBOOK, JsonPrimitive(APPLE.hex), clock).edited(members, ReadAlong.EBOOK, JsonNull, clock)
        assertEquals(JsonNull, stopped.groupField(members, ReadAlong.EBOOK))
        assertEquals(null, ReadAlong.paired(stopped, members))
        assertEquals(APPLE, ReadAlong.paired(shelf.edited(members, ReadAlong.EBOOK, JsonPrimitive(APPLE.hex), clock), members))
    }

    private companion object {
        const val T0: Long = 1_800_000_000_000L
        const val PATH = "Audiobooks/Salt Lattice.m4b"
        val PHONE = ShelfId("a1".repeat(16))
        val BOOK = ShelfId("10".repeat(16))
        val OWN = ShelfId("20".repeat(16))
        val MANGO = ShelfId("30".repeat(16))
        val APPLE = ShelfId("40".repeat(16))
        val GONE = ShelfId("50".repeat(16))
        val KIWI = ShelfId("60".repeat(16))
    }
}
