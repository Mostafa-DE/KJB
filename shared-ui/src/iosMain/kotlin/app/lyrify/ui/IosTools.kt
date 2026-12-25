package app.lyrify.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.lyrify.data.IosStartedOver
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsSection
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.backup_lost_title
import app.lyrify.sharedui.backup_start_fresh
import app.lyrify.sharedui.notices_off_line
import app.lyrify.sharedui.notices_off_title
import app.lyrify.sharedui.notices_turn_on
import app.lyrify.sharedui.started_over_line
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import platform.Foundation.NSBundle

/**
 * [SettingsScreen] on the iPhone, with no section of its own. First it says that a file could not be read, while a store has
 * its note of one ([IosStartedOver]), until Start fresh, and, to a person with friends, that notifications are off, while iOS
 * keeps KJB from them ([UiGraph.noticesRefused]), with the way to iOS's own switch ([onTurnOn]). What's new is not in
 * release 1 (u-plan.md A19).
 */
@Composable
internal fun IosSettingsScreen(settings: Settings, section: SettingsSection?, onTurnOn: () -> Unit = ::openNoticeSettings) {
    val nav = LocalNavigator.current
    val tour = LocalTour.current
    val scope = rememberCoroutineScope()
    var lost by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { lost = IosStartedOver.told() }
    val graph = LocalUiGraph.current
    var refused by remember { mutableStateOf(false) }
    // Asked anew each time KJB comes back: Turn on leads out of it.
    LifecycleResumeEffect(graph) {
        val look = scope.launch {
            val answer = graph.noticesRefused()
            // Whatever the graph's wait does, an older look's answer is not taken after a newer one's.
            ensureActive()
            refused = answer
        }
        onPauseOrDispose { look.cancel() }
    }
    // The row speaks of friends; while huddle.json can't be read, Huddle has none.
    val noticesOff = refused && !rememberHuddleState()?.friends.isNullOrEmpty()
    SettingsScreen(
        settings = settings,
        onChange = rememberSettingsChange(),
        versionName = NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: "",
        missing = setOfNotNull(SettingItem.WHATS_NEW, SettingItem.TOUR.takeIf { tour == null }),
        onOpen = nav::open,
        section = section,
        above = {
            if (lost || noticesOff) {
                GroupedRows(Modifier.padding(bottom = 16.dp)) {
                    if (lost) {
                        ToldRow(Glyph.ERROR, MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer, stringResource(Res.string.backup_lost_title), stringResource(Res.string.started_over_line), stringResource(Res.string.backup_start_fresh), first = true) {
                            scope.launch { lost = IosStartedOver.startFresh() }
                        }
                    }
                    if (noticesOff) ToldRow(Glyph.NOTIFICATIONS, neutralTile(), stringResource(Res.string.notices_off_title), stringResource(Res.string.notices_off_line), stringResource(Res.string.notices_turn_on), first = !lost, onTurnOn)
                }
            }
        },
        phoneSection = { at, _ -> error("$at is not the iPhone's") },
        phoneRow = { item, first ->
            // Settings closes and the tour starts from its first step, as on Android.
            if (item == SettingItem.TOUR) TourRow(first) {
                nav.back()
                tour?.start()
            } else {
                error("$item is not the iPhone's")
            }
        },
        onBack = { nav.back() },
    )
}

/** What Settings has to say over its sections: [title], its [line] and one button, [action]; [colors] are its tile's and its icon's. */
@Composable
private fun ToldRow(icon: Glyph, colors: Pair<Color, Color>, title: String, line: String, action: String, first: Boolean, onAction: () -> Unit) {
    GroupedRow(
        glyph(icon),
        title,
        tile = colors.first,
        onTile = colors.second,
        first = first,
        supporting = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(line)
                LyrifyButton(action, onClick = onAction, modifier = Modifier.align(Alignment.End), kind = ButtonKind.GHOST, compact = true, contentColor = MaterialTheme.colorScheme.onSurface)
            }
        },
    )
}
