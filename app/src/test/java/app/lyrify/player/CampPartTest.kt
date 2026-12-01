package app.lyrify.player

import app.lyrify.huddle.Messages
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The host's side of a tap on a song of the Camp queue (pk1, [CampPart.pick]): which of its queue's songs plays now, found
 * among its next songs as its Camp's state names them to the members ([CampPart.playing]). Made-up names only.
 */
class CampPartTest {
    private fun song(title: String, book: Boolean = false, podcast: Boolean = false) =
        Song(SongRef("/storage/emulated/0/Music/$title.mp3"), title, "Kit Calloway", null, null, 200_000, null, null, null, null, "Music/", null, null, 1, null, isAudiobook = book, isPodcast = podcast)

    /** A queue of [songs] in their order, each its index + 100 as uid, playing the one at [index]. */
    private fun queue(songs: List<Song>, index: Int = 0) = Queue("q-1", SongsTabSource, songs.mapIndexed { at, song -> QueueItem(100L + at, song.ref) }, index)

    private suspend fun picked(songs: List<Song>, hashes: Map<String, String?>, hash: String, nth: Int, index: Int = 0, library: List<Song> = songs): Long? =
        CampPart.picked(queue(songs, index), { path -> library.firstOrNull { it.path == path } }, { hashes[it.title] }, hash, nth)

    @Test
    fun `a song queued twice plays the one the tap counted from the end, the songs before it passed over`() = runTest {
        val songs = listOf(song("Paper Lantern"), song("Gale"), song("Brass Bell"), song("Gale copy"), song("Night Ferry"))
        val hashes = mapOf("Paper Lantern" to "h-lantern", "Gale" to "h-gale", "Brass Bell" to "h-bell", "Gale copy" to "h-gale", "Night Ferry" to "h-ferry")
        assertEquals("the last one, none after it", 103L, picked(songs, hashes, "h-gale", 0))
        assertEquals(101L, picked(songs, hashes, "h-gale", 1))
        assertNull("no third", picked(songs, hashes, "h-gale", 2))
        assertEquals(104L, picked(songs, hashes, "h-ferry", 0))
        assertNull("a song not next", picked(songs, hashes, "h-moss", 0))
    }

    @Test
    fun `the song playing and those before it are never picked, only the ones after it`() = runTest {
        val songs = listOf(song("Gale"), song("Brass Bell"), song("Gale copy"), song("Night Ferry"))
        val hashes = mapOf("Gale" to "h-gale", "Brass Bell" to "h-bell", "Gale copy" to "h-gale", "Night Ferry" to "h-ferry")
        assertEquals(102L, picked(songs, hashes, "h-gale", 0, index = 1))
        assertNull(picked(songs, hashes, "h-gale", 1, index = 1))
        assertNull("the song playing", picked(songs, hashes, "h-gale", 0, index = 2))
    }

    @Test
    fun `books, podcasts and songs not in the library are not the Camp's, and past its 20 next songs none is picked`() = runTest {
        val book = song("Lantern Keeper 01", book = true)
        val podcast = song("Harbour Talk 7", podcast = true)
        val gone = song("Moved Away")
        val unread = song("Unread")
        val music = List(Messages.CAMP_NEXT_MAX) { song("Song $it") }
        val songs = listOf(song("Paper Lantern"), book, podcast, gone, unread) + music + song("Gale")
        val gales = listOf("Song ${Messages.CAMP_NEXT_MAX - 2}", "Song ${Messages.CAMP_NEXT_MAX - 1}", "Gale", book.title, podcast.title, gone.title)
        val hashes = music.associate { it.title to "h-${it.title}" } + gales.associateWith { "h-gale" } + (unread.title to null)
        // The Camp's next songs are the first 20 music songs of the library after the one playing, Unread's slot among them
        // though its audio cannot be read, as its state names them: the last Gale it knows is the 19th of them.
        val last = 100L + 5 + Messages.CAMP_NEXT_MAX - 2
        assertEquals(last, picked(songs, hashes, "h-gale", 0, library = songs - gone))
        assertNull("the book, the podcast and the song gone are none of them", picked(songs, hashes, "h-gale", 1, library = songs - gone))
        assertEquals(105L, picked(songs, hashes, "h-Song 0", 0, library = songs - gone))
    }
}
