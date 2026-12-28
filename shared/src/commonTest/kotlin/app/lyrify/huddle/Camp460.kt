package app.lyrify.huddle

import app.lyrify.backup.JsonFields.flag
import app.lyrify.backup.JsonFields.int
import app.lyrify.backup.JsonFields.jsonObject
import app.lyrify.backup.JsonFields.long
import app.lyrify.backup.JsonFields.text
import app.lyrify.huddle.Messages.CAMP_BYES
import app.lyrify.huddle.Messages.CAMP_CLOSERS
import app.lyrify.huddle.Messages.CAMP_CUES
import app.lyrify.huddle.Messages.CAMP_CUES_MAX
import app.lyrify.huddle.Messages.CAMP_GONE_MAX
import app.lyrify.huddle.Messages.CAMP_HEARTS
import app.lyrify.huddle.Messages.CAMP_MEMBERS_MAX
import app.lyrify.huddle.Messages.CAMP_NEXT_MAX
import app.lyrify.huddle.Messages.CAMP_NOTE_MAX
import app.lyrify.huddle.Messages.CAMP_REACTIONS
import app.lyrify.huddle.Messages.CAMP_REACTIONS_MAX
import app.lyrify.huddle.Messages.CAMP_REACTIONS_RETIRED
import app.lyrify.huddle.Messages.TEXT_MAX
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * KJB 4.6.0's reader of a Camp's state, as the phones friends run have it: copied verbatim from
 * `git show v4.6.0:shared/src/commonMain/kotlin/app/lyrify/huddle/Cards.kt` (its Messages.decode at lines 589-597, its
 * CAMP branch at lines 630-690, the helpers and keys it calls at the lines named beside each), every other kind left out.
 * The limits, Invites.SELF, Invites.cleanName, clip and JsonFields it uses are today's, unchanged since v4.6.0. The
 * iPhone's first test build (80d820892) reads a state with these same lines. For the who-moved tests: a new host's state
 * read by a member on either.
 */
