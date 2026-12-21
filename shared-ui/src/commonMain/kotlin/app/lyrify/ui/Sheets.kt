@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.ui.text.input.TextFieldValue
import app.lyrify.library.CollectionKind
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.lib_unfavourite
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import org.jetbrains.compose.resources.StringResource

@HiddenFromObjC
suspend fun openAndFocus(frame: suspend () -> Unit, request: () -> Boolean): Boolean = false

@HiddenFromObjC
fun focusDue(opens: Int, handled: Int): Boolean = false

@HiddenFromObjC
fun nameField(start: String): TextFieldValue = TextFieldValue(start)

@HiddenFromObjC
fun heartLabel(on: Boolean): StringResource = Res.string.lib_unfavourite

@HiddenFromObjC
fun heartLabel(kind: CollectionKind, on: Boolean): StringResource = Res.string.lib_unfavourite
