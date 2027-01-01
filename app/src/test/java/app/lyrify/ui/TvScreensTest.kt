package app.lyrify.ui

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.children
import androidx.media3.common.MediaItem
import androidx.mediarouter.R as MediaRouterR
import androidx.mediarouter.media.MediaRouter
import app.lyrify.audio.FakeSlot
import app.lyrify.books.BookMarks
import app.lyrify.cast.GoogleTv
import app.lyrify.cast.GoogleTvCallsTest
import app.lyrify.cast.HomeAddressTest
import app.lyrify.cast.PhoneSideTest
import app.lyrify.cast.PhoneTvs
import app.lyrify.cast.RoomTv
import app.lyrify.cast.Tv
import app.lyrify.cast.TvCasting
import app.lyrify.cast.TvEvents
import app.lyrify.cast.TvFixed
import app.lyrify.cast.TvGraph
import app.lyrify.cast.TvLeft
import app.lyrify.cast.TvLog
import app.lyrify.cast.TvState
import app.lyrify.cast.TvStuck
import app.lyrify.cast.TvTrouble
import app.lyrify.data.LedgerState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
import app.lyrify.huddle.HuddleFiles
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleState
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Projected
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SongState
import app.lyrify.player.SongStateStorage
import app.lyrify.player.SourceKind
import app.lyrify.player.Speed
import app.lyrify.player.Transport
import app.lyrify.player.playerUi
import app.lyrify.settings.DisplaySettings
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.PlayerUiSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import app.lyrify.settings.ThemeChoice
import java.io.File
import java.lang.reflect.Proxy
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.mediarouter.app.MediaRouteChooserDialog
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowSystemClock

