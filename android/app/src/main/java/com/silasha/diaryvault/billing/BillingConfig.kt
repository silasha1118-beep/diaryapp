package com.silasha.diaryvault.billing

import android.content.Context

/**
 * Product IDs + entitlement snapshot keys aligned with iOS [BillingConfig].
 *
 * Play Billing Library purchase flow lives on the open billing PR; this module is the
 * shared entitlement source for Settings + Memorial Mode (and quotas) on main.
 *
 * Entitlement rank: Author Pro > Author Plus > Free.
 */
object BillingConfig {
    enum class Tier(val rawValue: String) {
        FREE("free"),
        AUTHOR_PLUS("authorPlus"),
        AUTHOR_PRO("authorPro");

        val displayName: String
            get() = when (this) {
                FREE -> "Free"
                AUTHOR_PLUS -> "Author Plus"
                AUTHOR_PRO -> "Author Pro"
            }

        val rank: Int
            get() = when (this) {
                FREE -> 0
                AUTHOR_PLUS -> 1
                AUTHOR_PRO -> 2
            }

        fun isAtLeast(other: Tier): Boolean = rank >= other.rank

        companion object {
            fun fromRaw(raw: String?): Tier =
                entries.firstOrNull { it.rawValue == raw } ?: FREE
        }
    }

    /** Snapshot keys shared with the Play Billing SubscriptionStore branch. */
    const val AUTHOR_PLUS_ENTITLEMENT_PREFS_KEY = "billing.authorPlusActive"
    const val AUTHOR_PRO_ENTITLEMENT_PREFS_KEY = "billing.authorProActive"
    const val TIER_PREFS_KEY = "billing.mirrorTier"
    const val ACTIVE_PRODUCT_PREFS_KEY = "billing.activeProductId"
    const val EXPIRATION_PREFS_KEY = "billing.expirationMs"
    const val BILLING_PREFS_NAME = "diary_vault_billing"

    const val DEFAULT_PLUS_MONTHLY_PRODUCT_ID = "com.diaryvault.author.plus.monthly"
    const val DEFAULT_PLUS_YEARLY_PRODUCT_ID = "com.diaryvault.author.plus.yearly"
    const val DEFAULT_PRO_MONTHLY_PRODUCT_ID = "com.diaryvault.author.pro.monthly"
    const val DEFAULT_PRO_YEARLY_PRODUCT_ID = "com.diaryvault.author.pro.yearly"

    /** Legacy aliases kept for older stub callers. */
    const val DEFAULT_MONTHLY_PRODUCT_ID = DEFAULT_PLUS_MONTHLY_PRODUCT_ID
    const val DEFAULT_YEARLY_PRODUCT_ID = DEFAULT_PLUS_YEARLY_PRODUCT_ID
    const val PLAN_NAME = "Author Plus"

    val monthlyProductId: String
        get() = System.getenv("DIARY_IAP_MONTHLY_PRODUCT_ID")
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_MONTHLY_PRODUCT_ID

    val yearlyProductId: String
        get() = System.getenv("DIARY_IAP_YEARLY_PRODUCT_ID")
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_YEARLY_PRODUCT_ID

    val productIds: List<String>
        get() = listOf(
            monthlyProductId,
            yearlyProductId,
            DEFAULT_PRO_MONTHLY_PRODUCT_ID,
            DEFAULT_PRO_YEARLY_PRODUCT_ID,
        )

    fun isPlusProduct(productId: String): Boolean =
        productId.contains(".author.plus.")

    fun isProProduct(productId: String): Boolean =
        productId.contains(".author.pro.")

    fun tier(productId: String): Tier? = when {
        isProProduct(productId) -> Tier.AUTHOR_PRO
        isPlusProduct(productId) -> Tier.AUTHOR_PLUS
        else -> null
    }
}

/**
 * Entitlement snapshot for Settings / Memorial / quotas until Play BillingClient ships on main.
 * Reads the same SharedPreferences keys the billing PR writes, so DEBUG simulate / future
 * purchases stay visible after that merge.
 */
