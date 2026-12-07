package app.mobilemoe.chat.photos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import app.mobilemoe.chat.attach.OcrPlugin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

internal data class PhotoEntry(
    val uri: Uri,
    val name: String,
    val mime: String,
    val month: String,
    val category: PhotoCategory,
    val sha256: String,
    val recognizedText: String = "",
    val duplicateOf: String? = null
)

internal class PhotoOrganizer(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver

    suspend fun inspect(uri: Uri, readText: Boolean, seen: Map<String, PhotoEntry>): PhotoEntry =
        runInterruptible(Dispatchers.IO) {
            require(isLocalSource(uri)) { "请从本机存储中选择图片。" }
            val mime = resolver.getType(uri)?.takeIf { it.startsWith("image/") }
                ?: throw IOException("无法识别图片类型。")
            val name = metadata(uri, OpenableColumns.DISPLAY_NAME)?.ifBlank { null }?.take(140) ?: "图片"
            val hash = fingerprint(uri)
            val first = seen[hash]
            if (first != null) return@runInterruptible first.copy(
                uri = uri, name = name, mime = mime, duplicateOf = first.name
            )
            val shot = try {
                resolver.openInputStream(uri)?.use { ExifInterface(it).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) }
            } catch (_: IOException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
            val modified = metadata(uri, DocumentsContract.Document.COLUMN_LAST_MODIFIED)?.toLongOrNull()
            var recognized = ""
            if (readText) {
                try {
                    val bitmap = decode(uri, 1280)
                    if (bitmap != null) {
                        recognized = OcrPlugin().recognize(bitmap).trim().take(MAX_OCR_CHARS)
                    }
                } catch (e: InterruptedException) {
                    throw e
                } catch (_: Exception) {
                    // OCR is optional. Date, duplicate detection and export still work.
                }
            }
            PhotoEntry(uri, name, mime, PhotoRules.month(shot, name, modified),
                PhotoRules.guessedCategory(name, recognized.count(Char::isLetterOrDigit)), hash, recognized)
        }

    suspend fun imagePreview(uri: Uri, size: Int = 144): Bitmap? = withContext(Dispatchers.IO) {
        if (!isLocalSource(uri)) return@withContext null
        runCatching { decode(uri, size) }.getOrNull()
    }

    /** Read only direct children of the folder that Android has explicitly granted. */
    suspend fun imagesInFolder(tree: Uri): List<Uri> = runInterruptible(Dispatchers.IO) {
        require(isLocalDestination(tree)) { "请选择手机或存储卡里的文件夹。" }
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_MIME_TYPE)
        val cursor = resolver.query(children, columns, null, null, null)
            ?: throw IOException("无法打开所选文件夹。")
        cursor.use {
            val images = ArrayList<Uri>()
            while (images.size <= MAX_FILES && it.moveToNext()) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                if (it.getString(1)?.startsWith("image/") == true) {
                    images.add(DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)))
                }
            }
            images
        }
    }

    suspend fun createExportRoot(tree: Uri): DocumentFile = withContext(Dispatchers.IO) {
        require(isLocalDestination(tree)) { "请选择手机或存储卡上的本机文件夹。" }
        val parent = DocumentFile.fromTreeUri(app, tree) ?: throw IOException("无法访问所选文件夹。")
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss", Locale.ROOT))
        parent.createDirectory("整理图片-$stamp-${UUID.randomUUID().toString().take(6)}")
            ?: throw IOException("无法在所选位置创建文件夹。")
    }

    /** Export originals byte-for-byte into the newly created folder, without editing the sources. */
    suspend fun export(root: DocumentFile, images: List<PhotoEntry>, completed: (Int, Int) -> Unit) =
        withContext(Dispatchers.IO) {
            require(isLocalDestination(root.uri))
            val categories = mutableMapOf<PhotoCategory, DocumentFile>()
            val folders = mutableMapOf<Pair<PhotoCategory, String>, DocumentFile>()
            val names = mutableMapOf<Pair<PhotoCategory, String>, MutableSet<String>>()
            var copied = 0
            var failed = 0
            for (photo in images) {
                ensureActive()
                try {
                    val key = photo.category to photo.month
                    val category = categories.getOrPut(photo.category) { root.makeDirectory(photo.category.label) }
                    val folder = folders.getOrPut(key) { category.makeDirectory(photo.month) }
                    val name = PhotoRules.exportName(photo.name, names.getOrPut(key) { mutableSetOf() })
                    copyVerified(photo, folder, name)
                    copied++
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed++
                }
                withContext(NonCancellable + Dispatchers.Main.immediate) { completed(copied, failed) }
            }
        }

    private fun DocumentFile.makeDirectory(name: String): DocumentFile =
        createDirectory(name) ?: throw IOException("无法创建分类文件夹。")

    private suspend fun copyVerified(photo: PhotoEntry, folder: DocumentFile, name: String) {
        require(isLocalSource(photo.uri))
        val created = folder.createFile(photo.mime, name) ?: throw IOException("无法创建图片副本。")
        var verified = false
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val input = resolver.openInputStream(photo.uri) ?: throw IOException("无法读取原图。")
            input.use { stream ->
                val output = resolver.openOutputStream(created.uri, "wt") ?: throw IOException("无法写入图片副本。")
                output.use { target ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = stream.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_BYTES) throw IOException("该图片过大。")
                        target.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                    }
                }
            }
            verified = digest.digest().hex() == photo.sha256
            if (!verified) throw IOException("原图在检查后发生变化。")
        } finally {
            if (!verified) runCatching { created.delete() }
        }
    }

    private fun fingerprint(uri: Uri): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val input = resolver.openInputStream(uri) ?: throw IOException("无法读取图片。")
        input.use { stream ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val count = stream.read(buffer)
                if (count < 0) break
                total += count
                if (total > MAX_BYTES) throw IOException("该图片过大。")
                digest.update(buffer, 0, count)
            }
            if (total == 0L) throw IOException("该图片为空。")
        }
        return digest.digest().hex()
    }

    private fun metadata(uri: Uri, column: String): String? = try {
        resolver.query(uri, arrayOf(column), null, null, null)?.use {
            if (it.moveToFirst() && it.columnCount > 0 && it.getColumnIndex(column) >= 0) {
                it.getString(it.getColumnIndexOrThrow(column))
            } else null
        }
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun decode(uri: Uri, maximum: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                val factor = minOf(1.0, maximum.toDouble() / maxOf(info.size.width, info.size.height))
                decoder.setTargetSize(maxOf(1, (info.size.width * factor).toInt()), maxOf(1, (info.size.height * factor).toInt()))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maximum) sample *= 2
        return resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }

    companion object {
        const val MAX_FILES = 80
        private const val MAX_OCR_CHARS = 3500
        private const val MAX_BYTES = 100L * 1024 * 1024
        private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
        private val sources = setOf(EXTERNAL_STORAGE, "com.android.providers.media.documents",
            "com.android.providers.downloads.documents")

        fun isLocalSource(uri: Uri): Boolean = uri.scheme == "content" && uri.authority in sources

        fun isLocalDestination(uri: Uri): Boolean = uri.scheme == "content" && uri.authority == EXTERNAL_STORAGE
    }
}
