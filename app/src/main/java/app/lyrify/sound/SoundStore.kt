package app.lyrify.sound

import app.lyrify.library.Song
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

// What the sound analysis keeps (KJB 4.2 sa1): per song file, its embedding in 64 dimensions as int8 (a PCA basis fitted
// once on the phone from the user's own songs) and its four mood values, about a hundred bytes and its path, in one file
// of app-private storage (`files/sound/sound.bin`), written whole each time. Not in backups: a restore analyses again,
// once, while the phone charges (the vectors belong to the models' version and to this phone's basis anyway).

/**
 * What the analysis made of one song file: [modifiedAt] and [bytes] say which file it was. Its embedding as [code] (int8,
 * [scale]) once the basis is fitted, or whole as [raw] before; [av], DEAM's valence and arousal then emoMusic's. A song
 * without [av] gave no sound (too short or too long, or not readable) and is not tried again until its file changes.
 */
class SongSound(val modifiedAt: Long?, val bytes: Long, val code: ByteArray? = null, val scale: Float = 0f, val raw: FloatArray? = null, val av: FloatArray? = null) {
    /** It was made from [song]'s file as it is now. */
    fun isOf(song: Song): Boolean = modifiedAt == song.modifiedAt && bytes == song.sizeBytes
}

/**
 * The analysis so far: the backbone it uses ([model]: EffNet, or MusiCNN once the phone proved slow), the first songs'
 * times ([speedMs]) until that is settled ([speedChecked]), the [basis] once fitted, and each song file by its path.
 */
data class SoundData(
    val model: SoundModel = SoundModel.EFFNET,
    val speedMs: List<Long> = emptyList(),
    val speedChecked: Boolean = false,
    val basis: Pca? = null,
    val songs: Map<String, SongSound> = emptyMap(),
)

/** A PCA basis: the songs' [mean], and the [components] (each a unit vector, or zeros where the songs had no more spread). */
class Pca(val mean: FloatArray, val components: List<FloatArray>) {
    /** [x] around the mean, on each component. */
    fun project(x: FloatArray): FloatArray = FloatArray(components.size) { c ->
        val component = components[c]
        var sum = 0.0
        for (j in x.indices) sum += component[j].toDouble() * (x[j] - mean[j])
        sum.toFloat()
    }

    companion object {
        /** Dimensions kept per song. */
        const val DIMS: Int = 64

        private const val ITERATIONS = 100
        private const val TINY = 1e-12

        /**
         * The [k] directions in which [rows] spread most, by subspace iteration on the smaller of their two Gram matrices
         * (the songs' when there are fewer songs than dimensions, as with EffNet's 1280); fewer songs than [k] leave the
         * rest zeros.
         */
        fun fit(rows: List<FloatArray>, k: Int = DIMS): Pca {
            val n = rows.size
            val d = rows.first().size
            val mean = FloatArray(d) { j -> (rows.sumOf { it[j].toDouble() } / n).toFloat() }
            val x = Array(n) { i -> DoubleArray(d) { j -> (rows[i][j] - mean[j]).toDouble() } }
            val found = if (n <= d) {
                val gram = Array(n) { a -> DoubleArray(n) { b -> dot(x[a], x[b]) } }
                // Each of the songs' eigenvectors u gives the direction x^T u.
                top(gram, min(k, n)).map { u -> unit(DoubleArray(d) { j -> (0 until n).sumOf { i -> u[i] * x[i][j] } }) }
            } else {
                top(Array(d) { a -> DoubleArray(d) { b -> (0 until n).sumOf { x[it][a] * x[it][b] } } }, min(k, d))
            }
            return Pca(mean, List(k) { c -> found.getOrNull(c)?.let { v -> FloatArray(d) { v[it].toFloat() } } ?: FloatArray(d) })
        }

        /** The top [k] eigenvectors of the symmetric [matrix], as unit vectors (zeros past its rank). */
        private fun top(matrix: Array<DoubleArray>, k: Int): List<DoubleArray> {
            val m = matrix.size
            // A fixed start, so a basis is the same on every run.
            var v = List(k) { c -> DoubleArray(m) { i -> if (i % k == c) 1.0 else 1.0 / (1 + i + c) } }
            repeat(ITERATIONS) { v = orthonormal(v.map { column -> DoubleArray(m) { i -> dot(matrix[i], column) } }) }
            return v
        }

        /** [columns] made orthonormal in order (Gram-Schmidt); one with nothing left becomes zeros. */
        private fun orthonormal(columns: List<DoubleArray>): List<DoubleArray> {
            val out = ArrayList<DoubleArray>()
            for (column in columns) {
                val w = column.copyOf()
                for (q in out) {
                    val along = dot(w, q)
                    for (i in w.indices) w[i] -= along * q[i]
                }
                out += unit(w)
            }
            return out
        }

        private fun unit(v: DoubleArray): DoubleArray {
            val norm = sqrt(dot(v, v))
            return if (norm < TINY) DoubleArray(v.size) else DoubleArray(v.size) { v[it] / norm }
        }

        private fun dot(a: DoubleArray, b: DoubleArray): Double {
            var sum = 0.0
            for (i in a.indices) sum += a[i] * b[i]
            return sum
        }
    }
}

