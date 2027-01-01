import com.android.build.api.artifact.SingleArtifact
import java.util.Properties
import java.util.zip.ZipFile
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.androidx.baselineprofile)
}

/** Release signing (the root build file reads it), shared with the AI add-on, which is signed with the same key. */
val releaseKeystore = rootProject.extra["releaseKeystore"] as Properties?

/** The certificate each build type signs with (root build file): the AI add-on must be signed with it too. */
@Suppress("UNCHECKED_CAST")
val certPins = rootProject.extra["certPins"] as Map<String, String>

/** KJB's GitHub repository, "owner/name" (root build file). */
val kjbRepo = rootProject.extra["kjbRepo"] as String

/**
 * The AI add-on's APK that KJB downloads (Tools > AI lyrics > Get AI): KJB-AI-<version>.apk, the release asset beside
 * KJB's own on the GitHub release, its SHA-256 (hex) and size. The release lane pins the published file here: KJB AI
 * 3.0.3 on v3.0.3. With no SHA-256 nothing is downloaded and Get AI says it could not get the add-on. -PaiAddonUrl,
 * -PaiAddonSha256 and -PaiAddonBytes point a test build at another file (GitHub only, and signed with this build's key).
 */
val aiAddonUrl = findProperty("aiAddonUrl")?.toString() ?: "https://github.com/$kjbRepo/releases/download/v3.0.3/KJB-AI-3.0.3.apk"
val aiAddonSha256 = findProperty("aiAddonSha256")?.toString() ?: "eb829e372786b23dfa4a2290fa95dc3448d1c0bbaa41450fe0504472b033b6c1" // the release asset's SHA-256
val aiAddonBytes = findProperty("aiAddonBytes")?.toString() ?: "72725922" // the release asset's size in bytes

/**
 * The repository ("owner/name") whose latest release the update check reads (update/Updates.kt): KJB's own. GitHub's API
 * also redirects the old name. -PupdateRepo points a test build at another repository.
 */
val updateRepo = findProperty("updateRepo")?.toString() ?: kjbRepo

/**
 * The Downloads add-on's APK that KJB downloads (Tools > Downloads > Get Downloads): KJB-Downloads-<version>.apk on the same
 * release, pinned the same way: KJB Downloads 4.1.0 on v4.1.0. -PdlAddonUrl, -PdlAddonSha256 and -PdlAddonBytes point
 * a test build at another file.
 */
val dlAddonUrl = findProperty("dlAddonUrl")?.toString() ?: "https://github.com/$kjbRepo/releases/download/v4.1.0/KJB-Downloads-4.1.0.apk"
val dlAddonSha256 = findProperty("dlAddonSha256")?.toString() ?: "8df302d946d6fb648a56f7b254c4c7f22da80189cbc581cb30d2f4d95004023c" // the release asset's SHA-256
val dlAddonBytes = findProperty("dlAddonBytes")?.toString() ?: "55932694" // the release asset's size in bytes

/**
 * Huddle's server (huddle-server/, plan Q3.2): its Railway address (live since 2026-11-22, serving assetlinks.json for
 * the release key), and the user's own domain, added later. KJB talks to the first and opens its invite links (App
 * Links); a pasted invite may name either. The domain joins the manifest later, once it is live: on Android 11 a host
 * that fails the check takes App Links from every host.
 *
 * Only the release build names the two. Every other build's Huddle reaches no server, KJB dev's on a real phone too, unless
 * -PhuddleHost=<host> gives it one of your own: the live two are refused there. No workflow may, and :app's unit and
 * device tests don't run on such a build.
 */
val liveHuddleHost = "kjb-huddle.up.railway.app"
val liveHuddleDomain = "huddle.kjb.mostafade.com"
val noHuddleHost = "huddle.invalid"
val huddleHost = findProperty("huddleHost")?.toString() ?: noHuddleHost

/**
 * Where the sound analysis's models are (sound/Sound.kt, KJB 4.2): the folder of a GitHub release that has Essentia's four
 * official files attached under their own names (discogs-effnet-bsdynamic-1.onnx, msd-musicnn-1.onnx,
 * deam-msd-musicnn-2.onnx, emomusic-msd-musicnn-2.onnx); their sizes and SHA-256 are pinned in the code. The release lane
 * attaches them and sets the tag here. -PsoundModelsUrl points a test build at another release (GitHub only).
 */
