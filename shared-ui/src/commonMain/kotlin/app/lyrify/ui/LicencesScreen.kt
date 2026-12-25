@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.lic_copyright
import app.lyrify.sharedui.lic_sentence
import app.lyrify.sharedui.lic_unreadable
import app.lyrify.sharedui.set_licences
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC
import org.jetbrains.compose.resources.stringResource

// Settings > About > Licences: KJB's own licence, and the Notices row: a NOTICE, which names everything this phone's KJB
// is built with, then the full text of every licence it names. The page lists no third-party rows (user feedback
// 2026-11-11: no "Built with" list). Each phone gives its rows and reads its texts.

/** The folder the full licence texts ship in. */
@HiddenFromObjC
const val LICENCE_DIR: String = "licences"

private const val APACHE: String = "Apache 2.0"
private const val APACHE_TEXT: String = "apache-2.0.txt"
private const val JETBRAINS: String = "JetBrains s.r.o. and contributors"

/**
 * One piece of what ships in the app: its [name] (also its page's key), what of it is in the app ([parts]: Maven groups
 * and artifacts, native libraries, files), its [licence] and copyright holder, and the full texts in [LICENCE_DIR], in
 * the order shown.
 */
@HiddenFromObjC
@Immutable
data class Shipped(val name: String, val parts: String, val licence: String, val copyright: String, val texts: List<String>)

/** KJB itself: the additional permission under GPL section 7 that ends LICENSE, then the GPL. */
@HiddenFromObjC
val KJB_LICENCE: Shipped = Shipped("KJB", "This app", "GPL 3.0", "KJB contributors", listOf("kjb-additional-permission.txt", "gpl-3.0.txt"))

/** Kotlin and its libraries, which both phones' KJB is built with. */
@HiddenFromObjC
val KOTLIN_SHIPPED: List<Shipped> = listOf(
    Shipped("Kotlin", "org.jetbrains.kotlin: kotlin-stdlib 2.4.21", APACHE, JETBRAINS, listOf(APACHE_TEXT)),
    Shipped("kotlinx.coroutines", "org.jetbrains.kotlinx: kotlinx-coroutines 1.11.0", APACHE, JETBRAINS, listOf(APACHE_TEXT)),
    Shipped("kotlinx.serialization", "org.jetbrains.kotlinx: kotlinx-serialization 1.12.0", APACHE, JETBRAINS, listOf(APACHE_TEXT)),
    Shipped("kotlinx-datetime", "org.jetbrains.kotlinx: kotlinx-datetime 0.8.0", APACHE, JETBRAINS, listOf(APACHE_TEXT)),
    Shipped("atomicfu", "org.jetbrains.kotlinx: atomicfu 0.33.0", APACHE, JETBRAINS, listOf(APACHE_TEXT)),
    Shipped(
        "ThreeTen backport",
        "What kotlin.time and kotlinx-datetime are based on",
        "BSD 3-Clause", "Stephen Colebourne and Michael Nascimento Santos", listOf("bsd-3-clause-threetenbp.txt"),
    ),
)

/** The icons, the fonts and the Camp reactions' emoji, which both phones' KJB draws. */
@HiddenFromObjC
val ART_SHIPPED: List<Shipped> = listOf(
    Shipped("Material Symbols", "The app's icons", APACHE, "Google LLC", listOf(APACHE_TEXT)),
    Shipped("Bricolage Grotesque", "The app's title font", "OFL 1.1", "The Bricolage Grotesque Project Authors", listOf("ofl-1.1.txt")),
    Shipped("Roboto Flex", "The app's text font", "OFL 1.1", "The Roboto Flex Project Authors", listOf("ofl-1.1-roboto-flex.txt")),
    Shipped("Noto Animated Emoji", "The Camp reactions' animated emoji, cut to 128 px and 15 frames a second", "CC BY 4.0", "Google LLC", listOf("cc-by-4.0.txt")),
    Shipped("Noto Emoji", "The Camp reactions' pig face, its still 128 px image", APACHE, "Google LLC", listOf(APACHE_TEXT)),
)

