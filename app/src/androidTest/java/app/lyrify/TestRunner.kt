package app.lyrify

import androidx.test.runner.AndroidJUnitRunner

/**
 * The device tests' runner: stops before KJB dev starts when the installed one names a Huddle server (app/build.gradle.kts).
 * Read by reflection: BuildConfig's constants are copied into the test APK, which may be from another build.
 */
class TestRunner : AndroidJUnitRunner() {
    init {
        val hosts = listOf("HUDDLE_HOST", "HUDDLE_DOMAIN").map { BuildConfig::class.java.getField(it).get(null) }
        check(hosts.all { it == "huddle.invalid" }) { "the installed KJB dev names $hosts: install one built without -PhuddleHost" }
    }
}
