package app.lyrify.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.huddle.Camp
import app.lyrify.huddle.CampAsk
import app.lyrify.huddle.CampClock
import app.lyrify.huddle.CampDedication
import app.lyrify.huddle.CampMember
import app.lyrify.huddle.CampMemberState
import app.lyrify.huddle.CampMoment
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampRecap
import app.lyrify.huddle.CampSong
import app.lyrify.huddle.CampSuggestion
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CampVisit
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.ClockSample
import app.lyrify.huddle.Friend
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddlePhotos
import app.lyrify.huddle.HuddleServer
import app.lyrify.huddle.HuddleStorage
import app.lyrify.huddle.Kind
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.PostAnswer
import app.lyrify.huddle.RecapDedication
import app.lyrify.huddle.RecapSong
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryRepository
import app.lyrify.library.LibrarySource
import app.lyrify.library.SongsRead
import app.lyrify.library.song
import app.lyrify.player.PlayerConnection
import app.lyrify.player.PlayerGraph
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.stats.CampCard
import app.lyrify.stats.FriendName
import app.lyrify.stats.Top
import app.lyrify.stats.WordCount
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * KJB 4.5's Camp screens drawn from the app's own composables at phone width (412 x 915 dp at 2.625), light and dark, saved
 * as PNGs in build/shots45 for the owner's preview. Wren is this phone; Auk and Lark are friends. Made-up names only.
 */
abstract class Shots45 {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    abstract val theme: String

    private val toasts = ToastState()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var putBack: () -> Unit = {}

    private val auk = Friend("f-auk", "Auk", "o-auk", "i-auk", "ok", "ik", "j-auk", addedAt = 1, self = "s-auk", level = Messages.SOCIAL_LEVEL)
    private val lark = Friend("f-lark", "Lark", "o-lark", "i-lark", "ok", "ik", "j-lark", addedAt = 1, self = "s-lark", level = Messages.SOCIAL_LEVEL)

    private val lanternSong = song("Music/Harbour Glass/Paper Lantern.mp3", title = "Paper Lantern", artist = "Kit Calloway", album = "Harbour Glass", durationMs = 214_000)
    private val bellSong = song("Music/Low Tide/Brass Bell.mp3", title = "Brass Bell", artist = "Rook Vale", album = "Low Tide", durationMs = 187_000)
    private val cedarSong = song("Music/Harbour Glass/Cedar Moss.mp3", title = "Cedar Moss", artist = "Kit Calloway", album = "Harbour Glass", durationMs = 241_000)
    private val emberSong = song("Music/Low Tide/Ember Road.mp3", title = "Ember Road", artist = "Rook Vale", album = "Low Tide", durationMs = 203_000)
    private val songs = listOf(lanternSong, bellSong, cedarSong, emberSong)

    private fun card(song: app.lyrify.library.Song) = CardSong(song.title, song.artist, song.album, song.durationMs)
    private val lantern = card(lanternSong)
    private val bell = card(bellSong)
    private val cedar = card(cedarSong)

    private fun members(vararg extra: CampMember) = listOf(CampMember("Auk", CampMemberState.LISTENING, "s-auk"), CampMember("Lark", CampMemberState.LISTENING, "s-lark")) + extra

    /** The Camp's state, 72 s into Paper Lantern as the server's clock says now. */
    private fun state(members: List<CampMember> = members(), by: String? = null, dedication: CampDedication? = null, next: List<CampSong> = listOf(CampSong(bell, "h-bell", by = "s-lark"), CampSong(cedar, "h-cedar", by = "s-wren"))) =
        Message.CampState("s1", 0, CAMP, 1, System.currentTimeMillis() - 72_000, 0, true, lantern, "h-lantern", by = by, dedication = dedication, next = next, members = members)

    private fun hosting(state: Message.CampState = state()) = CampView(CampPhase.HOSTING, CAMP, null, "Wren", state, ownQueue = true)

    /** Wren in Auk's Camp: Auk hosts, Lark and Wren listen. */
    private fun member(state: Message.CampState = state(members = listOf(CampMember("Lark", CampMemberState.LISTENING, "s-lark"), CampMember("Wren", CampMemberState.LISTENING, "s-wren")))) =
        CampView(CampPhase.LISTENING, CAMP, auk.id, "Auk", state, copies = mapOf("h-lantern" to lanternSong.ref))

