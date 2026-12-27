package app.lyrify

// What shared code needs from each platform (lyrify-bench handoff/ios/design.md 5.7): one expect per need, its Android
// and iPhone actuals in Platform.android.kt and Platform.ios.kt.

import okio.Buffer
import okio.IOException
import okio.Inflater
import okio.InflaterSource
import okio.Path
import okio.Source
import okio.use

/** The Unicode normal forms KJB folds text with. */
enum class NormalForm { NFC, NFD, NFKC, NFKD }

/** [text] in normal form [form]; each caller strips marks or case itself. */
expect fun normalize(text: String, form: NormalForm): String

/** The phone's cryptographic random source: every key, nonce and id. */
expect class SecureRandom() {
    fun nextBytes(bytes: ByteArray)
}

/** A map that several threads read and change at once. */
expect class ConcurrentMap<K : Any, V : Any>() : MutableMap<K, V> {
    override val size: Int
    override fun isEmpty(): Boolean
    override fun containsKey(key: K): Boolean
    override fun containsValue(value: V): Boolean
    override fun get(key: K): V?
    override fun put(key: K, value: V): V?
    override fun remove(key: K): V?
    override fun putAll(from: Map<out K, V>)
    override fun clear()
    override val keys: MutableSet<K>
    override val values: MutableCollection<V>
    override val entries: MutableSet<MutableMap.MutableEntry<K, V>>

    /** The value at [key], made by [make] and kept when there is none, in one step. */
    fun getOrPutAtomic(key: K, make: () -> V): V

    /** [value] at [key], or [merge] of the value there and [value], in one step; returns the value kept. */
    fun mergeAtomic(key: K, value: V, merge: (V, V) -> V): V
}

/** A list one thread adds to while others go through it: each pass sees the list as it was when the pass began. */
expect class SnapshotList<T>() : Iterable<T> {
    override fun iterator(): Iterator<T>
    operator fun plusAssign(element: T)
}

/** The phone's order of names: its language's, case and accents second ([newCollator]). */
expect abstract class Collator {
    abstract fun compare(source: String, target: String): Int

    /** A key to compare [source] by in this order: in a sort, made once per name and compared many times. */
    abstract fun getCollationKey(source: String): CollationKey

    // java.text.Collator declares it abstract, so its typealias matches only so.
    abstract override fun hashCode(): Int
}

/** A name's key in its [Collator]'s order. */
expect abstract class CollationKey : Comparable<CollationKey> {
    abstract override fun compareTo(other: CollationKey): Int
}

/** A new [Collator] in the phone's language; one per sort, as one is used on one thread. */
expect fun newCollator(): Collator

/**
 * [path]'s data on stable storage, as Android's FileDescriptor.sync puts it, for a file written through FileSystem.SYSTEM
 * and flushed. An IOException when it cannot be.
 */
internal expect fun syncFile(path: Path)

/**
 * [path]'s bytes; null only when nothing is there, and an IOException for anything else, such as a folder out of reach.
 * Okio alone cannot tell the two apart on Android: its source throws FileNotFoundException and its metadata is null for both.
 */
internal expect fun readIfThere(path: Path): ByteArray?

/**
 * Nanoseconds on the clock that counts the phone's sleep too, as SystemClock.elapsedRealtimeNanos: Huddle's clock samples
 * (design.md state table F-23). Compared only by deltas, never with the awake clock.
 */
expect fun sinceBootNanos(): Long

/** Whether [codePoint] is a letter (general category L), as Character.isLetter(int). */
expect fun isLetterCodePoint(codePoint: Int): Boolean

/**
 * [text] for a pattern that names letters, digits, marks or format characters (`\p{L}`, `\b`): as it is on Android. The
 * iPhone's Regex takes the category of a character above U+FFFF from its low 16 bits, so U+1F90D (a white heart) is a letter
 * there and U+2000B (a letter) is none: there each such character stands as two plain ones of its own kind, letters and symbols
 * each by a pair of their own. The length is the same, so what matches here is cut from [text] itself ([cutMatches]). A
 * name made into a pattern goes through this too.
 */
internal expect fun regexText(text: String): String

/** This with [with], as it is written, in place of each match of [pattern], found in its [regexText]. */
internal fun String.cutMatches(pattern: Regex, with: String = ""): String {
    val read = regexText(this)
    if (read === this) return replace(pattern, Regex.escapeReplacement(with))
    val whole = this
    return buildString {
        var at = 0
        for (match in pattern.findAll(read)) {
            append(whole, at, match.range.first).append(with)
            at = match.range.last + 1
        }
        append(whole, at, whole.length)
    }
}

