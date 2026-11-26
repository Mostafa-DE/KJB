package app.lyrify.ui

import app.lyrify.huddle.CampInvite
import app.lyrify.huddle.CampView
import app.lyrify.huddle.CardSong
import app.lyrify.huddle.Friend
import app.lyrify.huddle.HuddleState
import app.lyrify.player.QueueSource

fun campPlayer(view: CampView): Boolean = false

fun campRejoin(view: CampView): Boolean = false

sealed interface CampSync {
    data class Live(val listening: Int) : CampSync

    data object InSync : CampSync

    data object Joining : CampSync

    data object PausedHere : CampSync

    data object PausedForEveryone : CampSync

    data object Waiting : CampSync

    data object Weak : CampSync

    data object Getting : CampSync

    data object Filling : CampSync
}

fun campSync(view: CampView, missing: Boolean): CampSync = CampSync.InSync

data class CampFace(val name: String, val key: String, val you: Boolean, val host: Boolean, val away: Boolean)

fun campFaces(view: CampView, huddle: HuddleState): List<CampFace> = emptyList()

enum class CampTap { PLAYER, CAMP, ASK }

fun campTap(view: CampView): CampTap = CampTap.PLAYER

sealed interface CampCard {
    data class Invited(val invite: CampInvite, val again: Boolean) : CampCard

    data class Hosting(val song: CardSong?, val listening: Int) : CampCard

    data class In(val hostName: String, val song: CardSong?) : CampCard
}

fun campCard(view: CampView, now: Long): CampCard? = null

fun campHeirs(view: CampView, huddle: HuddleState): List<Friend> = emptyList()

fun campFriends(huddle: HuddleState): Pair<List<Friend>, List<Friend>> = emptyList<Friend>() to emptyList()

fun campInvited(able: List<Friend>): Set<String> = emptySet()

enum class CampPick { ADD, NOW, JUST_ME }

fun campPicks(view: CampView): List<CampPick> = emptyList()

fun campAsks(view: CampView, source: QueueSource): Boolean = false
