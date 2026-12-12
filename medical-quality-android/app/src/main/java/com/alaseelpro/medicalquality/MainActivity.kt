package com.alaseelpro.medicalquality

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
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
        // Replace only with the production Render host supplied by the service owner.
        const val TRUSTED_ORIGIN = "https://alaseelpro-production.onrender.com"
        const val ADMIN_URL = "$TRUSTED_ORIGIN/admin/"
        private const val BRIDGE_NAME = "AndroidBridge"
        private const val REQUEST_MEDIA_PERMISSIONS = 4102
    }

    private lateinit var webView: WebView
    private var pendingWebPermission: PermissionRequest? = null
    private var biometricPromptVisible = false
    private var hasPassedInitialLock = false
    private var shouldRelockOnResume = false
    private var savedAudioMode = AudioManager.MODE_NORMAL
    private var savedSpeakerState = false
    private var callAudioActive = false

    private val audioManager by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }

    private val mediaPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            completeWebPermissionRequest()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        webView = WebView(this)
        webView.layoutParams = android.view.ViewGroup.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT
        )
        setContentView(webView)
        configureWebView(savedInstanceState)
        showLocalLock()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(savedInstanceState: Bundle?) {
        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
            flush()
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val uri = request.url
                return if (isTrusted(uri)) {
                    false
                } else {
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    }
                    true
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    if (request.origin.toString().trimEnd('/') != TRUSTED_ORIGIN ||
                        request.resources.any { it !in setOf(
                            PermissionRequest.RESOURCE_VIDEO_CAPTURE,
                            PermissionRequest.RESOURCE_AUDIO_CAPTURE
                        ) }
                    ) {
                        request.deny()
                        return@runOnUiThread
                    }
                    pendingWebPermission = request
                    val required = buildList {
                        if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in request.resources) {
                            add(Manifest.permission.CAMERA)
                        }
                        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in request.resources) {
                            add(Manifest.permission.RECORD_AUDIO)
                        }
                    }.distinct()
                    val missing = required.filter {
                        ContextCompat.checkSelfPermission(this@MainActivity, it) !=
                            PackageManager.PERMISSION_GRANTED
                    }
                    if (missing.isEmpty()) {
                        completeWebPermissionRequest()
                    } else {
                        mediaPermissionLauncher.launch(missing.toTypedArray())
                    }
                }
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest) {
                if (pendingWebPermission == request) pendingWebPermission = null
            }
        }

        installOriginRestrictedBridge()
        if (savedInstanceState == null) webView.loadUrl(ADMIN_URL)
        else webView.restoreState(savedInstanceState)
    }

    private fun installOriginRestrictedBridge() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        WebViewCompat.addWebMessageListener(
            webView,
            BRIDGE_NAME,
            setOf(TRUSTED_ORIGIN)
        ) { _, message, sourceOrigin, isMainFrame, _ ->
            if (!isMainFrame || sourceOrigin.toString().trimEnd('/') != TRUSTED_ORIGIN) return@addWebMessageListener
            val payload = runCatching { JSONObject(message.data ?: return@addWebMessageListener) }.getOrNull()
                ?: return@addWebMessageListener
            when (payload.optString("type")) {
                "setAudioRoute" -> {
                    when (payload.optString("route")) {
                        "speaker" -> setAudioRoute(true)
                        "earpiece" -> setAudioRoute(false)
                    }
                }
                "onCallStateChanged" -> {
                    setCallAudioActive(payload.optBoolean("active", false))
                }
            }
        }
    }

    private fun isTrusted(uri: Uri): Boolean =
        uri.scheme == "https" &&
            uri.host == Uri.parse(TRUSTED_ORIGIN).host &&
            uri.port == Uri.parse(TRUSTED_ORIGIN).port

    private fun completeWebPermissionRequest() {
        val request = pendingWebPermission ?: return
        pendingWebPermission = null
        val granted = request.resources.all { resource ->
            when (resource) {
                PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED
                PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                    ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                else -> false
            }
        }
        if (granted) request.grant(request.resources) else request.deny()
    }

    private fun setAudioRoute(useSpeaker: Boolean) {
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        @Suppress("DEPRECATION")
        audioManager.isSpeakerphoneOn = useSpeaker
    }

    private fun setCallAudioActive(active: Boolean) {
        if (active == callAudioActive) return
        if (active) {
            savedAudioMode = audioManager.mode
            @Suppress("DEPRECATION")
            run { savedSpeakerState = audioManager.isSpeakerphoneOn }
            callAudioActive = true
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        } else {
            callAudioActive = false
            @Suppress("DEPRECATION")
            run { audioManager.isSpeakerphoneOn = savedSpeakerState }
            audioManager.mode = savedAudioMode
        }
    }

    private fun showLocalLock() {
        if (biometricPromptVisible) return
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val manager = BiometricManager.from(this)
        if (manager.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            // Do not silently bypass the configured local lock when the device has no supported credential.
            finish()
            return
        }
        biometricPromptVisible = true
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    biometricPromptVisible = false
                    hasPassedInitialLock = true
                    shouldRelockOnResume = false
                    webView.visibility = View.VISIBLE
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    biometricPromptVisible = false
                    if (!hasPassedInitialLock) finish()
                }
            }
        )
        webView.visibility = View.INVISIBLE
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("قفل تطبيق إدارة الجودة الطبية")
            .setSubtitle("تحقق من هويتك لفتح التطبيق")
            .setAllowedAuthenticators(authenticators)
            .build()
        prompt.authenticate(info)
    }

    override fun onPause() {
        super.onPause()
        if (hasPassedInitialLock) shouldRelockOnResume = true
    }

    override fun onResume() {
        super.onResume()
        if (hasPassedInitialLock && shouldRelockOnResume) showLocalLock()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        pendingWebPermission?.deny()
        pendingWebPermission = null
        if (callAudioActive) setCallAudioActive(false)
        webView.apply {
            stopLoading()
            webChromeClient = null
            webViewClient = WebViewClient()
            destroy()
        }
        super.onDestroy()
    }
}
