@file:OptIn(ExperimentalForeignApi::class)

package app.lyrify.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import app.lyrify.huddle.Messages
import app.lyrify.huddle.NowCover
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.cValuesOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataCreateMutable
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBitmapContextCreateImage
import platform.CoreGraphics.CGColorCreate
import platform.CoreGraphics.CGColorRelease
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextFillRect
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGContextSetFillColorWithColor
import platform.CoreGraphics.CGContextSetRGBFillColor
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGBitmapByteOrder32Big
import platform.CoreGraphics.kCGColorSpaceDisplayP3
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSDictionary
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSItemProvider
import platform.Foundation.NSNumber
import platform.Foundation.NSProgress
import platform.Foundation.NSRunLoop
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSThread
import platform.Foundation.NSURL
import platform.Foundation.dataWithContentsOfURL
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.dictionaryWithObjects
import platform.Foundation.numberWithBool
import platform.Foundation.numberWithDouble
import platform.Foundation.numberWithInt
import platform.Foundation.runUntilDate
import platform.ImageIO.CGImageDestinationAddImage
import platform.ImageIO.CGImageDestinationCopyTypeIdentifiers
import platform.ImageIO.CGImageDestinationCreateWithData
import platform.ImageIO.CGImageDestinationCreateWithURL
import platform.ImageIO.CGImageDestinationFinalize
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateWithData
import platform.ImageIO.kCGImageDestinationEmbedThumbnail
import platform.ImageIO.kCGImagePropertyGPSDictionary
import platform.ImageIO.kCGImagePropertyGPSLatitude
import platform.ImageIO.kCGImagePropertyGPSLatitudeRef
import platform.ImageIO.kCGImagePropertyGPSLongitude
import platform.ImageIO.kCGImagePropertyGPSLongitudeRef
import platform.ImageIO.kCGImagePropertyOrientation
import platform.PhotosUI.PHPickerConfiguration
import platform.PhotosUI.PHPickerViewController
import platform.UIKit.UIPresentationController
import platform.UIKit.UIViewController
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_SEC
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time
import platform.posix.QOS_CLASS_UTILITY
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** A friend's cover or photo on the iPhone: decoded within Android's size, once, whatever its header claims (U2h-c). */
@OptIn(ExperimentalTestApi::class)
class PhotosIosTest {
    @BeforeTest
    @AfterTest
    fun forget() {
        covers.clear()
        pickers.clear()
        files.forEach { NSFileManager.defaultManager.removeItemAtURL(it, null) }
        files.clear()
    }

    @Test
    fun aCoverIsDecodedAtTheLargestHalvingStillCoverPxAcrossAsOnAndroid() {
        // Android's coverSample: 1000 px halves three times to 125, the last size still at least 96.
        val picture = assertNotNull(NowCover(jpegOf(1000, 1000)).picture)
        assertEquals(125 to 125, picture.width to picture.height)
        assertTrue(picture.width in Messages.COVER_PX until 2 * Messages.COVER_PX)
    }

    @Test
    fun aCoverWhoseHeaderClaimsAHugeSizeGivesNoPictureAndIsNotReadAgain() {
        // A friend's KJB could send 6 KB that claim 65535 x 65535: decoding that would hold gigabytes.
        val bomb = NowCover(claiming(jpegOf(16, 16), 65535, 65535))
        assertNull(bomb.picture)
        assertTrue(bomb in covers, "the null is kept, so each draw does not read it again")
        assertNull(covers[bomb])
        // ImageIO itself gives no size for a claim that large, so the limit is held by real covers on both sides of it.
        val sides = listOf(COVER_CLAIM_MAX, COVER_CLAIM_MAX + 1).map { side -> NowCover(greyJpeg(side)).picture?.let { it.width to it.height } }
        assertEquals(listOf(128 to 128, null), sides)
    }

    @Test
    fun aCoverIsDecodedOnceThenTheSamePictureIsDrawn() {
        val cover = NowCover(jpegOf(96, 96))
        val first = assertNotNull(cover.picture)
        assertSame(first, cover.picture)
    }

