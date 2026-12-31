package app.lyrify.ui

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import app.lyrify.LOG_TAG
import app.lyrify.addon.AndroidAddon
import app.lyrify.addon.KjbAddon
import app.lyrify.addon.KjbAddons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

// What Android's KJB ships, for Settings > About > Licences ([LicencesPage]). [THIRD_PARTY] is the record: it comes from
// the release runtime classpath (`./gradlew :app:dependencies --configuration releaseRuntimeClasspath`) and the release
// APK's lib/ and assets/ folders; LicencesTest checks it against the texts and the app's direct dependencies.

private const val APACHE: String = "Apache 2.0"
private const val APACHE_TEXT: String = "apache-2.0.txt"
private const val AOSP: String = "The Android Open Source Project"
private const val JETBRAINS: String = "JetBrains s.r.o. and contributors"
private const val GPL_3: String = "gpl-3.0.txt"
private const val NOTICES_TEXT: String = "third-party-notices.txt"

/** Third-party software in the APK, and the models KJB downloads for the sound analysis (not in the APK, CC BY-NC-SA). */
val THIRD_PARTY: List<Shipped> = listOf(
    Shipped(
        "AndroidX",
        "androidx.activity, androidx.annotation, androidx.appcompat, androidx.arch.core, androidx.autofill, androidx.collection, " +
            "androidx.concurrent, androidx.core, androidx.cursoradapter, androidx.customview, androidx.datastore, " +
            "androidx.documentfile, androidx.drawerlayout, androidx.emoji2, androidx.exifinterface, androidx.fragment, " +
            "androidx.graphics, androidx.interpolator, androidx.legacy, androidx.lifecycle, androidx.loader, " +
            "androidx.localbroadcastmanager, androidx.media, androidx.mediarouter, androidx.navigationevent, androidx.palette, " +
            "androidx.print, androidx.profileinstaller, androidx.recyclerview, androidx.resourceinspection, androidx.room, androidx.savedstate, " +
            "androidx.sqlite, androidx.startup, androidx.tracing, androidx.vectordrawable, androidx.versionedparcelable, " +
            "androidx.viewpager, androidx.window, androidx.work",
        APACHE, AOSP, listOf(APACHE_TEXT),
    ),
    Shipped(
        "Jetpack Compose",
        "androidx.compose.animation, androidx.compose.foundation, androidx.compose.material3, androidx.compose.material " +
            "(ripple), androidx.compose.runtime and androidx.compose.ui, from the Compose BOM 2026.11.01",
        APACHE, AOSP, listOf(APACHE_TEXT),
    ),
    Shipped(
        "Media3",
        "androidx.media3 1.11.1: common, container, database, datasource, decoder, exoplayer, extractor, session",
        APACHE, AOSP, listOf(APACHE_TEXT),
    ),
    Shipped("Glance", "androidx.glance 1.2.0: glance, glance-appwidget", APACHE, AOSP, listOf(APACHE_TEXT)),
    Shipped(
        "Compose Multiplatform",
        "org.jetbrains.compose 1.13.0 and org.jetbrains.androidx (lifecycle, savedstate), brought in by :shared-ui and Coil",
        APACHE, JETBRAINS, listOf(APACHE_TEXT),
    ),
) + KOTLIN_SHIPPED + listOf(
    Shipped("JetBrains annotations", "org.jetbrains: annotations 23.0.0", APACHE, "JetBrains s.r.o.", listOf(APACHE_TEXT)),
    Shipped("JSpecify", "org.jspecify: jspecify 1.0.0", APACHE, "The JSpecify Authors", listOf(APACHE_TEXT)),
    Shipped("Coil", "io.coil-kt.coil3 3.6.3: coil, coil-compose, coil-core, coil-gif", APACHE, "Coil Contributors", listOf(APACHE_TEXT)),
    Shipped("Okio", "com.squareup.okio: okio 3.18.2, the Huddle backup's gzip", APACHE, "Square, Inc.", listOf(APACHE_TEXT)),
    Shipped("OkHttp", "com.squareup.okhttp3: okhttp 5.5.1 (okhttp-android), Huddle's live link to its server", APACHE, "Square, Inc.", listOf(APACHE_TEXT)),
    Shipped(
        "Public Suffix List",
        "Mozilla's list of domain suffixes, compiled by OkHttp into its assets/PublicSuffixDatabase.list",
        "MPL 2.0", "The Public Suffix List contributors", listOf("mpl-2.0.txt"),
    ),
    Shipped(
        "Firebase",
        "com.google.firebase 35.2.0 (BoM): firebase-messaging 26.0.2, firebase-common, firebase-components, " +
            "firebase-installations, firebase-datatransport, firebase-encoders, firebase-annotations; " +
            "com.google.android.datatransport 5.0.0: transport-api, transport-backend-cct, transport-runtime. Huddle's wake-ups; Google Cast uses datatransport too",
        APACHE, "Google LLC", listOf(APACHE_TEXT),
    ),
    Shipped(
        "Google Play services",
        "com.google.android.gms: play-services-base 18.11.0, play-services-basement, play-services-cloud-messaging 17.4.0, " +
            "play-services-stats, play-services-tasks; com.google.firebase: firebase-iid-interop, " +
            "firebase-measurement-connector. Brought in by Firebase and Google Cast",
        "Android SDK License", "Google LLC", listOf("android-sdk-license.txt"),
    ),
    Shipped(
        "Google Cast",
        "com.google.android.gms: play-services-cast-framework 23.0.0, play-services-cast 23.0.0, play-services-flags 18.1.0. Playing on a TV",
        "Android SDK License", "Google LLC", listOf("android-sdk-license.txt"),
    ),
    Shipped("javax.inject", "javax.inject: javax.inject 1, brought in by Firebase", APACHE, "The JSR-330 Expert Group", listOf(APACHE_TEXT)),
    Shipped("Guava", "com.google.guava: guava 33.3.1-android, failureaccess 1.0.2, brought in by Media3", APACHE, "The Guava Authors", listOf(APACHE_TEXT)),
    Shipped("Accompanist", "com.google.accompanist: accompanist-drawablepainter 0.37.3, brought in by Coil", APACHE, AOSP, listOf(APACHE_TEXT)),
    Shipped(
        "Protocol Buffers",
        "Google's protobuf runtime, inside androidx.datastore, androidx.glance and Google Cast",
        "BSD 3-Clause", "Google Inc.", listOf("bsd-3-clause-protobuf.txt"),
    ),
    Shipped(
        "TagLib",
        "TagLib 2.3.2, unchanged, in libtaglib.so; offered under LGPL 2.1 or MPL 1.1, and KJB takes LGPL 2.1",
        "LGPL 2.1", "Scott Wheeler and the TagLib authors", listOf("lgpl-2.1.txt", "mpl-1.1.txt"),
    ),
    Shipped("Kyant0/taglib", "The JNI wrapper around TagLib, 1.0.6 with KJB's changes, in libtaglib.so", APACHE, "Kyant", listOf(APACHE_TEXT)),
    Shipped("utfcpp", "utfcpp 4.2.0, used by TagLib, in libtaglib.so", "BSL 1.0", "Nemanja Trifunovic", listOf("bsl-1.0.txt")),
    Shipped(
        "LLVM libc++",
        "The Android NDK's C++ library, in libtaglib.so",
        "Apache 2.0 with LLVM Exceptions", "The LLVM Project", listOf(APACHE_TEXT, "llvm-exception.txt"),
    ),
) + ART_SHIPPED + listOf(
    Shipped(
        "ONNX Runtime for sound analysis",
        "com.microsoft.onnxruntime: onnxruntime-android 1.30.0 (libonnxruntime.so, libonnxruntime4j_jni.so), with its third-party notices",
        "MIT", "Microsoft Corporation", listOf("mit-onnxruntime.txt", "onnxruntime-notices.txt"),
    ),
    Shipped("Microsoft 1DS SDK for sound analysis", "Inside ONNX Runtime's Java library (META-INF/LICENSE-1DS)", APACHE, "Microsoft Corporation", listOf(APACHE_TEXT)),
    Shipped(
        "Essentia sound models",
        "Discogs-EffNet, MSD-MusiCNN and the DEAM and emoMusic heads, downloaded once for the sound analysis, not in the APK",
        "CC BY-NC-SA 4.0", "Music Technology Group, Universitat Pompeu Fabra", listOf("cc-by-nc-sa-4.0.txt"),
    ),
)

