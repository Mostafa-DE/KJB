package app.lyrify.huddle

import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/**
 * Song file records and parts, held to SongFilesTest's goldens from before the move to shared (T-A6b-1), so an iPhone
 * seals what an Android opens and the other way round.
 */
class FileSealTest {
    private val key = ByteArray(32) { it.toByte() }

    @Test
    fun `records and parts seal byte for byte as before the move to shared (T-A6b-1)`() {
        fun sha(bytes: ByteArray) = bytes.toByteString().sha256().hex()
        val bytes = Random(61).nextBytes(2 * Messages.FILE_PART_BYTES.toInt() + 70_000)
        fun record(index: Int) = bytes.copyOfRange(index * FileSeal.RECORD_BYTES, minOf(bytes.size, (index + 1) * FileSeal.RECORD_BYTES))
        assertEquals(34, FileSeal.records(bytes.size.toLong()))
        assertEquals(4_464, FileSeal.length(bytes.size.toLong(), 33))
        assertEquals(FileSeal.SEALED_RECORD_BYTES.toLong(), FileSeal.offset(17))
        assertEquals("c2ea9bbc429a394d3635fd21d3f207beffe8ddd68c45fa373e8a22ac22ffc221", sha(FileSeal.seal(key, 0, last = false, record(0))))
        assertEquals("12c4460693e432b1817a61864c7f680e95c45bed9fe38e65f778b446f02ba73c", sha(FileSeal.seal(key, 17, last = false, record(17))))
        assertEquals("387f6e89df839e76ffb493aba892ea7a8496fa9ea12aabdcd1e4db8f4e05272c", sha(FileSeal.seal(key, 33, last = true, record(33))))
        assertEquals("f9c3a148c86daff5c180761e6509eda2fea981", FileSeal.seal(key, 5, last = true, "abc".encodeToByteArray()).toByteString().hex())
        // Each part is kept by the SHA-256 of its plain bytes.
        val song = SongBytes { offset, into -> bytes.copyInto(into, 0, offset.toInt(), offset.toInt() + into.size) }
        assertEquals(
            listOf("HAOPDlMbGrJUGxvcxaPa1dQFDnisrX3LvF2MlJzAhKA", "V7JSyv0ygw7dV3Xe3ahXagPeGMIjaIMSsp9hgg1usCs", "hqBveny7p5nWRjzUbB1KYbokG7HngMSiDvI4OKhRkN8"),
            (0..2).map { sealPart(song, key, bytes.size.toLong(), it).first },
        )
    }
}
