package app.lyrify.library.search

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.song
import app.lyrify.player.QueueSource
import app.lyrify.player.SourceKind
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Search over the library's names: folding, matching and ranking, and the queue a tapped song plays. Made-up names only. */
class SearchIndexTest {
    private val lantern = song("Music/Harbour Glass/01 Paper Lantern.mp3", title = "Paper Lantern", album = "Harbour Glass")
    private val lanterns = song("Music/Harbour Glass/02 Lanterns at Dusk.mp3", title = "Lanterns at Dusk", album = "Harbour Glass")
    private val glow = song("Music/Night Ferry/Glowlantern.mp3", title = "Glowlantern", artist = "Mira Okafor", album = "Night Ferry")
    private val keeper = song("Music/Night Ferry/The Lantern Keeper.mp3", title = "The Lantern Keeper", artist = "Mira Okafor", album = "Night Ferry")
    private val cafe = song("Music/Loose/Café del Mar Azul.flac", title = "Café del Mar Azul", artist = "Søren Vale")

    private fun library(vararg songs: Song, settings: Settings = Settings()): Library = Library.of(songs.toList(), settings)

    private fun index(library: Library, settings: LibrarySettings = LibrarySettings()): SearchIndex = SearchIndex.of(library, settings)

    private fun <T> Hit<T>.shown(): String = text.substring(match.start, match.end)

    // Folding

    @Test
    fun `case accents and punctuation are folded away`() {
        assertEquals("cafe del mar", fold("  Café  DEL-Már! "))
        assertEquals("strasse 9", fold("Straße, 9"))
        assertEquals("soren lodz", fold("Søren Łódź"))
        assertEquals("salt and ember", fold("Salt & Ember"))
        assertEquals("fiord", fold("ﬁord"))
        assertEquals("istanbul", fold("İstanbul"))
        assertEquals("", fold(" ¿…!! "))
    }

    @Test
    fun `letters of other scripts fold the same way`() {
        assertEquals(fold("σοφός"), fold("ΣΟΦΟΣ"))
        // Arabic: the vowel marks and the hamza on the alef are marks, so they go.
        assertEquals(fold("ابن"), fold("إبْنٌ"))
        assertEquals(fold("ДОМ"), fold("дом"))
    }

    @Test
    fun `letters above the BMP fold as the others`() {
        // Deseret and Osage capitals to small, a mathematical A and 7 to plain ones, an Adlam mark away, an emoji to a space.
        assertEquals("\uD801\uDC28", fold("\uD801\uDC00"))
        assertEquals("\uD801\uDCD8", fold("\uD801\uDCB0"))
        assertEquals("a7", fold("\uD835\uDC00\uD835\uDFD5"))
        assertEquals("\uD83A\uDD22", fold("\uD83A\uDD00\uD83A\uDD44"))
        assertEquals("a b", fold("a\uD83C\uDFB5b"))
        // A Brahmi digit is a digit, a tag is an invisible format character.
        assertEquals("\uD804\uDC66", fold("\uD804\uDC66"))
        assertEquals("ab", fold("a\uDB40\uDC41b"))
        assertEquals(Match(MatchKind.INSIDE_WORD, 3, 4), match("a\uD801\uDC00b", "b"))
    }

    @Test
    fun `a letter newer than the phone's own Unicode folds as KJB's table has it`() {
        // Garay, new in Unicode 16: the tests' Java does not know it (SearchFoldTest), a new phone does. A capital to its small letter, its mark away.
        assertEquals("\uD803\uDD70", fold("\uD803\uDD50"))
        assertEquals("\uD803\uDD70b", fold("\uD803\uDD50\uD803\uDD69b"))
        assertEquals(Match(MatchKind.WORD_START, 2, 6), match("a \uD803\uDD50\uD803\uDD51", fold("\uD803\uDD70\uD803\uDD71")))
    }

    @Test
    fun `a spacing mark newer than the phone's own Unicode goes as the other marks do`() {
        // Tulu-Tigalari's vowel sign AA between two letters, new in Unicode 16: the tests' Java does not know it (SearchFoldTest).
        assertEquals("\uD804\uDF80\uD804\uDF81", fold("\uD804\uDF80\uD804\uDFB8\uD804\uDF81"))
        // Kawi's sign visarga, new in Unicode 15: Android 11 does not know it, the tests' Java does, as U+0CF3 and U+1715: UnicodeTablesTest holds those in the list.
        assertEquals("\uD807\uDF04\uD807\uDF05", fold("\uD807\uDF04\uD807\uDF03\uD807\uDF05"))
        assertEquals(Match(MatchKind.WORD_START, 0, 6), match("\uD807\uDF04\uD807\uDF03\uD807\uDF05", fold("\uD807\uDF04\uD807\uDF05")))
    }

    @Test
    fun `half a surrogate pair is a space never a crash`() {
        assertEquals("a b", fold("a\uD801b"))
        assertEquals("a b", fold("a\uDC00b"))
    }

    // Matching

    @Test
    fun `a match maps back to the text as shown`() {
        assertEquals(Match(MatchKind.WORD_START, 0, 4), match("Café del Mar", fold("CAFE")))
        assertEquals(Match(MatchKind.WORD_START, 0, 6), match("Straße Nine", fold("strasse")))
        assertEquals(Match(MatchKind.WORD_START, 0, 8), match("Salt & Ember", fold("salt and e")))
        assertEquals(Match(MatchKind.INSIDE_WORD, 2, 6), match("Mañana", fold("nana")))
        assertNull(match("Mañana", fold("banana")))
        assertNull(match("Mañana", ""))
    }

