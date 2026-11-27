package app.lyrify.ai

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// The mel bands KJB and the AI add-on share: Whisper's filter bank (the add-on's LogMel), and Keep this mood's front end
// for Essentia's sound models (KJB's sound analysis, sound/Sound.kt), ported from the md0 mood test's debug code
// (lyrify-bench handoff/md0-report.md), which matches Essentia to a cosine of 1.00000 on the same audio.

/**
 * transformers' `mel_filter_bank(num_frequency_bins=201, num_mel_filters=nMels, min_frequency=0, max_frequency=8000,
 * sampling_rate=16000, norm="slaney", mel_scale="slaney")`, stored sparsely (each triangle covers a few bins).
 */
class MelFilters(nMels: Int, nFft: Int, sampleRate: Int) {
    private val first = IntArray(nMels)
    private val weights: Array<DoubleArray>

    init {
        val bins = nFft / 2 + 1
        val melMax = hertzToMel(sampleRate / 2.0)
        val melFreqs = linspace(hertzToMel(0.0), melMax, nMels + 2)
        val filterFreqs = DoubleArray(nMels + 2) { melToHertz(melFreqs[it]) }
        val fftFreqs = linspace(0.0, (sampleRate / 2).toDouble(), bins)
        weights = Array(nMels) { m ->
            val dense = DoubleArray(bins) { k ->
                val down = (fftFreqs[k] - filterFreqs[m]) / (filterFreqs[m + 1] - filterFreqs[m])
                val up = (filterFreqs[m + 2] - fftFreqs[k]) / (filterFreqs[m + 2] - filterFreqs[m + 1])
                max(0.0, min(down, up)) * 2.0 / (filterFreqs[m + 2] - filterFreqs[m])
            }
            val lo = dense.indexOfFirst { it > 0.0 }.let { if (it < 0) 0 else it }
            val hi = dense.indexOfLast { it > 0.0 }
            first[m] = lo
            if (hi < lo) DoubleArray(0) else dense.copyOfRange(lo, hi + 1)
        }
    }

    /** The full weight of filter [m] at FFT bin [k] (0 outside its triangle). */
    fun weight(m: Int, k: Int): Double = weights[m].getOrElse(k - first[m]) { 0.0 }

    fun apply(m: Int, power: DoubleArray): Double {
        val w = weights[m]
        val lo = first[m]
        var sum = 0.0
        for (i in w.indices) sum += w[i] * power[lo + i]
        return sum
    }

    companion object {
        private const val MIN_LOG_HERTZ = 1000.0
        private const val MIN_LOG_MEL = 15.0
        /** Mels per natural-log unit of Hz above 1 kHz. */
        private val LOG_STEP = 27.0 / ln(6.4)

        fun hertzToMel(hz: Double): Double =
            if (hz >= MIN_LOG_HERTZ) MIN_LOG_MEL + ln(hz / MIN_LOG_HERTZ) * LOG_STEP else 3.0 * hz / 200.0

        fun melToHertz(mel: Double): Double =
            if (mel >= MIN_LOG_MEL) MIN_LOG_HERTZ * exp((mel - MIN_LOG_MEL) / LOG_STEP) else 200.0 * mel / 3.0

        /** numpy.linspace: start + i * step, with the last value exactly [stop]. */
        fun linspace(start: Double, stop: Double, n: Int): DoubleArray {
            val step = (stop - start) / (n - 1)
            return DoubleArray(n) { if (it == n - 1) stop else start + it * step }
        }
    }
}

/** Where a song's excerpts sit, as tools/mood-test/sound.py `excerpts`. */
object MoodExcerpts {
    const val SR = 16_000
    const val EXCERPT_SEC = 15.0
    private val CENTRES = doubleArrayOf(0.2, 0.5, 0.8)

    /** Shorter songs get one excerpt, the whole song. */
    const val SHORT_SEC = 3 * EXCERPT_SEC

    /** Shorter songs get none: MusiCNN needs 187 frames, about 3 s. */
    const val MIN_SEC = 3.1

    /**
     * (start, length) in 16 kHz samples for a song of [n16] samples: 15 s centred at 20, 50 and 80 percent of the song,
     * each start on a 10 ms grid and kept inside the song.
     */
    fun of(n16: Int): List<Pair<Int, Int>> {
        val duration = n16.toDouble() / SR
        if (duration < MIN_SEC) return emptyList()
        if (duration < SHORT_SEC) return listOf(0 to n16)
        val length = (EXCERPT_SEC * SR).roundToInt()
        return CENTRES.map { centre ->
            // numpy round() rounds halves to even, as Math.rint.
            val start = Math.rint((centre * duration - EXCERPT_SEC / 2) * 100).toInt() * 160
            start.coerceIn(0, n16 - length) to length
        }
    }
}

/**
 * Essentia's TensorflowInputMusiCNN over FrameCutter(512, 256), as sound.py `mel_bands`: frame i centred on sample 256 i
 * (zeros outside the signal), ceil(n / 256) + 1 frames; symmetric Hann (Essentia's, normalized=false), |FFT|^2, 96
 * Slaney-mel bands from 0 to 8 kHz with unit-area triangles (the same bank as Whisper's [MelFilters]), log10(1 + 10000 x).
 *
 * Not thread safe: one instance per thread (it keeps FFT buffers).
 */
class MoodMel {
    private val window = DoubleArray(FRAME) { 0.5 - 0.5 * cos(2.0 * PI * it / (FRAME - 1)) }
    private val filters = MelFilters(BANDS, FRAME, MoodExcerpts.SR)
    private val fft = Fft(FRAME)
    private val re = DoubleArray(FRAME)
    private val im = DoubleArray(FRAME)
    private val power = DoubleArray(FRAME / 2 + 1)

    fun frames(samples: Int): Int = (samples + HOP - 1) / HOP + 1

    /** [frames] x 96 values, row-major (frame, then band): the models' (patch, frames, 96) layout. */
    fun compute(x: FloatArray, from: Int, length: Int): FloatArray {
        val n = frames(length)
        val out = FloatArray(n * BANDS)
        for (t in 0 until n) {
            val first = t * HOP - FRAME / 2
            for (i in 0 until FRAME) {
                val at = first + i
                re[i] = if (at in 0 until length) x[from + at] * window[i] else 0.0
                im[i] = 0.0
            }
            fft.transform(re, im)
            for (k in power.indices) power[k] = re[k] * re[k] + im[k] * im[k]
            for (m in 0 until BANDS) out[t * BANDS + m] = log10(1.0 + 10000.0 * filters.apply(m, power)).toFloat()
        }
        return out
    }

    companion object {
        const val FRAME = 512
        const val HOP = 256
        const val BANDS = 96

        /** Essentia's patches with lastPatchMode "discard": how many of [size] frames, [hop] apart, fit in [frames]. */
        fun patchCount(frames: Int, size: Int, hop: Int): Int = if (frames < size) 0 else 1 + (frames - size) / hop
    }
}
