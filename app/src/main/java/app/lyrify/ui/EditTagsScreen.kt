package app.lyrify.ui

import androidx.compose.ui.draw.shadow
import android.content.Context
import android.media.MediaMetadataRetriever
import android.content.res.Resources
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.lyrify.R
import app.lyrify.tags.leftAsTheyWere
import app.lyrify.tags.Why
import app.lyrify.tags.SongResult
import app.lyrify.tags.BatchResult
import app.lyrify.player.embeddedPictureBytes
import app.lyrify.player.MAX_COVER_BYTES
import androidx.compose.foundation.layout.Spacer
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.library.albumKey
import app.lyrify.library.sortSongs
import app.lyrify.lyrics.readCapped
import app.lyrify.settings.SortSongs
import app.lyrify.tags.CoverEdit
import app.lyrify.tags.EditKind
import app.lyrify.tags.FRONT_COVER
import app.lyrify.tags.FieldProblem
import app.lyrify.tags.OpusHeader
import app.lyrify.tags.PreviewLine
import app.lyrify.tags.SongPlan
import app.lyrify.tags.TagEdits
import app.lyrify.tags.TagField
import app.lyrify.tags.TagForm
import app.lyrify.tags.TagPicture
import app.lyrify.tags.TagSuggestions
import app.lyrify.tags.TagsGraph
import app.lyrify.tags.lookup.AlbumLookup
import app.lyrify.tags.lookup.AndroidImageCodec
import app.lyrify.tags.lookup.MbRelease
import app.lyrify.tags.lookup.MetaAnswer
import app.lyrify.tags.pickedCover
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.UUID

// Edit tags and Edit album (milestone T3), and how every tag edit is written: KJB's own confirmation, then the one tag
// writer (TagsGraph), one song at a time, as one History entry with Undo. History's list is Covers & tags' (T2): it
// shows these entries beside its own.

/** Edit tags for one song or many, over everything: the fields they share, and the cover. */
@Composable
fun EditTagsView(view: FullScreen.EditTags) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val token = rememberSaveable { UUID.randomUUID().toString() }
    val drafts = remember(context) { File(context.cacheDir, COVER_DRAFTS) }
    // The session ends when its view leaves the screen, whatever took it away; a turn of the phone keeps it.
    DisposableEffect(token) { onDispose { if (view !in nav.state.views) dropDraft(drafts, token) } }
    val top = nav.state.views.lastOrNull() == view
    // Built once shown: a back swipe's preview draws the frame only, and a leaving editor keeps its fields.
    val built = remember { Kept(false) }
    if (view in nav.state.views) built.value = true
    val library = rememberLibraryUi()?.library
    val songs = remember(view, library) { library?.let { read -> view.songs.mapNotNull { read.resolver.find(it) } }.orEmpty() }
    if (!built.value || library == null || songs.isEmpty()) {
        // Not shown yet, the library not read yet, or the songs gone: the frame, whose Close and Back work.
        if (built.value && library != null) LaunchedEffect(top) { if (top) nav.close(view) }
        EditorFrame(view, stringResource(R.string.lib_edit_tags), emptyList(), remember { EditorRun() }, edited = false, ready = false, onSave = {}) {}
        return
    }
    val one = songs.size == 1
    val needed = if (one) setOf(TagField.TITLE) else emptySet()
    var form by rememberSaveable(stateSaver = FORM_SAVER) { mutableStateOf(TagForm.of(songs)) }
    var cover by rememberSaveable(stateSaver = coverSaver(token)) { mutableStateOf<CoverEdit>(CoverEdit.Keep) }
    val run = rememberEditorRun(token)
    val opus = rememberOpusHeaders(songs)
    var problems by remember { mutableStateOf(emptyMap<TagField, FieldProblem>()) }
    val plans = remember(songs, form, cover, opus) { opus?.let { TagEdits.songs(songs.filter(TagEdits::changeable), form, cover, it) }.orEmpty() }
    val suggestions = rememberTagSuggestions(library)

    // Its own write's end closes this editor once it is on top, on the screen it is on then; never another editor of
    // the same songs.
    LaunchedEffect(run.done, top) { if (run.done && top) nav.close(view) }

    fun write(asked: List<SongPlan>) {
        val label = if (one && asked.size == 1) {
            resources.getString(R.string.edit_label_song, asked.single().after.title)
        } else {
            resources.getQuantityString(R.plurals.edit_label_songs, asked.size, asked.size)
        }
        val saved = if (asked.size == 1) resources.getString(R.string.edit_saved) else resources.getQuantityString(R.plurals.edit_saved_songs, asked.size, asked.size)
        run.saving = true
        run.left = emptyList()
        startWrite(context, { run.toasts }, resources, asked, EditKind.SONG, label, saved) { result ->
            // Every song changed: done. Else the editor stays, saying for each song why it was left as it was.
            val notChanged = (result as? BatchResult.Done)?.leftAsTheyWere()
            if (notChanged?.isEmpty() == true) run.done = true else run.left = notChanged.orEmpty()
            run.saving = false
        }
    }

    EditorFrame(
        view = view,
        title = stringResource(R.string.lib_edit_tags),
        songs = songs,
        run = run,
        edited = form.edited || cover != CoverEdit.Keep,
        ready = opus != null,
        onSave = {
            problems = form.problems(needed)
            if (problems.isEmpty() && !run.looking) {
                if (plans.isEmpty()) {
                    nav.close(view)
                    toasts.later(Toast(resources.getString(R.string.edit_nothing_changed), R.drawable.ic_sell))
                } else {
                    // A rename other songs share asks whether to change them too, in place of the usual question; either
                    // asks about the edit as it was at this tap, and a second tap meanwhile does nothing. Looked up in the
                    // process's scope, so a turn of the phone meanwhile still asks.
                    val typed = form
                    val app = context.applicationContext
                    val number = ++run.lookup
                    run.looking = true
                    edits.launch {
                        val others = try {
                            withContext(Dispatchers.IO) { TagEdits.others(songs, typed, library.songs, TagsGraph.busy(app, once = true)) }
                        } catch (e: Exception) {
                            if (run.lookup == number) run.looking = false
                            throw e
                        }
                        // Leave was asked meanwhile, or a newer Save looks again: this lookup asks nothing.
                        if (run.lookup != number || !run.looking) return@launch
                        run.looking = false
                        if (others.isEmpty()) run.asking = plans else run.offering = plans to others
                    }
                }
            }
        },
    ) {
        CoverEditor(songs, opus.orEmpty(), cover, { cover = it }, album = form.value(TagField.ALBUM), artist = form.value(TagField.ARTIST).ifBlank { form.value(TagField.ALBUM_ARTIST) }, token, drafts)
        if (one) {
            songs.single().let { Fact(R.drawable.ic_folder_open, it.folder + it.fileName, middleEllipsis = true) }
        } else {
            Sentence(pluralStringResource(R.plurals.edit_selected, songs.size, songs.size))
        }
        val field: @Composable (TagField, Modifier) -> Unit = { which, modifier ->
            TagInput(which, form, problems, suggestions, modifier) {
                form = form.with(which, it)
                problems = problems - which
            }
        }
        if (one) field(TagField.TITLE, Modifier.fillMaxWidth())
        field(TagField.ARTIST, Modifier.fillMaxWidth())
        field(TagField.ALBUM, Modifier.fillMaxWidth())
        field(TagField.ALBUM_ARTIST, Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            field(TagField.YEAR, Modifier.weight(1f))
            // Several songs never share a track number (the prototype's Edit tags shows it for one song only).
            if (one) field(TagField.TRACK, Modifier.weight(1f))
            field(TagField.DISC, Modifier.weight(1f))
        }
        field(TagField.GENRE, Modifier.fillMaxWidth())
        // Several songs: what changes in them, an emptied field too, before Save.
        if (!one) Changes(plans, previewLines(TagEdits.preview(plans), plans, resources))
    }

    run.asking?.let { asked ->
        ConfirmWrite(asked.size, pluralStringResource(R.plurals.edit_confirm_tags, asked.size), onDismiss = { run.asking = null }) {
            run.asking = null
            write(asked)
        }
    }

    // "Also change 3 other songs from “Kit Caloway” to “Kit Calloway”?": Change all writes them with the edit, as one
    // History entry; Only this one writes the edit alone; leaving writes nothing.
    run.offering?.let { (asked, others) ->
        // Each field renamed, as its old and new value: the old one is what every song it renames has.
        val renamed = TagField.entries.mapNotNull { field -> others.firstOrNull { field in it.fields }?.let { field.of(it.song) to it.fields.getValue(field) } }
        ConfirmDialog(
            title = pluralStringResource(R.plurals.edit_others_title, others.size, others.size, renamed.first().first, renamed.first().second),
            text = (renamed.drop(1).map { (old, new) -> resources.getString(R.string.edit_others_also, old, new) } + pluralStringResource(R.plurals.edit_confirm_tags, asked.size + others.size))
                .joinToString("\n"),
            confirm = stringResource(R.string.edit_others_all),
            dismiss = stringResource(if (one) R.string.edit_others_only_one else R.string.edit_others_only_these),
            onConfirm = {
                run.offering = null
                write(asked + others)
            },
            onDismiss = { run.offering = null },
            onDismissButton = {
                run.offering = null
                write(asked)
            },
            icon = R.drawable.ic_sell,
            destructive = false,
        )
    }
}

