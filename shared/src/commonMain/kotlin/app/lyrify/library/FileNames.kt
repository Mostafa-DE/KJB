package app.lyrify.library

/** The names of files KJB saves: the same on both phones, so a song keeps its name between them. */
object FileNames {
    /** Signs a phone, a card or a computer refuses in a name, and control characters. */
    val NOT_IN_NAMES: Regex = Regex("""[\\/:*?"<>|\u0000-\u001F\u007F-\u009F]""")

    /** What `\s` is on Android, spelled out, as on the iPhone it is ASCII only. */
    private val SPACES = Regex("""[\s\u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000]+""")
    private const val MAX_FILE_NAME = 120
    private const val MAX_FILE_NAME_BYTES = 200

    /**
     * [name] without an extension, or a folder's, as a name a file can have: no path or reserved signs, no dot at either
     * end, not too long; [fallback] when nothing is left.
     */
    fun safe(name: String, fallback: String): String =
        name.replace(NOT_IN_NAMES, "_").replace(SPACES, " ").trim { it == ' ' || it == '.' }.take(MAX_FILE_NAME)
            // Counted as the disk counts a name too, in UTF-8 bytes, with room for " (2)" and a hidden ".part" (c5); never half a character.
            .let { cut -> generateSequence(cut) { it.dropLast(1) }.first { it.encodeToByteArray().size <= MAX_FILE_NAME_BYTES && it.lastOrNull()?.isHighSurrogate() != true } }
            .trim()
            .ifEmpty { fallback }
}