val soundModelsUrl = findProperty("soundModelsUrl")?.toString() ?: "https://github.com/$kjbRepo/releases/download/v4.2.0"

/**
 * Firebase for Huddle's wake-ups (huddle/HuddlePush.kt, KJB 4.2 spec 4), from the git-ignored local.properties, never
 * committed: `kjb.firebase.appId`, `.projectId`, `.apiKey` and `.senderId` (google-services.json's mobilesdk_app_id,
 * project_id, current_key and project_number for app.lyrify). A debug build reads `kjb.firebase.debug.*` (the
 * app.lyrify.debug app's) where set, else the same. None set: a build without wake-ups, KJB syncs when it opens.
 */
val localProperties = Properties().apply { rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) } }

fun firebase(key: String, debug: Boolean): String =
    (localProperties.getProperty("kjb.firebase.debug.$key")?.takeIf { debug } ?: localProperties.getProperty("kjb.firebase.$key")).orEmpty()

android {
    namespace = "app.lyrify"
    // 37.1: Compose 1.13.0 (composeBom 2026.11.01) asks apps that use it to compile against 37.1 or later.
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "app.lyrify"
        minSdk = 30
        targetSdk = 36
        // 3.0.0 was 10, not 9: a private 2.0.2 used 9 on the user's phone, and 3.0.0 installed over it as an update.
        versionCode = 30
        versionName = "4.7.2"

        ndk {
            // TagLib's library is built for arm64 only (taglib/), as the AI add-on's QNN libraries are.
            abiFilters += "arm64-v8a"
        }

        buildConfigField("String", "AI_ADDON_URL", "\"$aiAddonUrl\"")
        buildConfigField("String", "AI_ADDON_SHA256", "\"$aiAddonSha256\"")
        buildConfigField("long", "AI_ADDON_BYTES", "${aiAddonBytes}L")
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
        // KJB's repository's address, in the User-Agent of every request KJB makes.
        buildConfigField("String", "REPOSITORY", "\"https://github.com/$kjbRepo\"")
        buildConfigField("String", "DL_ADDON_URL", "\"$dlAddonUrl\"")
        buildConfigField("String", "DL_ADDON_SHA256", "\"$dlAddonSha256\"")
        buildConfigField("long", "DL_ADDON_BYTES", "${dlAddonBytes}L")
        buildConfigField("String", "HUDDLE_HOST", "\"$huddleHost\"")
        buildConfigField("String", "HUDDLE_DOMAIN", "\"$noHuddleHost\"")
        buildConfigField("String", "SOUND_MODELS_URL", "\"$soundModelsUrl\"")
        manifestPlaceholders["huddleHost"] = huddleHost

        // Device tests (app/src/androidTest) run on the debug build, beside the release app.
        testInstrumentationRunner = "app.lyrify.TestRunner"
    }

    packaging {
        jniLibs {
            // Compressed in the APK and extracted on install, as before the AI moved out: a smaller download. ONNX Runtime's
            // CPU library is here for the sound analysis (sound/); the AI's QNN libraries are in the AI add-on (ai-addon/).
            useLegacyPackaging = true
        }
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = rootProject.file(releaseKeystore.getProperty("storeFile"))
                storePassword = releaseKeystore.getProperty("storePassword")
                keyAlias = releaseKeystore.getProperty("keyAlias")
                keyPassword = releaseKeystore.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            enableUnitTestCoverage = true
            // Installs beside the release app, never over it: app.lyrify.debug, named "KJB dev", with its own data and
            // grants. It changes shared storage only in Music/KJB test/ (data/SharedWrites.kt), and StrictMode logs
            // disk work on the main thread (Lyrify.kt).
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-dev"
            buildConfigField("boolean", "TEST_FOLDER_ONLY", "true")
            // The AI add-on beside KJB dev: app.lyrify.ai.debug, signed with the debug key (ai-addon/).
            buildConfigField("String", "AI_ADDON_PACKAGE", "\"app.lyrify.ai.debug\"")
            buildConfigField("String", "AI_CERT_SHA256", "\"${certPins.getValue("debug")}\"")
            manifestPlaceholders["aiAddonPackage"] = "app.lyrify.ai.debug"
            // The Downloads add-on beside KJB dev: app.lyrify.dl.debug (dl-addon/).
            buildConfigField("String", "DL_ADDON_PACKAGE", "\"app.lyrify.dl.debug\"")
            buildConfigField("String", "DL_CERT_SHA256", "\"${certPins.getValue("debug")}\"")
            manifestPlaceholders["dlAddonPackage"] = "app.lyrify.dl.debug"
            buildConfigField("String", "FIREBASE_APP_ID", "\"${firebase("appId", debug = true)}\"")
            buildConfigField("String", "FIREBASE_PROJECT_ID", "\"${firebase("projectId", debug = true)}\"")
            buildConfigField("String", "FIREBASE_API_KEY", "\"${firebase("apiKey", debug = true)}\"")
            buildConfigField("String", "FIREBASE_SENDER_ID", "\"${firebase("senderId", debug = true)}\"")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
            // The one build that may change the user's own files anywhere (data/SharedWrites.kt). Every other build type
            // sets this true, and the check under androidComponents fails the build when one does not.
            buildConfigField("boolean", "TEST_FOLDER_ONLY", "false")
            buildConfigField("String", "HUDDLE_HOST", "\"$liveHuddleHost\"")
            buildConfigField("String", "HUDDLE_DOMAIN", "\"$liveHuddleDomain\"")
            manifestPlaceholders["huddleHost"] = liveHuddleHost
            // The AI add-on, app.lyrify.ai, signed with KJB's release key (the bench builds below keep these: they bind
            // nothing, being signed with the debug key).
            buildConfigField("String", "AI_ADDON_PACKAGE", "\"app.lyrify.ai\"")
            buildConfigField("String", "AI_CERT_SHA256", "\"${certPins.getValue("release")}\"")
            manifestPlaceholders["aiAddonPackage"] = "app.lyrify.ai"
            buildConfigField("String", "DL_ADDON_PACKAGE", "\"app.lyrify.dl\"")
            buildConfigField("String", "DL_CERT_SHA256", "\"${certPins.getValue("release")}\"")
            manifestPlaceholders["dlAddonPackage"] = "app.lyrify.dl"
            buildConfigField("String", "FIREBASE_APP_ID", "\"${firebase("appId", debug = false)}\"")
            buildConfigField("String", "FIREBASE_PROJECT_ID", "\"${firebase("projectId", debug = false)}\"")
            buildConfigField("String", "FIREBASE_API_KEY", "\"${firebase("apiKey", debug = false)}\"")
            buildConfigField("String", "FIREBASE_SENDER_ID", "\"${firebase("senderId", debug = false)}\"")
        }
        // The Baseline Profile plugin's two copies of release, for the phone only (baselineprofile/): nonMinifiedRelease
        // records the profile, benchmarkRelease measures it. The plugin forces them non-debuggable and profileable, and
        // nonMinifiedRelease unminified. Declared here to give them app.lyrify.bench, beside the user's KJB and never over
        // it (a run uninstalls its app at the end, data and all), the debug key, so they install on any phone without the
        // release keystore, and the debug build's fence: shared storage only in Music/KJB test/, listed and changed.
        create("nonMinifiedRelease") {
            initWith(getByName("release"))
            applicationIdSuffix = ".bench"
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("boolean", "TEST_FOLDER_ONLY", "true")
            buildConfigField("String", "HUDDLE_HOST", "\"$huddleHost\"")
            buildConfigField("String", "HUDDLE_DOMAIN", "\"$noHuddleHost\"")
            manifestPlaceholders["huddleHost"] = huddleHost
        }
        create("benchmarkRelease") {
            initWith(getByName("release"))
            applicationIdSuffix = ".bench"
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("boolean", "TEST_FOLDER_ONLY", "true")
            buildConfigField("String", "HUDDLE_HOST", "\"$huddleHost\"")
            buildConfigField("String", "HUDDLE_DOMAIN", "\"$noHuddleHost\"")
            manifestPlaceholders["huddleHost"] = huddleHost
            // Keeps BuildConfig.TEST_FOLDER_ONLY through R8 for the tests' fence check.
            proguardFiles("benchmark-rules.pro")
        }
    }

    testOptions {
        // Robolectric reads the app's resources (strings, fonts, drawables) for the screens it draws.
        unitTests.isIncludeAndroidResources = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

/**
 * Fails when KJB's own Baseline Profile is recorded (src/release/generated/baselineProfiles/baseline-prof.txt, from
 * :baselineprofile) but the release APK does not carry it: the profile the phone compiles at install,
 * assets/dexopt/baseline.prof, must then hold rules for [START], KJB's start. The libraries' own profiles are in every APK,
 * so a profile alone proves nothing. Decoded with the SDK's [profgen] and R8's [mapping]; with nothing [recorded], [report]
 * says so and nothing is checked, profgen or not.
 */
abstract class CheckAppProfile @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val apk: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mapping: RegularFileProperty

    /** The SDK's command-line tools hold it, which a build without a recorded profile does not need. */
    @get:Internal
    abstract val profgen: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val recorded: ConfigurableFileCollection

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        if (recorded.isEmpty) {
            report.get().asFile.writeText("no recorded profile: only the libraries' own rules ship\n")
            return
        }
        val file = apk.get().asFile.listFiles { it: File -> it.extension == "apk" }?.singleOrNull()
            ?: throw GradleException("app profile: no single APK in ${apk.get().asFile}")
        if (!profgen.get().asFile.isFile) throw GradleException("app profile: no ${profgen.get().asFile}: install the SDK's command-line tools (sdkmanager \"cmdline-tools;latest\")")
        val binary = temporaryDir.resolve("baseline.prof")
        ZipFile(file).use { zip ->
            val entry = zip.getEntry("assets/dexopt/baseline.prof") ?: throw GradleException("app profile: ${file.name} has no assets/dexopt/baseline.prof")
            zip.getInputStream(entry).use { input -> binary.outputStream().use { input.copyTo(it) } }
        }
        val dump = temporaryDir.resolve("baseline-prof.txt")
        exec.exec {
            commandLine(profgen.get().asFile.path, "dumpProfile", "--profile", binary.path, "--apk", file.path, "--map", mapping.get().asFile.path, "--output", dump.path)
        }
        val rules = dump.readLines()
        val start = rules.count { START in it }
        if (start == 0) {
            throw GradleException(
                "app profile: ${file.name} has no rules for $START although src/release/generated/baselineProfiles holds a recorded " +
                    "profile. Is it recorded through the start (baselineprofile/, startToLibrary) and still wired in (baselineProfile in app/build.gradle.kts)?",
            )
        }
        report.get().asFile.writeText("${rules.size} rules, ${rules.count { "Lapp/lyrify/" in it }} of them KJB's, $start for $START\n")
    }

    private companion object {
        /** KJB's activity, as profgen names it: the manifest keeps its name through R8. */
        const val START = "Lapp/lyrify/ui/MainActivity;"
    }
}

