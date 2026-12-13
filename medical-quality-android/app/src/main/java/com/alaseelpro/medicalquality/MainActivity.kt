package com.alaseelpro.medicalquality

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.media.projection.MediaProjectionManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import android.os.Build
import android.os.Bundle
import android.print.PrintAttributes
import android.print.PrintManager
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.URLUtil
import android.widget.Button
import android.widget.FrameLayout
import androidx.core.content.FileProvider
import java.io.File
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

class MainActivity : FragmentActivity() {
    companion object {
        const val TRUSTED_ORIGIN = "https://alaseelpro-production.onrender.com"
        const val ADMIN_URL = "$TRUSTED_ORIGIN/admin/"
        private const val BRIDGE_NAME = "AndroidBridge"
        private const val TAG = "MedicalQualityNative"
        private const val ACTION_END_CALL = "com.alaseelpro.medicalquality.END_CALL"
        private const val ACTION_STOP_SCREEN_SHARE = "com.alaseelpro.medicalquality.STOP_SCREEN_SHARE"
        private const val FILE_NOTIFICATION_CHANNEL = "native_files"
        private const val FILE_NOTIFICATION_ID = 4107
        private val ALLOWED_WEB_RESOURCES = setOf(
            PermissionRequest.RESOURCE_VIDEO_CAPTURE,
            PermissionRequest.RESOURCE_AUDIO_CAPTURE
        )
    }

    private lateinit var webView: WebView
    private lateinit var speakerButton: Button
    private lateinit var audioController: CallAudioController
    private var pendingWebPermission: PermissionRequest? = null
    private var pendingFileChooser: ValueCallback<Array<Uri>>? = null
    private var cameraOutputUri: Uri? = null
    private var cameraOutputFile: File? = null
    private var pendingFileNotification: Triple<Uri, String, String>? = null
    private var biometricPromptVisible = false
    private var hasPassedInitialLock = false
    private var shouldRelockOnResume = false
    private val callState = CallLifecycleState()
    private val callActive: Boolean get() = callState.isActive
    private var speakerSelected = true
    private var pageLoaded = false
    private var pendingNotificationPermission = false
    private val pendingNativeEvents = linkedMapOf<String, String>()
    private var screenShareRequestPending = false

