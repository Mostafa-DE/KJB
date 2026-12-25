package app.lyrify.library

import app.lyrify.NormalForm
import app.lyrify.normalize
import app.lyrify.settings.Settings
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import okio.FileMetadata
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
