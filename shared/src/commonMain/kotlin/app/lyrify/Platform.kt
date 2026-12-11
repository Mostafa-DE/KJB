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

/**
 * Whether [codePoint] is in Unicode's Latin script by [LATIN_SCRIPT], for the iPhone's [isLatin]: neither Foundation nor
 * common Kotlin looks a script up. PlatformTest holds it to the JDK's for every code point.
 */
internal fun inLatinScript(codePoint: Int): Boolean = false
