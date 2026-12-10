@file:kotlin.jvm.JvmName("ImportFormatsShared")

package app.lyrify.backup

/**
 * A song an import names: where the file said it is ([location], as written, for the "not found" list), where that
 * points ([path]: absolute, or below a root this phone does not know, as M3u.matchPath in :app gives it; null for a
 * stream's URL), and whatever the file said of it. Anything may be missing: a missing clue is skipped when matching,
 * never a mismatch.
 */
data class ImportSong(
    val location: String,
    val path: String?,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long? = null,
    val sizeBytes: Long? = null,
    /** "Artist - Title" in one text (m3u's `#EXTINF`, pls's `TitleN`), read two ways when matching. */
    val info: String? = null,
    /** Where it is below its storage root ("Music/Rips/01 Song.mp3"), when the file says so apart from [path]: Musicolet's. */
    val relativePath: String? = null,
    /** Its MediaStore id on the phone the file was made on: Musicolet's, found again only with the same file name. */
    val mediaStoreId: Long? = null,
) {
    /** How the "not found" list shows it: its title and artist, else [info], else the file's name. */
    val label: String get() = title?.let { listOfNotNull(it, artist).joinToString(" · ") } ?: info ?: location.substringAfterLast('/').substringAfterLast('\\')
}
