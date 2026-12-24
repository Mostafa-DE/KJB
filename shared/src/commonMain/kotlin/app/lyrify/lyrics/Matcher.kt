@file:kotlin.jvm.JvmName("MatcherShared")

package app.lyrify.lyrics

import kotlinx.serialization.Serializable

/**
 * A record LRCLIB may have for a song, offered for the user to check (`Candidates` in :app). Only what tells records apart:
 * never their lyrics. [duration] is in seconds; [synced] is false for plain lyrics only. [differingLines]: how many lines
 * tell its lyrics from those of a card above that has most of them (`Candidates.differingLines` in :app); null for none.
 */
@Serializable
data class Candidate(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String? = null,
    val duration: Double,
    val synced: Boolean,
    val differingLines: Int? = null,
)
