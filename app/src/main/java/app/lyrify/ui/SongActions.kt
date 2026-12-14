package app.lyrify.ui

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.currentCompositeKeyHash
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.cut.CutFormats
import app.lyrify.dupes.Confirmation
import app.lyrify.dupes.trashFile
import app.lyrify.huddle.CardKind
import app.lyrify.huddle.Messages
import app.lyrify.library.CollectionKind
import app.lyrify.library.FavouriteCollection
import app.lyrify.library.FavouritesPort
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistStore
import app.lyrify.library.PlaylistsState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.albumKey
import app.lyrify.player.PlaybackCommands
import app.lyrify.player.PlayerGraph
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.QueueTarget
import app.lyrify.player.SourceKind
import app.lyrify.player.PlayNextTo
import app.lyrify.player.Undo
import app.lyrify.player.moodSource
import app.lyrify.player.pickedSource
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.Target
import app.lyrify.stats.TargetKind
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.text.Collator

// Song actions, the one door: the song sheet, Add to, selection, Song info, Move to trash, and the toasts with Undo.

/** Where the song sheet was opened: its rows that only fit there (Remove from playlist, Remove from queue) follow it. */
@Serializable
sealed interface SheetPlace {
    /** Any list of songs. */
    @Serializable @SerialName("list")
    data object List : SheetPlace

    /** One of the user's playlists, the song at [position] in it (a playlist may hold a song twice). */
    @Serializable @SerialName("playlist")
    data class Playlist(val id: String, val position: Int) : SheetPlace

    /** A queue's page or the Queue sheet (P1), the song of row [uid] in queue [id]. */
    @Serializable @SerialName("queue")
    data class Queue(val id: String, val uid: Long) : SheetPlace

    /** A list of suggestions (For you, More like this; SG1): Not now, Never suggest this and Why this? under the big buttons. */
    @Serializable @SerialName("suggestion")
    data object Suggestion : SheetPlace
}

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
 * its slot is filled, Play next while there is one ([playNext], [rememberPlayNextTo]).
 */
fun albumRows(artistPage: Boolean, coversTags: Boolean, playNext: Boolean = true): List<CollectionRow> = CollectionRow.entries.filter { row ->
    when (row) {
        CollectionRow.PLAY_NEXT -> playNext
        CollectionRow.GO_TO_ARTIST -> artistPage
        CollectionRow.COVERS_TAGS -> coversTags
        CollectionRow.RENAME_ARTIST, CollectionRow.MERGE_WITH -> false
        else -> true
    }
}

/** An artist's "⋯", Play next while there is one ([playNext], [rememberPlayNextTo]). */
fun artistRows(playNext: Boolean = true): List<CollectionRow> =
    listOfNotNull(CollectionRow.PLAY_NEXT.takeIf { playNext }, CollectionRow.ADD_TO, CollectionRow.SHUFFLE, CollectionRow.RENAME_ARTIST, CollectionRow.MERGE_WITH)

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
    val collator = Collator.getInstance()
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

/** A list's selection, by song path: started by a long press, kept across a turn of the phone. */
@Immutable
data class SongSelection(val paths: Set<String> = emptySet()) {
    /** Something is selected: the list shows its checkboxes and the selection bar. */
    val active: Boolean get() = paths.isNotEmpty()

    fun toggle(song: Song): SongSelection = copy(paths = if (song.path in paths) paths - song.path else paths + song.path)

    /** Whether every song of [list] is selected: the "All" checkbox. */
    fun allOf(list: List<Song>): Boolean = list.isNotEmpty() && list.all { it.path in paths }

    /** "All": every song of [list], or none when every one already is. */
    fun all(list: List<Song>): SongSelection = if (allOf(list)) SongSelection() else SongSelection(list.mapTo(HashSet()) { it.path })

    /** The selected songs in [list]'s order, each once: what the four verbs act on. */
    fun picked(list: List<Song>): List<Song> = list.filter { it.path in paths }.distinctBy { it.path }

    /** Songs that left [list] (trashed, the list changed) leave the selection; a list still loading (null) keeps it as it is. */
    fun within(list: List<Song>?): SongSelection =
        list?.mapTo(HashSet()) { it.path }?.let { listed -> if (paths.all(listed::contains)) this else SongSelection(paths intersect listed) } ?: this

    companion object {
        private val large = InMemory<SongSelection>()

        /** Its paths in the saved state, up to [SAVED_SONGS_MAX]; a larger one (a select-all) stays in memory only. */
        val Saver: Saver<SongSelection, Any> = Saver(
            save = { if (it.paths.size <= SAVED_SONGS_MAX) ArrayList(it.paths) else large.keep(it) },
            restore = { saved -> if (saved is Long) large.find(saved) ?: SongSelection() else SongSelection((saved as List<*>).filterIsInstance<String>().toSet()) },
        )
    }
}