/** Whether [codePoint] is a letter or a decimal digit (general categories L and Nd), as Character.isLetterOrDigit(int). */
expect fun isLetterOrDigitCodePoint(codePoint: Int): Boolean

/** Whether [codePoint] is a mark or an invisible format character (general categories M and Cf). */
expect fun isMarkOrFormatCodePoint(codePoint: Int): Boolean

/** [codePoint]'s simple lower case, one code point in and one out, as Character.toLowerCase(int). */
expect fun lowerCodePoint(codePoint: Int): Int

/** [codePoint]'s simple upper case, one code point in and one out, as Character.toUpperCase(int): "ß" stays "ß". */
expect fun upperCodePoint(codePoint: Int): Int

/** [bytes] as ISO-8859-1. */
internal expect fun latin1(bytes: ByteArray): String

/** [bytes] as UTF-16 of one byte order: a byte order mark is not read, and malformed units are U+FFFD. */
internal expect fun utf16(bytes: ByteArray, littleEndian: Boolean): String

/** zlib's [data] inflated; null when broken, cut short or larger than [maxBytes]. */
internal expect fun inflate(data: ByteArray, maxBytes: Long): ByteArray?

/** Whether [codePoint] is of Unicode's Latin script. */
expect fun isLatin(codePoint: Int): Boolean

/**
 * Whether [codePoint] is in Unicode's Latin script by [LATIN_SCRIPT], for the iPhone's [isLatin]: neither Foundation
 * nor common Kotlin looks a script up. PlatformTest holds it to the JDK's for every code point.
 */
internal fun inLatinScript(codePoint: Int): Boolean {
    var low = 0
    var high = LATIN_SCRIPT.size / 2 - 1
    while (low <= high) {
        val middle = (low + high) / 2
        when {
            codePoint < LATIN_SCRIPT[2 * middle] -> high = middle - 1
            codePoint > LATIN_SCRIPT[2 * middle + 1] -> low = middle + 1
            else -> return true
        }
    }
    return false
}

/**
 * The Latin script's ranges in order, the first and last code point of each, as JDK 21 (Unicode 15.0) has them.
 * Generated by lyrify-bench scripts/ios/LatinRanges.java, sha256
 * 62bb19ab98334493ccf014a99874ec30fd1712e73baa8a8535ea41abdb781b40 (LatinRanges.sha256 beside it).
 */
private val LATIN_SCRIPT = intArrayOf(
    0x0041, 0x005A, 0x0061, 0x007A, 0x00AA, 0x00AA, 0x00BA, 0x00BA, 0x00C0, 0x00D6, 0x00D8, 0x00F6, 0x00F8, 0x02B8,
    0x02E0, 0x02E4, 0x1D00, 0x1D25, 0x1D2C, 0x1D5C, 0x1D62, 0x1D65, 0x1D6B, 0x1D77, 0x1D79, 0x1DBE, 0x1E00, 0x1EFF,
    0x2071, 0x2071, 0x207F, 0x207F, 0x2090, 0x209C, 0x212A, 0x212B, 0x2132, 0x2132, 0x214E, 0x214E, 0x2160, 0x2188,
    0x2C60, 0x2C7F, 0xA722, 0xA787, 0xA78B, 0xA7CA, 0xA7D0, 0xA7D1, 0xA7D3, 0xA7D3, 0xA7D5, 0xA7D9, 0xA7F2, 0xA7FF,
    0xAB30, 0xAB5A, 0xAB5C, 0xAB64, 0xAB66, 0xAB69, 0xFB00, 0xFB06, 0xFF21, 0xFF3A, 0xFF41, 0xFF5A, 0x10780, 0x10785,
    0x10787, 0x107B0, 0x107B2, 0x107BA, 0x1DF00, 0x1DF1E, 0x1DF25, 0x1DF2A,
)

/** ISO-8859-1 for the iPhone's [latin1]. EmbeddedLyricsParityTest holds this and those below to the JDK's. */
internal fun decodeLatin1(bytes: ByteArray): String = CharArray(bytes.size) { (bytes[it].toInt() and 0xFF).toChar() }.concatToString()

