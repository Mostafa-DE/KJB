package app.lyrify.ui

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import app.lyrify.books.isBookPart
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LedgerState
import app.lyrify.data.LyricsStatus
import app.lyrify.library.Library
import app.lyrify.library.LibraryState
import app.lyrify.library.nameLetter
import app.lyrify.library.nameOrder
import app.lyrify.lyrics.TrackNames
import app.lyrify.newCollator
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.sort_artist
import app.lyrify.sharedui.sort_recent
import app.lyrify.sharedui.sort_title
import app.lyrify.stats.dateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import org.jetbrains.compose.resources.StringResource
import kotlin.time.Clock

/** The song picker's order: newest first by day, or by title or artist with a section per first letter. */
enum class SongSort(val label: StringResource) {
    RECENT(Res.string.sort_recent),
    TITLE(Res.string.sort_title),
    ARTIST(Res.string.sort_artist),
}

/**
 * What the song picker shows: [text] in the title or the artist, then a [group] (null: all songs) and within it a [status]
 * (null: the whole group), in [sort] order.
 */
data class SongQuery(val text: String = "", val group: SongGroup? = null, val status: LyricsStatus? = null, val sort: SongSort = SongSort.RECENT) {
    /** A search or a filter narrows the list (the sort does not). */
    val filtered: Boolean get() = text.isNotBlank() || group != null || status != null

    companion object {
        fun save(query: SongQuery): List<String> = listOf(query.text, query.group?.name.orEmpty(), query.status?.name.orEmpty(), query.sort.name)

        fun restore(saved: List<String>): SongQuery = SongQuery(
            text = saved[0],
            group = SongGroup.entries.firstOrNull { it.name == saved[1] },
            status = LyricsStatus.entries.firstOrNull { it.name == saved[2] },
            sort = SongSort.entries.firstOrNull { it.name == saved[3] } ?: SongSort.RECENT,
        )

        /** Kept across configuration changes and process death. */
        val Saver: Saver<SongQuery, Any> = listSaver<SongQuery, String>(save = { save(it) }, restore = { restore(it) })
    }
}

/** A sticky header of the Songs list. */
sealed interface Section {
    data object Today : Section

    data object Yesterday : Section

    data object ThisWeek : Section

    data object Earlier : Section

    /** A first letter ([nameLetter]), "#" for digits, nothing and songs with no artist. */
    data class Letter(val letter: String) : Section
}

data class SongSection(val section: Section, val songs: List<LedgerEntry>)

/**
 * The song picker for a query: [sections] of the songs it shows, [total] songs matching the search, [shown] of them after
 * the group and status; [groupCounts] and [statusCounts] for the search alone (the counts on the status bar and chips);
 * [statuses], the status chips (empty when they do not show).
 */
data class SongList(
    val sections: List<SongSection>,
    val total: Int,
    val groupCounts: Map<SongGroup, Int>,
    val statusCounts: Map<LyricsStatus, Int>,
    val statuses: List<LyricsStatus>,
) {
    val songs: List<LedgerEntry> get() = sections.flatMap { it.songs }

    /** The songs [status]'s chip counts: with the statuses that read the same ([sameChip]). */
    fun chipCount(status: LyricsStatus): Int = statusCounts.filterKeys { sameChip(it, status) }.values.sum()
    val shown: Int get() = sections.sumOf { it.songs.size }
}

/**
 * The ledger's songs matching [query]: the text in the title or the artist (case and accents aside), then its group and
 * status, sorted and sectioned (days are [now]'s in [zone]). Counts follow the search. The status chips show when the
 * selected group has two or more statuses with songs (the selected status counts as one), so each of the statuses can
 * still be shown, one chip for the statuses that read the same ([sameChip]).
 */
fun songList(ledger: LedgerState, query: SongQuery, now: Long = Clock.System.now().toEpochMilliseconds(), zone: TimeZone = TimeZone.currentSystemDefault()): SongList {
    val words = TrackNames.normalize(query.text)
    val found = ledger.entries.values.filter { words.isEmpty() || matches(it, words) }
    val counted = found.groupingBy { it.status }.eachCount()
    val statusCounts = LyricsStatus.entries.associateWith { counted[it] ?: 0 }
    val chipCounts = statusCounts.keys.associateWith { status -> statusCounts.filterKeys { sameChip(it, status) }.values.sum() }
    val statuses = query.group?.statuses.orEmpty()
        .filter { status -> chipCounts.getValue(status) > 0 || query.status?.let { sameChip(it, status) } == true }
        .distinctBy { it.style.label }
    val shown = found.filter { (query.group == null || it.status.group == query.group) && (query.status == null || sameChip(it.status, query.status)) }
    return SongList(
        sections = sections(shown, query.sort, dateOf(now, zone), zone),
        total = found.size,
        groupCounts = groupCounts(statusCounts),
        statusCounts = statusCounts,
        statuses = if (statuses.size >= 2) statuses else emptyList(),
    )
}

