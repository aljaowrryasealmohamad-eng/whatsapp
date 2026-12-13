package com.alaseelpro.medicalquality

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.util.Log

/**
 * Owns communication routing for one active call. Routing changes never touch the WebRTC peer.
 */
class CallAudioController(
    context: Context,
    private val onRouteChanged: (Route) -> Unit = {}
) {
    enum class Route { SPEAKER, EARPIECE }

    companion object { private const val TAG = "MedicalQualityAudio" }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var started = false
    private var previousMode = AudioManager.MODE_NORMAL
    private var previousCommunicationDevice: AudioDeviceInfo? = null
    private var previousSpeakerphone = false
    private var selectedRoute = Route.SPEAKER
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private var focusRequest: AudioFocusRequest? = null
    private val focusListener = AudioManager.OnAudioFocusChangeListener { }

    val currentRoute: Route get() = selectedRoute

    fun start(): Boolean {
        if (started) return true
        previousMode = audioManager.mode
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            previousCommunicationDevice = audioManager.communicationDevice
        } else {
            @Suppress("DEPRECATION")
            run { previousSpeakerphone = audioManager.isSpeakerphoneOn }
        }
        val focusGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setOnAudioFocusChangeListener(focusListener)
                .setAcceptsDelayedFocusGain(false)
                .build()
            focusRequest = request
            audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_VOICE_CALL, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        if (!focusGranted) { Log.d(TAG, "Audio focus request was not granted"); return false }
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        Log.d(TAG, "Entering MODE_IN_COMMUNICATION; sdk=${Build.VERSION.SDK_INT}")
        selectedRoute = Route.SPEAKER
        started = true
        registerDeviceCallback()
        if (!applyRoute(selectedRoute)) {
            stop()
            return false
        }
        onRouteChanged(selectedRoute)
        return true
    }

    fun select(route: Route): Boolean {
        if (!started) return false
        if (!applyRoute(route)) { Log.d(TAG, "Route change failed: $route"); return false }
        Log.d(TAG, "Communication route selected: $route; device=${if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) audioManager.communicationDevice?.type else "legacy"}")
        selectedRoute = route
        onRouteChanged(route)
        return true
    }

    private fun applyRoute(route: Route): Boolean {
        // Communication routing is required for both speaker and earpiece on modern Android.
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val targetType = if (route == Route.SPEAKER)
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            val target = audioManager.availableCommunicationDevices.firstOrNull { it.type == targetType }
                ?: run { Log.d(TAG, "Requested communication device unavailable: $targetType"); return false }
            val applied = audioManager.setCommunicationDevice(target)
            Log.d(TAG, "setCommunicationDevice type=$targetType id=${target.id} applied=$applied")
            return applied
        }
        @Suppress("DEPRECATION")
        run {
            if (route == Route.EARPIECE && !appContext.packageManager.hasSystemFeature("android.hardware.telephony")) {
                return false
            }
            audioManager.isSpeakerphoneOn = route == Route.SPEAKER
            Log.d(TAG, "Legacy speakerphone route applied: $route")
        }
        return true
    }

    private fun registerDeviceCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                // Keep the user's selected route. Do not override a connected Bluetooth route.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val current = audioManager.communicationDevice
                    if (current?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        current?.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        current?.type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                    ) return
                    if (audioManager.availableCommunicationDevices.none { it.id == current?.id }) {
                        applyRoute(selectedRoute)
                    }
                }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val current = audioManager.communicationDevice
                    if (current == null || removedDevices.any { it.id == current.id }) {
                        applyRoute(selectedRoute)
                    }
                }
            }
        }
        audioDeviceCallback = callback
        audioManager.registerAudioDeviceCallback(callback, null)
    }

    fun stop() {
        if (!started) return
        started = false
        audioDeviceCallback?.let { audioManager.unregisterAudioDeviceCallback(it) }
        audioDeviceCallback = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.clearCommunicationDevice()
            previousCommunicationDevice?.let { previous ->
                audioManager.availableCommunicationDevices.firstOrNull { it.id == previous.id }?.let {
                    audioManager.setCommunicationDevice(it)
                }
            }
        } else {
            @Suppress("DEPRECATION")
            run { audioManager.isSpeakerphoneOn = previousSpeakerphone }
        }
        audioManager.mode = previousMode
        Log.d(TAG, "Communication audio stopped; restored mode=$previousMode")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(focusListener)
        }
        previousCommunicationDevice = null
        onRouteChanged(Route.SPEAKER)
    }

    fun release() = stop()
}
