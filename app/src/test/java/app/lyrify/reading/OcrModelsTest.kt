package app.lyrify.reading

import app.lyrify.models.Download
import app.lyrify.sound.SoundTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

/** 6.1's files: the converted models and dictionaries, pinned, from KJB's GitHub release only, as the sound analysis's. */
class OcrModelsTest {
    @get:Rule
    val tmp = TemporaryFolder()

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
