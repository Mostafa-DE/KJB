package app.lyrify.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.lyrify.audio.OutputKey
import app.lyrify.books.IosBooks
import app.lyrify.huddle.CampJoin
import app.lyrify.huddle.CampMember
import app.lyrify.huddle.CampMemberState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampSignalType
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.HttpAnswer
import app.lyrify.huddle.HttpPort
import app.lyrify.huddle.HuddleJson
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.huddle.Message
import app.lyrify.huddle.Messages
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.StepOut
import app.lyrify.library.IosLibraryGraph
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.ExtrasSaid
import app.lyrify.player.IosPlayerGraph
import app.lyrify.player.NodeGraph
import app.lyrify.player.Phone
import app.lyrify.player.QueueSource
import app.lyrify.player.Render
import app.lyrify.player.SongFormat
import app.lyrify.player.SourceKind
import app.lyrify.settings.DockTab
import app.lyrify.settings.PlaybackSettings
import app.lyrify.settings.RememberPlace
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import app.lyrify.settings.SettingsStore
import app.lyrify.sinceBootNanos
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import okio.FileSystem
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The screens' player on the iPhone ([IosPlayerPort]) over the real player and Camp, the sound and the phone faked. */
@OptIn(ExperimentalTestApi::class)
class PlayerPortIosTest {
    /** Counts as rendering once started, and never gets on: no sound card in a test. */
    private class Silent : NodeGraph {
        override fun open(path: String) = SongFormat(48_000, 201 * 48_000L)

        override fun schedule(slot: Int, path: String, fromFrame: Long, done: () -> Unit) = Unit

        override fun play(slot: Int, atNodeFrame: Long?): Long = 0L.also { on = true }

        override fun stop(slot: Int) = Unit

        override fun setGain(slot: Int, gain: Float) = Unit

        override fun setRate(rate: Float, pitch: Float, keepPitch: Boolean) = Unit

        override fun lastRender(slot: Int): Render? = null

        override val pathDelayUs = 0L
        override val ioBufferUs = 0L
        override val nowNs get() = sinceBootNanos()

        /** Never starts from here on, though iOS gives the sound. */
        var dead = false
        private var on = false

        override fun start(): Boolean = (!dead).also { on = true }

        override val running get() = on && !dead

        override fun rest() {
            on = false
        }

        override fun release() = rest()

        override fun keepBuffers(paths: Set<String>) = Unit
    }

    private object Quiet : Phone {
        override fun activate() = true

        override fun deactivate() = Unit

        override val othersSound = false
        override val output = OutputKey.SPEAKER

        override fun beginTask() = Unit

        override fun endTask() = Unit

        override val taskLeftMs = 30_000L
    }

    private val refusal = "Can't play now. Are you on a call?"
    private val picked = QueueSource(SourceKind.PICKED, "picked", "")

    /** A phone that gives no sound once [refuses]. */
    private class Refusing : Phone by Quiet {
        var refuses = false

        override fun activate() = !refuses
    }

    private fun ComposeUiTest.shows(words: String) = onAllNodes(hasText(words)).fetchSemanticsNodes().isNotEmpty()

    /** Whether [words] come on screen, the clock held but for a frame at each look: a message's own time goes slower than [within]. */
    private fun ComposeUiTest.comes(words: String, within: Duration = 10.seconds): Boolean {
        mainClock.autoAdvance = false
        return mainUntil(within) {
            mainClock.advanceTimeByFrame()
            shows(words)
        }
    }

    /** [first] is up, and only then the refusal: a second passes till the Play is given up on, and where that is too short [again] begins its tries anew. */
    private fun ComposeUiTest.refusedLate(first: String, said: List<ExtrasSaid>, again: () -> Unit) {
        assertTrue((1..20).any { comes(first, within = 500.milliseconds).also { up -> if (!up) again() } }, "\"$first\" was not said")
        assertEquals(emptyList(), said, "refused before \"$first\"")
        // Without a frame, so [first] stays up.
        assertTrue(mainUntil { said.isNotEmpty() }, "given up without a word")
    }

