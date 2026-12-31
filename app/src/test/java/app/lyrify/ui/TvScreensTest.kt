package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import app.lyrify.cast.Tv
import app.lyrify.cast.TvLeft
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
import app.lyrify.library.song
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SongState
import app.lyrify.player.SongStateStorage
import app.lyrify.player.SourceKind
import app.lyrify.player.Speed
import app.lyrify.player.Transport
import app.lyrify.player.playerUi
import app.lyrify.settings.DockTab
import app.lyrify.settings.PlayerUiSettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Playing on a TV as the player and the top bars show it, over a TV of the test's own. Made-up names only. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class TvScreensTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private class FakeTv : Tv {
        override val state = MutableStateFlow<TvState>(TvState.Phone(near = true))

        override fun leave() = Unit
    }

    private val tv = FakeTv()
    private val lantern = song("Music/Made up/Amber Lantern.mp3", title = "Amber Lantern", artist = "Kit Calloway")
    private val birch = song("Music/Made up/Birch Harbour.mp3", title = "Birch Harbour", artist = "Kit Calloway")
    private val loaded = MutableStateFlow(playing())
    private val kept = MutableStateFlow(Settings(playerUi = PlayerUiSettings(flipHintShown = true, recentQueueHintShown = true)))
    private val stored = MutableStateFlow(SongState())
    private val done = mutableListOf<String>()

    /** The state the sign's picture was last drawn for, and how strong. */
    private var drawn: Pair<TvState, Float>? = null
    private val says = mutableListOf<String>()

    /** [lantern] in a queue of two. */
    private fun playing(): PlayerUi? {
        val book = QueueBook().play(listOf(lantern.ref, birch.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book
        return playerUi(book, Repeat.OFF, place = null, Transport(), Library.of(listOf(lantern, birch), Settings()), now = 0)
    }

    private val uid: Long get() = loaded.value!!.item.uid

    @After
    fun out() {
        HuddleGraph.camp(compose.activity).putView(CampView())
        runBlocking { HuddleFiles.of(compose.activity).change { HuddleState() } }
    }

    private fun show(on: Tv? = tv, set: (@Composable () -> Unit) -> Unit = compose::setContent, content: @Composable () -> Unit) {
        val extras = PlayerExtras(
            object : SongStateStorage {
                override suspend fun load() = stored.value

                override suspend fun save(state: SongState) = true
            },
            CoroutineScope(Dispatchers.Main.immediate),
        )
        set {
            val toasts = remember { ToastState() }
            val app = rememberAndroidUiGraph(toasts)
            val graph = remember(app) {
                object : UiGraph by app {
                    override val tv = MutableStateFlow(on)
                    override val extras = extras

                    @Composable
                    override fun TvIcon(state: TvState, tint: Color) {
                        drawn = state to tint.alpha
                    }

                    override fun pickTv(onFailed: () -> Unit) {
                        done += "pick"
                        onFailed()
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

                        override fun next() {
                            done += "next"
                        }

                        override suspend fun awaitNothingLoaded() = awaitCancellation()
                    }
                }
            }
            val lyrics = LyricsUi(LedgerState(), PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
            CompositionLocalProvider(
                LocalNavigator provides remember { Navigator(NavState.start(DockTab.LIBRARY)) }, LocalLyrics provides lyrics,
                LocalLedger provides rememberUpdatedState(lyrics.ledger), LocalToasts provides toasts, LocalUiGraph provides graph,
            ) { LyrifyTheme(content = content) }
            LaunchedEffect(toasts) { snapshotFlow { toasts.current?.toast?.text }.collect { if (it != null) says += it } }
        }
        compose.waitForIdle()
    }

    private fun state(state: TvState) {
        tv.state.value = state
        compose.waitForIdle()
    }

    private fun said(count: Int) = compose.waitUntil("$count said, now $says", 10_000) {
        compose.waitForIdle()
        says.size >= count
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
        row("player_menu_play_on").performClick()
        compose.waitForIdle()
        assertEquals(listOf("phone's picker"), done)
        compose.onAllNodesWithText("TV", substring = true).assertCountEquals(0)
    }

    /** How many signs there are: for a TV to pick, or for the one the music is on. */
    private fun signs(on: Boolean = false): Int = compose.onAllNodesWithContentDescription(if (on) "On a TV. Opens its controls." else SIGN).fetchSemanticsNodes().size

    private var bar by mutableStateOf("player")

    private fun showBars() = show {
        when (bar) {
            "player" -> PlayerView(Settings())
            "root" -> MainTopBar(DockTab.LIBRARY, under = false, backdrop = null)
            else -> LyrifyTopBar(title = { Text("Amber Lantern") })
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun theSignIsInThePlayersBarAndInEachTopBarOnce() {
        showBars()
        for (at in listOf("player", "root", "inner")) {
            bar = at
            for ((state, some, on) in listOf(Triple(TvState.Phone(near = true), 1, 0), Triple(TvState.Connecting("Living Room"), 1, 0), Triple(TvState.On("Living Room"), 0, 1), Triple(TvState.Lost("Living Room"), 0, 1), Triple(TvState.Phone(near = false), 0, 0))) {
                state(state)
                assertEquals("$at, $state", listOf(some, on), listOf(signs(), signs(on = true)))
                if (some + on > 0) assertEquals("$at, $state", state to 1f, drawn)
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
            val sign = compose.onNodeWithContentDescription(SIGN).assertIsDisplayed().fetchSemanticsNode()
            val bounds = sign.boundsInRoot
            with(compose.density) { assertTrue("$at: $bounds", bounds.width >= 44.dp.toPx() && bounds.height >= 44.dp.toPx() && bounds.left >= 0 && bounds.right <= screen.right) }
            val others = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().filter { it.id != sign.id && it.boundsInRoot.overlaps(bounds) }
            assertEquals("$at: under the sign", emptyList<String>(), others.map { it.config.toString() })
        }
    }

    @Test(timeout = TIMEOUT_MS)
    fun aTapOnTheSignOpensThePhonesListAndAStartThatFailsIsSaid() {
        show { PlayerView(Settings()) }
        compose.onNodeWithContentDescription(SIGN).performClick()
        said(1)
        assertEquals(listOf("pick"), done)
        assertEquals(listOf("KJB couldn't start casting. Check that Google Play services is up to date."), says)
        state(TvState.On("Living Room"))
        compose.onNodeWithContentDescription("On a TV. Opens its controls.").performClick()
        compose.waitForIdle()
        assertEquals(listOf("pick", "pick"), done)
    }

    @Test(timeout = TIMEOUT_MS)
    fun theTopLineSaysWhereTheMusicIs() {
        show { PlayerView(Settings()) }
        val lines = listOf(
            TvState.Connecting("Living Room") to "Connecting to Living Room",
            TvState.On("Living Room") to "On Living Room",
            TvState.On(null) to "On the TV",
            TvState.On("Living Room", TvStuck(uid, TvTrouble.NO_ANSWER)) to "Can't play this on Living Room",
            TvState.On("Living Room", TvStuck(uid, TvTrouble.PHONE_ONLY)) to "Plays on your phone only",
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
        compose.onNode(hasText(sharedWords("player_next")) and hasClickAction()).performClick()
        compose.waitUntil(10_000) { compose.waitForIdle(); done.isNotEmpty() }
        assertEquals(listOf("next"), done)
        // The TV's name comes later than the state: the same trouble, said once.
        state(TvState.On("Kitchen", TvStuck(uid, TvTrouble.CANT_PLAY)))
        assertEquals(1, says.size)
        compose.onNodeWithText("Can't play this on Kitchen").assertExists()
        // Play tried it again, and it stands there still.
        state(TvState.On("Kitchen", TvStuck(uid, TvTrouble.CANT_PLAY, tries = 2)))
        said(2)
        assertEquals(List(2) { "The TV can't play “Amber Lantern”." }, says)
    }

    @Test(timeout = TIMEOUT_MS)
    fun withNothingAfterItAStuckSongOffersNoNext() {
        val book = QueueBook().play(listOf(lantern.ref), 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book
        loaded.value = playerUi(book, Repeat.OFF, place = null, Transport(), Library.of(listOf(lantern), Settings()), now = 0)
        show {
            rememberOwnNow()
            PlayerView(Settings())
        }
        state(TvState.On("Living Room", TvStuck(uid, TvTrouble.PHONE_ONLY)))
        said(1)
        compose.onNodeWithText(says.single()).assertExists()
        compose.onAllNodesWithText(sharedWords("player_next")).assertCountEquals(0)
    }

    @Test(timeout = TIMEOUT_MS)
    fun aSentenceSaidIsNotSaidAgainWhenTheScreenIsMadeAnew() {
        val restoration = StateRestorationTester(compose)
        show(set = restoration::setContent) {
            rememberOwnNow()
            PlayerView(Settings())
        }
        state(TvState.On("Living Room", TvStuck(uid, TvTrouble.CANT_PLAY)))
        said(1)
        compose.onNode(hasText(sharedWords("player_next")) and hasClickAction()).performClick()
        compose.waitUntil(10_000) { compose.waitForIdle(); done.isNotEmpty() }
        restoration.emulateSavedInstanceStateRestore()
        state(TvState.On("Living Room", TvStuck(loaded.value!!.queue.items[1].uid, TvTrouble.CANT_PLAY)))
        said(2)
        assertEquals(listOf("The TV can't play “Amber Lantern”.", "The TV can't play “Birch Harbour”."), says)
    }

    @Test(timeout = TIMEOUT_MS)
    fun welcomeSaysWhatATvGetsOnlyOnAPhoneThatPlaysOnOne() {
        val privacy = sharedWords("setup_privacy_tv")
        val there = MutableStateFlow<Tv?>(null)
        show {
            val app = LocalUiGraph.current
            val graph = remember(app) { object : UiGraph by app { override val tv = there } }
            CompositionLocalProvider(LocalUiGraph provides graph) {
                OnboardingScreen(Access(notifications = false, allFiles = true), setupDone = false, grants = true, appName = "KJB", {}, {}, {}, onLeave = {}, {})
            }
        }
        compose.onAllNodesWithText(privacy, substring = true).assertCountEquals(0)
        there.value = tv
        compose.waitForIdle()
        compose.onNodeWithText(privacy, substring = true).assertExists()
    }

    @Test(timeout = TIMEOUT_MS)
    fun eachTroubleAndEachWayBackHasItsSentence() {
        show { rememberOwnNow() }
        val sentences = listOf(
            TvState.On(null, TvStuck(uid, TvTrouble.CANT_REACH)) to "“Amber Lantern” didn't reach the TV. A VPN or guest Wi-Fi may be in the way.",
            TvState.On(null, TvStuck(uid, TvTrouble.NO_ANSWER)) to "The TV isn't answering, so “Amber Lantern” is paused.",
            TvState.On(null, TvStuck(uid, TvTrouble.NO_FILE)) to "“Amber Lantern” isn't on your phone, so the TV can't play it.",
            TvState.On(null, TvStuck(uid, TvTrouble.PHONE_ONLY)) to "“Amber Lantern” plays on your phone only, like all podcasts and audiobooks.",
            TvState.On(null, TvStuck(loaded.value!!.queue.items[1].uid, TvTrouble.CANT_PLAY)) to "The TV can't play “Birch Harbour”.",
            TvState.Phone(near = true, left = TvLeft.NOT_CONNECTED) to "KJB couldn't connect to the TV.",
            TvState.Phone(near = true, left = TvLeft.LOST) to "The connection to the TV was lost. The music is paused on your phone.",
            TvState.Phone(near = true, left = TvLeft.TAKEN) to "Something else started on the TV. Your music is paused on your phone.",
            TvState.Phone(near = true, left = TvLeft.CAMP) to "Camps play on phones only, so the music left the TV.",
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
        compose.waitUntil("the chip", 10_000) { compose.onAllNodes(chip).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(chip).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(sharedWords("speed_title")).assertExists()
        state(TvState.On("Living Room"))
        compose.waitUntil("the sheet and the chip gone", 10_000) {
            compose.waitForIdle()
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
        const val TIMEOUT_MS = 60_000L
    }
}
