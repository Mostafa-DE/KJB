package app.lyrify.ui

import app.lyrify.settings.DockTab
import app.lyrify.settings.LibraryTab
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.tour_search_body_names
import app.lyrify.sharedui.tour_tabs_body_folder
import app.lyrify.sharedui.tour_tools_body_few
import kotlin.test.Test
import kotlin.test.assertEquals

/** The features a platform drops or leaves for later, and the bottom bar's tabs by them (u-plan.md D5, U2b, 8.1 A1). */
class UiFeaturesTest {
    private val on = UiFeatures(
        ai = true, downloads = true, tones = true, companion = true, startWhenConnected = true, widgets = true,
        lockLyrics = true, crossfade = true, tagEditing = true, coversTags = true, updates = true, trash = true, insights = true,
        huddle = true, photos = true, camp = true, sendSongs = true, songFiles = true, player = true, playCounts = true, lyricsSearch = true, otherPlayers = true, songSheets = true, suggestions = true,
        books = true, newPlaylists = true, backupFiles = true, playerSound = true, mediaService = true, phoneAccess = true, crashReports = true,
        lyricsLookup = true, selectLyrics = true, equalizer = true, outputPicker = true, wakesItself = true, tools = true, casting = true, googleTvs = true,
    )

    private val playerRows = playerMenuRows(song = true, album = true, artist = true, tone = true, cut = true, bookmarks = true)

    @Test
    fun withEveryFeatureOnTheBarOffersEveryTab() {
        assertEquals(DockTab.entries, DockTab.entries.filter(on::offers))
    }

    @Test
    fun withoutDownloadsTheBarNeverOffersItAndEveryOtherTabStays() {
        val off = on.copy(downloads = false)
        assertEquals(DockTab.entries - DockTab.DOWNLOADS, DockTab.entries.filter(off::offers))
    }

    @Test
    fun withoutInsightsTheBarNeverOffersItAndEveryOtherTabStays() {
        val off = on.copy(insights = false)
        assertEquals(DockTab.entries - DockTab.INSIGHTS, DockTab.entries.filter(off::offers))
    }

    @Test
    fun withoutBooksNeitherTheBarNorLibraryOffersThemAndEveryOtherTabStays() {
        val off = on.copy(books = false)
        assertEquals(DockTab.entries - DockTab.BOOKS, DockTab.entries.filter(off::offers))
        assertEquals(LibraryTab.entries - LibraryTab.BOOKS, LibraryTab.entries.filter(off::offers))
        assertEquals(LibraryTab.entries, LibraryTab.entries.filter(on::offers))
    }

    @Test
    fun theToursStopsNameOnlyWhatThePhonesKjbHas() {
        assertEquals(TourStop.entries.map { it.body }, TourStop.entries.map { it.words(on) })
        val changed = mapOf(
            on.copy(phoneAccess = false) to (TourStop.TABS to Res.string.tour_tabs_body_folder),
            on.copy(lyricsSearch = false) to (TourStop.SEARCH to Res.string.tour_search_body_names),
            on.copy(coversTags = false) to (TourStop.TOOLS to Res.string.tour_tools_body_few),
            on.copy(tones = false) to (TourStop.TOOLS to Res.string.tour_tools_body_few),
            on.copy(ai = false) to (TourStop.TOOLS to Res.string.tour_tools_body_few),
        )
        for ((has, own) in changed) assertEquals(listOf(own), TourStop.entries.filter { it.words(has) != it.body }.map { it to it.words(has) }, "$has")
    }

