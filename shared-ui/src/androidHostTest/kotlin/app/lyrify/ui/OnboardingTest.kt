package app.lyrify.ui

import app.lyrify.sharedui.Res
import app.lyrify.sharedui.ob_get_started
import app.lyrify.sharedui.ob_open_settings
import app.lyrify.sharedui.ob_skip_tour
import app.lyrify.sharedui.ob_take_tour
import app.lyrify.sharedui.setup_continue
import app.lyrify.sharedui.setup_not_now
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The first run (onboarding-research.md 4.2 and 4.3): four screens, one required (Find your music, no Not now), one
 * optional, then the tour or not; and the copy rules on what ships: labels of 3 words or fewer, no em-dashes, "your phone".
 */
class OnboardingTest {
    private val none = Access(notifications = false, allFiles = false)
    private val files = Access(notifications = false, allFiles = true)
    private val both = Access(notifications = true, allFiles = true)
    private val all = setupScreens(setupDone = false, grants = true)

    // The screens

    @Test
    fun `a new phone gets four screens, a phone that set up before only Find your music`() {
        assertEquals(listOf(SetupScreen.WELCOME, SetupScreen.FILES, SetupScreen.OTHER_APPS, SetupScreen.READY), all)
        assertEquals(listOf(SetupScreen.FILES), setupScreens(setupDone = true, grants = true))
    }

    @Test
    fun `Welcome has one way on`() {
        assertEquals(SetupBar(Res.string.ob_get_started), setupBar(SetupScreen.WELCOME, none))
        assertEquals(SetupMove.To(SetupScreen.FILES), setupPrimary(all, SetupScreen.WELCOME, none))
        assertNull(setupSecondary(all, SetupScreen.WELCOME))
    }

    @Test
    fun `Find your music has no Not now, and continues only once All files access is on`() {
        assertEquals(SetupBar(Res.string.ob_open_settings, note = true), setupBar(SetupScreen.FILES, none))
        assertEquals(SetupMove.OpenFiles, setupPrimary(all, SetupScreen.FILES, none))
        assertNull(setupSecondary(all, SetupScreen.FILES))
        assertEquals(SetupBar(Res.string.setup_continue), setupBar(SetupScreen.FILES, files))
        assertEquals(SetupMove.To(SetupScreen.OTHER_APPS), setupPrimary(all, SetupScreen.FILES, files))
    }

    @Test
    fun `Other music apps can be left for later`() {
        assertEquals(SetupBar(Res.string.ob_open_settings, Res.string.setup_not_now), setupBar(SetupScreen.OTHER_APPS, files))
        assertEquals(SetupMove.OpenNotifications, setupPrimary(all, SetupScreen.OTHER_APPS, files))
        assertEquals(SetupMove.To(SetupScreen.READY), setupSecondary(all, SetupScreen.OTHER_APPS))
        assertEquals(SetupBar(Res.string.setup_continue), setupBar(SetupScreen.OTHER_APPS, both))
        assertEquals(SetupMove.To(SetupScreen.READY), setupPrimary(all, SetupScreen.OTHER_APPS, both))
    }

    @Test
    fun `You're ready takes the tour or skips it`() {
        assertEquals(SetupBar(Res.string.ob_take_tour, Res.string.ob_skip_tour), setupBar(SetupScreen.READY, files))
        assertEquals(SetupMove.Finish(declinesTour = false), setupPrimary(all, SetupScreen.READY, files))
        assertEquals(SetupMove.Finish(declinesTour = true), setupSecondary(all, SetupScreen.READY))
    }

    @Test
    fun `on a phone that set up before, Find your music goes straight back to the app`() {
        val again = setupScreens(setupDone = true, grants = true)
        assertEquals(SetupMove.OpenFiles, setupPrimary(again, SetupScreen.FILES, none))
        assertEquals(SetupMove.Finish(declinesTour = false), setupPrimary(again, SetupScreen.FILES, files))
        assertNull(setupBack(again, SetupScreen.FILES))
    }

    @Test
    fun `Back goes one screen back, and leaves KJB from the first`() {
        assertNull(setupBack(all, SetupScreen.WELCOME))
        assertEquals(SetupScreen.WELCOME, setupBack(all, SetupScreen.FILES))
        assertEquals(SetupScreen.FILES, setupBack(all, SetupScreen.OTHER_APPS))
        assertEquals(SetupScreen.OTHER_APPS, setupBack(all, SetupScreen.READY))
    }

    @Test
    fun `the Welcome hero goes above large text`() {
        assertTrue(heroShown(1.0f))
        assertTrue(heroShown(LARGE_TEXT))
        assertFalse(heroShown(1.5f))
        assertFalse(heroShown(2.0f))
    }

    // The copy as it ships

    private val file = File("src/commonMain/composeResources/values/strings_onboarding.xml").readText()
    private val shared = File("src/commonMain/composeResources/values/strings.xml").readText()

    private fun string(name: String, text: String = file): String =
        checkNotNull(Regex("""<string name="$name">(.*?)</string>""").find(text)) { "no string $name" }.groupValues[1].replace("\\'", "'")

    @Test
    fun `labels are three words or fewer`() {
        val labels = listOf(
            "ob_get_started", "ob_files_title", "ob_open_settings", "ob_apps_title", "ob_ready_title", "ob_take_tour", "ob_skip_tour",
        )
        for (label in labels) {
            val words = string(label).split(' ').filter { it.isNotBlank() }
            assertTrue("$label: ${string(label)}", words.size <= 3)
        }
    }

    @Test
    fun `no em-dashes anywhere, and the phone is your phone`() {
        assertFalse("an em-dash", '—' in file)
        assertFalse("Android in the copy", Regex("""<string name="[^"]+">[^<]*Android""").containsMatchIn(file))
        for (name in listOf("ob_files_hint", "ob_apps_hint")) {
            assertTrue(name, "your phone" in string(name).lowercase())
        }
        assertTrue("on your phone" in string("setup_files_detail", shared))
    }

    @Test
    fun `nothing in the first run mentions the AI add-on yet`() {
        assertFalse("add-on" in file.lowercase())
        assertFalse("add on" in file.lowercase())
    }

    @Test
    fun `the Welcome lines are KJB's own`() {
        assertEquals("When the night feels long and slow", string("ob_line_past"))
        assertEquals("Hum the tune and let it go", string("ob_line_now"))
        assertEquals("Morning finds us on the road", string("ob_line_next"))
    }

    @Test
    fun `Find your music says why before the promise`() {
        val body = string("setup_files_detail", shared)
        assertTrue(body, body.startsWith("KJB needs to see the music on your phone to build your library."))
        assertTrue("Open App info, tap the three dots" in string("setup_restricted_detail", shared))
    }

    @Test
    fun `with reduced motion the waiting cover runs no endless shimmer`() {
        // Phone session 9: the shimmer's infinite transition ran on with reduced motion, only its drawing was off.
        val fan = File("src/commonMain/kotlin/app/lyrify/ui/OnboardingScreen.kt").readText().substringAfter("private fun CoverFan(").substringBefore("\n}\n")
        assertTrue(Regex("""if \(reduced\) null else rememberInfiniteTransition""").containsMatchIn(fan))
    }
}
