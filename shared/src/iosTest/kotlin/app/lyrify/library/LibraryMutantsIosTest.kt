package app.lyrify.library

import app.lyrify.lyrics.EmbeddedLyricsTest
import app.lyrify.mutantMet
import app.lyrify.mutantOn
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.TimeSource

/** Probe: which mutants of the library, its tag reader, inflate and the playlists their own tests kill, and malformed UTF-8. Never to land. */
class LibraryMutantsIosTest {
    private fun failed(run: () -> Unit, close: () -> Unit): String? {
        val bad = try {
            run()
            null
        } catch (e: Throwable) {
            "${e::class.simpleName} ${e.message?.take(300)}".replace("\n", " ")
        }
        try {
            close()
        } catch (e: Throwable) {
            println("PROBE close ${e.message}")
        }
        return bad
    }

    @Test
    fun `each mutant is killed by its own test`() {
        val tests = mapOf<String, () -> String?>(
            "a tagged song in each format lists with its tags" to { LibraryGraphIosTest().let { t -> failed({ t.`a tagged song in each format lists with its tags`() }, { t.close() }) } },
            "ID3 frames of every version and in a WAV give a year and a genre and a disc and an empty one is none" to { LibraryGraphIosTest().let { t -> failed({ t.`ID3 frames of every version and in a WAV give a year and a genre and a disc and an empty one is none`() }, { t.close() }) } },
            "a FLAC's names in any case and in both spellings list as on Android and the last of a name given twice counts" to { LibraryGraphIosTest().let { t -> failed({ t.`a FLAC's names in any case and in both spellings list as on Android and the last of a name given twice counts`() }, { t.close() }) } },
            "a broken file is not read and lists by its name" to { LibraryGraphIosTest().let { t -> failed({ t.`a broken file is not read and lists by its name`() }, { t.close() }) } },
            "artwork bytes are read" to { LibraryGraphIosTest().let { t -> failed({ t.`artwork bytes are read`() }, { t.close() }) } },
            "a song added in the Files app is listed when KJB comes back to the front and only its tags are read" to { LibraryGraphIosTest().let { t -> failed({ t.`a song added in the Files app is listed when KJB comes back to the front and only its tags are read`() }, { t.close() }) } },
            "forty files that hang hold the songs back for seconds and are let go" to { LibraryGraphIosTest().let { t -> failed({ t.`forty files that hang hold the songs back for seconds and are let go`() }, { t.close() }) } },
            "KJB has one library over the folder it was first given until it is let go" to { LibraryGraphIosTest().let { t -> failed({ t.`KJB has one library over the folder it was first given until it is let go`() }, { t.close() }) } },
            "KJB's songs are in the app's Documents folder" to { LibraryGraphIosTest().let { t -> failed({ t.`KJB's songs are in the app's Documents folder`() }, { t.close() }) } },
            "this platform's own inflate gives a stream whole or not at all" to { EmbeddedLyricsTest().let { t -> failed({ t.`this platform's own inflate gives a stream whole or not at all`() }, { t.deleteFolder() }) } },
            "a file that always hangs is asked twice in three scans of one run" to { LibraryGraphIosTest().let { t -> failed({ t.`a file that always hangs is asked twice in three scans of one run`() }, { t.close() }) } },
            "an answer that came in while its time ran out counts" to { LibraryGraphIosTest().let { t -> failed({ t.`an answer that came in while its time ran out counts`() }, { t.close() }) } },
            "playlistsAndHeartsAreStillThereWhenKjbStartsAgainEachPlaylistWithItsOwnId" to { IosPlaylistsTest().let { t -> failed({ t.open(); t.`playlistsAndHeartsAreStillThereWhenKjbStartsAgainEachPlaylistWithItsOwnId`() }, { t.close() }) } },
            "withNoFolderNamedTheyAreInApplicationSupportsKjbFolder" to { IosPlaylistsTest().let { t -> failed({ t.open(); t.`withNoFolderNamedTheyAreInApplicationSupportsKjbFolder`() }, { t.close() }) } },
        )
        val mutants = listOf(
            Triple(1, "nothing read is a song", "a broken file is not read and lists by its name"),
            Triple(2, "year from the common date (TDAT)", "ID3 frames of every version and in a WAV give a year and a genre and a disc and an empty one is none"),
            Triple(3, "M4A numbers not read", "a tagged song in each format lists with its tags"),
            Triple(4, "M4A track from the first number", "a tagged song in each format lists with its tags"),
            Triple(5, "no FLAC cover", "artwork bytes are read"),
            Triple(6, "foreground not heard", "a song added in the Files app is listed when KJB comes back to the front and only its tags are read"),
            Triple(7, "cut stream kept", "this platform's own inflate gives a stream whole or not at all"),
            Triple(8, "no cancelLoading", "forty files that hang hold the songs back for seconds and are let go"),
            Triple(9, "always two seconds", "forty files that hang hold the songs back for seconds and are let go"),
            Triple(10, "a graph each time", "KJB has one library over the folder it was first given until it is let go"),
            Triple(11, "identifiers by case", "a tagged song in each format lists with its tags"),
            Triple(12, "blank text kept", "ID3 frames of every version and in a WAV give a year and a genre and a disc and an empty one is none"),
            Triple(13, "number 0 kept", "ID3 frames of every version and in a WAV give a year and a genre and a disc and an empty one is none"),
            Triple(14, "graph not let go", "KJB has one library over the folder it was first given until it is let go"),
            Triple(15, "songs in Caches", "KJB's songs are in the app's Documents folder"),
            Triple(16, "gnre from 0", "a tagged song in each format lists with its tags"),
            Triple(17, "a FLAC's first of a name", "a FLAC's names in any case and in both spellings list as on Android and the last of a name given twice counts"),
            Triple(18, "no YEAR", "a FLAC's names in any case and in both spellings list as on Android and the last of a name given twice counts"),
            Triple(19, "no ALBUM ARTIST", "a FLAC's names in any case and in both spellings list as on Android and the last of a name given twice counts"),
            Triple(20, "no album artist for an artist", "a FLAC's names in any case and in both spellings list as on Android and the last of a name given twice counts"),
            Triple(21, "no VORB title", "a FLAC's names in any case and in both spellings list as on Android and the last of a name given twice counts"),
            Triple(22, "a late answer lost", "an answer that came in while its time ran out counts"),
            Triple(23, "year from four characters", "a FLAC's names in any case and in both spellings list as on Android and the last of a name given twice counts"),
            Triple(25, "I4i: every playlist one id", "playlistsAndHeartsAreStillThereWhenKjbStartsAgainEachPlaylistWithItsOwnId"),
            Triple(26, "I4i: playlists.json beside datastore", "withNoFolderNamedTheyAreInApplicationSupportsKjbFolder"),
        )
        val asIs = tests.mapValues { (name, run) -> run().also { println("PROBE as it is: ${it ?: "passes"} | $name") } }
        val verdicts = mutants.associate { (n, what, name) ->
            val from = TimeSource.Monotonic.markNow()
            mutantMet = false
            mutantOn = n
            val why = try {
                tests.getValue(name)()
            } finally {
                mutantOn = 0
                // A graph a mutant left behind must not reach the next test.
                runBlocking { IosLibraryGraph.close() }
            }
            val verdict = when {
                asIs[name] != null -> "NOT RUN, its test fails as it is"
                !mutantMet -> "NOT RUN, its test never came to it"
                why == null -> "ALIVE"
                else -> "KILLED"
            }
            println("PROBE mutant $n $what (${from.elapsedNow().inWholeSeconds} s): $verdict ${why.orEmpty()} | $name")
            "$n $what" to verdict
        }
        val after = tests.mapNotNull { (name, run) -> run()?.let { "$name: $it" } }
        println("PROBE after, every switch off: ${after.ifEmpty { "all pass" }}")
        println("PROBE verdicts: ${verdicts.values.groupingBy { it }.eachCount()}")
        assertEquals(emptyMap(), asIs.filterValues { it != null })
        assertEquals(emptyList(), after)
        // 21 and 22 ask what AVFoundation does; alive is an answer.
        assertEquals(emptyMap(), verdicts.filter { (what, verdict) -> verdict != "KILLED" && !what.startsWith("21 ") && !what.startsWith("22 ") })
    }