/**
 * Songs a page keeps in its saved state, in a selection or an open sheet: that state has a size limit (about 1 MB for
 * the whole app), so a select-all or Add all of a large library stays in memory ([InMemory]).
 */
const val SAVED_SONGS_MAX: Int = 500

/**
 * A page's state too large for the saved state, held in memory under a key the saved state keeps instead, so a turn of
 * the phone finds it again. Only the latest one of each kind is held, and none after the process dies. Main thread only.
 */
internal class InMemory<T : Any> {
    private var held: Pair<Long, T>? = null
    private var keys = 0L

    fun keep(value: T): Long = (++keys).also { held = it to value }

    fun find(key: Long): T? = held?.takeIf { it.first == key }?.second
}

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
    data class Unavailable(val reason: String, @DrawableRes val icon: Int) : Said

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

    /** The heart for [songs]: all of them favourites already, they all stop being one; else the others become one. */
    suspend fun favourite(songs: List<SongRef>, now: List<SongRef>): Outcome {
        val known = now.mapTo(HashSet()) { it.path }
        val adding = songs.any { it.path !in known }
        val change = (if (adding) songs.filterNot { it.path in known } else songs).distinctBy { it.path }
        if (!favourites.setSongs(change, adding)) return Outcome(Said.NotSaved)
        return Outcome(Said.Favourites(adding)) { favourites.setSongs(change, !adding) }
    }

    /** The heart on a collection page. */
    suspend fun favourite(collection: FavouriteCollection, on: Boolean): Outcome {
        if (!favourites.setCollection(collection, on)) return Outcome(Said.NotSaved)
        return Outcome(Said.Favourites(on)) { favourites.setCollection(collection, !on) }
    }

    /**
     * A double tap's heart ([FavouriteTarget]), which only ever adds: one not a favourite in [now] becomes one, with
     * Undo; one that is already (an artist also through a whole tag's heart, [artistHearts], read in [library]) stays as
     * it is, and the toast says so.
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

// Slots other milestones fill

/**
 * The song sheet's rows that other milestones fill (plan section 4), each with a one-line change here; until then a slot
 * is null and its row does not show. "Make synced" and "Edit timing" (P3) and "Edit tags" (T3) open views declared in
 * Nav.kt, which those milestones fill, so their rows show already; Song info's plays line reads [Lyrify.plays] (S1).
 */
internal object SongSheetSlots {
    /** P2: the song's bookmarks under the rows, each jumping there; [close] closes the sheet. */
    val bookmarks: (@Composable (song: SongRef, close: () -> Unit) -> Unit)? = { song, close -> SongBookmarks(song, close) }

    /** T2: "Covers & tags", which opens the review of the song's album. */
    val coversTags: ((song: Song, nav: Navigator) -> Unit)? = ::openCoversTags
}

// The sheets a page opens

/** The sheet or dialog a page has open on songs. Stored by its type name and fields, so it survives a turn of the phone. */
@Serializable
sealed interface OpenSheet {
    /** The song sheet ("⋯"), opened at [place]. */
    @Serializable @SerialName("song")
    data class Menu(val song: SongRef, val place: SheetPlace = SheetPlace.List) : OpenSheet

    /** Why this? for a suggested song (SG1), from the song sheet at [place]: a queue's song is asked after the song before it. */
    @Serializable @SerialName("why")
    data class Why(val song: SongRef, val place: SheetPlace = SheetPlace.Suggestion) : OpenSheet

    /** Add to, for [songs] from [source]; [name] is where a new queue's name starts. */
    @Serializable @SerialName("addTo")
    data class AddTo(val songs: List<SongRef>, val source: QueueSource?, val name: String) : OpenSheet

    @Serializable @SerialName("lyrics")
    data class Lyrics(val song: SongRef) : OpenSheet

    @Serializable @SerialName("info")
    data class Info(val song: SongRef) : OpenSheet

    /** The selection's More: Song info (one song), Edit tags, Hide, Move to trash. */
    @Serializable @SerialName("more")
    data class More(val songs: List<SongRef>) : OpenSheet

    @Serializable @SerialName("newQueue")
    data class NewQueue(val songs: List<SongRef>, val source: QueueSource?, val name: String) : OpenSheet

    @Serializable @SerialName("newPlaylist")
    data class NewPlaylist(val songs: List<SongRef>) : OpenSheet

    /** KJB's "Move to trash?"; the phone's own dialog follows. */
    @Serializable @SerialName("trash")
    data class Trash(val songs: List<SongRef>) : OpenSheet

    /** Today's Tone editor with the song. */
    @Serializable @SerialName("tone")
    data class MakeTone(val song: SongRef) : OpenSheet

    /** The cutter with the song. */
    @Serializable @SerialName("cut")
    data class Cut(val song: SongRef) : OpenSheet

    /** Share lyrics: as text, and as the `.lrc` for [synced] lyrics. */
    @Serializable @SerialName("shareLyrics")
    data class ShareLyrics(val song: SongRef, val synced: Boolean) : OpenSheet

