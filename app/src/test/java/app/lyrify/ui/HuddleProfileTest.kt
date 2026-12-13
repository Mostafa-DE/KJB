package app.lyrify.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.huddle.HuddleFiles
import app.lyrify.huddle.HuddlePhotos
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.NowCover
import app.lyrify.huddle.picture
import app.lyrify.settings.DockTab
import app.lyrify.widget.CropRect
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/**
 * Photos on faces (4.3, av1): a face draws the photo of whose it is, its letter without one; the crop's circle cuts the
 * square under it; your photo and name sheet saves what changed; the Huddle page's header opens it. Made-up names and
 * pictures.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class HuddleProfileTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** A photo all of one [color], as a profile brings it. */
    private fun photo(color: Int): NowCover {
        val bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return NowCover(ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray())
    }

    /** The colour at the middle of the node tagged [tag]. */
    private fun middle(tag: String): Int = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap().let { it.getPixel(it.width / 2, it.height / 2) }

    private fun near(expected: Int, actual: Int): Boolean =
        listOf(16, 8, 0).all { shift -> kotlin.math.abs((expected shr shift and 0xFF) - (actual shr shift and 0xFF)) <= 12 }

    @Test
    fun aFaceDrawsThePhotoOfWhoseItIsAndItsLetterWithoutOneTheSongsCoverStillFirst() {
        val green = 0xFF22AA44.toInt()
        val blue = 0xFF2244CC.toInt()
        val photos = mapOf("f-kit" to photo(green), HuddlePhotos.OWN to photo(blue))
        compose.setContent {
            LyrifyTheme {
                CompositionLocalProvider(LocalPhotos provides photos) {
                    Row {
                        FriendFace("Kit", Color(0xFF884422), 56.dp, Modifier.testTag("kit"), id = "f-kit")
                        FriendFace("Rook", Color(0xFF884422), 56.dp, Modifier.testTag("rook"), id = "f-rook")
                        FriendFace("Wren", Color(0xFF884422), 56.dp, Modifier.testTag("nobody"))
                        FriendFace("Me", OwnFaceColor, 56.dp, Modifier.testTag("me"), id = HuddlePhotos.OWN)
                        FriendFace("Kit", Color(0xFF884422), 56.dp, Modifier.testTag("cover"), id = "f-kit", cover = photo(0xFFDD2222.toInt()).picture)
                    }
                }
            }
        }
        assertTrue(Integer.toHexString(middle("kit")), near(green, middle("kit")))
        assertTrue(Integer.toHexString(middle("me")), near(blue, middle("me")))
        assertTrue(near(0xFFDD2222.toInt(), middle("cover")))
        // No photo (a friend on KJB 4.2, or none set): the letter on their colour, as before.
        for (tag in listOf("rook", "nobody")) assertTrue(tag, !near(green, middle(tag)) && !near(blue, middle(tag)))
    }

    @Test
    fun aCampReactionFromSomeoneNotYourFriendShowsTheirLetterAsTheFloatDrawsIt() {
        // Keyed by who they are (campReactor's face for a member who is no friend): no photo of theirs, so their letter.
        val green = 0xFF22AA44.toInt()
        compose.setContent {
            LyrifyTheme {
                CompositionLocalProvider(LocalPhotos provides mapOf("f-kit" to photo(green))) {
                    Row {
                        FriendFace("Auk", friendColor("s-auk"), 22.dp, Modifier.testTag("float"), gap = Color.Transparent, id = "s-auk")
                        FriendFace("Auk", friendColor("s-auk"), 22.dp, Modifier.testTag("letter"), gap = Color.Transparent)
                        FriendFace("Kit", friendColor("f-kit"), 22.dp, Modifier.testTag("friend"), gap = Color.Transparent, id = "f-kit")
                    }
                }
            }
        }
        assertTrue(near(middle("letter"), middle("float")))
        assertTrue(!near(green, middle("float")))
        assertTrue("a friend's photo still draws", near(green, middle("friend")))
    }

    @Test
    fun theCirclesSquareIsThePicturesShorterSideAtFirstZoomedAndMovedWithinThePicture() {
        // Wide: the middle square, the full height.
        assertEquals(CropRect(100, 0, 200, 200), photoCrop(400, 200, 300f, 1f, Offset.Zero))
        // Tall, zoomed twice: half the width, from the middle.
        assertEquals(CropRect(50, 150, 100, 100), photoCrop(200, 400, 300f, 2f, Offset.Zero))
        // Moved right as far as it goes, the picture's left edge comes under the circle; past it, held there.
        val far = photoPan(400, 200, 300f, 1f, Offset(10_000f, 50f))
        assertEquals(Offset(150f, 0f), far)
        assertEquals(CropRect(0, 0, 200, 200), photoCrop(400, 200, 300f, 1f, far))
        assertEquals(CropRect(200, 0, 200, 200), photoCrop(400, 200, 300f, 1f, photoPan(400, 200, 300f, 1f, Offset(-10_000f, 0f))))
        // Zoomed in, it moves both ways, never past an edge.
        val zoomed = photoPan(400, 400, 300f, 2f, Offset(-10_000f, 10_000f))
        assertEquals(Offset(-150f, 150f), zoomed)
        assertEquals(CropRect(200, 0, 200, 200), photoCrop(400, 400, 300f, 2f, zoomed))
    }

    @Test
    fun theSheetSavesANewNameAndARemovedPhotoAndNothingBeforeSomethingChanged() {
        val mine = photo(0xFF2244CC.toInt())
        var saved: Pair<String, NowCover?>? = null
        compose.setContent { Shell { ProfileSheet("Kestrel", mine, onDismiss = {}) { name, photo -> saved = name to photo } } }
        val activity = compose.activity
        compose.onNodeWithText(activity.getString(R.string.huddle_profile_title)).assertExists()
        compose.onNodeWithText(activity.getString(R.string.huddle_photo_change)).assertExists()
        val save = compose.onNodeWithText(activity.getString(R.string.huddle_save))
        save.assertIsNotEnabled()
        compose.onNodeWithText("Kestrel").performTextReplacement("Kestrel Vale")
        save.assertIsEnabled().performClick()
        assertEquals("Kestrel Vale", saved?.first)
        assertSame("the photo as it was", mine, saved?.second)

        saved = null
        compose.onNodeWithText("Kestrel Vale").performTextReplacement("Kestrel")
        save.assertIsNotEnabled()
        compose.onNodeWithText(activity.getString(R.string.huddle_photo_remove)).performClick()
        save.assertIsEnabled().performClick()
        assertEquals("Kestrel", saved?.first)
        assertNull(saved?.second)
        // A name the name rules leave nothing of is never saved.
        compose.onNodeWithText("Kestrel").performTextReplacement("   ")
        save.assertIsNotEnabled()
    }

    @Test
    fun aPhotoReadAfterTheSheetOpenedIsShownAndKeptNeverTakenForARemovedOne() {
        // The photos are read off the main thread: the sheet may open before yours is there.
        var photo by mutableStateOf<NowCover?>(null)
        var saved: Pair<String, NowCover?>? = null
        compose.setContent { Shell { ProfileSheet("Kestrel", photo, onDismiss = {}) { name, chosen -> saved = name to chosen } } }
        val activity = compose.activity
        val save = compose.onNodeWithText(activity.getString(R.string.huddle_save))
        val mine = photo(0xFF2244CC.toInt())
        photo = mine
        compose.waitForIdle()
        compose.onNodeWithText(activity.getString(R.string.huddle_photo_remove)).assertExists()
        save.assertIsNotEnabled()
        compose.onNodeWithText("Kestrel").performTextReplacement("Kestrel Vale")
        save.performClick()
        assertSame(mine, saved?.second)
    }

    @Test
    fun theHuddlePageOpenedAtYourPhotoOpensTheSheetOnce() {
        val activity = compose.activity
        lateinit var nav: Navigator
        try {
            runBlocking { HuddleFiles.of(activity).change { HuddleState(name = "Kestrel") } }
            compose.setContent {
                Shell {
                    nav = LocalNavigator.current
                    HuddlePage(onBack = {})
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText("Kestrel")).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0, compose.onAllNodes(hasText(activity.getString(R.string.huddle_profile_title))).fetchSemanticsNodes().size)
            compose.runOnIdle { nav.open(Page.Huddle(profile = true)) }
            compose.waitForIdle()
            assertNotNull(compose.onNodeWithText(activity.getString(R.string.huddle_profile_title)).fetchSemanticsNode())
        } finally {
            runBlocking { HuddleFiles.of(activity).change { HuddleState() } }
        }
    }

    @Test
    fun withoutAPhotoTheSheetOffersToAddOneAndNothingToRemove() {
        compose.setContent { Shell { ProfileSheet("Kestrel", null, onDismiss = {}) { _, _ -> } } }
        val activity = compose.activity
        compose.onNodeWithText(activity.getString(R.string.huddle_photo_add)).assertExists()
        compose.onNodeWithText(activity.getString(R.string.huddle_photo_remove)).assertDoesNotExist()
    }

    @Test
    fun theHuddlePagesHeaderShowsYourNameAndOpensYourPhotoAndName() {
        val activity = compose.activity
        try {
            runBlocking { HuddleFiles.of(activity).change { HuddleState(name = "Kestrel") } }
            compose.setContent { Shell { HuddlePage(onBack = {}) } }
            compose.waitUntil(10_000) { compose.onAllNodes(hasText("Kestrel")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Kestrel").performClick()
            compose.waitForIdle()
            assertNotNull(compose.onNodeWithText(activity.getString(R.string.huddle_profile_title)).fetchSemanticsNode())
        } finally {
            runBlocking { HuddleFiles.of(activity).change { HuddleState() } }
        }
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
