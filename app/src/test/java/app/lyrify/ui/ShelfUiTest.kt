package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import app.lyrify.R
import app.lyrify.SecureRandom
import app.lyrify.books.BookPlace
import app.lyrify.books.BookState
import app.lyrify.books.PlaceWrite
import app.lyrify.data.LedgerState
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.song
import app.lyrify.player.SongState
import app.lyrify.reading.Annotation
import app.lyrify.reading.Ask
import app.lyrify.reading.DevicePlace
import app.lyrify.reading.MirrorInput
import app.lyrify.reading.PDF
import app.lyrify.reading.PageWords
import app.lyrify.reading.PdfText
import app.lyrify.reading.Place
import app.lyrify.reading.ReadSession
import app.lyrify.reading.RecordPart
import app.lyrify.reading.Shelf
import app.lyrify.reading.ShelfClock
import app.lyrify.reading.ShelfDevice
import app.lyrify.reading.ShelfGraph
import app.lyrify.reading.ShelfId
import app.lyrify.reading.ShelfRecord
import app.lyrify.reading.ShelfView
import app.lyrify.reading.Stamp
import app.lyrify.reading.TextQuote
import app.lyrify.reading.ebookOpened
import app.lyrify.reading.mirrored
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibraryTab
import app.lyrify.settings.Settings
import java.io.File
import java.time.ZoneOffset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The shelf on screen (reader-design-r12a.md 4.1, 4.2): the not-here card, the book page, Remove from shelf and its Undo. Made-up names. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class ShelfUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var now = T0
    private val clock = ShelfClock(PHONE, T0, { now })
    private val parts = (1..3).map { song("Audiobooks/Salt Lattice/0$it.mp3", album = "Salt Lattice", durationMs = 600_000, track = it) }
    private val library = Library.of(parts, Settings())
    private val book = library.books.single()
    private val keys = parts.withIndex().associate { (i, part) -> part.path to "audio:${i + 1}" }

    @Test
    fun aRecordWithNoFileHereIsANotHereCardThatOpensItsBookPage() {
        val here = mirror(Shelf())
        val lantern = record(AWAY, "Lantern Keeper", "Auk Tern", "audio:9")
        val gone = record(GONE, "Brass Bell", null, "audio:8")
        val shelf = here.shelf.copy(records = here.shelf.records + lantern.records + gone.records + (GONE to gone.records.getValue(GONE).edited("removed", JsonPrimitive(true), Stamp(T0, PHONE))), parts = here.shelf.parts + lantern.parts + gone.parts)
        val view = here.copy(shelf = shelf)
        assertEquals(listOf(book) to listOf(AWAY), shelfOf(library.books, view))

        var opened: ShelfId? = null
        compose.setContent { LyrifyTheme { NotHereCard(view, AWAY, Modifier) { opened = AWAY } } }
        compose.onNodeWithContentDescription("Lantern Keeper, Auk Tern, Not on this device").assertExists().performClick()
        assertEquals(AWAY, opened)
    }

    // The handle took the first books for what stands above them, one for each book away below.
    @Test
    fun theBooksFastScrollSaysTheBookOnTopWithTwoBooksAwayBelow() {
        val many = Library.of((1..40).map { song("Audiobooks/Book %02d/01.mp3".format(it), title = "Book %02d".format(it), album = "Book %02d".format(it), durationMs = 600_000) }, Settings())
        val auk = record(GONE, "Brass Bell", null, "audio:8")
        val wren = record(AWAY, "Lantern Keeper", "Auk Tern", "audio:9")
        @Suppress("UNCHECKED_CAST")
        val shown = ShelfGraph::class.java.getDeclaredField("_view").apply { isAccessible = true }.get(ShelfGraph) as MutableStateFlow<ShelfView?>
        shown.value = ShelfView(wren.copy(records = wren.records + auk.records, parts = wren.parts + auk.parts), PHONE, emptyMap(), emptySet(), emptyList())
        try {
            compose.setContent {
                LyrifyTheme {
                    CompositionLocalProvider(
                        LocalNavigator provides remember { Navigator(NavState.start(DockTab.LIBRARY)) },
                        LocalLedger provides rememberUpdatedState(LedgerState()),
                        LocalToasts provides remember { ToastState() },
                    ) { BooksTab(many, PaddingValues(), 0, inLibrary = false, head = null) }
                }
            }
            val handle = compose.activity.getString(R.string.index_handle)
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(handle).fetchSemanticsNodes().isNotEmpty() }
            // The heading, then the books two to a row.
            compose.onNode(hasScrollToIndexAction()).performScrollToIndex(21)
            compose.waitForIdle()
            assertEquals(compose.activity.getString(R.string.index_row_state, 21, 40), compose.onNodeWithContentDescription(handle).fetchSemanticsNode().config[SemanticsProperties.StateDescription])
        } finally {
            shown.value = null
        }
    }

    @Test
    fun anEmptyLibraryWithARecordNotRemovedShowsTheBooksTab() {
        val empty = Library.of(emptyList(), Settings())
        val lantern = ShelfView(record(AWAY, "Lantern Keeper", "Auk Tern", "audio:9"), PHONE, emptyMap(), emptySet(), emptyList())
        assertTrue(libraryTabShows(LibraryTab.BOOKS, empty, lantern))
        val removed = lantern.copy(shelf = lantern.shelf.removal(listOf(AWAY), true, clock))
        assertFalse(libraryTabShows(LibraryTab.BOOKS, empty, removed))
        assertFalse(libraryTabShows(LibraryTab.BOOKS, empty, null))
    }

    @Test
    fun wrensOnlyBookMarkedNotABookWithItsFilesHereLeavesNoBooksTab() {
        val empty = Library.of(emptyList(), Settings())
        val first = mirror(Shelf())
        // Not a book: the library holds no book now, and the record's files are still here.
        val view = mirror(first.shelf, empty).copy(here = first.here)
        assertEquals(first.here, view.shelf.records.keys)
        assertFalse(libraryTabShows(LibraryTab.BOOKS, empty, view))
    }

    @Test
    fun theBookPageShowsTheHistoryByDayAndEachDevicesPlace() {
        val base = record(AWAY, "Lantern Keeper", "Auk Tern", "audio:1", "audio:2")
        val tablet = ShelfDevice(TABLET, "Auk's tablet", "TABLET", Stamp(T0, TABLET))
        val shelf = base.copy(
            devices = mapOf(TABLET to tablet),
            places = mapOf(
                (AWAY to PHONE) to DevicePlace(AWAY, PHONE, Place.Audio("audio:2", 65_000), Stamp(T0 + 3 * DAY, PHONE), false, T0 + 3 * DAY, Stamp(T0 + 3 * DAY, PHONE)),
                (AWAY to TABLET) to DevicePlace(AWAY, TABLET, Place.Audio("audio:1", 30_000), Stamp(T0 + DAY, TABLET), true, T0 + DAY, Stamp(T0 + DAY, TABLET)),
                // A key the group doesn't hold: no part number to show.
                (AWAY to OTHER) to DevicePlace(AWAY, OTHER, Place.Audio("audio:9", 5_000), Stamp(T0 + 2 * DAY, OTHER), false, T0 + 2 * DAY, Stamp(T0 + 2 * DAY, OTHER)),
            ),
            sessions = listOf(
                session(1, T0, 30 * MINUTE),
                session(2, T0 + HOUR, 15 * MINUTE),
                session(3, T0 + 2 * DAY, 20 * MINUTE),
            ).associateBy { it.id },
        )
        val view = ShelfView(shelf, PHONE, emptyMap(), emptySet(), emptyList())
        compose.setContent {
            LyrifyTheme {
                BookPageScreen(view, AWAY, emptyMap(), onBack = {}, onMenu = {}, onListen = {}, bookmarks = {}, onAnswer = { _, _, _ -> }, onPick = {})
            }
        }
        compose.onNodeWithText("Lantern Keeper").assertExists()
        compose.onNodeWithText("Audiobook · 20 m").assertExists()
        compose.onNodeWithText("1 h 5 m listened").assertExists()
        compose.onNodeWithText("Not on this device").assertExists()
        compose.onNodeWithText("History").performScrollTo()
        compose.onNodeWithText("45 m").performScrollTo()
        compose.onNodeWithText("20 m").performScrollTo()
        compose.onNodeWithText("Places").performScrollTo()
        compose.onNodeWithText("This device").performScrollTo()
        compose.onNodeWithText("Part 2 at 1:05").performScrollTo()
        compose.onNodeWithText("Auk's tablet").performScrollTo()
        compose.onNodeWithText("Part 1 at 0:30").performScrollTo()
        compose.onNodeWithText("Another device").performScrollTo()
        compose.onNodeWithText("Part 0 at 0:05").assertDoesNotExist()
    }

    @Test
    fun aLiveCopyInAConflictOpensItsGroupsPageWhichAsksAboutItByFolder() {
        val first = mirror(Shelf())
        val group = first.attached.getValue(book.id)
        val copy = (1..3).map { song("Audiobooks/Copies/Salt Lattice/0$it.mp3", album = "Salt Lattice", durationMs = 600_000, track = it) }
        val both = Library.of(parts + copy, Settings())
        val view = mirror(first.shelf, both, keys + copy.withIndex().associate { (i, part) -> part.path to "audio:${i + 1}" })
        assertEquals(emptyMap<String, ShelfId>(), view.attached)
        both.books.forEach { assertEquals(group, view.pageOf(it.id)) }

        compose.setContent {
            LyrifyTheme {
                BookPageScreen(view, group, both.books.associateBy { it.id }, onBack = {}, onMenu = {}, onListen = {}, bookmarks = {}, onAnswer = { _, _, _ -> }, onPick = {})
            }
        }
        both.books.forEach { compose.onNodeWithText("These books share some files. Is ${it.folder} the same book as Salt Lattice?").performScrollTo() }
    }

    @Test
    fun oneFileMatchingTwoBooksSameAnswersForThisBookAndAgainstTheOtherNotTheSameOnlyForThisOne() {
        val auk = record(GONE, "Brass Bell", null, "audio:1")
        val wren = record(AWAY, "Lantern Keeper", null, "audio:1")
        val view = ShelfView(wren.copy(records = wren.records + auk.records, parts = wren.parts + auk.parts), PHONE, emptyMap(), setOf(AWAY, GONE), listOf(Ask.Conflict("/Music/Intro", listOf(AWAY, GONE))))
        val picked = mutableListOf<Map<Pair<String, ShelfId>, Boolean>>()
        compose.setContent {
            LyrifyTheme {
                BookPageScreen(view, AWAY, emptyMap(), onBack = {}, onMenu = {}, onListen = {}, bookmarks = {}, onAnswer = { _, _, _ -> }, onPick = { picked += it })
            }
        }
        compose.onNodeWithText("Not the same").performScrollTo().performClick()
        compose.onNodeWithText("Same").performScrollTo().performClick()
        assertEquals(listOf(mapOf(("/Music/Intro" to AWAY) to false), mapOf(("/Music/Intro" to AWAY) to true, ("/Music/Intro" to GONE) to false)), picked)
    }

    @Test
    fun twoCopiesOfOneBookNotTheSameOnOneLeavesTheOthersQuestionSameOnOneLeavesTheOtherToDuplicatesWhileItIsHere() {
        val first = mirror(Shelf())
        val group = first.attached.getValue(book.id)
        val copy = (1..3).map { song("Audiobooks/Copies/Salt Lattice/0$it.mp3", album = "Salt Lattice", durationMs = 600_000, track = it) }
        val both = Library.of(parts + copy, Settings())
        val (kept, other) = both.books
        val twins = keys + copy.withIndex().associate { (i, part) -> part.path to "audio:${i + 1}" }
        val view = mirror(first.shelf, both, twins)
        assertEquals(listOf(Ask.Conflict(kept.id, listOf(group)), Ask.Conflict(other.id, listOf(group))), view.asks)
        val picked = mutableListOf<Map<Pair<String, ShelfId>, Boolean>>()
        compose.setContent {
            LyrifyTheme {
                BookPageScreen(view, group, both.books.associateBy { it.id }, onBack = {}, onMenu = {}, onListen = {}, bookmarks = {}, onAnswer = { _, _, _ -> }, onPick = { picked += it })
            }
        }
        compose.onAllNodesWithText("Not the same")[1].performScrollTo().performClick()
        compose.onAllNodesWithText("Same")[0].performScrollTo().performClick()
        assertEquals(listOf(mapOf((other.id to group) to false), mapOf((kept.id to group) to true)), picked)

        val one = mirror(first.shelf, both, twins, picks = picked[0])
        assertEquals(emptyMap<String, ShelfId>() to listOf(Ask.Conflict(kept.id, listOf(group))), one.attached to one.asks)

        // Both copies were played; the record's place is the attached copy's.
        val played = BookState().withPlace(kept, BookPlace(1, 30_000), T0, both, PlaceWrite.HEARD).withPlace(other, BookPlace(0, 10_000), T0 + 1_000, both, PlaceWrite.HEARD)
        val same = mirror(first.shelf, both, twins, picks = picked[1], books = played)
        assertEquals(mapOf(kept.id to group) to emptyList<Ask>(), same.attached to same.asks)
        assertEquals(Place.Audio("audio:2", 30_000), same.shelf.groupPlace(listOf(group))?.place)

        // The chosen copy's files go: the other copy is the book now, and the place follows it.
        val left = Library.of(other.parts, Settings())
        assertEquals(listOf(other.id), left.books.map { it.id })
        val after = mirror(same.shelf, left, twins - kept.parts.map { it.path }.toSet(), picks = picked[1], books = played)
        assertEquals(mapOf(other.id to group) to emptyList<Ask>(), after.attached to after.asks)
        assertEquals(Place.Audio("audio:1", 10_000), after.shelf.groupPlace(listOf(group))?.place)
        assertTrue(group in after.here)
    }

    @Test
    fun onlyAPageWhoseBookIsNotHereAndNotAskedAboutHasTheOneTapRemove() {
        val away = ShelfView(record(AWAY, "Lantern Keeper", "Auk Tern", "audio:9"), PHONE, emptyMap(), emptySet(), emptyList())
        val shown = mutableStateOf(away.copy(asks = listOf(Ask.Conflict("/Music/Lantern Keeper", listOf(AWAY)))))
        compose.setContent {
            LyrifyTheme {
                BookPageScreen(shown.value, AWAY, emptyMap(), onBack = {}, onMenu = {}, onListen = {}, bookmarks = {}, onAnswer = { _, _, _ -> }, onPick = {})
            }
        }
        compose.onNodeWithContentDescription("Remove from shelf").assertDoesNotExist()
        shown.value = away.copy(here = setOf(AWAY))
        compose.onNodeWithContentDescription("Remove from shelf").assertDoesNotExist()
        shown.value = away
        compose.onNodeWithContentDescription("Remove from shelf").assertExists()
    }

    @Test
    fun removeFromShelfHidesWrensBookThroughALibraryReadAndUndoBringsItBack() {
        var view = mirror(Shelf())
        val members = listOf(view.attached.getValue(book.id))
        var forgotten = 0
        compose.setContent {
            val toasts = remember { ToastState() }
            val resources = compose.activity.resources
            CompositionLocalProvider(LocalToasts provides toasts) {
                LyrifyTheme {
                    Box {
                        ToastSlot()
                        LaunchedEffect(Unit) {
                            toasts.removeFromShelf(resources, members, forget = { forgotten++ }) { change ->
                                now += 1_000
                                view = view.copy(shelf = change(view.shelf, clock))
                                true
                            }
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("Removed from shelf").assertExists()
        assertEquals(emptyList<Any>() to emptyList<ShelfId>(), shelfOf(library.books, view))
        // The next library read keeps it off the shelf, and makes no new record for its files.
        view = mirror(view.shelf)
        assertEquals(emptyList<Any>() to emptyList<ShelfId>(), shelfOf(library.books, view))
        assertEquals(members.toSet(), view.shelf.records.keys)

        compose.onNodeWithText("Undo").performClick()
        compose.waitUntil(10_000) { !view.shelf.shownRemoved(members.single()) }
        assertEquals(listOf(book) to emptyList<ShelfId>(), shelfOf(library.books, mirror(view.shelf)))
        assertEquals(0, forgotten)
    }

    @Test
    fun removeFromShelfKeptOffForgetsTheBooksReadAlongFiles() {
        var view = mirror(Shelf())
        val members = listOf(view.attached.getValue(book.id))
        var forgotten = 0
        compose.setContent {
            val toasts = remember { ToastState() }
            val resources = compose.activity.resources
            CompositionLocalProvider(LocalToasts provides toasts) {
                LyrifyTheme {
                    Box {
                        ToastSlot()
                        LaunchedEffect(Unit) {
                            toasts.removeFromShelf(resources, members, forget = { forgotten++ }) { change ->
                                view = view.copy(shelf = change(view.shelf, clock))
                                true
                            }
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("Removed from shelf").assertExists()
        compose.waitUntil(30_000) { forgotten > 0 }

        assertEquals(1, forgotten)
        assertTrue(view.shelf.shownRemoved(members.single()))
    }

    @Test
    fun theShelfIsWiredToTheBooksTabTheAppShellAndTheMainProcessOnly() {
        val books = File("src/main/java/app/lyrify/ui/BooksScreen.kt").readText()
        assertTrue(books.contains("shelfOf(library.books, view)"))
        assertTrue(books.contains("onBookPage = view?.pageOf(book.id)"))
        assertTrue(books.substringAfter("internal fun BookActionsSheet(").substringBefore("\n}\n").contains("SheetAction(R.drawable.ic_delete, stringResource(R.string.shelf_remove))"))
        assertTrue(File("src/main/java/app/lyrify/ui/BookPage.kt").readText().contains("toasts.removeFromShelf(resources, members, forget = { ReadAlong.forget(context, members) })"))
        assertTrue(books.contains("toasts.removeFromShelf(resources, members, forget = { ReadAlong.forget(context, members) })"))
        assertTrue(File("src/main/java/app/lyrify/ui/AppShell.kt").readText().contains("is FullScreen.BookPage -> BookPageView(view)"))
        val main = File("src/main/java/app/lyrify/Lyrify.kt").readText().substringAfter("if (getProcessName() == packageName) {", "").substringBefore("\n        }\n")
        assertTrue(main.contains("ShelfGraph.start(this)"))
        assertTrue(main.contains("Lyrify.background.launch { ReadAlong.forgetRemoved(this@LyrifyApplication) }"))
    }

    @Test
    fun aHighlightTheReaderCouldNotFindStaysListedWithItsQuoteAndSaysSo() {
        val (opened, id) = Shelf().ebookOpened(PDF, "bytes:" + "5e".repeat(32), 482_113, "Salt Lattice", SecureRandom(), clock)
        val marks = listOf("the sea remembers" to PageWords(2, 4, 2, 6), "the salt forgets" to PageWords(3, 0, 3, 2)).mapIndexed { i, (words, spot) ->
            val mark = ShelfId("d$i".repeat(16))
            val anchor = JsonObject(mapOf("quote" to TextQuote(words, "", "").toJson(), "spot" to spot.toJson(), "layer" to JsonPrimitive(PdfText.LAYER)))
            val fields = mapOf("kind" to JsonPrimitive("HIGHLIGHT"), "colour" to JsonPrimitive("yellow"), "anchor" to anchor, "createdAt" to JsonPrimitive(T0), "deleted" to JsonPrimitive(false))
            mark to Annotation(mark, id, JsonObject(fields), mapOf("colour" to Stamp(T0, PHONE), "anchor" to Stamp(T0, PHONE), "deleted" to Stamp(T0, PHONE)))
        }.toMap()
        val view = ShelfView(opened.copy(annotations = marks), PHONE, emptyMap(), setOf(id), emptyList())
        compose.setContent {
            LyrifyTheme {
                BookPageScreen(view, id, emptyMap(), onBack = {}, onMenu = {}, onListen = {}, bookmarks = {}, onAnswer = { _, _, _ -> }, onPick = {}, unplaced = setOf(marks.keys.first()))
            }
        }
        compose.onNodeWithText("the sea remembers").performScrollTo()
        compose.onNodeWithText("Couldn't find this spot").performScrollTo()
        compose.onNodeWithText("the salt forgets").performScrollTo()
        assertEquals(1, compose.onAllNodesWithText("Couldn't find this spot").fetchSemanticsNodes().size)
        // On the first highlight's row (page 3), above the second's (page 4).
        val top = { text: String -> compose.onNodeWithText(text).fetchSemanticsNode().positionInRoot.y }
        assertTrue(top("Couldn't find this spot") in top("the sea remembers")..top("the salt forgets"))
    }

    private fun mirror(shelf: Shelf, library: Library = this.library, keys: Map<String, String> = this.keys, picks: Map<Pair<String, ShelfId>, Boolean> = emptyMap(), books: BookState? = null): ShelfView {
        val done = shelf.mirrored(MirrorInput(LibraryState.Ready(library), books, SongState(), keys, emptyMap(), keys::containsKey, picks, emptyList(), T0, ZoneOffset.UTC), SecureRandom(), clock)!!
        return ShelfView(done.read.shelf, PHONE, done.read.attached, done.here, done.read.asks)
    }

    private fun record(id: ShelfId, title: String, author: String?, vararg keys: String) = Shelf(
        records = mapOf(id to ShelfRecord(id, JsonObject(listOfNotNull("kind" to JsonPrimitive("AUDIOBOOK"), "title" to JsonPrimitive(title), author?.let { "author" to JsonPrimitive(it) }).toMap()), mapOf("title" to Stamp(T0, PHONE)))),
        parts = keys.withIndex().associate { (i, key) -> (id to key) to RecordPart(id, key, JsonObject(mapOf("index" to JsonPrimitive(i), "length" to JsonPrimitive(600_000))), emptyMap()) },
    )

    private fun session(n: Int, start: Long, ms: Long) = ReadSession(ShelfId("5".repeat(31) + n), AWAY, PHONE, start, start + ms, ms, stamp = Stamp(start + ms, PHONE))

    private companion object {
        const val T0: Long = 1_800_000_000_000L
        const val MINUTE: Long = 60_000
        const val HOUR: Long = 60 * MINUTE
        const val DAY: Long = 24 * HOUR
        val PHONE = ShelfId("a1".repeat(16))
        val TABLET = ShelfId("b2".repeat(16))
        val OTHER = ShelfId("c3".repeat(16))
        val AWAY = ShelfId("0a".repeat(16))
        val GONE = ShelfId("0b".repeat(16))
    }
}
