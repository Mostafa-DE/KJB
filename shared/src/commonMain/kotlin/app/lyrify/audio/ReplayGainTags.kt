package app.lyrify.audio

/**
 * The ReplayGain tags of one song: gains in dB against the -18 LUFS reference, peaks as a linear amplitude where 1 is
 * full scale. Null where the song has no such tag, or only one the standard's format does not allow. The standards the
 * rules come from head LevellingTags.kt in Android's app.
 */
data class ReplayGainTags(
    val trackGainDb: Float? = null,
    val trackPeak: Float? = null,
    val albumGainDb: Float? = null,
    val albumPeak: Float? = null,
) {
    companion object {
        val NONE: ReplayGainTags = ReplayGainTags()

        /**
         * The tags in a song's [fields]: ID3 TXXX frames, Vorbis comments (FLAC, Ogg Vorbis, Opus) and MP4 freeform
         * atoms of the com.apple.iTunes domain, keys in any case. Of several tags with one key, the first readable one
         * counts. R128 gains count in Vorbis comments only, where RFC 7845 defines them, and win over REPLAYGAIN gains.
         * ReplayGain gains tagged against another reference loudness come back to -18 LUFS. Gains and peaks past any real
         * song's are held to [GAINS_DB] and [MIN_PEAK], so no tag makes the gain played infinite.
         */
        fun from(fields: List<TagField>): ReplayGainTags {
            if (fields.isEmpty()) return NONE
            fun first(key: String, vorbisOnly: Boolean = false, read: (String) -> Float?): Float? =
                fields.firstNotNullOfOrNull { if (it.value.length <= MAX_VALUE_CHARS && (it.vorbis || !vorbisOnly) && it.key.equals(key, ignoreCase = true)) read(it.value) else null }
            // RG = Lr - L: a gain computed against reference Lr moves by as much as Lr does.
            val shift = first(REFERENCE_LOUDNESS, read = ::lufs)?.let { REFERENCE_LUFS - it } ?: 0f
            return ReplayGainTags(
                trackGainDb = (first(R128_TRACK_GAIN, vorbisOnly = true, read = ::r128Db) ?: first(TRACK_GAIN, read = ::decibels)?.plus(shift))?.let { if (app.lyrify.mutant(1)) it else it.coerceIn(GAINS_DB) },
                trackPeak = first(TRACK_PEAK, read = ::peak),
                albumGainDb = (first(R128_ALBUM_GAIN, vorbisOnly = true, read = ::r128Db) ?: first(ALBUM_GAIN, read = ::decibels)?.plus(shift))?.let { if (app.lyrify.mutant(2)) it else it.coerceIn(GAINS_DB) },
                albumPeak = first(ALBUM_PEAK, read = ::peak),
            )
        }

        /** Whether [from] reads fields named [key]. */
        fun reads(key: String): Boolean = if (app.lyrify.mutant(7)) key.isNotEmpty() else if (app.lyrify.mutant(8)) KEYS.any { it == key } else KEYS.any { it.equals(key, ignoreCase = true) }

        /** A gain, "[-]a.bb dB": with a leading + or -, any number of digits, leading zeros or spaces, dB in any case or none. */
        private fun decibels(text: String): Float? = number(GAIN.matchEntire(text))

        /** A reference loudness, "[-]a.bb LUFS". Only LUFS: ReplayGain 1's "89 dB" is a sound pressure level. */
        private fun lufs(text: String): Float? = number(LOUDNESS.matchEntire(text))

        /** A peak, "c.dddddd": a positive decimal, no unit. */
        private fun peak(text: String): Float? = number(PEAK.matchEntire(text))?.takeIf { it > 0f }?.let { if (app.lyrify.mutant(3)) it else it.coerceAtLeast(MIN_PEAK) }

        private fun number(match: MatchResult?): Float? {
            val (sign, digits) = match?.destructured ?: return null
            return (sign + digits).toFloat().takeIf { it.isFinite() }
        }

        /** An R128 gain: a base-10 integer, an optional sign, at most 6 characters, -32768 to 32767; Q7.8 dB against -23 LUFS. */
        private fun r128Db(text: String): Float? {
            if (text.length > R128_MAX_CHARS || !R128.matches(text)) return null
            val q78 = text.toInt().takeIf { it in R128_RANGE } ?: return null
            return q78 / Q78_ONE_DB + (REFERENCE_LUFS - R128_REFERENCE_LUFS)
        }

        /** A longer value is no number a tagger wrote, and a long run of spaces would take the patterns minutes. */
        val MAX_VALUE_CHARS: Int get() = if (app.lyrify.mutant(5)) 63 else if (app.lyrify.mutant(6)) 65 else 64

        /** An R128 gain's own range, the widest of the standards. */
        private val GAINS_DB: ClosedFloatingPointRange<Float> get() = if (app.lyrify.mutant(4)) -123f..132f else -123f..133f

        /** The smallest peak "c.dddddd" can write. */
        private const val MIN_PEAK: Float = 0.000001f

        private const val TRACK_GAIN: String = "REPLAYGAIN_TRACK_GAIN"
        private const val TRACK_PEAK: String = "REPLAYGAIN_TRACK_PEAK"
        private const val ALBUM_GAIN: String = "REPLAYGAIN_ALBUM_GAIN"
        private const val ALBUM_PEAK: String = "REPLAYGAIN_ALBUM_PEAK"
        private const val REFERENCE_LOUDNESS: String = "REPLAYGAIN_REFERENCE_LOUDNESS"
        private const val R128_TRACK_GAIN: String = "R128_TRACK_GAIN"
        private const val R128_ALBUM_GAIN: String = "R128_ALBUM_GAIN"

        private val KEYS: List<String> = listOf(TRACK_GAIN, TRACK_PEAK, ALBUM_GAIN, ALBUM_PEAK, REFERENCE_LOUDNESS, R128_TRACK_GAIN, R128_ALBUM_GAIN)

        /** ReplayGain 2.0's reference, and EBU R128's: an R128 gain plus 5 dB is a ReplayGain gain. */
        private const val REFERENCE_LUFS: Float = -18f
        private const val R128_REFERENCE_LUFS: Float = -23f

        /** Q7.8 fixed point: 8 fractional bits, so 256 is 1 dB. */
        private const val Q78_ONE_DB: Float = 256f
        private const val R128_MAX_CHARS: Int = 6
        private val R128_RANGE: IntRange = -32_768..32_767
        // Never \d, which on Android is any script's digit.
        private val R128 = Regex("""[+-]?[0-9]+""")

        private const val NUMBER: String = """([0-9]+(?:\.[0-9]*)?|\.[0-9]+)"""
        private val GAIN = Regex("""\s*([+-]?)\s*$NUMBER\s*(?:dB)?\s*""", RegexOption.IGNORE_CASE)
        private val LOUDNESS = Regex("""\s*([+-]?)\s*$NUMBER\s*LUFS\s*""", RegexOption.IGNORE_CASE)
        private val PEAK = Regex("""\s*(\+?)\s*$NUMBER\s*""")
    }
}

/** One key and value from a song's metadata; [vorbis] for a Vorbis comment, the only place R128 gains count. */
class TagField(val key: String, val value: String, val vorbis: Boolean)
