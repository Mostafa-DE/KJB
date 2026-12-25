package app.lyrify.ui

import android.content.Context
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import app.lyrify.library.SongRef
import app.lyrify.player.ExtrasSaid
import app.lyrify.player.PlayerExtras
import app.lyrify.player.PlayerUi
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueItem
import app.lyrify.player.QueueSource
import app.lyrify.player.SongState
import app.lyrify.player.SongStateStorage
import app.lyrify.player.SourceKind
import app.lyrify.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What every song action's toast says, with its icon, and how each queue's source reads, in the phone's own digits. Made-up names only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SaidTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** Each [Said], its words in English and its icon's file. */
    private val toasts = listOf(
        Triple(Said.PlaysNext, "Plays next", "ic_queue_play_next"),
        Triple(Said.AddedToQueue, "Added to queue", "ic_queues"),
        Triple(Said.AddedTo("Night Ferry", 1), "Added to Night Ferry", "ic_playlist_add"),
        Triple(Said.AddedTo("Night Ferry", 1234), "Added 1234 songs to Night Ferry", "ic_playlist_add"),
        Triple(Said.AddedTo("Night Ferry", 1, already = 2), "Added 1 song to Night Ferry, 2 already there", "ic_playlist_add"),
        Triple(Said.AddedTo("Night Ferry", 3, already = 11), "Added 3 songs to Night Ferry, 11 already there", "ic_playlist_add"),
        Triple(Said.AlreadyIn("Night Ferry", 1), "Already in Night Ferry", "ic_queues"),
        Triple(Said.AlreadyIn("Night Ferry", 5), "All 5 songs are already in Night Ferry", "ic_queues"),
        Triple(Said.Favourites(added = true), "Added to Favourites", "ic_favorite_fill"),
        Triple(Said.Favourites(added = false), "Removed from Favourites", "ic_favorite"),
        Triple(Said.AlreadyFavourite, "Already in Favourites", "ic_favorite_fill"),
        Triple(Said.Unavailable("Still arriving", app.lyrify.sharedui.R.drawable.ic_download), "Still arriving", "ic_download"),
        Triple(Said.Made("Night Ferry"), "Night Ferry made", "ic_playlist_add"),
        Triple(Said.RemovedFrom("Night Ferry"), "Removed from Night Ferry", "ic_playlist_remove"),
        Triple(Said.RemovedFromQueue, "Removed from queue", "ic_playlist_remove"),
        Triple(Said.Renamed, "Renamed", "ic_edit"),
        Triple(Said.PlaylistDeleted, "Playlist deleted", "ic_delete"),
        Triple(Said.Hidden(1), "Hidden", "ic_visibility_off"),
        Triple(Said.Hidden(7), "7 songs hidden", "ic_visibility_off"),
        Triple(Said.Unhidden(1), "Back in your library", "ic_visibility"),
        Triple(Said.Unhidden(7), "7 songs back in your library", "ic_visibility"),
        Triple(Said.FolderHidden, "Folder hidden", "ic_visibility_off"),
        Triple(Said.NotSaved, "Couldn't save. Try again.", "ic_error"),
        Triple(Said.CampAdded(added = true, 1, "Tide Bell"), "Tide Bell is in the Camp queue", "ic_local_fire_department"),
        Triple(Said.CampAdded(added = true, 4, "Tide Bell"), "Added 4 songs to the Camp", "ic_local_fire_department"),
        Triple(Said.CampAdded(added = false, 1, "Tide Bell"), "Couldn't add it to the Camp", "ic_local_fire_department"),
        Triple(Said.CampAdded(added = false, 4, "Tide Bell"), "Couldn't add them to the Camp", "ic_local_fire_department"),
    )

    @Test
    fun `every action's toast has its words and its icon`() = runTest {
        assertEquals(toasts, toasts.map { (said) -> shown(Outcome(said)).let { Triple(said, it.text, context.resources.getResourceEntryName(it.icon!!)) } })
    }

    @Test
    fun `only a change not stored is an error, and only one with an Undo offers it`() = runTest {
        assertEquals(listOf(Said.NotSaved), toasts.map { it.first }.filter { shown(Outcome(it)).tone == Tone.ERROR })
        assertEquals(null, shown(Outcome(Said.Renamed)).action)
        assertEquals("Undo", shown(Outcome(Said.Renamed) { true }).action)
    }

    @Test
    fun `an Undo runs once tapped, and one that could not be stored says so`() = runTest {
        for (stored in listOf(true, false)) {
            var undone = 0
            val state = ToastState()
            val said = async { state.say(Outcome(Said.Renamed) { undone++; stored }) }
            current(state, "Renamed").dismiss(acted = true)
            if (!stored) current(state, "Couldn't save. Try again.").dismiss()
            said.await()
            assertEquals(1, undone)
            assertEquals(null, state.current)
        }
    }

    private val toasted = ToastState()
    private val left = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val hinted = MutableStateFlow(false)
    private val told = PlayerExtras(object : SongStateStorage {
        override suspend fun load() = SongState()
        override suspend fun save(state: SongState) = true
    }, CoroutineScope(Dispatchers.Unconfined))
    private val refusal = "Can't play now. Are you on a call?"
    private val hint = "Your last queue is in Recent"

    /** The iPhone's refused Play, said by the shared code the shell shows on both: no Android player says it. */
    private fun ownNow() {
        compose.setContent {
            val base = rememberAndroidUiGraph(toasted)
            val graph = remember(base) {
                object : UiGraph by base {
                    override val extras = told
                    override val settings: SettingsStore = object : SettingsStore {
                        override val settings = flowOf(app.lyrify.settings.Settings())
                        override suspend fun update(change: (app.lyrify.settings.Settings) -> app.lyrify.settings.Settings) = true.also { hinted.value = true }
                    }
                    override val player = object : PlayerUiPort by base.player {
                        override val ui = MutableStateFlow<PlayerUi?>(null)
                        override val toRecent = left
                        override fun attach() = Unit
                        override fun detach() = Unit
                    }
                }
            }
            CompositionLocalProvider(LocalToasts provides toasted, LocalUiGraph provides graph) { rememberOwnNow() }
        }
        compose.waitForIdle()
    }

    private fun until(what: String, done: () -> Boolean) = compose.waitUntil(what, 10_000) {
        compose.waitForIdle()
        done()
    }

    /** What was read off the main thread by now is on it. */
    private fun settled() = repeat(20) {
        Thread.sleep(20)
        compose.waitForIdle()
    }

    @Test
    fun `a refused Play is read out over the place taken before it and the hint of the queue left comes after it`() {
        ownNow()
        told.say(ExtrasSaid.Resumed("Music/Tide Bell.mp3", 62_000))
        told.say(ExtrasSaid.Refused)
        until("the refusal") { toasted.current?.toast?.text == refusal }
        settled()
        assertEquals(refusal, toasted.current?.toast?.text)
        left.tryEmit(Unit)
        until("the hint is said") { hinted.value }
        settled()
        assertEquals(refusal, toasted.current?.toast?.text)
        toasted.current?.dismiss()
        until("the hint") { toasted.current?.toast?.text == hint }
        toasted.current?.dismiss()
        compose.waitForIdle()
        assertEquals(null, toasted.current)
    }

    @Test
    fun `a Play refused late is read out over the hint of the queue left and the hint comes back once`() {
        ownNow()
        left.tryEmit(Unit)
        until("the hint") { toasted.current?.toast?.text == hint }
        told.say(ExtrasSaid.Refused)
        until("the refusal") { toasted.current?.toast?.text == refusal }
        toasted.current?.dismiss()
        settled()
        assertEquals(hint, toasted.current?.toast?.text)
        toasted.current?.dismiss()
        settled()
        assertEquals(null, toasted.current)
    }

    @Test
    fun `the place a refused Play would have gone on from is not told after the refusal`() {
        ownNow()
        told.say(ExtrasSaid.Resumed("Music/Tide Bell.mp3", 62_000))
        until("the place") { toasted.current?.toast?.text == "Resumed at 1:02" }
        told.say(ExtrasSaid.Refused)
        until("the refusal") { toasted.current?.toast?.text == refusal }
        settled()
        toasted.current?.dismiss()
        settled()
        assertEquals(null, toasted.current)
    }

    @Test
    fun `in Arabic a toast's counts are in the phone's own digits, and in Swedish plain`() {
        val counted = listOf(Said.AddedTo("Night Ferry", 1234), Said.AddedTo("Night Ferry", 3, already = 11), Said.AlreadyIn("Night Ferry", 5), Said.Hidden(7), Said.Unhidden(7))
        for ((language, digits) in listOf("ar-rEG" to '\u0660', "sv-rSE" to '0')) {
            RuntimeEnvironment.setQualifiers(language)
            fun String.own() = map { if (it in '0'..'9') digits + (it - '0') else it }.joinToString("")
            assertEquals(
                listOf("Added 1234 songs to Night Ferry", "Added 3 songs to Night Ferry, 11 already there", "All 5 songs are already in Night Ferry", "7 songs hidden", "7 songs back in your library").map { it.own() },
                runBlocking { counted.map { saidText(it) } },
            )
        }
    }

    @Test
    fun `every queue's source reads as its place in the app`() {
        var names = emptyMap<SourceKind, String>()
        var songs = ""
        compose.setContent {
            names = SourceKind.entries.associateWith { sourceLabel(QueueSource(it, "key", "Wren")) }
            songs = sourceLabel(QueueSource(SourceKind.SONGS, "songs", ""))
        }
        compose.waitForIdle()
        assertEquals(
            mapOf(
                SourceKind.SONGS to "Wren", SourceKind.ALBUM to "Album · Wren", SourceKind.ARTIST to "Artist · Wren", SourceKind.FOLDER to "Folder · Wren",
                SourceKind.GENRE to "Genre · Wren", SourceKind.PLAYLIST to "Playlist · Wren", SourceKind.FAVOURITES to "Favourites", SourceKind.MOST_PLAYED to "Most played",
                SourceKind.RECENTLY_PLAYED to "Recently played", SourceKind.RECENTLY_ADDED to "Recently added", SourceKind.SEARCH to "Search · Wren", SourceKind.PICKED to "Picked · Wren",
                SourceKind.OPENED to "Opened file", SourceKind.BOOK to "Book · Wren", SourceKind.SUGGESTIONS to "Wren", SourceKind.HUDDLE to "From Wren",
                SourceKind.NOT_PLAYED to "Not played", SourceKind.CAMP to "Wren's Camp",
            ),
            names,
        )
        assertEquals("Songs", songs)
    }

    @Test
    fun `a queue is named on its page and in the Queue sheet as in the car, whatever it plays and on either clock`() {
        // Two of each source, so each made name has its number; Picked has its size, one song and three.
        val queues = SourceKind.entries.flatMap { kind -> listOf(1, 3).map { kind to it } }.mapIndexed { at, (kind, songs) ->
            Queue("q$at", QueueSource(kind, "key $at", "Wren"), List(songs) { QueueItem(it.toLong(), SongRef("Music/Made up/Tide Bell $it.mp3")) }, startedAt = 1_798_135_200_000)
        }
        val book = QueueBook(queues + queues.first().copy(id = "named", name = "Night Ferry"))
        var clock by mutableStateOf("12")
        var all = emptyMap<String, String>()
        var each = emptyList<String>()
        compose.setContent {
            key(clock) {
                all = queueLabels(book)
                each = book.queues.map { queueLabel(book, it) }
            }
        }
        val car = listOf("12", "24").map { hours ->
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, hours)
            clock = hours
            compose.waitForIdle()
            assertEquals(app.lyrify.player.queueLabels(context, book), all)
            assertEquals(book.queues.map { app.lyrify.player.queueLabel(context, book, it) }, each)
            all
        }
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, null)
        assertEquals("Night Ferry", car[0]["named"])
        assertEquals("the clock shows in every made name", book.queues.size - 1, book.queues.count { car[0][it.id] != car[1][it.id] })
    }

    private suspend fun shown(outcome: Outcome): Toast = withContext(Dispatchers.Default) {
        val state = ToastState()
        val said = async { state.say(outcome) }
        val shown = current(state)
        shown.dismiss()
        said.await()
        shown.toast
    }

    /** The message on screen once it is there ([text], when given): its words may be read off the main thread, so in real time. */
    private suspend fun current(state: ToastState, text: String? = null): ToastState.Shown = withContext(Dispatchers.Default) {
        withTimeout(5_000) {
            while (state.current == null || text != null && state.current?.toast?.text != text) delay(5)
            state.current!!
        }
    }
}
