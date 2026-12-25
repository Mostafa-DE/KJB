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
import androidx.compose.ui.unit.dp
import app.lyrify.data.StartedOver
import app.lyrify.huddle.IosHuddleGraph
import app.lyrify.library.search.RecentSearchesFile
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsSection
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.backup_lost_title
import app.lyrify.sharedui.backup_start_fresh
import app.lyrify.sharedui.started_over_line
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.FileSystem
import org.jetbrains.compose.resources.stringResource
import platform.Foundation.NSBundle

/**
 * [SettingsScreen] on the iPhone, with no section of its own. First it says that a file could not be read, while a store's
 * [StartedOver] note is in KJB's folder, until Start fresh. What's new is not in release 1 (u-plan.md A19).
 */
@Composable
internal fun IosSettingsScreen(settings: Settings, section: SettingsSection?) {
    val nav = LocalNavigator.current
    val tour = LocalTour.current
    val scope = rememberCoroutineScope()
    var lost by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // Recent searches keep no copy, so nothing is said of them.
        lost = withContext(Dispatchers.IO) { StartedOver.all(FileSystem.SYSTEM, IosHuddleGraph.launchFolder()).any { it.store != RecentSearchesFile.NOTE } }
    }
    SettingsScreen(
        settings = settings,
        onChange = rememberSettingsChange(),
        versionName = NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: "",
        missing = setOfNotNull(SettingItem.WHATS_NEW, SettingItem.TOUR.takeIf { tour == null }),
        onOpen = nav::open,
        section = section,
        above = {
            if (lost) {
                GroupedRows(Modifier.padding(bottom = 16.dp)) {
                    GroupedRow(
                        glyph(Glyph.ERROR),
                        stringResource(Res.string.backup_lost_title),
                        tile = MaterialTheme.colorScheme.errorContainer,
                        onTile = MaterialTheme.colorScheme.onErrorContainer,
                        first = true,
                        supporting = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(Res.string.started_over_line))
                                LyrifyButton(
                                    stringResource(Res.string.backup_start_fresh),
                                    onClick = {
                                        scope.launch { lost = withContext(Dispatchers.IO) { StartedOver.startFresh(FileSystem.SYSTEM, IosHuddleGraph.launchFolder()) { true }.isNotEmpty() } }
                                    },
                                    modifier = Modifier.align(Alignment.End),
                                    kind = ButtonKind.GHOST,
                                    compact = true,
                                    contentColor = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        },
                    )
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
