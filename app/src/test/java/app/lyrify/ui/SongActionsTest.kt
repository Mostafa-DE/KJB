package app.lyrify.ui

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.text.TextRange
import app.lyrify.R
import app.lyrify.library.CollectionKind
import app.lyrify.library.FavouriteCollection
import app.lyrify.library.Library
import app.lyrify.library.Playlist
import app.lyrify.library.PlaylistStore
import app.lyrify.library.PlaylistsState
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.player.NoPlayback
import app.lyrify.player.PlayNextTo
import app.lyrify.player.PlaybackCommands
import app.lyrify.player.QueueAdded
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.QueueTarget
import app.lyrify.player.SourceKind
import app.lyrify.player.Undo
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The one door (SongActions.kt): the song sheet's rows, Add to's targets, and every change's toast with its Undo; the sheets are SongMenuSheetTest's. Made-up names only. */
class SongActionsTest {
    private val lantern = song("Music/Harbour Glass/01 Paper Lantern.mp3", id = 11)
    private val bell = song("Music/Harbour Glass/02 Tide Bell.mp3", id = 12)
    private val water = song("Music/Night Ferry/01 Low Water.mp3", id = 13)

    /** playlists.json in memory: every change as PlaylistsState makes it; [fail] makes every write fail, [unread] every read. */
    private class MemoryPlaylists(var now: PlaylistsState = PlaylistsState(), var fail: Boolean = false, var unread: Boolean = false) : PlaylistStore {
        private var ids = 0
        override val state: Flow<PlaylistsState> = flow { emit(if (unread) PlaylistsState.UNREADABLE else now) }
        override val songs: Flow<List<SongRef>> = state.map { it.favouriteSongs }
        override val collections: Flow<List<FavouriteCollection>> = state.map { it.favouriteCollections }

        private fun write(change: (PlaylistsState) -> PlaylistsState): Boolean = !fail && run {
            now = change(now)
            true
        }

        override suspend fun stored(): PlaylistsState? = now.takeUnless { unread }

        override suspend fun setSongs(songs: List<SongRef>, favourite: Boolean) = write { it.favourite(songs, favourite) }

        override suspend fun setCollection(collection: FavouriteCollection, favourite: Boolean) = write { it.favourite(collection, favourite) }

        override suspend fun create(name: String, songs: List<SongRef>): Playlist? {
            val playlist = Playlist("new${++ids}", name.trim(), songs, createdAt = ids.toLong())
            return playlist.takeIf { name.isNotBlank() && write { it.put(playlist) } }
        }

        override suspend fun rename(id: String, name: String) = write { it.rename(id, name) }

        override suspend fun add(id: String, songs: List<SongRef>) = write { it.add(id, songs) }

        override suspend fun removeAt(id: String, positions: Set<Int>) = write { it.removeAt(id, positions) }

        override suspend fun delete(id: String) = write { it.delete(id) }

        override suspend fun arrange(id: String, order: List<SongRef>) = write { it.arrange(id, order) }

        override suspend fun arrangeFavourites(order: List<SongRef>) = write { it.arrangeFavourites(order) }

        override suspend fun put(playlist: Playlist) = write { it.put(playlist) }

        override suspend fun edit(id: String, change: (Playlist) -> Playlist) = write { state -> state.playlist(id)?.let { state.put(change(it)) } ?: state }

        override suspend fun update(change: (PlaylistsState) -> PlaylistsState) = write(change)

        override suspend fun forget(paths: Set<String>) = write { it.forget(paths) }
    }

    /** The player made up: it records what was asked and hands out Undos that record being used. */
    private class FakePlayback : PlaybackCommands {
        val undone = mutableListOf<String>()
        var named: QueueAdded? = null
        override val queues: StateFlow<List<QueueTarget>> = MutableStateFlow(emptyList())

        override fun play(songs: List<SongRef>, start: Int, source: QueueSource) = Unit

        override fun shuffle(songs: List<SongRef>, source: QueueSource) = Unit

        override fun playNext(songs: List<SongRef>): Undo = Undo { undone += "next" }

        override fun addToQueue(songs: List<SongRef>): Undo = Undo { undone += "queue" }

        override fun addToQueue(id: String, songs: List<SongRef>): QueueAdded? = named

        override fun newQueue(name: String, songs: List<SongRef>, source: QueueSource?): Undo = Undo { undone += "new $name" }

        override fun keepMood(song: SongRef, source: QueueSource) = Unit
    }

    private val roadTrip = Playlist("p1", "Road trip", listOf(lantern.ref), createdAt = 1)
    private val sunday = Playlist("p2", "Sunday chores", emptyList(), createdAt = 2)

    // The song sheet: every list's "⋯" is the player's (ux1, the owner's 4.2 notes item 6)

    /** The rows a list's "⋯" had in 4.2 for a song with every page and slot, the song sheet's. */
    private val listRows = listOf(
        SheetRow.PLAY_NEXT, SheetRow.ADD_TO, SheetRow.MORE_LIKE, SheetRow.KEEP_MOOD, SheetRow.FAVOURITE, SheetRow.LYRICS, SheetRow.TONE, SheetRow.CUT, SheetRow.SHARE,
        SheetRow.SEND, SheetRow.SONG_INFO, SheetRow.EDIT_TAGS, SheetRow.BOOK, SheetRow.COVERS_TAGS, SheetRow.HIDE, SheetRow.MOVE_TO_TRASH,
    )

    /** Each place's 4.2 rows, and whether its song is a suggestion: a queue's song had a menu of its own. */
    private val before = listOf(
        Triple(SheetPlace.List, false, listRows),
        Triple(SheetPlace.Playlist("p1", 0), false, listRows + SheetRow.REMOVE_FROM_PLAYLIST),
        Triple(SheetPlace.Suggestion(), true, listRows + listOf(SheetRow.NOT_NOW, SheetRow.NEVER, SheetRow.WHY)),
        Triple(SheetPlace.Queue("q1", 7), false, listOf(SheetRow.REMOVE_FROM_QUEUE)),
        Triple(SheetPlace.Queue("q1", 7), true, listOf(SheetRow.NOT_NOW, SheetRow.NEVER, SheetRow.MORE_LIKE, SheetRow.WHY, SheetRow.REMOVE_FROM_QUEUE)),
    )

    /** The player's own rows: what changes how the song playing plays, and its bookmarks. */
    private val playerOnly = listOf(SheetRow.SPEED, SheetRow.SLEEP, SheetRow.REPEAT_PART, SheetRow.BOOKMARK, SheetRow.BOOKMARKS, SheetRow.PLAY_ON, SheetRow.EQUALIZER)

