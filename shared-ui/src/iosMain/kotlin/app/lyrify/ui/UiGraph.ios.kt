package app.lyrify.ui

/** Idle until the screens that ask the graph arrive (U2h, U3h, U4m). */
internal object IosUiGraph : UiGraph {
    /** None of the features design.md section 7 drops or leaves for later. */
    override val features: UiFeatures = UiFeatures(
        ai = false, downloads = false, tones = false, companion = false, startWhenConnected = false, widgets = false,
        lockLyrics = false, crossfade = false, tagEditing = false, coversTags = false, updates = false, trash = false,
        insights = false,
    )

    override suspend fun addFavourite(target: FavouriteTarget) = Unit
}
