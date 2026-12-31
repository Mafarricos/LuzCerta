package pt.mafarricos.luzcerta.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object OcrHelper {

    suspend fun extractTextFromUri(context: Context, uri: Uri): Result<String> = runCatching {
        val mime = context.contentResolver.getType(uri).orEmpty()
        if (mime.contains("pdf", ignoreCase = true)) {
            extractFromPdf(context, uri)
        } else {
            val image = InputImage.fromFilePath(context, uri)
            recognizeBitmapOrImage(image)
        }
    }

    private suspend fun extractFromPdf(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        // 1. Tenta extrair texto nativo do PDF (100% exato em faturas digitais)
        val nativeText = runCatching {
            PDFBoxResourceLoader.init(context.applicationContext)
            context.contentResolver.openInputStream(uri)?.use { stream ->
                PDDocument.load(stream).use { doc ->
                    PDFTextStripper().apply {
                        sortByPosition = true
                        startPage = 1
                        endPage = minOf(doc.numberOfPages, 3)
                    }.getText(doc)
                }
            }
        }.getOrNull().orEmpty()

        if (nativeText.trim().length > 100) {
            return@withContext nativeText
        }

        // 2. Fallback para OCR se for um PDF digitalizado (imagem)
        val pfd = context.contentResolver.openFileDescriptor(uri, "r")
            ?: error("Não foi possível abrir o PDF")
        pfd.use {
            PdfRenderer(it).use { renderer ->
                val sb = StringBuilder()
                val maxPages = minOf(renderer.pageCount, 3)
                for (i in 0 until maxPages) {
                    renderer.openPage(i).use { page ->
                        val bitmap = Bitmap.createBitmap(
                            page.width * 2,
                            page.height * 2,
                            Bitmap.Config.ARGB_8888
                        )
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val text = recognizeBitmapOrImage(InputImage.fromBitmap(bitmap, 0))
                        sb.appendLine("--- Página ${i + 1} ---")
                        sb.appendLine(text)
                        bitmap.recycle()
                    }
                }
                sb.toString()
            }
        }
    }

    suspend fun extractBestPageBitmap(context: Context, uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        val mime = context.contentResolver.getType(uri).orEmpty()
        if (mime.contains("pdf", ignoreCase = true)) {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return@withContext null
            pfd.use {
                PdfRenderer(it).use { renderer ->
                    val targetPage = if (renderer.pageCount >= 2) 1 else 0
                    renderer.openPage(targetPage).use { page ->
                        val bmp = Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
            }
        } else {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        }
    }

    private suspend fun recognizeBitmapOrImage(image: InputImage): String =
        suspendCancellableCoroutine { cont ->
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            recognizer.process(image)
                .addOnSuccessListener { result ->
                    val lines = result.textBlocks.flatMap { it.lines }
                        .sortedBy { it.boundingBox?.top ?: 0 }
                    val grouped = mutableListOf<MutableList<com.google.mlkit.vision.text.Text.Line>>()
                    for (line in lines) {
                        val top = line.boundingBox?.top ?: 0
                        val lastGroup = grouped.lastOrNull()
                        val lastTop = lastGroup?.firstOrNull()?.boundingBox?.top ?: -1000
                        if (lastGroup != null && kotlin.math.abs(top - lastTop) <= 30) {
                            lastGroup.add(line)
                        } else {
                            grouped.add(mutableListOf(line))
                        }
                    }
                    val orderedText = grouped.joinToString("\n") { row ->
                        row.sortedBy { it.boundingBox?.left ?: 0 }.joinToString(" ") { it.text }
                    }
                    recognizer.close()
                    cont.resume(orderedText.ifBlank { result.text })
                }
                .addOnFailureListener { e -> recognizer.close(); cont.resumeWithException(e) }
        }
}
