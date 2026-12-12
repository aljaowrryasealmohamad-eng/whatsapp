package com.alaseelpro.medicalquality

/** Idempotent gate for duplicate WebView call-state notifications. */
class CallLifecycleState {
    var isActive: Boolean = false
        private set

    fun begin(): Boolean {
        if (isActive) return false
        isActive = true
        return true
    }

    fun end(): Boolean {
        if (!isActive) return false
        isActive = false
        return true
    }
}
