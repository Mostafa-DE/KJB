package app.lyrify

import app.lyrify.reading.CharClass
import app.lyrify.reading.Utf16
import app.lyrify.reading.classOf
import dev.whyoleg.cryptography.random.CryptographyRandom
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import okio.Buffer
import okio.EOFException
import okio.FileNotFoundException
import okio.FileSystem
import okio.ForwardingSource
import okio.IOException
import okio.Path
import platform.Foundation.NSCharacterSet
import platform.Foundation.NSLog
import platform.Foundation.NSString
import platform.Foundation.decomposedStringWithCanonicalMapping
import platform.Foundation.decomposedStringWithCompatibilityMapping
import platform.Foundation.localizedCompare
import platform.Foundation.lowercaseString
import platform.Foundation.precomposedStringWithCanonicalMapping
import platform.Foundation.precomposedStringWithCompatibilityMapping
import platform.Foundation.uppercaseString
import platform.posix.CLOCK_MONOTONIC_RAW
import platform.posix.EEXIST
import platform.posix.F_FULLFSYNC
import platform.posix.O_RDONLY
import platform.posix.RENAME_EXCL
import platform.posix.clock_gettime_nsec_np
import platform.posix.close
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.fsync
import platform.posix.open
import platform.posix.renamex_np
import platform.posix.strerror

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

actual abstract class Collator {
    actual abstract fun compare(source: String, target: String): Int
    actual abstract fun getCollationKey(source: String): CollationKey
    actual abstract override fun hashCode(): Int
}

actual abstract class CollationKey : Comparable<CollationKey> {
    actual abstract override fun compareTo(other: CollationKey): Int
}

actual fun newCollator(): Collator = LocalizedCollator

/**
 * Foundation's localized compare in the phone's language (design.md A-36). It holds nothing, so one serves every sort.
 * Foundation has no keys: a key holds its name and compares through the same compare, so a sort orders as [compare].
 */
private object LocalizedCollator : Collator() {
    @Suppress("CAST_NEVER_SUCCEEDS") // a Kotlin String is an NSString on Apple targets
    override fun compare(source: String, target: String): Int = (source as NSString).localizedCompare(target).toInt()

    override fun getCollationKey(source: String): CollationKey = LocalizedKey(source)

    // The one instance equals only itself.
    override fun hashCode(): Int = 0
}

private class LocalizedKey(private val name: String) : CollationKey() {
    override fun compareTo(other: CollationKey): Int = LocalizedCollator.compare(name, (other as LocalizedKey).name)
}

