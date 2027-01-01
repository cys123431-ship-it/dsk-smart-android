package com.dskapp.data.library

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Files the app made, kept in app storage until the user deletes them. */
class LibraryRepository(private val context: Context, private val dao: LibraryDao) {

    private val dir get() = File(context.filesDir, "library").apply { mkdirs() }

    fun observeAll(): Flow<List<LibraryItem>> = dao.observeAll()
    suspend fun get(id: Long): LibraryItem? = dao.get(id)
    fun file(item: LibraryItem): File = File(item.path)

    /** Writes a new file through [write] and lists it only when that succeeded. */
    suspend fun create(
        name: String,
        mime: String,
        source: String,
        model: String? = null,
        prompt: String? = null,
        conversationId: Long? = null,
        write: suspend (File) -> Unit
    ): LibraryItem = withContext(Dispatchers.IO) {
        val extension = name.substringAfterLast('.', "").filter { it.isLetterOrDigit() }.ifEmpty { "bin" }
        val target = File(dir, "${UUID.randomUUID()}.$extension")
        try {
            write(target)
            require(target.length() > 0) { "빈 파일이 만들어졌습니다." }
        } catch (e: Throwable) {
            target.delete()
            throw e
        }
        val item = LibraryItem(
            path = target.absolutePath,
            name = safeName(name),
            mime = mime,
            kind = LibraryKind.of(mime).name,
            sizeBytes = target.length(),
            createdAt = System.currentTimeMillis(),
            conversationId = conversationId,
            source = source,
            model = model,
            prompt = prompt?.take(MAX_PROMPT)
        )
        item.copy(id = dao.insert(item))
    }

    suspend fun import(input: InputStream, name: String, mime: String): LibraryItem =
        create(name, mime, "가져온 파일") { target -> target.outputStream().use { input.copyTo(it) } }

    suspend fun rename(item: LibraryItem, name: String) {
        val extension = item.name.substringAfterLast('.', "")
        val typed = name.trim().removeSuffix(".$extension").ifBlank { return }
        dao.rename(item.id, safeName(if (extension.isEmpty()) typed else "$typed.$extension"))
    }

    /** Replaces a text file's content; the old one stays when writing fails. */
    suspend fun saveText(item: LibraryItem, text: String) = withContext(Dispatchers.IO) {
        val temp = File(dir, "${UUID.randomUUID()}.tmp")
        temp.writeText(text)
        check(temp.renameTo(File(item.path)) || (File(item.path).delete() && temp.renameTo(File(item.path)))) {
            "파일을 저장하지 못했습니다."
        }
        dao.setSize(item.id, File(item.path).length())
    }

    suspend fun delete(item: LibraryItem) = withContext(Dispatchers.IO) {
        File(item.path).delete()
        dao.delete(item.id)
    }

    suspend fun copyTo(item: LibraryItem, target: Uri) = withContext(Dispatchers.IO) {
        val output = context.contentResolver.openOutputStream(target) ?: error("저장 위치를 열 수 없습니다.")
        output.use { out -> File(item.path).inputStream().use { it.copyTo(out) } }
    }

    /** One archive of several files; equal names get a number. */
    suspend fun zip(items: List<LibraryItem>, name: String): LibraryItem =
        create("${name.removeSuffix(".zip")}.zip", "application/zip", "압축") { target ->
            target.outputStream().use { writeZip(items, it) }
        }

    private fun writeZip(items: List<LibraryItem>, output: OutputStream) {
        ZipOutputStream(output).use { zip ->
            val names = uniqueNames(items.map { it.name })
            items.forEachIndexed { index, item ->
                zip.putNextEntry(ZipEntry(names[index]))
                File(item.path).inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    fun uri(item: LibraryItem): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", File(item.path), item.name)

    fun share(items: List<LibraryItem>) {
        if (items.isEmpty()) return
        val uris = ArrayList(items.map(::uri))
        val intent = if (items.size == 1) {
            Intent(Intent.ACTION_SEND).setType(items[0].mime).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE)
                .setType(items.map { it.mime }.distinct().singleOrNull() ?: "*/*")
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Without clip data some receivers never get the read permission.
        intent.clipData = android.content.ClipData.newRawUri(null, uris[0]).apply {
            uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) }
        }
        context.startActivity(Intent.createChooser(intent, "공유").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** False when no app on the phone opens this kind of file. */
    fun open(item: LibraryItem): Boolean = runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri(item), item.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }.isSuccess

    companion object {
        private const val MAX_PROMPT = 4_000

        fun safeName(raw: String): String {
            val extension = raw.substringAfterLast('.', "").take(8)
            val base = (if (extension.isEmpty()) raw else raw.dropLast(extension.length + 1))
                .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trim('.').ifBlank { "파일" }.take(80)
            return if (extension.isEmpty()) base else "$base.$extension"
        }

        fun uniqueNames(names: List<String>): List<String> {
            val used = HashSet<String>()
            return names.map { name ->
                var candidate = name
                var number = 2
                while (!used.add(candidate.lowercase())) {
                    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
                    candidate = "${name.substring(0, dot)} (${number++})${name.substring(dot)}"
                }
                candidate
            }
        }
    }
}
