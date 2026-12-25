package app.lyrify.ui

import androidx.compose.ui.unit.dp
import app.lyrify.R
import app.lyrify.data.LedgerEntry
import app.lyrify.data.LyricsStatus
import app.lyrify.library.SongRef
import app.lyrify.library.song
import app.lyrify.lyrics.LrcLine
import app.lyrify.player.PlayerUi
import app.lyrify.player.QueueBook
import app.lyrify.player.QueueSource
import app.lyrify.player.Repeat
import app.lyrify.player.ShuffleStep
import app.lyrify.player.SourceKind
import app.lyrify.player.Transport
import app.lyrify.player.playerUi
import app.lyrify.player.seekTarget
import app.lyrify.settings.LibrarySettings
import app.lyrify.settings.PlaybackSettings
import app.lyrify.settings.PlayerUiSettings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The player screen's rules, as pure functions: the seek buttons, the flip side, the Now bar, the lyrics panel. Made-up names and lines only. */
class PlayerScreenTest {
    // The seek buttons ("Skip amounts")

    @Test
    fun `the seek buttons show the chosen amounts, 15 included, with the default for anything else`() {
        assertEquals(R.drawable.ic_replay_30, seekIcon(back = true, seconds = PlaybackSettings().skipBackSeconds))
        assertEquals(R.drawable.ic_forward_10, seekIcon(back = false, seconds = PlaybackSettings().skipForwardSeconds))
        assertEquals(
            listOf(R.drawable.ic_replay_5, app.lyrify.sharedui.R.drawable.ic_replay_10, app.lyrify.sharedui.R.drawable.ic_replay_15, R.drawable.ic_replay_30),
            PlaybackSettings.SKIP_SECONDS.map { seekIcon(back = true, seconds = it) },
        )
        assertEquals(
            listOf(app.lyrify.sharedui.R.drawable.ic_forward_5, R.drawable.ic_forward_10, app.lyrify.sharedui.R.drawable.ic_forward_15, app.lyrify.sharedui.R.drawable.ic_forward_30),
            PlaybackSettings.SKIP_SECONDS.map { seekIcon(back = false, seconds = it) },
        )
        assertEquals(R.drawable.ic_replay_30, seekIcon(back = true, seconds = 7))
        assertEquals(R.drawable.ic_forward_10, seekIcon(back = false, seconds = 7))
    }

    @Test
    fun `a seek button tapped jumps once on the lift, and held jumps from the short hold on, on every beat`() {
        // A tap: one jump, at the lift (no longer at the press, which may be the start of a drag down, review 2026-11-17).
        assertEquals(1, jumpsWhileHeld(0))
        assertEquals(1, jumpsWhileHeld(HOLD_DELAY_MS - 1))
        // Held: the first jump once the short hold has passed, then one every beat.
        assertEquals(1, jumpsWhileHeld(HOLD_DELAY_MS))
        assertEquals(1, jumpsWhileHeld(HOLD_DELAY_MS + HOLD_EVERY_MS - 1))
        assertEquals(2, jumpsWhileHeld(HOLD_DELAY_MS + HOLD_EVERY_MS))
        assertEquals(10, jumpsWhileHeld(HOLD_DELAY_MS + 9 * HOLD_EVERY_MS))
    }

    @Test
    fun `a jump stays inside the song`() {
        assertEquals(0L, seekTarget(12_000, 200_000, -30_000))
        assertEquals(200_000L, seekTarget(195_000, 200_000, 10_000))
        assertEquals(52_000L, seekTarget(42_000, 200_000, 10_000))
        assertEquals(52_000L, seekTarget(42_000, 0, 10_000))
    }

    // The flip area

    @Test
    fun `the player opens on the side shown last, and tells about the flip once, on the cover side`() {
        assertTrue(flipHintOnOpen(PlayerUiSettings(), book = false))
        assertFalse(flipHintOnOpen(PlayerUiSettings(flipHintShown = true), book = false))
        assertFalse(flipHintOnOpen(PlayerUiSettings(showLyrics = true), book = false))
    }

