package app.lyrify.backup

import android.app.Application
import android.content.Context
import androidx.datastore.dataStoreFile
import app.lyrify.addon.Handover
import app.lyrify.addon.ModelHandover
import app.lyrify.data.LyricsStatus
import app.lyrify.data.StartedOver
import app.lyrify.data.all
import app.lyrify.data.recorded
import app.lyrify.dupes.duplicates
import app.lyrify.lyrics.LocalTrack
import app.lyrify.overnight.AiLyrics
import app.lyrify.settings.Settings
import app.lyrify.tones.MediaRow
import app.lyrify.tones.SavedTone
import app.lyrify.tones.ToneKind
import app.lyrify.tones.isSavedTone
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * KJB 2.0 updated in place: what a person would miss is there. It had no player, so no playlists, queues, plays or
 * settings: lyrics, tones, duplicates and the AI are all it kept. `from-2.0/` was written by the stores of 2.0.1 and
 * 2.0.0 with made-up songs: fill.sh in lyrify-bench handoff/ios/release-checks/from-200 makes it again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class From200Test {
    private val app: Context = RuntimeEnvironment.getApplication()
    private val stores by lazy { AppBackupStores(app) }

    // The app's stores are made once in a class loader: a package name of its own gives each test another one.

    @Test
    @Config(instrumentedPackages = ["from200.last"])
    fun `a phone updated from 2_0_1 has everything it had`() = kept("phone-2.0.1.zip")

    @Test
    @Config(instrumentedPackages = ["from200.first"])
    fun `a phone updated from 2_0_0 has everything it had`() = kept("phone-2.0.0.zip")

    private fun kept(phone: String) = runBlocking {
        ZipInputStream(checkNotNull(javaClass.getResourceAsStream("/from-2.0/$phone")) { phone }).use { zip ->
            generateSequence { zip.nextEntry }.forEach { entry ->
                File(app.dataDir, entry.name).apply { parentFile!!.mkdirs() }.outputStream().use(zip::copyTo)
            }
        }
        val ledgerFile = app.dataStoreFile("ledger.json")
        val tonesFile = app.dataStoreFile("tones.json")
        val duplicatesFile = File(app.filesDir, "duplicates.json")
        val songsBefore = json(ledgerFile).getValue("entries").jsonObject
        val tonesBefore = json(tonesFile).getValue("tones").jsonObject
        val duplicatesBefore = json(duplicatesFile)
        withTimeout(60_000) {
            val ledger = stores.ledger()!!
            assertEquals("every song with lyrics looked up, and no entry unread", 17 to 0, ledger.entries.size to ledger.unknownEntries.size)
            val songs = ledger.entries.values.associateBy { it.title }
            assertEquals("the lyrics KJB wrote, which it can still remove", listOf(LyricsStatus.SYNCED to true, LyricsStatus.AI_ALIGNED to true), listOf("Paper Lantern", "Tide Bell").map { songs.getValue(it).run { status to removable } })
            assertEquals("the lyrics removed, not looked up again", LyricsStatus.REMOVED to null, songs.getValue("Low Water").run { status to nextAttemptAt })
            assertEquals("the lyrics to pick from", listOf(7001L to "Mira Solen", 7002L to "Kit Calloway"), songs.getValue("Night Ferry").candidates.map { it.id to it.artist })
            assertEquals("the song none of them was", listOf("Not These"), songs.values.filter { it.declined }.map { it.title })

            val tones = stores.tones()!!
            assertEquals("the tones", listOf("Low Water (Lyrify)" to ToneKind.ALARM, "Paper Lantern (Lyrify)" to ToneKind.RINGTONE), tones.newestFirst().map { it.name to it.kind })
            assertTrue("a tone KJB can still rename and delete", isSavedTone(tones.tones.getValue(501), MediaRow("Paper Lantern (Lyrify)", "Paper Lantern (Lyrify).m4a", 480_000, "Ringtones/")))

            assertEquals("the songs that are no duplicates, and those seen", DuplicateChoices(setOf("11,12"), setOf("13,14")), stores.duplicates())
            assertEquals("the song in the phone's trash", listOf(16L), duplicates(app).state.first { it.loaded }.trashed.map { it.file.id })

            assertTrue("the AI's switch", stores.aiLyrics())
            val models = Handover(ModelHandover.legacyFolder(app), send = { file, _ -> error("${file.name} was sent") }, sha256 = { "" }, markDone = { error("done") }).files()
            assertEquals("the AI's models, for the add-on", true to 8, ModelHandover.pending(app) to models.size)
            assertEquals("the AI's log", 1, AiLyrics.runLog(app).tail(10).size)
            assertEquals("the AI's guard", setOf("Song plain only"), AiLyrics.crashGuard(app) { error(it) }.paths().map { File(it).nameWithoutExtension }.toSet())
            assertEquals("the settings, new to this phone", Settings(), stores.settings())

            // The first change to each store writes its whole file anew.
            assertTrue(stores.updateLedger { it.put(recorded(null, LocalTrack("/new.mp3", "New", null, null, 1_000), LyricsStatus.NOT_FOUND, null, 1)) })
            assertTrue(stores.addTones(listOf(SavedTone(900, "New", ToneKind.ALARM, "/new.mp3", 0, 1_000))))
            assertTrue(stores.addDuplicates(DuplicateChoices(setOf("90,91"), emptySet())))
        }
        same("ledger", songsBefore, json(ledgerFile).getValue("entries").jsonObject - "/new.mp3")
        same("tones", tonesBefore, json(tonesFile).getValue("tones").jsonObject - "900")
        listOf("trashed", "pendingTrash").forEach { same(it, listed(duplicatesBefore, it), listed(json(duplicatesFile), it)) }

        assertEquals("a store that started over", emptyList<String>(), StartedOver.all(app.filesDir).map { it.store })
        assertEquals("a file kept aside as unreadable", emptyList<String>(), app.filesDir.walk().map { it.name }.filter { "corrupt" in it }.toList())
    }

    /** Every value [before] had is in [after] unchanged; a field added since may be beside it. */
    private fun same(what: String, before: Map<String, JsonElement>, after: Map<String, JsonElement>) {
        assertEquals("$what: the same keys", before.keys, after.keys)
        before.forEach { (key, value) -> assertEquals("$what: $key", value, has(value, after.getValue(key))) }
    }

    /** [after] without what [before] does not know. */
    private fun has(before: JsonElement, after: JsonElement): JsonElement = when {
        before is JsonObject && after is JsonObject -> JsonObject(after.filterKeys { it in before }.mapValues { (key, value) -> has(before.getValue(key), value) })
        before is JsonArray && after is JsonArray && before.size == after.size -> JsonArray(before.zip(after, ::has))
        else -> after
    }

    private fun json(file: File): JsonObject = Json.parseToJsonElement(file.readText()).jsonObject

    private fun listed(memory: JsonObject, key: String): Map<String, JsonElement> = memory.getValue(key).jsonArray.withIndex().associate { (at, song) -> "$at" to song }
}
