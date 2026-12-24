@file:OptIn(ExperimentalForeignApi::class, ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import app.lyrify.huddle.Messages
import app.lyrify.huddle.NowCover
import app.lyrify.player.coverSample
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorSpace
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFNumberGetValue
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberIntType
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGBitmapByteOrder32Big
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.Foundation.NSLock
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateThumbnailAtIndex
import platform.ImageIO.CGImageSourceCreateWithData
import platform.ImageIO.CGImageSourceRef
import platform.ImageIO.kCGImagePropertyPixelHeight
import platform.ImageIO.kCGImagePropertyPixelWidth
import platform.ImageIO.kCGImageSourceCreateThumbnailFromImageAlways
import platform.ImageIO.kCGImageSourceCreateThumbnailWithTransform
import platform.ImageIO.kCGImageSourceShouldCacheImmediately
import platform.ImageIO.kCGImageSourceThumbnailMaxPixelSize
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.math.max
import kotlin.math.min
import kotlin.native.HiddenFromObjC

/**
 * A friend's cover or photo to draw, decoded once and then kept ([covers]), a null too: at the largest halving still at
 * least [Messages.COVER_PX] on its longer side, as Android's coverSample, whatever size its header claims.
 */
@HiddenFromObjC
actual val NowCover.picture: ImageBitmap?
    get() {
        coversLock.lock()
        try {
            if (this in covers) return covers[this]
        } finally {
            coversLock.unlock()
        }
        val picture = coverPicture(jpeg)
        coversLock.lock()
        try {
            covers[this] = picture
            while (covers.size > COVERS_KEPT) covers.remove(covers.keys.first())
        } finally {
            coversLock.unlock()
        }
        return picture
    }

/** The covers decoded, the oldest first; keyed by the cover itself (NowCover keeps no equals), at most [COVERS_KEPT]. */
internal val covers = LinkedHashMap<NowCover, ImageBitmap?>()
private val coversLock = NSLock()

/** The friends row and a Huddle page's postcards at once, with room to spare. */
internal const val COVERS_KEPT = 32

/**
 * The largest side a cover's header may claim: a friend's KJB cuts it to [Messages.PHOTO_PX] at most, and ImageIO's
 * decode of a larger claim, even scaled, can hold far more than the cover's bytes.
 */
internal const val COVER_CLAIM_MAX = 1024

private fun coverPicture(jpeg: ByteArray): ImageBitmap? {
    if (jpeg.isEmpty()) return null
    val data = jpeg.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), jpeg.size.convert()) } ?: return null
    val source = CGImageSourceCreateWithData(data, null)
    CFRelease(data)
    return source?.let { picture(it, turned = false) { _, longer -> if (longer > COVER_CLAIM_MAX) null else coverSample(longer, longer, Messages.COVER_PX)?.let { longer / it } } }
}

/**
 * The first image of [source], released after: its size read from its header, then ImageIO's thumbnail from the image
 * itself (never the small preview a file may carry) at the longest side [side] gives for the header's (null: none),
 * [turned] as the camera held it.
 */
private fun picture(source: CGImageSourceRef, turned: Boolean, side: (shorter: Int, longer: Int) -> Int?): ImageBitmap? = try {
    val header = CGImageSourceCopyPropertiesAtIndex(source, 0u, null)
    val width = header?.let { number(it, kCGImagePropertyPixelWidth) }
    val height = header?.let { number(it, kCGImagePropertyPixelHeight) }
    header?.let(::CFRelease)
    val longest = if (width == null || height == null || width <= 0 || height <= 0) null else side(min(width, height), max(width, height))
    longest?.takeIf { it > 0 }?.let { thumbnail(source, it, turned) }?.let { image ->
        try {
            sRgb(image)
        } finally {
            CGImageRelease(image)
        }
    }
} finally {
    CFRelease(source)
}

private fun number(dictionary: CFDictionaryRef, key: CFStringRef?): Int? = memScoped {
    val value = CFDictionaryGetValue(dictionary, key) ?: return null
    val read = alloc<IntVar>()
    if (CFNumberGetValue(value.reinterpret(), kCFNumberIntType, read.ptr)) read.value else null
}

private fun thumbnail(source: CGImageSourceRef, side: Int, turned: Boolean): CGImageRef? = memScoped {
    val options = CFDictionaryCreateMutable(null, 4, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
    val size = alloc<IntVar>().also { it.value = side }
    val number = CFNumberCreate(null, kCFNumberIntType, size.ptr)
    CFDictionarySetValue(options, kCGImageSourceThumbnailMaxPixelSize, number)
    CFDictionarySetValue(options, kCGImageSourceCreateThumbnailFromImageAlways, kCFBooleanTrue)
    CFDictionarySetValue(options, kCGImageSourceShouldCacheImmediately, kCFBooleanTrue)
    if (turned) CFDictionarySetValue(options, kCGImageSourceCreateThumbnailWithTransform, kCFBooleanTrue)
    try {
        CGImageSourceCreateThumbnailAtIndex(source, 0u, options)
    } finally {
        CFRelease(number)
        CFRelease(options)
    }
}

/** [image] drawn into sRGB pixels (an iPhone photo is Display P3), as a Compose bitmap. */
private fun sRgb(image: CGImageRef): ImageBitmap? {
    val width = CGImageGetWidth(image).toInt()
    val height = CGImageGetHeight(image).toInt()
    if (width <= 0 || height <= 0) return null
    val pixels = ByteArray(width * height * 4)
    val space = CGColorSpaceCreateWithName(kCGColorSpaceSRGB)
    val drawn = pixels.usePinned { pinned ->
        val context = CGBitmapContextCreate(
            pinned.addressOf(0), width.convert(), height.convert(), 8u, (width * 4).convert(), space,
            CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrder32Big,
        ) ?: return@usePinned false
        CGContextDrawImage(context, CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()), image)
        CGContextRelease(context)
        true
    }
    CGColorSpaceRelease(space)
    if (!drawn) return null
    val bitmap = Bitmap()
    if (!bitmap.installPixels(ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.PREMUL, ColorSpace.sRGB), pixels, width * 4)) return null
    bitmap.setImmutable()
    return bitmap.asComposeImageBitmap()
}
