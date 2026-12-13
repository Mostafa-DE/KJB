package app.lyrify.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.huddle.CampMember
import app.lyrify.huddle.CampMemberState
import app.lyrify.huddle.CampPhase
import app.lyrify.huddle.CampView
import app.lyrify.huddle.Card
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Friend
import app.lyrify.huddle.FriendPlay
import app.lyrify.huddle.HuddleFiles
import app.lyrify.huddle.HuddleGraph
import app.lyrify.huddle.HuddleLog
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Huddle
import app.lyrify.huddle.Message
import app.lyrify.huddle.NowCover
import app.lyrify.huddle.NowState
import app.lyrify.huddle.Received
import app.lyrify.settings.DockTab
import app.lyrify.settings.LibraryTab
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
    private fun threeFaces(cover: NowCover? = null, photos: Map<String, NowCover> = emptyMap()) {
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
        compose.setContent { Shell { CompositionLocalProvider(LocalPhotos provides photos) { FriendsRow(state, now, Modifier.fillMaxWidth(), onFriend = {}, onInvite = {}, onPrivately = {}) } } }
        compose.waitForIdle()
    }

    /** A point of the face of the stop TalkBack names [name] first (its 56 dp face 4 dp under the stop's top), in dp from the face's top left. */
    private fun at(shot: Bitmap, name: String, x: Float, y: Float): Int {
        val px = compose.activity.resources.displayMetrics.density
        val stop = compose.onNodeWithContentDescription("$name,", substring = true).getBoundsInRoot()
        return shot.getPixel((((stop.left + stop.right) / 2).value - 28 + x).times(px).toInt(), (stop.top.value + 4 + y).times(px).toInt())
    }

    /** How wide the face of [stop] is drawn across its middle, in dp: from its ring's left edge to its right. */
    private fun faceWidth(shot: Bitmap, stop: DpRect): Float {
        val px = compose.activity.resources.displayMetrics.density
        val left = (stop.left.value * px).toInt()
        val plain = shot.getPixel(left + 1, (stop.top.value * px).toInt() + 1)
        val middle = ((stop.top.value + 4 + 28) * px).toInt()
        val drawn = (left until (stop.right.value * px).toInt()).filter { shot.getPixel(it, middle) != plain }
        return (drawn.last() - drawn.first() + 1) / px
    }

    /** A picture all of one [color], as a now's cover or a friend's photo brings it. */
    private fun picture(color: Int, width: Int = 64): NowCover {
        val bitmap = Bitmap.createBitmap(width, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return NowCover(ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray())
    }

    @Test
    fun talkBackSaysEachFaceOnTheFriendsRowAsPlayingASongByItsArtistPausedOrWhenTheyLastPlayed() {
        threeFaces()
        for (words in listOf("Wren, playing Paper Lantern by Kit Calloway", "Juniper, paused", "Rook, played 1 hour ago")) compose.onNodeWithContentDescription(words).assertExists()
    }

    @Test
    fun aFriendPlayingShowsTheirSongsCoverInTheRingAndAPausedOrQuietOneTheirLetterOnGrey() {
        // A wide cover: cropped, it still fills the round face.
        threeFaces(picture(android.graphics.Color.RED, width = 128))
        val shot = compose.onRoot().captureToImage().asAndroidBitmap()
        fun red(pixel: Int) = android.graphics.Color.red(pixel) > 200 && android.graphics.Color.green(pixel) < 60
        for ((x, y) in listOf(28f to 28f, 28f to 8f)) assertTrue("Wren's cover at $x, $y: ${Integer.toHexString(at(shot, "Wren", x, y))}", red(at(shot, "Wren", x, y)))
        // Cut round: nothing of it in the corner of its square, outside the ring.
        assertTrue("Wren's cover cut round: ${Integer.toHexString(at(shot, "Wren", 6.5f, 6.5f))}", !red(at(shot, "Wren", 6.5f, 6.5f)))
        assertTrue("no cover while paused, ${Integer.toHexString(at(shot, "Juniper", 28f, 28f))}", !red(at(shot, "Juniper", 28f, 28f)))
        // Low on the face, clear of its letter, badge and lighter middle: the face's own ground, a grey for those not playing.
        for (name in listOf("Juniper", "Rook")) {
            val ground = at(shot, name, 22f, 47f)
            val (r, g, b) = listOf(16, 8, 0).map { ground shr it and 0xFF }
            assertTrue("$name: ${Integer.toHexString(ground)}", abs(r - g) <= 2 && abs(g - b) <= 2)
        }
        // The quiet ring round a face not playing.
        val stop = compose.onNodeWithContentDescription("Rook,", substring = true).getBoundsInRoot()
        val px = compose.activity.resources.displayMetrics.density
        assertTrue("Rook's ring", at(shot, "Rook", 1f, 28f) != shot.getPixel((stop.left.value * px).toInt() + 1, (stop.top.value * px).toInt() + 1))
    }

    @Test
    fun aPausedFaceHasAStillPauseMarkWhereAPlayingOneHasItsBarsOnADarkerSpotOfItsGround() {
        threeFaces()
        val shot = compose.onRoot().captureToImage().asAndroidBitmap()
        // The badge is 24 dp at the face's bottom end, 3 dp past it (35 to 59 dp of the face), its ground clear of the mark
        // 4 dp under its top. The marks a line across it crosses: the pause mark's two bars stand 8 to 16 dp down it, and
        // all four of the bars, however they move, rise from 17 dp.
        fun marks(name: String, y: Float): Int {
            val spot = at(shot, name, 47f, 39f)
            val across = (39 * 4..55 * 4).map { at(shot, name, it / 4f, 35 + y) }.map { android.graphics.Color.green(it) > (android.graphics.Color.green(spot) + 0xF1) / 2 }
            return across.zipWithNext().count { (a, b) -> !a && b } + if (across.first()) 1 else 0
        }
        assertEquals(4, marks("Wren", 16.5f))
        assertEquals(2, marks("Juniper", 12f))
        assertEquals(0, marks("Juniper", 16.5f))
        // On the face's own grey, a step darker.
        val ground = at(shot, "Juniper", 22f, 47f)
        val spot = at(shot, "Juniper", 47f, 39f)
        for (shift in listOf(16, 8, 0)) assertTrue("${Integer.toHexString(spot)} on ${Integer.toHexString(ground)}", (spot shr shift and 0xFF) < (ground shr shift and 0xFF) - 10)
    }

    @Test
    fun aQuietFaceGreysEveryFriendColourToItsOwnLightnessSoItsLetterStillReadsAt45To1() {
        compose.setContent { Shell { Row { FriendColors.forEachIndexed { at, color -> FriendFace("W", color, 56.dp, Modifier.testTag("face$at"), ring = FaceRing.AWAY) } } } }
        val shot = compose.onRoot().captureToImage().asAndroidBitmap()
        val px = compose.activity.resources.displayMetrics.density
        FriendColors.indices.forEach { at ->
            val face = compose.onNodeWithTag("face$at").getBoundsInRoot()
            val ground = shot.getPixel(((face.left.value + 22) * px).toInt(), ((face.top.value + 47) * px).toInt())
            val (r, g, b) = listOf(16, 8, 0).map { ground shr it and 0xFF }
            assertTrue("${FriendColors[at]}: ${Integer.toHexString(ground)}", abs(r - g) <= 2 && abs(g - b) <= 2)
            assertTrue("${FriendColors[at]}: ${Integer.toHexString(ground)}", contrast(BrandLilac, Color(ground)) >= 4.5f)
        }
    }

    @Test
    fun aFriendWhoSentACardNotOpenedHasTheMailBadgeOnTheirFaceAndAFaceShowsThePhotoOfWhoseItIs() {
        val log = Huddle::class.java.getDeclaredField("history").apply { isAccessible = true }.get(HuddleGraph.huddle(compose.activity)) as HuddleLog
        runBlocking { assertTrue(log.keep(listOf(Received("r-rook", rook.id, System.currentTimeMillis() - 60_000, Card(CardKind.SONG, listOf(bell)))), playsFrom = 0)) }
        val green = 0xFF22AA44.toInt()
        try {
            threeFaces(photos = mapOf(rook.id to picture(green)))
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription(compose.activity.getString(R.string.huddle_sent_you), substring = true).fetchSemanticsNodes().isNotEmpty() }
            val shot = compose.onRoot().captureToImage().asAndroidBitmap()
            val highlight = LightBrandColors.highlight.toArgb()
            fun near(expected: Int, actual: Int) = listOf(16, 8, 0).all { abs((expected shr it and 0xFF) - (actual shr it and 0xFF)) <= 12 }
            // The badge at the face's top end, 6 dp past it and 4 dp over it: its ground beside the paper plane, and the plane.
            assertTrue("Rook's badge: ${Integer.toHexString(at(shot, "Rook", 42f, 8f))}", near(highlight, at(shot, "Rook", 42f, 8f)))
            assertTrue("no badge on Juniper", !near(highlight, at(shot, "Juniper", 42f, 8f)))
            val plane = (44..56).flatMap { x -> (2..14).map { y -> at(shot, "Rook", x.toFloat(), y.toFloat()) } }.count { !near(highlight, it) }
            assertTrue("the plane on the badge: $plane", plane >= 20)
            assertTrue("Rook's photo: ${Integer.toHexString(at(shot, "Rook", 28f, 28f))}", near(green, at(shot, "Rook", 28f, 28f)))
        } finally {
            runBlocking { assertTrue(log.forget(rook.id)) }
        }
    }

    @Test
    fun theLockAndInviteAreFullSizeFacesInTheRowsRoomThatSayWhatTheyAreAndOpenTheirSheets() {
        var privately = 0
        var invited = 0
        val state = HuddleState(name = "Me", friends = listOf(rook), privateUntil = HuddleState.FOREVER)
        compose.setContent { Shell { FriendsRow(state, System.currentTimeMillis(), Modifier.fillMaxWidth().testTag("row"), onFriend = {}, onInvite = { invited++ }, onPrivately = { privately++ }) } }
        compose.waitForIdle()
        val activity = compose.activity
        val lock = compose.onNodeWithContentDescription(activity.getString(R.string.huddle_private_desc, activity.getString(R.string.huddle_row_private_on)))
        val invite = compose.onNodeWithContentDescription(activity.getString(R.string.huddle_invite))
        val shot = compose.onRoot().captureToImage().asAndroidBitmap()
        val px = activity.resources.displayMetrics.density
        // Room round the row: 10 dp before the first stop and over it, 6 dp under it.
        val row = compose.onNodeWithTag("row").getBoundsInRoot()
        val first = lock.getBoundsInRoot()
        assertEquals(10f, (first.left - row.left).value, 0.5f)
        assertEquals(10f, (first.top - row.top).value, 0.5f)
        assertEquals(6f, (row.bottom - first.bottom).value, 0.5f)
        for (stop in listOf(lock, invite, compose.onNodeWithContentDescription("Rook"))) assertEquals(74f, stop.getBoundsInRoot().let { it.right - it.left }.value, 0.5f)
        // The lock on a 56 dp face; Invite's dashed ring sits 1 dp inside its 56 dp.
        assertEquals(56f, faceWidth(shot, first), 1.5f)
        assertEquals(54f, faceWidth(shot, invite.getBoundsInRoot()), 1.5f)
        // Its face 9 dp in from the stop's sides: its ground over the 24 dp lock, then the lock.
        val ground = shot.getPixel(((first.left.value + 9 + 28) * px).toInt(), ((first.top.value + 4 + 6) * px).toInt())
        val lockInk = (17..39).flatMap { x -> (17..39).map { y -> shot.getPixel(((first.left.value + 9 + x) * px).toInt(), ((first.top.value + 4 + y) * px).toInt()) } }.count { it != ground }
        assertTrue("the lock: $lockInk", lockInk >= 30)
        lock.performClick()
        invite.performClick()
        assertEquals(1 to 1, privately to invited)
    }

    @Test
    fun aCardNotOpenedYetIsMarkedNewInWordsNotByColourAlone() {
        compose.setContent { Shell { NewMark() } }
        compose.onNodeWithText("NEW").assertExists()
    }

    @Test
    fun aLineUnderTheFriendsRowSetsItOffFromLibrarysList() {
        val head = LibraryHead(LibraryTab.SONGS, null, true, mutableStateOf(HuddleState(name = "Me", friends = listOf(rook))), mutableStateOf(emptyList()))
        compose.setContent { Shell { LazyColumn(Modifier.fillMaxWidth()) { huddleFriends(LibraryTab.SONGS, head) } } }
        compose.waitForIdle()
        val invite = compose.onNodeWithContentDescription(compose.activity.getString(R.string.huddle_invite)).getBoundsInRoot()
        val shot = compose.onRoot().captureToImage().asAndroidBitmap()
        val px = compose.activity.resources.displayMetrics.density
        // From 20 dp in on either side, one colour across, apart from the page's own beside it.
        val line = ((invite.bottom.value * px).toInt() until minOf(((invite.bottom.value + 30) * px).toInt(), shot.height)).filter { y ->
            val across = listOf(30f, 400f, 770f).map { shot.getPixel((it * px).toInt(), y) }.toSet()
            across.size == 1 && across.single() != shot.getPixel((5 * px).toInt(), y)
        }
        assertTrue("the line under the row", line.isNotEmpty())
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
        assertEquals(56f, faceWidth(shot, stop), 1.5f)
        // Under the face, two lines of words: the name, then when they played.
        val under = ((stop.top.value + 4 + 56 + 2) * px).toInt() until (stop.bottom.value * px).toInt()
        val inked = under.filter { y -> (left until right).any { shot.getPixel(it, y) != plain } }
        assertEquals(2, inked.zipWithNext().count { (a, b) -> b > a + 1 } + 1)
        // 6 dp at least between the face and its name.
        assertTrue("the name's top at ${inked.first() / px} dp", inked.first() >= ((stop.top.value + 4 + 56 + 6) * px).toInt())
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
