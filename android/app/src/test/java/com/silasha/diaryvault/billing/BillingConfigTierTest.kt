package com.silasha.diaryvault.billing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BillingConfigTierTest {
    @Test
    fun plusAndProAreMemorialEligible() {
        assertTrue(BillingConfig.Tier.AUTHOR_PLUS.isAtLeast(BillingConfig.Tier.AUTHOR_PLUS))
        assertTrue(BillingConfig.Tier.AUTHOR_PRO.isAtLeast(BillingConfig.Tier.AUTHOR_PLUS))
        assertFalse(BillingConfig.Tier.FREE.isAtLeast(BillingConfig.Tier.AUTHOR_PLUS))
    }

    @Test
    fun tierFromProductId() {
        assertEquals(
            BillingConfig.Tier.AUTHOR_PLUS,
            BillingConfig.tier(BillingConfig.DEFAULT_PLUS_MONTHLY_PRODUCT_ID),
        )
        assertEquals(
            BillingConfig.Tier.AUTHOR_PLUS,
            BillingConfig.tier(BillingConfig.DEFAULT_PLUS_QUARTERLY_PRODUCT_ID),
        )
        assertEquals(
            BillingConfig.Tier.AUTHOR_PRO,
            BillingConfig.tier(BillingConfig.DEFAULT_PRO_YEARLY_PRODUCT_ID),
        )
    }

    @Test
    fun catalogHasSixProductsMatchingIos() {
        assertEquals(6, BillingConfig.productIds.size)
        assertTrue(BillingConfig.isCatalogProduct("com.diaryvault.author.plus.monthly"))
        assertTrue(BillingConfig.isCatalogProduct("com.diaryvault.author.pro.quarterly"))
        assertFalse(BillingConfig.isCatalogProduct("com.diaryvault.author.unknown"))
    }

    @Test
    fun fromRawFallsBackToFree() {
        assertEquals(BillingConfig.Tier.FREE, BillingConfig.Tier.fromRaw(null))
        assertEquals(BillingConfig.Tier.AUTHOR_PLUS, BillingConfig.Tier.fromRaw("authorPlus"))
    }
}