    @Test
    fun `a book shows its cover whatever side songs show, and the flip is told about on a song`() {
        assertTrue(showsLyrics(PlayerUiSettings(showLyrics = true), book = false, touring = false))
        assertFalse(showsLyrics(PlayerUiSettings(), book = false, touring = false))
        assertFalse(showsLyrics(PlayerUiSettings(showLyrics = true), book = true, touring = false))
        // The tour's lyrics step still turns it, onto the book's calm state.
        assertTrue(showsLyrics(PlayerUiSettings(), book = true, touring = true))
        assertFalse(flipHintOnOpen(PlayerUiSettings(), book = true))
    }

    @Test
    fun `the links and the progress bar keep 16 dp of clear space between their touch areas`() {
        assertTrue(linksToBarClearance(chips = false) >= 16.dp)
        assertTrue(linksToBarClearance(chips = true) >= 16.dp)
    }

    // The lyrics panel

    private val synced = "[00:01.000]Paper lanterns rise\n[00:04.500]Over the harbour glass\n[00:09.250]\n[00:10.000]And the ferry hums\n"

    @Test
    fun `a synced lrc shows its timed lines, plain text shows as it is, and without a file the ledger says why`() {
        val lines = (panelLyrics(synced, LyricsStatus.SYNCED) as PanelLyrics.Synced).lines
        assertEquals(listOf(LrcLine(1_000, "Paper lanterns rise"), LrcLine(4_500, "Over the harbour glass"), LrcLine(10_000, "And the ferry hums")), lines)
        assertEquals(PanelLyrics.Plain(listOf("Paper lanterns rise", "Over the harbour glass")), panelLyrics("[ar:Kit Calloway]\nPaper lanterns rise\nOver the harbour glass\n", LyricsStatus.EXISTING))
        assertEquals(PanelLyrics.Finding, panelLyrics(null, null))
        assertEquals(PanelLyrics.Finding, panelLyrics(null, LyricsStatus.WRITING))
        assertEquals(PanelLyrics.None, panelLyrics(null, LyricsStatus.NOT_FOUND))
        assertEquals(PanelLyrics.None, panelLyrics("   \n", LyricsStatus.SYNCED))
    }

    @Test
    fun `a book's part has no lyrics, its lrc is never read and LRCLIB never asked, whatever the ledger says`() = runTest {
        val path = "/storage/emulated/0/Audiobooks/Lantern Keeper/Lantern Keeper.m4b"
        // Looked up as a song before it became a book: LRCLIB has plain lyrics for it.
        val entry = LedgerEntry(path = path, title = "Lantern Keeper", durationMs = 200_000, status = LyricsStatus.PLAIN_ONLY, lrclibId = 42, updatedAt = 1)
        var reads = 0
        var asks = 0
        val lrc: suspend (String) -> String? = { reads++; null }
        val plain: suspend (Long) -> String? = { asks++; "Paper lanterns rise" }
        assertEquals(PanelLyrics.Book, songLyrics(path, entry, book = true, lrc, plain, tags = { null }))
        assertEquals(PanelLyrics.Book, songLyrics(path, null, book = true, lrc, plain, tags = { null }))
        assertEquals(0 to 0, reads to asks)
        assertNull(syncAction(PanelLyrics.Book))
        // The same file as a song: its lrc read, and without one the plain lyrics LRCLIB has.
        assertEquals(PanelLyrics.Plain(listOf("Paper lanterns rise")), songLyrics(path, entry, book = false, lrc, plain, tags = { null }))
        assertEquals(1 to 1, reads to asks)
        assertEquals(PanelLyrics.Finding, songLyrics(path, null, book = false, lrc, plain, tags = { null }))
    }

    @Test
    fun `a flip on a book's part, as the tour's cover chip makes, never changes the side kept for songs`() {
        val onLyrics = PlayerUiSettings(showLyrics = true, flipHintShown = true)
        assertEquals(onLyrics, flipped(onLyrics, lyrics = false, book = true))
        assertEquals(PlayerUiSettings(), flipped(PlayerUiSettings(), lyrics = true, book = true))
        // A song's flip is kept.
        assertEquals(onLyrics.copy(showLyrics = false), flipped(onLyrics, lyrics = false, book = false))
        assertEquals(PlayerUiSettings(showLyrics = true), flipped(PlayerUiSettings(), lyrics = true, book = false))
    }

