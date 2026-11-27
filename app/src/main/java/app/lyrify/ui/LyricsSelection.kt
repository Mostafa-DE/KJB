package app.lyrify.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import app.lyrify.data.LedgerEntry
import app.lyrify.player.PlayerUi

/** A synced line held to select its words: its index, where its words show (px from the top) and the finger (px). */
internal data class HeldLine(val line: Int, val top: Int, val finger: Offset?)

@Composable
internal fun SelectableLyrics(
    lines: List<String>,
    style: TextStyle,
    align: TextAlign,
    gap: Dp,
    padding: PaddingValues,
    ui: PlayerUi,
    entry: LedgerEntry?,
    enabled: Boolean = true,
    fade: Boolean = false,
    held: HeldLine? = null,
    onDone: (() -> Unit)? = null,
) = Unit
