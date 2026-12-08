package app.lyrify.library

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * SongRef's JSON byte for byte, as KJB writes it today (lyrify-bench handoff/ios/design.md 4.2, T-A1-2), pinned before
 * Song.kt moves into :shared: playlists store their songs this way (library/Playlists.kt), and Edit tags its saved form
 * (ui/EditTagsScreen.kt).
 */
class SongSerializationTest {
    @Test
    fun `a song is stored as its path and MediaStore id, the id only when known`() {
        assertEquals(STORED, Json.encodeToString(SongRef.serializer(), SongRef(WREN, 11)))
        assertEquals(STORED_WITHOUT_ID, Json.encodeToString(SongRef.serializer(), SongRef(WREN)))
        assertEquals("[$STORED,$STORED_WITHOUT_ID]", Json.encodeToString(ListSerializer(SongRef.serializer()), listOf(SongRef(WREN, 11), SongRef(WREN))))
    }

    @Test
    fun `a stored song reads back, a field this version does not know left out`() {
        assertEquals(SongRef(WREN, 11), Json.decodeFromString(SongRef.serializer(), STORED))
        assertEquals(SongRef(WREN), Json.decodeFromString(SongRef.serializer(), STORED_WITHOUT_ID))
        assertEquals(SongRef(WREN), Json { ignoreUnknownKeys = true }.decodeFromString(SongRef.serializer(), """{"path":"$WREN","rating":5}"""))
    }

    private companion object {
        const val WREN = "/storage/emulated/0/Music/Auk/01 Wren.flac"
        const val STORED = """{"path":"$WREN","mediaStoreId":11}"""
        const val STORED_WITHOUT_ID = """{"path":"$WREN"}"""
    }
}
