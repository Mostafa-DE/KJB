package app.lyrify.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lyrify.R
import app.lyrify.data.LyricsStatus
import app.lyrify.library.Artist
import app.lyrify.library.FolderRow
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.sortSongs
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.LyricsFilter
import app.lyrify.settings.SortAlbums
import app.lyrify.settings.SortArtists
import app.lyrify.settings.SongList
import app.lyrify.stats.SongPlays
import kotlinx.datetime.TimeZone

// What Library's tabs list: the Songs tab's order, headings and filter, the sorts' words, and the rows of folders and of
// Built for you.

/** The Songs tab's rows by heading: each heading, where its songs start in [songs], and its songs. */
internal fun sectionsOf(songs: List<Song>, settings: LibrarySettings, now: Long, zone: TimeZone, plays: Map<String, SongPlays>): List<Triple<ListSection, Int, List<Song>>> {
    val out = ArrayList<Triple<ListSection, Int, List<Song>>>()
    var start = 0
    while (start < songs.size) {
        val section = listSection(songs[start], settings.songSort, settings, now, zone, plays)
        var end = start + 1
        while (end < songs.size && listSection(songs[end], settings.songSort, settings, now, zone, plays) == section) end++
        out += Triple(section, start, songs.subList(start, end))
        start = end
    }
    return out
}

/** A heading's words. */
@Composable
internal fun sectionWords(section: ListSection): String = when (section) {
    is ListSection.Letter -> section.letter
    is ListSection.Name -> section.name ?: stringResource(R.string.lib_no_name)
    is ListSection.Added -> stringResource(section.time.words)
    is ListSection.Year -> section.year?.toString() ?: stringResource(R.string.lib_no_year)
    is ListSection.Played -> stringResource(section.time?.words ?: R.string.lib_not_played)
    ListSection.None -> ""
}

@get:StringRes
internal val AddedWhen.words: Int
    get() = when (this) {
        AddedWhen.TODAY -> R.string.header_today
        AddedWhen.THIS_WEEK -> R.string.header_week
        AddedWhen.THIS_MONTH -> R.string.lib_this_month
        AddedWhen.EARLIER -> R.string.header_earlier
    }

/** The Songs tab's chip: "Title", "Year · Oldest first" reversed, or "Title · Synced" while a filter is on. */
@Composable
internal fun songsOrder(settings: LibrarySettings): String {
    val sort = sortChip(stringResource(settings.songSort.words), settings.songSort.ways, settings.songReversed)
    return if (settings.songFilter == LyricsFilter.ALL) sort else stringResource(R.string.lib_after, sort, stringResource(settings.songFilter.short))
}

@get:StringRes
internal val LyricsFilter.words: Int
    get() = when (this) {
        LyricsFilter.ALL -> R.string.lib_filter_all
        LyricsFilter.SYNCED -> R.string.lib_mark_synced_short
        LyricsFilter.PLAIN -> R.string.lib_filter_plain
        LyricsFilter.NONE -> R.string.lib_filter_none
    }

@get:StringRes
internal val LyricsFilter.short: Int
    get() = when (this) {
        LyricsFilter.PLAIN -> R.string.lib_filter_plain_short
        else -> words
    }

@get:StringRes
internal val SortAlbums.words: Int
    get() = when (this) {
        SortAlbums.TITLE -> R.string.lib_sort_title
        SortAlbums.ARTIST -> R.string.lib_sort_artist
        SortAlbums.YEAR -> R.string.lib_sort_year
        SortAlbums.RECENTLY_ADDED -> R.string.lib_sort_date_added
        SortAlbums.PLAY_COUNT -> R.string.lib_sort_play_count
        SortAlbums.LAST_PLAYED -> R.string.lib_sort_last_played
        SortAlbums.DURATION -> R.string.lib_sort_length
    }

internal val SortAlbums.ways: SortWays
    get() = when (this) {
        SortAlbums.TITLE, SortAlbums.ARTIST -> SortWays.NAMES
        SortAlbums.YEAR, SortAlbums.RECENTLY_ADDED, SortAlbums.LAST_PLAYED -> SortWays.TIMES
        SortAlbums.PLAY_COUNT -> SortWays.COUNTS
        SortAlbums.DURATION -> SortWays.LENGTHS
    }

@get:StringRes
internal val SortArtists.words: Int
    get() = when (this) {
        SortArtists.NAME -> R.string.lib_sort_name
        SortArtists.MOST_SONGS -> R.string.lib_sort_most_songs
        SortArtists.RECENTLY_ADDED -> R.string.lib_sort_date_added
        SortArtists.PLAY_COUNT -> R.string.lib_sort_play_count
        SortArtists.LAST_PLAYED -> R.string.lib_sort_last_played
    }

internal val SortArtists.ways: SortWays
    get() = when (this) {
        SortArtists.NAME -> SortWays.NAMES
        SortArtists.MOST_SONGS, SortArtists.PLAY_COUNT -> SortWays.COUNTS
        SortArtists.RECENTLY_ADDED, SortArtists.LAST_PLAYED -> SortWays.TIMES
    }