    @Test
    fun aPickedPhotoIsTurnedAsTheCameraHeldIt() {
        // EXIF orientation 6: the camera was turned a quarter, so the 300 x 200 pixels show 200 x 300.
        val picture = assertNotNull(photoAt(imageFile("public.jpeg", 300, 200, properties = mapOf(key(kCGImagePropertyOrientation) to NSNumber.numberWithInt(6))), 100))
        assertEquals(100 to 150, picture.width to picture.height)
    }

    @Test
    fun aPickedPhotoComesFromItsImageNotTheSmallPreviewItsFileCarries() {
        val file = imageFile("public.jpeg", 3000, 2000, properties = mapOf(key(kCGImageDestinationEmbedThumbnail) to NSNumber.numberWithBool(true)))
        val picture = assertNotNull(photoAt(file, 1024))
        assertEquals(1536 to 1024, picture.width to picture.height)
    }

    @Test
    fun aPickedPhotosShorterSideComesToPxNeverUpAndAPanoramasLongerSideStopsAt4096() {
        assertEquals(300 to 200, assertNotNull(photoAt(imageFile("public.jpeg", 300, 200), 1024)).let { it.width to it.height })
        assertEquals(4096 to 512, assertNotNull(photoAt(imageFile("public.jpeg", 8192, 1024), 1024)).let { it.width to it.height })
    }

    @Test
    fun aDisplayP3PhotoIsDrawnInItsSrgbColours() {
        // sRGB's pure red is about (0.9175, 0.2003, 0.1386) in Display P3, as iPhone photos are; its bytes read as sRGB would be (234, 51, 35).
        val file = imageFile("public.png", 4, 4, red = 0.9175, green = 0.2003, blue = 0.1386, space = kCGColorSpaceDisplayP3)
        val pixel = assertNotNull(photoAt(file, 1024)).toPixelMap()[1, 1]
        assertTrue(pixel.red > 0.97f && pixel.green < 0.03f && pixel.blue < 0.03f, pixel.toString())
    }

    @Test
    fun aHeicPhotoReads() {
        assertTrue("public.heic" in writableTypes(), "the simulator writes HEIC, so the fixture is made here")
        assertEquals(400 to 300, assertNotNull(photoAt(imageFile("public.heic", 400, 300), 1024)).let { it.width to it.height })
    }

    @Test
    fun aPhotosLocationIsNotInThePhotoKjbSends() {
        val gps = NSDictionary.dictionaryWithObjects(
            listOf(NSNumber.numberWithDouble(31.95), "N", NSNumber.numberWithDouble(35.93), "E"),
            forKeys = listOf(key(kCGImagePropertyGPSLatitude), key(kCGImagePropertyGPSLatitudeRef), key(kCGImagePropertyGPSLongitude), key(kCGImagePropertyGPSLongitudeRef)),
        )
        val file = imageFile("public.jpeg", 600, 400, properties = mapOf(key(kCGImagePropertyGPSDictionary) to gps))
        assertTrue(hasGps(checkNotNull(NSData.dataWithContentsOfURL(file)).let { it.bytes!!.reinterpret<ByteVar>().readBytes(it.length.toInt()) }), "the picked file holds its place")
        val sent = assertNotNull(photoAt(file, 1024)).jpeg(Messages.PHOTO_PX, 85)
        assertFalse(hasGps(sent), "no place in what is sent")
        assertFalse(sent.decodeToString(throwOnInvalidSequence = false).contains("Exif"), "no EXIF at all")
    }

    @Test
    fun aPickedPhotoWhoseHeaderClaimsOver200MegapixelsIsRefused() {
        // Real photos on both sides of it: 14142 x 14142 is just under.
        val sides = listOf(14_142, 14_143).map { side -> photoAt(newFile("jpeg").also { it.write(greyJpeg(side)) }, 1024)?.let { it.width to it.height } }
        assertEquals(listOf(1024 to 1024, null), sides)
        assertEquals(listOf(1024, null), listOf(14_142, 14_143).map { pickedSide(it, it, 1024) })
    }

