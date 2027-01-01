@file:kotlin.jvm.JvmName("PlaylistsShared")

package app.lyrify.library

import app.lyrify.stats.PlaysQuery
import app.lyrify.stats.SongPlays
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonElement

/** One of the user's playlists: its songs in the user's order, a song possibly twice. [id] never changes. */
data class Playlist(val id: String, val name: String, val songs: List<SongRef>, val createdAt: Long)

/**
 * The user's playlists, in the order they were made, and Favourites: songs, and albums, artists, folders and playlists,
 * the latest added first. Songs are known by their path ([SongRef]); [Library.listed] finds them again. Stored by
 * [PlaylistsJson] in `playlists.json`; every change gives a new state.
 */
data class PlaylistsState(
    val playlists: List<Playlist> = emptyList(),
    val favouriteSongs: List<SongRef> = emptyList(),
    val favouriteCollections: List<FavouriteCollection> = emptyList(),
    /**
     * When each favourite song became one (wall-clock millis), by its path: none for a song made a favourite before KJB
     * kept the date, or by an import, which cannot know it. Only favourite songs have one.
     */
    val favouriteAdded: Map<String, Long> = emptyMap(),
    /** Playlists this version cannot read (a newer version's), kept as stored and written back so. */
    val unknownPlaylists: List<JsonElement> = emptyList(),
    /** Favourite collections of a kind this version does not know, kept the same way. */
    val unknownCollections: List<JsonElement> = emptyList(),
    /**
     * False only for [UNREADABLE]: the file could not be read, so nothing is known of the playlists and hearts. What
     * compares two states starts from a readable one, or every kept heart looks new. Never stored.
     */
    val readable: Boolean = true,
) {
    fun playlist(id: String): Playlist? = playlists.firstOrNull { it.id == id }

    /** [playlist] in place of the one with its id, else among the others by when it was made: a new one, or Undo putting one back. */
    fun put(playlist: Playlist): PlaylistsState {
        if (playlists.any { it.id == playlist.id }) return edit(playlist.id) { playlist }
        val at = playlists.indexOfFirst { it.createdAt > playlist.createdAt }.takeIf { it >= 0 } ?: playlists.size
        return copy(playlists = playlists.take(at) + playlist + playlists.drop(at))
    }

    /** A blank [name] changes nothing. */
    fun rename(id: String, name: String): PlaylistsState = name.trim().takeIf(String::isNotEmpty)?.let { trimmed -> edit(id) { it.copy(name = trimmed) } } ?: this

    /** [songs] at the end, in their order, even those already there. */
    fun add(id: String, songs: List<SongRef>): PlaylistsState = edit(id) { it.copy(songs = it.songs + songs) }

    /** The songs at [positions] taken out ("Remove from playlist"); other copies of them stay. */
    fun removeAt(id: String, positions: Set<Int>): PlaylistsState = edit(id) { it.copy(songs = it.songs.filterIndexed { at, _ -> at !in positions }) }

    /** Only the playlist goes; the songs stay on the phone. */
    fun delete(id: String): PlaylistsState = copy(playlists = playlists.filterNot { it.id == id })

    /** Its custom order: the playlist [id] with the songs of [order] put in that order ([arranged]), the others where they are. */
    fun arrange(id: String, order: List<SongRef>): PlaylistsState = edit(id) { it.copy(songs = arranged(it.songs, order, SongRef::path)) }

    /** Favourites' custom order: [favouriteSongs] with the songs of [order] put in that order ([arranged]). */
    fun arrangeFavourites(order: List<SongRef>): PlaylistsState = copy(favouriteSongs = arranged(favouriteSongs, order, SongRef::path))

    /**
     * [songs] made favourites, each once and before the earlier ones, those new to Favourites dated [at] when given; or
     * not, their dates gone with them. A song is known by its path; one a favourite already keeps its date.
     */
    fun favourite(songs: List<SongRef>, favourite: Boolean, at: Long? = null): PlaylistsState {
        val paths = songs.map { it.path }.toSet()
        if (!favourite) return copy(favouriteSongs = favouriteSongs.filterNot { it.path in paths }, favouriteAdded = favouriteAdded - paths)
        val known = favouriteSongs.map { it.path }.toSet()
        val added = songs.distinctBy { it.path }.filterNot { it.path in known }
        val dates = if (at == null) favouriteAdded else favouriteAdded + added.associate { it.path to at }
        return copy(favouriteSongs = added + favouriteSongs, favouriteAdded = dates)
    }

    fun favourite(collection: FavouriteCollection, favourite: Boolean): PlaylistsState = when {
        !favourite -> copy(favouriteCollections = favouriteCollections - collection)
        collection in favouriteCollections -> this
        else -> copy(favouriteCollections = listOf(collection) + favouriteCollections)
    }

    /** Songs no longer on the phone (moved to the trash) leave every playlist and Favourites. */
    fun forget(paths: Set<String>): PlaylistsState = copy(
        playlists = playlists.map { playlist -> playlist.copy(songs = playlist.songs.filterNot { it.path in paths }) },
        favouriteSongs = favouriteSongs.filterNot { it.path in paths },
        favouriteAdded = favouriteAdded - paths,
    )

    /** The songs at [to]'s addresses by their new ones, in their places with their dates; one whose new address a list has already falls away there. */
    fun moved(to: Map<String, String>): PlaylistsState {
        fun moved(songs: List<SongRef>): List<SongRef> {
            val here = songs.mapTo(HashSet()) { it.path }
            return songs.mapNotNull { song -> to[song.path].let { new -> if (new == null) song else SongRef(new).takeIf { here.add(new) } } }
        }
        return copy(
            playlists = playlists.map { it.copy(songs = moved(it.songs)) },
            favouriteSongs = moved(favouriteSongs),
            favouriteAdded = favouriteAdded.mapNotNull { (path, at) -> to[path]?.let { new -> new to at } }.toMap() + (favouriteAdded - to.keys),
        )
    }

    private fun edit(id: String, change: (Playlist) -> Playlist): PlaylistsState = copy(playlists = playlists.map { if (it.id == id) change(it) else it })

    companion object {
        /** What stands in while the playlists file can't be read: no playlists and no hearts to show. */
        val UNREADABLE: PlaylistsState = PlaylistsState(readable = false)
    }
}

