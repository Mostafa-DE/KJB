package app.lyrify.library

import app.lyrify.NormalForm
import app.lyrify.dupes.ContentKeys
import app.lyrify.lyrics.LyricsTagFixtures
import app.lyrify.normalize
import app.lyrify.settings.Settings
import app.lyrify.tags.PayloadHash
import app.lyrify.tags.TagFixtures
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import okio.Buffer
import okio.FileHandle
import okio.FileMetadata
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.ForwardingSource
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Source

/** The iPhone's library: the songs in KJB's folder, as LibraryReader lists MediaStore's on Android. */
class FolderSourceTest {
    private val files = FileSystem.SYSTEM
    private val root = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-folder-${Random.nextLong().toULong()}").also { files.createDirectories(it) }

    private var tagReads = 0

    private val lanternTags = TagReader { path, song, _ ->
        tagReads++
        val tagged = when (path.name) {
            "01 Paper Lantern.mp3" -> song.copy(title = "Paper Lantern", artist = "Wren", album = "Harbour Glass", albumArtist = "Wren", durationMs = 201_000, track = 1, disc = 1, year = 2024, genre = "Folk")
            "Blank Take.mp3" -> song.copy(title = "  ", artist = "Rook")
            "Kit - Tin Roof.flac" -> null
            else -> song
        }
        tagged?.let(TagsRead::Read) ?: TagsRead.Unreadable
    }

    private val source = FolderSource(files, root, lanternTags, emptyFlow(), Dispatchers.Unconfined)

    @AfterTest
    fun deleteRoot() = files.deleteRecursively(root)

    private fun write(relative: String, bytes: Int = 3): Path = (root / relative.toPath()).also {
        files.createDirectories(checkNotNull(it.parent))
        files.write(it) { write(ByteArray(bytes)) }
    }

    private fun songs(): List<Song> = assertIs<SongsRead.Songs>(source.read()).songs.sortedBy { it.path }

    @Test
    fun `a song in a subfolder lists with its folder relative to the root`() {
        val lantern = write("Music/Harbour Glass/01 Paper Lantern.mp3", bytes = 40)
        val intro = write("Intro.MP3")
        val lanternFile = files.metadata(lantern)
        val introFile = files.metadata(intro)

        assertEquals(
            listOf(
                Song(
                    ref = SongRef("kjb-docs:/Intro.MP3"),
                    title = "Intro",
                    artist = null,
                    album = null,
                    albumArtist = null,
                    durationMs = 0,
                    track = null,
                    disc = null,
                    year = null,
                    genre = null,
                    folder = "",
                    addedAt = introFile.createdAtMillis,
                    modifiedAt = introFile.lastModifiedAtMillis,
                    sizeBytes = 3,
                    mimeType = "audio/mpeg",
                ),
                Song(
                    ref = SongRef("kjb-docs:/Music/Harbour Glass/01 Paper Lantern.mp3"),
                    title = "Paper Lantern",
                    artist = "Wren",
                    album = "Harbour Glass",
                    albumArtist = "Wren",
                    durationMs = 201_000,
                    track = 1,
                    disc = 1,
                    year = 2024,
                    genre = "Folk",
                    folder = "Music/Harbour Glass/",
                    addedAt = lanternFile.createdAtMillis,
                    modifiedAt = lanternFile.lastModifiedAtMillis,
                    sizeBytes = 40,
                    mimeType = "audio/mpeg",
                ),
            ).sortedBy { it.path },
            songs(),
        )
    }

    @Test
    fun `the stamp changes when a file is added or rewritten or removed and not otherwise`() {
        write("Music/Tide Bell.mp3")
        val before = assertNotNull(source.stamp())
        write("Music/notes.txt")
        write("Music/Tide Bell.lrc")
        assertEquals(before, source.stamp())

        write("Music/Paper Lantern.flac")
        val added = assertNotNull(source.stamp())
        assertNotEquals(before, added)

        write("Music/Paper Lantern.flac", bytes = 9)
        val rewritten = assertNotNull(source.stamp())
        assertNotEquals(added, rewritten)

        files.delete(root / "Music/Paper Lantern.flac".toPath())
        assertEquals(before, source.stamp())

        files.atomicMove(root / "Music/Tide Bell.mp3".toPath(), root / "Music/Tide Bells.mp3".toPath())
        val renamed = assertNotNull(source.stamp())
        assertNotEquals(before, renamed)
        files.createDirectories(root / "Rips")
        files.atomicMove(root / "Music/Tide Bells.mp3".toPath(), root / "Rips/Tide Bells.mp3".toPath())
        assertNotEquals(renamed, source.stamp())
        assertEquals(0, tagReads)
    }

    @Test
    fun `a file with nothing in it is no song till it has bytes`() {
        write("Tide Bell.mp3")
        val before = assertNotNull(source.stamp())
        write("Paper Lantern.mp3", bytes = 0)
        assertEquals(listOf("Tide Bell"), songs().map { it.title })
        assertEquals(before, source.stamp())

        write("Paper Lantern.mp3")
        assertNotEquals(before, source.stamp())
        assertEquals(listOf("Paper Lantern", "Tide Bell"), songs().map { it.title })
    }

    @Test
    fun `an m4b and a song in an Audiobooks folder are books`() {
        write("Rips/Lantern Keeper.m4b")
        write("Audiobooks/Night Ferry/01.mp3")
        write("Music/Tide Bell.mp3")

        assertEquals(
            listOf("kjb-docs:/Audiobooks/Night Ferry/01.mp3" to true, "kjb-docs:/Music/Tide Bell.mp3" to false, "kjb-docs:/Rips/Lantern Keeper.m4b" to true),
            songs().map { it.path to it.isAudiobook },
        )
        assertEquals("audio/mp4", songs().single { it.fileName == "Lantern Keeper.m4b" }.mimeType)
    }

    @Test
    fun `a song in a format it cannot play is listed as not playable and no other file is`() {
        write("Music/Tide Bell.ogg")
        write("Music/Kit Tin Roof.opus")
        write("Music/Night Ferry.mka")
        write("Music/Harbour Glass.OGA")
        write("Music/Paper Lantern.m4a")
        write("Music/Paper Lantern.lrc")
        write("Music/cover.jpg")
        write("Music/Lowtide")
        // As often videos as songs, in a person's own files.
        write("Music/Night Ferry.mp4")
        write("Music/Tide Bell.3gp")

        assertEquals(listOf("Music/Harbour Glass.OGA", "Music/Kit Tin Roof.opus", "Music/Night Ferry.mka", "Music/Tide Bell.ogg"), source.notPlayable())
        assertEquals(listOf("Paper Lantern"), songs().map { it.title })
    }

    @Test
    fun `a friend's song saved here plays only with an ending the library lists`() {
        val played = listOf("mp3", "m4a", "m4b", "aac", "flac", "wav", "aif", "aiff")
        for (ending in played) {
            write("Ending $ending/Paper Lantern.$ending")
            assertFalse(FolderSource.notPlayable("kjb-docs:/Paper Lantern.$ending"), ending)
        }
        assertEquals(played.size, songs().size)
        assertFalse(FolderSource.notPlayable("kjb-docs:/Paper Lantern.MP3"))
        // Two nobody listed: an ending no phone has yet, and none at all.
        for (name in listOf("Tide Bell.ogg", "Kit Tin Roof.OPUS", "Tide Bell.oga", "Tide Bell.mka", "Tide Bell.webm", "Tide Bell.lowtide", "Tide Bell")) {
            assertTrue(FolderSource.notPlayable("kjb-docs:/$name"), name)
        }
        assertFalse(FolderSource.notPlayable("/storage/emulated/0/Music/Tide Bell.ogg"), "Android's")
    }

    @Test
    fun `dot files and lrc files and Application Support are never songs`() {
        write("Music/Paper Lantern.wav")
        val before = source.stamp()
        write(".Tide Bell.mp3")
        write(".Trash/Paper Lantern.mp3")
        write("Music/Paper Lantern.lrc")
        write("Music/cover.jpg")
        write("Application Support/Kit Tin Roof.mp3")
        write("application support/Auk Lowtide.mp3")

        assertEquals(listOf("Paper Lantern"), songs().map { it.title })
        assertEquals(emptyList(), source.notPlayable())
        assertEquals(before, source.stamp())

        write("Music/Application Support/Rook Lowtide.mp3")
        assertEquals(listOf("Rook Lowtide", "Paper Lantern"), songs().map { it.title })
    }