    @Test
    fun `a word start anywhere beats an earlier match inside a word`() {
        assertEquals(Match(MatchKind.WORD_START, 7, 12), match("Aferry ferry", "ferry"))
        assertEquals(Match(MatchKind.WORD_START, 10, 16), match("Weather, (Window) Song", "window"))
    }

    // Ranking and groups

    @Test
    fun `a match at a word start ranks above one inside a word then by title`() {
        val found = index(library(glow, keeper, lantern, lanterns)).find("lantern")

        assertEquals(listOf(lanterns, lantern, keeper, glow), found.songs.map { it.item })
        assertEquals(listOf(MatchKind.WORD_START, MatchKind.WORD_START, MatchKind.WORD_START, MatchKind.INSIDE_WORD), found.songs.map { it.match.kind })
        assertEquals(listOf("Lantern", "Lantern", "Lantern", "lantern"), found.songs.map { it.shown() })
    }

    @Test
    fun `each group matches its own names`() {
        val library = library(lantern, lanterns, glow, keeper, cafe)
        val index = index(library)

        val byArtist = index.find("okafor")
        assertEquals(listOf("Mira Okafor"), byArtist.artists.map { it.item.name })
        assertTrue(byArtist.songs.isEmpty())

        val byAlbum = index.find("harbour")
        assertEquals(listOf("Harbour Glass"), byAlbum.albums.map { it.item.title })
        assertEquals(listOf("Harbour Glass"), byAlbum.folders.map { it.item.name })
        assertEquals(listOf("Music/Harbour Glass"), byAlbum.folders.map { it.item.path })
        assertTrue(byAlbum.songs.isEmpty())

        val byFolder = index.find("loose")
        assertEquals(listOf("Music/Loose"), byFolder.folders.map { it.item.path })

        val accents = index.find("soren")
        assertEquals(listOf("Søren Vale"), accents.artists.map { it.item.name })
        assertEquals("Søren", accents.artists.single().shown())
    }

    @Test
    fun `a song with several artists is found by each of them under that artist's own name`() {
        val duet = song("Music/Duets/Ember Road.mp3", title = "Ember Road", artist = "Kit Calloway feat. Mira Okafor")
        val index = index(library(glow, duet))

        val found = index.find("okafor")

        assertEquals(listOf("Mira Okafor"), found.artists.map { it.item.name })
        assertEquals(listOf(duet, glow), found.artists.single().item.songs.sortedBy { it.title })
        assertEquals(listOf(duet), index.find("calloway").artists.single().item.songs)
    }

    @Test
    fun `titles are matched as they are shown`() {
        val library = library(lantern)
        assertTrue(index(library).find("01 paper").songs.isEmpty())

        val names = index(library, LibrarySettings(showFileNames = true)).find("01 paper")
        assertEquals(listOf(lantern), names.songs.map { it.item })
        assertEquals("01 Paper Lantern.mp3", names.songs.single().text)
    }

    @Test
    fun `songs the library hides are not found`() {
        val hidden = Settings().let { it.copy(library = it.library.copy(foldersToSkip = listOf("Music/Night Ferry"))) }
        val found = index(library(lantern, glow, keeper, settings = hidden)).find("lantern")

        assertEquals(listOf(lantern), found.songs.map { it.item })
        assertTrue(found.artists.isEmpty())
    }

    @Test
    fun `words without letters or digits find nothing`() {
        val index = index(library(lantern, glow))
        assertEquals(LibraryHits(), index.find(""))
        assertEquals(LibraryHits(), index.find(" ?! "))
    }

    @Test
    fun `lists are ranked by their names`() {
        val found = ranked(listOf("Daytrip", "Trip Hop Nights", "Road Trip", "Harbour Mix"), "TRIP") { it }

        assertEquals(listOf("Road Trip", "Trip Hop Nights", "Daytrip"), found.map { it.item })
        assertEquals(listOf(MatchKind.WORD_START, MatchKind.WORD_START, MatchKind.INSIDE_WORD), found.map { it.match.kind })
    }

    @Test
    fun `the last index is kept for the same library and the same titles and built anew for another`() {
        val library = library(lantern, glow, cafe)
        val kept = SearchIndex.kept(library, LibrarySettings())
        assertSame(kept, SearchIndex.kept(library, LibrarySettings()))

        val names = SearchIndex.kept(library, LibrarySettings(showFileNames = true))
        assertEquals(listOf(lantern), names.find("01 paper").songs.map { it.item })
        val other = SearchIndex.kept(library(keeper), LibrarySettings(showFileNames = true))
        assertEquals(listOf(keeper), other.find("lantern").songs.map { it.item })
    }

    // The queue

    @Test
    fun `a song tapped in the results plays the song results then the songs found only in lyrics`() {
        assertEquals(listOf(lantern, glow, cafe), searchQueue(listOf(lantern, glow), listOf(glow, cafe)))
        assertEquals(listOf(cafe), searchQueue(emptyList(), listOf(cafe)))
    }

    @Test
    fun `the queue is named after the words and every search is one list so Recent keeps one search queue`() {
        assertEquals(QueueSource(SourceKind.SEARCH, "search", "Ferry Bell"), searchSource("  Ferry   Bell "))
        assertEquals(searchSource("ferry bell").key, searchSource("harbour glass").key)
        assertEquals(searchSource("ferry bell").key, searchSource("FÉRRY Bell").key)
        assertEquals("FÉRRY Bell", searchSource("FÉRRY Bell").name)
    }
}
