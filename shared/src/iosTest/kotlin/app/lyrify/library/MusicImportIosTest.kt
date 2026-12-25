@file:OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)

package app.lyrify.library

import app.lyrify.player.BackgroundTasks
import app.lyrify.player.fixture
import app.lyrify.player.wav
import app.lyrify.settings.Settings
import app.lyrify.tags.PayloadHash
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileSystem
import okio.IOException
import okio.Path
import platform.AVFoundation.AVAssetExportPresetAppleM4A
import platform.AVFoundation.AVAssetExportPresetPassthrough
import platform.AVFoundation.AVAssetExportSession
import platform.AVFoundation.AVAssetExportSessionStatusCancelled
import platform.AVFoundation.AVAssetExportSessionStatusExporting
import platform.AVFoundation.AVErrorDiskFull
import platform.AVFoundation.AVErrorOperationInterrupted
import platform.AVFoundation.AVErrorOperationNotSupportedForAsset
import platform.AVFoundation.AVErrorUnknown
import platform.AVFoundation.AVFoundationErrorDomain
import platform.AVFoundation.AVAssetExportSessionStatusCompleted
import platform.AVFoundation.AVMetadataIdentifieriTunesMetadataAlbum
import platform.AVFoundation.AVMetadataIdentifieriTunesMetadataAlbumArtist
import platform.AVFoundation.AVMetadataIdentifieriTunesMetadataArtist
import platform.AVFoundation.AVMetadataIdentifieriTunesMetadataReleaseDate
import platform.AVFoundation.AVMetadataIdentifieriTunesMetadataSongName
import platform.AVFoundation.AVMutableMetadataItem
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.commonMetadata
import platform.AVFoundation.metadata
import platform.Foundation.NSCocoaErrorDomain
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSFileCoordinator
import platform.Foundation.NSFileCreationDate
import platform.Foundation.NSFileImmutable
import platform.Foundation.NSFileManager
import platform.Foundation.NSFilePosixPermissions
import platform.Foundation.NSFilePresenterProtocol
import platform.Foundation.NSFileWriteOutOfSpaceError
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSPOSIXErrorDomain
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUnderlyingErrorKey
import platform.Foundation.URLByResolvingSymlinksInPath
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.darwin.NSObject
import platform.posix.ENOENT
import platform.posix.ENOSPC
import kotlin.coroutines.resume
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Imports into a library folder of its own. On CI only, on the simulator, which has no Music library: its list is for a real iPhone (I6). */
class MusicImportIosTest {
    private val temporary = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-import-${Random.nextLong().toULong()}").also { FileSystem.SYSTEM.createDirectories(it / "library") }
    /** Made after the files a test starts with, as it looks at the folder at once. */
    private val graph by lazy { IosLibraryGraph(temporary / "library", { _, song, _ -> TagsRead.Read(song) }, flowOf(Settings())) }
    private val import by lazy { MusicImport(graph) }
    private val tagged = fixture("first-44-mono.mp3").parent!! / "../../../../../app/src/androidTest/assets/tags"

    @AfterTest
    fun close() = runBlocking {
        graph.close()
        assertTrue(NSFileManager.defaultManager.removeItemAtPath(temporary.toString(), null))
    }

    /** By NSFileManager, as Okio can't name a file with a backslash. */
    private fun write(relative: String): NSURL {
        val path = "$temporary/$relative"
        NSFileManager.defaultManager.createDirectoryAtPath(path.substringBeforeLast('/'), true, null, null)
        assertTrue(NSFileManager.defaultManager.createFileAtPath(path, NSString.create(string = relative).dataUsingEncoding(NSUTF8StringEncoding), null), relative)
        return NSURL.fileURLWithPath(path)
    }

    private suspend fun listed(count: Int): List<Song> = withTimeout(10.seconds) {
        (graph.repository.state.first { it is LibraryState.Ready && it.library.all.size == count } as LibraryState.Ready).library.all.sortedBy { it.path }
    }

