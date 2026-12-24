package app.lyrify.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.currentCompositeKeyHash
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.lyrify.Lyrify
import app.lyrify.R
import app.lyrify.books.BooksGraph
import app.lyrify.books.Media3Chapters
import app.lyrify.cut.CutFormats
import app.lyrify.dupes.Confirmation
import app.lyrify.dupes.trashFile
import app.lyrify.huddle.CardKind
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.albumKey
import app.lyrify.player.PlayerGraph
import app.lyrify.player.Queue
import app.lyrify.player.QueueBook
import app.lyrify.player.pickedSource
import app.lyrify.stats.StatsGraph
import app.lyrify.stats.Target
import app.lyrify.stats.TargetKind
import kotlinx.coroutines.launch

// The song sheet, Add to, Song info, Move to trash and the selection's bar, over any page that opens them; what each
// action does is SongActions.kt's.

/**
 * The song sheet's rows that other milestones fill (plan section 4), each with a one-line change here; until then a slot
 * is null and its row does not show. "Make synced" and "Edit timing" (P3) and "Edit tags" (T3) open views declared in
 * Nav.kt, which those milestones fill, so their rows show already; Song info's plays line reads [Lyrify.plays] (S1).
 */
internal object SongSheetSlots {
    /** P2: the song's bookmarks under the rows, each jumping there; [close] closes the sheet. */
    val bookmarks: (@Composable (song: SongRef, close: () -> Unit) -> Unit)? = { song, close -> SongBookmarks(song, close) }

    /** T2: "Covers & tags", which opens the review of the song's album. */
    val coversTags: ((song: Song, nav: Navigator) -> Unit)? = ::openCoversTags
}

/**
 * A page outside the Library's lists that opens song sheets (Your listening's Top songs, Search): keep
 * `val sheets = rememberSongSheets()`, call `sheets.openSong(ref)` on a tap, and place this once on the page.
 */
@Composable
fun SongSheetsHost(sheets: SongSheets) {
    rememberLibraryUi()?.let { SongSheetsHost(sheets, it) }
}

/**
 * The sheet or dialog [sheets] has open, over the page: the song sheet, Add to, Lyrics, Song info, the selection's More,
 * the name dialogs, Move to trash (KJB's dialog, then the phone's), the Tone editor and the cutter. Each action closes it
 * and says what it did, with Undo; [onActed] hears it too, so a selection ends. The song sheet's album and artist open
 * their pages with this host's place, so Back from them shows the sheet here again.
 */
