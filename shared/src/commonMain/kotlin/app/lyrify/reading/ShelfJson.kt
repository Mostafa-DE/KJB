package app.lyrify.reading

/** Shelf rows as JSON (S7). Stub until the codec is written. */
object ShelfJson {
    class Cover(val coverSha: String, val bytes: ByteArray)

    class Part(val shelf: Shelf, val covers: List<Cover>)

    fun encode(shelf: Shelf, covers: List<Cover> = emptyList()): String = "{}"

    fun parts(shelf: Shelf, covers: List<Cover>, partBytes: Int): List<String> = listOf(encode(shelf, covers))

    fun decode(text: String): Part? = Part(Shelf(), emptyList())
}
