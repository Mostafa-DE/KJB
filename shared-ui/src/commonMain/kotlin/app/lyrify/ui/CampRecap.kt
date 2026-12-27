@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lyrify.huddle.CampRecap
import app.lyrify.huddle.HuddlePhotos
import app.lyrify.library.Library
import app.lyrify.library.Song
import app.lyrify.library.SongRef
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.camp_recap_missing
import app.lyrify.sharedui.camp_recap_playlist
import app.lyrify.sharedui.camp_recap_saved
import app.lyrify.sharedui.camp_you
import app.lyrify.sharedui.insights_close
import app.lyrify.sharedui.queue_playlist_failed
import app.lyrify.sharedui.recap_a_camp
import app.lyrify.sharedui.recap_breaks
import app.lyrify.sharedui.recap_comings
import app.lyrify.sharedui.recap_dedication
import app.lyrify.sharedui.recap_dedications
import app.lyrify.sharedui.recap_dedications_title
import app.lyrify.sharedui.recap_hosts_camp
import app.lyrify.sharedui.recap_in_favourites
import app.lyrify.sharedui.recap_joined
import app.lyrify.sharedui.recap_joins
import app.lyrify.sharedui.recap_lock
import app.lyrify.sharedui.recap_lost
import app.lyrify.sharedui.recap_loved_reactions
import app.lyrify.sharedui.recap_most_loved
import app.lyrify.sharedui.recap_most_loved_line
import app.lyrify.sharedui.recap_passed_mic
import app.lyrify.sharedui.recap_people
import app.lyrify.sharedui.recap_reactions
import app.lyrify.sharedui.recap_save
import app.lyrify.sharedui.recap_see_insights
import app.lyrify.sharedui.recap_songs_played
import app.lyrify.sharedui.recap_title
import app.lyrify.sharedui.recap_top_reactions
import app.lyrify.sharedui.recap_when
import app.lyrify.sharedui.recap_your_camp
import app.lyrify.stats.FriendName
import app.lyrify.suggestions.friendSong
import app.lyrify.suggestions.nameKey
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

// One Camp's recap (KJB 4.5, the owner's approved mockup): all a Camp leaves once it ends, on this phone only.

/**
 * The songs of [recap] this library holds, in the Camp's order and once each, found as Insights finds a friend's song
 * ([friendSong]), and how many of its songs it does not hold: what Save the setlist saves, and skips.
 */
@HiddenFromObjC
fun recapSongsHere(recap: CampRecap, library: Library): Pair<List<Song>, Int> {
    val byName = library.songs.filter { !it.isPodcast }.groupBy { nameKey(it.title, it.artist) }
    val found = recap.songs.distinctBy { it.hash }.map { friendSong(byName, it.song.title, it.song.artist, it.song.durationMs.takeIf { ms -> ms > 0 }) }
    return found.filterNotNull().distinct() to found.count { it == null }
}

/**
 * A recap's title: "You rocked it with Wren and Auk 🤘" for one you hosted, "Wren headlined 🎸" for a friend's, else (a
 * Camp from before KJB kept its host, or one whose host is no friend now) "Jamming with Wren and Auk 🤘"; "That's the show
 * 🎸" with no friend named.
 * Friends by [names], past ones too.
 */
@Composable
fun recapTitle(recap: CampRecap, names: Map<String, FriendName>): String {
    val with = recap.friends.keys.mapNotNull { names[it]?.name }
    val host = recap.host?.let { names[it]?.name }
    return when {
        recap.hosted && with.isNotEmpty() -> stringResource(Res.string.recap_your_camp, nameList(with))
        !recap.hosted && host != null -> stringResource(Res.string.recap_hosts_camp, host)
        with.isNotEmpty() -> stringResource(Res.string.recap_a_camp, nameList(with))
        else -> stringResource(Res.string.recap_title)
    }
}

/**
 * The Camp recap screen (the mockup's): its day and times, how long it went and with whom, the songs, people, reactions
 * and dedications; the most loved song, the dedications, the top reactions and the comings and goings, each hidden when
 * it has nothing; then Save the setlist ([onSave], with the songs this phone holds and how many it does not),
 * See in Insights ([onInsights], none when opened from there) and that only the recap is kept. Friends are named from
 * [friends] (past ones too); one no longer listed is left out. [favourites]: to say the most loved song is one.
 */