    /** The refusal holds its place against [next], which is shown for its whole time, 3 s, once the refusal's is over, and not again. */
    private fun ComposeUiTest.refusalThen(next: String) {
        // One that was up has faded by then.
        mainClock.advanceTimeBy(500)
        assertFalse(comes(next, within = 1.seconds), "\"$next\" took the refusal's place")
        onNode(hasText(refusal)).assertExists()
        // Near the end of the refusal's 3 s, the rest a frame at a time: never past the next one's.
        mainClock.advanceTimeBy(1_500)
        assertTrue(comes(next), "\"$next\" was lost")
        mainClock.advanceTimeBy(2_500)
        assertTrue(shows(next), "\"$next\" went before its time")
        mainClock.advanceTimeBy(1_500)
        assertFalse(comes(next, within = 1.seconds), "\"$next\" came twice")
        assertFalse(shows(refusal), "refused twice")
    }

    /**
     * In the whole app, with a queue paused, a song in the list is tapped that has a kept place at 1:02, and iOS gives no
     * sound, or, where [first] is what is on screen by then, gives it to an engine that never starts; [then] gets what the
     * player said.
     */
    private fun refusedTap(settings: Settings = Settings(), hintShown: Boolean = true, first: String? = null, then: ComposeUiTest.(List<ExtrasSaid>) -> Unit) {
        val own = OwnSettings(library = true)
        // Past onboarding and the tour.
        own.start(SettingsJson.encode(Settings().let { it.copy(nav = it.nav.copy(setupDone = true, tourSeen = true), playerUi = it.playerUi.copy(recentQueueHintShown = hintShown)) }))
        coverPort = IosCovers
        val offline = OfflineGraph()
        val (tide, bell) = listOf("Tide Line", "Bell Buoy").map { Song(SongRef("Music/$it.mp3"), it, "Kit Calloway", "Harbour Glass", null, 201_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/mpeg") }
        val songs = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(listOf(tide, bell), Settings())))
        val phone = Refusing()
        val nodes = Silent()
        val made = IosPlayerGraph(songs, { null }, IosBooks.store(), IosBooks.chapters(), flowOf(settings), own.folder, newNodes = { nodes }, newPhone = { phone }, shareablePlays = {}, tellPlaying = {})
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val words = scope.async { queueWords() }
        val port = IosPlayerPort(made, songs, scope, IosBooks.store(), words)
        val said = mutableListOf<ExtrasSaid>()
        val refused = CompletableDeferred<Unit>()
        if (first != null) refused.complete(Unit)
        val graph = object : UiGraph by offline {
            override val library = songs
            override val player = port
            override val extras = made.extras

            /** Slow to write, as a phone may be: the hint is said once its write is done. */
            override val settings: SettingsStore = object : SettingsStore by offline.settings {
                override suspend fun update(change: (Settings) -> Settings): Boolean {
                    refused.await()
                    return offline.settings.update(change)
                }
            }
        }
        try {
            assertTrue(mainUntil { made.core.ready.value && made.extras.ready.value && words.isCompleted }, "the queues and the words read")
            made.extras.change { it.withPlace(tide.ref, 62_000) }
            port.play(listOf(bell.ref), 0, picked)
            made.setPlayWhenReady(false)
            if (first == null) phone.refuses = true else nodes.dead = true
            scope.launch(Dispatchers.Unconfined) { made.extras.said.collect { said += it } }
            runComposeUiTest {
                setContent {
                    CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) {
                        // The narrowest iPhone.
                        Box(Modifier.widthIn(max = 375.dp)) { IosApp() }
                    }
                }
                val row = hasContentDescription("Tide Line, Kit Calloway", substring = true) and SemanticsMatcher("placed on the screen") { it.layoutInfo.isPlaced && !it.boundsInRoot.isEmpty }
                waitFor(row)
                onNode(row).performClick()
                if (first != null) refusedLate(first, said) { port.play() }
                assertTrue(comes(refusal), "no word of the refusal: $said")
                refused.complete(Unit)
                assertEquals(false, made.playing.value)
                then(said)
            }
        } finally {
            refused.complete(Unit)
            scope.cancel()
            val closed = made.close()
            assertTrue(mainUntil { closed.isCompleted }, "the player not closed")
            offline.close()
            own.close()
        }
    }

    @Test
    fun aPlayTappedInKjbThatIosRefusesSaysSoOnceAndOnOneLineOfTheNarrowestIphone() = refusedTap { said ->
        val laid = mutableListOf<TextLayoutResult>()
        onNode(hasText(refusal), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(laid)
        assertFalse(laid.single().run { size.width < multiParagraph.maxIntrinsicWidth }, "cut")
        assertFalse(comes("Your last queue is in Recent", within = 1.seconds))
        assertEquals(listOf<ExtrasSaid>(ExtrasSaid.Refused), said)
    }

    @Test
    fun theFirstQueueLeftForRecentIsToldAfterTheRefusalAndNotInItsPlace() = refusedTap(hintShown = false) { refusalThen("Your last queue is in Recent") }

    @Test
    fun aRefusalThatComesLateIsReadOverTheFirstQueueLeftForRecentWhichComesBackOnce() = "Your last queue is in Recent".let { hint ->
        refusedTap(hintShown = false, first = hint) { said ->
            refusalThen(hint)
            assertEquals(listOf<ExtrasSaid>(ExtrasSaid.Refused), said)
        }
    }

    @Test
    fun aSongWithAKeptPlaceThatIosRefusesEndsOnTheRefusal() = refusedTap(Settings(playback = PlaybackSettings(rememberPlace = RememberPlace.ALL_SONGS))) { said ->
        assertEquals(listOf(ExtrasSaid.Resumed("Music/Tide Line.mp3", 62_000), ExtrasSaid.Refused), said)
        assertFalse(comes("Resumed at 1:02", within = 2.seconds), "it stands in for the refusal")
        onNode(hasText(refusal)).assertExists()
        mainClock.advanceTimeBy(3_500)
        assertFalse(comes("Resumed at 1:02", within = 1.seconds), "told of a song that doesn't play")
    }

    /** Huddle's server: its clock, and a message to a friend taken once [sending] is done. */
    private fun server(sending: suspend () -> Unit = {}): HttpPort {
        // In ms with a fraction, as Huddle's own: samples in whole ms can contradict each other when an answer takes far less than one.
        // At this phone's own pace: a date being corrected runs off it, and samples that short contradict each other then too.
        val serverAhead = now() * 1_000_000 - sinceBootNanos()
        return HttpPort { request ->
            when {
                request.url.endsWith("/clock") -> {
                    val at = serverAhead + sinceBootNanos()
                    HttpAnswer.Answered(200, emptyMap(), "{\"now\":${at / 1_000_000}.${(at % 1_000_000).toString().padStart(6, '0')}}".encodeToByteArray())
                }
                request.url.endsWith("/messages/send") -> {
                    sending()
                    HttpAnswer.Answered(201, emptyMap(), "{}".encodeToByteArray())
                }
                else -> HttpAnswer.Unsent
            }
        }
    }

    private fun now() = Clock.System.now().toEpochMilliseconds()

    private val friend = Friend("f1", "Wren", "out-f1", "in-f1", "A".repeat(43) + "=", "A".repeat(43) + "=", "join-f1", addedAt = 1, self = "s-wren", level = Messages.LEVEL)

    private fun befriend(own: OwnSettings) {
        FileSystem.SYSTEM.createDirectories(own.folder / "huddle")
        FileSystem.SYSTEM.write(own.folder / "huddle" / "huddle.json") { writeUtf8(HuddleJson.encode(HuddleState(name = "Auk", friends = listOf(friend), self = "s-auk"))) }
        FileSystem.SYSTEM.write(own.songs / "Tide Line.mp3") { writeUtf8("tide") }
    }

    @Test
    fun aCampStartedWhilePausedInACallSaysTheRefusalAndThenThatTheCampIsOn() = refusedCamp(late = false)

    @Test
    fun aRefusalThatComesLateIsReadOverTheCampIsOnWhichComesBackOnce() = refusedCamp(late = true)

    /** A Camp is started from its sheet while paused, and iOS gives no sound, or, [late], gives it to an engine that never starts. */
    private fun refusedCamp(late: Boolean) {
        val own = OwnSettings(library = true)
        // The queue's hint was said before: the Camp's queue sends the one before it to Recent, and the hint would take the Camp's message's place.
        own.start(SettingsJson.encode(Settings().let { it.copy(huddle = it.huddle.copy(sendNoteSeen = true), playerUi = it.playerUi.copy(recentQueueHintShown = true)) }))
        coverPort = IosCovers
        befriend(own)
        val offline = OfflineGraph()
        val invited = CompletableDeferred<Unit>()
        if (late) invited.complete(Unit)
        val made = IosHuddleGraph(own.folder, own.songs, IosLibraryGraph.graph(), flowOf(Settings()), flowOf(emptyList()), "kjb-huddle.test", "kjb.test", "4.6.0", server { invited.await() }, sockets = null)
        val tide = Song(SongRef("kjb-docs:/Tide Line.mp3"), "Tide Line", "Kit Calloway", "Harbour Glass", null, 201_000, null, null, null, null, "", null, null, 4, "audio/mpeg")
        val songs = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(listOf(tide), Settings())))
        val phone = Refusing()
        val nodes = Silent()
        val sound = IosPlayerGraph(songs, { null }, IosBooks.store(), IosBooks.chapters(), flowOf(Settings()), own.folder, newNodes = { nodes }, newPhone = { phone }, shareablePlays = {}, tellPlaying = {})
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val port = IosPlayerPort(sound, songs, scope, IosBooks.store())
        val graph = object : UiGraph by offline {
            override val library = songs
            override val player = port
            override val extras = sound.extras
            override val huddle = made.huddle
            override val camp = made.camp
        }
        try {
            sound.attach(made, flowOf(emptyList()))
            assertTrue(mainUntil { sound.core.ready.value }, "the queues read")
            port.play(listOf(tide.ref), 0, picked)
            sound.setPlayWhenReady(false)
            if (late) nodes.dead = true else phone.refuses = true
            val said = mutableListOf<ExtrasSaid>()
            scope.launch(Dispatchers.Unconfined) { sound.extras.said.collect { said += it } }
            assertTrue(mainUntil { port.ui.value?.song != null }, "the song on: ${port.book.value.current}")
            runComposeUiTest {
                var sheet by mutableStateOf<CampSheet?>(CampSheet.Start())
                val nav = Navigator(NavState.start(DockTab.LIBRARY))
                setContent {
                    CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph, LocalNavigator provides nav) {
                        LyrifyTheme {
                            Box(Modifier.fillMaxSize()) {
                                rememberOwnNow()
                                CampSheetsHost(sheet) { sheet = it }
                                ToastSlot(Modifier.align(Alignment.BottomCenter))
                            }
                        }
                    }
                }
                val start = hasText("Start a Camp") and hasClickAction() and isEnabled()
                assertTrue(mainUntil(10.seconds) { onAllNodes(start).fetchSemanticsNodes().isNotEmpty() }, "no Start")
                onNode(start).performClick()
                val on = "Your Camp is on. 1 friend invited."
                if (late) refusedLate(on, said) { port.play() }
                assertTrue(comes(refusal), "no word of the refusal: ${made.camp.view.value}")
                assertEquals(CampPhase.HOSTING, made.camp.view.value.phase)
                invited.complete(Unit)
                refusalThen(on)
                assertEquals(listOf<ExtrasSaid>(ExtrasSaid.Refused), said)
            }
        } finally {
            invited.complete(Unit)
            scope.cancel()
            val closed = sound.close()
            assertTrue(mainUntil { closed.isCompleted }, "the player not closed")
            runBlocking { made.close() }
            offline.close()
            own.close()
        }
    }

    private val tide = CardSong("Tide Line", "Kit Calloway", "Harbour Glass", 201_000)
    private val campId = "Y2FtcC1vbmUtMTIzNDU2Nw"

    /** This phone, [songs] in its library, in Wren's Camp, whose song [tide] it has or not ([here]); [before] it joins. */
    private fun inWrensCamp(here: Boolean, songs: List<Song> = emptyList(), before: (IosPlayerPort) -> Unit = {}, test: (made: IosHuddleGraph, player: IosPlayerGraph, port: IosPlayerPort) -> Unit) {
        val own = OwnSettings(library = true)
        own.start()
        // Wren sent the Camp's song before: its file is here, and the library has not read it yet.
        val saved = IncomingFile("song-file-tideline-000", friend.id, tide, SongFile("h-tide", "mp3", "song-file-tideline-000", "kjb-huddle.test", 4, 1, 4_000_000_000_000), FileStage.SAVED, saved = "kjb-docs:/Tide Line.mp3", at = now())
        befriend(own)
        if (here) FileSystem.SYSTEM.write(own.folder / "huddle" / "huddle-files.json") { writeUtf8("""{"incoming":[${Json.encodeToString(IncomingFile.serializer(), saved)}]}""") }
        val made = IosHuddleGraph(own.folder, own.songs, IosLibraryGraph.graph(), flowOf(Settings()), flowOf(emptyList()), "kjb-huddle.test", "kjb.test", "4.6.0", server(), sockets = null)
        val library = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(songs, Settings())))
        val player = IosPlayerGraph(library, { null }, IosBooks.store(), IosBooks.chapters(), flowOf(Settings()), own.folder, newNodes = { Silent() }, newPhone = { Quiet }, shareablePlays = {}, tellPlaying = {})
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val port = IosPlayerPort(player, library, scope, IosBooks.store())
        try {
            player.attach(made, flowOf(emptyList()))
            assertTrue(mainUntil(20.seconds) { player.core.ready.value && (!here || saved.fileId in made.files.incoming.value) }, "the queues and the files read")
            before(port)
            val joined = made.scope.async {
                made.camp.received(friend, Message.CampSignal("m1", now(), campId, CampSignalType.INVITE, song = tide, startedAt = now(), join = CampJoin.FREE))
                made.camp.join(campId)
            }
            assertTrue(mainUntil(20.seconds) { joined.isCompleted }, "no answer")
            assertTrue(runBlocking { joined.await() }, "not joined")
            made.scope.launch {
                made.camp.received(friend, Message.CampState("m2", now(), campId, seq = 1, serverMs = now(), positionMs = 0, playing = true, song = tide, hash = "h-tide", autoSend = here, members = listOf(CampMember("Auk", CampMemberState.LISTENING, self = "s-auk"))))
            }
            assertTrue(mainUntil(20.seconds) { made.camp.view.value.phase == CampPhase.LISTENING && port.liveCamp.value == campId }, "${made.camp.view.value}")
            test(made, player, port)
        } finally {
            scope.cancel()
            val closed = player.close()
            assertTrue(mainUntil(20.seconds) { closed.isCompleted }, "the player not closed")
            runBlocking { made.close() }
            own.close()
        }
    }

    @Test
    fun aTapOnASongInACampAsksFirstAndTheCampsSongAndQueueReadAsTheyAreNamed() = inWrensCamp(here = true) { _, _, port ->
        // The library lacks it, so its tags are the ones it came with.
        assertTrue(mainUntil(20.seconds) { port.ui.value?.named?.title == tide.title }, "the Camp's song on: ${port.ui.value?.named} of ${port.book.value.current}")
        assertTrue(mainUntil(20.seconds) { port.queues.value.any { it.camp == campId && it.name.startsWith("Wren's Camp") } }, "${port.queues.value}")

        val tapped = listOf(SongRef("kjb-docs:/Glass Kite.mp3"))
        port.play(tapped, 0, picked)
        assertEquals(tapped, port.campPick.value?.songs)
        assertEquals(SourceKind.CAMP, port.book.value.current?.source?.kind)
    }

    @Test
    fun thePlayAfterThePersonsOnlySongWasTakenOutInACampIsTheCamps() {
        val kite = Song(SongRef("kjb-docs:/Glass Kite.mp3"), "Glass Kite", "Rook Ellery", null, null, 201_000, null, null, null, null, "", null, null, 4, "audio/mpeg")
        inWrensCamp(here = false, listOf(kite), before = { it.play(listOf(kite.ref), 0, picked) }) { made, player, port ->
            assertTrue(mainUntil(20.seconds) { made.camp.view.value.run { filling && "h-tide" in lookedUp } }, "set-up: their own song plays on: ${made.camp.view.value}")
            assertEquals(listOf(kite.ref), port.book.value.current?.items?.map { it.song }, "set-up: it alone")
            player.core.change { book -> book.remove(book.currentId!!, book.current!!.current!!.uid)!!.book }
            assertTrue(mainUntil(5.seconds) { made.camp.view.value.away == StepOut.PAUSED }, "their Pause: ${made.camp.view.value}")
            // A player still asked to play would be back at the follower's next turn.
            assertFalse(mainUntil(2.seconds) { made.camp.view.value.away == null }, "back with no Play of theirs: ${made.camp.view.value}")
            player.setPlayWhenReady(true)
            assertTrue(mainUntil(5.seconds) { made.camp.view.value.away == null }, "the Camp took no Play: ${made.camp.view.value}")
            assertEquals(CampPhase.LISTENING, made.camp.view.value.phase)
        }
    }
}
