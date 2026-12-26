@file:OptIn(ExperimentalForeignApi::class, ExperimentalObjCRefinement::class)

package app.lyrify.library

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
import platform.CoreGraphics.CGImageRef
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
 * The cover in a song's file or its folder's picture, [bytes], its longer side at most [px], the caller's to release; null for
 * no picture, or a header claiming over [COVER_PIXELS_MAX].
 */
@HiddenFromObjC
fun scaledCover(bytes: ByteArray, px: Int): CGImageRef? =
    scaledIn(bytes, turned = true) { shorter, longer -> if (shorter.toLong() * longer > COVER_PIXELS_MAX) null else min(longer, px) }

/** 8000 x 8000: 256 MB should ImageIO hold it whole while it scales it. The screens scale one at a time (IosCovers), the lock screen one and Huddle one for friends; a photo picked for Huddle comes on top. */
internal const val COVER_PIXELS_MAX = 64_000_000L

/** [scaled], of the picture that is [bytes]. */
@HiddenFromObjC
fun scaledIn(bytes: ByteArray, turned: Boolean, side: (shorter: Int, longer: Int) -> Int?): CGImageRef? {
    if (bytes.isEmpty()) return null
    val data = bytes.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), bytes.size.convert()) } ?: return null
    val source = CGImageSourceCreateWithData(data, null)
    CFRelease(data)
    return source?.let { scaled(it, turned, side) }
}

/**
 * The first image of [source], released after: its size read from its header, then ImageIO's thumbnail from the image
 * itself (never the small preview a file may carry) at the longest side [side] gives for the header's (null: none),
 * [turned] as the camera held it. The caller's to release.
 */
@HiddenFromObjC
fun scaled(source: CGImageSourceRef, turned: Boolean, side: (shorter: Int, longer: Int) -> Int?): CGImageRef? = try {
    val header = CGImageSourceCopyPropertiesAtIndex(source, 0u, null)
    val width = header?.let { number(it, kCGImagePropertyPixelWidth) }
    val height = header?.let { number(it, kCGImagePropertyPixelHeight) }
    header?.let(::CFRelease)
    val longest = if (width == null || height == null || width <= 0 || height <= 0) null else side(min(width, height), max(width, height))
    longest?.takeIf { it > 0 }?.let { thumbnail(source, it, turned) }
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
