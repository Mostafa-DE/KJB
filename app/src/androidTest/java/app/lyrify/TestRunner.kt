package app.lyrify

import androidx.test.runner.AndroidJUnitRunner

/** The device tests' runner: stops before KJB dev starts when its build names a Huddle server (app/build.gradle.kts). */
class TestRunner : AndroidJUnitRunner() {
    init {
        val hosts = setOf(BuildConfig.HUDDLE_HOST, BuildConfig.HUDDLE_DOMAIN)
        check(hosts == setOf("huddle.invalid")) { "a test build names $hosts" }
    }
}
