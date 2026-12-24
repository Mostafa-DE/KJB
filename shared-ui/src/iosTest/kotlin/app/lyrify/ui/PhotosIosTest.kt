@file:OptIn(ExperimentalForeignApi::class)

package app.lyrify.ui

import app.lyrify.huddle.Messages
import app.lyrify.huddle.NowCover
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import platform.CoreFoundation.CFDataCreateMutable
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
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
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.ImageIO.CGImageDestinationAddImage
import platform.ImageIO.CGImageDestinationCreateWithData
import platform.ImageIO.CGImageDestinationFinalize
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
    fun forget() = covers.clear()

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
    fun theCoversKeptStayWithinTheBoundTheOldestGoingFirst() {
        val read = List(COVERS_KEPT + 3) { NowCover(jpegOf(8, 8)).also { cover -> cover.picture } }
        assertEquals(COVERS_KEPT, covers.size)
        assertFalse(read.first() in covers, "the oldest went")
        assertTrue(read.last() in covers)
    }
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
