@file:kotlin.jvm.JvmName("OutputRoutesShared")

package app.lyrify.audio

/**
 * The kinds of output an equalizer profile belongs to; [TV] is only where a play was heard, as the phone's sound doesn't go
 * there. Only Bluetooth outputs are told apart, by their name.
 */
enum class OutputKind { SPEAKER, WIRED, USB, BLUETOOTH, CAR, TV, OTHER }

/**
 * The output a profile belongs to: its kind, plus the device name for Bluetooth ("Galaxy Buds"), never its address.
 * A Bluetooth output whose name the phone hides is plain Bluetooth: they then share one profile.
 */
data class OutputKey(val kind: OutputKind, val name: String? = null) {
    init {
        require(name == null || (kind == OutputKind.BLUETOOTH && name.isNotBlank() && name == name.trim())) { "only Bluetooth outputs are named" }
    }

    /** The stored form, `eq-profiles.json`'s key: "speaker", "bluetooth", "bluetooth:Galaxy Buds". */
    val id: String get() = kind.name.lowercase() + (name?.let { "$NAME_MARK$it" } ?: "")

    companion object {
        val SPEAKER: OutputKey = OutputKey(OutputKind.SPEAKER)

        private const val NAME_MARK: Char = ':'

        /** The output stored as [id]; null for one this version does not know. */
        fun parse(id: String): OutputKey? {
            val kind = OutputKind.entries.firstOrNull { it.name.lowercase() == id.substringBefore(NAME_MARK) } ?: return null
            if (NAME_MARK !in id) return OutputKey(kind)
            val name = id.substringAfter(NAME_MARK)
            return if (kind == OutputKind.BLUETOOTH && name.isNotBlank() && name == name.trim()) OutputKey(kind, name) else null
        }
    }
}
