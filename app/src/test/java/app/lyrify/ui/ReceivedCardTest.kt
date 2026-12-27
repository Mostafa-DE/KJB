package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardMatcher
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.HuddleFiles
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleLog
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.KeepAnswer
import app.lyrify.huddle.Match
import app.lyrify.huddle.Messages
import app.lyrify.huddle.Received
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.SongFilesPort
import app.lyrify.huddle.cardMatcher
import app.lyrify.library.LibraryGraph
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.player.PlayerUiPort
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.SourceKind
import app.lyrify.player.Transport
import app.lyrify.player.playerUi
import app.lyrify.settings.DockTab
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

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
        compose.setContent { Shell { HaveChip(Match.Missing, file = arriving?.let { it.shown { true } to copyWords(CopyState.File(it), "Wren", wifiOnly) }) } }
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
                    HaveChip(Match.Missing, file = held.shown { true } to copyWords(CopyState.File(held), "Wren", wifiOnly = false))
                    FriendSongButton(wren, lantern, PeekOffer.Missing, CopyState.File(held), onPlay = {})
                }
            }
        }
        compose.onNodeWithText("Available to download for 3 days").assertExists()
        compose.onNodeWithText("Download").assertIsEnabled()
        assertEquals(0, compose.onAllNodes(hasText(compose.activity.getString(R.string.huddle_not_found))).fetchSemanticsNodes().size)
    }

    @Test
    fun aSongThatHasNotComeAndThatThisPhoneCannotPlaySaysSoAndIsNotOffered() {
        // Council r3, nit 1: Download fetched the whole file, and only then said that it can't play. Nor is one that did not come asked for again.
        val waiting = file.copy(expiresAt = System.currentTimeMillis() + 3 * 24 * 60 * 60 * 1000L - 60_000)
        val wren = Friend("f-wren", "Wren", "o", "i", "k", "k", "j", addedAt = 1, self = "s-wren", level = 2)
        var held by mutableStateOf(IncomingFile(waiting.fileId, "f-wren", lantern, waiting, FileStage.HELD))
        var iphone by mutableStateOf(true)
        var android: UiGraph? = null
        var lost = 0
        var coming = 0
        compose.setContent {
            Shell(graph = { app ->
                android = app
                object : UiGraph by app {
                    override fun plays(ending: String) = if (iphone) ending != "opus" else app.plays(ending)
                }
            }) {
                lost = LocalBrandColors.current.highlightContainer.toArgb()
                coming = MaterialTheme.colorScheme.surfaceContainerHighest.toArgb()
                Column {
                    val graph = LocalUiGraph.current
                    HaveChip(Match.Missing, Modifier.testTag("chip"), file = held.shown(graph::plays) to copyWords(CopyState.File(held), "Wren", wifiOnly = false))
                    FriendSongButton(wren, lantern, PeekOffer.Missing, CopyState.File(held), onPlay = {})
                }
            }
        }
        val never = sharedWords("huddle_file_never_plays")
        val offered = mapOf(
            FileStage.HELD to listOf("Available to download for 3 days", sharedWords("huddle_download")),
            FileStage.OTHER_COPY to listOf(sharedWords("huddle_file_other_copy"), sharedWords("huddle_get_it")),
            FileStage.FAILED to listOf(sharedWords("huddle_file_failed"), sharedWords("huddle_get_failed")),
            FileStage.NO_ROOM to listOf(sharedWords("huddle_file_no_room"), sharedWords("huddle_get_no_room")),
            FileStage.EXPIRED to listOf(sharedWords("huddle_file_expired"), sharedWords("huddle_file_ask_again", "Wren")),
        )
        for ((stage, words) in offered) for ((phone, ext, plays) in listOf(Triple(true, "opus", false), Triple(true, "mp3", true), Triple(false, "opus", true))) {
            iphone = phone
            held = held.copy(stage = stage, file = waiting.copy(ext = ext))
            compose.waitForIdle()
            val said = (words + never).flatMap { text -> compose.onAllNodes(hasText(text)).fetchSemanticsNodes().map { text } }
            assertEquals("$stage, $ext, an iPhone: $phone", if (plays) words else listOf(never, never), said)
            assertEquals("$stage, $ext, an iPhone: $phone", if (plays) stage else FileStage.FAILED, held.shown { it != "opus" || !phone })
            compose.onAllNodes(hasText(if (plays) words.last() else never)).onLast().run { if (plays) assertIsEnabled() else assertIsNotEnabled() }
            val onItsWay = plays && stage in setOf(FileStage.HELD, FileStage.OTHER_COPY)
            assertEquals("$stage, $ext, an iPhone: $phone: drawn as lost, as coming", !onItsWay to onItsWay, coloursOf(compose.onNodeWithTag("chip")).let { (lost in it) to (coming in it) })
        }
        assertTrue(checkNotNull(android).plays("opus"))
    }

    @Test
    fun aPostcardOfASongStillOnTheServerIsDrawnAsLostWhenThisPhoneCannotPlayItAndAsComingWhenItCan() {
        val waiting = file.copy(expiresAt = System.currentTimeMillis() + 3 * 24 * 60 * 60 * 1000L - 60_000)
        val card = Received("c-lantern", "f-wren", System.currentTimeMillis(), Card(CardKind.SONG, listOf(lantern), file = waiting))
        val incoming = MutableStateFlow(emptyMap<String, IncomingFile>())
        var lost = 0
        var coming = 0
        compose.setContent {
            Shell(graph = { app ->
                object : UiGraph by app {
                    override fun plays(ending: String) = ending != "opus"
                    override val songFiles = object : SongFilesPort by app.songFiles { override val cards = incoming }
                }
            }) {
                lost = LocalBrandColors.current.highlightContainer.toArgb()
                coming = MaterialTheme.colorScheme.surfaceContainerHighest.toArgb()
                KeptPostcard(card, "Wren", friendColor("f-wren"), cardMatcher(emptyList()), tilt = 0f, onOpen = {}, onPlay = {})
            }
        }
        val drawn = listOf("opus" to sharedWords("huddle_file_never_plays"), "mp3" to "Available to download for 3 days").associate { (ext, words) ->
            incoming.value = mapOf(waiting.fileId to IncomingFile(waiting.fileId, "f-wren", lantern, waiting.copy(ext = ext), FileStage.HELD))
            compose.waitForIdle()
            // The chip's words alone, on its ground: the postcard has other colours.
            ext to coloursOf(compose.onNodeWithText(words, useUnmergedTree = true)).let { (lost in it) to (coming in it) }
        }
        assertEquals(mapOf("opus" to (true to false), "mp3" to (false to true)), drawn)
    }

    @Test
    fun aListsChipSaysHowManyOfItsSongsAreHereOfHowMany() {
        compose.setContent { Shell { HaveChip(null, some = 3 to 12) } }
        compose.onNodeWithText("3 of 12 in your library").assertExists()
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
                    HaveChip(Match.Missing, file = had.shown { true } to copyWords(CopyState.File(had), "Wren", wifiOnly = false), had = true)
                    FriendSongButton(wren, lantern, PeekOffer.Missing, CopyState.File(had), onPlay = {})
                }
            }
        }
        assertEquals(2, compose.onAllNodes(hasText(sharedWords("huddle_found"))).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodes(hasText(compose.activity.getString(R.string.huddle_not_found))).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(hasText(sharedWords("huddle_file_had"))).fetchSemanticsNodes().size)
        // Its copy gone (the library no longer lists it): Get Wren's copy, never a Play that does nothing (council).
        compose.onNodeWithText("Get Wren's copy").assertIsEnabled()
    }

    @Test
    fun aSavedSongTheIphoneCannotPlaySaysSoNeverThatItIsBeingAddedAndAndroidsIsAddedAsBefore() {
        // The iPhone's library lists only what it plays, so "adding to your library" would stay for ever, and with the same
        // audio here already (had) so would Get Wren's copy.
        val wren = Friend("f-wren", "Wren", "o", "i", "k", "k", "j", addedAt = 1, self = "s-wren", level = 2)
        var saved by mutableStateOf(IncomingFile(file.fileId, "f-wren", lantern, file, FileStage.SAVED))
        var lost = 0
        var coming = 0
        compose.setContent {
            Shell(graph = { app ->
                object : UiGraph by app {
                    override val songFiles = object : SongFilesPort by app.songFiles {
                        override suspend fun onDisk(path: String) = true
                    }
                }
            }) {
                lost = LocalBrandColors.current.highlightContainer.toArgb()
                coming = MaterialTheme.colorScheme.surfaceContainerHighest.toArgb()
                Column {
                    HaveChip(Match.Missing, Modifier.testTag("chip"), file = saved.shown { true } to copyWords(CopyState.File(saved), "Wren", wifiOnly = false), had = saved.hadHere)
                    FriendSongButton(wren, lantern, PeekOffer.Missing, CopyState.File(saved), onPlay = {})
                }
            }
        }
        val adding = "Saved, adding to your library"
        val cannotPlay = "Saved, but it can't play on this phone"
        val notHere = compose.activity.getString(R.string.huddle_not_found)
        val getCopy = "Get Wren's copy"
        for (had in listOf(false, true)) for ((path, plays) in listOf(
            "kjb-docs:/Paper Lantern.opus" to false,
            "kjb-docs:/Paper Lantern.OGG" to false,
            "kjb-docs:/Paper Lantern.oga" to false,
            "kjb-docs:/Paper Lantern.mka" to false,
            "kjb-docs:/Paper Lantern.webm" to false,
            "kjb-docs:/Paper Lantern.lowtide" to false,
            "kjb-docs:/Paper Lantern.mp3" to true,
            "/storage/emulated/0/Music/kjb/Paper Lantern.opus" to true,
        )) {
            saved = saved.copy(saved = path, had = had)
            compose.waitForIdle()
            // The chip's words, then the button's. Here already and not listed, it was deleted since: Not in your library.
            val words = if (!plays) listOf(cannotPlay, cannotPlay) else if (had) listOf(notHere, getCopy) else listOf(adding, adding)
            assertEquals("$path, had: $had", words, listOf(cannotPlay, adding, notHere, getCopy).flatMap { text -> compose.onAllNodes(hasText(text)).fetchSemanticsNodes().map { text } })
            // On the coral of a song not to be had, not on the ground of one on its way.
            val drawn = coloursOf(compose.onNodeWithTag("chip"))
            assertEquals("$path, had: $had: drawn as lost, as coming", (words[0] != adding) to (words[0] == adding), (lost in drawn) to (coming in drawn))
        }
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
            compose.onNodeWithText("Getting the song…").assertExists()
            HuddleGraph.unmetered.value = false
            compose.waitForIdle()
            compose.onNodeWithText("Waiting for Wi-Fi to get the song file").assertExists()
        } finally {
            HuddleGraph.unmetered.value = false
            runBlocking { Lyrify.settings(compose.activity).update { it.copy(huddle = it.huddle.copy(wifiOnly = false)) } }
        }
    }

    @Test
    fun aFriendsCardSaysTheirSongByItsArtistAndACardThatCameTodayItsTime() {
        // The shared helpers' call sites (U2d0b): Listening now's card says the song by its artist to TalkBack, and a card
        // from a friend says the time it came today.
        val wren = Friend("f-wren", "Wren", "o", "i", "k", "k", "j", addedAt = 1, self = "s-wren", level = 2)
        val now = System.currentTimeMillis()
        val received = Received("m1", "f-wren", now, Card(CardKind.SONG, listOf(lantern)))
        compose.setContent {
            Shell {
                Column {
                    FriendCard(FriendNow(wren, FriendPlay("f-wren", now, lantern), playing = true), PeekOffer.Missing, null, "Wren", onPlay = {}, onOpen = {}, onSend = {}, onMore = {})
                    FromCard(received, wren, now, null, Modifier, onOpen = {}, onSendBack = {}, onHide = {})
                }
            }
        }
        compose.onNode(hasContentDescription("Wren, Playing now, Paper Lantern by Kit Calloway", substring = true)).assertExists()
        compose.onNodeWithText("· " + clockTime(now), useUnmergedTree = true).assertExists()
    }

    @Test
    fun anInviteFromAPlaylistWithNoSongsLeftOpensAndNamesThePlaylist() {
        // The invite reads a song only for a song's card (Send to a friend closes on an empty playlist first, HuddleSheets.kt).
        // Any failure to open is caught, so it fails by assertion.
        val failure = runCatching {
            compose.setContent { Shell { InviteTicketSheet(Card(CardKind.PLAYLIST, emptyList(), name = "Night Ferry"), onDismiss = {}) } }
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Playlist · Night Ferry", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        }.exceptionOrNull()
        assertNull(failure?.toString(), failure)
        compose.onNodeWithText("Invite a friend").assertExists()
    }

    @Test
    fun anAlbumsGetItAsksTheFriendsPhoneThroughTheGraphsSongFiles() {
        // u-plan.md U2e: the card opened reads friends' song files through UiGraph, so the iPhone's asks go its own way.
        val activity = compose.activity
        val wren = Friend("f-wren", "Wren", "o", "i", "k", "k", "j", addedAt = 1, self = "s-wren", level = Messages.LEVEL)
        val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 180_000)
        val history = Huddle::class.java.getDeclaredField("history").apply { isAccessible = true }.get(HuddleGraph.huddle(activity)) as HuddleLog
        runBlocking {
            HuddleFiles.of(activity).change { HuddleState(name = "Me", self = "s-me", friends = listOf(wren)) }
            assertTrue(history.keep(listOf(Received("c-glass", wren.id, System.currentTimeMillis(), Card(CardKind.ALBUM, listOf(lantern, bell), name = "Harbour Glass"))), playsFrom = 0))
        }
        val asked = mutableListOf<Pair<String, CardSong>>()
        try {
            compose.setContent {
                Shell(graph = { app ->
                    object : UiGraph by app {
                        override val cardMatcher = MutableStateFlow<CardMatcher?>(cardMatcher(emptyList()))
                        override val songFiles = object : SongFilesPort by app.songFiles {
                            override suspend fun getCopy(friendId: String, song: CardSong): Boolean = true.also { asked += friendId to song }
                        }
                    }
                }) {
                    ReceivedHost("c-glass", onPlayer = {}, onSendBack = {}, onClose = {})
                }
            }
            // Bounded, so a card that never opens fails by the count below.
            runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasText("Get it")).fetchSemanticsNodes().size == 2 } }
            assertEquals(2, compose.onAllNodes(hasText("Get it")).fetchSemanticsNodes().size)
            compose.onAllNodes(hasText("Get it"))[1].performClick()
            runCatching { compose.waitUntil(5_000) { asked.isNotEmpty() } }
            assertEquals(listOf(wren.id to bell), asked)
        } finally {
            runBlocking { history.forget(wren.id) }
        }
    }

    @Test
    fun anotherCopysGetItAndNoThanksGoThroughTheGraphsSongFiles() {
        // The card's file with another version here (u6): Get it downloads it, No thanks declines it, each through UiGraph.
        val activity = compose.activity
        val wren = Friend("f-wren", "Wren", "o", "i", "k", "k", "j", addedAt = 1, self = "s-wren", level = Messages.LEVEL)
        val history = Huddle::class.java.getDeclaredField("history").apply { isAccessible = true }.get(HuddleGraph.huddle(activity)) as HuddleLog
        runBlocking {
            HuddleFiles.of(activity).change { HuddleState(name = "Me", self = "s-me", friends = listOf(wren)) }
            assertTrue(history.keep(listOf(Received("c-lantern", wren.id, System.currentTimeMillis(), Card(CardKind.SONG, listOf(lantern), file = file))), playsFrom = 0))
        }
        val asked = mutableListOf<String>()
        val toasts = ToastState()
        try {
            compose.setContent {
                Shell(toasts = toasts, graph = { app ->
                    object : UiGraph by app {
                        override val cardMatcher = MutableStateFlow<CardMatcher?>(cardMatcher(emptyList()))
                        override val songFiles = object : SongFilesPort by app.songFiles {
                            override val cards = MutableStateFlow(mapOf(file.fileId to IncomingFile(file.fileId, wren.id, lantern, file, FileStage.OTHER_COPY)))
                            override suspend fun download(fileId: String) {
                                asked += "download $fileId"
                            }

                            override suspend fun decline(fileId: String): Boolean = true.also { asked += "decline $fileId" }
                        }
                    }
                }) {
                    ReceivedHost("c-lantern", onPlayer = {}, onSendBack = {}, onClose = {})
                }
            }
            // Bounded, so a card that never opens fails by the count below.
            runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasText("No thanks")).fetchSemanticsNodes().isNotEmpty() } }
            compose.onNodeWithText("Get it").performClick()
            runCatching { compose.waitUntil(5_000) { asked.size == 1 } }
            compose.onNodeWithText("No thanks").performClick()
            runCatching { compose.waitUntil(5_000) { asked.size == 2 } }
            compose.runOnIdle { assertEquals(listOf("download ${file.fileId}", "decline ${file.fileId}"), asked) }
            // Declined, so no "no answer" toast.
            compose.runOnIdle { assertNull(toasts.current) }
        } finally {
            runBlocking { history.forget(wren.id) }
        }
    }

    @Test
    fun aFriendsSongNotPlayedYetHasADotThatTalkBackReadsTillItsPlayCounts() {
        var card by mutableStateOf(Received("c-lantern", "f-wren", System.currentTimeMillis(), Card(CardKind.SONG, listOf(lantern)), opened = true, played = false))
        compose.setContent { Shell { KeptPostcard(card, "Wren", friendColor("f-wren"), cardMatcher(emptyList()), tilt = 0f, onOpen = {}, onPlay = {}) } }
        fun dots() = compose.onAllNodes(hasContentDescription("Not played yet", substring = true)).fetchSemanticsNodes().size
        assertEquals(1, dots())
        card = card.copy(played = true)
        compose.waitForIdle()
        assertEquals(0, dots())
    }

    @Test
    fun aSongOnListenFirstSaysItsDaysAndThatItGoesAndPlayAndKeepAreItsOwn() {
        val activity = compose.activity
        val wren = Friend("f-wren", "Wren", "o", "i", "k", "k", "j", addedAt = 1, self = "s-wren", level = Messages.LEVEL)
        val history = Huddle::class.java.getDeclaredField("history").apply { isAccessible = true }.get(HuddleGraph.huddle(activity)) as HuddleLog
        runBlocking {
            HuddleFiles.of(activity).change { HuddleState(name = "Me", self = "s-me", friends = listOf(wren)) }
            assertTrue(history.keep(listOf(Received("c-lantern", wren.id, System.currentTimeMillis(), Card(CardKind.SONG, listOf(lantern), file = file))), playsFrom = 0))
        }
        val row = IncomingFile(file.fileId, wren.id, lantern, file, FileStage.SAVED, got = 5, saved = "/data/listen/${file.fileId}.mp3", listen = true)
        val rows = MutableStateFlow(mapOf(file.fileId to row))
        val days = mutableStateOf(7)
        val inQueues = MutableStateFlow<Set<String>?>(null)
        val asked = mutableListOf<String>()
        var answer = KeepAnswer.NOT_SAVED
        val toasts = ToastState()
        try {
            compose.setContent {
                Shell(toasts = toasts, graph = { app ->
                    object : UiGraph by app {
                        override val cardMatcher = MutableStateFlow<CardMatcher?>(cardMatcher(emptyList()))
                        override val songFiles = object : SongFilesPort by app.songFiles {
                            override val cards = rows
                            override val incoming = rows
                            override fun daysLeft(file: IncomingFile): Int = days.value
                            override val queued = inQueues
                            override fun listen(file: IncomingFile): Song? = theirs(file)
                            override suspend fun onDisk(path: String): Boolean = true
                            override suspend fun keep(fileId: String, other: Boolean): KeepAnswer = answer.also { asked += "keep $fileId $other" }
                        }
                        override val player = playing(app, asked)
                    }
                }) {
                    ReceivedHost("c-lantern", onPlayer = {}, onSendBack = {}, onClose = {})
                }
            }
            fun shown(words: String): Int {
                compose.waitUntil(40_000) { compose.onAllNodes(hasText(words)).fetchSemanticsNodes().isNotEmpty() }
                return compose.onAllNodes(hasText(words)).fetchSemanticsNodes().size
            }
            assertTrue("day 0", shown("Goes away in 7 days") > 0)
            assertEquals("as the setting says it", "Play it from the card, then tap Keep to add it to your library. It goes after 7 days if you don't", sharedWords("set_huddle_listen_first_text"))
            assertEquals("said where Keep is", 1, shown("Songs you listen to first go after 7 days. Tap Keep and it stays."))
            compose.onNode(hasText("Play")).performClick()
            compose.runOnIdle { assertEquals("their copy, by its own address", listOf("play kjbfile://${file.fileId} from Wren"), asked) }
            asked.clear()
            compose.onNode(hasText("Keep")).performClick()
            runCatching { compose.waitUntil(5_000) { toasts.current != null } }
            compose.runOnIdle {
                assertEquals("kept at once, no question first", listOf("keep ${file.fileId} false"), asked)
                assertEquals("a Keep that failed says so", sharedWords("lib_not_saved"), toasts.current?.toast?.text)
            }
            for ((said, words) in listOf(KeepAnswer.SAVED to "Saved, adding to your library", KeepAnswer.HAD to "Already in your library", KeepAnswer.NOT_READ to "KJB can't read your music yet")) {
                answer = said
                compose.onNode(hasText("Keep")).performClick()
                runCatching { compose.waitUntil(5_000) { toasts.current?.toast?.text == words } }
                compose.runOnIdle { assertEquals("$said", words, toasts.current?.toast?.text) }
            }
            val note = "Songs you listen to first go after 7 days. Tap Keep and it stays."
            fun leaving() = compose.onAllNodes(hasText("Goes away in", substring = true) or hasText(note)).fetchSemanticsNodes().size
            inQueues.value = setOf("kjbfile://${file.fileId}")
            assertTrue("in a queue", shown("Not in your library yet") > 0)
            assertEquals(0, leaving())
            inQueues.value = setOf("kjbfile://another")
            assertTrue("in none", shown("Goes away in 7 days") > 0)
            assertEquals(1, shown(note))
            rows.value = mapOf(file.fileId to row.copy(yes = true))
            assertTrue("to be kept", shown("Not in your library yet") > 0)
            assertEquals(0, leaving())
            rows.value = mapOf(file.fileId to row)
            days.value = 1
            compose.waitForIdle()
            assertTrue("day 6", shown("Goes away in 1 day") > 0)
            rows.value = mapOf(file.fileId to row.copy(stage = FileStage.EXPIRED, saved = null))
            assertTrue("day 8", shown("Gone after 7 days") > 0)
            assertEquals(0, compose.onAllNodes(hasText("Keep")).fetchSemanticsNodes().size)
            rows.value = mapOf(file.fileId to row.copy(stage = FileStage.EXPIRED, saved = null, got = 0))
            assertTrue("one that never came", shown("This song expired") > 0)
        } finally {
            runBlocking { history.forget(wren.id) }
        }
    }

    /** The song of [file]'s own copy as its card plays it. */
    private fun theirs(file: IncomingFile) = Song(SongRef("kjbfile://${file.fileId}"), file.song.title, file.song.artist, file.song.album, null, file.song.durationMs, null, null, null, null, "", null, null, file.file.size, "audio/mpeg")

    /** [app]'s player, what it is asked to play noted in [asked] in its place. */
    private fun playing(app: UiGraph, asked: MutableList<String>) = object : PlayerUiPort by app.player {
        override fun play(songs: List<SongRef>, start: Int, source: QueueSource) {
            asked += "play ${songs.joinToString { it.path }} from ${source.name}"
        }
    }

    @Test
    fun aPostcardsPlayStartsASongOnListenFirstAtOnceAndOpensTheCardOfOneStillComing() {
        val activity = compose.activity
        val wren = Friend("f-wren", "Wren", "o", "i", "k", "k", "j", addedAt = 1, self = "s-wren", level = Messages.LEVEL)
        val history = Huddle::class.java.getDeclaredField("history").apply { isAccessible = true }.get(HuddleGraph.huddle(activity)) as HuddleLog
        val coming = file.copy(fileId = "Y29taW5nY29taW5nY29taW5n")
        val bell = lantern.copy(title = "Tide Bell")
        runBlocking {
            HuddleFiles.of(activity).change { HuddleState(name = "Me", self = "s-me", friends = listOf(wren)) }
            assertTrue(history.keep(listOf(file, coming).map { Received("c-${it.fileId}", wren.id, System.currentTimeMillis(), Card(CardKind.SONG, listOf(if (it == coming) bell else lantern), file = it)) }, playsFrom = 0))
        }
        val here = IncomingFile(file.fileId, wren.id, lantern, file, FileStage.SAVED, got = 5, saved = "/data/listen/${file.fileId}.mp3", listen = true)
        val rows = MutableStateFlow(mapOf(file.fileId to here, coming.fileId to IncomingFile(coming.fileId, wren.id, bell, coming, FileStage.RECEIVING, got = 1, listen = true)))
        val asked = mutableListOf<String>()
        var card by mutableStateOf<String?>("c-${coming.fileId}")
        try {
            compose.setContent {
                Shell(graph = { app ->
                    object : UiGraph by app {
                        override val cardMatcher = MutableStateFlow<CardMatcher?>(cardMatcher(emptyList()))
                        override val songFiles = object : SongFilesPort by app.songFiles {
                            override val cards = rows
                            override val incoming = rows
                            override fun daysLeft(file: IncomingFile): Int = 7
                            override fun listen(file: IncomingFile): Song? = theirs(file).takeIf { file.stage == FileStage.SAVED }
                        }
                        override val player = playing(app, asked)
                    }
                }) {
                    ReceivedHost(card, onPlayer = {}, onSendBack = {}, playNow = true, onClose = {})
                }
            }
            runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasText("Getting the song file: 20%")).fetchSemanticsNodes().isNotEmpty() } }
            compose.onNodeWithText("Getting the song file: 20%").assertExists()
            compose.runOnIdle { assertEquals("nothing here to play", emptyList<String>(), asked) }
            // Closed, then the other opened, as every page with cards does.
            card = null
            compose.waitForIdle()
            card = "c-${file.fileId}"
            runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasText("Goes away in 7 days")).fetchSemanticsNodes().isNotEmpty() } }
            compose.runOnIdle { assertEquals(listOf("play kjbfile://${file.fileId} from Wren"), asked) }
            // Play, Send back, then Keep.
            val tops = listOf("Play", "Send back", "Keep").map { compose.onNodeWithText(it).getUnclippedBoundsInRoot().top }
            assertEquals("$tops", tops.sorted(), tops)
        } finally {
            runBlocking { history.forget(wren.id) }
        }
    }

    @Test
    fun aFriendsSongButtonPlaysTheCopyOnListenFirstByItsOwnAddress() {
        val wren = Friend("f-wren", "Wren", "o", "i", "k", "k", "j", addedAt = 1, self = "s-wren", level = Messages.LEVEL)
        val here = IncomingFile(file.fileId, wren.id, lantern, file, FileStage.SAVED, got = 5, saved = "/data/listen/${file.fileId}.mp3", listen = true)
        val played = mutableListOf<String>()
        compose.setContent {
            Shell(graph = { app ->
                object : UiGraph by app {
                    override val songFiles = object : SongFilesPort by app.songFiles {
                        override fun listen(file: IncomingFile): Song? = theirs(file)
                    }
                }
            }) { FriendSongButton(wren, lantern, PeekOffer.Missing, CopyState.File(here), onPlay = { played += it.path }) }
        }
        compose.onNodeWithText("Play").performClick()
        compose.runOnIdle { assertEquals(listOf("kjbfile://${file.fileId}"), played) }
    }

    @Test
    fun thePlayersHeartAsksToKeepASongOnListenFirstOnlyWhileItsCopyIsHereAndLovesTheKeptOne() {
        val here = IncomingFile(file.fileId, "f-wren", lantern, file, FileStage.SAVED, got = 5, saved = "/data/listen/${file.fileId}.mp3", listen = true)
        val rows = MutableStateFlow(mapOf(file.fileId to here))
        val saved = "/storage/emulated/0/Music/kjb/Kit Calloway - Paper Lantern.mp3"
        val lists = LibraryGraph.playlists(compose.activity)
        fun loved() = runBlocking { lists.stored()!!.favouriteSongs.map { it.path } }
        // Another test's hearts would still be here.
        assertTrue(runBlocking { lists.update { PlaylistsState() } })
        var onDisk = true
        val card = "kjbfile://${file.fileId}"
        val shown = playerUi(QueueBook().play(listOf(SongRef(card)), 0, QueueSource(SourceKind.HUDDLE, "c-lantern", "Wren"), now = 1).book, Repeat.OFF, place = null, Transport(), library = null, now = 0)!!
        compose.setContent {
            Shell(graph = { app ->
                object : UiGraph by app {
                    override val songFiles = object : SongFilesPort by app.songFiles {
                        override val incoming = rows
                        override suspend fun onDisk(path: String): Boolean = onDisk
                        override suspend fun keep(fileId: String, other: Boolean): KeepAnswer = KeepAnswer.SAVED.also { rows.value = mapOf(fileId to here.copy(listen = false, saved = saved)) }
                    }
                }
            }) { CompositionLocalProvider(LocalDoubleTaps provides rememberDoubleTaps()) { SecondaryRow(shown, LocalUiGraph.current.player, onQueue = {}, onLibrary = {}) } }
        }
        fun heart() = compose.onNode(hasContentDescription("Favourite this song"))
        fun asks() = compose.onAllNodes(hasText("Keep this song?")).fetchSemanticsNodes().size
        onDisk = false
        heart().performClick()
        runCatching { compose.waitUntil(5_000) { loved().isNotEmpty() } }
        assertEquals("its copy gone: as any song not here", listOf(card), loved())
        assertEquals(0, asks())
        assertTrue(runBlocking { lists.update { PlaylistsState() } })
        onDisk = true
        heart().performClick()
        runCatching { compose.waitUntil(5_000) { asks() == 1 } }
        assertEquals(1, asks())
        assertEquals("nothing till Keep", emptyList<String>(), loved())
        compose.onNodeWithText("Keep").performClick()
        runCatching { compose.waitUntil(5_000) { loved().isNotEmpty() } }
        assertEquals(listOf(saved), loved())
        assertTrue(runBlocking { lists.update { PlaylistsState() } })
    }

    @Test
    fun anOpenedCardsFileWaitsForWiFiOnlyWhileTheGraphSaysItIsMetered() {
        val activity = compose.activity
        val wren = Friend("f-wren", "Wren", "o", "i", "k", "k", "j", addedAt = 1, self = "s-wren", level = Messages.LEVEL)
        val history = Huddle::class.java.getDeclaredField("history").apply { isAccessible = true }.get(HuddleGraph.huddle(activity)) as HuddleLog
        runBlocking {
            Lyrify.settings(activity).update { it.copy(huddle = it.huddle.copy(wifiOnly = true)) }
            HuddleFiles.of(activity).change { HuddleState(name = "Me", self = "s-me", friends = listOf(wren)) }
            assertTrue(history.keep(listOf(Received("c-lantern", wren.id, System.currentTimeMillis(), Card(CardKind.SONG, listOf(lantern), file = file))), playsFrom = 0))
        }
        val onWiFi = MutableStateFlow(false)
        try {
            compose.setContent {
                Shell(graph = { app ->
                    object : UiGraph by app {
                        override val cardMatcher = MutableStateFlow<CardMatcher?>(cardMatcher(emptyList()))
                        override val unmetered = onWiFi
                        override val songFiles = object : SongFilesPort by app.songFiles {
                            override val cards = MutableStateFlow(mapOf(file.fileId to IncomingFile(file.fileId, wren.id, lantern, file, FileStage.WAITING)))
                        }
                    }
                }) {
                    ReceivedHost("c-lantern", onPlayer = {}, onSendBack = {}, onClose = {})
                }
            }
            // The chip and the friend's song button both say it.
            runCatching { compose.waitUntil(5_000) { compose.onAllNodes(hasText("Waiting for Wi-Fi to get the song file")).fetchSemanticsNodes().isNotEmpty() } }
            assertEquals(2, compose.onAllNodes(hasText("Waiting for Wi-Fi to get the song file")).fetchSemanticsNodes().size)
            // Nothing over the button takes a tap, so the sheet keeps no room there for a message.
            val (chip, button) = compose.onAllNodes(hasText("Waiting for Wi-Fi to get the song file")).let { said -> List(2) { said[it].getUnclippedBoundsInRoot() } }.sortedBy { it.top }
            assertTrue("the chip to ${chip.bottom}, the button from ${button.top}", button.top - chip.bottom < TOAST_HEIGHT)
            onWiFi.value = true
            compose.waitForIdle()
            assertEquals(0, compose.onAllNodes(hasText("Waiting for Wi-Fi to get the song file")).fetchSemanticsNodes().size)
        } finally {
            runBlocking {
                history.forget(wren.id)
                Lyrify.settings(activity).update { it.copy(huddle = it.huddle.copy(wifiOnly = false)) }
            }
        }
    }

    /** Every colour [node] is drawn with. */
    private fun coloursOf(node: SemanticsNodeInteraction): Set<Int> = node.captureToImage().toPixelMap().let { pixels ->
        (0 until pixels.width).flatMap { x -> (0 until pixels.height).map { y -> pixels[x, y].toArgb() } }.toSet()
    }

    @Composable
    private fun Shell(graph: (UiGraph) -> UiGraph = { it }, toasts: ToastState = remember { ToastState() }, content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
        val app = rememberAndroidUiGraph(toasts)
        CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides toasts, LocalUiGraph provides remember(app) { graph(app) }) { LyrifyTheme(content = content) }
    }
}
