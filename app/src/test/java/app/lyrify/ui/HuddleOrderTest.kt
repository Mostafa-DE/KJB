package app.lyrify.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import app.lyrify.data.LedgerState
import app.lyrify.huddle.CampMember
import app.lyrify.huddle.CampMemberState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.HuddleFiles
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.Message
import app.lyrify.huddle.NowCover
import app.lyrify.huddle.NowState
import app.lyrify.settings.DockTab
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Friends stay in their places (hv2, the owner's 4.3 report: faces kept sliding left and right). The Library friends row
 * (ho1, the owner's order): those playing first, whoever began playing first first (their stretch, not their song), then
 * everyone else, whoever stopped last first, then those never seen playing; ties A to Z by the name you see. A face moves
 * only when someone starts or stops playing. The Huddle page's Listening now cards go in the same order. Made-up names.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w800dp-h800dp-xxhdpi")
class HuddleOrderTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 600_000)
    private val bell = CardSong("Brass Bell", "Kit Calloway", "Harbour Glass", 600_000)

    private fun friend(id: String, name: String) = Friend(id, name, "out-$id", "in-$id", "ok", "ik", "join-$id", addedAt = 1)

    private val wren = friend("f1", "Wren")
    private val avocet = friend("f2", "Avocet")
    private val juniper = friend("f3", "Juniper")
    private val rook = friend("f4", "Rook")
    private val kestrel = friend("f5", "Kestrel")
    private val alder = friend("f6", "Alder")
    private val quill = friend("f7", "Quill")
    private val moss = friend("f8", "Moss")
    private val names = listOf(wren, avocet, juniper, rook, kestrel, alder, quill, moss).map { it.shownName }

    /** A now told [ago] ms before [now], [positionMs] into [song]. */
    private fun told(song: CardSong, now: Long, ago: Long, positionMs: Long, state: NowState = NowState.PLAYING) = Message.Now("n-$ago-$positionMs", now - ago, song, state, positionMs)

    /** The friends' names as they read from left to right, of the faces or cards whose words [says] of a friend's name. */
    private fun order(says: (name: String, said: String) -> Boolean): List<String> {
        compose.waitForIdle()
        return compose.onAllNodes(SemanticsMatcher("names a friend") { node -> node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { said -> names.any { says(it, said) } } })
            .fetchSemanticsNodes()
            .sortedBy { it.boundsInRoot.left }
            .map { node -> node.config[SemanticsProperties.ContentDescription].first().substringBefore(",") }
    }

    @Test
    @Config(qualifiers = "w1200dp-h800dp-xxhdpi")
    fun theFriendsRowPutsThoseWhoBeganPlayingFirstFirstThenWhoeverStoppedLastThenThoseNeverSeenAToZAndOnlyAStartOrAStopMovesAFace() {
        val now = System.currentTimeMillis()
        // Juniper and Kestrel were playing when the app opened (the same moment), Wren began after; their songs began in
        // another order (Kestrel's first, Juniper's last). Rook paused 2 s ago; Avocet and Moss last played an hour ago;
        // Alder and Quill were never seen playing.
        val opened = now - 60_000
        val hourAgo = now - 3_600_000
        var state by mutableStateOf(
            HuddleState(
                name = "Me",
                friends = listOf(wren, avocet.copy(lastPlayed = hourAgo), juniper, rook.copy(lastPlayed = now - 2_000), kestrel, alder, quill, moss.copy(lastPlayed = hourAgo)),
                live = mapOf(
                    wren.id to told(lantern, now, ago = 1_000, positionMs = 5_000),
                    juniper.id to told(bell, now, ago = 1_000, positionMs = 1_000),
                    kestrel.id to told(bell, now, ago = 10_000, positionMs = 200_000),
                    rook.id to told(lantern, now, ago = 2_000, positionMs = 50_000, NowState.PAUSED),
                ),
                playingSince = mapOf(wren.id to now - 30_000, juniper.id to opened, kestrel.id to opened, rook.id to opened),
            ),
        )
        var at by mutableStateOf(now)
        compose.setContent { Shell { FriendsRow(state, at, Modifier.fillMaxWidth(), onFriend = {}, onInvite = {}, onPrivately = {}) } }
        // A face says the name alone, or the name and what they play or played.
        val faces = { order { name, said -> said == name || said.startsWith("$name,") } }
        assertEquals(listOf("Juniper", "Kestrel", "Wren", "Rook", "Avocet", "Moss", "Alder", "Quill"), faces())
        // Wren's and Juniper's next songs, the other way round in their songs, and Rook's stop after the pause: nobody moves.
        at = now + 60_000
        state = state.copy(
            live = state.live + mapOf(
                wren.id to told(bell, at, ago = 0, positionMs = 0),
                juniper.id to told(lantern, at, ago = 2_000, positionMs = 140_000),
                rook.id to told(lantern, at, ago = 0, positionMs = 50_000, NowState.STOPPED),
            ),
        )
        assertEquals(listOf("Juniper", "Kestrel", "Wren", "Rook", "Avocet", "Moss", "Alder", "Quill"), faces())
        // The 30 s tick, nothing new told.
        at += 30_000
        assertEquals(listOf("Juniper", "Kestrel", "Wren", "Rook", "Avocet", "Moss", "Alder", "Quill"), faces())
        // Juniper pauses, then Kestrel: the one who stopped last first among those not playing.
        state = state.copy(live = state.live + (juniper.id to told(lantern, at, ago = 0, positionMs = 141_000, NowState.PAUSED)), friends = state.friends.map { if (it.id == juniper.id) it.copy(lastPlayed = at) else it })
        assertEquals(listOf("Kestrel", "Wren", "Juniper", "Rook", "Avocet", "Moss", "Alder", "Quill"), faces())
        at += 5_000
        state = state.copy(live = state.live + (kestrel.id to told(bell, at, ago = 0, positionMs = 290_000, NowState.PAUSED)), friends = state.friends.map { if (it.id == kestrel.id) it.copy(lastPlayed = at) else it })
        assertEquals(listOf("Wren", "Kestrel", "Juniper", "Rook", "Avocet", "Moss", "Alder", "Quill"), faces())
        // Juniper plays again, then Alder starts: each behind those already playing.
        at += 5_000
        state = state.copy(live = state.live + (juniper.id to told(lantern, at, ago = 0, positionMs = 141_000)), playingSince = state.playingSince + (juniper.id to at))
        assertEquals(listOf("Wren", "Juniper", "Kestrel", "Rook", "Avocet", "Moss", "Alder", "Quill"), faces())
        at += 5_000
        state = state.copy(live = state.live + (alder.id to told(bell, at, ago = 0, positionMs = 0)), playingSince = state.playingSince + (alder.id to at))
        assertEquals(listOf("Wren", "Juniper", "Alder", "Kestrel", "Rook", "Avocet", "Moss", "Quill"), faces())
    }

    @Test
    @Config(qualifiers = "w800dp-h2400dp-xxhdpi")
    fun theListeningNowCardsGoInTheFriendsRowsOrderAndOnlyAStartOrAStopMovesACard() {
        val activity = compose.activity
        val now = System.currentTimeMillis()
        // A card says the name, then Playing now or Paused; the not-playing list's rows (Rook's, on this tall screen) do not.
        val cards = { order { name, said -> said.startsWith("$name, Playing now,") || said.startsWith("$name, Paused,") } }
        var live: MutableStateFlow<Map<String, Message.Now>>? = null
        var began: MutableStateFlow<Map<String, Long>>? = null
        try {
            runBlocking { HuddleFiles.of(activity).change { HuddleState(name = "Me", friends = listOf(wren, avocet.copy(lastPlayed = now - 60_000), juniper, rook)) } }
            // Friends' nows and when they began playing live in memory only (Huddle.live, Huddle.since): put there as a read would.
            val huddle = HuddleGraph.huddle(activity)
            @Suppress("UNCHECKED_CAST")
            val nows = Huddle::class.java.getDeclaredField("live").apply { isAccessible = true }.get(huddle) as MutableStateFlow<Map<String, Message.Now>>
            @Suppress("UNCHECKED_CAST")
            val since = Huddle::class.java.getDeclaredField("since").apply { isAccessible = true }.get(huddle) as MutableStateFlow<Map<String, Long>>
            live = nows
            began = since
            // Wren began playing before Juniper, though Juniper's song began first; Avocet paused a minute ago.
            since.value = mapOf(wren.id to now - 120_000, juniper.id to now - 30_000)
            nows.value = mapOf(
                wren.id to told(lantern, now, ago = 1_000, positionMs = 5_000),
                juniper.id to told(bell, now, ago = 5_000, positionMs = 200_000),
                avocet.id to told(bell, now, ago = 60_000, positionMs = 100_000, NowState.PAUSED),
            )
            compose.setContent { Shell { HuddlePage(onBack = {}) } }
            compose.waitUntil(10_000) { cards().size == 3 }
            assertEquals(listOf("Wren", "Juniper", "Avocet"), cards())
            // Their next songs: nobody moves.
            nows.value = nows.value + mapOf(wren.id to told(bell, now, ago = 0, positionMs = 0), juniper.id to told(lantern, now, ago = 0, positionMs = 0))
            assertEquals(listOf("Wren", "Juniper", "Avocet"), cards())
            // Wren pauses: behind Juniper, before Avocet, who paused earlier.
            runBlocking { HuddleFiles.of(activity).change { state -> state.copy(friends = state.friends.map { if (it.id == wren.id) it.copy(lastPlayed = now) else it }) } }
            nows.value = nows.value + (wren.id to told(bell, now, ago = 0, positionMs = 1_000, NowState.PAUSED))
            compose.waitUntil(10_000) { cards().first() == "Juniper" }
            assertEquals(listOf("Juniper", "Wren", "Avocet"), cards())
        } finally {
            live?.value = emptyMap()
            began?.value = emptyMap()
            runBlocking { HuddleFiles.of(activity).change { HuddleState() } }
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h2400dp-xxhdpi")
    fun aFriendListeningInYourCampPlaysOnTheFriendsRowAndInListeningNowAndOutOfItAsBefore() {
        val activity = compose.activity
        val now = System.currentTimeMillis()
        val camp = HuddleGraph.camp(activity)
        // Juniper listens in your Camp on a KJB that tells no now of it; Wren plays on her own; Rook played an hour ago.
        val listener = juniper.copy(self = "s-juniper")
        val state = HuddleState(
            name = "Me",
            friends = listOf(wren, listener, rook.copy(lastPlayed = now - 3_600_000)),
            live = mapOf(wren.id to told(lantern, now, ago = 1_000, positionMs = 5_000)),
            playingSince = mapOf(wren.id to now - 30_000),
        )
        val members = listOf(CampMember("Juniper", CampMemberState.LISTENING, "s-juniper"))
        val hosting = CampView(CampPhase.HOSTING, "Y2FtcC1vbmUtMTIzNDU2Nw", null, "Me", Message.CampState("s1", 0, "Y2FtcC1vbmUtMTIzNDU2Nw", 1, now - 10_000, 0, true, bell, "h-bell", members = members), ownQueue = true)
        val faces = { order { name, said -> said == name || said.startsWith("$name,") } }
        val cards = { order { name, said -> said.startsWith("$name, Playing now,") || said.startsWith("$name, Paused,") } }
        var page by mutableStateOf(false)
        try {
            camp.putView(hosting)
            compose.setContent { Shell { if (page) HuddlePage(onBack = {}) else FriendsRow(state, now, Modifier.fillMaxWidth(), onFriend = {}, onInvite = {}, onPrivately = {}) } }
            assertEquals(listOf("Wren", "Juniper", "Rook"), faces())
            // Out of the Camp: as before, Juniper never seen playing.
            camp.putView(hosting.copy(phase = CampPhase.ENDED))
            assertEquals(listOf("Wren", "Rook", "Juniper"), faces())
            // Listening now on the Huddle page.
            runBlocking { HuddleFiles.of(activity).change { state.copy(live = emptyMap(), playingSince = emptyMap()) } }
            camp.putView(hosting)
            page = true
            compose.waitUntil(10_000) { cards().isNotEmpty() }
            assertEquals(listOf("Juniper"), cards())
        } finally {
            camp.putView(CampView())
            runBlocking { HuddleFiles.of(activity).change { HuddleState() } }
        }
    }

    /** Wren playing [lantern] with its cover, Juniper paused on it, Rook who last played [bell] an hour ago, on the friends row. */
    private fun threeFaces(cover: NowCover? = null) {
        val now = System.currentTimeMillis()
        val state = HuddleState(
            name = "Me",
            friends = listOf(wren, juniper, rook),
            live = mapOf(
                wren.id to told(lantern, now, ago = 1_000, positionMs = 5_000).copy(cover = cover),
                juniper.id to told(lantern, now, ago = 2_000, positionMs = 50_000, NowState.PAUSED).copy(cover = cover),
            ),
            plays = listOf(FriendPlay(rook.id, now - 3_600_000, bell)),
            playingSince = mapOf(wren.id to now - 30_000),
        )
        compose.setContent { Shell { FriendsRow(state, now, Modifier.fillMaxWidth(), onFriend = {}, onInvite = {}, onPrivately = {}) } }
        compose.waitForIdle()
    }

    @Test
    fun talkBackSaysEachFaceOnTheFriendsRowAsPlayingASongByItsArtistPausedOrWhenTheyLastPlayed() {
        threeFaces()
        for (words in listOf("Wren, playing Paper Lantern by Kit Calloway", "Juniper, paused", "Rook, played 1 hour ago")) compose.onNodeWithContentDescription(words).assertExists()
    }

    @Test
    fun aFriendPlayingShowsTheirSongsCoverInTheRingAndAPausedOrQuietOneTheirLetterOnGrey() {
        val red = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }
        threeFaces(NowCover(ByteArrayOutputStream().also { red.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()))
        val shot = compose.onRoot().captureToImage().asAndroidBitmap()
        val px = compose.activity.resources.displayMetrics.density
        // A point of face [name] (its 56 dp face 4 dp under the top of its stop), in dp from the face's top left.
        fun at(name: String, x: Float, y: Float): Int {
            val stop = compose.onNodeWithContentDescription("$name,", substring = true).getBoundsInRoot()
            return shot.getPixel((((stop.left + stop.right) / 2).value - 28 + x).times(px).toInt(), (stop.top.value + 4 + y).times(px).toInt())
        }
        val middle = at("Wren", 28f, 28f)
        assertTrue("Wren's cover, ${Integer.toHexString(middle)}", android.graphics.Color.red(middle) > 200 && android.graphics.Color.green(middle) < 60)
        val letter = at("Juniper", 28f, 28f)
        assertTrue("no cover while paused, ${Integer.toHexString(letter)}", android.graphics.Color.red(letter) < 200 || android.graphics.Color.green(letter) >= 60)
        // Low on the face, clear of its letter, badge and lighter middle: the face's own ground, a grey for those not playing.
        for (name in listOf("Juniper", "Rook")) {
            val ground = at(name, 22f, 47f)
            val (r, g, b) = listOf(16, 8, 0).map { ground shr it and 0xFF }
            assertTrue("$name: ${Integer.toHexString(ground)}", abs(r - g) <= 2 && abs(g - b) <= 2)
        }
    }

    @Test
    fun theFriendsRowKeepsItsFullSizeFacesOf56DpOverTheNameAndAShortLine() {
        threeFaces()
        val shot = compose.onRoot().captureToImage().asAndroidBitmap()
        val px = compose.activity.resources.displayMetrics.density
        val stop = compose.onNodeWithContentDescription("Rook,", substring = true).getBoundsInRoot()
        val left = (stop.left.value * px).toInt()
        val right = (stop.right.value * px).toInt()
        val plain = shot.getPixel(left + 1, (stop.top.value * px).toInt() + 1)
        // Across the face's middle: from its ring's left edge to its right.
        val middle = ((stop.top.value + 4 + 28) * px).toInt()
        val drawn = (left until right).filter { shot.getPixel(it, middle) != plain }
        assertEquals(56f, (drawn.last() - drawn.first() + 1) / px, 1.5f)
        // Under the face, two lines of words: the name, then when they played.
        val under = ((stop.top.value + 4 + 56 + 2) * px).toInt() until (stop.bottom.value * px).toInt()
        val inked = under.filter { y -> (left until right).any { shot.getPixel(it, y) != plain } }
        assertEquals(2, inked.zipWithNext().count { (a, b) -> b > a + 1 } + 1)
    }

    @Composable
    private fun Shell(content: @Composable () -> Unit) {
        val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
        val lyrics = LyricsUi(
            ledger = LedgerState(),
            timing = PlainTiming.NO_AI,
            removal = RemovalState(leftOnDisk = { emptySet() }, remove = {}),
            connected = true,
            retrying = false,
            onRetryFailed = {},
            notWatching = false,
            onOpenNotificationAccess = {},
        )
        CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalLedger provides rememberUpdatedState(lyrics.ledger), LocalToasts provides remember { ToastState() }) { LyrifyTheme(content = content) }
    }
}