/**
 * Moves the file [from] to [to] in one step, so it's never seen there in part or empty. False when something has that name;
 * an [IOException] for anything else, such as another volume. Either way both files stay as they were.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun moveWithoutReplacing(from: Path, to: Path): Boolean {
    if (renamex_np(from.toString(), to.toString(), RENAME_EXCL.convert()) == 0) return true
    val error = errno
    if (error == EEXIST) return false
    throw IOException("$from not moved: ${strerror(error)?.toKString()}")
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun syncFile(path: Path) {
    // Okio's flush here is fflush only, and fsync leaves the data in the drive's cache (fsync(2)): F_FULLFSYNC flushes
    // that too, as Android's sync does. fsync where the file system has no F_FULLFSYNC (fcntl(2)).
    val fd = open(path.toString(), O_RDONLY)
    if (fd < 0) {
        val error = errno
        throw IOException("$path not opened to sync: ${strerror(error)?.toKString()}")
    }
    try {
        if (fcntl(fd, F_FULLFSYNC) == -1 && fsync(fd) != 0) {
            val error = errno
            throw IOException("$path not synced: ${strerror(error)?.toKString()}")
        }
    } finally {
        close(fd)
    }
}

// Okio's open here throws FileNotFoundException for ENOENT alone.
internal actual fun readIfThere(path: Path): ByteArray? = try {
    FileSystem.SYSTEM.read(path) { readByteArray() }
} catch (_: FileNotFoundException) {
    null
}

// mach_continuous_time: the awake clock's base plus sleep (design.md F-T1), never Darwin's CLOCK_MONOTONIC on another base.
@OptIn(ExperimentalForeignApi::class)
actual fun sinceBootNanos(): Long = clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW.toUInt()).toLong()

// In the BMP common Kotlin's Char answers by general category; above it, Foundation: its letters are L and M, its
// non-base characters M. It has no Tangut ideographs among its letters, so KJB's own table is asked too.
actual fun isLetterCodePoint(codePoint: Int): Boolean = if (codePoint <= Char.MAX_VALUE.code) {
    codePoint.toChar().isLetter()
} else {
    NSCharacterSet.letterCharacterSet.longCharacterIsMember(codePoint.toUInt()) &&
        !NSCharacterSet.nonBaseCharacterSet.longCharacterIsMember(codePoint.toUInt()) ||
        classOf(codePoint) == CharClass.LETTER
}

// Foundation's alphanumerics are L, M and N, its control characters Cc and Cf. A number stands as a letter: titles have
// none above U+FFFF that a track number or a year is read from.
internal actual fun regexText(text: String): String = if (text.none(Char::isSurrogate)) text else buildString(text.length) {
    var at = 0
    while (at < text.length) {
        val codePoint = Utf16.codePointAt(text, at)
        if (Utf16.charCount(text, at) == 1) {
            append(text[at])
            at++
            continue
        }
        val kind = when {
            NSCharacterSet.nonBaseCharacterSet.longCharacterIsMember(codePoint.toUInt()) -> "\u0301\u0301"
            NSCharacterSet.controlCharacterSet.longCharacterIsMember(codePoint.toUInt()) -> "\u2060\u2060"
            // Its two halves among the Yi syllables, letters hardly any tag has, or in the private use area: a pair of its own.
            else -> (if (NSCharacterSet.alphanumericCharacterSet.longCharacterIsMember(codePoint.toUInt()) || isLetterCodePoint(codePoint)) '\uA000' else '\uE000')
                .let { "${it + codePoint / 0x400}${it + codePoint % 0x400}" }
        }
        append(kind)
        at += 2
    }
}

actual fun isLetterOrDigitCodePoint(codePoint: Int): Boolean = if (codePoint <= Char.MAX_VALUE.code) {
    codePoint.toChar().isLetterOrDigit()
} else {
    isLetterCodePoint(codePoint) || NSCharacterSet.decimalDigitCharacterSet.longCharacterIsMember(codePoint.toUInt())
}

// [regexText] has a mark or a format character stand for each one above the BMP.
actual fun isMarkOrFormatCodePoint(codePoint: Int): Boolean = if (codePoint <= Char.MAX_VALUE.code) {
    codePoint.toChar().category in MARKS_AND_FORMAT
} else {
    regexText(buildString { Utf16.append(this, codePoint) })[0].category in MARKS_AND_FORMAT
}

private val MARKS_AND_FORMAT = setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK, CharCategory.FORMAT)

@Suppress("CAST_NEVER_SUCCEEDS")
actual fun lowerCodePoint(codePoint: Int): Int {
    if (codePoint <= Char.MAX_VALUE.code) return codePoint.toChar().lowercaseChar().code
    val lower = (buildString { Utf16.append(this, codePoint) } as NSString).lowercaseString
    return Utf16.codePointAt(lower, 0).takeIf { Utf16.size(it) == lower.length } ?: codePoint
}

// SpecialCasing.txt maps only BMP code points: above the BMP, Foundation's full mapping is the simple one.
@Suppress("CAST_NEVER_SUCCEEDS")
actual fun upperCodePoint(codePoint: Int): Int {
    if (codePoint <= Char.MAX_VALUE.code) return codePoint.toChar().uppercaseChar().code
    val upper = (buildString { Utf16.append(this, codePoint) } as NSString).uppercaseString
    return Utf16.codePointAt(upper, 0).takeIf { Utf16.size(it) == upper.length } ?: codePoint
}

actual fun isLatin(codePoint: Int): Boolean = inLatinScript(codePoint)

internal actual fun latin1(bytes: ByteArray): String = decodeLatin1(bytes)

internal actual fun utf16(bytes: ByteArray, littleEndian: Boolean): String = decodeUtf16(bytes, littleEndian)

// Okio's native inflater ends a stream cut short quietly, so the end of the data throws here. It asks for no more once the
// stream is whole; the JVM's does, but throws on a cut by itself.
internal actual fun inflate(data: ByteArray, maxBytes: Long): ByteArray? = inflateWithOkio(
    object : ForwardingSource(Buffer().write(data)) {
        override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, byteCount).also { if (it == -1L) throw EOFException("stream cut short") }
    },
    maxBytes,
)

/** KJB's lines in the phone's log. The line as the format, no varargs: a Kotlin String through NSLog's "%@" crashed the simulator (signal 11). */
internal val phoneLog: (String) -> Unit = { NSLog("KJB: ${it.replace("%", "%%")}") }
