package app.lyrify.ui

import app.lyrify.addon.KjbAddons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Settings > About > Licences: every text it names ships in assets/licences, every text there is named, the notices are
 * the repository's NOTICE, each add-on's texts ship in its own APK and show only with it, and every library the app
 * depends on directly is listed. Transitive libraries (Guava, Okio,
 * Accompanist) and native code cannot be checked from here: they were listed from `:app:dependencies
 * --configuration releaseRuntimeClasspath` and the release APK's lib/ folder.
 */
class LicencesTest {
    private val folder = File("src/main/assets/$LICENCE_DIR")

    @Test
    fun `every licence text named ships, and every text that ships is named`() {
        assertTrue("run from the app module: ${folder.absolutePath}", folder.isDirectory)
        val named = SHIPPED.filter { it.addon == null }.flatMap { it.texts }.toSet()
        val shipped = folder.list().orEmpty().toSet()
        assertEquals(shipped, named)
        shipped.forEach { assertTrue(it, File(folder, it).length() > 0) }
    }

    @Test
    fun `the notices in the app are the repository's NOTICE`() {
        assertEquals(File("../NOTICE").readText(), File(folder, "NOTICE.txt").readText())
    }

    @Test
    fun `the AI's own software is the add-on's, its texts ship in the add-on, and KJB lists it only with the add-on there`() {
        val addonFolder = File("../ai-addon/src/main/assets/$LICENCE_DIR")
        val named = AI_THIRD_PARTY.flatMap { it.texts }.toSet()
        assertEquals(addonFolder.list().orEmpty().toSet(), named)
        listOf("ONNX Runtime", "ONNX Runtime QNN", "Qualcomm AI Engine Direct", "Microsoft 1DS SDK", "Whisper tokenizer").forEach { name ->
            assertTrue(name, AI_THIRD_PARTY.any { it.name == name })
            assertFalse("$name is not in KJB", THIRD_PARTY.any { it.name == name })
        }
        assertTrue((AI_THIRD_PARTY + AI_NOTICES).all { it.addon == KjbAddons.AI } && THIRD_PARTY.all { it.addon == null })
        assertEquals(AI_THIRD_PARTY.flatMap { it.texts }.distinct(), AI_NOTICES.texts)
        assertEquals(listOf(KJB_LICENCE, NOTICES), licenceRows(emptySet()))
        assertEquals(listOf(KJB_LICENCE, NOTICES, AI_NOTICES), licenceRows(setOf(KjbAddons.AI)))
        assertEquals(AI_NOTICES, shipped(AI_NOTICES.name))
    }

    @Test
    fun `the Downloads add-on's software is the add-on's, its texts ship in the add-on, and KJB lists it only with the add-on there`() {
        val addonFolder = File("../dl-addon/src/main/assets/$LICENCE_DIR")
        assertEquals(addonFolder.list().orEmpty().toSet(), DL_NOTICES.texts.toSet())
        DL_NOTICES.texts.forEach { assertTrue(it, File(addonFolder, it).length() > 0) }
        // The add-on's NOTICE, then the full text of every licence its parts name, each once.
        assertEquals("NOTICE.txt", DL_NOTICES.texts.first())
        assertEquals(DL_THIRD_PARTY.flatMap { it.texts }.distinct(), DL_NOTICES.texts.drop(1))
        DL_ENGINE.forEach { name ->
            assertTrue(name, DL_THIRD_PARTY.any { it.name == name })
            assertFalse("$name is not in KJB", THIRD_PARTY.any { it.name == name })
        }
        assertTrue((DL_THIRD_PARTY + DL_NOTICES).all { it.addon == KjbAddons.DOWNLOADS })
        assertEquals(listOf(KJB_LICENCE, NOTICES, DL_NOTICES), licenceRows(setOf(KjbAddons.DOWNLOADS)))
        assertEquals(listOf(KJB_LICENCE, NOTICES, AI_NOTICES, DL_NOTICES), licenceRows(KjbAddons.ALL.toSet()))
        assertEquals(DL_NOTICES, shipped(DL_NOTICES.name))
    }