/** windows-1252, the Western code page of older Windows tools: U+FFFD for the five bytes it leaves out. */
internal fun decodeWindows1252(bytes: ByteArray): String = decodeCodePage(bytes, WINDOWS_1252)

/** windows-1256, their Arabic one. */
internal fun decodeWindows1256(bytes: ByteArray): String = decodeCodePage(bytes, WINDOWS_1256)

/** An 8-bit code page of ASCII, [upper] from 0x80 and Latin-1 past its end. */
private fun decodeCodePage(bytes: ByteArray, upper: String): String =
    CharArray(bytes.size) { at -> (bytes[at].toInt() and 0xFF).let { code -> upper.getOrElse(code - 0x80) { code.toChar() } } }.concatToString()

private const val WINDOWS_1252: String =
    "\u20AC\uFFFD\u201A\u0192\u201E\u2026\u2020\u2021\u02C6\u2030\u0160\u2039\u0152\uFFFD\u017D\uFFFD" +
        "\uFFFD\u2018\u2019\u201C\u201D\u2022\u2013\u2014\u02DC\u2122\u0161\u203A\u0153\uFFFD\u017E\u0178"

private const val WINDOWS_1256: String =
    "\u20AC\u067E\u201A\u0192\u201E\u2026\u2020\u2021\u02C6\u2030\u0679\u2039\u0152\u0686\u0698\u0688" +
        "\u06AF\u2018\u2019\u201C\u201D\u2022\u2013\u2014\u06A9\u2122\u0691\u203A\u0153\u200C\u200D\u06BA" +
        "\u00A0\u060C\u00A2\u00A3\u00A4\u00A5\u00A6\u00A7\u00A8\u00A9\u06BE\u00AB\u00AC\u00AD\u00AE\u00AF" +
        "\u00B0\u00B1\u00B2\u00B3\u00B4\u00B5\u00B6\u00B7\u00B8\u00B9\u061B\u00BB\u00BC\u00BD\u00BE\u061F" +
        "\u06C1\u0621\u0622\u0623\u0624\u0625\u0626\u0627\u0628\u0629\u062A\u062B\u062C\u062D\u062E\u062F" +
        "\u0630\u0631\u0632\u0633\u0634\u0635\u0636\u00D7\u0637\u0638\u0639\u063A\u0640\u0641\u0642\u0643" +
        "\u00E0\u0644\u00E2\u0645\u0646\u0647\u0648\u00E7\u00E8\u00E9\u00EA\u00EB\u0649\u064A\u00EE\u00EF" +
        "\u064B\u064C\u064D\u064E\u00F4\u064F\u0650\u00F7\u0651\u00F9\u0652\u00FB\u00FC\u200E\u200F\u06D2"

/**
 * UTF-16 for the iPhone's [utf16], as java.nio's UTF_16LE and UTF_16BE decode it: a lone low surrogate, a high surrogate
 * with the unit after it, or what is left at the end is one U+FFFD each.
 */
internal fun decodeUtf16(bytes: ByteArray, littleEndian: Boolean): String {
    fun unit(at: Int): Char {
        val first = bytes[at].toInt() and 0xFF
        val second = bytes[at + 1].toInt() and 0xFF
        return (if (littleEndian) second shl 8 or first else first shl 8 or second).toChar()
    }
    val text = StringBuilder(bytes.size / 2)
    var at = 0
    while (bytes.size - at >= 2) {
        val unit = unit(at)
        when {
            unit.isHighSurrogate() && bytes.size - at < 4 -> break
            unit.isHighSurrogate() -> {
                val next = unit(at + 2)
                if (next.isLowSurrogate()) text.append(unit).append(next) else text.append(REPLACEMENT)
                at += 4
            }
            else -> {
                text.append(if (unit.isLowSurrogate()) REPLACEMENT else unit)
                at += 2
            }
        }
    }
    if (at < bytes.size) text.append(REPLACEMENT)
    return text.toString()
}

private const val REPLACEMENT: Char = '\uFFFD'

/** Okio's inflater for the iPhone's [inflate]. */
internal fun inflateWithOkio(data: Source, maxBytes: Long): ByteArray? {
    val out = Buffer()
    return try {
        InflaterSource(data, Inflater()).use { source ->
            while (source.read(out, 8 * 1024) != -1L) if (out.size > maxBytes) return null
        }
        out.readByteArray()
    } catch (_: IOException) {
        null
    }
}