    @Test
    fun `a file the tag reader cannot read lists by its file name with no tags`() {
        val roof = write("Kit - Tin Roof.flac")
        val blank = write("Blank Take.mp3")
        val file = files.metadata(roof)

        assertEquals(
            listOf(
                Song(
                    ref = SongRef("kjb-docs:/Kit - Tin Roof.flac"),
                    title = "Kit - Tin Roof",
                    artist = null,
                    album = null,
                    albumArtist = null,
                    durationMs = 0,
                    track = null,
                    disc = null,
                    year = null,
                    genre = null,
                    folder = "",
                    addedAt = file.createdAtMillis,
                    modifiedAt = file.lastModifiedAtMillis,
                    sizeBytes = 3,
                    mimeType = "audio/flac",
                ),
            ),
            songs().filter { it.fileName == roof.name },
        )
        assertEquals(listOf("Blank Take" to "Rook"), songs().filter { it.fileName == blank.name }.map { it.title to it.artist })
    }

    @Test
    fun `a song's tags are read again only when its path or size or date changes`() {
        val bell = write("Music/Tide Bell.mp3")
        write("Music/Harbour Glass/01 Paper Lantern.mp3")
        var laterMs = 0L
        val dated = object : ForwardingFileSystem(files) {
            override fun metadataOrNull(path: Path): FileMetadata? = super.metadataOrNull(path)?.let { file ->
                if (path.name == "Tide Bells.mp3") file.copy(lastModifiedAtMillis = file.lastModifiedAtMillis?.plus(laterMs)) else file
            }
        }
        val source = FolderSource(dated, root, lanternTags, emptyFlow(), Dispatchers.Unconfined)
        fun titles() = assertIs<SongsRead.Songs>(source.read()).songs.map { it.title }

        assertEquals(listOf("Paper Lantern", "Tide Bell"), titles())
        assertEquals(2, tagReads)
        assertEquals(listOf("Paper Lantern", "Tide Bell"), titles())
        assertEquals(2, tagReads)

        write("Music/Tide Bell.mp3", bytes = 9)
        titles()
        assertEquals(3, tagReads)
        files.atomicMove(bell, root / "Music/Tide Bells.mp3".toPath())
        assertEquals(listOf("Paper Lantern", "Tide Bells"), titles())
        assertEquals(4, tagReads)
        laterMs = 1
        titles()
        assertEquals(5, tagReads)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a file whose tags cannot be read is tried twice in a run and again when it changes or KJB starts again`() = runTest {
        write("Kit - Tin Roof.flac")
        write("Music/Tide Bell.mp3")
        val tried = mutableListOf<String>()
        val tags = TagReader { path, song, limitMs ->
            tried += path.name
            lanternTags.read(path, song, limitMs)
        }
        val front = MutableSharedFlow<Unit>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val source = FolderSource(files, root, tags, front, Dispatchers.Unconfined)
        val library = LibraryRepository(source, flowOf(Settings()), backgroundScope, io = dispatcher, compute = dispatcher)
        suspend fun comeToFront() {
            front.emit(Unit)
            advanceTimeBy(LibraryRepository.DEBOUNCE_MS + 1)
            runCurrent()
        }
        runCurrent()
        assertEquals(listOf("Kit - Tin Roof.flac", "Tide Bell.mp3"), tried)

        repeat(3) { comeToFront() }
        assertEquals(listOf("Kit - Tin Roof.flac", "Tide Bell.mp3", "Kit - Tin Roof.flac"), tried)
        assertEquals(listOf("Kit - Tin Roof", "Tide Bell"), assertIs<LibraryState.Ready>(library.state.value).library.all.map { it.title }.sorted())

        write("Kit - Tin Roof.flac", bytes = 9)
        repeat(3) { comeToFront() }
        assertEquals(4, tried.count { it == "Kit - Tin Roof.flac" })
        assertEquals(1, tried.count { it == "Tide Bell.mp3" })

        FolderSource(files, root, tags, emptyFlow(), Dispatchers.Unconfined).read()
        assertEquals(5, tried.count { it == "Kit - Tin Roof.flac" })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `looks that follow a change end though a file is never read`() = runTest {
        fun looks(tags: TagReader): Int {
            var looks = 0
            val source = FolderSource(files, root, tags, emptyFlow(), Dispatchers.Unconfined)
            val dispatcher = StandardTestDispatcher(testScheduler)
            val counted = object : LibrarySource by source {
                override fun stamp(): String? = source.stamp().also { looks++ }
            }
            val library = LibraryRepository(counted, flowOf(Settings()), backgroundScope, io = dispatcher, compute = dispatcher)
            val following = backgroundScope.launch { library.keepLooking(3.seconds) }
            advanceTimeBy(1.minutes)
            val inAMinute = looks
            advanceTimeBy(1.hours)
            assertEquals(inAMinute, looks)
            following.cancel()
            return looks
        }

        // Two tries, one more read as the stamp counts again, and a look that finds nothing new.
        write("Kit - Tin Roof.flac")
        assertEquals(4, looks(lanternTags))
        // Eight of them have their two tries in two scans, so twenty need six.
        repeat(19) { write("Hangs ${it + 10}.mp3") }
        assertEquals(8, looks { _, _, _ -> TagsRead.Hung })
    }

    @Test
    fun `four songs' tags are read at once and the songs keep their order`() {
        val names = List(12) { "Tide Bell ${it + 10}.mp3" }.onEach { write(it) }
        val lock = SynchronizedObject()
        var reading = 0
        var most = 0
        var started = 0
        val tags = TagReader { _, song, _ ->
            val place = synchronized(lock) {
                most = maxOf(most, ++reading)
                ++started
            }
            // Until four are being read together; then the first four give a fifth, which must not come, a second to start.
            runBlocking {
                withTimeoutOrNull(20.seconds) { while (synchronized(lock) { most } < 4) delay(5.milliseconds) }
                if (place <= 4) withTimeoutOrNull(1.seconds) { while (synchronized(lock) { most } < 5) delay(5.milliseconds) }
            }
            synchronized(lock) { reading-- }
            TagsRead.Read(song.copy(artist = "Wren"))
        }

        val songs = assertIs<SongsRead.Songs>(FolderSource(files, root, tags, emptyFlow()).read()).songs
        assertEquals(4, most)
        assertEquals(names.map { it to "Wren" }, songs.map { it.fileName to it.artist })
    }

    @Test
    fun `once eight files hang in a scan the rest get a short time and a slow song among them is not given up`() {
        repeat(20) { write("Hangs ${it + 10}.mp3") }
        write("Slow.mp3")
        val limits = mutableListOf<Pair<String, Long>>()
        val tags = TagReader { path, song, limitMs ->
            limits += path.name to limitMs
            if (path.name == "Slow.mp3" && limitMs >= 2_000) TagsRead.Read(song.copy(artist = "Rook")) else TagsRead.Hung
        }
        val source = FolderSource(files, root, tags, emptyFlow(), Dispatchers.Unconfined)
        fun slow() = assertIs<SongsRead.Songs>(source.read()).songs.single { it.fileName == "Slow.mp3" }

        assertNull(slow().artist)
        assertEquals(List(8) { 2_000L } + List(13) { 250L }, limits.map { it.second })
        // Two scans settle the first eight, two the next, two the last four.
        repeat(5) {
            assertNull(source.stamp())
            source.read()
        }
        assertNotNull(source.stamp())
        assertEquals("Rook", slow().artist)
        assertEquals(List(20) { 2 } + 1, limits.filter { it.second == 2_000L }.groupingBy { it.first }.eachCount().toList().sortedBy { it.first }.map { it.second })
        val asked = limits.size
        source.read()
        assertEquals(asked, limits.size)
    }

    @Test
    fun `a folder that cannot be listed reads as unavailable with no stamp`() {
        files.deleteRecursively(root)

        val read = assertIs<SongsRead.Unavailable>(source.read())
        assertFalse(root.name in read.cause || "/" in read.cause)
        assertNull(source.stamp())
        assertEquals(emptyList(), source.notPlayable())
    }

    @Test
    fun `a dot folder or Application Support that cannot be listed is never entered`() {
        write("Music/Paper Lantern.mp3")
        write(".Trash/Tide Bell.mp3")
        write("Application Support/Kit Tin Roof.mp3")
        val listed = mutableListOf<Path>()
        val locked = object : ForwardingFileSystem(files) {
            override fun list(dir: Path): List<Path> {
                listed += dir
                if (dir.name == ".Trash" || dir.name == "Application Support") throw IOException("no access to ${dir.name}")
                return super.list(dir)
            }

            override fun listOrNull(dir: Path): List<Path> = list(dir)
        }
        val lockedSource = FolderSource(locked, root, lanternTags, emptyFlow(), Dispatchers.Unconfined)

        assertEquals(listOf("Paper Lantern"), assertIs<SongsRead.Songs>(lockedSource.read()).songs.map { it.title })
        assertNotNull(lockedSource.stamp())
        assertEquals(listOf(root, root / "Music"), listed.distinct().sorted())
    }