class BillingStub(context: Context) {
    private val prefs =
        context.applicationContext.getSharedPreferences(
            BillingConfig.BILLING_PREFS_NAME,
            Context.MODE_PRIVATE,
        )

    var tier: BillingConfig.Tier = readCachedTier()
        private set

    var isSubscribed: Boolean = tier.isAtLeast(BillingConfig.Tier.AUTHOR_PLUS)
        private set

    var isAuthorPro: Boolean = tier == BillingConfig.Tier.AUTHOR_PRO
        private set

    var activeProductId: String? = prefs.getString(BillingConfig.ACTIVE_PRODUCT_PREFS_KEY, null)
        private set

    var expirationMs: Long? =
        prefs.getLong(BillingConfig.EXPIRATION_PREFS_KEY, 0L).takeIf { it > 0L }
        private set

    /** Reload from prefs (e.g. after another process wrote a simulate/purchase). */
    fun refreshFromPrefs() {
        apply(
            productId = prefs.getString(BillingConfig.ACTIVE_PRODUCT_PREFS_KEY, null),
            tier = readCachedTier(),
            expirationMs = prefs.getLong(BillingConfig.EXPIRATION_PREFS_KEY, 0L).takeIf { it > 0L },
            persist = false,
        )
    }

    /** Placeholder for a future BillingClient.queryProductDetails / purchase flow. */
    fun refreshEntitlementStub() {
        refreshFromPrefs()
    }

    fun markSubscribedForDev(productId: String?) {
        val resolved = productId?.takeIf { it.isNotBlank() }
        val nextTier = resolved?.let { BillingConfig.tier(it) } ?: BillingConfig.Tier.FREE
        apply(
            productId = resolved,
            tier = nextTier,
            expirationMs = if (nextTier == BillingConfig.Tier.FREE) {
                null
            } else {
                System.currentTimeMillis() + 30L * 24 * 60 * 60 * 1000
            },
            persist = true,
        )
    }

    fun clear() {
        apply(productId = null, tier = BillingConfig.Tier.FREE, expirationMs = null, persist = true)
    }

    private fun apply(
        productId: String?,
        tier: BillingConfig.Tier,
        expirationMs: Long?,
        persist: Boolean,
    ) {
        this.tier = tier
        this.isSubscribed = tier.isAtLeast(BillingConfig.Tier.AUTHOR_PLUS)
        this.isAuthorPro = tier == BillingConfig.Tier.AUTHOR_PRO
        this.activeProductId = productId
        this.expirationMs = expirationMs
        if (!persist) return
        prefs.edit()
            .putBoolean(BillingConfig.AUTHOR_PLUS_ENTITLEMENT_PREFS_KEY, isSubscribed)
            .putBoolean(BillingConfig.AUTHOR_PRO_ENTITLEMENT_PREFS_KEY, isAuthorPro)
            .putString(BillingConfig.TIER_PREFS_KEY, tier.rawValue)
            .putString(BillingConfig.ACTIVE_PRODUCT_PREFS_KEY, productId)
            .apply {
                if (expirationMs != null) {
                    putLong(BillingConfig.EXPIRATION_PREFS_KEY, expirationMs)
                } else {
                    remove(BillingConfig.EXPIRATION_PREFS_KEY)
                }
            }
            .apply()
    }

    private fun readCachedTier(): BillingConfig.Tier {
        if (prefs.getBoolean(BillingConfig.AUTHOR_PRO_ENTITLEMENT_PREFS_KEY, false)) {
            return BillingConfig.Tier.AUTHOR_PRO
        }
        if (prefs.getBoolean(BillingConfig.AUTHOR_PLUS_ENTITLEMENT_PREFS_KEY, false)) {
            return BillingConfig.Tier.AUTHOR_PLUS
        }
        return BillingConfig.Tier.fromRaw(prefs.getString(BillingConfig.TIER_PREFS_KEY, null))
    }
}
