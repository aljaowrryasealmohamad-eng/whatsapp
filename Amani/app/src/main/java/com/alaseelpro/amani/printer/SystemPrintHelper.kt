package com.alaseelpro.amani.printer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Sends an already-rendered invoice PDF to Android's installed print services.
 * The Android print UI is responsible for discovering and selecting available services.
 */
object SystemPrintHelper {
    fun printPdf(context: Context, pdfFile: File, paperWidthMm: Int) {
        require(pdfFile.isFile && pdfFile.length() > 0L) { "ملف PDF غير موجود أو فارغ" }
        require(paperWidthMm == 58 || paperWidthMm == 80 || paperWidthMm == 210) {
            "مقاس الورق غير مدعوم"
        }
        var current: Context? = context
        var activity: Activity? = null
        while (current != null) {
            if (current is Activity) {
                activity = current
                break
            }
            current = (current as? ContextWrapper)?.baseContext
        }
        val hostActivity = activity
            ?: throw IllegalArgumentException("يلزم سياق Activity لفتح شاشة الطباعة")
        val printManager = hostActivity.getSystemService(Context.PRINT_SERVICE) as? PrintManager
            ?: error("خدمة الطباعة غير متاحة على هذا الجهاز")

        val attributes = PrintAttributes.Builder()
            .setMediaSize(
                if (paperWidthMm == 210) PrintAttributes.MediaSize.ISO_A4
                else PrintAttributes.MediaSize.UNKNOWN_PORTRAIT
            )
            .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
            .build()

        val adapter = PdfFilePrintAdapter(pdfFile)
        printManager.print("فاتورة-${pdfFile.nameWithoutExtension}", adapter, attributes)
    }

    private class PdfFilePrintAdapter(private val source: File) : PrintDocumentAdapter() {
        override fun onLayout(
            oldAttributes: PrintAttributes?,
            newAttributes: PrintAttributes,
            cancellationSignal: CancellationSignal,
            callback: LayoutResultCallback,
            extras: android.os.Bundle?
        ) {
            if (cancellationSignal.isCanceled) {
                callback.onLayoutCancelled()
                return
            }
            val info = PrintDocumentInfo.Builder(source.name)
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                .setPageCount(PrintDocumentInfo.PAGE_COUNT_UNKNOWN)
                .build()
            callback.onLayoutFinished(info, oldAttributes != newAttributes)
        }

        override fun onWrite(
            pages: Array<out PageRange>,
            destination: ParcelFileDescriptor,
            cancellationSignal: CancellationSignal,
            callback: WriteResultCallback
        ) {
            if (cancellationSignal.isCanceled) {
                callback.onWriteCancelled()
                return
            }
            try {
                FileInputStream(source).use { input ->
                    FileOutputStream(destination.fileDescriptor).use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            if (cancellationSignal.isCanceled) {
                                callback.onWriteCancelled()
                                return
                            }
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                        output.flush()
                    }
                }
                callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (error: Exception) {
                callback.onWriteFailed(error.localizedMessage ?: "تعذر إرسال ملف PDF للطباعة")
            }
        }
    }
}