    private val mediaPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            completeWebPermissionRequest()
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            pendingNotificationPermission = false
            if (granted) startCallInfrastructure()
            else dispatchNativeEvent("native-call-start-rejected")
        }

    private val fileNotificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val pending = pendingFileNotification
            pendingFileNotification = null
            if (granted && pending != null) showFileReadyNotification(pending.first, pending.second, pending.third)
        }


    private val screenCaptureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            screenShareRequestPending = false
            if (!callActive || !isTrusted(Uri.parse(webView.url ?: ""))) {
                dispatchNativeEvent("native-screen-share-failed", JSONObject().put("message", "انتهت المكالمة أو غادرت الصفحة قبل منح الإذن").toString())
                return@registerForActivityResult
            }
            if (result.resultCode != RESULT_OK || result.data == null) {
                dispatchNativeEvent("native-screen-share-failed", JSONObject().put("message", "رفض المستخدم إذن مشاركة الشاشة").toString())
                return@registerForActivityResult
            }
            try {
                val service = Intent(this, ScreenCaptureService::class.java).apply {
                    action = ScreenCaptureService.ACTION_START
                    putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, result.data)
                }
                ContextCompat.startForegroundService(this, service)
            } catch (error: Exception) {
                dispatchNativeEvent("native-screen-share-failed", JSONObject().put("message", error.message ?: "تعذر بدء خدمة مشاركة الشاشة").toString())
            }
        }

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = pendingFileChooser
            pendingFileChooser = null
            val captured = cameraOutputFile?.takeIf {
                result.resultCode == RESULT_OK && it.exists() && it.length() > 0L
            }
            val uris = when {
                captured != null -> cameraOutputUri?.let { arrayOf(it) }
                result.resultCode != RESULT_OK -> null
                result.data?.clipData != null -> {
                    val clip = result.data!!.clipData!!
                    Array(clip.itemCount) { index -> clip.getItemAt(index).uri }
                }
                result.data?.data != null -> arrayOf(result.data!!.data!!)
                else -> null
            }
            callback?.onReceiveValue(uris)
            cameraOutputUri = null
            cameraOutputFile?.delete()
            cameraOutputFile = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        audioController = CallAudioController(this) { route ->
            speakerSelected = route == CallAudioController.Route.SPEAKER
            updateSpeakerButton()
        }
        val root = FrameLayout(this)
        webView = WebView(this)
        root.addView(webView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        speakerButton = Button(this).apply {
            text = "مكبر الصوت"
            contentDescription = "تبديل بين مكبر الصوت وسماعة الأذن"
            visibility = View.GONE
            setOnClickListener { toggleSpeakerRoute() }
        }
        val buttonParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply {
            bottomMargin = (20 * resources.displayMetrics.density).toInt()
        }
        root.addView(speakerButton, buttonParams)
        setContentView(root)
        ScreenShareFrameBus.onFrame = { frame ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed && pageLoaded && isTrusted(Uri.parse(webView.url ?: ""))) {
                    webView.evaluateJavascript(
                        "window.__nativeScreenShareFrame && window.__nativeScreenShareFrame(" + JSONObject.quote(frame) + ");",
                        null
                    )
                }
            }
        }
        ScreenShareFrameBus.onStopped = { reason ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    if (reason != null) dispatchNativeEvent("native-screen-share-failed", JSONObject().put("message", reason).toString())
                    else webView.evaluateJavascript("window.__nativeScreenShareStopped && window.__nativeScreenShareStopped();", null)
                }
            }
        }
        configureWebView(savedInstanceState)
        showLocalLock()
        handleIntent(intent)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(savedInstanceState: Bundle?) {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
            flush()
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                pageLoaded = false
                if (!isTrusted(Uri.parse(url))) stopScreenShare(notifyWeb = false)
            }

            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                if (isTrusted(Uri.parse(url))) {
                    installWebNativeCommands()
                    pageLoaded = true
                    val queued = pendingNativeEvents.toList()
                    pendingNativeEvents.clear()
                    queued.forEach { (name, detail) -> dispatchNativeEvent(name, detail) }
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                if (isTrusted(uri)) return false
                stopScreenShare(notifyWeb = false)
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                return true
            }
        }
        webView.setDownloadListener(DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            handleDownload(url, userAgent, contentDisposition, mimeType)
        })
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                if (filePathCallback == null) return false
                pendingFileChooser?.onReceiveValue(null)
                pendingFileChooser = filePathCallback
                if (view?.url == null || !isTrusted(Uri.parse(view.url))) {
                    pendingFileChooser = null
                    filePathCallback.onReceiveValue(null)
                    return true
                }
                return try {
                    val allowMultiple = fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                    val types = fileChooserParams?.acceptTypes.orEmpty()
                        .flatMap { it.split(",") }.map { it.trim() }.filter { it.isNotBlank() }
                    val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = types.firstOrNull() ?: "*/*"
                        if (types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple)
                    }
                    val camera = createCameraCaptureIntent()
                    val chooser = Intent.createChooser(picker, "اختيار ملف أو التقاط صورة")
                    if (camera != null) chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(camera))
                    fileChooserLauncher.launch(chooser)
                    true
                } catch (_: Exception) {
                    pendingFileChooser = null
                    filePathCallback.onReceiveValue(null)
                    true
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    val origin = request.origin
                    val resources = request.resources.toSet()
                    if (!isTrustedOrigin(origin) || resources.isEmpty() ||
                        resources.any { it !in ALLOWED_WEB_RESOURCES }
                    ) {
                        request.deny()
                        return@runOnUiThread
                    }
                    pendingWebPermission?.takeIf { it !== request }?.deny()
                    pendingWebPermission = request
                    val required = buildList {
                        if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in resources) add(Manifest.permission.CAMERA)
                        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in resources) add(Manifest.permission.RECORD_AUDIO)
                    }.distinct()
                    val missing = required.filter {
                        ContextCompat.checkSelfPermission(this@MainActivity, it) != PackageManager.PERMISSION_GRANTED
                    }
                    if (missing.isEmpty()) completeWebPermissionRequest()
                    else mediaPermissionLauncher.launch(missing.toTypedArray())
                }
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest) {
                if (pendingWebPermission === request) pendingWebPermission = null
            }
        }
        installOriginRestrictedBridge()
        if (savedInstanceState == null) webView.loadUrl(ADMIN_URL)
        else webView.restoreState(savedInstanceState)
    }

    private fun installOriginRestrictedBridge() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        WebViewCompat.addWebMessageListener(webView, BRIDGE_NAME, setOf(TRUSTED_ORIGIN)) {
                _, message, sourceOrigin, isMainFrame, _ ->
            if (!isMainFrame || !isTrustedOrigin(sourceOrigin)) return@addWebMessageListener
            val raw = message.data ?: return@addWebMessageListener
            val messageType = runCatching { JSONObject(raw).optString("type") }.getOrNull()
            if (messageType == "setAudioRoute" || messageType == "startScreenShare") {
                Log.d(TAG, "Received web command: $messageType payload=$raw")
            }
            val payload = runCatching { JSONObject(raw) }.getOrNull() ?: return@addWebMessageListener
            when (val messageState = BridgeMessage.parse(payload)) {
                is BridgeMessage.CallState -> {
                    if (messageState.active) beginCall() else endCall()
                }
                is BridgeMessage.AudioRoute -> {
                    if (callActive) audioController.select(messageState.route)
                }
                is BridgeMessage.FilePayload -> saveBridgeFile(
                    messageState,
                    shareAfterSave = messageState is BridgeMessage.ShareFile
                )
                is BridgeMessage.ShareContent -> shareContent(messageState.title, messageState.text)
                BridgeMessage.PrintPage -> printPage()
                BridgeMessage.StartScreenShare -> startScreenShare()
                BridgeMessage.StopScreenShare -> stopScreenShare()
                BridgeMessage.NativeReady -> Unit
                null -> Unit
            }
        }
        // The bridge is announced from onPageFinished after its capabilities are installed.
    }

    private fun isTrustedOrigin(uri: Uri): Boolean =
        TrustedOriginPolicy.isTrusted(uri.toString(), TRUSTED_ORIGIN)

    private fun effectivePort(uri: Uri): Int =
        if (uri.port != -1) uri.port else if (uri.scheme == "https") 443 else 80

    private fun isTrusted(uri: Uri): Boolean = isTrustedOrigin(uri)

    private fun createCameraCaptureIntent(): Intent? = try {
        val directory = File(cacheDir, "native-files").apply { mkdirs() }
        val file = File.createTempFile("web-camera-", ".jpg", directory)
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        cameraOutputFile = file
        cameraOutputUri = uri
        Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    } catch (_: Exception) { null }

    private fun handleDownload(url: String, userAgent: String?, contentDisposition: String?, mimeType: String?) {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
        if (!isTrusted(Uri.parse(webView.url ?: return)) || uri.scheme !in setOf("http", "https")) return
        try {
            val request = DownloadManager.Request(uri).apply {
                setTitle(URLUtil.guessFileName(url, contentDisposition, mimeType))
                setDescription("جارٍ تنزيل الملف")
                setMimeType(mimeType ?: "application/octet-stream")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setAllowedOverMetered(true)
                setAllowedOverRoaming(false)
                CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }?.let { addRequestHeader("Cookie", it) }
                (userAgent ?: webView.settings.userAgentString).takeIf { it.isNotBlank() }?.let { addRequestHeader("User-Agent", it) }
            }
            getSystemService(DownloadManager::class.java).enqueue(request)
        } catch (_: Exception) { dispatchNativeEvent("native-download-failed") }
    }

    private fun installWebNativeCommands() {
        val adapter = assets.open("native-screen-share.js").bufferedReader().use { it.readText() }
        webView.evaluateJavascript(adapter, null)
        val script = """
            (function() {
              var bridge = window.AndroidBridge;
              if (!bridge) return;
              var captureSupported = typeof HTMLCanvasElement !== 'undefined' && typeof HTMLCanvasElement.prototype.captureStream === 'function';
              bridge.capabilities = { screenCapture: captureSupported };
              function announceNativeReady() {
                bridge.capabilities = { screenCapture: captureSupported };
                window.dispatchEvent(new CustomEvent('native-container-ready', {
                  detail: { platform: 'android', capabilities: { screenCapture: captureSupported } }
                }));
              }
              if (!window.__nativeReadyHookInstalled) {
                window.__nativeReadyHookInstalled = true;
                ['pushState', 'replaceState'].forEach(function(method) {
                  var original = history[method];
                  history[method] = function() {
                    var result = original.apply(this, arguments);
                    announceNativeReady();
                    return result;
                  };
                });
                window.addEventListener('popstate', announceNativeReady);
                window.addEventListener('hashchange', announceNativeReady);
              }
              announceNativeReady();
              window.setTimeout(announceNativeReady, 1000);
              if (window.__nativeCapabilitiesInstalled) return;
              window.__nativeCapabilitiesInstalled = true;
              function saveUrl(url, name) {
                fetch(url).then(function(r) { return r.blob(); }).then(function(blob) {
                  if (!blob || blob.size <= 0 || blob.size > 20971520) return;
                  var reader = new FileReader();
                  reader.onload = function() {
                    var data = String(reader.result || ''), comma = data.indexOf(',');
                    if (comma < 0) return;
                    window.AndroidBridge.postMessage(JSON.stringify({
                      type:'saveDataFile', displayName:name || 'download',
                      mimeType:blob.type || 'application/octet-stream', base64:data.substring(comma + 1)
                    }));
                  };
                  reader.readAsDataURL(blob);
                }).catch(function(){});
              }
              document.addEventListener('click', function(event) {
                var link = event.target && event.target.closest ? event.target.closest('a[download]') : null;
                if (!link) return;
                var href = link.href || '';
                if (href.indexOf('blob:') === 0 || href.indexOf('data:') === 0) {
                  event.preventDefault();
                  saveUrl(href, link.download || 'download');
                }
              }, true);
              window.print = function() {
                window.AndroidBridge.postMessage(JSON.stringify({type:'printPage'}));
              };
            })();
        """.trimIndent()
        webView.evaluateJavascript(script, null)
    }

    private fun saveBridgeFile(command: BridgeMessage.FilePayload, shareAfterSave: Boolean) {
        if (!isTrusted(Uri.parse(webView.url ?: return))) return
        try {
            val bytes = android.util.Base64.decode(command.base64, android.util.Base64.DEFAULT)
            val uri = NativeFileStore.saveForOpen(this, command.displayName, command.mimeType, bytes)
            if (shareAfterSave) shareFile(uri, command.mimeType, command.displayName)
            else showOrRequestFileNotification(uri, command.mimeType, command.displayName)
        } catch (_: Exception) { dispatchNativeEvent("native-file-save-failed") }
    }

    private fun shareContent(title: String, text: String) {
        if (!isTrusted(Uri.parse(webView.url ?: return))) return
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(send, title.ifBlank { "مشاركة المحتوى" }))
    }

    private fun shareFile(uri: Uri, mimeType: String, displayName: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(contentResolver, displayName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "مشاركة الملف"))
    }

    private fun printPage() {
        if (!isTrusted(Uri.parse(webView.url ?: return))) return
        val manager = getSystemService(PRINT_SERVICE) as PrintManager
        manager.print(
            "medical-quality-${System.currentTimeMillis()}",
            webView.createPrintDocumentAdapter("medical-quality-page"),
            PrintAttributes.Builder().build()
        )
    }

    private fun showOrRequestFileNotification(uri: Uri, mimeType: String, name: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingFileNotification = Triple(uri, mimeType, name)
            fileNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else showFileReadyNotification(uri, mimeType, name)
    }

    private fun showFileReadyNotification(uri: Uri, mimeType: String, name: String) {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(FILE_NOTIFICATION_CHANNEL, "الملفات المحفوظة", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val open = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val pending = PendingIntent.getActivity(
            this, FILE_NOTIFICATION_ID, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, FILE_NOTIFICATION_CHANNEL)
            else @Suppress("DEPRECATION") Notification.Builder(this)
        val notification = builder.setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("تم حفظ الملف").setContentText(name)
            .setContentIntent(pending).setAutoCancel(true).build()
        manager.notify(FILE_NOTIFICATION_ID, notification)
    }

    private fun completeWebPermissionRequest() {
        val request = pendingWebPermission ?: return
        pendingWebPermission = null
        val granted = request.resources.all { resource ->
            when (resource) {
                PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                    ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                else -> false
            }
        }
        if (granted && !isFinishing && !isDestroyed) request.grant(request.resources) else request.deny()
    }

    private fun beginCall() {
        if (callActive || pendingNotificationPermission) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            dispatchNativeEvent("native-call-start-rejected")
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingNotificationPermission = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        startCallInfrastructure()
    }

    private fun startCallInfrastructure() {
        if (callActive || !callState.begin()) return
        try {
            if (!audioController.start()) throw IllegalStateException("No supported communication route")
            val serviceIntent = Intent(this, CallForegroundService::class.java)
                .setAction(CallForegroundService.ACTION_START)
            ContextCompat.startForegroundService(this, serviceIntent)
            speakerSelected = true
            speakerButton.visibility = View.VISIBLE
            updateSpeakerButton()
            dispatchNativeEvent("native-call-audio-ready")
        } catch (_: Exception) {
            audioController.stop()
            callState.end()
            speakerButton.visibility = View.GONE
            dispatchNativeEvent("native-call-start-rejected")
        }
    }

    private fun endCall() {
        if (!callState.end()) return
        stopScreenShare()
        speakerButton.visibility = View.GONE
        audioController.stop()
        stopService(Intent(this, CallForegroundService::class.java))
        dispatchNativeEvent("native-call-ended")
    }

    private fun toggleSpeakerRoute() {
        if (!callActive) return
        val target = if (speakerSelected) CallAudioController.Route.EARPIECE else CallAudioController.Route.SPEAKER
        if (audioController.select(target)) {
            speakerSelected = target == CallAudioController.Route.SPEAKER
            updateSpeakerButton()
        }
    }

    private fun updateSpeakerButton() {
        if (!::speakerButton.isInitialized) return
        speakerButton.text = if (speakerSelected) "السبيكر: مفعّل" else "سماعة الأذن: مفعّلة"
        speakerButton.isEnabled = callActive
    }

    private fun dispatchNativeEvent(name: String, detailJson: String = "{}") {
        if (!::webView.isInitialized || isFinishing || isDestroyed) return
        if (!pageLoaded) {
            pendingNativeEvents[name] = detailJson
            return
        }
        webView.post {
            if (isFinishing || isDestroyed || !isTrusted(Uri.parse(webView.url ?: ""))) return@post
            webView.evaluateJavascript(
                "window.dispatchEvent(new CustomEvent(" + JSONObject.quote(name) + ",{detail:" + detailJson + "}));",
                null
            )
        }
    }

    private fun startScreenShare() {
        if (screenShareRequestPending || ScreenCaptureService.isRunning) return
        if (!isTrusted(Uri.parse(webView.url ?: ""))) return

        // The trusted web call UI sends this command only after WebRTC connects.
        // Reconcile native state when a call-state event was missed or used
        // another supported payload shape.
        if (!callActive) startCallInfrastructure()
        if (!callActive) {
            dispatchNativeEvent(
                "native-screen-share-failed",
                JSONObject().put("message", "تعذر تهيئة خدمة المكالمة لمشاركة الشاشة").toString()
            )
            return
        }

        screenShareRequestPending = true
        try {
            val manager = getSystemService(MediaProjectionManager::class.java)
            screenCaptureLauncher.launch(manager.createScreenCaptureIntent())
        } catch (error: Exception) {
            screenShareRequestPending = false
            dispatchNativeEvent("native-screen-share-failed", JSONObject().put("message", error.message ?: "تعذر طلب إذن مشاركة الشاشة").toString())
        }
    }

    private fun stopScreenShare(notifyWeb: Boolean = true) {
        screenShareRequestPending = false
        runCatching { stopService(Intent(this, ScreenCaptureService::class.java)) }
        if (notifyWeb && ::webView.isInitialized && !isFinishing && !isDestroyed) {
            if (pageLoaded) webView.evaluateJavascript("window.__nativeScreenShareStopped && window.__nativeScreenShareStopped();", null)
            else pendingNativeEvents["native-screen-share-stopped"] = "{}"
        }
    }

    private fun showLocalLock() {
        if (biometricPromptVisible) return
        val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            // Android 10 and earlier cannot combine biometric and device-credential authenticators.
            BiometricManager.Authenticators.BIOMETRIC_STRONG
        }
        if (BiometricManager.from(this).canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            finish()
            return
        }
        biometricPromptVisible = true
        webView.visibility = View.INVISIBLE
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    biometricPromptVisible = false
                    hasPassedInitialLock = true
                    shouldRelockOnResume = false
                    webView.visibility = View.VISIBLE
                    installWebNativeCommands()
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    biometricPromptVisible = false
                    if (!hasPassedInitialLock) finish()
                }
            })
        prompt.authenticate(BiometricPrompt.PromptInfo.Builder()
            .setTitle("قفل تطبيق إدارة الجودة الطبية")
            .setSubtitle("تحقق من هويتك لفتح التطبيق")
            .setAllowedAuthenticators(authenticators)
            .build())
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == ACTION_STOP_SCREEN_SHARE) {
            stopScreenShare()
            return
        }
        if (intent?.action == ACTION_END_CALL) {
            if (::webView.isInitialized) dispatchNativeEvent("native-call-end-requested")
            if (callActive) endCall()
            else stopService(Intent(this, CallForegroundService::class.java))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onPause() {
        super.onPause()
        if (hasPassedInitialLock) shouldRelockOnResume = true
    }

    override fun onResume() {
        super.onResume()
        if (hasPassedInitialLock && shouldRelockOnResume && !callActive) showLocalLock()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        pendingWebPermission?.deny()
        pendingWebPermission = null
        pendingFileChooser?.onReceiveValue(null)
        pendingFileChooser = null
        cameraOutputFile?.delete()
        cameraOutputFile = null
        cameraOutputUri = null
        stopScreenShare(notifyWeb = false)
        ScreenShareFrameBus.onFrame = null
        ScreenShareFrameBus.onStopped = null
        if (callActive) endCall()
        if (::audioController.isInitialized) audioController.release()
        webView.apply {
            stopLoading()
            webChromeClient = null
            webViewClient = WebViewClient()
            destroy()
        }
        super.onDestroy()
    }

}

