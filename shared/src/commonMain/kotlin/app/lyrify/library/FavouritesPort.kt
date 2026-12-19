@file:kotlin.jvm.JvmName("FavouritesPortShared")

package app.lyrify.library

/** A collection whose page has a heart: favouriting it is apart from favouriting its songs. */
enum class CollectionKind { ALBUM, ARTIST, FOLDER, PLAYLIST }

/** A favourite collection; [key] is its key in the library (an album's, an artist's name, a folder's path, a playlist's id). */
data class FavouriteCollection(val kind: CollectionKind, val key: String)