@Composable
fun CampRecapScreen(
    recap: CampRecap,
    friends: List<FriendName>,
    library: Library?,
    favourites: Set<SongRef>,
    onClose: () -> Unit,
    onSave: (songs: List<Song>, missing: Int) -> Unit,
    onInsights: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val names = friends.associateBy { it.id }
    val you = stringResource(Res.string.camp_you)
    val with = recap.friends.keys.mapNotNull { names[it] }
    val people = 1 + (recap.friends.keys + listOfNotNull(recap.host)).size + recap.others
    val byName = library?.songs.orEmpty().filter { !it.isPodcast }.groupBy { nameKey(it.title, it.artist) }
    Column(Modifier.fillMaxSize().background(colors.background)) {
        LyrifyTopBar(
            title = { Text(stringResource(Res.string.recap_title)) },
            navigation = { ChromeIconButton(glyph(Glyph.CLOSE), stringResource(Res.string.insights_close), onClose) },
        )
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            InsightsCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(painterOf(glyph(Glyph.LOCAL_FIRE_DEPARTMENT)), contentDescription = null, tint = HuddleGold, modifier = Modifier.size(16.dp))
                    Text(
                        stringResource(Res.string.recap_when, dayText(dayOf(recap.startedAt).date, weekday = true), clockTime(recap.startedAt), clockTime(recap.endedAt ?: recap.startedAt)),
                        style = CardKicker,
                        color = colors.onSurfaceVariant,
                    )
                }
                // No time kept (a 4.4 Camp folded after the upgrade, or a stay closed at its first look): hidden, never "0min" or the span.
                if (recap.inMs > 0) {
                    Text(
                        if (recap.inMs < ROUNDS_TO_NOTHING_MS) AnnotatedString(heardText(recap.inMs)) else bigTime(recap.inMs, SpanStyle(fontSize = 18.sp, fontWeight = FontWeight(650), color = colors.onSurfaceVariant)),
                        style = display(44, 46, -0.03, weight = 700),
                        color = colors.onSurface,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
                Text(recapTitle(recap, names), style = RowTitle, color = colors.onSurface, maxLines = 200, overflow = TextOverflow.Ellipsis)
                if (people > 1) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 10.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
                            FriendFace(you, OwnFaceColor, 34.dp, id = HuddlePhotos.OWN)
                            with.take(FACES_SHOWN).forEach { FriendFace(it.name, friendColor(it.id), 34.dp, ring = if (it.past) FaceRing.IDLE else FaceRing.NONE, id = it.id) }
                        }
                        Text(stringResource(Res.string.recap_people, formatCount(people)), style = FigureLabel, color = colors.onSurfaceVariant)
                    }
                }
            }
            InsightsCard {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SmallFigure(recap.songs.size.toLong(), pluralStringResource(Res.plurals.recap_songs_played, recap.songs.size), Modifier.weight(1f))
                    SmallFigure(people.toLong(), stringResource(Res.string.recap_joined, nameList(listOf(you) + with.map { it.name })), Modifier.weight(1f), maxLines = 200)
                }
                val reactions = recap.sent.values.sum() + recap.received.values.sum()
                val dedications = recap.dedications.size + recap.otherDedications
                if (reactions > 0 || dedications > 0) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                        if (reactions > 0) SmallFigure(reactions.toLong(), pluralStringResource(Res.plurals.recap_reactions, reactions), Modifier.weight(1f))
                        if (dedications > 0) SmallFigure(dedications.toLong(), pluralStringResource(Res.plurals.recap_dedications, dedications), Modifier.weight(1f))
                    }
                }
            }
            recap.loved.maxByOrNull { it.value }?.let { (hash, times) ->
                val loved = recap.songs.firstOrNull { it.hash == hash } ?: return@let
                val here = friendSong(byName, loved.song.title, loved.song.artist, loved.song.durationMs.takeIf { it > 0 })
                InsightsCard {
                    CardHead(stringResource(Res.string.recap_most_loved), glyph(Glyph.FAVORITE_FILL), stringResource(Res.string.recap_most_loved_line))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.semantics(mergeDescendants = true) {}) {
                        if (here != null) SongCover(SongArt(here.path, here.ref.mediaStoreId), size = 56.dp, shape = RoundedCornerShape(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(loved.song.title, style = RowTitle, color = colors.onSurface, maxLines = 100, overflow = TextOverflow.Ellipsis)
                            loved.song.artist?.let { Text(it, style = FigureLabel, color = colors.onSurfaceVariant, maxLines = 100, overflow = TextOverflow.Ellipsis) }
                            Text(pluralStringResource(Res.plurals.recap_loved_reactions, times, formatCount(times)), style = FigureLabel, color = colors.onSurfaceVariant)
                            if (here != null && here.ref in favourites) Text(stringResource(Res.string.recap_in_favourites), style = FigureLabel, color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
            // A dedication to or from a friend no longer listed is left out.
            val dedications = recap.dedications.filter { (it.from == HuddlePhotos.OWN || it.from in names) && (it.to == HuddlePhotos.OWN || it.to in names) }
            if (dedications.isNotEmpty()) {
                InsightsCard {
                    CardHead(stringResource(Res.string.recap_dedications_title), glyph(Glyph.SEND))
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        // On a 320 dp phone with the largest text KJB's longest title takes 44 lines, two names 16 and a note 12. A backup
                        // may bring 1,000 of these rows, which much past 100 lines each are too tall to draw.
                        dedications.forEach { dedication ->
                            val from = if (dedication.from == HuddlePhotos.OWN) you else checkNotNull(names[dedication.from]).name
                            val to = if (dedication.to == HuddlePhotos.OWN) you else checkNotNull(names[dedication.to]).name
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.semantics(mergeDescendants = true) {}) {
                                Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                                    listOf(dedication.from to from, dedication.to to to).forEach { (id, name) ->
                                        FriendFace(name, if (id == HuddlePhotos.OWN) OwnFaceColor else friendColor(id), 28.dp, id = id)
                                    }
                                }
                                Column(Modifier.weight(1f)) {
                                    recap.songs.firstOrNull { it.hash == dedication.hash }?.let { Text(it.song.title, style = RowTitle, color = colors.onSurface, maxLines = 50, overflow = TextOverflow.Ellipsis) }
                                    Text(stringResource(Res.string.recap_dedication, from, to), style = FigureLabel, color = colors.onSurfaceVariant, maxLines = 20, overflow = TextOverflow.Ellipsis)
                                    dedication.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurface, maxLines = 15, overflow = TextOverflow.Ellipsis) }
                                }
                            }
                        }
                    }
                }
            }
            val top = (recap.sent.keys + recap.received.keys).associateWith { (recap.sent[it] ?: 0) + (recap.received[it] ?: 0) }.entries.sortedByDescending { it.value }.take(TOP_REACTIONS)
            if (top.isNotEmpty()) {
                InsightsCard {
                    CardHead(stringResource(Res.string.recap_top_reactions), glyph(Glyph.ADD_REACTION))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        top.forEach { (emoji, times) ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.heightIn(min = 32.dp).background(colors.surface, RoundedCornerShape(16.dp)).semantics(mergeDescendants = true) {}.padding(start = 5.dp, end = 12.dp),
                            ) {
                                ReactionEmoji(emoji, taps = 0, size = 24.dp)
                                Text(formatCount(times), style = display(13, 16, weight = 700).tabular(), color = colors.onSurface)
                            }
                        }
                    }
                }
            }
            val heir = recap.newHost?.let { names[it]?.name }
            val counts = listOfNotNull(
                recap.joins.takeIf { it > 0 }?.let { pluralStringResource(Res.plurals.recap_joins, it, formatCount(it)) },
                recap.breaks.takeIf { it > 0 }?.let { pluralStringResource(Res.plurals.recap_breaks, it, formatCount(it)) },
                recap.lost.takeIf { it > 0 }?.let { pluralStringResource(Res.plurals.recap_lost, it, formatCount(it)) },
            )
            if (heir != null || counts.isNotEmpty()) {
                InsightsCard {
                    CardHead(stringResource(Res.string.recap_comings), glyph(Glyph.GROUP))
                    if (heir != null) Text(stringResource(Res.string.recap_passed_mic, heir), style = MaterialTheme.typography.bodyMedium, color = colors.onSurface, maxLines = 100, overflow = TextOverflow.Ellipsis)
                    if (counts.isNotEmpty()) Text(counts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenPadding)) {
                if (library != null && recap.songs.isNotEmpty()) {
                    LyrifyButton(stringResource(Res.string.recap_save), onClick = { recapSongsHere(recap, library).let { (songs, missing) -> onSave(songs, missing) } }, icon = glyph(Glyph.PLAYLIST_ADD), modifier = Modifier.fillMaxWidth())
                }
                onInsights?.let { LyrifyButton(stringResource(Res.string.recap_see_insights), onClick = it, kind = ButtonKind.SECONDARY, icon = glyph(Glyph.BAR_CHART), modifier = Modifier.fillMaxWidth()) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = ScreenPadding + 4.dp)) {
                Icon(painterOf(glyph(Glyph.LOCK)), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Text(stringResource(Res.string.recap_lock), style = FigureLabel, color = colors.onSurfaceVariant)
            }
            Spacer(Modifier.size(8.dp))
        }
    }
}

