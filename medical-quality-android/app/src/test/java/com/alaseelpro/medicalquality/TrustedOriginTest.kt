package com.alaseelpro.medicalquality

import org.junit.Assert.assertEquals
import org.junit.Test

class TrustedOriginTest {
    @Test
    fun adminUrlUsesOnlyConfiguredTrustedOrigin() {
        assertEquals(
            "https://alaseelpro-production.onrender.com/admin/",
            MainActivity.ADMIN_URL
        )
    }
}
