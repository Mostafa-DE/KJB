package app.lyrify.ui

import app.lyrify.settings.DockTab
import app.lyrify.settings.LibraryTab
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
        val nav = Navigator(NavState.start(DockTab.PLAYLISTS), has = { it !is Page.Settings })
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
        fun restored(state: NavState, has: (Page) -> Boolean = { it !is Page.Settings }) = checkNotNull(NavState.saver(DockTab.LIBRARY, has, ::noTools).restore(state.encode())).state
        val here = NavState.start(DockTab.LIBRARY).open(album).select(DockTab.PLAYLISTS)
        val settings = here.open(Page.Settings())
        assertEquals(here, restored(settings), "shown: back to the tab before it, not to Tools' root")
        assertEquals(here.open(Page.Huddle()), restored(settings.open(Page.Huddle())), "under a page the shell has")
        assertEquals(here.select(DockTab.SEARCH), restored(settings.select(DockTab.SEARCH)), "on a tab behind: Back does not come to it")
        assertEquals(settings, restored(settings) { true }, "a shell with every page keeps them all")
    }

    @Test
    fun aRestoredToolsWithNoPageLeftAndNothingBeforeItIsLibrary() {
        val saved = NavState(DockTab.TOOLS).open(Page.Settings())
        assertEquals(emptyList(), saved.history)
        assertEquals(NavState.start(DockTab.LIBRARY), restoredWithoutTools(saved).state)
    }

    @Test
    fun backFromAPageKeptAboveOneTheShellLacksGoesPastTools() {
        val here = NavState.start(DockTab.LIBRARY).open(album).select(DockTab.PLAYLISTS)
        val nav = restoredWithoutTools(here.open(Page.Settings()).open(Page.Huddle()))
        assertEquals(listOf<Page>(Page.Huddle()), nav.state.pages)
        assertTrue(nav.back())
        assertEquals(here, nav.state)
        // The same with nothing before Tools.
        val alone = restoredWithoutTools(NavState(DockTab.TOOLS).open(Page.Settings()).open(Page.Huddle()))
        assertTrue(alone.back())
        assertEquals(NavState.start(DockTab.LIBRARY), alone.state)
    }

    /** Library, Huddle in the header, Library on the bar, Huddle again, Back: Huddle's page lives on Tools, now empty. */
    private fun huddleTwice(offers: (DockTab) -> Boolean) = Navigator(NavState.start(DockTab.LIBRARY), offers = offers).apply {
        open(Page.Huddle(), keepOrigin = true)
        select(DockTab.LIBRARY)
        open(Page.Huddle(), keepOrigin = true)
        assertTrue(back())
        assertEquals(DockTab.LIBRARY, state.tab)
    }

    @Test
    fun aTabThePhoneDoesNotOfferNeverShowsItsRootNorIsGoneBackTo() {
        val twice = huddleTwice(::noTools)
        assertNull(twice.behind)
        assertFalse(twice.back(), "nothing is left to go back to")
        assertEquals(NavState.start(DockTab.LIBRARY), twice.state)
        // Nor under a view: a back swipe shows what is under it.
        val under = Navigator(NavState(DockTab.TOOLS, history = listOf(DockTab.PLAYLISTS), views = listOf(FullScreen.Player)), offers = ::noTools)
        assertEquals(NavState(DockTab.PLAYLISTS, views = listOf(FullScreen.Player)), under.state)
        under.close(FullScreen.Player)
        assertEquals(NavState.start(DockTab.PLAYLISTS), under.state)
        // With nothing before it, Library.
        assertEquals(NavState(DockTab.LIBRARY, views = listOf(FullScreen.Player)), Navigator(NavState(DockTab.TOOLS, views = listOf(FullScreen.Player)), offers = ::noTools).state)
        // With a page of its own it is a place to go back to.
        val left = Navigator(NavState.start(DockTab.LIBRARY), offers = ::noTools)
        left.open(Page.Huddle())
        left.select(DockTab.PLAYLISTS)
        assertTrue(left.back())
        assertEquals(listOf<Page>(Page.Huddle()), left.state.pages)
    }

    @Test
    fun toolsIsStillGoneBackToWhereThePhoneOffersEveryTabAsOnAndroid() {
        val twice = huddleTwice { true }
        assertTrue(twice.back())
        assertEquals(NavState.start(DockTab.TOOLS), twice.state)
        assertFalse(twice.back())
        // Told nothing of tabs, as Android's navigator.
        val android = NavState(DockTab.LIBRARY, history = listOf(DockTab.TOOLS))
        assertEquals(android, Navigator(android).state)
    }

    private fun noTools(tab: DockTab) = tab != DockTab.TOOLS

    /** [state] saved, then restored by a shell with no screen for Settings on a phone that does not offer Tools: the iPhone's. */
    private fun restoredWithoutTools(state: NavState) = checkNotNull(NavState.saver(DockTab.LIBRARY, { it !is Page.Settings }, ::noTools).restore(state.encode()))

    /** A value that is not KJB's saved text, as 2.x stored its tab. */
    private enum class Tab2x { NOW }
}
