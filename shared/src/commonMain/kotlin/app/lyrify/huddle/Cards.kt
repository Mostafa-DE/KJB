@file:kotlin.jvm.JvmName("CardsShared")

package app.lyrify.huddle

/** Who controls a Camp's player (spec 2.2): only its host, or every member. */
enum class CampControl { HOST, EVERYONE }

/**
 * Who joins a Camp (4.3, cm1): only the friends its host invites ([INVITE], every Camp before 4.3), any friend whose KJB
 * can join once the host lets them in ([ASK]), or any of them at once ([FREE]).
 */
enum class CampJoin { INVITE, ASK, FREE }

/**
 * A Camp's reactions, the only ones sent, and shown with Messages.CAMP_REACTIONS_RETIRED (4.3, rx1): a heart, fire,
 * laughing, wow, clapping and rock on; then (4.4, rx2) a pig face, a pig, angry, a guitar, dancing, loudly crying, a
 * tear, a drum (rp1, the owner: brighter than the music notes first in its place), mind blown, heart hands, sleepy and
 * cool. 4.3's six stay first: a 4.3 phone reads only those and leaves the others out (reactionsOf), so a friend on 4.3
 * just never sees the new ones.
 */
val CAMP_REACTION_EMOJIS: List<String> = listOf(
    "\u2764\uFE0F", "\uD83D\uDD25", "\uD83D\uDE02", "\uD83D\uDE2E", "\uD83D\uDC4F", "\uD83E\uDD18",
    "\uD83D\uDC37", "\uD83D\uDC16", "\uD83D\uDE21", "\uD83C\uDFB8", "\uD83D\uDC83", "\uD83D\uDE2D", "\uD83D\uDE22", "\uD83E\uDD41",
    "\uD83E\uDD2F", "\uD83E\uDEF6", "\uD83D\uDE34", "\uD83D\uDE0E",
)

/** The heart row (4.5, social), apart from [CAMP_REACTION_EMOJIS] so no place there moves; sent only while campSocial, and a KJB before reads them as none. */
val CAMP_HEART_EMOJIS: List<String> = listOf("\uD83D\uDE0D", "\uD83E\uDD70", "\uD83D\uDC9C", "\uD83D\uDDA4", "\uD83D\uDC94", "\uD83E\uDD79")