@Composable
fun SongSheetsHost(sheets: SongSheets, ui: LibraryUi, onActed: () -> Unit = {}) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val actions = rememberSongActions()
    val playNext = rememberPlayNextTo() != null
    val settings = rememberSettingsStore()
    val trash = rememberDuplicates().trash
    val phoneTrash = rememberPhoneTrash(trash, toasts)
    val suggestions = rememberSuggestions()
    val connection = remember(context) { PlayerGraph.connection(context) }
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
            scope.launch { toasts.hold(context, suggestions, song, never) }
            return
        }
        val (queue, index) = inQueue
        lasting.launch { toasts.hold(context, suggestions, song, never, if (index == queue.index) null else connection.remove(queue.id, queue.items[index].uid)) }
    }
    // The sheets lead to one another in one window; the dialogs, the Tone editor and the cutter open over it once it has gone.
    SheetFlow(open.takeIf { it.inSheet }, onDismiss = sheets::close) { step ->
        when (step) {
            is OpenSheet.Menu -> {
                val song = songOf(step.song) ?: return@SheetFlow Gone(sheets)
                val lyrics = rememberLyricsShare(song.path, ui.ledger.entries[song.path])
                val cut = CutFormats.reads(song.path) && library.bookOf(song.path) == null
                val artists = library.artistsOf(song).map { it.name }
                val album = albumPageOf(song, library)
                // Read as the queues change: a sheet kept across a restart can show before they are read.
                val book by connection.book.collectAsStateWithLifecycle()
                val suggested = step.place is SheetPlace.Suggestion || queued(step.place, book)?.let { (queue, index) -> queue.items[index].suggested } != null
                SongMenuSheet(
                    song = song,
                    title = ui.title(song),
                    artists = artists,
                    rows = sheetRows(step.place, album != null, artists.isNotEmpty(), SongSheetSlots.coversTags != null, cut, suggested, playNext),
                    onArtist = { name -> sheets.close(); nav.open(Page.Artist(name), SheetReturn(at, step)) },
                    onAlbum = album?.let { page -> { sheets.close(); nav.open(page, SheetReturn(at, step)) } },
                    onShareLyrics = lyrics?.let { share -> { sheets.show(OpenSheet.ShareLyrics(song.ref, share == LyricsShare.SYNCED)) } },
                    onDismiss = sheets::close,
                    ui = ui,
                    bookmarks = SongSheetSlots.bookmarks?.let { slot -> { slot(song.ref, sheets::close) } },
                    hasChapters = { Media3Chapters(context).read(it.path, it.durationMs)?.isNotEmpty() == true },
                ) { row ->
                    when (row) {
                        SheetRow.PLAY_NEXT -> playNext(listOf(song.ref), ui.title(song))
                        SheetRow.ADD_TO -> sheets.show(OpenSheet.AddTo(listOf(song.ref), null, ui.title(song)))
                        SheetRow.FAVOURITE -> scope.launch { toasts.say(actions.favourite(listOf(song.ref), ui.playlists.favouriteSongs)) }
                        SheetRow.LYRICS -> {
                            StatsGraph.interactions(context).lyrics(song.path)
                            sheets.show(OpenSheet.Lyrics(song.ref))
                        }
                        SheetRow.TONE -> sheets.show(OpenSheet.MakeTone(song.ref))
                        SheetRow.CUT -> sheets.show(OpenSheet.Cut(song.ref))
                        SheetRow.SHARE -> {
                            sheets.close()
                            scope.launch { toasts.say(resources, shareSongs(context, listOf(song), ui::title)) }
                        }
                        SheetRow.SEND -> sheets.show(OpenSheet.SendTo(listOf(song.ref), CardKind.SONG))
                        SheetRow.SONG_INFO -> {
                            StatsGraph.interactions(context).opened(Target(TargetKind.SONG, song.path))
                            sheets.show(OpenSheet.Info(song.ref))
                        }
                        SheetRow.EDIT_TAGS -> {
                            sheets.close()
                            nav.show(FullScreen.EditTags(listOf(song.ref)))
                        }
                        SheetRow.COVERS_TAGS -> {
                            sheets.close()
                            SongSheetSlots.coversTags?.invoke(song, nav)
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
                            scope.launch { toasts.markBooks(BooksGraph.store(context), marked = book == null) { it.toggled(song, book) } }
                        }
                        SheetRow.NOT_NOW, SheetRow.NEVER -> hold(song.ref, never = row == SheetRow.NEVER, step.place)
                        SheetRow.MORE_LIKE -> {
                            sheets.close()
                            nav.open(Page.MoreLike(SeedKind.SONG, song.path), SheetReturn(at, step))
                        }
                        SheetRow.KEEP_MOOD -> {
                            sheets.close()
                            actions.keepMood(song.ref, resources.getString(R.string.suggest_keep_mood))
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
                WhySheet(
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
                                toasts.show(Toast(campAddedWords(added, step.songs.size, title), R.drawable.ic_local_fire_department))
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
                LyricsSheet(entry = ui.ledger.entries[song.path], song = song, onPickLyrics = { sheets.close(); nav.open(Page.Check(song.path)) }, onDismiss = sheets::close)
            }
            is OpenSheet.Info -> {
                val song = songOf(step.song) ?: return@SheetFlow Gone(sheets)
                // The tag editor over where Song info was opened (the player too); Back comes back there.
                SongInfoSheet(song, ui, songPlaysInfo(song.ref), onEditTags = {
                    sheets.close()
                    nav.show(FullScreen.EditTags(listOf(song.ref)))
                }, onDismiss = sheets::close)
            }
            is OpenSheet.More -> {
                val songs = step.songs.mapNotNull(::songOf)
                SelectionMoreSheet(
                    count = songs.size,
                    onInfo = songs.singleOrNull()?.let { song ->
                        {
                            StatsGraph.interactions(context).opened(Target(TargetKind.SONG, song.path))
                            sheets.show(OpenSheet.Info(song.ref))
                        }
                    },
                    onEditTags = {
                        sheets.close()
                        onActed()
                        nav.show(FullScreen.EditTags(songs.map { it.ref }))
                    },
                    onHide = { doneLater { actions.hide(songs.map { it.ref }, settings) } },
                    onTrash = { sheets.show(OpenSheet.Trash(songs.map { it.ref })) },
                    onDismiss = sheets::close,
                )
            }
            is OpenSheet.ShareLyrics -> {
                val song = songOf(step.song) ?: return@SheetFlow Gone(sheets)
                val title = ui.title(song)
                fun share(how: suspend () -> Shared) {
                    sheets.close()
                    scope.launch { toasts.say(resources, how()) }
                }
                ShareLyricsSheet(
                    title = title,
                    synced = step.synced,
                    onText = { share { shareLyricsText(context, song, title, ui.ledger.entries[song.path]) } },
                    onFile = { share { shareLyricsFile(context, song, title) } },
                    onDismiss = sheets::close,
                )
            }
            is OpenSheet.SendTo -> SendToFriendSheet(step.songs.mapNotNull(::songOf), step.kind, step.name, onDismiss = sheets::close)
            else -> Unit
        }
    }
    when (open) {
        is OpenSheet.NewQueue -> NameDialog(stringResource(R.string.lib_new_queue), open.name, R.drawable.ic_queues, onDismiss = sheets::close) { name ->
            done(actions.newQueue(name, open.songs, open.source))
        }
        is OpenSheet.NewPlaylist -> {
            val start = nextName(stringResource(R.string.lib_new_playlist), ui.playlists.playlists.map { it.name })
            NameDialog(stringResource(R.string.lib_new_playlist), start, R.drawable.ic_playlist_add, onDismiss = sheets::close) { name ->
                doneLater { actions.newPlaylist(name, open.songs) }
            }
        }
        is OpenSheet.Trash -> SongTrashDialog(open.songs.size, onCancel = sheets::close) {
            sheets.close()
            val files = open.songs.mapNotNull { songOf(it)?.let(::trashFile) }
            scope.launch {
                if (files.size != open.songs.size || !trash.ask(files)) {
                    toasts.say(resources, R.string.dupes_trash_failed)
                    return@launch
                }
                when (val confirmation = trash.confirm(files)) {
                    is Confirmation.Ask -> {
                        onActed()
                        phoneTrash(confirmation.ids, true)
                    }
                    Confirmation.Changed -> toasts.say(resources, R.string.lib_trash_changed)
                    Confirmation.Unavailable -> toasts.say(resources, R.string.dupes_trash_failed)
                    Confirmation.NotAsked -> Unit
                }
            }
        }
        is OpenSheet.MakeTone -> {
            val song = songOf(open.song) ?: return Gone(sheets)
            ToneEditorFor(song, ui.ledger.entries[song.path], onSaved = { tone ->
                sheets.close()
                scope.launch { toasts.say(resources, R.string.tones_saved_as, tone.name) }
            }, onClose = sheets::close)
        }
        is OpenSheet.Cut -> {
            val song = songOf(open.song) ?: return Gone(sheets)
            CutEditorFor(song, onSaved = { saved ->
                sheets.close()
                val words = if (saved.tagged) R.string.cut_saved else R.string.cut_saved_untagged
                scope.launch { toasts.say(resources, words, saved.file.name, saved.file.parentFile?.name.orEmpty()) }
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
internal fun albumPageOf(song: Song, library: Library): Page? = when (val key = albumKey(song)) {
    null -> Page.UnknownAlbum.takeIf { library.unknownAlbum.isNotEmpty() }
    else -> Page.Album(key).takeIf { library.album(key) != null }
}

/** Add to's line under its title: the song's name, or "7 songs". */
@Composable
private fun addToTitle(songs: List<SongRef>, ui: LibraryUi, library: Library): String =
    songs.singleOrNull()?.let { library.resolver.find(it) }?.let(ui::title) ?: pluralStringResource(R.plurals.lib_songs, songs.size, songs.size)

// Selection

/**
 * A page's selection: back leaves it, songs that leave [list] leave it once the list is [loaded] (a selection kept across
 * a turn of the phone is not cleared by the empty list before), and while it is on, its bar of five verbs (Play, Add,
 * Favourite, Share, More) stands in for the Now bar and the dock.
 */
@Composable
fun SelectionHost(selection: SongSelection, list: List<Song>, loaded: Boolean, ui: LibraryUi, sheets: SongSheets, onChange: (SongSelection) -> Unit) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val toasts = LocalToasts.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val actions = rememberSongActions()
    BackHandler(enabled = selection.active) { onChange(SongSelection()) }
    LaunchedEffect(list, loaded) { selection.within(list.takeIf { loaded }).let { if (it != selection) onChange(it) } }
    val bar: @Composable () -> Unit = {
        val picked = selection.picked(list)
        val refs = picked.map { it.ref }
        val source = pickedSource(pluralStringResource(R.plurals.lib_songs, refs.size, refs.size))
        val name = sourceLabel(source)
        SelectionBar(
            onPlay = {
                Lyrify.playback(context).play(refs, 0, source)
                onChange(SongSelection())
            },
            onAdd = { sheets.show(OpenSheet.AddTo(refs, source, name)) },
            onFavourite = {
                onChange(SongSelection())
                scope.launch { toasts.say(actions.favourite(refs, ui.playlists.favouriteSongs)) }
            },
            // The selection stays when nothing was shared (too many songs), so it can be made smaller.
            onShare = {
                scope.launch {
                    val shared = shareSongs(context, picked, ui::title)
                    if (shared == Shared.Opened) onChange(SongSelection())
                    toasts.say(resources, shared)
                }
            },
            onMore = { sheets.show(OpenSheet.More(refs)) },
        )
    }
    val current by rememberUpdatedState(bar)
    // A kept root hidden behind another dock destination keeps its selection, but not the bottom chrome.
    val active = selection.active && LocalLayerHeaded.current
    DisposableEffect(active) {
        if (active) nav.selectionBar = { current() }
        onDispose { if (active) nav.selectionBar = null }
    }
}

/** The selection's bar in place of the Now bar and the dock: Play, Add, Favourite, Share and More, each an icon over its word. */
@Composable
private fun SelectionBar(onPlay: () -> Unit, onAdd: () -> Unit, onFavourite: () -> Unit, onShare: () -> Unit, onMore: () -> Unit) {
    GlassSurface(null, CircleShape, Modifier.fillMaxWidth().padding(horizontal = 12.dp), solid = true) {
        Row(Modifier.heightIn(min = 64.dp).padding(horizontal = 4.dp)) {
            SelectionVerb(R.drawable.ic_play_arrow_fill, R.string.lib_play, Modifier.weight(1f), onPlay)
            SelectionVerb(R.drawable.ic_playlist_add, R.string.lib_add, Modifier.weight(1f), onAdd)
            SelectionVerb(R.drawable.ic_favorite, R.string.lib_favourite, Modifier.weight(1f), onFavourite)
            SelectionVerb(R.drawable.ic_share, R.string.share, Modifier.weight(1f), onShare)
            SelectionVerb(R.drawable.ic_more_horiz, R.string.lib_more, Modifier.weight(1f), onMore)
        }
    }
}

@Composable
private fun SelectionVerb(@DrawableRes icon: Int, @StringRes label: Int, modifier: Modifier, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .clickable(interactionSource = null, indication = PressIndication(RoundedCornerShape(20.dp), 0.92f), role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(vertical = 8.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
        Text(stringResource(label), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
    }
}

/** A song's heart for TalkBack as an R id, for the widget and the notification; the screens read [heartLabel]'s words. */
@StringRes
internal fun heartLabelId(on: Boolean): Int = if (on) R.string.lib_unfavourite else R.string.lib_favourite_song
