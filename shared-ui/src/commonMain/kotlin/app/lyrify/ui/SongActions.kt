@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import app.lyrify.huddle.Messages
import app.lyrify.library.CollectionKind
import app.lyrify.library.FavouriteCollection
import app.lyrify.library.FavouritesPort
import app.lyrify.library.Library
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistStore
import app.lyrify.library.PlaylistsState
import app.lyrify.library.SongRef
import app.lyrify.newCollator
import app.lyrify.player.PlayNextTo
import app.lyrify.player.PlaybackCommands
import app.lyrify.player.QueueSource
import app.lyrify.player.QueueTarget
import app.lyrify.player.SourceKind
import app.lyrify.player.Undo
import app.lyrify.player.moodSource
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.book_source
import app.lyrify.sharedui.camp_queue
import app.lyrify.sharedui.huddle_from
import app.lyrify.sharedui.lib_added_already
import app.lyrify.sharedui.lib_added_songs
import app.lyrify.sharedui.lib_added_to
import app.lyrify.sharedui.lib_added_to_queue
import app.lyrify.sharedui.lib_all_already_in
import app.lyrify.sharedui.lib_already_in
import app.lyrify.sharedui.lib_favourites
import app.lyrify.sharedui.lib_favourites_added
import app.lyrify.sharedui.lib_favourites_removed
import app.lyrify.sharedui.lib_folder_hidden
import app.lyrify.sharedui.lib_hidden
import app.lyrify.sharedui.lib_hidden_songs
import app.lyrify.sharedui.lib_made
import app.lyrify.sharedui.lib_most_played
import app.lyrify.sharedui.lib_not_played
import app.lyrify.sharedui.lib_not_saved
import app.lyrify.sharedui.lib_playlist_deleted
import app.lyrify.sharedui.lib_plays_next
import app.lyrify.sharedui.lib_recently_added
import app.lyrify.sharedui.lib_recently_played
import app.lyrify.sharedui.lib_removed_from
import app.lyrify.sharedui.lib_removed_from_queue
import app.lyrify.sharedui.lib_renamed
import app.lyrify.sharedui.lib_shown_again
import app.lyrify.sharedui.lib_shown_again_songs
import app.lyrify.sharedui.lib_source_album
import app.lyrify.sharedui.lib_source_artist
import app.lyrify.sharedui.lib_source_folder
import app.lyrify.sharedui.lib_source_genre
import app.lyrify.sharedui.lib_source_picked
import app.lyrify.sharedui.lib_source_playlist
import app.lyrify.sharedui.lib_source_search
import app.lyrify.sharedui.lib_undo
import app.lyrify.sharedui.library_tab_songs
import app.lyrify.sharedui.open_queue
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

// Song actions, the one door: the song sheet's rows, Add to's targets, each action, and its toast with Undo. The sheets
// that ask for them are drawn by SongSheetsHost.kt.

/**
 * The parts of the song sheet, in the order they show (the player's "⋯" since user feedback 2026-11-25 item 86, every
 * list's since the owner's 4.2 notes item 6): Add to, Share and Send as three big buttons on top; a suggestion's own
 * choices and the heart across the sheet; Go to, Playback and Edit under their titles, two to a row; and the rows that
 * take the song out apart at the bottom.
 */
enum class SheetPart { TOP, WIDE, GO_TO, PLAYBACK, EDIT, TRASH }

