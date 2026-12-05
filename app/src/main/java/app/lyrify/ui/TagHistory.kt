package app.lyrify.ui

import android.content.Context
import android.content.res.Resources
import android.text.format.DateUtils
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lyrify.LOG_TAG
import app.lyrify.R
import app.lyrify.library.CollectionKind
import app.lyrify.library.FavouriteCollection
import app.lyrify.library.Library
import app.lyrify.library.LibraryGraph
import app.lyrify.library.LibraryState
import app.lyrify.library.Song
import app.lyrify.logFailures
import app.lyrify.tags.BatchResult
import app.lyrify.tags.EditKind
import app.lyrify.tags.EditWords
import app.lyrify.tags.FavouriteMoves
import app.lyrify.tags.HistoryRow
import app.lyrify.tags.SongPlan
import app.lyrify.tags.TagsGraph
import app.lyrify.tags.historyRows
import app.lyrify.tags.report
import app.lyrify.tags.undoEdit
import app.lyrify.tags.writeWords
import app.lyrify.tags.writeEdit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// History (milestone T3: player-spec "Edit tags" > History, plan section 12), and how every tag edit is written and
// undone: in the background, to its end, with a message that offers Undo. Covers & tags' own edits show here too.

/** Tools > Covers & tags > History: every edit, the newest first, each with Undo until all its songs are undone. */
@Composable
fun TagHistoryPage() {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val toasts = LocalToasts.current
    val access = rememberNotificationAccess()
    // The count the list on screen was read at: Undo stays off until one read from an Undo's end on is in.
    var readFrom by remember { mutableIntStateOf(-1) }
    // Read again after each write and Undo.
    val rows by produceState<List<HistoryRow>?>(null, finished) {
        val from = finished
        value = withContext(Dispatchers.IO) { historyRows(TagsGraph.undo(context).memory()) }
        readFrom = from
    }
    PageFrame(topBar = { under, backdrop -> BackTopBar(stringResource(R.string.edit_history), under, backdrop) { nav.back() } }) { padding ->
        FadeThrough(rows, Modifier.fillMaxSize(), kind = { it == null }) { read ->
            val shown = read ?: return@FadeThrough
            val reduced = LocalReducedMotion.current
            LazyColumn(contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 16.dp)) {
                if (!access) item(key = "access", contentType = "access") { AccessLine(rowMotion(reduced).padding(horizontal = ScreenPadding, vertical = 8.dp)) }
                if (shown.isEmpty()) {
                    item(key = "empty", contentType = "empty") {
                        EmptyState(EmptyArt.Icon(R.drawable.ic_history), stringResource(R.string.edit_no_edits), rowMotion(reduced).padding(top = 48.dp), text = stringResource(R.string.edit_history_empty))
                    }
                }
                items(shown, key = { it.id }, contentType = { "edit" }) { row ->
                    Box(rowMotion(reduced)) {
                        HistoryLine(row, enabled = access && undoing == 0 && readFrom >= undoneAt) {
                            undoing++
                            val app = context.applicationContext
                            edits.launch {
                                val result = try {
                                    undoOrNull(app, row.id, row.kind)
                                } finally {
                                    undoneAt = ++finished
                                    undoing--
                                }
                                showOnScreen({ toasts }, undoneToast(resources, result))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One edit: its kind's icon, its label, its songs and when; Undo, or "Undone" once every song is. */
@Composable
private fun HistoryLine(row: HistoryRow, enabled: Boolean, onUndo: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val songs = pluralStringResource(R.plurals.lib_songs, row.songs, row.songs)
    val time = DateUtils.getRelativeTimeSpanString(row.at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = ScreenPadding, vertical = 8.dp),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(colors.surfaceContainerHigh)) {
            Icon(painterResource(row.kind.icon), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(24.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(row.label, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(stringResource(R.string.edit_two_parts, songs, time), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1)
        }
        if (row.undone) {
            StatusPill(stringResource(R.string.edit_undone_pill), null)
        } else {
            val named = stringResource(R.string.edit_undo_named, row.label)
            LyrifyButton(
                stringResource(R.string.edit_undo),
                onClick = onUndo,
                modifier = Modifier.semantics { contentDescription = named },
                kind = ButtonKind.GHOST,
                compact = true,
                enabled = enabled,
            )
        }
    }
}

private val EditKind.icon: Int
    get() = when (this) {
        EditKind.SONG -> R.drawable.ic_sell
        EditKind.ALBUM -> R.drawable.ic_album
        EditKind.ARTIST -> R.drawable.ic_person
        EditKind.MERGE -> R.drawable.ic_merge
        EditKind.COVERS_TAGS -> R.drawable.ic_travel_explore
    }

// Writing

/** Tag edits run here: a write runs to its end, and says how it went, even when the screen that started it closes. */
internal val edits = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + logFailures)

/** How many writes and Undos [edits] has finished: History reads its list again at each. */
private var finished by mutableIntStateOf(0)

/** How many Undos run now, from any History page or message: every Undo stays off meanwhile, across a turn too. */
private var undoing by mutableIntStateOf(0)

/** The count History's last Undo ended at ([finished]). */
private var undoneAt by mutableIntStateOf(0)

/** Shows [toast] from [edits], so it stays up after the screen that asked for it closes. */
internal fun ToastState.later(toast: Toast) {
    edits.launch { show(toast) }
}

/**
 * Writes [plans] as one History entry of [kind] shown as [label] ([writeEdit]: favourites follow); once done, says how
 * it went ([saved] when every song took it), with Undo, on the [toasts] shown then, while [after] moves the screen on,
 * given what was written: null when the write failed unexpectedly, and nothing new was.
 */
internal fun startWrite(
    context: Context,
    toasts: () -> ToastState,
    resources: Resources,
    plans: List<SongPlan>,
    kind: EditKind,
    label: String,
    saved: String,
    after: suspend (BatchResult?) -> Unit = {},
) {
    val app = context.applicationContext
    edits.launch {
        val result = try {
            writeEdit(app, plans, kind, label) { pairs, before -> if (kind in FOLLOWED) followPages(app, pairs, before) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(LOG_TAG, "tag write failed: ${e.javaClass.simpleName}")
            null
        }
        finished++
        edits.launch {
            val entry = (result as? BatchResult.Done)?.entryId
            val toast = result?.let { writtenToast(resources, it, saved, plans.count { plan -> plan.job != null }) }
                ?: Toast(resources.getString(R.string.edit_save_failed), R.drawable.ic_error, Tone.ERROR)
            if (showOnScreen(toasts, toast.copy(action = entry?.let { resources.getString(R.string.lib_undo) })) && entry != null) {
                // History's Undo buttons stay off meanwhile, as for their own.
                undoing++
                val undone = try {
                    undoOrNull(app, entry, kind)
                } finally {
                    undoneAt = ++finished
                    undoing--
                }
                showOnScreen(toasts, undoneToast(resources, undone))
            }
        }
        after(result)
    }
}

/**
 * Shows [toast] on [toasts]' state; when a turn of the phone ends that state first, on the new activity's
 * ([newestToasts]) once it is made, within [TURN_WAIT_MS]. True when its action was tapped.
 */
private suspend fun showOnScreen(toasts: () -> ToastState, toast: Toast): Boolean {
    val state = toasts()
    if (state.show(toast)) return true
    if (!state.ended) return false
    return withTimeoutOrNull(TURN_WAIT_MS) { snapshotFlow { newestToasts }.first { it?.ended == false } }?.show(toast) == true
}

/**
 * The album and artist pages [changed] songs leave follow them, as their hearts do ([FavouriteMoves]): [changed] is each
 * song written, before and after, and [before] the library as it read them before. Each page moves on its own, once the
 * library has its new name and no longer its old one ([awaitLibrary]), on the newest screen and again on each one a turn
 * of the phone makes within [TURN_WAIT_MS] while that still holds. On the main thread; nothing waits for it.
 */
internal fun followPages(app: Context, changed: List<Pair<Song, Song>>, before: Library) {
    edits.launch {
        val nav = withTimeoutOrNull(TURN_WAIT_MS) { snapshotFlow { newestNavigator }.first { it != null } } ?: return@launch
        val pages = nav.state.stacks.values.flatten().mapNotNullTo(HashSet()) { entry ->
            when (val page = entry.page) {
                is Page.Album -> FavouriteCollection(CollectionKind.ALBUM, page.key)
                is Page.Artist -> FavouriteCollection(CollectionKind.ARTIST, page.name)
                else -> null
            }
        }
        FavouriteMoves.of(changed, before, pages).forEach { move ->
            launch {
                val has = { library: Library, at: FavouriteCollection -> (if (at.kind == CollectionKind.ALBUM) library.album(at.key) else library.artist(at.key)) != null }
                val settled = { library: Library -> has(library, move.to) && !has(library, move.from) }
                val page = { at: FavouriteCollection -> if (at.kind == CollectionKind.ALBUM) Page.Album(at.key) else Page.Artist(at.key) }
                if (!awaitLibrary(app, settled)) return@launch
                withTimeoutOrNull(TURN_WAIT_MS) {
                    snapshotFlow { newestNavigator }.filterNotNull().collect { newest ->
                        // A later Undo may have moved the songs back meanwhile.
                        val now = (LibraryGraph.repository(app).state.value as? LibraryState.Ready)?.library
                        if (now != null && settled(now)) newest.rename(page(move.from), page(move.to))
                    }
                }
            }
        }
    }
}

/** Undoes History entry [entry] of [kind] ([undoEdit]); null, logged, when it failed unexpectedly. */
private suspend fun undoOrNull(app: Context, entry: Long, kind: EditKind): BatchResult? = try {
    undoEdit(app, entry) { pairs, before -> if (kind in FOLLOWED) followPages(app, pairs, before) }
} catch (e: Exception) {
    if (e is CancellationException) throw e
    Log.w(LOG_TAG, "tag undo failed: ${e.javaClass.simpleName}")
    null
}

/** What a write says. */
private fun writtenToast(resources: Resources, result: BatchResult, saved: String, asked: Int): Toast = when (result) {
    BatchResult.SessionsUnknown -> Toast(resources.getString(R.string.edit_need_access), R.drawable.ic_error, Tone.ERROR)
    BatchResult.NotEnoughSpace -> Toast(resources.getString(R.string.edit_no_space), R.drawable.ic_error, Tone.ERROR)
    // Undo's list can't be read: nothing was written.
    BatchResult.HistoryUnreadable -> Toast(resources.getString(R.string.edit_not_changed), R.drawable.ic_error, Tone.ERROR)
    is BatchResult.Done -> {
        val report = result.report()
        when (report.writeWords()) {
            EditWords.PAUSED -> Toast(resources.getString(R.string.tags_paused), R.drawable.ic_error, Tone.ERROR)
            EditWords.NOTHING_CHANGED -> Toast(resources.getString(R.string.edit_nothing_changed), R.drawable.ic_sell)
            EditWords.IN_USE -> Toast(resources.getQuantityString(R.plurals.edit_in_use, report.busy, report.busy), R.drawable.ic_error, Tone.ERROR)
            EditWords.IN_USE_AND_NOT_CHANGED -> Toast(resources.getString(R.string.edit_in_use_not_changed), R.drawable.ic_error, Tone.ERROR)
            EditWords.NOT_CHANGED -> Toast(resources.getQuantityString(R.plurals.edit_not_changed_songs, report.failed, report.failed), R.drawable.ic_error, Tone.ERROR)
            EditWords.PARTLY -> Toast(resources.getQuantityString(R.plurals.edit_partly, asked, report.written, asked), R.drawable.ic_sell)
            EditWords.SAVED -> Toast(saved, R.drawable.ic_sell)
        }
    }
}

/**
 * What an Undo says: done, the fields or songs it kept because they changed since, or what it could not do (null: it
 * failed unexpectedly).
 */
internal fun undoneToast(resources: Resources, result: BatchResult?): Toast = when (result) {
    BatchResult.SessionsUnknown -> Toast(resources.getString(R.string.edit_need_access), R.drawable.ic_error, Tone.ERROR)
    BatchResult.NotEnoughSpace -> Toast(resources.getString(R.string.edit_no_space), R.drawable.ic_error, Tone.ERROR)
    null, BatchResult.HistoryUnreadable -> Toast(resources.getString(R.string.tags_undo_failed), R.drawable.ic_error, Tone.ERROR)
    is BatchResult.Done -> {
        val report = result.report()
        when {
            report.paused > 0 -> Toast(resources.getString(R.string.tags_paused), R.drawable.ic_error, Tone.ERROR)
            report.busy + report.failed > 0 -> Toast(resources.getString(R.string.edit_undo_partly), R.drawable.ic_error, Tone.ERROR)
            report.written == 0 -> Toast(resources.getString(R.string.edit_nothing_to_undo), R.drawable.ic_undo)
            report.changedSince > 0 -> Toast(resources.getQuantityString(R.plurals.edit_undone_skipped, report.changedSince, report.changedSince), R.drawable.ic_undo)
            report.skippedFields > 0 -> Toast(resources.getQuantityString(R.plurals.edit_undone_kept, report.skippedFields, report.skippedFields), R.drawable.ic_undo)
            else -> Toast(resources.getString(R.string.edit_undone), R.drawable.ic_undo)
        }
    }
}

/**
 * Reads the library again now (a write has just changed it), and waits up to [LIBRARY_WAIT_MS] until it is [ready]:
 * then a page can follow its album or artist to the new name. False when it did not get there in time.
 */
internal suspend fun awaitLibrary(context: Context, ready: (Library) -> Boolean): Boolean {
    val repository = LibraryGraph.repository(context)
    repository.refresh()
    return withTimeoutOrNull(LIBRARY_WAIT_MS) { repository.state.first { state -> (state as? LibraryState.Ready)?.library?.let(ready) == true } } != null
}

private const val LIBRARY_WAIT_MS = 5_000L

/** The edits whose album or artist pages follow them: the renames and merges. A song's own edit never moves a page. */
private val FOLLOWED = setOf(EditKind.ALBUM, EditKind.ARTIST, EditKind.MERGE)

/** How long a write's end waits for the new screen a turn of the phone makes. */
internal const val TURN_WAIT_MS = 5_000L
