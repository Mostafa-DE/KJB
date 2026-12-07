package app.lyrify.library

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * SongRef's JSON byte for byte, as :app wrote it before Song.kt moved here (lyrify-bench handoff/ios/design.md 4.2,
 * T-A1-2): the screens keep songs this way in their saved state (ui/Nav.kt, ui/SongActions.kt, ui/EditTagsScreen.kt).
 */
class SongSerializationTest {
    @Test
    fun `a song is stored as its path and MediaStore id, the id only when known`() {
        assertEquals(STORED, Json.encodeToString(SongRef.serializer(), SongRef(LANTERN, 11)))
        assertEquals(STORED_WITHOUT_ID, Json.encodeToString(SongRef.serializer(), SongRef(LANTERN)))
        assertEquals("[$STORED,$STORED_WITHOUT_ID]", Json.encodeToString(ListSerializer(SongRef.serializer()), listOf(SongRef(LANTERN, 11), SongRef(LANTERN))))
    }

    @Test
    fun `a stored song reads back, a field this version does not know left out`() {
        assertEquals(SongRef(LANTERN, 11), Json.decodeFromString(SongRef.serializer(), STORED))
        assertEquals(SongRef(LANTERN), Json.decodeFromString(SongRef.serializer(), STORED_WITHOUT_ID))
        assertEquals(SongRef(LANTERN), Json { ignoreUnknownKeys = true }.decodeFromString(SongRef.serializer(), """{"path":"$LANTERN","rating":5}"""))
    }

    private companion object {
        const val LANTERN = "/storage/emulated/0/Music/Harbour Glass/01 Paper Lantern.flac"
        const val STORED = """{"path":"$LANTERN","mediaStoreId":11}"""
        const val STORED_WITHOUT_ID = """{"path":"$LANTERN"}"""
    }
}
