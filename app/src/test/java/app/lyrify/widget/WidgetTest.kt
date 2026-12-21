package app.lyrify.widget

import androidx.media3.common.Player
import app.lyrify.R
import app.lyrify.auto.CoverUris
import app.lyrify.auto.ownCover
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.player.PlaybackPlace
import app.lyrify.player.QueueBook
import app.lyrify.player.Repeat
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.withPlace
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.PlaybackSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SortSongs
import app.lyrify.settings.WidgetControl
import app.lyrify.settings.WidgetSettings
import app.lyrify.ui.DESTINATION_AI
import app.lyrify.ui.DESTINATION_PLAYER
import app.lyrify.ui.DESTINATION_WIDGET_SETTINGS
import app.lyrify.ui.FullScreen
import app.lyrify.ui.Page
import app.lyrify.ui.destinationPage
import app.lyrify.ui.destinationView
import app.lyrify.ui.queueDestination
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import kotlin.math.ceil

/**
 * The home-screen widgets: what they show from the player's state, when they are updated, and what their buttons send
 * to the session. Made-up names only.
 */
class WidgetTest {
    private val songs: List<Song> = (1..3).map {
        song("Music/Harbour Glass/0$it Paper Lantern $it.flac", title = "Paper Lantern $it", album = "Harbour Glass", artist = "Kit Calloway", track = it, id = 40L + it)
    }
    private val library = Library.of(songs, Settings())
    private val refs = songs.map { it.ref }
    private val playlist = QueueSource(SourceKind.PLAYLIST, "playlist:harbour", "Harbour Glass")
    private val playingSecond = QueueBook().play(refs, 1, playlist, now = 1).book
    private val settings = LibrarySettings()

    /** A 4-cell widget on a common phone, in dp: no button left out. */
    private val WIDE = 344f

    // The jumps of the player's seek buttons by default ("Skip amounts": 30 s back, 10 s forward).
    private fun loaded(index: Int, playing: Boolean, favourite: Boolean = false) = WidgetState.Loaded(
        song = refs[index],
        title = "Paper Lantern ${index + 1}",
        artist = "Kit Calloway",
        cover = "${41 + index}",
        playing = playing,
        favourite = favourite,
        album = "Harbour Glass",
        queue = playingSecond.currentId,
        backSeconds = 30,
        forwardSeconds = 10,
        // Large's list, from the song before the one playing.
        rows = playingSecond.current!!.items.mapIndexed { i, item -> QueueRow(item.uid, i + 1, "Paper Lantern ${i + 1}", "Kit Calloway", 200_000, playing = i == index) }.drop((index - 1).coerceAtLeast(0)),
        queueAt = index + 1,
        queueSize = 3,
    )

    // The state from the player's

    /** U2d0a (heartLabel moved to shared-ui and gives a compose resource): the heart's TalkBack name names the R ids itself. */
    @Test
    fun `the heart tells TalkBack what a tap does, Remove from Favourites while it is on (the wiring, read from the source)`() {
        val widgets = File("src/main/java/app/lyrify/widget/Widgets.kt").readText()
        assertTrue(widgets.contains("contentDescription = LocalContext.current.getString(if (state.favourite) R.string.lib_unfavourite else R.string.lib_favourite_song),"))
    }

    @Test
    fun `a song playing shows its title, artist, album, cover and Pause, with its queue and the player's jumps`() {
        assertEquals(loaded(1, playing = true), widgetState(playingSecond, library, playing = true, favourites = emptyList(), settings))
        assertEquals("q1", playingSecond.currentId)
    }

    @Test
    fun `the seek buttons jump as the player's do, by Skip amounts, and 30 s each way in a book`() {
        val chosen = widgetState(playingSecond, library, playing = true, favourites = emptyList(), settings, playback = PlaybackSettings(skipBackSeconds = 5, skipForwardSeconds = 15))
        assertEquals(loaded(1, playing = true).copy(backSeconds = 5, forwardSeconds = 15), chosen)
        val book = QueueBook().play(refs, 0, QueueSource(SourceKind.BOOK, "book:harbour", "Harbour Glass"), now = 1).book
        val inBook = widgetState(book, library, playing = true, favourites = emptyList(), settings, playback = PlaybackSettings(skipBackSeconds = 5, skipForwardSeconds = 15)) as WidgetState.Loaded
        assertEquals(30 to 30, inBook.backSeconds to inBook.forwardSeconds)
    }

    @Test
    fun `a song paused shows Play`() {
        assertEquals(loaded(1, playing = false), widgetState(playingSecond, library, playing = false, favourites = emptyList(), settings))
    }

    @Test
    fun `nothing loaded is the empty state, with no queue or the library not read yet`() {
        assertEquals(WidgetState.Empty, widgetState(QueueBook(), library, playing = false, favourites = emptyList(), settings))
        assertEquals(WidgetState.Empty, widgetState(QueueBook(), library, playing = true, favourites = refs, settings))
        assertEquals(WidgetState.Empty, widgetState(playingSecond, library = null, playing = false, favourites = emptyList(), settings))
    }

    @Test
    fun `the heart is on when the song playing is a favourite, by its path`() {
        val byPath = listOf(SongRef(refs[1].path, mediaStoreId = 999))
        assertEquals(loaded(1, playing = true, favourite = true), widgetState(playingSecond, library, playing = true, favourites = byPath, settings))
        assertEquals(loaded(1, playing = true), widgetState(playingSecond, library, playing = true, favourites = listOf(refs[0], refs[2]), settings))
    }

    @Test
    fun `Show file names shows the file's name, and a song not on the phone its file's name without artist or cover`() {
        val named = widgetState(playingSecond, library, playing = false, favourites = emptyList(), settings.copy(showFileNames = true)) as WidgetState.Loaded
        assertEquals("02 Paper Lantern 2.flac", named.title)
        val gone = SongRef("/storage/emulated/0/Music/Gone/Lost Signal.mp3")
        val missing = QueueBook().play(listOf(gone), 0, playlist, now = 1).book
        assertEquals(
            WidgetState.Loaded(
                gone, "Lost Signal.mp3", artist = null, cover = null, playing = false, favourite = false, album = null, queue = missing.currentId, backSeconds = 30, forwardSeconds = 10,
                rows = listOf(QueueRow(missing.current!!.items[0].uid, 1, "Lost Signal.mp3", artist = null, durationMs = 0, playing = true)), queueAt = 1, queueSize = 1,
            ),
            widgetState(missing, library, playing = false, favourites = emptyList(), settings),
        )
    }

