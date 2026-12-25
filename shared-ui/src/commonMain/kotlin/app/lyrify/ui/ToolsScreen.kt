@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Received
import app.lyrify.settings.DockTab
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.ai_title
import app.lyrify.sharedui.bookmarks_title
import app.lyrify.sharedui.check_title
import app.lyrify.sharedui.dl_title
import app.lyrify.sharedui.dupes_title
import app.lyrify.sharedui.huddle_friends
import app.lyrify.sharedui.huddle_invite
import app.lyrify.sharedui.huddle_title
import app.lyrify.sharedui.huddle_tool_none
import app.lyrify.sharedui.huddle_tool_waiting
import app.lyrify.sharedui.nav_attention
import app.lyrify.sharedui.settings_title
import app.lyrify.sharedui.stats_title
import app.lyrify.sharedui.tones_title
import app.lyrify.sharedui.tools_covers
import app.lyrify.sharedui.trash_title
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.flow.combine
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** The rows of Tools, in order: KJB's 2.0 features with Trash after Duplicates and Bookmarks after Tones, Covers & tags, then Insights, Huddle and Settings. */
@HiddenFromObjC
enum class Tool(val title: StringResource, val icon: Int, val page: Page) {
    CHECK(Res.string.check_title, glyph(Glyph.HELP_FILL), Page.Check(null)),
    DUPLICATES(Res.string.dupes_title, glyph(Glyph.CONTENT_COPY), Page.Duplicates),
    TRASH(Res.string.trash_title, glyph(Glyph.DELETE), Page.Trash),
    TONES(Res.string.tones_title, glyph(Glyph.RING_VOLUME), Page.Tones),
    BOOKMARKS(Res.string.bookmarks_title, glyph(Glyph.BOOKMARK), Page.Bookmarks),
    COVERS_TAGS(Res.string.tools_covers, glyph(Glyph.SELL), Page.CoversTags),
    DOWNLOADS(Res.string.dl_title, glyph(Glyph.DOWNLOAD), Page.Downloads),
    AI(Res.string.ai_title, glyph(Glyph.AUTO_AWESOME), Page.Ai),
    INSIGHTS(Res.string.stats_title, glyph(Glyph.BAR_CHART), Page.Listening),
    HUDDLE(Res.string.huddle_title, glyph(Glyph.GROUP), Page.Huddle()),
    SETTINGS(Res.string.settings_title, glyph(Glyph.SETTINGS), Page.Settings()),
}

/** A Tools row's one-line status: words both phones have ([Text], [Count]), or a phone's own. */
@HiddenFromObjC
interface EntryLine {
    @Composable
    fun text(): String

    data class Text(val res: StringResource) : EntryLine {
        @Composable
        override fun text(): String = stringResource(res)
    }

    data class Count(val res: PluralStringResource, val count: Int) : EntryLine {
        @Composable
        override fun text(): String = pluralStringResource(res, count, plainNumber(count.toLong()))
    }
}

/** A Tools row: its status [line], a count [badge] (songs to check, groups not opened yet, albums to review), and a [dot] (AI needs the user). */
@HiddenFromObjC
data class ToolRow(val tool: Tool, val line: EntryLine?, val badge: Int? = null, val dot: Boolean = false)

/** A feature's line and badge on its Tools row. */
@HiddenFromObjC
data class EntryRow(val line: EntryLine, val badge: Int?)

/**
 * Huddle's line on Tools: how many friends, with the cards not opened yet among the newest friends sent ([inbox],
 * [app.lyrify.huddle.Huddle.inbox]) as its badge; before the first, what it is for, or on a phone that sends no
 * songs yet ([sendSongs]) how to begin.
 */
@HiddenFromObjC
fun huddleEntry(state: HuddleState, inbox: List<Received>, sendSongs: Boolean): EntryRow = when {
    state.friends.isNotEmpty() -> {
        val here = state.friends.mapTo(HashSet()) { it.id }
        EntryRow(EntryLine.Count(Res.plurals.huddle_friends, state.friends.size), inbox.count { !it.opened && it.friend in here }.takeIf { it > 0 })
    }
    // A friend request in a Camp (F2) is not one of yours waiting.
    state.invites.any { it.forSelf == null } -> EntryRow(EntryLine.Text(Res.string.huddle_tool_waiting), null)
    else -> EntryRow(EntryLine.Text(if (sendSongs) Res.string.huddle_tool_none else Res.string.huddle_invite), null)
}

/** The Tools row's state ([huddleEntry]); null until Huddle is read. */
@Composable
fun huddleRow(): EntryRow? {
    val inbox = rememberHuddleInbox()
    val sendSongs = LocalUiGraph.current.features.sendSongs
    return rememberHuddleState()?.let { huddleEntry(it, inbox.orEmpty(), sendSongs) }
}

/** How many bookmarks are kept; null until they are read. A place kept as music plays changes no count, so it redraws nothing here. */
@Composable
fun rememberBookmarkCount(): Int? {
    val extras = LocalUiGraph.current.extras
    return remember(extras) {
        extras.state.combine(extras.ready) { state, read -> state.bookmarks.values.sumOf { it.size }.takeIf { read } }
    }.collectAsStateWithLifecycle(null).value
}

// The screens

/**
 * Tools, the third tab: the tools this phone's KJB has, each with its status and badge, then Settings on its own. The
 * phone puts what it has to say first ([above]).
 */
@Composable
fun ToolsScreen(rows: List<ToolRow>, onOpen: (Page) -> Unit, above: LazyListScope.() -> Unit = {}) {
    PageFrame(
        topBar = { under, backdrop ->
            MainTopBar(DockTab.TOOLS, under, backdrop)
        },
    ) { padding ->
        val reduced = LocalReducedMotion.current
        LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 24.dp)) {
            above()
            item(key = "tools", contentType = "group") {
                GroupedRows(rowMotion(reduced)) {
                    rows.filter { it.tool != Tool.SETTINGS }.forEachIndexed { index, row -> ToolRowView(row, first = index == 0) { onOpen(row.tool.page) } }
                }
            }
            item(key = "settings", contentType = "settings") {
                Column(rowMotion(reduced)) {
                    Spacer(Modifier.height(16.dp))
                    GroupedRows { rows.filter { it.tool == Tool.SETTINGS }.forEach { row -> ToolRowView(row, first = true) { onOpen(row.tool.page) } } }
                }
            }
        }
    }
}

@Composable
private fun ToolRowView(row: ToolRow, first: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val (tile, onTile) = toolTile(row.tool)
    val line = row.line?.text()
    GroupedRow(
        row.tool.icon,
        stringResource(row.tool.title),
        tile = tile,
        onTile = onTile,
        first = first,
        supporting = line?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        onClick = onClick,
        minHeight = 72.dp,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.badge?.let { CountBadge(it) }
                if (row.dot) {
                    val attention = stringResource(Res.string.nav_attention)
                    DotBadge(Modifier.semantics { contentDescription = attention })
                }
                Icon(painterOf(glyph(Glyph.CHEVRON_RIGHT)), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
            }
        },
    )
}

/** The squircle behind a row's icon: Check these in its status tone, AI lyrics in the brand's, the rest neutral. */
@Composable
private fun toolTile(tool: Tool): Pair<Color, Color> {
    val colors = MaterialTheme.colorScheme
    val brand = LocalBrandColors.current
    return when (tool) {
        Tool.CHECK -> LocalStatusColors.current[Tone.CHECK].let { it.container to it.onContainer }
        Tool.AI -> brand.highlightContainer to brand.onHighlightContainer
        else -> colors.surfaceContainerHighest to colors.onSurfaceVariant
    }
}
