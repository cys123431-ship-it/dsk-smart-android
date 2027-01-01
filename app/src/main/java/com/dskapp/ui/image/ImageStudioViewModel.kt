package com.dskapp.ui.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dskapp.data.image.decodeBitmap
import com.dskapp.data.image.pngBytes
import com.dskapp.data.image.recycleAll
import com.dskapp.di.ServiceLocator
import com.dskapp.data.library.LibraryItem
import com.dskapp.data.library.LibraryKind
import com.dskapp.data.media.ImageHandler
import com.dskapp.data.media.ImageSpec
import com.dskapp.data.media.ImageStyle
import com.dskapp.data.work.WorkItem
import com.dskapp.data.work.WorkPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/** Normalised crop coordinates in the original picture. */
data class EditorCrop(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

enum class OutpaintDirection(val label: String) {
    LEFT("왼쪽"),
    RIGHT("오른쪽"),
    UP("위쪽"),
    DOWN("아래쪽"),
}

class ImageStudioViewModel(context: Context) : ViewModel() {
    private val appContext = context.applicationContext

    val media = ServiceLocator.media(appContext)
    val library = ServiceLocator.library(appContext)
    val work = ServiceLocator.work(appContext)
    val settings = ServiceLocator.settings(appContext)

    val images: StateFlow<List<LibraryItem>> = library.observeAll()
        .map { items -> items.filter { it.kind == LibraryKind.IMAGE.name } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _job = MutableStateFlow<WorkItem?>(null)
    val job: StateFlow<WorkItem?> = _job.asStateFlow()

    private val _pictures = MutableStateFlow<List<LibraryItem>>(emptyList())
    val pictures: StateFlow<List<LibraryItem>> = _pictures.asStateFlow()

    private val _working = MutableStateFlow(false)
    val working: StateFlow<Boolean> = _working.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private var watchJob: Job? = null

    fun consumeMessage() {
        _message.value = null
    }

    fun start(spec: ImageSpec, conversationId: Long?) = launchTask {
        submit(spec, conversationId)
    }

    private suspend fun submit(spec: ImageSpec, conversationId: Long?) {
        val wish = spec.wish.trim()
        if (wish.isEmpty()) {
            _message.value = "어떤 그림을 원하는지 적어 주세요."
            return
        }
        val id = work.add(
            ImageHandler.KIND,
            title = wish.take(40),
            payload = WorkPayload(spec = spec.copy(wish = wish).encode()),
            conversationId = conversationId,
        )
        watch(id)
    }

    private fun watch(id: Long) {
        watchJob?.cancel()
        _job.value = null
        _pictures.value = emptyList()
        watchJob = viewModelScope.launch {
            work.observe(id).collect { item ->
                _job.value = item
                if (item != null) {
                    val ids = WorkPayload.decodeOrNull(item.payload)?.files.orEmpty()
                    _pictures.value = withContext(Dispatchers.IO) {
                        ids.mapNotNull { library.get(it) }
                    }
                }
            }
        }
    }

    fun cancelWork() = launchTask {
        _job.value?.let { work.cancel(it.id) }
    }

    fun resumeWork() = launchTask {
        _job.value?.let { work.resume(it.id) }
    }

    fun loadItem(id: Long, onResult: (LibraryItem?) -> Unit) = launchTask {
        onResult(withContext(Dispatchers.IO) { library.get(id) })
    }

    fun importImage(uri: Uri, onImported: (LibraryItem) -> Unit) = launchTask {
        val item = withContext(Dispatchers.IO) {
            val resolver = appContext.contentResolver
            val mime = resolver.getType(uri)?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
            val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                ?: mime.substringAfter('/', "jpg")
            val input = resolver.openInputStream(uri)
                ?: throw IllegalArgumentException("휴드폰에서 그림을 열 수 없습니다.")
            input.use { library.import(it, "가져온 그림-${System.currentTimeMillis()}.$extension", mime) }
        }
        onImported(item)
    }

    fun saveTo(item: LibraryItem, target: Uri) = launchTask {
        library.copyTo(item, target)
        _message.value = "그림을 저장했습니다."
    }

    fun share(item: LibraryItem) = launchTask {
        library.share(listOf(item))
    }

    fun improvePrompt(
        wish: String,
        style: ImageStyle,
        forEdit: Boolean,
        onResult: (String) -> Unit,
    ) = launchTask {
        val improved = withContext(Dispatchers.IO) {
            media.improvePrompt(wish, style, forEdit)
        }
        onResult(improved)
    }

    /** Builds the enlarged reference and its matching transparent edit mask. */
    fun outpaint(
        source: LibraryItem,
        direction: OutpaintDirection,
        percent: Int,
        conversationId: Long?,
    ) = launchTask {
        val result = withContext(Dispatchers.IO) {
            val original = decodeBitmap(library.file(source), 2_048)
            var enlarged: Bitmap? = null
            var mask: Bitmap? = null
            try {
                val horizontal = direction == OutpaintDirection.LEFT || direction == OutpaintDirection.RIGHT
                val border = max(1, ((if (horizontal) original.width else original.height) * percent / 100f).roundToInt())
                val width = original.width + if (horizontal) border else 0
                val height = original.height + if (horizontal) 0 else border
                val left = if (direction == OutpaintDirection.LEFT) border else 0
                val top = if (direction == OutpaintDirection.UP) border else 0

                enlarged = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                Canvas(enlarged).drawBitmap(original, left.toFloat(), top.toFloat(), Paint(Paint.ANTI_ALIAS_FLAG))

                mask = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                Canvas(mask).apply {
                    drawColor(Color.TRANSPARENT)
                    val opaque = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
                    drawRect(Rect(left, top, left + original.width, top + original.height), opaque)
                }

                val imported = library.import(
                    ByteArrayInputStream(pngBytes(enlarged)),
                    source.name.substringBeforeLast('.') + "-넓힘.png",
                    "image/png",
                )
                val maskDir = File(appContext.cacheDir, "masks").apply {
                    if (!exists() && !mkdirs()) throw IllegalArgumentException("마스크를 저장할 폴더를 만들지 못했습니다.")
                }
                val maskFile = File(maskDir, "${UUID.randomUUID()}.png")
                maskFile.outputStream().use { it.write(pngBytes(mask)) }
                imported to maskFile.absolutePath
            } finally {
                recycleAll(original, enlarged, mask)
            }
        }
        submit(
            ImageSpec(
                wish = "Extend the picture naturally into the transparent area",
                style = ImageStyle.AUTO,
                count = 1,
                transparent = true,
                improve = false,
                references = listOf(result.first.id),
                mask = result.second,
            ),
            conversationId,
        )
    }

    /** A local two-times enlargement with a restrained unsharp kernel. */
    fun upscaleLocally(source: LibraryItem, onSaved: (LibraryItem) -> Unit) = launchTask {
        val saved = withContext(Dispatchers.IO) {
            val original = decodeBitmap(library.file(source), 2_048)
            var scaled: Bitmap? = null
            try {
                scaled = Bitmap.createScaledBitmap(original, original.width * 2, original.height * 2, true)
                lightlySharpen(scaled)
                storeBitmap(source, scaled, "-고화질")
            } finally {
                recycleAll(original, scaled)
            }
        }
        onSaved(saved)
        _message.value = "새 고화질 그림을 보관함에 저장했습니다."
    }

    /** Every local edit creates a new library file; the source is never overwritten. */
    fun editLocally(
        source: LibraryItem,
        crop: EditorCrop?,
        rotation: Int,
        flipHorizontal: Boolean,
        brightness: Float,
        contrast: Float,
        saturation: Float,
        onSaved: (LibraryItem) -> Unit,
    ) = launchTask {
        val saved = withContext(Dispatchers.IO) {
            val original = decodeBitmap(library.file(source), 2_048)
            var cut: Bitmap? = null
            var turned: Bitmap? = null
            var result: Bitmap? = null
            try {
                // The frame was drawn on the turned picture, so the turn comes first.
                turned = turnedBitmap(original, rotation, flipHorizontal)
                cut = if (crop == null) {
                    turned
                } else {
                    val left = (crop.left.coerceIn(0f, 1f) * original.width).roundToInt().coerceIn(0, turned.width - 1)
                    val top = (crop.top.coerceIn(0f, 1f) * original.height).roundToInt().coerceIn(0, turned.height - 1)
                    val right = (crop.right.coerceIn(0f, 1f) * original.width).roundToInt().coerceIn(left + 1, turned.width)
                    val bottom = (crop.bottom.coerceIn(0f, 1f) * original.height).roundToInt().coerceIn(top + 1, turned.height)
                    Bitmap.createBitmap(turned, left, top, right - left, bottom - top)
                }
                result = Bitmap.createBitmap(cut.width, cut.height, Bitmap.Config.ARGB_8888)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    colorFilter = ColorMatrixColorFilter(editingColorMatrix(brightness, contrast, saturation))
                }
                Canvas(result).drawBitmap(cut, 0f, 0f, paint)
                storeBitmap(source, result, "-편집")
            } finally {
                recycleAll(original, cut, turned, result)
            }
        }
        onSaved(saved)
        _message.value = "원본은 그대로 두고 새 그림을 저장했습니다."
    }

    private suspend fun storeBitmap(source: LibraryItem, bitmap: Bitmap, suffix: String): LibraryItem =
        library.create(
            name = source.name.substringBeforeLast('.') + "$suffix.png",
            mime = "image/png",
            source = "이미지 편집",
            model = null,
            prompt = source.prompt,
            conversationId = source.conversationId,
        ) { target ->
            target.writeBytes(pngBytes(bitmap))
        }

    /** Sharpens row by row: a second copy of a big picture would not fit in the memory of many phones. */
    private fun lightlySharpen(bitmap: Bitmap) {
        val width = bitmap.width
        val height = bitmap.height
        if (width < 3 || height < 3) return
        var above = IntArray(width)
        var row = IntArray(width)
        var below = IntArray(width)
        val sharp = IntArray(width)
        bitmap.getPixels(above, 0, width, 0, 0, width, 1)
        bitmap.getPixels(row, 0, width, 0, 1, width, 1)
        for (y in 1 until height - 1) {
            bitmap.getPixels(below, 0, width, 0, y + 1, width, 1)
            sharp[0] = row[0]
            sharp[width - 1] = row[width - 1]
            for (x in 1 until width - 1) {
                fun channel(shift: Int): Int {
                    val around = (above[x] shr shift and 255) + (below[x] shr shift and 255) +
                        (row[x - 1] shr shift and 255) + (row[x + 1] shr shift and 255)
                    return ((row[x] shr shift and 255) * 1.12f - around * 0.03f).roundToInt().coerceIn(0, 255)
                }
                sharp[x] = (row[x] and 0xFF000000.toInt()) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
            }
            bitmap.setPixels(sharp, 0, width, 0, y, width, 1)
            val free = above
            above = row
            row = below
            below = free
        }
    }

    private fun launchTask(block: suspend () -> Unit) = viewModelScope.launch {
        _working.value = true
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: OutOfMemoryError) {
            _message.value = "그림이 커서 메모리가 모자랍니다. 먼저 잘라서 작게 만든 뒤 다시 해 주세요."
        } catch (error: Exception) {
            _message.value = error.message?.takeIf { it.isNotBlank() }
                ?: "그림 작업을 마치지 못했습니다. 잠시 후 다시 시도해 주세요."
        } finally {
            _working.value = false
        }
    }

    companion object {
        fun factory(context: Context): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(ImageStudioViewModel::class.java)) {
                    "이 화면에서는 다른 ViewModel을 만들 수 없습니다."
                }
                @Suppress("UNCHECKED_CAST")
                return ImageStudioViewModel(context.applicationContext) as T
            }
        }
    }
}

