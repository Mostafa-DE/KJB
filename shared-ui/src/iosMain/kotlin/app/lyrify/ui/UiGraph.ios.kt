package app.lyrify.ui

/** Idle until the screens that ask the graph arrive (U2h, U3h, U4m). */
internal object IosUiGraph : UiGraph {
    override suspend fun addFavourite(target: FavouriteTarget) = Unit
}
