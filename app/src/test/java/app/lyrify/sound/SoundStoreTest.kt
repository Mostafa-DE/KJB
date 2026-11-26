package app.lyrify.sound

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

/** What the sound analysis keeps per song: 64 PCA dimensions as int8, the four mood values, and the file they are in. */
class SoundStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun cosine(a: FloatArray, b: FloatArray): Double {
        var ab = 0.0
        var aa = 0.0
        var bb = 0.0
        for (i in a.indices) {
            ab += a[i].toDouble() * b[i]
            aa += a[i].toDouble() * a[i]
            bb += b[i].toDouble() * b[i]
        }
        return ab / sqrt(aa * bb)
    }

    /** [n] rows of [dim] values: a mean, plus a mix of [rank] directions, plus a little noise. */
    private fun lowRank(n: Int, dim: Int, rank: Int, random: Random = Random(5)): List<FloatArray> {
        val mean = FloatArray(dim) { random.nextFloat() * 3 }
        val directions = List(rank) { FloatArray(dim) { random.nextFloat() * 2 - 1 } }
        return List(n) {
            val weights = DoubleArray(rank) { (random.nextDouble() * 2 - 1) * (rank - it) }
            FloatArray(dim) { d -> mean[d] + directions.indices.sumOf { weights[it] * directions[it][d] }.toFloat() + (random.nextFloat() - 0.5f) * 1e-4f }
        }
    }

    @Test
    fun `int8 keeps a vector to half a step, and its direction`() {
        val random = Random(1)
        val values = FloatArray(64) { (random.nextFloat() * 2 - 1) * 7 }
        val stored = Int8.of(values)
        assertEquals(64, stored.code.size)
        assertEquals(values.maxOf { abs(it) } / 127, stored.scale, 1e-6f)
        val back = stored.values()
        values.indices.forEach { assertEquals(values[it], back[it], stored.scale / 2 + 1e-6f) }
        assertTrue(cosine(values, back) > 0.9999)
        // All zeros stays zeros.
        assertArrayEquals(FloatArray(4), Int8.of(FloatArray(4)).values(), 0f)
    }

    @Test
    fun `projected on the basis, songs are as alike as they are around their mean`() {
        val rows = lowRank(300, 1280, 20)
        val pca = Pca.fit(rows)
        assertEquals(Pca.DIMS, pca.components.size)
        pca.components.forEach { assertEquals(1280, it.size) }
        // Orthonormal components.
        for (i in 0 until 5) for (j in 0 until 5) assertEquals(if (i == j) 1.0 else 0.0, pca.components[i].indices.sumOf { pca.components[i][it].toDouble() * pca.components[j][it] }, 1e-3)
        val centred = rows.map { row -> FloatArray(row.size) { row[it] - pca.mean[it] } }
        for ((a, b) in listOf(0 to 1, 2 to 3, 10 to 200, 7 to 7)) {
            assertEquals("$a, $b", cosine(centred[a], centred[b]), cosine(pca.project(rows[a]), pca.project(rows[b])), 1e-3)
        }
        // A new song from the same sound is projected the same way.
        val fresh = lowRank(301, 1280, 20).last()
        assertEquals(64, pca.project(fresh).size)
    }

    @Test
    fun `a basis from fewer songs than dimensions still projects (MusiCNN's 200 and few songs)`() {
        val rows = lowRank(10, 200, 3)
        val pca = Pca.fit(rows)
        assertEquals(Pca.DIMS, pca.components.size)
        val centred = rows.map { row -> FloatArray(row.size) { row[it] - pca.mean[it] } }
        assertEquals(cosine(centred[0], centred[1]), cosine(pca.project(rows[0]), pca.project(rows[1])), 1e-3)
    }

    private fun data(): SoundData {
        val pca = Pca.fit(lowRank(40, 200, 4))
        val coded = Int8.of(pca.project(lowRank(41, 200, 4).last()))
        return SoundData(
            model = SoundModel.MUSICNN,
            speedMs = listOf(3_400, 3_900),
            speedChecked = true,
            basis = pca,
            songs = mapOf(
                "/storage/emulated/0/Music/Harbour Glass/01 Paper Lantern.mp3" to SongSound(1_700_000_000_000, 4_000_000, coded.code, coded.scale, av = floatArrayOf(5.1f, 4.2f, 0.3f, -0.2f)),
                "/storage/emulated/0/Music/Harbour Glass/02 Salt Road.mp3" to SongSound(null, 3_000_000),
                "/storage/emulated/0/Music/Kit Calloway/Tide.flac" to SongSound(1_700_000_000_001, 9_000_000, raw = FloatArray(200) { it * 0.5f }, av = floatArrayOf(1f, 2f, 3f, 4f)),
            ),
        )
    }

    @Test
    fun `the file keeps everything as it was written`() {
        val file = tmp.root.resolve("sound/sound.bin")
        val store = SoundStore(file) {}
        val data = data()
        assertTrue(store.write(data))
        val back = store.read()
        assertEquals(data.model, back.model)
        assertEquals(data.speedMs, back.speedMs)
        assertEquals(data.speedChecked, back.speedChecked)
        assertArrayEquals(data.basis!!.mean, back.basis!!.mean, 0f)
        data.basis!!.components.indices.forEach { assertArrayEquals(data.basis!!.components[it], back.basis!!.components[it], 0f) }
        assertEquals(data.songs.keys, back.songs.keys)
        data.songs.forEach { (path, song) ->
            val read = back.songs.getValue(path)
            assertEquals(song.modifiedAt, read.modifiedAt)
            assertEquals(song.bytes, read.bytes)
            assertEquals(song.code?.toList(), read.code?.toList())
            assertEquals(song.scale, read.scale, 0f)
            assertEquals(song.raw?.toList(), read.raw?.toList())
            assertEquals(song.av?.toList(), read.av?.toList())
        }
        // Written whole or not at all: nothing beside it.
        assertEquals(listOf("sound.bin"), file.parentFile.list()!!.toList())
    }

    @Test
    fun `a song analysed takes about a hundred bytes and its path`() {
        val file = tmp.root.resolve("sound.bin")
        val pca = Pca.fit(lowRank(70, 200, 4))
        val empty = SoundData(basis = pca)
        SoundStore(file) {}.write(empty)
        val before = file.length()
        val code = Int8.of(FloatArray(64) { it.toFloat() })
        val songs = (0 until 1000).associate { "/s/$it.mp3" to SongSound(it.toLong(), it.toLong(), code.code, code.scale, av = FloatArray(4)) }
        SoundStore(file) {}.write(empty.copy(songs = songs))
        val perSong = (file.length() - before) / 1000.0
        // Path (here about 10 bytes) + times, size, 64 int8, scale and four floats.
        assertTrue("$perSong bytes a song", perSong < 120)
    }

    @Test
    fun `a missing, damaged or newer file reads as nothing analysed`() {
        val warned = mutableListOf<String>()
        val file = tmp.root.resolve("sound.bin")
        assertEquals(0, SoundStore(file) { warned += it }.read().songs.size)
        assertEquals(emptyList<String>(), warned)
        file.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        assertEquals(SoundData().model, SoundStore(file) { warned += it }.read().model)
        assertEquals(0, SoundStore(file) { warned += it }.read().songs.size)
        assertTrue(warned.isNotEmpty())
        // Cut short in the middle of a song.
        SoundStore(file) {}.write(data())
        file.writeBytes(file.readBytes().copyOf(file.length().toInt() - 7))
        assertEquals(0, SoundStore(file) {}.read().songs.size)
    }

    @Test
    fun `a file whose count of timed songs is damaged reads as nothing analysed`() {
        val file = tmp.root.resolve("sound.bin")
        DataOutputStream(file.outputStream()).use {
            it.writeInt(0x4B4A4253)
            it.writeInt(1)
            it.writeUTF(SoundModel.EFFNET.name)
            it.writeBoolean(false)
            it.writeInt(0x7FFF_FFF0)
        }
        val warned = mutableListOf<String>()
        assertEquals(SoundData(), SoundStore(file) { warned += it }.read())
        assertEquals(1, warned.size)
    }

    @Test
    fun `the points for sim B are the songs with a code, their vectors and their valence and arousal as z-scores`() {
        val code = Int8.of(FloatArray(64) { if (it == 0) 1f else 0f })
        fun song(v: Float, a: Float) = SongSound(1, 1, code.code, code.scale, av = floatArrayOf(v, a, v * 2, a * 2))
        val data = SoundData(songs = mapOf("/a" to song(1f, 1f), "/b" to song(3f, 5f), "/c" to SongSound(1, 1), "/d" to SongSound(1, 1, raw = FloatArray(1280), av = FloatArray(4))))
        val points = soundPoints(data)
        assertEquals(setOf("/a", "/b"), points.keys)
        val a = checkNotNull(points["/a"])
        val b = points.getValue("/b")
        // Two songs: each value's z-score is -1 and 1 (population sd), DEAM's and emoMusic's averaged.
        assertEquals(-1.0, a.valence, 1e-9)
        assertEquals(1.0, b.arousal, 1e-9)
        assertEquals(1.0, a.vector[0].toDouble(), 1e-6)
        assertNull(points["/c"])
    }
}
