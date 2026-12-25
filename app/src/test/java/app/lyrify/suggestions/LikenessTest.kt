package app.lyrify.suggestions

import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.song
import app.lyrify.settings.Settings
import app.lyrify.sound.SoundPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp

/** Keep this mood's one similarity, version A's blocks from the tags, plays and lists, over a made-up library. Made-up names only. */
class LikenessTest {
    private val drift = song("Music/Low Tide/01 Drift.mp3", artist = "Halden", album = "Low Tide", year = 2004, genre = "Indie Folk")
    private val ember = song("Music/Low Tide/02 Ember.mp3", artist = "Halden", album = "Low Tide", year = 2004, genre = "indie folk")
    private val cedar = song("Music/Mixed/Cedar.mp3", artist = "Mira Solen", album = "Cedar", year = 2006, genre = "Folk")
    private val siren = song("Music/Mixed/Siren.mp3", artist = "Kestrel", album = "Volt", year = 2019, genre = "Techno")
    private val lantern = song("Music/Other/Lantern.mp3", artist = "Odile Marsh", album = "Lantern", year = null, genre = null)
    private val qamar = song("Music/Other/Qamar.mp3", title = "قمر الليل", artist = "فرقة البحر", album = "Bahr", genre = null)
    private val loose = song("Music/Loose/Paper Kite.mp3", artist = "Bexley Rowe", album = "Kites", year = 2005, genre = "Dream Pop")
    private val songs = listOf(drift, ember, cedar, siren, lantern, qamar, loose)
    private val library = Library.of(songs, Settings())

    private fun likeness(
        follows: Map<String, List<Follow>> = emptyMap(),
        playlists: Map<String, List<String>> = emptyMap(),
        similar: Map<String, List<SimilarArtist>> = emptyMap(),
        artistGenres: Map<String, List<String>> = emptyMap(),
        lyrics: (Song) -> Script? = { null },
        loudness: (Song) -> Float? = { null },
    ) = Likeness(library, follows, playlists, similar, artistGenres, lyrics, loudness)

    // Genres

    @Test
    fun `genres are read in any case, split on their separators, and an ID3v1 number is its name`() {
        assertEquals(setOf("indie folk"), genreNames("  Indie FOLK "))
        assertEquals(setOf("rock", "pop"), genreNames("Rock/Pop"))
        assertEquals(setOf("hip hop", "r&b"), genreNames("Hip-Hop; RnB"))
        assertEquals(setOf("techno"), genreNames("(18)"))
        assertEquals(setOf("blues"), genreNames("0"))
        assertEquals(setOf("drum and bass"), genreNames("Drum n Bass"))
        // A tag that only starts with a number is its own name.
        assertEquals(setOf("80s"), genreNames("80s"))
        assertEquals(setOf("2 tone"), genreNames("2 Tone"))
        assertEquals(setOf("rock"), genreNames("(17)Rock"))
        assertEquals(emptySet<String>(), genreNames("  "))
        assertEquals(emptySet<String>(), genreNames(null))
    }

    @Test
    fun `digits after an ID3v1 number that make no number are part of the name, and the other genres are read`() {
        assertEquals(setOf("rock", "(255)99999999999", "pop"), genreNames("Rock/(255)99999999999/Pop"))
        assertEquals(setOf("99999999999"), genreNames("(17)99999999999"))
    }

    @Test
    fun `a genre belongs to its parent family`() {
        assertEquals("folk", genreFamily("indie folk"))
        assertEquals("electronic", genreFamily("techno"))
        assertEquals("electronic", genreFamily("deep house"))
        assertEquals("rock", genreFamily("post rock"))
        assertEquals("arabic", genreFamily("khaleeji"))
        assertNull(genreFamily("polka glitch"))
    }

