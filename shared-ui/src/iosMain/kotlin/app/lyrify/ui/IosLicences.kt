package app.lyrify.ui

import androidx.compose.runtime.Composable
import app.lyrify.sharedui.Res
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.MissingResourceException
import platform.Foundation.NSLog

// What the iPhone's KJB ships, for Settings > About > Licences ([LicencesPage]): the libraries :shared-ui is linked with
// (`:shared-ui:iosLibraries`), the static libraries inside them (their klibs' included/ folders), the code in Kotlin's own
// library and runtime (its licenses/README.md, which leaves out utfcpp and Unicode's data, and its sources), and
// iosApp/project.yml's package. LicencesTest (:app) checks it against the linked libraries, the static libraries' names,
// the packages, the texts and NOTICE.txt; what is inside Kotlin's runtime, a static library (libskia.a: Wuffs, Chromium's
// zlib) or Firebase's package no test sees.

private const val APACHE: String = "Apache 2.0"
private const val APACHE_TEXT: String = "apache-2.0.txt"
private const val JETBRAINS: String = "JetBrains s.r.o. and contributors"

/** Third-party software in the iPhone app. */
internal val IOS_THIRD_PARTY: List<Shipped> = listOf(
    Shipped(
        "Compose Multiplatform",
        "org.jetbrains.compose 1.13.0: foundation, material3, ui, components-resources; org.jetbrains.androidx: lifecycle 2.11.0, navigationevent 1.1.0, savedstate 1.3.6",
        APACHE, JETBRAINS, listOf(APACHE_TEXT),
    ),
    Shipped(
        "AndroidX",
        "androidx.datastore 1.3.0, androidx.sqlite 2.5.0 with SQLite (in the public domain), and what they and Compose Multiplatform bring, androidx.savedstate 1.5.0 among it",
        APACHE, "The Android Open Source Project", listOf(APACHE_TEXT),
    ),
) + KOTLIN_SHIPPED + listOf(
    Shipped(
        "Kotlin/Native",
        "Kotlin 2.4.21's native library and runtime, with parts of Apache Harmony and Unicode's data in them, GWT, Guava, Boost's hash, utfcpp and Dmitry Vyukov's bounded queue",
        "Apache 2.0, BSD 2-Clause, BSL 1.0 and Unicode's Terms of Use",
        "JetBrains s.r.o., The Apache Software Foundation, Unicode, Inc., Google Inc., The Guava Authors, Daniel James, Nemanja Trifunovic and Dmitry Vyukov",
        listOf(APACHE_TEXT, "bsd-2-clause-mpmc-queue.txt", "bsl-1.0.txt", "old-unicode-kotlin.txt"),
    ),
    Shipped("Okio", "com.squareup.okio: okio 3.18.2", APACHE, "Square, Inc.", listOf(APACHE_TEXT)),
    Shipped("Ktor", "io.ktor 3.6.2: ktor-client-darwin and what it brings, Huddle's requests and its live link", APACHE, JETBRAINS, listOf(APACHE_TEXT)),
    Shipped("kotlinx-io", "org.jetbrains.kotlinx: kotlinx-io-core 0.9.3 and kotlinx-io-bytestring 0.9.3, brought in by Ktor and cryptography-kotlin", APACHE, JETBRAINS, listOf(APACHE_TEXT)),
    Shipped("cryptography-kotlin", "dev.whyoleg.cryptography 0.6.0, Huddle's keys", APACHE, "Oleg Yukhnevich and contributors", listOf(APACHE_TEXT)),
    Shipped(
        "Firebase",
        "firebase-ios-sdk 13.2.0: FirebaseMessaging, FirebaseInstallations, FirebaseCore; GoogleDataTransport 10.1.1, GoogleUtilities 8.1.6 and Promises 2.4.1. Huddle's wake-ups",
        "Apache 2.0 and MIT", "Google LLC and Landon J. Fuller", listOf(APACHE_TEXT, "mit-googleutilities.txt"),
    ),
    Shipped("nanopb", "nanopb 2.30910.1, brought in by Firebase", "zlib", "Petteri Aimonen", listOf("zlib-nanopb.txt")),
    Shipped("Skiko", "org.jetbrains.skiko: skiko 0.156.1, brought in by Compose Multiplatform", APACHE, JETBRAINS, listOf(APACHE_TEXT)),
    Shipped("Skia", "Skia m156 with its Spider Symbol font, in Skiko", "BSD 3-Clause and OFL 1.1", "Google Inc.", listOf("bsd-3-clause-skia.txt", "ofl-1.1.txt")),
    Shipped("HarfBuzz", "HarfBuzz, in Skiko, its tables made from Unicode's and Microsoft's data", "Old MIT, MIT and Unicode License V3", "The HarfBuzz authors, Microsoft Corporation and Unicode, Inc.", listOf("old-mit-harfbuzz.txt", "mit-harfbuzz-use.txt", "unicode-icu.txt")),
    Shipped("ICU", "International Components for Unicode, in Skiko", "Unicode License V3", "Unicode, Inc. and others", listOf("unicode-icu.txt")),
    Shipped("libjpeg-turbo", "libjpeg-turbo, in Skiko", "IJG and BSD 3-Clause", "D. R. Commander, the Independent JPEG Group and others", listOf("libjpeg-turbo.txt", "ijg-libjpeg.txt")),
    Shipped("libpng", "libpng, in Skiko", "PNG Reference Library License 2", "The PNG Reference Library Authors", listOf("libpng.txt")),
    Shipped("libwebp", "libwebp, in Skiko", "BSD 3-Clause", "Google Inc.", listOf("bsd-3-clause-libwebp.txt")),
    Shipped("zlib", "zlib, in Skiko", "zlib", "Jean-loup Gailly and Mark Adler", listOf("zlib.txt")),
    Shipped("Chromium's zlib", "Chromium's additions to zlib, in Skiko", "BSD 3-Clause", "The Chromium Authors", listOf("bsd-3-clause-chromium.txt")),
    Shipped("Wuffs", "Wuffs 0.3, Skia's GIF decoder, in Skiko", APACHE, "The Wuffs Authors", listOf(APACHE_TEXT)),
    Shipped("Expat", "Expat, in Skiko", "MIT", "Thai Open Source Software Center Ltd, Clark Cooper and the Expat maintainers", listOf("mit-expat.txt")),
    Shipped("piex", "Google's preview image extractor, in Skiko", APACHE, "Google Inc.", listOf(APACHE_TEXT)),
    Shipped("DNG SDK", "Adobe's DNG SDK, in Skiko", "DNG SDK License Agreement", "Adobe Systems Incorporated", listOf("dng-sdk.txt")),
) + ART_SHIPPED

/** The rows of the iPhone's Licences page. */
internal val IOS_LICENCE_ROWS: List<Shipped> = listOf(KJB_LICENCE, noticesOf(IOS_THIRD_PARTY, trademarks = false))

/** One row's page, its texts read from the app's bundle (iosFont/files). */
@Composable
internal fun IosLicencePage(page: Page.Licence) = LicencePage(page.name, IOS_LICENCE_ROWS.firstOrNull { it.name == page.name }) { shipped ->
    withContext(Dispatchers.Default) {
        try {
            shipped.texts.flatMap { file -> paragraphs(Res.readBytes("files/$LICENCE_DIR/$file").decodeToString()) }
        } catch (e: MissingResourceException) {
            NSLog("KJB: licences: a text not read")
            emptyList()
        }
    }
}