    @Test
    fun theProfileSheetSaysAPickIsReadAndCancelStopsItWithTheTypedNameKept() = runComposeUiTest {
        // The iPhone's own reads under the real sheet; only the picker is left out, as a test binary has no window for it.
        val photos = List(2) { SlowPhoto() }
        var picks = 0
        setContent {
            CompositionLocalProvider(LocalToasts provides rememberToastState(null), LocalUiGraph provides IosUiGraph) {
                LyrifyTheme {
                    ProfileSheet("Auk", null, onDismiss = {}, photoPicker = { px, onReading, onPicked ->
                        val read = rememberPhotoReads(px, onReading, onPicked)
                        val pick = { read(photos[picks++]) }
                        pick
                    }, onSave = { _, _ -> })
                }
            }
        }
        fun shows(text: String) = onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
        val getting = "Getting your photo…"
        onNode(hasSetTextAction()).performTextReplacement("Auk Vale")
        onNodeWithText("Add a photo").performClick()
        waitForIdle()
        assertTrue(shows(getting), "it says the photo is read")
        assertEquals("public.image", photos[0].asked, "the first is read")

        onNodeWithText("Cancel").performClick()
        waitForIdle()
        assertFalse(shows(getting))
        assertTrue(photos[0].progress.isCancelled(), "the load is stopped")
        photos[0].arrives(imageFile("public.jpeg", 300, 200))
        assertTrue(mainUntil { photos[0].answered }, "the first is answered")
        assertFalse(shows("Use this photo"), "a photo let go opens no crop")
        assertTrue(shows("Auk Vale"), "the name is kept")

        onNodeWithText("Add a photo").performClick()
        waitForIdle()
        assertNotNull(photos[1].asked, "the second is read")
        photos[1].arrives(imageFile("public.jpeg", 300, 200))
        assertTrue(mainUntil { shows("Use this photo") }, "the second opens the crop")
    }