/** The song sheet's rows, in the order they show, each in its [part]: the player's ([playerMenuRows]) and the lists' ([sheetRows]). */
enum class SheetRow(val part: SheetPart) {
    ADD_TO(SheetPart.TOP),
    SHARE(SheetPart.TOP),
    SEND(SheetPart.TOP),
    NOT_NOW(SheetPart.WIDE),
    NEVER(SheetPart.WIDE),
    WHY(SheetPart.WIDE),
    FAVOURITE(SheetPart.WIDE),
    ALBUM(SheetPart.GO_TO),
    ARTIST(SheetPart.GO_TO),
    MORE_LIKE(SheetPart.GO_TO),
    PLAY_NEXT(SheetPart.PLAYBACK),
    KEEP_MOOD(SheetPart.PLAYBACK),
    SPEED(SheetPart.PLAYBACK),
    SLEEP(SheetPart.PLAYBACK),
    REPEAT_PART(SheetPart.PLAYBACK),
    BOOKMARK(SheetPart.PLAYBACK),
    BOOKMARKS(SheetPart.PLAYBACK),
    PLAY_ON(SheetPart.PLAYBACK),
    EQUALIZER(SheetPart.PLAYBACK),
    LYRICS(SheetPart.EDIT),
    TONE(SheetPart.EDIT),
    CUT(SheetPart.EDIT),
    SONG_INFO(SheetPart.EDIT),
    EDIT_TAGS(SheetPart.EDIT),
    COVERS_TAGS(SheetPart.EDIT),
    BOOK(SheetPart.EDIT),
    REMOVE_FROM_QUEUE(SheetPart.TRASH),
    REMOVE_FROM_PLAYLIST(SheetPart.TRASH),
    HIDE(SheetPart.TRASH),
    MOVE_TO_TRASH(SheetPart.TRASH),
}

/**
 * The rows the song sheet shows when opened at [place]: the player's sheet less the player's own rows (Speed, Sleep and
 * the rest change how the song playing plays), with the lists' own. Go to album and Go to artist when their pages exist
 * ([album], [artist]); [coversTags]: its slot is filled ([SongSheetSlots]); an empty slot's row does not show. Cut only
 * for a song KJB can [cut] (a format the phone decodes, not a book). One Share for every song: Song or Lyrics is asked
 * from it for a song with lyrics ([ShareChoice]). More like this and Keep this mood (4.2) for every song; a
 * [suggested] song's own choices (a suggestion's list, or a queue's song Autoplay, Smart shuffle or a mood put there),
 * under the big buttons. Remove from playlist only in a playlist, Remove from queue only in a queue. Play next while there is
 * one ([playNext], [rememberPlayNextTo]).
 */
fun sheetRows(place: SheetPlace, album: Boolean, artist: Boolean, coversTags: Boolean, cut: Boolean = false, suggested: Boolean = place is SheetPlace.Suggestion, playNext: Boolean = true): List<SheetRow> =
    SheetRow.entries.filter { row ->
        when (row) {
            SheetRow.PLAY_NEXT -> playNext
            SheetRow.ALBUM -> album
            SheetRow.ARTIST -> artist
            SheetRow.CUT -> cut
            SheetRow.COVERS_TAGS -> coversTags
            SheetRow.REMOVE_FROM_QUEUE -> place is SheetPlace.Queue
            SheetRow.REMOVE_FROM_PLAYLIST -> place is SheetPlace.Playlist
            SheetRow.NOT_NOW, SheetRow.NEVER, SheetRow.WHY -> suggested
            SheetRow.SPEED, SheetRow.SLEEP, SheetRow.REPEAT_PART, SheetRow.BOOKMARK, SheetRow.BOOKMARKS, SheetRow.PLAY_ON, SheetRow.EQUALIZER -> false
            else -> true
        }
    }

/** The rows of an album's or an artist's "⋯", in the order they show. */
enum class CollectionRow { PLAY_NEXT, ADD_TO, SHUFFLE, SEND, GO_TO_ARTIST, COVERS_TAGS, EDIT_ALBUM, RENAME_ARTIST, MERGE_WITH }

/**
 * An album's "⋯": Send to a friend (Huddle), Go to artist when its artist has a page ([artistPage]), Covers & tags when
 * its slot is filled, Play next while there is one ([playNext], [rememberPlayNextTo]). [addTo], [send] and [edit]: what
 * this phone's KJB has ([UiFeatures]).
 */
