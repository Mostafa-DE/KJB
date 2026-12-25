package app.lyrify.huddle

import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.song
import app.lyrify.settings.Settings
import app.lyrify.syncFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Source
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The iPhone's answers to "Is this the song?" ([OkioCardAnswers]), as Android's Downloads keeps them (:app's DownloadsModelTest). */
@OptIn(ExperimentalCoroutinesApi::class)
class OkioCardAnswersTest {
    private val files = FileSystem.SYSTEM
    private val folder = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-answers-${Random.nextLong().toULong()}").also { files.createDirectories(it) }
    private val file = folder / "datastore" / "card-answers.json"
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val log = MutableStateFlow<List<String>>(emptyList())

    private val lantern = CardSong("Paper Lantern", "Kit Calloway", "Harbour Glass", 201_000)

    @AfterTest
    fun close() = runBlocking {
        scope.coroutineContext.job.cancelAndJoin()
        files.deleteRecursively(folder)
    }

    private fun store(at: Path = file, scope: CoroutineScope = this.scope, fileSystem: FileSystem = files, sync: (Path) -> Unit = ::syncFile) =
        OkioCardAnswers(fileSystem, at, folder, scope, clock = { 1_800_000_000_000L }, sync) { line -> log.update { it + line } }

    /** card-answers.json as a phone locked since its restart has it: no read of it works while [locked]. */
    private inner class Locked(var locked: Boolean = true) : ForwardingFileSystem(files) {
        override fun source(file: Path): Source = if (locked) throw IOException("not permitted") else super.source(file)
    }

    /** A disk with no space left while [full]: DataStore writes by [openReadWrite]. */
    private inner class Full(var full: Boolean = true) : ForwardingFileSystem(files) {
        override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle =
            if (full) throw IOException("no space left") else super.openReadWrite(file, mustCreate, mustExist)
    }

    private fun write(path: Path, text: String) {
        files.createDirectories(checkNotNull(path.parent))
        files.write(path) { writeUtf8(text) }
    }

    @Test
    fun `an answer is kept for good the newest first and in place of the one before for that song and copy`() = runBlocking {
        val own = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val store = store(scope = own)
        assertEquals(emptyList(), store.kept.first())
        assertTrue(store.answered(lantern, "Music/a.mp3", yes = false))
        assertTrue(store.answered(lantern, "Music/b.mp3", yes = true))
        assertTrue(store.answered(lantern, "Music/a.mp3", yes = true))
        val kept = listOf(CardAnswer(lantern, "Music/a.mp3", yes = true), CardAnswer(lantern, "Music/b.mp3", yes = true))
        assertEquals(kept, store.kept.first())
        own.coroutineContext.job.cancelAndJoin()

        assertEquals(kept, store().kept.first())
        val song = """{"title":"Paper Lantern","artist":"Kit Calloway","album":"Harbour Glass","durationMs":201000}"""
        assertEquals("""{"version":1,"answers":[{"song":$song,"path":"Music/a.mp3","yes":true},{"song":$song,"path":"Music/b.mp3","yes":true}]}""", files.read(file) { readUtf8() })
        assertEquals(emptyList(), log.value)
    }

    @Test
    fun `the newest answers are kept and the oldest go`() = runBlocking {
        val full = List(CARD_ANSWERS) { CardAnswer(lantern, "Music/$it.mp3", yes = false) }
        write(file, """{"version":1,"answers":${CardAnswersJson.encode(full)}}""")
        val store = store()
        assertTrue(store.answered(lantern, "Music/new.mp3", yes = true))
        assertEquals(listOf(CardAnswer(lantern, "Music/new.mp3", yes = true)) + full.dropLast(1), store.kept.first())
    }

    @Test
    fun `an answer that cannot be read is dropped and the others stay`() = runBlocking {
        val kept = CardAnswer(lantern, "Music/a.mp3", yes = false)
        write(file, """{"version":2,"later":{},"answers":[{"path":"Music/b.mp3"},7,${CardAnswersJson.encode(listOf(kept)).single()}]}""")
        assertEquals(listOf(kept), store().kept.first())
        assertEquals(emptyList(), log.value)
    }

    @Test
    fun `a card-answers_json that is no JSON is copied aside with its note and the answers start over`() = runBlocking {
        write(file, "not answers")
        val store = store()
        assertEquals(emptyList(), store.kept.first())
        assertEquals("not answers", files.read(folder / "card-answers-corrupt-1800000000000.json") { readUtf8() })
        assertEquals(setOf("datastore", "card-answers-started-over", "card-answers-corrupt-1800000000000.json"), files.list(folder).map { it.name }.toSet())
        assertTrue(store.answered(lantern, "Music/a.mp3", yes = true))
        assertEquals(1, store.kept.first().size)
    }

    @Test
    fun `a file broken after answers were given starts over with those`() = runTest {
        val store = store(scope = backgroundScope)
        assertTrue(store.answered(lantern, "Music/a.mp3", yes = true))
        files.write(file) { writeUtf8("not answers") }
        assertTrue(store.answered(lantern, "Music/b.mp3", yes = false))
        val kept = listOf(CardAnswer(lantern, "Music/b.mp3", yes = false), CardAnswer(lantern, "Music/a.mp3", yes = true))
        assertEquals(kept, store.kept.first())
        assertEquals("""{"version":1,"answers":${CardAnswersJson.encode(kept)}}""", files.read(file) { readUtf8() })
        assertEquals("not answers", files.read(folder / "card-answers-corrupt-1800000000000.json") { readUtf8() })
    }

    @Test
    fun `while the answers cannot be read there are none and then the kept ones`() = runTest {
        val kept = CardAnswer(lantern, "Music/a.mp3", yes = true)
        write(file, """{"version":1,"answers":${CardAnswersJson.encode(listOf(kept))}}""")
        val phone = Locked()
        val shown = mutableListOf<List<CardAnswer>>()
        val store = store(scope = backgroundScope, fileSystem = phone)
        backgroundScope.launch { store.kept.toList(shown) }
        advanceTimeBy(8_000)
        assertEquals(listOf(emptyList()), shown)
        assertEquals(listOf("card-answers unreadable: IOException"), log.value)

        phone.locked = false
        // The answer just given shows at once with the ones before it.
        assertTrue(store.answered(lantern, "Music/b.mp3", yes = false))
        runCurrent()
        assertEquals(listOf(CardAnswer(lantern, "Music/b.mp3", yes = false), kept), shown.last())
    }

    @Test
    fun `the answers kept come back once they can be read with no new answer given`() = runTest {
        val kept = CardAnswer(lantern, "Music/a.mp3", yes = true)
        write(file, """{"version":1,"answers":${CardAnswersJson.encode(listOf(kept))}}""")
        val phone = Locked()
        val shown = mutableListOf<List<CardAnswer>>()
        val store = store(scope = backgroundScope, fileSystem = phone)
        backgroundScope.launch { store.kept.toList(shown) }
        advanceTimeBy(8_000)
        assertEquals(listOf(emptyList()), shown)

        phone.locked = false
        // The longest wait between two reads is 30 s.
        advanceTimeBy(31_000)
        assertEquals(listOf(emptyList(), listOf(kept)), shown)
    }

    @Test
    fun `an answer given while the answers cannot be read shows at once and is written with the next one`() = runTest {
        val before = CardAnswer(lantern, "Music/a.mp3", yes = true)
        val given = CardAnswer(lantern, "Music/b.mp3", yes = false)
        val next = CardAnswer(lantern, "Music/c.mp3", yes = true)
        val old = """{"version":1,"answers":${CardAnswersJson.encode(listOf(before))}}"""
        write(file, old)
        val phone = Locked()
        val shown = mutableListOf<List<CardAnswer>>()
        val store = store(scope = backgroundScope, fileSystem = phone)
        backgroundScope.launch { store.kept.toList(shown) }
        assertFalse(store.answered(given.song, given.path, given.yes))
        runCurrent()
        assertEquals(listOf(given), shown.last())
        assertEquals(old, files.read(file) { readUtf8() })

        phone.locked = false
        assertTrue(store.answered(next.song, next.path, next.yes))
        runCurrent()
        assertEquals(listOf(next, given, before), shown.last())
        assertEquals("""{"version":1,"answers":${CardAnswersJson.encode(listOf(next, given, before))}}""", files.read(file) { readUtf8() })
    }

    @Test
    fun `an answer that cannot be written is tried 4 times in all and then gives false`() = runTest {
        write(folder / "taken", "a file where the folder should be")
        assertFalse(store(folder / "taken" / "card-answers.json", scope = backgroundScope).answered(lantern, "Music/a.mp3", yes = true))
        assertEquals(4, log.value.count { it.startsWith("card-answers not written: ") })
    }

    @Test
    fun `an answer that cannot be written shows all the same and is written with the next one`() = runTest {
        val phone = Full()
        val store = store(scope = backgroundScope, fileSystem = phone)
        assertFalse(store.answered(lantern, "Music/a.mp3", yes = false))
        assertFalse(store.answered(lantern, "Music/a.mp3", yes = true))
        assertEquals(listOf(CardAnswer(lantern, "Music/a.mp3", yes = true)), store.kept.first())

        phone.full = false
        assertTrue(store.answered(lantern, "Music/b.mp3", yes = true))
        val kept = listOf(CardAnswer(lantern, "Music/b.mp3", yes = true), CardAnswer(lantern, "Music/a.mp3", yes = true))
        assertEquals(kept, store.kept.first())
        assertEquals("""{"version":1,"answers":${CardAnswersJson.encode(kept)}}""", files.read(file) { readUtf8() })
    }

    @Test
    fun `an older answer still trying never goes over a newer one`() = runTest {
        val phone = Full()
        val store = store(scope = backgroundScope, fileSystem = phone)
        val no = async { store.answered(lantern, "Music/a.mp3", yes = false) }
        runCurrent()
        assertEquals(listOf("card-answers not written: IOException"), log.value)

        phone.full = false
        assertTrue(store.answered(lantern, "Music/a.mp3", yes = true))
        assertFalse(no.isCompleted)
        assertTrue(no.await())
        assertEquals("""{"version":1,"answers":${CardAnswersJson.encode(listOf(CardAnswer(lantern, "Music/a.mp3", yes = true)))}}""", files.read(file) { readUtf8() })
    }

    @Test
    fun `an answer is on storage before it takes the old file's place`() = runBlocking {
        val synced = MutableStateFlow<List<String>>(emptyList())
        assertTrue(store(sync = { path -> synced.update { it + path.name } }).answered(lantern, "Music/a.mp3", yes = true))
        assertEquals(listOf("card-answers.json.tmp"), synced.value)
    }

    @Test
    fun `a kept Yes plays that copy from the friend's card and a No never offers it again`() = runBlocking {
        val single = song("Music/Singles/Paper Lantern.mp3", title = "Paper Lantern", album = "Singles", durationMs = 200_500)
        val libraries = flowOf(LibraryState.Ready(Library.of(listOf(single), Settings())))
        val store = store()
        val matchers = cardMatchers(libraries, store.kept.map { emptyList<Pair<CardSong, String>>() to it }, flowOf(emptyList()))
        assertEquals(Match.Maybe(single), matchers.first().match(lantern))
        store.answered(lantern, single.path, yes = false)
        assertEquals(Match.Missing, matchers.first().match(lantern))
        store.answered(lantern, single.path, yes = true)
        assertEquals(Match.Found(single), matchers.first().match(lantern))
    }
}
