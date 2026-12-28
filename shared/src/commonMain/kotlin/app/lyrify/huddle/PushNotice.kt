package app.lyrify.huddle

/**
 * A notification a friend's message brings while KJB is not in front (Android's HuddlePush), built from the opened, sealed
 * message only: the wake-up that made KJB read it carries nothing.
 */
sealed interface PushNotice {
    /** "<name> started a Camp. Join?" with Join and Not now (item 108): the friend [friendId]'s Camp [campId], playing [song]. */
    data class CampStarted(val friendId: String, val name: String, val campId: String, val song: CardSong) : PushNotice

    /**
     * "<name> asks for <title> again" (spec 3.4): the friend [friendId]'s song file expired before they had it, and they
     * ask for [song] again (a RESEND); or, [copy], "<name> wants your copy of <title>" (item 140, a WANT kept for you to
     * choose), with Send and Not now (fx13). Its tap opens what you and they sent each other.
     */
    data class SongAsked(val friendId: String, val name: String, val song: CardSong, val copy: Boolean = false) : PushNotice

    /** "<name> sent you a song" (an album, a playlist; item 92): the card [cardId] from the friend [friendId]. */
    data class CardSent(val friendId: String, val name: String, val cardId: String, val card: Card) : PushNotice
}

/** How long a Camp's invite shows at most (spec 5): its notification, also the iPhone's (Inbox.swift), and its card on Library. */
const val INVITE_SHOWN_MS: Long = 6 * 60 * 60 * 1000L

/**
 * What [message] from [friend] brings while KJB is not in front; null for one that needs nothing of you.
 *
 * - A WANT only when the song files kept it for you to choose ([asks], [SongFiles.asks]: with "Song requests from friends"
 *   on Ask me, or a copy, or a "not here", that could not go now); one answered at once, with the song or with a "not
 *   here", needs nothing of you.
 */
suspend fun noticeOf(friend: Friend, message: Message, asks: () -> List<ResendAsk>, openCamps: suspend () -> Boolean): PushNotice? = when {
    // A Camp's song file is the Camp's to fetch (Camp.kt), not a song sent to you.
    message is Message.Share && message.card.file?.campId == null -> PushNotice.CardSent(friend.id, friend.shownName, message.id, message.card)
    // An open Camp's invite (to every friend, cm1) only with "Friends' open Camps" on; it shows in KJB anyway. None
    // from a host on a KJB before 4.4, whose Camp this phone cannot join (ss1): its card says "Needs KJB 4.4".
    message is Message.CampSignal && message.type == CampSignalType.INVITE -> message.campId?.let { campId ->
        message.song?.takeIf { friend.level >= Messages.CAMP_LEVEL && (message.join == CampJoin.INVITE || openCamps()) }?.let { PushNotice.CampStarted(friend.id, friend.shownName, campId, it) }
    }
    message is Message.CampSignal && message.type == CampSignalType.RESEND -> message.song?.let { PushNotice.SongAsked(friend.id, friend.shownName, it) }
    // A need it (u6) names its file: it answers a card on request, never an ask (council).
    message is Message.CampSignal && message.type == CampSignalType.WANT && message.fileId == null ->
        message.song?.takeIf { song -> asks().any { it.friendId == friend.id && it.fileId == null && it.song == song } }?.let { PushNotice.SongAsked(friend.id, friend.shownName, it, copy = true) }
    else -> null
}