/**
 * A Camp's recap as a full screen view: [view]'s Camp from the Camp log (its recap with its rows not folded yet), its
 * friends named as Insights names them, past ones too; with no recap it closes. Save the setlist saves the songs held
 * here as the playlist "Camp, 8 Dec" and says how many are not on this phone; See in Insights opens Insights' Camp recaps,
 * unless the view came from there (4.5, design 3.8).
 */
@Composable
fun CampRecapView(view: FullScreen.CampRecap) {
    val nav = LocalNavigator.current
    val graph = LocalUiGraph.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val huddle = rememberHuddleState()
    val ui = rememberLibraryUi()
    val recap by produceState<CampRecap?>(null, view) {
        value = graph.campLog.recapOf(view.campId)
        if (value == null) nav.close(view)
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        recap?.let { shown ->
            val name = stringResource(Res.string.camp_recap_playlist, dayText(dayOf(shown.startedAt).date))
            CampRecapScreen(
                shown,
                friends = huddle?.let { state -> state.friends.map { FriendName(it.id, it.shownName, past = false) } + state.past.map { FriendName(it.id, it.name, past = true) } }.orEmpty(),
                library = ui?.library,
                favourites = ui?.playlists?.favouriteSongs.orEmpty().toSet(),
                onClose = { nav.close(view) },
                onSave = { songs, missing ->
                    graph.player.saveAsPlaylist(songs.map { it.ref }, name) { saved ->
                        scope.launch {
                            // None of its songs here: no empty playlist, only how many are missing.
                            when {
                                saved != null -> toasts.show(Toast(getPluralString(Res.plurals.camp_recap_saved, songs.size, saved, plainNumber(songs.size.toLong())), glyph(Glyph.PLAYLIST_ADD)))
                                songs.isNotEmpty() -> toasts.show(Toast(getString(Res.string.queue_playlist_failed), glyph(Glyph.SYNC_PROBLEM), Tone.ERROR))
                            }
                            if (missing > 0) toasts.show(Toast(getPluralString(Res.plurals.camp_recap_missing, missing, plainNumber(missing.toLong())), glyph(Glyph.INFO)))
                        }
                    }
                },
                onInsights = { nav.open(Page.CampRecaps) }.takeUnless { view.fromInsights || !graph.features.insights },
            )
        }
        // There while the recap is read, too: a message up as it opens moves here.
        ToastSlot(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = ScreenPadding), padding = PaddingValues(bottom = 12.dp))
    }
}

/** The recap's hero shows this many friends' faces after yours; its top reactions this many emojis (the mockup's). */
private const val FACES_SHOWN = 5
private const val TOP_REACTIONS = 5