/**
 * Third-party software in the AI add-on, KJB AI, which KJB downloads on supported phones: the AI's runtime and the
 * Whisper tokenizer. Their texts ship in the add-on's APK (ai-addon/src/main/assets/licences), and KJB shows them, read
 * from there, once the add-on is installed.
 */
val AI_THIRD_PARTY: List<Shipped> = listOf(
    Shipped(
        "ONNX Runtime",
        "com.microsoft.onnxruntime: onnxruntime-android 1.30.0 (libonnxruntime.so, libonnxruntime4j_jni.so), with its third-party notices",
        "MIT", "Microsoft Corporation", listOf("mit-onnxruntime.txt", "onnxruntime-notices.txt"),
    ),
    Shipped("Microsoft 1DS SDK", "Inside ONNX Runtime's Java library (META-INF/LICENSE-1DS)", APACHE, "Microsoft Corporation", listOf(APACHE_TEXT)),
    Shipped(
        "ONNX Runtime QNN",
        "com.qualcomm.qti: onnxruntime-android-qnn 2.6.0 (libonnxruntime_providers_qnn.so), with its third-party notices",
        "MIT", "Qualcomm Technologies, Inc. and Microsoft Corporation", listOf("mit-onnxruntime-qnn.txt", "onnxruntime-qnn-notices.txt"),
    ),
    Shipped(
        "Qualcomm AI Engine Direct",
        "com.qualcomm.qti: qnn-runtime 2.50.0 (libQnnHtp.so, libQnnHtpPrepare.so, libQnnSystem.so and the Hexagon v69, v75, " +
            "v79 and v81 libraries), with its NOTICE",
        "Qualcomm AI Stack License", "Qualcomm Technologies, Inc.", listOf("qnn-runtime-license.txt", "qnn-runtime-notices.txt"),
    ),
    Shipped(
        "Whisper tokenizer",
        "openai/whisper-large-v3-turbo's vocab.json, added_tokens.json and generation_config.json",
        "MIT", "OpenAI", listOf("mit-whisper.txt"),
    ),
)

