package app.lyrify.ui

import androidx.annotation.DrawableRes
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lyrify.R
import app.lyrify.huddle.HuddleState
import app.lyrify.huddle.Received
import app.lyrify.settings.DockTab

/** The rows of Tools, in order: KJB's 2.0 features with Trash after Duplicates and Bookmarks after Tones, Covers & tags, then Insights, Huddle and Settings. */
enum class Tool(@StringRes val title: Int, @DrawableRes val icon: Int, val page: Page) {
    CHECK(R.string.check_title, R.drawable.ic_help_fill, Page.Check(null)),
    DUPLICATES(R.string.dupes_title, R.drawable.ic_content_copy, Page.Duplicates),
    TRASH(R.string.trash_title, R.drawable.ic_delete, Page.Trash),
    TONES(R.string.tones_title, R.drawable.ic_ring_volume, Page.Tones),
    BOOKMARKS(R.string.bookmarks_title, R.drawable.ic_bookmark, Page.Bookmarks),
    COVERS_TAGS(R.string.tools_covers, R.drawable.ic_sell, Page.CoversTags),
    DOWNLOADS(R.string.dl_title, R.drawable.ic_download, Page.Downloads),
    AI(R.string.ai_title, R.drawable.ic_auto_awesome, Page.Ai),
    INSIGHTS(R.string.stats_title, R.drawable.ic_bar_chart, Page.Listening),
    HUDDLE(R.string.huddle_title, R.drawable.ic_group, Page.Huddle()),
    SETTINGS(R.string.settings_title, R.drawable.ic_settings, Page.Settings()),
}

/** A Tools row's one-line status: words both phones have ([Text], [Count]), or a phone's own. */
interface RowLine {
    @Composable
    fun text(): String

    data class Text(@StringRes val res: Int) : RowLine {
        @Composable
        override fun text(): String = stringResource(res)
    }

    data class Count(@PluralsRes val res: Int, val count: Int) : RowLine {
        @Composable
        override fun text(): String = pluralStringResource(res, count, count)
    }
}

/** A Tools row: its status [line], a count [badge] (songs to check, groups not opened yet, albums to review), and a [dot] (AI needs the user). */
data class ToolRow(val tool: Tool, val line: RowLine?, val badge: Int? = null, val dot: Boolean = false)

/** A feature's line and badge on its Tools row. */
data class EntryRow(val line: RowLine, val badge: Int?)

/**
 * Huddle's line on Tools: how many friends, with the cards not opened yet among the newest friends sent ([inbox],
 * [app.lyrify.huddle.Huddle.inbox]) as its badge; what it is for before the first.
 */
fun huddleEntry(state: HuddleState, inbox: List<Received>): EntryRow = when {
    state.friends.isNotEmpty() -> {
        val here = state.friends.mapTo(HashSet()) { it.id }
        EntryRow(RowLine.Count(R.plurals.huddle_friends, state.friends.size), inbox.count { !it.opened && it.friend in here }.takeIf { it > 0 })
    }
    // A friend request in a Camp (F2) is not one of yours waiting.
    state.invites.any { it.forSelf == null } -> EntryRow(RowLine.Text(R.string.huddle_tool_waiting), null)
    else -> EntryRow(RowLine.Text(R.string.huddle_tool_none), null)
}

/** The Tools row's state ([huddleEntry]); null until Huddle is read. */
@Composable
fun huddleRow(): EntryRow? {
    val inbox = rememberHuddleInbox()
    return rememberHuddleState()?.let { huddleEntry(it, inbox.orEmpty()) }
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
                    val attention = stringResource(R.string.nav_attention)
                    DotBadge(Modifier.semantics { contentDescription = attention })
                }
                Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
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
