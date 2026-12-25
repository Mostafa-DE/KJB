package app.lyrify.ui

import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.ResourceReader
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.getSystemResourceEnvironment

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

/**
 * Holds the read of :shared-ui's string [name] till what it gives completes, as when another thread is still at it, or
 * fails it when that completes with an error: the resources share one read of a string among all who ask for it. By
 * reflection, as they offer no reader of one's own to [org.jetbrains.compose.resources.getString].
 */
@OptIn(ExperimentalResourceApi::class)
internal fun holdWords(name: String): CompletableDeferred<Unit> {
    val gate = CompletableDeferred<Unit>()
    val library = "org.jetbrains.compose.resources"
    Class.forName("$library.ResourceCaches").run { getMethod("clear\$components_resources_library").invoke(getField("INSTANCE").get(null)) }
    val reader = Class.forName("$library.ResourceReaderKt").getMethod("getDefaultResourceReader").invoke(null) as ResourceReader
    val held = object : ResourceReader by reader {
        override suspend fun readPart(path: String, offset: Long, size: Long): ByteArray {
            gate.await()
            return reader.readPart(path, offset, size)
        }
    }
    val load = Class.forName("$library.StringResourcesKt").declaredMethods.single { it.name == "loadString" && it.parameterCount == 4 }.apply { isAccessible = true }
    val words = sharedResources<StringResource>("getAllStringResources").getValue(name)
    CoroutineScope(Dispatchers.Unconfined).launch { runCatching { suspendCoroutineUninterceptedOrReturn<Any?> { load.invoke(null, words, held, getSystemResourceEnvironment(), it) } } }
    return gate
}
