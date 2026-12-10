package app.lyrify.reading

import app.lyrify.SecureRandom
import app.lyrify.books.BookState
import app.lyrify.library.LibraryState
import app.lyrify.player.SongState
import app.lyrify.stats.LoggedPlay
import java.time.ZoneId

// S1's mirror (lyrify-bench handoff/readalong/reader-design-r12a.md 9.2, before A10): at each Ready library read it
// copies `books.json`'s places and finished, `song-state.json`'s book-part bookmarks and the book log's plays onto the
// records, as this device's writes. Those files stay the player's own until S7 moves them.

/**
 * What one pass reads: the [library], `books.json` and `song-state.json` once read (null until then, or when unreadable:
 * their part waits), each part path's content key as keyed so far ([keys]), each stored part's last known [paths], what
 * is [onDisk], this device's Conflict [picks], the book log's [plays] (null when unreadable), when S1 first ran here
 * ([since]: plays before it become one session a day) and the phone's [zone].
 */
data class MirrorInput(
    val library: LibraryState,
    val books: BookState?,
    val songs: SongState?,
    val keys: Map<String, String>,
    val paths: Map<Pair<ShelfId, String>, List<String>>,
    val onDisk: (String) -> Boolean,
    val picks: Map<Pair<String, ShelfId>, Boolean>,
    val plays: List<LoggedPlay>?,
    val since: Long,
    val zone: ZoneId,
)

/** A pass: the library read with the shelf as the pass left it, and the survivors of the groups with a file here (3.1 Presence). */
data class Mirrored(val read: LibraryRead, val here: Set<ShelfId>)

/** One mirror pass (stub). */
fun Shelf.mirrored(input: MirrorInput, random: SecureRandom, clock: ShelfClock): Mirrored? {
    if (input.library !is LibraryState.Ready) return null
    return Mirrored(LibraryRead(this, emptyMap(), emptyMap(), emptyMap(), emptyList()), emptySet())
}
