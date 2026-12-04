package app.lyrify.tones

import app.lyrify.ai.ArrayMix
import app.lyrify.ai.MixSource
import app.lyrify.data.PathLocks
import app.lyrify.data.SharedWrites
import app.lyrify.tags.HeldPaths
import app.lyrify.ui.SaveRunner
import app.lyrify.ui.SaveState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.File
import java.io.FileNotFoundException

class ToneFilesTest {
    @get:Rule
    val timeout: Timeout = Timeout.seconds(60)

    // Names: made-up song titles only

    @Test
    fun `the file and its title are named after the song and say KJB, with no em-dash`() {
        val entry = ToneEntry.of("Paper Lanterns", ToneKind.RINGTONE)
        assertEquals("Paper Lanterns (KJB).m4a", entry.displayName)
        assertEquals("Paper Lanterns · KJB", entry.title)
        assertFalse(entry.title.contains('\u2014'))
        assertFalse(entry.displayName.contains('\u2014'))
    }

    @Test
    fun `characters a file name cannot hold become spaces, and a name never starts with a dot`() {
        assertEquals("XQ ZV Live (KJB).m4a", ToneEntry.of("XQ/ZV: Live?", ToneKind.ALARM).displayName)
        assertEquals("Hidden Track (KJB).m4a", ToneEntry.of("..Hidden\tTrack", ToneKind.ALARM).displayName)
        assertEquals("XQ ZV Live · KJB", ToneEntry.of("XQ/ZV: Live?", ToneKind.ALARM).title)
    }

    @Test
    fun `a blank title becomes Tone, a long one is cut`() {
        assertEquals("Tone (KJB).m4a", ToneEntry.of(" / ", ToneKind.NOTIFICATION).displayName)
        assertEquals("Tone · KJB", ToneEntry.of("   ", ToneKind.NOTIFICATION).title)
        val long = ToneEntry.of("x".repeat(500), ToneKind.RINGTONE)
        assertEquals(ToneEntry.MAX_NAME_CHARS + " (KJB).m4a".length, long.displayName.length)
        assertEquals(ToneEntry.MAX_NAME_CHARS + " · KJB".length, long.title.length)
    }

    // The MediaStore values

    @Test
    fun `each kind goes to its folder with its flag, pending until written`() {
        val flags = listOf("is_ringtone", "is_alarm", "is_notification")
        ToneKind.entries.forEachIndexed { i, kind ->
            val values = ToneEntry.of("Paper Lanterns", kind).insertValues()
            assertEquals("${kind.folder}/", values["relative_path"])
            flags.forEachIndexed { j, flag -> assertEquals("$kind $flag", if (i == j) 1 else 0, values[flag]) }
            assertEquals(0, values["is_music"])
            assertEquals(1, values["is_pending"])
            assertEquals("audio/mp4", values["mime_type"])
            assertEquals("Paper Lanterns (KJB).m4a", values["_display_name"])
            assertEquals("Paper Lanterns · KJB", values["title"])
        }
        assertEquals(mapOf<String, Any>("is_pending" to 0), ToneEntry.PUBLISH)
    }

    // Saving

    private val song = "/storage/emulated/0/Music/Paper Lanterns.mp3"
    private val request = ToneRequest(
        songPath = song,
        songTitle = "Paper Lanterns",
        window = ToneWindow(1_000, 1_000),
        fadeInMs = 100,
        fadeOutMs = 100,
        kind = ToneKind.RINGTONE,
    )

    private class Setup(
        val media: FakeMedia = FakeMedia(),
        val encoder: FakeEncoder = FakeEncoder(),
        val list: MemoryToneList = MemoryToneList(),
        val source: ArrayMix = ArrayMix(FloatArray(3 * ToneAudio.RATE) { 0.5f }, piece = 2_000),
        val opened: MutableList<File> = mutableListOf(),
        val logs: MutableList<String> = mutableListOf(),
        openSong: ((File) -> MixSource)? = null,
    ) {
        /** The songs KJB holds open, as the tag writer sees them, and the tag writer's own lock. */
        val held = HeldPaths()
        val locks = PathLocks()
        val files = ToneFiles(
            media = media,
            writes = SharedWrites.ANYWHERE,
            openSong = openSong ?: { file -> opened += file; source },
            newEncoder = { encoder },
            list = list,
            clock = { 5_000 },
            log = { logs += it },
            io = Dispatchers.Unconfined,
            held = held,
            locks = locks,
        )
    }

