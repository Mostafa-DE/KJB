package app.lyrify.ui

import app.lyrify.library.SongRef
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.player.Suggested
import app.lyrify.settings.SuggestionSettings
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Where Up next puts Autoplay's card, and when Library's For you card goes (SuggestionScreens.kt). Made-up names only. */
class SuggestionScreensTest {
    private val songs = (1..5).map { SongRef("/storage/emulated/0/Music/Road/Mile $it.mp3") }
    private val trip = QueueSource(SourceKind.PLAYLIST, "p1", "Road trip")

    private fun playing(at: Int, source: QueueSource = trip) = QueueBook().play(songs.take(3), at, source, now = 1).book

    @Test
    fun `Autoplay's card goes before the first song Autoplay put in, or at the end as the last song comes near`() {
        val early = playing(0).current!!
        assertNull(autoplayCut(early, early.items))
        val near = playing(1).current!!
        assertEquals(3, autoplayCut(near, near.items))
        val book = playing(2)
        val queue = book.current!!
        val fed = book.suggest(queue.id, listOf(queue.items.last().uid to songs[3], queue.items.last().uid to songs[4]), Suggested.AUTOPLAY).current!!
        assertEquals(3, autoplayCut(fed, fed.items))
    }

    @Test
    fun `a book's queue has no Autoplay card`() {
        val book = playing(2, QueueSource(SourceKind.BOOK, "b1", "A long book")).current!!
        assertNull(autoplayCut(book, book.items))
    }

    @Test
    fun `every suggestion mark is in suggestions' teal on its own teal ground, apart from KJB's coral, light and dark`() {
        // The approved mockup's pick colours (v1, v2): #0B6B62 on #D6EEEA in light, #7FD6CA on #16322F in dark.
        assertEquals(listOf(Color(0xFF0B6B62), Color(0xFFD6EEEA)), listOf(LightBrandColors.suggestion, LightBrandColors.suggestionContainer))
        assertEquals(listOf(Color(0xFF7FD6CA), Color(0xFF16322F)), listOf(DarkBrandColors.suggestion, DarkBrandColors.suggestionContainer))
        // The Suggested mark, its badge, the player's pill and Up next's Autoplay and Smart shuffle cards: no coral left.
        val shared = "../shared-ui/src/commonMain/kotlin/app/lyrify/ui"
        val pill = File("$shared/PlayerChips.kt").readText().substringAfter("fun SuggestedPill(").substringBefore("\n}\n")
        val mark = File("$shared/Lists.kt").readText().substringAfter("fun SuggestedMark(").substringBefore("\n}\n")
        for (part in listOf(File("src/main/java/app/lyrify/ui/SuggestionSheets.kt").readText(), pill, mark)) assertFalse(part.contains("highlight"))
        assertTrue(pill.contains("background(LocalBrandColors.current.suggestionContainer)"))
        assertEquals(2, Regex("LocalBrandColors.current.suggestion\\b").findAll(mark).count())
        // A suggestion's sheet: Not now, Never suggest this and Why this? in the teal too.
        assertEquals(3, Regex("iconTint = LocalBrandColors.current.suggestion\\)").findAll(File("src/main/java/app/lyrify/ui/SongSheets.kt").readText()).count())
    }

    @Test
    fun `For you's tile goes until the next day's mix once its Play or Hide is tapped, and For you's page and Insights stay`() {
        // Until the next midnight where the phone is, as Hide had it.
        assertEquals(
            ZonedDateTime.of(2026, 11, 23, 0, 0, 0, 0, ZoneId.of("Asia/Amman")).toInstant().toEpochMilli(),
            SuggestionSettings().hiddenTillTomorrow(ZonedDateTime.of(2026, 11, 22, 21, 30, 0, 0, ZoneId.of("Asia/Amman"))).forYouHiddenUntil,
        )
        val screens = File("src/main/java/app/lyrify/ui/SuggestionScreens.kt").readText()
        // Built for you's For you tile: its Play and its Hide each hide it so, on a scope that outlives the tile.
        val shelf = screens.substringAfter("internal fun BuiltForYouShelf(").substringBefore("\n}\n")
        val forYou = shelf.substringAfter("R.string.suggest_for_you)").substringBefore("ShelfCard(")
        assertEquals(2, Regex("""hiddenTillTomorrow\(ZonedDateTime.now\(\)\)""").findAll(forYou).count())
        assertTrue(forYou.contains("playback.play(refs, 0, forYouSource)"))
        assertTrue(shelf.contains("val scope = LocalLifecycleOwner.current.lifecycleScope"))
        // For you's page and Insights' For you show either way: the page only clears it as its menu turns the tile on or off.
        assertFalse(screens.substringAfter("fun ForYouInsights(").substringBefore("\n}\n").contains("forYouHiddenUntil"))
        assertEquals(
            listOf("forYouHiddenUntil = null"),
            Regex("""forYouHiddenUntil[^,)]*""").findAll(screens.substringAfter("private fun ForYouPage(").substringBefore("\n}\n")).map { it.value }.toList(),
        )
        // Library's Songs tab has the shelf where the For you card was.
        val library = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/LibraryScreen.kt").readText()
        assertTrue(library.contains("BuiltForYouShelf(ui)"))
        assertFalse(screens.contains("fun ForYouCard("))
    }

    @Test
    fun `the Weekly mix tile goes until the next mix once its Play or Hide is tapped, and On Repeat's tile has no Hide`() {
        assertEquals(
            ZonedDateTime.of(2026, 11, 30, 0, 0, 0, 0, ZoneId.of("Asia/Amman")).toInstant().toEpochMilli(),
            SuggestionSettings().hiddenTillNextMix(LocalDate.of(2026, 11, 30), ZoneId.of("Asia/Amman")).weeklyHiddenUntil,
        )
        val shelf = File("src/main/java/app/lyrify/ui/SuggestionScreens.kt").readText().substringAfter("internal fun BuiltForYouShelf(").substringBefore("\n}\n")
        val weekly = shelf.substringAfter("R.string.suggest_weekly)").substringBefore("ShelfCard(")
        assertEquals(2, Regex("""hiddenTillNextMix\(""").findAll(weekly).count())
        // The Weekly mix shows only while it is on and not hidden; On Repeat always, counting up until it has 5 songs.
        assertTrue(shelf.contains("settings.weeklyMix && settings.weeklyHiddenUntil"))
        val repeat = shelf.substringAfter("R.string.suggest_on_repeat)").substringBefore("\n        }\n")
        assertFalse(repeat.contains("onHide"))
        // Grok review: a new mix day makes a new mix at once, so a hide of the old one goes with it.
        assertTrue(File("src/main/java/app/lyrify/ui/SuggestionScreens.kt").readText().contains("change { it.copy(weeklyDay = day.toKotlinDayOfWeek(), weeklyHiddenUntil = null) }"))
    }
}