    @Test
    fun `a Files import copies into Documents and the next scan lists it`() = runBlocking {
        val own = write("library/Tide Bell.mp3")
        val before = Clock.System.now().toEpochMilliseconds() - 2_000
        val song = write("files/AC\\DC.mp3")
        val words = write("files/AC\\DC.lrc")
        write("files/Wren/Glass Harbour/01.flac")
        write("files/Wren/.hidden.mp3")
        FileSystem.SYSTEM.createSymlink(temporary / "files/Wren/Linked.mp3", temporary / "library/Tide Bell.mp3")
        assertTrue(NSFileManager.defaultManager.setAttributes(mapOf<Any?, Any?>(NSFileCreationDate to NSDate(0.0)), checkNotNull(song.path), null))

        val imported = import.files(listOf(song, words, NSURL.fileURLWithPath("$temporary/files/Wren"), own, NSURL.fileURLWithPath("$temporary/files/gone.mp3")))

        assertEquals(Imported(listOf(SongRef("kjb-docs:/AC_DC.mp3"), SongRef("kjb-docs:/Wren/Glass Harbour/01.flac")), emptyList(), emptyList(), listOf("gone.mp3")), imported)
        val songs = listed(3)
        assertEquals(listOf("kjb-docs:/AC_DC.mp3", "kjb-docs:/Tide Bell.mp3", "kjb-docs:/Wren/Glass Harbour/01.flac"), songs.map { it.path })
        assertTrue(songs.first().addedAt!! >= before, "${songs.first().addedAt} before $before")
        assertEquals("files/AC\\DC.lrc", FileSystem.SYSTEM.read(temporary / "library/AC_DC.lrc") { readUtf8() })
        assertTrue(NSFileManager.defaultManager.fileExistsAtPath(checkNotNull(song.path)))
    }

    @Test
    fun `a name with a backslash that Finder put in is made safe before the scan and nothing is replaced`() = runBlocking {
        listOf("AC\\DC.mp3", "AC\\DC.lrc", "AC_DC.mp3", "Wren\\Auk/Tide\\Bell.flac", ".hid\\den.mp3").forEach { write("library/$it") }
        write("library/notes\\1.pdf")

        assertEquals(listOf("kjb-docs:/AC_DC (2).mp3", "kjb-docs:/AC_DC.mp3", "kjb-docs:/Wren_Auk/Tide_Bell.flac"), listed(3).map { it.path })
        fun text(name: String): String = FileSystem.SYSTEM.read(temporary / "library" / name) { readUtf8() }
        assertEquals(listOf("library/AC\\DC.mp3", "library/AC\\DC.lrc", "library/AC_DC.mp3"), listOf("AC_DC (2).mp3", "AC_DC (2).lrc", "AC_DC.mp3").map(::text))
        for (name in listOf(".hid\\den.mp3", "notes\\1.pdf")) assertTrue(NSFileManager.defaultManager.fileExistsAtPath("$temporary/library/$name"), name)
    }

    /** Sets one of the file's attributes that keep others out, then back so it can be cleared away. */
    private suspend fun withAttribute(path: String, key: String?, value: Any, back: Any, run: suspend () -> Unit) {
        fun set(to: Any) = assertTrue(NSFileManager.defaultManager.setAttributes(mapOf<Any?, Any?>(key to to), path, null))
        set(value)
        try {
            run()
        } finally {
            set(back)
        }
    }

    @Test
    fun `a song with a backslash waits for its lyrics file`() = runBlocking {
        listOf("AC\\DC.mp3", "AC\\DC.lrc", "Tide Bell.mp3").forEach { write("library/$it") }

        withAttribute("$temporary/library/AC\\DC.lrc", NSFileImmutable, value = true, back = false) {
            assertEquals(listOf("kjb-docs:/Tide Bell.mp3"), listed(1).map { it.path })
        }
        graph.repository.refresh()

        assertEquals(listOf("kjb-docs:/AC_DC.mp3", "kjb-docs:/Tide Bell.mp3"), listed(2).map { it.path })
        assertTrue(FileSystem.SYSTEM.exists(temporary / "library/AC_DC.lrc"))
    }

    @Test
    fun `a folder with one part that cannot be read is imported without it and names what is missing`() = runBlocking {
        write("files/Wren/Tide Bell.mp3")
        write("files/Wren/Locked/01.mp3")
        // A song still in iCloud, as iOS may list it.
        write("files/Wren/.Paper Lantern.mp3.icloud")
        // Folders still in iCloud, S.O.S named as source code is, and a cover, notes and a hidden file, which nobody asked for.
        listOf("Glass Harbour", "Night Ferry Vol. 2", "S.O.S", "cover.jpg", "notes.txt", "._Kite.mp3").forEach { write("files/Wren/.$it.icloud") }
        // Folders named as a song and as a text are, which iOS says are folders.
        listOf("Tin Roof.mp3", "Live.txt").forEach { write("files/Wren/.$it.icloud"); write("files/Wren/$it/cover.jpg") }

        withAttribute("$temporary/files/Wren/Locked", NSFilePosixPermissions, value = 0, back = 448) {
            val imported = import.files(listOf(NSURL.fileURLWithPath("$temporary/files/Wren")))
            assertEquals(Imported(listOf(SongRef("kjb-docs:/Wren/Tide Bell.mp3")), emptyList(), emptyList(), listOf("Glass Harbour", "Live.txt", "Night Ferry Vol. 2", "S.O.S", "Tin Roof.mp3", "Locked", "Paper Lantern.mp3")), imported)
        }
    }