    @Before
    fun setUp() {
        val activity = compose.activity
        // A made-up library, and the player's connection made again over it (SyncEditorViewTest).
        val source = object : LibrarySource {
            override fun read() = SongsRead.Songs(songs)
            override fun stamp(): String? = "1"
            override val changes = emptyFlow<Unit>()
        }
        val library = LibraryGraph.putRepository(LibraryRepository(source, flowOf(Settings()), scope))
        val made = PlayerGraph::class.java.getDeclaredField("connection").apply { isAccessible = true }
        val connection = made.get(PlayerGraph) as PlayerConnection?
        made.set(PlayerGraph, null)
        // Wren with Auk and Lark, Huddle's sends going nowhere, and the server's clock known (CampPlayerLayoutTest.inTheAppsCamp).
        val camp = HuddleGraph.camp(activity)
        val huddle = HuddleGraph.huddle(activity)
        val storage = Huddle::class.java.getDeclaredField("storage").apply { isAccessible = true }.get(huddle) as HuddleStorage
        val server = Huddle::class.java.getDeclaredField("server").apply { isAccessible = true }
        val real = server.get(huddle) as HuddleServer
        val before = runBlocking { storage.state.first() }
        val clock = Camp::class.java.getDeclaredField("clock").apply { isAccessible = true }.get(camp) as CampClock
        server.set(
            huddle,
            object : HuddleServer by real {
                override suspend fun send(box: String, kind: Kind, data: String, wake: String?): PostAnswer = PostAnswer.POSTED
            },
        )
        runBlocking { assertTrue(storage.change { it.copy(name = "Wren", self = "s-wren", friends = listOf(auk, lark)) }) }
        val sent = SystemClock.elapsedRealtimeNanos()
        assertTrue(clock.add(ClockSample(sent, System.currentTimeMillis().toDouble(), sent + 1_000_000)))
        // The cover's one-time lyrics tip already seen, so it never sits over a Camp banner in a shot.
        settings { it.copy(camp = it.camp.copy(reactionsSent = mapOf("🤘" to 40, "🔥" to 31, "❤️" to 22, "😂" to 14, "🎸" to 9, "😮" to 6), cleanWords = false), playerUi = it.playerUi.copy(flipHintShown = true)) }
        putBack = {
            camp.attach(null)
            HuddleGraph.camp(activity).putView(CampView())
            runBlocking { storage.change { before } }
            server.set(huddle, real)
            clock.clear()
            Camp::class.java.getDeclaredMethod("reset").apply { isAccessible = true }.invoke(camp)
            settings { it.copy(camp = it.camp.copy(reactionsSent = emptyMap(), cleanWords = false), playerUi = it.playerUi.copy(flipHintShown = false)) }
            made.set(PlayerGraph, connection)
            LibraryGraph.putRepository(library)
        }
    }

    @After
    fun tearDown() {
        putBack()
        scope.cancel()
    }

    private fun settings(change: (Settings) -> Settings) = runBlocking { Lyrify.settings(compose.activity).update(change) }

    private fun words(id: Int, vararg args: Any): String = compose.activity.getString(id, *args)