    /** Huddle's Send to a friend for [songs]: a song, or an album's or a playlist's ([kind]) with its [name] (HuddleSheets.kt). */
    @Serializable @SerialName("sendTo")
    data class SendTo(val songs: List<SongRef>, val kind: CardKind, val name: String? = null) : OpenSheet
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
internal val SongSheetsSaver: Saver<SongSheets, Any> = Saver(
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
    val context = LocalContext.current
    val camp = rememberCamp()
    val playNext = rememberUpdatedState(rememberPlayNextTo())
    return remember(context, camp) { SongActions(Lyrify.playback(context), LibraryGraph.playlists(context)) { songs -> camp.takeIf { playNext.value == PlayNextTo.CAMP }?.add(songs) } }
}

/** Shows what [outcome] says, with Undo when it has one; an Undo that could not be stored says so. */
suspend fun ToastState.say(resources: Resources, outcome: Outcome?) {
    val said = outcome?.said ?: return
    val undo = outcome.undo
    val toast = Toast(saidText(resources, said), saidIcon(said), if (said == Said.NotSaved) Tone.ERROR else null, undo?.let { resources.getString(R.string.lib_undo) })
    if (show(toast) && undo != null && !undo()) say(resources, R.string.lib_not_saved)
}

/** The words of [said]. */
fun saidText(resources: Resources, said: Said): String = when (said) {
    Said.PlaysNext -> resources.getString(R.string.lib_plays_next)
    Said.AddedToQueue -> resources.getString(R.string.lib_added_to_queue)
    is Said.AddedTo -> when {
        said.already > 0 -> resources.getQuantityString(R.plurals.lib_added_already, said.count, said.count, said.name, said.already)
        said.count == 1 -> resources.getString(R.string.lib_added_to, said.name)
        else -> resources.getQuantityString(R.plurals.lib_added_songs, said.count, said.count, said.name)
    }
    is Said.AlreadyIn ->
        if (said.count == 1) resources.getString(R.string.lib_already_in, said.name) else resources.getQuantityString(R.plurals.lib_all_already_in, said.count, said.count, said.name)
    is Said.Favourites -> resources.getString(if (said.added) R.string.lib_favourites_added else R.string.lib_favourites_removed)
    Said.AlreadyFavourite -> resources.getString(R.string.lib_already_in, resources.getString(R.string.lib_favourites))
    is Said.Unavailable -> said.reason
    is Said.Made -> resources.getString(R.string.lib_made, said.name)
    is Said.RemovedFrom -> resources.getString(R.string.lib_removed_from, said.name)
    Said.RemovedFromQueue -> resources.getString(R.string.lib_removed_from_queue)
    Said.Renamed -> resources.getString(R.string.lib_renamed)
    Said.PlaylistDeleted -> resources.getString(R.string.lib_playlist_deleted)
    is Said.Hidden -> if (said.count == 1) resources.getString(R.string.lib_hidden) else resources.getQuantityString(R.plurals.lib_hidden_songs, said.count, said.count)
    is Said.Unhidden ->
        if (said.count == 1) resources.getString(R.string.lib_shown_again) else resources.getQuantityString(R.plurals.lib_shown_again_songs, said.count, said.count)
    Said.FolderHidden -> resources.getString(R.string.lib_folder_hidden)
    Said.NotSaved -> resources.getString(R.string.lib_not_saved)
    is Said.CampAdded -> campAddedWords(said.added, said.count, said.title, resources)
}

@DrawableRes
private fun saidIcon(said: Said): Int = when (said) {
    Said.PlaysNext -> R.drawable.ic_queue_play_next
    Said.AddedToQueue, is Said.AlreadyIn -> R.drawable.ic_queues
    is Said.AddedTo, is Said.Made -> R.drawable.ic_playlist_add
    is Said.Favourites -> if (said.added) R.drawable.ic_favorite_fill else R.drawable.ic_favorite
    Said.AlreadyFavourite -> R.drawable.ic_favorite_fill
    is Said.Unavailable -> said.icon
    is Said.RemovedFrom, Said.RemovedFromQueue -> R.drawable.ic_playlist_remove
    Said.Renamed -> R.drawable.ic_edit
    Said.PlaylistDeleted -> R.drawable.ic_delete
    is Said.Hidden, Said.FolderHidden -> R.drawable.ic_visibility_off
    is Said.Unhidden -> R.drawable.ic_visibility
    Said.NotSaved -> R.drawable.ic_error
    is Said.CampAdded -> R.drawable.ic_local_fire_department
}

/** A song's heart for TalkBack (the sheet's, the player's, the widget's, the notification's): what a tap does now. */
@StringRes
fun heartLabel(on: Boolean): Int = if (on) R.string.lib_unfavourite else R.string.lib_favourite_song

/** A collection page's heart for TalkBack: "Favourite this album", or "Remove from Favourites" while it is on. */
@StringRes
fun heartLabel(kind: CollectionKind, on: Boolean): Int = if (on) {
    R.string.lib_unfavourite
} else {
    when (kind) {
        CollectionKind.ALBUM -> R.string.lib_favourite_album
        CollectionKind.ARTIST -> R.string.lib_favourite_artist
        CollectionKind.FOLDER -> R.string.lib_favourite_folder
        CollectionKind.PLAYLIST -> R.string.lib_favourite_playlist
    }
}

/** How a queue's source reads: "Album · Harbour Glass", "Favourites"; the start of a new queue's name. */
fun sourceLabel(resources: Resources, source: QueueSource): String = when (source.kind) {
    SourceKind.ALBUM -> resources.getString(R.string.lib_source_album, source.name)
    SourceKind.ARTIST -> resources.getString(R.string.lib_source_artist, source.name)
    SourceKind.FOLDER -> resources.getString(R.string.lib_source_folder, source.name)
    SourceKind.GENRE -> resources.getString(R.string.lib_source_genre, source.name)
    SourceKind.PLAYLIST -> resources.getString(R.string.lib_source_playlist, source.name)
    SourceKind.SEARCH -> resources.getString(R.string.lib_source_search, source.name)
    SourceKind.PICKED -> resources.getString(R.string.lib_source_picked, source.name)
    SourceKind.HUDDLE -> resources.getString(R.string.huddle_from, source.name)
    SourceKind.CAMP -> resources.getString(R.string.camp_queue, source.name)
    SourceKind.FAVOURITES -> resources.getString(R.string.lib_favourites)
    SourceKind.MOST_PLAYED -> resources.getString(R.string.lib_most_played)
    SourceKind.RECENTLY_PLAYED -> resources.getString(R.string.lib_recently_played)
    SourceKind.RECENTLY_ADDED -> resources.getString(R.string.lib_recently_added)
    SourceKind.NOT_PLAYED -> resources.getString(R.string.lib_not_played)
    SourceKind.OPENED -> resources.getString(R.string.open_queue)
    SourceKind.SUGGESTIONS -> source.name
    SourceKind.SONGS -> source.name.ifEmpty { resources.getString(R.string.library_tab_songs) }
    SourceKind.BOOK -> resources.getString(R.string.book_source, source.name)
}

/**
 * A page outside the Library's lists that opens song sheets (Your listening's Top songs, Search): keep
 * `val sheets = rememberSongSheets()`, call `sheets.openSong(ref)` on a tap, and place this once on the page.
 */
@Composable
fun SongSheetsHost(sheets: SongSheets) {
    rememberLibraryUi()?.let { SongSheetsHost(sheets, it) }
}

/**
 * The sheet or dialog [sheets] has open, over the page: the song sheet, Add to, Lyrics, Song info, the selection's More,
 * the name dialogs, Move to trash (KJB's dialog, then the phone's), the Tone editor and the cutter. Each action closes it
 * and says what it did, with Undo; [onActed] hears it too, so a selection ends. The song sheet's album and artist open
 * their pages with this host's place, so Back from them shows the sheet here again.
 */
@Composable
fun SongSheetsHost(sheets: SongSheets, ui: LibraryUi, onActed: () -> Unit = {}) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val actions = rememberSongActions()
    val playNext = rememberPlayNextTo() != null
    val settings = rememberSettingsStore()
    val trash = rememberDuplicates().trash
    val phoneTrash = rememberPhoneTrash(trash, toasts)
    val suggestions = rememberSuggestions()
    val connection = remember(context) { PlayerGraph.connection(context) }
    // A queue's changes from the sheet in the activity's scope, as the queue's own swipe: their toasts and Undo outlive the page.
    val lasting = LocalLifecycleOwner.current.lifecycleScope
    // This host's place in the composition, which is the same when its page comes back, as rememberSaveable's keys are.
    val at = currentCompositeKeyHash.toString(36)
    LaunchedEffect(nav, sheets, at) { snapshotFlow { nav.state.reopen }.collect { nav.takeSheet(at)?.let(sheets::show) } }
    val library = ui.library ?: return
    val open = sheets.open ?: return
    fun songOf(ref: SongRef): Song? = library.resolver.find(ref)
    fun done(outcome: Outcome?) {
        sheets.close()
        onActed()
        scope.launch { toasts.say(resources, outcome) }
    }
    fun doneLater(action: suspend () -> Outcome) {
        sheets.close()
        onActed()
        scope.launch { toasts.say(resources, action()) }
    }
    // In the activity's scope, as Add to the Camp: while this phone hosts its Camp the songs go there, the page gone or not.
    fun playNext(songs: List<SongRef>, title: String) {
        sheets.close()
        onActed()
        lasting.launch { toasts.say(resources, actions.playNext(songs, title)) }
    }
    // The queue a queue's sheet was opened in, and where the song's row is in it in [book]; null elsewhere, or once the row is gone.
    fun queued(place: SheetPlace, book: QueueBook = connection.book.value): Pair<Queue, Int>? = (place as? SheetPlace.Queue)?.let { at ->
        book.queue(at.id)?.let { queue -> queue.items.indexOfFirst { it.uid == at.uid }.takeIf { it >= 0 }?.let { queue to it } }
    }
    // Not now and Never: a suggestion in a queue leaves the queue too, but for the song here, which plays on; Undo puts it back.
    fun hold(song: SongRef, never: Boolean, place: SheetPlace) {
        sheets.close()
        val inQueue = queued(place)
        if (inQueue == null) {
            scope.launch { toasts.hold(context, suggestions, song, never) }
            return
        }
        val (queue, index) = inQueue
        lasting.launch { toasts.hold(context, suggestions, song, never, if (index == queue.index) null else connection.remove(queue.id, queue.items[index].uid)) }
    }
    // The sheets lead to one another in one window; the dialogs, the Tone editor and the cutter open over it once it has gone.
    SheetFlow(open.takeIf { it.inSheet }, onDismiss = sheets::close) { step ->
        when (step) {
            is OpenSheet.Menu -> {
                val song = songOf(step.song) ?: return@SheetFlow Gone(sheets)
                val lyrics = rememberLyricsShare(song.path, ui.ledger.entries[song.path])
                val cut = CutFormats.reads(song.path) && library.bookOf(song.path) == null
                val artists = library.artistsOf(song).map { it.name }
                val album = albumPageOf(song, library)
                // Read as the queues change: a sheet kept across a restart can show before they are read.
                val book by connection.book.collectAsStateWithLifecycle()
                val suggested = step.place is SheetPlace.Suggestion || queued(step.place, book)?.let { (queue, index) -> queue.items[index].suggested } != null
                SongMenuSheet(
                    song = song,
                    title = ui.title(song),
                    artists = artists,
                    rows = sheetRows(step.place, album != null, artists.isNotEmpty(), SongSheetSlots.coversTags != null, cut, suggested, playNext),
                    onArtist = { name -> sheets.close(); nav.open(Page.Artist(name), SheetReturn(at, step)) },
                    onAlbum = album?.let { page -> { sheets.close(); nav.open(page, SheetReturn(at, step)) } },
                    onShareLyrics = lyrics?.let { share -> { sheets.show(OpenSheet.ShareLyrics(song.ref, share == LyricsShare.SYNCED)) } },
                    onDismiss = sheets::close,
                    ui = ui,
                    bookmarks = SongSheetSlots.bookmarks?.let { slot -> { slot(song.ref, sheets::close) } },
                ) { row ->
                    when (row) {
                        SheetRow.PLAY_NEXT -> playNext(listOf(song.ref), ui.title(song))
                        SheetRow.ADD_TO -> sheets.show(OpenSheet.AddTo(listOf(song.ref), null, ui.title(song)))
                        SheetRow.FAVOURITE -> scope.launch { toasts.say(resources, actions.favourite(listOf(song.ref), ui.playlists.favouriteSongs)) }
                        SheetRow.LYRICS -> {
                            StatsGraph.interactions(context).lyrics(song.path)
                            sheets.show(OpenSheet.Lyrics(song.ref))
                        }
                        SheetRow.TONE -> sheets.show(OpenSheet.MakeTone(song.ref))
                        SheetRow.CUT -> sheets.show(OpenSheet.Cut(song.ref))
                        SheetRow.SHARE -> {
                            sheets.close()
                            scope.launch { toasts.say(resources, shareSongs(context, listOf(song), ui::title)) }
                        }
                        SheetRow.SEND -> sheets.show(OpenSheet.SendTo(listOf(song.ref), CardKind.SONG))
                        SheetRow.SONG_INFO -> {
                            StatsGraph.interactions(context).opened(Target(TargetKind.SONG, song.path))
                            sheets.show(OpenSheet.Info(song.ref))
                        }
                        SheetRow.EDIT_TAGS -> {
                            sheets.close()
                            nav.show(FullScreen.EditTags(listOf(song.ref)))
                        }
                        SheetRow.COVERS_TAGS -> {
                            sheets.close()
                            SongSheetSlots.coversTags?.invoke(song, nav)
                        }
                        // A row gone meanwhile (another copy of the queue, a restart) is not said to be removed.
                        SheetRow.REMOVE_FROM_QUEUE -> (step.place as? SheetPlace.Queue)?.let { place ->
                            sheets.close()
                            if (queued(place) == null) return@let
                            onActed()
                            val undo = connection.remove(place.id, place.uid)
                            lasting.launch { toasts.say(resources, Outcome(Said.RemovedFromQueue, undo?.let { taken -> { taken.undo(); true } })) }
                        }
                        SheetRow.REMOVE_FROM_PLAYLIST -> (step.place as? SheetPlace.Playlist)?.let { place ->
                            ui.playlists.playlist(place.id)?.let { playlist -> doneLater { actions.removeFromPlaylist(playlist, place.position) } }
                        }
                        SheetRow.HIDE -> doneLater { actions.hide(listOf(song.ref), settings) }
                        SheetRow.MOVE_TO_TRASH -> sheets.show(OpenSheet.Trash(listOf(song.ref)))
                        SheetRow.BOOK -> {
                            sheets.close()
                            val book = library.bookOf(song.path)
                            scope.launch { toasts.markBooks(context, resources, marked = book == null) { it.toggled(song, book).withFiles(book?.parts ?: listOf(song)) } }
                        }
                        SheetRow.NOT_NOW, SheetRow.NEVER -> hold(song.ref, never = row == SheetRow.NEVER, step.place)
                        SheetRow.MORE_LIKE -> {
                            sheets.close()
                            nav.open(Page.MoreLike(SeedKind.SONG, song.path), SheetReturn(at, step))
                        }
                        SheetRow.KEEP_MOOD -> {
                            sheets.close()
                            actions.keepMood(song.ref, resources.getString(R.string.suggest_keep_mood))
                        }
                        SheetRow.WHY -> sheets.show(OpenSheet.Why(song.ref, step.place))
                        // Go to album and Go to artist are the head's links (onAlbum, onArtist); the player's own rows are no list's.
                        SheetRow.ALBUM, SheetRow.ARTIST, SheetRow.SPEED, SheetRow.SLEEP, SheetRow.REPEAT_PART, SheetRow.BOOKMARK, SheetRow.BOOKMARKS, SheetRow.PLAY_ON, SheetRow.EQUALIZER -> Unit
                    }
                }
            }
            // A queue's suggestion is asked after the song before it, as its row's reason is.
            is OpenSheet.Why -> {
                val song = songOf(step.song) ?: return@SheetFlow Gone(sheets)
                val book by connection.book.collectAsStateWithLifecycle()
                val inQueue = queued(step.place, book)
                WhySheet(
                    song,
                    after = inQueue?.let { (queue, index) -> queue.items.getOrNull(index - 1) }?.let { songOf(it.song) },
                    by = inQueue?.let { (queue, index) -> queue.items[index].suggested },
                    onDismiss = sheets::close,
                ) { never ->
                    hold(step.song, never, step.place)
                }
            }
            is OpenSheet.AddTo -> {
                val camp = rememberCamp()
                val title = addToTitle(step.songs, ui, library)
                AddToSheet(step.songs, title, ui, onDismiss = sheets::close) { target ->
                    when (target) {
                        // Out of the page's scope: the toast comes once the host was asked, the page gone or not; a selection
                        // ends once they were added, and stays when they were not, to try again.
                        AddTarget.Camp -> {
                            sheets.close()
                            lasting.launch {
                                val added = camp.add(step.songs)
                                if (added) onActed()
                                toasts.show(Toast(campAddedWords(added, step.songs.size, title, resources), R.drawable.ic_local_fire_department))
                            }
                        }
                        AddTarget.PlayNext -> playNext(step.songs, title)
                        is AddTarget.AddToQueue -> done(actions.addToEnd(target.playing, step.songs))
                        is AddTarget.Queue -> done(actions.addToQueue(target.queue, step.songs))
                        AddTarget.NewQueue -> sheets.show(OpenSheet.NewQueue(step.songs, step.source, step.name))
                        AddTarget.Favourites -> doneLater { actions.favourite(step.songs, ui.playlists.favouriteSongs) }
                        is AddTarget.ToPlaylist -> doneLater { actions.addToPlaylist(target.playlist, step.songs) }
                        AddTarget.NewPlaylist -> sheets.show(OpenSheet.NewPlaylist(step.songs))
                    }
                }
            }
            is OpenSheet.Lyrics -> {
                val song = songOf(step.song) ?: return@SheetFlow Gone(sheets)
                LyricsSheet(entry = ui.ledger.entries[song.path], song = song, onPickLyrics = { sheets.close(); nav.open(Page.Check(song.path)) }, onDismiss = sheets::close)
            }
            is OpenSheet.Info -> {
                val song = songOf(step.song) ?: return@SheetFlow Gone(sheets)
                // The tag editor over where Song info was opened (the player too); Back comes back there.
                SongInfoSheet(song, ui, onEditTags = {
                    sheets.close()
                    nav.show(FullScreen.EditTags(listOf(song.ref)))
                }, onDismiss = sheets::close)
            }
            is OpenSheet.More -> {
                val songs = step.songs.mapNotNull(::songOf)
                SelectionMoreSheet(
                    count = songs.size,
                    onInfo = songs.singleOrNull()?.let { song ->
                        {
                            StatsGraph.interactions(context).opened(Target(TargetKind.SONG, song.path))
                            sheets.show(OpenSheet.Info(song.ref))
                        }
                    },
                    onEditTags = {
                        sheets.close()
                        onActed()
                        nav.show(FullScreen.EditTags(songs.map { it.ref }))
                    },
                    onHide = { doneLater { actions.hide(songs.map { it.ref }, settings) } },
                    onTrash = { sheets.show(OpenSheet.Trash(songs.map { it.ref })) },
                    onDismiss = sheets::close,
                )
            }
            is OpenSheet.ShareLyrics -> {
                val song = songOf(step.song) ?: return@SheetFlow Gone(sheets)
                val title = ui.title(song)
                fun share(how: suspend () -> Shared) {
                    sheets.close()
                    scope.launch { toasts.say(resources, how()) }
                }
                ShareLyricsSheet(
                    title = title,
                    synced = step.synced,
                    onText = { share { shareLyricsText(context, song, title, ui.ledger.entries[song.path]) } },
                    onFile = { share { shareLyricsFile(context, song, title) } },
                    onDismiss = sheets::close,
                )
            }
            is OpenSheet.SendTo -> SendToFriendSheet(step.songs.mapNotNull(::songOf), step.kind, step.name, onDismiss = sheets::close)
            else -> Unit
        }
    }
    when (open) {
        is OpenSheet.NewQueue -> NameDialog(stringResource(R.string.lib_new_queue), open.name, R.drawable.ic_queues, onDismiss = sheets::close) { name ->
            done(actions.newQueue(name, open.songs, open.source))
        }
        is OpenSheet.NewPlaylist -> {
            val start = nextName(stringResource(R.string.lib_new_playlist), ui.playlists.playlists.map { it.name })
            NameDialog(stringResource(R.string.lib_new_playlist), start, R.drawable.ic_playlist_add, onDismiss = sheets::close) { name ->
                doneLater { actions.newPlaylist(name, open.songs) }
            }
        }
        is OpenSheet.Trash -> SongTrashDialog(open.songs.size, onCancel = sheets::close) {
            sheets.close()
            val files = open.songs.mapNotNull { songOf(it)?.let(::trashFile) }
            scope.launch {
                if (files.size != open.songs.size || !trash.ask(files)) {
                    toasts.say(resources, R.string.dupes_trash_failed)
                    return@launch
                }
                when (val confirmation = trash.confirm(files)) {
                    is Confirmation.Ask -> {
                        onActed()
                        phoneTrash(confirmation.ids, true)
                    }
                    Confirmation.Changed -> toasts.say(resources, R.string.lib_trash_changed)
                    Confirmation.Unavailable -> toasts.say(resources, R.string.dupes_trash_failed)
                    Confirmation.NotAsked -> Unit
                }
            }
        }
        is OpenSheet.MakeTone -> {
            val song = songOf(open.song) ?: return Gone(sheets)
            ToneEditorFor(song, ui.ledger.entries[song.path], onSaved = { tone ->
                sheets.close()
                scope.launch { toasts.say(resources, R.string.tones_saved_as, tone.name) }
            }, onClose = sheets::close)
        }
        is OpenSheet.Cut -> {
            val song = songOf(open.song) ?: return Gone(sheets)
            CutEditorFor(song, onSaved = { saved ->
                sheets.close()
                val words = if (saved.tagged) R.string.cut_saved else R.string.cut_saved_untagged
                scope.launch { toasts.say(resources, words, saved.file.name, saved.file.parentFile?.name.orEmpty()) }
            }, onClose = sheets::close)
        }
        else -> Unit
    }
}