object Camp460 {
    fun decode(bytes: ByteArray): Message? {
        var end = bytes.size
        while (end > 0 && bytes[end - 1] == ZERO) end--
        if (end == 0 || bytes[end - 1] != END) return null
        val root = jsonObject(bytes.decodeToString(0, end - 1)) ?: return null
        if (root.int(FORMAT_KEY) != FORMAT) return null
        val id = root.text(ID_KEY) ?: return null
        val at = root.long(TIME_KEY) ?: return null
        return when (root.text(KIND_KEY)) {
            CAMP -> {
                val camp = root[CAMP_KEY] as? JsonObject ?: return null
                Message.CampState(
                    id, at,
                    // No Camp, no place or no clock: not a state this KJB can follow.
                    campId = camp.text(CAMP_ID_KEY)?.takeIf(RANDOM_ID::matches) ?: return null,
                    seq = camp.long(SEQ_KEY)?.takeIf { it >= 0 } ?: return null,
                    serverMs = camp.long(SERVER_MS_KEY) ?: return null,
                    positionMs = camp.long(POSITION_KEY)?.takeIf { it >= 0 } ?: return null,
                    playing = camp.flag(PLAYING_KEY) ?: return null,
                    song = (camp[SONG_KEY] as? JsonObject)?.let(::songOf),
                    hash = camp.text(HASH_KEY)?.takeIf(HASH::matches),
                    fileId = camp.text(FILE_ID_KEY)?.takeIf(RANDOM_ID::matches),
                    by = camp.text(SELF_KEY)?.takeIf(Invites.SELF::matches),
                    favourite = camp.flag(FAVOURITE_KEY) == true,
                    next = (camp[NEXT_KEY] as? JsonArray)?.mapNotNull { campSongOf(it) }?.take(CAMP_NEXT_MAX).orEmpty(),
                    // Who controls as a newer KJB tells it: only the host, as far as this one knows.
                    control = CampControl.entries.firstOrNull { it.name.lowercase() == camp.text(CONTROL_KEY) } ?: CampControl.HOST,
                    membersAdd = camp.flag(MEMBERS_ADD_KEY) == true,
                    membersInvite = camp.flag(MEMBERS_INVITE_KEY) == true,
                    autoSend = camp.flag(AUTO_SEND_KEY) ?: true,
                    membersKeep = camp.flag(MEMBERS_KEEP_KEY) ?: true,
                    // A member in a state a newer KJB tells is left out.
                    members = (camp[MEMBERS_KEY] as? JsonArray)?.mapNotNull { element ->
                        val member = element as? JsonObject ?: return@mapNotNull null
                        val state = CampMemberState.entries.firstOrNull { it.name.lowercase() == member.text(STATE_KEY) } ?: return@mapNotNull null
                        member.text(NAME_KEY)?.let(Invites::cleanName)?.let {
                            CampMember(it, state, member.text(SELF_KEY)?.takeIf(Invites.SELF::matches), getting = member.flag(GETTING_KEY) == true, controls = member.flag(CONTROLS_KEY) == true, drink = member.flag(DRINK_KEY) == true, lost = member.flag(LOST_KEY) == true, meets = member.flag(MEETS_KEY) == true)
                        }
                    }?.take(CAMP_MEMBERS_MAX).orEmpty(),
                    ended = camp.flag(ENDED_KEY) == true,
                    // Who can join as a newer KJB tells it: those its host invites, as far as this one knows.
                    join = CampJoin.entries.firstOrNull { it.name.lowercase() == camp.text(JOIN_KEY) } ?: CampJoin.INVITE,
                    reactions = reactionsOf(camp[REACTIONS_KEY]),
                    startMs = camp.long(START_KEY),
                    c = camp.long(ENTRY_KEY)?.takeIf { it >= 1 },
                    cn = camp.long(START_N_KEY)?.takeIf { it >= 0 },
                    rev = camp.long(REV_KEY)?.takeIf { it >= 0 },
                    // An outcome a newer KJB tells reads as no answer: the member keeps its guess rule from before.
                    k = (camp[ANSWER_KEY] as? JsonObject)?.let { answer ->
                        val t = answer.long(TAP_KEY)?.takeIf { it >= 1 } ?: return@let null
                        Timeline.Outcome.entries.firstOrNull { it.name.lowercase() == answer.text(STATE_KEY) }?.let { Timeline.Answer(t, it) }
                    },
                    dedication = dedicationOf(camp[DEDICATION_KEY]),
                    cues = cuesOf(camp[CUES_KEY]),
                    gone = (camp[GONE_KEY] as? JsonArray)?.mapNotNull { element ->
                        val gone = element as? JsonObject ?: return@mapNotNull null
                        CampGone(gone.text(SELF_KEY)?.takeIf(Invites.SELF::matches) ?: return@mapNotNull null, gone.text(GONE_BYE_KEY)?.takeIf { it in CAMP_BYES }, gone.long(SERVER_MS_KEY) ?: return@mapNotNull null)
                    }?.takeLast(CAMP_GONE_MAX).orEmpty(),
                    closing = camp.text(CLOSING_KEY)?.takeIf { it in CAMP_CLOSERS },
                    // An answer a newer KJB tells reads as none: the member's suggestion waits on.
                    suggestAnswer = (camp[SUGGEST_ANSWER_KEY] as? JsonObject)?.let { answer ->
                        val added = when (answer.text(ANSWERED_KEY)) {
                            ADDED -> true
                            NOT_NOW -> false
                            else -> return@let null
                        }
                        CampSuggestAnswer(answer.text(ID_KEY)?.takeIf(RANDOM_ID::matches) ?: return@let null, added)
                    },
                )
            }
            else -> null
        }
    }

    // v4.6.0 lines 1010-1012
    private fun dedicationOf(json: JsonElement?): CampDedication? = (json as? JsonObject)?.let { dedication ->
        CampDedication(dedication.text(TO_KEY)?.takeIf(Invites.SELF::matches) ?: return null, campNote(dedication.text(NOTE_KEY)))
    }

