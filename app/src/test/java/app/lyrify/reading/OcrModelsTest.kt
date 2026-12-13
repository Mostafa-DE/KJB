package app.lyrify.reading

import app.lyrify.models.Download
import app.lyrify.sound.SoundTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/**
 * 6.1's files: the converted models and dictionaries, pinned, from KJB's GitHub release only, as the sound analysis's;
 * and design C's Arabic set: asked for only where Nuqta can run, removed and replaced only after any read has stopped.
 */
class OcrModelsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val base = "https://github.com/someone/kjb/releases/download/v4.7.0"

    @Test
    fun `the five files are the converted ones, pinned by size and SHA-256, under the release's address`() {
        val base = "https://github.com/someone/kjb/releases/download/v4.7.0"
        val specs = OcrModels.specs(base)
        assertEquals(
            listOf(
                Triple("PP-OCRv5_mobile_det.onnx", 4_766_440L, "6bdf743af375b13fbbeeb47a91a40063af5bfb7a7f197f6df8cb990dc827e5d6"),
                Triple("arabic_PP-OCRv5_mobile_rec.onnx", 8_001_229L, "f31fc20d7437a026e389a264324f344a7ffc677beccb5947f133fe6bf4544d64"),
                Triple("arabic_PP-OCRv5_mobile_rec.txt", 2_369L, "7f92f7dbb9b75a4787a83bfb4f6d14a8ab515525130c9d40a9036f61cf6999e9"),
                Triple("latin_PP-OCRv5_mobile_rec.onnx", 8_044_305L, "46449fd0606cd07d856744703211ea6826e4642d4c803d91167c53cde01d3b94"),
                Triple("latin_PP-OCRv5_mobile_rec.txt", 2_616L, "ccbcc45730b3fbbd9050c5bc74db6a99067141ef1035e3d14889a84a6b9b1aff"),
            ),
            specs.map { Triple(it.name, it.bytes, it.sha256) },
        )
        specs.forEach { assertEquals("$base/${it.name}", it.url) }
        // "Download 21 MB": 20.8 MB, the row's 20.6 MB of weights and the graphs paddle2onnx writes.
        assertEquals(20_816_959L, OcrModels.BYTES)
    }

    @Test
    fun `each dictionary decodes to the classes ocr_py read with, and is the pinned file`() {
        val chars = Replay("mixed-r0").chars
        OcrModels.RECOGNIZERS.forEachIndexed { which, name ->
            val bytes = checkNotNull(javaClass.getResource("/reading/ocr/$name.txt")).readBytes()
            assertEquals(OcrModels.specs("https://github.com/x/y/releases/download/v1").first { it.name == "$name.txt" }.sha256, MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
            assertEquals(chars[which], OcrNets.classes(bytes.decodeToString()))
        }
    }

    @Test
    fun `a file that is not the pinned one is deleted, and the models are not ready`() = runBlocking {
        val folder = tmp.newFolder("models")
        val specs = OcrModels.specs("https://github.com/someone/kjb/releases/download/v4.7.0")
        val end = OcrModels.download(folder, specs, open = { uri -> SoundTest.Zeros(uri, specs.first { uri.path.endsWith(it.name) }.bytes) })
        assertTrue(end.toString(), end is Download.Failed)
        assertFalse(OcrModels.ready(folder, specs))
        assertEquals(emptyList<String>(), folder.list().orEmpty().toList())
    }

    @Test
    fun `the Arabic set is Nuqta's model and projector, pinned by size and SHA-256, under the release's address`() {
        val specs = OcrModels.arabic(base).specs
        assertEquals(
            listOf(
                Triple("nuqta-ocr-0.8b-Q4_K_M.gguf", 559_595_520L, "e68f6da1531330fa499e30f4b8d240936299ee6e1e2865dd01aa8ec482960f07"),
                Triple("nuqta-ocr-0.8b-mmproj-f16.gguf", 204_986_688L, "ca24aaf3a572147676411ba661f754eeadb66aa1daf8d133dc001e556370ed41"),
            ),
            specs.map { Triple(it.name, it.bytes, it.sha256) },
        )
        specs.forEach { assertEquals("$base/${it.name}", it.url) }
        assertEquals(764_582_208L, OcrModels.ARABIC_BYTES)
    }

    @Test
    fun `the Arabic set is asked for only where Nuqta can run, from the floor up, and not after a no, which the settings pass by`() {
        assertEquals(5_500_000_000L, OcrModels.RAM_FLOOR)
        assertTrue(OcrModels.asks(supported = true, totalMem = OcrModels.RAM_FLOOR, declined = false))
        assertFalse(OcrModels.asks(supported = true, totalMem = OcrModels.RAM_FLOOR - 1, declined = false))
        assertFalse(OcrModels.asks(supported = false, totalMem = Long.MAX_VALUE, declined = false))
        assertFalse(OcrModels.asks(supported = true, totalMem = Long.MAX_VALUE, declined = true))
        // The Books settings offer the download on what the phone can run alone.
        assertTrue(OcrModels.canRun(supported = true, totalMem = OcrModels.RAM_FLOOR))
        assertFalse(OcrModels.canRun(supported = false, totalMem = Long.MAX_VALUE))
    }

    @Test
    fun `an Arabic file the server sends at the wrong size is deleted with its part`() = runBlocking {
        val folder = tmp.newFolder("models")
        val specs = OcrModels.arabic(base).specs
        File(folder, specs[0].name + ".part").writeBytes(ByteArray(5))
        val end = OcrModels.download(folder, specs, open = { uri -> SoundTest.Zeros(uri, 10) })
        assertTrue(end.toString(), end is Download.Failed)
        assertFalse(OcrModels.ready(folder, specs))
        assertEquals(emptyList<String>(), folder.list().orEmpty().toList())
    }

    @Test
    fun `removing the Arabic set stops any read and frees the model before a file goes, and leaves PP's files`() {
        val folder = tmp.newFolder("models")
        val set = OcrModels.arabic(base)
        val files = set.specs.map { File(folder, it.name) } + File(folder, set.model.name + ".part")
        files.forEach { it.writeBytes(ByteArray(4)) }
        val pp = File(folder, OcrModels.specs(base)[0].name).apply { writeBytes(ByteArray(3)) }
        val stops = mutableListOf<List<File>>()
        assertTrue(OcrModels.remove(folder, set) { stops += files.filterNot { it.exists() } })
        assertEquals("files gone before the stop returned", listOf(emptyList<File>()), stops)
        assertEquals(emptyList<File>(), files.filter { it.exists() })
        assertTrue(pp.exists())
    }

    @Test
    fun `a newly pinned set deletes nothing until it is verified in place, then stops, frees and deletes the old files`() = runBlocking {
        val folder = tmp.newFolder("models")
        val old = OcrModels.arabic(base)
        val new = OcrModels.NuqtaSet(old.model.copy(name = "next-${old.model.name}", sha256 = "0".repeat(64), bytes = 4), old.projector.copy(name = "next-${old.projector.name}", sha256 = "0".repeat(64), bytes = 4))
        val oldFiles = old.specs.map { File(folder, it.name).apply { writeBytes(ByteArray(4)) } }
        val calls = mutableListOf<String>()
        val stop = { calls += "stop with old ${oldFiles.count { it.exists() }} new ${new.specs.count { File(folder, it.name).length() == 4L }}" }
        assertTrue(OcrModels.replace(folder, old, new, stop) { Download.Failed("x") } is Download.Failed)
        // Done, but not in place: not verified, a failure for the caller, logged.
        val logs = mutableListOf<String>()
        assertTrue(OcrModels.replace(folder, old, new, stop, log = { logs += it }) { Download.Done } is Download.Failed)
        assertEquals(1, logs.size)
        assertEquals(emptyList<String>(), calls)
        assertEquals(oldFiles, oldFiles.filter { it.exists() })
        val end = OcrModels.replace(folder, old, new, stop) {
            calls += "download with old ${oldFiles.count { it.exists() }}"
            new.specs.forEach { File(folder, it.name).writeBytes(ByteArray(4)) }
            Download.Done
        }
        assertEquals(Download.Done, end)
        assertEquals(listOf("download with old 2", "stop with old 2 new 2"), calls)
        assertEquals(emptyList<File>(), oldFiles.filter { it.exists() })
        assertTrue(OcrModels.ready(folder, new.specs))
    }

    @Test
    fun `a newly pinned set that reuses an installed file's name is refused, logged, and changes nothing`() = runBlocking {
        val folder = tmp.newFolder("models")
        val old = OcrModels.arabic(base)
        val new = OcrModels.NuqtaSet(old.model.copy(sha256 = "0".repeat(64)), old.projector.copy(name = "next-${old.projector.name}", bytes = 4))
        val oldFiles = old.specs.map { File(folder, it.name).apply { writeBytes(ByteArray(4)) } }
        val calls = mutableListOf<String>()
        val logs = mutableListOf<String>()
        val end = OcrModels.replace(folder, old, new, { calls += "stop" }, log = { logs += it }) {
            calls += "download"
            Download.Done
        }
        assertTrue(end.toString(), end is Download.Failed)
        assertEquals(emptyList<String>(), calls)
        assertTrue(logs.toString(), logs.size == 1 && old.model.name in logs.single())
        assertEquals(listOf(4L, 4L), oldFiles.map { it.length() })
        assertEquals(listOf(old.model.name, old.projector.name), folder.list().orEmpty().sorted())
    }

    @Test
    fun `a newly pinned set that reuses a name of PP's files beside it is refused, logged, and changes nothing`() = runBlocking {
        val folder = tmp.newFolder("models")
        val old = OcrModels.arabic(base)
        val pp = OcrModels.release[1]
        val new = OcrModels.NuqtaSet(old.model.copy(name = pp.name, sha256 = "0".repeat(64)), old.projector.copy(name = "next-${old.projector.name}", bytes = 4))
        val ppFile = File(folder, pp.name).apply { writeBytes(ByteArray(3)) }
        val calls = mutableListOf<String>()
        val logs = mutableListOf<String>()
        val end = OcrModels.replace(folder, old, new, { calls += "stop" }, log = { logs += it }) {
            calls += "download"
            Download.Done
        }
        assertTrue(end.toString(), end is Download.Failed)
        assertEquals(emptyList<String>(), calls)
        assertTrue(logs.toString(), logs.size == 1 && pp.name in logs.single())
        assertEquals(3L, ppFile.length())
    }

    @Test
    fun `old files that will not delete after a replacement are logged`() = runBlocking {
        val folder = tmp.newFolder("models")
        val old = OcrModels.arabic(base)
        val new = OcrModels.NuqtaSet(old.model.copy(name = "next-${old.model.name}", sha256 = "0".repeat(64), bytes = 4), old.projector.copy(name = "next-${old.projector.name}", sha256 = "0".repeat(64), bytes = 4))
        val oldFiles = old.specs.map { File(folder, it.name).apply { writeBytes(ByteArray(4)) } }
        val logs = mutableListOf<String>()
        try {
            val end = OcrModels.replace(folder, old, new, {}, log = { logs += it }) {
                new.specs.forEach { File(folder, it.name).writeBytes(ByteArray(4)) }
                // A folder that cannot be written keeps its files; root writes it anyway, so the row skips there.
                assumeTrue(folder.setWritable(false) && !folder.canWrite())
                Download.Done
            }
            assertEquals(Download.Done, end)
            assertEquals(1, logs.size)
            assertEquals(oldFiles, oldFiles.filter { it.exists() })
        } finally {
            folder.setWritable(true)
        }
    }

    @Test
    fun `an Arabic file the server sends at the right size but not the pinned one is deleted with its part`() = runBlocking {
        val folder = tmp.newFolder("models")
        val specs = OcrModels.arabic(base).specs
        val end = OcrModels.download(folder, specs, open = { uri -> SoundTest.Zeros(uri, specs.first { uri.path.endsWith(it.name) }.bytes) })
        assertTrue(end.toString(), end is Download.Failed)
        assertFalse(OcrModels.ready(folder, specs))
        assertEquals(emptyList<String>(), folder.list().orEmpty().toList())
    }

    @Test
    fun `models come only from GitHub's releases, a test build's address too`() = runBlocking {
        val folder = tmp.newFolder("models")
        val elsewhere = OcrModels.specs("https://example.com/models")
        var asked = 0
        val end = OcrModels.download(folder, elsewhere, open = { uri ->
            asked++
            SoundTest.Zeros(uri, 1)
        })
        assertTrue(end.toString(), end is Download.Failed)
        assertEquals(0, asked)
        assertFalse(OcrModels.ready(folder, elsewhere))
    }
}
