package app.lyrify.dupes

import app.lyrify.data.StartedOver
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/** What the Duplicates tab remembers between runs of the app. */
data class DuplicatesMemory(
    /** The last scan's groups, without those the user said are not duplicates; null before the first scan. */
    val results: ScanResults? = null,
    /** "Not duplicates": the [DuplicateGroup.key]s of groups never shown again. */
    val notDuplicates: Set<String> = emptySet(),
    /** Groups the user has opened: not counted in the tab's badge. */
    val reviewed: Set<String> = emptySet(),
    /**
     * Files the phone's trash dialog was opened for and whose answer was not handled yet. Kept so that an answer the app
     * did not live to hear is still settled ([Duplicates]); empty otherwise.
     */
    val pendingTrash: List<AudioFile> = emptyList(),
    /** Songs KJB moved to the phone's trash, restorable from the tab until they expire. */
    val trashed: List<TrashedSong> = emptyList(),
)

/** A song KJB moved to the phone's trash, at [trashedAt]: [file] as it was, restorable until [expiresAt] (wall-clock millis). */
@Serializable
data class TrashedSong(val file: AudioFile, val trashedAt: Long, val expiresAt: Long)

/**
 * [songs] as the phone's trash has them [now]: [inTrash] holds the ids in the trash, with when the phone deletes each
 * (null when MediaStore did not say), or is null when MediaStore could not be read. A song no longer in the trash
 * (restored, or deleted for good) or past its expiry drops off; while MediaStore cannot be read, only the expiry counts.
 */
fun stillTrashed(songs: List<TrashedSong>, inTrash: Map<Long, Long?>?, now: Long): List<TrashedSong> =
    songs.mapNotNull { song ->
        when {
            inTrash == null -> song
            song.file.id !in inTrash -> null
            else -> song.copy(expiresAt = inTrash[song.file.id] ?: song.expiresAt)
        }
    }.filter { it.expiresAt > now }

/**
 * The stored form of [DuplicatesMemory]: JSON with a version. Read leniently, as the ledger is: fields a newer version
 * wrote are ignored, fields added since take their defaults, and each group or file is read on its own, so one this
 * version cannot read (a newer confidence, a missing field) is left out instead of losing the rest. The user's
 * decisions are plain strings, always read. Version 1 grouped identical files by their bytes and keyed groups by ids
 * and sizes: its groups are dropped, to be found again by their audio, and its decisions keep their ids.
 */
object DuplicatesJson {
    const val VERSION: Int = 2

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(memory: DuplicatesMemory): String {
        val root = buildMap<String, JsonElement> {
            put(VERSION_KEY, JsonPrimitive(VERSION))
            put(FULL_HASHES_KEY, JsonPrimitive(true))
            memory.results?.let { put(RESULTS_KEY, json.encodeToJsonElement(ScanResults.serializer(), it)) }
            put(NOT_DUPLICATES_KEY, JsonArray(memory.notDuplicates.sorted().map(::JsonPrimitive)))
            put(REVIEWED_KEY, JsonArray(memory.reviewed.sorted().map(::JsonPrimitive)))
            put(PENDING_TRASH_KEY, JsonArray(memory.pendingTrash.map { json.encodeToJsonElement(AudioFile.serializer(), it) }))
            put(TRASHED_KEY, JsonArray(memory.trashed.map { json.encodeToJsonElement(TrashedSong.serializer(), it) }))
        }
        return json.encodeToString(JsonObject.serializer(), JsonObject(root))
    }

    /** The memory in [text]; null when it is not one at all (not a JSON object). */
    fun decode(text: String): DuplicatesMemory? {
        val root = try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: return null
        val version = (root[VERSION_KEY] as? JsonPrimitive)?.intOrNull ?: 1
        return DuplicatesMemory(
            results = (root[RESULTS_KEY] as? JsonObject)?.takeIf { version >= VERSION }?.let {
                results(it, fullHashes = (root[FULL_HASHES_KEY] as? JsonPrimitive)?.booleanOrNull == true)
            },
            notDuplicates = strings(root[NOT_DUPLICATES_KEY]).mapTo(mutableSetOf(), ::idsOnly),
            reviewed = strings(root[REVIEWED_KEY]).mapTo(mutableSetOf(), ::idsOnly),
            pendingTrash = items(root[PENDING_TRASH_KEY], AudioFile.serializer()),
            trashed = items(root[TRASHED_KEY], TrashedSong.serializer()),
        )
    }

    /**
     * The results, with the groups this version reads (and that still are groups); null without a scan time. Builds
     * that did not write [FULL_HASHES_KEY] called files of [OLD_FULL_LIMIT] or more with no audio-only hash (another
     * format, or one whose payload did not parse) Identical on their first and last bytes alone, so every such Identical
     * group is dropped from what such a build stored ([fullHashes] false); the next scan finds them again if they are.
     */
    private fun results(stored: JsonObject, fullHashes: Boolean): ScanResults? {
        val scannedAt = (stored[SCANNED_AT_KEY] as? JsonPrimitive)?.longOrNull ?: return null
        val scanned = (stored[SCANNED_KEY] as? JsonPrimitive)?.intOrNull ?: 0
        val groups = items(stored[GROUPS_KEY], DuplicateGroup.serializer()).filter { group ->
            group.files.size > 1 && !(
                !fullHashes &&
                    group.confidence == Confidence.IDENTICAL &&
                    group.files.any { it.size >= OLD_FULL_LIMIT }
                )
        }
        return ScanResults(scannedAt, scanned, groups)
    }