    @Test
    fun `a folder still in iCloud whose name ends as source code's does is told of`() = runBlocking {
        listOf("R.E.M", "S.O.S", "cover.jpg").forEach { write("files/Wren/.$it.icloud") }

        assertEquals(Imported(emptyList(), emptyList(), emptyList(), listOf("R.E.M", "S.O.S")), import.files(listOf(NSURL.fileURLWithPath("$temporary/files/Wren"))))
    }

    /** Keeps who asks iOS for [url] waiting while it [holds], as a file still on its way from iCloud does. */
    private class Holding(private val url: NSURL, private val holds: () -> Boolean = { true }) : NSObject(), NSFilePresenterProtocol {
        val asked = CompletableDeferred<((() -> Unit)?) -> Unit>()
        private val queue = NSOperationQueue().apply { maxConcurrentOperationCount = 1 }
        override fun presentedItemURL(): NSURL? = url
        override fun presentedItemOperationQueue(): NSOperationQueue = queue
        override fun relinquishPresentedItemToReader(reader: ((() -> Unit)?) -> Unit) {
            if (holds()) asked.complete(reader) else reader(null)
        }
    }

    @Test
    fun `a file picked by itself is asked of iOS again before it is copied and that wait can be stopped`() = runBlocking {
        val kite = write("files/Kite.mp3")
        // Here however often it is asked for while the import lists what was picked, gone again by its copy.
        val copying = MutableStateFlow(false)
        val holding = Holding(kite) { copying.value }
        NSFileCoordinator.addFilePresenter(holding)
        try {
            val running = launch { import.files(listOf(kite)) { _, _, _ -> copying.value = true } }
            val go = assertNotNull(withTimeoutOrNull(10.seconds) { holding.asked.await() }, "copied without asking again")
            withTimeout(10.seconds) { running.cancelAndJoin() }
            go(null)

            assertEquals(emptyList(), FileSystem.SYSTEM.list(temporary / "library"))

            copying.value = false
            withTimeout(10.seconds) { import.files(listOf(kite)) }
            assertEquals("files/Kite.mp3", FileSystem.SYSTEM.read(temporary / "library/Kite.mp3") { readUtf8() })
        } finally {
            NSFileCoordinator.removeFilePresenter(holding)
        }
    }

    @Test
    fun `iOS is asked for a file picked by itself when it is listed and once more for its copy`() = runBlocking {
        val kite = write("files/Kite.mp3")
        var copying = false
        val asks = mutableListOf<Pair<Boolean, String?>>()
        val import = MusicImport(graph, fetch = { asks += copying to it.URLByResolvingSymlinksInPath?.path }) { {} }

        import.files(listOf(kite)) { _, _, _ -> copying = true }

        assertEquals(listOf(false, true).map { it to kite.URLByResolvingSymlinksInPath?.path }, asks)
        assertEquals("files/Kite.mp3", FileSystem.SYSTEM.read(temporary / "library/Kite.mp3") { readUtf8() })
    }

    @Test
    fun `a song listed by its own name is asked of iOS before it is copied and the wait can be stopped`() = runBlocking {
        write("files/Rips/Kite.mp3")
        val holding = Holding(write("files/Rips/Tide Bell.mp3"))
        NSFileCoordinator.addFilePresenter(holding)
        try {
            val running = launch { import.files(listOf(NSURL.fileURLWithPath("$temporary/files/Rips"))) }
            val go = assertNotNull(withTimeoutOrNull(10.seconds) { holding.asked.await() }, "copied without asking")
            withTimeout(10.seconds) { running.cancelAndJoin() }
            go(null)

            assertEquals(listOf("Kite.mp3"), FileSystem.SYSTEM.list(temporary / "library/Rips").map { it.name })
        } finally {
            NSFileCoordinator.removeFilePresenter(holding)
        }
    }