    @Test
    fun `the player's menu offers Make a tone for a song, never for a book's part, whose lrc the editor would read`() {
        assertTrue(makesTone(book = false))
        assertFalse(makesTone(book = true))
        // Not known yet while the library is read: nothing that reads lyrics, as for Share lyrics.
        assertFalse(makesTone(book = null))
    }

    // The second row and the "⋯" (3.1, user 2026-11-18)

    @Test
    fun `the second row is Shuffle, Queue, the heart, Library and Repeat, and a book keeps the heart in the middle`() {
        val music = secondaryButtons(book = false, chapters = false, camp = false)
        assertEquals(listOf(PlayerButton.SHUFFLE, PlayerButton.QUEUE, PlayerButton.FAVOURITE, PlayerButton.LIBRARY, PlayerButton.REPEAT), music)
        // A book never shuffles or repeats: Chapters in Shuffle's place when it has some, room for the rest.
        assertEquals(listOf(PlayerButton.CHAPTERS, PlayerButton.QUEUE, PlayerButton.FAVOURITE, PlayerButton.LIBRARY, PlayerButton.ROOM), secondaryButtons(book = true, chapters = true, camp = false))
        assertEquals(listOf(PlayerButton.ROOM, PlayerButton.QUEUE, PlayerButton.FAVOURITE, PlayerButton.LIBRARY, PlayerButton.ROOM), secondaryButtons(book = true, chapters = false, camp = false))
        assertEquals(music, secondaryButtons(book = false, chapters = true, camp = false))
        // Five places whatever plays, the heart in the middle one; the sleep timer is in the "⋯" now.
        for (book in listOf(false, true)) for (chapters in listOf(false, true)) assertEquals(PlayerButton.FAVOURITE, secondaryButtons(book, chapters, camp = false)[2])
    }

