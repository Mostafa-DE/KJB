@file:OptIn(ExperimentalForeignApi::class, ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSItemProvider
import platform.Foundation.NSLock
import platform.Foundation.NSProgress
import platform.Foundation.NSURL
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateThumbnailAtIndex
import platform.ImageIO.CGImageSourceCreateWithData
import platform.ImageIO.CGImageSourceCreateWithURL
import platform.ImageIO.CGImageSourceRef
import platform.ImageIO.kCGImagePropertyPixelHeight
import platform.ImageIO.kCGImagePropertyPixelWidth
import platform.ImageIO.kCGImageSourceCreateThumbnailFromImageAlways
import platform.ImageIO.kCGImageSourceCreateThumbnailWithTransform
import platform.ImageIO.kCGImageSourceShouldCacheImmediately
import platform.ImageIO.kCGImageSourceThumbnailMaxPixelSize
import platform.PhotosUI.PHPickerConfiguration
import platform.PhotosUI.PHPickerConfigurationAssetRepresentationModeCurrent
import platform.PhotosUI.PHPickerFilter
import platform.PhotosUI.PHPickerResult
import platform.PhotosUI.PHPickerViewController
import platform.PhotosUI.PHPickerViewControllerDelegateProtocol
import platform.UIKit.UIAdaptivePresentationControllerDelegateProtocol
import platform.UIKit.UIPresentationController
import platform.UIKit.presentationController
import platform.UniformTypeIdentifiers.UTTypeImage
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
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
 * The largest side a cover's header may claim: KJB sends covers and photos of [Messages.PHOTO_PX] at most, so this is
 * eight times that, and ImageIO's decode of a larger claim, even scaled, can hold far more than the cover's bytes.
 */
internal const val COVER_CLAIM_MAX = 1024

private fun coverPicture(jpeg: ByteArray): ImageBitmap? =
    pictureIn(jpeg, turned = false) { _, longer -> if (longer > COVER_CLAIM_MAX) null else coverSample(longer, longer, Messages.COVER_PX)?.let { longer / it } }

/** The cover in a song's file or its folder's picture, [bytes], its longer side at most [px]; null for no picture, or a header claiming over [COVER_PIXELS_MAX]. */
internal fun songCover(bytes: ByteArray, px: Int): ImageBitmap? =
    pictureIn(bytes, turned = true) { shorter, longer -> if (shorter.toLong() * longer > COVER_PIXELS_MAX) null else min(longer, px) }

/** 8000 x 8000: 256 MB should ImageIO hold it whole while it scales it, and [FileCovers] scales one at a time. */
internal const val COVER_PIXELS_MAX = 64_000_000L

private fun pictureIn(bytes: ByteArray, turned: Boolean, side: (shorter: Int, longer: Int) -> Int?): ImageBitmap? {
    if (bytes.isEmpty()) return null
    val data = bytes.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), bytes.size.convert()) } ?: return null
    val source = CGImageSourceCreateWithData(data, null)
    CFRelease(data)
    return source?.let { picture(it, turned, side) }
}

/**
 * The photo in the file at [url] (a picked one), turned as the camera held it, its shorter side scaled to [px] (never
 * up) and its longer side to at most [LONGEST_PX]; drawn in sRGB, so nothing of the file but its pixels is kept. Null
 * when it cannot be read, or its header claims over [PICKED_PIXELS_MAX].
 */
internal fun photoAt(url: NSURL, px: Int): ImageBitmap? {
    val file = CFBridgingRetain(url) ?: return null
    val source = CGImageSourceCreateWithURL(file.reinterpret(), null)
    CFRelease(file)
    return source?.let {
        picture(it, turned = true) { shorter, longer -> pickedSide(shorter, longer, px) }
    }
}

/** The longer side [photoAt] reads a photo of [shorter] by [longer] at; null over [PICKED_PIXELS_MAX]. */
internal fun pickedSide(shorter: Int, longer: Int, px: Int): Int? =
    if (shorter.toLong() * longer > PICKED_PIXELS_MAX) null else min(if (shorter <= px) longer else ((longer.toLong() * px + shorter - 1) / shorter).toInt(), LONGEST_PX)

