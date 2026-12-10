package app.lyrify.ui

import androidx.compose.runtime.Composable
import app.lyrify.books.Book
import app.lyrify.reading.ShelfId
import app.lyrify.reading.ShelfView

@Composable
fun BookPageView(view: FullScreen.BookPage) {
}

@Composable
internal fun BookPageScreen(
    view: ShelfView,
    id: ShelfId,
    books: Map<String, Book>,
    onBack: () -> Unit,
    onMenu: () -> Unit,
    onListen: (Book) -> Unit,
    bookmarks: @Composable (Book) -> Unit,
    onAnswer: (ShelfId, ShelfId, Boolean) -> Unit,
    onPick: (String, ShelfId, Boolean) -> Unit,
) {
}