/**
 * [stored] with the entries of [order] (those shown of it, in the order the user put them) in that order, in the places
 * they take in [stored]; the others (hidden songs, songs added meanwhile) stay where they are. An entry is known by its
 * song's [path], a song there twice by its copies: the first copies of [order] take its first places. An entry of
 * [order] no longer in [stored] (removed meanwhile) is left out. So a move is never a place that a change made meanwhile
 * shifted: the order stored is the order shown, whichever moves and changes come first.
 */
fun <T> arranged(stored: List<T>, order: List<T>, path: (T) -> String): List<T> {
    // The copies of each song there are to place: as many as both have.
    val copies = order.groupingBy(path).eachCount().mapValues { (song, count) -> minOf(count, stored.count { path(it) == song }) }
    val slots = copies.toMutableMap()
    val places = stored.indices.filter { at -> takeOne(slots, path(stored[at])) }
    val left = copies.toMutableMap()
    val placed = order.filter { takeOne(left, path(it)) }
    return stored.toMutableList().apply { places.forEachIndexed { i, at -> set(at, placed[i]) } }
}

/** One of [song]'s copies counted in [copies] taken: false when none is left. */
private fun takeOne(copies: MutableMap<String, Int>, song: String): Boolean {
    val left = copies[song] ?: 0
    if (left == 0) return false
    copies[song] = left - 1
    return true
}

/** Playlists and Favourites: `playlists.json` in the app ([PlaylistsRepository]), a fake in other features' tests. */
interface PlaylistStore : FavouritesPort {
    /**
     * The playlists and Favourites now and after every change. While the file can't be read, a new collector gets
     * [PlaylistsState.UNREADABLE], which is empty, and one that has them keeps what it has.
     */
    val state: Flow<PlaylistsState>

    /** A new playlist named [name] (trimmed) holding [songs]; null when the name is blank or it could not be stored. */
    suspend fun create(name: String, songs: List<SongRef> = emptyList()): Playlist?

    // Each change below is false when it could not be stored, and then nothing changed. One on a playlist that is gone
    // changes nothing.

    suspend fun rename(id: String, name: String): Boolean