    // v4.6.0 lines 1015-1015
    fun campNote(note: String?): String? = note?.let { clip(shown(it), CAMP_NOTE_MAX) }

    // v4.6.0 lines 1024-1032
    private fun cuesOf(json: JsonElement?): List<CampCue> = (json as? JsonArray)?.mapNotNull { element ->
        val cue = element as? JsonObject ?: return@mapNotNull null
        CampCue(
            cue.text(ID_KEY)?.takeIf(RANDOM_ID::matches) ?: return@mapNotNull null,
            cue.text(CODE_KEY)?.takeIf { it in CAMP_CUES } ?: return@mapNotNull null,
            cue.long(SERVER_MS_KEY) ?: return@mapNotNull null,
            cue.text(SELF_KEY)?.takeIf(Invites.SELF::matches),
        )
    }?.takeLast(CAMP_CUES_MAX).orEmpty()

    // v4.6.0 lines 1035-1039
    private fun campSongOf(json: JsonElement): CampSong? {
        val next = json as? JsonObject ?: return null
        val song = (next[SONG_KEY] as? JsonObject)?.let(::songOf) ?: return null
        return next.text(HASH_KEY)?.takeIf(HASH::matches)?.let { CampSong(song, it, next.text(SELF_KEY)?.takeIf(Invites.SELF::matches), next.flag(FAVOURITE_KEY) == true, next.long(ENTRY_KEY)?.takeIf { id -> id >= 1 }, dedicationOf(next[DEDICATION_KEY])) }
    }

    // v4.6.0 lines 1041-1046
    private fun songOf(json: JsonObject): CardSong? = CardSong(
        json.text(TITLE_KEY)?.let { clip(shown(it), TEXT_MAX).orEmpty() } ?: return null,
        json.text(ARTIST_KEY)?.let { clip(shown(it), TEXT_MAX) },
        json.text(ALBUM_KEY)?.let { clip(shown(it), TEXT_MAX) },
        json.long(LENGTH_KEY)?.takeIf { it >= 0 } ?: return null,
    )

    // v4.6.0 lines 1055-1063
    private fun reactionsOf(json: JsonElement?): List<CampReaction> = (json as? JsonArray)?.mapNotNull { element ->
        val reaction = element as? JsonObject ?: return@mapNotNull null
        CampReaction(
            reaction.text(ID_KEY)?.takeIf(RANDOM_ID::matches) ?: return@mapNotNull null,
            reaction.text(EMOJI_KEY)?.takeIf { it in CAMP_REACTIONS || it in CAMP_REACTIONS_RETIRED || it in CAMP_HEARTS } ?: return@mapNotNull null,
            reaction.long(SERVER_MS_KEY) ?: return@mapNotNull null,
            reaction.text(SELF_KEY)?.takeIf(Invites.SELF::matches),
        )
    }?.takeLast(CAMP_REACTIONS_MAX).orEmpty()

    // v4.6.0 lines 1069-1069
    private fun shown(text: String): String = text.filterNot { it.isISOControl() || it in REORDERING }

