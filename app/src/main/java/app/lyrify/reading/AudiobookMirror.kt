package app.lyrify.reading

import app.lyrify.SecureRandom
import app.lyrify.books.BookState
import app.lyrify.library.LibraryState
import app.lyrify.player.SongState
import app.lyrify.stats.LoggedPlay
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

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

/**
 * One mirror pass; null for a library that is not `Ready`, which changes nothing (3.1). A bookmark gone from
 * `song-state.json` while its part's file is here was removed by the person and is deleted on the record too; one dropped
 * with its file stays. Every row it makes from a thing of this device's has an id made from it, so a later pass finds it.
 */
fun Shelf.mirrored(input: MirrorInput, random: SecureRandom, clock: ShelfClock): Mirrored? {
    val library = (input.library as? LibraryState.Ready)?.library ?: return null
    val books = library.books.associateBy { it.id }
    val read = libraryRead(library.books.map { book -> LiveBook(book.id, book.title, book.parts.map { LivePart(it.path, input.keys[it.path], it.durationMs.coerceAtLeast(0)) }) }, input.picks, random, clock)
    val before = read.shelf.identity()
    val keyless = read.attached.filterKeys { id -> books.getValue(id).parts.any { it.path !in input.keys } }.values.flatMap(before::groupOf).toSet()
    var shelf = read.shelf.autoWritten(keyless, clock)
    val identity = shelf.identity()
    val onDisk = (read.paths.filterKeys(input.onDisk).values.map { shelf.resolved(it.second) } + input.paths.filterValues { it.any(input.onDisk) }.keys.map { shelf.resolved(it.second) }).toSet()
    val here = shelf.records.keys.map(identity::groupOf).distinct().mapNotNull { members ->
        val pathMember = shelf.placePath(members, onDisk)
        shelf = shelf.reported(members, pathMember, clock)
        members.first().takeIf { pathMember != null }
    }.toSet()
    read.attached.forEach { (id, survivor) ->
        val book = books.getValue(id)
        val members = identity.groupOf(survivor)
        if (shelf.groupField(members, "author") == null) book.author?.let { shelf = shelf.edited(members, "author", JsonPrimitive(it.take(BookState.MAX_TITLE)), clock) }
        val state = input.books ?: return@forEach
        val entry = state.entryOf(book) ?: return@forEach
        if (entry.lastPlayedAt != null) {
            val at = state.placeOf(book)
            input.keys[book.parts[at.partIndex].path]?.let { key ->
                val place = Place.Audio(key, at.positionMs)
                val mine = shelf.rowsOf(members).filter { it.device == clock.device && it.savedAt != null }.maxByOrNull { it.savedAt!! }?.place
                if (mine != place) shelf = shelf.moved(members, shelf.placePath(members, onDisk), place, clock)
            }
        }
        val finishedAt = (shelf.groupField(members, "finishedAt") as? JsonPrimitive)?.longOrNull
        if (entry.finished && finishedAt == null) shelf = shelf.edited(members, "finishedAt", JsonPrimitive(entry.lastPlayedAt ?: clock.now()), clock)
        if (!entry.finished && finishedAt != null) shelf = shelf.edited(members, "finishedAt", JsonNull, clock)
    }
    input.songs?.let { songs -> shelf = shelf.bookmarked(songs, read, books.mapValues { it.value.parts.map { part -> part.path } }, identity, input.keys, onDisk, clock) }
    input.plays?.let { plays ->
        val owners = mutableMapOf<String, ShelfId>()
        input.paths.forEach { (owner, list) -> list.forEach { owners[it] = owner.first } }
        read.attached.forEach { (id, survivor) ->
            val book = books.getValue(id)
            input.books?.entryOf(book)?.parts?.forEach { owners.putIfAbsent(it, survivor) }
            book.parts.forEach { owners[it.path] = read.paths[it.path]?.first ?: survivor }
        }
        val heard = plays.filter { !it.isShort && !it.imported && it.song.path in owners }
        heard.filter { it.startedAt < input.since }.groupBy { owners.getValue(it.song.path) to dayOf(it, input.zone) }.forEach { (at, day) ->
            val id = mirrorId("day", clock.device.hex, at.first.hex, at.second)
            if (id !in shelf.sessions) shelf = shelf.ran(id, at.first, day.minOf { it.startedAt }, day.maxOf { it.startedAt + it.heardMs }, day.sumOf { it.heardMs }, null, null, clock)
        }
        heard.filter { it.startedAt >= input.since }.forEach { play ->
            val id = mirrorId("play", clock.device.hex, play.song.path, play.startedAt.toString())
            val end = play.startedAt + play.heardMs
            if (shelf.sessions[id]?.end != end) shelf = shelf.ran(id, owners.getValue(play.song.path), play.startedAt, end, play.heardMs, null, play.end?.atMs, clock)
        }
    }
    return Mirrored(read.copy(shelf = shelf), here)
}