/**
 * Fails unless a release APK's compose resources are exactly :shared-ui's (shared-ui/src/commonMain/composeResources),
 * each values file as Compose compiles it (<name>.commonMain.cvr). Compose copies them into the assets without removing
 * what an earlier build copied, so a deleted source, or a probe's file, would still ship. [report] lists them.
 */
abstract class CheckComposeResources : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val apk: DirectoryProperty

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: DirectoryProperty

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val file = apk.get().asFile.listFiles { it: File -> it.extension == "apk" }?.singleOrNull()
            ?: throw GradleException("compose resources: no single APK in ${apk.get().asFile}")
        val root = sources.get().asFile
        val expected = root.walk().filter { it.isFile }.map { source ->
            val path = source.relativeTo(root).invariantSeparatorsPath
            ASSETS + if (source.parentFile.name.startsWith("values") && source.extension == "xml") path.removeSuffix(".xml") + ".commonMain.cvr" else path
        }.toSortedSet()
        val shipped = ZipFile(file).use { zip -> zip.entries().asSequence().map { it.name }.filter { it.startsWith("assets/composeResources/") }.toSortedSet() }
        val stale = shipped - expected
        val missing = expected - shipped
        if (stale.isNotEmpty() || missing.isNotEmpty()) {
            throw GradleException(
                "compose resources: ${file.name} ships $stale, which no source has, and lacks $missing. A file left in " +
                    "shared-ui/build from an earlier build: rm -rf shared-ui/build and build again.",
            )
        }
        report.get().asFile.writeText(shipped.joinToString("") { "$it\n" })
    }

    private companion object {
        /** Where the APK holds them: Res's package (packageOfResClass in shared-ui/build.gradle.kts). */
        const val ASSETS = "assets/composeResources/app.lyrify.sharedui/"
    }
}