/** The Notices row: the app's NOTICE, which names [trademarks] or none, then the full text of every licence of [thirdParty], each once. */
@HiddenFromObjC
fun noticesOf(thirdParty: List<Shipped>, trademarks: Boolean): Shipped = Shipped(
    "Notices",
    "Credits, ${if (trademarks) "" else "trademarks, "}the Apache 2.0 NOTICE files, and the full text of every licence named",
    "Credits and licences",
    "KJB contributors",
    listOf("NOTICE.txt") + thirdParty.flatMap { it.texts }.distinct(),
)

/**
 * [text] as paragraphs for a phone's width: split at blank lines, the hard line breaks within each joined, a byte order
 * mark dropped.
 */
@HiddenFromObjC
fun paragraphs(text: String): List<String> =
    text.removePrefix("\uFEFF").replace("\r\n", "\n").split(BLANK_LINES)
        .map { paragraph -> paragraph.lines().joinToString(" ") { it.trim() }.trim() }
        .filter { it.isNotEmpty() }

private val BLANK_LINES = Regex("""\n[ \t]*\n""")

/** Settings > About > Licences: KJB's licence and the notices ([rows]); each row opens its page. */
@Composable
fun LicencesPage(rows: List<Shipped>) {
    val nav = LocalNavigator.current
    PageFrame(topBar = { under, backdrop -> BackTopBar(stringResource(Res.string.set_licences), under, backdrop) { nav.back() } }) { padding ->
        val reduced = LocalReducedMotion.current
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp)) {
            item(key = "sentence", contentType = "sentence") {
                Text(
                    stringResource(Res.string.lic_sentence),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = rowMotion(reduced).padding(start = ScreenPadding + 4.dp, end = ScreenPadding, top = 4.dp, bottom = 12.dp),
                )
            }
            item(key = "kjb", contentType = "group") {
                GroupedRows(rowMotion(reduced)) { rows.forEachIndexed { at, shipped -> LicenceRow(shipped, first = at == 0) } }
            }
        }
    }
}

@Composable
private fun LicenceRow(shipped: Shipped, first: Boolean = false) {
    val nav = LocalNavigator.current
    GroupedRow(
        glyph(Glyph.DESCRIPTION),
        shipped.name,
        tile = MaterialTheme.colorScheme.surfaceContainerHighest,
        onTile = MaterialTheme.colorScheme.onSurfaceVariant,
        first = first,
        supporting = { Text(shipped.licence, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        onClick = { nav.open(Page.Licence(shipped.name)) },
        trailing = { Icon(painterOf(glyph(Glyph.CHEVRON_RIGHT)), contentDescription = null, modifier = Modifier.size(20.dp)) },
    )
}

/**
 * The page of the row [name]: what of [shipped] is in KJB and who holds it, then its licences' full text as paragraphs
 * ([read]; empty when a text could not be read). Null for a name this version does not list.
 */
@Composable
fun LicencePage(name: String, shipped: Shipped?, read: suspend (Shipped) -> List<String>) {
    val nav = LocalNavigator.current
    // Null while reading.
    val text by produceState<List<String>?>(null, shipped) { value = shipped?.let { read(it) }.orEmpty() }
    PageFrame(topBar = { under, backdrop -> BackTopBar(name, under, backdrop) { nav.back() } }) { padding ->
        val reduced = LocalReducedMotion.current
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = ScreenPadding + 4.dp, end = ScreenPadding, top = padding.calculateTopPadding() + 4.dp, bottom = padding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (shipped != null) {
                item(key = "about", contentType = "about") {
                    Column(rowMotion(reduced), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(shipped.parts, style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(Res.string.lic_copyright, shipped.copyright), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            val paragraphs = text
            if (paragraphs != null && paragraphs.isEmpty()) {
                item(key = "unreadable", contentType = "unreadable") { Text(stringResource(Res.string.lic_unreadable), rowMotion(reduced), style = MaterialTheme.typography.bodyMedium) }
            }
            items(paragraphs.orEmpty(), contentType = { "paragraph" }) { paragraph ->
                Text(paragraph, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
