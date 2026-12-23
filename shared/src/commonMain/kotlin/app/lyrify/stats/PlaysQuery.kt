@file:kotlin.jvm.JvmName("PlaysQueryShared")

package app.lyrify.stats

import app.lyrify.library.SongRef

/** One song's plays: how many, the last one (wall-clock millis), and how long it was heard in all. */
data class SongPlays(val song: SongRef, val count: Int, val lastPlayedAt: Long?, val heardMs: Long)

/** A friend ([id]) by the [name] you see them by, [past] once they left. */
data class FriendName(val id: String, val name: String, val past: Boolean)