/** A sheet whose song left the phone or the library meanwhile: it closes. */
@Composable
private fun Gone(sheets: SongSheets) {
    LaunchedEffect(Unit) { sheets.close() }
}

/** The page a song's album link opens: its album, or "Unknown album" for a song without an album tag. */
internal fun albumPageOf(song: Song, library: Library): Page? = when (val key = albumKey(song)) {
    null -> Page.UnknownAlbum.takeIf { library.unknownAlbum.isNotEmpty() }
    else -> Page.Album(key).takeIf { library.album(key) != null }
}

/** Add to's line under its title: the song's name, or "7 songs". */
@Composable
private fun addToTitle(songs: List<SongRef>, ui: LibraryUi, library: Library): String =
    songs.singleOrNull()?.let { library.resolver.find(it) }?.let(ui::title) ?: pluralStringResource(R.plurals.lib_songs, songs.size, songs.size)

// Selection

/**
 * A page's top bar while it selects songs: Leave selection, "3 selected", and the All checkbox; in a Camp this phone may
 * add to, past what it takes at once, "Camp takes 10" under "12 selected" (ma1).
 */
@Composable
fun SelectionTopBar(selection: SongSelection, list: List<Song>, under: Boolean, backdrop: GlassBackdrop?, onChange: (SongSelection) -> Unit) {
    val count = selection.picked(list).size
    val cap = campSelectedCap(count, campAdds(rememberCampView(), rememberHuddleState()?.self))
    SelectionTopBar(count, selection.allOf(list), under, backdrop, cap, onLeave = { onChange(SongSelection()) }) { onChange(selection.all(list)) }
}