    @Test
    fun aPhotoOrAFailureThatComesBetweenTheTapOnCancelAndTheNextFrameIsLeftAlone() = runComposeUiTest {
        val photos = List(3) { SlowPhoto() }
        var picks = 0
        var pickersGone = 0
        val reached = mutableListOf<Int>()
        lateinit var toasts: ToastState
        setContent {
            toasts = rememberToastState(null)
            // Outlives the picker, so an answer that got through would still be here to see after the frame that ends it.
            val scope = rememberCoroutineScope()
            CompositionLocalProvider(LocalToasts provides toasts, LocalUiGraph provides IosUiGraph) {
                LyrifyTheme {
                    ProfileSheet("Auk", null, onDismiss = {}, photoPicker = { px, onReading, onPicked ->
                        DisposableEffect(Unit) { onDispose { pickersGone++ } }
                        val read = rememberPhotoReads(px, onReading) { picture ->
                            scope.launch {
                                reached += pickersGone
                                onPicked(picture)
                            }
                        }
                        val pick = { read(photos[picks++]) }
                        pick
                    }, onSave = { _, _ -> })
                }
            }
        }
        for ((photo, file) in photos zip listOf(imageFile("public.jpeg", 300, 200), null)) {
            onNodeWithText("Add a photo").performClick()
            waitForIdle()
            assertNotNull(photo.asked, "it is read")
            val cancel = checkNotNull(onNodeWithText("Cancel").fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            // No waitForIdle, so no frame, from the tap to the answer.
            cancel()
            photo.arrives(file)
            assertTrue(mainUntil { photo.answered }, "it is answered")
            waitForIdle()
            assertTrue(onAllNodes(hasText("Use this photo")).fetchSemanticsNodes().isEmpty(), "no crop opens")
            assertNull(toasts.current?.toast, "nothing is said")
        }
        // The same answer with no Cancel is said, so the silence above means something.
        onNodeWithText("Add a photo").performClick()
        waitForIdle()
        assertNotNull(photos[2].asked, "the last is read")
        photos[2].arrives(null)
        assertTrue(mainUntil { photos[2].answered }, "the last is answered")
        waitForIdle()
        assertEquals("Couldn't use that photo", toasts.current?.toast?.text)
        // Each answer did reach the sheet, and from a picker still there: a frame in between would have let it go.
        assertEquals(listOf(0, 1, 2), reached)
    }

    @Test
    fun aPickerStillOpenOnceItsScreenIsGoneReadsNothing() = runComposeUiTest {
        var shown by mutableStateOf(true)
        var readings = 0
        lateinit var read: (NSItemProvider) -> Unit
        setContent { if (shown) read = rememberPhotoReads(1024, { readings++ }) {} }
        waitForIdle()
        runOnUiThread { read(SlowPhoto()) }
        assertEquals(1, readings, "on screen it reads")
        shown = false
        waitForIdle()
        runOnUiThread { read(SlowPhoto()) }
        assertEquals(1, readings, "with the screen gone it reads nothing")
    }

    @Test
    fun aPickedPhotoIsGivenOnceOnTheMainThreadAndOneThatCannotBeReadAsNone() {
        val broken = newFile("jpeg").also { it.write("no picture".encodeToByteArray()) }
        // The last has no image to load: iOS gives no file.
        for ((file, size) in listOf(imageFile("public.jpeg", 300, 200) to (300 to 200), broken to null, null to null)) {
            val heard = mutableListOf<String>()
            val reads = PhotoReads(1024, { heard += "reading" }) { picture ->
                heard += "${picture?.let { it.width to it.height }}, on the main thread: ${NSThread.isMainThread}"
            }
            val photo = SlowPhoto()
            reads.read(photo)
            assertEquals(listOf("reading"), heard)
            photo.arrives(file)
            assertTrue(mainUntil { photo.answered }, "it is answered")
            assertEquals(listOf("reading", "$size, on the main thread: true"), heard, file?.lastPathComponent)
        }
    }

    @Test
    fun onlyTheLastPickCountsAlsoWhenTheFirstEndsLast() {
        val given = mutableListOf<Int?>()
        val reads = PhotoReads(1024, {}) { given += it?.width }
        val first = SlowPhoto()
        val second = SlowPhoto()
        reads.read(first)
        reads.read(second)
        second.arrives(imageFile("public.jpeg", 200, 100))
        mainUntil { given.isNotEmpty() }
        first.arrives(imageFile("public.jpeg", 300, 200))
        assertTrue(mainUntil { first.answered }, "the first is answered")
        assertEquals(listOf<Int?>(200), given)
    }

    @Test
    fun aNewerPickOrTheScreenGoneStopsTheOneBeingRead() {
        val given = mutableListOf<Int?>()
        val reads = PhotoReads(1024, {}) { given += it?.width }
        val first = SlowPhoto()
        val second = SlowPhoto()
        reads.read(first)
        reads.read(second)
        assertTrue(first.progress.isCancelled(), "the first is stopped by the second")
        reads.cancel()
        assertTrue(second.progress.isCancelled(), "the second is stopped with its screen")
        second.arrives(imageFile("public.jpeg", 200, 100))
        assertTrue(mainUntil { second.answered }, "the second is answered")
        assertEquals(emptyList(), given)
    }

    @Test
    fun cancelOrASwipeDownGivesNothingAndLetsThePickerGo() {
        val given = mutableListOf<NSItemProvider>()
        PhotoPick { given += it }.picker(PHPickerViewController(PHPickerConfiguration()), emptyList<Any>())
        val swiped = PhotoPick { given += it }
        swiped.presentationControllerDidDismiss(UIPresentationController(UIViewController(), null))
        assertFalse(swiped in pickers, "a swipe down lets it go at once")
        // A late answer to the picker swiped away is not even read.
        var read = false
        swiped.picker(PHPickerViewController(PHPickerConfiguration()), object : AbstractList<Any>() {
            override val size get() = 0.also { read = true }

            override fun get(index: Int): Any = error("no photo")
        })
        assertFalse(read, "a late answer is left alone")
        assertEquals(emptyList(), given)
        assertTrue(pickers.isEmpty(), "neither is held any more")
    }

    @Test
    fun theCoversKeptStayWithinTheBoundTheOldestGoingFirst() {
        val read = List(COVERS_KEPT + 3) { NowCover(jpegOf(8, 8)).also { cover -> cover.picture } }
        assertEquals(COVERS_KEPT, covers.size)
        assertFalse(read.first() in covers, "the oldest went")
        assertTrue(read.last() in covers)
    }
}

/**
 * A picked photo that comes only when [arrives] brings it, as one from iCloud. It stands in for iOS's own load and nothing
 * else: that one asks LaunchServices, which a bare test process has no way to (Mac run 51668509243), so a real load is
 * for a real iPhone (design.md, I6).
 */
private class SlowPhoto : NSItemProvider() {
    val progress = NSProgress()
    private var answer: ((NSURL?, NSError?) -> Unit)? = null