    private const val FORMAT_KEY = "v" // v4.6.0 line 1120
    private const val FORMAT: Int = 1 // v4.6.0 line 1119
    private const val ID_KEY = "i" // v4.6.0 line 1121
    private const val TIME_KEY = "t" // v4.6.0 line 1122
    private const val KIND_KEY = "k" // v4.6.0 line 1123
    private const val CAMP = "camp" // v4.6.0 line 1230
    private const val CAMP_KEY = "q" // v4.6.0 line 1144
    private const val CAMP_ID_KEY = "c" // v4.6.0 line 1145
    private const val SEQ_KEY = "o" // v4.6.0 line 1146
    private const val SERVER_MS_KEY = "r" // v4.6.0 line 1147
    private const val POSITION_KEY = "p" // v4.6.0 line 1131
    private const val PLAYING_KEY = "b" // v4.6.0 line 1152
    private const val SONG_KEY = "s" // v4.6.0 line 1125
    private const val HASH_KEY = "h" // v4.6.0 line 1153
    private const val FILE_ID_KEY = "g" // v4.6.0 line 1154
    private const val SELF_KEY = "w" // v4.6.0 line 1140
    private const val FAVOURITE_KEY = "f" // v4.6.0 line 1128
    private const val NEXT_KEY = "n" // v4.6.0 line 1155
    private const val CONTROL_KEY = "y" // v4.6.0 line 1156
    private const val MEMBERS_ADD_KEY = "d" // v4.6.0 line 1158
    private const val MEMBERS_INVITE_KEY = "mi" // v4.6.0 line 1194
    private const val AUTO_SEND_KEY = "u" // v4.6.0 line 1159
    private const val MEMBERS_KEEP_KEY = "k" // v4.6.0 line 1160
    private const val MEMBERS_KEY = "m" // v4.6.0 line 1161
    private const val STATE_KEY = "e" // v4.6.0 line 1130
    private const val NAME_KEY = "n" // v4.6.0 line 1126
    private const val GETTING_KEY = "o" // v4.6.0 line 1162
    private const val CONTROLS_KEY = "c" // v4.6.0 line 1163
    private const val DRINK_KEY = "dk" // v4.6.0 line 1189
    private const val LOST_KEY = "lc" // v4.6.0 line 1190
    private const val MEETS_KEY = "mt" // v4.6.0 line 1198
    private const val ENDED_KEY = "z" // v4.6.0 line 1164
    private const val JOIN_KEY = "j" // v4.6.0 line 1165
    private const val REACTIONS_KEY = "x" // v4.6.0 line 1166
    private const val START_KEY = "st" // v4.6.0 line 1150
    private const val ENTRY_KEY = "i" // v4.6.0 line 1172
    private const val START_N_KEY = "cn" // v4.6.0 line 1173
    private const val REV_KEY = "rv" // v4.6.0 line 1174
    private const val ANSWER_KEY = "ka" // v4.6.0 line 1175
    private const val TAP_KEY = "t" // v4.6.0 line 1176
    private const val DEDICATION_KEY = "dd" // v4.6.0 line 1182
    private const val CUES_KEY = "xs" // v4.6.0 line 1183
    private const val GONE_KEY = "gn" // v4.6.0 line 1184
    private const val GONE_BYE_KEY = "b" // v4.6.0 line 1201
    private const val CLOSING_KEY = "cl" // v4.6.0 line 1185
    private const val SUGGEST_ANSWER_KEY = "sa" // v4.6.0 line 1186
    private const val ANSWERED_KEY = "o" // v4.6.0 line 1202
    private const val ADDED = "added" // v4.6.0 line 1203
    private const val NOT_NOW = "not_now" // v4.6.0 line 1204
    private const val TO_KEY = "t" // v4.6.0 line 1199
    private const val NOTE_KEY = "m" // v4.6.0 line 1127
    private const val CODE_KEY = "c" // v4.6.0 line 1200
    private const val EMOJI_KEY = "e" // v4.6.0 line 1167
    private const val TITLE_KEY = "t" // v4.6.0 line 1220
    private const val ARTIST_KEY = "a" // v4.6.0 line 1221
    private const val ALBUM_KEY = "l" // v4.6.0 line 1222
    private const val LENGTH_KEY = "d" // v4.6.0 line 1223
    private const val REORDERING = "\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069" // v4.6.0 line 1224
    private val RANDOM_ID = Regex("[A-Za-z0-9_-]{22}") // v4.6.0 line 1099
    private val HASH = Regex("[A-Za-z0-9:._-]{1,128}") // v4.6.0 line 1105
    private const val END: Byte = 0x80.toByte() // v4.6.0 line 1117
    private const val ZERO: Byte = 0 // v4.6.0 line 1118
}
