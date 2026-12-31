package app.lyrify.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The promise and the privacy line (covers-tags-spec, "The promise changes"): KJB changes a song only when you confirm,
 * only its tags and cover, never the music; and what goes to MusicBrainz and where covers come from. Read from the
 * resources and the manifest as they ship. And the README on what Google's Cast library sends, as far as Google says it
 * (developers.google.com/cast/docs/android_sender/data_disclosure).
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
    fun `the README says when Google's Cast library starts, what it tells Google and that nobody can switch it off`() {
        val left = paragraphs(File("../README.md").readText().substringAfter("**What leaves your phone**").substringBefore("\n## ")).joinToString(" ")
        val cast = left.split(" - ").filter { "Google's Cast library" in it }
        assertEquals("the library's own item, and the one on analytics", 2, cast.size)
        for (part in listOf(
            "on phones with Google Play services", "KJB starts it when you pick a TV, not before", "over your home network", "its search for TVs",
            "its connection to one", "about your phone", "the version of the library", "Neither you nor KJB can switch it off or delete it",
        )) {
            assertTrue("$part: ${cast[0]}", part in cast[0])
        }
        assertTrue(cast[1], cast[1].startsWith("No account, no ads, and no analytics but what Google's Cast library sends"))
    }

    @Test
    fun `the manifest comments match the promise`() {
        assertFalse("never changes music" in manifest)
        assertTrue("only when the user confirms" in manifest)
        assertTrue("musicbrainz.org" in manifest)
        assertTrue("coverartarchive.org" in manifest)
    }
}
