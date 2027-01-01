package com.dskapp.ui.components

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.launch
import androidx.compose.foundation.Image
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.dskapp.data.export.ChartRenderer
import com.dskapp.data.export.ExportImages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dskapp.data.export.MarkdownParser
import com.dskapp.data.export.MdBlock

/**
 * Renders the markdown the model returns.
 *
 * Deliberately lightweight: blocks are laid out with plain Compose text components instead
 * of a WebView, so rendering is instant, selectable and works offline. Inline emphasis is
 * handled by [inlineAnnotated] (bold, italic, inline code).
 */
@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false
) {
    val blocks = remember(markdown) { MarkdownParser.parse(markdown) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> HeadingBlock(block)
                is MdBlock.Paragraph -> InlineText(block.text)
                is MdBlock.Quote -> QuoteBlock(block.text)
                is MdBlock.Bullet -> BulletBlock(block)
                is MdBlock.Code -> CodeBlock(block.code, block.language)
                is MdBlock.Table -> TableBlock(block)
                is MdBlock.Image -> PictureBlock(block, block.alt) { ExportImages.bytes(block) }
                is MdBlock.Chart -> PictureBlock(block, block.chart.title) { ChartRenderer.png(block.chart) }
                MdBlock.Rule -> HorizontalDivider(
                    modifier = Modifier.padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
            }
        }

        if (isError) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "오류가 발생했습니다.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

/** A drawn picture or chart; [key] tells when it has to be read again. */
@Composable
private fun PictureBlock(key: Any, caption: String, bytes: () -> ByteArray?) {
    val picture by produceState<ImageBitmap?>(null, key) {
        value = withContext(Dispatchers.Default) {
            runCatching {
                bytes()?.let { data ->
                    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(data, 0, data.size, size)
                    val options = BitmapFactory.Options().apply {
                        inSampleSize = (maxOf(size.outWidth, size.outHeight) / MAX_PICTURE_PX).coerceAtLeast(1)
                    }
                    BitmapFactory.decodeByteArray(data, 0, data.size, options)?.asImageBitmap()
                }
            }.getOrNull()
        }
    }
    Column(modifier = Modifier.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        picture?.let {
            Image(
                bitmap = it,
                contentDescription = caption.ifBlank { "그림" },
                modifier = Modifier.fillMaxWidth(),
                contentScale = ContentScale.FillWidth
            )
        }
        if (caption.isNotBlank()) {
            Text(
                text = if (picture == null) "[그림: $caption]" else caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private const val MAX_PICTURE_PX = 1200

@Composable
private fun HeadingBlock(block: MdBlock.Heading) {
    val style = when (block.level) {
        1 -> MaterialTheme.typography.headlineSmall
        2 -> MaterialTheme.typography.titleLarge
        else -> MaterialTheme.typography.titleMedium
    }
    Text(
        text = MarkdownParser.stripInline(block.text),
        style = style,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(top = if (block.level == 1) 10.dp else 8.dp, bottom = 2.dp)
    )
}

@Composable
private fun InlineText(raw: String) {
    SelectionContainer {
        Text(
            text = remember(raw) { inlineAnnotated(raw) },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(vertical = 3.dp)
        )
    }
}

@Composable
private fun QuoteBlock(raw: String) {
    Row(modifier = Modifier.padding(vertical = 4.dp).height(IntrinsicSize.Min)) {
        Surface(
            color = MaterialTheme.colorScheme.outlineVariant,
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
        ) {}
        Spacer(Modifier.width(10.dp))
        Text(
            text = remember(raw) { inlineAnnotated(raw) },
            style = MaterialTheme.typography.bodyMedium,
            fontStyle = FontStyle.Italic,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
@Composable
private fun BulletBlock(block: MdBlock.Bullet) {
    val ordered = block.ordered
    Column(
        modifier = Modifier.padding(start = (16 * block.level).dp, top = 2.dp, bottom = 2.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        block.items.forEachIndexed { index, item ->
            Row {
                Text(
                    text = if (ordered) "${block.start + index}." else "•",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.widthIn(min = if (ordered) 24.dp else 16.dp).padding(end = 4.dp)
                )
                SelectionContainer(modifier = Modifier.weight(1f)) { Text(
                    text = remember(item) { inlineAnnotated(item) },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                ) }
            }
        }
    }
}

/** Fenced code with a copy button, matching ChatGPT's code block affordance. */
@Composable
private fun CodeBlock(code: String, language: String) {
    val clipboard = LocalClipboardManager.current
    // Follows the app theme (also the manual dark mode), not only the system setting.
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val highlighted = remember(code, language, dark) { SyntaxHighlighter.highlight(code, language, dark) }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = language.ifBlank { "code" }.lowercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                SaveCodeButton(code, language)
                IconButton(
                    onClick = { clipboard.setText(AnnotatedString(code)) },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = "코드 복사",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 10.dp)
            ) {
                SelectionContainer {
                    Text(
                        text = highlighted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@Composable
private fun SaveCodeButton(code: String, language: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { target ->
        if (target == null) return@rememberLauncherForActivityResult
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching { requireNotNull(context.contentResolver.openOutputStream(target, "wt")).use { it.write(code.toByteArray()) } }.isSuccess
            }
            Toast.makeText(context, if (saved) "저장했습니다." else "저장하지 못했습니다.", Toast.LENGTH_SHORT).show()
        }
    }
    IconButton(
        // Phones without a file picker throw instead of returning.
        onClick = { runCatching { save.launch("code." + codeExtension(language)) } },
        modifier = Modifier.size(34.dp)
    ) {
        Icon(Icons.Filled.Download, "코드를 파일로 저장", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
    }
}

/** Usual file extension of the language a code block names; "txt" when unknown. */
internal fun codeExtension(language: String): String {
    val name = language.trim().lowercase().substringBefore(' ')
    return EXTENSIONS[name] ?: name.takeIf { it.length in 1..5 && it.all { char -> char in 'a'..'z' || char in '0'..'9' } } ?: "txt"
}

private val EXTENSIONS = mapOf(
    "python" to "py", "kotlin" to "kt", "javascript" to "js", "typescript" to "ts", "rust" to "rs", "csharp" to "cs", "c#" to "cs", "c++" to "cpp",
    "bash" to "sh", "shell" to "sh", "powershell" to "ps1", "markdown" to "md", "ruby" to "rb", "golang" to "go", "text" to "txt", "plaintext" to "txt", "yaml" to "yml", "jsx" to "jsx", "haskell" to "hs", "perl" to "pl", "batch" to "bat"
)

/** Horizontally scrollable table; every column is as wide as its longest cell, within limits. */
@Composable
private fun TableBlock(block: MdBlock.Table) {
    // Rows with too few or too many cells must not shift the columns.
    val columns = maxOf(block.header.size, block.rows.maxOfOrNull { it.size } ?: 0)
    val widths = remember(block) {
        (0 until columns).map { column ->
            val longest = (block.rows.take(200) + listOf(block.header)).maxOf { row ->
                row.getOrNull(column).orEmpty().sumOf { (if (it.code > 0x1100) 14 else 8).toInt() }
            }
            (longest + 24).coerceIn(56, 260).dp
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 6.dp)
    ) {
        Column {
            Row(modifier = Modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
                widths.forEachIndexed { column, width ->
                    Text(
                        text = MarkdownParser.stripInline(block.header.getOrNull(column).orEmpty()),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .width(width)
                            .clip(RoundedCornerShape(4.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }
            block.rows.forEach { row ->
                Row {
                    widths.forEachIndexed { column, width ->
                        Text(
                            text = inlineAnnotated(row.getOrNull(column).orEmpty()),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .width(width)
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }
                }
            }
        }
    }
}

