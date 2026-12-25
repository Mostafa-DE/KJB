@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lyrify.data.LyricsStatus
import app.lyrify.library.Artist
import app.lyrify.library.FolderRow
import app.lyrify.library.Song
import app.lyrify.library.sortSongs
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.LyricsFilter
import app.lyrify.settings.SongList
import app.lyrify.settings.SortAlbums
import app.lyrify.settings.SortArtists
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.header_earlier
import app.lyrify.sharedui.header_today
import app.lyrify.sharedui.header_week
import app.lyrify.sharedui.lib_after
import app.lyrify.sharedui.lib_albums
import app.lyrify.sharedui.lib_favourites
import app.lyrify.sharedui.lib_filter_all
import app.lyrify.sharedui.lib_filter_none
import app.lyrify.sharedui.lib_filter_plain
import app.lyrify.sharedui.lib_filter_plain_short
import app.lyrify.sharedui.lib_mark_synced_short
import app.lyrify.sharedui.lib_most_played
import app.lyrify.sharedui.lib_no_name
import app.lyrify.sharedui.lib_no_year
import app.lyrify.sharedui.lib_not_played
import app.lyrify.sharedui.lib_recently_added
import app.lyrify.sharedui.lib_recently_played
import app.lyrify.sharedui.lib_songs
import app.lyrify.sharedui.lib_sort_artist
import app.lyrify.sharedui.lib_sort_date_added
import app.lyrify.sharedui.lib_sort_last_played
import app.lyrify.sharedui.lib_sort_length
import app.lyrify.sharedui.lib_sort_most_songs
import app.lyrify.sharedui.lib_sort_name
import app.lyrify.sharedui.lib_sort_play_count
import app.lyrify.sharedui.lib_sort_title
import app.lyrify.sharedui.lib_sort_year
import app.lyrify.sharedui.lib_this_month
import app.lyrify.stats.SongPlays
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlinx.datetime.TimeZone
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// What Library's tabs list: the Songs tab's order, headings and filter, the sorts' words, and the rows of folders and of
// Built for you.

