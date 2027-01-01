@file:OptIn(ExperimentalForeignApi::class)

package app.lyrify.player

import app.lyrify.audio.OutputKey
import app.lyrify.audio.OutputKind
import app.lyrify.books.BookChapters
import app.lyrify.books.BookPlace
import app.lyrify.books.BookState
import app.lyrify.books.BookStorage
import app.lyrify.books.BookStore
import app.lyrify.books.FileChapters
import app.lyrify.books.IosBooks
import app.lyrify.books.bookFixtures
import app.lyrify.books.bookSource
import app.lyrify.books.switchAsBook
import app.lyrify.huddle.CampAction
import app.lyrify.huddle.CampFollower
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampStep
import app.lyrify.huddle.CampView
import app.lyrify.huddle.FakeFiles
import app.lyrify.huddle.StepOut
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.SongPicture
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.PlaybackSettings
import app.lyrify.settings.RememberPlace
import app.lyrify.settings.Settings
import app.lyrify.sinceBootNanos
import app.lyrify.stats.PlayEnd
import app.lyrify.stats.PlayEvent
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Source
import platform.AVFAudio.AVAudioEngineConfigurationChangeNotification
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionOptionKey
import platform.AVFAudio.AVAudioSessionInterruptionOptionShouldResume
import platform.AVFAudio.AVAudioSessionInterruptionReasonAppWasSuspended
import platform.AVFAudio.AVAudioSessionInterruptionReasonDefault
import platform.AVFAudio.AVAudioSessionInterruptionReasonKey
import platform.AVFAudio.AVAudioSessionInterruptionReasonRouteDisconnected
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeEnded
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionMediaServicesWereResetNotification
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonNoSuitableRouteForCategory
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOldDeviceUnavailable
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOverride
import platform.AVFAudio.AVAudioSessionRouteChangeReasonUnknown
import platform.AVFAudio.IOBufferDuration
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSThread
import platform.MediaPlayer.MPMediaItemArtwork
import platform.MediaPlayer.MPMediaItemPropertyAlbumTitle
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyArtwork
import platform.MediaPlayer.MPMediaItemPropertyPlaybackDuration
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoPropertyDefaultPlaybackRate
import platform.MediaPlayer.MPNowPlayingInfoPropertyElapsedPlaybackTime
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.MediaPlayer.MPRemoteCommand
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandHandlerStatus
import platform.MediaPlayer.MPRemoteCommandHandlerStatusCommandFailed
import platform.MediaPlayer.MPRemoteCommandHandlerStatusNoActionableNowPlayingItem
import platform.MediaPlayer.MPRemoteCommandHandlerStatusNoSuchContent
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIGraphicsImageRendererFormat
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.posix.QOS_CLASS_UTILITY
import platform.posix.chmod
import platform.posix.usleep
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** The iPhone's player end to end: the queue's book on storage, the bridge, the engine and [AvNodeGraph], rendered by hand. On CI only. */
class PlayerGraphIosTest {
    private var folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-player-graph-${Random.nextLong().toULong()}"
    private var songs = listOf("first-48-mono.wav", "second-44-stereo.wav").map { song("Music/$it") }
    private var output = OfflineOutput()
    private val camp = FakeCamp()
    private val library = MutableStateFlow<LibraryState>(LibraryState.Loading)
    private val settings = MutableStateFlow(Settings())
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private var keptBooks = BookState()
    private val books by lazy {
        BookStore(
            object : BookStorage {
                override suspend fun load() = if (locked) throw IOException("not permitted") else keptBooks

                override suspend fun save(state: BookState) = true
            },
            scope,
        )
    }

    /** The player is made with KJB in front. */
    private var front = true

    /** The session and the task as KJB asks for them, in order. */
    private val asked = mutableListOf<String>()
    private var expired: () -> Unit = {}

    /** The phone as before its first unlock: no file of the queues, the songs or the books can be read. */
    private var locked = false

    /** The output the session tells. */
    private var route = OutputKey(OutputKind.WIRED)

    /** Another app's sound, or a call's, plays. */
    private var others = false

    /** Whether each question for [route] came on the main thread. */
    private val routeAskedOnMain = mutableListOf<Boolean>()

    /** Whether each task began on the main thread. */
    private val tasksOnMain = mutableListOf<Boolean>()

    /** Whether the graph's dones reach the engine. */
    private var dones = true
    private var player: IosPlayerGraph? = null

    /** What friends sharing heard of the player's plays. */
    private val heard = mutableListOf<PlayEvent>()

    /** What Huddle's song files were told of the player's sound. */
    private val told = MutableStateFlow(emptyList<Boolean>())

    /** They were told off the main thread. */
    private val toldElsewhere = MutableStateFlow(false)

    /** Another thread is slow: a telling there waits. */
    private val held = MutableStateFlow(false)

    /** Each start asked of the graph. */
    private val plays = mutableListOf<Pair<Int, Long?>>()

    /** When the engine looked at the graph's renders: each tick does, a few times at once. */
    private val looks = mutableListOf<TimeSource.Monotonic.ValueTimeMark>()
    private lateinit var nodes: NodeGraph

    /** Where the graph's clock stands still, and whether the engine asked it since: a tick with no sound yet does, and each song's start. */
    private var stillAt: Long? = null
    private var clockAsked = false

    /** What each of iOS's buttons does now, for a test to press. */
    private val pressed = mutableMapOf<MPRemoteCommand, (Double?) -> MPRemoteCommandHandlerStatus>()

    /** The buttons that got a second listener: iOS would call both. */
    private val twice = mutableListOf<MPRemoteCommand>()

    /** iOS gives KJB no sound. */
    private var refuses = false

    /** When each read of a cover for the lock screen of [beside] began, once it is over, and whether the cover could be read. */
    private val asks = MutableStateFlow(emptyList<Pair<TimeSource.Monotonic.ValueTimeMark, Boolean>>())

    /** A picture of 300 x 150. */
    private val jpeg by lazy { UIGraphicsImageRenderer(CGSizeMake(300.0, 150.0), UIGraphicsImageRendererFormat().apply { scale = 1.0 }).JPEGDataWithCompressionQuality(0.9) { }.let { checkNotNull(it.bytes).readBytes(it.length.toInt()) } }

    /** Whether the graph starts for a Play. */
    private var starts = true

    /** iOS stops the engine once the next song is scheduled, before it is asked to play. */
    private var stopsScheduled = false

    private fun file(path: String): Path? = path.substringAfterLast('/').let { if (it.startsWith("long")) longSong(folder / "songs", it) else if (it == "gone.wav") null else if (it.endsWith(".m4b")) m4b(it) else if (it == "kelp.mp3") tagged.takeUnless { away } else fixture(it) }

    /** The song with a cover has no file yet. */
    private var away = false

    /** A song with a cover. */
    private val tagged: Path get() = fixture("first-44-mono.mp3").parent!! / "../../../../../app/src/androidTest/assets/tags/kelp-lighthouse-v24-ape.mp3"

    /** The fixtures' tone as AAC, under [name]. */
    private fun m4b(name: String) = (folder / "songs" / name).also {
        FileSystem.SYSTEM.createDirectories(folder / "songs")
        FileSystem.SYSTEM.copy(fixture("first-44-mono.m4a"), it)
    }

    private class FakeCamp : PlayerCamp {
        override val view = MutableStateFlow(CampView())
        override val liveCamp = MutableStateFlow<String?>(null)
        override var following = false
        override var paused = false

        /** What the Camp was asked to take, and whether it does. */
        val taps = mutableListOf<Pair<CampAction, Long?>>()
        var takes = false
        var stirs = 0

        override fun tap(action: CampAction, toMs: Long?): Boolean = takes.also { taps += action to toMs }

        override fun stir() {
            stirs++
        }

        override var holds = false
        override val spareMs = PhoneStates.TASK_SPARE_MS

        override fun front(on: Boolean) = Unit

        override fun rerouted() = Unit

        override fun start(): Boolean = false

        override fun stop() = Unit

        override suspend fun lastJobs() = Unit
    }

    private inner class FakePhone : Phone {
        override val output: OutputKey get() = route.also { routeAskedOnMain += NSThread.isMainThread }
        override val taskLeftMs = 30_000L
        override val othersSound: Boolean get() = others

        override fun activate(): Boolean = !refuses.also { asked += "activate" }

        override fun deactivate() {
            asked += "deactivate, engine running ${this@PlayerGraphIosTest.output.engine.running}"
        }

        override fun beginTask() {
            tasksOnMain += NSThread.isMainThread
            asked += "task begins"
        }

        override fun endTask() {
            asked += "task ends"
        }
    }

    /** iOS posts [name], from a thread of its own or as here on the main one. */
    private fun post(name: String?, vararg info: Pair<String?, ULong>) =
        NSNotificationCenter.defaultCenter.postNotificationName(name!!, null, info.associate { (key, value) -> key to NSNumber(unsignedLongLong = value) })

    private fun pump(within: Duration = 1.seconds) = mainUntil(within, turns = 0, each = { output.render() }) { false }

    private fun player(read: Boolean = true, attached: Boolean = true, books: BookStore = this.books): IosPlayerGraph {
        library.value = if (read) LibraryState.Ready(Library.of(songs, Settings())) else LibraryState.Loading
        return IosPlayerGraph(
            library,
            { file(it.path) },
            books,
            BookChapters(books, FileChapters(fileOf = { bookFixtures() / "lantern-both.m4b" }), scope),
            settings,
            folder,
            object : ForwardingFileSystem(FileSystem.SYSTEM) {
                override fun source(file: Path): Source = if (locked) throw IOException("not permitted") else super.source(file)
            },
            {
                output = OfflineOutput()
                val graph = AvNodeGraph(::file, output.engine, output::render1)
                object : NodeGraph by graph {
                    override val nowNs: Long get() = stillAt?.also { clockAsked = true } ?: graph.nowNs

                    override fun play(slot: Int, atNodeFrame: Long?): Long = if (starts) graph.play(slot, atNodeFrame).also { plays += slot to atNodeFrame } else 0

                    override fun lastRender(slot: Int): Render? = graph.lastRender(slot).also { looks += TimeSource.Monotonic.markNow() }

                    override fun schedule(slot: Int, path: String, fromFrame: Long, done: () -> Unit) {
                        graph.schedule(slot, path, fromFrame) { if (dones) done() }
                        if (stopsScheduled) output.engine.stop()
                        stopsScheduled = false
                    }
                }.also { nodes = it }
            },
            newPhone = { told ->
                expired = told
                FakePhone()
            },
            front = front,
            shareablePlays = { heard += it },
            tellPlaying = { plays ->
                if (!NSThread.isMainThread) {
                    toldElsewhere.value = true
                    runBlocking { held.first { !it } }
                }
                told.update { it + plays }
            },
            listen = { button, does ->
                { pressed.remove(button); Unit }.also {
                    if (button in pressed) twice += button
                    pressed[button] = does
                }
            },
        ).also {
            player = it
            if (attached) it.attach(camp)
        }
    }

    /** Rendered and the main queue run till [done]. */
    private fun until(what: String, within: Duration = 10.seconds, done: () -> Boolean) = assertTrue(mainUntil(within, each = { output.render() }, done = done), "not $what: loaded ${player?.engine?.loaded}, on ${player?.engine?.index}")

    private fun closed() {
        val work = player?.close() ?: return
        player = null
        assertTrue(mainUntil { work.isCompleted }, "not closed")
        output.engine.stop()
    }

    private fun IosPlayerGraph.playAll() {
        core.switch(Move.START) { it.play(songs.map { song -> song.ref }, 0, QueueSource(SourceKind.PICKED, "picked", ""), 1) }
        until("loaded") { engine.loaded.size == songs.size }
        setPlayWhenReady(true)
    }

    /** The place `playback.json` holds; null before there is one. */
    private fun storedMs(): Long? = (folder / "playback.json").takeIf(FileSystem.SYSTEM::exists)?.let { PlaybackJson.decode(FileSystem.SYSTEM.read(it) { readUtf8() })?.positionMs }

    @AfterTest
    fun close() {
        held.value = false
        closed()
        scope.cancel()
        FileSystem.SYSTEM.deleteRecursively(folder)
    }

    @Test
    fun `the queue's end parks at the first song but for a Camp's follower`() {
        val alone = player()
        alone.playAll()
        until("parked") { !alone.engine.playWhenReady }
        assertEquals(0 to 0L, alone.engine.index to alone.engine.positionMs)
        assertEquals(0, alone.core.book.value.current?.index)
        until("told it stopped") { !alone.playing.value }
        closed()
        FileSystem.SYSTEM.deleteRecursively(folder)

        camp.following = true
        // Long enough for a tick to tell it playing: two songs of 0.3 s may both be rendered before one.
        songs = listOf(songs[0], song("Music/long-44100-1.wav"))
        val member = player()
        member.playAll()
        until("at the last song") { member.engine.index == 1 && member.playing.value }
        until("ended") { !member.playing.value }
        assertEquals(true to 1, member.engine.playWhenReady to member.engine.index)
    }

