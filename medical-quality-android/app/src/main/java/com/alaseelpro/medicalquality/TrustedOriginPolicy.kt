package com.alaseelpro.medicalquality

import java.net.URI

/** Exact scheme/host/effective-port comparison; rejects host suffixes and user-info tricks. */
internal object TrustedOriginPolicy {
    fun isTrusted(candidate: String, trustedOrigin: String): Boolean = try {
        val actual = URI(candidate)
        val trusted = URI(trustedOrigin)
        actual.isAbsolute && actual.userInfo == null && trusted.userInfo == null &&
            actual.scheme.equals(trusted.scheme, ignoreCase = true) &&
            actual.host != null && actual.host.equals(trusted.host, ignoreCase = true) &&
            effectivePort(actual) == effectivePort(trusted)
    } catch (_: Exception) { false }

    private fun effectivePort(uri: URI): Int = when {
        uri.port != -1 -> uri.port
        uri.scheme.equals("https", true) -> 443
        uri.scheme.equals("http", true) -> 80
        else -> -1
    }
}
