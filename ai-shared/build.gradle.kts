// What KJB (:app) and its AI add-on (:ai-addon) both compile: the add-on's AIDL contract and its JSON wire types, the
// AI's result types, the chip table, the verified downloader (the models in the add-on, the add-on's own APK in KJB), and
// the audio decoder both use (Tones in KJB, the AI in the add-on), and the FFT and mel bands (Whisper's in
// the add-on, Keep this mood's sound analysis in KJB), and wav2vec2's CTC model (the add-on's lyrics timing, KJB's
// read-along) on a session each app opens on its own ONNX Runtime.
plugins {
    id("com.android.library")
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "app.lyrify.ai.shared"
    compileSdk = 37

    defaultConfig {
        minSdk = 30
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        aidl = true
    }
}

// As :app: test classes spread over a quarter of the cores, and what they read as files declared.
@Suppress("UNCHECKED_CAST")
val testReads = (rootProject.extra["testReads"] as Map<String, Map<String, FileCollection>>)[path].orEmpty()
tasks.withType<Test>().configureEach {
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 4).coerceAtLeast(1)
    testReads.forEach { (read, files) -> inputs.files(files).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("reads.$read") }
}

dependencies {
    // :shared's LRC format, which AiResult shows (LrcProblem) and the add-on writes with: api, so the add-on reaches it.
    api(project(":shared"))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    // CtcModel's wav2vec2 session: the add-on and KJB each open it on their own Ort, both at this version.
    implementation(libs.onnxruntime.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
