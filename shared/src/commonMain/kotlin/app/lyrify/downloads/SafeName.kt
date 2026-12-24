package app.lyrify.downloads

/** What no folder's or file's name may hold. */
val NOT_IN_NAMES: Regex = Regex("""[\\/:*?"<>|\p{Cntrl}]""")
private val EXTENSION_LIKE = Regex("[A-Za-z0-9]{1,8}")
private const val MAX_FILE_NAME = 120
private const val MAX_FILE_NAME_BYTES = 200
private const val FALLBACK = "download"

/**
 * [name] (yt-dlp's) as a file name with the extension [ext]: its own extension-like ending taken off, then no path or
 * reserved signs, no leading dot, not too long.
 */
fun safeName(name: String, ext: String): String {
    val stem = name.substringAfterLast('.', "").takeIf(EXTENSION_LIKE::matches)?.let { name.substringBeforeLast('.') } ?: name
    val base = stem.replace(NOT_IN_NAMES, "_").replace(Regex("\\s+"), " ").trim { it == ' ' || it == '.' }.take(MAX_FILE_NAME)
        // Counted as the disk counts a name too, in UTF-8 bytes, with room for " (2)" and a hidden ".part" (c5); never half a character.
        .let { name -> generateSequence(name) { it.dropLast(1) }.first { it.encodeToByteArray().size <= MAX_FILE_NAME_BYTES && it.lastOrNull()?.isHighSurrogate() != true } }
        .trim()
    return "${base.ifEmpty { FALLBACK }}.$ext"
}
