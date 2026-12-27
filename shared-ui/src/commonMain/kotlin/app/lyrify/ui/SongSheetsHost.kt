package app.lyrify.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.currentCompositeKeyHash
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.cut.CutFormats
import app.lyrify.huddle.CardKind
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.albumKey
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.lib_new_playlist
import app.lyrify.sharedui.lib_new_queue
import app.lyrify.sharedui.lib_songs
import app.lyrify.sharedui.suggest_keep_mood
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// The song sheet, Add to, Song info and Move to trash, over any page that opens them; what each action does is
// SongActions.kt's.

/**
 * A page outside the Library's lists that opens song sheets (Your listening's Top songs, Search): keep
 * `val sheets = rememberSongSheets()`, call `sheets.openSong(ref)` on a tap, and place this once on the page.
 */
@Composable
fun SongSheetsHost(sheets: SongSheets, onLeft: () -> Unit = {}, onActed: () -> Unit = {}) {
    rememberLibraryUi()?.let { SongSheetsHost(sheets, it, onLeft, onActed) }
}

/**
 * The sheet or dialog [sheets] has open, over the page: the song sheet, Add to, Lyrics, Song info, the selection's More,
 * the name dialogs, Move to trash (KJB's dialog, then the phone's; without a trash KJB's alone), the Tone editor and the
 * cutter. Each action closes it and says what it did, with Undo but for a delete; [onActed] hears it too, so a selection
 * ends, and [onLeft] a delete that left a song. The song sheet's album and artist open their pages with this host's place,
 * so Back from them shows the sheet here again.
 */