    @Test
    fun `a tone is opened from the song, written pending, encoded, published, then listed`() = runBlocking {
        val s = Setup()
        val result = s.files.save(request) {}

        assertEquals(listOf(File(song)), s.opened)
        assertEquals(listOf("insert", "row 41", "write 41", "update 41", "row 41"), s.media.calls)
        assertEquals(listOf(41L to ToneEntry.PUBLISH), s.media.updated)
        assertEquals("finish", s.encoder.calls[s.encoder.calls.size - 2])
        assertEquals("close", s.encoder.calls.last())
        assertTrue(s.source.closed)

        val saved = SavedTone(
            id = 41,
            name = "Paper Lanterns (KJB) (1)",
            kind = ToneKind.RINGTONE,
            songPath = song,
            startMs = 1_000,
            lengthMs = 1_000,
            fadeInMs = 100,
            fadeOutMs = 100,
            createdAt = 5_000,
            fileName = "Paper Lanterns (KJB) (1).m4a",
            size = 48_000,
        )
        assertEquals(SaveResult.Saved(saved), result)
        assertEquals(mapOf(41L to saved), s.list.current.tones)
    }

    @Test
    fun `the tone is named as MediaStore lists it, or as saved when it cannot say`() = runBlocking {
        val s = Setup(media = FakeMedia().apply { listed = null })
        val result = s.files.save(request) {} as SaveResult.Saved
        assertEquals("Paper Lanterns · KJB", result.tone.name)
        assertEquals("Paper Lanterns (KJB).m4a", result.tone.fileName)
        // No size known: such a tone is never deleted or renamed by KJB.
        assertEquals(0L, result.tone.size)
        assertFalse(isSavedTone(result.tone, MediaRow("Paper Lanterns · KJB", "Paper Lanterns (KJB).m4a", 0, "Ringtones/")))
    }

    @Test
    fun `the only file written is the new tone, the song path goes only to the decoder and the list`() = runBlocking {
        val s = Setup()
        s.files.save(request) {}
        s.media.inserted.single().values.forEach { assertFalse(it.toString().contains("/storage/")) }
        assertEquals(listOf(File(song)), s.opened)
    }

    @Test
    fun `a song that cannot be opened makes no file`() = runBlocking {
        val s = Setup(openSong = { throw FileNotFoundException("gone") })
        assertEquals(SaveResult.Failed(SaveFailure.SONG_UNREADABLE), s.files.save(request) {})
        assertEquals(emptyList<String>(), s.media.calls)
        assertTrue(s.list.current.tones.isEmpty())
    }

    @Test
    fun `a song that fails while decoding leaves no half-made file`() = runBlocking {
        val short = ArrayMix(FloatArray(ToneAudio.RATE / 2) { 0.5f })
        val s = Setup(source = short)
        assertEquals(SaveResult.Failed(SaveFailure.SONG_UNREADABLE), s.files.save(request) {})
        assertEquals(listOf("insert", "row 41", "write 41", "row 41", "delete 41"), s.media.calls)
        assertTrue(s.list.current.tones.isEmpty())
        assertTrue(short.closed)
    }

    @Test
    fun `a failed write removes the half-made file and lists nothing`() = runBlocking {
        val s = Setup(encoder = FakeEncoder(failAt = 2))
        assertEquals(SaveResult.Failed(SaveFailure.NOT_SAVED), s.files.save(request) {})
        assertEquals(listOf("insert", "row 41", "write 41", "row 41", "delete 41"), s.media.calls)
        assertFalse(s.encoder.calls.contains("finish"))
        assertEquals("close", s.encoder.calls.last())
        assertTrue(s.list.current.tones.isEmpty())
        assertTrue(s.source.closed)
        // The log names the failure, never the song.
        assertTrue(s.logs.isNotEmpty())
        s.logs.forEach { assertFalse(it, it.contains("Paper") || it.contains("/storage/")) }
    }

    @Test
    fun `a row MediaStore would not make leaves nothing to remove`() = runBlocking {
        val s = Setup(media = FakeMedia().apply { failInsert = true })
        assertEquals(SaveResult.Failed(SaveFailure.NOT_SAVED), s.files.save(request) {})
        assertEquals(listOf("insert"), s.media.calls)
        assertTrue(s.source.closed)
    }

