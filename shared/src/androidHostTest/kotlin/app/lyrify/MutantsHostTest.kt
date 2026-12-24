package app.lyrify

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.JUnitCore
import org.junit.runner.Request
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Every case fails, on purpose: the gate lists a failed test with its message, here the verdict on one mutant. */
@RunWith(Parameterized::class)
class MutantsHostTest(private val what: String, private val owner: String, private val start: String, private val number: Int) {
    @Test
    fun mutant() {
        val asIs = asIs.getOrPut(owner to start) { listOf(run(owner, start)) }.single()
        mutantMet = false
        mutantOn = number
        val why = try { run(owner, start) } finally { mutantOn = 0 }
        fail(
            when {
                asIs != null -> "NOT RUN, its test fails as it is"
                !mutantMet -> "NOT RUN, its test never came to it"
                why == null -> "ALIVE"
                else -> "KILLED"
            } + " | $start | ${asIs ?: why}",
        )
    }

    /** Why the test fails, null when it passes. */
    private fun run(owner: String, start: String): String? {
        val type = Class.forName(owner)
        val name = type.methods.map { it.name }.single { it.startsWith(start) }
        val answer = CompletableFuture<String?>()
        thread(isDaemon = true) {
            val result = JUnitCore().run(Request.method(type, name))
            answer.complete(if (result.runCount != 1) "ran ${result.runCount}" else result.failures.firstOrNull()?.let { "${it.exception::class.simpleName}: ${it.message.orEmpty().take(150).replace('\n', ' ')}" })
        }
        return try {
            answer.get(150, TimeUnit.SECONDS)
        } catch (e: TimeoutException) {
            "no answer in 150 s"
        }
    }

