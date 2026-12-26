package app.lyrify.huddle

import app.lyrify.settings.HuddleSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNot
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Where the iPhone's notification extension finds what it opens friends' messages with: one keychain item, written by
 * NotifyItem.swift, as the extension reads it; a stand-in in tests.
 */
fun interface NotifyKeys {
    /** [item] in place of the one before, null for none; false when it could not be written. */
    fun put(item: String?): Boolean
}

/**
 * Keeps [keys] as [states] and [settings] are, till cancelled: written at once and at each change of what the item holds,
 * tried again every [NOTIFY_AGAIN_MS] while it can't be. With no friend there is none, also none an earlier KJB left: iOS
 * keeps a keychain past an app's removal.
 */
internal suspend fun keepNotifyKeys(states: Flow<HuddleState>, settings: Flow<HuddleSettings>, keys: NotifyKeys, log: (String) -> Unit) {
    combine(states.filterNot { it.standIn }, settings, ::notifyItem).distinctUntilChanged().collectLatest { item ->
        while (!keys.put(item)) {
            log("huddle: the notifications' item not written")
            delay(NOTIFY_AGAIN_MS)
        }
    }
}

/** What the extension needs and nothing more, null with no friend. */
internal fun notifyItem(state: HuddleState, settings: HuddleSettings): String? = state.friends.takeIf { it.isNotEmpty() }?.let { friends ->
    JsonObject(
        mapOf(
            "openCamps" to JsonPrimitive(settings.openCamps),
            "asks" to JsonPrimitive(settings.askFirst),
            "friends" to JsonArray(
                friends.map { JsonObject(mapOf("box" to JsonPrimitive(it.inBox), "key" to JsonPrimitive(it.inKey), "name" to JsonPrimitive(it.shownName), "level" to JsonPrimitive(it.level))) },
            ),
        ),
    ).toString()
}

internal const val NOTIFY_AGAIN_MS: Long = 60_000
