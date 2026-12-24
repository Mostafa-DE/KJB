package app.lyrify.ui

import android.text.Selection
import android.text.Spannable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import app.lyrify.R
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.library.Library
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.lyrics.LrcFormat
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Transport
import app.lyrify.player.playerUi
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Quote's card over the lyrics (fx12, the owner's 4.2 test): opened for a line of one song, it stays open with that song's
 * words, title and artist when the next song's lyrics are another kind (synced, plain, still being found, none, a book's
 * part), until it is closed. It was kept inside the lyrics of one kind, which went with them. Made-up names and lines only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class LyricsQuoteTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val folder = TemporaryFolder()

    /** A song of each kind of lyrics, and the words that show it: its first line, or the panel's state. */
    private enum class Kind { SYNCED, SYNCED_TOO, PLAIN, PLAIN_TOO, FINDING, NONE, BOOK }

    private val titles = mapOf(
        Kind.SYNCED to "Paper Lantern",
        Kind.SYNCED_TOO to "Brass Bell",
        Kind.PLAIN to "Harbour Glass",
        Kind.PLAIN_TOO to "Salt Window",
        Kind.FINDING to "Cedar Moss",
        Kind.NONE to "Birch Field",
        Kind.BOOK to "Chapter One",
    )

    private val firstLines = mapOf(
        Kind.SYNCED to "Paper lanterns over the bay",
        Kind.SYNCED_TOO to "A brass bell rings at noon",
        Kind.PLAIN to "Harbour glass in the morning",
        Kind.PLAIN_TOO to "Salt on the window again",
    )

    private val paths by lazy {
        Kind.entries.associateWith { kind ->
            File(folder.root, "${titles.getValue(kind)}.${if (kind == Kind.BOOK) "m4b" else "mp3"}").apply { writeBytes(ByteArray(16)) }.path.also { path ->
                firstLines[kind]?.let { line ->
                    val synced = kind == Kind.SYNCED || kind == Kind.SYNCED_TOO
                    val lrc = if (synced) "[00:01.00]$line\n[00:05.00]we counted every one\n" else "$line\nand the tide coming in\n"
                    File(LrcFormat.sidecarPath(path)!!).writeText(lrc)
                }
            }
        }
    }

    /** Every song but the book's in the library, by Kit Calloway; the book's part is known by its file alone. */
    private val library by lazy {
        Library.of(Kind.entries.filter { it != Kind.BOOK }.map { song("Music/Made up/${titles.getValue(it)}.mp3", title = titles.getValue(it)).copy(ref = SongRef(paths.getValue(it))) }, Settings())
    }

    private fun ui(kind: Kind): PlayerUi {
        val refs = Kind.entries.map { SongRef(paths.getValue(it)) }
        val book = QueueBook().play(refs, kind.ordinal, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book
        return playerUi(book, Repeat.OFF, place = null, Transport(), library = library, now = 0)!!
    }

    private fun words(id: Int) = compose.activity.getString(id)

    /** The selectable text (a platform TextView) showing [words], if any. */
    private fun textWith(words: String): TextView? {
        fun find(view: View): TextView? = when {
            view is TextView && view.text.contains(words) -> view
            view is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
            else -> null
        }
        return find(compose.activity.window.decorView)
    }

    /** Whether the panel shows [kind]'s lyrics: its first line as lines or as text to select, or its state's words. */
    private fun shows(kind: Kind): Boolean {
        val shown = firstLines[kind] ?: words(
            when (kind) {
                Kind.FINDING -> R.string.player_finding_lyrics
                Kind.NONE -> R.string.player_no_lyrics
                else -> R.string.book_no_lyrics
            },
        )
        return compose.onAllNodesWithText(shown).fetchSemanticsNodes().isNotEmpty() || textWith(shown) != null
    }

    /** Quote on [kind]'s first line: a hold on a synced line makes the lines text; its first words selected, then Quote. */
    private fun quote(kind: Kind) {
        val line = firstLines.getValue(kind)
        if (kind == Kind.SYNCED || kind == Kind.SYNCED_TOO) compose.onNodeWithText(line).performSemanticsAction(SemanticsActions.OnLongClick)
        // The platform view tree changes only as frames run: each look lets the frame due run first (av1: in a shared
        // test JVM the wait alone timed out with the text already there).
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            textWith(line) != null
        }
        compose.runOnUiThread {
            val text = textWith(line)!!
            Selection.setSelection(text.text as Spannable, 0, line.length)
            val action = text.createAccessibilityNodeInfo().actionList.first { it.label == words(R.string.lyrics_quote) }
            assertTrue(text.performAccessibilityAction(action.id, null))
        }
        compose.waitForIdle()
    }

    private var playing by mutableStateOf<PlayerUi?>(null)

    /** The player's lyrics panel for [first], then whatever [playing] is set to; "Birch Field" has no lyrics to be found. */
    private fun setPanel(first: PlayerUi) {
        playing = first
        val ledger = LedgerState(entries = mapOf(paths.getValue(Kind.NONE) to LedgerEntry(paths.getValue(Kind.NONE), "Birch Field", durationMs = 200_000, status = LyricsStatus.NOT_FOUND, updatedAt = 1)))
        compose.setContent {
            val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
            val lyrics = LyricsUi(ledger, PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
            CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalLedger provides rememberUpdatedState(lyrics.ledger), LocalToasts provides remember { ToastState() }) {
                LyrifyTheme { LyricsPanel(playing!!, enabled = true, onFlipBack = {}, onSeek = {}, onPlay = {}, onRoute = {}) }
            }
        }
    }

    @Test
    fun quotesCardStaysOpenWithItsSongWhenTheNextSongsLyricsAreAnyKindUntilItIsClosed() {
        setPanel(ui(Kind.SYNCED))
        for (from in listOf(Kind.SYNCED, Kind.PLAIN)) {
            for (to in Kind.entries.filter { it != from }) {
                val step = "${from.name} to ${to.name}"
                compose.runOnIdle { playing = ui(from) }
                compose.waitUntil(5_000) { shows(from) }
                quote(from)
                compose.onNodeWithText(words(R.string.lyrics_quote)).assertExists(step)

                compose.runOnIdle { playing = ui(to) }
                compose.waitUntil(5_000) { shows(to) }
                // Still open, with the first song's words, title and artist.
                compose.onNodeWithText(words(R.string.lyrics_quote)).assertExists(step)
                compose.onNodeWithText(firstLines.getValue(from)).assertExists(step)
                compose.onNodeWithText(titles.getValue(from)).assertExists(step)
                assertNotNull(step, compose.onAllNodesWithText("Kit Calloway").fetchSemanticsNodes().singleOrNull())

                // Closed, it goes.
                // A tap on the scrim, as TalkBack's (the sheet covers its middle).
                compose.onNode(hasContentDescription("Close sheet")).performSemanticsAction(SemanticsActions.OnClick)
                compose.waitForIdle()
                compose.onNodeWithText(words(R.string.lyrics_quote)).assertDoesNotExist()
            }
        }
    }

    @Test
    fun quoteInFullLyricsShowsAndroidsCardUntilItIsClosed() {
        val line = firstLines.getValue(Kind.SYNCED)
        compose.setContent {
            val toasts = remember { ToastState() }
            val app = rememberAndroidUiGraph(toasts)
            val graph = remember(app) { object : UiGraph by app { override val player = object : PlayerUiPort by app.player { override val ui = MutableStateFlow<PlayerUi?>(ui(Kind.SYNCED)) } } }
            CompositionLocalProvider(LocalNavigator provides remember { Navigator(NavState.start(DockTab.LIBRARY)) }, LocalLedger provides rememberUpdatedState(LedgerState()), LocalToasts provides toasts, LocalUiGraph provides graph) {
                LyrifyTheme { FullLyricsView() }
            }
        }
        compose.waitUntil(5_000) { shows(Kind.SYNCED) }
        quote(Kind.SYNCED)
        compose.onNodeWithText(words(R.string.lyrics_quote)).assertExists()
        compose.onNodeWithText(line).assertExists()
        compose.onNode(hasContentDescription("Close sheet")).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.onNodeWithText(words(R.string.lyrics_quote)).assertDoesNotExist()
    }

    @Test
    fun closingQuotesCardOnTheSameSongTakesAHeldSyncedLineBackToTheLinesThatFollowTheSong() {
        // Grok review of fx12: the card closing is what ends the held line's text, now the card is the panel's.
        setPanel(ui(Kind.SYNCED))
        compose.waitUntil(5_000) { shows(Kind.SYNCED) }
        quote(Kind.SYNCED)
        compose.onNodeWithText(words(R.string.lyrics_quote)).assertExists()
        compose.onNode(hasContentDescription("Close sheet")).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) {
            compose.waitForIdle()
            textWith(firstLines.getValue(Kind.SYNCED)) == null
        }
        compose.onNodeWithText(firstLines.getValue(Kind.SYNCED)).assertExists()
    }

    @Test
    fun bothLyricsViewsKeepQuotesCardAboveTheirKindsOfLyrics() {
        // The player's lyrics panel and full screen lyrics: one card each, outside `when (lyrics)`.
        for ((file, start) in listOf("src/main/java/app/lyrify/ui/PlayerScreen.kt" to "internal fun LyricsPanel(", "../shared-ui/src/commonMain/kotlin/app/lyrify/ui/FullLyrics.kt" to "fun FullLyricsView(")) {
            val body = File(file).readText().substringAfter(start).substringBefore("\n}\n")
            assertTrue(file, Regex("""quote\.value\?\.let \{ (graph\.)?QuoteSheet\(it\) \{ quote\.value = null } }""") in body)
            assertTrue(file, body.indexOf("val quote = remember { mutableStateOf<Quote?>(null) }") in 0 until body.indexOf("when ("))
        }
        assertTrue("the text no longer keeps its own card", "QuoteSheet(" !in File("src/main/java/app/lyrify/ui/LyricsSelection.kt").readText().substringAfter("internal fun SelectableLyrics(").substringBefore("\n}\n"))
    }
}
