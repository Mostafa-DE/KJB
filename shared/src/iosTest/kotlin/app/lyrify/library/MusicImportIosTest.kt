@file:OptIn(BetaInteropApi::class, ExperimentalCoroutinesApi::class, ExperimentalForeignApi::class)

package app.lyrify.library

import app.lyrify.lyrics.EmbeddedLyrics
import app.lyrify.lyrics.LyricsTagFixtures
import app.lyrify.lyrics.TagLyrics
import app.lyrify.player.BackgroundTasks
import app.lyrify.player.fixture
import app.lyrify.player.wav
import app.lyrify.settings.Settings
import app.lyrify.tags.PayloadHash
import app.lyrify.tags.TagFixtures
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.pointed
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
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
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.IOException
import okio.Path
import platform.AVFAudio.AVAudioFile
import platform.AVFAudio.AVAudioPCMBuffer
import platform.AVFAudio.AVFormatIDKey
import platform.AVFAudio.AVNumberOfChannelsKey
import platform.AVFAudio.AVSampleRateKey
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
import platform.AVFoundation.AVKeyValueStatusCancelled
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.cancelLoading
import platform.AVFoundation.metadata
import platform.AVFoundation.resourceLoader
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.CoreAudioTypes.kAudioFormatMPEG4AAC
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
import platform.darwin.dispatch_get_global_queue
import platform.posix.ENOENT
import platform.posix.ENOSPC
import platform.posix.QOS_CLASS_UTILITY
import kotlin.io.encoding.Base64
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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** How long iOS may take to encode a two second song: mostly under a second, but 19 s and nearly a minute were seen on a busy Mac. */
private val ENCODED = 2.minutes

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
        assertContentEquals(assertNotNull(AvTagReader().artwork(tagged / "paper-comet-v23.mp3")), AvTagReader().artwork(file))
        assertEquals(assertNotNull(EmbeddedLyrics.read(tagged / "paper-comet-v23.mp3")), EmbeddedLyrics.read(file))
    }

    @Test
    fun `an MP3 without a title or an artist gets the Music app's and keeps its other tags`() = runBlocking<Unit> {
        fun text(id: String, text: String) = LyricsTagFixtures.frame(id, byteArrayOf(0) + text.encodeToByteArray(), version = 3)
        cometWith("untitled.mp3", text("TALB", "Tides") + text("TRCK", "3/12") + text("TPOS", "1/2") + text("TCON", "(17)") + text("TYER", "1999"))

        val import = import()
        import.addSongs(listOf(MusicAppSong(7u, "Tide Bell", "Wren", 2_000, NSURL.fileURLWithPath("$temporary/untitled.mp3"))))

        assertEquals(Adding.Ended(Imported(listOf(SongRef("kjb-docs:/Wren - Tide Bell.m4a")), emptyList(), emptyList(), emptyList()), stopped = false), import.ended())
        val song = (AvTagReader().read(temporary / "library/Wren - Tide Bell.m4a", listed(1).single(), 10_000) as TagsRead.Read).song
        assertEquals("Tide Bell, Wren, Tides, null, 3, 1, 1999, Rock", song.run { "$title, $artist, $album, $albumArtist, $track, $disc, $year, $genre" })
    }

    @Test
    fun `a WAV and an AIFF are passed on whole with their tags and picture and lyrics`() = runBlocking<Unit> {
        val comet = tagged / "paper-comet-v23.mp3"
        val tag = FileSystem.SYSTEM.read(comet) { readByteArray(995) }
        val frames = 88_211
        val made = listOf(16, 24).flatMap { bits ->
            val audio = Random(bits).nextBytes(frames * bits / 4)
            listOf("$bits.wav" to TagFixtures.wav(audio = audio, bits = bits, id3 = tag), "$bits.aiff" to TagFixtures.aiff(audio = audio, bits = bits, id3 = tag))
        }.onEach { (name, bytes) -> FileSystem.SYSTEM.write(temporary / name) { write(bytes) } }.map { it.first }

        val import = import()
        import.addSongs(made.mapIndexed { id, name -> MusicAppSong(id.toULong(), name, "Wren", 2_000, NSURL.fileURLWithPath("$temporary/$name")) })
        assertEquals(Adding.Ended(Imported(made.map { SongRef("kjb-docs:/Wren - $it.m4a") }, emptyList(), emptyList(), emptyList()), stopped = false), import.ended())
        val listed = listed(made.size).associateBy { it.path }

        for (name in made) {
            val file = temporary / "library/Wren - $name.m4a"
            val song = (AvTagReader().read(file, listed.getValue("kjb-docs:/Wren - $name.m4a"), 10_000) as TagsRead.Read).song
            assertEquals("Paper Comet, Mira Solen, Glass Harbour Sessions, Mira Solen, 1, 2021", song.run { "$title, $artist, $album, $albumArtist, $track, $year" }, name)
            assertContentEquals(assertNotNull(AvTagReader().artwork(comet)), AvTagReader().artwork(file), name)

            val (format, samples) = heard(file)
            assertEquals(kAudioFormatLinearPCM, format, name)
            assertEquals(2 * frames, samples.size, name)
            assertContentEquals(heard(temporary / name).second, samples, name)

            MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath("$temporary/$name"), options = null), temporary / "$name.m4a", name, "Wren")
            assertEquals(assertNotNull(PayloadHash.of(file)), PayloadHash.of(temporary / "$name.m4a"), name)
        }
        val lyrics = assertNotNull(EmbeddedLyrics.read(comet))
        assertEquals(made.associateWith { lyrics }, made.associateWith { EmbeddedLyrics.read(temporary / "library/Wren - $it.m4a") })
    }

    @Test
    fun `title and artist and lyrics in an ID3 tag of the oldest kind or the newest come with a WAV and an AIFF and an MP3`() = runBlocking<Unit> {
        fun lyrics(encoding: Int) = listOf(LyricsTagFixtures.uslt(" ", encoding, description = "none"), LyricsTagFixtures.uslt("Low water\nHigh water", encoding))
        val old = listOf("TT2" to "Tin Roof", "TP1" to "Auk").map { (id, text) -> LyricsTagFixtures.frame22(id, byteArrayOf(0) + text.encodeToByteArray()) } + lyrics(LyricsTagFixtures.LATIN1).map { LyricsTagFixtures.frame22("ULT", it) }
        val new = listOf("TIT2" to "Tin Roof", "TPE1" to "Auk").map { (id, text) -> LyricsTagFixtures.frame(id, byteArrayOf(3) + text.encodeToByteArray()) } + lyrics(LyricsTagFixtures.UTF8).map { LyricsTagFixtures.frame("USLT", it) }
        val made = mapOf(2 to old, 4 to new).flatMap { (version, frames) ->
            val body = frames.reduce(ByteArray::plus)
            val tag = TagFixtures.id3v2(body, version)
            cometWith("$version.mp3", body, version)
            FileSystem.SYSTEM.write(temporary / "$version.wav") { write(TagFixtures.wav(audio = Random(1).nextBytes(88_200), id3 = tag)) }
            FileSystem.SYSTEM.write(temporary / "$version.aiff") { write(TagFixtures.aiff(audio = Random(1).nextBytes(88_200), id3 = tag)) }
            listOf("$version.wav", "$version.aiff", "$version.mp3")
        }.associateWith { name ->
            val to = temporary / "$name.m4a"
            MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath("$temporary/$name"), options = null), to, "Tide Bell", "Wren")
            probe(temporary / name)
            tagsOf(to).run { "$title, $artist" } to EmbeddedLyrics.read(to)
        }

        assertEquals(made.mapValues { "Tin Roof, Auk" to TagLyrics.Plain("Low water\nHigh water") }, made)
    }

    /** What KJB lists of the file at [path], and its name where it has no title. */
    private fun tagsOf(path: Path): Song =
        (AvTagReader().read(path, Song(SongRef("kjb-docs:/${path.name}"), path.name, artist = null, album = null, albumArtist = null, durationMs = 0, track = null, disc = null, year = null, genre = null, folder = "", addedAt = null, modifiedAt = null, sizeBytes = 0, mimeType = null), 10_000) as TagsRead.Read).song

    @Test
    fun `a cover in an ID3 tag of the oldest kind comes with an MP3 and a WAV and an AIFF`() = runBlocking<Unit> {
        val image = assertNotNull(AvTagReader().artwork(tagged / "paper-comet-v23.mp3"))
        val frame = LyricsTagFixtures.pic22("JPG", image)
        val tag = TagFixtures.id3v2(frame, version = 2)
        cometWith("old.mp3", frame, version = 2)
        FileSystem.SYSTEM.write(temporary / "old.wav") { write(TagFixtures.wav(audio = Random(1).nextBytes(88_200), id3 = tag)) }
        FileSystem.SYSTEM.write(temporary / "old.aiff") { write(TagFixtures.aiff(audio = Random(1).nextBytes(88_200), id3 = tag)) }

        val made = listOf("old.mp3", "old.wav", "old.aiff").associateWith { name ->
            val to = temporary / "$name.m4a"
            MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath("$temporary/$name"), options = null), to, "Tide Bell", "Wren")
            probe(to)
            AvTagReader().artwork(to)?.toByteString()
        }

        assertEquals(made.mapValues { image.toByteString() }, made)
    }

    @Test
    fun `PROBE what becomes of an ID3 tag of the oldest kind or another in a compressed WAV and in raw AAC`() = runBlocking<Unit> {
        val tag = TagFixtures.id3v2(LyricsTagFixtures.frame("TIT2", byteArrayOf(0) + "Tin Roof".encodeToByteArray(), version = 3))
        // Format 7 is mu-law, 8 bits a sample.
        FileSystem.SYSTEM.write(temporary / "mulaw.wav") { write(TagFixtures.wav(audio = Random(1).nextBytes(88_200), bits = 8, id3 = tag).also { it[20] = 7 }) }
        val source = AVAudioFile(forReading = NSURL.fileURLWithPath(fixture("first-48-mono.wav").toString()), error = null)
        val buffer = AVAudioPCMBuffer(pCMFormat = source.processingFormat, frameCapacity = source.length.toUInt())
        source.readIntoBuffer(buffer, null)
        val raw = AVAudioFile(forWriting = NSURL.fileURLWithPath("$temporary/raw.aac"), settings = mapOf<Any?, Any?>(AVFormatIDKey to kAudioFormatMPEG4AAC, AVSampleRateKey to 48_000.0, AVNumberOfChannelsKey to 1), error = null)
        println("PROBE raw.aac written: ${raw.writeFromBuffer(buffer, null)}")
        raw.close()
        FileSystem.SYSTEM.write(temporary / "tagged.aac") { write(tag + FileSystem.SYSTEM.read(temporary / "raw.aac") { readByteArray() }) }
        for (name in listOf("mulaw.wav", "tagged.aac")) {
            val to = temporary / "$name.m4a"
            fun asset() = AVURLAsset(uRL = NSURL.fileURLWithPath("$temporary/$name"), options = null)
            println("PROBE $name: plain samples ${MusicImport.linearPcm(asset())}")
            probe(temporary / name)
            val said = runCatching {
                MusicImport.export(asset(), to, "Tide Bell", "Wren") { session ->
                    MusicImport.exported(session).also { println("PROBE $name: ${session.presetName}, tags given ${!session.metadata.isNullOrEmpty()}, error ${it?.domain} ${it?.code}") }
                }
                "${tagsOf(to).run { "$title, $artist" }}, format ${heard(to).first}"
            }
            println("PROBE $name in KJB: $said")
        }
    }

    /** The format of the file at [path] and its samples to the end, one of each channel by turns, opened as the player opens it. */
    private fun heard(path: Path): Pair<UInt?, FloatArray> {
        val file = AVAudioFile(forReading = NSURL.fileURLWithPath(path.toString()), error = null)
        val buffer = AVAudioPCMBuffer(pCMFormat = file.processingFormat, frameCapacity = 8_192u)
        val channels = file.processingFormat.channelCount.toInt()
        var samples = floatArrayOf()
        while (file.framePosition < file.length && file.readIntoBuffer(buffer, null) && buffer.frameLength > 0u) {
            val data = assertNotNull(buffer.floatChannelData)
            samples += FloatArray(buffer.frameLength.toInt() * channels) { data[it % channels]!![it / channels] }
        }
        return file.fileFormat.streamDescription?.pointed?.mFormatID to samples
    }

    @Test
    fun `a WAV without tags gets the Music app's title and artist`() = runBlocking<Unit> {
        val import = import()
        import.addSongs(listOf(MusicAppSong(7u, "Tide Bell", "Wren", 2_000, NSURL.fileURLWithPath(fixture("first-48-mono.wav").toString()))))

        assertEquals(Adding.Ended(Imported(listOf(SongRef("kjb-docs:/Wren - Tide Bell.m4a")), emptyList(), emptyList(), emptyList()), stopped = false), import.ended())
        val song = (AvTagReader().read(temporary / "library/Wren - Tide Bell.m4a", listed(1).single(), 10_000) as TagsRead.Read).song
        assertEquals("Tide Bell, Wren, null, null, null, null", song.run { "$title, $artist, $album, $albumArtist, $track, $year" })
        val (format, samples) = heard(temporary / "library/Wren - Tide Bell.m4a")
        assertEquals(kAudioFormatLinearPCM, format)
        assertTrue(samples.isNotEmpty())
        assertContentEquals(heard(fixture("first-48-mono.wav")).second, samples)
    }

    @Test
    fun `a WAV that iOS can't pass on with its tags is passed on without them before it is encoded`() = runBlocking<Unit> {
        val from = fixture("first-48-mono.wav")
        val to = temporary / "Tide Bell.m4a"
        /** The ways tried, each with whether it was given tags, and the format and sound of what came of the one that [works]. */
        suspend fun export(works: (AVAssetExportSession) -> Boolean): Pair<List<Pair<String, Boolean>>, Pair<UInt?, FloatArray>> {
            val tried = mutableListOf<Pair<String, Boolean>>()
            MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath(from.toString()), options = null), to, "Tide Bell", "Wren") { session ->
                assertFalse(FileSystem.SYSTEM.exists(to), "iOS writes over no file")
                tried += session.presetName to !session.metadata.isNullOrEmpty()
                if (works(session)) {
                    MusicImport.exported(session)
                } else {
                    FileSystem.SYSTEM.write(to) { writeUtf8("half") }
                    NSError.errorWithDomain(AVFoundationErrorDomain, AVErrorOperationNotSupportedForAsset, null)
                }
            }
            return (tried to heard(to)).also { FileSystem.SYSTEM.delete(to) }
        }
        val passedOn = listOf(AVAssetExportPresetPassthrough to true, AVAssetExportPresetPassthrough to false)

        val (tried, sound) = export { it.metadata.isNullOrEmpty() }
        assertEquals(passedOn, tried)
        assertEquals(kAudioFormatLinearPCM, sound.first)
        assertTrue(sound.second.isNotEmpty())
        assertContentEquals(heard(from).second, sound.second)

        assertEquals(passedOn + (AVAssetExportPresetAppleM4A to true), export { it.presetName == AVAssetExportPresetAppleM4A }.first)
    }

    @Test
    fun `an M4A that iOS passes on is given no tags and its own aren't read`() = runBlocking<Unit> {
        var read = false
        val given = mutableListOf<Pair<String, List<*>?>>()
        MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath((tagged / "northbound-tide.m4a").toString()), options = null), temporary / "Tide Bell.m4a", "Tide Bell", "Wren", reader = { opened -> read = true; AvTagReader { opened } }) { session ->
            given += session.presetName to session.metadata
            null
        }

        assertEquals(listOf(AVAssetExportPresetPassthrough), given.map { it.first })
        assertTrue(given.single().second.isNullOrEmpty(), "${given.single().second}")
        assertFalse(read)
    }

    @Test
    fun `a song whose format iOS never tells is not waited for longer than its tags are`() = runBlocking {
        hanging { asset ->
            // Not on the test's own thread, which a getter that blocks would hold for good.
            val elsewhere = CoroutineScope(Dispatchers.IO)
            try {
                val told = elsewhere.async { MusicImport.linearPcm(asset) }
                assertEquals(false, withTimeout(10.seconds) { told.await() })
            } finally {
                elsewhere.cancel()
            }
            assertEquals(AVKeyValueStatusCancelled, asset.statusOfValueForKey("tracks", null))
        }
    }

    @Test
    fun `an import stopped while iOS is asked for a song's format doesn't wait for the answer`() = runTest {
        hanging { asset ->
            val looking = launch { MusicImport.linearPcm(asset) }
            runCurrent()
            assertFalse(looking.isCompleted)

            looking.cancel()
            runCurrent() // the test's clock stands still
            assertTrue(looking.isCompleted)
            assertEquals(AVKeyValueStatusCancelled, asset.statusOfValueForKey("tracks", null))
        }
    }

    /** Runs [test] with a song that iOS never gets a byte of. */
    private suspend fun hanging(test: suspend (AVURLAsset) -> Unit) {
        val never = LibraryGraphIosTest.Never()
        val asset = AVURLAsset(uRL = NSURL(string = "kjb-never://song/hangs.wav"), options = null)
        asset.resourceLoader.setDelegate(never, dispatch_get_global_queue(QOS_CLASS_UTILITY.toLong(), 0u))
        try {
            test(asset)
        } finally {
            asset.cancelLoading()
        }
        assertEquals<Any?>(never, asset.resourceLoader.delegate) // held weakly, so it is kept till here
    }

    /** The comet's audio, from between its ID3v2 and its ID3v1 tag, in a file with [frames] for its tag. */
    private fun cometWith(name: String, frames: ByteArray, version: Int = 3): Path = (temporary / name).also { path ->
        val audio = FileSystem.SYSTEM.read(tagged / "paper-comet-v23.mp3") { readByteArray() }.let { it.copyOfRange(995, it.size - 128) }
        FileSystem.SYSTEM.write(path) { write(TagFixtures.id3v2(frames, version) + audio) }
    }

    @Test
    fun `an MP3 whose tags iOS doesn't load is exported with the Music app's title and artist alone`() = runBlocking<Unit> {
        val comet = AVURLAsset(uRL = NSURL.fileURLWithPath((tagged / "paper-comet-v23.mp3").toString()), options = null)
        val loads = mapOf<String, (AVURLAsset, () -> Unit) -> Unit>("hung" to { _, _ -> }, "unreadable" to { _, told -> told() })
        for ((how, load) in loads) {
            val asked = mutableListOf<AVURLAsset>()
            val to = temporary / "$how.m4a"
            MusicImport.export(comet, to, "Tide Bell", "Wren", reader = { opened -> AvTagReader({ asset, told -> asked += asset; load(asset, told) }) { opened } })

            // Waited for once, and not on the asset that is exported: the reader cancels one that hangs.
            assertEquals(listOf(false), asked.map { it.objcPtr() == comet.objcPtr() }, how)
            assertEquals("Tide Bell, Wren, null, null, null, null, null, null", tagsOf(to).run { "$title, $artist, $album, $albumArtist, $track, $disc, $year, $genre" }, how)
            assertNull(AvTagReader().artwork(to), how)
            assertNull(EmbeddedLyrics.read(to), how)
        }
    }

    @Test
    fun `an encoded song keeps a PNG cover and is exported without one an M4A has no type for`() = runBlocking<Unit> {
        val gif = Base64.decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7")
        for ((kind, picture) in mapOf("png" to TagFixtures.PNG, "gif" to gif)) {
            val from = cometWith("$kind.mp3", LyricsTagFixtures.frame("APIC", byteArrayOf(0) + "image/$kind".encodeToByteArray() + byteArrayOf(0, 3, 0) + picture, version = 3))
            assertContentEquals(picture, AvTagReader().artwork(from), kind)
            MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath(from.toString()), options = null), temporary / "$kind.m4a", "Tide Bell", "Wren")

            assertContentEquals(picture.takeIf { kind == "png" }, AvTagReader().artwork(temporary / "$kind.m4a"), kind)
        }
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
    fun `an export stopped just as the first way fails doesn't read the tags`() = runBlocking {
        var read = false
        val made = mutableListOf<String>()
        val running = launch {
            val open = { asset: AVURLAsset, preset: String -> made += preset; AVAssetExportSession.exportSessionWithAsset(asset, preset) }
            MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath((tagged / "paper-comet-v23.mp3").toString()), options = null), temporary / "Tide Bell.m4a", reader = { opened -> read = true; AvTagReader { opened } }, open = open) {
                currentCoroutineContext().cancel()
                NSError.errorWithDomain(AVFoundationErrorDomain, AVErrorOperationNotSupportedForAsset, null)
            }
        }
        withTimeout(30.seconds) { running.join() }

        assertTrue(running.isCancelled)
        assertEquals(listOf(AVAssetExportPresetPassthrough), made)
        assertFalse(read)
    }

    @Test
    fun `an export stopped while the tags are read is not begun`() = runBlocking {
        // A WAV's are read before it is passed on.
        for ((from, begun) in mapOf(tagged / "paper-comet-v23.mp3" to listOf(AVAssetExportPresetPassthrough), fixture("first-48-mono.wav") to emptyList())) {
            val tried = mutableListOf<String>()
            val running = launch {
                val stopped = currentCoroutineContext()
                MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath(from.toString()), options = null), temporary / "Tide Bell.m4a", reader = { opened -> AvTagReader({ _, told -> stopped.cancel(); told() }) { opened } }) { session ->
                    tried += session.presetName
                    NSError.errorWithDomain(AVFoundationErrorDomain, AVErrorOperationNotSupportedForAsset, null)
                }
            }
            withTimeout(30.seconds) { running.join() }

            assertEquals(begun, tried, from.name)
        }
    }

    @Test
    fun `iOS ends its export when that is stopped`() = runBlocking {
        val tone = object : AbstractList<Double>() {
            override val size = 5 * 60 * 44_100
            override fun get(index: Int): Double = index % 100 / 200.0
        }
        wav(temporary / "tone.wav", 44_100, tone)
        val sessions = mutableListOf<AVAssetExportSession>()
        suspend fun waitFor(what: String, within: Duration = 10.seconds, done: () -> Boolean) = assertNotNull(
            withTimeoutOrNull(within) { while (!done()) delay(5.milliseconds) },
            "not $what: ${sessions.map { "status ${it.status}, ${it.progress} done" }}",
        )
        val running = launch {
            MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath("$temporary/tone.wav"), options = null), temporary / "tone.m4a") { session ->
                // Encoded, which takes a while: iOS passes a WAV on as it is, too fast to stop.
                if (session.presetName == AVAssetExportPresetPassthrough) {
                    NSError.errorWithDomain(AVFoundationErrorDomain, AVErrorOperationNotSupportedForAsset, null)
                } else {
                    sessions += session
                    MusicImport.exported(session)
                }
            }
        }
        waitFor("encoding", within = ENCODED) { sessions.any { it.status == AVAssetExportSessionStatusExporting && it.progress > 0f } }
        running.cancel()
        waitFor("stopped") { running.isCompleted }
        waitFor("ended by iOS") { sessions.single().status != AVAssetExportSessionStatusExporting }

        assertEquals(AVAssetExportSessionStatusCancelled, sessions.single().status)
    }

    @Test
    fun `an export that fails just as it is stopped is not tried another way`() = runBlocking {
        // One that iOS cut off would run once more the same way.
        for (from in listOf(tagged / "northbound-tide.m4a", fixture("first-48-mono.wav"))) for (code in listOf(AVErrorUnknown, AVErrorOperationInterrupted)) {
            val tried = mutableListOf<String>()
            val running = launch {
                MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath(from.toString()), options = null), temporary / "Tide Bell.m4a") { session ->
                    tried += session.presetName
                    currentCoroutineContext().cancel()
                    NSError.errorWithDomain(AVFoundationErrorDomain, code, null)
                }
            }
            withTimeout(30.seconds) { running.join() }

            assertEquals(listOf(AVAssetExportPresetPassthrough), tried, "${from.name} $code")
        }
    }

    @Test
    fun `a song exported again is already there`() = runBlocking {
        for (name in listOf("northbound-tide.m4a", "paper-comet-v23.mp3")) {
            val picked = listOf(Picked("1", "$name.m4a") { path -> MusicImport.export(AVURLAsset(uRL = NSURL.fileURLWithPath((tagged / name).toString()), options = null), path) })
            assertEquals(1, graph.source.importFiles(picked).songs.size, name)
            // The second an M4A's dates are written in passes.
            delay(1_100.milliseconds)
            val again = graph.source.importFiles(picked)
            val there = Imported(emptyList(), listOf(SongRef("kjb-docs:/$name.m4a")), emptyList(), emptyList())
            // Here it has no id, and iOS's encoder promises no same bytes: an MP3 may come in once more, but its export never fails.
            assertEquals(if (name.endsWith(".mp3") && again.songs.isNotEmpty()) Imported(listOf(SongRef("kjb-docs:/$name (2).m4a")), emptyList(), emptyList(), emptyList()) else there, again, name)
        }
    }

    @Test
    fun `a song the Music app gives again is known by its id and length and isn't exported`() = runBlocking<Unit> {
        val (tide, comet) = listOf("northbound-tide.m4a", "paper-comet-v23.mp3").map { NSURL.fileURLWithPath((tagged / it).toString()) }
        val import = import()
        suspend fun add(id: ULong, lengthMs: Long, audio: NSURL?): Adding? {
            import.addSongs(listOf(MusicAppSong(id, "Northbound Tide", "Wren", lengthMs, audio)))
            return import.ended().also { import.seen() }
        }
        val first = SongRef("kjb-docs:/Wren - Northbound Tide.m4a")
        assertEquals(Adding.Ended(Imported(listOf(first), emptyList(), emptyList(), emptyList()), stopped = false), add(7u, 2_000, tide))

        // Other audio stands for the other bytes an encoder may write, and none for no export at all.
        for (audio in listOf(comet, null)) assertEquals(Adding.Ended(Imported(emptyList(), listOf(first), emptyList(), emptyList()), stopped = false), add(7u, 2_000, audio))
        // The Music app may give an id to another song.
        assertEquals(Adding.Ended(Imported(listOf(SongRef("kjb-docs:/Wren - Northbound Tide (2).m4a")), emptyList(), emptyList(), emptyList()), stopped = false), add(7u, 2_100, comet))
        listed(2)
    }

    @Test
    fun `where a song came from goes with its file and one that can't be written is no failure`() = runBlocking<Unit> {
        val file = temporary / "library/Tide Bell.m4a"
        write("library/Tide Bell.m4a")
        assertNull(originOf(file))
        keepOrigin(file, "7 2000")
        keepOrigin(file, "7 2100")
        FileSystem.SYSTEM.atomicMove(file, temporary / "library/Bell.m4a")
        assertEquals("7 2100", originOf(temporary / "library/Bell.m4a"))
        assertNull(originOf(file))

        val locked = Picked("1", "Kite.m4a", origin = "8 2000") { path ->
            FileSystem.SYSTEM.write(path) { writeUtf8("kite") }
            assertTrue(NSFileManager.defaultManager.setAttributes(mapOf<Any?, Any?>(NSFilePosixPermissions to 292), path.toString(), null)) // 0444
        }
        assertEquals(Imported(listOf(SongRef("kjb-docs:/Kite.m4a")), emptyList(), emptyList(), emptyList()), graph.source.importFiles(listOf(locked)))
        assertNull(originOf(temporary / "library/Kite.m4a"))
        assertEquals(listOf(SongRef("kjb-docs:/Kite.m4a")), graph.source.importFiles(listOf(locked)).alreadyThere)
    }

    @Test
    fun `a stopped import still tells what could not be read and that a folder had no room`() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        var kites = 0
        val import = MusicImport(graph, fetch = { url ->
            when (url.lastPathComponent) {
                "Paper Lantern.mp3" -> throw IOException("no network")
                "Wren" -> throw NoRoomException()
                // Listed first, then asked for once more for its copy.
                "Kite.mp3" -> if (++kites == 2) {
                    waiting.complete(Unit)
                    awaitCancellation()
                }
            }
        }) { {} }
        write("files/Wren/01.mp3")

        import.addFiles(listOf(write("files/Paper Lantern.mp3"), write("files/Kite.mp3"), NSURL.fileURLWithPath("$temporary/files/Wren")))
        withTimeout(10.seconds) { waiting.await() }
        import.stop()

        assertEquals(Adding.Ended(Imported(emptyList(), emptyList(), emptyList(), listOf("Paper Lantern.mp3"), noRoom = null), stopped = true), import.ended())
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
        import.addSongs(listOf(MusicAppSong(1u, "Northbound Tide", "Wren", 2_000, tide), MusicAppSong(2u, null, "Kit", 2_000, tide), MusicAppSong(3u, "Paper Lantern", "Auk", 2_000, null)))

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
    fun `picked files are opened before the picker is let go and closed when their import ends or is stopped or not taken`() = runBlocking {
        val first = Pick(checkNotNull(write("files/Tide Bell.mp3").path))
        val second = Pick(checkNotNull(write("files/Late.mp3").path))
        val openAtStart = mutableListOf<Int>()
        val go = CompletableDeferred<Unit>()
        val import = MusicImport(graph, fetch = { go.await() }) { openAtStart += first.opens; {} }

        import.addFiles(listOf(first))
        import.addFiles(listOf(second))
        assertEquals(1, openAtStart.first())
        assertEquals(1 to 0, first.opens to second.opens)
        assertEquals(1, second.opened, "times opened")
        go.complete(Unit)

        assertEquals(Adding.Ended(Imported(listOf(SongRef("kjb-docs:/Tide Bell.mp3")), emptyList(), emptyList(), emptyList()), stopped = false), import.ended())
        assertEquals(0, first.opens)

        val stopping = MusicImport(graph, fetch = { awaitCancellation() }) { {} }
        val third = Pick(checkNotNull(write("files/Kite.mp3").path))
        stopping.addFiles(listOf(third))
        assertEquals(1, third.opens)
        stopping.stop()
        assertEquals(Adding.Ended(Imported(emptyList(), emptyList(), emptyList(), emptyList()), stopped = true), stopping.ended())
        assertEquals(0, third.opens, "after Stop")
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

    private suspend fun MusicImport.ended(): Adding? = withTimeout(ENCODED) { adding.first { it is Adding.Ended } }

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