    @Test
    fun `the Downloads add-on's NOTICE names each of its parts and where their source is, and KJB's NOTICE points to it`() {
        val file = File("../dl-addon/src/main/assets/$LICENCE_DIR/NOTICE.txt")
        assertTrue("the add-on's NOTICE ships in it", file.isFile)
        val notice = file.readText()
        DL_THIRD_PARTY.forEach { assertTrue(it.name, notice.contains(it.name)) }
        // The GPL and LGPL parts: where their source is, for each.
        listOf("Source code", "github.com/termux/termux-packages", "-sources.jar", "--enable-gpl --enable-version3").forEach { assertTrue(it, notice.contains(it)) }
        val kjb = File("../NOTICE").readText()
        listOf("KJB Downloads", "dl-addon/src/main/assets/licences").forEach { assertTrue(it, kjb.contains(it)) }
        DL_ENGINE.forEach { assertTrue(it, kjb.contains(it)) }
    }

    @Test
    fun `the Downloads add-on's NOTICE and KJB's say the add-on's complete source is attached to each release`() {
        listOf(File("../dl-addon/src/main/assets/$LICENCE_DIR/NOTICE.txt"), File("../NOTICE")).forEach { file ->
            val text = paragraphs(file.readText()).joinToString(" ")
            listOf(DL_SOURCES, "https://github.com/Mostafa-DE/KJB/releases").forEach { assertTrue("${file.path}: $it", text.contains(it)) }
        }
    }

    @Test
    fun `the source bundle is said to hold the Downloads add-on's GPL, LGPL and MPL parts, not its permissive ones`() {
        listOf(File("../dl-addon/src/main/assets/$LICENCE_DIR/NOTICE.txt"), File("../NOTICE")).forEach { file ->
            val items = paragraphs(file.readText()).flatMap { it.split(" - ") }
            // What tools/make-dl-sources.sh packs: the copyleft parts' source, and only Termux's recipes for the rest.
            val bundle = items.single { it.contains(DL_SOURCES) }
            assertTrue("${file.path}: $bundle", bundle.contains("source of the add-on's parts under the GNU GPL, the GNU LGPL and the Mozilla Public License"))
            assertTrue(file.path, items.any { it.contains("The bundle does not hold the source of the other parts, which are under permissive licences") })
        }
    }

    @Test
    fun `each GPL, LGPL and MPL library of the Downloads add-on is named at the version whose source the bundle holds`() {
        val notice = paragraphs(File("../dl-addon/src/main/assets/$LICENCE_DIR/NOTICE.txt").readText())
        val script = File("../tools/make-dl-sources.sh").readText()
        val parts = notice.filter { it.startsWith("Under the GNU") || it.startsWith("Under the Mozilla") }.flatMap { it.split(" - ").drop(1) }
        assertTrue(parts.size > 20)
        parts.forEach { part ->
            val version = VERSION.find(part)?.value
            assertTrue(part, version != null && script.contains(version))
        }
    }

    @Test
    fun `every licence the Downloads add-on's NOTICE names has its text in the add-on`() {
        val addonFolder = File("../dl-addon/src/main/assets/$LICENCE_DIR")
        val notice = paragraphs(File(addonFolder, "NOTICE.txt").readText()).joinToString(" ")
        val files = Regex("""[a-z0-9.-]+\.txt""").findAll(notice).map { it.value }.toSet()
        assertTrue(files.size > 10)
        files.forEach { assertTrue("$it is named but does not ship", File(addonFolder, it).isFile) }
        DL_LICENCE_TEXTS.forEach { (licence, text) ->
            if (notice.contains(licence)) assertTrue("$licence is named but $text does not ship", File(addonFolder, text).isFile)
        }
    }

    @Test
    fun `each LGPL part of the Downloads add-on says which versions of the LGPL it is under`() {
        val notice = paragraphs(File("../dl-addon/src/main/assets/$LICENCE_DIR/NOTICE.txt").readText())
        val lgpl = notice.single { it.startsWith("Under the GNU LGPL") }.split(" - ")
        // No blanket "or later" over the list: mpg123 is LGPL 2.1 only.
        assertFalse(lgpl.first(), lgpl.first().contains("or later"))
        assertTrue(lgpl.size > 15)
        lgpl.drop(1).forEach { part -> assertTrue(part, part.contains("or later") || part.contains("only")) }
        val mpg123 = lgpl.single { it.startsWith("mpg123") }
        assertTrue(mpg123, mpg123.contains("LGPL 2.1 only") && !mpg123.contains("or later"))
        // Linked into the GPL 3 FFmpeg build, which LGPL 2.1 section 3 allows.
        assertTrue(mpg123, mpg123.contains("section 3 of the LGPL 2.1") && mpg123.contains("GNU GPL version 3"))
        val libv4l = lgpl.single { it.startsWith("libv4l") }
        assertTrue(libv4l, libv4l.contains("GNU GPL version 2 only"))
    }