fun albumRows(artistPage: Boolean, coversTags: Boolean, playNext: Boolean = true, addTo: Boolean = true, send: Boolean = true, edit: Boolean = true): List<CollectionRow> = CollectionRow.entries.filter { row ->
    when (row) {
        CollectionRow.PLAY_NEXT -> playNext
        CollectionRow.ADD_TO -> addTo
        CollectionRow.SEND -> send
        CollectionRow.GO_TO_ARTIST -> artistPage
        CollectionRow.COVERS_TAGS -> coversTags
        CollectionRow.EDIT_ALBUM -> edit
        CollectionRow.RENAME_ARTIST, CollectionRow.MERGE_WITH -> false
        else -> true
    }
}

/** An artist's "⋯", Play next while there is one ([playNext], [rememberPlayNextTo]); [addTo] and [edit] as [albumRows]'. */
fun artistRows(playNext: Boolean = true, addTo: Boolean = true, edit: Boolean = true): List<CollectionRow> = listOfNotNull(
    CollectionRow.PLAY_NEXT.takeIf { playNext },
    CollectionRow.ADD_TO.takeIf { addTo },
    CollectionRow.SHUFFLE,
    CollectionRow.RENAME_ARTIST.takeIf { edit },
    CollectionRow.MERGE_WITH.takeIf { edit },
)

/** What the rows of an album's or an artist's "⋯" do, each on the page's collection. */
interface CollectionActions {
    fun playNext()

    fun addTo()

    fun shuffle()

    fun send()

    fun goToArtist()

    fun coversTags()

    fun editAlbum()

    fun renameArtist()

    fun mergeWith()
}

/** Does what [row] says. */
fun CollectionActions.act(row: CollectionRow) = when (row) {
    CollectionRow.PLAY_NEXT -> playNext()
    CollectionRow.ADD_TO -> addTo()
    CollectionRow.SHUFFLE -> shuffle()
    CollectionRow.SEND -> send()
    CollectionRow.GO_TO_ARTIST -> goToArtist()
    CollectionRow.COVERS_TAGS -> coversTags()
    CollectionRow.EDIT_ALBUM -> editAlbum()
    CollectionRow.RENAME_ARTIST -> renameArtist()
    CollectionRow.MERGE_WITH -> mergeWith()
}

/** One place in the Add to sheet, in the order they show. */
sealed interface AddTarget {
    data object Camp : AddTarget

    data object PlayNext : AddTarget

    /** "Add to end" of the queue [playing]; with none playing, "Add to queue" makes one of the songs. */
    data class AddToQueue(val playing: QueueTarget?) : AddTarget

    data class Queue(val queue: QueueTarget) : AddTarget

    data object NewQueue : AddTarget

    data object Favourites : AddTarget

    data class ToPlaylist(val playlist: Playlist) : AddTarget

    data object NewPlaylist : AddTarget
}

/**
 * The Add to sheet's places, the queues first: Play next and Add to end of the queue playing (without one they make a
 * queue of the songs), then the other queues in [queues]' order (the Queues page's) and New queue, then
 * Favourites, then the user's [playlists] by name and New playlist. In a Camp this phone may add to ([camp], its id), the
 * Camp queue before them all (ma1). This phone's copy of its Camp queue ([copy] among other queues, [playingCopy] while
 * playing; [camp] by default) is never a place: no Add to end while it plays (tl3), nor that queue among the others (u3
 * fix 2). Play next only where it goes to the queue playing ([playNext], [playNextTo]): none while the copy plays and this
 * phone may not add to the Camp, and none while it goes to the Camp, as that is Add to the Camp too (M-18).
 */
fun addTargets(queues: List<QueueTarget>, playlists: List<Playlist>, camp: String? = null, copy: String? = camp, playingCopy: String? = copy, playNext: PlayNextTo? = PlayNextTo.QUEUE): List<AddTarget> {
    val collator = Comparator(newCollator()::compare)
    val playing = queues.firstOrNull { it.playing }
    val onCopy = playingCopy != null && playing?.camp == playingCopy
    // The Camp's own queue takes its songs from the Camp: Add to the Camp is the way in.
    return listOfNotNull(AddTarget.Camp.takeIf { camp != null }, AddTarget.PlayNext.takeIf { playNext == PlayNextTo.QUEUE }, AddTarget.AddToQueue(playing).takeUnless { onCopy }) +
        queues.filterNot { it.playing || copy != null && it.camp == copy }.map(AddTarget::Queue) +
        listOf(AddTarget.NewQueue, AddTarget.Favourites) +
        playlists.sortedWith(compareBy(collator) { it.name }).map(AddTarget::ToPlaylist) +
        AddTarget.NewPlaylist
}