    @Test
    fun `Repeat all goes round to the first song and Repeat off ends the queue after it`() {
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.core.setRepeat(Repeat.ALL)
        player.playAll()
        until("in the second song") { player.engine.index == 1 }
        until("round at the first") { player.engine.index == 0 }
        assertTrue(player.engine.playWhenReady)
        player.core.setRepeat(Repeat.OFF)
        until("parked") { !player.engine.playWhenReady }
        assertEquals(0 to 0L, player.engine.index to player.engine.positionMs)
    }

    @Test
    fun `Huddle's song files are told each time the sound starts and stops`() {
        songs = listOf("long-48000-0.wav", "long-44100-1.wav").map { song("Music/$it") }
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.playAll()
        until("told it plays") { told.value.lastOrNull() == true }
        player.next()
        until("in the next song") { player.transport.value.let { it.uid == player.uids()[1] && it.positionMs > 0 } }
        player.setPlayWhenReady(false)
        until("told it stopped") { told.value.lastOrNull() == false }
        assertEquals(listOf(false, true, false), told.value)
    }

    @Test
    fun `a stop is told to Huddle's song files on the main thread as the last sound is out`() {
        // Huddle may look in what the main queue runs next whether KJB may be stopped (finishParts, Share.begin). TEST CHANGED
        // with the Camp's glue: what keeps KJB running is the graph, also silent in a Camp, not a song that plays.
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.playAll()
        until("told it plays") { told.value.lastOrNull() == true }
        held.value = true
        player.setPlayWhenReady(false)
        assertEquals(true to true, output.engine.running to told.value.last(), "told a stop before the last sound is out")
        until("resting") { !output.engine.running }
        assertEquals(false to false, toldElsewhere.value to told.value.last(), "told off the main thread, or not as it rests")
    }

    /** Two songs of 8 s playing, 2 s into the first. */
    private fun twoSecondsIn(): IosPlayerGraph {
        songs = listOf("long-48000-0.wav", "long-44100-1.wav").map { song("Music/$it") }
        return player().also { player ->
            until("the queues read") { player.core.ready.value }
            player.playAll()
            until("2 s in") { player.playing.value && player.engine.positionMs >= 2_000 }
        }
    }

    @Test
    fun `friends sharing hears a Next where the song was left and the next song at once as playing and then the pause`() {
        val player = twoSecondsIn()
        player.next()
        val started = heard.filterIsInstance<PlayEvent.Started>()
        assertEquals(songs.map { it.ref to it.durationMs }, started.map { it.song to it.durationMs })
        val (first, second) = started
        val left = heard.filterIsInstance<PlayEvent.Ended>().single()
        assertTrue(left.playId == first.playId && left.positionMs >= 2_000 && left.how != PlayEnd.FINISHED, "$left")
        until("in the next song") { player.transport.value.let { it.uid == player.uids()[1] && it.positionMs > 0 } }
        assertEquals(emptyList(), heard.filter { it is PlayEvent.Position && it.playId == second.playId && !it.playing }, "a pause nobody made")
        player.setPlayWhenReady(false)
        until("told it stopped") { !player.playing.value }
        assertEquals(false, (heard.last() as PlayEvent.Position).playing)
    }

    @Test
    fun `friends sharing hears a seek and where the song was as another queue is played`() {
        val player = twoSecondsIn()
        player.seekTo(5_000)
        assertEquals(5_000, (heard.lastOrNull() as? PlayEvent.Seeked)?.toMs, "the last heard is ${heard.lastOrNull()}")
        until("6 s in") { player.engine.positionMs >= 6_000 }
        player.core.switch(Move.START) { it.play(listOf(songs[1].ref), 0, QueueSource(SourceKind.PICKED, "other", ""), 2) }
        until("the other queue") { player.engine.loaded.size == 1 }
        val left = heard.filterIsInstance<PlayEvent.Ended>().single()
        assertTrue(left.positionMs >= 6_000, "$left")
    }

    @Test
    fun `friends sharing hears where the song is every few seconds while it plays`() {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.core.setRepeat(Repeat.ONE)
        player.playAll()
        // A lap says it plays once, at its start, and the first play once, as its sound begins.
        until("told where it is", within = 30.seconds) { heard.filter { it is PlayEvent.Position && it.playing }.groupBy { it.playId }.any { (_, plays) -> plays.size > 1 } }
    }

    @Test
    fun `friends sharing hears the queue's end and its only song played again as a play of its own`() {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.playAll()
        until("told it plays") { player.playing.value }
        until("parked") { !player.engine.playWhenReady && !player.playing.value }
        assertEquals(listOf(PlayEnd.FINISHED), heard.filterIsInstance<PlayEvent.Ended>().map { it.how })
        player.setPlayWhenReady(true)
        until("told it plays again") { player.playing.value }
        val started = heard.filterIsInstance<PlayEvent.Started>()
        assertEquals(2, started.map { it.playId }.distinct().size, "$started")
        val again = started.last()
        assertEquals(again.playId to true, (heard.last() as PlayEvent.Position).let { it.playId to it.playing })
    }

    @Test
    fun `friends sharing hears only where the song is of a Next and a seek the Camp takes but each song its follower puts on also the same one again`() {
        val player = twoSecondsIn()
        camp.following = true
        camp.takes = true
        val before = heard.size
        player.next()
        player.previous()
        player.seekTo(7_000)
        assertEquals(heard.take(1), heard.filter { it !is PlayEvent.Position }, "told though the player stayed")
        assertEquals(listOf(true, true), heard.drop(before).map { (it as? PlayEvent.Position)?.playing }, "told more than that it still plays")

        // The follower's own hands: the Camp's next song put on, the last there and near its end.
        val side = object : CampSide {
            override val files = FakeFiles()

            override suspend fun played() = Unit

            override suspend fun paused() = Unit

            override suspend fun stepOut(why: StepOut) = false

            override fun filling(on: Boolean) = Unit

            override suspend fun decoded(hash: String, durationMs: Long) = Unit

            override fun prepares(ms: Long, seekMs: Long) = Unit

            override fun chose(path: String) = true
        }
        val hands = SlotFollow(player.engine, player.core, player.states, side, CampFollower { nodes.nowNs }, scope, player.states::campPlay, player.states::campPause, speed = {}, following = {}, nowMs = { nodes.nowNs / 1_000_000 })
        val source = QueueSource(SourceKind.CAMP, "camp-1", "Wren")
        hands.apply(CampMoves(step = CampStep(play = songs[1].ref, seekTo = 7_000), source = source, pauseAtEnd = true, following = true), hosting = false)
        until("the Camp's song ended") { (heard.lastOrNull { it is PlayEvent.Ended } as? PlayEvent.Ended)?.how == PlayEnd.FINISHED }
        assertEquals(listOf(songs[0].ref, songs[1].ref), heard.filterIsInstance<PlayEvent.Started>().map { it.song }, "a play begun by the queue's end")

        // The same one again: a seek, then a Play.
        hands.apply(CampMoves(step = CampStep(seekTo = 1_000), source = source, pauseAtEnd = true, following = true), hosting = false)
        until("told it plays again") { (heard.last() as? PlayEvent.Position)?.playing == true }
        val started = heard.filterIsInstance<PlayEvent.Started>()
        assertEquals(listOf(songs[0].ref, songs[1].ref, songs[1].ref), started.map { it.song })
        val again = heard.filterIsInstance<PlayEvent.Position>().filter { it.playId == started.last().playId }
        assertEquals(1_000L, again.first().positionMs, "told where it goes on, not where it ended")
    }

    @Test
    fun `friends sharing never hears of a book`() {
        songs = listOf(song("Stories/Quiet Orchard.m4b", durationMs = 300), song("Music/long-48000-0.wav"))
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.playAll()
        until("in the song after it") { player.engine.index == 1 && player.playing.value }
        assertEquals(setOf(songs[1].ref), heard.map { it.song }.toSet())
    }

    private fun IosPlayerGraph.uids() = core.book.value.current!!.items.map { it.uid }

    @Test
    fun `the screens hear the song and its place and Next and Previous go round as on Android`() {
        songs = listOf("long-48000-0.wav", "long-44100-1.wav").map { song("Music/$it") }
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.playAll()
        until("told it plays") { player.transport.value.playing }
        assertEquals(player.uids()[0], player.transport.value.uid)
        player.seekTo(4_000)
        assertEquals(true to 4_000L, player.transport.value.let { it.playing to it.positionMs })
        player.previous()
        assertEquals(player.uids()[0] to 0L, player.transport.value.let { it.uid to it.positionMs })
        player.next()
        assertEquals(player.uids()[1], player.transport.value.uid)
        assertEquals(1, player.core.book.value.current?.index)
        player.next()
        assertEquals(player.uids()[0], player.transport.value.uid)
        player.setPlayWhenReady(false)
        assertEquals(false, player.transport.value.playing)
    }

    /** [start], then a tick with nothing rendered. The graph's clock stands still: on a slow Mac too the start has not failed. */
    private fun IosPlayerGraph.tickedBeforeSound(start: () -> Unit) {
        stillAt = nodes.nowNs
        try {
            start()
            clockAsked = false
            assertTrue(mainUntil(turns = 0) { clockAsked || !transport.value.playing }, "no tick")
            assertTrue(transport.value.playing, "told a stop before the sound")
            // The start may be more than a second old by the real clock: no tick comes before this sound.
            this@PlayerGraphIosTest.output.render(4)
        } finally {
            stillAt = null
        }
    }

    @Test
    fun `a live Camp is asked first for Next and Previous and a seek and only what it leaves moves this player`() {
        songs = listOf("long-48000-0.wav", "long-44100-1.wav").map { song("Music/$it") }
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.playAll()
        until("told it plays") { player.transport.value.playing }
        camp.takes = true
        player.next()
        player.previous()
        player.seekTo(60_000)
        assertEquals(listOf(CampAction.NEXT to null, CampAction.PREVIOUS to null, CampAction.SEEK to 60_000L), camp.taps)
        assertEquals(0, player.engine.index)
        assertTrue(player.engine.positionMs < 30_000, "at ${player.engine.positionMs}")
        camp.takes = false
        player.next()
        assertEquals(1, player.engine.index)
        player.seekTo(4_000)
        assertEquals(4_000L, player.engine.positionMs)
        player.previous()
        assertEquals(0L, player.engine.positionMs)
    }

    @Test
    fun `Next Previous and a seek are the phone's own till its Camp comes to the player and the Camp's after`() {
        songs = listOf("long-48000-0.wav", "long-44100-1.wav").map { song("Music/$it") }
        camp.takes = true
        val player = player(attached = false)
        until("the queues read") { player.core.ready.value }
        player.playAll()
        until("told it plays") { player.transport.value.playing }
        player.next()
        assertEquals(1, player.engine.index)
        player.previous()
        assertEquals(0, player.engine.index)
        player.seekTo(4_000)
        assertEquals(4_000L, player.engine.positionMs)
        assertEquals(emptyList(), camp.taps)

        player.attach(camp)
        player.next()
        assertEquals(listOf<Pair<CampAction, Long?>>(CampAction.NEXT to null), camp.taps)
        assertEquals(0, player.engine.index)
        camp.takes = false
        val stirs = camp.stirs
        player.next()
        assertTrue(camp.stirs > stirs, "the Camp's follower steps as a song starts")
    }

    @Test
    fun `a live Camp's held start reads as playing and a Pause in it is told`() {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.core.switch(Move.START) { it.play(songs.map { song -> song.ref }, 0, QueueSource(SourceKind.PICKED, "picked", ""), 1) }
        until("loaded") { player.engine.loaded.size == 1 }
        assertTrue(player.states.campPlay { player.engine.campHold(true) })
        until("told as playing") { player.transport.value.playing }
        assertTrue(player.engine.campHolding)
        val stirs = camp.stirs
        player.setPlayWhenReady(false)
        assertFalse(player.transport.value.playing)
        assertTrue(camp.stirs > stirs, "the Camp's follower steps at once")
    }