/**
 * `song-state.json`'s bookmarks on the parts of each attached book ([parts], by book id) as BOOKMARK annotations, a
 * changed note edited; one of this device's gone from it while its part's key is [onDisk] deleted (9.2).
 */
private fun Shelf.bookmarked(songs: SongState, read: LibraryRead, parts: Map<String, List<String>>, identity: Identity, keys: Map<String, String>, onDisk: Set<String>, clock: ShelfClock): Shelf {
    var shelf = this
    val live = mutableSetOf<ShelfId>()
    read.attached.forEach { (id, survivor) ->
        val members = identity.groupOf(survivor)
        parts.getValue(id).forEach { path ->
            val key = keys[path] ?: return@forEach
            songs.bookmarksOf(path).forEach { mark ->
                val note = mirrorId("bookmark", clock.device.hex, mark.id.toString())
                live += note
                val row = shelf.annotations[note]
                val written = when {
                    row == null -> Stamp(clock.next(), clock.device).let { stamp ->
                        // A bookmark's spot has the shape of an audio place (2.2's Spot.Audio).
                        val fields = mapOf(
                            "kind" to JsonPrimitive("BOOKMARK"), "note" to JsonPrimitive(mark.note), "anchor" to JsonObject(mapOf("spot" to Place.Audio(key, mark.positionMs).toJson())),
                            "createdAt" to JsonPrimitive(mark.addedAt), "deleted" to JsonPrimitive(false), "bookmarkId" to JsonPrimitive(mark.id),
                        )
                        Annotation(note, shelf.pathMember(members, key) ?: survivor, JsonObject(fields), mapOf("note" to stamp, "anchor" to stamp, "deleted" to stamp))
                    }
                    row.note != mark.note -> row.edited("note", JsonPrimitive(mark.note), clock.past(clock.next(), row.stamps["note"]))
                    else -> null
                }
                written?.let { shelf = shelf.copy(annotations = shelf.annotations + (note to it)) }
            }
        }
    }
    val gone = shelf.annotations.values.filter { row ->
        val mark = (row.fields["bookmarkId"] as? JsonPrimitive)?.longOrNull
        val spot = ((row.fields["anchor"] as? JsonObject)?.get("spot")?.jsonObject?.let(Place::of) as? Place.Audio)?.partKey
        !row.deleted && row.id !in live && mark != null && mirrorId("bookmark", clock.device.hex, mark.toString()) == row.id && spot != null && shelf.resolved(spot) in onDisk
    }
    return gone.fold(shelf) { done, row -> done.copy(annotations = done.annotations + (row.id to row.edited("deleted", JsonPrimitive(true), clock.past(clock.next(), row.stamps["deleted"])))) }
}

/** The day [play] started on, by the zone it was logged in, else the phone's. */
private fun dayOf(play: LoggedPlay, zone: ZoneId): String =
    Instant.ofEpochMilli(play.startedAt).atZone(play.zoneOffsetMinutes?.let { ZoneOffset.ofTotalSeconds(it * 60) } ?: zone).toLocalDate().toString()

/** An id made from [words], so the mirror makes the same row from the same bookmark, day or play every pass. */
private fun mirrorId(vararg words: String): ShelfId =
    ShelfId(MessageDigest.getInstance("SHA-256").digest(words.joinToString("\u0000").encodeToByteArray()).take(16).joinToString("") { "%02x".format(it) })