/** [base], or "[base] 2", "[base] 3" and on: the first name none of [taken] has. */
fun nextName(base: String, taken: Collection<String>): String =
    generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }.first { it !in taken }

/** What a song action did, as its toast says it. */
sealed interface Said {
    data object PlaysNext : Said

    data object AddedToQueue : Said

    /** [count] songs added to [name]; [already] were there (a queue holds a song once). */
    data class AddedTo(val name: String, val count: Int, val already: Int = 0) : Said

    /** Every one of the [count] songs is in queue [name] already: nothing added. */
    data class AlreadyIn(val name: String, val count: Int) : Said

    data class Favourites(val added: Boolean) : Said

    /** A double tap on one that is a favourite already: it only ever adds, so nothing changed. */
    data object AlreadyFavourite : Said

    /** A double tap on nothing this phone can keep yet ([FavouriteTarget.Unavailable]): why. */
    data class Unavailable(val reason: String, val icon: Int) : Said

    /** The empty playlist [name] was made. */
    data class Made(val name: String) : Said

    data class RemovedFrom(val name: String) : Said

    data object RemovedFromQueue : Said

    data object Renamed : Said

    data object PlaylistDeleted : Said

    /** [count] songs hidden. */
    data class Hidden(val count: Int) : Said

    /** [count] songs shown again. */
    data class Unhidden(val count: Int) : Said

    /** A folder added to Folders to skip. */
    data object FolderHidden : Said

    /** The change could not be stored: nothing changed. */
    data object NotSaved : Said

    /** Play next while this phone hosts its Camp: [count] songs went to the Camp queue, or none could ([added] false); [title] names one. */
    data class CampAdded(val added: Boolean, val count: Int, val title: String) : Said
}

/** What a toast says after an action, and its Undo when the action can be taken back (false when that was not stored). */
class Outcome(val said: Said, val undo: (suspend () -> Boolean)? = null)

/**
 * What the song sheet, Add to, selection and collection pages do to songs, playlists and Favourites. Queues go through
 * [playback] (the player's own model, milestone P1); playlists and Favourites through [playlists] and [favourites]. Each
 * returns what its toast says, with Undo; null when nothing changed (the player has no queue yet).
 */