    // The update triggers

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the widgets are updated only when the song, the play state, the favourite, the jumps, the queue, Shuffle or Repeat change`() = runTest(UnconfinedTestDispatcher()) {
        val book = MutableStateFlow(QueueBook())
        val songs = MutableStateFlow<Library?>(null)
        val playing = MutableStateFlow(false)
        val favourites = MutableStateFlow<List<SongRef>>(emptyList())
        val librarySettings = MutableStateFlow(settings)
        val playback = MutableStateFlow(PlaybackSettings())
        val repeat = MutableStateFlow(Repeat.OFF)
        val pushed = mutableListOf<WidgetState>()
        val job = launch { widgetStates(book, songs, playing, favourites, librarySettings, playback = playback, repeat = repeat).collect { pushed += it } }

        assertEquals(listOf<WidgetState>(WidgetState.Empty), pushed)
        songs.value = library
        book.value = playingSecond
        assertEquals(listOf(WidgetState.Empty, loaded(1, playing = false)), pushed)
        pushed.clear()

        playing.value = true
        assertEquals(listOf(loaded(1, playing = true)), pushed)
        pushed.clear()

        // Not a trigger: the place moving, a library read again, another song's heart, other settings.
        book.value = withPlace(book.value, PlaybackPlace(book.value.currentId, 1, 61_000))
        songs.value = Library.of(this@WidgetTest.songs, Settings())
        favourites.value = listOf(refs[2])
        librarySettings.value = settings.copy(songSort = SortSongs.entries.last())
        playback.value = playback.value.copy(countPlayAfterPercent = 80)
        assertEquals(emptyList<WidgetState>(), pushed)

        // A new jump for the seek buttons is drawn at once.
        playback.value = playback.value.copy(skipBackSeconds = 10)
        assertEquals(listOf(loaded(1, playing = true).copy(backSeconds = 10)), pushed)
        playback.value = playback.value.copy(skipBackSeconds = 30)
        pushed.clear()

        favourites.value = listOf(refs[2], refs[1])
        assertEquals(listOf(loaded(1, playing = true, favourite = true)), pushed)
        pushed.clear()

        val next = book.value.current!!.items[2].uid
        book.value = book.value.at(next, now = 2)
        playing.value = false
        assertEquals(listOf(loaded(2, playing = true, favourite = true), loaded(2, playing = false, favourite = true)), pushed)
        pushed.clear()

        // Shuffle and Repeat are drawn at once (their buttons, 4.1.1).
        repeat.value = Repeat.ALL
        assertEquals(listOf(Repeat.ALL), pushed.map { (it as WidgetState.Loaded).repeat })
        pushed.clear()
        book.value = book.value.toggleShuffle(kotlin.random.Random(5))
        assertEquals(listOf(true), pushed.map { (it as WidgetState.Loaded).shuffled })
        pushed.clear()

        // A song added to the queue playing is drawn at once: Large lists the queue (4.1.1).
        book.value = book.value.addTo(book.value.currentId!!, listOf(SongRef("/storage/emulated/0/Music/Night Ferry/Loose Thread.mp3")))!!.book
        assertEquals(listOf(4), pushed.map { (it as WidgetState.Loaded).queueSize })
        pushed.clear()

        book.value = QueueBook()
        assertEquals(listOf<WidgetState>(WidgetState.Empty), pushed)
        job.cancel()
    }

    // The layouts and their buttons (handoff/widget/preview-widget-v1.html, style A: "Sizes, and what fits on any phone")

    private val all = WidgetSettings(controls = WidgetControl.entries.filter { it.optional }.toSet())

    @Test
    fun `KJB simple is always Simple, the others Advanced on one row and Large from 170 dp`() {
        for (height in listOf(40f, 100f, 400f)) assertEquals(GlowLayout.SIMPLE, glowLayout(simple = true, height, fontScale = 1f))
        for (height in listOf(80f, 100f, 140f, 169.9f)) assertEquals("$height", GlowLayout.ADVANCED, glowLayout(simple = false, height, fontScale = 1f))
        // A widget placed at 4 by 2 before 4.1.1 draws Large: the bar and as much of the queue as fits.
        for (height in listOf(170f, 220f, 316f, 900f)) assertEquals("$height", GlowLayout.LARGE, glowLayout(simple = false, height, fontScale = 1f))
        assertEquals(170, GlowLayout.LARGE.fromHeightDp)
    }

    @Test
    fun `a KJB widget too short for Advanced's title over its buttons draws Simple's one row, sooner with larger text`() {
        // Item 135 (4.1.1 r1): Advanced's Play was cut off at its bottom edge. Android's own 4 by 1 is about 51 dp tall
        // turned sideways.
        for (height in listOf(40f, 51f, 60f, 79f)) assertEquals("$height", GlowLayout.SIMPLE, glowLayout(simple = false, height, fontScale = 1f))
        assertEquals(GlowLayout.ADVANCED, glowLayout(simple = false, 80f, fontScale = 1f))
        assertEquals(GlowLayout.SIMPLE, glowLayout(simple = false, 80f, fontScale = 1.3f))
        assertEquals(GlowLayout.ADVANCED, glowLayout(simple = false, 100f, fontScale = 1.3f))
        assertEquals(GlowLayout.SIMPLE, glowLayout(simple = false, 100f, fontScale = 2f))
    }

    @Test
    fun `at every height and text size the Play circle and the cover fit inside the widget, never cut off at its edge`() {
        // Item 135: the layout math the widgets draw by, from the provider's least height up, at the phone's text sizes.
        for (tenths in 400..2000) {
            val height = tenths / 10f
            for (fontScale in listOf(0.85f, 1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f)) {
                val at = "$height dp at $fontScale"
                for (simple in listOf(true, false)) {
                    val layout = glowLayout(simple, height, fontScale)
                    val most = rowButtonDp(layout, height, fontScale)
                    val play = minOf(controlDp(WidgetControl.PLAY, layout), most)
                    when (layout) {
                        GlowLayout.SIMPLE -> {
                            assertTrue(at, play <= height - 2 * ROW_MARGIN_MIN_DP)
                            assertTrue(at, glowCoverDp(layout, height) <= height - 2 * ROW_MARGIN_MIN_DP)
                        }
                        GlowLayout.ADVANCED -> {
                            val column = advancedColumnDp(height, fontScale)
                            // The column fits the widget, the cover fits beside it, and the title and the row fit in it.
                            assertTrue(at, column <= height - 2 * ROW_MARGIN_MIN_DP)
                            assertTrue(at, glowCoverDp(layout, height) <= height - 2 * ROW_MARGIN_MIN_DP)
                            assertTrue(at, ceil(WORDS_DP * fontScale).toInt() + play <= column)
                            assertTrue(at, play >= ROW_BUTTON_MIN_DP)
                        }
                        GlowLayout.LARGE -> assertEquals(at, controlDp(WidgetControl.PLAY, layout), play)
                    }
                }
            }
        }
    }

    @Test
    fun `Advanced keeps the mockup's sizes at 100 dp, and its buttons give way on a shorter row`() {
        // The mockup: an 80 dp cover, the title over a row with a 42 dp Play.
        assertEquals(80, glowCoverDp(GlowLayout.ADVANCED, 100f))
        assertEquals(42, rowButtonDp(GlowLayout.ADVANCED, 100f, fontScale = 1f))
        assertEquals(42, rowButtonDp(GlowLayout.ADVANCED, 160f, fontScale = 1f))
        // Shorter: the row's buttons shrink to fit under the title, Play last, never below the other buttons' 32.
        assertEquals(42, rowButtonDp(GlowLayout.ADVANCED, 90f, fontScale = 1f))
        assertEquals(32, rowButtonDp(GlowLayout.ADVANCED, 80f, fontScale = 1f))
        // Larger text takes more of the column, which grows to what it needs as far as the widget lets it.
        assertEquals(92, advancedColumnDp(100f, fontScale = 1.3f))
        assertEquals(40, rowButtonDp(GlowLayout.ADVANCED, 100f, fontScale = 1.3f))
        // Simple's one row: its buttons as tall as the widget less a little room, Play's 44 from 52 dp up.
        assertEquals(44, minOf(controlDp(WidgetControl.PLAY, GlowLayout.SIMPLE), rowButtonDp(GlowLayout.SIMPLE, 52f, fontScale = 1f)))
        assertEquals(32, rowButtonDp(GlowLayout.SIMPLE, 40f, fontScale = 1f))
        assertEquals(43, rowButtonDp(GlowLayout.SIMPLE, 51f, fontScale = 1f))
    }

    @Test
    fun `the cover keeps the mockup's size, and gives way on a short row`() {
        assertEquals(64, glowCoverDp(GlowLayout.SIMPLE, 100f))
        assertEquals(80, glowCoverDp(GlowLayout.ADVANCED, 100f))
        assertEquals(70, glowCoverDp(GlowLayout.ADVANCED, 90f))
        assertEquals(54, glowCoverDp(GlowLayout.SIMPLE, 74f))
        // Shorter than the least cover and its room: the cover is the widget's height less a little room (item 135).
        assertEquals(40, glowCoverDp(GlowLayout.SIMPLE, 48f))
        assertEquals(32, glowCoverDp(GlowLayout.SIMPLE, 40f))
        assertEquals(64, glowCoverDp(GlowLayout.LARGE, 170f))
        assertEquals(64, glowCoverDp(GlowLayout.LARGE, 600f))
    }

    @Test
    fun `Simple shows Play and Next, and Previous once it is 280 dp wide, never other buttons`() {
        val playing = loaded(1, playing = true)
        assertEquals(WidgetControls(emptyList(), listOf(WidgetControl.PLAY, WidgetControl.NEXT), emptySet()), widgetControls(playing, GlowLayout.SIMPLE, 279f, 100f, all))
        assertEquals(listOf(WidgetControl.PREVIOUS, WidgetControl.PLAY, WidgetControl.NEXT), widgetControls(playing, GlowLayout.SIMPLE, 280f, 100f, all).row)
        assertEquals(emptyList<WidgetControl>(), widgetControls(playing, GlowLayout.SIMPLE, 400f, 100f, all).top)
    }

    @Test
    fun `Advanced has Love, Queue and Add to playlist beside the title, and the jumps either side of Play`() {
        val playing = loaded(1, playing = true)
        // 4 cells on a 390 dp phone.
        assertEquals(
            WidgetControls(
                top = listOf(WidgetControl.LOVE, WidgetControl.QUEUE, WidgetControl.ADD),
                row = listOf(WidgetControl.PREVIOUS, WidgetControl.REWIND, WidgetControl.PLAY, WidgetControl.FORWARD, WidgetControl.NEXT),
                aside = emptySet(),
            ),
            widgetControls(playing, GlowLayout.ADVANCED, 366f, 100f, WidgetSettings()),
        )
        // Everything turned off: Previous, Play and Next stay.
        assertEquals(WidgetControls(emptyList(), listOf(WidgetControl.PREVIOUS, WidgetControl.PLAY, WidgetControl.NEXT), emptySet()), widgetControls(playing, GlowLayout.ADVANCED, 366f, 100f, WidgetSettings(controls = emptySet())))
        // No queue to open: no Queue button.
        assertEquals(listOf(WidgetControl.LOVE, WidgetControl.ADD), widgetControls(playing.copy(queue = null), GlowLayout.ADVANCED, 366f, 100f, WidgetSettings()).top)
    }

    @Test
    fun `on a narrow Advanced, Shuffle moves up beside the title while there is room, and Repeat steps aside, until the cover is off`() {
        val playing = loaded(1, playing = true)
        // 4 cells on a 360 dp phone, every button on.
        assertEquals(
            WidgetControls(
                top = listOf(WidgetControl.LOVE, WidgetControl.QUEUE, WidgetControl.ADD, WidgetControl.SHUFFLE),
                row = listOf(WidgetControl.PREVIOUS, WidgetControl.REWIND, WidgetControl.PLAY, WidgetControl.FORWARD, WidgetControl.NEXT),
                aside = setOf(WidgetControl.REPEAT),
            ),
            widgetControls(playing, GlowLayout.ADVANCED, 336f, 100f, all),
        )
        assertEquals(
            WidgetControls(
                top = listOf(WidgetControl.LOVE, WidgetControl.QUEUE, WidgetControl.ADD),
                row = listOf(WidgetControl.SHUFFLE, WidgetControl.PREVIOUS, WidgetControl.REWIND, WidgetControl.PLAY, WidgetControl.FORWARD, WidgetControl.NEXT, WidgetControl.REPEAT),
                aside = emptySet(),
            ),
            widgetControls(playing, GlowLayout.ADVANCED, 336f, 100f, all.copy(cover = false)),
        )
        // A short row shrinks the cover, and its room goes to the buttons.
        assertEquals(setOf(WidgetControl.REPEAT), widgetControls(playing, GlowLayout.ADVANCED, 356f, 100f, all).aside)
        assertEquals(
            listOf(WidgetControl.SHUFFLE, WidgetControl.PREVIOUS, WidgetControl.REWIND, WidgetControl.PLAY, WidgetControl.FORWARD, WidgetControl.NEXT, WidgetControl.REPEAT),
            widgetControls(playing, GlowLayout.ADVANCED, 356f, 80f, all).row,
        )
        // Narrower still: the jumps step aside too, after Shuffle and Repeat.
        val tight = widgetControls(playing, GlowLayout.ADVANCED, 250f, 100f, all)
        assertEquals(listOf(WidgetControl.PREVIOUS, WidgetControl.PLAY, WidgetControl.NEXT), tight.row)
        assertTrue(setOf(WidgetControl.REWIND, WidgetControl.FORWARD, WidgetControl.REPEAT).all { it in tight.aside })
    }

    @Test
    fun `Large has one row of icons, the jumps stepping aside on 390 dp phones, Repeat then Shuffle first`() {
        val playing = loaded(1, playing = true)
        assertEquals(
            WidgetControls(emptyList(), listOf(WidgetControl.LOVE, WidgetControl.PREVIOUS, WidgetControl.PLAY, WidgetControl.NEXT, WidgetControl.ADD, WidgetControl.QUEUE), setOf(WidgetControl.REWIND, WidgetControl.FORWARD)),
            widgetControls(playing, GlowLayout.LARGE, 366f, 316f, WidgetSettings()),
        )
        // 4 cells on a 412 dp phone: they fit; with Shuffle and Repeat on, those two step aside unless the cover is off.
        assertEquals(
            listOf(WidgetControl.LOVE, WidgetControl.PREVIOUS, WidgetControl.REWIND, WidgetControl.PLAY, WidgetControl.FORWARD, WidgetControl.NEXT, WidgetControl.ADD, WidgetControl.QUEUE),
            widgetControls(playing, GlowLayout.LARGE, 388f, 316f, WidgetSettings()).row,
        )
        assertEquals(setOf(WidgetControl.REPEAT, WidgetControl.SHUFFLE), widgetControls(playing, GlowLayout.LARGE, 388f, 316f, all).aside)
        assertEquals(
            WidgetControls(
                emptyList(),
                listOf(
                    WidgetControl.LOVE, WidgetControl.SHUFFLE, WidgetControl.PREVIOUS, WidgetControl.REWIND, WidgetControl.PLAY,
                    WidgetControl.FORWARD, WidgetControl.NEXT, WidgetControl.REPEAT, WidgetControl.ADD, WidgetControl.QUEUE,
                ),
                emptySet(),
            ),
            widgetControls(playing, GlowLayout.LARGE, 388f, 316f, all.copy(cover = false)),
        )
        // Narrower than four cells (resized to the provider's least width): Add to playlist, then Queue, then Love step aside too.
        assertEquals(
            WidgetControls(emptyList(), listOf(WidgetControl.LOVE, WidgetControl.PREVIOUS, WidgetControl.PLAY, WidgetControl.NEXT), setOf(WidgetControl.REWIND, WidgetControl.FORWARD, WidgetControl.ADD, WidgetControl.QUEUE)),
            widgetControls(playing, GlowLayout.LARGE, 250f, 316f, WidgetSettings()),
        )
        // With the cover off on a 390 dp phone, the jumps fit again.
        assertEquals(emptySet<WidgetControl>(), widgetControls(playing, GlowLayout.LARGE, 366f, 316f, WidgetSettings(cover = false)).aside)
    }

    @Test
    fun `Settings says which buttons step aside on this phone, whatever plays now`() {
        assertEquals(setOf(WidgetControl.REPEAT), stepsAside(GlowLayout.ADVANCED, 336f, all))
        assertEquals(setOf(WidgetControl.REWIND, WidgetControl.FORWARD), stepsAside(GlowLayout.LARGE, 366f, WidgetSettings()))
        assertEquals(emptySet<WidgetControl>(), stepsAside(GlowLayout.LARGE, 366f, WidgetSettings(cover = false)))
        // Only buttons turned on step aside.
        assertEquals(emptySet<WidgetControl>(), stepsAside(GlowLayout.LARGE, 366f, WidgetSettings(controls = setOf(WidgetControl.LOVE))))
    }

    @Test
    fun `nothing playing shows Play only, at every size`() {
        for (layout in GlowLayout.entries) assertEquals(WidgetControls(emptyList(), listOf(WidgetControl.PLAY), emptySet()), widgetControls(WidgetState.Empty, layout, 400f, layout.shapeHeightDp.toFloat(), all))
    }

    @Test
    fun `in a book the jumps stand where Previous and Next are, with no Shuffle or Repeat, as the notification does`() {
        // A book's session takes no Previous or Next (LyrifyPlayer's NOT_IN_A_BOOK), and a book never shuffles or repeats.
        val book = QueueBook().play(refs, 0, QueueSource(SourceKind.BOOK, "book:harbour", "Harbour Glass"), now = 1).book
        val inBook = widgetState(book, library, playing = true, favourites = emptyList(), settings) as WidgetState.Loaded
        assertTrue(inBook.book)
        val jumps = listOf(WidgetControl.REWIND, WidgetControl.PLAY, WidgetControl.FORWARD)
        assertEquals(jumps, widgetControls(inBook, GlowLayout.SIMPLE, 280f, 100f, all).row)
        // Going back to hear a part again is what a book's listener needs most.
        assertEquals(listOf(WidgetControl.REWIND, WidgetControl.PLAY), widgetControls(inBook, GlowLayout.SIMPLE, 279f, 100f, all).row)
        assertEquals(WidgetControls(listOf(WidgetControl.LOVE, WidgetControl.QUEUE, WidgetControl.ADD), jumps, emptySet()), widgetControls(inBook, GlowLayout.ADVANCED, 336f, 100f, all))
        // The jumps stay even when turned off: they are the book's Previous and Next.
        assertEquals(jumps, widgetControls(inBook, GlowLayout.ADVANCED, 336f, 100f, WidgetSettings(controls = emptySet())).row)
        assertEquals(listOf(WidgetControl.LOVE) + jumps + listOf(WidgetControl.ADD, WidgetControl.QUEUE), widgetControls(inBook, GlowLayout.LARGE, 366f, 316f, all).row)
        assertEquals(
            listOf(R.drawable.ic_replay_30, R.drawable.ic_pause_fill, R.drawable.ic_forward_30),
            jumps.map { widgetButton(it, inBook)?.icon },
        )
        assertEquals(false, (widgetState(playingSecond, library, playing = true, favourites = emptyList(), settings) as WidgetState.Loaded).book)
    }

    /** Sense audit M-8: the live Camp's queue keeps the Camp's order (Queues.toggleShuffle) and plays as Repeat off (repeatPlayed). */
    @Test
    fun `while Wren's phone plays the live Camp's queue, the widget has no Shuffle or Repeat, its Previous and Next stay`() {
        val camp = QueueBook().play(refs, 1, QueueSource(SourceKind.CAMP, "camp-1", "Auk"), now = 1).book
        val live = widgetState(camp, library, playing = true, favourites = emptyList(), settings, liveCamp = "camp-1") as WidgetState.Loaded
        assertTrue(live.camp)
        assertFalse(live.book)
        // With room for every button (the cover off), as the layouts' own tests have them less Shuffle and Repeat.
        val roomy = all.copy(cover = false)
        assertEquals(
            WidgetControls(
                top = listOf(WidgetControl.LOVE, WidgetControl.QUEUE, WidgetControl.ADD),
                row = listOf(WidgetControl.PREVIOUS, WidgetControl.REWIND, WidgetControl.PLAY, WidgetControl.FORWARD, WidgetControl.NEXT),
                aside = emptySet(),
            ),
            widgetControls(live, GlowLayout.ADVANCED, 336f, 100f, roomy),
        )
        assertEquals(
            WidgetControls(
                emptyList(),
                listOf(WidgetControl.LOVE, WidgetControl.PREVIOUS, WidgetControl.REWIND, WidgetControl.PLAY, WidgetControl.FORWARD, WidgetControl.NEXT, WidgetControl.ADD, WidgetControl.QUEUE),
                emptySet(),
            ),
            widgetControls(live, GlowLayout.LARGE, 388f, 316f, roomy),
        )
        // Once that Camp is over, or for another Camp's queue, they are back.
        assertFalse((widgetState(camp, library, playing = true, favourites = emptyList(), settings, liveCamp = "camp-2") as WidgetState.Loaded).camp)
        assertFalse((widgetState(camp, library, playing = true, favourites = emptyList(), settings) as WidgetState.Loaded).camp)
        assertTrue(WidgetControl.SHUFFLE in widgetControls(live.copy(camp = false), GlowLayout.LARGE, 388f, 316f, roomy).row)
        assertTrue(File("src/main/java/app/lyrify/widget/Widgets.kt").readText().contains("liveCamp = CampPart.liveCamp,"))
    }

    @Test
    fun `each button has its icon and its label, the jumps their seconds in the icon as the player shows them`() {
        val playing = loaded(0, playing = true)
        assertEquals(
            listOf(
                WidgetButton(WidgetCommand.REWIND, R.drawable.ic_replay_30, R.plurals.player_back_seconds, seconds = 30),
                WidgetButton(WidgetCommand.PREVIOUS, R.drawable.ic_skip_previous_fill, R.string.player_previous),
                WidgetButton(WidgetCommand.PAUSE, R.drawable.ic_pause_fill, R.string.player_pause),
                WidgetButton(WidgetCommand.NEXT, R.drawable.ic_skip_next_fill, R.string.player_next),
                WidgetButton(WidgetCommand.FORWARD, R.drawable.ic_forward_10, R.plurals.player_forward_seconds, seconds = 10),
                WidgetButton(WidgetCommand.SHUFFLE, R.drawable.ic_shuffle, R.string.player_shuffle_off),
                WidgetButton(WidgetCommand.REPEAT, R.drawable.ic_repeat, R.string.player_repeat_off),
            ),
            listOf(WidgetControl.REWIND, WidgetControl.PREVIOUS, WidgetControl.PLAY, WidgetControl.NEXT, WidgetControl.FORWARD, WidgetControl.SHUFFLE, WidgetControl.REPEAT).map { widgetButton(it, playing) },
        )
        val chosen = loaded(0, playing = false).copy(backSeconds = 5, forwardSeconds = 15, shuffled = true, repeat = Repeat.ONE)
        assertEquals(
            listOf(R.drawable.ic_replay_5, R.drawable.ic_play_arrow_fill, R.drawable.ic_forward_15, R.drawable.ic_shuffle, R.drawable.ic_repeat_one),
            listOf(WidgetControl.REWIND, WidgetControl.PLAY, WidgetControl.FORWARD, WidgetControl.SHUFFLE, WidgetControl.REPEAT).map { widgetButton(it, chosen)?.icon },
        )
        assertEquals(WidgetButton(WidgetCommand.SHUFFLE, R.drawable.ic_shuffle, R.string.player_shuffle_on, on = true), widgetButton(WidgetControl.SHUFFLE, chosen))
        assertEquals(WidgetButton(WidgetCommand.REPEAT, R.drawable.ic_repeat_one, R.string.player_repeat_one, on = true), widgetButton(WidgetControl.REPEAT, chosen))
        assertEquals(R.string.player_repeat_all, widgetButton(WidgetControl.REPEAT, chosen.copy(repeat = Repeat.ALL))?.label)
        // Love, Queue and Add to playlist are not the session's: they have their own actions.
        for (own in listOf(WidgetControl.LOVE, WidgetControl.QUEUE, WidgetControl.ADD)) assertNull(widgetButton(own, playing))
        assertEquals(WidgetButton(WidgetCommand.PLAY, R.drawable.ic_play_arrow_fill, R.string.player_play), widgetButton(WidgetControl.PLAY, WidgetState.Empty))
    }

    @Test
    fun `a button's command comes back from its action, and an unknown one sends nothing`() {
        for (command in WidgetCommand.entries) assertEquals(command, WidgetCommand.of(command.name))
        assertNull(WidgetCommand.of(null))
        assertNull(WidgetCommand.of("LYRICS"))
    }

    @Test
    fun `each command is one call on the session's player, Shuffle and Repeat each their next step`() {
        val sent = mutableListOf<String>()
        var shuffle = false
        var repeat = Player.REPEAT_MODE_OFF
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getShuffleModeEnabled" -> shuffle
                "getRepeatMode" -> repeat
                else -> {
                    sent += method.name + (args?.joinToString(prefix = " ").orEmpty())
                    if (method.name == "setShuffleModeEnabled") shuffle = args!![0] as Boolean
                    if (method.name == "setRepeatMode") repeat = args!![0] as Int
                    null
                }
            }
        } as Player
        for (command in WidgetCommand.entries) command.sendTo(player)
        // The jumps are the session's own seek back and forward: the player's "Skip amounts", a book's 30 s.
        assertEquals(listOf("play", "pause", "seekToNext", "seekToPrevious", "seekBack", "seekForward", "setShuffleModeEnabled true", "setRepeatMode ${Player.REPEAT_MODE_ALL}"), sent)
        // Shuffle off again, and Repeat all, one, off, as the player's own buttons go round.
        sent.clear()
        WidgetCommand.SHUFFLE.sendTo(player)
        repeat(3) { WidgetCommand.REPEAT.sendTo(player) }
        assertEquals(listOf("setShuffleModeEnabled false", "setRepeatMode ${Player.REPEAT_MODE_ONE}", "setRepeatMode ${Player.REPEAT_MODE_OFF}", "setRepeatMode ${Player.REPEAT_MODE_ALL}"), sent)
    }

    @Test
    fun `the command was taken once the player shows it, Play only once it plays`() {
        val none: (Int) -> Boolean = { false }
        assertEquals(true, WidgetCommand.PLAY.took(playing = true, happened = none))
        assertEquals(false, WidgetCommand.PLAY.took(playing = false, happened = { it == Player.EVENT_PLAY_WHEN_READY_CHANGED }))
        assertEquals(true, WidgetCommand.PAUSE.took(playing = false, happened = { it == Player.EVENT_PLAY_WHEN_READY_CHANGED }))
        assertEquals(false, WidgetCommand.PAUSE.took(playing = false, happened = none))
        for (skip in listOf(WidgetCommand.NEXT, WidgetCommand.PREVIOUS)) {
            assertEquals(true, skip.took(playing = true, happened = { it == Player.EVENT_MEDIA_ITEM_TRANSITION }))
            assertEquals(true, skip.took(playing = true, happened = { it == Player.EVENT_POSITION_DISCONTINUITY }))
            assertEquals(false, skip.took(playing = true, happened = { it == Player.EVENT_IS_PLAYING_CHANGED }))
        }
        for (jump in listOf(WidgetCommand.REWIND, WidgetCommand.FORWARD)) {
            assertEquals(true, jump.took(playing = false, happened = { it == Player.EVENT_POSITION_DISCONTINUITY }))
            assertEquals(false, jump.took(playing = true, happened = { it == Player.EVENT_PLAY_WHEN_READY_CHANGED }))
        }
        assertEquals(true, WidgetCommand.SHUFFLE.took(playing = true, happened = { it == Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED }))
        assertEquals(false, WidgetCommand.SHUFFLE.took(playing = true, happened = { it == Player.EVENT_REPEAT_MODE_CHANGED }))
        assertEquals(true, WidgetCommand.REPEAT.took(playing = false, happened = { it == Player.EVENT_REPEAT_MODE_CHANGED }))
        assertEquals(false, WidgetCommand.REPEAT.took(playing = false, happened = none))
    }

    @Test
    fun `each command waits for the session to offer it, so a tap that starts KJB is not lost before the queue is loaded`() {
        val offered = mapOf(
            WidgetCommand.PLAY to Player.COMMAND_PLAY_PAUSE,
            WidgetCommand.PAUSE to Player.COMMAND_PLAY_PAUSE,
            WidgetCommand.NEXT to Player.COMMAND_SEEK_TO_NEXT,
            WidgetCommand.PREVIOUS to Player.COMMAND_SEEK_TO_PREVIOUS,
            WidgetCommand.REWIND to Player.COMMAND_SEEK_BACK,
            WidgetCommand.FORWARD to Player.COMMAND_SEEK_FORWARD,
            WidgetCommand.SHUFFLE to Player.COMMAND_SET_SHUFFLE_MODE,
            WidgetCommand.REPEAT to Player.COMMAND_SET_REPEAT_MODE,
        )
        assertEquals(offered, WidgetCommand.entries.associateWith { it.offered })
    }

    // The current queue (Large)

    @Test
    fun `Large lists the current queue from the song before the one playing, numbered, the playing one marked, with lengths`() {
        val many = (1..80).map { song("Music/Long Road/$it Mile $it.mp3", title = "Mile $it", album = "Long Road", artist = "Fen Lights", track = it, id = 100L + it, durationMs = 60_000L + it) }
        val road = Library.of(many, Settings())
        val atTenth = QueueBook().play(many.map { it.ref }, 9, playlist, now = 1).book
        val state = widgetState(atTenth, road, playing = true, favourites = emptyList(), settings) as WidgetState.Loaded
        assertEquals(10 to 80, state.queueAt to state.queueSize)
        assertEquals(QUEUE_ROWS, state.rows.size)
        assertEquals((9..9 + QUEUE_ROWS - 1).toList(), state.rows.map { it.number })
        val items = atTenth.current!!.items
        assertEquals(QueueRow(items[8].uid, 9, "Mile 9", "Fen Lights", 60_009, playing = false), state.rows[0])
        assertEquals(QueueRow(items[9].uid, 10, "Mile 10", "Fen Lights", 60_010, playing = true), state.rows[1])
        assertEquals(listOf(10), state.rows.filter { it.playing }.map { it.number })
        // The first song: the list starts with it; a short queue lists every song.
        val first = widgetState(QueueBook().play(many.map { it.ref }, 0, playlist, now = 1).book, road, playing = true, favourites = emptyList(), settings) as WidgetState.Loaded
        assertEquals(1, first.rows.first().number)
        assertEquals(listOf(1, 2, 3), (widgetState(playingSecond, library, playing = true, favourites = emptyList(), settings) as WidgetState.Loaded).rows.map { it.number })
        // A song not on the phone shows its file's name, with no artist or length.
        val gone = SongRef("/storage/emulated/0/Music/Gone/Lost Signal.mp3")
        val missing = widgetState(QueueBook().play(listOf(gone), 0, playlist, now = 1).book, library, playing = false, favourites = emptyList(), settings) as WidgetState.Loaded
        assertEquals(listOf("Lost Signal.mp3" to null), missing.rows.map { it.title to it.artist })
        assertEquals(0L, missing.rows.single().durationMs)
    }

    @Test
    fun `a tap on a row plays that song of the queue, found by its id, and a song gone since plays nothing`() = runTest {
        val items = playingSecond.current!!.items
        val queue = playingSecond.currentId!!
        val ready = MutableStateFlow(true)
        assertEquals(2, rowIndex(ready, MutableStateFlow(playingSecond), queue, items[2].uid))
        assertEquals(0, rowIndex(ready, MutableStateFlow(playingSecond), queue, items[0].uid))
        // The queue changed since the widget was drawn: the song is found where it is now.
        assertEquals(0, rowIndex(ready, MutableStateFlow(playingSecond.move(queue, 2, 0)), queue, items[2].uid))
        assertNull(rowIndex(ready, MutableStateFlow(playingSecond), queue, uid = 9_999))
        assertNull(rowIndex(ready, MutableStateFlow(playingSecond), "q-gone", items[0].uid))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a row tapped while KJB starts again waits for the queues to be read, then finds its song`() = runTest(UnconfinedTestDispatcher()) {
        // The home screen keeps the last list after KJB was killed; the tap starts KJB, whose queues are read in the background.
        val ready = MutableStateFlow(false)
        val book = MutableStateFlow(QueueBook())
        val items = playingSecond.current!!.items
        val found = async { rowIndex(ready, book, playingSecond.currentId!!, items[2].uid) }
        assertFalse(found.isCompleted)
        book.value = playingSecond
        ready.value = true
        assertEquals(2, found.await())
    }

    @Test
    fun `Shuffle and Repeat show the queue's and the player's, and a book never shuffles or repeats`() {
        val shuffled = playingSecond.toggleShuffle(kotlin.random.Random(3))
        val state = widgetState(shuffled, library, playing = true, favourites = emptyList(), settings, repeat = Repeat.ALL) as WidgetState.Loaded
        assertTrue(state.shuffled)
        assertEquals(Repeat.ALL, state.repeat)
        val book = QueueBook().play(refs, 0, QueueSource(SourceKind.BOOK, "book:harbour", "Harbour Glass"), now = 1).book
        val inBook = widgetState(book, library, playing = true, favourites = emptyList(), settings, repeat = Repeat.ONE) as WidgetState.Loaded
        assertEquals(false to Repeat.OFF, inBook.shuffled to inBook.repeat)
    }

    // The cover

    @Test
    fun `the widget's destinations are the player and, from its Reconfigure, Settings' widget page`() {
        assertEquals(Page.WidgetSettings(), destinationPage(DESTINATION_WIDGET_SETTINGS))
        assertNull(destinationView(DESTINATION_WIDGET_SETTINGS))
        assertEquals(FullScreen.Player, destinationView(DESTINATION_PLAYER))
        assertNull(destinationView(DESTINATION_AI))
        assertNull(destinationView(null))
    }

    @Test
    fun `Queue opens KJB on the page of the queue playing`() {
        val destination = queueDestination(loaded(1, playing = true).queue!!)
        assertEquals(Page.Queue("q1"), destinationPage(destination))
        assertNull(destinationView(destination))
        // A queue's id is taken whole, whatever it holds.
        assertEquals(Page.Queue("q/7"), destinationPage(queueDestination("q/7")))
        assertNull(destinationPage("queue"))
    }

    @Test
    fun `a cover is read once per song, and again after a read that failed`() {
        assertEquals("42", coverToRead(loaded(1, playing = true), readFor = null, noArtAt = null, now = 0))
        assertEquals("42", coverToRead(loaded(1, playing = true), readFor = "41", noArtAt = null, now = 0))
        assertNull(coverToRead(loaded(1, playing = false), readFor = "42", noArtAt = null, now = NO_ART_RECHECK_MS * 10))
        assertNull(coverToRead(WidgetState.Empty, readFor = "42", noArtAt = null, now = 0))
        assertNull(coverToRead(loaded(1, playing = true).copy(cover = null), readFor = null, noArtAt = null, now = 0))
        // No art for the song: kept, and read once more from NO_ART_RECHECK_MS after that read.
        assertNull(coverToRead(loaded(1, playing = true), readFor = "42", noArtAt = 5_000, now = 5_000 + NO_ART_RECHECK_MS - 1))
        assertEquals("42", coverToRead(loaded(1, playing = true), readFor = "42", noArtAt = 5_000, now = 5_000 + NO_ART_RECHECK_MS))
    }

    @Test
    fun `a cover read that failed records no path, so the next update reads it again, and a cover read stays for the song`() = runTest {
        val reads = mutableListOf<String>()
        // The cover could not be read now (CarCovers.read gave none): the default cover is drawn, and no path kept.
        val failed = Widgets.withCover(loaded(1, playing = true), Shown(WidgetState.Empty), now = 1_000, tint = false) { reads += it; null }
        assertNull(failed.coverOf)
        assertNull(failed.cover)
        // Pause, the next update a moment later: it reads again, without waiting for NO_ART_RECHECK_MS.
        Widgets.withCover(loaded(1, playing = false), failed, now = 1_001, tint = false) { reads += it; null }
        assertEquals(listOf("42", "42"), reads)
        // A cover read for the song is kept: no read until the song changes.
        val kept = Widgets.withCover(loaded(1, playing = true), Shown(loaded(1, playing = false), coverOf = "42"), now = 1_002, tint = false) { reads += it; null }
        assertEquals("42", kept.coverOf)
        assertEquals(listOf("42", "42"), reads)
    }

    @Test
    fun `a theme between the cover's glow and its tint makes the song's pictures again, other theme changes do not`() = runTest {
        val reads = mutableListOf<String>()
        val read: suspend (String) -> CoverRead? = { reads += it; CoverRead.NoArt }
        val glow = Widgets.withCover(loaded(1, playing = true), Shown(WidgetState.Empty), now = 1_000, tint = false, read)
        assertEquals(false, glow.tint)
        // Light, Dark or Match system after From album art: the tint is made, from the session's cover kept.
        val tinted = Widgets.withCover(loaded(1, playing = true), glow, now = 1_001, tint = true, read)
        assertEquals(true, tinted.tint)
        // Dark after Light: the same tint.
        Widgets.withCover(loaded(1, playing = false), tinted, now = 1_002, tint = true, read)
        assertEquals(listOf("42", "42"), reads)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a cover Covers & tags changed is read again at once, for the song playing only`() = runTest(UnconfinedTestDispatcher()) {
        // The state carries the version of the song playing's cover (CoverVersions), and only that song's.
        val changed = loaded(1, playing = true).copy(coverVersion = 2)
        assertEquals(changed, widgetState(playingSecond, library, playing = true, favourites = emptyList(), settings, versions = mapOf(refs[1].path to 2, refs[0].path to 5)))
        assertEquals(loaded(1, playing = true), widgetState(playingSecond, library, playing = true, favourites = emptyList(), settings, versions = mapOf(refs[0].path to 5)))

        // The cover read before the change is read again, then kept as any cover read.
        val reads = mutableListOf<String>()
        val read: suspend (String) -> CoverRead? = { reads += it; CoverRead.NoArt }
        val before = Widgets.withCover(loaded(1, playing = true), Shown(WidgetState.Empty), now = 1_000, tint = false, read)
        val after = Widgets.withCover(changed, before, now = 1_001, tint = false, read)
        Widgets.withCover(changed.copy(playing = false), after, now = 1_002, tint = false, read)
        assertEquals(listOf("42", "42"), reads)

        // The widgets are pushed the new state when the song playing's cover changes, not another song's.
        val versions = MutableStateFlow<Map<String, Int>>(emptyMap())
        val pushed = mutableListOf<WidgetState>()
        val job = launch {
            widgetStates(MutableStateFlow(playingSecond), MutableStateFlow(library), MutableStateFlow(true), MutableStateFlow(emptyList()), MutableStateFlow(settings), versions)
                .collect { pushed += it }
        }
        versions.value = mapOf(refs[0].path to 1)
        versions.value = mapOf(refs[0].path to 1, refs[1].path to 2)
        assertEquals(listOf(loaded(1, playing = true), changed), pushed)
        job.cancel()
    }

    @Test
    fun `a song with no art keeps the default cover, and is read once more at the first update a minute on`() = runTest {
        val reads = mutableListOf<String>()
        val noArt: suspend (String) -> CoverRead? = { reads += it; CoverRead.NoArt }
        // MediaStore has no art for the song (FileNotFoundException, which it may also give for a moment's failure).
        val first = Widgets.withCover(loaded(1, playing = true), Shown(WidgetState.Empty), now = 1_000, tint = false, noArt)
        assertEquals("42", first.coverOf)
        assertNull(first.cover)
        assertNull(first.glow)
        // Updates before the bound draw the default cover again, and read nothing.
        val paused = Widgets.withCover(loaded(1, playing = false), first, now = 1_000 + NO_ART_RECHECK_MS - 1, tint = false, noArt)
        assertEquals("42", paused.coverOf)
        assertEquals(listOf("42"), reads)
        // The first update from the bound on reads it once more...
        val again = Widgets.withCover(loaded(1, playing = true), paused, now = 1_000 + NO_ART_RECHECK_MS, tint = false, noArt)
        assertEquals("42", again.coverOf)
        assertEquals(listOf("42", "42"), reads)
        // ...and what it finds stays for the song: no art for good, until the song changes.
        val later = Widgets.withCover(loaded(1, playing = false), again, now = 1_000 + 10 * NO_ART_RECHECK_MS, tint = false, noArt)
        assertEquals("42", later.coverOf)
        assertEquals(listOf("42", "42"), reads)
        // Another song is read at once.
        Widgets.withCover(loaded(2, playing = true), later, now = 1_000 + 10 * NO_ART_RECHECK_MS, tint = false, noArt)
        assertEquals(listOf("42", "42", "43"), reads)

        // Another song inside the minute is read at once; back to the first, it is read at once too, with a new minute.
        reads.clear()
        val other = Widgets.withCover(loaded(2, playing = true), first, now = 1_001, tint = false, noArt)
        val back = Widgets.withCover(loaded(1, playing = true), other, now = 1_002, tint = false, noArt)
        Widgets.withCover(loaded(1, playing = false), back, now = 1_002 + NO_ART_RECHECK_MS - 1, tint = false, noArt)
        assertEquals(listOf("43", "42"), reads)

        // A read again that fails keeps no path: the next update reads at once, as after any failed read.
        reads.clear()
        val failedAgain = Widgets.withCover(loaded(1, playing = true), first, now = 1_000 + NO_ART_RECHECK_MS, tint = false) { reads += it; null }
        assertNull(failedAgain.coverOf)
        Widgets.withCover(loaded(1, playing = false), failedAgain, now = 1_000 + NO_ART_RECHECK_MS + 1, tint = false, noArt)
        assertEquals(listOf("42", "42"), reads)
    }

    @Test
    fun `a file another app opened shows its own cover, read in KJB's process, or the default cover without one`() = runTest {
        // A copy the library does not know: its file's name, and its cover by the copy's key, never its path.
        val copy = SongRef("/data/user/0/app.lyrify/cache/opened/1763290000000/12/Paper Harbour.mp3")
        val opened = QueueBook().play(listOf(copy), 0, QueueSource(SourceKind.OPENED, "opened", ""), now = 1).book
        val state = widgetState(opened, library, playing = true, favourites = emptyList(), settings) as WidgetState.Loaded
        assertEquals("Paper Harbour.mp3", state.title)
        assertEquals("opened-1763290000000-12", state.cover)

        // The widget reads that key at its signed uri, as the notification does (CarCovers.read): the copy's own cover,
        // else the default. A song's MediaStore id is never read for it.
        val uris = CoverUris("app.lyrify.covers", ByteArray(32) { 7 })
        fun own(path: String, cover: String?) =
            ownCover(uris.pathOf(listOf(path, uris.sign(path))).orEmpty(), { error("not a song") }, { key -> cover.takeIf { key == state.cover } }) { "default" }
        val reads = mutableListOf<String>()
        val shown = Widgets.withCover(state, Shown(WidgetState.Empty), now = 1_000, tint = false) { path -> reads += path; CoverRead.NoArt }
        assertEquals(listOf("opened-1763290000000-12"), reads)
        assertEquals("copy's cover", own(reads.single(), "copy's cover"))
        // A copy without a cover: the default cover, kept as for a song with no art.
        assertEquals("default", own(reads.single(), null))
        assertEquals("opened-1763290000000-12", shown.coverOf)
        assertNull(shown.cover)
    }

    // After the player is gone

    @Test
    fun `the player stopping while a cover is read leaves its song paused, never playing`() = runTest {
        var alive = true
        val stopped = Widgets.reconciled(Shown(loaded(1, playing = true)), saved = null, { alive }, now = 1_000, tint = false) { alive = false; CoverRead.NoArt }
        assertEquals(loaded(1, playing = false), stopped.state)
        // The read was for that song: it stands.
        assertEquals("42", stopped.coverOf)
        // Alive throughout: the song, its cover read.
        val kept = Widgets.reconciled(Shown(loaded(1, playing = true)), saved = null, { true }, now = 1_000, tint = false) { CoverRead.NoArt }
        assertEquals(loaded(1, playing = true), kept.state)
        assertEquals("42", kept.coverOf)
    }

    @Test
    fun `the service stopping shows the saved queue's song paused, keeping the cover it has and reading none`() = runTest {
        val look = WidgetSettings(cover = false)
        val before = Shown(loaded(1, playing = true), coverOf = "42", noArtAt = 900, tint = true, look = look)
        // The same song: paused, with its cover and in its look.
        assertEquals(before.copy(state = loaded(1, playing = false)), Widgets.afterStop(before, saved = loaded(1, playing = false), now = 1_000))
        // The saved queue not read in time: the song shown, paused.
        assertEquals(before.copy(state = loaded(1, playing = false)), Widgets.afterStop(before, saved = null, now = 1_000))
        // The queue was cleared: the empty state.
        assertEquals(Shown(WidgetState.Empty, tint = true, look = look), Widgets.afterStop(before, saved = WidgetState.Empty, now = 1_000))
        // Another song: KJB's default cover until the next draw reads its own.
        val other = Widgets.afterStop(before, saved = loaded(2, playing = false), now = 1_000)
        assertEquals(loaded(2, playing = false), other.state)
        assertNull(other.coverOf)
        assertEquals(look, other.look)
    }

    @Test
    fun `a widget drawn without a player shows the song the saved queue holds, paused, with its cover`() = runTest {
        // A process started for the widget (KJB was killed, the phone restarted): the saved queue's song, its cover read here.
        val reads = mutableListOf<String>()
        val saved = Widgets.reconciled(Shown(WidgetState.Empty), saved = loaded(2, playing = false), { false }, now = 1_000, tint = false) { reads += it; CoverRead.NoArt }
        assertEquals(loaded(2, playing = false), saved.state)
        assertEquals(listOf("43"), reads)
        assertEquals("43", saved.coverOf)
        // Nothing saved (never played, or the queue cleared): the empty state, nothing read.
        reads.clear()
        assertEquals(WidgetState.Empty, Widgets.reconciled(Shown(loaded(1, playing = true)), saved = WidgetState.Empty, { false }, now = 1_000, tint = false) { reads += it; null }.state)
        assertEquals(emptyList<String>(), reads)
    }

    @Test
    fun `without a live player the widgets show the song it last held, paused, and the empty state only when there is none`() {
        assertEquals(loaded(1, playing = true), onScreen(loaded(1, playing = true), playerAlive = true))
        assertEquals(loaded(1, playing = true), onScreen(loaded(1, playing = true), playerAlive = true, saved = loaded(2, playing = false)))
        // The service stopped (KJB swiped away while paused): its song stays, with Play to resume it.
        assertEquals(loaded(1, playing = false), onScreen(loaded(1, playing = true), playerAlive = false))
        // The song the saved queue holds, read for a widget drawn without a player, wins over what was shown.
        assertEquals(loaded(2, playing = false), onScreen(WidgetState.Empty, playerAlive = false, saved = loaded(2, playing = false)))
        assertEquals(loaded(2, playing = false), onScreen(loaded(1, playing = true), playerAlive = false, saved = loaded(2, playing = false)))
        // Nothing to resume: never played, or the queue was cleared.
        assertEquals(WidgetState.Empty, onScreen(loaded(1, playing = false), playerAlive = false, saved = WidgetState.Empty))
        assertEquals(WidgetState.Empty, onScreen(WidgetState.Empty, playerAlive = false))
        assertEquals(WidgetState.Empty, onScreen(WidgetState.Empty, playerAlive = true))
    }
}
