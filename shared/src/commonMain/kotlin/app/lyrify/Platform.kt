package app.lyrify

// What shared code needs from each platform (lyrify-bench handoff/ios/design.md 5.7): one expect per need, its Android
// and iPhone actuals in Platform.android.kt and Platform.ios.kt.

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

/** Whether [codePoint] is a letter (general category L), as Character.isLetter(int). */
expect fun isLetterCodePoint(codePoint: Int): Boolean

/** [codePoint]'s simple upper case, one code point in and one out, as Character.toUpperCase(int): "ß" stays "ß". */
expect fun upperCodePoint(codePoint: Int): Int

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

/** The Latin script's ranges in order, the first and last code point of each, as JDK 21 (Unicode 15.0) has them. */
private val LATIN_SCRIPT = intArrayOf(
    0x0041, 0x005A, 0x0061, 0x007A, 0x00AA, 0x00AA, 0x00BA, 0x00BA, 0x00C0, 0x00D6, 0x00D8, 0x00F6, 0x00F8, 0x02B8,
    0x02E0, 0x02E4, 0x1D00, 0x1D25, 0x1D2C, 0x1D5C, 0x1D62, 0x1D65, 0x1D6B, 0x1D77, 0x1D79, 0x1DBE, 0x1E00, 0x1EFF,
    0x2071, 0x2071, 0x207F, 0x207F, 0x2090, 0x209C, 0x212A, 0x212B, 0x2132, 0x2132, 0x214E, 0x214E, 0x2160, 0x2188,
    0x2C60, 0x2C7F, 0xA722, 0xA787, 0xA78B, 0xA7CA, 0xA7D0, 0xA7D1, 0xA7D3, 0xA7D3, 0xA7D5, 0xA7D9, 0xA7F2, 0xA7FF,
    0xAB30, 0xAB5A, 0xAB5C, 0xAB64, 0xAB66, 0xAB69, 0xFB00, 0xFB06, 0xFF21, 0xFF3A, 0xFF41, 0xFF5A, 0x10780, 0x10785,
    0x10787, 0x107B0, 0x107B2, 0x107BA, 0x1DF00, 0x1DF1E, 0x1DF25, 0x1DF2A,
)
