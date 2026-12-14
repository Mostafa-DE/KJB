package app.lyrify.sound

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import app.lyrify.ai.MixSource
import app.lyrify.ai.MoodExcerpts
import app.lyrify.ai.MoodMel
import app.lyrify.ai.Rates
import app.lyrify.ai.ResampleFrac
import app.lyrify.ai.channelMean
import app.lyrify.models.Download
import app.lyrify.models.ModelSpec
import app.lyrify.tags.PayloadHash
import app.lyrify.tags.fileSha256
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import kotlin.math.PI
import kotlin.math.sin

/**
 * The sound analysis's models and front end (KJB 4.2, items 136 and 137): what is downloaded and checked, and how a song
 * becomes its embedding and its valence and arousal. The models are stand-ins with no weights (src/test/resources/sound:
 * MusiCNN's and the head's are tools/mood-test/sound.py's `standins`, EffNet's the same made at EffNet's shape), so the
 * tests see how the tensors are laid out and read, as the md0 mood test checked them against sound.py.
 */
class SoundTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val env = OrtEnvironment.getEnvironment()

    private fun resource(name: String): File = File(checkNotNull(javaClass.getResource("/sound/$name")) { "missing $name" }.toURI())

    private fun session(name: String): OrtSession = env.createSession(resource(name).path, OrtSession.SessionOptions())

    /** The stand-in for each model file the analyser opens. */
    private fun standIn(file: String): OrtSession = session(
        when (file) {
            SoundModel.EFFNET.file -> "mood_standin_effnet.onnx"
            SoundModel.MUSICNN.file -> "mood_standin_musicnn.onnx"
            else -> "mood_standin_head.onnx"
        },
    )

    /** [seconds] of a 440 Hz tone on the left and a 660 Hz one on the right, at 44.1 kHz, read [chunk] frames at a time. */
    private class Tone(seconds: Double, private val chunk: Int = 1000) : MixSource {
        val frames = (seconds * Rates.MIX).toInt()
        private var at = 0
        var closed = false

        override val expectedFrames: Int = frames

        fun left(i: Int) = (0.4 * sin(2 * PI * 440 * i / Rates.MIX)).toFloat()

        fun right(i: Int) = (0.2 * sin(2 * PI * 660 * i / Rates.MIX)).toFloat()

        override fun read(left: FloatArray, right: FloatArray, offset: Int, count: Int): Int {
            val n = minOf(count, chunk, frames - at)
            for (i in 0 until n) {
                left[offset + i] = left(at + i)
                right[offset + i] = right(at + i)
            }
            at += n
            return n
        }

        override fun close() {
            closed = true
        }
    }

    // The models

    @Test
    fun `the four files are the official ones, pinned by size and SHA-256, under the release's address`() {
        val base = "https://github.com/someone/kjb/releases/download/v4.2.0"
        val specs = SoundModels.specs(base)
        assertEquals(
            listOf(
                Triple("discogs-effnet-bsdynamic-1.onnx", 18_027_718L, "a280825b334797cf677939db8cd5762c0392aedd0ca6415dbc1cd083f045e43c"),
                Triple("msd-musicnn-1.onnx", 3_168_334L, "49668ffec47e52e94b96f45930bb46a28a1368d4bdfb5c05378fa834aca616e1"),
                Triple("deam-msd-musicnn-2.onnx", 82_032L, "2cb8f33f188d73fcb651f7c065b049959166c7852f454a59c13e66fe2c092bde"),
                Triple("emomusic-msd-musicnn-2.onnx", 82_012L, "f9e6ac891f07c30d8b8d53b93a760f9bd0c7c45686241b5a4386ce34cda66407"),
            ),
            specs.map { Triple(it.name, it.bytes, it.sha256) },
        )
        specs.forEach { assertEquals("$base/${it.name}", it.url) }
        // About 21 MB in all.
        assertEquals(21_360_096L, specs.sumOf { it.bytes })
    }

    /** A server that answers every request with [bytes] bytes of zeros: the right size, not the right file. */
    internal class Zeros(uri: URI, private val bytes: Long) : HttpURLConnection(uri.toURL()) {
        override fun getResponseCode(): Int = HTTP_OK

        override fun getHeaderField(name: String?): String? = null

        override fun getContentLengthLong(): Long = bytes

        override fun getInputStream(): InputStream = object : InputStream() {
            var left = bytes

            override fun read(): Int = if (left-- > 0) 0 else -1

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left <= 0) return -1
                val n = minOf(len.toLong(), left).toInt()
                b.fill(0, off, off + n)
                left -= n
                return n
            }
        }

        override fun disconnect() = Unit

        override fun usingProxy(): Boolean = false

        override fun connect() = Unit
    }

    @Test
    fun `the SHA-256 the download checks is the one read-along checks a model that did not load against`() = runBlocking {
        val folder = tmp.newFolder("models")
        val zeros = tmp.newFile("zeros").apply { writeBytes(ByteArray(1_000)) }
        val spec = ModelSpec("model.onnx", "https://github.com/someone/kjb/releases/download/v4.2.0/model.onnx", PayloadHash.fileSha256(zeros.toPath()), 1_000)
        val end = SoundModels.download(folder, listOf(spec), open = { uri -> Zeros(uri, 1_000) })

        assertEquals(end.toString(), Download.Done, end)
        assertEquals(spec.sha256, PayloadHash.fileSha256(File(folder, spec.name).toPath()))
    }

    @Test
    fun `a file that is not the pinned one is deleted, and the models are not ready`() = runBlocking {
        val folder = tmp.newFolder("models")
        val specs = SoundModels.specs("https://github.com/someone/kjb/releases/download/v4.2.0")
        val end = SoundModels.download(folder, specs, open = { uri -> Zeros(uri, specs.first { uri.path.endsWith(it.name) }.bytes) })
        assertTrue(end.toString(), end is Download.Failed)
        assertFalse(SoundModels.ready(folder, specs))
        assertEquals(emptyList<String>(), folder.list().orEmpty().toList())
    }

    @Test
    fun `models come only from GitHub's releases, a test build's address too`() = runBlocking {
        val folder = tmp.newFolder("models")
        val elsewhere = SoundModels.specs("https://example.com/models")
        var asked = 0
        val end = SoundModels.download(folder, elsewhere, open = { uri ->
            asked++
            Zeros(uri, 1)
        })
        assertTrue(end.toString(), end is Download.Failed)
        assertEquals(0, asked)
        assertFalse(SoundModels.ready(folder, elsewhere))
    }

    // The front end

    @Test
    fun `a song becomes the mean of its two channels at 16 kHz, as sound_py's mono16`() {
        val tone = Tone(2.5)
        val expected = ResampleFrac(Rates.MIX, MoodExcerpts.SR).resample(FloatArray(tone.frames) { channelMean(tone.left(it), tone.right(it)) })
        val mono = mono16(tone)
        assertEquals(expected.size, mono.size)
        assertArrayEquals(expected, mono.data.copyOf(mono.size), 1e-6f)
    }

    @Test
    fun `the embedder feeds patch p from frame p x hop and keeps every patch's output`() {
        val frames = 187 + 93 * 4 + 50 // five patches, 50 frames left over
        val mel = FloatArray(frames * 96) { it.toFloat() }
        // The stand-in's embedding is the first 200 values of its patch: patch p starts at frame 93 p.
        val expected = FloatArray(5 * 200) { (it / 200 * 93 * 96 + it % 200).toFloat() }
        SoundEmbedder(SoundModel.MUSICNN, session("mood_standin_musicnn.onnx")).use { assertArrayEquals(expected, it.embed(mel, frames), 0f) }
        val effnet = 128 + 62 * 2
        SoundEmbedder(SoundModel.EFFNET, session("mood_standin_effnet.onnx")).use { embedder ->
            val out = embedder.embed(FloatArray(effnet * 96) { it.toFloat() }, effnet)
            assertEquals(3 * 1280, out.size)
            assertEquals((2 * 62 * 96).toFloat(), out[2 * 1280], 0f)
        }
    }

    @Test
    fun `the heads give DEAM's and emoMusic's valence and arousal, each averaged over the patches`() {
        // Two patches' embeddings: 0..199 and 200..399; the stand-in gives (mean, max) per patch, as (valence, arousal).
        val embeddings = FloatArray(400) { it.toFloat() }
        SoundHeads(SoundHead.entries.associateWith { session("mood_standin_head.onnx") }).use { heads ->
            val valence = (99.5f + 299.5f) / 2
            val arousal = (199f + 399f) / 2
            assertArrayEquals(floatArrayOf(valence, arousal, valence, arousal), heads.of(embeddings, 2), 1e-4f)
        }
    }

    @Test
    fun `a song gets its backbone's embedding, the mean of its excerpts' means, and four mood values`() {
        for (model in SoundModel.entries) {
            SoundAnalyser(model, ::standIn).use { analyser ->
                val tone = Tone(60.0)
                val song = checkNotNull(analyser.analyse(tone))
                assertEquals(model.dim, song.embedding.size)
                assertEquals(4, song.av.size)
                // Three excerpts of 15 s: each gives MusiCNN's mean, so the heads' arousal (the stand-in's max) is above its valence (the mean).
                assertTrue(song.av[1] >= song.av[0])
                // By hand: the mean over the three excerpts of each excerpt's mean patch.
                val mono = mono16(Tone(60.0))
                val mel = MoodMel()
                val means = MoodExcerpts.of(mono.size).map { (start, length) ->
                    val m = mel.compute(mono.data, start, length)
                    val frames = mel.frames(length)
                    val count = MoodMel.patchCount(frames, model.patch, model.hop)
                    FloatArray(model.dim) { d -> (0 until count).map { p -> m[p * model.hop * MoodMel.BANDS + d] }.average().toFloat() }
                }
                val expected = FloatArray(model.dim) { d -> means.map { it[d] }.average().toFloat() }
                assertArrayEquals(model.name, expected, song.embedding, 1e-3f)
                assertTrue(tone.closed)
            }
        }
    }

    @Test
    fun `once a run moves to MusiCNN alone, EffNet is closed at once and not asked for again`() {
        val opened = mutableMapOf<String, OrtSession>()
        SoundAnalyser(SoundModel.EFFNET) { file -> standIn(file).also { opened[file] = it } }.use { analyser ->
            assertEquals(SoundModel.MUSICNN.dim, checkNotNull(analyser.analyse(Tone(60.0), SoundModel.MUSICNN)).embedding.size)
            // A closed session refuses to run before it looks at its inputs.
            assertThrows(IllegalStateException::class.java) { opened.getValue(SoundModel.EFFNET.file).run(emptyMap()) }
            assertThrows(IllegalStateException::class.java) { analyser.analyse(Tone(60.0), SoundModel.EFFNET) }
            assertEquals(SoundModel.MUSICNN.dim, checkNotNull(analyser.analyse(Tone(60.0), SoundModel.MUSICNN)).embedding.size)
        }
    }

    @Test
    fun `a song shorter than 3_1 s gives nothing`() {
        SoundAnalyser(SoundModel.MUSICNN, ::standIn).use { assertNull(it.analyse(Tone(2.9))) }
    }
}
