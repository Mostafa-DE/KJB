package app.lyrify

import dev.whyoleg.cryptography.random.CryptographyRandom
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import platform.Foundation.NSString
import platform.Foundation.decomposedStringWithCanonicalMapping
import platform.Foundation.decomposedStringWithCompatibilityMapping
import platform.Foundation.precomposedStringWithCanonicalMapping
import platform.Foundation.precomposedStringWithCompatibilityMapping

// Foundation's four mappings are Unicode's NFC, NFD, NFKC and NFKD (design.md A-8); PlatformTest's table runs on the
// simulator from A10.
@Suppress("CAST_NEVER_SUCCEEDS") // a Kotlin String is an NSString on Apple targets
actual fun normalize(text: String, form: NormalForm): String {
    val string = text as NSString
    return when (form) {
        NormalForm.NFC -> string.precomposedStringWithCanonicalMapping
        NormalForm.NFD -> string.decomposedStringWithCanonicalMapping
        NormalForm.NFKC -> string.precomposedStringWithCompatibilityMapping
        NormalForm.NFKD -> string.decomposedStringWithCompatibilityMapping
    }
}

actual class SecureRandom actual constructor() {
    actual fun nextBytes(bytes: ByteArray) {
        CryptographyRandom.nextBytes(bytes)
    }
}

/** Every member under one atomicfu lock; views and passes are copies taken under it. */
actual class ConcurrentMap<K : Any, V : Any> actual constructor() : MutableMap<K, V> {
    private val lock = SynchronizedObject()
    private val map = HashMap<K, V>()
    actual override val size: Int get() = synchronized(lock) { map.size }
    actual override fun isEmpty(): Boolean = synchronized(lock) { map.isEmpty() }
    actual override fun containsKey(key: K): Boolean = synchronized(lock) { map.containsKey(key) }
    actual override fun containsValue(value: V): Boolean = synchronized(lock) { map.containsValue(value) }
    actual override fun get(key: K): V? = synchronized(lock) { map[key] }
    actual override fun put(key: K, value: V): V? = synchronized(lock) { map.put(key, value) }
    actual override fun remove(key: K): V? = synchronized(lock) { map.remove(key) }

    // Copied before the lock: another ConcurrentMap's lock is never taken under this one.
    actual override fun putAll(from: Map<out K, V>) {
        val copy = from.toMap()
        synchronized(lock) { map.putAll(copy) }
    }

    actual override fun clear() = synchronized(lock) { map.clear() }
    actual override val keys: MutableSet<K> get() = synchronized(lock) { map.keys.toMutableSet() }
    actual override val values: MutableCollection<V> get() = synchronized(lock) { map.values.toMutableList() }
    actual override val entries: MutableSet<MutableMap.MutableEntry<K, V>> get() = synchronized(lock) { HashMap(map).entries }
    actual fun getOrPutAtomic(key: K, make: () -> V): V = synchronized(lock) { map.getOrPut(key, make) }
    actual fun mergeAtomic(key: K, value: V, merge: (V, V) -> V): V =
        synchronized(lock) { (map[key]?.let { merge(it, value) } ?: value).also { map[key] = it } }
}

actual class SnapshotList<T> actual constructor() : Iterable<T> {
    private val lock = SynchronizedObject()
    private var list = emptyList<T>()
    actual override fun iterator(): Iterator<T> = synchronized(lock) { list }.iterator()
    actual operator fun plusAssign(element: T) {
        synchronized(lock) { list = list + element }
    }
}
