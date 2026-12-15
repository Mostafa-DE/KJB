package app.lyrify.books

import app.lyrify.backup.BackupFixtures
import app.lyrify.backup.BackupSnapshot
import app.lyrify.backup.MemoryStores
import app.lyrify.backup.RestorePlan
import app.lyrify.backup.Section
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.SongRef
import app.lyrify.library.VOLUME
import app.lyrify.player.SongState
import app.lyrify.player.Speed
import app.lyrify.player.followLibrary
import app.lyrify.player.marksOf
import app.lyrify.settings.Settings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** What BookReplayTest found beyond the council's four blockers, one row each, through the real callers. */
class BookReplayFindingsTest : BookMergeRows() {
    @Test
    fun `MK4 an SD card taken out loses no bookmark of a book never played`() {
        val card = disc(1).map { it.copy(ref = SongRef(it.path.replace(VOLUME, "/storage/AAAA-1111/"), it.ref.mediaStoreId)) }
        val other = disc(1, book = "Harbour Steps")
        val (songs, mark) = SongState().withBookmark(card[2].ref, 60_000, "Quote")!!
        val out = songs.followLibrary(LibraryState.Ready(lib(other)), BookState())
        assertEquals(listOf(mark), out.bookmarksOf(card[2].path))
        val back = lib(card + other)
        val book = back.bookOf(card[0].path)!!
        assertEquals(listOf(card[2].path to 60_000L), out.followLibrary(LibraryState.Ready(back), BookState()).marksOf(card[0].path, book, back).map { it.song.path to it.mark.positionMs })
    }

    @Test
    fun `I6 a v460 split file's chapters, backed up and restored, read back from books json as restored`() {
        val library = Library.of(Books460.library, Settings(), BookMarks())
        val state = checkNotNull(BooksJson.decode(Books460.json)).settled(library)
        val orchard = library.books.first { it.parts.singleOrNull()?.path?.endsWith("Quiet Orchard.mp3") == true }
        val written = state.withChapters(orchard, chaptersStamp(orchard.parts.single()), listOf(Chapter(0, 1_000, "One")), library, 1)
        val bytes = BackupFixtures.zip(BackupSnapshot(books = written), library.all)
        val stores = MemoryStores()
        runBlocking { RestorePlan(BackupFixtures.contents(bytes), library.all).apply(setOf(Section.BOOKS), stores, newId = { "u" }) }
        assertEquals(stores.books, BooksJson.decode(BooksJson.encode(stores.books)))
    }

    @Test
    fun `W7 H1 a speed write on one half of a v460 split while the other half's file is away leaves that half its own speed`() {
        val library = Library.of(Books460.library, Settings(), BookMarks())
        val orchard = library.bookOf(Books460.orchard.path)!!
        val set = checkNotNull(BooksJson.decode(Books460.json)).settled(library).withSpeed(orchard, Speed(2f), 100, library)
        val away = Library.of(Books460.library - Books460.orchard, Settings(), BookMarks())
        val tales = set.settled(away).withSpeed(away.bookOf(Books460.tales.path)!!, Speed(1.5f), 200, away)
        assertEquals(Speed(2f), tales.settled(library).readOf(orchard, library).speed)
    }
}
