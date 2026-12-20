package app.lyrify.library

import kotlinx.coroutines.flow.emptyFlow
import okio.FileSystem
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
                    ref = SongRef(intro.toString()),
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
                    ref = SongRef(lantern.toString()),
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
        assertEquals(0, tagReads)
    }

    @Test
    fun `an m4b and a song in an Audiobooks folder are books`() {
        write("Rips/Lantern Keeper.m4b")
        write("Audiobooks/Night Ferry/01.mp3")
        write("Music/Tide Bell.mp3")

        assertEquals(
            listOf("Audiobooks/Night Ferry/01.mp3" to true, "Music/Tide Bell.mp3" to false, "Rips/Lantern Keeper.m4b" to true),
            songs().map { it.path.removePrefix("$root/") to it.isAudiobook },
        )
        assertEquals("audio/mp4", songs().last().mimeType)
    }

    @Test
    fun `an ogg file is listed as not playable`() {
        val ogg = write("Music/Tide Bell.ogg")
        val opus = write("Music/Kit Tin Roof.opus")
        write("Music/Paper Lantern.m4a")

        assertEquals(listOf(opus.toString(), ogg.toString()), source.notPlayable().sorted())
        assertEquals(listOf("Paper Lantern"), songs().map { it.title })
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

        assertEquals(listOf("Paper Lantern"), songs().map { it.title })
        assertEquals(emptyList(), source.notPlayable())
        assertEquals(before, source.stamp())
    }

    @Test
    fun `a file the tag reader cannot read lists by its file name with no tags`() {
        val roof = write("Kit - Tin Roof.flac")
        val blank = write("Blank Take.mp3")
        val file = files.metadata(roof)

        assertEquals(
            listOf(
                Song(
                    ref = SongRef(roof.toString()),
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
            songs().filter { it.path == roof.toString() },
        )
        assertEquals(listOf("Blank Take" to "Rook"), songs().filter { it.path == blank.toString() }.map { it.title to it.artist })
    }

    @Test
    fun `a folder that cannot be listed reads as unavailable with no stamp`() {
        files.deleteRecursively(root)

        val read = assertIs<SongsRead.Unavailable>(source.read())
        assertFalse(root.name in read.cause || "/" in read.cause)
        assertNull(source.stamp())
        assertEquals(emptyList(), source.notPlayable())
    }
}
