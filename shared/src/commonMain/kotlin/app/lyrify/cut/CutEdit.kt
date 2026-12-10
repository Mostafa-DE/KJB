@file:kotlin.jvm.JvmName("CutEditShared")

package app.lyrify.cut

/** The songs KJB offers to cut: files of the formats every phone decodes (Android's supported media formats). */
object CutFormats {
    private val EXTENSIONS: Set<String> = setOf("mp3", "m4a", "mp4", "aac", "flac", "ogg", "oga", "opus", "wav", "3gp", "amr", "mka", "webm")

    fun reads(path: String): Boolean {
        val name = path.substringAfterLast('/')
        return '.' in name && name.substringAfterLast('.').lowercase() in EXTENSIONS
    }
}
