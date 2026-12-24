@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package app.lyrify.library

import app.lyrify.player.fixture
import app.lyrify.tags.TagFixtures
import kotlin.random.Random
import kotlin.test.Test
import kotlin.time.TimeSource
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.useContents
import kotlinx.cinterop.value
import okio.Buffer
import okio.Deflater
import okio.DeflaterSink
import okio.FileSystem
import okio.IOException
import okio.Inflater
import okio.InflaterSource
import okio.Path
import okio.use
import platform.AVFoundation.AVAsset
import platform.AVFoundation.AVAssetResourceLoader
import platform.AVFoundation.AVAssetResourceLoaderDelegateProtocol
import platform.AVFoundation.AVAssetResourceLoadingRequest
import platform.AVFoundation.AVMetadataItem
import platform.AVFoundation.AVTimedMetadataGroup
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.AVURLAssetPreferPreciseDurationAndTimingKey
import platform.AVFoundation.availableMetadataFormats
import platform.AVFoundation.cancelLoading
import platform.AVFoundation.commonKey
import platform.AVFoundation.dataValue
import platform.AVFoundation.loadChapterMetadataGroupsBestMatchingPreferredLanguages
import platform.AVFoundation.metadata
import platform.AVFoundation.numberValue
import platform.AVFoundation.resourceLoader
import platform.AVFoundation.stringValue
import platform.CoreMedia.CMTimeGetSeconds
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSURL
import platform.Foundation.base64EncodedStringWithOptions
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSObject
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time
import platform.posix.QOS_CLASS_UTILITY
import platform.posix.mkfifo

/** I4d's probe: what AVFoundation gives for each format KJB lists, printed to CI's log. Not a test; it leaves before I4d is read. */
class MetadataProbeIosTest {
    private val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-probe-${Random.nextLong().toULong()}"
    private val player = fixture("first-44-mono.mp3").parent!!
    private val assets = player / "../../../../../app/src/androidTest/assets"

    private fun say(line: String) = println("PROBE $line")

    private fun made(name: String, bytes: ByteArray): Path = (folder / name).also { at ->
        FileSystem.SYSTEM.createDirectories(folder)
        FileSystem.SYSTEM.write(at) { write(bytes) }
    }

    private fun bytes(path: Path) = FileSystem.SYSTEM.read(path) { readByteArray() }

    private fun asset(path: Path) = AVURLAsset(uRL = NSURL.fileURLWithPath(path.toString()), options = null)

    /** Waits for [start]'s callback; false after [seconds]. */
    private fun waited(seconds: Int, start: (() -> Unit) -> Unit): Boolean {
        val done = dispatch_semaphore_create(0)
        start { dispatch_semaphore_signal(done) }
        return dispatch_semaphore_wait(done, dispatch_time(DISPATCH_TIME_NOW, seconds * 1_000_000_000L)) == 0L
    }