    @Test
    fun eachRowOfThePlayersMenuGoesWithItsOwnFeatureAlone() {
        val rows = mapOf(
            // The sheets' host opens these too.
            on.copy(songSheets = false) to listOf(SheetRow.ADD_TO, SheetRow.SEND, SheetRow.TONE, SheetRow.CUT, SheetRow.SONG_INFO, SheetRow.MOVE_TO_TRASH),
            on.copy(sendSongs = false) to listOf(SheetRow.SEND),
            on.copy(suggestions = false) to listOf(SheetRow.MORE_LIKE, SheetRow.KEEP_MOOD),
            on.copy(outputPicker = false) to listOf(SheetRow.PLAY_ON),
            on.copy(equalizer = false) to listOf(SheetRow.EQUALIZER),
            on.copy(tones = false) to listOf(SheetRow.TONE, SheetRow.CUT),
            on.copy(trash = false) to listOf(SheetRow.MOVE_TO_TRASH),
        )
        for ((features, gone) in rows) assertEquals(gone, playerRows.filterNot(features::offers))
    }

    @Test
    fun eachRowOfASongsSheetGoesWithItsOwnFeatureAlone() {
        val songRows = sheetRows(SheetPlace.Queue("q", 1), album = true, artist = true, coversTags = true, cut = true, suggested = true)
        val rows = mapOf(
            on.copy(songSheets = false) to listOf(SheetRow.ADD_TO, SheetRow.SEND, SheetRow.TONE, SheetRow.CUT, SheetRow.SONG_INFO, SheetRow.MOVE_TO_TRASH),
            on.copy(sendSongs = false) to listOf(SheetRow.SEND),
            on.copy(suggestions = false) to listOf(SheetRow.NOT_NOW, SheetRow.NEVER, SheetRow.WHY, SheetRow.MORE_LIKE, SheetRow.KEEP_MOOD),
            on.copy(lyricsLookup = false) to listOf(SheetRow.LYRICS),
            on.copy(tones = false) to listOf(SheetRow.TONE, SheetRow.CUT),
            on.copy(tagEditing = false) to listOf(SheetRow.EDIT_TAGS),
            on.copy(books = false) to listOf(SheetRow.BOOK),
            on.copy(trash = false) to listOf(SheetRow.MOVE_TO_TRASH),
            on.copy(tools = false) to listOf(SheetRow.HIDE),
        )
        for ((features, gone) in rows) assertEquals(gone.toSet(), songRows.filterNot(features::offers).toSet())
        assertEquals(songRows, songRows.filter(on::offers))
    }

    @Test
    fun withoutToolsTheBarNeverOffersItAndEveryOtherTabStays() {
        val off = on.copy(tools = false)
        assertEquals(DockTab.entries - DockTab.TOOLS, DockTab.entries.filter(off::offers))
    }

    @Test
    fun withNoFeatureTheBarHasNoDownloadsInsightsBooksOrToolsAndNoOtherFeatureTakesATabOff() {
        val none = UiFeatures(
            ai = false, downloads = false, tones = false, companion = false, startWhenConnected = false, widgets = false,
            lockLyrics = false, crossfade = false, tagEditing = false, coversTags = false, updates = false, trash = false,
            insights = false, huddle = false, photos = false, camp = false, sendSongs = false, songFiles = false, player = false, playCounts = false, lyricsSearch = false, otherPlayers = false, songSheets = false, suggestions = false,
            books = false, newPlaylists = false, backupFiles = false, playerSound = false, mediaService = false, phoneAccess = false, crashReports = false,
            lyricsLookup = false, selectLyrics = false, equalizer = false, outputPicker = false, wakesItself = false, tools = false, casting = false, googleTvs = false,
        )
        assertEquals(DockTab.entries - DockTab.DOWNLOADS - DockTab.INSIGHTS - DockTab.BOOKS - DockTab.TOOLS, DockTab.entries.filter(none::offers))
        assertEquals(playerRows, playerRows.filter(on::offers))
        assertEquals(
            listOf(SheetRow.SHARE, SheetRow.ALBUM, SheetRow.ARTIST, SheetRow.SPEED, SheetRow.SLEEP, SheetRow.REPEAT_PART, SheetRow.BOOKMARK, SheetRow.BOOKMARKS),
            playerRows.filter(none::offers),
        )
    }
}