internal sealed interface BridgeMessage {
    data class CallState(val active: Boolean) : BridgeMessage
    data class AudioRoute(val route: CallAudioController.Route) : BridgeMessage
    interface FilePayload : BridgeMessage {
        val displayName: String
        val mimeType: String
        val base64: String
    }
    data class SaveDataFile(
        override val displayName: String, override val mimeType: String, override val base64: String
    ) : FilePayload
    data class ShareFile(
        override val displayName: String, override val mimeType: String, override val base64: String
    ) : FilePayload
    data class ShareContent(val title: String, val text: String) : BridgeMessage
    data object PrintPage : BridgeMessage
    data object StartScreenShare : BridgeMessage
    data object StopScreenShare : BridgeMessage
    data object NativeReady : BridgeMessage

    companion object {
        private const val MAX_BASE64_CHARS = 28_000_000
        private fun validFileName(value: String) =
            value.isNotBlank() && value !in setOf(".", "..") && value.length <= 180 && !value.contains('/') &&
                !value.contains('\\') && value.none { it.code < 32 }

        fun parse(json: JSONObject): BridgeMessage? {
            val keys = json.keys().asSequence().toSet()
            return when (json.optString("type")) {
                "onCallStateChanged" -> {
                    val allowedKeys = setOf("type", "active", "inCall", "connected", "state")
                    if (!keys.contains("type") || !keys.all { it in allowedKeys }) return null

                    val booleanSignals = listOf("active", "inCall", "connected")
                        .filter { json.has(it) }
                        .map { key ->
                            if (json.opt(key) !is Boolean) return null
                            json.getBoolean(key)
                        }
                    val stateSignal = if (json.has("state")) {
                        val state = json.opt("state")
                        if (state !is String) return null
                        when (state.trim().lowercase()) {
                            "connected", "active" -> true
                            "disconnected", "ended", "inactive", "idle", "failed" -> false
                            else -> return null
                        }
                    } else null

                    if (booleanSignals.isEmpty() && stateSignal == null) null
                    else CallState(booleanSignals.any { it } || stateSignal == true)
                }
                "setAudioRoute" -> if (keys != setOf("type", "route")) null else when (json.optString("route")) {
                    "speaker" -> AudioRoute(CallAudioController.Route.SPEAKER)
                    "earpiece" -> AudioRoute(CallAudioController.Route.EARPIECE)
                    else -> null
                }
                "saveDataFile", "saveBlobFile", "shareFile" -> {
                    if (keys != setOf("type", "displayName", "mimeType", "base64")) return null
                    val name = json.optString("displayName")
                    val mime = json.optString("mimeType")
                    val base64 = json.optString("base64")
                    if (!validFileName(name) || mime.isBlank() || mime.length > 120 ||
                        base64.isBlank() || base64.length > MAX_BASE64_CHARS
                    ) null else if (json.optString("type") == "shareFile") ShareFile(name, mime, base64)
                    else SaveDataFile(name, mime, base64)
                }
                "shareContent" -> {
                    if (keys != setOf("type", "title", "text")) return null
                    val title = json.optString("title")
                    val text = json.optString("text")
                    if (title.length > 180 || text.isBlank() || text.length > 100_000) null
                    else ShareContent(title, text)
                }
                "printPage" -> if (keys == setOf("type")) PrintPage else null
                "startScreenShare" -> if (keys == setOf("type")) StartScreenShare else null
                "stopScreenShare" -> if (keys == setOf("type")) StopScreenShare else null
                "nativeReady" -> if (keys == setOf("type")) NativeReady else null
                else -> null
            }
        }
    }
}
