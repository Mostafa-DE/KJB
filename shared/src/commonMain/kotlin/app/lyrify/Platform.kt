package app.lyrify

// What shared code needs from each platform (lyrify-bench handoff/ios/design.md 5.7): one expect per need, its Android
// and iPhone actuals in Platform.android.kt and Platform.ios.kt.

/** The Unicode normal forms KJB folds text with. */
enum class NormalForm { NFC, NFD, NFKC, NFKD }

/** [text] in normal form [form]; each caller strips marks or case itself. */
expect fun normalize(text: String, form: NormalForm): String