/**
 * Fails unless a variant's BuildConfig.TEST_FOLDER_ONLY is what its build type must have: false only in release, the one
 * build that may change the user's files anywhere, true in every other (data/SharedWrites.kt). [report] keeps the value.
 */
abstract class CheckWriteFence : DefaultTask() {
    @get:Input
    abstract val flag: Property<String>

    @get:Input
    abstract val release: Property<Boolean>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val expected = (!release.get()).toString()
        if (flag.get() != expected) {
            throw GradleException("write fence: BuildConfig.TEST_FOLDER_ONLY is ${flag.get()} for $name, must be $expected (data/SharedWrites.kt)")
        }
        report.get().asFile.writeText("TEST_FOLDER_ONLY=${flag.get()}\n")
    }
}

/**
 * Fails unless a variant's Huddle hosts, [named] in its BuildConfig (two) and its manifest's link filter (one), are
 * [expected]: the live ones in release alone. [report] keeps them.
 */
abstract class CheckHuddleHost : DefaultTask() {
    @get:Input
    abstract val named: ListProperty<String>

    @get:Input
    abstract val expected: ListProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        if (named.get() != expected.get()) throw GradleException("huddle hosts: ${named.get()} for $name, must be ${expected.get()}")
        report.get().asFile.writeText(named.get().joinToString("\n", postfix = "\n"))
    }
}

