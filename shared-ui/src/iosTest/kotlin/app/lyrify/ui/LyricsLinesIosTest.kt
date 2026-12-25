package app.lyrify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.lyrify.library.FolderSource
import app.lyrify.library.SongRef
import app.lyrify.library.SongsRead
import app.lyrify.library.TagsRead
import app.lyrify.lyrics.LrcLine
import app.lyrify.player.PlayerUi
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.Repeat
import app.lyrify.player.SongsTabSource
import app.lyrify.settings.LyricsAlign
import app.lyrify.settings.LyricsSettings
import app.lyrify.settings.LyricsSize
import app.lyrify.settings.LyricsWeight
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlinx.coroutines.flow.emptyFlow
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The lyrics' lines on the iPhone (U3f-3): the line playing at its place, a tap on a line, no hold, and plain lyrics. */
@OptIn(ExperimentalTestApi::class)
class LyricsLinesIosTest {
    private val own = OwnSettings()
    private val lines = (0 until 60).map { LrcLine(it * 4_000L, "Lantern line $it") }
    private val tapped = mutableListOf<LrcLine>()
    private var position by mutableLongStateOf(160_500L)

    private val ui: PlayerUi = run {
        val item = QueueItem(1, SongRef("Music/Wren - Paper Lantern.flac"))
        val queue = Queue("q1", SongsTabSource, listOf(item))
        PlayerUi(QueueBook(listOf(queue), "q1"), queue, item, null, playing = false, positionMs = 0, at = 0, speed = 1f, durationMs = 240_000, repeat = Repeat.OFF, library = null)
    }

    @BeforeTest
    fun open() = own.start()

    @AfterTest
    fun close() = own.close()

    private fun ComposeUiTest.show(content: @Composable () -> Unit) = setContent {
        CompositionLocalProvider(LocalUiGraph provides IosUiGraph) {
            LyrifyTheme { Box(Modifier.width(360.dp).height(600.dp).testTag("lines")) { content() } }
        }
    }

    @Composable
    private fun Synced(lines: List<LrcLine>) =
        SyncedLyrics(lines, { position }, playing = false, enabled = true, PanelLine, PanelFrame, ui = ui, entry = null, quote = remember { mutableStateOf(null) }) { tapped += it }

    @Composable
    private fun Still(lines: List<String>, enabled: Boolean = true) =
        StillLyrics(lines, PanelStill, PaddingValues(16.dp), ui, entry = null, quote = remember { mutableStateOf(null) }, enabled)

    private fun ComposeUiTest.layoutOf(words: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        onNodeWithText(words).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        return layouts.single()
    }

    private fun ComposeUiTest.fromTheAnchor(words: String): Float {
        val box = onNodeWithTag("lines").fetchSemanticsNode().boundsInRoot
        return onNodeWithText(words).fetchSemanticsNode().boundsInRoot.center.y - box.top - box.height * PanelFrame.anchor
    }

