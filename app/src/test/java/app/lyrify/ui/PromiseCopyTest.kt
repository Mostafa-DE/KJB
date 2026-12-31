package app.lyrify.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The promise and the privacy line (covers-tags-spec, "The promise changes"): KJB changes a song only when you confirm,
 * only its tags and cover, never the music; and what goes to MusicBrainz and where covers come from. Read from the
 * resources and the manifest as they ship.
 */
class PromiseCopyTest {
    private val strings = File("src/main/res/values/strings.xml").readText()
    private val setup = File("../shared-ui/src/commonMain/composeResources/values/strings.xml").readText()
    private val manifest = File("src/main/AndroidManifest.xml").readText()

    private fun string(name: String, text: String = strings): String =
        checkNotNull(Regex("""<string name="$name">(.*?)</string>""").find(text)) { "no string $name" }.groupValues[1].replace("\\'", "'")

    @Test
    fun `the onboarding makes the new promise`() {
        val promise = "KJB changes a song file only when you confirm, and only its tags and cover, never the music. You can undo every change."
        assertTrue(string("setup_files_detail", setup), promise in string("setup_files_detail", setup))
        assertFalse("the old promise is gone", "never changes your music" in strings)
    }

    @Test
    fun `the privacy line says what goes to MusicBrainz and where covers come from`() {
        val privacy = string("setup_privacy_covers", setup)
        for (part in listOf("MusicBrainz", "album titles", "artists", "song titles", "track counts", "lengths", "Cover Art Archive", "archive.org")) {
            assertTrue("$part: $privacy", part in privacy)
        }
    }

    @Test
    fun `the privacy line says what a TV gets and what Google's Cast library tells Google`() {
        val privacy = string("setup_privacy_tv", setup)
        for (part in listOf("each song's file as it is, with its tags", "cover", "unencrypted, over the Wi-Fi you are on", "Others on that Wi-Fi may control what plays", "a switch that takes the controls off their phones", "The TV itself may send Google usage data", "some, like its model, is always sent", "Google Home app", "Once you tap the cast sign", "Google's Cast library", "its search for TVs", "its connection to one", "your phone", "nobody can switch that off")) {
            assertTrue("$part: $privacy", part in privacy)
        }
    }

    @Test
    fun `the manifest comments match the promise`() {
        assertFalse("never changes music" in manifest)
        assertTrue("only when the user confirms" in manifest)
        assertTrue("musicbrainz.org" in manifest)
        assertTrue("coverartarchive.org" in manifest)
    }
}
