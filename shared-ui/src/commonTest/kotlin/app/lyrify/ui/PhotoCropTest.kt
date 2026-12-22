package app.lyrify.ui

import androidx.compose.ui.geometry.Offset
import app.lyrify.widget.CropRect
import kotlin.test.Test
import kotlin.test.assertEquals

/** The profile photo's crop (4.3, av1): the circle's square, in the picture's own pixels, on both phones. */
class PhotoCropTest {
    @Test
    fun theCirclesSquareIsThePicturesShorterSideAtFirstZoomedAndMovedWithinThePicture() {
        // Wide: the middle square, the full height.
        assertEquals(CropRect(100, 0, 200, 200), photoCrop(400, 200, 300f, 1f, Offset.Zero))
        // Tall, zoomed twice: half the width, from the middle.
        assertEquals(CropRect(50, 150, 100, 100), photoCrop(200, 400, 300f, 2f, Offset.Zero))
        // Moved right as far as it goes, the picture's left edge comes under the circle; past it, held there.
        val far = photoPan(400, 200, 300f, 1f, Offset(10_000f, 50f))
        assertEquals(Offset(150f, 0f), far)
        assertEquals(CropRect(0, 0, 200, 200), photoCrop(400, 200, 300f, 1f, far))
        assertEquals(CropRect(200, 0, 200, 200), photoCrop(400, 200, 300f, 1f, photoPan(400, 200, 300f, 1f, Offset(-10_000f, 0f))))
        // Zoomed in, it moves both ways, never past an edge.
        val zoomed = photoPan(400, 400, 300f, 2f, Offset(-10_000f, 10_000f))
        assertEquals(Offset(-150f, 150f), zoomed)
        assertEquals(CropRect(200, 0, 200, 200), photoCrop(400, 400, 300f, 2f, zoomed))
    }
}
