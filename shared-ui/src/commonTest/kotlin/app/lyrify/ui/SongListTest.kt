package app.lyrify.ui

import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.settings.Settings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone

/** The lyrics list's sections on every platform; :app's SongFilterTest holds more of them, and its search and counts, on Android. */
class SongListTest {
    private val ledger = listOf(
        song("Morning Tide", "2026-12-24T11:00:00+01:00"),
        // Still the 23rd in UTC.
        song("Late Bloom", "2026-12-24T00:10:00+01:00"),
        song("Ember Postcards", "2026-12-23T23:50:00+01:00"),
        song("Quiet Engines", "2026-12-18T00:00:00+01:00"),
        song("4 Walls", "2026-12-17T23:59:00+01:00"),
        song("\u00C9choes", "2026-11-24T12:00:00+01:00"),
    ).fold(LedgerState(), LedgerState::put)

    private fun song(title: String, at: String) =
        LedgerEntry("/$title.mp3", title, "Wren", durationMs = 200_000, status = LyricsStatus.SYNCED, updatedAt = Instant.parse(at).toEpochMilliseconds())

    private fun sections(sort: SongSort) =
        songList(ledger, SongQuery(sort = sort), Instant.parse("2026-12-24T12:00:00+01:00").toEpochMilliseconds(), TimeZone.of("Europe/Berlin"))
            .sections.map { section -> section.section to section.songs.map { it.title } }

    @Test
    fun recentFirstGroupsByThePhonesDays() {
        assertEquals(
            listOf(
                Section.Today to listOf("Morning Tide", "Late Bloom"),
                Section.Yesterday to listOf("Ember Postcards"),
                Section.ThisWeek to listOf("Quiet Engines"),
                Section.Earlier to listOf("4 Walls", "\u00C9choes"),
            ),
            sections(SongSort.RECENT),
        )
    }

    @Test
    fun titleOrderGroupsByLetterAccentsAside() {
        assertEquals(
            listOf(
                Section.Letter("#") to listOf("4 Walls"),
                Section.Letter("E") to listOf("\u00C9choes", "Ember Postcards"),
                Section.Letter("L") to listOf("Late Bloom"),
                Section.Letter("M") to listOf("Morning Tide"),
                Section.Letter("Q") to listOf("Quiet Engines"),
            ),
            sections(SongSort.TITLE),
        )
    }

    @Test
    fun aLibraryStillBeingReadIsNotAnEmptyOneToTheSongPicker() = runTest {
        assertFalse(librarySongs(LibraryState.Loading).readable)
        assertTrue(librarySongs(LibraryState.Ready(Library.of(emptyList(), Settings()))).readable)
    }

    @Test
    fun aLibrarysListForTheSongPickerIsNotMadeOnTheThreadThatAsks() = runTest {
        val library = LibraryState.Ready(Library.of(List(2_000) { inLibrary("Tide $it") }, Settings()))
        // One try may find a list ready before its caller waits, when the caller's thread is held up just then; never all.
        val wentOn = List(5) {
            val list = async(start = CoroutineStart.UNDISPATCHED) { librarySongs(library) }
            (!list.isCompleted).also { assertEquals(2_000, list.await().entries.size) }
        }
        assertTrue(true in wentOn, "made before the caller went on")
    }

    @Test
    fun aFriendCanBeSentOnlyTheLedgersSongsTheLibraryHas() = runTest {
        val library = LibraryState.Ready(Library.of(listOf(inLibrary("Morning Tide"), inLibrary("Never Heard")), Settings()))
        val songs = songsToSend(ledger, library)
        assertTrue(songs.readable)
        assertEquals(listOf(ledger.entries.getValue("/Morning Tide.mp3")), songs.entries.values.toList())
        assertFalse(songsToSend(ledger, LibraryState.Loading).readable, "still being read, it says nothing of the songs")
        val none = songsToSend(ledger, LibraryState.Unreadable)
        assertTrue(none.readable && none.entries.isEmpty())
    }

    private fun inLibrary(title: String) = Song(SongRef("/$title.mp3"), title, "Wren", null, null, 200_000, null, null, null, null, "", null, null, 4_000_000, "audio/mpeg")
}