    @Test
    fun `no action a list's menu had before is lost from its song sheet`() {
        before.forEach { (place, suggested, rows) ->
            val now = sheetRows(place, album = true, artist = true, coversTags = true, cut = true, suggested = suggested)
            assertEquals("$place, suggested $suggested", emptyList<SheetRow>(), rows - now.toSet())
        }
    }

    @Test
    fun `a list's song sheet is the player's, Add to, Share and Send on top, then its parts in the player's order`() {
        val all = sheetRows(SheetPlace.List, album = true, artist = true, coversTags = true, cut = true)
        assertEquals(
            mapOf(
                SheetPart.TOP to listOf(SheetRow.ADD_TO, SheetRow.SHARE, SheetRow.SEND),
                SheetPart.WIDE to listOf(SheetRow.FAVOURITE),
                SheetPart.GO_TO to listOf(SheetRow.ALBUM, SheetRow.ARTIST, SheetRow.MORE_LIKE),
                SheetPart.PLAYBACK to listOf(SheetRow.PLAY_NEXT, SheetRow.KEEP_MOOD),
                SheetPart.EDIT to listOf(SheetRow.LYRICS, SheetRow.TONE, SheetRow.CUT, SheetRow.SONG_INFO, SheetRow.EDIT_TAGS, SheetRow.COVERS_TAGS, SheetRow.BOOK),
                SheetPart.TRASH to listOf(SheetRow.HIDE, SheetRow.MOVE_TO_TRASH),
            ),
            all.groupBy { it.part },
        )
        assertEquals(all.groupBy { it.part }.values.flatten(), all)
        // Every place, a suggestion too: the big buttons first, every part in its order, Move to trash last.
        before.forEach { (place, suggested, _) ->
            val rows = sheetRows(place, album = false, artist = false, coversTags = false, suggested = suggested)
            assertEquals(listOf(SheetRow.ADD_TO, SheetRow.SHARE, SheetRow.SEND), rows.take(3))
            assertEquals(rows.sortedBy { it.part }, rows)
            assertEquals(SheetRow.MOVE_TO_TRASH, rows.last())
        }
        // A suggestion's own choices across the sheet, before the heart, under the big buttons.
        assertEquals(
            listOf(SheetRow.NOT_NOW, SheetRow.NEVER, SheetRow.WHY, SheetRow.FAVOURITE),
            sheetRows(SheetPlace.Suggestion(), album = false, artist = false, coversTags = false).filter { it.part == SheetPart.WIDE },
        )
    }

    @Test
    fun `the player's own rows show only in the player's sheet, and the lists' own never in it`() {
        before.forEach { (place, suggested, _) ->
            assertEquals(emptyList<SheetRow>(), sheetRows(place, album = true, artist = true, coversTags = true, cut = true, suggested = suggested).filter { it in playerOnly })
        }
        val player = playerMenuRows(song = true, album = true, artist = true, tone = true, cut = true, bookmarks = true)
        assertTrue(player.containsAll(playerOnly))
        assertEquals(
            emptyList<SheetRow>(),
            player.filter { it in listOf(SheetRow.PLAY_NEXT, SheetRow.FAVOURITE, SheetRow.LYRICS, SheetRow.EDIT_TAGS, SheetRow.COVERS_TAGS, SheetRow.BOOK, SheetRow.HIDE) },
        )
    }

    @Test
    fun `Remove from playlist shows only in a playlist and Remove from queue only in a queue`() {
        listOf(SheetPlace.List, SheetPlace.Suggestion(), SheetPlace.Playlist("p1", 2), SheetPlace.Queue("q1", 7)).forEach { place ->
            val rows = sheetRows(place, album = true, artist = true, coversTags = true, cut = true)
            assertEquals(place.toString(), place is SheetPlace.Playlist, SheetRow.REMOVE_FROM_PLAYLIST in rows)
            assertEquals(place.toString(), place is SheetPlace.Queue, SheetRow.REMOVE_FROM_QUEUE in rows)
        }
    }

    @Test
    fun `Go to album and Go to artist show when their pages exist, Cut for a song KJB can cut, a suggestion's choices for a suggestion`() {
        val bare = sheetRows(SheetPlace.List, album = false, artist = false, coversTags = false)
        assertFalse(SheetRow.ALBUM in bare || SheetRow.ARTIST in bare || SheetRow.CUT in bare || SheetRow.COVERS_TAGS in bare)
        assertEquals(listOf(SheetRow.MORE_LIKE), bare.filter { it.part == SheetPart.GO_TO })
        assertEquals(listOf(SheetRow.ARTIST, SheetRow.MORE_LIKE), sheetRows(SheetPlace.List, album = false, artist = true, coversTags = false).filter { it.part == SheetPart.GO_TO })
        // A queue's song is a suggestion only when Autoplay, Smart shuffle or a mood put it there.
        assertFalse(SheetRow.NOT_NOW in sheetRows(SheetPlace.Queue("q1", 7), album = false, artist = false, coversTags = false))
        assertTrue(SheetRow.NOT_NOW in sheetRows(SheetPlace.Queue("q1", 7), album = false, artist = false, coversTags = false, suggested = true))
        assertFalse(SheetRow.WHY in sheetRows(SheetPlace.Playlist("p1", 0), album = false, artist = false, coversTags = false))
    }

    // An album's or an artist's "⋯"

    @Test
    fun `an album's menu has Play next, Add to, Shuffle, Send to a friend, Go to artist, Covers and tags, then Edit album`() {
        assertEquals(
            listOf(CollectionRow.PLAY_NEXT, CollectionRow.ADD_TO, CollectionRow.SHUFFLE, CollectionRow.SEND, CollectionRow.GO_TO_ARTIST, CollectionRow.COVERS_TAGS, CollectionRow.EDIT_ALBUM),
            albumRows(artistPage = true, coversTags = true),
        )
        // An album artist without a page has no Go to artist; a phone without Covers & tags has no row for it.
        assertEquals(listOf(CollectionRow.PLAY_NEXT, CollectionRow.ADD_TO, CollectionRow.SHUFFLE, CollectionRow.SEND, CollectionRow.EDIT_ALBUM), albumRows(artistPage = false, coversTags = false))
        // A phone without the song sheets, Send, and Edit tags.
        assertEquals(listOf(CollectionRow.PLAY_NEXT, CollectionRow.SHUFFLE, CollectionRow.GO_TO_ARTIST), albumRows(artistPage = true, coversTags = false, addTo = false, send = false, edit = false))
    }

    @Test
    fun `an artist's menu has Play next, Add to, Shuffle, Rename artist and Merge with`() {
        assertEquals(
            listOf(CollectionRow.PLAY_NEXT, CollectionRow.ADD_TO, CollectionRow.SHUFFLE, CollectionRow.RENAME_ARTIST, CollectionRow.MERGE_WITH),
            artistRows(),
        )
        assertEquals(listOf(CollectionRow.PLAY_NEXT, CollectionRow.SHUFFLE), artistRows(addTo = false, edit = false))
    }