/** "2 albums · 14 songs". */
@Composable
internal fun artistLine(artist: Artist): String = stringResource(
    R.string.lib_after,
    pluralStringResource(R.plurals.lib_albums, artist.albums.size, artist.albums.size),
    pluralStringResource(R.plurals.lib_songs, artist.songs.size, artist.songs.size),
)

/**
 * A folder list's rows: "Music › Rips" for a collapsed chain, with how many songs it holds below it, and its "⋯" with
 * Hide folder ([FolderMenu]).
 */
internal fun LazyListScope.folderRows(rows: List<FolderRow>, reduced: Boolean) {
    items(rows, key = { "folder ${it.folder.path}" }, contentType = { "row" }) { row ->
        val nav = LocalNavigator.current
        val count = row.folder.allSongs.size
        NavRow(
            row.names.joinToString(" › "),
            pluralStringResource(R.plurals.lib_songs, count, count),
            rowMotion(reduced),
            lead = { Tile(R.drawable.ic_folder_fill) },
            trailing = { FolderMenu(row.folder) },
        ) { nav.open(Page.Folder(row.folder.path)) }
    }
}

/**
 * A Built for you row: its tile, its name and how many songs it holds; an empty line until counted, so its name never
 * moves when the count comes (council round 3).
 */
@Composable
internal fun BuiltInRow(list: BuiltInList, count: Int?) {
    val nav = LocalNavigator.current
    NavRow(stringResource(list.words), count?.let { pluralStringResource(R.plurals.lib_songs, it, it) }.orEmpty(), lead = { BuiltInTile(list) }) { nav.open(Page.BuiltIn(list)) }
}

/** A Built for you list's tile: the heart on the brand's container for Favourites, an icon for the others; [corner] as [Tile]'s. */
@Composable
internal fun BuiltInTile(list: BuiltInList, size: Dp = 48.dp, corner: Dp = if (size > 64.dp) 28.dp else 14.dp) {
    val brand = LocalBrandColors.current
    when (list) {
        BuiltInList.FAVOURITES -> Tile(R.drawable.ic_favorite_fill, brand.highlightContainer, brand.highlight, size, corner)
        BuiltInList.MOST_PLAYED -> Tile(R.drawable.ic_bar_chart, size = size, corner = corner)
        BuiltInList.RECENTLY_PLAYED -> Tile(R.drawable.ic_history, size = size, corner = corner)
        BuiltInList.RECENTLY_ADDED -> Tile(R.drawable.ic_schedule, size = size, corner = corner)
        BuiltInList.NOT_PLAYED -> Tile(R.drawable.ic_timer_off, size = size, corner = corner)
    }
}

@get:StringRes
internal val BuiltInList.words: Int
    get() = when (this) {
        BuiltInList.FAVOURITES -> R.string.lib_favourites
        BuiltInList.MOST_PLAYED -> R.string.lib_most_played
        BuiltInList.RECENTLY_PLAYED -> R.string.lib_recently_played
        BuiltInList.RECENTLY_ADDED -> R.string.lib_recently_added
        BuiltInList.NOT_PLAYED -> R.string.lib_not_played
    }

/** Where a Built for you list's order is remembered. */
internal val BuiltInList.songList: SongList
    get() = when (this) {
        BuiltInList.FAVOURITES -> SongList.FAVOURITES
        BuiltInList.MOST_PLAYED -> SongList.MOST_PLAYED
        BuiltInList.RECENTLY_PLAYED -> SongList.RECENTLY_PLAYED
        BuiltInList.RECENTLY_ADDED -> SongList.RECENTLY_ADDED
        BuiltInList.NOT_PLAYED -> SongList.NOT_PLAYED
    }

/** Whether a song with [mark] shows under the Songs tab's "Show" filter. */
fun LyricsFilter.shows(mark: LyricsMark): Boolean = when (this) {
    LyricsFilter.ALL -> true
    LyricsFilter.SYNCED -> mark == LyricsMark.SYNCED
    LyricsFilter.PLAIN -> mark == LyricsMark.PLAIN
    LyricsFilter.NONE -> mark == LyricsMark.NONE
}

/**
 * The Songs tab: [songs] that pass the filter, in the sort, either way round ([LibrarySettings.songFilter],
 * [LibrarySettings.songSort], [LibrarySettings.songReversed]); [plays] by path for the plays' keys. [sorted]: [songs] in
 * that sort already, kept from before, so a ledger write only filters them and sorts nothing (area council u4).
 */
fun songsTab(
    songs: List<Song>,
    statuses: (Song) -> LyricsStatus?,
    settings: LibrarySettings,
    plays: Map<String, SongPlays> = emptyMap(),
    sorted: List<Song> = sortSongs(songs, settings.songSort, settings, settings.songReversed, plays),
): List<Song> = sorted.filter { settings.songFilter.shows(lyricsMark(statuses(it))) }

/** How many of [songs] each "Show" filter shows, for the sort and filter sheet. */
fun filterCounts(songs: List<Song>, statuses: (Song) -> LyricsStatus?): Map<LyricsFilter, Int> {
    val marks = songs.groupingBy { lyricsMark(statuses(it)) }.eachCount()
    return LyricsFilter.entries.associateWith { filter -> marks.filterKeys(filter::shows).values.sum() }
}
