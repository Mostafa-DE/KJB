package app.lyrify.llama

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong

/**
 * Nuqta-Arabic-OCR on llama.cpp, in libnuqta.so (lyrify-bench handoff/readalong/reader-design-s3-final.md D). Used only
 * by the reading process's code (ReadingProcessTest guards that). A handle is Nuqta's own id for one native session (its
 * stop flag, its progress count and, after [load], the model), never handed out twice. A handle [create] did not return,
 * or one already freed, reaches no native code: [load] and [read] fail with "no session", the rest do nothing.
 */
object Nuqta {
    /** True only when this CPU has the dotprod instructions libnuqta.so is built for. Reads /proc/self/auxv, never the library. */
    fun supported(): Boolean = supported(File("/proc/self/auxv"))

    /**
     * A new session with no model. Loads libnuqta.so on first use, so call it only after [supported] is true. Throws
     * IllegalStateException with the native reason when no session can be made.
     */
    fun create(): Long {
        library
        refused = null
        val pointer = nativeCreate()
        check(pointer != 0L) { lastError() }
        val id = ids.getAndIncrement()
        synchronized(sessions) { sessions[id] = pointer }
        return id
    }

    /** Blocks while it loads both files; false on failure or [stop], the reason in [lastError]. */
    fun load(handle: Long, model: String, mmproj: String, threads: Int): Boolean {
        val session = session(handle) ?: return false
        return nativeLoad(session, model.toByteArray(Charsets.UTF_8), mmproj.toByteArray(Charsets.UTF_8), threads)
    }

    /**
     * Blocks while it reads one page: [rgb] is 3 bytes a pixel, R, G, B, rows top to bottom, no padding. [text] gets each
     * new token's text on this thread. Null on failure, the reason in [lastError]; a STOPPED read has no text.
     */
    fun read(handle: Long, rgb: ByteArray, width: Int, height: Int, text: Text): Read? {
        require(width > 0 && height > 0 && rgb.size.toLong() == width.toLong() * height * 3) { "rgb is not $width x $height x 3 bytes" }
        val session = session(handle) ?: return null
        val pieces = Pieces(text)
        val read = nativeRead(session, rgb, width, height, PROMPT, pieces) ?: return null
        val end = End.entries[read[0].toInt()]
        return Read(if (end == End.STOPPED) "" else pieces.text.toString(), read[1].toInt(), read[2].toInt(), read[3], read[4], end)
    }

    /** Any thread: stops the running load or read; latched until the next [load] or [read] starts. */
    fun stop(handle: Long) {
        synchronized(sessions) { sessions[handle]?.let(::nativeStop) }
    }

    /** Any thread: a count that rises while a load or read makes progress. */
    fun progress(handle: Long): Long = synchronized(sessions) { sessions[handle]?.let(::nativeProgress) } ?: 0L

    /** Any thread: true while [load] runs. */
    fun loading(handle: Long): Boolean = synchronized(sessions) { sessions[handle]?.let(::nativeLoading) } ?: false

    /** Only after [load] or [read] has returned and any thread calling [stop] or [progress] has ended. A second free does nothing. */
    fun free(handle: Long) {
        synchronized(sessions) { sessions.remove(handle)?.let(::nativeFree) }
    }

    fun lastError(): String = refused ?: String(nativeLastError(), Charsets.UTF_8)

    /** The threads a read uses on this phone. */
    fun threads(): Int = threads(File("/sys/devices/system/cpu"), Runtime.getRuntime().availableProcessors())

    fun interface Text {
        fun piece(text: String)
    }

    data class Read(val text: String, val tokens: Int, val imageTokens: Int, val promptMs: Long, val writeMs: Long, val end: End)

    enum class End { EOS, CAP, STOPPED }