/** A panorama's longest side: 4096 x 1024 x 4 bytes is 16 MB at most. */
internal const val LONGEST_PX = 4096

/** What the largest phone cameras take; a header claiming more is not worth ImageIO's memory. */
internal const val PICKED_PIXELS_MAX = 200_000_000L

/**
 * PHPickerViewController over the key window's top screen, for one photo, with no permission asked: [onPicked] gets it
 * ([photoAt] at [px]) once, on the main thread, or null when it can't be read; nothing on Cancel or a swipe down, nor
 * once the screen that opened it is gone, which lets go a photo still being read.
 */
@Composable
internal actual fun rememberPhotoPicker(px: Int, onReading: () -> Unit, onPicked: suspend (ImageBitmap?) -> Unit): () -> Unit {
    val read = rememberPhotoReads(px, onReading, onPicked)
    return remember(read) {
        {
            topController(keyRoot())?.takeIf { it !is PHPickerViewController }?.let { top ->
                val picker = PHPickerViewController(
                    PHPickerConfiguration().apply {
                        filter = PHPickerFilter.imagesFilter
                        selectionLimit = 1
                        preferredAssetRepresentationMode = PHPickerConfigurationAssetRepresentationModeCurrent
                    },
                )
                val pick = PhotoPick(read)
                picker.delegate = pick
                picker.presentationController?.delegate = pick
                top.presentViewController(picker, animated = true, completion = null)
            }
        }
    }
}

/**
 * Reads the photo picked in [rememberPhotoPicker], let go with the screen: a picker still open then reads nothing more.
 * Apart from the picker, which a test binary has no window for.
 */
@Composable
internal fun rememberPhotoReads(px: Int, onReading: () -> Unit, onPicked: suspend (ImageBitmap?) -> Unit): (NSItemProvider) -> Unit {
    val scope = rememberCoroutineScope()
    val reading by rememberUpdatedState(onReading)
    val picked by rememberUpdatedState(onPicked)
    val reads = remember(px, scope) { PhotoReads(px, { reading() }) { picture -> scope.launch { picked(picture) } } }
    DisposableEffect(reads) { onDispose(reads::cancel) }
    return remember(reads) { { provider -> if (scope.isActive) reads.read(provider) } }
}

/** The photos picked on one screen, read one at a time: a newer one lets the older go. All of it on the main thread but the read. */
internal class PhotoReads(private val px: Int, private val onReading: () -> Unit, private val deliver: (ImageBitmap?) -> Unit) {
    private var last = 0
    private var loading: NSProgress? = null

    /** [provider]'s photo to [deliver], once, unless a newer one is picked or [cancel] comes first. */
    fun read(provider: NSItemProvider) {
        cancel()
        val pick = last
        onReading()
        loading = provider.loadFileRepresentationForTypeIdentifier(UTTypeImage.identifier) { url, _ ->
            // The file goes when this returns, so it is read here, off the main thread; an iCloud photo may take long.
            val picture = url?.let { photoAt(it, px) }
            dispatch_async(dispatch_get_main_queue()) {
                if (pick == last) {
                    last++
                    deliver(picture)
                }
            }
        }
    }

    fun cancel() {
        last++
        loading?.cancel()
        loading = null
    }
}

/** One open picker's delegate, held in [pickers] until it ends, as UIKit holds it weakly; [read] gets the photo picked. */
internal class PhotoPick(private val read: (NSItemProvider) -> Unit) :
    NSObject(), PHPickerViewControllerDelegateProtocol, UIAdaptivePresentationControllerDelegateProtocol {
    init {
        pickers += this
    }

    override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
        if (!pickers.remove(this)) return
        picker.dismissViewControllerAnimated(true, completion = null)
        (didFinishPicking.firstOrNull() as? PHPickerResult)?.let { read(it.itemProvider) }
    }

    /** A swipe down, which ends it as Cancel does; not called when [picker] dismisses it. */
    override fun presentationControllerDidDismiss(presentationController: UIPresentationController) {
        pickers -= this
    }
}

/** The pickers open, on the main thread. */
internal val pickers = mutableSetOf<PhotoPick>()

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