    /** The type its file was asked for in; null while nobody has. */
    var asked: String? = null
        private set

    /** What asked has its answer, and what that put on the main queue has run. */
    var answered = false
        private set

    override fun loadFileRepresentationForTypeIdentifier(typeIdentifier: String, completionHandler: (NSURL?, NSError?) -> Unit): NSProgress {
        asked = typeIdentifier
        answer = completionHandler
        return progress
    }

    /**
     * The photo in [file], or none, given as iOS does: off the main thread, the file gone once it is heard. The main thread
     * waits for that, so a read left for its queue finds no file every time.
     */
    fun arrives(file: NSURL?) {
        val hear = checkNotNull(answer)
        val gone = dispatch_semaphore_create(0)
        dispatch_async(dispatch_get_global_queue(QOS_CLASS_UTILITY.toLong(), 0u)) {
            hear(file, null)
            file?.let { NSFileManager.defaultManager.removeItemAtURL(it, null) }
            dispatch_async(dispatch_get_main_queue()) { answered = true }
            dispatch_semaphore_signal(gone)
        }
        assertEquals(0L, dispatch_semaphore_wait(gone, dispatch_time(DISPATCH_TIME_NOW, 30 * NSEC_PER_SEC.toLong())), "the photo is heard")
    }
}

/** The main queue, where a picked photo is given and the books are kept and read, run until [done]; false when [within] passed first. */
internal fun mainUntil(within: Duration = 5.seconds, done: () -> Boolean): Boolean {
    val end = TimeSource.Monotonic.markNow() + within
    while (!done()) {
        if (end.hasPassedNow()) return false
        NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.02))
    }
    return true
}

/** The files a test made, deleted after it. */
private val files = mutableListOf<NSURL>()

private fun newFile(extension: String): NSURL =
    NSURL.fileURLWithPath(NSTemporaryDirectory() + "kjb-photo-${Random.nextLong().toULong()}.$extension").also { files += it }

private fun NSURL.write(bytes: ByteArray) {
    FileSystem.SYSTEM.write(checkNotNull(path).toPath()) { write(bytes) }
}

/** ImageIO's [name] for an image property or option, as a dictionary key. */
private fun key(name: CFStringRef?): Any = checkNotNull(CFBridgingRelease(CFRetain(name)))

private fun writableTypes(): List<*> = CFBridgingRelease(CGImageDestinationCopyTypeIdentifiers()) as List<*>

private fun hasGps(file: ByteArray): Boolean {
    val data = file.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), file.size.convert()) }
    val source = checkNotNull(CGImageSourceCreateWithData(data, null))
    val properties = CGImageSourceCopyPropertiesAtIndex(source, 0u, null)
    val gps = properties != null && CFDictionaryGetValue(properties, kCGImagePropertyGPSDictionary) != null
    listOfNotNull(properties, source, data).forEach(::CFRelease)
    return gps
}

/**
 * A new image file of [type] in the temporary folder: [width] x [height] in one colour of [space], with ImageIO's
 * [properties] (and destination options) for it.
 */
