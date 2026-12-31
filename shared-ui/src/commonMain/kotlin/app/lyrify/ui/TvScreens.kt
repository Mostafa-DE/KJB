@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.lyrify.cast.TvLeft
import app.lyrify.cast.TvState
import app.lyrify.cast.TvStuck
import app.lyrify.cast.TvTrouble
import app.lyrify.huddle.CampPhase
import app.lyrify.player.PlayerUi
import app.lyrify.settings.LibrarySettings
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.cast_cant_play
import app.lyrify.sharedui.cast_cant_reach
import app.lyrify.sharedui.cast_connecting
import app.lyrify.sharedui.cast_controls
import app.lyrify.sharedui.cast_left_camp
import app.lyrify.sharedui.cast_left_lost
import app.lyrify.sharedui.cast_left_taken
import app.lyrify.sharedui.cast_lost
import app.lyrify.sharedui.cast_no_answer
import app.lyrify.sharedui.cast_no_file
import app.lyrify.sharedui.cast_no_home_network
import app.lyrify.sharedui.cast_not_connected
import app.lyrify.sharedui.cast_not_in_camp
import app.lyrify.sharedui.cast_not_started
import app.lyrify.sharedui.cast_off
import app.lyrify.sharedui.cast_on
import app.lyrify.sharedui.cast_phone_only
import app.lyrify.sharedui.cast_pick
import app.lyrify.sharedui.cast_stuck
import app.lyrify.sharedui.cast_stuck_phone_only
import app.lyrify.sharedui.cast_the_tv
import app.lyrify.sharedui.player_next
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

// Playing on a TV (UiGraph.tv): the sign in the top bars, the player's top line, and what KJB says when a song or the
// connection fails. A phone that plays on no TV draws none of it.

/** Where the music sounds; null on a phone that plays on no TV. */
@Composable
@HiddenFromObjC
fun rememberTvState(): TvState? {
    val tv by LocalUiGraph.current.tv.collectAsStateWithLifecycle()
    return tv?.state?.collectAsStateWithLifecycle()?.value
}

/** On a TV, a broken connection to it too: what only the phone's own player does is off ([tvOff]). */
@HiddenFromObjC
fun TvState?.onTv(): Boolean = this != null && !onPhone

/** The line of a control that is off while on the TV; null while it works. */
@Composable
@HiddenFromObjC
fun tvOff(): String? = if (rememberTvState().onTv()) stringResource(Res.string.cast_off) else null

/**
 * "On Living Room" with the TV's name apart, in place of where the queue is from ([PlayerTopBar]), or that the song doesn't
 * play there; null on the phone.
 */
@Composable
internal fun tvLine(tv: TvState?): Pair<String, String>? {
    val (words, name) = when (tv) {
        is TvState.Connecting -> Res.string.cast_connecting to tv.name
        is TvState.On -> when (tv.stuck?.why) {
            null -> Res.string.cast_on
            TvTrouble.PHONE_ONLY -> Res.string.cast_stuck_phone_only
            else -> Res.string.cast_stuck
        } to tv.name
        is TvState.Lost -> Res.string.cast_lost to tv.name
        is TvState.Phone, null -> return null
    }
    val shown = name ?: stringResource(Res.string.cast_the_tv)
    return stringResource(words, shown) to shown
}

/**
 * The sign for a TV at the end of every top bar, wherever a TV can be picked: a tap opens the phone's own list of them, or on
 * a TV the way back ([UiGraph.pickTv]). In a Camp, stepped out of it too, it is dimmed and says why.
 */
@Composable
internal fun TvSign() {
    val tv = rememberTvState() ?: return
    if (tv is TvState.Phone && !tv.near) return
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    val graph = LocalUiGraph.current
    val inCamp = inCamp()
    ChromeIconButton(
        stringResource(if (inCamp) Res.string.cast_not_in_camp else if (tv.onTv()) Res.string.cast_controls else Res.string.cast_pick),
        onClick = {
            if (inCamp) {
                scope.launch { toasts.show(Toast(getString(Res.string.cast_not_in_camp), glyph(Glyph.TV))) }
            } else {
                graph.pickTv { scope.launch { toasts.show(Toast(getString(Res.string.cast_not_started), glyph(Glyph.TV), Tone.ERROR)) } }
            }
        },
    ) { graph.TvIcon(tv, if (inCamp) LocalContentColor.current.copy(alpha = DISABLED_ALPHA) else LocalContentColor.current) }
}

/** This phone is in a Camp, playing with it or not. */
@Composable
private fun inCamp(): Boolean = LocalUiGraph.current.features.camp && rememberCampView().phase in setOf(CampPhase.JOINING, CampPhase.LISTENING, CampPhase.STEPPED_OUT, CampPhase.HOSTING)

/**
 * What KJB says once a song doesn't play on the TV, with Next, and once the music is the phone's again unasked: shown while
 * the app is in view, else as it is opened again.
 */
@Composable
internal fun TvToasts(names: LibrarySettings) {
    val graph = LocalUiGraph.current
    val tv = graph.tv.collectAsStateWithLifecycle().value ?: return
    val toasts = LocalToasts.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val shownNames by rememberUpdatedState(names)
    // Said already, though the activity was made again since.
    var told by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(tv, toasts, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            tv.state.map { state -> (state as? TvState.On)?.stuck ?: (state as? TvState.Phone)?.left }.distinctUntilChanged().collectLatest { what ->
                if (what?.toString().orEmpty() == told) return@collectLatest
                val next = when (what) {
                    is TvStuck -> {
                        val ui = graph.player.ui.filterNotNull().first()
                        // None after it, as after an audiobook: there only the phone plays it.
                        val action = if (upNext(ui.queue, ui.repeat) != null) getString(Res.string.player_next) else null
                        toasts.show(Toast(getString(what.why.words, stuckTitle(what, ui, shownNames)), glyph(Glyph.TV), Tone.ERROR, action, holds = true))
                    }
                    is TvLeft -> toasts.show(Toast(getString(what.words), glyph(Glyph.TV), holds = true))
                    else -> false
                }
                told = what?.toString().orEmpty()
                if (next) graph.player.next()
            }
        }
    }
}

/** The name of the song that is [stuck]: the one playing, or where the player is on another by now, of its queue. */
private fun stuckTitle(stuck: TvStuck, ui: PlayerUi, names: LibrarySettings): String {
    val item = ui.queue.items.firstOrNull { it.uid == stuck.uid } ?: ui.item
    return playingTitle(item, ui.takeIf { it.item.uid == item.uid }, ui.library, names)
}

private val TvTrouble.words: StringResource
    get() = when (this) {
        TvTrouble.CANT_PLAY -> Res.string.cast_cant_play
        TvTrouble.CANT_REACH -> Res.string.cast_cant_reach
        TvTrouble.NO_ANSWER -> Res.string.cast_no_answer
        TvTrouble.NO_FILE -> Res.string.cast_no_file
        TvTrouble.PHONE_ONLY -> Res.string.cast_phone_only
    }

private val TvLeft.words: StringResource
    get() = when (this) {
        TvLeft.NOT_CONNECTED -> Res.string.cast_not_connected
        TvLeft.LOST -> Res.string.cast_left_lost
        TvLeft.TAKEN -> Res.string.cast_left_taken
        TvLeft.NO_HOME_NETWORK -> Res.string.cast_no_home_network
        TvLeft.CAMP -> Res.string.cast_left_camp
    }
