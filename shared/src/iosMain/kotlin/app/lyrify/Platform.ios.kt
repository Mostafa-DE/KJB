package app.lyrify

import platform.Foundation.NSString
import platform.Foundation.decomposedStringWithCanonicalMapping
import platform.Foundation.decomposedStringWithCompatibilityMapping
import platform.Foundation.precomposedStringWithCanonicalMapping
import platform.Foundation.precomposedStringWithCompatibilityMapping

// Foundation's four mappings are Unicode's NFC, NFD, NFKC and NFKD (design.md A-8); PlatformTest's table runs on the
// simulator from A10.
@Suppress("CAST_NEVER_SUCCEEDS") // a Kotlin String is an NSString on Apple targets
actual fun normalize(text: String, form: NormalForm): String {
    val string = text as NSString
    return when (form) {
        NormalForm.NFC -> string.precomposedStringWithCanonicalMapping
        NormalForm.NFD -> string.decomposedStringWithCanonicalMapping
        NormalForm.NFKC -> string.precomposedStringWithCompatibilityMapping
        NormalForm.NFKD -> string.decomposedStringWithCompatibilityMapping
    }
}