    @Test
    fun `a kept song still finds its file after iOS moves KJB's folder to a new container`() {
        write("Music/Harbour Glass/01 Paper Lantern.mp3")
        val kept = songs().single().ref
        val moved = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-folder-${Random.nextLong().toULong()}"
        files.atomicMove(root, moved)
        try {
            val after = FolderSource(files, moved, lanternTags, emptyFlow(), Dispatchers.Unconfined)

            assertEquals("Paper Lantern", assertNotNull(SongResolver(assertIs<SongsRead.Songs>(after.read()).songs).find(kept)).title)
            assertEquals(files.canonicalize(moved) / "Music/Harbour Glass/01 Paper Lantern.mp3", after.fileOf(kept))
            assertNull(after.fileOf(SongRef("kjb-docs:/../Tide Bell.mp3")))
            assertNull(after.fileOf(SongRef("/storage/emulated/0/Music/Tide Bell.mp3")))
        } finally {
            files.deleteRecursively(moved)
        }
    }

    @Test
    fun `a song's path is the same whichever Unicode form a copy gave its folder's names`() {
        /** The files' names as a disk that gives them in [form] lists them; made-up audio is in plain ones. */
        fun songs(form: NormalForm): List<Song> {
            val folder = root / normalize("Dérive", form)
            val song = folder / normalize("Été.mp3", form)
            val disk = object : ForwardingFileSystem(files) {
                override fun list(dir: Path): List<Path> = if (dir == root) listOf(folder) else listOf(song)
                override fun metadataOrNull(path: Path): FileMetadata = FileMetadata(isRegularFile = path == song, isDirectory = path == folder, size = 3)
            }
            return assertIs<SongsRead.Songs>(FolderSource(disk, root, lanternTags, emptyFlow(), Dispatchers.Unconfined).read()).songs
        }

        val song = songs(NormalForm.NFD).single()
        assertEquals(listOf(normalize("Dérive/Été.mp3", NormalForm.NFC), normalize("Dérive/", NormalForm.NFC), normalize("Été", NormalForm.NFC)), listOf(song.path.removePrefix("kjb-docs:/"), song.folder, song.title))
        assertEquals(songs(NormalForm.NFC).single(), song)
    }

    @Test
    fun `a ref that leads out of KJB's folder finds no file and no song is listed through a link`() {
        val outside = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "${root.name}-outside"
        val bell = (outside / "Tide Bell.mp3").also { files.createDirectories(outside); files.write(it) { write(ByteArray(3)) } }
        files.createSymlink(root / "Linked", outside)
        files.createSymlink(root / "Linked Bell.mp3", bell)
        try {
            assertEquals(emptyList(), songs())
            for (path in listOf("kjb-docs:/$bell", "kjb-docs:/../${outside.name}/Tide Bell.mp3", "kjb-docs:/Linked/Tide Bell.mp3", "kjb-docs:/Linked Bell.mp3", bell.toString(), "kjb-docs:/")) {
                assertNull(source.fileOf(SongRef(path)), path)
            }
        } finally {
            files.deleteRecursively(outside)
        }
    }

    @Test
    fun `a ref finds a file by its real path and never a folder`() {
        val bell = files.canonicalize(write("Music/Tide Bell.mp3"))
        files.createSymlink(root / "Bells", root / "Music")

        assertEquals(bell, source.fileOf(SongRef("kjb-docs:/Music/Tide Bell.mp3")))
        assertEquals(bell, source.fileOf(SongRef("kjb-docs:/./Music/Tide Bell.mp3")))
        assertEquals(bell, source.fileOf(SongRef("kjb-docs:/Bells/Tide Bell.mp3")))
        assertNull(source.fileOf(SongRef("kjb-docs:/Music")))
        assertNull(source.fileOf(SongRef("kjb-docs:/Bells")))
    }

    @Test
    fun `a ref to a file the scan skips finds none`() {
        val kept = listOf("Application Supports/Tide Bell.mp3", "Music/Application Support/Tide Bell.mp3")
        val skipped = listOf(".Tide Bell.mp3", "Music/.Tide Bell.mp3", ".Trash/Tide Bell.mp3", "Application Support/KJB/Tide Bell.mp3", "application support/Tide Bell.mp3")
        (kept + skipped).forEach { write(it) }

        assertEquals(kept.map { "kjb-docs:/$it" }, songs().map { it.path })
        kept.forEach { assertNotNull(source.fileOf(SongRef("kjb-docs:/$it")), it) }
        skipped.forEach { assertNull(source.fileOf(SongRef("kjb-docs:/$it")), it) }
    }

    @Test
    fun `a deleted song is gone from the folder and nothing beside it is`() {
        listOf("Music/Tide Bell.mp3", "Music/Tide Bell.lrc", "Music/Auk - Kite.mp3", "Paper Lantern.mp3").forEach { write(it) }
        val bell = songs().single { it.title == "Tide Bell" }
        val lantern = songs().single { it.title == "Paper Lantern" }

        assertEquals(Deleted(listOf(bell.ref, lantern.ref), left = 0), source.delete(listOf(bell, lantern, bell)))
        assertEquals(setOf("Music/Tide Bell.lrc", "Music/Auk - Kite.mp3"), held(text = false).keys)
        assertEquals(listOf("Auk - Kite"), songs().map { it.title })
    }

    @Test
    fun `nothing is deleted when one of the songs is not the file in KJB's folder that was listed`() {
        val outside = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "${root.name}-outside"
        files.createDirectories(outside)
        files.write(outside / "Tide Bell.mp3") { write(ByteArray(3)) }
        files.createSymlink(root / "Linked", outside)
        files.createSymlink(root / "Linked Bell.mp3", outside / "Tide Bell.mp3")
        // The last is how iCloud leaves a song it took off the phone.
        listOf("Auk - Kite.mp3", "Music/Low Sun.mp3", ".Tide Bell.mp3", "Application Support/Tide Bell.mp3", ".Glass Pier.mp3.icloud").forEach { write(it) }
        val kite = songs().single { it.title == "Auk - Kite" }
        try {
            val before = held(text = false).keys
            val folder = files.metadata(root / "Music").size ?: 0
            fun date(path: String) = files.metadata(files.canonicalize(root / path)).lastModifiedAtMillis
            for ((path, size) in listOf(
                "Linked/Tide Bell.mp3" to 3L, "Linked Bell.mp3" to 3L, "../${outside.name}/Tide Bell.mp3" to 3L, ".Tide Bell.mp3" to 3L, "Application Support/Tide Bell.mp3" to 3L,
                "Music" to folder, "Music/Low Sun.mp3" to 4L, "Glass Pier.mp3" to 3L,
            )) {
                assertNull(source.delete(listOf(kite, kite.copy(ref = SongRef("kjb-docs:/$path"), sizeBytes = size, modifiedAt = if (path == "Glass Pier.mp3") kite.modifiedAt else date(path)))), path)
                assertEquals(before, held(text = false).keys, path)
                assertTrue(files.exists(outside / "Tide Bell.mp3"), path)
            }
            assertNull(source.delete(listOf(kite.copy(ref = SongRef((root / "Auk - Kite.mp3").toString())))), "an Android path")
            assertNull(source.delete(listOf(kite.copy(modifiedAt = checkNotNull(kite.modifiedAt) - 1))), "another file of the same size")
            assertEquals(before, held(text = false).keys)
        } finally {
            files.deleteRecursively(outside)
        }
    }

    @Test
    fun `a song that can't be deleted stays and is counted and the others go`() {
        listOf("Auk - Kite.mp3", "Low Sun.mp3", "Tide Bell.mp3").forEach { write(it) }
        val refusing = object : ForwardingFileSystem(files) {
            override fun delete(path: Path, mustExist: Boolean) = if (path.name == "Low Sun.mp3") throw IOException("refused") else super.delete(path, mustExist)
        }

        val logged = mutableListOf<String>()
        val source = FolderSource(refusing, root, lanternTags, emptyFlow(), Dispatchers.Unconfined, log = logged::add)
        val listed = songs()

        assertEquals(Deleted(listOf(SongRef("kjb-docs:/Auk - Kite.mp3"), SongRef("kjb-docs:/Tide Bell.mp3")), left = 1), source.delete(listed))
        assertEquals(setOf("Low Sun.mp3"), held(text = false).keys)
        write("Low Sun.mp3", bytes = 4)
        assertNull(source.delete(listed))
        // No song's name in the log.
        assertEquals(listOf("delete: a song stays (IOException)", "delete: none, as a song changed"), logged)
    }