    suspend fun add(id: String, songs: List<SongRef>): Boolean

    suspend fun removeAt(id: String, positions: Set<Int>): Boolean

    suspend fun delete(id: String): Boolean

    /** A drag or TalkBack's Move in the playlist's custom order: the songs shown, in their new order ([PlaylistsState.arrange]). */
    suspend fun arrange(id: String, order: List<SongRef>): Boolean

    /** The same in Favourites' songs ([PlaylistsState.arrangeFavourites]). */
    suspend fun arrangeFavourites(order: List<SongRef>): Boolean

    /** Undo: [playlist] as it was before a change, or back after a delete. */
    suspend fun put(playlist: Playlist): Boolean

    /** Undo: [change] made to the playlist [id] as it is now, in one write, so the changes made since stay. */
    suspend fun edit(id: String, change: (Playlist) -> Playlist): Boolean

    /** After songs were moved to the trash: they leave every playlist and Favourites. */
    suspend fun forget(paths: Set<String>): Boolean

    /**
     * [change] made to the whole state in one write, with no other change meanwhile: a restore's (backup/), so a backup's
     * playlists land together or not at all, and what a friend's song needs in the lists (huddle/).
     */
    suspend fun update(change: (PlaylistsState) -> PlaylistsState): Boolean

    /**
     * The state as stored, for a backup (backup/) and for a heart's Undo; null while the file cannot be read. After a
     * start over it is the empty state: the backup leaves it out while the store's started-over note is there
     * (AppBackupStores.playlists), which its writes keep.
     */
    suspend fun stored(): PlaylistsState?
}

/** The Songs tab's "This month" run of its Recently added order: the last 30 days, today one of them. */
const val RECENTLY_ADDED_DAYS: Long = 30

/**
 * "Recently added": the library's songs MediaStore added from [since] on (wall-clock millis, where its period chip
 * starts), the newest first; for all time (null) the whole library, songs without a date last.
 */
fun recentlyAdded(library: Library, since: Long?): List<Song> =
    library.songs.filter { song -> since == null || song.addedAt?.let { it >= since } == true }.sortedByDescending { it.addedAt }

/** How many songs "Most played" holds: its top 50, in any period. */
const val PLAYED_LIST_SIZE: Int = 50

/**
 * How many songs "Recently played" holds: its latest 500, so its chips show their own songs (the latest 50 would be
 * the same in every period of a few weeks), while years of plays stay a quick list.
 */
const val RECENTLY_PLAYED_SIZE: Int = 500

/** "Most played": the [PLAYED_LIST_SIZE] songs played most since [since] (null: all time), the most first; those gone or hidden left out. */
suspend fun mostPlayed(plays: PlaysQuery, library: Library, since: Long?): List<Song> = library.listed(plays.mostPlayed(PLAYED_LIST_SIZE, since).map { it.song })

/** "Recently played": the [RECENTLY_PLAYED_SIZE] songs played last since [since] (null: all time), the latest first; those gone or hidden left out. */
suspend fun recentlyPlayed(plays: PlaysQuery, library: Library, since: Long?): List<Song> =
    library.listed(plays.recentlyPlayed(RECENTLY_PLAYED_SIZE, since).map { it.song })

/**
 * "Not played": the library's songs without a play Most played counts since [since] (null: ever), podcast episodes aside
 * as there, each with its plays of all time as Most played counts them (null: never played); those never played first,
 * the newest added first (songs without a date last), then those played longest ago.
 */
suspend fun notPlayed(plays: PlaysQuery, library: Library, since: Long?): List<Pair<Song, SongPlays?>> {
    // Every song Most played counts, not only its top 50.
    val ever = plays.mostPlayed(Int.MAX_VALUE).associateBy { it.song.path }
    val played = if (since == null) ever.keys else plays.mostPlayed(Int.MAX_VALUE, since).mapTo(HashSet()) { it.song.path }
    return library.songs.filter { !it.isPodcast && it.path !in played }
        .map { it to ever[it.path] }
        .sortedWith(compareBy<Pair<Song, SongPlays?>, Long?>(nullsFirst()) { it.second?.lastPlayedAt }.thenByDescending { it.first.addedAt ?: Long.MIN_VALUE })
}
