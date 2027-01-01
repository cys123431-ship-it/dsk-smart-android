package com.dskapp.data.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/** The longest side the picture tools work with; the original file stays as it is. */
const val MAX_EDIT_SIDE = 2_048

/** How far a photo has to be turned to stand upright: cameras only note it in the file. */
internal fun photoTurn(file: File): Int = runCatching {
    when (ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270 -> 270
        else -> 0
    }
}.getOrDefault(0)

/** Reads a picture upright, no side longer than [maxDimension]. */
internal fun decodeBitmap(file: File, maxDimension: Int): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "그림 파일을 읽을 수 없습니다." }
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDimension) sample *= 2
    val decoded = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: throw IllegalArgumentException("그림 파일을 읽을 수 없습니다.")
    val largest = max(decoded.width, decoded.height)
    val turn = photoTurn(file)
    if (largest <= maxDimension && turn == 0) return decoded
    val scale = (maxDimension.toFloat() / largest).coerceAtMost(1f)
    val sized = Bitmap.createScaledBitmap(
        decoded,
        max(1, (decoded.width * scale).roundToInt()),
        max(1, (decoded.height * scale).roundToInt()),
        true
    )
    if (sized !== decoded) decoded.recycle()
    if (turn == 0) return sized
    val upright = Bitmap.createBitmap(sized, 0, 0, sized.width, sized.height, Matrix().apply { postRotate(turn.toFloat()) }, true)
    if (upright !== sized) sized.recycle()
    return upright
}

/**
 * The picture as it is sent to a server. A mask must have the size and format of its picture, so
 * with one the picture goes through the same steps the mask was drawn on.
 */
internal fun uploadBytes(file: File, mime: String, withMask: Boolean): Pair<ByteArray, String> {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    val fits = max(bounds.outWidth, bounds.outHeight) in 1..MAX_EDIT_SIDE
    if (!withMask && fits && photoTurn(file) == 0) return file.readBytes() to mime
    val bitmap = decodeBitmap(file, MAX_EDIT_SIDE)
    try {
        if (withMask || bitmap.hasAlpha()) return pngBytes(bitmap) to "image/png"
        return ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it); it.toByteArray() } to "image/jpeg"
    } finally {
        bitmap.recycle()
    }
}

internal fun pngBytes(bitmap: Bitmap): ByteArray = ByteArrayOutputStream().use { output ->
    require(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "그림을 PNG로 저장하지 못했습니다." }
    output.toByteArray()
}

internal fun recycleAll(vararg bitmaps: Bitmap?) {
    bitmaps.filterNotNull().distinct().forEach { if (!it.isRecycled) it.recycle() }
}