/** The Songs tab's rows by heading: each heading, where its songs start in [songs], and its songs. */
@HiddenFromObjC
fun sectionsOf(songs: List<Song>, settings: LibrarySettings, now: Long, zone: TimeZone, plays: Map<String, SongPlays>): List<Triple<ListSection, Int, List<Song>>> {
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
fun sectionWords(section: ListSection): String = when (section) {
    is ListSection.Letter -> section.letter
    is ListSection.Name -> section.name ?: stringResource(Res.string.lib_no_name)
    is ListSection.Added -> stringResource(section.time.words)
    is ListSection.Year -> section.year?.toString() ?: stringResource(Res.string.lib_no_year)
    is ListSection.Played -> stringResource(section.time?.words ?: Res.string.lib_not_played)
    ListSection.None -> ""
}

@HiddenFromObjC
val AddedWhen.words: StringResource
    get() = when (this) {
        AddedWhen.TODAY -> Res.string.header_today
        AddedWhen.THIS_WEEK -> Res.string.header_week
        AddedWhen.THIS_MONTH -> Res.string.lib_this_month
        AddedWhen.EARLIER -> Res.string.header_earlier
    }

/** The Songs tab's chip: "Title", "Year · Oldest first" reversed, or "Title · Synced" while a filter is on. */
@Composable
fun songsOrder(settings: LibrarySettings): String {
    val sort = sortChip(stringResource(settings.songSort.words), settings.songSort.ways, settings.songReversed)
    return if (settings.songFilter == LyricsFilter.ALL) sort else stringResource(Res.string.lib_after, sort, stringResource(settings.songFilter.short))
}

@HiddenFromObjC
val LyricsFilter.words: StringResource
    get() = when (this) {
        LyricsFilter.ALL -> Res.string.lib_filter_all
        LyricsFilter.SYNCED -> Res.string.lib_mark_synced_short
        LyricsFilter.PLAIN -> Res.string.lib_filter_plain
        LyricsFilter.NONE -> Res.string.lib_filter_none
    }

@HiddenFromObjC
val LyricsFilter.short: StringResource
    get() = when (this) {
        LyricsFilter.PLAIN -> Res.string.lib_filter_plain_short
        else -> words
    }

@HiddenFromObjC
val SortAlbums.words: StringResource
    get() = when (this) {
        SortAlbums.TITLE -> Res.string.lib_sort_title
        SortAlbums.ARTIST -> Res.string.lib_sort_artist
        SortAlbums.YEAR -> Res.string.lib_sort_year
        SortAlbums.RECENTLY_ADDED -> Res.string.lib_sort_date_added
        SortAlbums.PLAY_COUNT -> Res.string.lib_sort_play_count
        SortAlbums.LAST_PLAYED -> Res.string.lib_sort_last_played
        SortAlbums.DURATION -> Res.string.lib_sort_length
    }

@HiddenFromObjC
val SortAlbums.ways: SortWays
    get() = when (this) {
        SortAlbums.TITLE, SortAlbums.ARTIST -> SortWays.NAMES
        SortAlbums.YEAR, SortAlbums.RECENTLY_ADDED, SortAlbums.LAST_PLAYED -> SortWays.TIMES
        SortAlbums.PLAY_COUNT -> SortWays.COUNTS
        SortAlbums.DURATION -> SortWays.LENGTHS
    }

@HiddenFromObjC
val SortArtists.words: StringResource
    get() = when (this) {
        SortArtists.NAME -> Res.string.lib_sort_name
        SortArtists.MOST_SONGS -> Res.string.lib_sort_most_songs
        SortArtists.RECENTLY_ADDED -> Res.string.lib_sort_date_added
        SortArtists.PLAY_COUNT -> Res.string.lib_sort_play_count
        SortArtists.LAST_PLAYED -> Res.string.lib_sort_last_played
    }

@HiddenFromObjC
val SortArtists.ways: SortWays
    get() = when (this) {
        SortArtists.NAME -> SortWays.NAMES
        SortArtists.MOST_SONGS, SortArtists.PLAY_COUNT -> SortWays.COUNTS
        SortArtists.RECENTLY_ADDED, SortArtists.LAST_PLAYED -> SortWays.TIMES
    }

/** "2 albums · 14 songs". */
@Composable
fun artistLine(artist: Artist): String = stringResource(
    Res.string.lib_after,
    pluralStringResource(Res.plurals.lib_albums, artist.albums.size, plainNumber(artist.albums.size.toLong())),
    pluralStringResource(Res.plurals.lib_songs, artist.songs.size, plainNumber(artist.songs.size.toLong())),
)

/**
 * A folder list's rows: "Music › Rips" for a collapsed chain, with how many songs it holds below it, and its "⋯" with
 * Hide folder ([FolderMenu]); on a phone without it ([UiFeatures.tools]), the chevron of the rows beside it.
 */
@HiddenFromObjC
fun LazyListScope.folderRows(rows: List<FolderRow>, reduced: Boolean) {
    items(rows, key = { "folder ${it.folder.path}" }, contentType = { "row" }) { row ->
        val nav = LocalNavigator.current
        val tools = LocalUiGraph.current.features.tools
        val count = row.folder.allSongs.size
        NavRow(
            row.names.joinToString(" › "),
            pluralStringResource(Res.plurals.lib_songs, count, plainNumber(count.toLong())),
            rowMotion(reduced),
            lead = { Tile(glyph(Glyph.FOLDER_FILL)) },
            trailing = { if (tools) FolderMenu(row.folder) else RowChevron() },
        ) { nav.open(Page.Folder(row.folder.path)) }
    }
}

/**
 * A Built for you row: its tile, its name and how many songs it holds; an empty line until counted, so its name never
 * moves when the count comes (council round 3).
 */
@Composable
fun BuiltInRow(list: BuiltInList, count: Int?) {
    val nav = LocalNavigator.current
    NavRow(stringResource(list.words), count?.let { pluralStringResource(Res.plurals.lib_songs, it, plainNumber(it.toLong())) }.orEmpty(), lead = { BuiltInTile(list) }) { nav.open(Page.BuiltIn(list)) }
}

/** A Built for you list's tile: the heart on the brand's container for Favourites, an icon for the others; [corner] as [Tile]'s. */
@Composable
fun BuiltInTile(list: BuiltInList, size: Dp = 48.dp, corner: Dp = if (size > 64.dp) 28.dp else 14.dp) {
    val brand = LocalBrandColors.current
    when (list) {
        BuiltInList.FAVOURITES -> Tile(glyph(Glyph.FAVORITE_FILL), brand.highlightContainer, brand.highlight, size, corner)
        BuiltInList.MOST_PLAYED -> Tile(glyph(Glyph.BAR_CHART), size = size, corner = corner)
        BuiltInList.RECENTLY_PLAYED -> Tile(glyph(Glyph.HISTORY), size = size, corner = corner)
        BuiltInList.RECENTLY_ADDED -> Tile(glyph(Glyph.SCHEDULE), size = size, corner = corner)
        BuiltInList.NOT_PLAYED -> Tile(glyph(Glyph.TIMER_OFF), size = size, corner = corner)
    }
}

@HiddenFromObjC
val BuiltInList.words: StringResource
    get() = when (this) {
        BuiltInList.FAVOURITES -> Res.string.lib_favourites
        BuiltInList.MOST_PLAYED -> Res.string.lib_most_played
        BuiltInList.RECENTLY_PLAYED -> Res.string.lib_recently_played
        BuiltInList.RECENTLY_ADDED -> Res.string.lib_recently_added
        BuiltInList.NOT_PLAYED -> Res.string.lib_not_played
    }

/** Where a Built for you list's order is remembered. */
@HiddenFromObjC
val BuiltInList.songList: SongList
    get() = when (this) {
        BuiltInList.FAVOURITES -> SongList.FAVOURITES
        BuiltInList.MOST_PLAYED -> SongList.MOST_PLAYED
        BuiltInList.RECENTLY_PLAYED -> SongList.RECENTLY_PLAYED
        BuiltInList.RECENTLY_ADDED -> SongList.RECENTLY_ADDED
        BuiltInList.NOT_PLAYED -> SongList.NOT_PLAYED
    }

/** Whether a song with [mark] shows under the Songs tab's "Show" filter. */
@HiddenFromObjC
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
@HiddenFromObjC
fun songsTab(
    songs: List<Song>,
    statuses: (Song) -> LyricsStatus?,
    settings: LibrarySettings,
    plays: Map<String, SongPlays> = emptyMap(),
    sorted: List<Song> = sortSongs(songs, settings.songSort, settings, settings.songReversed, plays),
): List<Song> = sorted.filter { settings.songFilter.shows(lyricsMark(statuses(it))) }

/** How many of [songs] each "Show" filter shows, for the sort and filter sheet. */
@HiddenFromObjC
fun filterCounts(songs: List<Song>, statuses: (Song) -> LyricsStatus?): Map<LyricsFilter, Int> {
    val marks = songs.groupingBy { lyricsMark(statuses(it)) }.eachCount()
    return LyricsFilter.entries.associateWith { filter -> marks.filterKeys(filter::shows).values.sum() }
}