private fun imageFile(
    type: String,
    width: Int,
    height: Int,
    red: Double = 0.8,
    green: Double = 0.4,
    blue: Double = 0.2,
    space: CFStringRef? = kCGColorSpaceSRGB,
    properties: Map<Any, Any> = emptyMap(),
): NSURL {
    val url = newFile(type.substringAfter('.'))
    val colours = CGColorSpaceCreateWithName(space)
    val context = checkNotNull(
        CGBitmapContextCreate(null, width.convert(), height.convert(), 8u, (width * 4).convert(), colours, CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrder32Big),
    )
    // Not CGContextSetRGBFillColor: its numbers are sRGB's, whatever the context's space.
    val colour = CGColorCreate(colours, cValuesOf(red, green, blue, 1.0))
    CGContextSetFillColorWithColor(context, colour)
    CGContextFillRect(context, CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()))
    val image = CGBitmapContextCreateImage(context)
    val target = CFBridgingRetain(url)
    val kind = CFStringCreateWithCString(null, type, kCFStringEncodingUTF8)
    val destination = checkNotNull(CGImageDestinationCreateWithURL(target?.reinterpret(), kind, 1u, null)) { type }
    val options = CFBridgingRetain(NSDictionary.dictionaryWithObjects(properties.values.toList(), forKeys = properties.keys.toList()))
    CGImageDestinationAddImage(destination, image, options?.reinterpret())
    check(CGImageDestinationFinalize(destination)) { type }
    listOfNotNull(options, destination, kind, target).forEach(::CFRelease)
    CGImageRelease(image)
    CGColorRelease(colour)
    CGContextRelease(context)
    CGColorSpaceRelease(colours)
    return url
}

/** A JPEG of [width] x [height] in one sRGB colour ([red], [green], [blue] from 0 to 1), made by ImageIO. */
internal fun jpegOf(width: Int, height: Int, red: Double = 0.8, green: Double = 0.4, blue: Double = 0.2): ByteArray {
    val space = CGColorSpaceCreateWithName(kCGColorSpaceSRGB)
    val context = checkNotNull(
        CGBitmapContextCreate(null, width.convert(), height.convert(), 8u, (width * 4).convert(), space, CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrder32Big),
    )
    CGContextSetRGBFillColor(context, red, green, blue, 1.0)
    CGContextFillRect(context, CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()))
    val image = CGBitmapContextCreateImage(context)
    val data = checkNotNull(CFDataCreateMutable(null, 0))
    val type = CFStringCreateWithCString(null, "public.jpeg", kCFStringEncodingUTF8)
    val destination = checkNotNull(CGImageDestinationCreateWithData(data, type, 1u, null))
    CGImageDestinationAddImage(destination, image, null)
    check(CGImageDestinationFinalize(destination))
    val bytes = checkNotNull(CFDataGetBytePtr(data)).readBytes(CFDataGetLength(data).toInt())
    listOf(destination, type, data).forEach(::CFRelease)
    CGImageRelease(image)
    CGContextRelease(context)
    CGColorSpaceRelease(space)
    return bytes
}

/**
 * A real JPEG of [side] x [side] in mid grey, a photo of 200 megapixels in under a megabyte: with one Huffman code of one
 * bit for "as the block before" and one for "nothing more in this block", each of its blocks is two zero bits.
 */
internal fun greyJpeg(side: Int): ByteArray {
    fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    val code = bytes(1) + ByteArray(16)
    val blocks = (side + 7) / 8
    return bytes(0xFF, 0xD8, 0xFF, 0xDB, 0, 67, 0) + ByteArray(64) { 1 } +
        bytes(0xFF, 0xC0, 0, 11, 8, side shr 8, side and 0xFF, side shr 8, side and 0xFF, 1, 1, 0x11, 0) +
        bytes(0xFF, 0xC4, 0, 20, 0x00) + code + bytes(0xFF, 0xC4, 0, 20, 0x10) + code +
        bytes(0xFF, 0xDA, 0, 8, 1, 1, 0, 0, 63, 0) + ByteArray((blocks * blocks + 3) / 4) + bytes(0xFF, 0xD9)
}

/** [jpeg] with its frame header claiming [width] x [height], its data as it was. */
internal fun claiming(jpeg: ByteArray, width: Int, height: Int): ByteArray {
    val frame = (2 until jpeg.size - 9).first { jpeg[it] == 0xFF.toByte() && jpeg[it + 1].toInt() and 0xFF in 0xC0..0xC2 }
    return jpeg.copyOf().also { patched ->
        patched[frame + 5] = (height shr 8).toByte()
        patched[frame + 6] = height.toByte()
        patched[frame + 7] = (width shr 8).toByte()
        patched[frame + 8] = width.toByte()
    }
}