class SongActions(
    private val playback: PlaybackCommands,
    private val playlists: PlaylistStore,
    private val favourites: FavouritesPort = playlists,
    private val camp: suspend (List<SongRef>) -> Boolean? = { null },
) {
    /** Play next; while this phone is on its Camp copy, host or member ([camp] not null), the songs go to the Camp queue, as Add to Camp takes them. */
    suspend fun playNext(songs: List<SongRef>, title: String): Outcome? {
        val added = camp(songs) ?: return playback.playNext(songs)?.let { Outcome(Said.PlaysNext, it.asUndo()) }
        return Outcome(Said.CampAdded(added, minOf(songs.distinctBy { it.path }.size, Messages.CAMP_ADD_MAX), title))
    }

    fun addToQueue(songs: List<SongRef>): Outcome? = playback.addToQueue(songs)?.let { Outcome(Said.AddedToQueue, it.asUndo()) }

    /** Add to end of the queue [playing], as for any queue by name; with none playing, Add to queue makes one of [songs]. */
    fun addToEnd(playing: QueueTarget?, songs: List<SongRef>): Outcome? = playing?.let { addToQueue(it, songs) } ?: addToQueue(songs)

    fun addToQueue(queue: QueueTarget, songs: List<SongRef>): Outcome? {
        val added = playback.addToQueue(queue.id, songs) ?: return null
        if (added.added == 0) return Outcome(Said.AlreadyIn(queue.name, added.already))
        return Outcome(Said.AddedTo(queue.name, added.added, added.already), added.undo?.asUndo())
    }

    /** Keep this mood on [song]: a queue of its own named [name], songs like it after it. */
    fun keepMood(song: SongRef, name: String) = playback.keepMood(song, moodSource(name))

    fun newQueue(name: String, songs: List<SongRef>, source: QueueSource?): Outcome? =
        playback.newQueue(name, songs, source)?.let { Outcome(Said.AddedTo(name, songs.distinctBy { song -> song.path }.size), it.asUndo()) }

    /**
     * The heart for [songs]: all of them favourites already in [now], they all stop being one; else the others become
     * one. [now] has none after a failed read, so Undo takes back only what the stored ones say was changed: with no read,
     * nothing put on, as any of them may have been one, and all that was taken off, as a heart shows on only once read:
     * a list that is open keeps the hearts it had when a later read fails.
     */
    suspend fun favourite(songs: List<SongRef>, now: List<SongRef>): Outcome {
        val known = now.mapTo(HashSet()) { it.path }
        val adding = songs.any { it.path !in known }
        val change = (if (adding) songs.filterNot { it.path in known } else songs).distinctBy { it.path }
        val stored = playlists.stored()?.favouriteSongs?.mapTo(HashSet()) { it.path }
        if (!favourites.setSongs(change, adding)) return Outcome(Said.NotSaved)
        val changed = change.filter { (stored == null || it.path in stored) != adding }
        return Outcome(Said.Favourites(adding), suspend { favourites.setSongs(changed, !adding) }.takeIf { changed.isNotEmpty() })
    }

    /** The heart on a collection page. Its Undo after a failed read is as the songs' above. */
    suspend fun favourite(collection: FavouriteCollection, on: Boolean): Outcome {
        val was = playlists.stored()?.favouriteCollections?.contains(collection) ?: true
        if (!favourites.setCollection(collection, on)) return Outcome(Said.NotSaved)
        return Outcome(Said.Favourites(on), suspend { favourites.setCollection(collection, !on) }.takeIf { was != on })
    }

    /**
     * A double tap's heart ([FavouriteTarget]), which only ever adds: one not a favourite in [now] becomes one, with
     * Undo; one that is already (an artist also through a whole tag's heart, [artistHearts], read in [library]) stays as
     * it is, and the toast says so. While nothing can be read nobody knows which: it is saved as a new one, with no Undo.
     */
    suspend fun addFavourite(target: FavouriteTarget, now: PlaylistsState, library: Library?): Outcome = when (target) {
        is FavouriteTarget.Song ->
            if (now.favouriteSongs.any { it.path == target.ref.path }) Outcome(Said.AlreadyFavourite) else favourite(listOf(target.ref), now.favouriteSongs)
        is FavouriteTarget.Collection -> {
            val collection = target.collection
            val stored = now.favouriteCollections
            val on = if (collection.kind == CollectionKind.ARTIST && library != null) artistHearts(collection.key, stored, library).isNotEmpty() else collection in stored
            if (on) Outcome(Said.AlreadyFavourite) else favourite(collection, on = true)
        }
        is FavouriteTarget.Unavailable -> Outcome(Said.Unavailable(target.reason, target.icon))
    }

    /** An artist's heart taken off with a whole tag's that stood for them ([artistHeartOff]). Undo puts both back. */
    suspend fun favourite(change: HeartChange): Outcome {
        val stored = change.off.all { favourites.setCollection(it, false) } && change.on.all { favourites.setCollection(it, true) }
        if (!stored) return Outcome(Said.NotSaved)
        return Outcome(Said.Favourites(false)) { change.on.all { favourites.setCollection(it, false) } && change.off.all { favourites.setCollection(it, true) } }
    }

    // A playlist's Undo changes the playlist as it is then, never putting back a copy from before: a change made while the
    // toast was up (another page, an import, songs moved to the trash) stays.

    /** [songs] at the end of [playlist], even those already in it. Undo takes out what this appended. */
    suspend fun addToPlaylist(playlist: Playlist, songs: List<SongRef>): Outcome {
        if (!playlists.add(playlist.id, songs)) return Outcome(Said.NotSaved)
        return Outcome(Said.AddedTo(playlist.name, songs.size)) { playlists.edit(playlist.id) { it.copy(songs = withoutAppended(it.songs, songs)) } }
    }

    /** "New playlist" named [name] holding [songs] (none from the Playlists tab). */
    suspend fun newPlaylist(name: String, songs: List<SongRef>): Outcome {
        val made = playlists.create(name, songs) ?: return Outcome(Said.NotSaved)
        val said = if (songs.isEmpty()) Said.Made(made.name) else Said.AddedTo(made.name, songs.size)
        return Outcome(said) { playlists.delete(made.id) }
    }

    /** "Remove from playlist": the song at [position] in [playlist]. Undo puts it back at [position]. */
    suspend fun removeFromPlaylist(playlist: Playlist, position: Int): Outcome {
        if (!playlists.removeAt(playlist.id, setOf(position))) return Outcome(Said.NotSaved)
        val removed = playlist.songs.getOrNull(position) ?: return Outcome(Said.RemovedFrom(playlist.name))
        return Outcome(Said.RemovedFrom(playlist.name)) {
            playlists.edit(playlist.id) { it.copy(songs = it.songs.take(position) + removed + it.songs.drop(position)) }
        }
    }

    /** A drag or TalkBack's Move in [playlist]'s custom order, the songs shown in their new order: no toast unless it was not stored. */
    suspend fun arrange(playlist: Playlist, order: List<SongRef>): Outcome? = if (playlists.arrange(playlist.id, order)) null else Outcome(Said.NotSaved)

    /** The same in Favourites' songs. */
    suspend fun arrangeFavourites(order: List<SongRef>): Outcome? = if (playlists.arrangeFavourites(order)) null else Outcome(Said.NotSaved)

    /** Undo gives the old name back while the playlist still has [name]. */
    suspend fun rename(playlist: Playlist, name: String): Outcome =
        if (playlists.rename(playlist.id, name)) {
            Outcome(Said.Renamed) { playlists.edit(playlist.id) { if (it.name == name.trim()) it.copy(name = playlist.name) else it } }
        } else {
            Outcome(Said.NotSaved)
        }

    /** Only the playlist goes; the songs stay on the phone. Undo puts it back, then [reopen] (from its page: that page again). */
    suspend fun delete(playlist: Playlist, reopen: () -> Unit = {}): Outcome =
        if (playlists.delete(playlist.id)) Outcome(Said.PlaylistDeleted) { playlists.put(playlist).also { if (it) reopen() } } else Outcome(Said.NotSaved)

    private fun Undo.asUndo(): suspend () -> Boolean = {
        undo()
        true
    }
}