/**
 * A page's top bar while it selects (songs, or queues on Queues): Leave selection, "[count] selected", with what a Camp
 * takes at once ([cap]) when given, and the All checkbox, ticked when [all].
 */
@Composable
fun SelectionTopBar(count: Int, all: Boolean, under: Boolean, backdrop: GlassBackdrop?, cap: Int? = null, onLeave: () -> Unit, onAll: () -> Unit) {
    LyrifyTopBar(
        title = {
            // What a Camp takes at once on a line of its own, so the count is never cut to show it.
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(pluralStringResource(R.plurals.lib_selected, count, count), maxLines = 1, overflow = TextOverflow.Ellipsis)
                cap?.let { Text(stringResource(R.string.camp_selected_cap, it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        },
        under = under,
        backdrop = backdrop,
        navigation = { ChromeIconButton(R.drawable.ic_close, stringResource(R.string.lib_leave_selection), onLeave) },
        actions = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .clip(CircleShape)
                    .toggleable(all, role = Role.Checkbox) { onAll() }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 8.dp),
            ) {
                LyrifyCheckbox(all)
                Text(stringResource(R.string.lib_all), style = MaterialTheme.typography.labelLarge)
            }
        },
    )
}

/**
 * A page's selection: back leaves it, songs that leave [list] leave it once the list is [loaded] (a selection kept across
 * a turn of the phone is not cleared by the empty list before), and while it is on, its bar of five verbs (Play, Add,
 * Favourite, Share, More) stands in for the Now bar and the dock.
 */
