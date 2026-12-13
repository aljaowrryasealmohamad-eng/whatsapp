package com.alaseelpro.medicalquality

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.min

internal object ScreenShareFrameBus {
    @Volatile var onFrame: ((String) -> Unit)? = null
    @Volatile var onStopped: ((String?) -> Unit)? = null
}

class ScreenCaptureService : Service() {
    companion object {
        const val ACTION_START = "com.alaseelpro.medicalquality.screen.START"
        const val ACTION_STOP = "com.alaseelpro.medicalquality.screen.STOP"
        const val EXTRA_RESULT_CODE = "projection_result_code"
        const val EXTRA_RESULT_DATA = "projection_result_data"
        private const val CHANNEL_ID = "screen_capture"
        private const val NOTIFICATION_ID = 7110
        @Volatile var isRunning: Boolean = false
            private set
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var worker: HandlerThread? = null
    private var lastFrameAt = 0L
    private var stopping = false
    private var projectionCallback: MediaProjection.Callback? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCapture()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (isRunning || projection != null) {
                    ScreenShareFrameBus.onStopped?.invoke("جلسة مشاركة شاشة موجودة بالفعل")
                    stopSelf()
                    return START_NOT_STICKY
                }
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                @Suppress("DEPRECATION")
                val data = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                if (resultCode != android.app.Activity.RESULT_OK || data == null) {
                    ScreenShareFrameBus.onStopped?.invoke("بيانات موافقة مشاركة الشاشة غير صالحة")
                    stopSelf()
                    return START_NOT_STICKY
                }
                try {
                    startProjectionForeground()
                    beginProjection(resultCode, data)
                } catch (error: Exception) {
                    stopCapture()
                    ScreenShareFrameBus.onStopped?.invoke(error.message ?: "فشل بدء التقاط الشاشة")
                    stopSelf()
                }
            }
            else -> {
                stopCapture()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun startProjectionForeground() {
        val stopIntent = Intent(this, MainActivity::class.java).apply {
            action = "com.alaseelpro.medicalquality.STOP_SCREEN_SHARE"
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val stopPending = PendingIntent.getActivity(
            this, NOTIFICATION_ID + 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("مشاركة الشاشة نشطة")
            .setContentText("يتم بث شاشة الجهاز إلى المكالمة")
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(android.R.drawable.ic_media_pause, "إيقاف المشاركة", stopPending)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun beginProjection(resultCode: Int, data: Intent) {
        val manager = getSystemService(MediaProjectionManager::class.java)
        val activeProjection = manager.getMediaProjection(resultCode, data)
            ?: throw IllegalStateException("تعذر إنشاء جلسة MediaProjection")
        projection = activeProjection
        val thread = HandlerThread("MedicalScreenCapture").apply { start() }
        worker = thread
        val handler = Handler(thread.looper)
        val (width, height, density) = captureSize()
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        imageReader = reader
        reader.setOnImageAvailableListener({ source ->
            val now = System.currentTimeMillis()
            if (now - lastFrameAt < 90L) {
                source.acquireLatestImage()?.close()
                return@setOnImageAvailableListener
            }
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val plane = image.planes[0]
                val buffer: ByteBuffer = plane.buffer
                val pixelStride = plane.pixelStride
                val paddedWidth = width + (plane.rowStride - pixelStride * width) / pixelStride
                val padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
                buffer.rewind()
                padded.copyPixelsFromBuffer(buffer)
                val frame = if (paddedWidth == width) padded else Bitmap.createBitmap(padded, 0, 0, width, height)
                val output = ByteArrayOutputStream()
                frame.compress(Bitmap.CompressFormat.JPEG, 58, output)
                val encoded = android.util.Base64.encodeToString(output.toByteArray(), android.util.Base64.NO_WRAP)
                ScreenShareFrameBus.onFrame?.invoke(encoded)
                lastFrameAt = now
                output.close()
                if (frame !== padded) frame.recycle()
                padded.recycle()
            } catch (_: Exception) {
                // A bad frame is dropped without affecting the call.
            } finally {
                image.close()
            }
        }, handler)

        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                if (!stopping) {
                    stopCapture()
                    ScreenShareFrameBus.onStopped?.invoke(null)
                    stopSelf()
                }
            }
        }
        projectionCallback = callback
        activeProjection.registerCallback(callback, Handler(mainLooper))
        virtualDisplay = activeProjection.createVirtualDisplay(
            "MedicalQualityScreenShare", width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface, null, handler
        ) ?: throw IllegalStateException("تعذر إنشاء VirtualDisplay")
        isRunning = true
    }

    private fun captureSize(): Triple<Int, Int, Int> {
        val metrics = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = (getSystemService(WINDOW_SERVICE) as WindowManager).currentWindowMetrics.bounds
            DisplayMetrics().apply {
                widthPixels = bounds.width()
                heightPixels = bounds.height()
                densityDpi = resources.displayMetrics.densityDpi
            }
        } else {
            @Suppress("DEPRECATION")
            resources.displayMetrics
        }
        val scale = min(1f, min(1280f / metrics.widthPixels, 720f / metrics.heightPixels))
        val width = (metrics.widthPixels * scale).toInt().coerceAtLeast(2) / 2 * 2
        val height = (metrics.heightPixels * scale).toInt().coerceAtLeast(2) / 2 * 2
        return Triple(width, height, metrics.densityDpi)
    }

    private fun stopCapture() {
        if (stopping) return
        stopping = true
        isRunning = false
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        imageReader?.setOnImageAvailableListener(null, null)
        runCatching { imageReader?.close() }
        imageReader = null
        projection?.let { active ->
            projectionCallback?.let { runCatching { active.unregisterCallback(it) } }
            runCatching { active.stop() }
        }
        projection = null
        projectionCallback = null
        worker?.quitSafely()
        worker = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopping = false
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "مشاركة الشاشة", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
