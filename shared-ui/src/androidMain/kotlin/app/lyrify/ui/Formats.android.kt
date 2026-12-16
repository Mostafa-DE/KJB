package app.lyrify.ui

import java.util.Locale

actual fun plainNumber(number: Long): String = String.format(Locale.getDefault(), "%d", number)