/**
 * Fails unless every widget button's callback in a release APK keeps its no-argument constructor. Glance makes a
 * callback (an androidx.glance ActionCallback, widget/Widgets.kt) by its name, with getDeclaredConstructor().newInstance(),
 * which R8 cannot see: without the keep rule in proguard-rules.pro it removed the constructors, and every widget tap
 * failed with NoSuchMethodException in 3.0.2 to 3.0.4 (debug builds are not shrunk, so they never showed it). Reads the
 * APK's dex with the SDK's dexdump, the interface by the name R8's [mapping] gives it; a class implementing it through a
 * superclass or another interface counts, abstract ones do not. Finding none fails too, so a dexdump that changed its
 * output never passes unseen. The classes in [named], which a library makes by the name in AndroidManifest.xml, are held to
 * the same. [report] lists all it checked.
 */
abstract class CheckWidgetCallbacks @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val apk: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mapping: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val dexdump: RegularFileProperty

    @get:Input
    abstract val named: ListProperty<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    /** A class in the dex, by its descriptor ("Lapp/lyrify/widget/WidgetHeart;"), as dexdump's plain layout lists it. */
    private class DexClass(val name: String) {
        var superclass: String? = null
        var instantiable = true
        val interfaces = mutableListOf<String>()
        var noArgConstructor = false
    }

    @TaskAction
    fun check() {
        val file = apk.get().asFile.listFiles { it: File -> it.extension == "apk" }?.singleOrNull()
            ?: throw GradleException("widget callbacks: no single APK in ${apk.get().asFile}")
        val callback = "androidx.glance.appwidget.action.ActionCallback"
        val renamed = mapping.get().asFile.useLines { lines -> lines.firstOrNull { it.startsWith("$callback -> ") } }
        val target = "L" + (renamed?.substringAfter(" -> ")?.removeSuffix(":") ?: callback).replace('.', '/') + ";"
        val dump = temporaryDir.resolve("dexdump.txt")
        dump.outputStream().use { out ->
            exec.exec {
                commandLine(dexdump.get().asFile.path, "-n", file.path)
                standardOutput = out
            }
        }
        val classes = dump.useLines { parse(it) }.associateBy { it.name }
        fun implements(name: String?, seen: Set<String> = emptySet()): Boolean {
            val dexClass = classes[name ?: return false] ?: return false
            if (name in seen) return false
            return target in dexClass.interfaces || (dexClass.interfaces + listOfNotNull(dexClass.superclass)).any { implements(it, seen + name) }
        }
        val callbacks = classes.values.filter { it.instantiable && implements(it.name) }
        if (callbacks.isEmpty()) throw GradleException("widget callbacks: no class implements $callback ($target) in ${file.name}: is the check still reading dexdump right?")
        val stripped = callbacks.filterNot { it.noArgConstructor }.map { dotted(it.name) }
        if (stripped.isNotEmpty()) {
            throw GradleException(
                "widget callbacks: R8 removed the no-argument constructor of ${stripped.joinToString()} in ${file.name}. Glance makes " +
                    "them by reflection, so every widget tap would fail: keep them in app/proguard-rules.pro.",
            )
        }
        val unmade = named.get().filter { name -> classes["L${name.replace('.', '/')};"]?.noArgConstructor != true }
        if (unmade.isNotEmpty()) {
            throw GradleException("${unmade.joinToString()}: not in ${file.name} by that name with a no-argument constructor, which a library makes it with: keep it in app/proguard-rules.pro.")
        }
        report.get().asFile.writeText((callbacks.map { dotted(it.name) } + named.get()).joinToString("") { "$it <init>()\n" })
    }

    /** A class's descriptor as its name: "Lapp/lyrify/widget/WidgetHeart;" is app.lyrify.widget.WidgetHeart. */
    private fun dotted(descriptor: String): String = descriptor.removePrefix("L").removeSuffix(";").replace('/', '.')

    /** The classes in dexdump's plain layout (-n): each one's superclass, interfaces, flags and no-argument constructor. */
    private fun parse(lines: Sequence<String>): List<DexClass> {
        val found = mutableListOf<DexClass>()
        var current: DexClass? = null
        var section = ""
        var method: String? = null
        for (raw in lines) {
            val line = raw.trim()
            val value = line.substringAfter(": ", "").removeSurrounding("'")
            when {
                line.startsWith("Class descriptor") -> current = DexClass(value).also(found::add).also { section = "" }
                current == null -> Unit
                line.startsWith("Access flags") -> current.instantiable = "ABSTRACT" !in line && "INTERFACE" !in line
                line.startsWith("Superclass") -> current.superclass = value
                line.endsWith(" -") && line.removeSuffix(" -").trim() in SECTIONS -> section = line.removeSuffix(" -").trim()
                section == "Interfaces" && line.startsWith("#") -> current.interfaces += value
                section == "Direct methods" && line.startsWith("name ") -> method = value
                section == "Direct methods" && line.startsWith("type ") && method == "<init>" && value == "()V" -> current.noArgConstructor = true
            }
        }
        return found
    }

    private companion object {
        /** A class's parts in dexdump's plain layout; each method's own "code -" is not one. */
        val SECTIONS = setOf("Interfaces", "Static fields", "Instance fields", "Direct methods", "Virtual methods")
    }
}