/** A vector as int8: [code] times [scale] is it, to half a step, its largest value at 127 steps. */
class Int8(val code: ByteArray, val scale: Float) {
    fun values(): FloatArray = FloatArray(code.size) { code[it] * scale }

    companion object {
        private const val STEPS = 127

        fun of(values: FloatArray): Int8 {
            val scale = (values.maxOfOrNull { abs(it) } ?: 0f) / STEPS
            if (scale == 0f) return Int8(ByteArray(values.size), 0f)
            return Int8(ByteArray(values.size) { (values[it] / scale).roundToInt().coerceIn(-STEPS, STEPS).toByte() }, scale)
        }
    }
}

/**
 * The analysis's file: written whole beside itself and moved into place, so it is the last whole write or nothing. Read
 * leniently: a file that is missing, damaged, cut short or from a newer KJB reads as nothing analysed (the songs are
 * analysed again); [warn] hears why, without a path.
 */
class SoundStore(private val file: File, private val warn: (String) -> Unit) {
    fun read(): SoundData {
        if (!file.isFile) return SoundData()
        return try {
            DataInputStream(BufferedInputStream(file.inputStream())).use(::decode)
        } catch (e: IOException) {
            warn("sound: the analysis file could not be read (${e.javaClass.simpleName}); starting again")
            SoundData()
        } catch (e: RuntimeException) {
            // A damaged count or name: a size below 0 or past any the analysis writes (checked before anything is held for
            // it), a model this KJB does not know.
            warn("sound: the analysis file could not be read (${e.javaClass.simpleName}); starting again")
            SoundData()
        }
    }