    @Test
    fun `a song whose file is gone already counts as deleted and the others go`() {
        listOf("Auk - Kite.mp3", "Low Sun.mp3", "Tide Bell.mp3").forEach { write(it) }
        val listed = songs()
        files.delete(root / "Auk - Kite.mp3")
        val racing = object : ForwardingFileSystem(files) {
            override fun delete(path: Path, mustExist: Boolean) {
                // The Files app takes it first.
                if (path.name == "Low Sun.mp3") files.delete(path)
                super.delete(path, mustExist)
            }
        }
        val source = FolderSource(racing, root, lanternTags, emptyFlow(), Dispatchers.Unconfined)

        assertEquals(Deleted(listed.map { it.ref }, left = 0), source.delete(listed))
        assertEquals(emptySet(), held(text = false).keys)
        assertEquals(Deleted(listed.map { it.ref }, left = 0), source.delete(listed), "a second tap before the library is read again")
    }

    @Test
    fun `the lyrics KJB wrote go with their song and any others stay`() {
        fun lyrics(name: String, writtenFor: String?, text: String = "words") {
            files.write(root / name) { writeUtf8(text) }
            writtenFor?.let { origins[root / name] = Buffer().writeUtf8(it).writeUtf8("words").sha256().hex() }
        }
        listOf("Tide Bell.mp3", "Auk - Kite.mp3", "Low Sun.mp3", "01.mp3", "01.flac", "Glass Pier.mp3", "Quiet Pier.mp3", "Far Pier.mp3", "Piers/Reed Pier.mp3").forEach { write(it) }
        lyrics("Tide Bell.lrc", writtenFor = "Tide Bell.mp3")
        lyrics("Auk - Kite.lrc", writtenFor = null)
        lyrics("Low Sun.lrc", writtenFor = "Low Sun.mp3", text = "other words since")
        // The other song of that name keeps them.
        lyrics("01.lrc", writtenFor = "01.mp3")
        lyrics("Glass Pier.lrc", writtenFor = "Glass Pier.mp3")
        lyrics("Quiet Pier.lrc", writtenFor = "Quiet Pier.mp3")
        lyrics("Far Pier.lrc", writtenFor = "Far Pier.mp3")
        lyrics("Piers/Reed Pier.lrc", writtenFor = "Reed Pier.mp3")
        val refusing = object : ForwardingFileSystem(files) {
            override fun delete(path: Path, mustExist: Boolean) = if (path.name in setOf("Glass Pier.mp3", "Quiet Pier.lrc")) throw IOException("refused") else super.delete(path, mustExist)
        }
        val home = files.canonicalize(root)
        val written = FolderSource(refusing, root, lanternTags, emptyFlow(), Dispatchers.Unconfined, originOf = { origins[root / it.relativeTo(home)] })

        val listed = songs().filter { it.ref.path != "kjb-docs:/01.mp3" }
        // Deleted in the Files app since.
        files.delete(root / "Far Pier.mp3")
        files.delete(root / "Piers/Reed Pier.mp3")

        val deleted = assertNotNull(written.delete(listed))

        assertEquals(7 to 1, deleted.songs.size to deleted.left)
        assertEquals(setOf("Auk - Kite.lrc", "Low Sun.lrc", "01.lrc", "01.mp3", "Glass Pier.lrc", "Glass Pier.mp3", "Quiet Pier.lrc"), held(text = false).keys)
    }

    @Test
    fun `a song gone already is deleted also when its lyrics can't be looked for`() {
        write("Far Pier.mp3")
        val listed = songs()
        files.delete(root / "Far Pier.mp3")
        val refusing = object : ForwardingFileSystem(files) {
            override fun canonicalize(path: Path): Path = throw IOException("refused")
        }

        assertEquals(Deleted(listed.map { it.ref }, left = 0), FolderSource(refusing, root, lanternTags, emptyFlow(), Dispatchers.Unconfined).delete(listed))
    }

    @Test
    fun `a deleted song that is imported again is simply added and finds the lyrics it had`() = runTest {
        val bell = listOf(picked("Tide Bell.mp3", "bell"), picked("Tide Bell.lrc", "words"))
        val kite = listOf(exported("Auk - Kite.m4a", "2 90000"))
        source.importFiles(bell)
        marked.importFiles(kite)

        assertEquals(0, source.delete(songs())?.left)
        assertEquals(mapOf("Tide Bell.lrc" to "words"), held())

        assertEquals(Imported(listOf(SongRef("kjb-docs:/Tide Bell.mp3")), emptyList(), emptyList(), emptyList()), source.importFiles(bell))
        assertEquals(Imported(listOf(SongRef("kjb-docs:/Auk - Kite.m4a")), emptyList(), emptyList(), emptyList()), marked.importFiles(kite))
        assertEquals(setOf("Tide Bell.lrc", "Tide Bell.mp3", "Auk - Kite.m4a"), held().keys)
    }

    /** A file picked in the phone's folder [from]. */
    private fun picked(name: String, text: String = name, folders: List<String> = emptyList(), from: String = "Rips") =
        Picked(from, name, folders) { path -> files.write(path) { writeUtf8(text) } }

    private fun picked(name: String, bytes: ByteArray) = Picked("Rips", name) { path -> files.write(path) { write(bytes) } }

    /** Every file under KJB's folder, by its path there, with its text. */
    private fun held(text: Boolean = true): Map<String, String> = files.listRecursively(root).filter { files.metadata(it).isRegularFile }
        .associate { it.relativeTo(root).segments.joinToString("/") to if (text) files.read(it) { readUtf8() } else "" }

    @Test
    fun `an imported song named with a backslash gets a name without one and the same content key as on Android`() = runTest {
        val song = TagFixtures.edges().getValue("id3.mp3")

        val imported = source.importFiles(listOf(Picked("Rips", "AC\\DC.mp3", emptyList()) { path -> files.write(path) { write(song) } }))

        assertEquals(Imported(listOf(SongRef("kjb-docs:/AC_DC.mp3")), emptyList(), emptyList(), emptyList()), imported)
        assertEquals(listOf("AC_DC.mp3"), files.list(root).map { it.name })
        val payload = assertNotNull(PayloadHash.of(assertNotNull(source.fileOf(imported.songs.single()))))
        // PayloadHashTest's golden for the same file.
        assertEquals("audio:MP3:f768af51942150af3675725a10b50f186c48b19a5336688e29b3f14524c8ff12", ContentKeys().audio(payload.format, payload.sha256))
    }

    @Test
    fun `an import never overwrites a song already there`() = runTest {
        write("Tide Bell.mp3", bytes = 0)
        write("Tide Bell (2).mp3", bytes = 0)
        write("Paper Lantern.lrc", bytes = 0)

        val imported = source.importFiles(listOf(picked("Tide Bell.lrc"), picked("Tide Bell.mp3"), picked("Paper Lantern.mp3"), picked("Paper Lantern.lrc", from = "Words")))

        assertEquals(listOf("kjb-docs:/Tide Bell (3).mp3", "kjb-docs:/Paper Lantern.mp3"), imported.songs.map { it.path })
        assertEquals(
            mapOf("Tide Bell.mp3" to "", "Tide Bell (2).mp3" to "", "Tide Bell (3).mp3" to "Tide Bell.mp3", "Tide Bell (3).lrc" to "Tide Bell.lrc",
                "Paper Lantern.lrc" to "", "Paper Lantern.mp3" to "Paper Lantern.mp3"),
            held(),
        )
        assertEquals(listOf("Paper Lantern.lrc"), imported.failed)
    }

    @Test
    fun `two songs of one name in different folders are both imported each with its own lyrics`() = runTest {
        val imported = source.importFiles(listOf(picked("01.mp3", "bell", from = "A"), picked("01.lrc", "bell words", from = "A"), picked("01.mp3", "lantern", from = "B"), picked("01.LRC", "lantern words", from = "B")))

        assertEquals(2, imported.songs.size)
        assertEquals(mapOf("01.mp3" to "bell", "01.lrc" to "bell words", "01 (2).mp3" to "lantern", "01 (2).lrc" to "lantern words"), held())
    }

