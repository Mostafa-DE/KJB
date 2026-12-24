@file:OptIn(ExperimentalForeignApi::class)

package app.lyrify.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import app.lyrify.huddle.Messages
import app.lyrify.huddle.NowCover
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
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
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextFillRect
import platform.CoreGraphics.CGContextRelease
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
import platform.Foundation.NSDictionary
import platform.Foundation.NSNumber
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.dataWithContentsOfURL
import platform.Foundation.dictionaryWithObjects
import platform.Foundation.numberWithBool
import platform.Foundation.numberWithDouble
import platform.Foundation.numberWithInt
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

/** A friend's cover or photo on the iPhone: decoded within Android's size, once, whatever its header claims (U2h-c). */
class PhotosIosTest {
    @BeforeTest
    @AfterTest
    fun forget() {
        covers.clear()
        pickers.clear()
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
    fun cancelOrASwipeDownGivesNothingAndLetsThePickerGo() {
        val given = mutableListOf<ImageBitmap?>()
        PhotoPick(1024) { given += it }.picker(PHPickerViewController(PHPickerConfiguration()), emptyList<Any>())
        val swiped = PhotoPick(1024) { given += it }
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
    val url = NSURL.fileURLWithPath(NSTemporaryDirectory() + "kjb-photo-${Random.nextLong().toULong()}")
    val colours = CGColorSpaceCreateWithName(space)
    val context = checkNotNull(
        CGBitmapContextCreate(null, width.convert(), height.convert(), 8u, (width * 4).convert(), colours, CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrder32Big),
    )
    CGContextSetRGBFillColor(context, red, green, blue, 1.0)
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