    @Test
    fun `on the live Camp's queue Wren's second row keeps room for Shuffle and Repeat`() {
        // Sense fix round 2 (G1): the queue keeps the Camp's order and plays as Repeat off (onLiveCamp), so neither would
        // do anything. Listen on my own makes it Wren's own queue at the tap (PlayerCore.ownCopy): the usual row there.
        val room = listOf(PlayerButton.ROOM, PlayerButton.QUEUE, PlayerButton.FAVOURITE, PlayerButton.LIBRARY, PlayerButton.ROOM)
        assertEquals(room, secondaryButtons(book = false, chapters = false, camp = true))
        assertEquals(room, secondaryButtons(book = false, chapters = true, camp = true))
        val controls = java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerControls.kt").readText().substringAfter("fun SecondaryRow(")
        assertTrue(controls.contains("val liveCamp by connection.liveCamp.collectAsStateWithLifecycle()"))
        assertTrue(controls.contains("secondaryButtons(book != null, book?.chapters?.isNotEmpty() == true, onLiveCamp(ui.queue, liveCamp))"))
    }

    @Test
    fun `Wren's Repeat tap on the live Camp's queue keeps Repeat as they set it`() {
        // Sense fix round 2 (G1): that queue plays as Repeat off, so a tap there would only change the mode kept for later.
        val cycle = java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/OwnPlayerPort.kt").readText().substringAfter("fun cycleRepeat(): Repeat {").substringBefore("\n    }\n")
        assertTrue(cycle.trim().startsWith("if (onLiveCamp(core.book.value.current, liveCamp.value)) return core.repeat.value"))
        assertTrue(java.io.File("src/main/java/app/lyrify/player/PlayerConnection.kt").readText().contains("liveCamp = CampPart.liveCamp,"))
    }

    @Test
    fun `Smart shuffle's button is the suggestions teal, plain Shuffle's the coral, in light and dark, the compass badge kept`() {
        listOf(LightBrandColors, DarkBrandColors).forEach { brand ->
            assertEquals(brand.highlight, shuffleColor(ShuffleStep.SHUFFLE, brand))
            assertEquals(brand.suggestion, shuffleColor(ShuffleStep.SMART, brand))
            assertNotEquals(brand.highlight, brand.suggestion)
        }
        // The button draws its icon and its bar in that colour; Off stays the ink.
        assertTrue(
            java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerControls.kt").readText()
                .contains("on = step != ShuffleStep.OFF, badge = step == ShuffleStep.SMART, onColor = shuffleColor(step, LocalBrandColors.current)"),
        )
    }

    @Test
    fun `the player's menu has the sleep timer after Speed, and Song info and tags in one row for every song`() {
        val all = playerMenuRows(song = true, album = true, artist = true, tone = true, cut = true, bookmarks = true)
        // Every row of the player's own, in the song sheet's order (the lists' own rows are not the player's, ux1).
        assertEquals(
            listOf(
                SheetRow.ADD_TO, SheetRow.SHARE, SheetRow.SEND, SheetRow.ALBUM, SheetRow.ARTIST, SheetRow.MORE_LIKE, SheetRow.KEEP_MOOD, SheetRow.SPEED, SheetRow.SLEEP,
                SheetRow.REPEAT_PART, SheetRow.BOOKMARK, SheetRow.BOOKMARKS, SheetRow.PLAY_ON, SheetRow.EQUALIZER, SheetRow.TONE, SheetRow.CUT, SheetRow.SONG_INFO,
                SheetRow.MOVE_TO_TRASH,
            ),
            all,
        )
        assertEquals(SheetRow.SLEEP, all[all.indexOf(SheetRow.SPEED) + 1])
        assertEquals(SheetRow.MOVE_TO_TRASH, all.last())
        // More like this (v4) after Go to artist, for a song of the library.
        assertEquals(SheetRow.MORE_LIKE, all[all.indexOf(SheetRow.ARTIST) + 1])
        // Keep this mood (4.2) right after it, at the head of Playback.
        assertEquals(SheetRow.KEEP_MOOD, all[all.indexOf(SheetRow.MORE_LIKE) + 1])
        // A song of the library with no album or artist page, no lyrics, a book's part (no tone).
        assertEquals(
            listOf(
                SheetRow.ADD_TO, SheetRow.SHARE, SheetRow.SEND, SheetRow.MORE_LIKE, SheetRow.KEEP_MOOD, SheetRow.SPEED, SheetRow.SLEEP,
                SheetRow.REPEAT_PART, SheetRow.BOOKMARK, SheetRow.PLAY_ON, SheetRow.EQUALIZER, SheetRow.SONG_INFO, SheetRow.MOVE_TO_TRASH,
            ),
            playerMenuRows(song = true, album = false, artist = false, tone = false, cut = false),
        )
        // A file another app opened, not in the library: nothing KJB could write to, share or trash.
        assertEquals(
            listOf(SheetRow.ADD_TO, SheetRow.SPEED, SheetRow.SLEEP, SheetRow.REPEAT_PART, SheetRow.BOOKMARK, SheetRow.PLAY_ON, SheetRow.EQUALIZER, SheetRow.TONE, SheetRow.SONG_INFO),
            playerMenuRows(song = false, album = false, artist = false, tone = true, cut = false),
        )
    }

    // The "⋯" as a sheet in parts (PQ1, user feedback 2026-11-25 item 86)

    @Test
    fun `the player's menu comes in parts, Add to, Share and Send on top, then Go to, Playback and Edit, and Move to trash apart`() {
        val all = playerMenuRows(song = true, album = true, artist = true, tone = true, cut = true, bookmarks = true)
        assertEquals(
            mapOf(
                SheetPart.TOP to listOf(SheetRow.ADD_TO, SheetRow.SHARE, SheetRow.SEND),
                SheetPart.GO_TO to listOf(SheetRow.ALBUM, SheetRow.ARTIST, SheetRow.MORE_LIKE),
                SheetPart.PLAYBACK to listOf(SheetRow.KEEP_MOOD, SheetRow.SPEED, SheetRow.SLEEP, SheetRow.REPEAT_PART, SheetRow.BOOKMARK, SheetRow.BOOKMARKS, SheetRow.PLAY_ON, SheetRow.EQUALIZER),
                SheetPart.EDIT to listOf(SheetRow.TONE, SheetRow.CUT, SheetRow.SONG_INFO),
                SheetPart.TRASH to listOf(SheetRow.MOVE_TO_TRASH),
            ),
            all.groupBy { it.part },
        )
        // The parts show in their own order; none across the sheet (WIDE, the lists' heart and a suggestion's choices).
        assertEquals(SheetPart.entries - SheetPart.WIDE, all.groupBy { it.part }.keys.toList())
        // A file another app opened: Add to alone on top, no Go to, no trash.
        assertEquals(
            mapOf(
                SheetPart.TOP to listOf(SheetRow.ADD_TO),
                SheetPart.PLAYBACK to listOf(SheetRow.SPEED, SheetRow.SLEEP, SheetRow.REPEAT_PART, SheetRow.BOOKMARK, SheetRow.PLAY_ON, SheetRow.EQUALIZER),
                SheetPart.EDIT to listOf(SheetRow.SONG_INFO),
            ),
            playerMenuRows(song = false, album = false, artist = false, tone = false, cut = false).groupBy { it.part },
        )
    }

    @Test
    fun `Song info and tags opens Song info, which has Edit tags in it, so no action of the old menu is lost`() {
        val sheets = java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/SongSheets.kt").readText()
        val info = sheets.substringAfter("\nfun SongInfoSheet(").substringBefore("\n}\n")
        assertTrue(info.contains("Res.string.lib_edit_tags"))
        val actions = java.io.File("src/main/java/app/lyrify/ui/SongSheetsHost.kt").readText()
        assertTrue(actions.substringAfter("is OpenSheet.Info ->").substringBefore("\n            is OpenSheet").contains("FullScreen.EditTags"))
    }

    // The slim Next strip at the bottom of the player (PQ1, user feedback 2026-11-25 item 120)

    @Test
    fun `the Next strip names the song after the one playing, the first again with Repeat all at the end, else none`() {
        val songs = (1..3).map { SongRef("/storage/emulated/0/Music/Kite Weather/Lantern $it.mp3") }
        val queue = QueueBook().play(songs, 1, QueueSource(SourceKind.ALBUM, "album:kite", "Kite Weather"), now = 1).book.current!!
        assertEquals(queue.items[queue.index + 1], upNext(queue, Repeat.OFF))
        val last = queue.copy(index = queue.items.lastIndex)
        assertNull(upNext(last, Repeat.OFF))
        assertNull(upNext(last, Repeat.ONE))
        assertEquals(last.items.first(), upNext(last, Repeat.ALL))
        // A queue of one song has nothing next, even going round.
        val one = QueueBook().play(songs.take(1), 0, QueueSource(SourceKind.ALBUM, "album:kite", "Kite Weather"), now = 1).book.current!!
        assertNull(upNext(one, Repeat.ALL))
    }

    @Test
    fun `the player's menu has Bookmarks right after Bookmark, only while what plays has bookmarks`() {
        val marked = playerMenuRows(song = true, album = false, artist = false, tone = false, cut = false, bookmarks = true)
        assertEquals(SheetRow.BOOKMARKS, marked[marked.indexOf(SheetRow.BOOKMARK) + 1])
        // A file another app opened keeps its bookmarks too.
        assertTrue(SheetRow.BOOKMARKS in playerMenuRows(song = false, album = false, artist = false, tone = false, cut = false, bookmarks = true))
        assertFalse(SheetRow.BOOKMARKS in playerMenuRows(song = true, album = true, artist = true, tone = true, cut = true, bookmarks = false))
    }

    @Test
    fun `the player's menu has no Keep this mood while the live Camp's own queue plays, where it would do nothing`() {
        // 4.2 integration (a4's seam, int12's moodOn): Speed follows More like this at once, as Shuffle and Repeat go from the Camp's row.
        val camp = playerMenuRows(song = true, album = false, artist = true, tone = false, cut = false, mood = false)
        assertFalse(SheetRow.KEEP_MOOD in camp)
        assertEquals(SheetRow.SPEED, camp[camp.indexOf(SheetRow.MORE_LIKE) + 1])
        assertTrue(SheetRow.KEEP_MOOD in playerMenuRows(song = true, album = false, artist = false, tone = false, cut = false))
        // The sheet asks the queue playing against the live Camp, as Queues.moodOn does: a host's own queue keeps its tile.
        val sheet = java.io.File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/PlayerScreen.kt").readText().substringAfter("private fun PlayerMenuSheet(")
        assertTrue(sheet.contains("mood = !onLiveCamp(ui.queue, liveCamp)"))
    }

    @Test
    fun `the player's menu has Cut right after Make a tone, for a song of the library KJB can cut and no book's part`() {
        val rows = playerMenuRows(song = true, album = false, artist = false, tone = true, cut = true)
        assertEquals(SheetRow.CUT, rows[rows.indexOf(SheetRow.TONE) + 1])
        assertEquals(SheetRow.SONG_INFO, rows[rows.indexOf(SheetRow.CUT) + 1])
        assertFalse(SheetRow.CUT in playerMenuRows(song = true, album = false, artist = false, tone = true, cut = false))
        // One Share, first with Add to and Send, Song or Lyrics asked from it for a song with lyrics (ShareMenu): no Share lyrics row.
        val all = playerMenuRows(song = true, album = true, artist = true, tone = true, cut = true)
        assertEquals(listOf(SheetRow.ADD_TO, SheetRow.SHARE, SheetRow.SEND), all.take(3))
        // The song sheet's rule: a format the phone decodes, not a book.
        val harbour = song("Music/Kite Weather/Paper Harbour.mp3")
        assertTrue(cutsSong(harbour, book = false))
        assertTrue(cutsSong(song("Music/Kite Weather/Paper Harbour (live).FLAC"), book = false))
        assertFalse(cutsSong(harbour, book = true))
        // Not known yet as a song or a book while the library is read: no Cut, as no Make a tone.
        assertFalse(cutsSong(harbour, book = null))
        // A file another app opened is no song of the library, and the cutter takes only those.
        assertFalse(cutsSong(song = null, book = false))
        assertFalse(cutsSong(song("Music/Kite Weather/Paper Harbour.wma"), book = false))
    }

    @Test
    fun `a file not known yet as a song or a book has nothing read until the library tells`() = runTest {
        val path = "/storage/emulated/0/Music/Lantern Keeper/01 Lantern Keeper.mp3"
        val entry = LedgerEntry(path = path, title = "Lantern Keeper", durationMs = 200_000, status = LyricsStatus.PLAIN_ONLY, lrclibId = 42, updatedAt = 1)
        var reads = 0
        var asks = 0
        val lrc: suspend (String) -> String? = { reads++; null }
        val plain: suspend (Long) -> String? = { asks++; "Paper lanterns rise" }
        assertNull(songLyrics(path, entry, book = null, lrc, plain, tags = { null }))
        assertNull(songLyrics(path, null, book = null, lrc, plain, tags = { null }))
        assertEquals(0 to 0, reads to asks)
    }

    @Test
    fun `the current line is the last one that has started`() {
        val lines = (panelLyrics(synced, LyricsStatus.SYNCED) as PanelLyrics.Synced).lines
        assertEquals(-1, currentLine(lines, 999))
        assertEquals(0, currentLine(lines, 1_000))
        assertEquals(1, currentLine(lines, 9_999))
        assertEquals(2, currentLine(lines, 60_000))
        assertEquals(-1, currentLine(emptyList(), 5_000))
    }

    @Test
    fun `times read as minutes and seconds, hours when a song is that long`() {
        assertEquals("0:00", clock(0))
        assertEquals("1:42", clock(102_400))
        assertEquals("10:05", clock(605_999))
        assertEquals("1:02:03", clock(3_723_000))
        assertEquals("0:00", clock(-5))
    }

    // The Now bar's own song

    @Test
    fun `the Now bar shows KJB's own song, as the library names it, and its ring how far it is`() {
        val lantern = song("Music/Harbour Glass/01 Paper Lantern.mp3", title = "Paper Lantern", artist = "Kit Calloway", durationMs = 200_000)
        val book = QueueBook().play(listOf(lantern.ref), 0, QueueSource(SourceKind.ALBUM, "album:x", "Harbour Glass"), now = 1).book
        val queue = book.current!!
        val ui = PlayerUi(book, queue, queue.current!!, lantern, playing = true, positionMs = 50_000, at = 1_000, speed = 1f, durationMs = 200_000, repeat = Repeat.OFF, library = null)
        // Its path too, so the song's row in the lists shows it playing; no position, so the song is one value as it plays
        // and the shell that holds it is not recomposed by the clock (PW1). The ring reads the position as it draws.
        assertEquals(OwnNow("Paper Lantern", "Kit Calloway", SongArt(lantern.path), playing = true, path = lantern.path), ownNow(ui, LibrarySettings()))
        assertEquals(0.255f, ringShare(ui.positionAt(2_000), ui.durationMs), 0.0001f)
        assertEquals("01 Paper Lantern.mp3", ownNow(ui, LibrarySettings(showFileNames = true))!!.title)
        assertEquals("01 Paper Lantern.mp3", ownNow(ui.copy(song = null), LibrarySettings())!!.title)
        assertNull(ownNow(null, LibrarySettings()))
        // By the library's MediaStore id, so the bar's cover is read with one MediaStore call, no lookup by path (PW3).
        val known = lantern.copy(ref = SongRef(lantern.path, 12L))
        assertEquals(SongArt(lantern.path, 12L), ownNow(ui.copy(song = known), LibrarySettings())!!.cover)
    }

    /**
     * A file another app opened that the library lacks (phone session 10: the player showed the copy's file name and
     * "Opened file"): the player, the Now bar and the lyrics name it by its own tags, which open no page; by its file's
     * name only when none were read.
     */
    @Test
    fun `a file another app opened is named by its own tags on the player and the Now bar`() {
        val path = "/data/user/0/app.lyrify/cache/opened/1000/0/Paper Harbour (demo).mp3"
        val tagged = song("Music/x.mp3", title = "Paper Harbour", artist = "Mira Solen", album = "Glass Harbour Sessions").copy(ref = SongRef(path))
        val book = QueueBook().play(listOf(SongRef(path)), 0, QueueSource(SourceKind.OPENED, "opened", ""), now = 1).book
        // The connection hands over the copy's tags while the library lacks the song.
        val ui = playerUi(book, Repeat.OFF, place = null, Transport(), library = null, now = 0, opened = mapOf(path to tagged))!!
        // In no library: no heart, no artist or album page.
        assertNull(ui.song)
        assertEquals(tagged, ui.opened)
        assertEquals(tagged, ui.named)
        assertEquals("Paper Harbour", shownTitle(ui, LibrarySettings()))
        assertEquals(
            OwnNow("Paper Harbour", "Mira Solen", SongArt(path), playing = false, path = path, album = "Glass Harbour Sessions"),
            ownNow(ui, LibrarySettings()),
        )
        // Show file names: its file's name, as any song's.
        assertEquals("Paper Harbour (demo).mp3", shownTitle(ui, LibrarySettings(showFileNames = true)))
        // No tags read for it: its file's name.
        assertEquals("Paper Harbour (demo).mp3", shownTitle(ui.copy(opened = null), LibrarySettings()))
        assertEquals("Paper Harbour (demo).mp3", playerUi(book, Repeat.OFF, place = null, Transport(), library = null, now = 0)!!.let { shownTitle(it, LibrarySettings()) })
    }

    // The line under the title

    @Test
    fun `the line under the title shows the artist and the album as tagged, the same name twice included`() {
        assertEquals(MetaLine(MetaName("Mira Solen"), MetaName("Night Ferry")), metaLine("Mira Solen", "Night Ferry"))
        assertEquals(MetaLine(MetaName("Tin Roof"), MetaName("Tin Roof")), metaLine("Tin Roof", "Tin Roof"))
        assertTrue(metaLine("Mira Solen", "Night Ferry").artist.tappable)
        assertTrue(metaLine("Mira Solen", "Night Ferry").album.tappable)
    }

    @Test
    fun `a missing tag shows its placeholder, which is not tappable`() {
        val noArtist = metaLine(null, "Night Ferry")
        assertEquals(MetaName(null), noArtist.artist)
        assertFalse(noArtist.artist.tappable)
        assertTrue(noArtist.album.tappable)
        val neither = metaLine("  ", " ")
        assertEquals(MetaLine(MetaName(null), MetaName(null)), neither)
        assertFalse(neither.artist.tappable)
        assertFalse(neither.album.tappable)
    }
}