/**
 * [songs] without the [appended] ones: from the end, the last copy of each in turn, so copies from before stay, songs
 * added since stay, and one already taken out is not looked for.
 */
private fun withoutAppended(songs: List<SongRef>, appended: List<SongRef>): List<SongRef> {
    val kept = songs.toMutableList()
    var end = kept.size
    for (song in appended.asReversed()) {
        val at = kept.subList(0, end).lastIndexOf(song)
        if (at < 0) continue
        kept.removeAt(at)
        end = at
    }
    return kept
}

/**
 * Whether [this] is a sheet of the song sheets' one window ([SheetFlow]); the name dialogs, Move to trash, the Tone editor
 * and the cutter are their own windows.
 */
val OpenSheet.inSheet: Boolean
    get() = this is OpenSheet.Menu || this is OpenSheet.AddTo || this is OpenSheet.Lyrics || this is OpenSheet.Info || this is OpenSheet.More || this is OpenSheet.ShareLyrics ||
        this is OpenSheet.SendTo || this is OpenSheet.Why

/** Which sheet a page has open ([SongSheetsHost] draws it). Main thread only. */
@Stable
class SongSheets(open: OpenSheet? = null) {
    var open: OpenSheet? by mutableStateOf(open)
        private set

    fun show(sheet: OpenSheet) {
        open = sheet
    }