/** The AI add-on's row: what it ships, then the full text of each of its licences, each once, from its own APK. */
val AI_NOTICES: Shipped = Shipped(
    "KJB AI",
    "The AI add-on: ONNX Runtime with its QNN execution provider, Qualcomm AI Engine Direct and the Whisper tokenizer",
    "Its licences",
    "KJB contributors",
    AI_THIRD_PARTY.flatMap { it.texts }.distinct(),
)

/**
 * Third-party software in the Downloads add-on, KJB Downloads: youtubedl-android and what it carries (yt-dlp on Python,
 * FFmpeg, QuickJS and the libraries Termux builds them with), and the Java libraries it brings. Read from
 * youtubedl-android 0.18.1's AARs and POMs, the add-on's `releaseRuntimeClasspath` and each project's own licence file
 * (lyrify-bench handoff/fu6-report.md). Their texts ship in the add-on's APK (dl-addon/src/main/assets/licences), with
 * its NOTICE, which lists every library; KJB shows them, read from there, once the add-on is installed.
 */
val DL_THIRD_PARTY: List<Shipped> = listOf(
    Shipped(
        "youtubedl-android",
        "io.github.junkfood02.youtubedl-android 0.18.1: library, ffmpeg, common (its Java code, and the programs and archives below)",
        "GPL 3.0", "yausername, JunkFood02 and contributors", listOf(GPL_3),
    ),
    Shipped(
        "yt-dlp",
        "yt-dlp 2025.11.12 (later its own updates) with yt-dlp-ejs 0.3.1, which bundles meriyah and astring",
        "Unlicense", "The yt-dlp contributors", listOf("unlicense-yt-dlp.txt"),
    ),
    Shipped(
        "Python",
        "Python 3.12.11 as Termux builds it (libpython.so, and libpython.zip.so with its standard library)",
        "PSF License 2.0", "Python Software Foundation", listOf("python-license.txt", "python-incorporated.txt"),
    ),
    Shipped(
        "FFmpeg",
        "FFmpeg 7.1.1 as Termux builds it, with --enable-gpl --enable-version3 (libffmpeg.so, libffprobe.so and its libraries in libffmpeg.zip.so)",
        "GPL 3.0 or later", "The FFmpeg developers", listOf(GPL_3),
    ),
    Shipped(
        "QuickJS",
        "QuickJS 2025-04-26 (libqjs.so), which yt-dlp runs JavaScript with",
        "MIT", "Fabrice Bellard and Charlie Gordon", listOf("mit-quickjs.txt"),
    ),
    Shipped(
        "Mutagen",
        "Mutagen 1.47.0, in Python's site-packages: yt-dlp writes tags and covers with it",
        "GPL 2.0 or later", "Joe Wreschnig, Michael Urman and contributors", listOf("gpl-2.0.txt"),
    ),
    Shipped(
        "PyCryptodome",
        "pycryptodomex 3.23.0, in Python's site-packages",
        "BSD 2-Clause and public domain", "Its authors", listOf("pycryptodome.txt"),
    ),
    Shipped(
        "Libraries Python is built with",
        "OpenSSL, SQLite, libffi, zlib, bzip2, XZ Utils, Expat, ncurses, GNU Readline, GNU dbm, LLVM libc++, Termux's " +
            "libcrypt, libandroid-support and libandroid-posix-semaphore, and the CA certificates",
        "Apache 2.0, MIT, BSD, GPL 3.0 and others", "Their authors",
        listOf(NOTICES_TEXT, APACHE_TEXT, "llvm-exception.txt", GPL_3, "mpl-2.0.txt"),
    ),
    Shipped(
        "Libraries FFmpeg is built with",
        "x264, x265, Xvid, vid.stab, Rubber Band and FFTW (GPL); GnuTLS, Nettle, GMP, libidn2, libunistring, libiconv, GLib, " +
            "FriBidi, libbluray, libudfread, Game Music Emu, LAME, mpg123, SoX Resampler, libv4l, libssh and Graphite2 (LGPL); " +
            "SRT and ZeroMQ (MPL); and the AV1, VP8, VP9, WebP, Xiph, font, image, audio and Termux libraries that NOTICE.txt names",
        "GPL 2.0 or later, LGPL, MPL 2.0, BSD, MIT and others", "Their authors",
        listOf(
            NOTICES_TEXT, "gpl-2.0.txt", "lgpl-2.0.txt", "lgpl-2.1.txt", "lgpl-3.0.txt", GPL_3, "mpl-2.0.txt", APACHE_TEXT,
            "llvm-exception.txt", "ncsa-libandroid-stub.txt",
        ),
    ),
    Shipped(
        "Java libraries in the add-on",
        "Jackson 2.11.1, Apache Commons IO 2.5 and Commons Compress 1.12, brought in by youtubedl-android; AndroidX " +
            "(appcompat, core and what they bring); Kotlin, kotlinx.coroutines and kotlinx.serialization",
        APACHE, "FasterXML, The Apache Software Foundation, The Android Open Source Project and JetBrains", listOf(APACHE_TEXT),
    ),
)

