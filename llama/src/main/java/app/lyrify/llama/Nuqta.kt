package app.lyrify.llama

import java.io.File

/** Red stub (S1): the surface of design D, nothing behind it yet. */
object Nuqta {
    fun supported(): Boolean = supported(File("/proc/self/auxv"))

    fun create(): Long {
        library
        return nativeCreate()
    }

    fun load(handle: Long, model: String, mmproj: String, threads: Int): Boolean = nativeLoad(handle, model, mmproj, threads)

    fun read(handle: Long, rgb: ByteArray, width: Int, height: Int, text: Text): Read? = null

    fun stop(handle: Long) = nativeStop(handle)

    fun progress(handle: Long): Long = nativeProgress(handle)

    fun loading(handle: Long): Boolean = nativeLoading(handle)

    fun free(handle: Long) = nativeFree(handle)

    fun lastError(): String = nativeLastError()

    fun threads(): Int = threads(File("/sys/devices/system/cpu"), Runtime.getRuntime().availableProcessors())

    fun interface Text {
        fun piece(text: String)
    }

    data class Read(val text: String, val tokens: Int, val imageTokens: Int, val promptMs: Long, val writeMs: Long, val end: End)

    enum class End { EOS, CAP, STOPPED }

    internal val PROMPT: ByteArray = ByteArray(0)

    internal fun supported(auxv: File): Boolean = false

    internal fun threads(cpus: File, processors: Int): Int = 0

    internal fun counts(handle: Long): LongArray = nativeCounts(handle)

    private val library by lazy { System.loadLibrary("nuqta") }

    @JvmStatic private external fun nativeCreate(): Long
    @JvmStatic private external fun nativeLoad(handle: Long, model: String, mmproj: String, threads: Int): Boolean
    @JvmStatic private external fun nativeStop(handle: Long)
    @JvmStatic private external fun nativeProgress(handle: Long): Long
    @JvmStatic private external fun nativeLoading(handle: Long): Boolean
    @JvmStatic private external fun nativeFree(handle: Long)
    @JvmStatic private external fun nativeLastError(): String
    @JvmStatic private external fun nativeCounts(handle: Long): LongArray
}