    /** The song sheet for [song], from any list: the entry for pages outside the Library (Your listening, Search). */
    fun openSong(song: SongRef) = show(OpenSheet.Menu(song))

    fun close() {
        open = null
    }
}

private val SHEETS_JSON = Json { ignoreUnknownKeys = true }

private val largeSheets = InMemory<OpenSheet>()

/** How many songs [sheet] holds, as the saved state would. */
private fun songsIn(sheet: OpenSheet): Int = when (sheet) {
    is OpenSheet.AddTo -> sheet.songs.size
    is OpenSheet.More -> sheet.songs.size
    is OpenSheet.NewQueue -> sheet.songs.size
    is OpenSheet.NewPlaylist -> sheet.songs.size
    is OpenSheet.Trash -> sheet.songs.size
    is OpenSheet.SendTo -> sheet.songs.size
    else -> 1
}

/**
 * A page's open sheet across a turn of the phone: by its type name and fields, or in memory only when it holds more than
 * [SAVED_SONGS_MAX] songs (Add all of a large list). One this version cannot read is closed.
 */
@HiddenFromObjC
val SongSheetsSaver: Saver<SongSheets, Any> = Saver(
    save = { sheets -> sheets.open?.let { if (songsIn(it) <= SAVED_SONGS_MAX) SHEETS_JSON.encodeToString(OpenSheet.serializer(), it) else largeSheets.keep(it) } },
    restore = { saved ->
        SongSheets(
            try {
                if (saved is Long) largeSheets.find(saved) else SHEETS_JSON.decodeFromString(OpenSheet.serializer(), saved as String)
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            },
        )
    },
)

/** A page's [SongSheets], kept across a turn of the phone ([SongSheetsSaver]). */
@Composable
fun rememberSongSheets(): SongSheets = rememberSaveable(saver = SongSheetsSaver) { SongSheets() }

/** The app's [SongActions]: KJB's own player and `playlists.json`. */
@Composable
fun rememberSongActions(): SongActions {
    val graph = LocalUiGraph.current
    val camp = rememberCamp()
    val playNext = rememberUpdatedState(rememberPlayNextTo())
    return remember(graph, camp) { SongActions(graph.player, graph.playlists) { songs -> camp.takeIf { playNext.value == PlayNextTo.CAMP }?.add(songs) } }
}

/** Shows what [outcome] says, with Undo when it has one; an Undo that could not be stored says so. */
suspend fun ToastState.say(outcome: Outcome?) {
    val said = outcome?.said ?: return
    val undo = outcome.undo
    val toast = Toast(saidText(said), saidIcon(said), if (said == Said.NotSaved) Tone.ERROR else null, undo?.let { getString(Res.string.lib_undo) })
    if (show(toast) && undo != null && !undo()) say(Res.string.lib_not_saved)
}

/** The words of [said]. */
suspend fun saidText(said: Said): String = when (said) {
    Said.PlaysNext -> getString(Res.string.lib_plays_next)
    Said.AddedToQueue -> getString(Res.string.lib_added_to_queue)
    is Said.AddedTo -> when {
        said.already > 0 -> getPluralString(Res.plurals.lib_added_already, said.count, plainNumber(said.count.toLong()), said.name, plainNumber(said.already.toLong()))
        said.count == 1 -> getString(Res.string.lib_added_to, said.name)
        else -> getPluralString(Res.plurals.lib_added_songs, said.count, plainNumber(said.count.toLong()), said.name)
    }
    is Said.AlreadyIn ->
        if (said.count == 1) getString(Res.string.lib_already_in, said.name) else getPluralString(Res.plurals.lib_all_already_in, said.count, plainNumber(said.count.toLong()), said.name)
    is Said.Favourites -> getString(if (said.added) Res.string.lib_favourites_added else Res.string.lib_favourites_removed)
    Said.AlreadyFavourite -> getString(Res.string.lib_already_in, getString(Res.string.lib_favourites))
    is Said.Unavailable -> said.reason
    is Said.Made -> getString(Res.string.lib_made, said.name)
    is Said.RemovedFrom -> getString(Res.string.lib_removed_from, said.name)
    Said.RemovedFromQueue -> getString(Res.string.lib_removed_from_queue)
    Said.Renamed -> getString(Res.string.lib_renamed)
    Said.PlaylistDeleted -> getString(Res.string.lib_playlist_deleted)
    is Said.Hidden -> if (said.count == 1) getString(Res.string.lib_hidden) else getPluralString(Res.plurals.lib_hidden_songs, said.count, plainNumber(said.count.toLong()))
    is Said.Unhidden ->
        if (said.count == 1) getString(Res.string.lib_shown_again) else getPluralString(Res.plurals.lib_shown_again_songs, said.count, plainNumber(said.count.toLong()))
    Said.FolderHidden -> getString(Res.string.lib_folder_hidden)
    Said.NotSaved -> getString(Res.string.lib_not_saved)
    is Said.CampAdded -> campAddedWords(said.added, said.count, said.title)
}

