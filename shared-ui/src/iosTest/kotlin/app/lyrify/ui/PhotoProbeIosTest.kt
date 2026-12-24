@file:OptIn(ExperimentalForeignApi::class)

package app.lyrify.ui

import androidx.compose.ui.graphics.toPixelMap
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.cValuesOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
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
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGBitmapByteOrder32Big
import platform.CoreGraphics.kCGColorSpaceDisplayP3
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSItemProvider
import platform.Foundation.NSItemProviderRepresentationVisibilityAll
import platform.Foundation.NSRunLoop
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.ImageIO.CGImageDestinationAddImage
import platform.ImageIO.CGImageDestinationCreateWithURL
import platform.ImageIO.CGImageDestinationFinalize
import platform.ImageIO.CGImageSourceCreateWithURL
import platform.ImageIO.CGImageSourceGetStatus
import platform.UniformTypeIdentifiers.UTType
import platform.UniformTypeIdentifiers.UTTypeImage
import platform.UniformTypeIdentifiers.UTTypeJPEG
import platform.UniformTypeIdentifiers.conformsToType
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Never to land: prints what each step of reading a picked photo gives in a test binary on the simulator. */
class PhotoProbeIosTest {
    @Volatile
    private var asked = false

    @Volatile
    private var heard: String? = null

    @Test
    fun whatEachStepOfAPickGives() {
        val file = newFile("jpeg").also { url -> FileSystem.SYSTEM.write(checkNotNull(url.path).toPath()) { write(jpegOf(300, 200)) } }
        println("PROBE types: jpeg ${UTTypeJPEG.identifier}, image ${UTTypeImage.identifier}, jpeg is an image ${UTTypeJPEG.conformsToType(UTTypeImage)}, .jpeg is ${UTType.typeWithFilenameExtension("jpeg")?.identifier}")
        println("PROBE file: ${seen(file)}")
        val providers = listOf(
            "contentsOfURL" to { NSItemProvider(contentsOfURL = file) },
            "registered as public.jpeg" to { registered("public.jpeg", file) },
            "registered as public.image" to { registered("public.image", file) },
        )
        for ((name, provider) in providers) {
            val item = provider()
            println("PROBE $name: types ${item.registeredTypeIdentifiers}, has public.image ${item.hasItemConformingToTypeIdentifier("public.image")}, has public.jpeg ${item.hasItemConformingToTypeIdentifier("public.jpeg")}")
            for (type in listOf("public.image", "public.jpeg")) {
                load("$name, file as $type") {
                    provider().loadFileRepresentationForTypeIdentifier(type) { url, error -> heard = "${url?.let(::seen)}, error ${said(error)}" }
                }
                load("$name, data as $type") {
                    provider().loadDataRepresentationForTypeIdentifier(type) { data, error -> heard = "${data?.length} bytes, error ${said(error)}" }
                }
            }
        }
        NSFileManager.defaultManager.removeItemAtURL(file, null)
    }

    @Test
    fun whatAPhotoFilledInDisplayP3Gives() {
        val file = newFile("png")
        val space = CGColorSpaceCreateWithName(kCGColorSpaceDisplayP3)
        val context = CGBitmapContextCreate(null, 4.convert(), 4.convert(), 8.convert(), 16.convert(), space, CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value or kCGBitmapByteOrder32Big)
        val colour = CGColorCreate(space, cValuesOf(0.9175, 0.2003, 0.1386, 1.0))
        CGContextSetFillColorWithColor(context, colour)
        CGContextFillRect(context, CGRectMake(0.0, 0.0, 4.0, 4.0))
        val image = CGBitmapContextCreateImage(context)
        val target = CFBridgingRetain(file)
        val kind = CFStringCreateWithCString(null, "public.png", kCFStringEncodingUTF8)
        val destination = CGImageDestinationCreateWithURL(target?.reinterpret(), kind, 1.convert(), null)
        CGImageDestinationAddImage(destination, image, null)
        println("PROBE P3: written ${CGImageDestinationFinalize(destination)}, pixel ${photoAt(file, 1024)?.toPixelMap()?.get(1, 1)}")
        listOfNotNull(destination, kind, target).forEach(::CFRelease)
        CGImageRelease(image)
        CGColorRelease(colour)
        CGContextRelease(context)
        CGColorSpaceRelease(space)
        NSFileManager.defaultManager.removeItemAtURL(file, null)
    }

    private fun load(step: String, start: () -> Unit) {
        asked = false
        heard = null
        start()
        val end = TimeSource.Monotonic.markNow() + 5.seconds
        while (heard == null && !end.hasPassedNow()) NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.02))
        println("PROBE $step: ${heard ?: "no answer in 5 s"}; its handler asked: $asked")
    }

    private fun registered(type: String, file: NSURL) = NSItemProvider().apply {
        registerFileRepresentationForTypeIdentifier(type, 0.convert(), NSItemProviderRepresentationVisibilityAll) { done ->
            asked = true
            done?.invoke(file, false, null)
            null
        }
    }

    /** What the app's own steps make of the file at [url]. */
    private fun seen(url: NSURL): String {
        val target = CFBridgingRetain(url)
        val source = CGImageSourceCreateWithURL(target?.reinterpret(), null)
        val status = source?.let { CGImageSourceGetStatus(it) }
        listOfNotNull(source, target).forEach(::CFRelease)
        return "$url exists ${NSFileManager.defaultManager.fileExistsAtPath(url.path.orEmpty())}, source status $status, side asked ${pickedSide(200, 300, 1024)}, photoAt ${photoAt(url, 1024)?.let { it.width to it.height }}"
    }

    private fun said(error: NSError?): String? =
        error?.let { "${it.domain} ${it.code} ${it.localizedDescription}, under it ${it.userInfo["NSUnderlyingError"]}" }

    private fun newFile(extension: String): NSURL = NSURL.fileURLWithPath(NSTemporaryDirectory() + "kjb-probe-${Random.nextLong().toULong()}.$extension")
}