androidComponents {
    // Only release may change the user's files outside Music/KJB test/: a variant without TEST_FOLDER_ONLY on, the
    // Baseline Profile's bench builds included, fails before its BuildConfig is made, so it never reaches a phone.
    onVariants { variant ->
        val name = variant.name.replaceFirstChar(Char::uppercase)
        val check = tasks.register<CheckWriteFence>("check${name}WriteFence") {
            flag.set(variant.buildConfigFields?.getting("TEST_FOLDER_ONLY")?.map { it.value.toString() }?.orElse("missing") ?: provider { "missing" })
            release.set(variant.buildType == "release")
            report.set(layout.buildDirectory.file("reports/write-fence-${variant.name}.txt"))
        }
        val huddle = tasks.register<CheckHuddleHost>("check${name}HuddleHost") {
            for (field in listOf("HUDDLE_HOST", "HUDDLE_DOMAIN")) {
                named.add(variant.buildConfigFields?.getting(field)?.map { it.value.toString().trim('"') }?.orElse("missing") ?: provider { "missing" })
            }
            named.add(variant.manifestPlaceholders.getting("huddleHost").orElse("missing"))
            val own = if (listOf(liveHuddleHost, liveHuddleDomain).any { it in huddleHost.lowercase() }) noHuddleHost else huddleHost
            expected.set(if (variant.buildType == "release") listOf(liveHuddleHost, liveHuddleDomain, liveHuddleHost) else listOf(own, noHuddleHost, own))
            report.set(layout.buildDirectory.file("reports/huddle-host-${variant.name}.txt"))
        }
        tasks.matching { it.name == "generate${name}BuildConfig" }.configureEach { dependsOn(check, huddle) }
    }
    // The release asset: KJB-<version>.apk.
    onVariants(selector().withBuildType("release")) { variant ->
        variant.outputs.forEach { output -> output.outputFileName.set(output.versionName.map { "KJB-$it.apk" }) }
        // Its widget buttons work and its Cast library can start: assembleRelease fails when R8 removed a constructor (CheckWidgetCallbacks).
        val name = variant.name.replaceFirstChar(Char::uppercase)
        val callbacks = tasks.register<CheckWidgetCallbacks>("check${name}WidgetCallbacks") {
            apk.set(variant.artifacts.get(SingleArtifact.APK))
            mapping.set(variant.artifacts.get(SingleArtifact.OBFUSCATION_MAPPING_FILE))
            dexdump.set(androidComponents.sdkComponents.sdkDirectory.map { it.file("build-tools/${android.buildToolsVersion}/dexdump") })
            named.add("app.lyrify.cast.GoogleTvOptions")
            report.set(layout.buildDirectory.file("reports/widget-callbacks-${variant.name}.txt"))
        }
        tasks.matching { it.name == "assemble$name" }.configureEach { dependsOn(callbacks) }
        // It ships KJB's Baseline Profile once one is recorded: assembleRelease fails when the APK does not (CheckAppProfile).
        val profile = tasks.register<CheckAppProfile>("check${name}AppProfile") {
            apk.set(variant.artifacts.get(SingleArtifact.APK))
            mapping.set(variant.artifacts.get(SingleArtifact.OBFUSCATION_MAPPING_FILE))
            profgen.set(androidComponents.sdkComponents.sdkDirectory.map { it.file("cmdline-tools/latest/bin/profgen") })
            recorded.from(fileTree("src/${variant.name}/generated/baselineProfiles") { include("baseline-prof.txt") })
            report.set(layout.buildDirectory.file("reports/app-profile-${variant.name}.txt"))
        }
        tasks.matching { it.name == "assemble$name" }.configureEach { dependsOn(profile) }
        // It ships :shared-ui's compose resources and nothing an earlier build left (CheckComposeResources).
        val composeResources = tasks.register<CheckComposeResources>("check${name}ComposeResources") {
            apk.set(variant.artifacts.get(SingleArtifact.APK))
            sources.set(rootProject.layout.projectDirectory.dir("shared-ui/src/commonMain/composeResources"))
            report.set(layout.buildDirectory.file("reports/compose-resources-${variant.name}.txt"))
        }
        // Also before installRelease, and after packageRelease alone (an APK sideloaded from there).
        tasks.matching { it.name == "assemble$name" || it.name == "install$name" }.configureEach { dependsOn(composeResources) }
        tasks.matching { it.name == "package$name" }.configureEach { finalizedBy(composeResources) }
    }
}

