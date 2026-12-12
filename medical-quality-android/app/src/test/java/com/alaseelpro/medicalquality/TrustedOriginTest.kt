package com.alaseelpro.medicalquality

import org.junit.Assert.*
import org.junit.Test

class TrustedOriginTest {
    @Test fun adminUrlUsesOnlyConfiguredTrustedOrigin() {
        assertEquals("https://alaseelpro-production.onrender.com/admin/", MainActivity.ADMIN_URL)
    }
    @Test fun acceptsExactHttpsOriginAndDefaultPort() {
        assertTrue(TrustedOriginPolicy.isTrusted("https://alaseelpro-production.onrender.com", MainActivity.TRUSTED_ORIGIN))
        assertTrue(TrustedOriginPolicy.isTrusted("https://alaseelpro-production.onrender.com:443", MainActivity.TRUSTED_ORIGIN))
    }
    @Test fun rejectsLookalikesPortsSchemesAndUserInfo() {
        val trusted = MainActivity.TRUSTED_ORIGIN
        assertFalse(TrustedOriginPolicy.isTrusted("https://alaseelpro-production.onrender.com.evil.test", trusted))
        assertFalse(TrustedOriginPolicy.isTrusted("https://evil-alaseelpro-production.onrender.com", trusted))
        assertFalse(TrustedOriginPolicy.isTrusted("http://alaseelpro-production.onrender.com", trusted))
        assertFalse(TrustedOriginPolicy.isTrusted("https://alaseelpro-production.onrender.com:444", trusted))
        assertFalse(TrustedOriginPolicy.isTrusted("https://alaseelpro-production.onrender.com@evil.test", trusted))
        assertFalse(TrustedOriginPolicy.isTrusted("file:///data/local/tmp/page.html", trusted))
    }
}