/** Playing on a TV as the player and the top bars show it, over a TV of the test's own. Made-up names only. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class TvScreensTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private class FakeTv : Tv {
        override val state = MutableStateFlow<TvState>(TvState.Phone(near = true))
        override val waitsForYes = MutableStateFlow(false)

        override fun leave() = Unit
    }

    private val tv = FakeTv()

    /** The TV of the player's service that runs now. */
    private val service = MutableStateFlow<Tv?>(null)
    private val lantern = song("Music/Made up/Amber Lantern.mp3", title = "Amber Lantern", artist = "Kit Calloway")
    private val long = song("Music/Made up/Long.mp3", title = "The Longest Title in the Whole of This Made-up Library, Live", artist = "Kit Calloway")
    private val birch = song("Music/Made up/Birch Harbour.mp3", title = "Birch Harbour", artist = "Kit Calloway")
    private val loaded = MutableStateFlow(playing())
    private val kept = MutableStateFlow(Settings(playerUi = PlayerUiSettings(flipHintShown = true, recentQueueHintShown = true)))
    private val stored = MutableStateFlow(SongState())
    private val done = mutableListOf<String>()

    /** The state the sign's picture was last drawn for, and how strong. */
    private var drawn: Pair<TvState, Float>? = null
    private val says = mutableListOf<String>()

    /** Tells the last tap on the sign that nothing started. */
    private var failed: () -> Unit = {}

    /** [first], [second] and what comes [after] them in a queue, playing the one [at] there. */
    private fun playing(at: Int = 0, first: Song = lantern, kind: SourceKind = SourceKind.SONGS, second: Song = birch, after: List<Song> = emptyList()): PlayerUi? {
        val book = QueueBook().play((listOf(first, second) + after).map { it.ref }, at, QueueSource(kind, "songs", ""), now = 1).book
        return playerUi(book, Repeat.OFF, place = null, Transport(), Library.of(listOf(first, second), Settings()), now = 0)
    }

    private val uid = loaded.value!!.queue.items[0].uid
    private val birchUid = loaded.value!!.queue.items[1].uid

    @After
    fun out() {
        // Else the next class in this process has this one's.
        MediaRouter.resetGlobalRouter()
        HuddleGraph.camp(compose.activity).putView(CampView())
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState() } }
    }

    private fun show(on: Tv? = tv, content: @Composable () -> Unit) {
        service.value = on
        val extras = PlayerExtras(
            object : SongStateStorage {
                override suspend fun load() = stored.value

                override suspend fun save(state: SongState) = true
            },
            CoroutineScope(Dispatchers.Main.immediate),
        )
        compose.setContent {
            val toasts = remember { ToastState() }
            val app = rememberAndroidUiGraph(toasts)
            val graph = remember(app) {
                object : UiGraph by app {
                    override val tv = service
                    override val extras = extras

                    @Composable
                    override fun TvIcon(state: TvState, tint: Color) {
                        drawn = state to tint.alpha
                    }

                    override fun pickTv(onFailed: () -> Unit) {
                        done += "pick"
                        failed = onFailed
                    }

                    override fun playOn(): Boolean = true.also { done += "phone's picker" }

                    override val settings = object : SettingsStore {
                        override val settings = kept

                        override suspend fun update(change: (Settings) -> Settings): Boolean = true.also { kept.update(change) }
                    }
                    override val player = object : PlayerUiPort by app.player {
                        override val ui = loaded
                        override val liveCamp = MutableStateFlow<String?>(null)

                        override fun attach() = Unit

                        override fun detach() = Unit

                        // As the engine does with a stuck song: on to the next, paused still.
                        override fun next() = loaded.update { ui ->
                            ui?.run { playerUi(book.place(queue.index + 1, 0), repeat, place = null, Transport(), library, now = 0) }
                        }

                        override fun play() = loaded.update { it?.copy(playing = true) }

                        override suspend fun awaitNothingLoaded() = awaitCancellation()
                    }
                }
            }
            val lyrics = LyricsUi(LedgerState(), PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
            CompositionLocalProvider(
                LocalNavigator provides remember { Navigator(NavState.start(DockTab.LIBRARY)) }, LocalLyrics provides lyrics,
                LocalLedger provides rememberUpdatedState(lyrics.ledger), LocalToasts provides toasts, LocalUiGraph provides graph,
            ) { LyrifyTheme(content = content) }
            LaunchedEffect(toasts) { snapshotFlow { toasts.current }.collect { if (it != null) says += it.toast.text } }
        }
        compose.waitForIdle()
    }

    private fun state(state: TvState) {
        tv.state.value = state
        compose.waitForIdle()
    }

    private fun said(count: Int) = until({ "$count said, now $says" }) { says.size >= count }

    private fun until(what: () -> String, holds: () -> Boolean) {
        try {
            compose.waitUntil(10_000) { compose.waitForIdle(); holds() }
        } catch (_: ComposeTimeoutException) {
            assertTrue(what(), holds())
        }
    }

    /** Still [count] said, past the time a message waits for the player. */
    private fun noMore(count: Int) {
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals("$says", count, says.size)
    }

    private fun menu(): Unit = compose.onNodeWithContentDescription(sharedWords("player_more")).performClick().let { compose.waitForIdle() }

    private fun row(name: String): SemanticsNodeInteraction = compose.onNode(hasText(sharedWords(name)) and hasClickAction()).performScrollTo()

    @Test(timeout = TIMEOUT_MS)
    fun aPhoneThatPlaysOnNoTvHasNoTraceOfOne() = noTrace(null)

    @Test(timeout = TIMEOUT_MS)
    fun aPhoneThatCanPickNoTvNowHasNoTraceOfOne() = noTrace(FakeTv().also { it.state.value = TvState.Phone(near = false) })

    private fun noTrace(none: Tv?) {
        show(on = none) { PlayerView(Settings()) }
        compose.onAllNodesWithContentDescription(SIGN).assertCountEquals(0)
        menu()
        compose.onAllNodesWithText("TV", substring = true).assertCountEquals(0)
        row("player_menu_play_on").performClick()
        compose.waitForIdle()
        assertEquals(listOf("phone's picker"), done)
    }

    private var bar by mutableStateOf("player")

    private fun showBars() = show {
        when (bar) {
            "player" -> PlayerView(Settings())
            // With its menu over every tab, as the iPhone's.
            "root" -> LibraryPage(onAddMusic = {})
            else -> LyrifyTopBar(title = { Text("Amber Lantern") })
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun theSignIsInThePlayersBarAndInEachTopBarOnce() {
        showBars()
        for (at in listOf("player", "root", "inner")) {
            bar = at
            for ((state, sign) in listOf(TvState.Phone(near = true) to SIGN, TvState.Connecting("Living Room") to "Connecting to a TV", TvState.On("Living Room") to CONTROLS, TvState.Lost("Living Room") to CONTROLS, TvState.Phone(near = false) to null)) {
                state(state)
                val signs = listOf(SIGN, "Connecting to a TV", CONTROLS).flatMap { words -> compose.onAllNodesWithContentDescription(words).fetchSemanticsNodes().map { words } }
                assertEquals("$at, $state", listOfNotNull(sign), signs)
                if (sign != null) assertEquals("$at, $state", state to 1f, drawn)
            }
        }
    }

    @Test(timeout = TIMEOUT_MS)
    @Config(qualifiers = "w320dp-h640dp-xxhdpi")
    fun onANarrowPhoneTheSignIsWholeAndCoversNothing() {
        showBars()
        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot
        for (at in listOf("player", "root", "inner")) {
            bar = at
            state(TvState.Phone(near = true))
            if (at == "root") compose.onNodeWithContentDescription(sharedWords("menu_more")).assertIsDisplayed()
            val sign = compose.onNodeWithContentDescription(SIGN).assertIsDisplayed().fetchSemanticsNode()
            val bounds = sign.boundsInRoot
            with(compose.density) { assertTrue("$at: $bounds", bounds.width >= 44.dp.toPx() && bounds.height >= 44.dp.toPx() && bounds.left >= 0 && bounds.right <= screen.right) }
            val others = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().filter { it.id != sign.id && it.boundsInRoot.overlaps(bounds) }
            assertEquals("$at: under the sign", emptyList<String>(), others.map { it.config.toString() })
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun aTapOnTheSignOpensThePhonesListAndAStartThatFailsIsSaidThoughThePageIsGone() {
        var open by mutableStateOf(true)
        show {
            rememberOwnNow()
            if (open) PlayerView(Settings()) else LyrifyTopBar(title = { Text("Amber Lantern") })
        }
        compose.onNodeWithContentDescription(SIGN).performClick()
        assertEquals(listOf("pick"), done)
        open = false
        compose.waitForIdle()
        compose.runOnIdle { failed() }
        said(1)
        assertEquals(listOf("Google Cast TVs can't be shown right now. Check that Google Play services is up to date."), says)
        state(TvState.On("Living Room"))
        compose.onNodeWithContentDescription(CONTROLS).performClick()
        compose.waitForIdle()
        assertEquals(listOf("pick", "pick"), done)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aTapOnTheSignIsGooglesListOverThisActivityInKjbsThemeOnceTheLibraryIsThere() {
        val google = GoogleTvCallsTest.FakeCast()
        val kept = GoogleTv::class.java.getDeclaredField("made").apply { isAccessible = true }
        kept.set(null, GoogleTv(google, { 0 }) {})
        TvGraph.put(tv)
        // TEST CHANGED (4.7.1): the player listens, or Google's list would be one that nobody hears.
        val events = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(TvEvents::class.java)) { _, _, _ -> null } as TvEvents
        compose.runOnIdle { PhoneTvs.of(compose.activity).port.listen(events) }
        try {
            StartCopy.write(compose.activity, DisplaySettings(theme = ThemeChoice.DARK))
            compose.setContent {
                val toasts = remember { ToastState() }
                CompositionLocalProvider(
                    LocalNavigator provides remember { Navigator(NavState.start(DockTab.LIBRARY)) },
                    LocalUiGraph provides rememberAndroidUiGraph(toasts), LocalToasts provides toasts,
                ) {
                    LyrifyTheme { LyrifyTopBar(title = { Text("Amber Lantern") }) }
                }
            }
            compose.waitForIdle()
            assertEquals("before the tap", 0, google.starts)
            compose.onNodeWithContentDescription(SIGN).performClick()
            compose.waitForIdle()
            assertEquals("the library not there yet", 1 to 0, google.starts to google.chosen.size)
            google.started.complete(true)
            compose.waitForIdle()
            assertEquals(listOf(compose.activity to true), google.chosen)

            for ((state, picture) in listOf(
                TvState.Phone(near = true) to MediaRouterR.drawable.ic_mr_button_disconnected_dark,
                TvState.Connecting(null) to MediaRouterR.drawable.mr_button_connecting_dark,
                TvState.On(null) to MediaRouterR.drawable.ic_mr_button_connected_30_dark,
                TvState.Lost(null) to MediaRouterR.drawable.ic_mr_button_connected_30_dark,
            )) {
                state(state)
                assertEquals("$state", listOf(picture), pictures().map { shadowOf(it.drawable).createdFromResId })
                assertTrue("$state, in the bar's colour", pictures().all { it.imageTintList != null })
                val drawn = pictures().single()
                assertEquals("$state, as large as Google drew it", drawn.drawable.run { intrinsicWidth to intrinsicHeight }, drawn.width to drawn.height)
                val at = IntArray(2).also(drawn::getLocationInWindow)
                val button = compose.onNode(hasClickAction()).fetchSemanticsNode().boundsInWindow.center
                assertEquals("$state, in the middle of its button", button.x to button.y, at[0] + drawn.width / 2f to at[1] + drawn.height / 2f)
            }
            // TEST CHANGED (4.7.1): no Google Play services here, so the list is KJB's own, of DLNA TVs.
            kept.set(null, null)
            compose.runOnIdle { PhoneTvs.of(compose.activity).port.listen(events) }
            var failed = 0
            compose.runOnIdle { AndroidUiGraph(compose.activity, compose.activity.resources, ToastState()).pickTv { failed++ } }
            compose.waitForIdle()
            assertEquals("told that nothing started", 0, failed)
            val list = ShadowDialog.getLatestDialog()
            assertTrue("$list", list is MediaRouteChooserDialog && list.isShowing)
            compose.runOnIdle { list.dismiss() }
            assertEquals("asked of Google's side", 1 to 1, google.starts to google.chosen.size)
        } finally {
            TvGraph.put(null)
            Class.forName("app.lyrify.cast.PhoneTvs").getDeclaredField("made").apply { isAccessible = true }.set(null, null)
            kept.set(null, null)
        }
    }

    /** Android's own pictures on the page: the sign's. */
    private fun pictures(view: View = compose.activity.window.decorView): List<ImageView> =
        listOfNotNull(view as? ImageView) + (view as? ViewGroup)?.children.orEmpty().flatMap { pictures(it) }

    @Test(timeout = TIMEOUT_MS)
    fun theTopLineSaysWhereTheMusicIs() {
        show { PlayerView(Settings()) }
        val lines = listOf(
            TvState.Connecting("Living Room") to "Connecting to Living Room",
            TvState.On("Living Room") to "On Living Room",
            TvState.On(null) to "On your TV",
            TvState.Connecting("") to "Connecting to your TV",
            TvState.On("Living Room", TvStuck(uid, TvTrouble.NO_ANSWER)) to "Can't play this on Living Room",
            TvState.On("Living Room", TvStuck(uid, TvTrouble.PHONE_ONLY)) to "Plays on your phone only",
            TvState.On("Living Room", TvStuck(uid, TvTrouble.TV_STOPPED)) to "On Living Room",
            TvState.On("Living Room", TvStuck(uid, TvTrouble.NO_END)) to "On Living Room",
            TvState.Lost("Living Room") to "Reconnecting to Living Room",
        )
        for ((state, line) in lines) {
            state(state)
            compose.onNodeWithText(line).assertExists()
        }
        state(TvState.Phone(near = true))
        compose.onAllNodesWithText("Living Room", substring = true).assertCountEquals(0)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSongThatDoesNotPlayThereIsNamedOnceStaysReadableAndNextGoesOn() {
        show {
            rememberOwnNow()
            PlayerView(Settings())
        }
        state(TvState.On("Living Room", TvStuck(uid, TvTrouble.CANT_PLAY)))
        said(1)
        assertEquals(listOf("The TV can't play “Amber Lantern”."), says)
        compose.onNodeWithText("Can't play this on Living Room").assertExists()
        // The TV's name comes later than the state: the message stays, none takes its place.
        state(TvState.On("Kitchen", TvStuck(uid, TvTrouble.CANT_PLAY)))
        noMore(1)
        compose.onNodeWithText("Can't play this on Kitchen").assertExists()
        compose.onNode(hasText(sharedWords("player_next")) and hasClickAction()).performClick()
        until({ "the next song plays: ${loaded.value}" }) { loaded.value!!.let { it.item.uid == birchUid && it.playing } }
        // Named anew once the message has gone: the same trouble, said once.
        state(TvState.On("Living Room", TvStuck(uid, TvTrouble.CANT_PLAY)))
        noMore(1)
        // Play tried it again, and it stands there still.
        state(TvState.On("Kitchen", TvStuck(uid, TvTrouble.CANT_PLAY, tries = 2)))
        said(2)
        assertEquals(List(2) { "The TV can't play “Amber Lantern”." }, says)
    }

    @Test(timeout = TIMEOUT_MS)
    fun nextOntoAPodcastAsksForNoPlayWhichWouldSayItTwice() {
        loaded.value = playing(second = song("Music/Made up/Birch Harbour.mp3", isPodcast = true))
        showMessages()
        state(TvState.On("Living Room", TvStuck(uid, TvTrouble.CANT_PLAY)))
        said(1)
        compose.onNode(hasText(sharedWords("player_next")) and hasClickAction()).performClick()
        until({ "the podcast: ${loaded.value}" }) { loaded.value!!.item.uid == birchUid }
        assertFalse("Play was asked for", loaded.value!!.playing)
    }

    @Test(timeout = TIMEOUT_MS)
    fun nextOntoABooksPartOrAHiddenPodcastAsksForNoPlayEither() {
        showMessages()
        val part = song("Audiobooks/Rook/Part 2.mp3")
        val podcast = song("Music/Made up/Birch Harbour.mp3", isPodcast = true)
        val mix = song("Audiobooks/Rook/Tide Bell.mp3").copy(isAudiobook = true)
        val gone = song("Music/Made up/Rook Point.mp3")
        val went = listOf(
            part to Library.of(listOf(lantern, part), Settings()),
            // Its place alone says what it is.
            part to Library.of(listOf(lantern), Settings()),
            podcast to Library.of(listOf(lantern, podcast), Settings(library = LibrarySettings(hiddenSongs = listOf(podcast.ref)))),
            // Marked Not a book, it is a song.
            mix to Library.of(listOf(lantern, mix), Settings(), BookMarks(notSongs = setOf(mix.path))),
            // One the library doesn't know is asked for: the phone looks for its file then, and says once that there is none.
            gone to Library.of(listOf(lantern), Settings()),
        ).mapIndexed { at, (next, library) ->
            loaded.value = playing(second = next, after = listOf(long))!!.copy(library = library)
            state(TvState.On("Living Room", TvStuck(uid, TvTrouble.CANT_PLAY, tries = at + 1)))
            said(at + 1)
            compose.onNode(hasText(sharedWords("player_next")) and hasClickAction()).performClick()
            until({ "gone on: ${loaded.value}" }) { loaded.value!!.item.uid != uid }
            loaded.value!!.let { it.item.song.path to it.playing }
        }
        assertEquals("where Next went, Play asked for", listOf(part.path to false, part.path to false, podcast.path to false, mix.path to true, gone.path to true), went)
        noMore(5)
        state(TvState.On("Living Room", TvStuck(loaded.value!!.item.uid, TvTrouble.NO_FILE)))
        said(6)
        noMore(6)
        assertEquals("“Rook Point.mp3” isn't on your phone, so the TV can't play it.", says.last())
    }

    @Test(timeout = TIMEOUT_MS)
    fun withNothingAfterItAStuckSongOffersNoNext() {
        val book = QueueBook().play(listOf(lantern.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book
        loaded.value = playerUi(book, Repeat.OFF, place = null, Transport(), Library.of(listOf(lantern), Settings()), now = 0)
        show {
            rememberOwnNow()
            PlayerView(Settings())
        }
        state(TvState.On("Living Room", TvStuck(loaded.value!!.item.uid, TvTrouble.PHONE_ONLY)))
        said(1)
        compose.onNodeWithText(says.single()).assertExists()
        compose.onAllNodesWithText(sharedWords("player_next")).assertCountEquals(0)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSentenceSaidIsNotSaidAgainOnANewScreenNorAfterABreakInTheConnection() {
        // A key of its own keeps nothing saved, as KJB swiped away and opened again.
        var opened by mutableIntStateOf(0)
        show {
            key(opened) {
                rememberOwnNow()
                PlayerView(Settings())
            }
        }
        state(TvState.On("Living Room", TvStuck(uid, TvTrouble.CANT_PLAY)))
        said(1)
        compose.onNode(hasText(sharedWords("player_next")) and hasClickAction()).performClick()
        until({ "the next song: ${loaded.value}" }) { loaded.value!!.item.uid == birchUid }
        opened++
        noMore(1)
        state(TvState.Lost("Living Room"))
        state(TvState.On("Living Room", TvStuck(uid, TvTrouble.CANT_PLAY)))
        noMore(1)
        state(TvState.On("Living Room", TvStuck(birchUid, TvTrouble.CANT_PLAY)))
        said(2)
        assertEquals(listOf("The TV can't play “Amber Lantern”.", "The TV can't play “Birch Harbour”."), says)
    }

    /** A message alone, on a phone [width] wide whose words are [font] times as large. */
    private var width by mutableIntStateOf(360)
    private var font by mutableStateOf(1f)

    private fun showMessages() = show {
        rememberOwnNow()
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
            Box(Modifier.width(width.dp).fillMaxHeight()) {
                LyrifyTopBar(title = {})
                ToastSlot(Modifier.align(Alignment.BottomStart).padding(horizontal = ScreenPadding))
            }
        }
    }

    @Test(timeout = 2 * TIMEOUT_MS)
    fun eachSentenceIsDrawnWholeOnANarrowPhoneAndInLargeWords() {
        loaded.value = playing(first = long)
        val cut = "The Longest Title in the Whole…"
        showMessages()
        for (wide in listOf(320, 360)) for (scale in listOf(1f, 1.3f, 2f)) {
            width = wide
            font = scale
            compose.waitForIdle()
            val at = "$wide dp, $scale"
            says.clear()
            compose.onNodeWithContentDescription(SIGN).performClick()
            compose.runOnIdle { failed() }
            whole("$at, not started")
            dismiss()
            HuddleGraph.camp(compose.activity).putView(CampView(CampPhase.HOSTING, "camp-1", null, "Kit"))
            compose.waitForIdle()
            says.clear()
            compose.onNodeWithContentDescription("A Camp can't play on a TV.").performClick()
            whole("$at, in a Camp")
            dismiss()
            HuddleGraph.camp(compose.activity).putView(CampView())
            state(TvState.Connecting(null))
            says.clear()
            state(TvState.Phone(near = true, left = TvLeft.CAMP))
            whole("$at, a Camp meanwhile")
            assertEquals(at, "Camps play on phones only.", says.single())
            val sentences = TvTrouble.entries.map { TvState.On(null, TvStuck(uid, it)) } + TvLeft.entries.flatMap { listOf(TvState.On(null), TvState.Phone(near = true, left = it)) }
            for (state in sentences) {
                says.clear()
                state(state)
                if (state.onPhone || (state as TvState.On).stuck != null) whole("$at, $state", when { state.onPhone -> null; (state as TvState.On).stuck?.why == TvTrouble.NO_END -> ""; else -> cut })
            }
            state(TvState.Phone(near = true))
        }
    }

    /** The sentence said last is on the screen, none of it cut, with [title] in it and Next to tap; three lines at most in words of the usual size. */
    private fun whole(at: String, title: String? = null) {
        said(1)
        val words = says.single()
        if (title != null) {
            assertTrue("$at: $words", title in words)
            compose.onNodeWithText(sharedWords("player_next")).assertIsDisplayed()
        }
        val laid = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(words, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(laid)
        // Not hasVisualOverflow: asked this way, it is true of any line shorter than the room it has.
        assertFalse("$at: \"$words\" is cut", laid.single().didOverflowHeight || (0 until laid.single().lineCount).any(laid.single()::isLineEllipsized))
        if (font == 1f) assertTrue("$at: \"$words\" on ${laid.single().lineCount} lines", laid.single().lineCount <= 3)
    }

    private fun dismiss() {
        compose.onNodeWithText(says.last()).performSemanticsAction(SemanticsActions.Dismiss)
        compose.waitForIdle()
    }

    @Test(timeout = TIMEOUT_MS)
    fun inABookAStuckPartOffersNoNext() {
        loaded.value = playing(kind = SourceKind.BOOK)
        showMessages()
        state(TvState.On("Living Room", TvStuck(uid, TvTrouble.PHONE_ONLY)))
        said(1)
        compose.onNodeWithText(says.single()).assertExists()
        compose.onAllNodesWithText(sharedWords("player_next")).assertCountEquals(0)
    }

    @Test(timeout = TIMEOUT_MS)
    fun nextGoesByTheSongThatIsStuckThoughThePlayerTellsOfItLater() {
        showMessages()
        state(TvState.On("Living Room", TvStuck(birchUid, TvTrouble.CANT_PLAY)))
        loaded.value = playing(at = 1)
        said(1)
        assertEquals(listOf("The TV can't play “Birch Harbour”."), says)
        compose.onAllNodesWithText(sharedWords("player_next")).assertCountEquals(0)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aCampSaysTheMusicLeftTheTvOnlyWhenItWasThere() {
        showMessages()
        state(TvState.On("Living Room"))
        state(TvState.Phone(near = true, left = TvLeft.CAMP))
        said(1)
        state(TvState.Connecting("Living Room"))
        state(TvState.Phone(near = true, left = TvLeft.CAMP))
        said(2)
        assertEquals(listOf("Camps play on phones only, so the music left the TV.", "Camps play on phones only."), says)
    }

    /** KJB's screen is there; false: swiped away, or the phone is turned. */
    private var inView by mutableStateOf(true)

    private fun showSign() = show {
        if (inView) rememberOwnNow()
        Column {
            LyrifyTopBar(title = { Text("Amber Lantern") })
            Box(Modifier.height(400.dp), contentAlignment = Alignment.BottomStart) { ToastSlot() }
        }
    }

    private fun away(meanwhile: () -> Unit) {
        inView = false
        compose.waitForIdle()
        meanwhile()
        inView = true
        compose.waitForIdle()
    }

    @Test(timeout = TIMEOUT_MS)
    fun aCampThatTookTheMusicWhileKjbWasAwaySaysItLeftTheTv() {
        showSign()
        state(TvState.On("Living Room"))
        away { state(TvState.Phone(near = true, left = TvLeft.CAMP)) }
        said(1)
        assertEquals(listOf("Camps play on phones only, so the music left the TV."), says)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aNewServiceSaysTheSameTroubleAgain() {
        val stuck = TvState.On("Living Room", TvStuck(uid, TvTrouble.CANT_PLAY))
        showSign()
        state(stuck)
        said(1)
        dismiss()
        away { }
        noMore(1)
        away { service.value = FakeTv().also { it.state.value = stuck } }
        said(2)
        assertEquals(List(2) { "The TV can't play “Amber Lantern”." }, says)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSentenceCutShortIsSaidOnTheNextScreen() {
        showSign()
        state(TvState.Phone(near = true, left = TvLeft.LOST))
        said(1)
        // The screen goes with the message still on it.
        away { }
        said(2)
        assertEquals(List(2) { "The connection to the TV was lost. The music is paused on your phone." }, says)
    }

    @Test(timeout = TIMEOUT_MS)
    fun whatIsKeptOfWhatWasSaidHoldsNoTv() {
        // In a list or a lambda of KJB's too.
        fun holdsTv(kept: Any?): Boolean = when {
            kept is Tv -> true
            kept is Iterable<*> -> kept.any { holdsTv(it) }
            kept == null || !kept.javaClass.name.startsWith("app.lyrify.") -> false
            else -> kept.javaClass.declaredFields.any { !java.lang.reflect.Modifier.isStatic(it.modifiers) && holdsTv(it.apply { isAccessible = true }.get(kept)) }
        }
        showSign()
        state(TvState.On("Living Room", TvStuck(uid, TvTrouble.CANT_PLAY)))
        said(1)
        // The screen goes first, then the service.
        inView = false
        compose.waitForIdle()
        service.value = null
        compose.waitForIdle()
        val held = Class.forName("app.lyrify.ui.TvScreensKt").getDeclaredField("said").apply { isAccessible = true }.get(null)!!
        assertFalse("a TV is held", holdsTv(held))
    }

    @Test(timeout = TIMEOUT_MS)
    fun aStartThatFailedLongAgoIsNotSaid() {
        showSign()
        compose.onNodeWithContentDescription(SIGN).performClick()
        away {
            compose.runOnIdle { failed() }
            ShadowSystemClock.advanceBy(Duration.ofMinutes(2))
        }
        noMore(0)
        away { compose.runOnIdle { failed() } }
        said(1)
        assertEquals(listOf("Google Cast TVs can't be shown right now. Check that Google Play services is up to date."), says)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSwitchThatIsOffIsDimmedOnceWithItsRow() {
        show {
            Column {
                SwitchRow(SettingItem.GAPLESS, null, checked = true) {}
                SwitchRow(SettingItem.ALBUMS_GAPLESS, null, checked = true, off = "Off while on the TV") {}
            }
        }
        // How far the switch stands out from its row, on the line through its middle.
        val (works, off) = listOf(SettingItem.GAPLESS, SettingItem.ALBUMS_GAPLESS).map { item ->
            val row = compose.onNodeWithText(sharedWords(item.title)).captureToImage().toPixelMap()
            val line = (row.width - with(compose.density) { 72.dp.roundToPx() } until row.width).map { row[it, row.height / 2] }.map { it.red + it.green + it.blue }
            line.max() - line.min()
        }
        assertEquals("$off of $works", 0.38f, off / works, 0.04f)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theEqualizerGoesWhenTheMusicMovesToATv() {
        lateinit var nav: Navigator
        show {
            nav = LocalNavigator.current
            if (FullScreen.Equalizer in nav.state.views) EqualizerView()
        }
        // From the player, then the player again, as its notification asks for it, and the lyrics: both stay, once.
        val asked = listOf(FullScreen.Player, FullScreen.Equalizer, FullScreen.Player, FullScreen.FullLyrics)
        for (view in asked) {
            compose.runOnIdle { nav.show(view) }
            compose.waitForIdle()
        }
        assertEquals(asked, nav.state.views)
        state(TvState.On("Living Room"))
        assertEquals(listOf<FullScreen>(FullScreen.Player, FullScreen.FullLyrics), nav.state.views)
    }

    /** Set-up comes before the player's service, so no [UiGraph.tv] is there yet. */
    @Test(timeout = TIMEOUT_MS)
    fun welcomeSaysWhatATvGetsOnlyOnAPhoneThatCanPlayOnOne() {
        val privacy = sharedWords("setup_privacy_tv")
        var can by mutableStateOf(false)
        show(on = null) {
            val app = LocalUiGraph.current
            val graph = remember(app, can) { object : UiGraph by app { override val features = app.features.copy(casting = can) } }
            CompositionLocalProvider(LocalUiGraph provides graph) {
                OnboardingScreen(Access(notifications = false, allFiles = true), setupDone = false, grants = true, appName = "KJB", {}, {}, {}, onLeave = {}, {})
            }
        }
        compose.onAllNodesWithText(privacy, substring = true).assertCountEquals(0)
        can = true
        compose.waitForIdle()
        compose.onNodeWithText(privacy, substring = true).assertExists()
    }

    @Test(timeout = TIMEOUT_MS)
    fun aTvThatMayBeAskingForAYesIsSaidTillItHasIt() {
        var toasts: ToastState? = null
        show {
            rememberOwnNow()
            toasts = LocalToasts.current
        }
        state(TvState.On("Living Room"))
        assertEquals(emptyList<String>(), says)
        tv.waitsForYes.value = true
        said(1)
        assertEquals(listOf("Look at the TV: if it asks, say yes."), says)
        tv.waitsForYes.value = false
        until({ "the message gone" }) { toasts?.current == null }
    }

    /** From a DLNA TV that waits for a yes to the screen, by the app's own parts. */
    @Test(timeout = TIMEOUT_MS)
    @Config(shadows = [HomeAddressTest.Networks::class, PhoneSideTest.Tied::class])
    fun aDlnaTvThatAsksBeforeItPlaysIsSaidTillItsYes() = withDlnaTv { room, _, toasts, hears ->
        room.holds = setOf("SetAVTransportURI")
        compose.runOnIdle { PhoneTvs.of(compose.activity).port.connect(room.device) }
        hears("the question") { says.isNotEmpty() }
        assertEquals(listOf("Look at the TV: if it asks, say yes."), says)
        room.holds = emptySet()
        hears("the music, and the message gone") { room.aloud && toasts()?.current == null }
        assertEquals("said once", 1, says.size)
    }

    /** From the TV's own number to the screen: the keys, as the player hands them on. */
    @Test(timeout = TIMEOUT_MS)
    @Config(shadows = [HomeAddressTest.Networks::class, PhoneSideTest.Tied::class])
    fun aDlnaTvWhoseVolumeStandsStillIsSaidOnceAPickAndOneThatIsSlowToFollowNever() = withDlnaTv { room, casting, _, hears ->
        fun fixed() = (casting.state.value as? TvState.On)?.fixed
        fun pick() {
            compose.runOnIdle { PhoneTvs.of(compose.activity).port.connect(room.device) }
            hears("the TV and its volume") { casting.state.value is TvState.On && casting.volume.value == room.volume / 60f }
        }
        fun key(volume: Int, tenths: Int) {
            val before = room.asked.count { it == "SetVolume" }
            var passed = 0
            compose.runOnIdle { casting.setVolume(volume / 60f) }
            hears("the key for $volume") { room.asked.count { it == "SetVolume" } > before && ++passed > tenths }
        }
        fun stands(asked: Int) {
            room.ignores = setOf("SetVolume")
            repeat(2) { key(asked, tenths = 10) }
            hears("taken as fixed") { casting.volume.value == null }
        }
        pick()
        room.volumeMs = 2_000
        for (volume in 31..32) key(volume, tenths = 6)
        hears("the slow TV") { room.volume == 32 && casting.volume.value == 32 / 60f }
        // A key's number stands on the phone before the TV tells it; its remote's only after.
        room.volume = 33
        hears("its remote") { casting.volume.value == 33 / 60f }
        noMore(0)
        assertEquals("it follows", null, fixed())

        room.volumeMs = 0
        stands(asked = 50)
        said(1)
        assertEquals(listOf("This TV's volume only moves with its own remote."), says)
        assertEquals(TvFixed.FOUND, fixed())
        room.volume = 50
        hears("it follows after all") { casting.volume.value == 50 / 60f }
        assertEquals("much later", null, fixed())
        stands(asked = 40)
        noMore(1)

        compose.runOnIdle { casting.leave() }
        room.ignores = emptySet()
        pick()
        noMore(1)
        assertEquals("the next pick", null, fixed())
        stands(asked = 20)
        said(2)
        assertEquals("the same words", 1, says.toSet().size)
    }

    /** Its card alone says it, as it says itself that it has none. */
    @Test(timeout = TIMEOUT_MS)
    @Config(shadows = [HomeAddressTest.Networks::class, PhoneSideTest.Tied::class])
    fun aDlnaTvWithoutAVolumeBringsNoMessage() = withDlnaTv(volumes = false) { room, casting, _, hears ->
        compose.runOnIdle { PhoneTvs.of(compose.activity).port.connect(room.device) }
        hears("the music") { casting.state.value is TvState.On && room.aloud }
        noMore(0)
        assertEquals(TvState.On(room.device.name, fixed = TvFixed.SAID), casting.state.value)
    }

    /** What the state says of the volume, a Cast TV's fixed one among it. */
    @Test(timeout = TIMEOUT_MS)
    fun aFixedVolumeIsAMessageOnlyWhereAKeyShowedItAndOnceAPick() {
        show { rememberOwnNow() }
        state(TvState.On("Hall", fixed = TvFixed.SAID))
        noMore(0)
        for (pick in 1..2) {
            state(TvState.Phone(near = true))
            state(TvState.Connecting("Den"))
            state(TvState.On("Den"))
            noMore(pick - 1)
            state(TvState.On("Den", fixed = TvFixed.FOUND))
            said(pick)
            for (since in listOf(TvState.Lost("Den"), TvState.On("Den"), TvState.Lost("Den"))) {
                state(since)
                state(TvState.On("Den", fixed = TvFixed.FOUND))
            }
            noMore(pick)
        }
        assertEquals(setOf("This TV's volume only moves with its own remote."), says.toSet())
    }

    /** A song that plays, and a DLNA TV to [use] it on, by the app's own parts from its address to the messages. */
    private fun withDlnaTv(volumes: Boolean = true, use: (room: RoomTv, casting: TvCasting, toasts: () -> ToastState?, hears: (String, () -> Boolean) -> Unit) -> Unit) {
        val app = compose.activity.application
        Shadow.extract<HomeAddressTest.Networks>(app.getSystemService(ConnectivityManager::class.java)).join(1, listOf(NetworkCapabilities.TRANSPORT_WIFI), "127.0.0.2")
        val file = File(app.cacheDir, "Amber Lantern.mp3").apply { writeText("made up") }
        val queue = listOf(Projected(uid, lantern.copy(ref = SongRef(file.path))))
        val made = Class.forName("app.lyrify.cast.PhoneTvs").getDeclaredField("made").apply { isAccessible = true }
        made.set(null, null)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        lateinit var casting: TvCasting
        casting = TvCasting(
            checkNotNull(TvGraph.parts(app)), FakeSlot(0, SystemClock::elapsedRealtime, { 200_000 }), { MediaItem.Builder().setMediaId("${it.uid}").build() }, { false },
            {}, { if (casting.engine.loaded.isEmpty()) casting.engine.load(queue, 0, 0) },
            MutableStateFlow(false), flowOf(0), {}, scope, SystemClock::elapsedRealtime, TvLog.of(app),
        )
        val room = RoomTv(SystemClock::elapsedRealtime, volumes = volumes)
        fun hears(what: String, holds: () -> Boolean) = until({ "$what: ${casting.state.value}, asked ${room.asked}, said $says" }) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            holds()
        }
        try {
            var toasts: ToastState? = null
            show(on = casting) {
                rememberOwnNow()
                toasts = LocalToasts.current
            }
            compose.runOnIdle {
                casting.engine.load(queue, 0, 0)
                casting.engine.setPlayWhenReady(true)
            }
            use(room, casting, { toasts }, ::hears)
        } finally {
            casting.stop()
            scope.cancel()
            room.close()
            made.set(null, null)
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun eachTroubleAndEachWayBackHasItsSentence() {
        show { rememberOwnNow() }
        val sentences = listOf(
            TvState.On(null, TvStuck(uid, TvTrouble.CANT_REACH)) to "“Amber Lantern” didn't reach the TV. A VPN or guest Wi-Fi may be in the way.",
            TvState.On(null, TvStuck(uid, TvTrouble.NO_ANSWER)) to "The TV isn't answering, so “Amber Lantern” is paused.",
            TvState.On(null, TvStuck(uid, TvTrouble.NO_FILE)) to "“Amber Lantern” isn't on your phone, so the TV can't play it.",
            TvState.On(null, TvStuck(uid, TvTrouble.PHONE_ONLY)) to "“Amber Lantern” plays on your phone only, like all podcasts and audiobooks.",
            TvState.On(null, TvStuck(birchUid, TvTrouble.CANT_PLAY)) to "The TV can't play “Birch Harbour”.",
            TvState.On(null, TvStuck(uid, TvTrouble.TV_STOPPED)) to "The TV stopped “Amber Lantern”. Press Play to try again.",
            TvState.On(null, TvStuck(uid, TvTrouble.NO_END)) to "This TV doesn't say when a song ends. Press Next for the next one.",
            TvState.Phone(near = true, left = TvLeft.NOT_CONNECTED) to "KJB couldn't connect to the TV.",
            TvState.Phone(near = true, left = TvLeft.LOST) to "The connection to the TV was lost. The music is paused on your phone.",
            TvState.Phone(near = true, left = TvLeft.TAKEN) to "The TV stopped your music or started something else. The music is paused on your phone.",
            TvState.Phone(near = true, left = TvLeft.CAMP) to "Camps play on phones only.",
            TvState.Phone(near = false, left = TvLeft.NO_HOME_NETWORK) to "The TV can't reach your phone. Both need to be on the same Wi-Fi.",
        )
        sentences.forEachIndexed { at, (state, _) ->
            state(state)
            said(at + 1)
        }
        assertEquals(sentences.map { it.second }, says)
    }

    @Test(timeout = TIMEOUT_MS)
    fun speedTheEqualizerAndPlayOnAreOffOnATvAndBackAfterItAndTheSleepTimerStays() {
        show { PlayerView(Settings()) }
        menu()
        for (on in listOf(false, true, false)) {
            state(if (on) TvState.On("Living Room") else TvState.Phone(near = true))
            for (name in listOf("player_menu_speed", "player_menu_equalizer", "player_menu_play_on")) if (on) row(name).assertIsNotEnabled() else row(name).assertIsEnabled()
            compose.onAllNodesWithText("Off while on the TV").assertCountEquals(if (on) 3 else 0)
            row("sleep_title").assertIsEnabled()
            row("player_menu_ab").assertIsEnabled()
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun theSpeedsChipAndItsSheetGoOnATv() {
        stored.value = SongState(speeds = mapOf(lantern.path to Speed(1.5f)))
        show { PlayerView(Settings()) }
        val chip = hasText(sharedWords("speed_value", "1.5")) and hasClickAction()
        until({ "the chip" }) { compose.onAllNodes(chip).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(chip).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("speed_title")).assertExists()
        state(TvState.On("Living Room"))
        until({ "the sheet and the chip gone" }) {
            compose.onAllNodesWithText(sharedWords("speed_title")).fetchSemanticsNodes().isEmpty() && compose.onAllNodes(chip).fetchSemanticsNodes().isEmpty()
        }
        state(TvState.Phone(near = true))
        compose.onNode(chip).assertExists()
    }

    @Test(timeout = TIMEOUT_MS)
    fun inACampTheSignIsOffAndSaysWhy() {
        val camp = HuddleGraph.camp(compose.activity)
        show { PlayerView(Settings()) }
        for (phase in listOf(CampPhase.HOSTING, CampPhase.STEPPED_OUT)) {
            camp.putView(CampView(phase, "camp-1", null, "Kit"))
            compose.waitForIdle()
            compose.onAllNodesWithContentDescription(SIGN).assertCountEquals(0)
            assertEquals(0.38f, drawn?.second ?: 1f, 0.01f)
            says.clear()
            compose.onNodeWithContentDescription("A Camp can't play on a TV.").performClick()
            said(1)
            assertEquals("$phase", listOf("A Camp can't play on a TV."), says)
        }
        camp.putView(CampView(CampPhase.ENDED, "camp-1", null, "Kit"))
        compose.waitForIdle()
        compose.onNodeWithContentDescription(SIGN).assertExists()
    }

    private companion object {
        const val SIGN = "Play on a TV"
        const val CONTROLS = "On a TV. Opens its controls."
        const val TIMEOUT_MS = 60_000L
    }
}