    /** Writes [data] whole; false when it could not be (the file before stays as it was). */
    fun write(data: SoundData): Boolean {
        val aside = File(file.parentFile, file.name + PART)
        return try {
            file.parentFile?.mkdirs()
            FileOutputStream(aside).use { out ->
                DataOutputStream(BufferedOutputStream(out)).let { encode(it, data); it.flush() }
                out.fd.sync()
            }
            Files.move(aside.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            true
        } catch (e: IOException) {
            warn("sound: the analysis file could not be written (${e.javaClass.simpleName})")
            aside.delete()
            false
        }
    }

    private fun encode(out: DataOutputStream, data: SoundData) {
        out.writeInt(MAGIC)
        out.writeInt(VERSION)
        out.writeUTF(data.model.name)
        out.writeBoolean(data.speedChecked)
        out.writeInt(data.speedMs.size)
        data.speedMs.forEach(out::writeLong)
        val basis = data.basis
        out.writeBoolean(basis != null)
        if (basis != null) {
            out.writeInt(basis.mean.size)
            out.writeInt(basis.components.size)
            basis.mean.forEach(out::writeFloat)
            basis.components.forEach { it.forEach(out::writeFloat) }
        }
        out.writeInt(data.songs.size)
        for ((path, song) in data.songs) {
            out.writeUTF(path)
            out.writeLong(song.modifiedAt ?: NO_TIME)
            out.writeLong(song.bytes)
            val code = song.code
            val raw = song.raw
            when {
                song.av == null -> out.writeByte(NONE)
                code != null -> {
                    out.writeByte(CODE)
                    out.writeFloat(song.scale)
                    out.writeByte(code.size)
                    out.write(code)
                }
                raw != null -> {
                    out.writeByte(RAW)
                    out.writeShort(raw.size)
                    raw.forEach(out::writeFloat)
                }
                else -> out.writeByte(NONE)
            }
            if (song.av != null && (code != null || raw != null)) song.av.forEach(out::writeFloat)
        }
    }

    private fun decode(input: DataInputStream): SoundData {
        if (input.readInt() != MAGIC) throw IOException("not an analysis file")
        val version = input.readInt()
        if (version != VERSION) throw IOException("version $version")
        val model = SoundModel.valueOf(input.readUTF())
        val speedChecked = input.readBoolean()
        val speedMs = List(input.readInt().also { require(it in 0..SoundRunner.SPEED_SONGS) { "$it songs timed" } }) { input.readLong() }
        val basis = if (input.readBoolean()) {
            val d = input.readInt()
            val k = input.readInt()
            require(d in 1..MAX_DIM && k in 0..MAX_DIM) { "basis $d x $k" }
            val mean = FloatArray(d) { input.readFloat() }
            Pca(mean, List(k) { FloatArray(d) { input.readFloat() } })
        } else {
            null
        }
        val songs = LinkedHashMap<String, SongSound>()
        repeat(input.readInt()) {
            val path = input.readUTF()
            val modifiedAt = input.readLong().takeIf { it != NO_TIME }
            val bytes = input.readLong()
            songs[path] = when (val kind = input.readByte().toInt()) {
                NONE -> SongSound(modifiedAt, bytes)
                CODE -> {
                    val scale = input.readFloat()
                    val code = ByteArray(input.readUnsignedByte()).also(input::readFully)
                    SongSound(modifiedAt, bytes, code, scale, av = FloatArray(AV) { input.readFloat() })
                }
                RAW -> {
                    val raw = FloatArray(input.readUnsignedShort()) { input.readFloat() }
                    SongSound(modifiedAt, bytes, raw = raw, av = FloatArray(AV) { input.readFloat() })
                }
                else -> throw IOException("kind $kind")
            }
        }
        return SoundData(model, speedMs, speedChecked, basis, songs)
    }

    private companion object {
        /** "KJBS". */
        const val MAGIC = 0x4B4A4253
        const val VERSION = 1
        const val PART = ".part"
        const val NO_TIME = Long.MIN_VALUE
        const val NONE = 0
        const val CODE = 1
        const val RAW = 2
        const val AV = 4

        /** More than either backbone's embedding has. */
        const val MAX_DIM = 4096
    }
}

/** A song as sim B hears it ([app.lyrify.suggestions.SoundLikeness]): its [vector], and its [valence] and [arousal] as z-scores. */
class SoundPoint(val vector: FloatArray, val valence: Double, val arousal: Double)

/**
 * The songs [data] has in 64 dimensions, each with its valence and arousal: every mood value as a z-score over these
 * songs (DEAM's and emoMusic's then averaged, as the md0 mood test's sim B did), so the two heads' scales agree.
 */
fun soundPoints(data: SoundData): Map<String, SoundPoint> {
    val coded = data.songs.filter { (_, song) -> song.code != null && song.av != null }
    if (coded.isEmpty()) return emptyMap()
    val avs = coded.values.map { checkNotNull(it.av) }
    val means = DoubleArray(4) { i -> avs.sumOf { it[i].toDouble() } / avs.size }
    val spreads = DoubleArray(4) { i -> sqrt(avs.sumOf { (it[i] - means[i]).let { d -> d * d } } / avs.size) }
    fun z(av: FloatArray, i: Int): Double = if (spreads[i] == 0.0) 0.0 else (av[i] - means[i]) / spreads[i]
    return coded.mapValues { (_, song) ->
        val av = checkNotNull(song.av)
        SoundPoint(Int8(checkNotNull(song.code), song.scale).values(), valence = (z(av, 0) + z(av, 2)) / 2, arousal = (z(av, 1) + z(av, 3)) / 2)
    }
}