    @Test
    fun `a song picked again is already there and only gets the lyrics it lacks`() = runTest {
        val bell = listOf(picked("Tide?Bell.mp3", "bell"))
        source.importFiles(bell)

        assertEquals(Imported(emptyList(), listOf(SongRef("kjb-docs:/Tide_Bell.mp3")), emptyList(), emptyList()), source.importFiles(bell))
        assertEquals(mapOf("Tide_Bell.mp3" to "bell"), held())
        assertEquals(1, source.importFiles(bell + picked("Tide?Bell.lrc", "words")).lyrics)
        assertEquals(mapOf("Tide_Bell.mp3" to "bell", "Tide_Bell.lrc" to "words"), held())
        // Other lyrics for the same song: the ones here stay, and it says so.
        assertEquals(Imported(emptyList(), listOf(SongRef("kjb-docs:/Tide_Bell.mp3")), emptyList(), listOf("Tide?Bell.lrc")), source.importFiles(bell + picked("Tide?Bell.lrc", "new words")))
        assertEquals("words", held()["Tide_Bell.lrc"])

        // Another song of that name takes the next one, and is found there when it is picked again.
        val other = listOf(picked("Tide?Bell.mp3", "other"))
        assertEquals(listOf(SongRef("kjb-docs:/Tide_Bell (2).mp3")), source.importFiles(other).songs)
        assertEquals(listOf(SongRef("kjb-docs:/Tide_Bell (2).mp3")), source.importFiles(other).alreadyThere)
        assertEquals(3, held().size)
    }

    @Test
    fun `a song whose tags changed since it was imported is still already there`() = runTest {
        fun picked(tag: String) = listOf(Picked("Rips", "Tide Bell.mp3") { path -> files.write(path) { write(LyricsTagFixtures.mp3(LyricsTagFixtures.frame("USLT", LyricsTagFixtures.uslt(tag)))) } })
        source.importFiles(picked("Made-up line"))

        assertEquals(listOf(SongRef("kjb-docs:/Tide Bell.mp3")), source.importFiles(picked("Another made-up line")).alreadyThere)
        assertEquals(1, held(text = false).size)
    }

    /** What [marked] keeps, by where each file is. */
    private val origins = mutableMapOf<Path, String>()

    /** KJB's folder, where what [Picked.origin] says goes with a file. */
    private val marked = FolderSource(files, root, lanternTags, emptyFlow(), Dispatchers.Unconfined, move = { part, to ->
        assertTrue(part in origins, "in its place without where it came from")
        !files.exists(to) && files.atomicMove(part, to).let { origins.remove(part)?.let { origins[to] = it }; true }
    }, originOf = origins::get, keepOrigin = { path, origin -> origins[path] = origin })

    private var exports = 0

    /** A song another app writes with other bytes each time it is asked. */
    private fun exported(name: String, origin: String) = Picked(origin, name, origin = origin) { path -> files.write(path) { writeUtf8("$name ${exports++}") } }

    @Test
    fun `a song another app gives again with other bytes is already there and isn't asked for`() = runTest {
        val songs = listOf(exported("Wren - Tide Bell.m4a", "1 201000"), exported("Auk - Kite.m4a", "2 90000"))
        val here = listOf(SongRef("kjb-docs:/Wren - Tide Bell.m4a"), SongRef("kjb-docs:/Auk - Kite.m4a"))
        assertEquals(Imported(here, emptyList(), emptyList(), emptyList()), marked.importFiles(songs))

        assertEquals(Imported(emptyList(), here, emptyList(), emptyList()), marked.importFiles(songs))
        assertEquals(2, exports)

        // Renamed and put in a folder in Files, it is still that song; deleted there, it comes in again.
        val bell = root / "Harbour" / "Bell.m4a"
        files.createDirectories(root / "Harbour")
        files.atomicMove(root / "Wren - Tide Bell.m4a", bell)
        origins[bell] = origins.getValue(root / "Wren - Tide Bell.m4a").also { origins -= root / "Wren - Tide Bell.m4a" }
        files.delete(root / "Auk - Kite.m4a")
        origins -= root / "Auk - Kite.m4a"
        assertEquals(Imported(listOf(SongRef("kjb-docs:/Auk - Kite.m4a")), listOf(SongRef("kjb-docs:/Harbour/Bell.m4a")), emptyList(), emptyList()), marked.importFiles(songs))
        assertEquals(3, exports)
    }

    @Test
    fun `another song of the same name from the same app comes in beside it`() = runTest {
        marked.importFiles(listOf(exported("Wren - Tide Bell.m4a", "1 201000")))

        assertEquals(listOf(SongRef("kjb-docs:/Wren - Tide Bell (2).m4a")), marked.importFiles(listOf(exported("Wren - Tide Bell.m4a", "1 188000"))).songs)
        assertEquals(1, marked.importFiles(listOf(exported("Wren - Tide Bell.m4a", "1 188000"))).alreadyThere.size)
    }

    @Test
    fun `a song whose file here says nothing of where it came from is known by its audio`() = runTest {
        fun bell(text: String) = Picked("1", "Wren - Tide Bell.m4a", origin = "1 201000") { path -> files.write(path) { writeUtf8(text) } }
        source.importFiles(listOf(bell("bell")))

        assertEquals(listOf(SongRef("kjb-docs:/Wren - Tide Bell.m4a")), marked.importFiles(listOf(bell("bell"))).alreadyThere)
        assertEquals(listOf(SongRef("kjb-docs:/Wren - Tide Bell (2).m4a")), marked.importFiles(listOf(bell("other"))).songs)
    }

    @Test
    fun `a song another app cut in its place is no longer the one given again`() = runTest {
        val bell = listOf(exported("Wren - Tide Bell.m4a", "1 201000"))
        marked.importFiles(bell)
        files.write(root / "Wren - Tide Bell.m4a") { writeUtf8("cut") }

        val whole = listOf(SongRef("kjb-docs:/Wren - Tide Bell (2).m4a"))
        assertEquals(Imported(whole, emptyList(), emptyList(), emptyList()), marked.importFiles(bell))
        assertEquals(Imported(emptyList(), whole, emptyList(), emptyList()), marked.importFiles(bell))
    }

    @Test
    fun `a song given again is told of by the name the library lists whichever Unicode form its file has`() = runTest {
        val kite = listOf(exported("Auk - Kite.m4a", "2 90000"))
        marked.importFiles(kite)
        val moved = root / normalize("Été.m4a", NormalForm.NFD)
        files.atomicMove(root / "Auk - Kite.m4a", moved)
        origins[moved] = origins.getValue(root / "Auk - Kite.m4a").also { origins -= root / "Auk - Kite.m4a" }

        assertEquals(listOf(SongRef("kjb-docs:/" + normalize("Été.m4a", NormalForm.NFC))), marked.importFiles(kite).alreadyThere)
    }

    @Test
    fun `a song deleted while an import runs is not told of as already there`() = runTest {
        val bell = exported("Wren - Tide Bell.m4a", "1 201000")
        marked.importFiles(listOf(bell))
        val kite = Picked("2", "Auk - Kite.m4a", origin = "2 90000") { path ->
            files.delete(root / "Wren - Tide Bell.m4a")
            files.write(path) { writeUtf8("kite") }
        }

        assertEquals(Imported(listOf(SongRef("kjb-docs:/Auk - Kite.m4a"), SongRef("kjb-docs:/Wren - Tide Bell.m4a")), emptyList(), emptyList(), emptyList()), marked.importFiles(listOf(kite, bell)))
    }

