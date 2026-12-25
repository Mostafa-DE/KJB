package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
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
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsJson
import app.lyrify.sinceBootNanos
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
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
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlin.time.Clock

/** The screens' player on the iPhone ([IosPlayerPort]) over the real player and Camp, the sound and the phone faked. */
class PlayerPortIosTest {
    /** Counts as rendering once started, and never gets on: no sound card in a test. */
    private class Silent : NodeGraph {
        override fun open(path: String) = SongFormat(48_000, 201 * 48_000L)

        override fun schedule(slot: Int, path: String, fromFrame: Long, done: () -> Unit) = Unit

        override fun play(slot: Int, atNodeFrame: Long?): Long = 0L.also { running = true }

        override fun stop(slot: Int) = Unit

        override fun setGain(slot: Int, gain: Float) = Unit

        override fun setRate(rate: Float, pitch: Float, keepPitch: Boolean) = Unit

        override fun lastRender(slot: Int): Render? = null

        override val pathDelayUs = 0L
        override val ioBufferUs = 0L
        override val nowNs get() = sinceBootNanos()

        override fun start(): Boolean = true.also { running = true }

        override var running = false
            private set

        override fun rest() {
            running = false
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

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun aPlayTappedInKjbThatIosRefusesSaysSoOnce() {
        val own = OwnSettings(library = true)
        // Past onboarding and the tour, with the hint that would take the message's place said.
        own.start(SettingsJson.encode(Settings().let { it.copy(nav = it.nav.copy(setupDone = true, tourSeen = true), playerUi = it.playerUi.copy(recentQueueHintShown = true)) }))
        coverPort = IosCovers
        val offline = OfflineGraph()
        val tide = Song(SongRef("Music/Tide Line.mp3"), "Tide Line", "Kit Calloway", "Harbour Glass", null, 201_000, null, null, null, null, "Music/", null, null, 4_000_000, "audio/mpeg")
        val songs = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(listOf(tide), Settings())))
        val refuses = object : Phone by Quiet {
            override fun activate() = false
        }
        val made = IosPlayerGraph(songs, { null }, IosBooks.store(), IosBooks.chapters(), flowOf(Settings()), own.folder, newNodes = { Silent() }, newPhone = { refuses }, shareablePlays = {}, tellPlaying = {})
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val words = scope.async { queueWords() }
        val port = IosPlayerPort(made, songs, scope, IosBooks.store(), words)
        val said = mutableListOf<ExtrasSaid>()
        scope.launch(Dispatchers.Unconfined) { made.extras.said.collect { said += it } }
        val graph = object : UiGraph by offline {
            override val library = songs
            override val player = port
            override val extras = made.extras
        }
        try {
            assertTrue(mainUntil { made.core.ready.value && words.isCompleted }, "the queues and the words read")
            runComposeUiTest {
                setContent {
                    CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides graph) { IosApp() }
                }
                val row = hasContentDescription("Tide Line, Kit Calloway", substring = true) and SemanticsMatcher("placed on the screen") { it.layoutInfo.isPlaced && !it.boundsInRoot.isEmpty }
                waitFor(row)
                onNode(row).performClick()
                waitFor(hasText("Can't play right now. If you're on a call, try again after it."))
                assertEquals(listOf<ExtrasSaid>(ExtrasSaid.Refused(inCall = false)), said)
                assertEquals(false, made.playing.value)
                runOnUiThread { made.extras.say(ExtrasSaid.Refused(inCall = true)) }
                waitFor(hasText("Can't play right now. Try again after the call."))
            }
        } finally {
            scope.cancel()
            val closed = made.close()
            assertTrue(mainUntil { closed.isCompleted }, "the player not closed")
            offline.close()
            own.close()
        }
    }

    @Test
    fun aTapOnASongInACampAsksFirstAndTheCampsSongAndQueueReadAsTheyAreNamed() {
        val own = OwnSettings(library = true)
        own.start()
        val huddle = own.folder / "huddle"
        val friend = Friend("f1", "Wren", "out-f1", "in-f1", "A".repeat(43) + "=", "A".repeat(43) + "=", "join-f1", addedAt = 1, self = "s-wren", level = Messages.LEVEL)
        val tide = CardSong("Tide Line", "Kit Calloway", "Harbour Glass", 201_000)
        val campId = "Y2FtcC1vbmUtMTIzNDU2Nw"
        fun now() = Clock.System.now().toEpochMilliseconds()
        // Wren sent the Camp's song before: its file is here, and the library has not read it yet.
        val saved = IncomingFile("song-file-tideline-000", friend.id, tide, SongFile("h-tide", "mp3", "song-file-tideline-000", "kjb-huddle.test", 4, 1, 4_000_000_000_000), FileStage.SAVED, saved = "kjb-docs:/Tide Line.mp3")
        FileSystem.SYSTEM.createDirectories(huddle)
        FileSystem.SYSTEM.write(huddle / "huddle.json") { writeUtf8(HuddleJson.encode(HuddleState(name = "Auk", friends = listOf(friend), self = "s-auk"))) }
        FileSystem.SYSTEM.write(huddle / "huddle-files.json") { writeUtf8("""{"incoming":[${Json.encodeToString(IncomingFile.serializer(), saved)}]}""") }
        FileSystem.SYSTEM.write(own.songs / "Tide Line.mp3") { writeUtf8("tide") }
        // In ms with a fraction, as Huddle's own: samples in whole ms can contradict each other when an answer takes far less than one.
        // At this phone's own pace: a date being corrected runs off it, and samples that short contradict each other then too.
        val serverAhead = now() * 1_000_000 - sinceBootNanos()
        val http = HttpPort { request ->
            when {
                request.url.endsWith("/clock") -> {
                    val at = serverAhead + sinceBootNanos()
                    HttpAnswer.Answered(200, emptyMap(), "{\"now\":${at / 1_000_000}.${(at % 1_000_000).toString().padStart(6, '0')}}".encodeToByteArray())
                }
                request.url.endsWith("/messages/send") -> HttpAnswer.Answered(201, emptyMap(), "{}".encodeToByteArray())
                else -> HttpAnswer.Unsent
            }
        }
        val made = IosHuddleGraph(own.folder, own.songs, IosLibraryGraph.graph(), flowOf(Settings()), flowOf(emptyList()), "kjb-huddle.test", "kjb.test", "4.6.0", http, sockets = null)
        val library = MutableStateFlow<LibraryState>(LibraryState.Ready(Library.of(emptyList(), Settings())))
        val player = IosPlayerGraph(library, { null }, IosBooks.store(), IosBooks.chapters(), flowOf(Settings()), own.folder, newNodes = { Silent() }, newPhone = { Quiet }, shareablePlays = {}, tellPlaying = {})
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val port = IosPlayerPort(player, library, scope, IosBooks.store())
        try {
            player.attach(made, flowOf(emptyList()))
            assertTrue(mainUntil { player.core.ready.value && saved.fileId in made.files.incoming.value }, "the queues and the files read")
            val picked = QueueSource(SourceKind.PICKED, "picked", "")
            made.scope.launch {
                made.camp.received(friend, Message.CampSignal("m1", now(), campId, CampSignalType.INVITE, song = tide, startedAt = now(), join = CampJoin.FREE))
                assertTrue(made.camp.join(campId))
                made.camp.received(friend, Message.CampState("m2", now(), campId, seq = 1, serverMs = now(), positionMs = 0, playing = true, song = tide, hash = "h-tide", members = listOf(CampMember("Auk", CampMemberState.LISTENING, self = "s-auk"))))
            }
            assertTrue(mainUntil { made.camp.view.value.phase == CampPhase.LISTENING && port.liveCamp.value == campId }, "${made.camp.view.value}")
            assertTrue(mainUntil { port.ui.value?.song != null }, "the Camp's song on: ${port.book.value.current}")
            assertEquals(tide.title, port.ui.value?.song?.title)
            assertTrue(mainUntil { port.queues.value.any { it.camp == campId && it.name.startsWith("Wren's Camp") } }, "${port.queues.value}")

            val tapped = listOf(SongRef("kjb-docs:/Glass Kite.mp3"))
            port.play(tapped, 0, picked)
            assertEquals(tapped, port.campPick.value?.songs)
            assertEquals(SourceKind.CAMP, port.book.value.current?.source?.kind)
        } finally {
            scope.cancel()
            val closed = player.close()
            assertTrue(mainUntil { closed.isCompleted }, "the player not closed")
            runBlocking { made.close() }
            own.close()
        }
    }
}