    @Test
    fun `an add-on's copy of a licence KJB also ships is the same text`() {
        listOf("../ai-addon", "../dl-addon").forEach { module ->
            // Each NOTICE.txt is its own APK's.
            val copies = File("$module/src/main/assets/$LICENCE_DIR").listFiles().orEmpty().filter { it.name != "NOTICE.txt" && File(folder, it.name).isFile }
            assertTrue(module, copies.isNotEmpty())
            copies.forEach { copy ->
                assertEquals("$module ${copy.name}", File(folder, copy.name).readText(), copy.readText())
            }
        }
    }

    @Test
    fun `KJB's GPL section 7 permission opens its page, ends LICENSE, and reads the same in the README`() {
        assertEquals(listOf(PERMISSION, "gpl-3.0.txt"), KJB_LICENCE.texts)
        val permission = paragraphs(File(folder, PERMISSION).readText())
        assertEquals("Additional permission under GNU GPL version 3 section 7", permission.first())
        assertTrue(permission.last(), permission.last().contains("Qualcomm AI Engine Direct (QNN) runtime"))
        assertEquals(permission, paragraphs(File("../LICENSE").readText()).takeLast(permission.size))
        assertTrue(paragraphs(File("../README.md").readText()).windowed(permission.size).contains(permission))
    }

    @Test
    fun `the page lists KJB and the notices, with no Built with list, and the notices carry every licence in full`() {
        // User feedback 25: the "Built with" list is gone from the page.
        assertEquals(listOf(KJB_LICENCE, NOTICES), LICENCE_ROWS)
        // NOTICE names every library; its page shows it, then the full text of every licence it names, each once.
        assertEquals("NOTICE.txt", NOTICES.texts.first())
        assertEquals(THIRD_PARTY.flatMap { it.texts }.distinct(), NOTICES.texts.drop(1))
        assertEquals(NOTICES.texts, NOTICES.texts.distinct())
    }

    @Test
    fun `each entry has its own name, a licence and a holder`() {
        assertEquals(SHIPPED.size, SHIPPED.map { it.name }.toSet().size)
        assertTrue(SHIPPED.size > 20)
        SHIPPED.forEach { assertTrue(it.name, it.licence.isNotBlank() && it.copyright.isNotBlank() && it.parts.isNotBlank() && it.texts.isNotEmpty()) }
        assertEquals(KJB_LICENCE, shipped(KJB_LICENCE.name))
        assertEquals(null, shipped("Hologram"))
    }

    @Test
    fun `every library the app module depends on is listed`() {
        val catalog = File("../gradle/libs.versions.toml").readText()
        val groups = LIBRARY.findAll(catalog).associate { it.groupValues[1].replace('-', '.') to it.groupValues[2] }
        val used = IMPLEMENTATION.findAll(File("build.gradle.kts").readText()).map { it.groupValues[1] }.toList()
        assertTrue(used.size > 10)
        val listed = THIRD_PARTY.joinToString("\n") { it.parts }
        used.forEach { alias ->
            val group = groups[alias] ?: error("$alias not in the catalog")
            assertTrue("$alias ($group) is not on the Licences screen", group in listed)
        }
        // The TagLib module, and what it builds into libtaglib.so.
        listOf("TagLib", "Kyant0/taglib", "utfcpp", "LLVM libc++").forEach { name -> assertTrue(name, THIRD_PARTY.any { it.name == name }) }
    }