    @Test
    fun aTapOnALineGoesThereAndAHoldIsATapWithNoSelectWords() = runComposeUiTest(testTimeout = 60.seconds) {
        show { Synced(lines) }
        waitForIdle()
        onNodeWithContentDescription("2:44, Lantern line 41").performClick()
        assertEquals(listOf(lines[41]), tapped)
        onNodeWithContentDescription("2:48, Lantern line 42").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnLongClick))
        onNodeWithContentDescription("2:48, Lantern line 42").performTouchInput { longClick() }
        waitForIdle()
        assertEquals(listOf(lines[41], lines[42]), tapped)
        onNodeWithContentDescription("2:48, Lantern line 42").assertIsDisplayed()
        onAllNodes(isRoot()).assertCountEquals(1)
    }

    @Test
    fun rightToLeftLinesAtTextTwiceTheSizeKeepTheLinePlayingAtItsPlace() = runComposeUiTest(testTimeout = 60.seconds) {
        val words = { line: Int -> "\u0641\u0648\u0642 \u0632\u062C\u0627\u062C \u0627\u0644\u0645\u064A\u0646\u0627\u0621 \u0627\u0644\u0647\u0627\u062F\u0626 \u0633\u0637\u0631 $line" }
        val arabic = lines.mapIndexed { at, line -> line.copy(text = words(at)) }
        show {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl, LocalDensity provides Density(LocalDensity.current.density, 2f)) { Synced(arabic) }
        }
        waitForIdle()
        assertEquals(0f, fromTheAnchor(words(40)), 2f)
        position = 164_500L
        waitForIdle()
        assertEquals(0f, fromTheAnchor(words(41)), 2f)
        assertTrue(layoutOf(words(41)).lineCount > 1, "the line did not wrap")
    }

    @Test
    fun plainLyricsAreInTheSizeAndAlignmentChosenAndTheirOwnWeightAndColour() = runComposeUiTest(testTimeout = 60.seconds) {
        // Not Bold: that is the default, and weighs what PanelStill does.
        own.start(SettingsJson.encode(Settings(lyrics = LyricsSettings(textSize = LyricsSize.XL, textWeight = LyricsWeight.REGULAR, textAlign = LyricsAlign.CENTRE))))
        val sung = listOf("Paper lanterns rise", "Over the harbour glass")
        var ink = Color.Unspecified
        show {
            ink = MaterialTheme.colorScheme.onSurface
            Still(sung)
        }
        val drawn = { sung.map { layoutOf(it).layoutInput.style } }
        // The settings are read off the main thread.
        waitUntil("both lines in the size and alignment chosen", timeoutMillis = 5_000) { drawn().all { it.fontSize == PanelStill.fontSize * 1.36f && it.textAlign == TextAlign.Center } }
        assertEquals(List(2) { FontWeight.Normal to ink }, drawn().map { it.fontWeight to it.color })
    }

    @Test
    fun longPlainLyricsLayOutWhatIsShownAndTheNextSongsStartAtTheirTop() = runComposeUiTest(testTimeout = 60.seconds) {
        var words by mutableStateOf(lines.map { it.text })
        show { Still(words) }
        onNodeWithText("Lantern line 0").assertExists()
        onNodeWithText("Lantern line 59").assertDoesNotExist()
        onNode(hasScrollAction()).performScrollToNode(hasText("Lantern line 59"))
        onNodeWithText("Lantern line 59").assertExists()
        words = lines.map { "Harbour " + it.text }
        waitForIdle()
        onNodeWithText("Harbour Lantern line 0").assertIsDisplayed()
    }

    @Test
    fun plainLyricsOnAPanelTurningAwayDoNotScroll() = runComposeUiTest(testTimeout = 60.seconds) {
        var enabled by mutableStateOf(false)
        show { Still(lines.map { it.text }, enabled) }
        onNodeWithTag("lines").performTouchInput { swipeUp() }
        waitForIdle()
        onNodeWithText("Lantern line 0").assertIsDisplayed()
        enabled = true
        waitForIdle()
        onNodeWithTag("lines").performTouchInput { swipeUp() }
        waitForIdle()
        assertTrue(onAllNodesWithText("Lantern line 0").fetchSemanticsNodes().isEmpty(), "enabled, the same swipe scrolls them")
    }

    @Test
    fun aSongsLyricsAreItsFilesReadAgainInFrontAndNeverTheSongsBefore() = runComposeUiTest {
        val disk = FileSystem.SYSTEM
        val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-lyrics-${Random.nextLong().toULong()}").also { disk.createDirectories(it) }
        try {
            disk.write(folder / "Paper Lantern.flac") { writeByte(0) }
            // An ID3v2.3 tag with one USLT frame.
            val words = "Over the harbour glass"
            disk.write(folder / "Night Ferry.mp3") {
                write("ID3".encodeUtf8()).writeByte(3).writeByte(0).writeByte(0).writeInt(10 + 5 + words.length)
                write("USLT".encodeUtf8()).writeInt(5 + words.length).writeShort(0).writeByte(0).writeUtf8("eng").writeByte(0).writeUtf8(words)
            }
            val source = FolderSource(disk, folder, { _, song, _ -> TagsRead.Read(song) }, emptyFlow())
            val songs = assertIs<SongsRead.Songs>(source.read()).songs.associateBy { it.title }
            var path by mutableStateOf(songs.getValue("Paper Lantern").ref.path)
            val seen = mutableListOf<Pair<String, PanelLyrics?>>()
            lateinit var front: LifecycleRegistry
            val owner = object : LifecycleOwner {
                override val lifecycle: Lifecycle get() = front
            }
            front = LifecycleRegistry.createUnsafe(owner).apply { currentState = Lifecycle.State.RESUMED }
            setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    val lyrics = rememberFileLyrics(source, path, book = false)
                    SideEffect { seen += path to lyrics }
                }
            }
            fun waitFor(lyrics: PanelLyrics) = waitUntil(timeoutMillis = 10_000) { seen.lastOrNull() == path to lyrics }
            waitFor(PanelLyrics.None)
            runOnIdle { front.currentState = Lifecycle.State.CREATED }
            disk.write(folder / "Paper Lantern.lrc") { writeUtf8("[00:01.00]Paper lanterns rise") }
            runOnIdle { front.currentState = Lifecycle.State.RESUMED }
            val lantern = PanelLyrics.Synced(listOf(LrcLine(1_000, "Paper lanterns rise")))
            waitFor(lantern)
            runOnIdle { path = songs.getValue("Night Ferry").ref.path }
            waitFor(PanelLyrics.Plain(listOf(words)))
            assertEquals(emptyList(), seen.filter { (song, lyrics) -> song == path && lyrics == lantern })
        } finally {
            disk.deleteRecursively(folder)
        }
    }
}
