package app.lyrify.library

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import app.lyrify.data.ReadAgain
import app.lyrify.data.SyncedMoves
import app.lyrify.data.asIOException
import app.lyrify.data.keepAside
import app.lyrify.data.writeWithRetries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.Path

/**
 * The stored form of [PlaylistsState]: JSON with a schema version. Read leniently, item by item, as the ledger is: keys
 * this version does not know are ignored, a playlist or favourite collection it cannot read is kept as stored (and
 * written back after the others), and a song entry without a path is dropped and counted. Only text that is not a JSON
 * object at all is not playlists.
 */
object PlaylistsJson {
    const val SCHEMA_VERSION: Int = 1

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(state: PlaylistsState): String = json.encodeToString(
        JsonObject.serializer(),
        JsonObject(
            mapOf(
                SCHEMA_VERSION_KEY to JsonPrimitive(SCHEMA_VERSION),
                PLAYLISTS_KEY to JsonArray(state.playlists.map(::playlist) + state.unknownPlaylists),
                FAVOURITES_KEY to JsonObject(
                    buildMap {
                        put(SONGS_KEY, songs(state.favouriteSongs))
                        put(COLLECTIONS_KEY, JsonArray(state.favouriteCollections.map(::collection) + state.unknownCollections))
                        // Beside the songs, which stay as 3.1.0 reads them; a file without dates is as 3.1.0 wrote it.
                        if (state.favouriteAdded.isNotEmpty()) put(ADDED_KEY, JsonObject(state.favouriteAdded.mapValues { JsonPrimitive(it.value) }))
                    },
                ),
            ),
        ),
    )

    /** The state in [text]; null when it is not a JSON object. [onDropped] hears how many song entries had no path, when any did. */
    fun decode(text: String, onDropped: (Int) -> Unit = {}): PlaylistsState? {
        val root = try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: return null
        var dropped = 0
        val songs = { element: JsonElement? ->
            val stored = (element as? JsonArray).orEmpty()
            stored.mapNotNull(::song).also { dropped += stored.size - it.size }
        }
        val playlists = (root[PLAYLISTS_KEY] as? JsonArray).orEmpty().map { it to playlist(it, songs) }
        val favourites = root[FAVOURITES_KEY] as? JsonObject
        val collections = (favourites?.get(COLLECTIONS_KEY) as? JsonArray).orEmpty().map { it to collection(it) }
        val favouriteSongs = songs(favourites?.get(SONGS_KEY))
        return PlaylistsState(
            playlists = playlists.mapNotNull { it.second },
            favouriteSongs = favouriteSongs,
            favouriteCollections = collections.mapNotNull { it.second },
            favouriteAdded = added(favourites?.get(ADDED_KEY), favouriteSongs.mapTo(HashSet()) { it.path }),
            unknownPlaylists = playlists.filter { it.second == null }.map { it.first },
            unknownCollections = collections.filter { it.second == null }.map { it.first },
        ).also { if (dropped > 0) onDropped(dropped) }
    }

    /** The dates of [favourites] in [element], read leniently: one not a time after 1970, or of a song no favourite, is dropped. */
    private fun added(element: JsonElement?, favourites: Set<String>): Map<String, Long> = (element as? JsonObject).orEmpty()
        .mapNotNull { (path, at) -> (at as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it > 0 && path in favourites }?.let { path to it } }
        .toMap()

    private fun playlist(playlist: Playlist): JsonElement = JsonObject(
        mapOf(
            ID_KEY to JsonPrimitive(playlist.id),
            NAME_KEY to JsonPrimitive(playlist.name),
            CREATED_AT_KEY to JsonPrimitive(playlist.createdAt),
            SONGS_KEY to songs(playlist.songs),
        ),
    )