    @Test
    fun `Google Cast's row and its item in the NOTICE say its licence and the version KJB is built with`() {
        val built = Regex("""(?m)^playServicesCast = "([^"]+)"""").find(File("../gradle/libs.versions.toml").readText())?.groupValues?.get(1)
        val said = mapOf(
            "row" to THIRD_PARTY.filter { it.name == "Google Cast" }.joinToString { "${it.parts} ${it.licence} ${it.texts}" },
            "NOTICE" to items(File(folder, "NOTICE.txt").readText()).filter { isFor(it, "Google Cast") }.joinToString(),
        )
        for ((where, words) in said) {
            for (part in listOf("play-services-cast-framework $built", "play-services-cast $built", "play-services-flags", "android-sdk-license.txt")) {
                assertTrue("$where, $part: $words", part in words)
            }
        }
        assertEquals("Android SDK License", THIRD_PARTY.single { it.name == "Google Cast" }.licence)
        for (part in listOf("under the Android Software Development Kit License", "https://developers.google.com/cast/docs/terms")) {
            assertTrue(part, part in said.getValue("NOTICE"))
        }
    }

    /** The iPhone's list is iosMain's, which no test here compiles: its rows' names and texts are read from the source. */
    @Test
    fun `the iPhone's list has a row for each library it is built with, and its texts are the ones it ships`() {
        val own = File(IPHONE_LIST).readText()
        assertEquals(IPHONE_SHIPS.keys, Regex("""Shipped\(\s*"([^"]+)"""").findAll(own).map { it.groupValues[1] }.toSet() + (KOTLIN_SHIPPED + ART_SHIPPED).map { it.name })
        assertEquals(
            File(IPHONE_TEXTS).list().orEmpty().toSet() - "NOTICE.txt",
            Regex(""""([\w.-]+\.txt)"""").findAll(own).map { it.groupValues[1] }.toSet() + (KOTLIN_SHIPPED + ART_SHIPPED + KJB_LICENCE).flatMap { it.texts },
        )
        File(IPHONE_TEXTS).listFiles().orEmpty().filter { it.name != "NOTICE.txt" }.forEach { text ->
            val words = paragraphs(text.readText()).joinToString(" ")
            val (grant, end) = LICENCE_WORDS.entries.single { text.name.startsWith(it.key) }.value
            assertTrue("${text.name} is its licence's own words", grant in words)
            assertTrue("${text.name} is there to its end", words.trimEnd('.').endsWith(end))
            // A text Android ships too is that same file.
            if (File(folder, text.name).isFile) assertEquals(File(folder, text.name).canonicalFile, text.canonicalFile)
        }
        val project = File("../iosApp/project.yml").readText()
        assertTrue("firebase-ios-sdk ${FIREBASE_IOS.find(project)?.groupValues?.get(1)}" in own)
        assertEquals("the app's Swift packages", listOf("https://github.com/firebase/firebase-ios-sdk"), Regex("""(?m)^\s+url: (\S+)""").findAll(project).map { it.groupValues[1] }.toList())
        assertEquals("what it links of them", listOf("FirebaseMessaging"), Regex("""(?m)^\s+product: (\S+)""").findAll(project).map { it.groupValues[1] }.toList())
    }

    @Test
    fun `the iPhone's list and NOTICE say the versions Firebase and its helpers are pinned to, and every pinned package is known`() {
        val pinned = Regex(""""identity" : "([^"]+)"[^}]*"version" : "([^"]+)"""").findAll(File("../iosApp/Package.resolved").readText()).associate { it.groupValues[1] to it.groupValues[2] }
        assertEquals(FIREBASE_LINKED.keys + FIREBASE_NOT_LINKED, pinned.keys)
        val own = File(IPHONE_LIST).readText()
        val notice = paragraphs(File(IPHONE_TEXTS, "NOTICE.txt").readText()).joinToString(" ")
        assertTrue("firebase-ios-sdk", "firebase-ios-sdk ${pinned["firebase-ios-sdk"]}:" in own)
        FIREBASE_LINKED.forEach { (identity, name) ->
            val said = Regex("${Regex.escape("$name ${pinned[identity]}")}(?!\\.?\\d)")
            assertTrue("$said in the NOTICE", said in notice)
            if (name != "Firebase") assertTrue("$said in the list", said in own)
        }
    }

    @Test
    fun `every static library inside the iPhone's libraries is a row's`() {
        assertEquals(IPHONE_STATIC.values.flatten().sorted(), File("../shared-ui/build/ios-static-libraries.txt").readLines())
        assertEquals(emptySet<String>(), IPHONE_STATIC.keys - IPHONE_SHIPS.keys)
    }

    @Test
    fun `Kotlin's rows and the iPhone's NOTICE say the Kotlin its app is built with`() {
        val kotlin = Regex("""(?m)^kotlin = "([^"]+)"""").find(File("../gradle/libs.versions.toml").readText())?.groupValues?.get(1)
        assertTrue("Kotlin's row", KOTLIN_SHIPPED.single { it.name == "Kotlin" }.parts.endsWith("kotlin-stdlib $kotlin"))
        val native = File(IPHONE_LIST).readText().substringAfter("\"Kotlin/Native\",").substringBefore("Shipped(")
        listOf("\"Kotlin $kotlin's native library and runtime", "utfcpp", "Unicode's data", "Unicode's Terms of Use\"", "Unicode, Inc.", "Nemanja Trifunovic", "\"old-unicode-kotlin.txt\"").forEach { assertTrue("Kotlin/Native's row: $it", it in native) }
        val notice = paragraphs(File(IPHONE_TEXTS, "NOTICE.txt").readText()).joinToString(" ")
        listOf(
            "The Kotlin standard library $kotlin,", "Kotlin/Native $kotlin's library and runtime",
            "utfcpp (Copyright 2006 Nemanja Trifunovic)", "Unicode's data (Copyright 1991-2005 Unicode, Inc.), under Unicode's Terms of Use.",
        ).forEach { assertTrue(it, it in notice) }
    }

    @Test
    fun `the iPhone's NOTICE has Skiko's own and the copyright lines of the DNG SDK's colour profiles`() {
        val notice = paragraphs(File(IPHONE_TEXTS, "NOTICE.txt").readText()).joinToString(" ")
        listOf(
            "Skiko This project contains code adapted from \"The Android Open Source Project\"", "https://android.googlesource.com/platform/frameworks/base",
            "sRGB IEC61966-2.1, Copyright (c) 1998 Hewlett-Packard Company", "ProPhoto RGB, Copyright (c) Eastman Kodak Company, 1999, all rights reserved.",
        ).forEach { assertTrue(it, it in notice) }
    }

    @Test
    fun `every library the iPhone app is linked with, those its own bring too, has a row, and no row is for one it is not linked with`() {
        val linked = File("../shared-ui/build/ios-libraries.txt").readLines()
        val listed = IPHONE_SHIPS.values.flatten()
        assertEquals(emptyList<String>(), linked.filter { module -> listed.none { module.startsWith(it) } })
        assertEquals(emptyList<String>(), listed.filter { row -> linked.none { it.startsWith(row) } })
        // Each library a row gives a version is linked at that one, and the row's own item in the NOTICE has every one of them.
        val parts = Regex("""Shipped\(\s*"([^"]+)",\s*"([^"]+)"""").findAll(File(IPHONE_LIST).readText()).associate { it.groupValues[1] to it.groupValues[2] } + KOTLIN_SHIPPED.associate { it.name to it.parts }
        val notice = items(File(IPHONE_TEXTS, "NOTICE.txt").readText())
        IPHONE_SHIPS.filterValues { it.isNotEmpty() }.forEach { (name, modules) ->
            val said = VERSIONED.findAll(parts.getValue(name)).associate { it.groupValues[1] to it.groupValues[2] }
            assertEquals(name, VERSION.findAll(parts.getValue(name)).map { it.value }.toList(), said.values.toList())
            assertTrue(name, said.isNotEmpty())
            val own = linked.filter { module -> modules.any { module.startsWith(it) } }
            said.forEach { (library, version) ->
                // Where a group's or a library's name begins: lifecycle-viewmodel-savedstate is lifecycle's, not savedstate's.
                val named = Regex("(^|[.:])${Regex.escape(library)}")
                assertEquals("$name: $library", setOf(version), own.filter { named in it }.map { it.substringAfterLast(':') }.toSet())
            }
            val noticed = notice.filter { isFor(it, name) }.flatMap { item -> VERSION.findAll(item.replace(LICENCE_VERSION, "")).map { it.value } }
            assertEquals("$name in the NOTICE", emptySet<String>(), said.values.toSet() - noticed.toSet())
        }
        // JetBrains' own builds of AndroidX's libraries, each at a version of its own.
        val androidx = linked.filter { it.startsWith("org.jetbrains.androidx.") }.map { it.substringBefore(':').substringAfterLast('.') }.toSet()
        assertEquals(emptySet<String>(), androidx - VERSIONED.findAll(parts.getValue("Compose Multiplatform")).map { it.groupValues[1] }.toSet())
    }

    @Test
    fun `each phone's NOTICE names every row of its list, and trademarks where the Notices row says it does`() {
        val android = File(folder, "NOTICE.txt").readText()
        val iphone = File(IPHONE_TEXTS, "NOTICE.txt").readText()
        assertEquals(emptyList<String>(), notIn(android, THIRD_PARTY.map { it.name }))
        assertEquals(emptyList<String>(), notIn(iphone, IPHONE_SHIPS.keys.toList()))
        assertTrue("trademarks" in NOTICES.parts && "are trademarks of" in android)
        assertTrue("noticesOf(IOS_THIRD_PARTY, trademarks = false)" in File(IPHONE_LIST).readText())
        assertFalse("trademark" in noticesOf(emptyList(), trademarks = false).parts || "are trademarks of" in iphone)
    }

    /** Those of [names] that no item of [notice] is headed by: an item's names stand before its link. */
    private fun notIn(notice: String, names: List<String>): List<String> = items(notice).let { items -> names.filter { name -> items.none { isFor(it, name) } } }

    private fun items(notice: String): List<String> = paragraphs(notice).flatMap { " $it".split(" - ").drop(1) }

    /** The NOTICE's [item] is for the row [name]: one of the names it starts with. */
    private fun isFor(item: String, name: String): Boolean =
        item.substringBefore(" (").split(", ", " and ").any { "${it.removePrefix("The ")} ".startsWith("${NOTICE_NAMES[name] ?: name} ") }

    @Test
    fun `a licence reads as paragraphs that fit the phone's width`() {
        val text = "\uFEFFMIT Licence\r\n\r\nCopyright (c) 2026 Quillmere\r\n\r\nPermission is hereby granted,\nfree of charge,\n  to any person\n\n\n\n" +
            "THE SOFTWARE IS PROVIDED \"AS IS\".\n   \n"
        assertEquals(
            listOf("MIT Licence", "Copyright (c) 2026 Quillmere", "Permission is hereby granted, free of charge, to any person", "THE SOFTWARE IS PROVIDED \"AS IS\"."),
            paragraphs(text),
        )
        assertEquals(emptyList<String>(), paragraphs("\n \n"))
    }

    private companion object {
        const val PERMISSION: String = "kjb-additional-permission.txt"

        /** What runs a download in the Downloads add-on: youtubedl-android and what it carries. */
        val DL_ENGINE: List<String> = listOf("youtubedl-android", "yt-dlp", "Python", "FFmpeg", "QuickJS", "Mutagen", "PyCryptodome")

        /** The source bundle attached to each KJB release that ships the Downloads add-on (tools/make-dl-sources.sh). */
        const val DL_SOURCES: String = "KJB-Downloads-<version>-sources.tar.gz"

        /** A licence the Downloads add-on's NOTICE may name, and the file in the add-on that holds its text. */
        val DL_LICENCE_TEXTS: List<Pair<String, String>> = listOf(
            "GNU General Public License version 3" to "gpl-3.0.txt",
            "GNU General Public License version 2" to "gpl-2.0.txt",
            "GNU GPL, version 2" to "gpl-2.0.txt",
            "GPL 2.0" to "gpl-2.0.txt",
            "LGPL 2.0" to "lgpl-2.0.txt",
            "LGPL 2.1" to "lgpl-2.1.txt",
            "LGPL 3.0" to "lgpl-3.0.txt",
            "Mozilla Public License" to "mpl-2.0.txt",
            "MPL 2.0" to "mpl-2.0.txt",
            "Apache License 2.0" to "apache-2.0.txt",
            "LLVM Exceptions" to "llvm-exception.txt",
            "Unlicense" to "unlicense-yt-dlp.txt",
            "Python Software Foundation License" to "python-license.txt",
            "NCSA" to "ncsa-libandroid-stub.txt",
            "BSD" to "third-party-notices.txt",
            "ISC" to "third-party-notices.txt",
        )

        /** A version such as 1.3.14 or 0.164.3191. */
        val VERSION = Regex("""\d+(\.\d+)+""")

        /** A licence's own version, which is no library's. */
        val LICENCE_VERSION = Regex("""License \d+(\.\d+)+""")

        /** A library or its group, and the version said right after it. */
        val VERSIONED = Regex("""([\w.-]+) (\d+(?:\.\d+)+)""")

        /** A [libraries] line of the catalog: its alias and its group. */
        val LIBRARY = Regex("""(?m)^([\w-]+)\s*=\s*\{\s*group\s*=\s*"([^"]+)"""")

        /** `implementation(libs.x.y)` and `implementation(platform(libs.x.y))`. */
        val IMPLEMENTATION = Regex("""(?m)^\s*implementation\((?:platform\()?libs\.([\w.]+)\)""")

        const val IPHONE_LIST: String = "../shared-ui/src/iosMain/kotlin/app/lyrify/ui/IosLicences.kt"
        const val IPHONE_TEXTS: String = "../shared-ui/src/iosFont/files/$LICENCE_DIR"

        /** The rows of the iPhone's list, each with how the linked libraries it stands for begin; none for what is inside another. */
        val IPHONE_SHIPS: Map<String, List<String>> = mapOf(
            "Compose Multiplatform" to listOf("org.jetbrains.compose.", "org.jetbrains.androidx."),
            "AndroidX" to listOf("androidx."),
            "kotlinx.coroutines" to listOf("org.jetbrains.kotlinx:kotlinx-coroutines-"),
            "kotlinx.serialization" to listOf("org.jetbrains.kotlinx:kotlinx-serialization-"),
            "kotlinx-datetime" to listOf("org.jetbrains.kotlinx:kotlinx-datetime"),
            "atomicfu" to listOf("org.jetbrains.kotlinx:atomicfu"),
            "kotlinx-io" to listOf("org.jetbrains.kotlinx:kotlinx-io-"),
            "Okio" to listOf("com.squareup.okio:"),
            "Ktor" to listOf("io.ktor:"),
            "cryptography-kotlin" to listOf("dev.whyoleg.cryptography:"),
            "Skiko" to listOf("org.jetbrains.skiko:"),
        ) + listOf(
            "Kotlin", "Kotlin/Native", "ThreeTen backport", "Firebase", "nanopb",
            "Skia", "HarfBuzz", "ICU", "libjpeg-turbo", "libpng", "libwebp", "zlib", "Chromium's zlib", "Wuffs", "Expat", "piex", "DNG SDK",
            "Material Symbols", "Bricolage Grotesque", "Roboto Flex", "Noto Animated Emoji", "Noto Emoji",
        ).associateWith { emptyList<String>() }

        /** The static libraries inside the iPhone's libraries (its klibs' included/ folders), by the row each is under. */
        val IPHONE_STATIC: Map<String, List<String>> = mapOf(
            "Compose Multiplatform" to listOf("libCMPUIKitObjcUtils.a"),
            "AndroidX" to listOf("libandroidXBundledSqlite.a"),
            "cryptography-kotlin" to listOf("libDwcCryptoKitInterop.a"),
            "Skiko" to listOf("skiko-native-bridges-iosSim-arm64.a"),
            "Skia" to listOf("libskia.a", "libskia_ganesh_ext.a", "libskparagraph.a", "libskresources.a", "libskshaper.a", "libskunicode_core.a", "libskunicode_icu.a", "libsvg.a"),
            "HarfBuzz" to listOf("libharfbuzz.a"),
            "ICU" to listOf("libicu.a"),
            "libjpeg-turbo" to listOf("libjpeg.a"),
            "libpng" to listOf("libpng.a"),
            "libwebp" to listOf("libwebp.a", "libwebp_sse41.a"),
            "zlib" to listOf("libzlib.a"),
            "Expat" to listOf("libexpat.a"),
            "piex" to listOf("libpiex.a"),
            "DNG SDK" to listOf("libdng_sdk.a"),
        )

        /** Words of each licence's grant and its last ones, by how its file's name begins: a file that only points to the licence lacks the first, a cut one the last. */
        val LICENCE_WORDS: Map<String, Pair<String, String>> = mapOf(
            "apache-" to ("You may reproduce and distribute copies of the Work" to "See the License for the specific language governing permissions and limitations under the License"),
            "bsd-2-" to ("Redistribution and use in source and binary forms" to "either expressed or implied, of Dmitry Vyukov"),
            "bsd-3-" to ("Redistribution and use in source and binary forms" to "EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE"),
            "bsl-" to ("Permission is hereby granted, free of charge, to any person or organization" to "THE USE OR OTHER DEALINGS IN THE SOFTWARE"),
            "cc-by-" to ("the Licensor hereby grants You a worldwide, royalty-free" to "Creative Commons may be contacted at creativecommons.org"),
            "dng-sdk" to ("Adobe hereby grants you a non-exclusive" to "which shall remain valid and enforceable according to its terms"),
            "gpl-" to ("You may convey verbatim copies of the Program's source code as you receive it" to "But first, please read <https://www.gnu.org/licenses/why-not-lgpl.html>"),
            "ijg-" to ("Permission is hereby granted to use, copy, modify, and distribute this software" to "Please send bug reports, offers of help, etc. to jpeg-info@jpegclub.org"),
            "kjb-" to ("If you modify this Program, or any covered work, by linking or combining it with the Qualcomm AI Engine Direct (QNN) runtime libraries" to "grant you additional permission to convey the resulting work"),
            "libjpeg-turbo" to ("Redistribution and use in source and binary forms" to "granted to the IJG for code derived from their software"),
            "libpng" to ("Permission is hereby granted to use, copy, modify, and distribute this source code" to "acknowledgment is not required but would be appreciated"),
            "mit-" to ("Permission is hereby granted, free of charge, to any person obtaining a copy" to "THE USE OR OTHER DEALINGS IN THE SOFTWARE"),
            "ofl-" to ("Permission is hereby granted, free of charge, to any person obtaining a copy of the Font Software" to "OR FROM OTHER DEALINGS IN THE FONT SOFTWARE"),
            "old-mit-" to ("Permission is hereby granted, without written agreement" to "MAINTENANCE, SUPPORT, UPDATES, ENHANCEMENTS, OR MODIFICATIONS"),
            "old-unicode-" to ("free of charge, to any person obtaining a copy of the Unicode data files" to "as long as there is an accompanying notice indicating the source"),
            "unicode-" to ("Permission is hereby granted, free of charge, to any person obtaining a copy of data files" to "THE USE OR OTHER DEALINGS IN THE SOFTWARE"),
            "zlib" to ("Permission is granted to anyone to use this software for any purpose" to "This notice may not be removed or altered from any source distribution"),
        )

        /** The rows Android's NOTICE names otherwise. */
        val NOTICE_NAMES: Map<String, String> = mapOf(
            "JetBrains annotations" to "JetBrains Java annotations",
            "ONNX Runtime for sound analysis" to "ONNX Runtime",
            "Microsoft 1DS SDK for sound analysis" to "Microsoft 1DS C++ SDK",
            "Essentia sound models" to "Essentia's Discogs-EffNet",
        )

        /** The Swift packages FirebaseMessaging links, by their names in Package.resolved, as the page says them. */
        val FIREBASE_LINKED: Map<String, String> = mapOf(
            "firebase-ios-sdk" to "Firebase",
            "googledatatransport" to "GoogleDataTransport",
            "googleutilities" to "GoogleUtilities",
            "nanopb" to "nanopb",
            "promises" to "Promises",
        )

        /** Those pinned with them for Firebase's other products: none is in the iPhone's build (the archive of run 51713770332). */
        val FIREBASE_NOT_LINKED: Set<String> = setOf(
            "abseil-cpp-binary", "app-check", "google-ads-on-device-conversion-ios-sdk", "googleappmeasurement",
            "grpc-binary", "gtm-session-fetcher", "interop-ios-for-google-sdks", "leveldb",
        )

        /** Firebase's version in the iPhone app's project. */
        val FIREBASE_IOS = Regex("""firebase-ios-sdk\s+exactVersion: ([\d.]+)""")
    }
}