    private fun <T> items(element: JsonElement?, serializer: KSerializer<T>): List<T> =
        (element as? JsonArray).orEmpty().mapNotNull { item ->
            try {
                json.decodeFromJsonElement(serializer, item)
            } catch (_: IllegalArgumentException) {
                // A SerializationException is one.
                null
            }
        }

    /** A group key as [DuplicateGroup.key] has it: "1:10,2:10" (version 1, ids and sizes) is "1,2". */
    private fun idsOnly(key: String): String = key.split(',').joinToString(",") { it.substringBefore(':') }

    private fun strings(element: JsonElement?): Set<String> =
        (element as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content }.toSet()

    private const val VERSION_KEY: String = "version"
    private const val RESULTS_KEY: String = "results"
    private const val NOT_DUPLICATES_KEY: String = "notDuplicates"
    private const val REVIEWED_KEY: String = "reviewed"
    private const val PENDING_TRASH_KEY: String = "pendingTrash"
    private const val TRASHED_KEY: String = "trashed"
    private const val SCANNED_AT_KEY: String = "scannedAt"
    private const val SCANNED_KEY: String = "scanned"
    private const val GROUPS_KEY: String = "groups"
    private const val FULL_HASHES_KEY: String = "fullHashes"
    private const val OLD_FULL_LIMIT: Long = 64L * 1024 * 1024
}

/**
 * [DuplicatesMemory] in one app-private file (never backed up: allowBackup is off), written whole or not at all
 * (written aside, then moved over). One that is not a memory at all is first copied beside it as
 * `duplicates-corrupt-<epochMillis>.json` (the newest copy only), logged by its size only, and the tab starts over. One
 * that cannot be read, or not copied, is never written over: saves fail until a load reads it. Blocking.
 */
class DuplicatesStore(private val file: File, private val clock: () -> Long = System::currentTimeMillis, private val log: (String) -> Unit = {}) {
    /** The file could not be read or kept aside: a save would lose it. */
    @Volatile
    private var held = false

    /**
     * Whether the file was read, or there is none: false while the one there cannot be, until a save writes over it, so
     * a backup leaves the choices out rather than keep none.
     */
    @Volatile
    var readable: Boolean = false
        private set

    fun load(): DuplicatesMemory {
        readable = !file.isFile
        if (!file.isFile) return DuplicatesMemory().also { held = false }
        val bytes = try {
            file.readBytes()
        } catch (e: IOException) {
            log("duplicates: not readable (${e.javaClass.simpleName}), kept as it is")
            held = true
            return DuplicatesMemory()
        }
        DuplicatesJson.decode(bytes.decodeToString())?.let { memory ->
            held = false
            readable = true
            return memory
        }
        // The note first: without it a backup would take the tab's fresh start for the user's choices.
        try {
            StartedOver(file.absoluteFile.parentFile ?: throw IOException("no folder"), NOTE).mark()
        } catch (e: IOException) {
            log("duplicates: stored file unreadable, no note made (${e.javaClass.simpleName}), kept as it is")
            held = true
            return DuplicatesMemory()
        }
        held = !keep(bytes)
        // Kept aside: the file starts over too, so the note alone keeps the choices out and Start fresh sticks.
        if (!held) save(DuplicatesMemory())
        return DuplicatesMemory()
    }

    /** A copy of [bytes], a file that is not a memory, beside it before the tab starts over; false when none could be made. */
    private fun keep(bytes: ByteArray): Boolean {
        val folder = file.parentFile ?: return false
        val copies = folder.listFiles().orEmpty().filter { it.name.startsWith(CORRUPT_PREFIX) && it.name.endsWith(CORRUPT_SUFFIX) }
        if (copies.any { it.length() == bytes.size.toLong() && it.readBytes().contentEquals(bytes) }) return true
        val copy = File(folder, "$CORRUPT_PREFIX${clock()}$CORRUPT_SUFFIX")
        try {
            Files.write(copy.toPath(), bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC)
        } catch (e: IOException) {
            log("duplicates: stored file unreadable (${bytes.size} bytes), not kept aside (${e.javaClass.simpleName}), kept as it is")
            return false
        }
        log("duplicates: stored file unreadable, kept as ${copy.name} (${bytes.size} bytes), starting over")
        copies.forEach { old ->
            try {
                Files.deleteIfExists(old.toPath())
            } catch (e: IOException) {
                log("duplicates: old copy ${old.name} not removed: ${e.javaClass.simpleName}")
            }
        }
        return true
    }

    /** False when it could not be written; the file before stays then. */
    fun save(memory: DuplicatesMemory): Boolean {
        if (held) {
            log("duplicates: not written, the stored file is kept as it is")
            return false
        }
        val aside = File(file.path + TMP)
        return try {
            file.parentFile?.mkdirs()
            // On storage before the move: a power cut after it must not leave an empty file.
            FileOutputStream(aside).use { out ->
                out.write(DuplicatesJson.encode(memory).encodeToByteArray())
                out.fd.sync()
            }
            Files.move(aside.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            readable = true
            true
        } catch (e: IOException) {
            aside.delete()
            log("duplicates: not written (${e.javaClass.simpleName})")
            false
        }
    }

    companion object {
        /** Its [StartedOver] note, beside the file: a backup leaves the choices out while it is there. */
        const val NOTE: String = "duplicates"
        private const val TMP: String = ".tmp"
        private const val CORRUPT_PREFIX: String = "duplicates-corrupt-"
        private const val CORRUPT_SUFFIX: String = ".json"
    }
}
