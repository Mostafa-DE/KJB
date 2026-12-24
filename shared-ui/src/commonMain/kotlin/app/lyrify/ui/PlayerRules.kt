@file:OptIn(ExperimentalObjCRefinement::class)

package app.lyrify.ui

import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/** Where the player's "⋯", its sleep chip and its lyrics panel lead: P2's extras (`PlayerExtrasUi`) and P3's lyrics. */
@HiddenFromObjC
enum class PlayerRoute {
    ADD_TO,
    SPEED,
    REPEAT_PART,
    BOOKMARK,
    BOOKMARKS,
    PLAY_ON,
    MAKE_TONE,
    CUT,
    SHARE,
    SHARE_LYRICS,
    SEND,
    SONG_INFO,
    SLEEP,
    SEARCH_LYRICS,
    LYRICS_TEXT,
    MOVE_TO_TRASH,
}