/** Whether [a] and [b] share a chip: they read the same (a synced lyrics file already there, and KJB's own). */
fun sameChip(a: LyricsStatus, b: LyricsStatus): Boolean = a.style.label == b.style.label

/** Songs per group, from the songs per status ([LedgerState.counts]). */
fun groupCounts(counts: Map<LyricsStatus, Int>): Map<SongGroup, Int> = SongGroup.entries.associateWith { group -> group.statuses.sumOf { counts[it] ?: 0 } }

/**
 * The ledger as the lyrics screens show it (the Songs list, Check these, the counts): without books' parts
 * ([isBookPart]), whose entries from before they were books stay in the ledger unseen, so nothing offers to look up,
 * check or decline lyrics for a book. [library] null while it is read: books by their path alone. The same [ledger]
 * when it holds no book.
 */
fun ledgerWithoutBooks(ledger: LedgerState, library: Library?): LedgerState {
    val songs = ledger.entries.filterKeys { !isBookPart(it, library) }
    return if (songs.size == ledger.entries.size) ledger else ledger.copy(entries = songs)
}

/**
 * The library's songs as the song picker lists them on a phone with no ledger of its own ([UiFeatures.otherPlayers]
 * off): the newest added first. Their status is not known, so the picker shows none. Unreadable until the library is read;
 * a read one's list is made off the caller's thread, as it can have thousands.
 */
internal suspend fun librarySongs(library: LibraryState): LedgerState = when (library) {
    is LibraryState.Ready -> withContext(Dispatchers.Default) {
        LedgerState(
            entries = library.library.songs.associate { song ->
                song.path to LedgerEntry(song.path, song.title, song.artist, song.album, song.durationMs, LyricsStatus.NOT_FOUND, updatedAt = song.addedAt ?: 0)
            },
        )
    }
    LibraryState.Loading, LibraryState.Unreadable -> LedgerState(readable = false)
}

/**
 * [ledger]'s songs that Send to finds in the [library] ([Library.song]): without those hidden, in a skipped folder, a short
 * clip or gone. Unreadable until the library is read, and none once it can't be; a read one's is made off the caller's
 * thread, as [librarySongs].
 */
internal suspend fun songsToSend(ledger: LedgerState, library: LibraryState): LedgerState {
    if (library == LibraryState.Loading) return LedgerState(readable = false)
    val read = (library as? LibraryState.Ready)?.library
    return withContext(Dispatchers.Default) { ledger.copy(entries = ledger.entries.filterKeys { read?.song(it) != null }) }
}

/** The songs of the "Check these" screen: those waiting for the user to pick lyrics, with something to pick, newest first. */
fun checkList(ledger: LedgerState): List<LedgerEntry> =
    ledger.entries.values
        .filter { it.status == LyricsStatus.NEEDS_CHECK && it.candidates.isNotEmpty() }
        .sortedWith(compareByDescending<LedgerEntry> { it.updatedAt }.thenBy { it.path })

private fun sections(songs: List<LedgerEntry>, sort: SongSort, today: LocalDate, zone: TimeZone): List<SongSection> = when (sort) {
    SongSort.RECENT -> songs
        .sortedWith(compareByDescending<LedgerEntry> { it.updatedAt }.thenBy { it.path })
        .groupBy { day(dateOf(it.updatedAt, zone), today) }
        .map { (section, inIt) -> SongSection(section, inIt) }
    SongSort.TITLE -> byLetter(songs) { it.title }
    SongSort.ARTIST -> byLetter(songs) { song -> song.artist?.let(TrackNames::cleanArtist).orEmpty() }
}

/** Sorted by [name] as the library's lists are ([nameOrder]), with a section per [nameLetter]: "#" (digits, nothing) first. */
private fun byLetter(songs: List<LedgerEntry>, name: (LedgerEntry) -> String): List<SongSection> =
    songs
        .sortedWith(compareBy(nameOrder(newCollator()), name).thenBy { it.title }.thenBy { it.path })
        .groupBy { nameLetter(name(it)) }
        .map { (letter, inIt) -> SongSection(Section.Letter(letter), inIt) }

private fun day(date: LocalDate, today: LocalDate): Section = when {
    date >= today -> Section.Today
    date == today.minus(1, DateTimeUnit.DAY) -> Section.Yesterday
    date >= today.minus(WEEK_DAYS - 1, DateTimeUnit.DAY) -> Section.ThisWeek
    else -> Section.Earlier
}

private fun matches(entry: LedgerEntry, words: String): Boolean =
    TrackNames.normalize(entry.title).contains(words) || TrackNames.normalize(entry.artist.orEmpty()).contains(words)

/** "This week": today and the six days before. */
private const val WEEK_DAYS = 7L
