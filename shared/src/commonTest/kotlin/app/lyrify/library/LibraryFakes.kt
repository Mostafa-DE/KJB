package app.lyrify.library

// :app's LibraryFakes' VOLUME and song, for the tests that moved to commonTest (:app's tests keep their copy).

/** The phone's main volume, as MediaStore's paths start. */
const val VOLUME: String = "/storage/emulated/0/"

/**
 * A made-up song at [relativePath] on [VOLUME] ("Music/Harbour Glass/01 Paper Lantern.mp3"); its folder is the path's,
 * and its title the file's name unless given.
 */
fun song(
    relativePath: String,
    title: String = relativePath.substringAfterLast('/').substringBeforeLast('.'),
    artist: String? = "Kit Calloway",
    album: String? = null,
    albumArtist: String? = null,
    durationMs: Long = 200_000,
    track: Int? = null,
    disc: Int? = null,
    year: Int? = null,
    genre: String? = null,
    addedAt: Long? = null,
    id: Long? = null,
    albumId: Long? = null,
    isAudiobook: Boolean = false,
    isPodcast: Boolean = false,
): Song = Song(
    ref = SongRef(VOLUME + relativePath, id),
    title = title,
    artist = artist,
    album = album,
    albumArtist = albumArtist,
    durationMs = durationMs,
    track = track,
    disc = disc,
    year = year,
    genre = genre,
    folder = relativePath.substringBeforeLast('/', missingDelimiterValue = "") + "/",
    addedAt = addedAt,
    modifiedAt = addedAt,
    sizeBytes = 4_000_000,
    mimeType = "audio/mpeg",
    albumId = albumId,
    isAudiobook = isAudiobook,
    isPodcast = isPodcast,
)
