package app.lyrify.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.luminance
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.FileStage
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.IncomingFile
import app.lyrify.huddle.Match
import app.lyrify.huddle.Message
import app.lyrify.huddle.NowCover
import app.lyrify.huddle.NowState
import app.lyrify.huddle.PendingInvite
import app.lyrify.huddle.Received
import app.lyrify.huddle.SongFile
import app.lyrify.huddle.Want
import app.lyrify.huddle.cardMatcher
import app.lyrify.library.song
import app.lyrify.settings.LibraryTab
import app.lyrify.uiSources
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Huddle's rows from what it keeps: the Tools line, the start screen's card, who comes first to send to, now playing, and
 * who sent what plays. Made-up names only.
 */
class HuddleScreenTest {
    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 200_000)
    private val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 180_000)
    private val card = Card(CardKind.SONG, listOf(lantern))

    private fun friend(id: String, name: String, lastSentAt: Long? = null, rename: String? = null) =
        Friend(id, name, "out-$id", "in-$id", "ok", "ik", "join-$id", addedAt = 1, rename = rename, lastSentAt = lastSentAt)

    /** A friend's now: [song] in [state] at [positionMs], told [at]. */
    private fun told(song: CardSong, state: NowState, at: Long, positionMs: Long = 0) = Message.Now("n-$at", at, song, state, positionMs)

    @Test
    fun `Tools says what Huddle is for, then who waits, then how many friends with the cards not opened as the badge`() {
        val strings = sharedResources<StringResource>("getAllStringResources")
        val countedFriends = sharedResources<PluralStringResource>("getAllPluralStringResources").getValue("huddle_friends")
        assertEquals(EntryRow(EntryLine.Text(strings.getValue("huddle_tool_none")), null), huddleEntry(HuddleState(), emptyList(), sendSongs = true))
        assertEquals("a phone that sends no songs", EntryRow(EntryLine.Text(strings.getValue("huddle_invite")), null), huddleEntry(HuddleState(), emptyList(), sendSongs = false))
        val waiting = HuddleState(invites = listOf(PendingInvite("pk", "sk", "t", "o", 1)))
        assertEquals(EntryRow(EntryLine.Text(strings.getValue("huddle_tool_waiting")), null), huddleEntry(waiting, emptyList(), sendSongs = true))
        // A friend request in a Camp is not an invite waiting on the Huddle page.
        val requested = HuddleState(invites = listOf(PendingInvite("pk", "sk", "t", "o", 1, forSelf = "Auk".padEnd(22, '0'), campId = "camp-1")))
        assertEquals(EntryRow(EntryLine.Text(strings.getValue("huddle_tool_none")), null), huddleEntry(requested, emptyList(), sendSongs = true))
        val friends = HuddleState(friends = listOf(friend("f1", "Wren"), friend("f2", "Juniper")))
        // Changed on purpose: the cards come from the history (Huddle.inbox), not huddle.json.
        val inbox = listOf(Received("m1", "f1", 3, card), Received("m2", "f2", 2, card, opened = true), Received("m3", "gone", 1, card))
        assertEquals(EntryRow(EntryLine.Count(countedFriends, 2), 1), huddleEntry(friends, inbox, sendSongs = true))
        assertEquals("cards left in huddle.json from before count no more", EntryRow(EntryLine.Count(countedFriends, 2), null), huddleEntry(friends.copy(inbox = inbox), emptyList(), sendSongs = true))
    }

    @Test
    fun `the start screen keeps the newest card and who sent it once it is opened, until it is dismissed`() {
        val friends = listOf(friend("f1", "Wren"), friend("f2", "Juniper"))
        val played = Received("m1", "f1", 5, card, opened = true)
        assertEquals("m1", newestCard(HuddleState(friends = friends), listOf(played))?.id)
        // One not opened yet comes first, older or not.
        assertEquals("m2", newestCard(HuddleState(friends = friends), listOf(played, Received("m2", "f2", 3, card)))?.id)
        // Dismissed, it goes, and an older card opened before does not take its place.
        val older = Received("m3", "f2", 2, card, opened = true)
        assertNull(newestCard(HuddleState(friends = friends), listOf(played.copy(dismissed = true), older)))
        // The card's Hide puts it away; opening it only takes its New mark off.
        val screen = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleEverywhere.kt").readText()
        assertTrue(screen.contains("huddle.opened(received.id, dismissed = true)"))
        assertTrue(screen.contains("if (!received.opened) NewMark()"))
    }

    @Test
    fun `what a friend sent plays in a queue of its own named From and their name, in the player and the queues, an album or a playlist too`() {
        val sheets = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleSheets.kt").readText()
        // A card's song, album or playlist: the card's own place, under the name you see. A friend's song (Play) plays as
        // theirs too, in their one queue (user 2026-11-25). Changed on purpose (fx13): Play along is gone, Play alone is left.
        val plays = Regex("""graph\.player\.play\([^\n]*""").findAll(sheets).map { it.value }.toList()
        assertEquals(1, plays.size)
        assertTrue(plays.all { "QueueSource(SourceKind.HUDDLE, " in it })
        assertEquals(1, Regex("""\.playAlong\(song\.ref, [^\n]*QueueSource\(SourceKind\.HUDDLE, """).findAll(sheets).count())
        // A card you sent ("You and <name>") plays as yours: From and your name.
        assertTrue(sheets.contains("graph.player.play(songs.map { it.ref }, 0, QueueSource(SourceKind.HUDDLE, kept.id, sender))"))
        assertTrue(sheets.contains("val sender = if (mine) state.name ?: from else from"))
        // Sent to you's Play, in its header and its picks' bar: From the one sender, or From Huddle for several.
        val sent = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/SentToYou.kt").readText()
        assertEquals(2, Regex("""playCards\(graph, lifecycle, toasts, cards, cardsSource\(cards, names, title\), shuffle\)""").findAll(sent).count())
        assertTrue("Play's note counts by what this phone plays", sent.contains("cardsNote(cards, graph.songFiles.cards.value, graph::plays)"))
        assertEquals(2, Regex("""val title = stringResource\(Res\.string\.huddle_title\)""").findAll(sent).count())
        assertTrue(File("src/main/java/app/lyrify/player/PlayerConnection.kt").readText().contains("SourceKind.HUDDLE -> return context.getString(R.string.huddle_from, source.name)"))
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/SongActions.kt").readText().contains("SourceKind.HUDDLE -> stringResource(Res.string.huddle_from, source.name)"))
        // The player's own line is "From <name>" already: the friend's name goes in it as it is.
        val player = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerScreen.kt").readText()
        assertTrue(player.contains("val queueName = ui.queue.name ?: ui.queue.source.name.takeIf { ui.queue.source.kind == SourceKind.HUDDLE } ?: sourceLabel("))
        assertTrue(player.contains("fromLine(stringResource(Res.string.player_from, name), bold,"))
        assertTrue("""<string name="huddle_from">From %1${'$'}s</string>""" in File("src/main/res/values/strings_huddle.xml").readText())
        assertTrue("""<string name="player_from">From %1${'$'}s</string>""" in File("../shared-ui/src/commonMain/composeResources/values/strings_player.xml").readText())
    }

    @Test
    fun `a card not opened yet is New in words too, not colour alone, in Library and on the Huddle page`() {
        // The redesign (HD3) says it with a visible "New" mark, which TalkBack reads with the card.
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleEverywhere.kt").readText().contains("if (!received.opened) NewMark()"))
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleParts.kt").readText().contains("if (fresh) NewMark()"))
        // The page's postcards, its View all and "You and <name>" (HY1) show the history's cards through KeptPostcard.
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleParts.kt").readText().contains("fresh = (kept as? Received)?.opened == false,"))
        assertTrue("""<string name="huddle_new">New</string>""" in File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText())
    }

    @Test
    fun `the friends row and Listening now put friends in one order, playing by when they began, then who stopped last (their latest play when nothing else says), never seen last, ties A to Z then by id (ho1)`() {
        val now = 10_000_000L
        val state = HuddleState(
            friends = listOf(
                friend("f1", "Wren"),
                friend("f2", "Juniper"),
                friend("f3", "Kestrel"),
                friend("f4", "Rook").copy(lastPlayed = now - 5_000),
                friend("f5", "Moss").copy(lastPlayed = now - 3_600_000),
                friend("f6", "Avocet").copy(lastPlayed = now - 3_600_000),
                friend("f8", "Alder"),
                friend("f7", "Alder"),
                friend("f9", "Bracken"),
            ),
            // Their latest plays: Bracken's seeds when they last played (none seen nor told, from before 4.3); Moss's, newer
            // than the stop Moss's KJB told, does not.
            // An older huddle.json may still hold an older play first (Grok review 4): the latest counts.
            plays = listOf(FriendPlay("f9", now - 7_200_000, lantern), FriendPlay("f9", now - 600_000, bell), FriendPlay("f5", now - 1_000, bell)),
            // Their songs began in another order than their playing: Wren's first.
            live = mapOf(
                "f1" to told(lantern, NowState.PLAYING, now - 1_000, positionMs = 150_000),
                "f2" to told(bell, NowState.PLAYING, now - 1_000, positionMs = 1_000),
                "f3" to told(bell, NowState.PLAYING, now - 1_000, positionMs = 2_000),
                "f4" to told(lantern, NowState.PAUSED, now - 5_000, positionMs = 50_000),
            ),
            // Juniper and Kestrel at the same moment (KJB opened while both played), Wren after.
            playingSince = mapOf("f1" to now - 10_000, "f2" to now - 60_000, "f3" to now - 60_000),
        )
        assertEquals(listOf("f2", "f3", "f1", "f4", "f9", "f6", "f5", "f7", "f8"), faceOrder(state, friendsNow(state, now)).map { it.friend.id })
    }

    @Test
    fun `the friends row and Listening now both put friends in that one order, neither its own (ho1)`() {
        val row = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleEverywhere.kt").readText().also { assertTrue("fun FriendsRow(", "fun FriendsRow(" in it) }.substringAfter("fun FriendsRow(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n")
        val page = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleScreen.kt").readText().also { assertTrue("fun HuddlePage(", "fun HuddlePage(" in it) }.substringAfter("fun HuddlePage(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n")
        assertTrue(row.contains("items(faceOrder(state, friendsNow(state, now, campView, campNow)), key = { it.friend.id }) { friend ->"))
        assertTrue(page.contains("val listening = faceOrder(shown, friends.filter { it.playing || it.paused })"))
        // Neither sorts again on its own (Grok review 3).
        assertFalse(row.contains("sortedWith") || row.contains("sortedBy"))
        assertTrue(page.contains("items(listening, key = { it.friend.id })"))
        assertFalse(page.contains("Collator") || page.contains("listening.sorted"))
    }

    @Test
    fun `Send to a friend lists the one you sent to last first, then the rest by the name you see`() {
        val rook = friend("f1", "rook")
        val juniper = friend("f2", "Juniper", lastSentAt = 10)
        val wren = friend("f3", "Zeffle", rename = "Wren", lastSentAt = 20)
        val avocet = friend("f4", "Avocet")
        assertEquals(listOf(wren, juniper, avocet, rook), sendOrder(listOf(rook, juniper, wren, avocet)))
    }

    @Test
    fun `friends playing now come first, the song begun last first, then everyone else by their latest play, paused or not, then by name`() {
        val now = 10_000_000L
        val state = HuddleState(
            friends = listOf(
                friend("f1", "Wren"), friend("f2", "Juniper"), friend("f3", "Rook"), friend("f4", "Avocet"), friend("f5", "Moss"), friend("f6", "Birch"),
                friend("f7", "Fern"), friend("f8", "Sorrel"), friend("f9", "Larch"),
            ),
            plays = listOf(
                FriendPlay("f1", now - 100_000, lantern),
                FriendPlay("f2", now - 30_000, bell),
                FriendPlay("f3", now - 900_000, bell),
                FriendPlay("f4", now - 600_000, lantern),
                FriendPlay("f8", now - 60_000, lantern),
            ),
            live = mapOf(
                "f1" to told(lantern, NowState.PLAYING, now - 40_000, positionMs = 60_000),
                "f2" to told(bell, NowState.PLAYING, now - 20_000, positionMs = 10_000),
                // Paused on a song begun before Sorrel's latest play, and one begun after it.
                "f7" to told(bell, NowState.PAUSED, now - 50_000, positionMs = 120_000),
                "f9" to told(lantern, NowState.PAUSED, now - 5_000, positionMs = 10_000),
            ),
        )
        assertEquals(listOf("f2", "f1", "f9", "f8", "f7", "f4", "f3", "f6", "f5"), friendsNow(state, now).map { it.friend.id })
        assertEquals(listOf(true, true, false, false, false, false, false, false, false), friendsNow(state, now).map { it.playing })
        assertEquals(listOf(false, false, true, false, true, false, false, false, false), friendsNow(state, now).map { it.paused })
    }

    @Test
    fun `a friend's place in their song, for the bar under it, is from when it started, and never in its last seconds`() {
        val play = FriendPlay("f1", 1_000_000, lantern)
        assertEquals(72_000L, playAlongMs(play, 1_072_000))
        assertEquals("a clock a little behind theirs", 0L, playAlongMs(play, 999_000))
        assertEquals(lantern.durationMs - PLAY_ALONG_END_MS, playAlongMs(play, 1_000_000 + 250_000))
        assertEquals("no length known: from the top", 0L, playAlongMs(play.copy(song = lantern.copy(durationMs = 0)), 1_072_000))
    }

    @Test
    fun `a friend's song plays only when it is yours, asks Is this the song for a loose match, and asks the friend only once matched`() {
        val mine = song("Music/Kit Calloway/Paper Lantern.mp3", title = "Paper Lantern", artist = "Kit Calloway")
        assertEquals(PeekOffer.Waiting, peekOffer(null, null))
        assertEquals(PeekOffer.Play(mine), peekOffer(Match.Found(mine), null))
        assertEquals(PeekOffer.Ask(mine), peekOffer(Match.Maybe(mine), null))
        assertEquals(PeekOffer.Play(mine), peekOffer(Match.Maybe(mine), true))
        assertEquals(PeekOffer.Missing, peekOffer(Match.Maybe(mine), false))
        assertEquals(PeekOffer.Missing, peekOffer(Match.Missing, null))
    }

    @Test
    fun `Get a friend's copy is offered, waits for their phone, says not here, or follows their file, the newer of an ask and a file`() {
        val wren = friend("f1", "Wren").copy(level = 2)
        val file = SongFile("audio:mp3:" + "a1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", "kjb-huddle.up.railway.app", 1_000, 1, 9_000_000)
        fun copy(stage: FileStage, at: Long, friend: String = "f1", song: CardSong = lantern) = IncomingFile("Zm9vYmFyYmF6cXV4MTIzNA", friend, song, file, stage, at = at)
        assertNull("a KJB before 4.2 cannot answer: Ask and YouTube, as before", copyState(friend("f1", "Wren"), lantern, emptyList(), emptyList()))
        assertEquals(CopyState.Offer, copyState(wren, lantern, emptyList(), emptyList()))
        assertEquals(CopyState.Asked, copyState(wren, lantern, listOf(Want("f1", lantern, 5)), emptyList()))
        assertEquals(CopyState.NotHere, copyState(wren, lantern, listOf(Want("f1", lantern, 5, notHere = true)), emptyList()))
        // Not now on their phone comes back (fx13).
        assertEquals(CopyState.Declined, copyState(wren, lantern, listOf(Want("f1", lantern, 5, notNow = true)), emptyList()))
        // Another friend's, or another song's, is not this card's.
        assertEquals(CopyState.Offer, copyState(wren, lantern, listOf(Want("f2", lantern, 5), Want("f1", bell, 5)), listOf(copy(FileStage.WAITING, 6, friend = "f2"), copy(FileStage.WAITING, 6, song = bell))))
        // Their copy, asked for or the card's own: on its way, saved, or not to be had.
        val arriving = copy(FileStage.RECEIVING, 6)
        assertEquals(CopyState.File(arriving), copyState(wren, lantern, emptyList(), listOf(arriving)))
        val expired = copy(FileStage.EXPIRED, 4)
        assertEquals(CopyState.File(expired), copyState(wren, lantern, emptyList(), listOf(expired)))
        // Asked again after a copy that expired: their phone again; then the copy that comes.
        assertEquals(CopyState.Asked, copyState(wren, lantern, listOf(Want("f1", lantern, 5)), listOf(expired)))
        assertEquals(CopyState.File(arriving), copyState(wren, lantern, listOf(Want("f1", lantern, 5)), listOf(expired, arriving)))
        // Changed on purpose (fx13): Not now on their phone comes back, so an ask waits for their answer, Asked <name>.
        assertFalse(CopyState.Asked.offered { true })
        assertFalse(CopyState.Declined.offered { true })
        assertFalse(CopyState.NotHere.offered { true })
        assertFalse(CopyState.File(copy(FileStage.HELD, 6)).offered { true })
        assertTrue(CopyState.File(copy(FileStage.FAILED, 6)).offered { true })
        assertFalse(CopyState.File(arriving).offered { true })
    }

    @Test
    fun `every song of a friend you lack is asked for from their phone, never searched for, and Play along and the text ask are gone`() {
        val sheets = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleSheets.kt").readText()
        val history = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleHistory.kt").readText()
        // fx13: Camp replaces Play along, and a song you don't have is requested, not searched. One main button for a
        // friend's song (FriendSongButton): their sheet, the card they sent and their card on the Huddle page.
        assertTrue(uiSources().single { it.name == "Huddle.kt" }.readText().also { assertTrue("fun FriendSongButton(", "fun FriendSongButton(" in it) }.substringAfter("fun FriendSongButton(").contains("files.getCopy("))
        for (place in listOf("fun PeekSheet(", "private fun ReceivedSheet(")) assertTrue(place, sheets.also { assertTrue(place, place in it) }.substringAfter(place).also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n").contains("FriendSongButton("))
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleParts.kt").readText().also { assertTrue("fun FriendCard(", "fun FriendCard(" in it) }.substringAfter("fun FriendCard(").contains("FriendSongButton("))
        assertTrue(sheets.also { assertTrue("CardSongRow(", "CardSongRow(" in it) }.substringAfter("CardSongRow(").also { assertTrue("asking?.let", "asking?.let" in it) }.substringBefore("asking?.let").contains("files.getCopy("))
        assertTrue(history.also { assertTrue("private fun PlaysPage(", "private fun PlaysPage(" in it) }.substringAfter("private fun PlaysPage(").contains("files.getCopy("))
        val huddle = listOf("HuddleSheets.kt", "HuddleHistory.kt", "HuddleScreen.kt", "HuddleParts.kt", "HuddleEverywhere.kt").associateWith { name -> uiSources().single { it.name == name }.readText() }
        for ((name, text) in huddle) {
            for (gone in listOf("YouTubeSearchSheet(", "huddle_find_youtube", "huddle_play_along", "huddle_play_it", "huddle_ask,", "huddle_ask_message", "playAlong(context", "shareMessage(")) {
                assertFalse("$name: $gone", text.contains(gone))
            }
        }
        val strings = File("src/main/res/values/strings_huddle.xml").readText() + File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        for (gone in listOf("huddle_find_youtube", "huddle_play_along", "huddle_play_it", "\"huddle_ask\"", "huddle_ask_message", "\"huddle_missing\"")) assertFalse(gone, strings.contains(gone))
        assertTrue(strings.contains("""<string name="huddle_get_copy">Get %1${'$'}s's copy</string>"""))
    }

    @Test
    fun `the history keeps one row per key, and an invite's note is cut short`() {
        // c5: rows were told apart whole while the list keys them by id, so a row read twice could be one key twice.
        val history = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleHistory.kt").readText()
        assertTrue(history.contains("rows = withContext(Dispatchers.Default) { (rows + page).distinctBy(key) }"))
        val invite = uiSources().single { it.name == "HuddleInvite.kt" }.readText()
        assertTrue(invite.contains("Fact(glyph(Glyph.NOTES), stringResource(Res.string.huddle_note_quoted, note), maxLines = 4)"))
    }

    @Test
    fun `Send again and Get a friend's copy ignore a second tap while the first goes`() {
        val screen = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleScreen.kt").readText()
        val sheets = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleSheets.kt").readText()
        val history = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleHistory.kt").readText()
        // u6: each tap is let through only while none goes, so a double tap is one send or one ask (the notification's Send: SongFilesTest).
        assertTrue(screen.also { assertTrue("Res.string.huddle_file_send_again", "Res.string.huddle_file_send_again" in it) }.substringAfter("Res.string.huddle_file_send_again").also { assertTrue("files.sendAgain(", "files.sendAgain(" in it) }.substringBefore("files.sendAgain(").contains("if (!busy)"))
        // Nor Not now while Send goes, nor No thanks while Get it does (Grok review).
        assertTrue(screen.also { assertTrue("Res.string.huddle_file_not_now", "Res.string.huddle_file_not_now" in it) }.substringAfter("Res.string.huddle_file_not_now").also { assertTrue("files.dismiss(", "files.dismiss(" in it) }.substringBefore("files.dismiss(").contains("if (!busy)"))
        assertTrue(sheets.also { assertTrue("other != null -> {", "other != null -> {" in it) }.substringAfter("other != null -> {").also { assertTrue("files.download(", "files.download(" in it) }.substringBefore("files.download(").contains("if (!getting)"))
        assertTrue(sheets.also { assertTrue("Res.string.huddle_file_no_thanks", "Res.string.huddle_file_no_thanks" in it) }.substringAfter("Res.string.huddle_file_no_thanks").also { assertTrue("files.decline(", "files.decline(" in it) }.substringBefore("files.decline(").contains("if (!getting)"))
        assertTrue(sheets.also { assertTrue("getIt = if (copy?.offered(graph::plays) == true)", "getIt = if (copy?.offered(graph::plays) == true)" in it) }.substringAfter("getIt = if (copy?.offered(graph::plays) == true)").also { assertTrue("files.getCopy(", "files.getCopy(" in it) }.substringBefore("files.getCopy(").contains("if (!getting)"))
        // A friend's song button (FriendSongButton) asks in Huddle.kt.
        assertTrue(uiSources().single { it.name == "Huddle.kt" }.readText().also { assertTrue("val get: () -> Unit =", "val get: () -> Unit =" in it) }.substringAfter("val get: () -> Unit =").also { assertTrue("files.getCopy(", "files.getCopy(" in it) }.substringBefore("files.getCopy(").contains("if (!getting)"))
        assertTrue(history.also { assertTrue("Match.Missing -> if (copy?.offered(graph::plays) == true", "Match.Missing -> if (copy?.offered(graph::plays) == true" in it) }.substringAfter("Match.Missing -> if (copy?.offered(graph::plays) == true").also { assertTrue("files.getCopy(", "files.getCopy(" in it) }.substringBefore("files.getCopy(").contains("!getting"))
    }

    @Test
    fun `a card says you have it all, some of it, maybe, or none, an album by its songs and not by its first`() {
        val mine = song("Music/Kit Calloway/Paper Lantern.mp3", title = "Paper Lantern", artist = "Kit Calloway")
        assertEquals(Have.ALL, haveOf(Match.Found(mine), null))
        assertEquals(Have.MAYBE, haveOf(Match.Maybe(mine), null))
        assertEquals(Have.NONE, haveOf(Match.Missing, null))
        assertEquals(Have.SOME, haveOf(Match.Found(mine), 3 to 12))
        assertEquals(Have.ALL, haveOf(Match.Found(mine), 12 to 12))
        assertEquals(Have.NONE, haveOf(Match.Missing, 0 to 12))
        assertEquals(Have.SOME, haveOf(Match.Missing, 1 to 12))
        // A song's own file left on the server till you download it (fx13): coming, never lost.
        assertEquals(Have.COMING, haveOf(Match.Missing, null, FileStage.HELD))
    }

    @Test
    fun `Huddle's endless motion stops when animations are off or its layer is hidden, and so do its clocks`() {
        val files = listOf("HuddleParts.kt", "HuddleInvite.kt", "HuddleScreen.kt", "HuddleSheets.kt", "HuddleEverywhere.kt").associateWith { name -> uiSources().single { it.name == name }.readText() }
        val endless = files.flatMap { (name, text) -> text.lines().filter { "rememberInfiniteTransition(" in it }.map { name to it } }
        assertTrue(endless.size >= 7)
        endless.forEach { (name, line) -> assertTrue("$name: $line", "if (huddleMoves()) rememberInfiniteTransition(" in line) }
        assertTrue(uiSources().single { it.name == "Huddle.kt" }.readText().also { assertTrue("fun rememberNow(", "fun rememberNow(" in it) }.substringAfter("fun rememberNow(").contains("        while (shown) {"))
    }

    @Test
    fun `Play along is gone from a friend's sheet, and an invite's card keeps one ticket`() {
        val sheets = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleSheets.kt").readText()
        // Changed on purpose (fx13): Play along is gone, Camp plays along.
        assertFalse(sheets.contains("playAlongMs(play, System.currentTimeMillis())"))
        val invite = uiSources().single { it.name == "HuddleInvite.kt" }.readText()
        assertTrue(invite.contains("val ticket = rememberSaveable { Uuid.random().toString() }"))
        assertTrue(invite.contains("huddle.ticketLink(ticket, card)"))
    }

    @Test
    fun `an invite's sheet says used, taken or expired as the server told it, and its chat message says it is for one person`() {
        // The shared copies alone, the ones the sheets read: a leftover :app copy with old words cannot stand in.
        val strings = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        listOf(
            """<string name="huddle_accept_used">This invite was already used. Ask %1${'$'}s for a new link.</string>""",
            """<string name="huddle_accept_taken">Someone already used this invite. Ask %1${'$'}s for a new one.</string>""",
            """<string name="huddle_accept_expired">This invite has expired. Ask %1${'$'}s for a new one.</string>""",
            """<string name="huddle_no_answer">Couldn't reach Huddle. Check your connection and try again.</string>""",
        ).forEach { assertTrue(it, it in strings) }
        listOf("huddle_invite_message", "huddle_invite_message_song", "huddle_invite_message_album", "huddle_invite_message_playlist").forEach { name ->
            val message = strings.also { assertTrue("<string name=\"$name\">", "<string name=\"$name\">" in it) }.substringAfter("<string name=\"$name\">").also { assertTrue("</string>", "</string>" in it) }.substringBefore("</string>")
            assertTrue(message, message.contains("This link is for one person"))
        }
        val sheet = uiSources().single { it.name == "HuddleInvite.kt" }.readText().also { assertTrue("fun AcceptInviteSheet(", "fun AcceptInviteSheet(" in it) }.substringAfter("fun AcceptInviteSheet(")
        assertTrue(sheet.contains("Accepted.Used -> stringResource(Res.string.huddle_accept_used, invite.name)"))
        // What joining means gives way to the answer, so it shows above the buttons at 360 dp and font 1.5 (inv1 renders).
        assertTrue(sheet.contains("        if (failed == null) {\n            Column(\n"))
        assertTrue(sheet.also { assertTrue("        if (failed == null) {\n            Column(\n", "        if (failed == null) {\n            Column(\n" in it) }.substringAfter("        if (failed == null) {\n            Column(\n").also { assertTrue("        failed?.let", "        failed?.let" in it) }.substringBefore("        failed?.let").contains("TicketFact(glyph(Glyph.VISIBILITY), stringResource(Res.string.huddle_join_sees, invite.name), bold = true)"))
    }

    @Test
    fun `the friends row and a card a friend sent lead the tab Library opens on, any tab, once there is a friend`() {
        // Changed on purpose (area council u4): Library reads whether there is a friend before its first row shows
        // (LibraryHead); an invite alone is no friend. LibrarySmoothnessTest draws the row with a friend.
        val everywhere = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleEverywhere.kt").readText()
        assertEquals(2, Regex(Regex.escape("if (tab == head.opensOn && head.friends) item(key = \"huddle\"")).findAll(everywhere).count())
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/LibraryScreen.kt").readText().contains("LibraryHead(opensOn, recap?.value?.month, state.value?.friends.orEmpty().isNotEmpty(), state, inbox)"))
        // Each tab's list has it at its top, right under the month's recap card when that shows (in1's first row).
        val lines = uiSources().filter { it.name in setOf("LibraryScreen.kt", "LibraryTabs.kt", "BooksScreen.kt") }.flatMap { it.readLines() }
        LibraryTab.entries.forEach { tab ->
            val row = lines.indexOfFirst { "huddleFriends(LibraryTab.$tab, head)" in it }
            assertTrue("$tab has the row", row > 0)
            assertTrue("$tab: ${lines[row - 1]}", lines[row - 1].contains("recapCard(LibraryTab.$tab, head)") || lines[row - 2].contains("recapCard(LibraryTab.$tab, head)"))
        }
    }

    @Test
    fun `the friends row keeps its full size, 56 dp faces over the name and a short line, room round it and a divider under it`() {
        val everywhere = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleEverywhere.kt").readText()
        val row = everywhere.also { assertTrue("fun FriendsRow(", "fun FriendsRow(" in it) }.substringAfter("fun FriendsRow(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n")
        // The lock, Invite and every friend at 56 dp: the user put the compact row's 40 dp back to this (2026-11-23).
        listOf(
            "Modifier.size(56.dp).background(chrome.action, CircleShape)",
            "Icon(painterOf(glyph(Glyph.LOCK)), contentDescription = null, tint = chrome.onAction, modifier = Modifier.size(24.dp))",
            "RowFace(stringResource(Res.string.huddle_row_invite), stringResource(Res.string.huddle_row_invite_line), strong = false, description = stringResource(Res.string.huddle_invite), onClick = onInvite) { SeatFace(56.dp) }",
            // Changed on purpose (av1): the face knows whose it is, for their photo.
            "FriendFace(name, friendColor(friend.friend.id), 56.dp, ring = if (friend.playing) FaceRing.LIVE else FaceRing.AWAY, playing = friend.playing, paused = friend.paused, mail = sent, cover = friend.cover?.takeIf { friend.playing }?.picture, id = friend.friend.id)",
            "contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 6.dp)",
            // Under each name: their song while they play, Paused, or "15 min ago"; under Private, until when.
            "friend.playing -> play.song.title",
            "friend.paused -> stringResource(Res.string.huddle_paused)",
            "else -> relativeTimeShort(play.at, now)",
            "description = stringResource(Res.string.huddle_private_desc, line)",
        ).forEach { assertTrue(it, row.contains(it)) }
        // "Invite" over "a friend".
        assertTrue("""<string name="huddle_row_invite_line">a friend</string>""" in File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText())
        val parts = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleParts.kt").readText()
        // The bars' badge and a card's badge at the 56 dp face's size, where they sat on it.
        val friendFace = parts.also { assertTrue("fun FriendFace(", "fun FriendFace(" in it) }.substringAfter("fun FriendFace(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n")
        assertTrue(friendFace.contains(".offset(3.dp, 3.dp)\n                    .size(24.dp)"))
        assertTrue(friendFace.contains("if (mail) MailBadge(gap, Modifier.align(Alignment.TopEnd).offset(6.dp, (-4).dp))"))
        val mail = parts.also { assertTrue("private fun MailBadge(", "private fun MailBadge(" in it) }.substringAfter("private fun MailBadge(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n")
        assertTrue(mail.contains(".size(24.dp)"))
        assertTrue(mail.contains("Icon(painterOf(glyph(Glyph.SEND)), contentDescription = null, tint = brand.onHighlight, modifier = Modifier.size(13.dp))"))
        val face = parts.also { assertTrue("fun RowFace(", "fun RowFace(" in it) }.substringAfter("fun RowFace(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n")
        assertTrue(face.startsWith("name: String, line: String?, strong: Boolean, description: String, onClick: () -> Unit, face: @Composable () -> Unit)"))
        assertTrue(face.contains(".width(74.dp)"))
        assertTrue(face.contains("Box(Modifier.padding(bottom = 6.dp)) { face() }"))
        assertEquals("the name and its line", 2, Regex("""\bText\(""").findAll(face).count())
        // Each face is a 48 dp touch target.
        assertTrue(face.contains(".heightIn(min = 48.dp)"))
        // The divider under the row.
        assertTrue(everywhere.also { assertTrue("private fun HuddleFriends(", "private fun HuddleFriends(" in it) }.substringAfter("private fun HuddleFriends(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n").contains(".height(1.dp).background(MaterialTheme.colorScheme.outlineVariant)"))
    }

    @Test
    fun `the friends row scrolls sideways under the finger on Library's tabs, and the tabs take the swipe at its ends`() {
        val row = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleEverywhere.kt").readText().also { assertTrue("fun FriendsRow(", "fun FriendsRow(" in it) }.substringAfter("fun FriendsRow(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n")
        // The row tells the tab pages where it is and how far it scrolls (TabPager.kt, rowKeeps), and forgets it as it goes.
        assertTrue(row.contains("val list = rememberLazyListState()"))
        assertTrue(row.contains("DisposableEffect(rows, list) { onDispose { rows?.remove(list) } }"))
        assertTrue(row.contains("LazyRow(modifier.onGloballyPositioned { rows?.set(list, it.boundsInWindow()) }, state = list, contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 6.dp)"))
    }

    @Test
    fun `on the friends row a friend playing now shows their song's cover in the ring, and a paused or quiet one their letter greyed and still`() {
        val everywhere = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleEverywhere.kt").readText()
        val row = everywhere.also { assertTrue("fun FriendsRow(", "fun FriendsRow(" in it) }.substringAfter("fun FriendsRow(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n")
        // The cover only from what friendsNow says of each friend (their newest now), never read again from the state.
        // Changed on purpose (hv2, then ho1): in the one order the row and Listening now share (faceOrder).
        assertTrue(row.contains("items(faceOrder(state, friendsNow(state, now, campView, campNow)), key = { it.friend.id }) { friend ->"))
        assertTrue(row.contains("cover = friend.cover?.takeIf { friend.playing }?.picture"))
        assertFalse(row.contains("state.live"))
        val parts = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleParts.kt").readText()
        val face = parts.also { assertTrue("fun FriendFace(", "fun FriendFace(" in it) }.substringAfter("fun FriendFace(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n")
        // The cover fills the face inside the live ring and its gap, cut round; without one, the friend's photo (av1, changed
        // on purpose), else the letter as before.
        assertTrue(face.contains("cover: ImageBitmap? = null,"))
        assertTrue(face.contains("val picture = cover ?: id?.let { LocalPhotos.current[it] }?.picture"))
        assertTrue(face.contains("Image(picture, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize().clip(CircleShape))"))
        // Away: the quiet ring, no motion, the face greyed through but as light as its colour, so the letter reads as well.
        assertTrue(face.contains("FaceRing.IDLE, FaceRing.AWAY -> Box(Modifier.matchParentSize().border(2.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape))"))
        assertTrue(face.contains("FaceRing.AWAY -> color.luminance().let { Color(it, it, it, colorSpace = ColorSpaces.LinearSrgb).convert(ColorSpaces.Srgb) }"))
        FriendColors.forEach { color ->
            val away = color.luminance().let { Color(it, it, it, colorSpace = ColorSpaces.LinearSrgb).convert(ColorSpaces.Srgb) }
            assertEquals("$color", 0f, away.red - away.blue, 0.001f)
            assertTrue("$color", contrast(BrandLilac, away) >= 4.5f)
        }
        // Paused: a still pause mark where a playing face has its bars, on the face's own grey.
        assertTrue(face.contains("if (playing) Equaliser(BrandLilac, Modifier.size(12.dp, 10.dp)) else Icon(painterOf(glyph(Glyph.PAUSE_FILL)), contentDescription = null, tint = BrandLilac, modifier = Modifier.size(13.dp))"))
        assertTrue(face.contains(".background(lerp(ground, BrandBlack, 0.18f), CircleShape)"))
        // The Huddle page, the sheets, the player and the Now bar keep their faces: only the friends row greys one through,
        // pauses one or shows a cover in one.
        val calls = listOf("HuddleParts.kt", "HuddleScreen.kt", "HuddleSheets.kt", "HuddleInvite.kt", "HuddleEverywhere.kt")
            .flatMap { name -> uiSources().single { it.name == name }.readText().lines() }
            .filter { "FriendFace(" in it && "fun FriendFace(" !in it }
        assertTrue(calls.size >= 15)
        calls.filter { "FaceRing.AWAY" in it || "paused = " in it || "cover = " in it }.let { assertEquals(listOf(row.lines().single { "FriendFace(" in it }), it) }
    }

    @Test
    fun `an invite names the card's song by its artist and an opened card says when it came`() {
        val invite = uiSources().single { it.name == "HuddleInvite.kt" }.readText()
        assertTrue(invite.contains("val songWords = card?.takeIf { it.kind == CardKind.SONG }?.let { songBy(it.songs.first()) }.orEmpty()"))
        assertTrue(invite.contains("CardKind.SONG -> getString(Res.string.huddle_invite_message_song, songWords, link)"))
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleSheets.kt").readText().contains("Text(whenSent(at, Clock.System.now().toEpochMilliseconds()),"))
    }

    @Test
    fun `TalkBack says each face on the friends row as playing a song by its artist, paused, or when they last played`() {
        val strings = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        assertTrue("""<string name="huddle_row_playing">%1${'$'}s, playing %2${'$'}s</string>""" in strings)
        assertTrue("""<string name="huddle_row_paused">%1${'$'}s, paused</string>""" in strings)
        assertTrue("""<string name="huddle_row_played">%1${'$'}s, played %2${'$'}s</string>""" in strings)
        val row = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleEverywhere.kt").readText().also { assertTrue("fun FriendsRow(", "fun FriendsRow(" in it) }.substringAfter("fun FriendsRow(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n")
        listOf(
            "friend.playing -> stringResource(Res.string.huddle_row_playing, name, songBy(play.song))",
            "friend.paused -> stringResource(Res.string.huddle_row_paused, name)",
            "else -> stringResource(Res.string.huddle_row_played, name, ago(play.at, now))",
        ).forEach { assertTrue(it, row.contains(it)) }
        // Not playing: what they played by its artist, and when.
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleScreen.kt").readText().contains("stringResource(Res.string.huddle_played, songBy(play.song), ago(play.at, now))"))
    }

    @Test
    fun `Settings' Wi-Fi only says it is for songs friends send, and a Camp plays on any network`() {
        // The lead's ruling (2026-11-26, a2's open finding): Wi-Fi only holds back background downloads; a Camp streams.
        val strings = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        assertTrue("""<string name="set_huddle_wifi_on">Songs friends send wait for Wi-Fi. A Camp plays on any network</string>""" in strings)
        assertTrue("""<string name="set_huddle_wifi_off">Songs friends send come on any network</string>""" in strings)
    }

    @Test
    fun `each friend keeps one colour of a few, and lilac initials and words read on every one`() {
        assertEquals(friendColor("f1"), friendColor("f1"))
        assertTrue((1..40).map { friendColor("friend $it") }.toSet().size >= 5)
        assertTrue((1..40).all { friendColor("friend $it") in FriendColors })
        // The words on a face, and on Huddle's dark grounds (a friend's card, the empty card, the ticket), are lilac.
        (FriendColors + OwnFaceColor + HuddleCardGround + HuddleEmptyGround + HuddleTicket).forEach { assertTrue("$it", contrast(BrandLilac, it) >= 4.5f) }
        assertTrue(contrast(OnHuddleGold, HuddleGold) >= 4.5f)
    }

    @Test
    fun `a postcard's paper keeps the page's ink readable, light and dark`() {
        listOf(LightPaper to LightColors, DarkPaper to DarkColors).forEach { (paper, scheme) ->
            assertTrue(contrast(scheme.onSurface, paper.paper) >= 4.5f)
            assertTrue(contrast(scheme.onSurfaceVariant, paper.paper) >= 4.5f)
        }
    }

    @Test
    fun `a friend plays only while their newest now says so, two heartbeats missed at most, and not past their song's end and 30 s`() {
        val wren = friend("f1", "Wren")
        val now = 10_000_000L
        val playing = told(lantern, NowState.PLAYING, now - 20_000, positionMs = 60_000)
        val state = HuddleState(friends = listOf(wren), plays = listOf(FriendPlay("f1", now - 900_000, bell)), live = mapOf("f1" to playing))
        // Where they are: the place told, and the time since; Play along starts there.
        assertEquals(FriendNow(wren, FriendPlay("f1", now - 80_000, lantern), playing = true), friendsNow(state, now).single())
        assertEquals(80_000L, playAlongMs(friendsNow(state, now).single().play!!, now))
        assertTrue(friendsNow(state, now - 20_000 + 150_000).single().playing)
        assertFalse("two heartbeats missed", friendsNow(state, now - 20_000 + 150_001).single().playing)
        assertEquals("then their latest play, as before", FriendPlay("f1", now - 900_000, bell), friendsNow(state, now - 20_000 + 150_001).single().play)
        val ending = state.copy(live = mapOf("f1" to told(lantern, NowState.PLAYING, now - 20_000, positionMs = 150_000)))
        assertTrue(friendsNow(ending, now + 60_000).single().playing)
        assertFalse("its song ended 30 s ago", friendsNow(ending, now + 60_001).single().playing)
        assertFalse("their latest play alone never is", friendsNow(HuddleState(friends = listOf(wren), plays = listOf(FriendPlay("f1", now - 10_000, lantern))), now).single().playing)
    }

    @Test
    fun `a friend's cover comes with their song while it plays or is paused, and goes with it`() {
        val wren = friend("f1", "Wren")
        val now = 10_000_000L
        val cover = NowCover(byteArrayOf(-1, -40, -1))
        val playing = HuddleState(friends = listOf(wren), live = mapOf("f1" to told(lantern, NowState.PLAYING, now - 20_000).copy(cover = cover)))
        assertSame(cover, friendsNow(playing, now).single().cover)
        assertNull("two heartbeats missed", friendsNow(playing, now - 20_000 + 150_001).single().cover)
        val paused = playing.copy(live = mapOf("f1" to told(lantern, NowState.PAUSED, now - 60_000).copy(cover = cover)))
        assertSame(cover, friendsNow(paused, now).single().cover)
        assertNull("paused 10 minutes ago", friendsNow(paused, now - 60_000 + 600_001).single().cover)
        assertNull("stopped", friendsNow(playing.copy(live = mapOf("f1" to told(lantern, NowState.STOPPED, now - 1_000).copy(cover = cover))), now).single().cover)
    }

    @Test
    fun `What leaves your phone says all that goes with each song you play, and names each setting as its row does`() {
        val words = Regex("""<string name="(\w+)">([^<]*)</string>""").findAll(File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()).associate { it.groupValues[1] to it.groupValues[2] }
        val plays = words.getValue("huddle_privacy_plays")
        assertTrue(plays, "They see each song you play, with a small picture of its cover, whether it is one of your favourites, where you are in it, when you started playing and when you last paused or stopped." in plays)
        for ((text, rows) in mapOf(
            "huddle_privacy_plays" to listOf("huddle_share_plays"),
            "huddle_privacy_files" to listOf("huddle_file_send"),
            "huddle_privacy_copy" to listOf("set_huddle_ask", "set_huddle_ask_auto"),
            "huddle_privacy_camp_files" to listOf("camp_auto_send"),
        )) for (row in rows) assertTrue("$text names $row", words.getValue(row).substringBefore(" (") in words.getValue(text))
    }

    @Test
    fun `a paused friend is paused for 10 minutes after the pause, still, and a stopped one leaves at once`() {
        val wren = friend("f1", "Wren")
        val now = 10_000_000L
        val history = FriendPlay("f1", now - 900_000, bell)
        val paused = HuddleState(friends = listOf(wren), plays = listOf(history), live = mapOf("f1" to told(lantern, NowState.PAUSED, now - 60_000, positionMs = 30_000)))
        assertEquals(FriendNow(wren, FriendPlay("f1", now - 90_000, lantern), playing = false, paused = true), friendsNow(paused, now).single())
        assertTrue(friendsNow(paused, now - 60_000 + 600_000).single().paused)
        assertEquals(FriendNow(wren, history, playing = false), friendsNow(paused, now - 60_000 + 600_001).single())
        val stopped = paused.copy(live = mapOf("f1" to told(lantern, NowState.STOPPED, now - 1_000, positionMs = 30_000)))
        assertEquals(FriendNow(wren, history, playing = false), friendsNow(stopped, now).single())
        // The card, the friends row and their song's sheet say Paused, with a still face: no ring, no bars.
        val parts = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleParts.kt").readText()
        val everywhere = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleEverywhere.kt").readText()
        val sheets = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleSheets.kt").readText()
        assertTrue(parts.also { assertTrue("fun FriendCard(", "fun FriendCard(" in it) }.substringAfter("fun FriendCard(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n").contains("Res.string.huddle_paused"))
        assertTrue(everywhere.also { assertTrue("fun FriendsRow(", "fun FriendsRow(" in it) }.substringAfter("fun FriendsRow(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n").contains("Res.string.huddle_row_paused"))
        assertTrue(sheets.also { assertTrue("fun PeekSheet(", "fun PeekSheet(" in it) }.substringAfter("fun PeekSheet(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n").contains("Res.string.huddle_paused"))
    }

    @Test
    fun `a friend's ask on the Huddle page asks again whether the song is here once the library can be read (Grok, fx16)`() {
        val page = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleScreen.kt").readText().also { assertTrue("fun HuddlePage(", "fun HuddlePage(" in it) }.substringAfter("fun HuddlePage(")
        // canSend is null while the library cannot be read; the kept page reads it again when the library changes.
        assertTrue(page.contains("val library by graph.library.collectAsStateWithLifecycle()"))
        assertTrue(page.contains("produceState<Boolean?>(null, ask, library) { value = files.canSend(ask) }"))
    }

    @Test
    fun `a friend's menu opens the Camp's start sheet with that friend (fx16), in the shell and outside a Camp only`() {
        val sheets = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleSheets.kt").readText()
        // The Camp's sheets use the shell's navigator: HuddleHost, outside it, has no page and no Camp row.
        val host = sheets.also { assertTrue("fun HuddleSheetsHost(", "fun HuddleSheetsHost(" in it) }.substringAfter("fun HuddleSheetsHost(").also { assertTrue("fun playIt(", "fun playIt(" in it) }.substringBefore("fun playIt(")
        assertTrue(host.contains("CampSheet.Start(friend.id)"))
        assertTrue(host.contains("if (onPage != null) CampSheetsHost(campSheet)"))
        assertTrue(host.contains("!campPlayer(campView) && !campRejoin(campView)"))
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CampSheets.kt").readText().contains("read.camp, sheet.friend, onDismiss = close"))
    }

    /** Sense audit M-15: nothing is shared while listening privately (Huddle.listening), whatever a friend's switch says. */
    @Test
    fun `while Wren listens privately, Auk's menu says only Friends since, and the Joined dialog says sharing is paused`() {
        // Both are composables reading the Huddle, so they are read from the source (no Robolectric here). The clock ticks
        // (rememberNow), so the lines change back when private listening ends with the sheet open.
        val menu = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleSheets.kt").readText().also { assertTrue("fun FriendMenuSheet(", "fun FriendMenuSheet(" in it) }.substringAfter("fun FriendMenuSheet(").also { assertTrue("private fun PrivatelySheet(", "private fun PrivatelySheet(" in it) }.substringBefore("private fun PrivatelySheet(").replace(Regex("\\s+"), " ")
        assertTrue(menu.contains("val now by rememberNow()"))
        assertTrue(menu.contains("val private = rememberHuddleState()?.privateUntil?.let { now < it } == true"))
        assertTrue(menu.contains("if (sharing && !private) Res.string.huddle_friends_since_sees else Res.string.huddle_friends_since,"))
        val joined = uiSources().single { it.name == "HuddleInvite.kt" }.readText().also { assertTrue("fun JoinedDialog(", "fun JoinedDialog(" in it) }.substringAfter("fun JoinedDialog(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n").replace(Regex("\\s+"), " ")
        assertTrue(joined.contains("val now by rememberNow()"))
        assertTrue(joined.contains("val private = state?.privateUntil?.let { now < it } == true"))
        // Auk sees none of Wren's music while private, or once Wren switches sharing off right there.
        assertTrue(joined.contains("stringResource(if (private || !sharing) Res.string.huddle_joined_text_private else Res.string.huddle_joined_text)"))
        assertTrue(joined.contains("!sharing -> Res.string.huddle_joined_sharing_off private -> Res.string.huddle_joined_sharing_paused"))
        val strings = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        assertTrue(">On, but paused: %1\$s sees nothing while you listen privately<" in strings)
        assertTrue(">You see their music now, and can send each other songs.<" in strings)
    }

    @Test
    fun `a friend's song and their menu open the history, and Sent to you has View all`() {
        val sheets = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleSheets.kt").readText()
        val peek = sheets.also { assertTrue("fun PeekSheet(", "fun PeekSheet(" in it) }.substringAfter("fun PeekSheet(").also { assertTrue("fun RowScope.PeekTile(", "fun RowScope.PeekTile(" in it) }.substringBefore("fun RowScope.PeekTile(")
        assertTrue(peek.contains("Page.HuddleThread(friend.id)"))
        assertTrue(peek.contains("Page.HuddlePlays(friend.id)"))
        val menu = sheets.also { assertTrue("fun FriendMenuSheet(", "fun FriendMenuSheet(" in it) }.substringAfter("fun FriendMenuSheet(").also { assertTrue("private fun PrivatelySheet(", "private fun PrivatelySheet(" in it) }.substringBefore("private fun PrivatelySheet(")
        assertTrue(menu.contains("Page.HuddleThread(friend.id)"))
        // Outside the shell (HuddleHost) no page opens, so neither row shows there.
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleScreen.kt").readText().contains("HuddleSheetsHost(sheet, rememberUpdatedState(ledger), onPlayer, onPage = null)"))
        val page = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleScreen.kt").readText().also { assertTrue("fun HuddlePage(", "fun HuddlePage(" in it) }.substringAfter("fun HuddlePage(")
        val sent = page.also { assertTrue("item(key = \"sent\"", "item(key = \"sent\"" in it) }.substringAfter("item(key = \"sent\"").also { assertTrue("item(key = \"postcards\"", "item(key = \"postcards\"" in it) }.substringBefore("item(key = \"postcards\"")
        assertTrue(sent.contains("nav.open(Page.HuddleCards)"))
        // KJB's headings all say View all.
        assertTrue(sent.contains("LyrifyButton(stringResource(Res.string.lib_view_all)"))
        assertTrue(File("src/main/java/app/lyrify/ui/AndroidShell.kt").readText().contains("is Page.HuddlePages -> HuddleHistoryPage(page)"))
    }

    @Test
    fun `the history's lists read plays_db in pages, and a friend's play plays as the peek's Play does`() {
        val history = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleHistory.kt").readText()
        listOf("huddle.thread(friendId, from, limit)", "huddle.received(from, limit)", "huddle.friendPlays(friendId, from, limit)").forEach { assertTrue(it, history.contains(it)) }
        assertTrue(history.contains("playIt(graph.player, "))
        // A card or play kept at the top between two pages moves the next page down: what was read already shows once,
        // sorted out off the main thread.
        // After a turn of the phone as many rows as were read come back at once, so the list is where it was.
        assertTrue(history.contains("var reached by rememberSaveable { mutableIntStateOf(0) }"))
        assertTrue(history.contains("val asked = maxOf(PAGE, value.rows?.size ?: reached)"))
        // Retry reads again as many as were read, so the list stays where it was: retry keys the read, not the page.
        assertTrue(history.contains("key(filter) { rememberPages(list, written, { it.id }, sent.retry) {"))
        val peek = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleSheets.kt").readText().also { assertTrue("fun PeekSheet(", "fun PeekSheet(" in it) }.substringAfter("fun PeekSheet(").also { assertTrue("fun RowScope.PeekTile(", "fun RowScope.PeekTile(" in it) }.substringBefore("fun RowScope.PeekTile(")
        assertTrue(peek.contains("playIt(graph.player, "))
        // A friend's card on the Huddle page: Play, the same way, playing or paused (fx13).
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleScreen.kt").readText().contains("onPlay = { song -> playIt(graph.player, song, play, friend.friend.shownName, player) }"))
    }

    @Test
    fun `Play goes to one queue per friend, whatever song or time they played it`() {
        val sheets = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleSheets.kt").readText()
        val it = sheets.also { assertTrue("fun playIt(", "fun playIt(" in it) }.substringAfter("fun playIt(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n")
        // The friend's own queue (QueueBook.playAlong), named by the friend alone, never by their play's time.
        assertTrue(it.contains("player.playAlong(song.ref, 0, QueueSource(SourceKind.HUDDLE, \"friend:\${play.friend}\", name))"))
        assertFalse(sheets.contains("\${play.at}"))
    }

    @Test
    fun `a friend gone while their page is open shows they left, under Back, and closes nothing by itself`() {
        val history = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleHistory.kt").readText()
        // Back would close the player first when it is up over the page (NavState.back), and leave the page blank.
        assertFalse(history.contains("onBack() }"))
        listOf("private fun ThreadPage(", "private fun PlaysPage(").forEach { page ->
            assertTrue(page, history.also { assertTrue(page, page in it) }.substringAfter(page).also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n").contains("stringResource(Res.string.huddle_gone_title)"))
        }
    }

    @Test
    fun `a song sent with Send the song file too on says which friends get it without the file, from the player and from Send back`() {
        // The trace's addendum (fx8): from the player the switch shows for any friend on 4.2, and a friend before it got
        // the card alone under the same "Sent to <name>".
        val auk = friend("f1", "Auk")
        val ouzel = friend("f2", "Ouzel").copy(level = 2)
        assertTrue(withoutFile(auk, sendsFile = true))
        assertFalse(withoutFile(ouzel, sendsFile = true))
        assertFalse("the switch off, or an album, a playlist or a song too big: no file was to go", withoutFile(auk, sendsFile = false))
        // The sheet: the switch's choice for one song not too big, of a format that goes, shown or not (Send back to Auk alone hides it); her row
        // says she needs KJB 4.2 before the tap, and the toast says the card went without the file.
        val sheet = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleSheets.kt").readText().also { assertTrue("fun SendToFriendSheet(", "fun SendToFriendSheet(" in it) }.substringAfter("fun SendToFriendSheet(").also { assertTrue("fun ReceivedHost(", "fun ReceivedHost(" in it) }.substringBefore("fun ReceivedHost(")
        assertTrue(sheet.contains("val sendsFile = kind == CardKind.SONG && songs.size == 1 && !tooBig && CutFormats.reads(first.path) && settings.huddle.sendFile"))
        assertTrue(sheet.contains("sub = if (withoutFile(friend, sendsFile)) stringResource(Res.string.camp_invite_old) else null,"))
        // TalkBack hears it too (the Grok review, round 2): the row's description replaces its words.
        assertTrue(sheet.contains("description = listOfNotNull(stringResource(Res.string.huddle_send_to, friend.shownName), stringResource(Res.string.camp_invite_old).takeIf { withoutFile(friend, sendsFile) }).joinToString(\", \"),"))
        assertTrue(sheet.contains("getString(if (withoutFile(friend, sendsFile)) Res.string.huddle_sent_no_file else Res.string.huddle_sent, friend.shownName)"))
        val strings = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        assertTrue(strings.contains("""<string name="huddle_sent_no_file">Sent to %1${'$'}s, no file</string>"""))
    }

    @Test
    fun `a song's own file on its way or saved says so on its card's chip, one that cannot come says why, and only a card alone is Not in your library`() {
        val mine = song("Music/Kit Calloway/Paper Lantern.mp3", title = "Paper Lantern", artist = "Kit Calloway")
        // The owner's r5: a friend's card said Not in your library while its file came (fx8).
        for (stage in listOf(FileStage.WAITING, FileStage.RECEIVING, FileStage.SAVED, FileStage.HELD, FileStage.OTHER_COPY)) assertEquals(stage.name, Have.COMING, haveOf(Match.Missing, null, stage))
        for (stage in listOf(FileStage.FAILED, FileStage.EXPIRED, FileStage.NO_ROOM)) assertEquals(stage.name, Have.LOST, haveOf(Match.Missing, null, stage))
        // Before the library is matched, its file still says.
        assertEquals(Have.COMING, haveOf(null, null, FileStage.RECEIVING))
        // A card that came alone.
        assertEquals(Have.NONE, haveOf(Match.Missing, null))
        // Saved, it plays from the card and is in your library, whatever its tags (the trace's addendum).
        val saved = song("Music/kjb/Kit Calloway - Paper Lantern.mp3", title = "Track 01", artist = null)
        val file = SongFile("audio:mp3:" + "a1".repeat(32), "mp3", "Zm9vYmFyYmF6cXV4MTIzNA", "kjb-huddle.up.railway.app", 1_000, 1, 9_000_000)
        val received = IncomingFile(file.fileId, "f1", lantern, file, FileStage.SAVED, saved = saved.path)
        assertEquals(Have.ALL, haveOf(cardMatcher(listOf(saved), received = listOf(received)).match(lantern), null, FileStage.SAVED))
        // Found, or a loose match still to be answered: as before, whatever its file.
        assertEquals(Have.ALL, haveOf(Match.Found(mine), null, FileStage.SAVED))
        assertEquals(Have.MAYBE, haveOf(Match.Maybe(mine), null, FileStage.RECEIVING))
        // The card opened tells its file's words on the chip, once, and a card alone keeps Get <name>'s copy.
        val sheet = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleSheets.kt").readText().also { assertTrue("private fun ReceivedSheet(", "private fun ReceivedSheet(" in it) }.substringAfter("private fun ReceivedSheet(").also { assertTrue("return\n    }\n    LyrifySheet(", "return\n    }\n    LyrifySheet(" in it) }.substringBefore("return\n    }\n    LyrifySheet(")
        // Changed on purpose (U2h-c): the stage shown, which is a failed one for a file the iPhone can't play; on Android it is the file's own.
        // Changed on purpose (U2h-c2): shown asks the graph what this phone plays, for a file still on the server too.
        assertTrue("the opened card's chip has its file's stage as shown and its words", sheet.contains("file = arriving?.let { it.shown(graph::plays) to copyWords(CopyState.File(it), from, wifiOnly) })"))
        // A had copy asked for again as a new file (Grok review): the chip's had is the file it shows, not the card's first.
        // Changed on purpose (U2h-c council r2): only a had copy this phone can play.
        assertTrue(sheet.contains("had = arriving?.hadHere == true,"))
        assertFalse(sheet.contains("Text(copyWords(CopyState.File(arriving)"))
        // Changed on purpose (fx13): its Get <name>'s copy is the friend's song's one button, whose steps it shows.
        assertTrue(sheet.contains("answerable -> FriendSongButton(checkNotNull(friend), song, offer, copy, Modifier.fillMaxWidth())"))
        // The Grok review: the Huddle page's postcards follow their card's file too, and a play's row, whose line already
        // says where their copy is, shows no chip and tells TalkBack no Not in your library meanwhile.
        val parts = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleParts.kt").readText()
        // Changed on purpose (council): a postcard follows the newest file of its friend's song, as its card opened does.
        // Changed on purpose (U2h-c): the stage shown, as the opened card's above.
        // Changed on purpose (U2h-c2): as above.
        assertTrue("a postcard's chip has its newest file's stage as shown and its words", parts.also { assertTrue("fun KeptPostcard(", "fun KeptPostcard(" in it) }.substringAfter("fun KeptPostcard(").contains("file = (kept as? Received)?.takeIf { card.file != null }?.let { received -> incoming.values.filter { it.friendId == received.friend && it.song == card.songs.first() }.maxByOrNull { it.at } }?.let { it.shown(graph::plays) to copyWords(CopyState.File(it), name, wifiOnly) },"))
        // Changed on purpose (u6 round 3, Grok review): a song whose audio was here already has the check of In your library.
        assertTrue(parts.also { assertTrue("fun Postcard(", "fun Postcard(" in it) }.substringAfter("fun Postcard(").also { assertTrue("fun KeptPostcard(", "fun KeptPostcard(" in it) }.substringBefore("fun KeptPostcard(").contains("HaveChip(have, Modifier.padding(top = 2.dp), some, file, had)"))
        assertTrue(parts.also { assertTrue("fun KeptPostcard(", "fun KeptPostcard(" in it) }.substringAfter("fun KeptPostcard(").contains("had = (kept as? Received)?.takeIf { card.file != null }?.let { received -> incoming.values.filter { it.friendId == received.friend && it.song == card.songs.first() }.maxByOrNull { it.at } }?.hadHere == true,"))
        val plays = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleHistory.kt").readText().also { assertTrue("private fun PlaysPage(", "private fun PlaysPage(" in it) }.substringAfter("private fun PlaysPage(")
        assertTrue(plays.contains("if (match != null && match !is Match.Found && copy !is CopyState.File) HaveChip(match)"))
        assertTrue(plays.contains("Match.Missing -> stringResource(Res.string.huddle_not_found).takeIf { copy !is CopyState.File }"))
    }

    @Test
    fun `a card you sent opens as yours, to whom it went, with Play and neither Send back nor Get their copy`() {
        val sheet = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleSheets.kt").readText().also { assertTrue("private fun ReceivedSheet(", "private fun ReceivedSheet(" in it) }.substringAfter("private fun ReceivedSheet(").also { assertTrue("private fun SentBy(", "private fun SentBy(" in it) }.substringBefore("private fun SentBy(")
        assertTrue(sheet.contains("val mine = kept is Sent"))
        // Changed on purpose (HY2): neither shows for a past friend's card either ([answerable]).
        assertTrue(sheet.contains("val answerable = !mine && friend != null"))
        // Changed on purpose (U2h-a): Send back also needs the phone's song picker (UiFeatures.sendSongs).
        assertTrue(sheet.contains("if (answerable && graph.features.sendSongs) LyrifyButton(stringResource(Res.string.huddle_send_back)"))
        // Changed on purpose (fx13): the text ask is gone; a friend's copy is asked for from their phone, by a friend's card.
        assertTrue(sheet.contains("answerable -> FriendSongButton("))
        assertTrue(sheet.contains("val copy = friend?.takeIf { answerable }?.let { copyState(it, song, wants, incoming.values) }"))
        // Only a friend's card is opened: one you sent writes nothing.
        assertTrue(sheet.contains("LaunchedEffect(id) { if (!mine) huddle.opened(id) }"))
    }

    @Test
    fun `past friends end the Huddle page's friends list when there are any, and open a page of them, each their history`() {
        val page = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleScreen.kt").readText().also { assertTrue("fun HuddlePage(", "fun HuddlePage(" in it) }.substringAfter("fun HuddlePage(")
        assertTrue(page.contains("if (shown.past.isNotEmpty()) {"))
        // After the friends not playing, before the invites.
        assertTrue(page.indexOf("item(key = \"past\"") in page.indexOf("item(key = \"idle\"")..page.indexOf("item(key = \"invites\""))
        assertTrue(page.also { assertTrue("item(key = \"past\"", "item(key = \"past\"" in it) }.substringAfter("item(key = \"past\"").also { assertTrue("item(key = \"invites\"", "item(key = \"invites\"" in it) }.substringBefore("item(key = \"invites\"").contains("nav.open(Page.HuddlePast)"))
        val history = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleHistory.kt").readText()
        assertTrue(history.contains("Page.HuddlePast -> PastPage { nav.back() }"))
        val list = history.also { assertTrue("private fun PastPage(", "private fun PastPage(" in it) }.substringAfter("private fun PastPage(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n")
        assertTrue(list.contains("stringResource(Res.string.huddle_past_title)"))
        assertTrue(list.contains("nav.open(Page.HuddleThread(past.id))"))
    }

    @Test
    fun `a past friend's pages keep the history under the name you saw them by, say they left, and the thread offers Delete history, asked first`() {
        val history = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleHistory.kt").readText()
        listOf("private fun ThreadPage(", "private fun PlaysPage(").forEach { name ->
            val page = history.also { assertTrue(name, name in it) }.substringAfter(name).also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n")
            assertTrue(name, page.contains("val past = state?.past?.firstOrNull { it.id == friendId }"))
            assertTrue(name, page.contains("val name = friend?.shownName ?: past?.name.orEmpty()"))
            assertTrue(name, page.contains("stringResource(Res.string.huddle_past_note)"))
        }
        val thread = history.also { assertTrue("private fun ThreadPage(", "private fun ThreadPage(" in it) }.substringAfter("private fun ThreadPage(").also { assertTrue("\n}\n", "\n}\n" in it) }.substringBefore("\n}\n")
        assertTrue(thread.contains("MenuRow(stringResource(Res.string.huddle_delete_history), glyph(Glyph.DELETE), destructive = true"))
        assertTrue(thread.contains("ConfirmDialog("))
        assertTrue(thread.contains("huddle.deleteHistory(friendId)"))
        assertTrue("nothing to send to a past friend", thread.contains("action = stringResource(Res.string.huddle_send_song_to, name).takeIf { past == null && LocalUiGraph.current.features.sendSongs }"))
        // View all keeps a past friend's cards, under the name you saw them by, and shows whenever cards are kept, a past
        // friend's alone too; the row itself shows friends still here.
        assertTrue(history.also { assertTrue("private fun CardsPage(", "private fun CardsPage(" in it) }.substringAfter("private fun CardsPage(").contains("state?.past.orEmpty().associate { it.id to it.name }"))
        val sent = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleScreen.kt").readText().also { assertTrue("item(key = \"sent\"", "item(key = \"sent\"" in it) }.substringAfter("item(key = \"sent\"").also { assertTrue("item(key = \"postcards\"", "item(key = \"postcards\"" in it) }.substringBefore("item(key = \"postcards\"")
        assertTrue(sent.contains("if (!cards.isNullOrEmpty()) LyrifyButton(stringResource(Res.string.lib_view_all)"))
        val strings = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        assertTrue(strings.also { assertTrue("<string name=\"huddle_remove_text\">", "<string name=\"huddle_remove_text\">" in it) }.substringAfter("<string name=\"huddle_remove_text\">").also { assertTrue("</string>", "</string>" in it) }.substringBefore("</string>").contains("stays on this phone"))
    }

    @Test
    fun `a song saved from Search on YouTube before fx13 still plays from its friend's card, and their cards look again once it is saved`() {
        // Changed on purpose (fx13): Huddle no longer searches YouTube, so no new download names a friend's song; the
        // matcher still reads the downloads that did (Downloads' saved card songs).
        val huddle = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleSheets.kt").readText() + File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleHistory.kt").readText()
        assertFalse(huddle.contains("YouTubeSearchSheet("))
        assertFalse(File("src/main/java/app/lyrify/ui/DownloadsScreen.kt").readText().contains("card = card"))
        // Back on the card, a song saved after "Not this one" is found: its chip says so, as its Play does.
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleSheets.kt").readText().contains("HaveChip(if (match is Match.Maybe && said[0] == false) Match.Missing else match, "))
        // Friends' songs are matched again, off the main thread, when the library is read again or a download ends: the
        // app's one matcher since fx5 (item 16).
        // Changed on purpose (fx8): and Huddle's song files, so a saved one plays from its card.
        assertTrue(File("src/main/java/app/lyrify/huddle/HuddleGraph.kt").readText().contains("cardMatchers(LibraryGraph.repository(context).state, Downloads.state.map { it.items.savedCards() to it.answers }, files(context).incoming.map { it.values.toList() })"))
    }

    @Test
    fun `every answer to Is this the song is kept for good, Yes and No, on a friend's card, their now playing and their history (item 142)`() {
        val sheets = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleSheets.kt").readText()
        val history = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleHistory.kt").readText()
        // A card's song: its own Yes and No, and each song's of an album or a playlist, all through one answer.
        assertTrue(sheets.contains("graph.answerDownload(card.songs[at], song.path, yes)"))
        // A friend's now playing (the peek), and a play in their history.
        assertTrue(sheets.contains("graph.answerDownload(play.song, offer.song.path, false)"))
        assertTrue(sheets.contains("graph.answerDownload(play.song, offer.song.path, true)"))
        assertTrue(history.contains("graph.answerDownload(play.song, song.path, true)"))
        assertTrue(history.contains("graph.answerDownload(play.song, song.path, false)"))
        // Only the No button says No: back or a tap outside closes the question and asks again next time (Grok review).
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/Components.kt").readText().contains("LyrifyButton(dismiss, { exit.leave(onDismissButton) }"))
        assertTrue(history.contains("onDismiss = { asking = null },\n            onDismissButton = {"))
        assertTrue(sheets.contains("onDismiss = { asking = null },\n                onDismissButton = {"))
        // The cards look again once an answer is kept. Changed on purpose (fx8): with Huddle's saved song files too.
        assertTrue(File("../shared/src/commonMain/kotlin/app/lyrify/huddle/Cards.kt").readText().contains("build(songs, linked.first, linked.second, saved)"))
    }

    @Test
    fun `What leaves your phone and the server's own list name what 4_3 adds, as the release notes do`() {
        val strings = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        val privacy = Regex("""<string name="huddle_privacy((?:_(?!title)\w+)?)">([^<]*)</string>""").findAll(strings).associate { it.groupValues[1] to it.groupValues[2] }
        val says = mapOf(
            "" to listOf("your photo if you add one", "what your version of KJB can do", "a friend with their name"),
            "_songs" to listOf("When you send a song, album or playlist, its name goes"),
            "_files" to listOf("KJB's storage keeps it for 3 days at most", "The song's synced lyrics go with it, sealed, if your friend's KJB can read them, marked if your phone knows that KJB's AI made them."),
            "_copy" to listOf("When a friend asks for your copy of a song, KJB asks you before it sends it, unless you set Song requests from friends to Send automatically in Settings."),
            "_tells" to listOf("When a friend asks for a song you don't have, or one KJB can't send, your phone tells them by itself that they can't get it from you.", "whether you already have the song", "KJB's storage, where song files wait, sees a file's size, your phone's internet address and which version of KJB you have, never the song."),
            "_plays" to listOf("each song you play"),
            "_server" to listOf("kind and size", "your phone's internet address and which version of KJB you have. It saves neither, but keeps the address in its memory until it next restarts", "The company that runs its computers may keep both in a log", "every one within 30 days"),
            "_wake" to listOf("which version of KJB you have", "which app installed it", "Google also sees its internet address"),
            "_wake_iphone" to listOf("which version of KJB you have", "address Apple gives your phone", "Google also sees its internet address. Apple sees it too: your phone stays connected to Apple for every app's notifications."),
            "_address" to listOf("only a fingerprint of it in memory until it next restarts"),
            "_camp" to listOf("everyone in it, also people who aren't your friends", "your name and random number", "whether you are there, away, getting the song or grabbing a drink", "whether the host lets you control the music", "whether your KJB can take friend requests from people in it"),
            "_camp_songs" to listOf(
                "The host's phone also tells everyone in the Camp the songs that play and come next, who added each and whether it is one of their favourites, songs dedicated with a note, reactions, phrases, goodbyes, and the Camp's rules, like who may control it and how friends join.",
                "The host also gets the songs you suggest, what you tap in the player, the friends you ask to invite, and what the Camp needs to keep in step.",
            ),
            "_camp_open" to listOf("While friends can join a Camp or ask to, its host's friends", "Then the friends you share your plays with"),
            "_camp_files" to listOf("A Camp sends song files by itself", "A song's synced lyrics go with it, sealed, if the KJB that gets it can read them, marked if your phone knows that KJB's AI made them."),
            "_camp_requests" to listOf("through its host"),
            "_invite" to listOf("An invite link holds", "Anyone who has the link can read that", "Once you have read a friend's answer, the server keeps only a fingerprint of it until the invite expires"),
        )
        assertEquals(says.keys, privacy.keys)
        for ((text, words) in says) for (said in words) assertTrue("huddle_privacy$text: $said", said in privacy.getValue(text))
        val api = File("../huddle-server/API.md").readText()
        val sees = api.substring(api.indexOf("## What the server can see"))
        for (said in listOf("reactions", "`HERE`", "picks", "join answers", "lyrics", "open Camp")) {
            assertTrue(said, sees.contains(said))
        }
        assertTrue((privacy.values.joinToString() + sees).none { it == '\u2014' })
    }

    @Test
    fun `an invite cancelled after a friend accepted it says who had already joined`() {
        // Council c2 round 2 (Claude): the friend was added with nothing said, after the tap on Cancel.
        assertTrue("""<string name="huddle_cancel_joined">%1${'$'}s had already joined</string>""" in File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText())
        val page = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleScreen.kt").readText()
        assertTrue(page.contains("is Cancelled.Joined -> toasts.show(Toast(getString(Res.string.huddle_cancel_joined, cancelled.friend.shownName), glyph(Glyph.PERSON)))"))
        assertTrue(page.contains("Cancelled.NoAnswer -> toasts.show(Toast(getString(Res.string.huddle_no_answer), glyph(Glyph.ERROR), Tone.ERROR))"))
    }

    @Test
    fun `a Listen first copy plays from the postcard at once, its own copy, with Send back, and its heart asks only while the copy is here`() {
        val ui = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui")
        val sheet = File(ui, "HuddleSheets.kt").readText().substringAfter("private fun ReceivedSheet(").substringBefore("\n}\n")
        // The postcard's Play (playNow): a Listen first copy here plays at once, as a song you have; one still coming opens the sheet.
        assertTrue(sheet.contains("((found.singleOrNull() as? Match.Found)?.song ?: arriving?.let(files::listen))?.let { play(listOf(it)) }"))
        // Play, Send back, then Keep; each card plays its own copy.
        val listen = sheet.substringAfter("arriving?.listen == true && arriving.stage == FileStage.SAVED ->").substringBefore("offer is PeekOffer.Play ->")
        val order = listOf("Res.string.huddle_play", "Res.string.huddle_send_back", "Res.string.camp_keep").map { listen.indexOf(it) }
        assertTrue("$order", order.all { it >= 0 } && order == order.sorted())
        assertTrue(listen.contains("files.listen(arriving)"))
        // The same sheet says when it goes.
        assertTrue(sheet.contains("Res.string.huddle_listen_note"))
        val huddle = File(ui, "Huddle.kt").readText()
        assertTrue(huddle.substringAfter("fun FriendSongButton(").substringBefore("\n}\n").contains("files.listen(file)?.let(onPlay)"))
        // Gone after 7 days only for a copy that came: one the server let go before it came reads expired as any.
        assertTrue(huddle.contains("FileStage.EXPIRED -> stringResource(if (copy.file.listen && copy.file.got >= FileSeal.records(copy.file.file.size)) Res.string.huddle_listen_gone else Res.string.huddle_file_expired)"))
        // The player's heart: Keep this song? only for a Listen first copy here, else the heart as for any song not here.
        val row = File(ui, "PlayerControls.kt").readText().substringAfter("PlayerButton.FAVOURITE ->").substringBefore("PlayerButton.LIBRARY ->")
        assertTrue(row.contains("it.listen && it.stage == FileStage.SAVED"))
        assertTrue(row.contains("graph.songFiles.onDisk(path)"))
        // Keep from the sheet says it went, or that it did not; the setting's line reads as its siblings, no full stop.
        val asks = File(ui, "CampSheets.kt").readText().substringAfter("fun CampSaveAsk(").substringBefore("\n}\n")
        assertTrue(asks.contains("Res.string.huddle_file_had else Res.string.huddle_file_saved"))
        assertTrue(asks.contains("if (listen) launch { toasts.say(Res.string.lib_not_saved) }"))
        val strings = File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText()
        assertEquals("Play it from the card, then tap Keep to add it to your library. It goes after 7 days if you don't", strings.substringAfter("name=\"set_huddle_listen_first_text\">").substringBefore("</string>"))
    }
}