@Composable
fun SelectionHost(selection: SongSelection, list: List<Song>, loaded: Boolean, ui: LibraryUi, sheets: SongSheets, onChange: (SongSelection) -> Unit) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val actions = rememberSongActions()
    BackHandler(enabled = selection.active) { onChange(SongSelection()) }
    LaunchedEffect(list, loaded) { selection.within(list.takeIf { loaded }).let { if (it != selection) onChange(it) } }
    val bar: @Composable () -> Unit = {
        val picked = selection.picked(list)
        val refs = picked.map { it.ref }
        SelectionBar(
            onPlay = {
                Lyrify.playback(context).play(refs, 0, pickedSource(resources.getQuantityString(R.plurals.lib_songs, refs.size, refs.size)))
                onChange(SongSelection())
            },
            onAdd = {
                val source = pickedSource(resources.getQuantityString(R.plurals.lib_songs, refs.size, refs.size))
                sheets.show(OpenSheet.AddTo(refs, source, sourceLabel(resources, source)))
            },
            onFavourite = {
                onChange(SongSelection())
                scope.launch { toasts.say(resources, actions.favourite(refs, ui.playlists.favouriteSongs)) }
            },
            // The selection stays when nothing was shared (too many songs), so it can be made smaller.
            onShare = {
                scope.launch {
                    val shared = shareSongs(context, picked, ui::title)
                    if (shared == Shared.Opened) onChange(SongSelection())
                    toasts.say(resources, shared)
                }
            },
            onMore = { sheets.show(OpenSheet.More(refs)) },
        )
    }
    val current by rememberUpdatedState(bar)
    // A kept root hidden behind another dock destination keeps its selection, but not the bottom chrome.
    val active = selection.active && LocalLayerHeaded.current
    DisposableEffect(active) {
        if (active) nav.selectionBar = { current() }
        onDispose { if (active) nav.selectionBar = null }
    }
}