    companion object {
        private val asIs = mutableMapOf<Pair<String, String>, List<String?>>()

        @JvmStatic
        @Parameterized.Parameters(name = "{3} {0}")
        fun mutants(): List<Array<Any>> = listOf(
            arrayOf<Any>("track gain not held", "app.lyrify.audio.ReplayGainTagsTest", "a gain and a peak past what any song has", 1),
            arrayOf<Any>("album gain not held", "app.lyrify.audio.ReplayGainTagsTest", "a gain and a peak past what any song has", 2),
            arrayOf<Any>("peak not held", "app.lyrify.audio.ReplayGainTagsTest", "a gain and a peak past what any song has", 3),
            arrayOf<Any>("widest gain 132", "app.lyrify.audio.ReplayGainTagsTest", "a gain and a peak past what any song has", 4),
            arrayOf<Any>("64 characters are too many", "app.lyrify.audio.ReplayGainTagsTest", "a value of more than 64 characters", 5),
            arrayOf<Any>("65 characters are read", "app.lyrify.audio.ReplayGainTagsTest", "a value of more than 64 characters", 6),
            arrayOf<Any>("every field counts among the 100", "app.lyrify.lyrics.EmbeddedLyricsTest", "only so many gain fields are looked at", 7),
            arrayOf<Any>("names read by case", "app.lyrify.lyrics.EmbeddedLyricsTest", "ReplayGain track and album gain read from", 8),
            arrayOf<Any>("frames after synced lyrics are read", "app.lyrify.lyrics.EmbeddedLyricsTest", "the frames after synced lyrics", 9),
            arrayOf<Any>("last plain lyrics win", "app.lyrify.lyrics.EmbeddedLyricsTest", "thousands of lyrics frames do not fill", 10),
            arrayOf<Any>("no budget", "app.lyrify.lyrics.EmbeddedLyricsTest", "lyrics frames that unpack to 4 MB or to nothing", 11),
            arrayOf<Any>("frames that give nothing are free", "app.lyrify.lyrics.EmbeddedLyricsTest", "lyrics frames that unpack to 4 MB or to nothing", 12),
            arrayOf<Any>("kept fields not counted", "app.lyrify.lyrics.EmbeddedLyricsTest", "only so many gain fields are looked at", 13),
            arrayOf<Any>("101 fields are looked at", "app.lyrify.lyrics.EmbeddedLyricsTest", "only so many gain fields are looked at", 14),
            arrayOf<Any>("compressed gains are read", "app.lyrify.lyrics.EmbeddedLyricsTest", "a compressed TXXX frame gives no gain", 15),
            arrayOf<Any>("compressed lyrics are not read", "app.lyrify.lyrics.EmbeddedLyricsTest", "an unsynchronised frame one with a data length", 16),
            arrayOf<Any>("UTF-16 without a mark is little-endian", "app.lyrify.lyrics.EmbeddedLyricsTest", "a TXXX frame of ID3v2_3 gives its gain", 17),
            arrayOf<Any>("SYLT words not counted", "app.lyrify.lyrics.EmbeddedLyricsTest", "a long line with a great many times", 18),
            arrayOf<Any>("no bound on words", "app.lyrify.lyrics.EmbeddedLyricsTest", "a long line with a great many times", 19),
            arrayOf<Any>("picture block of another type", "app.lyrify.lyrics.EmbeddedLyricsTest", "a FLAC's front cover is read whole", 20),
            arrayOf<Any>("picture over 4 MB left out", "app.lyrify.lyrics.EmbeddedLyricsTest", "a FLAC's front cover is read whole", 21),
            arrayOf<Any>("no limit on a picture", "app.lyrify.lyrics.EmbeddedLyricsTest", "a FLAC's front cover is read whole", 22),
            arrayOf<Any>("picture lengths signed", "app.lyrify.lyrics.EmbeddedLyricsTest", "a FLAC's front cover is read whole", 23),
            arrayOf<Any>("picture lengths not checked", "app.lyrify.lyrics.EmbeddedLyricsTest", "a FLAC's front cover is read whole", 24),
            arrayOf<Any>("the front cover is not preferred", "app.lyrify.lyrics.EmbeddedLyricsTest", "a FLAC's front cover is read whole", 25),
            arrayOf<Any>("the last other picture is taken", "app.lyrify.lyrics.EmbeddedLyricsTest", "a FLAC's front cover is read whole", 26),
            arrayOf<Any>("file icons are taken", "app.lyrify.lyrics.EmbeddedLyricsTest", "a FLAC's front cover is read whole", 27),
            arrayOf<Any>("a picture without a type is left out", "app.lyrify.lyrics.EmbeddedLyricsTest", "a FLAC's front cover is read whole", 28),
            arrayOf<Any>("a type is read by case", "app.lyrify.lyrics.EmbeddedLyricsTest", "a FLAC's front cover is read whole", 29),
            arrayOf<Any>("links are taken", "app.lyrify.lyrics.EmbeddedLyricsTest", "a FLAC's front cover is read whole", 30),
            arrayOf<Any>("an empty image is taken", "app.lyrify.lyrics.EmbeddedLyricsTest", "a FLAC's front cover is read whole", 31),
            arrayOf<Any>("the regex is handed one more", "app.lyrify.lyrics.EmbeddedLyricsTest", "a line's times are read from short pieces", 32),
            arrayOf<Any>("the regex is handed one less", "app.lyrify.lyrics.EmbeddedLyricsTest", "a line's times are read from short pieces", 33),
            arrayOf<Any>("only spaces are stepped over", "app.lyrify.lyrics.EmbeddedLyricsTest", "a line's times are read from short pieces", 34),
            arrayOf<Any>("tags kept by path alone", "app.lyrify.library.FolderSourceTest", "a song's tags are read again only when", 35),
            arrayOf<Any>("read tags are not kept", "app.lyrify.library.FolderSourceTest", "a song's tags are read again only when", 36),
            arrayOf<Any>("hung count not reset", "app.lyrify.library.FolderSourceTest", "once eight files hang in a scan", 37),
            arrayOf<Any>("three songs at once", "app.lyrify.library.FolderSourceTest", "four songs' tags are read at once", 38),
            arrayOf<Any>("five songs at once", "app.lyrify.library.FolderSourceTest", "four songs' tags are read at once", 39),
            arrayOf<Any>("tried three times", "app.lyrify.library.FolderSourceTest", "a file whose tags cannot be read is tried twice", 40),
            arrayOf<Any>("seven hung are many", "app.lyrify.library.FolderSourceTest", "once eight files hang in a scan", 41),
            arrayOf<Any>("short time counts as a try", "app.lyrify.library.FolderSourceTest", "once eight files hang in a scan", 42),
            arrayOf<Any>("stamp kept while a file is still to be tried", "app.lyrify.library.FolderSourceTest", "a file whose tags cannot be read is tried twice", 43),
            arrayOf<Any>("paths as the file system gives them", "app.lyrify.library.FolderSourceTest", "a song's path is the same whichever Unicode form", 44),
            arrayOf<Any>("a ref finds what the scan skips", "app.lyrify.library.FolderSourceTest", "a ref to a file the scan skips", 45),
            arrayOf<Any>("a song takes lyrics of its name from another folder", "app.lyrify.library.FolderSourceTest", "two songs of one name in different folders", 46),
            arrayOf<Any>("import folders as they come", "app.lyrify.library.FolderSourceTest", "an imported song is the one the library lists", 47),
            arrayOf<Any>("import names as they come", "app.lyrify.library.FolderSourceTest", "an imported song is the one the library lists", 48),
            arrayOf<Any>("the skipped name changes in every folder", "app.lyrify.library.FolderSourceTest", "a folder named as the one KJB's scan skips", 49),
            arrayOf<Any>("the skipped name is kept", "app.lyrify.library.FolderSourceTest", "a folder named as the one KJB's scan skips", 50),
            arrayOf<Any>("import names not made safe", "app.lyrify.library.FolderSourceTest", "an imported name is one both phones can have", 51),
            arrayOf<Any>("a song already there is not known", "app.lyrify.library.FolderSourceTest", "a song picked again is already there", 52),
            arrayOf<Any>("a name taken is not stepped over", "app.lyrify.library.FolderSourceTest", "an import never overwrites", 53),
            arrayOf<Any>("lyrics already there are not known", "app.lyrify.library.FolderSourceTest", "a song keeps its name when only its lyrics", 54),
            arrayOf<Any>("lyrics left out are not told of", "app.lyrify.library.FolderSourceTest", "a song picked again is already there", 55),
            arrayOf<Any>("cut copies are left behind", "app.lyrify.library.FolderSourceTest", "a song that cannot be copied is told of", 56),
            arrayOf<Any>("a cover in a folder is told of", "app.lyrify.library.FolderSourceTest", "a folder import keeps its subfolders", 57),
            arrayOf<Any>("an opus in a folder is not told of", "app.lyrify.library.FolderSourceTest", "a folder import keeps its subfolders", 58),
            arrayOf<Any>("songs told apart by every byte", "app.lyrify.library.FolderSourceTest", "a song whose tags changed since it was imported", 59),
            arrayOf<Any>("Nero chapters before QuickTime ones", "app.lyrify.books.FileChaptersTest", "an m4b whose two kinds disagree", 60),
            arrayOf<Any>("ID3 chapters not read", "app.lyrify.books.FileChaptersTest", "an MP3's chapters are read with their start times", 61),
            arrayOf<Any>("a negative count is taken", "app.lyrify.books.FileChaptersTest", "a Nero list cut short is no chapters", 62),
            arrayOf<Any>("a missing chapter is not looked for", "app.lyrify.books.FileChaptersTest", "a Nero list cut short is no chapters", 63),
            arrayOf<Any>("a title past the list is not looked for", "app.lyrify.books.FileChaptersTest", "a Nero list cut short is no chapters", 64),
            arrayOf<Any>("title lengths signed", "app.lyrify.books.FileChaptersTest", "a Nero list cut short is no chapters", 65),
            arrayOf<Any>("no limit on ID3 chapters", "app.lyrify.books.FileChaptersTest", "only so many ID3 chapters", 66),
            arrayOf<Any>("compressed chapters are read", "app.lyrify.books.FileChaptersTest", "an ID3 chapter with a large picture", 67),
            arrayOf<Any>("chapters no larger than lyrics", "app.lyrify.books.FileChaptersTest", "an ID3 chapter with a large picture", 68),
            arrayOf<Any>("the root table is not asked", "app.lyrify.books.FileChaptersTest", "ID3 chapters that start together", 69),
            arrayOf<Any>("chapters not listed come first", "app.lyrify.books.FileChaptersTest", "ID3 chapters that start together", 70),
            arrayOf<Any>("a chapter without its times is read", "app.lyrify.books.FileChaptersTest", "an ID3 chapter cut short", 71),
            arrayOf<Any>("a chapter may end before it starts", "app.lyrify.books.FileChaptersTest", "an ID3 chapter cut short", 72),
            arrayOf<Any>("the last title wins", "app.lyrify.books.FileChaptersTest", "ID3 chapters of either version", 73),
            arrayOf<Any>("a compressed title is read", "app.lyrify.books.FileChaptersTest", "an ID3 chapter with a large picture", 74),
            arrayOf<Any>("a table cut short is read", "app.lyrify.books.FileChaptersTest", "an ID3 chapter cut short", 75),
            arrayOf<Any>("any table is the root", "app.lyrify.books.FileChaptersTest", "ID3 chapters that start together", 76),
        )
    }
}
