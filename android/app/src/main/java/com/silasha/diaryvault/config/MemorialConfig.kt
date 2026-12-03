package com.silasha.diaryvault.config

/**
 * Memorial Mode v1 product constants (author self-activate).
 *
 * Locked 2026-12-02 (+ corrections):
 * - A: author self-activate only (OTP + double confirm)
 * - B: Plus / Pro only (Free → paywall)
 * - C: 72-hour cooling; cancel/restore during cooling
 * - D1: Mirror fully unavailable while cooling or active
 */
object MemorialConfig {
    /** Cooling window after activate confirm (matches Cloud Function `MEMORIAL_COOLING_MS`). */
    const val COOLING_DURATION_MS: Long = 72L * 60L * 60L * 1000L

    const val STATUS_FIELD = "memorialStatus"
    const val ACTIVATED_AT_FIELD = "memorialActivatedAt"
    const val COOLING_ENDS_AT_FIELD = "memorialCoolingEndsAt"
    const val RESTORED_AT_FIELD = "memorialRestoredAt"

    const val ACTIVATE_CALLABLE = "activateMemorialMode"
    const val CANCEL_CALLABLE = "cancelMemorialMode"
    const val FINALIZE_CALLABLE = "finalizeMemorialModeIfDue"

    /** Guest memorial social space (asia-east1). */
    const val LOOKUP_CALLABLE = "lookupMemorialByPhone"
    const val OPEN_CHAT_CALLABLE = "openMemorialChat"
    const val SEND_CHAT_CALLABLE = "sendMemorialChatMessage"

    const val FUNCTIONS_REGION = "asia-east1"

    /** Phrase the author must type on the second confirm step (language-agnostic). */
    const val CONFIRM_PHRASE = "MEMORIAL"
}