    @Test
    fun `the same genre is a full match, the same family most of one, another family none, a missing genre unknown`() {
        val alike = likeness()
        assertEquals(1.0, alike.blocks(drift, ember).getValue(Block.GENRE)!!, 1e-9)
        assertEquals(0.6, alike.blocks(drift, cedar).getValue(Block.GENRE)!!, 1e-9)
        assertEquals(0.0, alike.blocks(drift, siren).getValue(Block.GENRE)!!, 1e-9)
        assertNull(alike.blocks(drift, lantern).getValue(Block.GENRE))
    }

    @Test
    fun `an untagged song takes its artist's MusicBrainz genres`() {
        val alike = likeness(artistGenres = mapOf("Odile Marsh" to listOf("Folk", "Singer-Songwriter")))
        assertEquals(setOf("folk", "singer songwriter"), alike.genres(lantern))
        assertEquals(1.0, alike.blocks(cedar, lantern).getValue(Block.GENRE)!!, 1e-9)
        assertEquals(setOf("indie folk"), alike.genres(drift))
    }

    @Test
    fun `how many songs share a family is counted from the tags and MusicBrainz, never the lyrics`() {
        var asked = 0
        val alike = likeness(artistGenres = mapOf("Odile Marsh" to listOf("Folk")), lyrics = { asked++; null })
        assertEquals(4, alike.familySongs(drift))
        assertEquals(0, asked)
    }

    // Artists, years, scripts, loudness

    @Test
    fun `the same artist is a full match, a similar artist by how similar, others none`() {
        val alike = likeness(similar = mapOf("Halden" to listOf(SimilarArtist("Mira Solen", 0.5f))))
        assertEquals(1.0, alike.blocks(drift, ember).getValue(Block.ARTIST)!!, 1e-9)
        assertEquals(0.4, alike.blocks(drift, cedar).getValue(Block.ARTIST)!!, 1e-9)
        assertEquals(0.4, alike.blocks(cedar, drift).getValue(Block.ARTIST)!!, 1e-9)
        assertEquals(0.0, alike.blocks(drift, siren).getValue(Block.ARTIST)!!, 1e-9)
    }

    @Test
    fun `years close together are the same era, far apart not, missing unknown`() {
        val alike = likeness()
        assertEquals(1.0, alike.blocks(drift, ember).getValue(Block.ERA)!!, 1e-9)
        assertTrue(alike.blocks(drift, cedar).getValue(Block.ERA)!! > 0.8)
        assertEquals(0.0, alike.blocks(drift, siren).getValue(Block.ERA)!!, 1e-9)
        assertNull(alike.blocks(drift, lantern).getValue(Block.ERA))
    }

    @Test
    fun `the script comes from the lyrics when known, else from the title and artist`() {
        assertEquals(Script.LATIN, scriptOf("Drift Halden"))
        assertEquals(Script.ARABIC, scriptOf(qamar.title + " " + qamar.artist))
        assertNull(scriptOf("1999 - 2"))
        val alike = likeness(lyrics = { if (it == lantern) Script.ARABIC else null })
        assertEquals(0.0, alike.blocks(drift, qamar).getValue(Block.SCRIPT)!!, 1e-9)
        assertEquals(1.0, alike.blocks(drift, ember).getValue(Block.SCRIPT)!!, 1e-9)
        assertEquals(1.0, alike.blocks(lantern, qamar).getValue(Block.SCRIPT)!!, 1e-9)
    }

    @Test
    fun `loudness counts only when both songs are tagged`() {
        val alike = likeness(loudness = { mapOf(drift to -7f, ember to -6f, siren to -1f)[it] })
        assertTrue(alike.blocks(drift, ember).getValue(Block.LOUDNESS)!! > 0.8)
        assertTrue(alike.blocks(drift, siren).getValue(Block.LOUDNESS)!! < 0.3)
        assertNull(alike.blocks(drift, cedar).getValue(Block.LOUDNESS))
    }

    // Lists and the graph

