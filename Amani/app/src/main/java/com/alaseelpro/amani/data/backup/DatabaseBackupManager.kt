package com.alaseelpro.amani.data.backup

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.alaseelpro.amani.BuildConfig
import com.alaseelpro.amani.MainActivity
import com.alaseelpro.amani.data.local.PosDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object DatabaseBackupManager {
    const val MASTER_FILE_NAME = "arjwan_master.db"
    private const val DATABASE_FILE_NAME = "arjwan_alkhair_pos.db"
    private const val PREFS_NAME = "amani_database_backup"
    private const val PREF_TREE_URI = "persistent_db_tree_uri"
    private const val PREF_LAST_UPDATED = "persistent_db_last_updated"
    private val backupMutex = Mutex()
    private val sqliteHeader = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    fun isValidSqliteHeader(bytes: ByteArray): Boolean =
        bytes.size >= sqliteHeader.size && sqliteHeader.indices.all { bytes[it] == sqliteHeader[it] }

    fun getFixedMasterDbFile(): File {
        val docs = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        val dir = File(docs, "ArjwanAlkhair")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, MASTER_FILE_NAME)
    }

    fun hasAllFilesAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else true

    private fun isValidSqliteFile(file: File): Boolean {
        if (!file.isFile || file.length() <= sqliteHeader.size) return false
        val header = ByteArray(sqliteHeader.size)
        FileInputStream(file).use { input ->
            var offset = 0
            while (offset < header.size) {
                val count = input.read(header, offset, header.size - offset)
                if (count < 0) break
                offset += count
            }
            if (offset != header.size || !isValidSqliteHeader(header)) return false
        }
        return runCatching {
            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { candidate ->
                candidate.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                    cursor.moveToFirst() && cursor.getString(0) == "ok"
                }
            }
        }.getOrDefault(false)
    }

    suspend fun autoRestoreIfFreshInstall(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (BuildConfig.IS_BRANCH_APP || !hasAllFilesAccess()) return@withContext false
        backupMutex.withLock {
            val appContext = context.applicationContext
            val databaseFile = appContext.getDatabasePath(DATABASE_FILE_NAME)
            if (databaseFile.isFile && databaseFile.length() > 0L) return@withLock false
            val source = getFixedMasterDbFile()
            if (!isValidSqliteFile(source)) return@withLock false

            val parent = databaseFile.parentFile ?: return@withLock false
            check(parent.exists() || parent.mkdirs()) { "تعذر إنشاء مجلد قاعدة البيانات الداخلية" }
            val staging = File(parent, "$DATABASE_FILE_NAME.restore.tmp")
            try {
                PosDatabase.closeAndResetInstance()
                FileInputStream(source).use { input ->
                    FileOutputStream(staging).use { output ->
                        input.copyTo(output)
                        output.flush()
                        output.fd.sync()
                    }
                }
                check(isValidSqliteFile(staging)) { "تعذر التحقق من سلامة نسخة قاعدة البيانات المستعادة" }
                appContext.getDatabasePath("$DATABASE_FILE_NAME-wal").delete()
                appContext.getDatabasePath("$DATABASE_FILE_NAME-shm").delete()
                appContext.getDatabasePath("$DATABASE_FILE_NAME-journal").delete()
                if (databaseFile.exists()) check(databaseFile.delete()) { "تعذر إزالة ملف قاعدة البيانات الفارغ" }
                check(staging.renameTo(databaseFile)) { "تعذر نقل قاعدة البيانات المستعادة إلى مسارها الداخلي" }
                true
            } finally {
                staging.delete()
            }
        }
    }

    suspend fun autoSyncToFixedFile(context: Context): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            check(!BuildConfig.IS_BRANCH_APP) { "الحفظ الدائم متاح في التطبيق الرئيسي فقط" }
            check(hasAllFilesAccess()) { "يلزم تفعيل إذن الوصول إلى جميع الملفات" }
            backupMutex.withLock {
                val appContext = context.applicationContext
                val source = checkpointDatabase(appContext)
                val target = getFixedMasterDbFile()
                val parent = target.parentFile ?: error("تعذر تحديد مجلد الحفظ الدائم")
                check(parent.exists() || parent.mkdirs()) { "تعذر إنشاء مجلد الحفظ الدائم" }
                val temp = File(parent, "$MASTER_FILE_NAME.tmp")
                val previous = File(parent, "$MASTER_FILE_NAME.previous.tmp")
                check(!target.exists() || isValidSqliteFile(target)) {
                    "ملف النسخة الدائمة موجود لكنه غير سليم؛ تم إيقاف الاستبدال لحماية بياناتك"
                }
                temp.delete()
                previous.delete()
                try {
                    FileInputStream(source).use { input ->
                        FileOutputStream(temp).use { output ->
                            input.copyTo(output)
                            output.flush()
                            output.fd.sync()
                        }
                    }
                    check(isValidSqliteFile(temp)) { "نسخة قاعدة البيانات المؤقتة غير سليمة" }
                    if (target.exists()) {
                        check(target.renameTo(previous)) { "تعذر تجهيز النسخة الدائمة السابقة للاستبدال" }
                    }
                    if (!temp.renameTo(target)) {
                        if (previous.exists()) previous.renameTo(target)
                        error("تعذر تثبيت ملف قاعدة البيانات الدائم")
                    }
                    previous.delete()
                    preferences(appContext).edit().putLong(PREF_LAST_UPDATED, System.currentTimeMillis()).apply()
                    MASTER_FILE_NAME
                } finally {
                    temp.delete()
                    if (previous.exists() && !target.exists()) previous.renameTo(target)
                    previous.delete()
                }
            }
        }
    }

    fun savePersistentTreeUri(context: Context, uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(uri, flags)
        preferences(context).edit().putString(PREF_TREE_URI, uri.toString()).apply()
    }

    fun getPersistentTreeUri(context: Context): Uri? =
        preferences(context).getString(PREF_TREE_URI, null)?.let(Uri::parse)

    fun getLastUpdatedAt(context: Context): Long =
        preferences(context).getLong(PREF_LAST_UPDATED, 0L)

    fun hasPersistentTree(context: Context): Boolean = getPersistentTreeUri(context) != null

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun checkpointDatabase(context: Context): File {
        check(!BuildConfig.IS_BRANCH_APP) { "النسخ الاحتياطي متاح في التطبيق الرئيسي فقط" }
        val database = PosDatabase.getInstance(context.applicationContext)
        database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(FULL)").use { cursor ->
            check(cursor.moveToFirst()) { "تعذر التحقق من اكتمال WAL checkpoint" }
            check(cursor.getInt(0) == 0) { "قاعدة البيانات مشغولة؛ تعذر دمج سجل WAL بالكامل" }
        }
        val dbFile = context.applicationContext.getDatabasePath(DATABASE_FILE_NAME)
        check(dbFile.isFile && dbFile.length() > 0L) { "ملف قاعدة البيانات غير موجود أو فارغ" }
        return dbFile
    }

    suspend fun syncToPersistentMasterFile(context: Context): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                check(!BuildConfig.IS_BRANCH_APP) { "النسخ الاحتياطي متاح في التطبيق الرئيسي فقط" }
                backupMutex.withLock {
                    val appContext = context.applicationContext
                    val treeUri = getPersistentTreeUri(appContext)
                        ?: error("لم يتم ربط مجلد الملف الدائم")
                    val source = checkpointDatabase(appContext)
                    val resolver = appContext.contentResolver
                    val treeId = DocumentsContract.getTreeDocumentId(treeUri)
                    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeId)
                    var targetUri: Uri? = null
                    resolver.query(
                        childrenUri,
                        arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                        null, null, null
                    )?.use { cursor ->
                        val idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                        val nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                        while (cursor.moveToNext()) {
                            if (cursor.getString(nameColumn) == MASTER_FILE_NAME) {
                                targetUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, cursor.getString(idColumn))
                                break
                            }
                        }
                    }
                    if (targetUri == null) {
                        targetUri = DocumentsContract.createDocument(
                            resolver, treeUri, "application/vnd.sqlite3", MASTER_FILE_NAME
                        ) ?: error("تعذر إنشاء ملف $MASTER_FILE_NAME داخل المجلد المحدد")
                    }

                    val descriptor = resolver.openFileDescriptor(targetUri!!, "rwt")
                        ?: error("تعذر فتح ملف النسخة الدائمة للكتابة")
                    descriptor.use { pfd ->
                        val output = FileOutputStream(pfd.fileDescriptor)
                        FileInputStream(source).use { input -> input.copyTo(output) }
                        output.flush()
                        output.fd.sync()
                    }
                    val updatedAt = System.currentTimeMillis()
                    preferences(appContext).edit().putLong(PREF_LAST_UPDATED, updatedAt).apply()
                    MASTER_FILE_NAME
                }
            }
        }

    suspend fun exportBackupToDownloads(context: Context): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                check(!BuildConfig.IS_BRANCH_APP) { "التصدير متاح في التطبيق الرئيسي فقط" }
                backupMutex.withLock {
                    val source = checkpointDatabase(context.applicationContext)
                    val stamp = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(Date())
                    val fileName = "Arjwan_Backup_$stamp.db"
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val values = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                            put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.sqlite3")
                            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AmaniBackups")
                            put(MediaStore.MediaColumns.IS_PENDING, 1)
                        }
                        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                            ?: error("تعذر إنشاء النسخة داخل التنزيلات")
                        try {
                            context.contentResolver.openOutputStream(uri, "w")?.use { output ->
                                FileInputStream(source).use { input -> input.copyTo(output) }
                                output.flush()
                            } ?: error("تعذر فتح ملف النسخة داخل التنزيلات")
                            val completed = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                            context.contentResolver.update(uri, completed, null, null)
                        } catch (error: Throwable) {
                            context.contentResolver.delete(uri, null, null)
                            throw error
                        }
                        File(
                            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                            "AmaniBackups/$fileName"
                        )
                    } else {
                        val folder = File(
                            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                            "AmaniBackups"
                        )
                        check(folder.exists() || folder.mkdirs()) { "تعذر إنشاء مجلد النسخ الاحتياطية" }
                        val destination = File(folder, fileName)
                        FileInputStream(source).use { input ->
                            FileOutputStream(destination).use { output ->
                                input.copyTo(output)
                                output.fd.sync()
                            }
                        }
                        destination
                    }
                }
            }
        }

    suspend fun shareBackupFile(context: Context) = withContext(Dispatchers.IO) {
        backupMutex.withLock {
            val appContext = context.applicationContext
            val source = checkpointDatabase(appContext)
            val folder = File(appContext.cacheDir, "invoices")
            check(folder.exists() || folder.mkdirs()) { "تعذر إنشاء مجلد المشاركة المؤقت" }
            val sharedFile = File(folder, MASTER_FILE_NAME)
            FileInputStream(source).use { input ->
                FileOutputStream(sharedFile).use { output ->
                    input.copyTo(output)
                    output.fd.sync()
                }
            }
            val contentUri = FileProvider.getUriForFile(
                appContext, appContext.packageName + ".fileprovider", sharedFile
            )
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.sqlite3"
                putExtra(Intent.EXTRA_STREAM, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            withContext(Dispatchers.Main.immediate) {
                context.startActivity(Intent.createChooser(sendIntent, "مشاركة نسخة قاعدة بيانات أرجوان الخير").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
        }
    }

    suspend fun restoreFromUri(context: Context, uri: Uri): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                check(!BuildConfig.IS_BRANCH_APP) { "الاستعادة متاحة في التطبيق الرئيسي فقط" }
                val appContext = context.applicationContext
                backupMutex.withLock {
                    val staging = File(appContext.cacheDir, "database_restore_${System.currentTimeMillis()}.db")
                    try {
                        val input = appContext.contentResolver.openInputStream(uri)
                            ?: error("تعذر قراءة ملف قاعدة البيانات المحدد")
                        input.use { source ->
                            FileOutputStream(staging).use { output ->
                                source.copyTo(output)
                                output.fd.sync()
                            }
                        }
                        val header = ByteArray(sqliteHeader.size)
                        FileInputStream(staging).use { inputStream ->
                            var offset = 0
                            while (offset < header.size) {
                                val count = inputStream.read(header, offset, header.size - offset)
                                if (count < 0) break
                                offset += count
                            }
                            check(offset == header.size && isValidSqliteHeader(header)) {
                                "الملف المحدد ليس قاعدة بيانات SQLite صالحة"
                            }
                        }
                        check(staging.length() > sqliteHeader.size) { "ملف قاعدة البيانات فارغ أو غير مكتمل" }
                        SQLiteDatabase.openDatabase(staging.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { candidate ->
                            candidate.rawQuery("PRAGMA integrity_check", null).use { integrity ->
                                check(integrity.moveToFirst() && integrity.getString(0) == "ok") {
                                    "ملف قاعدة البيانات تالف ولا يمكن استعادته"
                                }
                            }
                        }

                        val databaseFile = appContext.getDatabasePath(DATABASE_FILE_NAME)
                        val databaseDirectory = databaseFile.parentFile
                            ?: error("تعذر تحديد مجلد قاعدة البيانات")
                        val replacement = File(databaseDirectory, "$DATABASE_FILE_NAME.restore")
                        check(staging.copyTo(replacement, overwrite = true).length() == staging.length()) {
                            "تعذر تجهيز ملف الاستعادة كاملاً"
                        }
                        java.io.RandomAccessFile(replacement, "rw").use { it.fd.sync() }
                        PosDatabase.closeAndResetInstance()
                        try {
                            File(appContext.getDatabasePath("$DATABASE_FILE_NAME-wal").absolutePath).delete()
                            File(appContext.getDatabasePath("$DATABASE_FILE_NAME-shm").absolutePath).delete()
                            File(appContext.getDatabasePath("$DATABASE_FILE_NAME-journal").absolutePath).delete()
                            Files.move(
                                replacement.toPath(),
                                databaseFile.toPath(),
                                StandardCopyOption.REPLACE_EXISTING
                            )
                        } catch (restoreError: Throwable) {
                            if (databaseFile.exists()) PosDatabase.getInstance(appContext)
                            throw restoreError
                        }
                    } finally {
                        staging.delete()
                    }
                }
                val restart = Intent(appContext, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                appContext.startActivity(restart)
            }
        }
}
