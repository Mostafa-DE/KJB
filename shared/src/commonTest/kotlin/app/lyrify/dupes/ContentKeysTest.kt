package app.lyrify.dupes

import app.lyrify.huddle.SongBytes
import app.lyrify.tags.PayloadHash
import app.lyrify.tags.TagFixtures
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.SYSTEM
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The keys friends match songs by (design 5.8), held to ContentHasherTest's goldens from before the move to shared
 * (T-A6b-2), so the iPhone makes the same ones. Made-up files only (TagFixtures).
 */
class ContentKeysTest {
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-keys-${Random.nextLong().toULong()}").also { FileSystem.SYSTEM.createDirectories(it) }

    @AfterTest
    fun deleteFolder() = FileSystem.SYSTEM.deleteRecursively(folder)

    private val edges = TagFixtures.edges()

    private fun bytes(name: String): SongBytes = SongBytes { offset, into -> edges.getValue(name).copyInto(into, 0, offset.toInt(), offset.toInt() + into.size) }

    private fun size(name: String): Long = edges.getValue(name).size.toLong()

    @Test
    fun `the first and last slices are the whole file up to two slices`() {
        val keys = ContentKeys(sliceBytes = 1_000)
        assertTrue(keys.partialIsWhole(2_000))
        assertFalse(keys.partialIsWhole(2_001))
        assertFalse(keys.needsFull(2_000))
        assertTrue(keys.needsFull(2_001))
        assertTrue(ContentKeys().partialIsWhole(2L * 1024 * 1024))
        assertTrue(ContentKeys().needsFull(2L * 1024 * 1024 + 1))
    }

    @Test
    fun `a file with no payload keys by its bytes as before the move to shared (T-A6b-2)`() = runTest {
        val small = ContentKeys(sliceBytes = 1_000)
        val keys = listOf("fragmented.m4a", "notes.wav").associateWith { name ->
            // Under the real slice every fixture is read whole, so its first look is already its full key.
            assertEquals(ContentKeys().full(size(name), bytes(name)), ContentKeys().partial(size(name), bytes(name)))
            listOf(ContentKeys().full(size(name), bytes(name)), small.partial(size(name), bytes(name)))
        }
        assertEquals(
            mapOf(
                "fragmented.m4a" to listOf("bytes:3285:1eded7084029d9e154d0549e55068cb61db485364aa5dd459b5cf7996c15f99b", "bytes:3285:3be984bf5932de11a26347691484893aef95ff044e1ec2a75c7a320ac5226fe0"),
                "notes.wav" to listOf("bytes:5000:29f5a9276c390d0b792e9e705147ad3f9db9466f64030c3ef07ac0869b10e6ac", "bytes:5000:c3301b0f30e79faec98ca17842aea7fa6150f7c4c314431c6666dbf8126bc0bc"),
            ),
            keys,
        )
        assertEquals("bytes:7397:b492409ceb53866d68eb8bff25a02367e1239972c2c10e2f09dcbe84647d0476", ContentKeys().full(size("two-streams.ogg"), bytes("two-streams.ogg")))
    }

    @Test
    fun `a song with a payload keys by its audio as before the move to shared (T-A6b-2)`() {
        val keys = ContentKeys()
        val hashed = edges.mapValues { (name, bytes) ->
            val path = (folder / name).also { FileSystem.SYSTEM.write(it) { write(bytes) } }
            listOf(PayloadHash.of(path)?.let { keys.audio(it.format, it.sha256) }, PayloadHash.slice(path, 1_000)?.let { keys.audio(it.format, it.sha256) })
        }
        assertEquals(
            mapOf(
                "id3.mp3" to listOf("audio:MP3:f768af51942150af3675725a10b50f186c48b19a5336688e29b3f14524c8ff12", "audio:MP3:12004e5102a20abe26fbc8667b8fcfda945383a232baf7668585e97c4d758f8d"),
                "unsync.mp3" to listOf("audio:MP3:f768af51942150af3675725a10b50f186c48b19a5336688e29b3f14524c8ff12", "audio:MP3:12004e5102a20abe26fbc8667b8fcfda945383a232baf7668585e97c4d758f8d"),
                "ape.mp3" to listOf("audio:MP3:f768af51942150af3675725a10b50f186c48b19a5336688e29b3f14524c8ff12", "audio:MP3:12004e5102a20abe26fbc8667b8fcfda945383a232baf7668585e97c4d758f8d"),
                "two-mdat.m4a" to listOf("audio:M4A:bebccb6ab29311510cd6762fbc055f3efe87dc6dd6b4ac6ba74b4d87c166b551", "audio:M4A:ef397da0e72f83950a788ab9a9a8037c635129cdaa314923f2fba7b768a0954c"),
                "co64.m4a" to listOf("audio:M4A:c4f9a9709b8dd4b03f4811efa4949b92b4d5c97cbf53e7bd9e3baf54b027741a", "audio:M4A:ef397da0e72f83950a788ab9a9a8037c635129cdaa314923f2fba7b768a0954c"),
                "fragmented.m4a" to listOf(null, null),
                "id3.flac" to listOf("audio:FLAC:1d0b4f79144f91a28fdcd627625271b2185a73b36ca4210b36068d5ed4222b3d", "audio:FLAC:f1422b1f55c148c2580c75ba5275ea25fc2ebc16c47cd03a9ea146452a8bfa45"),
                "vorbis.ogg" to listOf("audio:OGG_VORBIS:94b4e139c4b07c802c47da00e6755d96ef0afbbe059cafb9779b5da82f1f0cc5", "audio:OGG_VORBIS:77d471fdc0380c572207173fe11a5587c928bb9ead0892bf41a738a4dec75eb2"),
                "opus.opus" to listOf("audio:OPUS:94b4e139c4b07c802c47da00e6755d96ef0afbbe059cafb9779b5da82f1f0cc5", "audio:OPUS:77d471fdc0380c572207173fe11a5587c928bb9ead0892bf41a738a4dec75eb2"),
                "two-streams.ogg" to listOf(null, "audio:OGG_VORBIS:77d471fdc0380c572207173fe11a5587c928bb9ead0892bf41a738a4dec75eb2"),
                "notes.wav" to listOf(null, null),
            ),
            hashed,
        )
    }
}
