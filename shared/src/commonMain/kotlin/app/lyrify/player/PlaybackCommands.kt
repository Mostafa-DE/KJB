@file:kotlin.jvm.JvmName("PlaybackCommandsShared")

package app.lyrify.player

import kotlinx.serialization.Serializable

/**
 * What a list in the app is, as the source of a queue; OPENED: files another app opened in KJB (player/OpenedFiles.kt).
 * A [BOOK] queue (its key the book's id) plays in book mode (books/). [SUGGESTIONS]: a list KJB suggested (For you, More
 * like this; suggestions/), its [QueueSource.name] the page's title. [HUDDLE]: a card a friend sent (huddle/), its key the
 * card's id and its name the friend's, as you see it ("From Wren"). [CAMP]: a Camp a member listens along to (huddle/Camp.kt,
 * spec 2.7), its key the Camp's id and its name the host's.
 */
enum class SourceKind { SONGS, ALBUM, ARTIST, FOLDER, GENRE, PLAYLIST, FAVOURITES, MOST_PLAYED, RECENTLY_PLAYED, RECENTLY_ADDED, SEARCH, PICKED, OPENED, BOOK, SUGGESTIONS, HUDDLE, NOT_PLAYED, CAMP }

/**
 * The place in the app a queue was made from. [kind] and [key] tell one place from another ([Queue.from]: a book's own
 * queue, the car's lists as the app's). [name] is shown after the kind ("Album · Harbour Glass").
 */
@Serializable
data class QueueSource(val kind: SourceKind, val key: String, val name: String)

/** The Songs tab, whatever its sort and filter: one place (a new order is a new list there). The car's Songs is its own. */
val SongsTabSource: QueueSource = QueueSource(SourceKind.SONGS, "songs", "")

/** Songs picked by hand (a selection's Play, Play next or Add to queue without a queue), [name] ("3 songs"): one place. */
fun pickedSource(name: String): QueueSource = QueueSource(SourceKind.PICKED, "picked", name)
