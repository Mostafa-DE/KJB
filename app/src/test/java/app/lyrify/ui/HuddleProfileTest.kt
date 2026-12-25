package app.lyrify.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import app.lyrify.R
import app.lyrify.data.LedgerState
import app.lyrify.huddle.HuddleFiles
import app.lyrify.huddle.HuddlePhotos
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.NowCover
import app.lyrify.settings.DockTab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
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
import java.io.File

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
    fun aFacesLetterIsTheNamesWholeFirstCharacterNeverHalfOfOne() {
        compose.setContent {
            LyrifyTheme {
                Row {
                    FriendFace("\uD83C\uDFB8 Kit", Color(0xFF884422), 56.dp, Modifier.testTag("whole"))
                    FriendFace("\uD83C", Color(0xFF884422), 56.dp, Modifier.testTag("half"))
                }
            }
        }
        val (whole, half) = listOf("whole", "half").map { tag -> compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap().let { bitmap -> IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) } } }
        assertTrue(!whole.contentEquals(half))
    }

    @Test
    fun theSheetSavesANewNameAndARemovedPhotoAndNothingBeforeSomethingChanged() {
        val mine = photo(0xFF2244CC.toInt())
        var saved: Pair<String, NowCover?>? = null
        compose.setContent { Shell { ProfileSheet("Kestrel", mine, onDismiss = {}) { name, photo -> saved = name to photo } } }
        val activity = compose.activity
        compose.onNodeWithText(activity.getString(R.string.huddle_profile_title)).assertExists()
        compose.onNodeWithText("Change photo").assertExists()
        val save = compose.onNodeWithText(activity.getString(R.string.huddle_save))
        save.assertIsNotEnabled()
        compose.onNodeWithText("Kestrel").performTextReplacement("Kestrel Vale")
        save.assertIsEnabled().performClick()
        assertEquals("Kestrel Vale", saved?.first)
        assertSame("the photo as it was", mine, saved?.second)

        saved = null
        compose.onNodeWithText("Kestrel Vale").performTextReplacement("Kestrel")
        save.assertIsNotEnabled()
        compose.onNodeWithText("Remove photo").performClick()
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
        compose.onNodeWithText("Remove photo").assertExists()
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
        compose.onNodeWithText("Add a photo").assertExists()
        compose.onNodeWithText("Remove photo").assertDoesNotExist()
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

    @Test
    fun onAPhoneWithoutThePhotoPickerTheSheetDrawsNoPhotoRowsOnlyTheNameAlsoWithAPhoto() {
        var photo by mutableStateOf<NowCover?>(null)
        compose.setContent {
            Shell {
                val app = LocalUiGraph.current
                val graph = remember(app) { object : UiGraph by app { override val features = app.features.copy(photos = false) } }
                CompositionLocalProvider(LocalUiGraph provides graph) { ProfileSheet("Kestrel", photo, onDismiss = {}) { _, _ -> } }
            }
        }
        for (shown in listOf(null, photo(0xFF2244CC.toInt()))) {
            photo = shown
            compose.waitForIdle()
            compose.onNodeWithText("Kestrel").assertExists()
            for (row in listOf("Add a photo", "Change photo", "Remove photo", "Friends see your photo on KJB 4.3 or newer")) {
                compose.onNodeWithText(row).assertDoesNotExist()
            }
        }
    }

    /** The phone's photo picker answering [answer] (none when the owner backs out): the sheet's own launcher asks it. */
    private fun picker(answer: Uri?, asked: MutableList<Any?> = mutableListOf()) = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                asked += (input as? PickVisualMediaRequest)?.mediaType
                dispatchResult(requestCode, answer)
            }
        }
    }

    @Test
    fun aPickThatIsNotAPictureSaysSoAndOpensNoCrop() {
        val file = File(compose.activity.cacheDir, "picked.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }
        val toasts = ToastState()
        compose.setContent {
            Shell(toasts) { CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker(Uri.fromFile(file))) { ProfileSheet("Kestrel", null, onDismiss = {}) { _, _ -> } } }
        }
        compose.onNodeWithText("Add a photo").performClick()
        // A timeout here is the failure: the line after it says what was missing.
        runCatching { compose.waitUntil(10_000) { toasts.current != null } }
        assertEquals(Toast("Couldn't use that photo"), toasts.current?.toast)
        compose.onNodeWithText("Use this photo").assertDoesNotExist()
    }

    @Test
    fun whileAPickedPhotoIsReadTheSheetSaysSoWithSaveOffThenShowsTheCropOrWhatWentWrong() {
        // U2h-c council r1: the iPhone's picker closes before an iCloud photo is there. Android's never says it reads.
        val toasts = ToastState()
        lateinit var reading: () -> Unit
        lateinit var picked: suspend (ImageBitmap?) -> Unit
        lateinit var scope: CoroutineScope
        val mine = photo(0xFF2244CC.toInt())
        compose.setContent {
            scope = rememberCoroutineScope()
            Shell(toasts) {
                ProfileSheet("Kestrel", mine, onDismiss = {}, photoPicker = { _, onReading, onPicked ->
                    reading = onReading
                    picked = onPicked
                    { }
                }) { _, _ -> }
            }
        }
        val getting = "Getting your photo…"
        val use = "Use this photo"
        val busy = hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)
        val save = compose.onNodeWithText(compose.activity.getString(R.string.huddle_save))
        fun answer(picture: ImageBitmap?) {
            compose.runOnUiThread { scope.launch { picked(picture) } }
            compose.waitForIdle()
        }
        compose.onNodeWithText("Kestrel").performTextReplacement("Kestrel Vale")
        save.assertIsEnabled()
        compose.onNodeWithText(getting).assertDoesNotExist()

        compose.runOnUiThread { reading() }
        compose.onNodeWithText(getting).assertExists()
        compose.onNode(busy).assertExists()
        save.assertIsNotEnabled()
        compose.onNodeWithText("Remove photo").assertIsNotEnabled()
        // One that takes too long can be picked over.
        compose.onNodeWithText("Change photo").assertIsEnabled()

        answer(null)
        runCatching { compose.waitUntil(5_000) { toasts.current != null } }
        assertEquals(Toast("Couldn't use that photo"), toasts.current?.toast)
        compose.onNodeWithText(getting).assertDoesNotExist()
        compose.onNode(busy).assertDoesNotExist()
        save.assertIsEnabled()

        val photo = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).asImageBitmap()
        compose.runOnUiThread { reading() }
        answer(photo)
        compose.onNodeWithText(use).assertExists()
        save.assertIsNotEnabled()

        // A newer pick takes the place of the crop still open.
        compose.runOnUiThread { reading() }
        compose.onNodeWithText(use).assertDoesNotExist()
        compose.onNodeWithText(getting).assertExists()
        answer(photo)
        compose.onNodeWithText(use).assertExists()
    }

    @Test
    fun cancelWhileAPickedPhotoIsReadLetsItGoAndKeepsTheTypedName() {
        // U2h-c council r2: a slow photo from the cloud left closing the sheet as the only way out, and the name with it.
        val toasts = ToastState()
        lateinit var reading: () -> Unit
        lateinit var picked: suspend (ImageBitmap?) -> Unit
        lateinit var scope: CoroutineScope
        var letGo = 0
        var saved: Pair<String, NowCover?>? = null
        val mine = photo(0xFF2244CC.toInt())
        compose.setContent {
            Shell(toasts) {
                ProfileSheet("Kestrel", mine, onDismiss = {}, photoPicker = { _, onReading, onPicked ->
                    // As the phones' own: its answers and its load end with it.
                    scope = rememberCoroutineScope()
                    DisposableEffect(Unit) { onDispose { letGo++ } }
                    reading = onReading
                    picked = onPicked
                    { }
                }) { name, photo -> saved = name to photo }
            }
        }
        compose.onNodeWithText("Kestrel").performTextReplacement("Kestrel Vale")
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        val (firstScope, first) = scope to picked
        compose.runOnUiThread { reading() }
        assertEquals(0, letGo)
        compose.onNodeWithText("Cancel").performClick()
        compose.waitForIdle()
        assertEquals("the photo being read is let go", 1, letGo)
        compose.onNodeWithText("Getting your photo…").assertDoesNotExist()
        val picture = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).asImageBitmap()
        compose.runOnUiThread { firstScope.launch { first(picture) } }
        compose.waitForIdle()
        compose.onNodeWithText("Use this photo").assertDoesNotExist()
        assertNull(toasts.current?.toast)

        // The next pick is read as the first was.
        compose.runOnUiThread { reading() }
        compose.onNodeWithText("Getting your photo…").assertExists()
        compose.runOnUiThread { scope.launch { picked(picture) } }
        compose.waitForIdle()
        compose.onNodeWithText("Use this photo").assertExists()
        // The crop's own Cancel.
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.huddle_save)).assertIsEnabled().performClick()
        assertEquals("Kestrel Vale", saved?.first)
        assertSame("the photo as it was", mine, saved?.second)
    }

    @Test
    fun aPhotoThatComesAfterTheTapOnCancelButBeforeTheNextFrameOpensNoCrop() {
        assertNull(inTheFrameOfCancel { picked, _ -> picked(Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).asImageBitmap()) })
        compose.onNodeWithText("Use this photo").assertDoesNotExist()
        compose.onNodeWithText("Add a photo").assertExists()
    }

    @Test
    fun aFailureThatComesAfterTheTapOnCancelButBeforeTheNextFrameSaysNothing() {
        assertNull(inTheFrameOfCancel { picked, _ -> picked(null) })
    }

    @Test
    fun aPhotoPickedInAPickerStillOpenAtCancelBringsNoBarBack() {
        // Council r3 (Opus 4): the bar came back, and stayed, for a photo that could reach nobody.
        assertNull(inTheFrameOfCancel { _, reading -> reading() })
        compose.onNodeWithText("Getting your photo…").assertDoesNotExist()
        compose.onNodeWithText("Add a photo").assertExists()
    }

    /**
     * Cancel tapped in the sheet while it reads a photo, then [late] in that same frame, the old picker not gone yet: it
     * gets what that picker answers with and what it says as it starts to read. The toast on screen right after, or once the next frames are drawn.
     */
    private fun inTheFrameOfCancel(late: (picked: (ImageBitmap?) -> Unit, reading: () -> Unit) -> Unit): Toast? {
        val toasts = ToastState()
        lateinit var reading: () -> Unit
        lateinit var picked: suspend (ImageBitmap?) -> Unit
        lateinit var scope: CoroutineScope
        compose.setContent {
            Shell(toasts) {
                ProfileSheet("Kestrel", null, onDismiss = {}, photoPicker = { _, onReading, onPicked ->
                    scope = rememberCoroutineScope()
                    reading = onReading
                    picked = onPicked
                    { }
                }) { _, _ -> }
            }
        }
        fun answer(picture: ImageBitmap?) = scope.launch(start = CoroutineStart.UNDISPATCHED) { picked(picture) }
        compose.waitForIdle()
        // A failure nobody cancelled is said, so silence after Cancel means something.
        compose.runOnUiThread { answer(null) }
        compose.waitUntil(5_000) { toasts.current?.toast == Toast("Couldn't use that photo") }
        compose.runOnUiThread { toasts.current?.dismiss() }
        compose.waitUntil(5_000) { toasts.current == null }
        compose.runOnUiThread { reading() }
        val cancel = checkNotNull(compose.onNodeWithText("Cancel").fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        var said: Toast? = null
        compose.runOnUiThread {
            cancel()
            late({ answer(it) }, reading)
            said = toasts.current?.toast
        }
        compose.waitForIdle()
        return said ?: toasts.current?.toast
    }

    @Test
    fun backingOutOfThePickerChangesNothingAndSaysNothing() {
        val toasts = ToastState()
        val asked = mutableListOf<Any?>()
        compose.setContent {
            Shell(toasts) { CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker(null, asked)) { ProfileSheet("Kestrel", null, onDismiss = {}) { _, _ -> } } }
        }
        compose.onNodeWithText("Add a photo").performClick()
        // Bounded: a toast, if one comes, comes well within this.
        runCatching { compose.waitUntil(2_000) { toasts.current != null } }
        assertNull(toasts.current?.toast)
        assertEquals(listOf(ActivityResultContracts.PickVisualMedia.ImageOnly), asked)
        compose.onNodeWithText("Add a photo").assertExists()
        compose.onNodeWithText("Use this photo").assertDoesNotExist()
    }

    @Test
    fun aPhotoNoQualityFitsSaysSoAndKeepsTheCropOpen() {
        // Pure noise: no JPEG of it fits the photo's cap at any size or quality.
        val random = kotlin.random.Random(1)
        val noise = Bitmap.createBitmap(IntArray(300 * 300) { 0xFF000000.toInt() or random.nextInt(0x1000000) }, 300, 300, Bitmap.Config.ARGB_8888)
        val file = File(compose.activity.cacheDir, "picked.jpg").apply { outputStream().use { noise.compress(Bitmap.CompressFormat.JPEG, 95, it) } }
        val toasts = ToastState()
        var saved: Pair<String, NowCover?>? = null
        compose.setContent {
            Shell(toasts) { CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker(Uri.fromFile(file))) { ProfileSheet("Kestrel", null, onDismiss = {}) { name, photo -> saved = name to photo } } }
        }
        compose.onNodeWithText("Add a photo").performClick()
        val use = "Use this photo"
        // A timeout here is the failure: the line after it says what was missing.
        runCatching { compose.waitUntil(10_000) { compose.onAllNodes(hasText(use)).fetchSemanticsNodes().isNotEmpty() } }
        compose.onNodeWithText(use).performClick()
        runCatching { compose.waitUntil(10_000) { toasts.current != null } }
        assertEquals(Toast("Couldn't use that photo"), toasts.current?.toast)
        // The message has had its time: the crop is still open, so the owner can move it or cancel.
        toasts.current?.dismiss()
        compose.waitForIdle()
        compose.onNodeWithText(use).assertExists()
        compose.onNodeWithText(compose.activity.getString(R.string.huddle_save)).assertIsNotEnabled()
        assertNull(saved)
    }

    @Test
    fun aPickedPhotoIsReadCutToTheCirclesMiddleAndSavedAt128Px() {
        // 400 by 200: green at both ends, red then blue in the middle, so the circle's square is half red, half blue.
        val red = 0xFFDD2222.toInt()
        val blue = 0xFF2244CC.toInt()
        val wide = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).apply {
            eraseColor(0xFF22AA44.toInt())
            android.graphics.Canvas(this).apply {
                drawRect(100f, 0f, 200f, 200f, android.graphics.Paint().apply { color = red })
                drawRect(200f, 0f, 300f, 200f, android.graphics.Paint().apply { color = blue })
            }
        }
        val file = File(compose.activity.cacheDir, "picked.jpg").apply { outputStream().use { wide.compress(Bitmap.CompressFormat.JPEG, 95, it) } }
        val asked = mutableListOf<Any?>()
        var saved: Pair<String, NowCover?>? = null
        compose.setContent {
            Shell {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker(Uri.fromFile(file), asked)) { ProfileSheet("Kestrel", null, onDismiss = {}) { name, photo -> saved = name to photo } }
            }
        }
        val activity = compose.activity
        compose.onNodeWithText("Add a photo").performClick()
        val use = "Use this photo"
        // A timeout here is the failure: the line after it says what was missing.
        runCatching { compose.waitUntil(10_000) { compose.onAllNodes(hasText(use)).fetchSemanticsNodes().isNotEmpty() } }
        compose.onNodeWithText(use).performClick()
        val save = compose.onNodeWithText(activity.getString(R.string.huddle_save))
        runCatching { compose.waitUntil(10_000) { runCatching { save.assertIsEnabled() }.isSuccess } }
        save.performClick()
        assertEquals(listOf(ActivityResultContracts.PickVisualMedia.ImageOnly), asked)
        val jpeg = saved?.second?.jpeg ?: ByteArray(0)
        val made = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertEquals(128 to 128, made?.let { it.width to it.height })
        assertTrue(Integer.toHexString(made.getPixel(16, 64)), near(red, made.getPixel(16, 64)))
        assertTrue(Integer.toHexString(made.getPixel(112, 64)), near(blue, made.getPixel(112, 64)))
    }

    @Composable
    private fun Shell(toasts: ToastState = remember { ToastState() }, content: @Composable () -> Unit) {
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
        CompositionLocalProvider(LocalNavigator provides nav, LocalLyrics provides lyrics, LocalLedger provides rememberUpdatedState(lyrics.ledger), LocalToasts provides toasts) { LyrifyTheme(content = content) }
    }
}
