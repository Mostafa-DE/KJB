package app.lyrify.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.lyrify.huddle.Invites
import app.lyrify.huddle.NowCover
import app.lyrify.huddle.photoOf
import app.lyrify.sharedui.Res
import app.lyrify.sharedui.edit_photo_failed
import app.lyrify.sharedui.huddle_name_title
import app.lyrify.sharedui.huddle_photo_add
import app.lyrify.sharedui.huddle_photo_change
import app.lyrify.sharedui.huddle_photo_crop
import app.lyrify.sharedui.huddle_photo_getting
import app.lyrify.sharedui.huddle_photo_note
import app.lyrify.sharedui.huddle_photo_remove
import app.lyrify.sharedui.huddle_photo_use
import app.lyrify.sharedui.huddle_profile_title
import app.lyrify.sharedui.huddle_save
import app.lyrify.sharedui.remove_cancel
import app.lyrify.widget.CropRect
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

/**
 * Your photo and name (4.3, av1), from the Huddle page's header or its "⋯": a large face, Change photo (the phone's photo
 * picker, no storage permission, then the circle's crop, [PhotoCrop]) and Remove photo, your name under the name rules
 * ([Invites.cleanName]), and Save, which hands both to [onSave] once something changed. While a picked photo is read
 * ([photoPicker]: the phone's, or a test's own) it says so, with Save off and a Cancel that lets the photo go.
 */
