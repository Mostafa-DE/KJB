@file:kotlin.jvm.JvmName("BackupBundleShared")

package app.lyrify.backup

/** How much a backup may hold once unpacked; reading stops as soon as one is passed, so a zip bomb costs little. */
data class ZipLimits(
    /** One entry, unpacked; one part of a section, unpacked from its gzip too. */
    val entryBytes: Long = 32L * 1024 * 1024,
    /** Every entry together, unpacked, also those not read. */
    val totalBytes: Long = 96L * 1024 * 1024,
    val entries: Int = 64,
    /** The parts after a section's first (BackupBundle.PART_BYTES), of every section in parts together, unpacked from their gzip: some 850,000 plays. */
    val partsBytes: Long = 256L * 1024 * 1024,
)

/**
 * A song a backup names, as the library had it when the backup was made, so another phone can find it ([SongMatcher]):
 * its path below the storage root ([relativePath], "Music/Rips/01 Song.mp3"), then its tags, length and size. Backups
 * from before 3.0's complete backup have neither [relativePath] nor [sizeBytes].
 */
data class BackupSong(
    val path: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val durationMs: Long,
    val relativePath: String? = null,
    val sizeBytes: Long? = null,
)