    /** Null for one this version cannot read: no id or name, or songs in a form it does not know. */
    private fun playlist(element: JsonElement, songs: (JsonElement?) -> List<SongRef>): Playlist? {
        val stored = element as? JsonObject ?: return null
        val id = stored[ID_KEY]?.text()?.takeIf(String::isNotBlank) ?: return null
        val name = stored[NAME_KEY]?.text() ?: return null
        val list = stored[SONGS_KEY]
        if (list != null && list !is JsonArray) return null
        return Playlist(id, name, songs(list), (stored[CREATED_AT_KEY] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: 0)
    }

    private fun songs(songs: List<SongRef>): JsonArray = JsonArray(songs.map { json.encodeToJsonElement(SongRef.serializer(), it) })

    private fun song(element: JsonElement): SongRef? = try {
        json.decodeFromJsonElement(SongRef.serializer(), element).takeIf { it.path.isNotBlank() }
    } catch (_: IllegalArgumentException) {
        // A SerializationException is one.
        null
    }

    private fun collection(collection: FavouriteCollection): JsonElement =
        JsonObject(mapOf(KIND_KEY to JsonPrimitive(collection.kind.name), KEY_KEY to JsonPrimitive(collection.key)))

    private fun collection(element: JsonElement): FavouriteCollection? {
        val stored = element as? JsonObject ?: return null
        val kind = CollectionKind.entries.firstOrNull { it.name == stored[KIND_KEY]?.text() } ?: return null
        return FavouriteCollection(kind, stored[KEY_KEY]?.text() ?: return null)
    }

    private fun JsonElement.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private const val SCHEMA_VERSION_KEY: String = "schemaVersion"
    private const val PLAYLISTS_KEY: String = "playlists"
    private const val FAVOURITES_KEY: String = "favourites"
    private const val SONGS_KEY: String = "songs"
    private const val COLLECTIONS_KEY: String = "collections"
    private const val ADDED_KEY: String = "added"
    private const val ID_KEY: String = "id"
    private const val NAME_KEY: String = "name"
    private const val CREATED_AT_KEY: String = "createdAt"
    private const val KIND_KEY: String = "kind"
    private const val KEY_KEY: String = "key"
}

/**
 * [PlaylistStore] and [FavouritesPort] on a DataStore: app-private `datastore/playlists.json`, on Android never backed up by
 * the phone (allowBackup is off; KJB's own backup holds it from 3.0). While the file can't be read a new collector gets
 * [PlaylistsState.UNREADABLE], then what it holds; one that has it keeps it. A failed write is retried a few times, then
 * reported. Built once per process: Android's LibraryGraph, the iPhone's IosPlaylists.
 */
class PlaylistsRepository(
    private val store: DataStore<PlaylistsState>,
    private val clock: () -> Long,
    private val newId: () -> String,
    private val log: (String) -> Unit,
) : PlaylistStore {
    private val reads = ReadAgain()

    override val state: Flow<PlaylistsState> = reads.reading(store.data) { e ->
        log("playlists unreadable: ${e::class.simpleName}")
        PlaylistsState.UNREADABLE
    }

    override val songs: Flow<List<SongRef>> = state.map { it.favouriteSongs }.distinctUntilChanged()

    override val collections: Flow<List<FavouriteCollection>> = state.map { it.favouriteCollections }.distinctUntilChanged()

    override suspend fun setSongs(songs: List<SongRef>, favourite: Boolean): Boolean = write { it.favourite(songs, favourite, at = clock()) }

    override suspend fun setCollection(collection: FavouriteCollection, favourite: Boolean): Boolean = write { it.favourite(collection, favourite) }

    override suspend fun create(name: String, songs: List<SongRef>): Playlist? {
        val trimmed = name.trim().takeIf(String::isNotEmpty) ?: return null
        val playlist = Playlist(newId(), trimmed, songs, clock())
        return playlist.takeIf { write { it.put(playlist) } }
    }

    override suspend fun rename(id: String, name: String): Boolean = write { it.rename(id, name) }

    override suspend fun add(id: String, songs: List<SongRef>): Boolean = write { it.add(id, songs) }

    override suspend fun removeAt(id: String, positions: Set<Int>): Boolean = write { it.removeAt(id, positions) }

    override suspend fun delete(id: String): Boolean = write { it.delete(id) }

    override suspend fun arrange(id: String, order: List<SongRef>): Boolean = write { it.arrange(id, order) }

    override suspend fun arrangeFavourites(order: List<SongRef>): Boolean = write { it.arrangeFavourites(order) }

    override suspend fun put(playlist: Playlist): Boolean = write { it.put(playlist) }

    override suspend fun edit(id: String, change: (Playlist) -> Playlist): Boolean = write { state -> state.playlist(id)?.let { state.put(change(it)) } ?: state }

    override suspend fun forget(paths: Set<String>): Boolean = write { it.forget(paths) }

    override suspend fun update(change: (PlaylistsState) -> PlaylistsState): Boolean = write(change)

    override suspend fun stored(): PlaylistsState? = try {
        store.data.first()
    } catch (e: Exception) {
        val failure = e.asIOException() ?: throw e
        log("playlists unreadable: ${failure::class.simpleName}")
        null
    }

    private suspend fun write(change: (PlaylistsState) -> PlaylistsState): Boolean =
        writeWithRetries(onFailure = { log("playlists not written: ${it::class.simpleName}") }) { store.updateData(change) }
            .also { if (it) reads.worked() }
}

/**
 * The iPhone's playlists' DataStore over Okio, `playlists.json` at [file] as PlaylistsSerializer (:app) keeps it: the same
 * JSON; one that is not playlists first copied to [backupDir] ([keepAside], [COPIES] of them), then started over. One per
 * file and process. `syncFile` syncs by path, so [fileSystem]'s paths are FileSystem.SYSTEM's.
 */
internal fun okioPlaylistsStore(
    fileSystem: FileSystem,
    file: Path,
    backupDir: Path,
    scope: CoroutineScope,
    clock: () -> Long,
    sync: (Path) -> Unit,
    log: (String) -> Unit,
): DataStore<PlaylistsState> = DataStoreFactory.create(
    storage = OkioStorage(SyncedMoves(fileSystem, sync), JsonFile(fileSystem, backupDir, clock, log)) { file },
    corruptionHandler = ReplaceFileCorruptionHandler { PlaylistsState() },
    scope = scope,
)

/** The JSON in the file, as PlaylistsSerializer reads and writes it on Android. */
private class JsonFile(
    private val fileSystem: FileSystem,
    private val backupDir: Path,
    private val clock: () -> Long,
    private val log: (String) -> Unit,
) : OkioSerializer<PlaylistsState> {
    override val defaultValue: PlaylistsState = PlaylistsState()

    override suspend fun readFrom(source: BufferedSource): PlaylistsState {
        val bytes = source.readByteArray()
        val state = PlaylistsJson.decode(bytes.decodeToString()) { log("playlists: $it song entries without a path left out") }
            ?: throw CorruptionException("Unreadable playlists, kept as ${keepAside(fileSystem, backupDir, "playlists", bytes, clock, log, COPIES)}")
        if (state.unknownPlaylists.isNotEmpty() || state.unknownCollections.isNotEmpty()) {
            log("playlists: ${state.unknownPlaylists.size + state.unknownCollections.size} entries from a newer version kept as they are")
        }
        return state
    }

    override suspend fun writeTo(t: PlaylistsState, sink: BufferedSink) {
        sink.write(PlaylistsJson.encode(t).encodeToByteArray())
    }
}

/** PlaylistsSerializer.MAX_BACKUPS on Android: playlists are made by hand, so more than the newest copy stays. */
private const val COPIES: Int = 3
