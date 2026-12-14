package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.SecureRandom
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.HuddleCrypto
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.Friend
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Invite
import app.lyrify.huddle.Invites
import app.lyrify.huddle.Match
import app.lyrify.huddle.Received
import app.lyrify.huddle.SongFile
import app.lyrify.settings.DockTab
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * A friend's card opened (fx8, the owner's r5: a friend's card said Not in your library while its file came): the chip says
 * where the song's own file is, as the card opened gives it (HuddleSheets.kt, ReceivedSheet), and Not in your library
 * only for a card that came alone; a file left on the server till the owner downloads it says for how long (fx13). Made-up
 * names.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class ReceivedCardTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)
    private val file = SongFile("audio:mp3:" + "a1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", "kjb-huddle.up.railway.app", 327_680, 1, 9_000_000)

    @Test
    fun theChipSaysWhereTheSongFileIsAtEachStageAndNotInYourLibraryOnlyForACardAlone() {
        var arriving by mutableStateOf<IncomingFile?>(null)
        var wifiOnly by mutableStateOf(false)
        compose.setContent { Shell { HaveChip(Match.Missing, file = arriving?.let { it.stage to copyWords(CopyState.File(it), "Wren", wifiOnly) }) } }
        val activity = compose.activity
        val notHere = activity.getString(R.string.huddle_not_found)
        // A card alone: Not in your library (the card opened adds Get Wren's copy).
        compose.onNodeWithText(notHere).assertExists()
        for ((stage, words) in listOf(
            FileStage.WAITING to "Waiting for the song file",
            FileStage.RECEIVING to "Getting the song file: 40%",
            FileStage.SAVED to "Saved, adding to your library",
            FileStage.FAILED to "Couldn't receive this song",
            FileStage.EXPIRED to "This song expired",
            FileStage.NO_ROOM to "No room on your phone for this song",
        )) {
            arriving = IncomingFile(file.fileId, "f-wren", lantern, file, stage, got = 2)
            compose.waitForIdle()
            compose.onNodeWithText(words).assertExists()
            assertEquals(stage.name, 0, compose.onAllNodes(hasText(notHere)).fetchSemanticsNodes().size)
        }
        arriving = IncomingFile(file.fileId, "f-wren", lantern, file, FileStage.WAITING)
        wifiOnly = true
        compose.waitForIdle()
        compose.onNodeWithText("Waiting for Wi-Fi to get the song file").assertExists()
    }

    @Test
    fun aSongFileLeftOnTheServerSaysForHowLongAndItsButtonDownloadsIt() {
        // Download songs friends send me off (fx13): the file waits on the server till it expires, 3 days from its send.
        val waiting = file.copy(expiresAt = System.currentTimeMillis() + 3 * 24 * 60 * 60 * 1000L - 60_000)
        val held = IncomingFile(waiting.fileId, "f-wren", lantern, waiting, FileStage.HELD)
        val wren = Friend("f-wren", "Wren", "o", "i", "k", "k", "j", addedAt = 1, self = "s-wren", level = 2)
        compose.setContent {
            Shell {
                Column {
                    HaveChip(Match.Missing, file = held.stage to copyWords(CopyState.File(held), "Wren", wifiOnly = false))
                    FriendSongButton(wren, lantern, PeekOffer.Missing, CopyState.File(held), onPlay = {})
                }
            }
        }
        compose.onNodeWithText("Available to download for 3 days").assertExists()
        compose.onNodeWithText("Download").assertIsEnabled()
        assertEquals(0, compose.onAllNodes(hasText(compose.activity.getString(R.string.huddle_not_found))).fetchSemanticsNodes().size)
    }

    @Test
    fun aSongWhoseAudioIsAlreadyHereReadsAsAnySongInYourLibraryAndItsButtonIsPlay() {
        // u6 round 3, the owner's pick A: In your library with its check, as any received song you have, never "Already in
        // your library" (Camp Save's toast keeps those words).
        val had = IncomingFile(file.fileId, "f-wren", lantern, file, FileStage.SAVED, saved = "/storage/emulated/0/Music/Rips/Paper Lantern.mp3", had = true)
        val wren = Friend("f-wren", "Wren", "o", "i", "k", "k", "j", addedAt = 1, self = "s-wren", level = 2)
        compose.setContent {
            Shell {
                Column {
                    // Found: the library has the copy (CardMatcher's saved map), Play plays it.
                    HaveChip(Match.Found(app.lyrify.library.song("Music/Rips/Paper Lantern.mp3")), had = true)
                    // The library not read yet: still In your library (Grok review).
                    HaveChip(null, had = true)
                    // The library no longer lists it (deleted since): as any card, Not in your library (council).
                    HaveChip(Match.Missing, file = had.stage to copyWords(CopyState.File(had), "Wren", wifiOnly = false), had = true)
                    FriendSongButton(wren, lantern, PeekOffer.Missing, CopyState.File(had), onPlay = {})
                }
            }
        }
        assertEquals(2, compose.onAllNodes(hasText(compose.activity.getString(R.string.huddle_found))).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodes(hasText(compose.activity.getString(R.string.huddle_not_found))).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(hasText(compose.activity.getString(R.string.huddle_file_had))).fetchSemanticsNodes().size)
        // Its copy gone (the library no longer lists it): Get Wren's copy, never a Play that does nothing (council).
        compose.onNodeWithText("Get Wren's copy").assertIsEnabled()
    }

    @Test
    fun aSongSavedAndDeletedSinceOffersGetTheirCopyAndOneStillOnDiskSaysSaved() {
        val wren = Friend("f-wren", "Wren", "o", "i", "k", "k", "j", addedAt = 1, self = "s-wren", level = 2)
        val here = File.createTempFile("lantern", ".mp3").apply { deleteOnExit() }
        var saved by mutableStateOf(IncomingFile(file.fileId, "f-wren", lantern, file, FileStage.SAVED, saved = here.path))
        compose.setContent { Shell { FriendSongButton(wren, lantern, PeekOffer.Missing, CopyState.File(saved), onPlay = {}) } }
        compose.waitForIdle()
        // Saved, the library not listing it yet: as before.
        compose.onNodeWithText("Saved, adding to your library").assertIsNotEnabled()
        // Deleted since (council): their copy again, as for a song you had.
        saved = saved.copy(saved = here.path + ".gone")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Get Wren's copy")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Get Wren's copy").assertIsEnabled()
    }

    @Test
    fun aSongFileStillToComeSaysWaitingForWiFiOnlyOffWiFi() {
        // Wi-Fi only on (council): on Wi-Fi it is fetched or waits for its sender, never for Wi-Fi.
        runBlocking { Lyrify.settings(compose.activity).update { it.copy(huddle = it.huddle.copy(wifiOnly = true)) } }
        val waiting = IncomingFile(file.fileId, "f-wren", lantern, file, FileStage.WAITING)
        val wren = Friend("f-wren", "Wren", "o", "i", "k", "k", "j", addedAt = 1, self = "s-wren", level = 2)
        try {
            compose.setContent { Shell { FriendSongButton(wren, lantern, PeekOffer.Missing, CopyState.File(waiting), onPlay = {}) } }
            compose.waitForIdle()
            HuddleGraph.unmetered.value = true
            compose.waitForIdle()
            compose.onNodeWithText(compose.activity.getString(R.string.huddle_get_getting)).assertExists()
            HuddleGraph.unmetered.value = false
            compose.waitForIdle()
            compose.onNodeWithText("Waiting for Wi-Fi to get the song file").assertExists()
        } finally {
            HuddleGraph.unmetered.value = false
            runBlocking { Lyrify.settings(compose.activity).update { it.copy(huddle = it.huddle.copy(wifiOnly = false)) } }
        }
    }

    @Test
    fun aCardNotOpenedYetSaysNewInWordsOnTheHuddlePageAndInLibraryAndAnOpenedOneDoesNot() {
        val wren = Friend("f-wren", "Wren", "o", "i", "k", "k", "j", addedAt = 1, self = "s-wren", level = 2)
        val now = System.currentTimeMillis()
        val fresh = Received("r-fresh", wren.id, now - 60_000, Card(CardKind.SONG, listOf(lantern)))
        val opened = Received("r-opened", wren.id, now - 60_000, Card(CardKind.SONG, listOf(CardSong("Tide Bell", "Kit Calloway", "Harbour Glass", 200_000))), opened = true)
        compose.setContent {
            Shell {
                Column {
                    for (received in listOf(fresh, opened)) {
                        KeptPostcard(received, "Wren", friendColor(wren.id), matcher = null, tilt = 0f, onOpen = {}, onPlay = {})
                        FromCard(received, wren, now, matcher = null, Modifier, onOpen = {}, onSendBack = {}, onHide = {})
                    }
                }
            }
        }
        compose.waitForIdle()
        // The mark is a word on the card TalkBack reads with it: on the postcard and on Library's card of the one not opened.
        val marked = compose.onAllNodes(hasText(compose.activity.getString(R.string.huddle_new).uppercase())).fetchSemanticsNodes()
        assertEquals(2, marked.size)
        marked.forEach { card -> assertTrue(card.config[SemanticsProperties.Text].any { "Paper Lantern" in it.text }) }
    }

    @Test
    fun anInvitesLongNoteShowsAtMostFourLines() {
        val random = SecureRandom()
        val note = (1..25).joinToString(" ") { "made-up word $it" }
        val invite = Invite(HuddleCrypto.keyPair(random).public, ByteArray(Invites.TOKEN_BYTES).also(random::nextBytes), "Wren", Card(CardKind.SONG, listOf(lantern), note = note))
        // The code alone, as pasted: the sheet reads it as the link.
        compose.setContent { Shell { AcceptInviteSheet(Invites.link("made-up.example", invite, random).substringAfter('#'), onDismiss = {}, onPlay = {}) } }
        compose.waitUntil(5_000) { compose.onAllNodesWithText(note, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(note, substring = true, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        assertEquals(4, results.single().lineCount)
    }

    @Composable
    private fun Shell(content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
        CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides remember { ToastState() }) { LyrifyTheme(content = content) }
    }
}
