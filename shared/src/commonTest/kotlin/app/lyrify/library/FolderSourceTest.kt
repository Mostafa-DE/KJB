package app.lyrify.library

import kotlinx.coroutines.flow.emptyFlow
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

/** The iPhone's library: the songs in KJB's folder, as LibraryReader lists MediaStore's on Android. */
class FolderSourceTest {
    private val files = FileSystem.SYSTEM
    private val root = (FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-folder-${Random.nextLong().toULong()}").also { files.createDirectories(it) }

    private var tagReads = 0

    private val lanternTags = TagReader { path, song ->
        tagReads++
        when (path.name) {
            "01 Paper Lantern.mp3" -> song.copy(title = "Paper Lantern", artist = "Wren", album = "Harbour Glass", albumArtist = "Wren", durationMs = 201_000, track = 1, disc = 1, year = 2024, genre = "Folk")
            "Blank Take.mp3" -> song.copy(title = "  ", artist = "Rook")
            else -> song
        }
    }

    private val source = FolderSource(files, root, lanternTags, emptyFlow())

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
    fun `an ogg file is listed as not playable`() {
        val ogg = write("Music/Tide Bell.ogg")
        val opus = write("Music/Kit Tin Roof.opus")
        write("Music/Paper Lantern.m4a")

        assertEquals(listOf(opus.toString(), ogg.toString()), source.notPlayable().sorted())
        assertEquals(listOf("Paper Lantern"), songs().map { it.title })
        val paths = listOf("kjb-docs:/Music/Tide Bell.ogg", "kjb-docs:/Kit Tin Roof.OPUS", "kjb-docs:/Paper Lantern.m4a", "kjb-docs:/opus", "/storage/emulated/0/Music/Tide Bell.ogg")
        assertEquals(listOf(true, true, false, false, false), paths.map { FolderSource.notPlayable(it) })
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

            // ForwardingFileSystem hands the whole walk to its delegate; walk through this listing, as FileSystem's own default does.
            override fun listRecursively(dir: Path, followSymlinks: Boolean): Sequence<Path> = sequence {
                for (child in list(dir)) {
                    yield(child)
                    if (metadataOrNull(child)?.isDirectory == true) yieldAll(listRecursively(child, followSymlinks))
                }
            }
        }
        val lockedSource = FolderSource(locked, root, lanternTags, emptyFlow())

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
            val after = FolderSource(files, moved, lanternTags, emptyFlow())

            assertEquals("Paper Lantern", assertNotNull(SongResolver(assertIs<SongsRead.Songs>(after.read()).songs).find(kept)).title)
            assertEquals(moved / "Music/Harbour Glass/01 Paper Lantern.mp3", after.fileOf(kept))
            assertNull(after.fileOf(SongRef("kjb-docs:/../Tide Bell.mp3")))
            assertNull(after.fileOf(SongRef("/storage/emulated/0/Music/Tide Bell.mp3")))
        } finally {
            files.deleteRecursively(moved)
        }
    }

    @Test
    fun `a ref that leads out of KJB's folder finds no file and deletes nothing`() {
        val outside = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "kjb-outside-${Random.nextLong().toULong()}"
        val bell = (outside / "Tide Bell.mp3").also { files.createDirectories(outside); files.write(it) { write(ByteArray(3)) } }
        files.createSymlink(root / "Linked", outside)
        try {
            for (path in listOf("kjb-docs:/$bell", "kjb-docs:/../${outside.name}/Tide Bell.mp3", "kjb-docs:/Linked/Tide Bell.mp3", bell.toString(), "kjb-docs:/", "kjb-docs:/./Tide Bell.mp3")) {
                assertNull(source.fileOf(SongRef(path)), path)
                source.fileOf(SongRef(path))?.let(files::delete)
                assertTrue(files.exists(bell), path)
            }
        } finally {
            files.deleteRecursively(outside)
        }
    }
}
