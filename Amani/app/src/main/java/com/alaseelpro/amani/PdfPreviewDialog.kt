package com.alaseelpro.amani

import android.content.Context
import android.content.Intent\nimport android.content.ContentValues\nimport android.os.Build\nimport android.provider.MediaStore\nimport android.widget.Toast
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

@Composable
fun PdfPreviewDialog(file: File, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val pages = remember(file.absolutePath) { mutableStateListOf<Bitmap>() }
    LaunchedEffect(file.absolutePath) {
        val rendered = withContext(Dispatchers.IO) {
            val output = mutableListOf<Bitmap>()
            if (file.isFile && file.length() > 0L) {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                    PdfRenderer(descriptor).use { renderer ->
                        for (index in 0 until renderer.pageCount) {
                            renderer.openPage(index).use { page ->
                                val scale = (1440f / page.width).coerceAtLeast(1f)
                                val bitmap = Bitmap.createBitmap(
                                    (page.width * scale).toInt().coerceAtLeast(1),
                                    (page.height * scale).toInt().coerceAtLeast(1),
                                    Bitmap.Config.ARGB_8888
                                )
                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                output += bitmap
                            }
                        }
                    }
                }
            }
            output
        }
        pages.clear()
        pages.addAll(rendered)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("معاينة PDF") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                if (pages.isEmpty()) Text("جارٍ تحميل صفحات PDF أو أن الملف غير صالح")
                else LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(pages) { bitmap ->
                        Image(bitmap.asImageBitmap(), contentDescription = "صفحة PDF", modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        },
        confirmButton = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = { printPdf(context, file) }, modifier = Modifier.weight(1f)) { Text("طباعة") }
                    OutlinedButton(onClick = { savePdf(context, file) }, modifier = Modifier.weight(1f)) { Text("حفظ PDF") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { sharePdf(context, file) }, modifier = Modifier.weight(1f)) { Text("مشاركة PDF") }
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إغلاق") }
                }
            }
        }
    )
}

private fun providerUri(context: Context, file: File) =
    FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)

private fun sharePdf(context: Context, file: File) {
    val uri = providerUri(context, file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "مشاركة PDF"))
}

private fun savePdf(context: Context, source: File) {
    runCatching {
        val displayName = source.nameWithoutExtension + "-preview.pdf"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${android.os.Environment.DIRECTORY_DOWNLOADS}/AmaniPreviews")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("تعذر إنشاء ملف PDF في التنزيلات")
            try {
                resolver.openOutputStream(uri)?.use { output ->
                    FileInputStream(source).use { input -> input.copyTo(output) }
                } ?: error("تعذر فتح ملف PDF للحفظ")
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (error: Exception) {
                resolver.delete(uri, null, null)
                throw error
            }
        } else {
            @Suppress("DEPRECATION")
            val folder = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "AmaniPreviews")
            check(folder.exists() || folder.mkdirs()) { "تعذر إنشاء مجلد الحفظ" }
            val target = File(folder, displayName)
            FileInputStream(source).use { input -> FileOutputStream(target).use { output -> input.copyTo(output); output.fd.sync() } }
        }
        Toast.makeText(context, "تم حفظ PDF في Downloads/AmaniPreviews", Toast.LENGTH_LONG).show()
    }.onFailure {
        Toast.makeText(context, it.localizedMessage ?: "تعذر حفظ PDF", Toast.LENGTH_LONG).show()
    }
}

private fun printPdf(context: Context, file: File) {
    val manager = context.getSystemService(Context.PRINT_SERVICE) as PrintManager
    manager.print(file.nameWithoutExtension, object : PrintDocumentAdapter() {
        override fun onLayout(oldAttributes: PrintAttributes?, newAttributes: PrintAttributes?, cancellationSignal: CancellationSignal?,
            callback: LayoutResultCallback, extras: Bundle?) {
            if (cancellationSignal?.isCanceled == true) {
                callback.onLayoutCancelled()
                return
            }
            callback.onLayoutFinished(
                PrintDocumentInfo.Builder(file.name).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                    .setPageCount(PrintDocumentInfo.PAGE_COUNT_UNKNOWN).build(), true
            )
        }

        override fun onWrite(pages: Array<out PageRange>?, destination: ParcelFileDescriptor,
            cancellationSignal: CancellationSignal?, callback: WriteResultCallback) {
            try {
                if (cancellationSignal?.isCanceled == true) {
                    callback.onWriteCancelled()
                    return
                }
                FileInputStream(file).use { input ->
                    FileOutputStream(destination.fileDescriptor).use { output -> input.copyTo(output); output.flush() }
                }
                callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (error: Exception) {
                callback.onWriteFailed(error.localizedMessage)
            } finally {
                runCatching { destination.close() }
            }
        }
    }, null)
}