    @Test
    fun `an import stopped while it looks where the songs here came from looks no further`() = runTest {
        write("Auk - Kite.m4a")
        write("Wren - Tide Bell.m4a")
        val stop = Job()
        val asked = mutableListOf<String>()
        val stopped = FolderSource(files, root, lanternTags, emptyFlow(), Dispatchers.Unconfined, originOf = { path -> asked += path.name; stop.cancel(); null })

        launch(stop + Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { stopped.importFiles(listOf(exported("Kit - Tin Roof.m4a", "3 90000"))) }.join()

        assertEquals(listOf("Auk - Kite.m4a"), asked)
        assertEquals(0, exports)
    }

    @Test
    fun `an import stopped while the folders are walked opens no other folder`() = runTest {
        write("Harbour/Auk - Kite.m4a")
        val stop = Job()
        val listed = mutableListOf<Path>()
        val walked = object : ForwardingFileSystem(files) {
            override fun list(dir: Path): List<Path> = super.list(dir).also { listed += dir; stop.cancel() }
        }
        val stopped = FolderSource(walked, root, lanternTags, emptyFlow(), Dispatchers.Unconfined)

        launch(stop + Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { stopped.importFiles(listOf(exported("Kit - Tin Roof.m4a", "3 90000"))) }.join()

        assertEquals(listOf(root), listed)
        assertEquals(0, exports)
    }

    @Test
    fun `an import stopped at a song already here goes to no other`() = runTest {
        val songs = listOf(exported("Wren - Tide Bell.m4a", "1 201000"), exported("Auk - Kite.m4a", "2 90000"))
        marked.importFiles(songs)
        val stop = Job()
        val told = mutableListOf<Int>()

        launch(stop + Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { marked.importFiles(songs) { done, _, _ -> told += done; stop.cancel() } }.join()

        assertEquals(listOf(0), told)
    }

    @Test
    fun `songs already here are told of as that also once the phone is full`() = runTest {
        val bell = exported("Wren - Tide Bell.m4a", "1 201000")
        marked.importFiles(listOf(bell))
        val full = Picked("2", "Auk - Kite.m4a", origin = "2 90000") { throw NoRoomException() }

        assertEquals(Imported(emptyList(), listOf(SongRef("kjb-docs:/Wren - Tide Bell.m4a")), emptyList(), emptyList(), noRoom = 1), marked.importFiles(listOf(full, bell)))
    }

    @Test
    fun `lyrics picked by themselves join the song already there`() = runTest {
        write("Tide Bell.mp3", bytes = 0)

        assertEquals(Imported(emptyList(), emptyList(), emptyList(), emptyList(), lyrics = 1), source.importFiles(listOf(picked("Tide Bell.lrc"))))
        assertEquals(mapOf("Tide Bell.mp3" to "", "Tide Bell.lrc" to "Tide Bell.lrc"), held())
    }

    @Test
    fun `a song keeps its name when only its lyrics are there already`() = runTest {
        source.importFiles(listOf(picked("Tide Bell.lrc")))

        val imported = source.importFiles(listOf(picked("Tide Bell.mp3"), picked("Tide Bell.lrc")))

        assertEquals(Imported(listOf(SongRef("kjb-docs:/Tide Bell.mp3")), emptyList(), emptyList(), emptyList()), imported)
        assertEquals(setOf("Tide Bell.mp3", "Tide Bell.lrc"), held().keys)
    }

    @Test
    fun `a folder import keeps its subfolders`() = runTest {
        val imported = source.importFiles(listOf(
            picked("Tide Bell.mp3", folders = listOf("Wren"), from = "Wren"),
            picked("01.flac", folders = listOf("Wren", "Glass\\Harbour: Live"), from = "Wren/Glass"),
            picked("cover.jpg", folders = listOf("Wren"), from = "Wren"),
            picked("Night Ferry.opus", folders = listOf("Wren"), from = "Wren"),
        ))

        assertEquals(Imported(listOf(SongRef("kjb-docs:/Wren/Tide Bell.mp3"), SongRef("kjb-docs:/Wren/Glass_Harbour_ Live/01.flac")), emptyList(), listOf("Night Ferry.opus"), emptyList()), imported)
        assertEquals(listOf("Wren/", "Wren/Glass_Harbour_ Live/"), songs().map { it.folder }.sorted())
    }

    @Test
    fun `a folder named as the one KJB's scan skips is imported under another name so its songs are listed`() = runTest {
        val imported = source.importFiles(listOf(picked("Tide Bell.mp3", folders = listOf("application support")), picked("01.mp3", folders = listOf("Music", "Application Support"))))

        assertEquals(listOf("kjb-docs:/application support (2)/Tide Bell.mp3", "kjb-docs:/Music/Application Support/01.mp3"), imported.songs.map { it.path })
        assertEquals(imported.songs.map { it.path }.sorted(), songs().map { it.path }.sorted())
    }

    @Test
    fun `a song that cannot be copied is told of and leaves nothing behind and the others are imported`() = runTest {
        var part: Path? = null
        val cut = Picked("Rips", "Tide Bell.mp3") { path ->
            part = path
            files.write(path) { writeUtf8("half") }
            throw IOException("no room")
        }

        val imported = source.importFiles(listOf(cut, picked("Tide Bell.lrc"), picked("notes.pdf"), picked("Paper Lantern.mp3")))

        assertEquals(Imported(listOf(SongRef("kjb-docs:/Paper Lantern.mp3")), emptyList(), listOf("notes.pdf"), listOf("Tide Bell.mp3", "Tide Bell.lrc")), imported)
        assertEquals(mapOf("Paper Lantern.mp3" to "Paper Lantern.mp3"), held())
        assertFalse(files.exists(assertNotNull(part)))
    }

    @Test
    fun `a song file with nothing in it is told of and not put in and the others are imported`() = runTest {
        val imported = source.importFiles(listOf(picked("Kite.mp3"), picked("Tide Bell.mp3", ""), picked("Tide Bell.lrc"), picked("Paper Lantern.mp3")))

        assertEquals(Imported(listOf(SongRef("kjb-docs:/Kite.mp3"), SongRef("kjb-docs:/Paper Lantern.mp3")), emptyList(), emptyList(), listOf("Tide Bell.mp3", "Tide Bell.lrc")), imported)
        assertEquals(mapOf("Kite.mp3" to "Kite.mp3", "Paper Lantern.mp3" to "Paper Lantern.mp3"), held())
    }

    @Test
    fun `an import ends at the first song with no room and counts those it left out`() = runTest {
        val asked = mutableListOf<String>()
        fun full(name: String) = Picked("Rips", name) { path ->
            asked += name
            files.write(path) { writeUtf8("half") }
            throw NoRoomException()
        }

        val imported = source.importFiles(listOf(picked("Paper Lantern.mp3"), full("Tide Bell.mp3"), picked("Tide Bell.lrc"), full("Glass Harbour.flac"), picked("Kite.mp3"), picked("notes.pdf")))

        assertEquals(Imported(listOf(SongRef("kjb-docs:/Paper Lantern.mp3")), emptyList(), listOf("notes.pdf"), emptyList(), noRoom = 3), imported)
        assertEquals(listOf("Tide Bell.mp3"), asked)
        assertEquals(mapOf("Paper Lantern.mp3" to "Paper Lantern.mp3"), held())

        // Room for a song but not for its lyrics: they come in together, once there is.
        assertEquals(Imported(emptyList(), emptyList(), emptyList(), emptyList(), noRoom = 2), source.importFiles(listOf(picked("Wren.mp3"), full("Wren.lrc"), picked("Kite.mp3"))))
        assertEquals(mapOf("Paper Lantern.mp3" to "Paper Lantern.mp3"), held())
    }

    @Test
    fun `an import tells how far it is and a cancelled one has told what came in`() = runTest {
        val told = mutableListOf<Triple<Int, Int, Imported>>()
        val lantern = SongRef("kjb-docs:/Paper Lantern.mp3")
        val songs = listOf(picked("Paper Lantern.mp3"), picked("Paper Lantern.lrc"), picked("Tide Bell.mp3"), picked("notes.pdf"))

        val whole = source.importFiles(songs) { done, of, soFar -> told += Triple(done, of, soFar) }

        val none = Imported(emptyList(), emptyList(), listOf("notes.pdf"), emptyList())
        assertEquals(listOf(Triple(0, 2, none), Triple(1, 2, none.copy(songs = listOf(lantern))), Triple(2, 2, whole)), told)

        told.clear()
        val stopped = launch {
            val stop = Picked("Rips", "Kite.mp3") { path ->
                files.write(path) { writeUtf8("half") }
                awaitCancellation()
            }
            source.importFiles(listOf(picked("Glass Harbour.mp3"), stop, picked("Wren.mp3"))) { done, of, soFar ->
                told += Triple(done, of, soFar)
            }
        }
        while (told.size < 2) yield()
        stopped.cancelAndJoin()
        assertEquals(Triple(1, 3, Imported(listOf(SongRef("kjb-docs:/Glass Harbour.mp3")), emptyList(), emptyList(), emptyList())), told.last())
        assertEquals(setOf("Paper Lantern.mp3", "Paper Lantern.lrc", "Tide Bell.mp3", "Glass Harbour.mp3"), held().keys)
    }

    @Test
    fun `an imported song is the one the library lists whichever Unicode form its names came in`() = runTest {
        fun form(text: String, form: NormalForm) = normalize(text, form)
        val imported = source.importFiles(listOf(
            picked(form("Été.mp3", NormalForm.NFD), folders = listOf(form("Dérive", NormalForm.NFD))),
            picked(form("Été.lrc", NormalForm.NFC), folders = listOf(form("Dérive", NormalForm.NFC))),
        ))

        assertEquals(listOf(form("kjb-docs:/Dérive/Été.mp3", NormalForm.NFC)), imported.songs.map { it.path })
        assertEquals(songs().map { it.ref.path }, imported.songs.map { it.path })
        assertEquals(setOf("mp3", "lrc").map { form("Dérive/Été.$it", NormalForm.NFC) }.toSet(), held().keys)
    }

    @Test
    fun `an imported name is one both phones can have`() = runTest {
        val long = "\uD83C\uDFB5".repeat(100)
        val imported = source.importFiles(listOf(picked(" Live? .MP3"), picked("...mp3"), picked("a\u0007b.m4a"), picked("$long.mp3")))

        assertEquals(listOf("kjb-docs:/Live_.mp3", "kjb-docs:/Song.mp3", "kjb-docs:/a_b.m4a", "kjb-docs:/${"\uD83C\uDFB5".repeat(50)}.mp3"), imported.songs.map { it.path })
    }

    @Test
    fun `two songs whose names differ only in the type's capitals are both imported`() = runTest {
        val two = listOf(picked("01.mp3", "bell"), picked("01.MP3", "lantern"), picked("01.lrc", "bell words"))
        val imported = source.importFiles(two)

        assertEquals(Imported(listOf(SongRef("kjb-docs:/01.mp3"), SongRef("kjb-docs:/01 (2).mp3")), emptyList(), emptyList(), emptyList()), imported)
        assertEquals(mapOf("01.mp3" to "bell", "01.lrc" to "bell words", "01 (2).mp3" to "lantern"), held())
        assertEquals(imported.songs, source.importFiles(two).alreadyThere)
        assertEquals(3, held().size)
    }

    @Test
    fun `a second import takes its turn while the first puts a song in its place`() = runTest {
        // Another song of that name, then the same one.
        for ((text, expected) in listOf("lantern" to Imported(listOf(SongRef("kjb-docs:/Tide Bell (2).mp3")), emptyList(), emptyList(), emptyList()), "bell" to Imported(emptyList(), listOf(SongRef("kjb-docs:/Tide Bell.mp3")), emptyList(), emptyList()))) {
            lateinit var source: FolderSource
            var second: Deferred<Imported>? = null
            var started = false
            source = moving { part, to ->
                // Between the first import's look at the name and its move, the second goes on as far as it can.
                if (!started) {
                    started = true
                    second = async(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { source.importFiles(listOf(picked("Tide Bell.mp3", text))) }
                }
                !files.exists(to) && files.atomicMove(part, to).let { true }
            }

            assertEquals(Imported(listOf(SongRef("kjb-docs:/Tide Bell.mp3")), emptyList(), emptyList(), emptyList()), source.importFiles(listOf(picked("Tide Bell.mp3", "bell"))), text)
            assertEquals(expected, second?.await(), text)
            assertEquals(1 + expected.songs.size, held().size, text)
            held().keys.forEach { files.delete(root / it) }
        }
    }

    @Test
    fun `an import whose copy hangs holds up no other`() = runTest {
        var part: Path? = null
        val hanging = launch(Dispatchers.Unconfined) {
            source.importFiles(listOf(Picked("iCloud", "Paper Lantern.mp3") { path -> part = path; files.write(path) { writeUtf8("half") }; awaitCancellation() }))
        }

        assertEquals(listOf(SongRef("kjb-docs:/Tide Bell.mp3")), withTimeoutOrNull(1.minutes) { source.importFiles(listOf(picked("Tide Bell.mp3"))) }?.songs)
        hanging.cancelAndJoin()
        assertEquals(setOf("Tide Bell.mp3"), held().keys)
        assertFalse(files.exists(assertNotNull(part)))
    }

    @Test
    fun `an import stopped while it waits for its turn puts nothing in and leaves nothing behind`() = runTest {
        lateinit var source: FolderSource
        var part: Path? = null
        var second: Job? = null
        source = moving { from, to ->
            if (part == null) {
                second = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
                    source.importFiles(listOf(Picked("Rips", "Paper Lantern.mp3") { path -> part = path; files.write(path) { writeUtf8("lantern") } }))
                }.also { it.cancel() }
            }
            files.atomicMove(from, to).let { true }
        }

        source.importFiles(listOf(picked("Tide Bell.mp3")))
        second?.join()

        assertEquals(setOf("Tide Bell.mp3"), held().keys)
        assertFalse(files.exists(assertNotNull(part)))
    }

    /** KJB's folder, a copy put in its place by [move]. */
    private fun moving(move: (Path, Path) -> Boolean) = FolderSource(files, root, lanternTags, emptyFlow(), Dispatchers.Unconfined, move)

    @Test
    fun `an import killed as a song is put in its place leaves no empty song and can be done again`() = runTest {
        class Killed : Error()

        assertFailsWith<Killed> { moving { _, _ -> throw Killed() }.importFiles(listOf(picked("Paper Lantern.mp3"))) }

        assertEquals(emptyMap(), held())
        assertEquals(listOf(SongRef("kjb-docs:/Paper Lantern.mp3")), source.importFiles(listOf(picked("Paper Lantern.mp3"))).songs)
    }

    @Test
    fun `a look at the folder while a song is put in its place sees no song yet`() = runTest {
        var seen: List<Song>? = null

        moving { part, to -> seen = songs(); files.atomicMove(part, to).let { true } }.importFiles(listOf(picked("Paper Lantern.mp3")))

        assertEquals(emptyList(), seen)
        assertEquals(listOf("Paper Lantern"), songs().map { it.title })
    }

    @Test
    fun `a name another app takes at the last moment is left to it and the song takes the next one with its lyrics`() = runTest {
        var taken = false
        val taking = moving { part, to ->
            if (taken) files.atomicMove(part, to) else files.write(to) { writeUtf8("other") }
            taken.also { taken = true }
        }

        val imported = taking.importFiles(listOf(picked("Tide Bell.mp3", "bell"), picked("Tide Bell.lrc", "words")))

        assertEquals(Imported(listOf(SongRef("kjb-docs:/Tide Bell (2).mp3")), emptyList(), emptyList(), emptyList()), imported)
        assertEquals(mapOf("Tide Bell.mp3" to "other", "Tide Bell (2).mp3" to "bell", "Tide Bell (2).lrc" to "words"), held())
    }

    @Test
    fun `a song that cannot be put in its place is told of and leaves nothing behind and the others are imported`() = runTest {
        val parts = mutableListOf<Path>()
        val full = moving { part, to ->
            parts += part
            if (to.name.startsWith("Tide Bell")) throw IOException("made-up")
            files.atomicMove(part, to).let { true }
        }

        val imported = full.importFiles(listOf(picked("Tide Bell.mp3"), picked("Tide Bell.lrc"), picked("Paper Lantern.mp3")))

        assertEquals(Imported(listOf(SongRef("kjb-docs:/Paper Lantern.mp3")), emptyList(), emptyList(), listOf("Tide Bell.mp3", "Tide Bell.lrc")), imported)
        assertEquals(setOf("Paper Lantern.mp3"), held().keys)
        assertEquals(emptyList(), parts.filter(files::exists))
    }

    @Test
    fun `an import stopped as a song is put in its place still gives the song its lyrics`() = runTest {
        val stopping = launch {
            val job = checkNotNull(currentCoroutineContext()[Job])
            // The song is in, its lyrics are not yet.
            moving { part, to -> files.atomicMove(part, to).let { true }.also { job.cancel() } }
                .importFiles(listOf(picked("Tide Bell.mp3"), picked("Tide Bell.lrc"), picked("Paper Lantern.mp3")))
        }
        stopping.join()

        assertEquals(setOf("Tide Bell.mp3", "Tide Bell.lrc"), held().keys)
    }

    @Test
    fun `an import stopped between a song and its lyrics puts neither in`() = runTest {
        var part: Path? = null
        val stopping = launch {
            source.importFiles(listOf(
                Picked("Rips", "Tide Bell.mp3") { path -> part = path; files.write(path) { writeUtf8("bell") }; currentCoroutineContext().cancel() },
                Picked("Rips", "Tide Bell.lrc") { error("copied after the import was stopped") },
            ))
        }
        stopping.join()

        assertEquals(emptyMap(), held())
        assertFalse(files.exists(assertNotNull(part)))
    }

    @Test
    fun `lyrics that cannot be copied are told of and their song is imported`() = runTest {
        val imported = source.importFiles(listOf(Picked("Rips", "Tide Bell.lrc") { throw IOException("made-up") }, picked("Tide Bell.mp3")))

        assertEquals(Imported(listOf(SongRef("kjb-docs:/Tide Bell.mp3")), emptyList(), emptyList(), listOf("Tide Bell.lrc")), imported)
        assertEquals(setOf("Tide Bell.mp3"), held().keys)
    }

    @Test
    fun `a song that cannot be copied leaves the other of its name in with the lyrics`() = runTest {
        val imported = source.importFiles(listOf(Picked("Rips", "01.flac") { throw IOException("made-up") }, picked("01.mp3", "bell"), picked("01.lrc", "words")))

        assertEquals(Imported(listOf(SongRef("kjb-docs:/01.mp3")), emptyList(), emptyList(), listOf("01.flac")), imported)
        assertEquals(mapOf("01.mp3" to "bell", "01.lrc" to "words"), held())
    }

    @Test
    fun `a copy that cannot be cleared away does not end the import`() = runTest {
        val disk = object : ForwardingFileSystem(files) {
            override fun delete(path: Path, mustExist: Boolean) = throw IOException("made-up")
        }

        val imported = FolderSource(disk, root, lanternTags, emptyFlow(), Dispatchers.Unconfined).importFiles(listOf(picked("Tide Bell.mp3"), picked("Paper Lantern.mp3")))

        assertEquals(listOf(SongRef("kjb-docs:/Tide Bell.mp3"), SongRef("kjb-docs:/Paper Lantern.mp3")), imported.songs)
    }

    @Test
    fun `a song put in by hand with its type in capitals is already there`() = runTest {
        for (type in listOf("MP3", "Mp3", "mP3")) {
            files.write(root / "Tide Bell.$type") { writeUtf8("bell") }

            assertEquals(1, source.importFiles(listOf(picked("Tide Bell.mp3", "bell"))).alreadyThere.size, type)
            assertEquals(listOf("bell"), held().values.toList(), type)
            files.delete(root / "Tide Bell.$type")
        }
    }

    @Test
    fun `lyrics put in by hand with their type in capitals are the song's`() = runTest {
        for (type in listOf("LRC", "Lrc")) {
            files.write(root / "Tide Bell.$type") { writeUtf8("words") }

            assertEquals(Imported(listOf(SongRef("kjb-docs:/Tide Bell.mp3")), emptyList(), emptyList(), emptyList()), source.importFiles(listOf(picked("Tide Bell.mp3"), picked("Tide Bell.lrc", "words"))), type)
            assertEquals(listOf("Tide Bell.lrc"), source.importFiles(listOf(picked("Tide Bell.mp3"), picked("Tide Bell.lrc", "new words"))).failed, type)
            assertEquals(listOf("Tide Bell.mp3", "words"), held().values.sorted(), type)
            // Another song of that name comes in under the next one, with its own.
            assertEquals(listOf(SongRef("kjb-docs:/Tide Bell (2).flac")), source.importFiles(listOf(picked("Tide Bell.flac"), picked("Tide Bell.lrc", "new words"))).songs, type)
            assertEquals("new words", held()["Tide Bell (2).lrc"], type)
            held().keys.forEach { files.delete(root / it) }
        }
    }

    @Test
    fun `a WAV and an AIFF and an AAC whose tags changed since they were imported are still already there`() = runTest {
        val songs = listOf<Triple<String, ByteArray, ByteArray>>(
            Triple("Tide Bell.wav", TagFixtures.wav("Tide Bell"), TagFixtures.wav("Tide Bell of Auk")),
            Triple("Tin Roof.aiff", TagFixtures.aiff("Tin Roof"), TagFixtures.aiff("Tin Roof of Auk")),
            Triple("Paper Lantern.aif", TagFixtures.aiff("Paper Lantern"), TagFixtures.aiff("Paper Lantern of Auk")),
            Triple("Glass Harbour.aac", TagFixtures.aac("Glass Harbour"), TagFixtures.aac("Glass Harbour of Auk")),
        )
        source.importFiles(songs.map { (name, bytes) -> picked(name, bytes) })

        assertEquals(songs.map { (name) -> SongRef("kjb-docs:/$name") }, source.importFiles(songs.map { (name, _, retagged) -> picked(name, retagged) }).alreadyThere)
        assertEquals(songs.map { it.first }.toSet(), held(text = false).keys)
        assertEquals(listOf(SongRef("kjb-docs:/Tide Bell (2).wav")), source.importFiles(listOf(picked("Tide Bell.wav", TagFixtures.wav(rate = 48_000)))).songs)
    }

    @Test
    fun `two recordings whose header was never finished are two songs`() = runTest {
        fun recordings(seed: Int) = listOf("Hall.wav" to TagFixtures.wav(audio = ByteArray(0)), "Porch.aiff" to TagFixtures.aiff(audio = ByteArray(0)))
            .map { (name, header) -> picked(name, header + Random(seed).nextBytes(500)) }
        source.importFiles(recordings(1))

        assertEquals(listOf(SongRef("kjb-docs:/Hall (2).wav"), SongRef("kjb-docs:/Porch (2).aiff")), source.importFiles(recordings(2)).songs)
        assertEquals(2, source.importFiles(recordings(1)).alreadyThere.size)
    }

    /** Known by its audio, by its sound, and by every byte: the three ways a song is read. */
    private val kinds = listOf("Tide Bell.mp3" to TagFixtures.mp3(), "Tin Roof.wav" to TagFixtures.wav(), "Kite.mp3" to ByteArray(200_000))

    /** KJB's folder, where [opened] hears of each file opened to be read and [read] gives what is read of one taken whole. */
    private fun reading(opened: (Path) -> Unit, read: (Source) -> Source = { it }) = FolderSource(
        object : ForwardingFileSystem(files) {
            override fun source(file: Path): Source = read(super.source(file)).also { opened(file) }

            override fun openReadOnly(file: Path): FileHandle = super.openReadOnly(file).also { opened(file) }
        },
        root, lanternTags, emptyFlow(), Dispatchers.Unconfined,
    )

    @Test
    fun `a song already there is read once and so is the one picked`() = runTest {
        val read = mutableListOf<String>()
        val source = reading({ read += it.name })
        // The last is opened once more, to look for audio it hasn't.
        for ((kind, opens) in kinds.zip(listOf(1, 1, 2))) {
            val (name, bytes) = kind
            source.importFiles(listOf(picked(name, bytes)))
            read.clear()

            assertEquals(1, source.importFiles(listOf(picked(name, bytes))).alreadyThere.size, name)
            assertEquals(listOf(opens, opens), read.groupingBy { it }.eachCount().values.toList(), "$name: $read")
        }
    }

    @Test
    fun `an import that reads a song already there holds up no other`() = runTest {
        for ((name, bytes) in kinds) {
            source.importFiles(listOf(picked(name, bytes)))
            lateinit var reading: FolderSource
            val others = mutableListOf<Job>()
            val done = mutableListOf<Boolean>()
            reading = reading({ path ->
                if (path.name == name) {
                    val other = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { reading.importFiles(listOf(picked("Paper Lantern ${others.size} $name"))) }
                    others += other
                    done += other.isCompleted
                }
            })

            assertEquals(1, reading.importFiles(listOf(picked(name, bytes))).alreadyThere.size, name)
            others.forEach { it.join() }

            assertEquals(setOf(true), done.toSet(), name)
            assertEquals(others.indices.map { "Paper Lantern $it $name" }.toSet(), held(text = false).keys.filter { it.startsWith("Paper") && it.endsWith(name) }.toSet())
        }
    }

    @Test
    fun `an import stopped while it reads a song already there reads no further and leaves nothing behind`() = runTest {
        for ((name, bytes) in kinds) {
            source.importFiles(listOf(picked(name, bytes)))
            val stop = Job()
            val opened = mutableListOf<String>()
            var reads = 0
            var part: Path? = null
            // Stopped as the song here is opened to be known, or, known by every byte, at its first piece.
            val stopped = reading({ path -> opened += path.name; if (name != "Kite.mp3") stop.cancel() }) { whole ->
                object : ForwardingSource(whole) {
                    override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, byteCount).also { reads++; stop.cancel() }
                }
            }

            launch(stop + Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
                stopped.importFiles(listOf(Picked("Rips", name) { path -> part = path; files.write(path) { write(bytes) } }))
            }.join()

            assertEquals(setOf(name), opened.toSet())
            assertEquals(if (name == "Kite.mp3") 1 else 0, reads, name)
            assertEquals(listOf(name), held(text = false).keys.filter { it.startsWith(name.substringBefore('.')) })
            assertFalse(files.exists(assertNotNull(part)))
        }
    }

    @Test
    fun `an audiobook whose tags changed since it was imported is still already there`() = runTest {
        fun book(tags: String) = listOf(Picked("Books", "Lantern Keeper.m4b") { path -> files.write(path) { write(TagFixtures.m4a(tags.encodeToByteArray())) } })
        source.importFiles(book("Lantern Keeper"))

        assertEquals(listOf(SongRef("kjb-docs:/Lantern Keeper.m4b")), source.importFiles(book("The Lantern Keeper of Auk")).alreadyThere)
        assertEquals(1, held(text = false).size)
    }
}