    @Test
    fun `a call in a live Camp's held start reads as not playing also once the start is let go in it`() {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.core.switch(Move.START) { it.play(songs.map { song -> song.ref }, 0, QueueSource(SourceKind.PICKED, "picked", ""), 1) }
        until("loaded") { player.engine.loaded.size == 1 }
        assertTrue(player.states.campPlay { player.engine.campHold(true) })
        until("told as playing") { player.transport.value.playing }
        post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeBegan)
        until("held") { player.states.suppressed }
        output.engine.stop()
        until("told as stopped") { !player.transport.value.playing }
        player.engine.campHold(false)
        pump()
        assertFalse(player.transport.value.playing)
    }

    @Test
    fun `a live Camp's follower steps at once as the sound comes back and as the queue goes and as a song cannot be read`() {
        val player = playingPast(1_000)
        val missed = mutableListOf<String>()
        fun steps(what: String, does: () -> Unit) {
            val stirs = camp.stirs
            does()
            if (camp.stirs == stirs) missed += what
        }
        player.setPlayWhenReady(false)
        steps("heard again") {
            player.setPlayWhenReady(true)
            until("heard again") { player.playing.value }
        }
        player.setPlayWhenReady(false)
        steps("the queue gone") {
            player.core.change { book -> book.removeUids(book.currentId!!, book.current!!.items.map { it.uid }) }
            until("empty") { player.engine.loaded.isEmpty() }
        }
        songs = listOf(song("Music/gone.wav"))
        library.value = LibraryState.Ready(Library.of(songs, Settings()))
        player.core.switch(Move.START) { it.play(songs.map { song -> song.ref }, 0, QueueSource(SourceKind.PICKED, "picked", ""), 1) }
        until("loaded") { player.engine.loaded.size == 1 }
        steps("a song not to be read") { player.setPlayWhenReady(true) }
        assertEquals(emptyList(), missed)
    }

    @Test
    fun `the copy of a Camp's queue is the Camp's to change till the member listens on their own and theirs from then on`() {
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.names = { book -> book.queues.associate { it.id to "Wren's Camp" } }
        camp.view.value = CampView(CampPhase.LISTENING, "camp-1")
        player.core.campWrite { it.play(songs.map { song -> song.ref }, 0, QueueSource(SourceKind.CAMP, "camp-1", "Wren"), 1) }
        val copy = checkNotNull(player.core.book.value.current)
        fun takeOut() = player.core.change { it.removeUids(copy.id, listOf(copy.items[1].uid)) }
        assertFalse(takeOut())
        assertEquals(copy.items, player.core.book.value.current?.items)

        camp.view.value = CampView(CampPhase.STEPPED_OUT, "camp-1", away = StepOut.OWN)
        assertTrue(takeOut())
        val own = checkNotNull(player.core.book.value.current)
        assertEquals(Triple(1, SourceKind.PICKED, "Wren's Camp"), Triple(own.items.size, own.source.kind, own.name))
    }

    @Test
    fun `a place told before its sound is out is told again once it is`() {
        songs = listOf("long-48000-0.wav", "long-44100-1.wav").map { song("Music/$it") }
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.playAll()
        until("told it plays") { player.transport.value.playing }
        player.tickedBeforeSound {
            player.seekTo(4_000)
            assertEquals(4_000L, player.transport.value.positionMs)
        }
        until("told where the sound is") { player.transport.value.positionMs > 4_000 }
        player.tickedBeforeSound {
            player.next()
            assertEquals(0L, player.transport.value.positionMs)
        }
        until("told where the next song's sound is") { player.transport.value.let { it.uid == player.uids()[1] && it.positionMs > 0 } }
    }

    @Test
    fun `a Play before the tick that would tell a stopped engine gives the place it goes on from`() {
        val player = playingPast(2_000)
        output.engine.stop()
        player.setPlayWhenReady(true)
        val at = player.engine.positionMs
        assertTrue(at > 2_000, "from $at ms")
        assertEquals(true to at, player.transport.value.let { it.playing to it.positionMs })
        until("told where the sound is") { player.transport.value.positionMs > at }
    }

    @Test
    fun `Next and Previous move on in a live Camp's queue`() {
        val player = player()
        until("the queues read") { player.core.ready.value }
        camp.liveCamp.value = "camp-1"
        player.core.switch { it.play(songs.map { song -> song.ref }, 0, QueueSource(SourceKind.CAMP, "camp-1", "Wren"), 1) }
        until("loaded") { player.engine.loaded.size == songs.size }
        player.next()
        assertEquals(1, player.engine.index)
        player.previous()
        assertEquals(0, player.engine.index)
    }

    @Test
    fun `each library read gives the saved queues and the kept places a moved song's new path and a new player reads them`() {
        songs = listOf(song("Music/first-48-mono.wav", id = 1))
        val player = player()
        until("the queues and places read") { player.core.ready.value && player.extras.ready.value }
        player.core.edit { book -> book.newQueue("Car", songs.map { it.ref }, QueueSource(SourceKind.PICKED, "picked", ""), 1)!!.book to Unit }
        player.extras.change { it.withPlace(songs[0].ref, 1_500) }
        songs = listOf(song("Music/Archive/first-48-mono.wav", id = 1))
        library.value = LibraryState.Ready(Library.of(songs, Settings()))
        until("the queue follows") { player.core.book.value.queues.single().items.single().song.path == songs[0].path }
        val places = mapOf(songs[0].path to 1_500L)
        until("the place follows") { player.extras.state.value.places == places }
        val file = folder / "datastore" / "song-state.json"
        until("the place stored") { FileSystem.SYSTEM.exists(file) && "Archive" in FileSystem.SYSTEM.read(file) { readUtf8() } }
        closed()
        val next = player()
        until("read again") { next.extras.ready.value }
        assertEquals(places, next.extras.state.value.places)
    }

    @Test
    fun `a queue started over another is loaded before its Play sounds`() {
        songs = listOf("long-48000-0.wav", "long-44100-1.wav").map { song("Music/$it") }
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.playAll()
        until("told it plays") { player.playing.value }
        // Main.immediate, begun on the main thread outside any coroutine, runs this in an event loop: what the switch wakes there
        // (the graph's own load) waits till this ends. Not so after a delay in here, when a dispatch would run the rest.
        val loaded = mutableListOf<List<Long>>()
        CoroutineScope(Dispatchers.Main.immediate).launch {
            loaded.add(player.engine.loaded)
            player.core.switch { it.play(listOf(songs[1].ref), 0, QueueSource(SourceKind.PICKED, "other", ""), 2) }
            loaded.add(player.engine.loaded)
            player.setPlayWhenReady(true)
            loaded.add(player.engine.loaded)
        }
        assertEquals(loaded[0], loaded[1], "loaded before its Play")
        assertEquals(player.uids(), loaded[2])
    }

    @Test
    fun `a book has no Next and no Previous`() {
        val player = player()
        until("the queues read") { player.core.ready.value }
        songs = List(3) { song("Audiobooks/Quiet Orchard/$it/first-48-mono.wav") }
        library.value = LibraryState.Ready(Library.of(songs, Settings()))
        player.core.switch { it.play(songs.map { song -> song.ref }, 1, QueueSource(SourceKind.BOOK, "book", "Quiet Orchard"), 1) }
        until("loaded") { player.engine.loaded.size == songs.size }
        player.next()
        assertEquals(1, player.engine.index)
        player.previous()
        assertEquals(1, player.engine.index)
    }

    @Test
    fun `a speed set is the sound's and the screens hear it with the song's length`() {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = player()
        until("the queues and the extras read") { player.core.ready.value && player.extras.ready.value }
        player.extras.change { it.withSpeed(null) { Speed(1.5f) } }
        player.playAll()
        until("told it plays") { player.playing.value }
        assertEquals(1.5f to 8_100L, player.transport.value.let { it.speed to it.durationMs })
        until("parked") { !player.engine.playWhenReady }
        output.render(12)
        assertEquals(388_800 / 1.5, output.span.count().toDouble(), 3_000.0, output.heard())
    }

    @Test
    fun `the sleep timer's last song ends and the next one waits at its start`() {
        songs = listOf("long-48000-0.wav", "long-44100-1.wav").map { song("Music/$it") }
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.extras.sleep.value = sleepAfter(1)
        player.playAll()
        until("asleep") { player.extras.sleep.value == null }
        assertEquals(Triple(false, 1, 0L), Triple(player.engine.playWhenReady, player.engine.index, player.engine.positionMs))
        assertEquals(PausedBy.USER, player.states.pausedFor)
    }

    @Test
    fun `a pause in the sleep timer's fade holds the volume and the screens keep the song's length`() {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.extras.sleep.value = sleepAfter(1)
        player.playAll()
        until("fading") { player.playing.value && player.engine.volume < 0.2f }
        val faded = player.engine.volume
        player.setPlayWhenReady(false)
        assertEquals(faded, player.engine.volume, "moved by the pause")
        // The fade steps once more, to the place paused at, which may read a sample before the one of its last step.
        val held = sleepFadeVolume(8_100 - player.engine.positionMs)
        until("at the paused place's volume") { player.engine.volume == held }
        pump()
        assertEquals(held, player.engine.volume)
        assertEquals(8_100L, player.transport.value.durationMs)
        assertEquals(PausedBy.USER, player.states.pausedFor)
        player.setPlayWhenReady(true)
        var loudest = player.engine.volume
        until("playing again") {
            loudest = maxOf(loudest, player.engine.volume)
            player.playing.value
        }
        assertTrue(loudest <= held, "paused at $held, back at $loudest")
        assertEquals(8_100L, player.transport.value.durationMs)
    }

    @Test
    fun `a sleep timer ends as the player closes`() {
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.extras.sleep.value = sleepAfter(5)
        pump(100.milliseconds)
        assertNotNull(player.extras.sleep.value)
        closed()
        assertEquals(null, player.extras.sleep.value)
    }

    @Test
    fun `a timer by songs ends when the song playing leaves the queue with none after it`() {
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.core.switch(Move.START) { it.play(songs.map { song -> song.ref }, 1, QueueSource(SourceKind.PICKED, "picked", ""), 1) }
        until("loaded") { player.engine.loaded.size == songs.size }
        player.extras.sleep.value = sleepAfter(5)
        player.setPlayWhenReady(true)
        player.core.change { it.removeUids(it.currentId!!, listOf(player.uids()[1])) }
        until("the timer over") { player.extras.sleep.value == null }
        assertEquals(false, player.engine.playWhenReady)
    }

    @Test
    fun `a song left past five seconds goes on from there where the settings remember every song`() {
        settings.value = Settings(playback = PlaybackSettings(rememberPlace = RememberPlace.ALL_SONGS))
        songs = listOf("long-48000-0.wav", "long-44100-1.wav").map { song("Music/$it") }
        val player = player()
        until("the queues and the extras read") { player.core.ready.value && player.extras.ready.value }
        player.playAll()
        until("past 5 s") { player.playing.value && player.engine.positionMs > 5_200 }
        player.setPlayWhenReady(false)
        val at = player.engine.positionMs
        assertEquals(at, player.extras.state.value.places[songs[0].path])
        player.next()
        assertEquals(1 to 0L, player.engine.index to player.engine.positionMs)
        player.previous()
        assertEquals(player.uids()[0] to at, player.transport.value.let { it.uid to it.positionMs })
    }

    @Test
    fun `a book plays at its own speed and a pause keeps its place`() {
        songs = listOf("long-48000-0.wav", "long-44100-1.wav").map { song("Audiobooks/Quiet Orchard/$it", album = "Quiet Orchard") }
        val player = player()
        until("the queues and the books read") { player.core.ready.value && books.ready.value }
        val book = (library.value as LibraryState.Ready).library.books.single()
        books.change { it.withSpeed(book, Speed(1.25f)) }
        player.core.switch(Move.START) { it.play(book.parts.map { part -> part.ref }, 1, bookSource(book), 1) }
        until("loaded") { player.engine.loaded.size == 2 }
        player.setPlayWhenReady(true)
        until("past 1 s") { player.playing.value && player.engine.positionMs > 1_000 }
        assertEquals(1.25f, player.transport.value.speed)
        player.setPlayWhenReady(false)
        assertEquals(BookPlace(1, player.engine.positionMs), books.state.value.placeOf(book))
    }

    @Test
    fun `an m4b tapped in a list sounds and goes on from its kept place after music`() {
        // As the iPhone's screens start one ([IosPlayerPort]) from a list: Huddle's, a playlist or a queue.
        val music = songs
        songs = music + song("Stories/Quiet Orchard.m4b", durationMs = 300)
        val player = player()
        until("the queues and the books read") { player.core.ready.value && books.ready.value }
        val read = (library.value as LibraryState.Ready).library
        val book = read.books.single()
        fun tap(at: Int) {
            assertTrue(player.core.switchAsBook({ read }, books) { it.play(listOf(songs[at].ref), 0, SongsTabSource, 1) })
            until("song $at loaded") { player.engine.loaded == player.uids() }
        }

        tap(music.size)
        player.setPlayWhenReady(true)
        until("started") { plays.isNotEmpty() }
        // Paused with nothing more rendered, so the place is this one and not the end of so short a book.
        player.seekTo(200)
        player.setPlayWhenReady(false)
        assertEquals(BookPlace(0, 200), books.state.value.placeOf(book))

        // The file made up is 300 ms, within its first chapter.
        until("its chapters read") { books.state.value.entryOf(book)?.chapters?.map { it.title } == listOf("Chapter One") }

        tap(0)
        assertEquals(0L, player.engine.positionMs)
        tap(music.size)
        assertEquals(bookSource(book), player.core.book.value.current?.source)
        assertEquals(200L, player.engine.positionMs)
    }

    @Test
    fun `a book started before the first unlock goes to its kept place after it also past a part that cannot be played`() {
        songs = listOf("gone.wav", "long-44100-1.wav", "long-48000-2.wav").map { song("Audiobooks/Quiet Orchard/$it", album = "Quiet Orchard") }
        val book = Library.of(songs, Settings()).books.single()
        keptBooks = keptBooks.withPlace(book, BookPlace(2, 4_000), 1)
        locked = true
        val player = player()
        until("the queues and the books shown empty") { player.core.ready.value && books.ready.value }
        player.core.switch(Move.START) { it.play(book.parts.map { part -> part.ref }, 0, bookSource(book), 1) }
        until("loaded") { player.engine.loaded.size == 3 }
        player.setPlayWhenReady(true)
        until("past the first part") { player.playing.value && player.engine.index == 1 }
        player.setPlayWhenReady(false)

        locked = false
        until("in the kept part") { player.engine.index == 2 }
        assertEquals(4_000L, player.engine.positionMs)
        assertEquals(false, player.engine.playWhenReady)
    }

    @Test
    fun `a start on the files 4_7_0 left has the same books and queues and places and plays on from them`() {
        fun booksClosed() = assertTrue(IosBooks.close().let { work -> work == null || mainUntil { work.isCompleted } }, "books not closed")
        booksClosed()
        Phone470.into(folder)
        try {
            val books = IosBooks.store { folder }
            val player = player(read = false, books = books)
            fun same(said: String) {
                assertEquals(Phone470.books, books.state.value, said)
                assertEquals(Phone470.queues, player.core.book.value, said)
                assertEquals(Phone470.repeat, player.core.repeat.value, said)
            }
            until("the queues and the books read") { player.core.ready.value && books.ready.value }
            same("as read")

            library.value = LibraryState.Ready(Library.of(Phone470.songs, Settings()))
            until("loaded") { player.engine.loaded == listOf(3L, 4L, 5L, 6L) }
            assertEquals(1 to 4_000L, player.engine.index to player.engine.positionMs)
            // What a start does by itself is done by then.
            mainUntil(within = 1.seconds, turns = 0) { false }
            same("once the songs are read")

            player.setPlayWhenReady(true)
            until("heard from its place on") { player.playing.value && player.engine.positionMs > 4_200 }
            assertEquals(1 to 1.5f, player.engine.index to player.transport.value.speed)
        } finally {
            closed()
            booksClosed()
        }
    }

    @Test
    fun `the player's own ticks schedule each next song ahead of its start`() {
        songs = listOf("long-48000-0.wav", "long-44100-1.wav", "long-48000-2.wav").map { song("Music/$it") }
        val player = player()
        player.playAll()
        until("parked") { !player.engine.playWhenReady }
        output.render(12)
        assertEquals(listOf(0 to null, 1 to 388_800L, 0 to 357_210L), plays)
        val heard = output.span
        assertTrue(heard.count() in 3 * 388_800 - 60..3 * 388_800 + 60, output.heard())
        output.assertOneTone(heard.first + 200..heard.last - 200, joins = listOf(1, 2).map { heard.first + it * 388_800 }, offAt = 0.1)
    }

    @Test
    fun `a queue of one song stores its start once it ended and a new player plays it from there`() {
        // Long enough for a tick to tell it playing: its stop then stores a place.
        songs = listOf(song("Music/long-48000-0.wav"))
        val first = player()
        until("the queues read") { first.core.ready.value }
        first.playAll()
        until("parked") { !first.engine.playWhenReady }
        assertEquals(0 to 0L, first.engine.index to first.engine.positionMs)
        until("told it stopped") { !first.playing.value }
        // What was asked of the storage by then is written.
        mainUntil(within = 1.seconds, turns = 0) { false }
        assertEquals(0L, storedMs(), "the place stored")

        // The process ended here: a close would store the place once more.
        val stored = folder / "after"
        FileSystem.SYSTEM.createDirectories(stored)
        for (name in listOf("queues.json", "playback.json")) FileSystem.SYSTEM.copy(folder / name, stored / name)
        closed()
        val all = folder
        folder = stored
        val second = player()
        until("loaded again") { second.engine.loaded.size == 1 }
        second.setPlayWhenReady(true)
        until("heard") { output.span.first >= 0 }
        until("parked again") { !second.engine.playWhenReady }
        output.render(12)
        assertTrue(output.span.count() in 388_740..388_860, output.heard())
        closed()
        folder = all
    }

    @Test
    fun `a queue none of whose dones comes was heard whole and parks at its start`() {
        dones = false
        songs = listOf("long-48000-0.wav", "long-44100-1.wav", "long-48000-2.wav").map { song("Music/$it") }
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.playAll()
        until("in the second song") { player.engine.index == 1 }
        until("in the third song") { player.engine.index == 2 }
        until("parked") { !player.engine.playWhenReady }
        assertEquals(0 to 0L, player.engine.index to player.engine.positionMs)
        assertEquals(0, player.core.book.value.current?.index)
        assertEquals(false to false, player.engine.isPlaying to player.playing.value)
        // What was asked of the storage by then is written.
        mainUntil(within = 1.seconds, turns = 0) { false }
        assertEquals(0L, storedMs(), "the place stored")
        output.render(12)
        assertTrue(output.span.count() in 3 * 388_800 - 60..3 * 388_800 + 60, output.heard())
    }

    /** One song of 8 s playing, heard past [ms]. */
    private fun playingPast(ms: Long): IosPlayerGraph {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.playAll()
        until("past $ms ms") { player.playing.value && player.engine.positionMs > ms }
        return player
    }

    @Test
    fun `songs gone while they play leave the player paused at the place they went from once they are back`() {
        val player = playingPast(3_000)
        // As on a stalled Mac: the place read counts the time since the last render.
        usleep(100_000u)
        val left = player.engine.positionMs
        // That time is an IO buffer at most, and the renders here are shorter than one: the pause may read a place before it.
        val earliest = left - (AVAudioSession.sharedInstance().IOBufferDuration * 1_000).toLong()
        library.value = LibraryState.Ready(Library.of(emptyList(), Settings()))
        // It plays on till then, however long a slow Mac takes to tell of the songs gone.
        var last = left
        until("empty") {
            if (player.engine.loaded.isNotEmpty()) last = player.engine.positionMs
            player.engine.loaded.isEmpty()
        }
        val kept = { player.core.book.value.current!!.positionMs }
        assertTrue(mainUntil(each = { output.render() }) { kept() >= earliest }, "not the place in the queue: from $left, $earliest at the earliest, last at $last, kept ${kept()}")
        library.value = LibraryState.Ready(Library.of(songs, Settings()))
        until("loaded again") { player.engine.loaded.size == 1 }
        assertTrue(player.engine.positionMs in earliest..last + 500, "from $left, $earliest at the earliest, last at $last, to ${player.engine.positionMs}")
        assertFalse(player.engine.playWhenReady)
    }

    @Test
    fun `the place heard last is stored when the phone stops the engine and a Play goes on from there`() {
        val player = playingPast(2_000)
        output.engine.stop()
        until("told it stopped") { !player.playing.value }
        val at = player.engine.positionMs
        assertTrue(at in 2_001..4_000, "at $at")
        until("the place stored") { storedMs() == at }
        assertTrue(player.engine.playWhenReady)

        output.left.clear()
        output.right.clear()
        player.setPlayWhenReady(true)
        until("parked") { !player.engine.playWhenReady }
        output.render(12)
        val heard = output.assertWholeAfterOldSound(((8_100 - at) * 48).toInt(), "from $at ms")
        output.assertOneTone(heard.first + 200..heard.last - 200)
    }

    @Test
    fun `a place not rendered from yet is stored when the phone stops the engine`() {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.core.switch(Move.START) { it.play(songs.map { song -> song.ref }, 0, QueueSource(SourceKind.PICKED, "picked", ""), 1) }
        until("loaded") { player.engine.loaded.size == 1 }
        player.engine.seek(0, 3_000)
        player.setPlayWhenReady(true)
        output.engine.stop()
        player.setPlayWhenReady(false)
        assertEquals(3_000L, player.engine.positionMs)
        until("the place stored") { storedMs() == 3_000L }

        player.setPlayWhenReady(true)
        until("playing") { player.playing.value }
        player.engine.seek(0, 5_000)
        output.engine.stop()
        until("told it stopped") { !player.playing.value }
        assertEquals(5_000L, player.engine.positionMs)
        until("the place of the seek stored") { storedMs() == 5_000L }
    }

    @Test
    fun `a pause rests the engine once its sound is out and a Play before that keeps it going`() {
        val player = playingPast(1_000)
        val engine = output.engine
        player.setPlayWhenReady(false)
        val paused = output.span.last
        player.setPlayWhenReady(true)
        // A tick tells it, each 250 ms: to just before the second one after, past the first pause's rest. The pause's own wait
        // is timed below, not the rest of a tick's.
        until("on again") { player.playing.value || !engine.running }
        val tick = TimeSource.Monotonic.markNow()
        until("past the first pause's rest") { !engine.running || tick.elapsedNow() > 450.milliseconds }
        assertTrue(engine.running && player.engine.isPlaying, "rested under a song playing")

        val restIn = player.engine.restInMs
        player.setPlayWhenReady(false)
        val pausedAt = TimeSource.Monotonic.markNow()
        val again = output.span.last
        assertTrue(again > paused)
        until("at rest") { !engine.running }
        // A timer may be a millisecond off.
        assertTrue(pausedAt.elapsedNow().inWholeMilliseconds >= restIn - 5, "at rest after ${pausedAt.elapsedNow()}, not $restIn ms")
        assertTrue(output.span.last - again > 1_000, "only ${output.span.last - again} samples after the pause")

        val at = player.engine.positionMs
        output.left.clear()
        output.right.clear()
        player.setPlayWhenReady(true)
        until("parked") { !player.engine.playWhenReady }
        output.render(12)
        val heard = output.span
        assertTrue(heard.count() in ((8_100 - at) * 48).toInt().let { it - 200..it + 200 }, "from $at ms ${output.heard()}")
        output.assertOneTone(heard.first + 200..heard.last - 200)
        until("at rest after the queue's end") { !engine.running }
    }

    @Test
    fun `a rebuilt player is paused at its place till a Play and a closed one leaves no engine running`() {
        val player = playingPast(2_000)
        val old = output
        player.rebuild()
        assertTrue(output !== old)
        assertEquals(false, old.engine.running, "the old engine runs")
        val at = player.engine.positionMs
        assertTrue(at in 2_001..4_000, "at $at")
        until("the place stored") { storedMs() == at }
        mainUntil(within = 1.seconds, turns = 0, each = { output.render() }) { false }
        assertEquals(Triple(false, false, at), Triple(player.engine.playWhenReady, player.playing.value, player.engine.positionMs))
        assertEquals(-1, output.span.first, "sound with no Play")
        player.setPlayWhenReady(true)
        until("on") { player.playing.value && player.engine.positionMs > at + 500 }
        val work = player.close()
        assertTrue(mainUntil { work.isCompleted }, "not closed")
        assertEquals(false, output.engine.running, "the engine runs on")
    }

    @Test
    fun `a pause before the first tick stores its place too`() {
        val player = player()
        player.playAll()
        output.render(20)
        player.setPlayWhenReady(false)
        val at = player.engine.positionMs
        assertTrue(at > 50, "paused at $at ms")
        until("the place stored") { storedMs() == at }
    }

    @Test
    fun `a new player goes on from the song and place the one before it paused at`() {
        val first = player()
        first.playAll()
        until("in the second song") { first.engine.index == 1 && first.engine.positionMs > 50 }
        assertEquals(1, first.core.book.value.current?.index, "the book is not on the song playing")
        first.setPlayWhenReady(false)
        val at = first.engine.positionMs
        until("the queue and the place stored") { FileSystem.SYSTEM.exists(folder / "queues.json") && storedMs() == at }
        closed()

        val second = player()
        until("loaded again") { second.engine.loaded.size == 2 }
        assertEquals(1 to at, second.engine.index to second.engine.positionMs)
        assertEquals(false, second.engine.playWhenReady)
    }

    /** A queue of the two songs, its second paused at some place, kept by a run before; its place. */
    private fun keptBefore(): Long {
        val first = player()
        first.playAll()
        until("in the second song") { first.engine.index == 1 && first.engine.positionMs > 50 }
        first.setPlayWhenReady(false)
        val at = first.engine.positionMs
        until("the queue and the place stored") { FileSystem.SYSTEM.exists(folder / "queues.json") && storedMs() == at }
        closed()
        plays.clear()
        return at
    }

    @Test
    fun `the queue kept is loaded by itself after the first unlock and paused at its place`() {
        val at = keptBefore()
        locked = true
        val woken = player()
        until("shown empty") { woken.core.ready.value }
        assertEquals(emptyList(), woken.engine.loaded)

        locked = false
        until("loaded") { woken.engine.loaded.size == 2 }
        assertEquals(1 to at, woken.engine.index to woken.engine.positionMs)
        assertEquals(false, woken.engine.playWhenReady)
    }

    @Test
    fun `a song moved before the first unlock is followed once the queue its place and its speed are read`() {
        songs = listOf("first-48-mono.wav", "second-44-stereo.wav").mapIndexed { at, name -> song("Music/$name", id = at + 1L) }
        keptBefore()
        val file = folder / "datastore" / "song-state.json"
        val state = SongState(speeds = mapOf(songs[0].path to Speed(1.5f))).withPlace(songs[0].ref, 1_500)
        FileSystem.SYSTEM.createDirectories(folder / "datastore")
        FileSystem.SYSTEM.write(file) { writeUtf8(SongStateJson.encode(state)) }
        songs = listOf(song("Archive/first-48-mono.wav", id = 1), songs[1])
        locked = true
        val woken = player()
        until("shown empty") { woken.core.ready.value }

        locked = false
        until("followed") { woken.core.book.value.current?.items?.map { it.song.path } == songs.map { it.path } }
        val followed = SongState(speeds = mapOf(songs[0].path to Speed(1.5f))).withPlace(songs[0].ref, 1_500)
        until("its place and speed stored") { SongStateJson.decode(FileSystem.SYSTEM.read(file) { readUtf8() }) == followed }
        assertEquals(followed, woken.extras.state.value)
    }

    @Test
    fun `a song playing at the first unlock is heard whole and the queue kept is with it for the next run`() {
        val at = keptBefore()
        val before = songs
        songs = listOf(song("Music/long-48000-0.wav"), song("Music/long-44100-1.wav"), song("Music/long-48000-2.wav"))
        locked = true
        val woken = player()
        until("shown empty") { woken.core.ready.value }
        woken.playAll()
        until("playing") { woken.playing.value }
        val loaded = woken.engine.loaded

        locked = false
        until("the queue kept is there") { woken.core.book.value.queues.size == 2 }
        assertTrue(woken.engine.playWhenReady, "the songs had ended before the queues were read")
        assertEquals(loaded, woken.engine.loaded)
        until("parked") { !woken.engine.playWhenReady }
        output.render(12)
        assertEquals(3, plays.size, "the starts asked: $plays")
        assertTrue(output.span.count() in 3 * 388_800 - 60..3 * 388_800 + 60, output.heard())
        until("told it stopped") { !woken.playing.value }
        // What was asked of the storage by then is written.
        mainUntil(within = 1.seconds, turns = 0) { false }
        closed()

        songs = before + songs
        val next = player()
        until("loaded again") { next.engine.loaded.size == 3 }
        val kept = next.core.book.value.others.single()
        assertEquals(before.map { it.ref.path } to at, kept.items.map { it.song.path } to kept.positionMs)
    }

    @Test
    fun `headphones out told on a thread of iOS's own pauses and so does an interruption that tells it`() {
        val player = playingPast(1_000)
        routeAskedOnMain.clear()
        dispatch_async(dispatch_get_global_queue(QOS_CLASS_UTILITY.toLong(), 0u)) {
            post(AVAudioSessionRouteChangeNotification, AVAudioSessionRouteChangeReasonKey to AVAudioSessionRouteChangeReasonOldDeviceUnavailable)
        }
        until("paused") { !player.engine.playWhenReady }
        assertEquals(listOf(true), routeAskedOnMain, "headphones out handled off the main thread")
        assertEquals(PausedBy.USER, player.states.pausedFor)

        player.setPlayWhenReady(true)
        until("playing") { player.playing.value }
        post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeBegan, AVAudioSessionInterruptionReasonKey to AVAudioSessionInterruptionReasonRouteDisconnected)
        until("paused again") { !player.engine.playWhenReady }
        assertEquals(false, player.states.suppressed)
        // Another output chosen pauses nothing.
        player.setPlayWhenReady(true)
        post(AVAudioSessionRouteChangeNotification, AVAudioSessionRouteChangeReasonKey to AVAudioSessionRouteChangeReasonOverride)
        pump()
        assertTrue(player.engine.playWhenReady, "paused by an output chosen")
    }

    @Test
    fun `a player held by a call is ticked four times a second and not as fast as at a start`() {
        val player = playingPast(1_000)
        post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeBegan, AVAudioSessionInterruptionReasonKey to AVAudioSessionInterruptionReasonDefault)
        until("held") { player.states.suppressed }
        output.engine.stop()
        until("told it stopped") { !player.playing.value }
        assertTrue(player.engine.playWhenReady)
        pump(1_200.milliseconds)
        looks.clear()
        pump(2.seconds)
        assertTrue(betweenTicks() > 200.milliseconds, "a tick each ${betweenTicks()}")
    }

    /** The waits between ticks, the shortest first; what is a few ms apart is one tick's. A slow Mac only makes them longer. */
    private fun waits(marks: List<TimeSource.Monotonic.ValueTimeMark> = looks): List<Duration> = marks.zipWithNext { one, next -> next - one }.filter { it > 20.milliseconds }.sorted()

    private fun betweenTicks(marks: List<TimeSource.Monotonic.ValueTimeMark> = looks): Duration = assertNotNull(waits(marks).let { it.getOrNull(it.size / 2) }, "no ticks")

    @Test
    fun `a Play that gives no sound yet is ticked fast for its first second and then four times a second`() {
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.core.switch(Move.START) { it.play(songs.map { song -> song.ref }, 0, QueueSource(SourceKind.PICKED, "picked", ""), 1) }
        until("loaded") { player.engine.loaded.size == songs.size }
        // Nothing is rendered from here on.
        player.setPlayWhenReady(true)
        looks.clear()
        // Waits of 50 and of 250 ms on the same main queue: what a slow Mac adds to the ticks', it adds to these.
        val main = CoroutineScope(Dispatchers.Main)
        val (fast, slow) = listOf(50L, 250L).map { wait ->
            mutableListOf<TimeSource.Monotonic.ValueTimeMark>().also { marks ->
                main.launch {
                    while (true) {
                        marks += TimeSource.Monotonic.markNow()
                        delay(wait)
                    }
                }
            }
        }
        try {
            // The first second is counted in ticks, 20 of them however slow the Mac.
            assertTrue(mainUntil(turns = 0) { waits().size >= 10 && waits(fast).size >= 10 && waits(slow).size >= 3 }, "ticked ${waits().size} times")
        } finally {
            main.cancel()
        }
        assertTrue(betweenTicks() - betweenTicks(fast) < betweenTicks(slow) - betweenTicks(), "a tick each ${waits()} at first, beside them 50 ms took ${waits(fast)} and 250 ms ${waits(slow)}")
        mainUntil(within = 2.seconds, turns = 0) { false }
        looks.clear()
        mainUntil(within = 2.seconds, turns = 0) { false }
        assertTrue(betweenTicks() > 200.milliseconds, "a tick each ${betweenTicks()} later")
    }

    @Test
    fun `a song that falls back to the speaker for a reason nobody chose pauses and one sent there plays on`() {
        val player = playingPast(1_000)
        for ((reason, playsOn) in listOf(AVAudioSessionRouteChangeReasonNoSuitableRouteForCategory to false, AVAudioSessionRouteChangeReasonUnknown to false, null to false, AVAudioSessionRouteChangeReasonOverride to true)) {
            route = OutputKey(OutputKind.WIRED)
            player.setPlayWhenReady(true)
            until("playing") { player.playing.value }
            route = OutputKey.SPEAKER
            post(AVAudioSessionRouteChangeNotification, *listOfNotNull(reason?.let { AVAudioSessionRouteChangeReasonKey to it }).toTypedArray())
            // By the notice itself, not by the wait after the configuration change.
            until("on the speaker for reason $reason") { player.output.value == OutputKey.SPEAKER }
            output.engine.stop()
            post(AVAudioEngineConfigurationChangeNotification)
            until("settled after reason $reason") { !player.engine.playWhenReady || output.engine.running }
            assertEquals(playsOn to playsOn, player.engine.playWhenReady to output.engine.running, "reason $reason")
            if (!playsOn) assertEquals(PausedBy.USER, player.states.pausedFor, "reason $reason")
        }
    }

    @Test
    fun `a call holds the player and its end plays on where it may and pauses where not`() {
        val player = playingPast(1_000)
        val began = arrayOf(AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeBegan, AVAudioSessionInterruptionReasonKey to AVAudioSessionInterruptionReasonDefault)
        post(AVAudioSessionInterruptionNotification, *began)
        until("held") { player.states.suppressed }
        output.engine.stop()
        asked.clear()
        post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeEnded, AVAudioSessionInterruptionOptionKey to AVAudioSessionInterruptionOptionShouldResume)
        until("on again") { !player.states.suppressed && player.playing.value }
        assertEquals(listOf("activate"), asked)

        post(AVAudioSessionInterruptionNotification, *began)
        until("held again") { player.states.suppressed }
        post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeEnded, AVAudioSessionInterruptionOptionKey to 0uL)
        until("paused") { !player.engine.playWhenReady }
        assertEquals(PausedBy.PHONE, player.states.pausedFor)
    }

    @Test
    fun `a call's end told just before the front is heard before it`() {
        val player = playingPast(1_000)
        for (heard in listOf(true, false)) {
            post(UIApplicationDidEnterBackgroundNotification)
            post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeBegan, AVAudioSessionInterruptionReasonKey to AVAudioSessionInterruptionReasonDefault)
            if (heard) until("held") { player.states.suppressed }
            post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeEnded, AVAudioSessionInterruptionOptionKey to AVAudioSessionInterruptionOptionShouldResume)
            post(UIApplicationWillEnterForegroundNotification)
            // With nothing run in between: the front alone, or the call's start alone before it, would have paused it.
            assertEquals(false to true, player.states.suppressed to player.engine.playWhenReady, "the call's start heard before: $heard")
        }
    }

    @Test
    fun `a Camp plays in KJB opened right after a call's end with no leave or a services reset`() {
        val camp = object : CampHold {
            override val holds = true
            override val following = true
            override val paused = false
            override val spareMs = PhoneStates.TASK_SPARE_MS

            override fun front(on: Boolean) = Unit

            override fun rerouted() = Unit

            override fun start() = true

            override fun stop() = Unit

            override suspend fun lastJobs() = Unit
        }
        for (reset in listOf(false, true)) {
            val scope = MainScope()
            val states = PhoneStates(SlotEngine(SlotEngineTest.FakeNodeGraph(), object : SlotListener {}), FakePhone(), scope, player = {}, rebuild = {}, refused = {}, nowMs = { 0 }, log = {}, camp = camp)
            val notices = phoneNotices(states, left = {}) {}
            post(UIApplicationDidEnterBackgroundNotification)
            if (reset) {
                post(AVAudioSessionMediaServicesWereResetNotification)
            } else {
                others = true
                post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeBegan, AVAudioSessionInterruptionReasonKey to AVAudioSessionInterruptionReasonDefault)
                pump()
                post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeEnded, AVAudioSessionInterruptionOptionKey to 0uL)
            }
            post(UIApplicationWillEnterForegroundNotification)
            pump()
            others = false
            assertTrue(states.campPlay(), "services reset: $reset")
            notices.forEach { NSNotificationCenter.defaultCenter.removeObserver(it) }
            scope.cancel()
        }
    }

    @Test
    fun `a notice that iOS took the session while KJB was suspended holds nothing`() {
        val player = playingPast(1_000)
        post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeBegan, AVAudioSessionInterruptionReasonKey to AVAudioSessionInterruptionReasonAppWasSuspended)
        pump()
        assertEquals(false to true, player.states.suppressed to player.engine.playWhenReady)
    }

    @Test
    fun `an engine its configuration change stopped plays on and a services reset leaves a new one paused at its place`() {
        val player = playingPast(1_000)
        output.engine.stop()
        post(AVAudioEngineConfigurationChangeNotification)
        until("on again") { output.engine.running && player.playing.value }

        val old = output
        post(AVAudioSessionMediaServicesWereResetNotification)
        until("rebuilt") { output !== old }
        assertEquals(false, player.engine.playWhenReady)
        assertTrue(player.engine.positionMs > 1_000, "at ${player.engine.positionMs}")
    }

    @Test
    fun `an output that changes just as a seek has its song scheduled leaves the song heard from there`() {
        val player = playingPast(500)
        stopsScheduled = true
        player.seekTo(4_000)
        post(AVAudioEngineConfigurationChangeNotification)
        heardFrom(4_000)
    }

    @Test
    fun `an output that changes just as a Play has its song scheduled leaves the song heard from there`() {
        val player = playingPast(500)
        player.setPlayWhenReady(false)
        val place = player.engine.positionMs
        assertTrue(output.engine.running, "at rest already")
        stopsScheduled = true
        player.setPlayWhenReady(true)
        post(AVAudioEngineConfigurationChangeNotification)
        heardFrom(place)
    }

    @Test
    fun `an output that changes just as a held start has its song scheduled leaves the song heard once let go`() {
        val player = playingPast(500)
        camp.holds = true
        stopsScheduled = true
        assertTrue(player.states.campPlay { player.engine.campHold(true) })
        assertFalse(stopsScheduled, "nothing scheduled")
        assertTrue(output.engine.running, "not scheduled again as the hold began")
        post(AVAudioEngineConfigurationChangeNotification)
        letGo(player)
    }

    @Test
    fun `an output that changes in front while a Camp holds a start has its song ready before the let-go`() {
        val player = playingPast(500)
        camp.holds = true
        assertTrue(player.states.campPlay { player.engine.campHold(true) })
        output.engine.stop()
        post(AVAudioEngineConfigurationChangeNotification)
        until("ready again") { output.engine.running }
        letGo(player)
    }

    /** The held start is silent, and its song heard from its place once let go. */
    private fun letGo(player: IosPlayerGraph) {
        val place = player.engine.positionMs
        // The main queue once, for a notice, then more than [sounding] looks at.
        pump(Duration.ZERO)
        output.render(20)
        assertTrue(player.engine.campHolding)
        assertFalse(sounding(), "heard before its let-go: ${output.heard()}")
        camp.holds = false
        assertTrue(player.states.campPlay { player.engine.campHold(false) })
        heardFrom(place)
    }

    /** The song is heard on from [ms], not counted in silence. */
    private fun heardFrom(ms: Long) {
        val engine = player!!.engine
        var first = 0L
        until("heard again") { engine.isHeard.also { first = engine.positionMs } }
        assertTrue(first in ms..ms + 500, "heard at $first, not from $ms")
        until("a second on") { engine.positionMs > ms + 1_000 }
        assertTrue(sounding(), "silent at ${engine.positionMs}: ${output.heard()}")
        assertEquals(0, engine.index)
    }

    /** Whether the last tenth of a second has sound in it. */
    private fun sounding() = output.left.takeLast(4_800).any { abs(it) > OfflineOutput.HEARD }

    @Test
    fun `Control Centre over KJB gives nothing back and leaving the front does once the engine rests`() {
        val player = playingPast(1_000)
        player.setPlayWhenReady(false)
        asked.clear()
        post(UIApplicationWillResignActiveNotification)
        pump()
        assertEquals(emptyList(), asked)

        player.setPlayWhenReady(true)
        until("playing") { player.playing.value }
        player.setPlayWhenReady(false)
        asked.clear()
        post(UIApplicationDidEnterBackgroundNotification)
        // Before the notice returns: iOS may suspend KJB after it.
        assertEquals(listOf("task begins"), asked)
        until("given back") { "task ends" in asked }
        assertEquals(listOf("task begins", "deactivate, engine running false", "task ends"), asked)

        post(UIApplicationWillEnterForegroundNotification)
        player.setPlayWhenReady(true)
        asked.clear()
        player.setPlayWhenReady(false)
        pump()
        assertEquals(emptyList(), asked)
    }

    @Test
    fun `a song's place still waiting for its write is stored as KJB is left`() {
        val player = player()
        until("the queues read") { player.core.ready.value }
        fun stored() = (folder / "queues.json").takeIf(FileSystem.SYSTEM::exists)?.let { QueuesJson.decode(FileSystem.SYSTEM.read(it) { readUtf8() })?.current?.index }
        player.core.switch(Move.START) { it.play(songs.map { song -> song.ref }, 0, QueueSource(SourceKind.PICKED, "picked", ""), 1) }
        fun writtenAt() = checkNotNull(FileSystem.SYSTEM.metadata(folder / "queues.json").lastModifiedAtMillis)
        until("the queue stored") { stored() == 0 }
        val before = writtenAt()
        player.core.change { it.at(it.current!!.items[1].uid, player.core.now()) }
        post(UIApplicationDidEnterBackgroundNotification)
        assertTrue(mainUntil(20.seconds, turns = 0) { stored() == 1 }, "not stored, the file is on song ${stored()}")
        // By itself 10 s after the write before, which these 20 s on a slow Mac would take for KJB's leaving.
        assertTrue(writtenAt() - before < 9_000, "written by itself, ${writtenAt() - before} ms after the write before")
    }

    @Test
    fun `the front lost told on another thread reaches the player on the main one`() {
        val player = playingPast(1_000)
        player.setPlayWhenReady(false)
        asked.clear()
        dispatch_async(dispatch_get_global_queue(QOS_CLASS_UTILITY.toLong(), 0u)) { post(UIApplicationDidEnterBackgroundNotification) }
        until("given back") { "task ends" in asked }
        assertEquals(listOf(true), tasksOnMain, "the front handled off the main thread")
        assertEquals(listOf("task begins", "deactivate, engine running false", "task ends"), asked)
    }

    @Test
    fun `a queue that ends in the background gives the session back and so does one with no song to read`() {
        front = false
        val player = player()
        player.playAll()
        until("parked") { !player.engine.playWhenReady }
        assertEquals(0 to 0L, player.engine.index to player.engine.positionMs)
        until("given back") { asked.lastOrNull() == "task ends" }
        assertEquals("deactivate, engine running false", asked[asked.lastIndex - 1])

        closed()
        FileSystem.SYSTEM.deleteRecursively(folder)
        asked.clear()
        songs = listOf(song("Music/gone.wav"))
        player().playAll()
        until("given back again") { asked.lastOrNull() == "task ends" }
        assertEquals("deactivate, engine running false", asked[asked.lastIndex - 1])
    }

    @Test
    fun `a background task iOS ends early pauses a call for the phone`() {
        val player = playingPast(1_000)
        post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeBegan)
        until("held") { player.states.suppressed }
        output.engine.stop()
        post(UIApplicationDidEnterBackgroundNotification)
        asked.clear()
        expired()
        assertEquals(PausedBy.PHONE to false, player.states.pausedFor to player.engine.playWhenReady)
        assertEquals("task ends", asked.last())
    }

    @Test
    fun `a Play before the library is read plays the stored queue once it is also with KJB left meanwhile or before`() {
        // Long enough for a tick to tell it playing, as above.
        songs = listOf(song("Music/long-48000-0.wav"))
        val first = player()
        first.playAll()
        first.setPlayWhenReady(false)
        until("the queue stored") { FileSystem.SYSTEM.exists(folder / "queues.json") }
        closed()

        for ((inFront, waiting) in listOf(true to listOf("task begins", "deactivate, engine running false"), false to listOf("task begins"))) {
            front = inFront
            asked.clear()
            val player = player(read = false)
            until("the queues read") { player.core.ready.value }
            player.setPlayWhenReady(true)
            if (inFront) post(UIApplicationDidEnterBackgroundNotification)
            pump()
            assertEquals(waiting, asked)
            assertEquals(false, player.engine.playWhenReady)
            library.value = LibraryState.Ready(Library.of(songs, Settings()))
            until("playing") { player.playing.value }
            assertEquals(songs.size, player.engine.loaded.size)
            assertEquals(waiting + listOf("activate", "task ends"), asked)
            closed()
        }
    }

    @Test
    fun `a Play before the library is read starts nothing once it is read much later`() {
        val first = player()
        first.playAll()
        first.setPlayWhenReady(false)
        until("the queue stored") { FileSystem.SYSTEM.exists(folder / "queues.json") }
        closed()

        asked.clear()
        val player = player(read = false)
        until("the queues read") { player.core.ready.value }
        player.setPlayWhenReady(true)
        pump((PhoneStates.LOAD_MS + 1_000).milliseconds)
        library.value = LibraryState.Ready(Library.of(songs, Settings()))
        until("loaded") { player.engine.loaded.size == songs.size }
        pump()
        assertEquals(false, player.engine.playWhenReady, "started by itself")
        assertEquals(emptyList(), asked)
    }

    @Test
    fun `a Camp's follower that puts an earlier song on after the last one is no pause and leaves a sleep timer on`() {
        camp.following = true
        songs = listOf("long-48000-0.wav", "long-44100-1.wav").map { song("Music/$it") }
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.playAll()
        player.next()
        until("in the last song") { player.engine.index == 1 && player.playing.value }
        player.extras.sleep.value = sleepAfter(5)
        player.core.campWrite(Move.PICK) { book -> book.playAlong(songs[0].ref, 0, book.current!!.source, 1).let { it.copy(book = it.book.campNext(it.book.currentId!!, null) { false }!!) } }
        until("on the first song alone") { player.engine.loaded.size == 1 }
        pump()
        assertEquals(true, player.engine.playWhenReady, "paused by itself")
        assertNotNull(player.extras.sleep.value, "the timer ended")
    }

    @Test
    fun `the last song taken out by the person stops the player also while a Camp's follower drives it`() {
        camp.following = true
        songs = listOf("long-48000-0.wav", "long-44100-1.wav").map { song("Music/$it") }
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.playAll()
        player.next()
        until("in the last song") { player.engine.index == 1 && player.playing.value }
        player.core.change { book -> book.remove(book.currentId!!, book.current!!.current!!.uid)!!.book }
        until("on the first song alone") { player.engine.loaded.size == 1 }
        pump()
        assertEquals(false, player.engine.playWhenReady, "played on by itself")
    }

    @Test
    fun `the person's only song taken out while a Camp's follower drives the player is their Pause and their Play is asked of the Camp`() {
        camp.following = true
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = player()
        until("the queues read") { player.core.ready.value }
        player.playAll()
        until("playing") { player.playing.value }
        player.core.change { book -> book.remove(book.currentId!!, book.current!!.current!!.uid)!!.book }
        until("empty") { player.engine.loaded.isEmpty() }
        assertEquals(PausedBy.USER to false, player.states.pausedFor to player.engine.playWhenReady)
        assertEquals(false, player.engine.pausedAtEnd, "read as the player's own pause")
        camp.following = false
        camp.paused = true
        player.setPlayWhenReady(true)
        assertEquals(true, player.engine.playWhenReady, "away on their Pause the Play starts at once, with no song to wait for")
    }

    @Test
    fun `a queue put on in a call after the one it had paused was emptied stays silent at the call's end`() {
        val player = playingPast(1_000)
        post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeBegan)
        until("held") { player.states.suppressed }
        output.engine.stop()
        post(UIApplicationDidEnterBackgroundNotification)
        expired()
        assertEquals(PausedBy.PHONE to false, player.states.pausedFor to player.engine.playWhenReady)
        others = true
        post(UIApplicationWillEnterForegroundNotification)
        player.core.change { book -> book.remove(book.currentId!!, book.current!!.current!!.uid)!!.book }
        until("empty") { player.engine.loaded.isEmpty() }
        player.core.change { book -> book.playNext(songs.map { it.ref }, pickedSource(""), 1)!!.book }
        until("loaded") { player.engine.loaded.size == songs.size }
        others = false
        post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeEnded, AVAudioSessionInterruptionOptionKey to AVAudioSessionInterruptionOptionShouldResume)
        pump()
        assertEquals(false, player.engine.playWhenReady, "started by itself")
    }

    @Test
    fun `the queue put on after one gone in a call with Repeat all stays silent at the call's end`() {
        val player = playingPast(1_000)
        player.core.setRepeat(Repeat.ALL)
        post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeBegan)
        until("held") { player.states.suppressed }
        output.engine.stop()
        player.core.change { book -> book.removeUids(book.currentId!!, book.current!!.items.map { it.uid }) }
        until("empty") { player.engine.loaded.isEmpty() }
        player.core.switch(Move.START) { it.play(songs.map { song -> song.ref }, 0, QueueSource(SourceKind.PICKED, "picked", ""), 1) }
        until("loaded") { player.engine.loaded.size == songs.size }
        post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeEnded, AVAudioSessionInterruptionOptionKey to AVAudioSessionInterruptionOptionShouldResume)
        pump()
        assertEquals(false, player.engine.playWhenReady, "started by itself")
    }

    @Test
    fun `a queue gone from under the player leaves nothing asked to play`() {
        val player = playingPast(1_000)
        player.core.change { book -> book.removeUids(book.currentId!!, book.current!!.items.map { it.uid }) }
        until("empty") { player.engine.loaded.isEmpty() }
        until("paused") { !player.engine.playWhenReady }
        player.core.switch(Move.START) { it.play(songs.map { song -> song.ref }, 0, QueueSource(SourceKind.PICKED, "picked", ""), 1) }
        until("loaded") { player.engine.loaded.size == songs.size }
        pump()
        assertEquals(false, player.engine.playWhenReady, "started by itself")
    }

    /** What iOS shows as playing. */
    private val shown: Map<Any?, *>? get() = MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo

    private fun shownNumber(key: String): Double? = (shown?.get(key) as? NSNumber)?.doubleValue

    private fun shownSeconds(): Double = assertNotNull(shownNumber(MPNowPlayingInfoPropertyElapsedPlaybackTime), "$shown")

    private fun shownRate(): Double? = shownNumber(MPNowPlayingInfoPropertyPlaybackRate)

    private val buttons get() = MPRemoteCommandCenter.sharedCommandCenter()

    private fun press(button: MPRemoteCommand, seconds: Double? = null): MPRemoteCommandHandlerStatus = pressed.getValue(button)(seconds)

    /** As iOS may show the song from the tap on Play. */
    private fun shownAsPlaying() {
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = assertNotNull(shown) + (MPNowPlayingInfoPropertyPlaybackRate to NSNumber(double = 1.0))
    }

    /** A queue of [songs] loaded, nothing asked to play. */
    private fun paused(source: QueueSource = QueueSource(SourceKind.PICKED, "picked", "")): IosPlayerGraph = player().also { player ->
        until("the queues read") { player.core.ready.value }
        player.core.switch(Move.START) { it.play(songs.map { song -> song.ref }, 0, source, 1) }
        until("loaded") { player.transport.value.uid == player.uids()[0] }
    }

    @Test
    fun `the lock screen shows the song playing and its place at each Play and Pause and seek and Next and nothing of an empty queue`() {
        songs = listOf(
            song("Music/long-48000-0.wav", title = "Tide Line", artist = "Kit Calloway", album = "Harbour Glass", durationMs = 8_100),
            song("Music/long-44100-1.wav", title = "Glass Kite", artist = null),
        )
        val player = paused()
        assertEquals(listOf<Any?>("Tide Line", "Kit Calloway", "Harbour Glass"), listOf(MPMediaItemPropertyTitle, MPMediaItemPropertyArtist, MPMediaItemPropertyAlbumTitle).map { shown?.get(it) })
        assertEquals(listOf<Double?>(8.1, 0.0, 0.0), listOf(MPMediaItemPropertyPlaybackDuration, MPNowPlayingInfoPropertyElapsedPlaybackTime, MPNowPlayingInfoPropertyPlaybackRate).map(::shownNumber))
        player.setPlayWhenReady(true)
        until("told it plays") { player.playing.value }
        assertEquals(1.0, shownRate())
        player.seekTo(4_000)
        assertEquals(4.0, shownSeconds(), 0.5)
        player.setPlayWhenReady(false)
        assertEquals(0.0, shownRate())
        assertEquals(player.engine.positionMs / 1_000.0, shownSeconds(), 0.05)
        player.next()
        assertEquals(listOf<Any?>("Glass Kite", null, null), listOf(MPMediaItemPropertyTitle, MPMediaItemPropertyArtist, MPMediaItemPropertyAlbumTitle).map { shown?.get(it) })
        assertEquals(0.0, shownSeconds())
        player.core.change { book -> book.removeUids(book.currentId!!, book.current!!.items.map { it.uid }) }
        until("empty") { player.engine.loaded.isEmpty() }
        assertNull(shown)
    }

    @Test
    fun `a song removed as its queue has no other to go on with leaves the lock screen`() {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = paused()
        assertNotNull(shown)
        player.core.change { book -> checkNotNull(book.addTo(book.currentId!!, listOf(SongRef("Music/gone 1.wav")))).book }
        player.core.change { book -> book.removeUids(book.currentId!!, listOf(player.uids()[0])) }
        until("empty") { player.engine.loaded.isEmpty() }
        assertTrue(mainUntil { shown == null }, "still shown: $shown")
    }

    @Test
    fun `ticks tell the lock screen nothing`() {
        FileSystem.SYSTEM.createDirectories(folder / "songs")
        FileSystem.SYSTEM.write(folder / "songs" / "cover.jpg") { write(jpeg) }
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = paused()
        // The end of the cover's read is told too.
        assertTrue(mainUntil(20.seconds) { shown?.get(MPMediaItemPropertyArtwork) != null }, "no cover: $shown")
        player.setPlayWhenReady(true)
        until("past 500 ms") { player.playing.value && player.engine.positionMs > 500 }
        pump(300.milliseconds)
        val told = shownSeconds()
        // Gone with the next telling, whatever it tells.
        MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = assertNotNull(shown) + (MPMediaItemPropertyTitle to "the test's own")
        val at = player.engine.positionMs
        until("2 s on") { player.engine.positionMs > at + 2_000 }
        assertEquals<Any?>("the test's own", shown?.get(MPMediaItemPropertyTitle), "told")
        player.setPlayWhenReady(false)
        assertNotEquals<Any?>("the test's own", shown?.get(MPMediaItemPropertyTitle), "the pause is not told")
        val paused = shownSeconds()
        assertTrue(paused > told + 1.5, "the pause is told at $paused s")
    }

    @Test
    fun `a longer queue tells the lock screen nothing while its count of the place is right`() {
        val player = playingPast(500)
        val began = TimeSource.Monotonic.markNow()
        // iOS counts by the real clock, so a runner that stalls may put it off: once without is enough.
        val places = mutableListOf<Pair<Double, Double>>()
        val right = (1..5).any {
            player.seekTo(0)
            player.seekTo(4_000)
            val told = shownSeconds()
            val sought = player.transport.value
            var furthest = 0L
            // Told once more by count: the place told may read a sample before the one that had it told.
            val on = mainUntil(each = { output.render() }) {
                furthest = maxOf(furthest, player.engine.positionMs)
                player.engine.positionMs > 4_300 && player.transport.value.let { now -> now != sought && now.positionMs >= 4_000 }
            }
            assertTrue(on, "not a little on and told so in try $it: furthest $furthest, now ${player.engine.positionMs}, sought $sought, told ${player.transport.value}, asked to play ${player.engine.playWhenReady}, running ${player.engine.running}, paused for ${player.states.pausedFor}, starts $plays")
            val said = player.transport.value
            // Told in the same millisecond at the same place it would be no change, and the wait go on to the song's end.
            output.render()
            player.core.change { book -> checkNotNull(book.addTo(checkNotNull(book.currentId), listOf(SongRef("Music/gone $it.wav")))).book }
            var turns = 0
            val longer = mainUntil(each = { output.render(); turns++ }) { !player.engine.playWhenReady || player.transport.value != said }
            assertTrue(longer && player.engine.playWhenReady, "not told with the longer queue while it played in try $it: now ${player.engine.positionMs}, asked to play ${player.engine.playWhenReady}, $turns turns after it, ${began.elapsedNow()} after the first 500 ms, said $said, told ${player.transport.value}")
            places += told to shownSeconds()
            told == shownSeconds()
        }
        assertTrue(right, "told each time: $places")
    }

    @Test
    fun `the lock screen has a book's speed and in a live Camp 1 whatever its drift`() {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = player()
        until("the queues and the extras read") { player.core.ready.value && player.extras.ready.value }
        player.extras.change { it.withSpeed(null) { Speed(0.95f) } }
        player.playAll()
        until("told as heard") { player.transport.value.positionMs > 0 }
        fun rates() = listOf(MPNowPlayingInfoPropertyPlaybackRate, MPNowPlayingInfoPropertyDefaultPlaybackRate).map { shownNumber(it)?.toFloat() }
        assertEquals(listOf<Float?>(0.95f, 0.95f), rates())
        // The Camp drifts at the song's very speed, so the player has no change to tell, nor as it ends.
        player.campSpeed.value = Speed(0.95f)
        assertTrue(mainUntil { rates() == listOf<Float?>(1f, 1f) }, "in the Camp: ${rates()}")
        assertEquals(0.95f, player.transport.value.speed)
        player.campSpeed.value = null
        assertTrue(mainUntil { rates() == listOf<Float?>(0.95f, 0.95f) }, "after the Camp: ${rates()}")
    }

    @Test
    fun `a live Camp's held start shows on the lock screen as playing as on KJB's own button`() {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = paused()
        assertTrue(player.states.campPlay { player.engine.campHold(true) })
        until("told as playing") { player.transport.value.playing }
        assertEquals(1.0, shownRate())
        player.setPlayWhenReady(false)
        assertEquals(0.0, shownRate())
    }

    @Test
    fun `the lock screen follows a song's new name and Show file names`() {
        songs = listOf(song("Music/first-48-mono.wav", title = "Tide Line", id = 1))
        val player = paused()
        library.value = LibraryState.Ready(Library.of(listOf(song("Music/first-48-mono.wav", title = "Tide Lines", id = 1)), Settings()))
        assertTrue(mainUntil { shown?.get(MPMediaItemPropertyTitle) == "Tide Lines" }, "$shown")
        settings.value = Settings(library = LibrarySettings(showFileNames = true))
        assertTrue(mainUntil { shown?.get(MPMediaItemPropertyTitle) == "first-48-mono.wav" }, "$shown")
        assertFalse(player.engine.playWhenReady)
    }

    @Test
    fun `the lock screen's and the headphones' buttons do what KJB's own do also with KJB behind`() {
        songs = listOf("long-48000-0.wav", "long-44100-1.wav").map { song("Music/$it") }
        val player = paused()
        assertEquals(listOf(true, true, true, false, false), buttons.run { listOf(nextTrackCommand, previousTrackCommand, changePlaybackPositionCommand, skipForwardCommand, skipBackwardCommand) }.map { it.enabled })
        post(UIApplicationDidEnterBackgroundNotification)
        asked.clear()
        press(buttons.playCommand)
        assertTrue("activate" in asked, "no sound asked for: $asked")
        until("heard") { player.playing.value }
        press(buttons.pauseCommand)
        assertFalse(player.engine.playWhenReady)
        press(buttons.togglePlayPauseCommand)
        assertTrue(player.engine.playWhenReady)
        until("told it plays") { player.transport.value.playing }
        press(buttons.togglePlayPauseCommand)
        assertFalse(player.engine.playWhenReady)
        press(buttons.changePlaybackPositionCommand, 4.5)
        assertEquals(4_500L, player.engine.positionMs)
        press(buttons.nextTrackCommand)
        assertEquals(1, player.engine.index)
        press(buttons.previousTrackCommand)
        assertEquals(0, player.engine.index)
        camp.takes = true
        press(buttons.nextTrackCommand)
        press(buttons.previousTrackCommand)
        press(buttons.changePlaybackPositionCommand, 2.0)
        assertEquals(listOf(CampAction.NEXT to null, CampAction.PREVIOUS to null, CampAction.SEEK to 2_000L), camp.taps.takeLast(3))
        assertEquals(0 to 0L, player.engine.index to player.engine.positionMs)
    }

    @Test
    fun `a book goes 30 s back and forward by its own buttons and by Next and Previous`() {
        FileSystem.SYSTEM.createDirectories(folder / "songs")
        wav(folder / "songs" / "long-8000-0.wav", 8_000, List(8_000 * 70) { 0.0 })
        songs = listOf("long-8000-0.wav", "long-48000-0.wav").map { song("Audiobooks/Quiet Orchard/$it") }
        val player = paused(QueueSource(SourceKind.BOOK, "book", "Quiet Orchard"))
        val both = buttons.run { listOf(skipForwardCommand, skipBackwardCommand) }
        assertEquals(listOf(true, true), both.map { it.enabled })
        assertEquals(listOf(listOf(30.0), listOf(30.0)), both.map { it.preferredIntervals.map { seconds -> (seconds as NSNumber).doubleValue } })
        val places = buttons.run { listOf(skipForwardCommand, nextTrackCommand, skipBackwardCommand, previousTrackCommand, previousTrackCommand) }.map { button ->
            press(button)
            player.engine.index to player.engine.positionMs
        }
        assertEquals(listOf(30_000L, 60_000L, 30_000L, 0L, 0L).map { 0 to it }, places)

        // While it plays, from where it is by now and not from the place last told.
        player.setPlayWhenReady(true)
        fun sinceTold() = sinceBootNanos() / 1_000_000 - player.transport.value.at
        until("2 s past the place told") { player.transport.value.playing && sinceTold() > 2_000 }
        val at = player.transport.value.positionMs + sinceTold()
        press(buttons.skipForwardCommand)
        assertEquals(at + 30_000.0, player.engine.positionMs.toDouble(), 500.0)
    }

    @Test
    fun `the lock screen gets a song's cover and never the one of a song skipped past`() {
        songs = listOf(song("Music/first-48-mono.wav"), song("Music/kelp.mp3", title = "Kelp Lighthouse"), song("Music/second-44-stereo.wav"))
        val player = paused()
        player.next()
        assertEquals<List<Any?>>(listOf("Kelp Lighthouse", null), listOf(MPMediaItemPropertyTitle, MPMediaItemPropertyArtwork).map { shown?.get(it) }, "the words wait for no cover")
        // Its cover's read began, and is not waited for: the main queue has had no turn since, so none can be told yet.
        player.next()
        assertFalse(mainUntil(1.seconds) { shown?.get(MPMediaItemPropertyArtwork) != null }, "the cover of the song skipped past")
        player.previous()
        assertTrue(mainUntil { shown?.get(MPMediaItemPropertyArtwork) != null }, "no cover: $shown")
        val cover = shown?.get(MPMediaItemPropertyArtwork) as MPMediaItemArtwork
        assertNotNull(cover.imageWithSize(cover.bounds.useContents { CGSizeMake(size.width, size.height) }))
        player.setPlayWhenReady(true)
        until("told it plays") { player.transport.value.playing }
        player.setPlayWhenReady(false)
        assertEquals<Any?>(cover, shown?.get(MPMediaItemPropertyArtwork), "another cover for the same song")
        player.next()
        assertNull(shown?.get(MPMediaItemPropertyArtwork), "the cover of the song before")
    }

    @Test
    fun `a song without a cover shows its folder's picture on the lock screen whole and small`() {
        FileSystem.SYSTEM.createDirectories(folder / "songs")
        val picture = UIGraphicsImageRenderer(CGSizeMake(3_000.0, 1_500.0), UIGraphicsImageRendererFormat().apply { scale = 1.0 }).PNGDataWithActions { }
        FileSystem.SYSTEM.write(folder / "songs" / "cover.png") { write(checkNotNull(picture.bytes).readBytes(picture.length.toInt())) }
        songs = listOf(song("Music/long-48000-0.wav"))
        paused()
        assertTrue(mainUntil { shown?.get(MPMediaItemPropertyArtwork) != null }, "no cover: $shown")
        assertEquals(1_024.0 to 512.0, (shown?.get(MPMediaItemPropertyArtwork) as MPMediaItemArtwork).bounds.useContents { size.width to size.height })
    }

    @Test
    fun `a cover whose file came after the first look is shown as its song plays`() {
        songs = listOf(song("Music/kelp.mp3"))
        away = true
        val player = paused()
        assertFalse(mainUntil(300.milliseconds) { shown?.get(MPMediaItemPropertyArtwork) != null }, "a cover of no file")
        away = false
        player.setPlayWhenReady(true)
        assertTrue(mainUntil { shown?.get(MPMediaItemPropertyArtwork) != null }, "no cover: $shown")
    }

    /** [test] with a second lock screen of [player] beside its own, its covers read by [read] and that told in [asks]. */
    private fun beside(player: IosPlayerGraph, campSpeed: MutableStateFlow<Speed?> = MutableStateFlow(null), read: (SongPicture) -> CoverFound<ByteArray>?, test: () -> Unit) {
        val own = CoroutineScope(Dispatchers.Main.immediate)
        val second = NowPlaying(player, library, settings, campSpeed, { path -> SongPicture.of(path, file(path), null) }, own, { _, _ -> { } }) { picture ->
            val began = TimeSource.Monotonic.markNow()
            read(picture).also { found -> asks.update { it + (began to (found != null)) } }
        }
        try {
            test()
        } finally {
            own.cancel()
            second.close()
        }
    }

    @Test
    fun `a cover that could not be read once is shown with nothing done to the player`() {
        val songsFolder = folder / "songs"
        longSong(songsFolder, "long-48000-0.wav")
        FileSystem.SYSTEM.write(songsFolder / "cover.jpg") { write(jpeg) }
        songs = listOf(song("Music/long-48000-0.wav"))
        // 0300: its files open, but which there are can't be read.
        chmod(songsFolder.toString(), 0xC0u)
        try {
            beside(paused(), read = SongPicture::read) {
                assertTrue(mainUntil { asks.value.isNotEmpty() }, "not asked for")
                assertEquals(listOf(false), asks.value.map { it.second }, "read from a folder that can't be")
                assertNull(shown?.get(MPMediaItemPropertyArtwork))
                chmod(songsFolder.toString(), 0x1C0u) // 0700
                assertTrue(mainUntil(20.seconds) { asks.value.size > 1 && shown?.get(MPMediaItemPropertyArtwork) != null }, "no cover after ${asks.value.size} tries: $shown")
                assertEquals(listOf(false, true), asks.value.map { it.second })
            }
        } finally {
            chmod(songsFolder.toString(), 0x1C0u)
        }
    }

    @Test
    fun `a cover that can never be read is asked for three times and then at the next thing told`() {
        songs = listOf(song("Music/long-48000-0.wav"))
        val campSpeed = MutableStateFlow<Speed?>(null)
        beside(paused(), campSpeed, { null }) {
            assertTrue(mainUntil(30.seconds) { asks.value.size == 3 }, "asked ${asks.value.size} times")
            val (first, second, third) = asks.value.map { it.first }
            assertTrue(second - first > 1.5.seconds && third - second > 9.seconds, "after ${second - first} and ${third - second}")
            assertFalse(mainUntil(1.seconds, turns = 0) { asks.value.size > 3 }, "asked on")
            // At once, so no wait of the tries before was still on.
            campSpeed.value = Speed(1f)
            assertTrue(mainUntil(5.seconds, turns = 0) { asks.value.size == 4 }, "not asked again")
        }
    }

    @Test
    fun `a folder's picture over 8 MB is left out as the song's cover is read and asked for once`() {
        FileSystem.SYSTEM.createDirectories(folder / "songs")
        songs = listOf(song("Music/long-48000-0.wav"))
        FileSystem.SYSTEM.write(folder / "songs" / "cover.jpg") { write(jpeg) }
        val player = paused()
        assertTrue(mainUntil { shown?.get(MPMediaItemPropertyArtwork) != null }, "no cover: $shown")
        FileSystem.SYSTEM.write(folder / "songs" / "cover.jpg") { write(jpeg + ByteArray(8 * 1024 * 1024)) }
        beside(player, read = SongPicture::read) {
            assertTrue(mainUntil { asks.value.isNotEmpty() }, "not asked for")
            // Past the second try at one that can't be read.
            assertFalse(mainUntil(4.seconds, turns = 0) { shown?.get(MPMediaItemPropertyArtwork) != null }, "a cover of over 8 MB")
            assertEquals(listOf(true), asks.value.map { it.second })
        }
    }

    @Test
    fun `a button pressed with nothing to play or a song whose file is gone answers so`() {
        val empty = player(read = false)
        assertEquals(MPRemoteCommandHandlerStatusSuccess, press(buttons.playCommand), "the songs are not read yet")
        library.value = LibraryState.Ready(Library.of(emptyList(), Settings()))
        until("the queues read") { empty.core.ready.value }
        assertEquals(8, pressed.size)
        assertEquals(setOf(MPRemoteCommandHandlerStatusNoActionableNowPlayingItem), pressed.values.map { it(1.0) }.toSet())
        library.value = LibraryState.Unreadable
        assertEquals(setOf(MPRemoteCommandHandlerStatusNoActionableNowPlayingItem), pressed.values.map { it(1.0) }.toSet(), "the songs can't be read")
        closed()

        songs = listOf(song("Music/gone.wav"))
        val gone = paused()
        assertEquals(MPRemoteCommandHandlerStatusNoSuchContent, press(buttons.playCommand))
        assertEquals(false to 0.0, gone.engine.playWhenReady to shownRate())
    }

    @Test
    fun `a Play iOS gives no sound for shows paused again`() {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = paused()
        refuses = true
        for (button in listOf(buttons.playCommand, buttons.togglePlayPauseCommand)) {
            shownAsPlaying()
            assertEquals(MPRemoteCommandHandlerStatusCommandFailed, press(button))
            assertEquals(false to 0.0, player.engine.playWhenReady to shownRate())
        }
        refuses = false
        assertEquals(MPRemoteCommandHandlerStatusSuccess, press(buttons.playCommand))
        assertTrue(player.engine.playWhenReady)
    }

    @Test
    fun `a Play tapped in KJB that iOS refuses is said once and one from the lock screen or headphones never`() {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = paused()
        val said = mutableListOf<ExtrasSaid>()
        scope.launch(Dispatchers.Unconfined) { player.extras.said.collect { said += it } }
        refuses = true
        player.setPlayWhenReady(true, tapped = true)
        pump()
        assertEquals(listOf<ExtrasSaid>(ExtrasSaid.Refused), said)
        press(buttons.playCommand)
        press(buttons.togglePlayPauseCommand)
        post(UIApplicationDidEnterBackgroundNotification)
        press(buttons.playCommand)
        post(UIApplicationWillEnterForegroundNotification)
        pump()
        assertEquals(1, said.size, "$said")

        refuses = false
        player.setPlayWhenReady(true, tapped = true)
        until("heard") { player.playing.value }
        post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeBegan)
        until("held") { player.states.suppressed }
        assertEquals(1, said.size, "$said")
        refuses = true
        player.setPlayWhenReady(true, tapped = true)
        pump()
        assertEquals(listOf<ExtrasSaid>(ExtrasSaid.Refused), said.drop(1))
    }

    @Test
    fun `a Play the player gives up on later shows paused again`() {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = paused()
        starts = false
        assertEquals(MPRemoteCommandHandlerStatusSuccess, press(buttons.playCommand))
        shownAsPlaying()
        until("given up") { !player.engine.playWhenReady }
        assertEquals(PausedBy.PHONE to 0.0, player.states.pausedFor to shownRate())
    }

    @Test
    fun `a Play tapped in KJB that the player gives up on is said once and one from the lock screen never`() {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = paused()
        val said = mutableListOf<ExtrasSaid>()
        scope.launch(Dispatchers.Unconfined) { player.extras.said.collect { said += it } }
        starts = false
        press(buttons.playCommand)
        until("given up") { !player.engine.playWhenReady }
        pump()
        assertEquals(emptyList(), said)
        player.setPlayWhenReady(true, tapped = true)
        until("given up again") { !player.engine.playWhenReady }
        pump()
        assertEquals(listOf<ExtrasSaid>(ExtrasSaid.Refused), said)
    }

    @Test
    fun `a Play while a live Camp waits at a song's end is no failed one but where iOS gives no sound`() {
        songs = listOf(song("Music/first-48-mono.wav"))
        // Else the player parks at its first song.
        camp.following = true
        val player = paused()
        player.engine.setPauseAtEndOfItems(true)
        player.engine.campWaits = true
        player.setPlayWhenReady(true)
        until("at the song's end") { player.engine.atItemEnd }
        assertEquals(MPRemoteCommandHandlerStatusSuccess, press(buttons.playCommand))
        refuses = true
        assertEquals(MPRemoteCommandHandlerStatusCommandFailed, press(buttons.playCommand))
    }

    @Test
    fun `the lock screen shows a call's hold as paused and plays on with its end`() {
        playingPast(1_000)
        assertEquals(1.0, shownRate())
        post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeBegan)
        until("held") { player!!.states.suppressed }
        output.engine.stop()
        assertTrue(mainUntil(each = { output.render() }) { shownRate() == 0.0 }, "in the call: $shown")
        post(AVAudioSessionInterruptionNotification, AVAudioSessionInterruptionTypeKey to AVAudioSessionInterruptionTypeEnded, AVAudioSessionInterruptionOptionKey to AVAudioSessionInterruptionOptionShouldResume)
        assertTrue(mainUntil(each = { output.render() }) { shownRate() == 1.0 }, "after it: $shown")
    }

    @Test
    fun `a services reset in a live Camp's held start shows paused`() {
        songs = listOf(song("Music/long-48000-0.wav"))
        val player = paused()
        assertTrue(player.states.campPlay { player.engine.campHold(true) })
        until("told as playing") { player.transport.value.playing }
        player.rebuild()
        assertEquals(false to 0.0, player.transport.value.playing to shownRate())
    }

    @Test
    fun `after a services reset the lock screen has the song paused and its buttons and a closed player leaves none`() {
        val player = playingPast(2_000)
        val before = pressed.toMap()
        assertEquals(8, before.size)
        player.rebuild()
        assertEquals(before.keys, pressed.keys)
        assertTrue(before.all { (button, does) -> pressed[button] !== does }, "not listened to anew")
        assertEquals(emptyList(), twice)
        assertEquals(0.0, shownRate())
        assertEquals(player.engine.positionMs / 1_000.0, shownSeconds(), 0.05)
        press(buttons.playCommand)
        assertTrue(player.engine.playWhenReady)
        closed()
        assertEquals(emptySet(), pressed.keys)
        assertNull(shown)
        assertFalse(buttons.nextTrackCommand.enabled)
    }
}