/** The selection's bar in place of the Now bar and the dock: Play, Add, Favourite, Share and More, each an icon over its word. */
@Composable
private fun SelectionBar(onPlay: () -> Unit, onAdd: () -> Unit, onFavourite: () -> Unit, onShare: () -> Unit, onMore: () -> Unit) {
    GlassSurface(null, CircleShape, Modifier.fillMaxWidth().padding(horizontal = 12.dp), solid = true) {
        Row(Modifier.heightIn(min = 64.dp).padding(horizontal = 4.dp)) {
            SelectionVerb(R.drawable.ic_play_arrow_fill, R.string.lib_play, Modifier.weight(1f), onPlay)
            SelectionVerb(R.drawable.ic_playlist_add, R.string.lib_add, Modifier.weight(1f), onAdd)
            SelectionVerb(R.drawable.ic_favorite, R.string.lib_favourite, Modifier.weight(1f), onFavourite)
            SelectionVerb(R.drawable.ic_share, R.string.share, Modifier.weight(1f), onShare)
            SelectionVerb(R.drawable.ic_more_horiz, R.string.lib_more, Modifier.weight(1f), onMore)
        }
    }
}

@Composable
private fun SelectionVerb(@DrawableRes icon: Int, @StringRes label: Int, modifier: Modifier, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .clickable(interactionSource = null, indication = PressIndication(RoundedCornerShape(20.dp), 0.92f), role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(vertical = 8.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
        Text(stringResource(label), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
    }
}