    @Test
    fun `cancelling removes the half-made file and lists nothing`() = runBlocking {
        val s = Setup()
        lateinit var job: Job
        s.encoder.onEncode = { if (it == 2) job.cancel() }
        job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) { s.files.save(request) {} }
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(listOf("insert", "row 41", "write 41", "row 41", "delete 41"), s.media.calls)
        assertFalse(s.encoder.calls.contains("finish"))
        assertEquals("close", s.encoder.calls.last())
        assertTrue(s.list.current.tones.isEmpty())
        assertTrue(s.source.closed)
    }

    // Cancel at the last instant: the point of no return

    @Test
    fun `the save asks to keep its tone once, written whole and not yet published`() = runBlocking {
        val s = Setup()
        val seen = mutableListOf<List<String>>()
        val result = s.files.save(request, commit = { seen += s.media.calls.toList(); true }) {}

        assertTrue(result is SaveResult.Saved)
        assertEquals(listOf(listOf("insert", "row 41", "write 41")), seen)
        assertTrue(s.encoder.calls.contains("finish"))
    }

    @Test
    fun `a save told Cancel came first removes its half-made tone and lists nothing`() = runBlocking {
        val s = Setup()
        val job = launch(Dispatchers.Unconfined) { s.files.save(request, commit = { false }) {} }
        job.join()

        assertTrue(job.isCancelled)
        assertEquals(listOf("insert", "row 41", "write 41", "row 41", "delete 41"), s.media.calls)
        assertTrue(s.media.updated.isEmpty())
        assertTrue(s.list.current.tones.isEmpty())
    }

    @Test
    fun `Cancel pressed as the tone is published keeps it listed, and the editor says Saved`() = runBlocking {
        val s = Setup()
        val saver = SaveRunner<SaveResult>(CoroutineScope(Dispatchers.Unconfined))
        val go = CompletableDeferred<Unit>()
        var cancelled: Boolean? = null
        s.media.beforeEdit = { cancelled = saver.cancel() }
        saver.start { progress ->
            go.await()
            s.files.save(request, this::commit, progress)
        }
        go.complete(Unit)

        assertEquals(false, cancelled)
        val saved = (saver.state.value as SaveState.Finished).result as SaveResult.Saved
        assertEquals(listOf(41L), s.list.current.tones.keys.toList())
        assertEquals(41L, saved.tone.id)
        assertFalse(s.media.calls.contains("delete 41"))
    }

    // A song the tag writer may be changing

    @Test
    fun `while a tone is made from its song the tag writer finds the song in use, and it is let go after`() = runBlocking {
        val s = Setup()
        val heldWhileEncoding = mutableListOf<Boolean>()
        s.encoder.onEncode = { heldWhileEncoding += song in s.held }
        assertTrue(s.files.save(request) {} is SaveResult.Saved)

        assertTrue(heldWhileEncoding.isNotEmpty())
        assertTrue(heldWhileEncoding.all { it })
        assertFalse(song in s.held)
    }

    @Test
    fun `a lyrics lookup on the song does not hold a tone save back`() = runBlocking {
        val s = Setup()
        val lookup = CompletableDeferred<Unit>()
        val looking = launch(Dispatchers.Unconfined) { s.locks.exclusive(song) { lookup.await() } }
        val result = withTimeout(10_000) { s.files.save(request) {} }

        assertTrue(result is SaveResult.Saved)
        assertTrue(looking.isActive)
        lookup.complete(Unit)
        looking.join()
    }

    @Test
    fun `a tone save waits for a tag write under way on its song before it reads it`() = runBlocking {
        val s = Setup()
        assertTrue(s.locks.tryHold(song))
        val job = launch(Dispatchers.Unconfined) { s.files.save(request) {} }

        assertEquals(emptyList<File>(), s.opened)
        assertEquals(emptyList<String>(), s.media.calls)
        s.locks.release(song)
        job.join()
        assertEquals(listOf(File(song)), s.opened)
        assertEquals(listOf(41L), s.list.current.tones.keys.toList())
        assertFalse(song in s.held)
    }

    @Test
    fun `a song whose tag write was never settled makes no tone, and is not left held`() = runBlocking {
        val s = Setup()
        s.locks.pin(song)
        assertEquals(SaveResult.Failed(SaveFailure.SONG_UNREADABLE), s.files.save(request) {})
        assertEquals(emptyList<File>(), s.opened)
        assertEquals(emptyList<String>(), s.media.calls)
        assertFalse(song in s.held)
    }

    @Test
    fun `progress reaches 1 for a saved tone`() = runBlocking {
        val seen = mutableListOf<Float>()
        Setup().files.save(request) { seen += it }
        assertEquals(1f, seen.last(), 0f)
    }

    // Renaming

    @Test
    fun `renaming checks the row is still the tone, moves the file and lists its new name`() = runBlocking {
        val s = Setup(list = MemoryToneList(TonesState().put(tone(41))))
        s.media.listed = rowOf(tone(41))
        val renamed = tone(41).copy(name = "Morning Call", fileName = "Morning Call.m4a")
        assertEquals(ToneEdit.Done(renamed), s.files.rename(tone(41), "Morning: Call"))
        assertEquals(listOf("row 41", "update 41", "row 41"), s.media.calls)
        assertEquals(listOf(41L to mapOf<String, Any>("_display_name" to "Morning Call.m4a")), s.media.updated)
        assertEquals(renamed, s.list.current.tones.getValue(41))
        // The renamed tone is still recognised as KJB's for the next change.
        assertTrue(isSavedTone(renamed, s.media.listed))
    }

    @Test
    fun `a rename MediaStore refused changes nothing`() = runBlocking {
        val s = Setup(media = FakeMedia().apply { listed = rowOf(tone(41)) }, list = MemoryToneList(TonesState().put(tone(41))))
        s.media.failUpdate = true
        assertEquals(ToneEdit.Failed, s.files.rename(tone(41), "Morning Call"))
        assertEquals(tone(41), s.list.current.tones.getValue(41))
    }

    // Ownership: an id that no longer points at the tone is never renamed or deleted

    private val notTheTone = mapOf(
        "a similarly named folder" to rowOf(tone(41), relativePath = "RingtonesExtra/"),
        "a song in another folder" to rowOf(tone(41), relativePath = "Music/"),
        "a file of another name" to rowOf(tone(41)).copy(displayName = "Glass Harbor.mp3"),
        "a file of another size" to rowOf(tone(41)).copy(size = 7_340_032),
        "no row" to null,
    )

    @Test
    fun `a row that is no longer the tone is not deleted, and the tone leaves the list`() = runBlocking {
        notTheTone.forEach { (case, row) ->
            val s = Setup(media = FakeMedia().apply { listed = row }, list = MemoryToneList(TonesState().put(tone(41)).put(tone(42))))
            assertEquals(case, ToneEdit.Gone, s.files.delete(tone(41)))
            assertEquals(case, listOf("row 41"), s.media.calls)
            assertEquals(case, setOf(42L), s.list.current.tones.keys)
        }
    }

    @Test
    fun `a row that is no longer the tone is not renamed, and the tone leaves the list`() = runBlocking {
        notTheTone.forEach { (case, row) ->
            val s = Setup(media = FakeMedia().apply { listed = row }, list = MemoryToneList(TonesState().put(tone(41))))
            assertEquals(case, ToneEdit.Gone, s.files.rename(tone(41), "Morning Call"))
            assertEquals(case, listOf("row 41"), s.media.calls)
            assertTrue(case, s.media.updated.isEmpty())
            assertTrue(case, s.list.current.tones.isEmpty())
        }
    }

    @Test
    fun `when MediaStore cannot say, nothing is changed and the tone stays listed`() = runBlocking {
        val s = Setup(media = FakeMedia().apply { failRow = true }, list = MemoryToneList(TonesState().put(tone(41))))
        assertEquals(ToneEdit.Failed, s.files.delete(tone(41)))
        assertEquals(ToneEdit.Failed, s.files.rename(tone(41), "Morning Call"))
        assertEquals(listOf("row 41", "row 41"), s.media.calls)
        assertEquals(setOf(41L), s.list.current.tones.keys)
    }

    @Test
    fun `a tone is recognised by its folder, file name and size`() {
        ToneKind.entries.forEach { kind ->
            val saved = tone(41, kind = kind)
            assertTrue(kind.name, isSavedTone(saved, rowOf(saved)))
        }
        // Another tone folder than the one saved in still counts: only song folders are refused.
        assertTrue(isSavedTone(tone(41), rowOf(tone(41), relativePath = "Alarms/")))
        assertTrue(isSavedTone(tone(41), rowOf(tone(41), relativePath = "Ringtones/Old/")))
        notTheTone.values.forEach { assertFalse(isSavedTone(tone(41), it)) }
    }

    @Test
    fun `old entries without an identity stay listed and refuse both edits`() = runBlocking {
        val old = TonesJson.decode("""{"tones":{"41":{"id":41,"name":"Paper Lanterns","kind":"RINGTONE","songPath":"/Music/Paper Lanterns.mp3","startMs":0,"lengthMs":1000}}}""").tones.getValue(41)
        val s = Setup(list = MemoryToneList(TonesState().put(old)))
        assertEquals(ToneEdit.Gone, s.files.delete(old))
        assertEquals(ToneEdit.Gone, s.files.rename(old, "Morning Call"))
        assertEquals(old, s.list.current.tones[41])
        assertTrue(s.media.calls.isEmpty())
    }

    @Test
    fun `a row replaced after the first check is refused by the media seam`() = runBlocking {
        for (rename in listOf(false, true)) {
            val media = FakeMedia().apply {
                listed = rowOf(tone())
                beforeEdit = { listed = rowOf(tone()).copy(size = 99) }
            }
            val s = Setup(media = media, list = MemoryToneList(TonesState().put(tone())))
            val result = if (rename) s.files.rename(tone(), "Morning Call") else s.files.delete(tone())
            assertEquals(ToneEdit.Gone, result)
            assertEquals(listOf("row 41"), media.calls)
            assertTrue(s.list.current.tones.isEmpty())
        }
    }

    // Tones made under either name

    /** File name bases and titles a tone of the app's may have: 2.x saved "(Lyrify)" ones, 3.0 saves "(KJB)" ones. */
    private val ownNames = listOf(
        "Paper Lanterns (Lyrify)" to "Paper Lanterns (Lyrify)",
        "Paper Lanterns (Lyrify)" to "Paper Lanterns · Lyrify",
        "Paper Lanterns (KJB)" to "Paper Lanterns (KJB)",
        "Paper Lanterns (KJB)" to "Paper Lanterns · KJB",
    )

    @Test
    fun `tones named by 2_x as Lyrify and by 3_0 as KJB are the app's own, kept in Your tones, renamed and deleted`() = runBlocking {
        ownNames.forEach { (base, title) ->
            val tone = tone(41).copy(name = title, fileName = "$base.m4a")
            val row = MediaRow(title, "$base.m4a", tone.size, "Ringtones/")
            assertTrue(title, isSavedTone(tone, row))
            assertEquals(title, TonesState().put(tone), TonesJson.decode(TonesJson.encode(TonesState().put(tone))))

            val kept = Setup(media = FakeMedia().apply { listed = row; present = setOf(41L) }, list = MemoryToneList(TonesState().put(tone)))
            kept.files.prune()
            assertEquals(title, mapOf(41L to tone), kept.list.current.tones)

            val renamed = Setup(media = FakeMedia().apply { listed = row }, list = MemoryToneList(TonesState().put(tone)))
            assertTrue(title, renamed.files.rename(tone, "Morning Call") is ToneEdit.Done)

            val deleted = Setup(media = FakeMedia().apply { listed = row }, list = MemoryToneList(TonesState().put(tone)))
            assertEquals(title, ToneEdit.Done(null), deleted.files.delete(tone))
            assertEquals(title, listOf("row 41", "delete 41"), deleted.media.calls)
        }
    }

    // Deleting and pruning

    @Test
    fun `deleting a tone removes only its own file and its row in the list`() = runBlocking {
        val s = Setup(media = FakeMedia().apply { listed = rowOf(tone(41)) }, list = MemoryToneList(TonesState().put(tone(41)).put(tone(42))))
        assertEquals(ToneEdit.Done(null), s.files.delete(tone(41)))
        assertEquals(listOf("row 41", "delete 41"), s.media.calls)
        assertEquals(setOf(42L), s.list.current.tones.keys)
    }

    @Test
    fun `tones deleted outside KJB leave the list, unless MediaStore cannot say`() = runBlocking {
        val s = Setup(list = MemoryToneList(TonesState().put(tone(41)).put(tone(42))))
        s.media.present = setOf(42L)
        s.files.prune()
        assertEquals(setOf(42L), s.list.current.tones.keys)

        s.media.present = null
        s.files.prune()
        assertEquals(setOf(42L), s.list.current.tones.keys)
    }
}
