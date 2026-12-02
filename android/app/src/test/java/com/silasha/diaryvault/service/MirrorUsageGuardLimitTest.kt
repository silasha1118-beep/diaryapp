package com.silasha.diaryvault.service

import com.silasha.diaryvault.config.AIConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Prefs (Silas): Free lifetime 40 / Plus 8/day / Pro 16/day — hard stop only (no soft remaining chrome).
 */
class MirrorUsageGuardLimitTest {
    @Test
    fun effectiveLimit_matchesPlanPrefs() {
        assertEquals(40, AIConfig.DEFAULT_FREE_LIFETIME_REQUEST_LIMIT)
        assertEquals(8, AIConfig.DEFAULT_DAILY_REQUEST_LIMIT)
        assertEquals(16, AIConfig.DEFAULT_PRO_DAILY_REQUEST_LIMIT)

        assertEquals(
            AIConfig.freeLifetimeRequestLimit,
            MirrorUsageGuard.effectiveLimit(isAuthorPlus = false, isAuthorPro = false),
        )
        assertEquals(
            AIConfig.dailyRequestLimit,
            MirrorUsageGuard.effectiveLimit(isAuthorPlus = true, isAuthorPro = false),
        )
        assertEquals(
            AIConfig.proDailyRequestLimit,
            MirrorUsageGuard.effectiveLimit(isAuthorPlus = false, isAuthorPro = true),
        )
        // Pro wins when both flags are true.
        assertEquals(
            AIConfig.proDailyRequestLimit,
            MirrorUsageGuard.effectiveLimit(isAuthorPlus = true, isAuthorPro = true),
        )
    }

    @Test
    fun softPaywallThreshold_removed() {
        assertEquals(0, AIConfig.freeSoftPaywallThreshold)
        assertFalse(AIConfig.freeSoftPaywallThreshold > 0)
        assertTrue(AIConfig.DEFAULT_FREE_LIFETIME_REQUEST_LIMIT >= 1)
    }
}