    /** The tags and length of what [MusicImport.export] makes of [name], and the file. */
    private suspend fun exported(name: String): Pair<Song, Path> {
        val to = temporary / "library/$name.m4a"
        MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath((tagged / name).toString()), options = null), to)
        graph.repository.refresh()
        val song = listed(1).single()
        return (AvTagReader().read(to, song, 10_000) as TagsRead.Read).song to to
    }

    @Test
    fun `an M4A song is exported with its own audio and tags and picture`() = runBlocking {
        val (song, file) = exported("northbound-tide.m4a")

        assertEquals("Northbound Tide, Mira Solen, Glass Harbour Sessions, Mira Solen, 5, 2021", song.run { "$title, $artist, $album, $albumArtist, $track, $year" })
        assertEquals(assertNotNull(PayloadHash.of(tagged / "northbound-tide.m4a")).sha256, PayloadHash.of(file)?.sha256)
        assertContentEquals(assertNotNull(AvTagReader().artwork(tagged / "northbound-tide.m4a")), AvTagReader().artwork(file))
    }

    @Test
    fun `an MP3 song is exported as an M4A with its tags`() = runBlocking<Unit> {
        val (song, file) = exported("paper-comet-v23.mp3")

        assertEquals("Paper Comet, Mira Solen, Glass Harbour Sessions, Mira Solen, 1, 2021", song.run { "$title, $artist, $album, $albumArtist, $track, $year" })
        assertTrue(song.durationMs in 1_900..2_200, "${song.durationMs}")
        assertNotNull(PayloadHash.of(file))
    }

    @Test
    fun `an export that iOS says it can pass through and then fails is encoded instead`() = runBlocking {
        val to = temporary / "Tide Bell.m4a"
        val tried = mutableListOf<String>()
        suspend fun export(works: String?, half: Boolean = true) = MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath((tagged / "northbound-tide.m4a").toString()), options = null), to) { session ->
            assertFalse(FileSystem.SYSTEM.exists(to), "iOS writes over no file")
            if (half || session.presetName == works) FileSystem.SYSTEM.write(to) { writeUtf8(session.presetName) }
            tried += session.presetName
            if (session.presetName == works) null else NSError.errorWithDomain(AVFoundationErrorDomain, AVErrorOperationNotSupportedForAsset, mapOf<Any?, Any?>(NSUnderlyingErrorKey to NSError.errorWithDomain(NSPOSIXErrorDomain, ENOENT.toLong(), null)))
        }

        export(works = AVAssetExportPresetPassthrough)
        assertEquals(listOf(AVAssetExportPresetPassthrough), tried)
        FileSystem.SYSTEM.delete(to)

        tried.clear()
        // The way that fails may leave half a file, or none.
        for (half in listOf(true, false)) {
            export(works = AVAssetExportPresetAppleM4A, half)
            assertEquals(listOf(AVAssetExportPresetPassthrough, AVAssetExportPresetAppleM4A), tried, "half $half")
            assertEquals(AVAssetExportPresetAppleM4A, FileSystem.SYSTEM.read(to) { readUtf8() })
            FileSystem.SYSTEM.delete(to)
            tried.clear()
        }

        tried.clear()
        val said = assertFailsWith<IOException> { export(works = null) }.message.orEmpty()
        assertTrue("$AVFoundationErrorDomain $AVErrorOperationNotSupportedForAsset " in said && "under $NSPOSIXErrorDomain $ENOENT " in said, said)
        assertEquals(listOf(AVAssetExportPresetPassthrough, AVAssetExportPresetAppleM4A), tried)
        assertFalse(FileSystem.SYSTEM.exists(to))
    }

    @Test
    fun `an export that is stopped is not tried another way`() = runBlocking {
        var runs = 0
        val waiting = CompletableDeferred<Unit>()
        val running = launch {
            MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath((tagged / "northbound-tide.m4a").toString()), options = null), temporary / "Tide Bell.m4a") {
                runs++
                waiting.complete(Unit)
                awaitCancellation()
            }
        }
        withTimeout(10.seconds) { waiting.await() }
        withTimeout(10.seconds) { running.cancelAndJoin() }

        assertEquals(1, runs)
    }

    @Test
    fun `iOS ends its export when that is stopped`() = runBlocking {
        val tone = object : AbstractList<Double>() {
            override val size = 5 * 60 * 44_100
            override fun get(index: Int): Double = index % 100 / 200.0
        }
        wav(temporary / "tone.wav", 44_100, tone)
        val sessions = mutableListOf<AVAssetExportSession>()
        suspend fun waitFor(what: String, done: () -> Boolean) = assertNotNull(
            withTimeoutOrNull(10.seconds) { while (!done()) delay(5.milliseconds) },
            "not $what: ${sessions.map { "${it.presetName}, status ${it.status}, ${it.progress} done" }}",
        )
        val running = launch {
            MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath("$temporary/tone.wav"), options = null), temporary / "tone.m4a") { session ->
                sessions += session
                MusicImport.exported(session)
            }
        }
        // A WAV can't be passed on, so iOS encodes it.
        waitFor("encoding") { sessions.any { it.presetName == AVAssetExportPresetAppleM4A && it.status == AVAssetExportSessionStatusExporting && it.progress > 0f } }
        running.cancel()
        waitFor("stopped") { running.isCompleted }
        waitFor("ended by iOS") { sessions.last().status != AVAssetExportSessionStatusExporting }

        assertEquals(AVAssetExportSessionStatusCancelled, sessions.last().status)
    }

    @Test
    fun `an export that fails just as it is stopped is not tried another way`() = runBlocking {
        // One that iOS cut off would run once more the same way.
        for (code in listOf(AVErrorUnknown, AVErrorOperationInterrupted)) {
            val tried = mutableListOf<String>()
            val running = launch {
                MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath((tagged / "northbound-tide.m4a").toString()), options = null), temporary / "Tide Bell.m4a") { session ->
                    tried += session.presetName
                    currentCoroutineContext().cancel()
                    NSError.errorWithDomain(AVFoundationErrorDomain, code, null)
                }
            }
            withTimeout(10.seconds) { running.join() }

            assertEquals(listOf(AVAssetExportPresetPassthrough), tried, "$code")
        }
    }

    @Test
    fun `a song exported again is already there`() = runBlocking {
        for (name in listOf("northbound-tide.m4a", "paper-comet-v23.mp3")) {
            val picked = listOf(Picked("1", "$name.m4a") { path -> MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath((tagged / name).toString()), options = null), path) })
            assertEquals(1, graph.source.importFiles(picked).songs.size, name)
            // The second an M4A's dates are written in passes.
            delay(1_100.milliseconds)
            assertEquals(listOf(SongRef("kjb-docs:/$name.m4a")), graph.source.importFiles(picked).alreadyThere, name)
        }
    }

    private suspend fun probe(name: String, to: Path, given: List<*>?): String = try {
        val presets = mutableListOf<String>()
        MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath((tagged / name).toString()), options = null), to) { session ->
            presets += session.presetName
            given?.let { session.metadata = it }
            suspendCancellableCoroutine { done -> session.exportAsynchronouslyWithCompletionHandler { done.resume(Unit) } }
            if (session.status == AVAssetExportSessionStatusCompleted) null else session.error ?: NSError.errorWithDomain(AVFoundationErrorDomain, AVErrorUnknown, null)
        }
        presets.toString()
    } catch (e: IOException) {
        "failed: ${e.message}"
    }

    private fun item(identifier: String?, value: NSObject) = AVMutableMetadataItem().apply {
        setIdentifier(identifier)
        setValue(value)
    }

    @Test
    fun `PROBE which tags an export keeps by the metadata it is given`() = runBlocking {
        write("library/any.mp3")
        val any = listed(1).single()
        for (name in listOf("paper-comet-v23.mp3", "lanterns-over-kelp-v24.mp3", "northbound-tide.m4a")) {
            val asset = AVURLAsset(uRL = NSURL.fileURLWithPath((tagged / name).toString()), options = null)
            val own = listOf(
                item(AVMetadataIdentifieriTunesMetadataSongName, NSString.create(string = "Own Title")),
                item(AVMetadataIdentifieriTunesMetadataArtist, NSString.create(string = "Own Artist")),
                item(AVMetadataIdentifieriTunesMetadataAlbum, NSString.create(string = "Own Album")),
                item(AVMetadataIdentifieriTunesMetadataAlbumArtist, NSString.create(string = "Own Band")),
                item(AVMetadataIdentifieriTunesMetadataReleaseDate, NSString.create(string = "2021")),
            )
            for ((kind, given) in listOf("none" to null, "asset" to asset.metadata, "common" to asset.commonMetadata, "own" to own)) {
                val to = temporary / "$kind-$name.m4a"
                val how = probe(name, to, given)
                val song = if (FileSystem.SYSTEM.exists(to)) (AvTagReader().read(to, any, 10_000) as? TagsRead.Read)?.song else null
                println("PROBE tags $name $kind $how ${song?.run { "$title, $artist, $album, $albumArtist, $track, $year" }}")
            }
        }
    }

    @Test
    fun `PROBE whether an encoder says the same twice`() = runBlocking {
        for (name in listOf("paper-comet-v23.mp3", "northbound-tide.m4a")) repeat(6) { turn ->
            val to = temporary / "$turn-$name.m4a"
            val how = probe(name, to, null)
            println("PROBE twice $name $turn $how ${FileSystem.SYSTEM.metadataOrNull(to)?.size} ${if (FileSystem.SYSTEM.exists(to)) PayloadHash.of(to)?.sha256?.take(16) else null}")
            delay(400.milliseconds)
        }
    }

    @Test
    fun `PROBE the stop test is red without cancelExport`() = runBlocking {
        val red = assertFailsWith<AssertionError> {
            val tone = object : AbstractList<Double>() {
                override val size = 5 * 60 * 44_100
                override fun get(index: Int): Double = index % 100 / 200.0
            }
            wav(temporary / "tone.wav", 44_100, tone)
            val sessions = mutableListOf<AVAssetExportSession>()
            suspend fun waitFor(what: String, done: () -> Boolean) = assertNotNull(
                withTimeoutOrNull(10.seconds) { while (!done()) delay(5.milliseconds) },
                "not $what: ${sessions.map { "${it.presetName}, status ${it.status}, ${it.progress} done" }}",
            )
            val running = launch {
                MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath("$temporary/tone.wav"), options = null), temporary / "tone.m4a") { session ->
                    sessions += session
                    suspendCancellableCoroutine { done -> session.exportAsynchronouslyWithCompletionHandler { done.resume(Unit) } }
                    if (session.status == AVAssetExportSessionStatusCompleted) null else session.error ?: NSError.errorWithDomain(AVFoundationErrorDomain, AVErrorUnknown, null)
                }
            }
            // A WAV can't be passed on, so iOS encodes it.
            waitFor("encoding") { sessions.any { it.presetName == AVAssetExportPresetAppleM4A && it.status == AVAssetExportSessionStatusExporting && it.progress > 0f } }
            running.cancel()
            waitFor("stopped") { running.isCompleted }
            waitFor("ended by iOS") { sessions.last().status != AVAssetExportSessionStatusExporting }

            assertEquals(AVAssetExportSessionStatusCancelled, sessions.last().status)
        }
        println("PROBE planned red: ${red.message}")
    }

    @Test
    fun `an import tells how it ended until that is seen`() = runBlocking<Unit> {
        import().apply {
            addFiles(listOf(write("files/Tide Bell.mp3"), write("files/Kite.ogg")))

            assertEquals(Adding.Ended(Imported(listOf(SongRef("kjb-docs:/Tide Bell.mp3")), emptyList(), listOf("Kite.ogg"), emptyList()), stopped = false), ended())
            listed(1)
            seen()
            assertNull(adding.value)
        }
    }

    @Test
    fun `a stopped import keeps the songs already in and a second one is not taken`() = runBlocking {
        val import = import()
        import.start { onSong ->
            val kite = Picked("Rips", "Kite.mp3") { path -> FileSystem.SYSTEM.write(path) { writeUtf8("kite") } }
            graph.source.importFiles(listOf(kite, Picked("Rips", "Tide Bell.mp3") { awaitCancellation() }), onSong)
        }
        withTimeout(10.seconds) { import.adding.first { it == Adding.Running(1, 2) } }
        // Nothing was seen of an end yet.
        import.seen()
        import.addFiles(listOf(write("files/Late.mp3")))
        assertEquals(Adding.Running(1, 2), import.adding.value)
        import.stop()

        assertEquals(Adding.Ended(Imported(listOf(SongRef("kjb-docs:/Kite.mp3")), emptyList(), emptyList(), emptyList()), stopped = true), import.ended())
        assertEquals(listOf("Kite.mp3"), FileSystem.SYSTEM.list(graph.folder).map { it.name })
        // iOS's extra time: asked for at the start and with each song, and all of it given back.
        assertEquals(3 to 0, asked to held)
    }

    @Test
    fun `an import that breaks is not told of as stopped and the next one is taken`() = runBlocking {
        val import = import()
        import.start { throw IllegalStateException("made-up") }
        assertEquals(Adding.Ended(Imported(emptyList(), emptyList(), emptyList(), emptyList()), stopped = false), import.ended())

        import.addFiles(listOf(write("files/Tide Bell.mp3")))
        assertEquals(Adding.Ended(Imported(listOf(SongRef("kjb-docs:/Tide Bell.mp3")), emptyList(), emptyList(), emptyList()), stopped = false), import.ended())
    }

    @Test
    fun `songs of the Music app are named by artist and title and one it keeps is told of`() = runBlocking<Unit> {
        val tide = NSURL.fileURLWithPath((tagged / "northbound-tide.m4a").toString())
        val import = import()
        import.addSongs(listOf(MusicAppSong(1u, "Northbound Tide", "Wren", tide), MusicAppSong(2u, null, "Kit", tide), MusicAppSong(3u, "Paper Lantern", "Auk", null)))

        val songs = listOf(SongRef("kjb-docs:/Wren - Northbound Tide.m4a"), SongRef("kjb-docs:/Kit.m4a"))
        assertEquals(Adding.Ended(Imported(songs, emptyList(), emptyList(), listOf("Auk - Paper Lantern.m4a")), stopped = false), import.ended())
        listed(2)
    }

    @Test
    fun `a song iOS cannot bring from iCloud is told of by name and one it is still bringing can be stopped`() = runBlocking {
        listOf("Kite.mp3", "Paper Lantern.mp3", "Tide Bell.mp3").forEach { write("files/Rips/$it") }
        val kite = SongRef("kjb-docs:/Rips/Kite.mp3")
        val waiting = CompletableDeferred<Unit>()
        val import = MusicImport(graph, fetch = { url ->
            if (url.lastPathComponent == "Paper Lantern.mp3") throw IOException("no network")
            if (url.lastPathComponent == "Tide Bell.mp3") {
                waiting.complete(Unit)
                awaitCancellation()
            }
        }) { {} }

        import.addFiles(listOf(NSURL.fileURLWithPath((temporary / "files/Rips").toString())))
        withTimeout(10.seconds) { waiting.await() }
        import.stop()

        assertEquals(Adding.Ended(Imported(listOf(kite), emptyList(), emptyList(), listOf("Paper Lantern.mp3")), stopped = true), import.ended())
        assertEquals(listOf("Kite.mp3"), FileSystem.SYSTEM.list(graph.folder / "Rips").map { it.name })
    }

    @Test
    fun `the first picked song with no room to bring it here ends the import`() = runBlocking<Unit> {
        val wanted = mutableListOf<String?>()
        val import = MusicImport(graph, fetch = { url ->
            wanted += url.lastPathComponent
            if (url.lastPathComponent == "Paper Lantern.mp3") throw NoRoomException()
        }) { {} }

        val imported = import.files(listOf("Kite.mp3", "Paper Lantern.mp3", "Tide Bell.mp3").map { write("files/$it") })

        assertEquals(Imported(listOf(SongRef("kjb-docs:/Kite.mp3")), emptyList(), emptyList(), emptyList(), noRoom = 2), imported)
        assertFalse("Tide Bell.mp3" in wanted)
        listed(1)
    }

    @Test
    fun `no room for a folder that was picked is told without a number`() = runBlocking<Unit> {
        listOf("Wren/01.mp3", "Wren/02.mp3").forEach { write("files/$it") }
        val (kite, lantern) = listOf("Kite.mp3", "Paper Lantern.mp3").map { write("files/$it") }
        val wren = NSURL.fileURLWithPath("$temporary/files/Wren")
        // The folder has no room itself, or comes after a song that had none.
        for ((full, urls) in listOf("Wren" to listOf(kite, wren, lantern), "Paper Lantern.mp3" to listOf(kite, lantern, wren))) {
            val import = MusicImport(graph, fetch = { if (it.lastPathComponent == full) throw NoRoomException() }) { {} }
            val imported = import.files(urls)

            assertNull(imported.noRoom, full)
            assertEquals(listOf(SongRef("kjb-docs:/Kite.mp3")), imported.songs + imported.alreadyThere, full)
            assertEquals(emptyList(), imported.failed + imported.notPlayable, full)
        }
    }

    @Test
    fun `time that iOS ends before it is kept is given back too and only once`() {
        for (early in listOf(true, false)) {
            val ended = mutableListOf<ULong>()
            val giveBack = backgroundTime(object : BackgroundTasks {
                override fun begin(expired: () -> Unit): ULong {
                    if (early) expired()
                    return 7uL
                }

                override fun end(task: ULong) {
                    ended += task
                }

                override val leftSeconds = 0.0
            })
            assertEquals(if (early) listOf(7uL) else emptyList(), ended)
            giveBack()
            assertEquals(listOf(7uL), ended)
        }
    }

    /** What a picker gives: it can be read only while [opens] is over 0. */
    private class Pick(path: String) : NSURL(fileURLWithPath = path) {
        var opens = 0
        var opened = 0

        override fun startAccessingSecurityScopedResource(): Boolean {
            opened++
            opens++
            return true
        }

        override fun stopAccessingSecurityScopedResource() {
            opens--
        }
    }

    @Test
    fun `picked files are opened before the picker is let go and closed when their import ends or is not taken`() = runBlocking {
        val first = Pick(checkNotNull(write("files/Tide Bell.mp3").path))
        val second = Pick(checkNotNull(write("files/Late.mp3").path))
        val openAtStart = mutableListOf<Int>()
        val go = CompletableDeferred<Unit>()
        val import = MusicImport(graph, fetch = { go.await() }) { openAtStart += first.opens; {} }

        import.addFiles(listOf(first))
        import.addFiles(listOf(second))
        assertEquals(1, openAtStart.first())
        assertEquals(1 to 0, first.opens to second.opens)
        assertEquals(1, second.opened, "closed as it was never opened")
        go.complete(Unit)

        assertEquals(Adding.Ended(Imported(listOf(SongRef("kjb-docs:/Tide Bell.mp3")), emptyList(), emptyList(), emptyList()), stopped = false), import.ended())
        assertEquals(0, first.opens)
    }

    private var asked = 0
    private var held = 0

    /** An import whose extra time is counted here and not asked of iOS: the test program runs no UIApplication. */
    private fun import(): MusicImport = MusicImport(graph) {
        fun giveBack() {
            held--
        }
        asked++
        held++
        ::giveBack
    }

    private suspend fun MusicImport.ended(): Adding? = withTimeout(10.seconds) { adding.first { it is Adding.Ended } }

    @Test
    fun `an export that iOS cut off runs once more and neither that nor a full phone is encoded`() = runBlocking {
        val to = temporary / "cut.m4a"
        suspend fun runs(code: Long): Pair<List<String>, IOException> {
            val runs = mutableListOf<String>()
            val thrown = assertFailsWith<IOException> {
                MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath((tagged / "northbound-tide.m4a").toString()), options = null), to) { session ->
                    assertFalse(FileSystem.SYSTEM.exists(to))
                    FileSystem.SYSTEM.write(to) { writeUtf8("half") }
                    runs += session.presetName
                    NSError.errorWithDomain(AVFoundationErrorDomain, code, null)
                }
            }
            assertFalse(FileSystem.SYSTEM.exists(to))
            return runs to thrown
        }

        assertEquals(listOf(AVAssetExportPresetPassthrough, AVAssetExportPresetPassthrough), runs(AVErrorOperationInterrupted).first)
        val (tried, unknown) = runs(AVErrorUnknown)
        assertEquals(listOf(AVAssetExportPresetPassthrough, AVAssetExportPresetAppleM4A), tried)
        assertFalse(unknown is NoRoomException)
        val (full, noRoom) = runs(AVErrorDiskFull)
        assertEquals(listOf(AVAssetExportPresetPassthrough), full)
        assertTrue(noRoom is NoRoomException)
    }

    @Test
    fun `a full phone is known by the error or the one under it`() {
        fun posix(code: Int): NSError = NSError.errorWithDomain(NSPOSIXErrorDomain, code.toLong(), null)
        fun over(under: NSError): NSError = NSError.errorWithDomain(NSCocoaErrorDomain, 512, mapOf<Any?, Any?>(NSUnderlyingErrorKey to under))

        assertTrue(NSError.errorWithDomain(NSCocoaErrorDomain, NSFileWriteOutOfSpaceError, null).noRoom())
        assertTrue(over(posix(ENOSPC)).noRoom())
        assertFalse(over(posix(ENOENT)).noRoom())
    }
}