    @Test
    fun `each row of an album's or an artist's menu calls its own action, once`() {
        val calls = mutableListOf<String>()
        val actions = object : CollectionActions {
            override fun playNext() { calls += "play next" }

            override fun addTo() { calls += "add to" }

            override fun shuffle() { calls += "shuffle" }

            override fun send() { calls += "send" }

            override fun goToArtist() { calls += "go to artist" }

            override fun coversTags() { calls += "covers and tags" }

            override fun editAlbum() { calls += "edit album" }

            override fun renameArtist() { calls += "rename artist" }

            override fun mergeWith() { calls += "merge with" }
        }
        val expected = mapOf(
            CollectionRow.PLAY_NEXT to "play next",
            CollectionRow.ADD_TO to "add to",
            CollectionRow.SHUFFLE to "shuffle",
            CollectionRow.SEND to "send",
            CollectionRow.GO_TO_ARTIST to "go to artist",
            CollectionRow.COVERS_TAGS to "covers and tags",
            CollectionRow.EDIT_ALBUM to "edit album",
            CollectionRow.RENAME_ARTIST to "rename artist",
            CollectionRow.MERGE_WITH to "merge with",
        )
        for (row in CollectionRow.entries) {
            calls.clear()
            actions.act(row)
            assertEquals("$row", listOf(expected.getValue(row)), calls)
        }
    }

    // Add to

    @Test
    fun `Add to offers the queue playing first, then the other queues as the Queues page lists them, Favourites, then the playlists by name`() {
        val playing = QueueTarget("q0", "Album · Harbour Glass", 12, playing = true)
        val recent = QueueTarget("q1", "Folder · Rips", 30, playing = false)
        val kept = QueueTarget("q2", "Sunday chores", 8, playing = false)
        val older = QueueTarget("q3", "Road trip", 20, playing = false)
        assertEquals(
            listOf(
                AddTarget.PlayNext,
                AddTarget.AddToQueue(playing),
                AddTarget.Queue(recent),
                AddTarget.Queue(kept),
                AddTarget.Queue(older),
                AddTarget.NewQueue,
                AddTarget.Favourites,
                AddTarget.ToPlaylist(roadTrip),
                AddTarget.ToPlaylist(sunday),
                AddTarget.NewPlaylist,
            ),
            addTargets(listOf(playing, recent, kept, older), listOf(sunday, roadTrip)),
        )
        // A kept queue playing shows once, as the queue playing.
        val keptPlaying = kept.copy(playing = true)
        assertEquals(
            listOf(AddTarget.PlayNext, AddTarget.AddToQueue(keptPlaying), AddTarget.Queue(older), AddTarget.NewQueue, AddTarget.Favourites, AddTarget.NewPlaylist),
            addTargets(listOf(keptPlaying, older), emptyList()),
        )
        // With nothing playing, Play next and Add to queue make a queue of the songs.
        assertEquals(listOf(AddTarget.PlayNext, AddTarget.AddToQueue(null), AddTarget.NewQueue, AddTarget.Favourites, AddTarget.NewPlaylist), addTargets(emptyList(), emptyList()))
        // In a Camp this phone may add to, the Camp queue comes first (ma1).
        assertEquals(listOf(AddTarget.Camp, AddTarget.PlayNext, AddTarget.AddToQueue(null), AddTarget.NewQueue, AddTarget.Favourites, AddTarget.NewPlaylist), addTargets(emptyList(), emptyList(), camp = "c1"))
    }

    @Test
    fun `while this phone may add to its Camp, the Camp's own queue playing is not an Add to end, a queue of its own playing still is (tl3)`() {
        val campQueue = QueueTarget("q4", "Wren's Camp", 6, playing = true, camp = "c1")
        val older = QueueTarget("q3", "Road trip", 20, playing = false)
        assertEquals(
            listOf(AddTarget.Camp, AddTarget.PlayNext, AddTarget.Queue(older), AddTarget.NewQueue, AddTarget.Favourites, AddTarget.NewPlaylist),
            addTargets(listOf(campQueue, older), emptyList(), camp = "c1"),
        )
        // Stepped out with a queue of its own, or an earlier Camp's queue playing: that one is the queue playing.
        val own = older.copy(playing = true)
        assertEquals(AddTarget.AddToQueue(own), addTargets(listOf(own, campQueue.copy(playing = false)), emptyList(), camp = "c1")[2])
        assertEquals(AddTarget.AddToQueue(campQueue), addTargets(listOf(campQueue), emptyList(), camp = "c2")[2])
        assertEquals(AddTarget.AddToQueue(campQueue), addTargets(listOf(campQueue), emptyList())[1])
    }

    @Test
    fun `a member's Camp copy is no place while it may not add to the Camp, no Play next or Add to end while it plays, its own queue's kept stepped out (u3)`() {
        val campQueue = QueueTarget("q4", "Wren's Camp", 2, playing = true, camp = "c1")
        val older = QueueTarget("q3", "Road trip", 20, playing = false)
        assertEquals(
            listOf(AddTarget.Queue(older), AddTarget.NewQueue, AddTarget.Favourites, AddTarget.NewPlaylist),
            addTargets(listOf(campQueue, older), emptyList(), camp = null, copy = "c1", playNext = null),
        )
        // Stepped out to its own music: Play next and Add to end on that one, the copy not among the others.
        val own = older.copy(playing = true)
        assertEquals(
            listOf(AddTarget.PlayNext, AddTarget.AddToQueue(own), AddTarget.NewQueue, AddTarget.Favourites, AddTarget.NewPlaylist),
            addTargets(listOf(own, campQueue.copy(playing = false)), emptyList(), camp = null, copy = "c1"),
        )
        // A member that may add: Add to the Camp alone, as Play next would be Camp.add too (M-18), never Add to end of the copy.
        assertEquals(
            listOf(AddTarget.Camp, AddTarget.Queue(older), AddTarget.NewQueue, AddTarget.Favourites, AddTarget.NewPlaylist),
            addTargets(listOf(campQueue, older), emptyList(), camp = "c1", copy = "c1", playNext = PlayNextTo.CAMP),
        )
        // Listen on my own (STEPPED_OUT + OWN while playing the copy): Play next and Add to end act on that playing queue.
        assertEquals(
            listOf(AddTarget.PlayNext, AddTarget.AddToQueue(campQueue), AddTarget.Queue(older), AddTarget.NewQueue, AddTarget.Favourites, AddTarget.NewPlaylist),
            addTargets(listOf(campQueue, older), emptyList(), camp = null, copy = "c1", playingCopy = null),
        )
        // An earlier Camp's queue is a queue like any other.
        assertEquals(AddTarget.AddToQueue(campQueue), addTargets(listOf(campQueue), emptyList(), camp = null, copy = "c2")[1])
    }