/** The Downloads add-on's row: its NOTICE, then the full text of each of its licences, each once, from its own APK. */
val DL_NOTICES: Shipped = Shipped(
    "KJB Downloads",
    "The Downloads add-on: yt-dlp on Python, FFmpeg and QuickJS (youtubedl-android), and the libraries they are built with",
    "Its licences",
    "KJB contributors",
    listOf("NOTICE.txt") + DL_THIRD_PARTY.flatMap { it.texts }.distinct(),
)

/**
 * The repository's NOTICE (credits, every library at more length, the Apache NOTICE files and the trademarks), then the
 * full text of every licence of [THIRD_PARTY], each once: what ships beside KJB, on one page.
 */
val NOTICES: Shipped = noticesOf(THIRD_PARTY, trademarks = true)

/** Every licence KJB knows, each with its own page (a page kept from an older version opens too). */
val SHIPPED: List<Shipped> = listOf(KJB_LICENCE, NOTICES, AI_NOTICES, DL_NOTICES) + THIRD_PARTY + AI_THIRD_PARTY + DL_THIRD_PARTY

/** The add-on whose own APK holds this software and its texts; null for what is in KJB's. */
val Shipped.addon: KjbAddon?
    get() = when (this) {
        AI_NOTICES, in AI_THIRD_PARTY -> KjbAddons.AI
        DL_NOTICES, in DL_THIRD_PARTY -> KjbAddons.DOWNLOADS
        else -> null
    }

