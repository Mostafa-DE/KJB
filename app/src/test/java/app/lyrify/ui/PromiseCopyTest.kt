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
        assertEquals(
            "of every TV, once",
            "When you tap the cast sign, KJB asks the devices on your Wi-Fi which of them can play music. The TV you pick " +
                "gets each song's file as it is, with its tags, and its cover, title, artist and album straight from your " +
                "phone, unencrypted, over the Wi-Fi you are on. Others on that Wi-Fi may see and control what plays.",
            left.split(" - ").singleOrNull { "unencrypted" in it && "cast sign" in it },
        )
        assertEquals(
            "To play on a Google Cast TV, KJB uses Google's Cast library, on phones with Google Play services. KJB starts it when " +
                "you tap the cast sign, not before. The player on the TV is " +
                "a web page of Google's, so the TV goes online for it. The TV itself may send Google usage data, such as " +
                "which apps you cast from, unless you [switch that " +
                "off](https://support.google.com/chromecast/answer/6076570) in the Google Home app, the TV's settings or " +
                "its maker's app; some, like its model, is always sent. The Google Home app " +
                "also has a [switch that takes the TV's controls off other people's phones](https://support.google.com/chromecast/answer/7206638). From your tap on, the library tells Google, encrypted, " +
                "about its search for TVs and its connection to one, about your phone, and about the app and the version " +
                "of the library in it. Google says that this holds nothing that can be traced back to you, is kept for a " +
                "short time, and is used to see how the library is used and to improve it. Neither you nor KJB can switch " +
                "it off or delete it. Like any server your phone talks to, Google also sees its internet address.",
            cast[0],
        )
        assertEquals("No account, no ads, and no analytics but what Google's Cast library sends once you tap the cast sign. " +
            "ONNX Runtime's telemetry is switched off.", cast[1])
        assertEquals(
            "Crash reports stay on your phone: the last 10, without song names, paths or lyrics. Nothing is sent unless you " +
                "share one. KJB also keeps a small log of what happened while it played on a TV, without names, which " +
                "leaves your phone only when you share it.",
            left.split(" - ").firstOrNull { "Crash reports" in it },
        )
    }

    @Test
    fun `the privacy line says what a TV gets and what Google's Cast library tells Google`() {
        val privacy = string("setup_privacy_tv", setup)
        assertTrue(privacy, privacy.startsWith("When you tap the cast sign, KJB asks the devices on your Wi-Fi which of them can play music; the TV you pick then gets the song, its title and its cover straight from your phone."))
        for (part in listOf("each song's file as it is, with its tags", "cover", "unencrypted, over the Wi-Fi you are on", "Others on that Wi-Fi may see and control what plays")) {
            assertTrue("$part: $privacy", part in privacy)
        }
        assertFalse("said on every phone: $privacy", "Google" in privacy)
        val google = string("setup_privacy_tv_google", setup)
        for (part in listOf("a switch that takes the controls off their phones", "The TV itself may send Google usage data", "some, like its model, is always sent", "Google Home app", "Once you tap the cast sign", "Google's Cast library", "its search for TVs", "its connection to one", "your phone", "nobody can switch that off")) {
            assertTrue("$part: $google", part in google)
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