    /** Sense audit M-18: while Wren hosts on the Camp's timeline, Play next is Camp.add too (rememberSongActions). */
    @Test
    fun `while Wren hosts the Camp, Add to has no Play next beside Add to the Camp`() {
        val campQueue = QueueTarget("q4", "Wren's Camp", 6, playing = true, camp = "c1")
        val older = QueueTarget("q3", "Road trip", 20, playing = false)
        assertEquals(
            listOf(AddTarget.Camp, AddTarget.Queue(older), AddTarget.NewQueue, AddTarget.Favourites, AddTarget.NewPlaylist),
            addTargets(listOf(campQueue, older), emptyList(), camp = "c1", playNext = PlayNextTo.CAMP),
        )
        assertTrue(AddTarget.PlayNext in addTargets(listOf(campQueue, older), emptyList(), camp = "c1"))
        val sheet = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/AddToSheet.kt").readText()
        assertTrue(sheet.contains("val playNext = rememberPlayNextTo()\n    val targets = remember(queues, ui.playlists.playlists, camp, copy, playingCopy, playNext) { addTargets(queues, ui.playlists.playlists, camp, copy, playingCopy, playNext) }"))
        assertTrue(sheet.contains("if (AddTarget.PlayNext in targets) LyrifyButton(stringResource(Res.string.lib_play_next)"))
    }

    /** Sense audit M-20: the queue playing's row and Add to end were both AddToQueue(playing). */
    @Test
    fun `Wren's Add to offers the queue playing once, as Add to end, with no row of its own`() {
        val sheet = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/AddToSheet.kt").readText().substringAfter("fun AddToSheet(").substringBefore("\n}\n")
        assertFalse(sheet.contains("lib_queue_playing"))
        assertTrue(sheet.contains("stringResource(if (playing != null) Res.string.lib_add_to_end else Res.string.lib_add_to_queue)"))
        assertFalse("lib_queue_playing" in File("src/main/res/values/strings_library.xml").readText())
    }

