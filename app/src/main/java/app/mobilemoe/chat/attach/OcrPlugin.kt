package app.mobilemoe.chat.attach

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/** Bundled Chinese/Latin text recognition. The bitmap stays alive until the ML Kit task completes. */
class OcrPlugin : AttachmentExtractor.Plugin {
    override fun extract(fileName: String, mime: String, data: ByteArray): AttachmentExtractor.Result {
        val bitmap = decode(data) ?: return damaged("image could not be decoded")
        return try {
            val text = recognize(bitmap).trim()
            if (text.isEmpty()) emptyText() else AttachmentExtractor.Result.ok("text", text, text.length, false, "")
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            damaged("cancelled")
        } catch (e: Exception) {
            damaged("OCR failed")
        }
    }

    private fun decode(data: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_SIDE) sample *= 2
        return BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })
    }

    /** Must run off the main thread. Takes ownership of [bitmap], including on cancellation. */
    fun recognize(bitmap: Bitmap): String {
        val recognizer = try {
            TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        } catch (e: Exception) {
            bitmap.recycle()
            throw e
        }
        val task = try {
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
        } catch (e: Exception) {
            bitmap.recycle()
            recognizer.close()
            throw e
        }
        task.addOnCompleteListener(Executor { it.run() }) {
            bitmap.recycle()
            recognizer.close()
        }
        return Tasks.await(task, 60, TimeUnit.SECONDS).text
    }

    companion object {
        const val MAX_SIDE = 2048

        internal fun emptyText(): AttachmentExtractor.Result =
            AttachmentExtractor.Result.fail(AttachmentExtractor.Status.EMPTY, "empty", "no text recognised")

        internal fun damaged(message: String): AttachmentExtractor.Result =
            AttachmentExtractor.Result.fail(AttachmentExtractor.Status.ERROR, "damaged", message)
    }
}

class PdfOcrPlugin(
    private val context: Context,
    private val ocr: OcrPlugin,
    private val progress: (String) -> Unit
) : AttachmentExtractor.Plugin {
    override fun extract(fileName: String, mime: String, data: ByteArray): AttachmentExtractor.Result {
        val tmp = File.createTempFile("ocr-", ".pdf", context.cacheDir)
        try {
            tmp.writeBytes(data)
            val descriptor = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = try {
                PdfRenderer(descriptor)
            } catch (e: Exception) {
                descriptor.close()
                throw e
            }
            renderer.use { document ->
                val total = document.pageCount
                val pages = minOf(total, MAX_PAGES)
                val content = StringBuilder()
                var processed = 0
                while (processed < pages && content.length < AttachmentManager.MAX_CHARS) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    progress("正在识别第 ${processed + 1}/$pages 页")
                    val bitmap = document.openPage(processed).use { page ->
                        val scale = minOf(2.0, OcrPlugin.MAX_SIDE.toDouble() / maxOf(page.width, page.height))
                        Bitmap.createBitmap(maxOf(1, (page.width * scale).toInt()),
                            maxOf(1, (page.height * scale).toInt()), Bitmap.Config.ARGB_8888).also { bitmap ->
                            try {
                                bitmap.eraseColor(Color.WHITE)
                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            } catch (e: Exception) {
                                bitmap.recycle()
                                throw e
                            }
                        }
                    }
                    val text = ocr.recognize(bitmap).trim()
                    processed++
                    if (text.isNotEmpty()) content.append("— 第 ").append(processed).append(" 页 —\n")
                        .append(text).append("\n\n")
                }
                val text = content.toString().trim()
                if (text.isEmpty()) return OcrPlugin.emptyText()
                val limited = total > processed
                val note = if (limited) "PDF 已识别前 $processed 页，共 $total 页" else ""
                return AttachmentExtractor.Result.ok("document", text, text.length, limited, note)
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return OcrPlugin.damaged("cancelled")
        } catch (e: Exception) {
            return OcrPlugin.damaged("PDF could not be read")
        } finally {
            tmp.delete()
        }
    }

    companion object {
        const val MAX_PAGES = 15
    }
}