/** The same adjustment is used by the preview and by the saved bitmap. */
internal fun editingColorMatrix(brightness: Float, contrast: Float, saturation: Float): ColorMatrix {
    val saturationMatrix = ColorMatrix().apply { setSaturation(saturation.coerceIn(0f, 2f)) }
    val scale = contrast.coerceIn(0.5f, 1.5f)
    val shift = brightness.coerceIn(-100f, 100f) + (1f - scale) * 127.5f
    val contrastMatrix = ColorMatrix(
        floatArrayOf(
            scale, 0f, 0f, 0f, shift,
            0f, scale, 0f, 0f, shift,
            0f, 0f, scale, 0f, shift,
            0f, 0f, 0f, 1f, 0f,
        )
    )
    return ColorMatrix().apply {
        postConcat(saturationMatrix)
        postConcat(contrastMatrix)
    }
}

/** Turned by quarter turns, then mirrored; the same picture is shown and saved. */
internal fun turnedBitmap(bitmap: Bitmap, rotation: Int, flipHorizontal: Boolean): Bitmap {
    val turns = ((rotation % 4) + 4) % 4
    if (turns == 0 && !flipHorizontal) return bitmap
    val matrix = Matrix().apply {
        if (turns != 0) postRotate(turns * 90f)
        if (flipHorizontal) postScale(-1f, 1f)
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}