    /** The exact bytes the GGUF's chat template writes for the one user message, as the scored host harness sent them. */
    internal val PROMPT: ByteArray = ("<|im_start|>user\n<__media__>Transcribe the Arabic text in this image exactly as written. " +
        "Include only the diacritics (tashkeel) that are visible in the image.<|im_end|>\n" +
        "<|im_start|>assistant\n<think>\n\n</think>\n\n").toByteArray(Charsets.UTF_8)

    internal fun supported(auxv: File): Boolean = (hwcap(auxv) ?: 0L) and HWCAP_ASIMDDP != 0L

    /** AT_HWCAP from [auxv]'s 64-bit little-endian type and value pairs, read up to AT_NULL; null when it cannot. */
    internal fun hwcap(auxv: File): Long? {
        val words = try {
            ByteBuffer.wrap(auxv.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        } catch (_: IOException) {
            return null
        }
        var hwcap: Long? = null
        while (words.remaining() >= 16) {
            val type = words.getLong()
            val value = words.getLong()
            if (type == AT_NULL) return hwcap
            if (type == AT_HWCAP) hwcap = value
        }
        return null
    }

    /** The fast cores, as the Nuqta app's performanceCores: those at 75% or more of the highest max frequency, 2 to 6. */
    internal fun threads(cpus: File, processors: Int): Int {
        val khz = cpus.listFiles().orEmpty().filter { CPU.matches(it.name) }.mapNotNull { cpu ->
            try {
                File(cpu, "cpufreq/cpuinfo_max_freq").readText().trim().toLongOrNull()
            } catch (_: IOException) {
                null
            }
        }
        val fastest = khz.maxOrNull() ?: return minOf(4, processors)
        return khz.count { it * 4 >= fastest * 3 }.coerceIn(2, 6)
    }

    /** For the host tests: this read's yields, the model's and the mmproj's load ticks, decode ticks, and 1 with a model. */
    internal fun counts(handle: Long): LongArray = synchronized(sessions) { sessions[handle]?.let(::nativeCounts) } ?: LongArray(5)

    /** Each live id's native session pointer, which no caller ever holds. Ids count up from 1 and are never reused. */
    private val sessions = HashMap<Long, Long>()
    private val ids = AtomicLong(1)

    /** "no session" after a load or read on an id that is not live; null once one reaches its session. */
    @Volatile private var refused: String? = null

    /** The native session behind [handle], or null with [refused] set. */
    private fun session(handle: Long): Long? =
        synchronized(sessions) { sessions[handle] }.also { refused = if (it == null) "no session" else null }

    /** Gathers what nuqta_jni.cpp hands over once per new token: complete UTF-8 sequences only. */
    private class Pieces(private val receiver: Text) {
        val text = StringBuilder()

        @Suppress("unused") // Called from nuqta_jni.cpp.
        fun bytes(piece: ByteArray) {
            val decoded = String(piece, Charsets.UTF_8)
            text.append(decoded)
            receiver.piece(decoded)
        }
    }

    private const val AT_NULL = 0L
    private const val AT_HWCAP = 16L
    private const val HWCAP_ASIMDDP = 1L shl 20
    private val CPU = Regex("cpu[0-9]+")

    private val library by lazy { System.loadLibrary("nuqta") }

    @JvmStatic private external fun nativeCreate(): Long
    @JvmStatic private external fun nativeLoad(handle: Long, model: ByteArray, mmproj: ByteArray, threads: Int): Boolean
    @JvmStatic private external fun nativeRead(handle: Long, rgb: ByteArray, width: Int, height: Int, prompt: ByteArray, pieces: Pieces): LongArray?
    @JvmStatic private external fun nativeStop(handle: Long)
    @JvmStatic private external fun nativeProgress(handle: Long): Long
    @JvmStatic private external fun nativeLoading(handle: Long): Boolean
    @JvmStatic private external fun nativeFree(handle: Long)
    @JvmStatic private external fun nativeLastError(): ByteArray
    @JvmStatic private external fun nativeCounts(handle: Long): LongArray
}
