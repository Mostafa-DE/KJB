package app.lyrify.huddle

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import app.lyrify.backup.JsonFields
import app.lyrify.data.ReadAgain
import app.lyrify.data.SyncedMoves
import app.lyrify.data.keepAside
import app.lyrify.data.writeWithRetries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.Path

/** The answers to "Is this the song?" kept, the newest: one for each song friends sent, for years. */
const val CARD_ANSWERS: Int = 1000

/** [yes] for a friend's [song] and the copy at [path], first, in place of an earlier answer for them. */
fun List<CardAnswer>.answered(song: CardSong, path: String, yes: Boolean): List<CardAnswer> =
    listOf(CardAnswer(song, path, yes)) + filterNot { it.song == song && it.path == path }

/** The answers as Android's `downloads.json` and the iPhone's `card-answers.json` hold them: one that cannot be read is dropped. */
object CardAnswersJson {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(answers: List<CardAnswer>): JsonArray = JsonArray(answers.map { json.encodeToJsonElement(CardAnswer.serializer(), it) })

    fun decode(answers: JsonElement?): List<CardAnswer> = (answers as? JsonArray).orEmpty().mapNotNull { element ->
        try {
            json.decodeFromJsonElement(CardAnswer.serializer(), element)
        } catch (_: IllegalArgumentException) {
            // A SerializationException is one.
            null
        }
    }
}

/**
 * The iPhone's answers to "Is this the song?", which has no Downloads to keep them beside: on DataStore over Okio,
 * `card-answers.json` at [file]; one that is no JSON object first copied to [backupDir] ([keepAside]), then started over;
 * none while it cannot be read, then what it holds; a failed write tried again a few times, then false,
 * and that answer shows all the same and is written with the next one, as Android's Downloads does. One per file and
 * process. `syncFile` syncs by path, so [fileSystem]'s paths are FileSystem.SYSTEM's.
 */
internal class OkioCardAnswers(
    private val fileSystem: FileSystem,
    file: Path,
    private val backupDir: Path,
    scope: CoroutineScope,
    private val clock: () -> Long,
    sync: (Path) -> Unit,
    private val log: (String) -> Unit,
) {
    private val store = DataStoreFactory.create(
        storage = OkioStorage(SyncedMoves(fileSystem, sync), JsonFile()) { file },
        corruptionHandler = ReplaceFileCorruptionHandler { emptyList() },
        scope = scope,
    )

    private val reads = ReadAgain()

    /** The answers not written yet, the newest first. */
    private val unwritten = MutableStateFlow(emptyList<CardAnswer>())

    /** The newest first. */
    val kept: Flow<List<CardAnswer>> = reads.reading(store.data) { e ->
        log("card-answers unreadable: ${e::class.simpleName}")
        emptyList()
    }.combine(unwritten) { stored, more -> stored.with(more) }

    suspend fun answered(song: CardSong, path: String, yes: Boolean): Boolean {
        unwritten.update { it.answered(song, path, yes) }
        return writeWithRetries(onFailure = { log("card-answers not written: ${it::class.simpleName}") }) {
            var more = emptyList<CardAnswer>()
            // Read in the store's turn: an older answer still trying never goes over a newer one.
            store.updateData { stored ->
                more = unwritten.value
                stored.with(more)
            }
            unwritten.update { it - more.toSet() }
        }.also { if (it) reads.worked() }
    }

    private fun List<CardAnswer>.with(more: List<CardAnswer>): List<CardAnswer> =
        more.foldRight(this) { answer, all -> all.answered(answer.song, answer.path, answer.yes) }.take(CARD_ANSWERS)

    private inner class JsonFile : OkioSerializer<List<CardAnswer>> {
        override val defaultValue: List<CardAnswer> = emptyList()

        override suspend fun readFrom(source: BufferedSource): List<CardAnswer> {
            val bytes = source.readByteArray()
            val root = JsonFields.jsonObject(bytes.decodeToString())
                ?: throw CorruptionException("Unreadable card-answers, kept as ${keepAside(fileSystem, backupDir, "card-answers", bytes, clock, log)}")
            return CardAnswersJson.decode(root["answers"])
        }

        override suspend fun writeTo(t: List<CardAnswer>, sink: BufferedSink) {
            sink.writeUtf8(JsonObject(mapOf("version" to JsonPrimitive(1), "answers" to CardAnswersJson.encode(t))).toString())
        }
    }
}