private fun saidIcon(said: Said): Int = when (said) {
    Said.PlaysNext -> glyph(Glyph.QUEUE_PLAY_NEXT)
    Said.AddedToQueue, is Said.AlreadyIn -> glyph(Glyph.QUEUES)
    is Said.AddedTo, is Said.Made -> glyph(Glyph.PLAYLIST_ADD)
    is Said.Favourites -> if (said.added) glyph(Glyph.FAVORITE_FILL) else glyph(Glyph.FAVORITE)
    Said.AlreadyFavourite -> glyph(Glyph.FAVORITE_FILL)
    is Said.Unavailable -> said.icon
    is Said.RemovedFrom, Said.RemovedFromQueue -> glyph(Glyph.PLAYLIST_REMOVE)
    Said.Renamed -> glyph(Glyph.EDIT)
    Said.PlaylistDeleted -> glyph(Glyph.DELETE)
    is Said.Hidden, Said.FolderHidden -> glyph(Glyph.VISIBILITY_OFF)
    is Said.Unhidden -> glyph(Glyph.VISIBILITY)
    Said.NotSaved -> glyph(Glyph.ERROR)
    is Said.CampAdded -> glyph(Glyph.LOCAL_FIRE_DEPARTMENT)
}

/** How a queue's source reads: "Album · Harbour Glass", "Favourites"; the start of a new queue's name. */
@Composable
fun sourceLabel(source: QueueSource): String = when (source.kind) {
    SourceKind.ALBUM -> stringResource(Res.string.lib_source_album, source.name)
    SourceKind.ARTIST -> stringResource(Res.string.lib_source_artist, source.name)
    SourceKind.FOLDER -> stringResource(Res.string.lib_source_folder, source.name)
    SourceKind.GENRE -> stringResource(Res.string.lib_source_genre, source.name)
    SourceKind.PLAYLIST -> stringResource(Res.string.lib_source_playlist, source.name)
    SourceKind.SEARCH -> stringResource(Res.string.lib_source_search, source.name)
    SourceKind.PICKED -> stringResource(Res.string.lib_source_picked, source.name)
    SourceKind.HUDDLE -> stringResource(Res.string.huddle_from, source.name)
    SourceKind.CAMP -> stringResource(Res.string.camp_queue, source.name)
    SourceKind.FAVOURITES -> stringResource(Res.string.lib_favourites)
    SourceKind.MOST_PLAYED -> stringResource(Res.string.lib_most_played)
    SourceKind.RECENTLY_PLAYED -> stringResource(Res.string.lib_recently_played)
    SourceKind.RECENTLY_ADDED -> stringResource(Res.string.lib_recently_added)
    SourceKind.NOT_PLAYED -> stringResource(Res.string.lib_not_played)
    SourceKind.OPENED -> stringResource(Res.string.open_queue)
    SourceKind.SUGGESTIONS -> source.name
    SourceKind.SONGS -> source.name.ifEmpty { stringResource(Res.string.library_tab_songs) }
    SourceKind.BOOK -> stringResource(Res.string.book_source, source.name)
}