// The Baseline Profile plugin (consumer side): the rules :baselineprofile records on the phone are saved in
// src/release/generated/baselineProfiles/ and never made during a build (no phone there). The Startup Profile recorded
// beside them (startup-prof.txt) also lays out the dex so the classes KJB starts with load first.
baselineProfile {
    dexLayoutOptimization = true
}

// Classes :app's composables take from :shared, which has no Compose compiler: stable, as :app's compiler found them
// before they moved, so those composables still skip on equal values (lyrify-bench handoff/ios/design.md 4.2). One file
// for :app and :shared-ui.
composeCompiler {
    stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("compose-stability.conf"))
}

/** Stops a test task before it starts on a build made with -PhuddleHost: its tests would ask that server. */
fun Task.refuseAHuddleServer() {
    val named = huddleHost
    val none = noHuddleHost
    doFirst { check(named == none) { "no test runs on a build with a Huddle server (-PhuddleHost=$named): it would ask that server" } }
}

tasks.matching { it.name == "packageDebugAndroidTest" }.configureEach { refuseAHuddleServer() }

// Unit tests run in parallel JVMs, each test class whole in one of them: a quarter of the cores (4 on a 16-core
// machine), so two builds on one machine, the most run at once, still fit. The number of forks is no cache input, so cached
// results stay shared; the heap below is one.
tasks.withType<Test>().configureEach {
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 4).coerceAtLeast(1)
    // Not Gradle's default 512 MB: the UI tests leave 260 to 350 MB in a JVM, and LongHistoryBackupTest
    // needs as much again when it runs after them. -PtestHeap sets another size.
    maxHeapSize = (findProperty("testHeap") ?: "1g").toString()
    // Robolectric keeps every environment the tests ask for until the JVM ends, about 30 MB of heap and 50 MB beside it
    // each: the whole suite in one JVM fills the heap. 60 classes ask for fewer than 20. No cache input either.
    forkEvery = 60
    refuseAHuddleServer()
    // TestHostTest reads the hosts the release build names.
    dependsOn("checkReleaseHuddleHost")
    inputs.file(layout.buildDirectory.file("reports/huddle-host-release.txt")).withPathSensitivity(PathSensitivity.NONE).withPropertyName("releaseHuddleHosts")
    // It reads and runs the scripts too: a change there runs it again.
    inputs.dir(rootProject.file("tools")).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("tools")
    // ProfileKeysTest reads :baselineprofile's sources: a change there runs the tests again instead of reusing a result.
    inputs.dir(rootProject.file("baselineprofile/src/main")).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("profileJourneys")
    // The tests that walk the source folders (LogPrivacyTest and more) read :shared's and :shared-ui's too: a change there runs them again.
    inputs.dir(rootProject.file("shared/src")).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("sharedSources")
    inputs.dir(rootProject.file("shared-ui/src")).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("sharedUiSources")
    // FileChaptersParityTest reads the device tests' books.
    inputs.dir("src/androidTest/assets/books").withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("bookFixtures")
    // LicencesTest reads the libraries the iPhone app is linked with, the static ones in its klibs, and its packages; AccessTest reads project.yml too.
    dependsOn(":shared-ui:iosLibraries")
    inputs.files(rootProject.file("shared-ui/build/ios-libraries.txt"), rootProject.file("shared-ui/build/ios-static-libraries.txt")).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("iosLibraries")
    inputs.files(rootProject.file("iosApp/project.yml"), rootProject.file("iosApp/Package.resolved"), rootProject.file("iosApp/KJBDebug.entitlements"), rootProject.file(".github/workflows/ios.yml")).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("iosProject")
    // ComposeStabilityTest reads it.
    inputs.file(rootProject.file("compose-stability.conf")).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("composeStability")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.datastore)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    // What KJB and the AI add-on share: the add-on's AIDL and wire types, the chip table, the downloader, the decoder.
    implementation(project(":ai-shared"))
    // What KJB and every add-on share: the trust both ways and the Downloads add-on's contract.
    implementation(project(":addon-shared"))
    // What KJB on Android and on iPhone share (shared/): models and logic moved out of :app, in the same packages.
    implementation(project(":shared"))
    // The screens KJB on Android and on iPhone share (shared-ui/).
    implementation(project(":shared-ui"))
    implementation(libs.androidx.work.runtime)
    // The sound analysis's models (sound/Sound.kt), on the CPU: the same ONNX Runtime the AI add-on runs.
    implementation(libs.onnxruntime.android)
    implementation(libs.coil.compose)
    // The Camp reactions' animated emoji (CampScreen.kt): AnimatedImageDecoder plays an animated WebP.
    implementation(libs.coil.gif)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.common)
    implementation(libs.media3.inspector)
    implementation(project(":taglib"))
    implementation(libs.glance.appwidget)
    implementation(libs.androidx.profileinstaller)
    // Huddle's live link to its server (huddle/HuddleSocket.kt).
    implementation(libs.okhttp)
    // Huddle's wake-ups (huddle/HuddlePush.kt).
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    // Playing on a TV (cast/GoogleTv.kt).
    implementation(libs.play.services.cast.framework)
    implementation(libs.androidx.mediarouter)
    // The rules that :baselineprofile records on the phone, saved in src/release/generated/baselineProfiles/.
    baselineProfile(project(":baselineprofile"))

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // plays.db's SQL on the laptop (stats/PlaysSqlTest.kt).
    testImplementation(libs.sqlite.jdbc)
    // huddle-server's /ws on the laptop (huddle/HuddleSocketTest.kt).
    testImplementation(libs.mockwebserver3)
    // The sound analysis's stand-in models on the laptop (sound/SoundTest.kt).
    testImplementation(libs.onnxruntime.jvm)
    // Screens drawn and touched on the laptop (ui/IndexStripLayoutTest.kt).
    testImplementation(libs.robolectric)
    // StringsParityTest reads :shared-ui's strings.
    testImplementation(libs.jetbrains.compose.components.resources)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)

    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.media3.test.utils)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    // Edge swipes for the back gesture, as the system sees them (BackSwipeDeviceTest).
    androidTestImplementation(libs.androidx.uiautomator)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