/**
 * Edit album, over everything: album, album artist, year, genre and the cover for every song of the album at once, and
 * "Number in this order" in the album page's order. What changes shows before Save; Saving asks once.
 */
@Composable
fun EditAlbumView(view: FullScreen.EditAlbum) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val token = rememberSaveable { UUID.randomUUID().toString() }
    val drafts = remember(context) { File(context.cacheDir, COVER_DRAFTS) }
    // The session ends when its view leaves the screen, whatever took it away; a turn of the phone keeps it.
    DisposableEffect(token) { onDispose { if (view !in nav.state.views) dropDraft(drafts, token) } }
    val top = nav.state.views.lastOrNull() == view
    // Built once shown: a back swipe's preview draws the frame only, and a leaving editor keeps its fields.
    val built = remember { Kept(false) }
    if (view in nav.state.views) built.value = true
    val ui = rememberLibraryUi()
    val library = ui?.library
    if (!built.value || ui == null || library == null) {
        EditorFrame(view, stringResource(R.string.lib_edit_album), emptyList(), remember { EditorRun() }, edited = false, ready = false, onSave = {}) {}
        return
    }
    // The session's songs in the order first shown, and the album's name and artist then: a rename (an earlier write's,
    // too) takes the album from under its key, and a song added to it meanwhile is not this session's.
    val refs = rememberSaveable(
        saver = Saver<List<SongRef>, String>(
            save = { FORM_JSON.encodeToString(ListSerializer(SongRef.serializer()), it) },
            restore = {
                try {
                    FORM_JSON.decodeFromString(ListSerializer(SongRef.serializer()), it)
                } catch (_: SerializationException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
            },
        ),
    ) { library.album(view.key)?.let { if (view.byTitle) sortSongs(it.songs, SortSongs.TITLE, ui.settings.library) else it.songs }.orEmpty().map(Song::ref) }
    val title = rememberSaveable { library.album(view.key)?.title.orEmpty() }
    val artist = rememberSaveable { library.album(view.key)?.artist.orEmpty() }
    val all = remember(refs, library) { refs.mapNotNull(library.resolver::find) }
    var form by rememberSaveable(stateSaver = FORM_SAVER) { mutableStateOf(TagForm.of(all, TagEdits.ALBUM_FIELDS)) }
    // A song a write moved out of the album before this session began drops out once the library is read again; one
    // this session's own Save renamed stays, and an album renamed as a whole keeps its songs.
    val typed = form.value(TagField.ALBUM).trim()
    var renamed by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val songs = remember(all, typed, renamed) { all.filter { albumKey(it) == view.key || it.album == typed || it.album in renamed }.ifEmpty { all } }
    if (songs.isEmpty()) {
        // The songs gone: the frame, closed once on top.
        LaunchedEffect(top) { if (top) nav.close(view) }
        EditorFrame(view, stringResource(R.string.lib_edit_album), emptyList(), remember { EditorRun() }, edited = false, ready = false, onSave = {}) {}
        return
    }
    var numberInOrder by rememberSaveable { mutableStateOf(false) }
    var cover by rememberSaveable(stateSaver = coverSaver(token)) { mutableStateOf<CoverEdit>(CoverEdit.Keep) }
    val run = rememberEditorRun(token)
    val opus = rememberOpusHeaders(songs)
    var problems by remember { mutableStateOf(emptyMap<TagField, FieldProblem>()) }
    val plans = remember(songs, form, cover, numberInOrder, opus) { opus?.let { TagEdits.album(songs, form, cover, numberInOrder, it) }.orEmpty() }
    val suggestions = rememberTagSuggestions(library)

    LaunchedEffect(run.done, top) { if (run.done && top) nav.close(view) }

    EditorFrame(
        view = view,
        title = stringResource(R.string.lib_edit_album),
        songs = songs,
        run = run,
        edited = form.edited || cover != CoverEdit.Keep || numberInOrder,
        ready = opus != null,
        onSave = {
            problems = form.problems(setOf(TagField.ALBUM))
            if (problems.isEmpty()) {
                if (plans.isEmpty()) {
                    nav.close(view)
                    toasts.later(Toast(resources.getString(R.string.edit_nothing_changed), R.drawable.ic_sell))
                } else {
                    run.asking = plans
                }
            }
        },
    ) {
        CoverEditor(songs, opus.orEmpty(), cover, { cover = it }, album = form.value(TagField.ALBUM), artist = form.value(TagField.ALBUM_ARTIST).ifBlank { artist }, token, drafts)
        Sentence(stringResource(R.string.edit_album_sentence))
        val field: @Composable (TagField, Modifier) -> Unit = { which, modifier ->
            TagInput(which, form, problems, suggestions, modifier) {
                form = form.with(which, it)
                problems = problems - which
            }
        }
        field(TagField.ALBUM, Modifier.fillMaxWidth())
        field(TagField.ALBUM_ARTIST, Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            field(TagField.YEAR, Modifier.weight(1f))
            field(TagField.GENRE, Modifier.weight(1f))
        }
        Text(stringResource(R.string.edit_track_numbers), style = SectionLabel, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
        LyrifySegmented(listOf(stringResource(R.string.edit_track_keep), stringResource(R.string.edit_track_order)), if (numberInOrder) 1 else 0, { numberInOrder = it == 1 })
        Changes(plans, previewLines(TagEdits.preview(plans, perSong = setOf(TagField.TRACK)), plans, resources))
    }

    run.asking?.let { asked ->
        val name = asked.first().after.album ?: title
        ConfirmWrite(asked.size, stringResource(R.string.edit_confirm_album, title), onDismiss = { run.asking = null }) {
            run.asking = null
            renamed = (renamed + asked.mapNotNull { it.after.album }).distinct()
            run.saving = true
            run.left = emptyList()
            startWrite(context, { run.toasts }, resources, asked, EditKind.ALBUM, resources.getString(R.string.edit_label_album, name), resources.getString(R.string.edit_album_saved)) { result ->
                // Every song changed: done. Else the editor stays, saying for each song why it was left as it was.
                val notChanged = (result as? BatchResult.Done)?.leftAsTheyWere()
                if (notChanged?.isEmpty() == true) run.done = true else run.left = notChanged.orEmpty()
                run.saving = false
            }
        }
    }
}

// The editor's parts

/**
 * The editor [view] over [songs], over everything: Close, the title, History and Save in the top bar, the notification
 * access line when it is off (no tag is written without it), the songs KJB can't change (their kind of file) and, after
 * a Save, the songs its [run] left as they were, each with why; then the scrolling [content], the footer sentence and
 * the message slot. Leaving with something typed ([edited]), for History too, asks first, and ends the Also change
 * lookup. History opens over a clean editor, so Back comes back to it; an edited or saving one ends. Back is the
 * editor's only while it is the top view; once it has left the screen its buttons do nothing. Save waits until the
 * editor is [ready] and while it saves, and stays off when none of the songs can be changed.
 */
@Composable
private fun EditorFrame(
    view: FullScreen,
    title: String,
    songs: List<Song>,
    run: EditorRun,
    edited: Boolean,
    ready: Boolean,
    onSave: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val nav = LocalNavigator.current
    val access = rememberNotificationAccess()
    // Where Leave without saving goes once asked, kept across a turn of the phone: History (true) or out (false).
    var leaving by rememberSaveable { mutableStateOf<Boolean?>(null) }
    fun go(toHistory: Boolean) {
        if (view !in nav.state.views) return
        if (toHistory) nav.open(Page.TagHistory, parksEditor = !edited && !run.saving) else nav.close(view)
    }
    fun leave(toHistory: Boolean) {
        if (view !in nav.state.views) return
        if (edited && !run.saving) {
            // Asking ends the Also change lookup: its answer is dropped.
            run.looking = false
            run.lookup++
            leaving = toHistory
        } else {
            go(toHistory)
        }
    }
    val close = { leave(toHistory = false) }
    // Keyed on the views: a write ending mid-swipe removes this handler, which cancels the swipe it holds.
    key(nav.state.views.size) { BackHandler(enabled = nav.state.views.lastOrNull() == view, onBack = close) }
    Scaffold(
        topBar = {
            LyrifyTopBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigation = { ChromeIconButton(R.drawable.ic_close, stringResource(R.string.edit_close), close) },
                actions = {
                    // History, where every edit can be undone after its message has gone.
                    ChromeIconButton(R.drawable.ic_history, stringResource(R.string.edit_history), { leave(toHistory = true) })
                    LyrifyButton(
                        stringResource(
                            when {
                                run.saving -> R.string.edit_saving
                                !ready -> R.string.edit_reading
                                else -> R.string.edit_save
                            },
                        ),
                        onClick = onSave,
                        icon = R.drawable.ic_save,
                        compact = true,
                        enabled = access && ready && !run.saving && songs.any(TagEdits::changeable),
                    )
                },
            )
        },
        bottomBar = { ToastSlot(Modifier.navigationBarsPadding().padding(horizontal = ScreenPadding), padding = PaddingValues(bottom = 12.dp)) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            // Above the keyboard: the one padding for it (the window is resized, never panned), so the field being typed in
            // stays in sight by itself; its suggestions float over the fields below and never move it.
            modifier = Modifier
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(start = ScreenPadding, end = ScreenPadding, top = 4.dp, bottom = 8.dp),
        ) {
            if (!access) AccessLine()
            val kinds = songs.filterNot(TagEdits::changeable)
            if (kinds.size == songs.size && songs.size == 1) {
                Fact(R.drawable.ic_error, stringResource(R.string.edit_kind_one, songs.single().fileName.substringAfterLast('.', "").uppercase()))
            } else if (kinds.isNotEmpty()) {
                Fact(R.drawable.ic_error, pluralStringResource(R.plurals.edit_kind_some, kinds.size, kinds.size))
            }
            if (run.left.isNotEmpty()) {
                Text(stringResource(R.string.edit_left_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                run.left.forEach { result ->
                    // By the song's title as the editor shows it; a song no longer in the library by its file's name.
                    val name = songs.firstOrNull { it.path == result.song.path }?.title ?: result.song.path.substringAfterLast('/')
                    Fact(R.drawable.ic_error, stringResource(R.string.edit_two_parts, name, stringResource(result.words())))
                }
            }
            content()
            Sentence(stringResource(R.string.edit_footer))
        }
    }
    leaving?.let { toHistory ->
        ConfirmDialog(
            title = stringResource(R.string.edit_leave_title),
            text = stringResource(R.string.edit_leave_text),
            confirm = stringResource(R.string.edit_leave),
            dismiss = stringResource(R.string.edit_cancel),
            onConfirm = {
                leaving = null
                go(toHistory)
            },
            onDismiss = { leaving = null },
            icon = R.drawable.ic_edit,
        )
    }
}

/** Whether notification access is on, checked again each time the screen comes back (it may be turned on meanwhile). */
@Composable
internal fun rememberNotificationAccess(): Boolean {
    val context = LocalContext.current
    var access by remember { mutableStateOf(hasNotificationAccess(context)) }
    LifecycleResumeEffect(Unit) {
        access = hasNotificationAccess(context)
        onPauseOrDispose {}
    }
    return access
}

/** "Changes need notification access", with Turn on: without it no tag is written (plan section 11, decision 1). */
@Composable
internal fun AccessLine(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val toasts = LocalToasts.current
    val brand = LocalBrandColors.current
    Banner(
        R.drawable.ic_notifications,
        stringResource(R.string.edit_no_access),
        stringResource(R.string.edit_turn_on),
        brand.highlightContainer,
        brand.onHighlightContainer,
        onAction = { context.startFirst(notificationAccessIntents(context), toasts) },
        modifier = modifier,
    )
}

/**
 * Each song's Opus comment header besides its front cover ([OpusHeader]), read once off the main thread: what a new
 * cover is weighed against. Null until read.
 */
@Composable
private fun rememberOpusHeaders(songs: List<Song>): Map<String, Int>? {
    val ogg = remember(songs) { songs.filter { it.path.substringAfterLast('.').lowercase() in OGG_EXTENSIONS } }
    // With none to read, read from the first frame.
    val headers by produceState<Map<String, Int>?>(if (ogg.isEmpty()) emptyMap() else null, ogg) {
        value = withContext(Dispatchers.IO) {
            ogg.mapNotNull { song -> OpusHeader.otherBytes(File(song.path))?.let { song.path to it } }.toMap()
        }
    }
    return headers
}

/** "Changes 7 songs" and its "old → new" lines, or "No changes yet". */
@Composable
private fun Changes(plans: List<SongPlan>, lines: List<ChangeLine>) {
    Text(
        if (plans.isEmpty()) stringResource(R.string.edit_no_changes) else pluralStringResource(R.plurals.edit_changes, plans.size, plans.size),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(top = 2.dp).semantics { heading() },
    )
    if (lines.isNotEmpty()) ChangeList(lines)
}

/**
 * One field: its label above, "Keep as is" while the songs do not share it, its problem under it, and Reset to original
 * while it differs from where it began (a field the songs do not share goes back to Keep as is). While it is typed in,
 * the library's values that match ([suggestions], for the fields whose values repeat) show in KJB's menu anchored to it,
 * over the fields below, so nothing moves as they come and go; a tap fills it with the caret after the value and the
 * keyboard up, and a tap outside closes the menu until the next key.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TagInput(field: TagField, form: TagForm, problems: Map<TagField, FieldProblem>, suggestions: TagSuggestions?, modifier: Modifier, onChange: (String) -> Unit) {
    val problem = problems[field]
    val number = field.isNumber || field == TagField.YEAR
    val length = if (number) NUMBER_LENGTH else TEXT_LENGTH
    val value = form.value(field)
    // The form keeps the text; this the caret and the keyboard's word in progress. A value set here (a suggestion, a
    // text cut to length, a reset) starts with the caret at its end.
    var typed by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    val shown = if (typed.text == value) typed else TextFieldValue(value, TextRange(value.length))
    var focused by remember { mutableStateOf(false) }
    val offered = remember(suggestions, field, value, focused) { if (focused) suggestions?.of(field, value).orEmpty() else emptyList() }
    var open by remember { mutableStateOf(true) }
    ExposedDropdownMenuBox(expanded = open && offered.isNotEmpty(), onExpandedChange = { open = it }, modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // The field's label, as LyrifyField draws it, with Reset at its end: in the label's line, so it never takes
            // room from a narrow field's text (Year, Track, Disc) and nothing moves as it comes and goes.
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = RESET_ICON).padding(bottom = 2.dp)) {
                Text(stringResource(field.label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                if (form.changed(field)) {
                    ChromeIconButton(
                        R.drawable.ic_undo,
                        stringResource(R.string.edit_reset),
                        { onChange(form.start[field].orEmpty()) },
                        // Its 48 dp touch target reaches past the line, which keeps the icon's height.
                        modifier = Modifier.layout { measurable, constraints ->
                            val target = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                            val line = RESET_ICON.roundToPx()
                            layout(target.width, line) { target.place(0, (line - target.height) / 2) }
                        },
                        glass = false,
                        size = RESET_ICON,
                        iconSize = RESET_ICON,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            LyrifyField(
                value = shown,
                onValueChange = { next ->
                    val changed = next.text != shown.text
                    typed = next
                    if (changed) {
                        open = true
                        onChange(next.text.take(length))
                    }
                },
                placeholder = if (field in form.mixed) stringResource(R.string.edit_keep_as_is) else null,
                isError = problem != null,
                // Next goes on to the field below; Genre is the last in both editors.
                keyboardOptions = (if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions(capitalization = KeyboardCapitalization.Words))
                    .copy(imeAction = if (field == TagField.GENRE) ImeAction.Done else ImeAction.Next),
                modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable).onFocusChanged { focused = it.isFocused },
            )
            if (problem != null) {
                Text(stringResource(problem.words(field)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(start = 16.dp))
            }
        }
        // LyrifyMenu's look; the Material menu for a field being typed in keeps the focus, and the keyboard, on the field.
        ExposedDropdownMenu(
            expanded = open && offered.isNotEmpty(),
            onDismissRequest = { open = false },
            matchAnchorWidth = false,
            shape = RoundedCornerShape(20.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
            shadowElevation = 16.dp,
            border = BorderStroke(1.dp, LocalChromeColors.current.glassEdge),
        ) {
            offered.forEach { suggestion ->
                MenuRow(
                    suggestion.name,
                    icon = null,
                    onClick = {
                        val text = suggestion.value.take(length)
                        typed = TextFieldValue(text, TextRange(text.length))
                        open = false
                        onChange(text)
                    },
                    description = stringResource(R.string.edit_suggestion_use, suggestion.name),
                )
            }
        }
    }
}

/** Edit tags' suggestions for a field, built off the main thread once per library; null until built. */
@Composable
private fun rememberTagSuggestions(library: Library): TagSuggestions? {
    val built by produceState<TagSuggestions?>(null, library) { value = withContext(Dispatchers.Default) { TagSuggestions.of(library) } }
    return built
}

internal val TagField.label: Int
    get() = when (this) {
        TagField.TITLE -> R.string.edit_field_title
        TagField.ARTIST -> R.string.edit_field_artist
        TagField.ALBUM -> R.string.edit_field_album
        TagField.ALBUM_ARTIST -> R.string.edit_field_album_artist
        TagField.YEAR -> R.string.edit_field_year
        TagField.TRACK -> R.string.edit_field_track
        TagField.DISC -> R.string.edit_field_disc
        TagField.GENRE -> R.string.edit_field_genre
    }

private fun FieldProblem.words(field: TagField): Int = when (this) {
    FieldProblem.NEEDS_TEXT -> if (field == TagField.ALBUM) R.string.edit_problem_album else R.string.edit_problem_title
    FieldProblem.FOUR_DIGITS -> R.string.edit_problem_year
    FieldProblem.NUMBER -> R.string.edit_problem_number
}

/** Why a write left a song as it was, as the editor says it: the writer's reason, else its outcome's words. */
private fun SongResult.words(): Int = when (why) {
    Why.FORMAT -> R.string.edit_why_format
    Why.UNSAFE -> R.string.edit_why_unsafe
    Why.PERMISSION -> R.string.edit_why_permission
    Why.CHANGED -> R.string.edit_why_changed
    Why.UNREADABLE -> R.string.edit_why_unreadable
    Why.SAFETY_COPY -> R.string.edit_why_safety_copy
    null -> outcomeWords(outcome)
}

@Composable
internal fun Sentence(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * The cover: as it is (the first song's), the new one, or none; Change (the phone's photo picker), Find online (Covers
 * & tags' lookup, for [album] by [artist]), From your library (the cover of another album by the songs' artist) and
 * Remove, all off for songs KJB can't change. Each new cover is made by Covers & tags' cover pipeline; the Opus songs it
 * would not fit ([opus]) keep theirs, and a line says so.
 */
@Composable
internal fun CoverEditor(songs: List<Song>, opus: Map<String, Int>, cover: CoverEdit, onCover: (CoverEdit) -> Unit, album: String, artist: String, token: String, drafts: File) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    var finding by rememberSaveable { mutableStateOf(false) }
    var browsing by rememberSaveable { mutableStateOf(false) }
    val changeable = songs.any(TagEdits::changeable)

    // A cover chosen: shown at once, and kept for a turn of the phone and the process's end.
    suspend fun use(picture: TagPicture) {
        unreadDrafts -= token
        onCover(CoverEdit.Replace(picture))
        keepDraft(drafts, token, picture)
    }
    // After the process ended, the cover chosen comes back from its draft, read off the main thread; one gone or no
    // picture any more is lost, and the editor says so.
    LaunchedEffect(token) {
        if (token !in unreadDrafts) return@LaunchedEffect
        val data = withContext(Dispatchers.IO) { readDraft(File(drafts, token))?.takeIf { AndroidImageCodec.size(it) != null } }
        // A cover chosen or removed meanwhile wins.
        if (!unreadDrafts.remove(token)) return@LaunchedEffect
        if (data == null) {
            lostCovers += token
        } else {
            TagPicture(data, "", FRONT_COVER, "image/jpeg").let {
                coverDrafts[token] = it
                onCover(CoverEdit.Replace(it))
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                val picture = withContext(Dispatchers.IO) { picked(context, uri) }?.let { withContext(Dispatchers.Default) { pickedCover(it, AndroidImageCodec) } }
                if (picture != null) use(picture) else toasts.say(resources, R.string.edit_photo_failed)
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        val shown: Any? = when (cover) {
            CoverEdit.Keep -> songs.first().let { SongArt(it.path, it.ref.mediaStoreId) }
            is CoverEdit.Replace -> cover.picture.data
            CoverEdit.Remove, is CoverEdit.RemovePicture -> null
        }
        val chrome = LocalChromeColors.current
        SongCover(shown, Modifier.shadow(16.dp, RoundedCornerShape(22.dp), ambientColor = chrome.shadowStrong, spotColor = chrome.shadowStrong), size = COVER, shape = RoundedCornerShape(22.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            LyrifyButton(
                stringResource(R.string.edit_cover_change),
                onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                kind = ButtonKind.GHOST,
                icon = R.drawable.ic_photo_library,
                enabled = changeable,
                compact = true,
            )
            LyrifyButton(stringResource(R.string.edit_cover_find), onClick = { finding = true }, kind = ButtonKind.GHOST, icon = R.drawable.ic_travel_explore, enabled = changeable, compact = true)
            LyrifyButton(stringResource(R.string.edit_cover_library), onClick = { browsing = true }, kind = ButtonKind.GHOST, icon = R.drawable.ic_library_music, enabled = changeable, compact = true)
            LyrifyButton(
                stringResource(R.string.edit_cover_remove),
                onClick = {
                    unreadDrafts -= token
                    onCover(CoverEdit.Remove)
                },
                kind = ButtonKind.GHOST,
                icon = R.drawable.ic_hide_image,
                compact = true,
                enabled = changeable && cover != CoverEdit.Remove,
            )
        }
    }
    if (cover == CoverEdit.Keep && token in lostCovers) Fact(R.drawable.ic_info, stringResource(R.string.edit_cover_lost))
    if (cover is CoverEdit.Replace && songs.any { TagEdits.coverFor(it, cover, opus[it.path]) == CoverEdit.Keep }) Fact(R.drawable.ic_info, stringResource(R.string.edit_opus_note))
    if (finding) {
        FindOnlineSheet(songs, album, artist, onDismiss = { finding = false }) {
            finding = false
            use(it)
        }
    }
    if (browsing) {
        LibraryCoversSheet(songs, onDismiss = { browsing = false }) {
            browsing = false
            use(it)
        }
    }
}

/** The picked photo's bytes; null when it can't be read or is larger than any photo should be. */
private fun picked(context: Context, uri: Uri): ByteArray? = try {
    context.contentResolver.openInputStream(uri)?.use { readCapped(it, PHOTO_MAX_BYTES) }
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}

/**
 * [song]'s cover as the song holds it (Android's retriever, as an opened file's cover is read); null when it has none,
 * or one larger than a cover should be ([MAX_COVER_BYTES]).
 */
private fun embedded(song: Song): ByteArray? {
    val room = embeddedPictureBytes(File(song.path)) ?: return null
    if (room !in 1..MAX_COVER_BYTES) return null
    return try {
        MediaMetadataRetriever().use { tags ->
            tags.setDataSource(song.path)
            tags.embeddedPicture
        }
    } catch (_: RuntimeException) {
        null
    }
}

/** What Find online has found so far. */
private sealed interface Found {
    val covers: List<FoundCover>

    data class Looking(override val covers: List<FoundCover> = emptyList()) : Found

    data class Done(override val covers: List<FoundCover>) : Found

    data object Busy : Found {
        override val covers: List<FoundCover> = emptyList()
    }

    data object Failed : Found {
        override val covers: List<FoundCover> = emptyList()
    }
}

/** An album's cover Find online found: its release, and the small thumbnail shown until it is picked. */
private class FoundCover(val release: MbRelease, val thumbnail: ByteArray)

/**
 * Find online: the covers of the albums named [album] by [artist] (the songs' own when nothing is typed, a single by its
 * title), as small thumbnails, each shown as it arrives ([AlbumLookup.onlineCovers]); Use fetches that one cover at the
 * size written and makes it ready. Leaving stops the lookup.
 */
@Composable
private fun FindOnlineSheet(songs: List<Song>, album: String, artist: String, onDismiss: () -> Unit, onUse: suspend (TagPicture) -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    var getting by remember { mutableStateOf<MbRelease?>(null) }
    val found by produceState<Found>(Found.Looking(), songs, album, artist) {
        value = findCovers(TagsGraph.lookup(context), songs, album.trim(), artist.trim()) { value = it }
    }
    LyrifySheet(onDismiss = onDismiss, spacing = 12.dp) {
        Text(stringResource(R.string.edit_cover_find), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        val what = album.ifBlank { songs.first().title }
        Sentence(if (artist.isBlank()) stringResource(R.string.edit_find_sentence, what) else stringResource(R.string.edit_find_sentence_by, what, artist))
        found.covers.forEach { candidate ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SongCover(candidate.thumbnail, size = 64.dp, shape = RoundedCornerShape(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(candidate.release.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val about = listOfNotNull(candidate.release.year?.toString(), candidate.release.formats.firstOrNull()).joinToString(", ")
                    if (about.isNotEmpty()) Text(about, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val named = stringResource(R.string.edit_use_named, candidate.release.title)
                LyrifyButton(
                    stringResource(R.string.edit_use),
                    onClick = {
                        getting = candidate.release
                        scope.launch {
                            // The cover as it is written (1200 px, else 500), fetched only now, for this one.
                            val picture = (TagsGraph.lookup(context).cover(candidate.release) as? MetaAnswer.Ok)?.value?.let { withContext(Dispatchers.Default) { pickedCover(it, AndroidImageCodec) } }
                            getting = null
                            if (picture != null) onUse(picture) else toasts.say(resources, R.string.edit_cover_failed)
                        }
                    },
                    compact = true,
                    enabled = getting == null,
                    modifier = Modifier.semantics { contentDescription = named },
                )
            }
        }
        val looking = stringResource(if (getting != null) R.string.edit_find_getting else R.string.edit_find_looking)
        when (val now = found) {
            is Found.Looking -> SungBar(null, Modifier.fillMaxWidth().semantics { contentDescription = looking })
            is Found.Done -> if (getting != null) SungBar(null, Modifier.fillMaxWidth().semantics { contentDescription = looking }) else if (now.covers.isEmpty()) Sentence(stringResource(R.string.edit_find_none))
            Found.Busy -> Sentence(stringResource(R.string.edit_find_busy))
            Found.Failed -> Sentence(stringResource(R.string.edit_find_failed))
        }
    }
}

/** Find online's lookup for [album] by [artist], each cover handed to [shown] as it arrives; editions sharing one cover once. */
private suspend fun findCovers(lookup: AlbumLookup, songs: List<Song>, album: String, artist: String, shown: (Found) -> Unit): Found {
    val phone = TagEdits.phoneAlbum(songs)
    val covers = mutableListOf<FoundCover>()
    val answer = lookup.onlineCovers(phone, album.ifEmpty { phone.title.orEmpty() }, artist.ifEmpty { null }) { release, thumbnail ->
        if (covers.none { it.thumbnail.contentEquals(thumbnail) }) {
            covers += FoundCover(release, thumbnail)
            shown(Found.Looking(covers.toList()))
        }
    }
    return when {
        answer == MetaAnswer.Busy && covers.isEmpty() -> Found.Busy
        answer is MetaAnswer.Failed && covers.isEmpty() -> Found.Failed
        else -> Found.Done(covers)
    }
}

/**
 * From your library: the covers of the other albums by the songs' album artist (else their artist) in the library, on
 * Library's album cards ([TagEdits.libraryAlbums]); a tap takes that album's cover, as its songs hold it, through the
 * cover pipeline as a picked photo is.
 */
@Composable
private fun LibraryCoversSheet(songs: List<Song>, onDismiss: () -> Unit, onUse: suspend (TagPicture) -> Unit) {
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val library = rememberLibraryUi()?.library ?: return
    val albums = remember(library, songs) { TagEdits.libraryAlbums(library, songs) }
    val name = songs.first().let { it.albumArtist?.takeIf(String::isNotBlank) ?: it.artist }.orEmpty()
    LyrifySheet(onDismiss = onDismiss, spacing = 12.dp) {
        Text(stringResource(R.string.edit_cover_library), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Sentence(stringResource(if (albums.isEmpty()) R.string.edit_library_none else R.string.edit_library_sentence, name))
        albums.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                pair.forEach { other ->
                    AlbumCard(other.title, other.year?.toString(), other.songs.firstOrNull(), Modifier.weight(1f)) {
                        scope.launch {
                            val picture = withContext(Dispatchers.IO) { other.songs.firstNotNullOfOrNull(::embedded) }?.let { withContext(Dispatchers.Default) { pickedCover(it, AndroidImageCodec) } }
                            if (picture != null) onUse(picture) else toasts.say(resources, R.string.edit_cover_failed)
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/**
 * [lines] as the editor shows them: each field's name, "None" for no value, a song's own line ("3 · Lamp Oil") for
 * Number in this order; then the cover, when [plans] change it.
 */
private fun previewLines(lines: List<PreviewLine>, plans: List<SongPlan>, resources: Resources): List<ChangeLine> {
    val none = resources.getString(R.string.edit_none)
    val shown = lines.map { line ->
        val old = line.old.ifEmpty { none }
        ChangeLine(resources.getString(line.field.label), line.song?.let { resources.getString(R.string.edit_two_parts, old, it.title) } ?: old, line.new.ifEmpty { none })
    }
    val cover = plans.firstOrNull { it.cover != CoverEdit.Keep }?.cover?.let { change ->
        ChangeLine(resources.getString(R.string.edit_cover), resources.getString(R.string.edit_old_cover), resources.getString(if (change is CoverEdit.Replace) R.string.edit_new_cover else R.string.edit_no_cover))
    }
    return (shown + listOfNotNull(cover)).take(PREVIEW_LINES)
}

/** One "old → new" line: what it is ([what], a field or a song), and its values. */
internal class ChangeLine(val what: String, val old: String, val new: String)

/** The lines of what changes, on a card: each one's name, then old → new. */
@Composable
internal fun ChangeList(lines: List<ChangeLine>) {
    LyrifyCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            lines.forEach { line ->
                Column {
                    Text(line.what, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        stringResource(R.string.edit_old_new, line.old, line.new),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** KJB's one confirmation before a tag write: "Change 7 songs?" with what is written. */
@Composable
internal fun ConfirmWrite(count: Int, text: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    ConfirmDialog(
        title = pluralStringResource(R.plurals.edit_confirm_title, count, count),
        text = text,
        confirm = stringResource(R.string.edit_change),
        dismiss = stringResource(R.string.edit_cancel),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        icon = R.drawable.ic_sell,
        destructive = false,
    )
}

/**
 * The pictures chosen in open editors, by each editor's token: too large for the saved state, so they stay in memory
 * across a turn of the phone (and in a file, [keepDraft]) and only a word is saved. The last few only; main thread only.
 */
internal val coverDrafts = object : LinkedHashMap<String, TagPicture>() {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TagPicture>?): Boolean = size > MAX_DRAFTS
}

/**
 * An editor's cover choice across a turn of the phone, and across the process's end: a picture comes back from memory,
 * else as Keep until [CoverEditor] has read the editor's draft ([keepDraft], [unreadDrafts]).
 */
internal fun coverSaver(token: String): Saver<CoverEdit, String> = Saver(
    save = { cover ->
        when (cover) {
            CoverEdit.Keep -> KEEP
            CoverEdit.Remove -> REMOVE
            is CoverEdit.Replace -> REPLACE.also { coverDrafts[token] = cover.picture }
            // Undo's own: never an editor's choice.
            is CoverEdit.RemovePicture -> KEEP
        }
    },
    restore = { saved ->
        when (saved) {
            REMOVE -> CoverEdit.Remove
            REPLACE -> coverDrafts[token]?.let(CoverEdit::Replace) ?: CoverEdit.Keep.also { unreadDrafts += token }
            else -> CoverEdit.Keep
        }
    },
)

/** The editors whose chosen cover came back after the process ended, its draft still to read, by token. Main thread only. */
internal val unreadDrafts = mutableSetOf<String>()

/** The editors whose chosen cover was lost with the process (its draft gone or broken), by token: they say so. Main thread only. */
internal val lostCovers = mutableStateSetOf<String>()

/** Keeps [picture], editor [token]'s cover, in memory and in [dir], written off the main thread; the last few editors' only. */
internal suspend fun keepDraft(dir: File, token: String, picture: TagPicture) {
    coverDrafts[token] = picture
    lostCovers -= token
    val kept = coverDrafts.keys.toSet()
    withContext(NonCancellable) {
        draftFiles.withLock {
            withContext(Dispatchers.IO) {
                try {
                    dir.mkdirs()
                    // Whole under another name first: a write the process's end cuts short is never read as the draft.
                    val part = File(dir, token + PART)
                    part.writeBytes(picture.data)
                    if (!part.renameTo(File(dir, token))) part.delete()
                    dir.listFiles()?.filter { it.name.removeSuffix(PART) !in kept }?.forEach(File::delete)
                } catch (_: IOException) {
                    // safe: it still comes back across a turn of the phone, from memory
                }
            }
        }
    }
}

/** Forgets editor [token]'s cover: the editor has ended (saved, closed or left). */
internal fun dropDraft(dir: File, token: String) {
    coverDrafts.remove(token)
    unreadDrafts -= token
    lostCovers -= token
    edits.launch { draftFiles.withLock { withContext(Dispatchers.IO) { File(dir, token).delete() } } }
}

/** The drafts' writes and deletes, one at a time in the order the editors asked (taken on the main thread). */
private val draftFiles = Mutex()

private fun readDraft(file: File): ByteArray? = try {
    file.takeIf(File::exists)?.readBytes()
} catch (_: IOException) {
    null
}

/**
 * An open editor's Save and its questions, by the editor's token: they outlive a turn of the phone, which makes the
 * editor again, so it still says Saving while its write runs, then shows how it went, and still asks what it asked. The
 * write's end ([done]) closes the editor on screen then and tells its [toasts]. The last few editors' only; main thread
 * only.
 */
internal class EditorRun {
    var saving by mutableStateOf(false)
    var left by mutableStateOf(emptyList<SongResult>())
    var asking by mutableStateOf<List<SongPlan>?>(null)

    /** The edit and the other songs that share what it renames, while "Also change" asks. */
    var offering by mutableStateOf<Pair<List<SongPlan>, List<SongPlan>>?>(null)

    /** While the other songs that share what the edit renames are found. */
    var looking by mutableStateOf(false)

    /** The number of the newest Also change lookup: an older one's answer is dropped. */
    var lookup = 0

    /** The write changed every song: the editor closes, on the screen it is on then. */
    var done by mutableStateOf(false)
    var toasts by mutableStateOf(ToastState.Detached)
}

private val editorRuns = object : LinkedHashMap<String, EditorRun>() {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, EditorRun>?): Boolean = size > MAX_DRAFTS
}

/** The editor [token]'s [EditorRun], told of the screen it is on now. */
@Composable
private fun rememberEditorRun(token: String): EditorRun {
    val toasts = LocalToasts.current
    val run = remember(token) { editorRuns.getOrPut(token, ::EditorRun) }
    SideEffect { run.toasts = toasts }
    return run
}

private const val KEEP = "keep"
private const val REMOVE = "remove"
private const val REPLACE = "replace"
private const val MAX_DRAFTS = 4
private const val COVER_DRAFTS = "cover-drafts"
private const val PART = ".part"
private val OGG_EXTENSIONS = setOf("ogg", "opus")

private val FORM_JSON = Json { ignoreUnknownKeys = true }

/** The form across a turn of the phone, as text; one this version can't read starts over. */
private val FORM_SAVER: Saver<TagForm, String> = Saver(
    save = { FORM_JSON.encodeToString(TagForm.serializer(), it) },
    restore = {
        try {
            FORM_JSON.decodeFromString(TagForm.serializer(), it)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    },
)

private val COVER = 124.dp
private val RESET_ICON = 16.dp
private const val TEXT_LENGTH = 200
private const val NUMBER_LENGTH = 4
private const val PHOTO_MAX_BYTES = 64 * 1024 * 1024
private const val PREVIEW_LINES = 6
