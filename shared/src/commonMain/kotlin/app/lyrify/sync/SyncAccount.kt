package app.lyrify.sync

import app.lyrify.SecureRandom

/** The keys sync keeps for an account, wrapped at rest (4.1): [records] seals every item and the head, [items] makes item ids, [head] the head's digest. */
class SyncKeys(val records: ByteArray, val items: ByteArray, val head: ByteArray)

/** What a recovery code makes (4.1): the account's [handle], [auth] for the one call that asked for the code (never kept, R14), and the [keys]. */
class SyncSecrets(val handle: ByteArray, val auth: ByteArray, val keys: SyncKeys)

object SyncAccount {
    const val CODE_WORDS: Int = 8

    val WORDS: List<String> = emptyList()

    fun draw(random: SecureRandom): String = ""

    fun normalized(typed: String): String? = typed

    fun derive(typed: String, rounds: Int = 1): SyncSecrets? = SyncSecrets(ByteArray(16), ByteArray(32), SyncKeys(ByteArray(32), ByteArray(32), ByteArray(32)))
}
