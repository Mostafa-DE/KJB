package app.lyrify.ui

import app.lyrify.settings.DockTab
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The features a platform drops or leaves for later, and the bottom bar's tabs by them (u-plan.md D5, U2b). */
class UiFeaturesTest {
    @Test
    fun androidsFeaturesAreAllOnSoItsAppHidesNothing() {
        val on = UiFeatures()
        assertEquals(
            listOf(true),
            listOf(on.ai, on.downloads, on.tones, on.companion, on.startWhenConnected, on.widgets, on.lockLyrics, on.crossfade, on.tagEditing, on.coversTags, on.updates, on.trash).distinct(),
        )
        assertEquals(DockTab.entries, DockTab.entries.filter(on::offers))
    }

    @Test
    fun withoutDownloadsTheBarNeverOffersItAndEveryOtherTabStays() {
        val off = UiFeatures(downloads = false)
        assertEquals(DockTab.entries - DockTab.DOWNLOADS, DockTab.entries.filter(off::offers))
    }

    @Test
    fun noOtherFeatureTakesATabOffTheBar() {
        val allButDownloads = UiFeatures(
            ai = false, tones = false, companion = false, startWhenConnected = false, widgets = false, lockLyrics = false,
            crossfade = false, tagEditing = false, coversTags = false, updates = false, trash = false,
        )
        assertTrue(DockTab.entries.all(allButDownloads::offers))
    }
}