    /** Every Play next reads one rule ([rememberPlayNextTo]); with none, no row shows it. */
    @Test
    fun `with no Play next on this phone, no song's, album's, artist's or queue's More shows one`() {
        assertFalse(SheetRow.PLAY_NEXT in sheetRows(SheetPlace.List, album = true, artist = true, coversTags = true, playNext = false))
        assertTrue(SheetRow.PLAY_NEXT in sheetRows(SheetPlace.List, album = true, artist = true, coversTags = true))
        assertEquals(albumRows(artistPage = true, coversTags = true) - CollectionRow.PLAY_NEXT, albumRows(artistPage = true, coversTags = true, playNext = false))
        assertEquals(artistRows() - CollectionRow.PLAY_NEXT, artistRows(playNext = false))
        val host = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/SongSheetsHost.kt").readText()
        assertTrue(host.contains("val playNext = rememberPlayNextTo() != null"))
        assertTrue(host.contains("rows = sheetRows(step.place, album != null, artists.isNotEmpty(), features.coversTags, cut, suggested, playNext).filter(graph::offers),"))
        assertTrue(File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/SongActions.kt").readText().contains("camp.takeIf { playNext.value == PlayNextTo.CAMP }?.add(songs)"))
        val collections = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/CollectionPages.kt").readText()
        assertTrue(collections.contains("if (rememberPlayNextTo() == null) return null"))
        assertTrue(collections.contains("            playNext = playSongsNext != null,\n"))
        assertTrue(collections.contains("rows = artistRows(playNext = playSongsNext != null, "))
        val more = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/QueuesPage.kt").readText().substringAfter("private fun QueueMoreSheet(").substringBefore("\n}\n")
        assertTrue(more.contains("val playNext = rememberPlayNextTo()"))
        assertTrue(more.contains("if (playNext != null) ActionRow(glyph(Glyph.QUEUE_PLAY_NEXT)"))
        assertTrue(more.contains("if (playNext == PlayNextTo.CAMP) {"))
    }

    /** The player's queue commands on a real [QueueBook], as OwnPlayerPort runs them on the core. */
    private class BookPlayback(var book: QueueBook) : PlaybackCommands {
        private val picked = QueueSource(SourceKind.PICKED, "picked:9", "")
        override val queues: StateFlow<List<QueueTarget>> = MutableStateFlow(emptyList())

        override fun play(songs: List<SongRef>, start: Int, source: QueueSource) = Unit

        override fun shuffle(songs: List<SongRef>, source: QueueSource) = Unit

        override fun playNext(songs: List<SongRef>): Undo? = book.playNext(songs, picked, now = 9)?.let { edited ->
            book = edited.book
            Undo { book = book.restore(edited.queueId, edited.before) }
        }

        override fun addToQueue(songs: List<SongRef>): Undo? = book.addToCurrent(songs, picked, now = 9)?.takeIf { it.added > 0 }?.let { added ->
            book = added.book
            Undo { book = book.removeUids(added.queueId, added.uids) }
        }

        override fun addToQueue(id: String, songs: List<SongRef>): QueueAdded? = book.addTo(id, songs)?.let { added ->
            book = added.book
            QueueAdded(added.added, added.already, if (added.added > 0) Undo { book = book.removeUids(added.queueId, added.uids) } else null)
        }

        override fun newQueue(name: String, songs: List<SongRef>, source: QueueSource?): Undo? = null

        override fun keepMood(song: SongRef, source: QueueSource) = Unit
    }

    @Test
    fun `Add to end on the queue playing adds each song once, and says Already in its name for a song it has`() = runBlocking {
        val album = QueueSource(SourceKind.ALBUM, "album:harbour", "Harbour Glass")
        val start = QueueBook().play(listOf(lantern.ref, bell.ref), 0, album, now = 1).book.place(0, 42_000)
        val player = BookPlayback(start)
        val actions = SongActions(player, MemoryPlaylists())
        val playing = QueueTarget(start.currentId!!, "Harbour Glass", 2, playing = true)

        assertEquals(Said.AlreadyIn("Harbour Glass", 1), actions.addToEnd(playing, listOf(bell.ref))?.said)
        assertEquals(start, player.book)

        val added = actions.addToEnd(playing, listOf(lantern.ref, water.ref))
        assertEquals(Said.AddedTo("Harbour Glass", 1, already = 1), added?.said)
        assertEquals(listOf(lantern.path, bell.path, water.path), player.book.current!!.items.map { it.song.path })
        assertEquals(42_000L, player.book.current!!.positionMs)
        assertTrue(added?.undo?.invoke() == true)
        assertEquals(start.current!!.items, player.book.current!!.items)

        // Nothing playing: Add to queue makes a queue of the songs.
        val none = BookPlayback(QueueBook())
        assertEquals(Said.AddedToQueue, SongActions(none, MemoryPlaylists()).addToEnd(null, listOf(water.ref))?.said)
        assertEquals(listOf(water.path), none.book.current!!.items.map { it.song.path })
    }

    @Test
    fun `adding to a saved queue that is not playing changes that queue only`() = runBlocking {
        val album = QueueSource(SourceKind.ALBUM, "album:harbour", "Harbour Glass")
        val picked = QueueSource(SourceKind.PICKED, "picked:1", "")
        val playingBook = QueueBook().play(listOf(lantern.ref, bell.ref), 1, album, now = 1).book.place(1, 42_000)
        val start = playingBook.newQueue("Road trip", listOf(water.ref), picked, now = 2)!!.book
        val road = start.saved.single()
        val player = BookPlayback(start)
        val actions = SongActions(player, MemoryPlaylists())
        val target = QueueTarget(road, "Road trip", 1, playing = false)

        val added = actions.addToQueue(target, listOf(water.ref, lantern.ref))
        assertEquals(Said.AddedTo("Road trip", 1, already = 1), added?.said)
        assertEquals(listOf(water.path, lantern.path), player.book.queue(road)!!.items.map { it.song.path })
        // The queue playing, its place and the player's moves are as they were.
        assertEquals(start.currentId, player.book.currentId)
        assertEquals(start.current, player.book.current)
        assertEquals(start.jumps, player.book.jumps)
        assertEquals(Said.AlreadyIn("Road trip", 1), actions.addToQueue(target, listOf(lantern.ref))?.said)
        assertEquals(2, player.book.queue(road)!!.items.size)
    }

    @Test
    fun `a new playlist's name is the first one not taken`() {
        assertEquals("New playlist", nextName("New playlist", listOf("Road trip")))
        assertEquals("New playlist 3", nextName("New playlist", listOf("New playlist", "New playlist 2")))
    }

    // Selection

    @Test
    fun `selection keeps the list's order, whatever the order of the taps`() {
        val list = listOf(lantern, bell, water)
        val picked = SongSelection().toggle(water).toggle(lantern)
        assertTrue(picked.active)
        assertEquals(listOf(lantern, water), picked.picked(list))
        assertFalse(picked.allOf(list))
        val none = picked.toggle(water).toggle(lantern)
        assertFalse(none.active)
    }

    @Test
    fun `All selects every song, and again none, and songs that leave the list leave the selection`() {
        val list = listOf(lantern, bell, water)
        val all = SongSelection().toggle(bell).all(list)
        assertTrue(all.allOf(list))
        assertEquals(list, all.picked(list))
        assertFalse(all.all(list).active)
        assertEquals(SongSelection(setOf(lantern.path)), SongSelection(setOf(lantern.path, water.path)).within(listOf(lantern, bell)))
        // A playlist may hold a song twice: it is picked once.
        assertEquals(listOf(lantern), SongSelection(setOf(lantern.path)).picked(listOf(lantern, bell, lantern)))
    }

    @Test
    fun `a list still loading keeps the selection, and the list once loaded trims it`() {
        val picked = SongSelection(setOf(lantern.path, bell.path))

        assertEquals(picked, picked.within(null))
        assertEquals(SongSelection(setOf(lantern.path)), picked.within(listOf(lantern, water)))
        assertEquals(SongSelection(), picked.within(emptyList()))
    }

    @Test
    fun `a large selection or sheet stays out of the saved state, and a turn of the phone still finds it`() {
        fun <T : Any> roundTrip(saver: Saver<T, Any>, value: T): Pair<Any?, T?> {
            val saved = with(saver) { SaverScope { true }.save(value) }
            return saved to saved?.let(saver::restore)
        }
        val paths = (1..10_000).map { "Music/Made Up/Song $it.mp3" }

        val some = SongSelection(paths.take(SAVED_SONGS_MAX).toSet())
        val (savedSome, someBack) = roundTrip(SongSelection.Saver, some)
        assertEquals(SAVED_SONGS_MAX, (savedSome as List<*>).size)
        assertEquals(some, someBack)
        val all = SongSelection(paths.toSet())
        val (savedAll, allBack) = roundTrip(SongSelection.Saver, all)
        assertFalse(savedAll is Collection<*>)
        assertEquals(all, allBack)

        val menu = OpenSheet.Menu(lantern.ref)
        val (savedMenu, menuBack) = roundTrip(SongSheetsSaver, SongSheets(menu))
        assertTrue(savedMenu is String)
        assertEquals(menu, menuBack?.open)
        val addAll = OpenSheet.AddTo(paths.map { SongRef(it) }, null, "Songs")
        val (savedAddAll, addAllBack) = roundTrip(SongSheetsSaver, SongSheets(addAll))
        assertFalse(savedAddAll is String)
        assertEquals(addAll, addAllBack?.open)
    }

    // Toasts and Undo

    @Test
    fun `Play next and Add to queue say so and take it back`() = runBlocking {
        val player = FakePlayback()
        val actions = SongActions(player, MemoryPlaylists())
        val next = actions.playNext(listOf(lantern.ref), "Paper Lantern")
        assertEquals(Said.PlaysNext, next?.said)
        assertTrue(next?.undo?.invoke() == true)
        assertEquals(Said.AddedToQueue, actions.addToQueue(listOf(lantern.ref))?.said)
        assertEquals(listOf("next"), player.undone)
        // Nothing to say while the player has no queue.
        assertNull(SongActions(NoPlayback, MemoryPlaylists()).playNext(listOf(lantern.ref), "Paper Lantern"))
    }

    @Test
    fun `Play next while this phone hosts its Camp adds the songs to the Camp, up to 10, and says so, the player's queue as it was (tl3)`() = runBlocking {
        val player = BookPlayback(QueueBook())
        val sent = mutableListOf<List<SongRef>>()
        var takes = true
        val actions = SongActions(player, MemoryPlaylists()) { songs -> sent += songs; takes }
        val next = actions.playNext(listOf(lantern.ref), "Paper Lantern")
        assertEquals(Said.CampAdded(true, 1, "Paper Lantern"), next?.said)
        assertNull(next?.undo)
        val many = List(12) { SongRef("Music/Made Up/Song $it.mp3") }
        assertEquals(Said.CampAdded(true, 10, "12 songs"), actions.playNext(many, "12 songs")?.said)
        takes = false
        assertEquals(Said.CampAdded(false, 1, "Paper Lantern"), actions.playNext(listOf(lantern.ref), "Paper Lantern")?.said)
        assertEquals(listOf(listOf(lantern.ref), many, listOf(lantern.ref)), sent)
        assertEquals(QueueBook(), player.book)
        // Not hosting: the player's own Play next.
        assertEquals(Said.PlaysNext, SongActions(player, MemoryPlaylists()) { null }.playNext(listOf(lantern.ref), "Paper Lantern")?.said)
        assertEquals(listOf(lantern.path), player.book.current!!.items.map { it.song.path })
    }

    @Test
    fun `a named queue says how many were added and how many were there already`() = runBlocking {
        val player = FakePlayback()
        val actions = SongActions(player, MemoryPlaylists())
        val road = QueueTarget("q3", "Road trip", 20, playing = false)
        val songs = listOf(lantern.ref, bell.ref, water.ref)

        player.named = QueueAdded(added = 1, already = 2, undo = Undo { player.undone += "named" })
        val outcome = actions.addToQueue(road, songs)
        assertEquals(Said.AddedTo("Road trip", 1, already = 2), outcome?.said)
        outcome?.undo?.invoke()
        assertEquals(listOf("named"), player.undone)

        player.named = QueueAdded(added = 0, already = 3, undo = null)
        assertEquals(Said.AlreadyIn("Road trip", 3), actions.addToQueue(road, songs)?.said)
        assertNull(actions.addToQueue(road, songs)?.undo)

        val made = actions.newQueue("Picked · 3 songs", songs, null)
        assertEquals(Said.AddedTo("Picked · 3 songs", 3), made?.said)
    }

    @Test
    fun `adding to a playlist keeps doubles, and Undo puts the playlist back as it was`() = runBlocking {
        val store = MemoryPlaylists(PlaylistsState(listOf(roadTrip)))
        val actions = SongActions(NoPlayback, store)
        val outcome = actions.addToPlaylist(roadTrip, listOf(lantern.ref, bell.ref))
        assertEquals(Said.AddedTo("Road trip", 2), outcome.said)
        assertEquals(listOf(lantern.ref, lantern.ref, bell.ref), store.now.playlist("p1")?.songs)
        assertTrue(outcome.undo?.invoke() == true)
        assertEquals(roadTrip, store.now.playlist("p1"))
    }

    @Test
    fun `playlist Undo takes back only its own change, on the playlist as it is now`() = runBlocking {
        val trip = Playlist("p1", "Road trip", listOf(lantern.ref, bell.ref), createdAt = 1)
        val store = MemoryPlaylists(PlaylistsState(listOf(trip)))
        val actions = SongActions(NoPlayback, store)
        fun now() = checkNotNull(store.now.playlist("p1"))

        // Add: only the songs it appended go; a song added and a name given since stay.
        val added = actions.addToPlaylist(trip, listOf(water.ref, lantern.ref))
        store.add("p1", listOf(bell.ref))
        store.rename("p1", "Long road")
        assertTrue(added.undo?.invoke() == true)
        assertEquals(Playlist("p1", "Long road", listOf(lantern.ref, bell.ref, bell.ref), createdAt = 1), now())

        // Remove: the song goes back to its place, with a song added since.
        val removed = actions.removeFromPlaylist(now(), 0)
        store.add("p1", listOf(water.ref))
        assertTrue(removed.undo?.invoke() == true)
        assertEquals(listOf(lantern.ref, bell.ref, bell.ref, water.ref), now().songs)

        // Rename: the old name comes back while the new one stands, and nothing else changes.
        val renamed = actions.rename(now(), "Night drive")
        store.add("p1", listOf(lantern.ref))
        assertTrue(renamed.undo?.invoke() == true)
        assertEquals(Playlist("p1", "Long road", listOf(lantern.ref, bell.ref, bell.ref, water.ref, lantern.ref), createdAt = 1), now())
        val again = actions.rename(now(), "Night drive")
        store.rename("p1", "Dawn drive")
        again.undo?.invoke()
        assertEquals("Dawn drive", now().name)
    }

    // Hide (features 2026-11-15, item 6)

    /** settings.json in memory; [fail] makes every write fail. */
    private class MemorySettings(var now: Settings = Settings(), var fail: Boolean = false) : SettingsStore {
        override val settings: Flow<Settings> get() = flowOf(now)

        override suspend fun update(change: (Settings) -> Settings): Boolean = !fail && run {
            now = change(now)
            true
        }
    }

    @Test
    fun `Hide hides the songs, says Hidden, and Undo shows again only those it hid`() = runBlocking {
        val store = MemorySettings(Settings(library = LibrarySettings(hiddenSongs = listOf(water.ref))))
        val actions = SongActions(NoPlayback, MemoryPlaylists())

        val hidden = actions.hide(listOf(lantern.ref, water.ref, lantern.ref), store)
        assertEquals(Said.Hidden(2), hidden.said)
        // Each with its MediaStore id, so a rename or a move keeps it hidden.
        assertEquals(listOf(water.ref, lantern.ref), store.now.library.hiddenSongs)
        assertEquals(11L, store.now.library.hiddenSongs.last().mediaStoreId)
        // Another song hidden while the toast is up stays hidden; so does the one hidden before.
        actions.hide(listOf(bell.ref), store)
        assertTrue(hidden.undo?.invoke() == true)
        assertEquals(listOf(water.ref, bell.ref), store.now.library.hiddenSongs)
    }

    @Test
    fun `Unhide in Settings shows the songs again, with Undo, and a write that fails changes nothing`() = runBlocking {
        val store = MemorySettings(Settings(library = LibrarySettings(hiddenSongs = listOf(water.ref, lantern.ref))))
        val actions = SongActions(NoPlayback, MemoryPlaylists())

        val shown = actions.unhide(listOf(lantern.ref), store)
        assertEquals(Said.Unhidden(1), shown.said)
        assertEquals(listOf(water.ref), store.now.library.hiddenSongs)
        assertTrue(shown.undo?.invoke() == true)
        assertEquals(listOf(water.ref, lantern.ref), store.now.library.hiddenSongs)

        store.fail = true
        assertEquals(Said.NotSaved, actions.hide(listOf(bell.ref), store).said)
        assertEquals(listOf(water.ref, lantern.ref), store.now.library.hiddenSongs)
    }

    @Test
    fun `Hide folder adds it to Folders to skip, says so, and Undo takes it out again`() = runBlocking {
        val store = MemorySettings(Settings(library = LibrarySettings(foldersToSkip = listOf("Recordings"))))
        val actions = SongActions(NoPlayback, MemoryPlaylists())

        val hidden = actions.hideFolder("Music/Night Ferry", store)
        assertEquals(Said.FolderHidden, hidden.said)
        assertEquals(listOf("Recordings", "Music/Night Ferry"), store.now.library.foldersToSkip)
        assertTrue(hidden.undo?.invoke() == true)
        assertEquals(listOf("Recordings"), store.now.library.foldersToSkip)
    }

    @Test
    fun `the toasts say Hidden, how many songs, and Hidden songs is a short label`() {
        val app = File("src/main/res/values/strings_library_extras.xml").readText()
        val shared = File("../shared-ui/src/commonMain/composeResources/values/strings_library_extras.xml").readText()
        assertTrue("""<string name="lib_hide">Hide</string>""" in shared)
        assertTrue("""<string name="lib_hidden">Hidden</string>""" in shared)
        assertTrue("""<string name="lib_hide_folder">Hide folder</string>""" in shared)
        assertTrue("""<string name="lib_unhide">Unhide</string>""" in shared)
        assertTrue("""<string name="set_hidden">Hidden songs</string>""" in shared)
    }

    @Test
    fun `the heart adds the songs that are not favourites, or takes them all out, each with Undo`() = runBlocking {
        val store = MemoryPlaylists(PlaylistsState(favouriteSongs = listOf(lantern.ref)))
        val actions = SongActions(NoPlayback, store)

        val added = actions.favourite(listOf(lantern.ref, bell.ref), store.now.favouriteSongs)
        assertEquals(Said.Favourites(added = true), added.said)
        assertEquals(setOf(lantern.path, bell.path), store.now.favouriteSongs.map { it.path }.toSet())
        added.undo?.invoke()
        assertEquals(listOf(lantern.ref), store.now.favouriteSongs)

        val removed = actions.favourite(listOf(lantern.ref), store.now.favouriteSongs)
        assertEquals(Said.Favourites(added = false), removed.said)
        assertEquals(emptyList<SongRef>(), store.now.favouriteSongs)
        removed.undo?.invoke()
        assertEquals(listOf(lantern.ref), store.now.favouriteSongs)
    }

    @Test
    fun `after a failed read, which shows no hearts, Undo takes off only what the tap put on`() = runBlocking {
        val album = FavouriteCollection(CollectionKind.ALBUM, """["Kit Calloway","Harbour Glass"]""")
        val store = MemoryPlaylists(PlaylistsState(favouriteSongs = listOf(lantern.ref), favouriteCollections = listOf(album)))
        val actions = SongActions(NoPlayback, store)

        val both = actions.favourite(listOf(lantern.ref, bell.ref), PlaylistsState.UNREADABLE.favouriteSongs)
        assertEquals(Said.Favourites(added = true), both.said)
        both.undo?.invoke()
        assertEquals(listOf(lantern.ref), store.now.favouriteSongs)

        assertNull(actions.favourite(listOf(lantern.ref), PlaylistsState.UNREADABLE.favouriteSongs).undo)
        assertNull(actions.favourite(album, on = true).undo)
        assertEquals(listOf(album), store.now.favouriteCollections)

        // Not even read right before the change: nobody knows what it changed.
        store.unread = true
        assertNull(actions.favourite(listOf(lantern.ref, water.ref), PlaylistsState.UNREADABLE.favouriteSongs).undo)
        assertNull(actions.favourite(album, on = true).undo)
        assertEquals(setOf(lantern.path, water.path), store.now.favouriteSongs.map { it.path }.toSet())
    }

    @Test
    fun `hearts taken off come back with Undo, also when nothing could be read right before`() = runBlocking {
        val album = FavouriteCollection(CollectionKind.ALBUM, """["Kit Calloway","Harbour Glass"]""")
        listOf(false, true).forEach { unread ->
            val store = MemoryPlaylists(PlaylistsState(favouriteSongs = listOf(lantern.ref, bell.ref), favouriteCollections = listOf(album)), unread = unread)
            val actions = SongActions(NoPlayback, store)

            val songs = actions.favourite(listOf(lantern.ref, bell.ref), listOf(lantern.ref, bell.ref))
            assertEquals(Said.Favourites(added = false), songs.said)
            assertEquals(emptyList<SongRef>(), store.now.favouriteSongs)
            songs.undo?.invoke()
            assertEquals("unread $unread", setOf(lantern.path, bell.path), store.now.favouriteSongs.map { it.path }.toSet())

            val collection = actions.favourite(album, on = false)
            assertEquals(Said.Favourites(added = false), collection.said)
            assertEquals(emptyList<FavouriteCollection>(), store.now.favouriteCollections)
            collection.undo?.invoke()
            assertEquals("unread $unread", listOf(album), store.now.favouriteCollections)
        }
    }

    @Test
    fun `a double tap while playlists_json can't be read saves the heart, with no Undo that could take an old one off`() = runBlocking {
        val album = FavouriteCollection(CollectionKind.ALBUM, """["Kit Calloway","Harbour Glass"]""")
        // A heart kept on a whole tag of two artists stands for each of them, which nobody can know here.
        val duet = FavouriteCollection(CollectionKind.ARTIST, "Kit Calloway, Mira Solen")
        val library = Library.of(listOf(song("Music/a/Tin Roof.mp3", artist = "Kit Calloway, Mira Solen")), Settings())
        val store = MemoryPlaylists(PlaylistsState(favouriteSongs = listOf(lantern.ref), favouriteCollections = listOf(album, duet)), unread = true)
        val actions = SongActions(NoPlayback, store)
        listOf(FavouriteTarget.Song(lantern.ref), FavouriteTarget.Song(bell.ref), FavouriteTarget.album(album.key), FavouriteTarget.artist("Mira Solen")).forEach {
            val outcome = actions.addFavourite(it, PlaylistsState.UNREADABLE, library)
            assertEquals("$it", Said.Favourites(added = true), outcome.said)
            assertNull("$it", outcome.undo)
        }
        assertEquals(listOf(lantern.path, bell.path), store.now.favouriteSongs.map { it.path }.sorted())
        assertEquals(setOf(album, duet, FavouriteCollection(CollectionKind.ARTIST, "Mira Solen")), store.now.favouriteCollections.toSet())

        store.fail = true
        val unsaved = actions.addFavourite(FavouriteTarget.Song(water.ref), PlaylistsState.UNREADABLE, library)
        assertEquals(Said.NotSaved, unsaved.said)
        assertNull(unsaved.undo)
    }

    @Test
    fun `a double tap only adds, so a song not yet a favourite comes with Undo and one already there stays and says so`() = runBlocking {
        val store = MemoryPlaylists(PlaylistsState(favouriteSongs = listOf(lantern.ref)))
        val actions = SongActions(NoPlayback, store)

        val added = actions.addFavourite(FavouriteTarget.Song(bell.ref), store.now, library = null)
        assertEquals(Said.Favourites(added = true), added.said)
        assertEquals(listOf(bell.ref, lantern.ref), store.now.favouriteSongs)
        assertEquals(true, added.undo?.invoke())
        assertEquals(listOf(lantern.ref), store.now.favouriteSongs)

        val already = actions.addFavourite(FavouriteTarget.Song(lantern.ref), store.now, library = null)
        assertEquals(Said.AlreadyFavourite, already.said)
        assertNull(already.undo)
        assertEquals(listOf(lantern.ref), store.now.favouriteSongs)
    }

    @Test
    fun `a double tap on an album, artist or playlist only adds, and an artist a whole tag's heart stands for is one already`() = runBlocking {
        val album = FavouriteCollection(CollectionKind.ALBUM, """["Kit Calloway","Harbour Glass"]""")
        // A heart kept on a whole tag of two artists stands for each of them (ArtistNames.kt).
        val duet = FavouriteCollection(CollectionKind.ARTIST, "Kit Calloway, Mira Solen")
        val library = Library.of(listOf(song("Music/a/Tin Roof.mp3", artist = "Kit Calloway, Mira Solen")), Settings())
        val store = MemoryPlaylists(PlaylistsState(listOf(roadTrip), favouriteCollections = listOf(duet)))
        val actions = SongActions(NoPlayback, store)

        val added = actions.addFavourite(FavouriteTarget.album(album.key), store.now, library)
        assertEquals(Said.Favourites(added = true), added.said)
        assertEquals(listOf(album, duet), store.now.favouriteCollections)
        assertEquals(true, added.undo?.invoke())
        assertEquals(listOf(duet), store.now.favouriteCollections)

        val artist = actions.addFavourite(FavouriteTarget.artist("Mira Solen"), store.now, library)
        assertEquals(Said.AlreadyFavourite, artist.said)
        assertNull(artist.undo)
        assertEquals(listOf(duet), store.now.favouriteCollections)

        assertEquals(Said.Favourites(added = true), actions.addFavourite(FavouriteTarget.playlist("p1"), store.now, library).said)
        assertEquals(Said.AlreadyFavourite, actions.addFavourite(FavouriteTarget.playlist("p1"), store.now, library).said)
        assertEquals(listOf(FavouriteCollection(CollectionKind.PLAYLIST, "p1"), duet), store.now.favouriteCollections)
    }

    @Test
    fun `a double tap's favourite that could not be stored says so and offers no Undo`() = runBlocking {
        val store = MemoryPlaylists(fail = true)
        val actions = SongActions(NoPlayback, store)
        listOf(
            actions.addFavourite(FavouriteTarget.Song(bell.ref), store.now, library = null),
            actions.addFavourite(FavouriteTarget.album("""["Kit Calloway","Harbour Glass"]"""), store.now, library = null),
        ).forEach {
            assertEquals(Said.NotSaved, it.said)
            assertNull(it.undo)
        }
    }

    @Test
    fun `a collection's heart, a new playlist, Remove from playlist and Delete each take back`() = runBlocking {
        val store = MemoryPlaylists(PlaylistsState(listOf(roadTrip)))
        val actions = SongActions(NoPlayback, store)
        val album = FavouriteCollection(CollectionKind.ALBUM, """["Kit Calloway","Harbour Glass"]""")

        val hearted = actions.favourite(album, on = true)
        assertEquals(Said.Favourites(added = true), hearted.said)
        hearted.undo?.invoke()
        assertEquals(emptyList<FavouriteCollection>(), store.now.favouriteCollections)

        val made = actions.newPlaylist("Late drive", listOf(water.ref))
        assertEquals(Said.AddedTo("Late drive", 1), made.said)
        made.undo?.invoke()
        assertEquals(listOf("p1"), store.now.playlists.map { it.id })
        assertEquals(Said.Made("Empty one"), actions.newPlaylist("Empty one", emptyList()).said)

        val removed = actions.removeFromPlaylist(roadTrip, 0)
        assertEquals(Said.RemovedFrom("Road trip"), removed.said)
        assertEquals(emptyList<SongRef>(), store.now.playlist("p1")?.songs)
        removed.undo?.invoke()
        assertEquals(roadTrip, store.now.playlist("p1"))

        val deleted = actions.delete(roadTrip)
        assertEquals(Said.PlaylistDeleted, deleted.said)
        assertNull(store.now.playlist("p1"))
        deleted.undo?.invoke()
        assertEquals(roadTrip, store.now.playlist("p1"))
        assertEquals(Said.Renamed, actions.rename(roadTrip, "Long road").said)
        assertEquals("Long road", store.now.playlist("p1")?.name)
    }

    @Test
    fun `a playlist deleted from its page opens again with its Undo, and not when the Undo could not be stored`() = runBlocking {
        val store = MemoryPlaylists(PlaylistsState(listOf(roadTrip)))
        val actions = SongActions(NoPlayback, store)
        var reopened = 0
        val deleted = actions.delete(roadTrip) { reopened++ }
        assertEquals(Said.PlaylistDeleted, deleted.said)
        assertEquals(0, reopened)
        assertEquals(true, deleted.undo?.invoke())
        assertEquals(roadTrip, store.now.playlist("p1"))
        assertEquals(1, reopened)

        val failing = MemoryPlaylists(PlaylistsState(listOf(roadTrip)))
        val undo = SongActions(NoPlayback, failing).delete(roadTrip) { reopened++ }.undo!!
        failing.fail = true
        assertEquals(false, undo())
        assertEquals(1, reopened)
    }

    @Test
    fun `a change that could not be stored says so and offers no Undo`() = runBlocking {
        val store = MemoryPlaylists(PlaylistsState(listOf(roadTrip)), fail = true)
        val actions = SongActions(NoPlayback, store)
        listOf(
            actions.addToPlaylist(roadTrip, listOf(bell.ref)),
            actions.favourite(listOf(bell.ref), emptyList()),
            actions.newPlaylist("Late drive", emptyList()),
            actions.delete(roadTrip),
        ).forEach {
            assertEquals(Said.NotSaved, it.said)
            assertNull(it.undo)
        }
    }

    @Test
    fun `a move in a custom order is stored at once with no toast, and says when it could not be`() = runBlocking {
        val store = MemoryPlaylists(PlaylistsState(listOf(roadTrip.copy(songs = listOf(lantern.ref, bell.ref, water.ref))), favouriteSongs = listOf(water.ref, bell.ref)))
        val actions = SongActions(NoPlayback, store)

        assertNull(actions.arrange(roadTrip, listOf(water.ref, lantern.ref, bell.ref)))
        assertNull(actions.arrangeFavourites(listOf(bell.ref, water.ref)))
        assertEquals(listOf(water.ref, lantern.ref, bell.ref), store.now.playlist("p1")?.songs)
        assertEquals(listOf(bell.ref, water.ref), store.now.favouriteSongs)

        store.fail = true
        assertEquals(Said.NotSaved, actions.arrange(roadTrip, listOf(lantern.ref, water.ref, bell.ref))?.said)
        assertEquals(Said.NotSaved, actions.arrangeFavourites(listOf(water.ref, bell.ref))?.said)
        assertEquals(listOf(water.ref, lantern.ref, bell.ref), store.now.playlist("p1")?.songs)
    }
}