@Composable
fun ProfileSheet(
    name: String,
    photo: NowCover?,
    onDismiss: () -> Unit,
    photoPicker: @Composable (px: Int, onReading: () -> Unit, onPicked: suspend (ImageBitmap?) -> Unit) -> () -> Unit = { px, onReading, onPicked -> rememberPhotoPicker(px, onReading, onPicked) },
    onSave: (name: String, photo: NowCover?) -> Unit,
) {
    val graph = LocalUiGraph.current
    val toasts = LocalToasts.current
    val scope = rememberCoroutineScope()
    var typed by rememberSaveable { mutableStateOf(name) }
    // A photo picked or removed here (kept across a turn of the phone); until then [photo] as it is, also one that is
    // read after the sheet opened.
    var edited by rememberSaveable { mutableStateOf(false) }
    var picked by rememberSaveable { mutableStateOf<ByteArray?>(null) }
    val made = remember(picked) { picked?.let(::NowCover) }
    val chosen = if (edited) made else photo
    // The picked photo, read until its circle is cut from it.
    var cropping by remember { mutableStateOf<ImageBitmap?>(null) }
    var reading by remember { mutableStateOf(false) }
    var cancels by remember { mutableIntStateOf(0) }
    // A picker lets go what it reads when it leaves the screen, so Cancel puts a new one in its place. That takes a frame,
    // so what the old one still says is dropped from the tap itself on: only the picker of the last Cancel is heard.
    val pick = key(cancels) {
        val own = cancels
        photoPicker(
            CROP_PX,
            {
                if (own == cancels) {
                    reading = true
                    cropping = null
                }
            },
        ) { picture ->
            if (own == cancels || mutant(18)) {
                reading = false
                if (picture != null) cropping = picture else toasts.say(Res.string.edit_photo_failed)
            }
        }
    }
    val clean = Invites.cleanName(typed)
    LyrifySheet(
        onDismiss = onDismiss,
        footer = {
            LyrifyButton(
                stringResource(Res.string.huddle_save),
                onClick = { onSave(typed, chosen) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !reading && cropping == null && clean != null && (clean != name || chosen !== photo),
            )
        },
    ) {
        Text(stringResource(Res.string.huddle_profile_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        val picture = cropping
        if (picture != null) {
            PhotoCrop(picture, onCancel = { cropping = null }) { square ->
                scope.launch {
                    val cut = withContext(Dispatchers.Default) { photoOf { px, quality -> square.jpeg(px, quality) } }
                    if (cut != null) {
                        picked = cut.jpeg
                        edited = true
                        cropping = null
                    } else {
                        toasts.say(Res.string.edit_photo_failed)
                    }
                }
            }
        } else {
            FriendFace(typed.ifBlank { name }, OwnFaceColor, 112.dp, Modifier.align(Alignment.CenterHorizontally), cover = chosen?.picture)
            // A phone without the photo picker draws no photo rows at all (D5), only the name.
            if (graph.features.photos) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), modifier = Modifier.fillMaxWidth()) {
                    LyrifyButton(
                        stringResource(if (chosen == null) Res.string.huddle_photo_add else Res.string.huddle_photo_change),
                        onClick = pick,
                        kind = ButtonKind.GHOST,
                        icon = glyph(Glyph.PHOTO_LIBRARY),
                        compact = true,
                    )
                    if (chosen != null) LyrifyButton(stringResource(Res.string.huddle_photo_remove), onClick = {
                            picked = null
                            edited = true
                        }, kind = ButtonKind.GHOST, icon = glyph(Glyph.HIDE_IMAGE), enabled = !reading, compact = true)
                }
                if (reading) {
                    Text(stringResource(Res.string.huddle_photo_getting), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        SungBar(null, Modifier.weight(1f))
                        LyrifyButton(stringResource(Res.string.remove_cancel), onClick = {
                            cancels++
                            reading = false
                        }, kind = ButtonKind.GHOST, compact = true)
                    }
                } else {
                    Text(stringResource(Res.string.huddle_photo_note), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            LyrifyField(typed, { typed = it.take(Invites.NAME_MAX) }, Modifier.fillMaxWidth(), label = stringResource(Res.string.huddle_name_title))
        }
    }
}

/**
 * The circle's crop of a picked [picture]: it fills a square under a circle, dragged and pinched ([photoPan], up to
 * [ZOOM_MAX]), the rest shaded; Use this photo hands the circle's square ([photoCrop]) to [onUse]. Left as it is, the
 * middle is taken, so no gesture is needed (TalkBack).
 */
@Composable
private fun PhotoCrop(picture: ImageBitmap, onCancel: () -> Unit, onUse: (ImageBitmap) -> Unit) {
    var zoom by remember(picture) { mutableFloatStateOf(1f) }
    var pan by remember(picture) { mutableStateOf(Offset.Zero) }
    var circle by remember { mutableFloatStateOf(0f) }
    val hint = stringResource(Res.string.huddle_photo_crop)
    val scrim = LocalChromeColors.current.scrim
    Text(hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Canvas(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(24.dp))
            .onSizeChanged { circle = it.width.toFloat() }
            .pointerInput(picture) {
                detectTransformGestures { _, move, scale, _ ->
                    zoom = (zoom * scale).coerceIn(1f, ZOOM_MAX)
                    pan = photoPan(picture.width, picture.height, circle, zoom, pan + move)
                }
            }
            .semantics { contentDescription = hint },
    ) {
        val scale = size.width / minOf(picture.width, picture.height) * zoom
        val width = picture.width * scale
        val height = picture.height * scale
        drawImage(
            picture,
            dstOffset = IntOffset(((size.width - width) / 2 + pan.x).roundToInt(), ((size.height - height) / 2 + pan.y).roundToInt()),
            dstSize = IntSize(width.roundToInt(), height.roundToInt()),
        )
        drawPath(Path().apply {
            addRect(Rect(Offset.Zero, size))
            addOval(Rect(Offset.Zero, size))
            fillType = PathFillType.EvenOdd
        }, scrim)
        drawCircle(BrandLilac, radius = size.minDimension / 2 - 1.dp.toPx(), style = Stroke(2.dp.toPx()))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        LyrifyButton(stringResource(Res.string.remove_cancel), onClick = onCancel, modifier = Modifier.weight(1f), kind = ButtonKind.SECONDARY)
        LyrifyButton(
            stringResource(Res.string.huddle_photo_use),
            onClick = {
                val square = photoCrop(picture.width, picture.height, circle, zoom, pan)
                onUse(picture.cropped(square))
            },
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Where a [width] by [height] picture sits under the crop's circle, [circle] px across, at [zoom] (1: its shorter side
 * fills the circle) moved [pan] from the circle's middle: [pan] held so the picture always covers the circle.
 */
internal fun photoPan(width: Int, height: Int, circle: Float, zoom: Float, pan: Offset): Offset {
    val scale = circle / minOf(width, height) * zoom
    val x = ((width * scale - circle) / 2).coerceAtLeast(0f)
    val y = ((height * scale - circle) / 2).coerceAtLeast(0f)
    return Offset(pan.x.coerceIn(-x, x), pan.y.coerceIn(-y, y))
}

/** The square of a [width] by [height] picture inside the crop's circle ([photoPan]), in the picture's own pixels. */
internal fun photoCrop(width: Int, height: Int, circle: Float, zoom: Float, pan: Offset): CropRect {
    val shorter = minOf(width, height)
    val scale = circle / shorter * zoom
    // Before the circle is measured nothing moved: the middle.
    val moved = if (scale > 0f) pan / scale else Offset.Zero
    val side = (shorter / zoom).roundToInt().coerceIn(1, shorter)
    val x = (width / 2f - moved.x - side / 2f).roundToInt().coerceIn(0, width - side)
    val y = (height / 2f - moved.y - side / 2f).roundToInt().coerceIn(0, height - side)
    return CropRect(x, y, side, side)
}

/**
 * [square] of this picture as Android's Bitmap.createBitmap cut it: no filtering, its colour space kept, 8 bits a channel
 * (a 10-bit photo comes out 8-bit) and no gain map (an Ultra HDR photo comes out a plain picture). A square not inside
 * the picture is refused, as createBitmap refused it.
 */
internal fun ImageBitmap.cropped(square: CropRect): ImageBitmap {
    require(square.x >= 0 && square.y >= 0 && square.width > 0 && square.height > 0 && square.x <= width - square.width && square.y <= height - square.height) {
        "$square is not inside $width by $height"
    }
    return ImageBitmap(square.width, square.height, config, hasAlpha, colorSpace).also {
        Canvas(it).drawImageRect(this, IntOffset(square.x, square.y), IntSize(square.width, square.height), paint = Paint().apply { filterQuality = FilterQuality.None })
    }
}

/** About how many pixels across a picked photo is read ([rememberPhotoPicker]): room to zoom into a 128 px face. */
private const val CROP_PX = 1024

/** How far the crop zooms in: a quarter of the picture's shorter side across the circle. */
private const val ZOOM_MAX = 4f