/** The rows of the Licences page: KJB's licence and the notices. */
val LICENCE_ROWS: List<Shipped> = listOf(KJB_LICENCE, NOTICES)

/** Each add-on's row, in the order KJB lists the add-ons ([KjbAddons.ALL]). */
val ADDON_ROWS: List<Shipped> = listOf(AI_NOTICES, DL_NOTICES)

/** The rows of the Licences page, with the row of each add-on in [installed] (installed and KJB's own). */
fun licenceRows(installed: Set<KjbAddon>): List<Shipped> = LICENCE_ROWS + ADDON_ROWS.filter { it.addon in installed }

/** The row named [name]; null for a name this version does not list (a page kept from an older one). */
fun shipped(name: String): Shipped? = SHIPPED.firstOrNull { it.name == name }

/** [addon] is installed and KJB's own (signed with KJB's key, as before a bind): only then are its texts read. */
private fun ours(context: Context, addon: KjbAddon): Boolean = AndroidAddon(context.applicationContext, addon).let { it.installed() && it.trusted() }

/** The Licences page's rows here: each add-on's is there once it is installed and KJB's own (no other app's texts are read). */
@Composable
fun AndroidLicencesPage() {
    val context = LocalContext.current
    val rows by produceState(LICENCE_ROWS, context) { value = licenceRows(withContext(Dispatchers.IO) { KjbAddons.ALL.filter { ours(context, it) }.toSet() }) }
    LicencesPage(rows)
}

/** One row's page, its texts read from the app's assets, or from its add-on's. */
@Composable
fun AndroidLicencePage(page: Page.Licence) {
    val context = LocalContext.current
    LicencePage(page.name, remember(page.name) { shipped(page.name) }) { shipped ->
        withContext(Dispatchers.IO) {
            try {
                // An add-on's texts are in its own APK, read only while it is installed and KJB's own.
                val addon = shipped.addon
                if (addon != null && !ours(context, addon)) throw PackageManager.NameNotFoundException()
                val assets = if (addon != null) context.createPackageContext(addon.packageName, 0).assets else context.assets
                shipped.texts.flatMap { file -> paragraphs(assets.open("$LICENCE_DIR/$file").use { it.readBytes().decodeToString() }) }
            } catch (e: PackageManager.NameNotFoundException) {
                Log.w(LOG_TAG, "licences: the ${shipped.addon?.label} is not installed")
                emptyList()
            } catch (e: IOException) {
                Log.w(LOG_TAG, "licences: a text not read (${e.javaClass.simpleName})")
                emptyList()
            }
        }
    }
}