    @Test
    fun `malformed UTF-8 as the JVM reads it`() {
        val jvm = listOf(
            "41E28242" to "0041 FFFD 0042",
            "41E282" to "0041 FFFD",
            "41FF42" to "0041 FFFD 0042",
            "41C08042" to "0041 FFFD FFFD 0042",
            "41EDA08042" to "0041 FFFD 0042",
            "41F09F8E42" to "0041 FFFD 0042",
            "41F09F42" to "0041 FFFD 0042",
            "41F442" to "0041 FFFD 0042",
            "41F490808042" to "0041 FFFD FFFD FFFD FFFD 0042",
            "41E0808042" to "0041 FFFD FFFD FFFD 0042",
            "418042" to "0041 FFFD 0042",
            "41C3" to "0041 FFFD",
            "41F080808042" to "0041 FFFD FFFD FFFD FFFD 0042",
            "41EDA0BDEDB88042" to "0041 FFFD FFFD 0042",
            "41C3C3A942" to "0041 FFFD 00E9 0042",
            "41F88880808042" to "0041 FFFD FFFD FFFD FFFD FFFD 0042",
        )
        jvm.forEach { (bytes, expected) ->
            val text = bytes.chunked(2).map { it.toInt(16).toByte() }.toByteArray().decodeToString().map { it.code.toString(16).uppercase().padStart(4, '0') }.joinToString(" ")
            println("PROBE UTF-8 $bytes ${if (text == expected) "same" else "DIFFERS, JVM $expected"}: $text")
        }
    }
}
