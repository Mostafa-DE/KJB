package app.lyrify.ui

import app.lyrify.settings.DockTab
import app.lyrify.settings.LibraryTab
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Nav's saved state, the part that runs on the iPhone (restoreNav, pageKey, pageKeys). */
class NavStateTest {
    private val album = Page.Album("harbour-glass")
    private val artist = Page.Artist("Paper Lanterns")

    @Test
    fun aTurnOfThePhoneKeepsPlaylists() {
        val top = NavState.start(DockTab.LIBRARY).pickLibraryTab(LibraryTab.PLAYLISTS)
        assertEquals(top, restoreNav(top.encode(), DockTab.LIBRARY))
        val dock = top.select(DockTab.PLAYLISTS)
        assertEquals(dock, restoreNav(dock.encode(), DockTab.LIBRARY))
        assertEquals(DockTab.PLAYLISTS, restoreNav(dock.encode(), DockTab.LIBRARY).tab)
    }

    @Test
    fun libraryOpensOnItsTabAndATurnKeepsTheTopTab() {
        assertNull(restoreNav(null, DockTab.LIBRARY).libraryTab)
        assertNull(restoreNav(Tab2x.NOW, DockTab.LIBRARY).libraryTab)
        val albums = NavState.start(DockTab.LIBRARY).pickLibraryTab(LibraryTab.ALBUMS).select(DockTab.TOOLS)
        assertEquals(LibraryTab.ALBUMS, restoreNav(albums.encode(), DockTab.LIBRARY).libraryTab)
    }

    @Test
    fun anythingThatIsNotSavedStateStartsOverOnTheLastTab() {
        assertEquals(NavState.start(DockTab.SEARCH), restoreNav("SONGS", DockTab.SEARCH))
        assertEquals(NavState.start(DockTab.TOOLS), restoreNav(Tab2x.NOW, DockTab.TOOLS))
        assertEquals(NavState.start(DockTab.TOOLS), restoreNav(null, DockTab.TOOLS))
        val nav = NavState.start(DockTab.SEARCH).open(artist)
        assertEquals(nav, restoreNav(nav.encode(), DockTab.TOOLS))
    }

    @Test
    fun theAppReopensOnPlaylistsWhenItWasTheLastTab() {
        assertEquals(NavState.start(DockTab.PLAYLISTS), restoreNav(null, DockTab.PLAYLISTS))
        val nav = NavState.start(DockTab.PLAYLISTS).open(Page.Playlist("p3"))
        assertEquals(nav, restoreNav(nav.encode(), DockTab.LIBRARY))
    }

    @Test
    fun aPageKeyNamesItsTabAndHowDeepTheStackIs() {
        val root = pageKey(DockTab.LIBRARY, emptyList())
        val opened = pageKey(DockTab.LIBRARY, listOf(album))
        assertEquals("LIBRARY/0", root)
        assertTrue(opened.startsWith("LIBRARY/1/"))
        assertTrue(opened != root)
        assertTrue(pageKey(DockTab.LIBRARY, listOf(album, artist)) != opened)
    }

    @Test
    fun pageKeysCoverEveryPrefixOfEveryTab() {
        val nav = NavState.start(DockTab.LIBRARY).open(album)
        val keys = pageKeys(nav)
        assertTrue(pageKey(DockTab.LIBRARY, emptyList()) in keys)
        assertTrue(pageKey(DockTab.LIBRARY, listOf(album)) in keys)
        assertTrue(pageKey(DockTab.SEARCH, emptyList()) in keys)
        assertEquals(DockTab.entries.size + 1, keys.size)
    }

    @Test
    fun aPageTheShellLacksLeavesThePersonWhereTheyWere() {
        val nav = Navigator(NavState.start(DockTab.PLAYLISTS)) { it !is Page.Settings }
        nav.open(album)
        nav.show(FullScreen.Player)
        val (state, opened) = nav.state to nav.opened
        // Settings lives on another tab, and a page asked for closes the player.
        nav.open(Page.Settings())
        assertEquals(state, nav.state)
        assertEquals(opened, nav.opened)
        nav.open(artist)
        assertEquals(state.open(artist), nav.state)
    }

    @Test
    fun aPageTheShellLacksIsLeftOutOfARestoredState() {
        fun restored(state: NavState, has: (Page) -> Boolean = { it !is Page.Settings }) = checkNotNull(NavState.saver(DockTab.LIBRARY, has).restore(state.encode())).state
        val here = NavState.start(DockTab.LIBRARY).open(album).select(DockTab.PLAYLISTS)
        val settings = here.open(Page.Settings())
        assertEquals(here, restored(settings), "shown: back to the tab before it, not to Tools' root")
        assertEquals(here.open(Page.Huddle()), restored(settings.open(Page.Huddle())), "under a page the shell has")
        assertEquals(here.select(DockTab.SEARCH), restored(settings.select(DockTab.SEARCH)), "on a tab behind: Back does not come to it")
        assertEquals(settings, restored(settings) { true }, "a shell with every page keeps them all")
    }

    /** A value that is not KJB's saved text, as 2.x stored its tab. */
    private enum class Tab2x { NOW }
}