@Composable
fun SongSheetsHost(sheets: SongSheets, ui: LibraryUi, onLeft: () -> Unit = {}, onActed: () -> Unit = {}) {
    val graph = LocalUiGraph.current
    val features = graph.features
    if (!features.songSheets) return
    val tools = graph.songTools
    val nav = LocalNavigator.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val actions = rememberSongActions()
    val playNext = rememberPlayNextTo() != null
    val settings = rememberSettingsStore()
    // Placed while no sheet is open too: the phone's own dialog answers it after KJB's has closed.
    val moveToTrash = if (features.trash) tools?.rememberMoveToTrash() else null
    val connection = remember(graph) { graph.player }
    // A queue's changes from the sheet in the activity's scope, as the queue's own swipe: their toasts and Undo outlive the page.
    val lasting = LocalLifecycleOwner.current.lifecycleScope
    // This host's place in the composition, which is the same when its page comes back, as rememberSaveable's keys are.
    val at = currentCompositeKeyHash.toString(36)
    LaunchedEffect(nav, sheets, at) { snapshotFlow { nav.state.reopen }.collect { nav.takeSheet(at)?.let(sheets::show) } }
    val library = ui.library ?: return
    val open = sheets.open ?: return
    fun songOf(ref: SongRef): Song? = library.resolver.find(ref)
    fun done(outcome: Outcome?) {
        sheets.close()
        onActed()
        scope.launch { toasts.say(outcome) }
    }
    fun doneLater(action: suspend () -> Outcome) {
        sheets.close()
        onActed()
        scope.launch { toasts.say(action()) }
    }
    // In the activity's scope, as Add to the Camp: while this phone hosts its Camp the songs go there, the page gone or not.
    fun playNext(songs: List<SongRef>, title: String) {
        sheets.close()
        onActed()
        lasting.launch { toasts.say(actions.playNext(songs, title)) }
    }
    // The queue a queue's sheet was opened in, and where the song's row is in it in [book]; null elsewhere, or once the row is gone.
    fun queued(place: SheetPlace, book: QueueBook = connection.book.value): Pair<Queue, Int>? = (place as? SheetPlace.Queue)?.let { at ->
        book.queue(at.id)?.let { queue -> queue.items.indexOfFirst { it.uid == at.uid }.takeIf { it >= 0 }?.let { queue to it } }
    }
    // Not now and Never: a suggestion in a queue leaves the queue too, but for the song here, which plays on; Undo puts it back.
    fun hold(song: SongRef, never: Boolean, place: SheetPlace) {
        sheets.close()
        val inQueue = queued(place)
        if (inQueue == null) {
            scope.launch { tools?.hold(toasts, song, never, taken = null) }
            return
        }
        val (queue, index) = inQueue
        lasting.launch { tools?.hold(toasts, song, never, if (index == queue.index) null else connection.remove(queue.id, queue.items[index].uid)) }
    }
    // The sheets lead to one another in one window; the dialogs, the Tone editor and the cutter open over it once it has gone.
    SheetFlow(open.takeIf { it.inSheet }, onDismiss = sheets::close) { step ->
        when (step) {
            is OpenSheet.Menu -> {
                val song = songOf(step.song) ?: return@SheetFlow Gone(sheets)
                val lyrics = graph.rememberLyricsShare(song.path, ui.ledger.entries[song.path])
                val cut = CutFormats.reads(song.path) && library.bookOf(song.path) == null
                val artists = library.artistsOf(song).map { it.name }
                val album = albumPageOf(song, library)
                // Read as the queues change: a sheet kept across a restart can show before they are read.
                val book by connection.book.collectAsStateWithLifecycle()
                val suggested = step.place is SheetPlace.Suggestion || queued(step.place, book)?.let { (queue, index) -> queue.items[index].suggested } != null
                val mood = stringResource(Res.string.suggest_keep_mood)
                SongMenuSheet(
                    song = song,
                    title = ui.title(song),
                    artists = artists,
                    rows = sheetRows(step.place, album != null, artists.isNotEmpty(), features.coversTags, cut, suggested, playNext).filter(graph::offers),
                    onArtist = { name -> sheets.close(); nav.open(Page.Artist(name), SheetReturn(at, step)) },
                    onAlbum = album?.let { page -> { sheets.close(); nav.open(page, SheetReturn(at, step)) } },
                    onShareLyrics = lyrics?.let { share -> { sheets.show(OpenSheet.ShareLyrics(song.ref, share == LyricsShare.SYNCED)) } },
                    onDismiss = sheets::close,
                    ui = ui,
                    bookmarks = { SongBookmarks(song.ref, sheets::close) },
                    hasChapters = { graph.chapterReader.read(it.path, it.durationMs)?.chapters?.isNotEmpty() == true },
                ) { row ->
                    when (row) {
                        SheetRow.PLAY_NEXT -> playNext(listOf(song.ref), ui.title(song))
                        SheetRow.ADD_TO -> sheets.show(OpenSheet.AddTo(listOf(song.ref), null, ui.title(song)))
                        SheetRow.FAVOURITE -> scope.launch { toasts.say(actions.favourite(listOf(song.ref), ui.playlists.favouriteSongs)) }
                        SheetRow.LYRICS -> {
                            graph.interactions.lyrics(song.path)
                            sheets.show(OpenSheet.Lyrics(song.ref))
                        }
                        SheetRow.TONE -> sheets.show(OpenSheet.MakeTone(song.ref))
                        SheetRow.CUT -> sheets.show(OpenSheet.Cut(song.ref))
                        SheetRow.SHARE -> {
                            sheets.close()
                            scope.launch { toasts.say(graph.shareSheet.shareSongs(listOf(song), ui::title)) }
                        }
                        SheetRow.SEND -> sheets.show(OpenSheet.SendTo(listOf(song.ref), CardKind.SONG))
                        SheetRow.SONG_INFO -> {
                            graph.songOpened(song.path)
                            sheets.show(OpenSheet.Info(song.ref))
                        }
                        SheetRow.EDIT_TAGS -> {
                            sheets.close()
                            nav.show(FullScreen.EditTags(listOf(song.ref)))
                        }
                        SheetRow.COVERS_TAGS -> {
                            sheets.close()
                            tools?.openSongCoversTags(song, nav)
                        }
                        // A row gone meanwhile (another copy of the queue, a restart) is not said to be removed.
                        SheetRow.REMOVE_FROM_QUEUE -> (step.place as? SheetPlace.Queue)?.let { place ->
                            sheets.close()
                            if (queued(place) == null) return@let
                            onActed()
                            val undo = connection.remove(place.id, place.uid)
                            lasting.launch { toasts.say(Outcome(Said.RemovedFromQueue, undo?.let { taken -> { taken.undo(); true } })) }
                        }
                        SheetRow.REMOVE_FROM_PLAYLIST -> (step.place as? SheetPlace.Playlist)?.let { place ->
                            ui.playlists.playlist(place.id)?.let { playlist -> doneLater { actions.removeFromPlaylist(playlist, place.position) } }
                        }
                        SheetRow.HIDE -> doneLater { actions.hide(listOf(song.ref), settings) }
                        SheetRow.MOVE_TO_TRASH -> sheets.show(OpenSheet.Trash(listOf(song.ref)))
                        SheetRow.BOOK -> {
                            sheets.close()
                            val book = library.bookOf(song.path)
                            scope.launch { toasts.markBooks(graph.books, marked = book == null) { it.toggled(song, book) } }
                        }
                        SheetRow.NOT_NOW, SheetRow.NEVER -> hold(song.ref, never = row == SheetRow.NEVER, step.place)
                        SheetRow.MORE_LIKE -> {
                            sheets.close()
                            nav.open(Page.MoreLike(SeedKind.SONG, song.path), SheetReturn(at, step))
                        }
                        SheetRow.KEEP_MOOD -> {
                            sheets.close()
                            actions.keepMood(song.ref, mood)
                        }
                        SheetRow.WHY -> sheets.show(OpenSheet.Why(song.ref, step.place))
                        // Go to album and Go to artist are the head's links (onAlbum, onArtist); the player's own rows are no list's.
                        SheetRow.ALBUM, SheetRow.ARTIST, SheetRow.SPEED, SheetRow.SLEEP, SheetRow.REPEAT_PART, SheetRow.BOOKMARK, SheetRow.BOOKMARKS, SheetRow.PLAY_ON, SheetRow.EQUALIZER -> Unit
                    }
                }
            }
            // A queue's suggestion is asked after the song before it, as its row's reason is.
            is OpenSheet.Why -> {
                val song = songOf(step.song) ?: return@SheetFlow Gone(sheets)
                val book by connection.book.collectAsStateWithLifecycle()
                val inQueue = queued(step.place, book)
                tools?.WhySheet(
                    song,
                    after = inQueue?.let { (queue, index) -> queue.items.getOrNull(index - 1) }?.let { songOf(it.song) },
                    by = inQueue?.let { (queue, index) -> queue.items[index].suggested },
                    onDismiss = sheets::close,
                ) { never ->
                    hold(step.song, never, step.place)
                }
            }
            is OpenSheet.AddTo -> {
                val camp = rememberCamp()
                val title = addToTitle(step.songs, ui, library)
                AddToSheet(step.songs, title, ui, onDismiss = sheets::close) { target ->
                    when (target) {
                        // Out of the page's scope: the toast comes once the host was asked, the page gone or not; a selection
                        // ends once they were added, and stays when they were not, to try again.
                        AddTarget.Camp -> {
                            sheets.close()
                            lasting.launch {
                                val added = camp.add(step.songs)
                                if (added) onActed()
                                toasts.show(Toast(campAddedWords(added, step.songs.size, title), glyph(Glyph.LOCAL_FIRE_DEPARTMENT)))
                            }
                        }
                        AddTarget.PlayNext -> playNext(step.songs, title)
                        is AddTarget.AddToQueue -> done(actions.addToEnd(target.playing, step.songs))
                        is AddTarget.Queue -> done(actions.addToQueue(target.queue, step.songs))
                        AddTarget.NewQueue -> sheets.show(OpenSheet.NewQueue(step.songs, step.source, step.name))
                        AddTarget.Favourites -> doneLater { actions.favourite(step.songs, ui.playlists.favouriteSongs) }
                        is AddTarget.ToPlaylist -> doneLater { actions.addToPlaylist(target.playlist, step.songs) }
                        AddTarget.NewPlaylist -> sheets.show(OpenSheet.NewPlaylist(step.songs))
                    }
                }
            }
            is OpenSheet.Lyrics -> {
                val song = songOf(step.song) ?: return@SheetFlow Gone(sheets)
                tools?.LyricsSheet(entry = ui.ledger.entries[song.path], song = song, onPickLyrics = { sheets.close(); nav.open(Page.Check(song.path)) }, onDismiss = sheets::close)
            }
            is OpenSheet.Info -> {
                val song = songOf(step.song) ?: return@SheetFlow Gone(sheets)
                // The tag editor over where Song info was opened (the player too); Back comes back there.
                SongInfoSheet(song, ui, if (features.playCounts) tools?.rememberSongPlays(song.ref) else null, onEditTags = if (features.tagEditing) ({
                    sheets.close()
                    nav.show(FullScreen.EditTags(listOf(song.ref)))
                }) else null, onDismiss = sheets::close)
            }
            is OpenSheet.More -> {
                val songs = step.songs.mapNotNull(::songOf)
                if (songs.isEmpty()) return@SheetFlow Gone(sheets)
                SelectionMoreSheet(
                    count = songs.size,
                    onInfo = songs.singleOrNull()?.let { song ->
                        {
                            graph.songOpened(song.path)
                            sheets.show(OpenSheet.Info(song.ref))
                        }
                    },
                    onEditTags = if (features.tagEditing) ({
                        sheets.close()
                        onActed()
                        nav.show(FullScreen.EditTags(songs.map { it.ref }))
                    }) else null,
                    onHide = if (graph.offers(SheetRow.HIDE)) ({ doneLater { actions.hide(songs.map { it.ref }, settings) } }) else null,
                    onTrash = if (graph.offers(SheetRow.MOVE_TO_TRASH)) ({ sheets.show(OpenSheet.Trash(songs.map { it.ref })) }) else null,
                    onDismiss = sheets::close,
                )
            }
            is OpenSheet.ShareLyrics -> {
                val song = songOf(step.song) ?: return@SheetFlow Gone(sheets)
                val title = ui.title(song)
                fun share(file: Boolean) {
                    sheets.close()
                    scope.launch { toasts.say(graph.shareLyrics(song, title, ui.ledger.entries[song.path], file)) }
                }
                ShareLyricsSheet(
                    title = title,
                    synced = step.synced,
                    onText = { share(file = false) },
                    onFile = { share(file = true) },
                    onDismiss = sheets::close,
                )
            }
            is OpenSheet.SendTo -> SendToFriendSheet(step.songs.mapNotNull(::songOf), step.kind, step.name, onDismiss = sheets::close)
            else -> Unit
        }
    }
    when (open) {
        is OpenSheet.NewQueue -> NameDialog(stringResource(Res.string.lib_new_queue), open.name, glyph(Glyph.QUEUES), onDismiss = sheets::close) { name ->
            done(actions.newQueue(name, open.songs, open.source))
        }
        is OpenSheet.NewPlaylist -> {
            val start = nextName(stringResource(Res.string.lib_new_playlist), ui.playlists.playlists.map { it.name })
            NameDialog(stringResource(Res.string.lib_new_playlist), start, glyph(Glyph.PLAYLIST_ADD), onDismiss = sheets::close) { name ->
                doneLater { actions.newPlaylist(name, open.songs) }
            }
        }
        is OpenSheet.Trash -> {
            // As they were when it asked: a file put in one's place since isn't deleted for it.
            val asked = remember(open, ui.library == null) { open.songs.mapNotNull(::songOf) }
            SongTrashDialog(open.songs.size, onCancel = sheets::close, title = asked.firstOrNull()?.let(ui::title) ?: open.songs.first().path.substringAfterLast('/')) {
                sheets.close()
                moveToTrash?.invoke(open.songs.mapNotNull(::songOf).takeIf { it.size == open.songs.size }, onActed)
                graph.deleteSongs?.let { delete ->
                    lasting.launch {
                        val deleted = if (asked.size == open.songs.size) delete(asked) else null
                        if (deleted?.left == 0) onActed() else onLeft()
                        toasts.say(deleted)
                    }
                }
            }
        }
        is OpenSheet.MakeTone -> {
            val song = songOf(open.song) ?: return Gone(sheets)
            tools?.ToneEditorFor(song, ui.ledger.entries[song.path], onSaved = { said ->
                sheets.close()
                scope.launch { toasts.show(said) }
            }, onClose = sheets::close)
        }
        is OpenSheet.Cut -> {
            val song = songOf(open.song) ?: return Gone(sheets)
            tools?.CutEditorFor(song, onSaved = { said ->
                sheets.close()
                scope.launch { toasts.show(said) }
            }, onClose = sheets::close)
        }
        else -> Unit
    }
}

/** A sheet whose song left the phone or the library meanwhile: it closes. */
@Composable
private fun Gone(sheets: SongSheets) {
    LaunchedEffect(Unit) { sheets.close() }
}

/** The page a song's album link opens: its album, or "Unknown album" for a song without an album tag. */
private fun albumPageOf(song: Song, library: Library): Page? = when (val key = albumKey(song)) {
    null -> Page.UnknownAlbum.takeIf { library.unknownAlbum.isNotEmpty() }
    else -> Page.Album(key).takeIf { library.album(key) != null }
}

/** Add to's line under its title: the song's name, or "7 songs". */
@Composable
private fun addToTitle(songs: List<SongRef>, ui: LibraryUi, library: Library): String =
    songs.singleOrNull()?.let { library.resolver.find(it) }?.let(ui::title) ?: pluralStringResource(Res.plurals.lib_songs, songs.size, plainNumber(songs.size.toLong()))
