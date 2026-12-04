package com.silasha.diaryvault

import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.silasha.diaryvault.account.AccountSession
import com.silasha.diaryvault.auth.DebugPhoneTestCodes
import com.silasha.diaryvault.auth.PhoneNumberNormalizer
import com.silasha.diaryvault.auth.SMSAuthError
import com.silasha.diaryvault.auth.SMSAuthProviderFactory
import com.silasha.diaryvault.auth.SMSAuthProviding
import com.silasha.diaryvault.auth.SMSAuthUser
import com.silasha.diaryvault.auth.SMSCodeSession
import com.silasha.diaryvault.billing.BillingConfig
import com.silasha.diaryvault.billing.SubscriptionStore
import com.silasha.diaryvault.config.AIConfig
import com.silasha.diaryvault.config.AIProvider
import com.silasha.diaryvault.config.AuthConfig
import com.silasha.diaryvault.config.FirebaseBootstrap
import com.silasha.diaryvault.config.UploadQuotaConfig
import com.silasha.diaryvault.data.AppPreferences
import com.silasha.diaryvault.data.DiaryStore
import com.silasha.diaryvault.data.MirrorChatStore
import com.silasha.diaryvault.data.VaultJsonTransfer
import java.io.File
import com.silasha.diaryvault.model.AppLanguage
import com.silasha.diaryvault.model.DiaryEntry
import com.silasha.diaryvault.model.DiaryMediaAttachment
import com.silasha.diaryvault.model.MirrorContext
import com.silasha.diaryvault.model.MirrorMessage
import com.silasha.diaryvault.model.MirrorRole
import com.silasha.diaryvault.service.DiaryUploadUsageGuard
import com.silasha.diaryvault.service.MemorialModeStore
import com.silasha.diaryvault.service.MemorialState
import com.silasha.diaryvault.service.MirrorAIError
import com.silasha.diaryvault.service.MirrorUsageGuard
import com.silasha.diaryvault.service.createMirrorAIService
import com.silasha.diaryvault.service.localeForLanguageTag
import com.silasha.diaryvault.sync.DiaryCloudSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class VaultViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = AppPreferences(application)
    private val store = DiaryStore(application, viewModelScope)
    private val mirrorChatStore = MirrorChatStore(application)
    private val accountSession = AccountSession(application)
    val subscriptionStore = SubscriptionStore(application)
    private val memorialStore = MemorialModeStore()
    private val isAuthorPlusEntitled: Boolean
        get() = subscriptionStore.isSubscribed.value && !isAuthorProEntitled
    private val isAuthorProEntitled: Boolean
        get() = subscriptionStore.isAuthorPro.value
    /** Memorial Mode + Settings share this Plus/Pro gate (Free cannot enable). */
    private val isMemorialEligible: Boolean
        get() = subscriptionStore.tier.value.isAtLeast(BillingConfig.Tier.AUTHOR_PLUS)
    private val ai = createMirrorAIService(
        application,
        isAuthorPlus = { isAuthorPlusEntitled },
        isAuthorPro = { isAuthorProEntitled },
    )
    private val smsProvider: SMSAuthProviding = SMSAuthProviderFactory.make(application)

    private val _language = MutableStateFlow(AppLanguage.fromTag(prefs.languageTag))
    val language: StateFlow<AppLanguage> = _language.asStateFlow()

    private val _didCompleteOnboarding = MutableStateFlow(prefs.didCompleteOnboarding)
    val didCompleteOnboarding: StateFlow<Boolean> = _didCompleteOnboarding.asStateFlow()

    private val _displayName = MutableStateFlow(prefs.displayName)
    val displayName: StateFlow<String> = _displayName.asStateFlow()

    private val _gentleReminders = MutableStateFlow(prefs.gentleRemindersEnabled)
    val gentleReminders: StateFlow<Boolean> = _gentleReminders.asStateFlow()

    val entries: StateFlow<List<DiaryEntry>> = store.entries
        .map { list ->
            list.filter { !it.deleted }
                .sortedWith(DiaryCloudSync.chronologicalDescending)
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, store.sortedEntries)

    /** Soft-deleted in the last 30 days — Settings restore list (hidden from Vault). */
    val recentlyDeletedEntries: StateFlow<List<DiaryEntry>> = store.entries
        .map { list ->
            val cutoff = System.currentTimeMillis() - DiaryStore.RESTORE_WINDOW_MS
            list.filter { entry ->
                entry.deleted && (entry.deletedAt ?: entry.updatedAt) >= cutoff
            }.sortedByDescending { it.deletedAt ?: it.updatedAt }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, store.recentlyDeleted())

    private val _mirrorMessages = MutableStateFlow<List<MirrorMessage>>(emptyList())
    val mirrorMessages: StateFlow<List<MirrorMessage>> = _mirrorMessages.asStateFlow()

    private val _mirrorThinking = MutableStateFlow(false)
    val mirrorThinking: StateFlow<Boolean> = _mirrorThinking.asStateFlow()

    /** Clear banner error (network / not configured / quota) — not appended as a chat bubble. */
    private val _mirrorError = MutableStateFlow<String?>(null)
    val mirrorError: StateFlow<String?> = _mirrorError.asStateFlow()

    private val _mirrorQuotaTick = MutableStateFlow(0)
    val mirrorQuotaTick: StateFlow<Int> = _mirrorQuotaTick.asStateFlow()

    private var mirrorAccountKey: String = MirrorChatStore.accountKey(accountSession.userId)

    val useCloudClient: Boolean get() = AIConfig.useCloudClient
    val isAnthropicProvider: Boolean get() = AIConfig.provider == AIProvider.ANTHROPIC
    val aiModelLabel: String get() = if (useCloudClient) AIConfig.model else "mock"
    val dataResidency: String get() = AIConfig.dataResidencyLabel

    private val _accountSignedIn = MutableStateFlow(accountSession.isSignedIn)
    val accountSignedIn: StateFlow<Boolean> = _accountSignedIn.asStateFlow()

    private val _accountLabel = MutableStateFlow(accountSession.displayLabel)
    val accountLabel: StateFlow<String> = _accountLabel.asStateFlow()

    private val _hasLiveFirebaseAuth = MutableStateFlow(accountSession.hasLiveFirebaseAuth)
    val hasLiveFirebaseAuth: StateFlow<Boolean> = _hasLiveFirebaseAuth.asStateFlow()

    /** True when Author Plus or Author Pro is entitled (Play Billing / DEBUG simulate). */
    val billingActive: StateFlow<Boolean> = subscriptionStore.isSubscribed
    val billingTier: StateFlow<BillingConfig.Tier> = subscriptionStore.tier
    val billingIsAuthorPro: StateFlow<Boolean> = subscriptionStore.isAuthorPro
    val billingActiveProductId: StateFlow<String?> = subscriptionStore.activeProductId
    val billingExpirationMs: StateFlow<Long?> = subscriptionStore.expirationMs

    val billingPlanName: String
        get() = when (subscriptionStore.tier.value) {
            BillingConfig.Tier.AUTHOR_PRO -> BillingConfig.HIGHER_PLAN_NAME
            BillingConfig.Tier.AUTHOR_PLUS -> BillingConfig.PLAN_NAME
            BillingConfig.Tier.FREE -> BillingConfig.Tier.FREE.displayName
        }

    val memorialState: StateFlow<MemorialState> = memorialStore.state
    val memorialBusy: StateFlow<Boolean> = memorialStore.busy
    val memorialError: StateFlow<String?> = memorialStore.lastError

    /** Memorial Mode cooling/active — hide compose FAB and block new entries. */
    val memorialWriteRestricted: StateFlow<Boolean> =
        memorialStore.state
            .map { it.isWriteRestricted }
            .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** D1: Mirror tab shows unavailable while cooling or active. */
    val memorialMirrorUnavailable: StateFlow<Boolean> =
        memorialStore.state
            .map { it.isMirrorUnavailable }
            .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val lastCloudSyncAt: StateFlow<Long?> = store.lastCloudSyncAt
    val lastCloudSyncError: StateFlow<String?> = store.lastCloudSyncError
    val lastCloudSyncServerCount: StateFlow<Int?> = store.lastCloudSyncServerCount
    val isSyncing: StateFlow<Boolean> = store.isSyncing

    val billingProductIds: List<String> get() = BillingConfig.productIds

    val smsProviderKind: AuthConfig.SMSProviderKind get() = AuthConfig.smsProvider
    val firebaseProjectLabel: String
        get() = store.lastCloudSyncProjectID.value
            ?: DiaryCloudSync.firebaseProjectID
            ?: AuthConfig.firebaseProjectID
            ?: "—"

    private val _otpSession = MutableStateFlow<SMSCodeSession?>(null)
    val otpSession: StateFlow<SMSCodeSession?> = _otpSession.asStateFlow()

    private val _authBusy = MutableStateFlow(false)
    val authBusy: StateFlow<Boolean> = _authBusy.asStateFlow()

    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError.asStateFlow()

    private val _authInfo = MutableStateFlow<String?>(null)
    val authInfo: StateFlow<String?> = _authInfo.asStateFlow()

    /** Sign-in gate vs Settings link / change-phone — drives verify + auto-verify completion. */
    enum class PhoneAuthIntent { SignIn, Link, Change }

    private val _phoneAuthIntent = MutableStateFlow(PhoneAuthIntent.SignIn)
    val phoneAuthIntent: StateFlow<PhoneAuthIntent> = _phoneAuthIntent.asStateFlow()

    init {
        FirebaseBootstrap.configureIfNeeded(application)
        refreshAccountState()
        store.bindCloudSync()
        reloadMirrorMessagesForCurrentAccount()
        viewModelScope.launch {
            accountSession.firebaseAuthUID.collect { uid ->
                _hasLiveFirebaseAuth.value = !uid.isNullOrBlank()
                refreshAccountState()
                if (!uid.isNullOrBlank()) {
                    store.scheduleSynchronize()
                    refreshMemorialMode()
                } else {
                    memorialStore.refresh(null)
                }
            }
        }
        viewModelScope.launch {
            accountSession.userIdFlow
                .map { MirrorChatStore.accountKey(it) }
                .distinctUntilChanged()
                .collect { key ->
                    refreshAccountState()
                    if (key != mirrorAccountKey) {
                        mirrorAccountKey = key
                        reloadMirrorMessagesForCurrentAccount()
                    }
                }
        }
    }

    private fun reloadMirrorMessagesForCurrentAccount() {
        mirrorAccountKey = MirrorChatStore.accountKey(accountSession.userId)
        _mirrorMessages.value = mirrorChatStore.load(mirrorAccountKey)
        _mirrorThinking.value = false
        _mirrorError.value = null
    }

    private fun persistMirrorMessages(messages: List<MirrorMessage>) {
        mirrorChatStore.save(mirrorAccountKey, messages)
    }

    /**
     * Send live SMS OTP. With google-services.json: **+86 → Aliyun** when secrets are set;
     * missing Aliyun keys / Functions → Firebase (incl. Console / DEBUG test codes);
     * other dials → Firebase Phone Auth; otherwise local stub.
     * Must keep [activity] on the main path — Firebase Phone Auth needs it for Play Integrity / reCAPTCHA.
     *
     * When Firebase auto-verifies (no SMS), signs in immediately instead of showing an OTP field
     * that would wait forever for a text that never arrives.
     */
    fun beginPhoneAuthIntent(intent: PhoneAuthIntent) {
        _phoneAuthIntent.value = intent
        resetOtpSession()
    }

    fun sendPhoneCode(
        activity: Activity,
        phoneRaw: String,
        dialLabel: String? = null,
        resend: Boolean = false,
    ) {
        viewModelScope.launch {
            _authBusy.value = true
            _authError.value = null
            _authInfo.value = null
            try {
                val e164 = resolveE164(phoneRaw, dialLabel)
                // Do NOT hop to Dispatchers.IO: Firebase PhoneAuthClient launches
                // Play Integrity / reCAPTCHA via the Activity and must stay on Main.
                android.util.Log.i(
                    "VaultAuth",
                    "sendPhoneCode e164=$e164 resend=$resend dial=$dialLabel " +
                        "intent=${_phoneAuthIntent.value} " +
                        "providerKind=$smsProviderKind project=${FirebaseBootstrap.projectId} " +
                        "debugAutoSms=${DebugPhoneTestCodes.codeFor(e164) != null}",
                )
                val session = smsProvider.sendCode(activity, e164, resend = resend)
                android.util.Log.i(
                    "VaultAuth",
                    "sendPhoneCode ok path=${session.path} auto=${session.autoVerified} " +
                        "idLen=${session.verificationID.length} e164=${session.phoneE164}",
                )
                if (session.autoVerified) {
                    val user = when (_phoneAuthIntent.value) {
                        PhoneAuthIntent.SignIn -> smsProvider.verify("", session)
                        PhoneAuthIntent.Link -> smsProvider.linkPhone("", session)
                        PhoneAuthIntent.Change -> smsProvider.changePhone("", session)
                    }
                    completePhoneAuth(user)
                } else if (session.verificationID.isBlank()) {
                    _authError.value = string(R.string.auth_sms_empty_verification)
                } else {
                    _otpSession.value = session
                    _authInfo.value = string(R.string.auth_phone_sent)
                }
            } catch (e: Exception) {
                android.util.Log.e("VaultAuth", "sendPhoneCode failed: ${e.message}", e)
                _authError.value = mapAuthError(e)
            } finally {
                _authBusy.value = false
            }
        }
    }

    fun verifyPhoneCode(code: String) {
        val session = _otpSession.value
        if (session == null) {
            _authError.value = string(R.string.auth_otp_error)
            return
        }
        viewModelScope.launch {
            _authBusy.value = true
            _authError.value = null
            try {
                val normalized = PhoneNumberNormalizer.normalizeOtpDigits(code)
                android.util.Log.i(
                    "VaultAuth",
                    "verifyPhoneCode intent=${_phoneAuthIntent.value} path=${session.path} " +
                        "e164=${session.phoneE164} codeLen=${normalized.length} " +
                        "idLen=${session.verificationID.length} auto=${session.autoVerified} " +
                        "providerKind=$smsProviderKind project=${FirebaseBootstrap.projectId}",
                )
                val user = when (_phoneAuthIntent.value) {
                    PhoneAuthIntent.SignIn -> smsProvider.verify(normalized, session)
                    PhoneAuthIntent.Link -> smsProvider.linkPhone(normalized, session)
                    PhoneAuthIntent.Change -> smsProvider.changePhone(normalized, session)
                }
                completePhoneAuth(user)
                android.util.Log.i(
                    "VaultAuth",
                    "verifyPhoneCode ok intent=${_phoneAuthIntent.value} path=${session.path}",
                )
            } catch (e: Exception) {
                android.util.Log.e("VaultAuth", "verifyPhoneCode failed: ${e.message}", e)
                _authError.value = mapAuthError(e)
            } finally {
                _authBusy.value = false
            }
        }
    }

    private suspend fun completePhoneAuth(user: SMSAuthUser) {
        when (_phoneAuthIntent.value) {
            PhoneAuthIntent.SignIn -> {
                accountSession.signInWithPhone(
                    userId = user.userID,
                    phoneE164 = user.phoneE164,
                    displayName = _displayName.value.ifBlank { null },
                )
                _authInfo.value = null
            }
            PhoneAuthIntent.Link -> {
                accountSession.refreshAfterProviderLink(
                    displayName = _displayName.value.ifBlank { null },
                )
                _authInfo.value = string(R.string.settings_link_phone_success)
            }
            PhoneAuthIntent.Change -> {
                accountSession.refreshAfterProviderLink(
                    displayName = _displayName.value.ifBlank { null },
                )
                _authInfo.value = string(R.string.settings_change_phone_success)
            }
        }
        _otpSession.value = null
        _phoneAuthIntent.value = PhoneAuthIntent.SignIn
        refreshAccountState()
        store.scheduleSynchronize()
    }

    fun clearAuthError() {
        _authError.value = null
    }

    fun clearAuthInfo() {
        _authInfo.value = null
    }

    fun resetOtpSession() {
        smsProvider.clearSendState()
        _otpSession.value = null
        _authError.value = null
        _authInfo.value = null
    }

    fun syncNow() {
        store.scheduleSynchronize()
    }

    /** Pretty ISO-8601 vault JSON (active entries) — same shape as iOS export. */
    fun exportVaultJsonFile(): File = store.makeExportFile()

    /**
     * Merge vault JSON by entry UUID (skip duplicates). Cloud upsert enqueue runs when
     * Firebase Auth is signed in (same as normal creates).
     */
    fun importVaultJson(data: ByteArray): VaultJsonTransfer.VaultImportResult =
        store.importVaultJSON(data)

    fun signOutAccount() {
        accountSession.signOut()
        // Keep Play / DEBUG entitlement on device (same as iOS SubscriptionStore); only clear session.
        _accountSignedIn.value = false
        _accountLabel.value = ""
        _hasLiveFirebaseAuth.value = false
        _otpSession.value = null
        // userIdFlow collector swaps account key + reloads that account's Mirror thread.
    }

    /** Refresh Play entitlement used by Settings + Memorial Mode + quotas. */
    fun refreshBillingEntitlement() {
        viewModelScope.launch {
            subscriptionStore.refresh()
        }
    }

    private fun refreshAccountState() {
        _accountSignedIn.value = accountSession.isSignedIn
        _accountLabel.value = accountSession.displayLabel
        _hasLiveFirebaseAuth.value = accountSession.hasLiveFirebaseAuth
    }

    private fun resolveE164(phoneRaw: String, dialLabel: String?): String {
        val trimmed = PhoneNumberNormalizer.normalizePhoneInput(phoneRaw.trim())
        if (trimmed.startsWith("+")) return PhoneNumberNormalizer.normalizeToE164(trimmed)
        if (dialLabel != null) {
            val dial = PhoneNumberNormalizer.dialFromLabel(dialLabel)
            return PhoneNumberNormalizer.composeE164(dial, trimmed)
        }
        return PhoneNumberNormalizer.normalizeToE164(trimmed)
    }

    private fun mapAuthError(e: Exception): String = when (e) {
        is SMSAuthError.InvalidPhone -> string(R.string.auth_phone_invalid)
        // DEBUG: include Firebase project + error code so project mismatch / burned
        // verificationId is visible without Logcat (Console test list may already be correct).
        is SMSAuthError.InvalidCode ->
            if (BuildConfig.DEBUG) {
                val project = FirebaseBootstrap.projectId?.takeIf { it.isNotBlank() }
                if (project == null || !FirebaseBootstrap.isConfigured) {
                    // Typical when google-services.json was missing at assemble time (stub OTP)
                    // or resources lack project_id — Console 123456 will never verify.
                    string(R.string.auth_otp_error_debug_missing_google_services)
                } else {
                    string(
                        R.string.auth_otp_error_debug_detail,
                        project,
                        e.firebaseErrorCode.ifBlank { "INVALID_CODE" },
                    )
                }
            } else {
                string(R.string.auth_otp_error)
            }
        is SMSAuthError.SessionExpired ->
            if (BuildConfig.DEBUG && e.firebaseErrorCode.isNotBlank()) {
                string(R.string.auth_otp_session_expired_debug, e.firebaseErrorCode)
            } else {
                string(R.string.auth_otp_session_expired)
            }
        is SMSAuthError.RateLimited -> string(R.string.auth_sms_rate_limited)
        is SMSAuthError.BillingRequired -> string(R.string.auth_sms_billing_required)
        is SMSAuthError.RegionNotAllowed -> string(R.string.auth_sms_region_blocked)
        is SMSAuthError.AppVerificationFailed -> string(R.string.auth_sms_app_verification)
        is SMSAuthError.RecaptchaUnavailable -> string(R.string.auth_sms_recaptcha_unavailable)
        is SMSAuthError.RecaptchaBrowserFailed -> string(R.string.auth_sms_recaptcha_browser_failed)
        is SMSAuthError.TimedOut -> string(R.string.auth_sms_timed_out)
        is SMSAuthError.EmptyVerificationId -> string(R.string.auth_sms_empty_verification)
        is SMSAuthError.NotSignedInForLink -> string(R.string.settings_link_phone_need_signed_in)
        is SMSAuthError.CredentialAlreadyInUse ->
            string(R.string.settings_link_phone_already_in_use) + "\n" +
                string(R.string.settings_link_phone_merge_guidance)
        is SMSAuthError.ProviderAlreadyLinked ->
            string(R.string.settings_link_phone_already_linked)
        is SMSAuthError.NotConfigured -> e.detail.ifBlank { string(R.string.auth_sms_generic_failure) }
        // Prefer Firebase’s own message when present — never Logcat tips.
        is SMSAuthError.Underlying -> e.detail.ifBlank { string(R.string.auth_sms_generic_failure) }
        is SMSAuthError -> e.message?.takeIf { it.isNotBlank() } ?: string(R.string.auth_sms_generic_failure)
        else -> e.message?.takeIf { it.isNotBlank() } ?: string(R.string.auth_sms_generic_failure)
    }

    val accountPhone: String? get() = accountSession.phoneE164
    val hasLinkedPhone: StateFlow<Boolean> = accountSession.hasLinkedPhone
    val maskedAccountPhone: String?
        get() = accountSession.phoneE164?.let { PhoneNumberNormalizer.maskedDisplay(it) }
    val accountProviderLabel: String
        get() = when (accountSession.provider) {
            AccountSession.Provider.PHONE -> string(R.string.settings_account_provider_phone)
            AccountSession.Provider.LOCAL -> string(R.string.settings_account_provider_local)
            AccountSession.Provider.GOOGLE -> string(R.string.settings_account_provider_local)
            null -> "—"
        }

    fun setLanguage(lang: AppLanguage) {
        prefs.languageTag = lang.tag
        _language.value = lang
    }

    fun completeOnboarding(name: String) {
        val trimmed = name.trim()
        prefs.displayName = trimmed
        prefs.didCompleteOnboarding = true
        _displayName.value = trimmed
        _didCompleteOnboarding.value = true
        if (trimmed.isNotEmpty()) {
            viewModelScope.launch {
                accountSession.updateDisplayName(trimmed)
                refreshAccountState()
            }
        }
    }

    fun resetOnboarding() {
        prefs.didCompleteOnboarding = false
        _didCompleteOnboarding.value = false
    }

    fun setGentleReminders(enabled: Boolean) {
        prefs.gentleRemindersEnabled = enabled
        _gentleReminders.value = enabled
    }

    /**
     * Customer display name — local prefs + account session + Auth + Firestore
     * `users/{uid}.displayName` (iOS `updateDisplayName` parity). Empty input is ignored.
     */
    fun setDisplayName(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        prefs.displayName = trimmed
        _displayName.value = trimmed
        viewModelScope.launch {
            accountSession.updateDisplayName(trimmed)
            refreshAccountState()
        }
    }

    fun entry(id: String): DiaryEntry? = store.entry(id)

    sealed class AddEntryResult {
        data object Saved : AddEntryResult()
        data class Blocked(
            val limit: Int,
            val isAuthorPlus: Boolean,
            val isAuthorPro: Boolean,
        ) : AddEntryResult()
    }

    fun addEntry(
        title: String,
        body: String,
        moodTag: String?,
        attachments: List<DiaryMediaAttachment> = emptyList(),
        entryId: String? = null,
    ): AddEntryResult {
        // Memorial Mode: stop new diary writes once cooling starts (and while active).
        if (memorialStore.state.value.isWriteRestricted && entryId == null) {
            return AddEntryResult.Blocked(
                limit = 0,
                isAuthorPlus = isAuthorPlusEntitled,
                isAuthorPro = isAuthorProEntitled,
            )
        }
        val ctx = getApplication<Application>()
        val plus = isAuthorPlusEntitled
        val pro = isAuthorProEntitled
        val kind = if (attachments.isNotEmpty()) {
            UploadQuotaConfig.Kind.MULTIMEDIA
        } else {
            UploadQuotaConfig.Kind.TEXT
        }
        if (DiaryUploadUsageGuard.isExhausted(ctx, kind, plus, pro)) {
            val limit = DiaryUploadUsageGuard.effectiveLimit(kind, plus, pro)
            return AddEntryResult.Blocked(limit, plus, pro)
        }
        return try {
            DiaryUploadUsageGuard.checkAndIncrement(ctx, kind, plus, pro)
            store.add(title, body, moodTag, attachments = attachments, entryId = entryId)
            AddEntryResult.Saved
        } catch (e: DiaryUploadUsageGuard.RateLimited) {
            AddEntryResult.Blocked(e.limit, e.isAuthorPlus, e.isAuthorPro)
        }
    }

    fun refreshMemorialMode() {
        viewModelScope.launch {
            memorialStore.refresh(accountSession.firebaseAuthUID.value)
        }
    }

    /**
     * Send OTP to the signed-in login phone for Memorial activate confirm.
     * Returns an error message, or null on success (session stored in [otpSession]).
     */
    suspend fun sendMemorialOtp(activity: Activity): String? {
        val phone = accountSession.phoneE164
        if (phone.isNullOrBlank()) {
            return string(R.string.memorial_need_phone)
        }
        if (!isMemorialEligible) {
            return string(R.string.memorial_paywall_body)
        }
        return try {
            memorialStore.clearError()
            _authError.value = null
            val session = smsProvider.sendCode(activity, phone, resend = false)
            if (session.autoVerified) {
                memorialStore.activateAfterOtpVerified()
                _otpSession.value = null
                null
            } else if (session.verificationID.isBlank()) {
                string(R.string.auth_sms_empty_verification)
            } else {
                _otpSession.value = session
                null
            }
        } catch (e: Exception) {
            mapAuthError(e)
        }
    }

    /** Verify memorial OTP then call activateMemorialMode. Returns error or null. */
    suspend fun verifyMemorialOtpAndActivate(code: String): String? {
        val session = _otpSession.value
            ?: return string(R.string.auth_otp_error)
        if (!isMemorialEligible) {
            return string(R.string.memorial_paywall_body)
        }
        return try {
            val normalized = PhoneNumberNormalizer.normalizeOtpDigits(code)
            // Re-verify possession of login phone; keep the existing Auth session uid.
            smsProvider.verify(normalized, session)
            _otpSession.value = null
            memorialStore.activateAfterOtpVerified()
            null
        } catch (e: Exception) {
            memorialStore.lastError.value ?: mapAuthError(e)
        }
    }

    suspend fun cancelMemorialCooling(): String? {
        return try {
            memorialStore.cancelCooling()
            null
        } catch (e: Exception) {
            memorialStore.lastError.value ?: e.message
        }
    }

    fun updateEntry(entry: DiaryEntry) {
        store.update(entry)
    }

    fun deleteEntry(id: String) {
        store.delete(id)
    }

    fun restoreEntry(id: String) {
        store.restore(id)
    }

    fun string(resId: Int, vararg args: Any): String {
        val locale = localeForLanguageTag(_language.value.tag)
        val config = getApplication<Application>().resources.configuration
        val localized = android.content.res.Configuration(config).apply {
            setLocale(locale)
        }
        val ctx = getApplication<Application>().createConfigurationContext(localized)
        return if (args.isEmpty()) ctx.getString(resId) else ctx.getString(resId, *args)
    }

    fun clearMirrorError() {
        _mirrorError.value = null
    }

    fun mirrorQuotaLimit(): Int =
        MirrorUsageGuard.effectiveLimit(isAuthorPlusEntitled, isAuthorProEntitled)

    fun mirrorQuotaExhausted(): Boolean {
        val ctx = getApplication<Application>()
        return MirrorUsageGuard.isExhausted(ctx, isAuthorPlusEntitled, isAuthorProEntitled)
    }

    fun sendMirror(userText: String) {
        val trimmed = userText.trim()
        if (trimmed.isEmpty() || _mirrorThinking.value) return

        // D1: Mirror fully unavailable while memorial cooling or active.
        if (memorialStore.state.value.isMirrorUnavailable) {
            _mirrorError.value = string(R.string.memorial_mirror_unavailable)
            return
        }

        val ctx = getApplication<Application>()
        val plus = isAuthorPlusEntitled
        val pro = isAuthorProEntitled

        if (MirrorUsageGuard.isExhausted(ctx, plus, pro)) {
            val limit = MirrorUsageGuard.effectiveLimit(plus, pro)
            _mirrorError.value = when {
                pro -> string(R.string.mirror_quota_exhausted_pro, limit)
                plus -> string(R.string.mirror_quota_exhausted_plus, limit)
                else -> string(R.string.mirror_quota_exhausted_free, limit)
            }
            return
        }

        if (!AIConfig.useCloudClient) {
            _mirrorError.value = string(R.string.mirror_error_not_configured)
            return
        }

        val userMsg = MirrorMessage(role = MirrorRole.User, text = trimmed)
        val withUser = _mirrorMessages.value + userMsg
        _mirrorMessages.value = withUser
        persistMirrorMessages(withUser)
        _mirrorThinking.value = true
        _mirrorError.value = null

        viewModelScope.launch {
            try {
                val context = MirrorContext(
                    recentEntries = store.sortedEntries,
                    userDisplayName = _displayName.value,
                    localeTag = _language.value.tag,
                    conversation = _mirrorMessages.value,
                )
                val reply = withContext(Dispatchers.IO) {
                    ai.reply(trimmed, context) { resId, args ->
                        if (args == null || args.isEmpty()) string(resId)
                        else string(resId, *args)
                    }
                }
                val withReply = _mirrorMessages.value + reply
                _mirrorMessages.value = withReply
                persistMirrorMessages(withReply)
            } catch (e: Exception) {
                _mirrorError.value = when (e) {
                    is MirrorAIError.RateLimited -> when {
                        e.isAuthorPro -> string(R.string.mirror_quota_exhausted_pro, e.limit)
                        e.isAuthorPlus -> string(R.string.mirror_quota_exhausted_plus, e.limit)
                        else -> string(R.string.mirror_quota_exhausted_free, e.limit)
                    }
                    is MirrorAIError.NotConfigured -> string(R.string.mirror_error_not_configured)
                    is MirrorAIError.InvalidApiKey -> string(R.string.mirror_error_invalid_key)
                    is MirrorAIError.ProviderBusy -> string(R.string.mirror_error_busy)
                    is MirrorAIError.Network -> string(R.string.mirror_error_generic)
                    is MirrorAIError.Decoding -> string(R.string.mirror_error_decoding)
                    is MirrorAIError.EmptyInput -> null
                    // Never surface raw exception / Cloud AI JSON in the chat error line.
                    else -> string(R.string.mirror_error_generic)
                }
            } finally {
                _mirrorThinking.value = false
                _mirrorQuotaTick.value = _mirrorQuotaTick.value + 1
            }
        }
    }
}
