package app.lyrify.ui

import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString

/** :shared-ui's resources by name, from its collector [getter]: its Res is internal, so they are read by reflection. */
internal inline fun <reified T> sharedResources(getter: String): Map<String, T> {
    val res = Class.forName("app.lyrify.sharedui.Res")
    val all = Class.forName("app.lyrify.sharedui.ActualResourceCollectorsKt").getMethod(getter, res).invoke(null, res.getField("INSTANCE").get(null))
    check(all is Map<*, *>) { getter }
    return all.entries.associate { (name, resource) ->
        check(name is String && resource is T) { "$getter: $name" }
        name to resource
    }
}

/** The words of :shared-ui's string [name] in the test's language, filled with [args], as its screens read them. */
internal fun sharedWords(name: String, vararg args: Any): String = runBlocking { getString(sharedResources<StringResource>("getAllStringResources").getValue(name), *args) }

/** The words of :shared-ui's [words] in the test's language, filled with [args], as its screens read them. */
internal fun sharedWords(words: StringResource, vararg args: Any): String = runBlocking { getString(words, *args) }

/** The words of :shared-ui's plural [name] for [count] in the test's language, filled with [args], as its screens read them. */
internal fun sharedPlural(name: String, count: Int, vararg args: Any): String =
    runBlocking { getPluralString(sharedResources<PluralStringResource>("getAllPluralStringResources").getValue(name), count, *args) }
