package app.lyrify.ui

import android.content.Context
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.lyrify.LOG_TAG
import app.lyrify.R
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsSection
import app.lyrify.settings.WidgetControl
import app.lyrify.settings.WidgetSettings
import app.lyrify.settings.WidgetTheme
import app.lyrify.widget.GlowLayout
import app.lyrify.widget.SimpleWidget
import app.lyrify.widget.SmallWidget
import app.lyrify.widget.Widgets
import app.lyrify.widget.stepsAside
import androidx.glance.appwidget.compose as composeWidget
import kotlin.math.roundToInt

/**
 * Settings > Display > Widget (4.1.1, items 83, 91, 93, 116; the mockup the user chose, handoff/widget/preview-widget-v1.html,
 * style A), also opened from a widget's Reconfigure on the home screen: the widget itself at the top, drawn as the home
 * screen draws it, at the size picked under it; its theme, its transparency, the cover, and which buttons Advanced and
 * Large show, each saying when it has no room on this phone and steps aside ([stepsAside]); and the jumps' seconds, which
 * are the player's own (Settings > Playback > Skip amounts). Every KJB widget on the home screen takes each change at once.
 * Settings' search opens it at its transparency or its cover ([found]), brought into view and lit up once ([foundMark]).
 */
@Composable
fun WidgetSettingsScreen(settings: Settings, onChange: ((Settings) -> Settings) -> Unit, onOpen: (Page) -> Unit, found: SettingItem? = null, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    // Once: not again after a turn of the phone.
    var going by rememberSaveable { mutableStateOf(found) }
    val lit = remember(going) { going?.let { FoundSetting(it) { going = null } } }
    val list = rememberLazyListState()
    // The transparency is the list's third item, the cover its fourth.
    LaunchedEffect(lit) { lit?.let { list.scrollToItem(if (it.item == SettingItem.WIDGET_COVER) 3 else 2) } }
    val context = LocalContext.current
    val look = settings.widget
    var size by rememberSaveable { mutableStateOf(GlowLayout.ADVANCED) }
    // While the slider moves; stored once it stops, so the file is written once.
    var sliding by remember { mutableStateOf<Float?>(null) }
    fun setLook(change: (WidgetSettings) -> WidgetSettings) = onChange { it.copy(widget = change(it.widget)) }
    // The widgets on the home screen take the look, also while nothing plays (the playback service pushes it while it runs).
    LaunchedEffect(look) { Widgets.refresh(context.applicationContext) }
    val screen = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp().value }
    // Four cells on this phone, as the mockup measures them: the screen less the home screen's margins.
    val advanced = stepsAside(GlowLayout.ADVANCED, screen - HOME_MARGINS_DP, look)
    val large = stepsAside(GlowLayout.LARGE, screen - HOME_MARGINS_DP, look)
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            LyrifyTopBar(
                title = { Text(stringResource(R.string.set_widget), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigation = { ChromeIconButton(R.drawable.ic_arrow_back, stringResource(R.string.check_back), onBack) },
            )
        },
    ) { padding ->
        LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp)) {
            item(contentType = "preview") {
                Column(Modifier.padding(horizontal = ScreenPadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    WidgetPreview(size, look, screen)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().selectableGroup()) {
                        GlowLayout.entries.forEach { layout ->
                            LyrifyChip(selected = size == layout, onClick = { size = layout }, role = Role.RadioButton, modifier = Modifier.weight(1f)) {
                                Text(stringResource(layout.label), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            item(contentType = "theme") {
                Column {
                    WidgetSectionTitle(R.string.set_theme)
                    Column(Modifier.padding(horizontal = ScreenPadding).selectableGroup()) {
                        WidgetTheme.entries.forEach { theme ->
                            ChoiceRow(stringResource(theme.label), stringResource(theme.detail), look.theme == theme) { setLook { it.copy(theme = theme) } }
                        }
                    }
                }
            }
            item(contentType = "transparency") {
                CompositionLocalProvider(LocalFoundSetting provides lit) {
                    Column(Modifier.padding(horizontal = ScreenPadding).foundMark(SettingItem.WIDGET_TRANSPARENCY)) {
                        val shown = sliding?.roundToInt() ?: look.transparency
                        val title = stringResource(R.string.widget_transparency)
                        val value = stringResource(R.string.widget_percent, shown)
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, top = 18.dp)) {
                            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            Text(value, style = MaterialTheme.typography.titleMedium)
                        }
                        Slider(
                            value = shown.toFloat(),
                            onValueChange = { sliding = it },
                            onValueChangeFinished = {
                                sliding?.let { moved -> setLook { it.copy(transparency = moved.roundToInt().coerceIn(0, 100)) } }
                                sliding = null
                            },
                            valueRange = 0f..100f,
                            steps = TRANSPARENCY_STEPS,
                            colors = sliderColors(),
                            modifier = Modifier.semantics {
                                contentDescription = title
                                stateDescription = value
                            },
                        )
                        Text(
                            stringResource(R.string.widget_transparency_detail),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
            }
            item(contentType = "cover") {
                CompositionLocalProvider(LocalFoundSetting provides lit) {
                    GroupedRows(Modifier.padding(top = 18.dp)) {
                        SwitchRow(SettingItem.WIDGET_COVER, stringResource(R.string.widget_cover_detail), look.cover, first = true) { on -> setLook { it.copy(cover = on) } }
                    }
                }
            }
            item(contentType = "buttons") {
                Column {
                    WidgetSectionTitle(R.string.widget_buttons)
                    Text(
                        stringResource(R.string.widget_buttons_detail),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = ScreenPadding + 4.dp, end = ScreenPadding, bottom = 12.dp),
                    )
                    GroupedRows {
                        WidgetControl.entries.filter { it.optional }.forEachIndexed { index, control ->
                            val on = control in look.controls
                            val seconds = if (control == WidgetControl.REWIND) settings.playback.skipBackSeconds else settings.playback.skipForwardSeconds
                            val aside = when {
                                !on -> null
                                control in advanced && control in large -> R.string.widget_aside_both
                                control in advanced -> R.string.widget_aside_advanced
                                control in large -> R.string.widget_aside_large
                                else -> null
                            }
                            GroupedRow(
                                control.icon(settings),
                                stringResource(control.label, seconds),
                                tile = MaterialTheme.colorScheme.surfaceContainerHighest,
                                onTile = MaterialTheme.colorScheme.onSurfaceVariant,
                                first = index == 0,
                                modifier = Modifier.toggleable(on, role = Role.Switch) { switched -> setLook { it.copy(controls = if (switched) it.controls + control else it.controls - control) } },
                                supporting = {
                                    Text(
                                        stringResource(aside ?: control.detail),
                                        color = if (aside != null) LocalBrandColors.current.highlight else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                trailing = { LyrifySwitch(on) },
                            )
                        }
                    }
                }
            }
            item(contentType = "skips") {
                GroupedRows(Modifier.padding(top = 18.dp)) {
                    // The player's own setting: the widget's jumps and the number in their icons follow it.
                    ValueRow(SettingItem.SKIPS, stringResource(R.string.set_skips_value, settings.playback.skipBackSeconds, settings.playback.skipForwardSeconds), first = true) {
                        onOpen(Page.Settings(SettingsSection.PLAYBACK))
                    }
                }
            }
            item(contentType = "note") {
                Column(Modifier.padding(horizontal = ScreenPadding), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(
                        stringResource(R.string.widget_tap_note),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, top = 18.dp),
                    )
                    LyrifyButton(stringResource(R.string.widget_reset), { setLook { WidgetSettings() } }, Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY)
                }
            }
        }
    }
}

/**
 * The widget at [layout]'s size in [look], drawn by Glance as the home screen draws it (its RemoteViews put in this
 * screen), on a soft panel, scaled down to fit a [screen] that is narrow (its width in dp). Only a picture: its buttons and rows do nothing here,
 * and TalkBack reads it as one.
 */
@Composable
private fun WidgetPreview(layout: GlowLayout, look: WidgetSettings, screen: Float) {
    val context = LocalContext.current
    val size = DpSize(layout.shapeWidthDp.dp, layout.shapeHeightDp.dp)
    val views by produceState<RemoteViews?>(null, layout, look) {
        value = (if (layout == GlowLayout.SIMPLE) SimpleWidget() else SmallWidget()).composeWidget(context, size = size)
    }
    val room = screen - 2 * ScreenPadding.value - 2 * PREVIEW_PADDING_DP
    val scale = minOf(1f, room / layout.shapeWidthDp)
    val label = stringResource(R.string.widget_preview, stringResource(layout.label))
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(26.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(PREVIEW_PADDING_DP.dp)
            .clearAndSetSemantics { contentDescription = label },
    ) {
        Box(Modifier.size(size * scale), contentAlignment = Alignment.Center) {
            AndroidView(
                factory = { PreviewFrame(it) },
                update = { frame -> frame.show(views) },
                modifier = Modifier.requiredSize(size).graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
            )
        }
    }
}

/** The preview's frame: it shows a widget's RemoteViews, keeps every tap and hides them from TalkBack. */
private class PreviewFrame(context: Context) : FrameLayout(context) {
    init {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun show(views: RemoteViews?) {
        removeAllViews()
        views ?: return
        try {
            addView(views.apply(context, this))
        } catch (e: RuntimeException) {
            // A RemoteViews this phone cannot draw in an app (a list on Android 11): the panel stays empty.
            Log.w(LOG_TAG, "widget preview: not drawn (${e.javaClass.simpleName})")
        }
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = true
}

/** A part's title, as Settings' sections have theirs. */
@Composable
private fun WidgetSectionTitle(@StringRes title: Int) {
    SectionTitle(stringResource(title), Modifier.padding(start = ScreenPadding + 4.dp, end = ScreenPadding, top = 18.dp, bottom = 8.dp))
}

/** The home screen's margins either side of a widget four cells wide, in dp (the mockup's 390 dp phone: 366 dp). */
private const val HOME_MARGINS_DP: Float = 24f

/** The room around the preview inside its panel. */
private const val PREVIEW_PADDING_DP: Float = 12f

/** Transparency moves in steps of 5%. */
private const val TRANSPARENCY_STEPS: Int = 19

/** Settings > Display's line for the widget: its theme, and how see-through it is when it is. */
@Composable
internal fun widgetValue(look: WidgetSettings): String =
    if (look.transparency == 0) stringResource(look.theme.label) else stringResource(R.string.set_widget_value, stringResource(look.theme.label), look.transparency)

@get:StringRes
private val GlowLayout.label: Int
    get() = when (this) {
        GlowLayout.SIMPLE -> R.string.widget_size_simple
        GlowLayout.ADVANCED -> R.string.widget_size_advanced
        GlowLayout.LARGE -> R.string.widget_size_large
    }

@get:StringRes
private val WidgetTheme.label: Int
    get() = when (this) {
        WidgetTheme.LIGHT -> R.string.widget_theme_light
        WidgetTheme.DARK -> R.string.widget_theme_dark
        WidgetTheme.SYSTEM -> R.string.widget_theme_system
        WidgetTheme.ART -> R.string.widget_theme_art
    }

@get:StringRes
private val WidgetTheme.detail: Int
    get() = when (this) {
        WidgetTheme.LIGHT -> R.string.widget_theme_light_detail
        WidgetTheme.DARK -> R.string.widget_theme_dark_detail
        WidgetTheme.SYSTEM -> R.string.widget_theme_system_detail
        WidgetTheme.ART -> R.string.widget_theme_art_detail
    }

/** An optional button's name; the jumps' with their seconds ("Rewind 30 s"). */
@get:StringRes
private val WidgetControl.label: Int
    get() = when (this) {
        WidgetControl.LOVE -> R.string.widget_button_love
        WidgetControl.QUEUE -> R.string.widget_button_queue
        WidgetControl.ADD -> R.string.widget_add
        WidgetControl.SHUFFLE -> R.string.lib_shuffle
        WidgetControl.REPEAT -> R.string.widget_button_repeat
        WidgetControl.REWIND -> R.string.widget_button_rewind
        WidgetControl.FORWARD -> R.string.widget_button_forward
        WidgetControl.PREVIOUS, WidgetControl.PLAY, WidgetControl.NEXT -> error("$this always shows")
    }

@get:StringRes
private val WidgetControl.detail: Int
    get() = when (this) {
        WidgetControl.LOVE -> R.string.widget_button_love_detail
        WidgetControl.QUEUE -> R.string.widget_button_queue_detail
        WidgetControl.ADD -> R.string.widget_button_add_detail
        WidgetControl.SHUFFLE -> R.string.widget_button_shuffle_detail
        WidgetControl.REPEAT -> R.string.widget_button_repeat_detail
        WidgetControl.REWIND -> R.string.widget_button_rewind_detail
        WidgetControl.FORWARD -> R.string.widget_button_forward_detail
        WidgetControl.PREVIOUS, WidgetControl.PLAY, WidgetControl.NEXT -> error("$this always shows")
    }

/** An optional button's icon, as the widget draws it: the jumps with the player's seconds in them ([seekIcon]). */
@DrawableRes
private fun WidgetControl.icon(settings: Settings): Int = when (this) {
    WidgetControl.LOVE -> R.drawable.ic_favorite
    WidgetControl.QUEUE -> R.drawable.ic_queues
    WidgetControl.ADD -> R.drawable.ic_playlist_add
    WidgetControl.SHUFFLE -> R.drawable.ic_shuffle
    WidgetControl.REPEAT -> R.drawable.ic_repeat
    WidgetControl.REWIND -> seekIcon(back = true, settings.playback.skipBackSeconds)
    WidgetControl.FORWARD -> seekIcon(back = false, settings.playback.skipForwardSeconds)
    WidgetControl.PREVIOUS, WidgetControl.PLAY, WidgetControl.NEXT -> error("$this always shows")
}
