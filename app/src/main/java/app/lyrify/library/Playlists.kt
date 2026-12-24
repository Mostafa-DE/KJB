package app.lyrify.library

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import app.lyrify.data.StartedOver
import app.lyrify.data.writeWithRetries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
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
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardOpenOption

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
 * Reads and writes [PlaylistsState]. A file that is not playlists at all is first copied to [backupDir] as
 * `playlists-corrupt-<epochMillis>.json` (the [MAX_BACKUPS] newest copies are kept) with a [StartedOver] note, and
 * only then reported as corrupt, so the store starts over without losing the user's playlists. When they cannot be made, the read fails with a
 * plain IOException instead and the file stays as it is. DataStore reads a corrupt file twice before it starts over: the
 * second read finds the copy of the first. The log gets counts, sizes and names of copies only.
 */
internal class PlaylistsSerializer(private val backupDir: File, private val clock: () -> Long, private val log: (String) -> Unit) : Serializer<PlaylistsState> {
    override val defaultValue: PlaylistsState = PlaylistsState()

    override suspend fun readFrom(input: InputStream): PlaylistsState {
        val bytes = input.readBytes()
        val state = PlaylistsJson.decode(bytes.decodeToString()) { log("playlists: $it song entries without a path left out") }
            ?: throw CorruptionException("Unreadable playlists, kept as ${keep(bytes)}")
        if (state.unknownPlaylists.isNotEmpty() || state.unknownCollections.isNotEmpty()) {
            log("playlists: ${state.unknownPlaylists.size + state.unknownCollections.size} entries from a newer version kept as they are")
        }
        return state
    }

    override suspend fun writeTo(t: PlaylistsState, output: OutputStream) {
        output.write(PlaylistsJson.encode(t).encodeToByteArray())
    }

    /** The name of a copy of [bytes] in [backupDir]: one already there, or a new one. Throws an IOException when it cannot make one. */
    private fun keep(bytes: ByteArray): String {
        StartedOver(backupDir, NOTE).mark()
        backups().firstOrNull { (_, copy) -> copy.length() == bytes.size.toLong() && copy.readBytes().contentEquals(bytes) }?.let { return it.second.name }
        val copy = File(backupDir, "$BACKUP_PREFIX${clock()}$BACKUP_SUFFIX")
        // On storage before the store starts over.
        Files.write(copy.toPath(), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC)
        log("playlists unreadable: kept as ${copy.name} (${bytes.size} bytes), starting over")
        // The new copy always stays, even when the clock stepped back and it is not the newest by its name.
        backups().filter { it.second != copy }.sortedByDescending { it.first }.drop(MAX_BACKUPS - 1).forEach { (_, old) ->
            try {
                Files.deleteIfExists(old.toPath())
            } catch (e: IOException) {
                log("playlists: old copy ${old.name} not removed: ${e.javaClass.simpleName}")
            }
        }
        return copy.name
    }

    /** The copies in [backupDir], with the time in their names. */
    private fun backups(): List<Pair<Long, File>> = backupDir.listFiles().orEmpty().mapNotNull { file ->
        val time = file.name.takeIf { it.startsWith(BACKUP_PREFIX) && it.endsWith(BACKUP_SUFFIX) }
            ?.removePrefix(BACKUP_PREFIX)?.removeSuffix(BACKUP_SUFFIX)?.toLongOrNull()
        time?.let { it to file }
    }

    companion object {
        const val MAX_BACKUPS: Int = 3

        /** Its [StartedOver] note's name. */
        const val NOTE: String = "playlists"
        private const val BACKUP_PREFIX: String = "playlists-corrupt-"
        private const val BACKUP_SUFFIX: String = ".json"
    }
}

/** The playlists' DataStore at [file]: one per file and process. It starts over only once [PlaylistsSerializer] kept a copy in [backupDir]. */
internal fun playlistsStore(file: File, backupDir: File, scope: CoroutineScope, clock: () -> Long, log: (String) -> Unit): DataStore<PlaylistsState> =
    DataStoreFactory.create(
        serializer = PlaylistsSerializer(backupDir, clock, log),
        corruptionHandler = ReplaceFileCorruptionHandler { PlaylistsState() },
        scope = scope,
        produceFile = { file },
    )

/**
 * [PlaylistStore] and [FavouritesPort] on a DataStore: app-private `files/datastore/playlists.json`, never backed up by
 * the phone (allowBackup is off; KJB's own backup holds it from 3.0). A failed write is retried a few times, then
 * reported. Built once per process by [LibraryGraph].
 */
class PlaylistsRepository internal constructor(
    private val store: DataStore<PlaylistsState>,
    private val clock: () -> Long,
    private val newId: () -> String,
    private val log: (String) -> Unit,
) : PlaylistStore {
    override val state: Flow<PlaylistsState> = store.data.catch { e ->
        if (e !is IOException) throw e
        log("playlists unreadable: ${e.javaClass.simpleName}")
        emit(PlaylistsState())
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
    } catch (e: IOException) {
        log("playlists unreadable: ${e.javaClass.simpleName}")
        null
    }

    private suspend fun write(change: (PlaylistsState) -> PlaylistsState): Boolean =
        writeWithRetries(onFailure = { log("playlists not written: ${it.javaClass.simpleName}") }) { store.updateData(change) }
}