    @Test
    fun `songs in one playlist or one small folder are together`() {
        val alike = likeness(playlists = mapOf("p1" to listOf(drift.path, loose.path)))
        assertEquals(1.0, alike.blocks(drift, loose).getValue(Block.LISTS)!!, 1e-9)
        assertTrue(alike.blocks(cedar, siren).getValue(Block.LISTS)!! > 0.0)
        assertEquals(0.0, alike.blocks(drift, siren).getValue(Block.LISTS)!!, 1e-9)
    }

    @Test
    fun `the personal rank finds the songs played around a song, nearer ones higher, and none for a song never played with others`() {
        val follows = mapOf(
            drift.path to listOf(Follow(cedar.path, 4.0)),
            cedar.path to listOf(Follow(loose.path, 4.0)),
            siren.path to listOf(Follow(qamar.path, 1.0)),
        )
        val alike = likeness(follows = follows)
        val near = alike.blocks(drift, cedar).getValue(Block.GRAPH)!!
        val far = alike.blocks(drift, loose).getValue(Block.GRAPH)!!
        assertTrue("near $near, far $far", near > far && far > 0.0)
        assertEquals(0.0, alike.blocks(drift, siren).getValue(Block.GRAPH)!!, 1e-9)
        assertNull(alike.blocks(drift, lantern).getValue(Block.GRAPH))
    }

    @Test
    fun `a playlist links its songs in the graph too`() {
        val alike = likeness(playlists = mapOf("p1" to listOf(drift.path, siren.path)))
        assertTrue(alike.blocks(drift, siren).getValue(Block.GRAPH)!! > 0.0)
    }

    // The whole

    @Test
    fun `sim is 0 to 1, symmetric enough to rank, and a song alike in every block beats a stranger`() {
        val alike = likeness()
        val close = alike.sim(drift, ember)
        val stranger = alike.sim(drift, siren)
        assertTrue("close $close, stranger $stranger", close > stranger)
        assertTrue(close in 0.0..1.0 && stranger in 0.0..1.0)
    }

    @Test
    fun `what is unknown never looks like a perfect match`() {
        val alike = likeness()
        assertTrue(alike.sim(lantern, qamar) < 0.5)
    }

    // Version B (KJB 4.2 sa1): the sound analysis, with version A as a part

    @Test
    fun `version B is 0_45 the sound's cosine, 0_20 how close valence and arousal are, and 0_35 version A`() {
        val alike = likeness()
        val sound = mapOf(
            drift to SoundPoint(floatArrayOf(1f, 0f, 0f), valence = 0.0, arousal = 0.0),
            siren to SoundPoint(floatArrayOf(3f, 4f, 0f), valence = 1.0, arousal = 1.0),
            cedar to SoundPoint(floatArrayOf(-1f, 0f, 0f), valence = 0.0, arousal = 0.0),
        )
        val b = SoundLikeness(alike) { sound[it] }
        // Cosine 0.6; valence and arousal sqrt(2) apart: exp(-1).
        assertEquals(0.45 * 0.6 + 0.20 * exp(-1.0) + 0.35 * alike.sim(drift, siren), b.sim(drift, siren), 1e-9)
        // The same sound and mood: the most version A allows.
        assertEquals(0.45 + 0.20 + 0.35 * alike.sim(drift, drift), b.sim(drift, drift), 1e-9)
        // Opposite sounds count as not alike at all, never below.
        assertEquals(0.20 + 0.35 * alike.sim(drift, cedar), b.sim(drift, cedar), 1e-9)
    }

    @Test
    fun `a song the analysis has not reached is as alike as version A says`() {
        val alike = likeness()
        val b = SoundLikeness(alike) { if (it == drift) SoundPoint(floatArrayOf(1f), 0.0, 0.0) else null }
        assertEquals(alike.sim(drift, ember), b.sim(drift, ember), 1e-12)
        assertEquals(alike.sim(ember, drift), b.sim(ember, drift), 1e-12)
    }
}