    @Composable
    private fun Shell(start: NavState = NavState.start(DockTab.LIBRARY), content: @Composable () -> Unit) {
        val nav = remember { Navigator(start) }
        val lyrics = LyricsUi(LedgerState(), PlainTiming.NO_AI, RemovalState(leftOnDisk = { emptySet() }, remove = {}), connected = true, retrying = false, onRetryFailed = {}, notWatching = false, onOpenNotificationAccess = {})
        CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalLedger provides rememberUpdatedState(lyrics.ledger), LocalToasts provides toasts) {
            CompositionLocalProvider(LocalDoubleTaps provides rememberDoubleTaps()) {
                LyrifyTheme(content = content)
            }
        }
    }

    /** The app's Camp as this phone sees it, set as its own changes set it. */
    private fun camp(view: CampView) {
        HuddleGraph.camp(compose.activity).putView(view)
        compose.waitForIdle()
    }

    /** [moment] said by the app's Camp, as a friend's state or cue brings it. */
    private fun said(moment: CampMoment) {
        @Suppress("UNCHECKED_CAST")
        val moments = Camp::class.java.getDeclaredField("_moments").apply { isAccessible = true }.get(HuddleGraph.camp(compose.activity)) as MutableSharedFlow<CampMoment>
        assertTrue(moments.tryEmit(moment))
    }

    /** The real player playing Paper Lantern then the library's other songs, in [view]'s Camp, with [over] drawn after it. */
    private fun player(view: CampView?, start: NavState = NavState.start(DockTab.LIBRARY), over: @Composable () -> Unit = {}) {
        val core = PlayerGraph.core(compose.activity)
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            core.ready.value
        }
        compose.runOnUiThread { core.change { QueueBook().play(songs.map { it.ref }, 0, QueueSource(SourceKind.SONGS, "songs", ""), now = 1).book } }
        view?.let(::camp)
        compose.setContent {
            Shell(start) {
                PlayerView(Settings())
                over()
            }
        }
        compose.waitUntil(30_000) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.onAllNodes(hasText("Paper Lantern"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }

    private fun tap(description: Int) {
        compose.onNodeWithContentDescription(words(description)).performClick()
        compose.waitForIdle()
    }

    private fun chip(words: String) {
        compose.onNode(hasText(words) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performScrollTo().performClick()
        compose.waitForIdle()
    }

    /** The screen as the phone shows it, every window on it (a sheet's too), saved as [name]-[theme].png. */
    private fun shot(name: String) {
        // Coil loads the reaction art off the main thread, out of Compose's sight: draw until two looks agree.
        var image = screen()
        for (n in 1..10) {
            Thread.sleep(500)
            val next = screen()
            val same = next.sameAs(image)
            image = next
            if (same && n > 1) break
        }
        val file = File("build/shots45/$name-$theme.png").apply { parentFile?.mkdirs() }
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The activity's window, then each sheet or popup window drawn over it where it sits on the screen. */
    private fun screen(): Bitmap {
        shadowOf(Looper.getMainLooper()).idle()
        if (compose.mainClock.autoAdvance) compose.waitForIdle() else compose.mainClock.advanceTimeByFrame()
        val main = compose.activity.window.decorView
        val views = compose.onAllNodes(isRoot()).fetchSemanticsNodes().map { (it.root as ViewRootForTest).view.rootView }
        val base = compose.onAllNodes(isRoot())[views.indexOfFirst { it === main }].captureToImage().asAndroidBitmap()
        return Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888).also { out ->
            val canvas = Canvas(out)
            canvas.drawBitmap(base, 0f, 0f, null)
            views.filter { it !== main }.forEach { window ->
                val at = IntArray(2).also(window::getLocationOnScreen)
                canvas.save()
                canvas.translate(at[0].toFloat(), at[1].toFloat())
                window.draw(canvas)
                canvas.restore()
            }
        }
    }

    /** The clock held, then moved [ms] on, so an effect is seen mid-way. */
    private fun hold(ms: Long) {
        compose.mainClock.advanceTimeBy(ms)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun phoneWidthAndDensity() {
        val metrics = compose.activity.resources.displayMetrics
        assertEquals(2.625f, metrics.density, 0.001f)
        assertEquals(412f, metrics.widthPixels / metrics.density, 1f)
    }

    // 1. Reactions

    @Test
    fun s01Reactions() {
        player(hosting())
        shot("00-camp-player")
        tap(R.string.camp_react)
        shot("01a-react-row")
        tap(R.string.camp_react_more)
        shot("01b-react-full")
        compose.onNodeWithText(words(R.string.camp_cue_who)).performScrollTo()
        compose.waitForIdle()
        shot("01c-react-lines-middle")
        compose.onNodeWithText(words(R.string.camp_celebrate)).performScrollTo()
        compose.waitForIdle()
        shot("01c-react-lines")
    }

    @Test
    fun s01CleanWords() {
        settings { it.copy(camp = it.camp.copy(cleanWords = true)) }
        player(hosting())
        tap(R.string.camp_react)
        tap(R.string.camp_react_more)
        compose.onNodeWithText(words(R.string.camp_cue_noway)).performScrollTo()
        compose.waitForIdle()
        shot("01d-react-clean")
    }

    // 2. A line bubble, and Turn it up

    @Test
    fun s02Bubble() {
        player(hosting())
        compose.mainClock.autoAdvance = false
        said(CampMoment.Said(CAMP, "s-auk", "solo"))
        hold(450)
        shot("02a-bubble")
    }

    @Test
    fun s02TurnItUp() {
        player(hosting())
        compose.mainClock.autoAdvance = false
        said(CampMoment.Said(CAMP, "s-lark", "up"))
        hold(140)
        shot("02b-turn-it-up")
    }

    // 3. Celebrate

    @Test
    fun s03Celebrate() {
        player(hosting())
        compose.mainClock.autoAdvance = false
        said(CampMoment.Celebrated(CAMP, "s-auk", "cheers"))
        hold(1_100)
        shot("03-celebrate")
    }

    // 4. Dedicate

    @Test
    fun s04DedicateSheet() {
        val view = hosting()
        player(view) {
            val huddle = rememberHuddleState() ?: return@player
            CampPickSheet(bellSong.title, bellSong.artist, campPicks(view, huddle.self), "Wren", dedicate = campDedicatees(view, huddle), onPick = { _, _ -> }, onDismiss = {})
        }
        chip("Auk")
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText)).performTextInput("this solo is yours 🎸")
        compose.waitForIdle()
        shot("04a-dedicate-sheet")
    }

    @Test
    fun s04DedicationOnThePlayerAndInTheQueue() {
        player(member(state(members = listOf(CampMember("Lark", CampMemberState.LISTENING, "s-lark"), CampMember("Wren", CampMemberState.LISTENING, "s-wren")), by = "s-auk", dedication = CampDedication("s-lark", "this solo is yours 🎸"), next = listOf(CampSong(bell, "h-bell", by = "s-wren", dedication = CampDedication("s-auk")), CampSong(cedar, "h-cedar", by = "s-lark")))))
        shot("04b-dedication-player")
        tap(R.string.player_queue)
        shot("04c-dedication-queue")
    }

    @Test
    fun s04DedicatedToYou() {
        player(member(state(members = listOf(CampMember("Lark", CampMemberState.LISTENING, "s-lark"), CampMember("Wren", CampMemberState.LISTENING, "s-wren")), by = "s-auk", dedication = CampDedication("s-wren", "this solo is yours 🎸"))))
        compose.mainClock.autoAdvance = false
        said(CampMoment.Dedicated(CAMP, "s-auk", "s-wren", "this solo is yours 🎸", "h-lantern"))
        hold(600)
        shot("04d-dedicated-to-you")
    }

    // 5. Suggest and Skip?

    @Test
    fun s05SuggestBanner() {
        player(hosting().copy(suggestions = listOf(CampSuggestion("sg-1", lark.id, "Lark", CampSong(bell, "h-bell")))))
        shot("05a-suggest-banner")
    }

    @Test
    fun s05SkipBanner() {
        player(hosting().copy(asking = CampAsk(auk.id, "Auk", 1), skipAsks = listOf(CampAsk(auk.id, "Auk", 1), CampAsk(lark.id, "Lark", 1))))
        shot("05b-skip-banner")
    }

    @Test
    fun s05MemberSuggests() {
        val view = member()
        player(view)
        shot("05c-member-suggest-button")
    }

    @Test
    fun s05MemberSuggestSheet() {
        val view = member()
        player(view) {
            val huddle = rememberHuddleState() ?: return@player
            val picks = campPicks(view, huddle.self).let { if (campSuggests(view, huddle.self, social = true)) listOf(CampPick.SUGGEST) + it else it }
            CampPickSheet(emberSong.title, emberSong.artist, picks - CampPick.ADD, "Auk", onPick = { _, _ -> }, onDismiss = {})
        }
        shot("05d-member-suggest-sheet")
    }

    // 6. A join

    @Test
    fun s06SayHi() {
        player(hosting())
        compose.mainClock.autoAdvance = false
        said(CampMoment.Joined(CAMP, "s-lark"))
        hold(600)
        shot("06-say-hi")
    }

    // 7. Who's in the Camp

    @Test
    fun s07MembersDrink() {
        player(member(state(members = listOf(CampMember("Wren", CampMemberState.LISTENING, "s-wren"), CampMember("Lark", CampMemberState.STEPPED_OUT, "s-lark", lost = true)))))
        compose.onNodeWithTag(CAMP_FACES_TAG).performClick()
        compose.waitForIdle()
        shot("07a-members-drink")
    }

    @Test
    fun s07Members() {
        player(member(state(members = listOf(CampMember("Wren", CampMemberState.LISTENING, "s-wren", drink = true), CampMember("Lark", CampMemberState.STEPPED_OUT, "s-lark", lost = true)))))
        compose.onNodeWithTag(CAMP_FACES_TAG).performClick()
        compose.waitForIdle()
        shot("07-members")
    }

    // 8. Leave

    @Test
    fun s08Leave() {
        player(member())
        tap(R.string.camp_leave)
        shot("08-leave-sheet")
    }

    // 9. End, and the closing line

    @Test
    fun s09EndSheet() {
        player(hosting())
        tap(R.string.camp_end)
        shot("09a-end-sheet")
        chip("Lark")
        chip(words(R.string.camp_bye_peace))
        compose.onNode(hasText(words(R.string.camp_pass_to, "Lark")) and hasClickAction()).performScrollTo()
        compose.waitForIdle()
        shot("10a-pass-the-mic")
    }

    @Test
    fun s09ClosingLine() {
        val view = member()
        player(view)
        compose.mainClock.autoAdvance = false
        camp(view.copy(phase = CampPhase.ENDED))
        said(CampMoment.Closed(CAMP, "show"))
        hold(1_100)
        shot("09b-closing-line")
    }

    // 10. After the mic is passed

    @Test
    fun s10NewHost() {
        val view = CampView(CampPhase.LISTENING, CAMP, lark.id, "Lark", state(members = listOf(CampMember("Wren", CampMemberState.LISTENING, "s-wren"))), copies = mapOf("h-lantern" to lanternSong.ref))
        player(view)
        compose.mainClock.autoAdvance = false
        said(CampMoment.NewHost(CAMP, "s-lark", "peace"))
        hold(600)
        shot("10b-new-host")
    }

    // 11. After the end

    private fun endedPage(view: CampView) {
        val now = System.currentTimeMillis()
        assertTrue(runBlocking { HuddleGraph.campLog(compose.activity).keepCamp(CampVisit(CAMP, now - 3_600_000, hosted = false, endedAt = now, lastSeen = now)) })
        camp(view)
        compose.setContent {
            Shell {
                Box(Modifier.fillMaxSize()) {
                    HuddlePage(onBack = {})
                    CampHost()
                    ToastSlot(Modifier.align(Alignment.BottomCenter).padding(horizontal = ScreenPadding), padding = PaddingValues(bottom = 24.dp))
                }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(words(R.string.camp_see_recap))).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    @Test
    fun s11CampEnded() {
        endedPage(CampView(CampPhase.ENDED, CAMP, auk.id, "Auk"))
        shot("11a-camp-ended")
    }

    @Test
    fun s11YouLeft() {
        endedPage(CampView(CampPhase.LEFT, CAMP, auk.id, "Auk"))
        shot("11b-you-left")
    }

    @Test
    fun s11MicPassed() {
        endedPage(CampView(CampPhase.LEFT, CAMP, null, "Wren", micTo = "Lark"))
        shot("11c-mic-passed")
    }

    @Test
    fun s11EndedToast() {
        val now = System.currentTimeMillis()
        assertTrue(runBlocking { HuddleGraph.campLog(compose.activity).keepCamp(CampVisit(CAMP, now - 3_600_000, hosted = false, endedAt = null, lastSeen = now)) })
        camp(member())
        compose.setContent {
            Shell {
                Box(Modifier.fillMaxSize()) {
                    HuddlePage(onBack = {})
                    CampHost()
                    ToastSlot(Modifier.align(Alignment.BottomCenter).padding(horizontal = ScreenPadding), padding = PaddingValues(bottom = 24.dp))
                }
            }
        }
        compose.waitForIdle()
        camp(member().copy(phase = CampPhase.ENDED))
        compose.waitUntil(10_000) { toasts.current?.toast?.text == words(R.string.camp_ended_recap) }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText(words(R.string.camp_see_recap))).fetchSemanticsNodes().isNotEmpty() }
        shot("11d-ended-toast")
    }

    @Test
    fun s11EndedInThePlayer() {
        val now = System.currentTimeMillis()
        assertTrue(runBlocking { HuddleGraph.campLog(compose.activity).keepCamp(CampVisit(CAMP, now - 3_600_000, hosted = false, endedAt = null, lastSeen = now)) })
        // The player open, as the app's nav has it, so a member's end is said over it.
        player(member(), NavState.start(DockTab.LIBRARY).show(FullScreen.Player)) {
            Box(Modifier.fillMaxSize()) {
                CampHost()
                ToastSlot(Modifier.align(Alignment.BottomCenter).padding(horizontal = ScreenPadding), padding = PaddingValues(bottom = 24.dp))
            }
        }
        camp(member().copy(phase = CampPhase.ENDED))
        compose.waitUntil(10_000) { toasts.current?.toast?.text == words(R.string.camp_ended_by, "Auk") }
        compose.mainClock.autoAdvance = false
        hold(400)
        shot("11e-ended-in-player")
    }

    // 12. The recap

    private val night = LocalDateTime.of(2026, 12, 6, 20, 30).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private val recap = CampRecap(
        "camp-recap", night, night + 95 * 60_000L, hosted = true,
        inMs = 95 * 60_000L,
        friends = mapOf(auk.id to 95 * 60_000L, lark.id to 70 * 60_000L),
        sent = mapOf("🔥" to 9, "🤘" to 6, "😍" to 3),
        received = mapOf("🤘" to 7, "❤️" to 5, "🎸" to 4, "😂" to 2),
        loved = mapOf("h-lantern" to 11, "h-bell" to 4),
        songs = listOf(
            RecapSong("h-lantern", lantern, night, 214_000),
            RecapSong("h-bell", bell, night + 214_000, 187_000),
            RecapSong("h-cedar", cedar, night + 401_000, 241_000),
            RecapSong("h-ember", card(emberSong), night + 642_000, 203_000),
        ),
        dedications = listOf(RecapDedication(auk.id, HuddlePhotos.OWN, "h-lantern", "this solo is yours 🎸"), RecapDedication(HuddlePhotos.OWN, lark.id, "h-bell", null)),
        joins = 3,
        breaks = 2,
        lost = 1,
    )

    private val names = listOf(FriendName(auk.id, "Auk", false), FriendName(lark.id, "Lark", false))

    @Test
    fun s12Recap() {
        compose.setContent {
            Shell {
                val resources = compose.activity.resources
                val playlist = words(R.string.camp_recap_playlist, dayText(java.time.LocalDate.of(2026, 12, 6)))
                val shell = rememberCoroutineScope()
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    CampRecapScreen(
                        recap,
                        names,
                        Library.of(songs, Settings()),
                        setOf(lanternSong.ref),
                        onClose = {},
                        onSave = { saved, _ -> shell.launch { toasts.show(Toast(resources.getQuantityString(R.plurals.camp_recap_saved, saved.size, playlist, saved.size), R.drawable.ic_playlist_add)) } },
                        onInsights = {},
                    )
                    ToastSlot(Modifier.align(Alignment.BottomCenter).padding(horizontal = ScreenPadding), padding = PaddingValues(bottom = 24.dp))
                }
            }
        }
        compose.waitForIdle()
        shot("12a-recap-top")
        compose.onNodeWithText(words(R.string.recap_lock)).performScrollTo()
        compose.waitForIdle()
        shot("12b-recap-bottom")
        compose.onNodeWithText(words(R.string.recap_save)).performScrollTo().performClick()
        compose.waitUntil(10_000) { toasts.current != null }
        compose.waitForIdle()
        shot("12c-recap-saved")
    }

    @Test
    fun s12PastShows() {
        val many = List(51) { i -> recap.copy(campId = "c-$i", startedAt = night - i * 26 * 3_600_000L, endedAt = night - i * 26 * 3_600_000L + 50 * 60_000L, inMs = 50 * 60_000L, hosted = i % 3 == 0, host = if (i % 3 == 0) null else auk.id) }
        val camps = CampCard(
            hosted = 17, joined = 34, togetherMs = 41 * 3_600_000L, withFriends = 2,
            friends = listOf(Top(FriendName(auk.id, "Auk", false), 40, 30 * 3_600_000L, null), Top(FriendName(lark.id, "Lark", false), 22, 18 * 3_600_000L, null)),
            sent = 412, emojis = listOf(WordCount("🤘", 140), WordCount("🔥", 96), WordCount("❤️", 70)), received = 380,
            songs = emptyList(), recaps = many, names = names.associateBy { it.id },
        )
        compose.setContent {
            Shell {
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding().verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
                    CampTogether(camps, Settings(), onSong = {})
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(words(R.string.insights_camp_recaps).uppercase()).performScrollTo()
        compose.waitForIdle()
        shot("12d-past-shows")
    }

    // 13. What's new

    @Test
    fun s13WhatsNew() {
        player(null) { WhatsNewSheet(listOf(RELEASES.first())) {} }
        for (n in 1..6) {
            shot("13-whats-new-$n")
            if (n < 6) {
                compose.onNode(hasText(words(R.string.tour_next)) and hasClickAction()).performClick()
                compose.waitForIdle()
            }
        }
    }

    private companion object {
        const val CAMP = "camp-1"
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-notnight-420dpi")
class Shots45LightTest : Shots45() {
    override val theme = "light"
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-night-420dpi")
class Shots45DarkTest : Shots45() {
    override val theme = "dark"
}