    private fun status(asset: AVAsset, key: String): String = memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        val status = asset.statusOfValueForKey(key, error.ptr)
        "$key=$status" + (error.value?.let { " (${it.domain} ${it.code})" } ?: "")
    }

    private fun shown(data: NSData) = "${data.length} bytes ${data.base64EncodedStringWithOptions(0u).take(24)}"

    private fun shown(item: AVMetadataItem) =
        "${item.identifier} common=${item.commonKey()} type=${item.dataType} string=${item.stringValue()?.take(60)} number=${item.numberValue()} data=${item.dataValue()?.let(::shown)} extra=${item.extraAttributes?.keys}"

    private fun probe(path: Path) {
        val from = TimeSource.Monotonic.markNow()
        val asset = asset(path)
        val told = waited(10) { asset.loadValuesAsynchronouslyForKeys(listOf("metadata", "duration"), it) }
        val took = from.elapsedNow()
        if (!told) {
            asset.cancelLoading()
            return say("FILE ${path.parent?.name}/${path.name} NOT TOLD after $took ${status(asset, "metadata")} ${status(asset, "duration")}")
        }
        say("FILE ${path.parent?.name}/${path.name} told=$told in $took ${status(asset, "metadata")} ${status(asset, "duration")} seconds=${CMTimeGetSeconds(asset.duration)}")
        say("  formats=${asset.availableMetadataFormats}")
        asset.metadata.filterIsInstance<AVMetadataItem>().forEach { say("  ${shown(it)} value=${it.value()?.let { value -> value::class.simpleName }} loaded=${it.statusOfValueForKey("value", null)}") }
        val exact = AVURLAsset(uRL = NSURL.fileURLWithPath(path.toString()), options = mapOf<Any?, Any?>(AVURLAssetPreferPreciseDurationAndTimingKey to true))
        val exactly = TimeSource.Monotonic.markNow()
        if (waited(10) { exact.loadValuesAsynchronouslyForKeys(listOf("duration"), it) }) say("  exact seconds=${CMTimeGetSeconds(exact.duration)} in ${exactly.elapsedNow()}") else exact.cancelLoading()
        var groups: List<*>? = null
        var failed: NSError? = null
        waited(10) { done ->
            asset.loadChapterMetadataGroupsBestMatchingPreferredLanguages(listOf("en")) { found, error ->
                groups = found
                failed = error
                done()
            }
        }
        say("  chapters=${groups?.size} error=${failed?.domain} ${failed?.code}")
        groups?.filterIsInstance<AVTimedMetadataGroup>()?.forEach { group ->
            val (start, length) = group.timeRange.useContents { listOf(start, duration).map { it.value.toDouble() / it.timescale } }
            say("    at $start for $length: " + group.items.filterIsInstance<AVMetadataItem>().joinToString { "${it.identifier} ${it.stringValue()}" })
        }
    }

    @Test
    fun `what iOS gives for each fixture`() {
        listOf(player, assets / "tags", assets / "books", assets / "books/folder-book").forEach { from ->
            FileSystem.SYSTEM.list(from).filter { it.name.substringAfterLast('.') in setOf("mp3", "m4a", "m4b", "flac", "ogg", "opus", "wav") }.forEach(::probe)
        }
    }

    @Test
    fun `what iOS gives for made and broken files`() {
        val mp3 = bytes(fixture("first-44-mono.mp3")).let { it.copyOfRange(20, it.size) }
        fun frame(id: String, encoding: Int, text: ByteArray) = Buffer().writeUtf8(id).writeInt(text.size + 1).writeShort(0).writeByte(encoding).write(text).readByteArray()
        fun latin(id: String, text: String) = frame(id, 0, ByteArray(text.length) { text[it].code.toByte() })
        val wide = Buffer().writeByte(0xFF).writeByte(0xFE).apply { "Rook \u0645\u0631\u062d\u0628\u0627".forEach { writeShortLe(it.code) } }.readByteArray()
        val body = latin("TIT2", "Caf\u00e9") + frame("TPE1", 1, wide) + latin("TPE2", "Wren") + latin("TALB", "Paper Lantern") + latin("TRCK", "3/12") + latin("TPOS", "1/2") +
            latin("TCON", "(17)") + latin("TYER", "1999") + latin("TDAT", "2512") + latin("TCOM", "Auk")
        val v23 = TagFixtures.id3v2(body)
        probe(made("made-v23.mp3", v23 + mp3))
        probe(made("made-genre-text.mp3", TagFixtures.id3v2(latin("TCON", "(17)Rock") + latin("TRCK", "03") + latin("TDRC", "2004-05-06"), version = 4) + mp3))
        probe(made("made-two-artists.mp3", TagFixtures.id3v2(latin("TPE1", "Wren\u0000Kit") + latin("TIT2", " ") + latin("TALB", ""), version = 4) + mp3))
        probe(made("made-v1.mp3", mp3 + TagFixtures.id3v1()))
        probe(made("made-mp3-in-m4a.m4a", v23 + mp3))
        probe(made("made-odd name #1 100%.mp3", v23 + mp3))
        val wave = bytes(fixture("first-48-mono.wav"))
        fun chunk(id: String, data: ByteArray) = Buffer().writeUtf8(id).writeIntLe(data.size).write(data).apply { if (data.size % 2 == 1) writeByte(0) }.readByteArray()
        fun riff(extra: ByteArray) = (wave + extra).let { all -> all.copyOfRange(0, 4) + Buffer().writeIntLe(all.size - 8).readByteArray() + all.copyOfRange(8, all.size) }
        probe(made("made-id3.wav", riff(chunk("id3 ", v23))))
        probe(made("made-info.wav", riff(chunk("LIST", "INFO".encodeToByteArray() + chunk("INAM", "Paper Lantern\u0000".encodeToByteArray()) + chunk("IART", "Kit\u0000".encodeToByteArray())))))
        fun part(id: String, data: ByteArray) = Buffer().writeUtf8(id).writeInt(data.size).write(data).apply { if (data.size % 2 == 1) writeByte(0) }.readByteArray()
        val samples = ByteArray(88_200)
        // One channel, 44,100 frames of 16 bits, 44.1 kHz as an 80-bit float.
        val common = Buffer().writeShort(1).writeInt(44_100).writeShort(16).writeShort(0x400E).writeInt(0xAC440000.toInt()).writeInt(0).readByteArray()
        fun aiff(vararg extra: ByteArray) = part("FORM", "AIFF".encodeToByteArray() + part("COMM", common) + extra.fold(ByteArray(0)) { all, one -> all + one } + part("SSND", ByteArray(8) + samples))
        probe(made("made-id3.aiff", aiff(part("ID3 ", v23))))
        probe(made("made-names.aif", aiff(part("NAME", "Paper Lantern".encodeToByteArray()), part("AUTH", "Kit".encodeToByteArray()))))
        probe(made("empty.mp3", ByteArray(0)))
        probe(made("noise.mp3", Random(1).nextBytes(20_000)))
        probe(made("noise.flac", Random(2).nextBytes(20_000)))
        probe(made("cut.m4a", bytes(fixture("first-44-mono.m4a")).copyOf(2_000)))
        probe(made("cut-tag.mp3", v23.copyOf(60)))
        probe(folder / "missing.mp3")
    }

    @Test
    fun `what a file that hangs does`() {
        FileSystem.SYSTEM.createDirectories(folder)
        val pipe = folder / "hangs.mp3"
        say("pipe made=${mkfifo(pipe.toString(), 0x180u)}")
        val asset = asset(pipe)
        val from = TimeSource.Monotonic.markNow()
        val done = dispatch_semaphore_create(0)
        asset.loadValuesAsynchronouslyForKeys(listOf("metadata", "duration")) {
            say("pipe handler after ${from.elapsedNow()} ${status(asset, "metadata")} ${status(asset, "duration")}")
            dispatch_semaphore_signal(done)
        }
        say("pipe call back after ${from.elapsedNow()}")
        val told = dispatch_semaphore_wait(done, dispatch_time(DISPATCH_TIME_NOW, 3_000_000_000L)) == 0L
        say("pipe told=$told ${status(asset, "metadata")}")
        asset.cancelLoading()
        say("pipe cancelled, back after ${from.elapsedNow()} ${status(asset, "metadata")}")
        if (!told) say("pipe told after cancel=${dispatch_semaphore_wait(done, dispatch_time(DISPATCH_TIME_NOW, 3_000_000_000L)) == 0L}")
        probe(fixture("first-44-mono.mp3"))
        val many = TimeSource.Monotonic.markNow()
        val tagged = List(100) { made("many-$it.mp3", bytes(assets / "tags/paper-comet-v23.mp3")) }
        tagged.forEach { path ->
            val one = asset(path)
            waited(10) { one.loadValuesAsynchronouslyForKeys(listOf("metadata", "duration"), it) }
            one.metadata.size
        }
        say("100 tagged mp3s one after another: ${many.elapsedNow()}")
        say("100 tagged mp3s at once: ${atOnce(tagged.map(::asset))}")
    }

    /** All of [assets] loading together: how many were told within 10 s, and when the last was. */
    private fun atOnce(assets: List<AVURLAsset>): String {
        val from = TimeSource.Monotonic.markNow()
        val done = dispatch_semaphore_create(0)
        assets.forEach { asset -> asset.loadValuesAsynchronouslyForKeys(listOf("metadata", "duration")) { dispatch_semaphore_signal(done) } }
        val limit = dispatch_time(DISPATCH_TIME_NOW, 10_000_000_000L)
        val told = assets.count { dispatch_semaphore_wait(done, limit) == 0L }
        return "$told of ${assets.size} told in ${from.elapsedNow()}"
    }

    /** A song whose bytes are asked for and never come: a certain hang, should a pipe fail at once instead. */
    private class Never : NSObject(), AVAssetResourceLoaderDelegateProtocol {
        override fun resourceLoader(resourceLoader: AVAssetResourceLoader, shouldWaitForLoadingOfRequestedResource: AVAssetResourceLoadingRequest): Boolean {
            println("PROBE never: asked for bytes")
            return true
        }
    }

    @Test
    fun `what songs beside files that hang do`() {
        val never = Never()
        for (count in listOf(1, 4, 20)) {
            val hanging = List(count) { index ->
                AVURLAsset(uRL = NSURL(string = "kjb-never://song/$count-$index.mp3"), options = null).also { it.resourceLoader.setDelegate(never, dispatch_get_global_queue(QOS_CLASS_UTILITY.toLong(), 0u)) }
            }
            val from = TimeSource.Monotonic.markNow()
            val told = dispatch_semaphore_create(0)
            hanging.forEach { asset -> asset.loadValuesAsynchronouslyForKeys(listOf("metadata", "duration")) { dispatch_semaphore_signal(told) } }
            say("never x$count: started in ${from.elapsedNow()}, ${status(hanging[0], "metadata")}")
            say("never x$count: ten real songs beside them: ${atOnce(List(10) { asset(assets / "tags/paper-comet-v23.mp3") })}")
            say("never x$count: a hang told within 3 s=${dispatch_semaphore_wait(told, dispatch_time(DISPATCH_TIME_NOW, 3_000_000_000L)) == 0L}")
            val cancelled = TimeSource.Monotonic.markNow()
            hanging.forEach { it.cancelLoading() }
            say("never x$count: cancel back in ${cancelled.elapsedNow()}")
            val limit = dispatch_time(DISPATCH_TIME_NOW, 3_000_000_000L)
            val after = hanging.count { dispatch_semaphore_wait(told, limit) == 0L }
            say("never x$count: $after told after cancel in ${cancelled.elapsedNow()}, ${status(hanging[0], "metadata")} ${status(hanging[0], "duration")}")
        }
        // An asset holds its delegate weakly.
        say("$never kept")
    }

    /** I4c's guard on the iPhone rests on this: Okio's native inflater ends a stream cut short without a word. */
    @Test
    fun `what Okio's inflater does with a stream cut short`() {
        val body = Random(6).nextBytes(20_000)
        val stream = Buffer().also { out -> DeflaterSink(out, Deflater()).use { it.write(Buffer().write(body), body.size.toLong()) } }.readByteArray()
        for (length in listOf(stream.size, stream.size - 1, stream.size - 4, stream.size - 5, 10_000, 2, 0)) {
            val out = Buffer()
            val ended = try {
                InflaterSource(Buffer().write(stream, 0, length), Inflater()).use { source -> while (source.read(out, 8 * 1024) != -1L) Unit }
                "quietly"
            } catch (e: IOException) {
                "with ${e::class.simpleName} ${e.message}"
            }
            say("inflate $length of ${stream.size}: ended $ended after ${out.size} of ${body.size} bytes")
        }
    }
}
