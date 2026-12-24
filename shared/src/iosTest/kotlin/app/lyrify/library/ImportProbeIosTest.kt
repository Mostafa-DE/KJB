package app.lyrify.library

import app.lyrify.player.fixture
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import okio.FileSystem
import platform.AVFoundation.AVAssetExportPresetAppleM4A
import platform.AVFoundation.AVAssetExportPresetPassthrough
import platform.AVFoundation.AVAssetExportSession
import platform.AVFoundation.AVFileTypeAppleM4A
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.supportedFileTypes
import platform.Foundation.NSError
import platform.Foundation.NSFileAccessIntent
import platform.Foundation.NSFileCoordinator
import platform.Foundation.NSFileCoordinatorReadingWithoutChanges
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.NSUnderlyingErrorKey
import kotlin.coroutines.resume
import kotlin.random.Random
import kotlin.test.Test

/** Prints what iOS says; never lands. */
@OptIn(ExperimentalForeignApi::class)
class ImportProbeIosTest {
    private fun said(error: NSError?): String = generateSequence(error) { it.userInfo[NSUnderlyingErrorKey] as? NSError }.joinToString(" under ") { "${it.domain} ${it.code} ${it.localizedDescription}" }.ifEmpty { "no error" }

    @Test
    fun `what iOS says of each way to export and of a coordinated read`() = runBlocking {
        val tagged = fixture("first-44-mono.mp3").parent!! / "../../../../../app/src/androidTest/assets/tags"
        for (name in listOf("paper-comet-v23.mp3", "northbound-tide.m4a")) {
            for (preset in listOf(AVAssetExportPresetPassthrough, AVAssetExportPresetAppleM4A)) {
                val session = AVAssetExportSession.exportSessionWithAsset(AVURLAsset(uRL = NSURL.fileURLWithPath((tagged / name).toString()), options = null), preset)
                println("PROBE $name $preset types ${session?.supportedFileTypes}")
                if (session == null || AVFileTypeAppleM4A !in session.supportedFileTypes) continue
                val to = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-probe-${Random.nextLong().toULong()}.m4a"
                session.outputURL = NSURL.fileURLWithPath(to.toString())
                session.outputFileType = AVFileTypeAppleM4A
                suspendCancellableCoroutine { done -> session.exportAsynchronouslyWithCompletionHandler { done.resume(Unit) } }
                println("PROBE $name $preset status ${session.status} ${said(session.error)}, ${FileSystem.SYSTEM.metadataOrNull(to)?.size} bytes")
                FileSystem.SYSTEM.delete(to)
            }
            val read = suspendCancellableCoroutine<NSError?> { done ->
                NSFileCoordinator().coordinateAccessWithIntents(
                    listOf(NSFileAccessIntent.readingIntentWithURL(NSURL.fileURLWithPath((tagged / name).toString()), NSFileCoordinatorReadingWithoutChanges)),
                    NSOperationQueue(),
                ) { done.resume(it) }
            }
            println("PROBE $name coordinated read ${said(read)}")
        }
    }
}
