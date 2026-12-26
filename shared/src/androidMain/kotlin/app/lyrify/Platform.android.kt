package app.lyrify

import android.os.SystemClock
import okio.Path
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.text.Normalizer
import java.util.zip.DataFormatException
import java.util.zip.Inflater

actual fun normalize(text: String, form: NormalForm): String = Normalizer.normalize(
    text,
    when (form) {
        NormalForm.NFC -> Normalizer.Form.NFC
        NormalForm.NFD -> Normalizer.Form.NFD
        NormalForm.NFKC -> Normalizer.Form.NFKC
        NormalForm.NFKD -> Normalizer.Form.NFKD
    },
)

actual typealias SecureRandom = java.security.SecureRandom

/** Today's ConcurrentHashMap, so Android behaves as before. */
actual class ConcurrentMap<K : Any, V : Any> actual constructor() : MutableMap<K, V> {
    private val map = java.util.concurrent.ConcurrentHashMap<K, V>()
    actual override val size: Int get() = map.size
    actual override fun isEmpty(): Boolean = map.isEmpty()
    actual override fun containsKey(key: K): Boolean = map.containsKey(key)
    actual override fun containsValue(value: V): Boolean = map.containsValue(value)
    actual override fun get(key: K): V? = map[key]
    actual override fun put(key: K, value: V): V? = map.put(key, value)
    actual override fun remove(key: K): V? = map.remove(key)
    actual override fun putAll(from: Map<out K, V>) = map.putAll(from)
    actual override fun clear() = map.clear()
    actual override val keys: MutableSet<K> get() = map.keys
    actual override val values: MutableCollection<V> get() = map.values
    actual override val entries: MutableSet<MutableMap.MutableEntry<K, V>> get() = map.entries
    actual fun getOrPutAtomic(key: K, make: () -> V): V = map.computeIfAbsent(key) { make() }
    actual fun mergeAtomic(key: K, value: V, merge: (V, V) -> V): V = map.merge(key, value) { old, new -> merge(old, new) }!!
}

actual class SnapshotList<T> actual constructor() : Iterable<T> {
    private val list = java.util.concurrent.CopyOnWriteArrayList<T>()
    actual override fun iterator(): Iterator<T> = list.iterator()
    actual operator fun plusAssign(element: T) {
        list.add(element)
    }
}

actual typealias Collator = java.text.Collator

actual typealias CollationKey = java.text.CollationKey

actual fun newCollator(): Collator = java.text.Collator.getInstance()

// Nothing more: on the JVM, Okio's FileHandle.flush is already FileDescriptor.sync.
internal actual fun syncFile(path: Path) = Unit

internal actual fun readIfThere(path: Path): ByteArray? = try {
    Files.readAllBytes(path.toNioPath())
} catch (_: NoSuchFileException) {
    null
}

actual fun sinceBootNanos(): Long = SystemClock.elapsedRealtimeNanos()

actual fun isLetterCodePoint(codePoint: Int): Boolean = Character.isLetter(codePoint)

internal actual fun regexText(text: String): String = text

actual fun isLetterOrDigitCodePoint(codePoint: Int): Boolean = Character.isLetterOrDigit(codePoint)

actual fun isMarkOrFormatCodePoint(codePoint: Int): Boolean = when (Character.getType(codePoint).toByte()) {
    Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK, Character.FORMAT -> true
    else -> false
}

actual fun lowerCodePoint(codePoint: Int): Int = Character.toLowerCase(codePoint)

actual fun upperCodePoint(codePoint: Int): Int = Character.toUpperCase(codePoint)

actual fun isLatin(codePoint: Int): Boolean = Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.LATIN

internal actual fun latin1(bytes: ByteArray): String = String(bytes, Charsets.ISO_8859_1)

internal actual fun utf16(bytes: ByteArray, littleEndian: Boolean): String = String(bytes, if (littleEndian) Charsets.UTF_16LE else Charsets.UTF_16BE)

internal actual fun inflate(data: ByteArray, maxBytes: Long): ByteArray? {
    val inflater = Inflater()
    return try {
        inflater.setInput(data)
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (!inflater.finished()) {
            val read = inflater.inflate(buffer)
            if (read == 0 && (inflater.needsInput() || inflater.needsDictionary())) return null
            out.write(buffer, 0, read)
            if (out.size() > maxBytes) return null
        }
        out.toByteArray()
    } catch (_: DataFormatException) {
        null
    } finally {
        inflater.end()
    }
}
