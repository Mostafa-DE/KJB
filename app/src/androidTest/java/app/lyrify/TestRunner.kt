package app.lyrify

import androidx.test.runner.AndroidJUnitRunner

/** The device tests' runner: stops before KJB dev starts when its build names a Huddle server (app/build.gradle.kts). */
class TestRunner : AndroidJUnitRunner() {
    init {
        check(BuildConfig.HUDDLE_HOST == "huddle.invalid") { "a test build names ${BuildConfig.HUDDLE_HOST}" }
    }
}
