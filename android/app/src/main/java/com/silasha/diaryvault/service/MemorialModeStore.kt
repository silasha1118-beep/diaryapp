package com.silasha.diaryvault.service

import android.util.Log
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import com.silasha.diaryvault.config.FirebaseBootstrap
import com.silasha.diaryvault.config.MemorialConfig
import com.silasha.diaryvault.sync.DiaryFirestoreSchema
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await

enum class MemorialStatus(val raw: String) {
    NONE("none"),
    COOLING("cooling"),
    ACTIVE("active");

    companion object {
        fun fromRaw(raw: String?): MemorialStatus =
            entries.firstOrNull { it.raw == raw } ?: NONE
    }
}

data class MemorialState(
    val status: MemorialStatus = MemorialStatus.NONE,
    val activatedAtMs: Long? = null,
    val coolingEndsAtMs: Long? = null,
    val restoredAtMs: Long? = null,
) {
    /** Cooling|active: block new diary writes; tab shell swaps Vault+Mirror → memorial page. */
    val isWriteRestricted: Boolean
        get() = status == MemorialStatus.COOLING || status == MemorialStatus.ACTIVE

    /** Legacy Mirror-tab gate; memorial shell replaces those tabs while restricted. */
    val isMirrorUnavailable: Boolean get() = isWriteRestricted
    val isCooling: Boolean get() = status == MemorialStatus.COOLING
    val isActive: Boolean get() = status == MemorialStatus.ACTIVE

    fun coolingRemainingMs(nowMs: Long = System.currentTimeMillis()): Long? {
        if (status != MemorialStatus.COOLING) return null
        val ends = coolingEndsAtMs ?: return null
        return (ends - nowMs).coerceAtLeast(0L)
    }
}

/**
 * Reads / mutates Memorial Mode fields on `users/{uid}` via Cloud Functions (+ local finalize).
 */
class MemorialModeStore {
    private val _state = MutableStateFlow(MemorialState())
    val state: StateFlow<MemorialState> = _state.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    fun clearError() {
        _lastError.value = null
    }

    suspend fun refresh(uid: String?) {
        if (uid.isNullOrBlank()) {
            _state.value = MemorialState()
            return
        }
        try {
            val snap = DiaryFirestoreSchema.userDocument(uid).get().await()
            applySnapshot(snap.data)
            val current = _state.value
            if (current.isCooling) {
                val ends = current.coolingEndsAtMs
                if (ends != null && System.currentTimeMillis() >= ends) {
                    finalizeIfDue()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "refresh failed: ${e.message}")
            _lastError.value = e.message
        }
    }

    /** After OTP verification succeeds — enter cooling via callable. */
    suspend fun activateAfterOtpVerified() {
        _busy.value = true
        _lastError.value = null
        try {
            val data = call(MemorialConfig.ACTIVATE_CALLABLE, emptyMap())
            applyCallable(data)
        } catch (e: Exception) {
            _lastError.value = mapError(e)
            throw e
        } finally {
            _busy.value = false
        }
    }

    suspend fun cancelCooling() {
        _busy.value = true
        _lastError.value = null
        try {
            val data = call(MemorialConfig.CANCEL_CALLABLE, emptyMap())
            applyCallable(data)
        } catch (e: Exception) {
            _lastError.value = mapError(e)
            throw e
        } finally {
            _busy.value = false
        }
    }

    suspend fun finalizeIfDue(): Boolean {
        val data = call(MemorialConfig.FINALIZE_CALLABLE, emptyMap())
        applyCallable(data)
        return data["changed"] as? Boolean == true
    }

    private fun applySnapshot(data: Map<String, Any>?) {
        if (data == null) {
            _state.value = MemorialState()
            return
        }
        _state.value = MemorialState(
            status = MemorialStatus.fromRaw(data[MemorialConfig.STATUS_FIELD] as? String),
            activatedAtMs = timestampMs(data[MemorialConfig.ACTIVATED_AT_FIELD]),
            coolingEndsAtMs = timestampMs(data[MemorialConfig.COOLING_ENDS_AT_FIELD]),
            restoredAtMs = timestampMs(data[MemorialConfig.RESTORED_AT_FIELD]),
        )
    }

    private fun applyCallable(data: Map<*, *>) {
        val status = MemorialStatus.fromRaw(data["memorialStatus"] as? String)
        var activated = millis(data["memorialActivatedAtMs"]) ?: _state.value.activatedAtMs
        var ends = millis(data["memorialCoolingEndsAtMs"]) ?: _state.value.coolingEndsAtMs
        val restored = millis(data["memorialRestoredAtMs"]) ?: _state.value.restoredAtMs
        if (status == MemorialStatus.NONE) {
            activated = null
            ends = null
        }
        _state.value = MemorialState(
            status = status,
            activatedAtMs = activated,
            coolingEndsAtMs = ends,
            restoredAtMs = restored,
        )
    }

    private fun timestampMs(raw: Any?): Long? = when (raw) {
        is Timestamp -> raw.toDate().time
        is Number -> raw.toLong()
        else -> null
    }

    private fun millis(raw: Any?): Long? = when (raw) {
        is Number -> raw.toLong()
        else -> null
    }

    private suspend fun call(name: String, payload: Map<String, Any>): Map<*, *> {
        if (!FirebaseBootstrap.isConfigured || FirebaseAuth.getInstance().currentUser == null) {
            throw MemorialModeException.NotSignedIn
        }
        val functions = FirebaseFunctions.getInstance(MemorialConfig.FUNCTIONS_REGION)
        val result = functions.getHttpsCallable(name).call(payload).await()
        @Suppress("UNCHECKED_CAST")
        return (result.getData() as? Map<*, *>)
            ?: emptyMap<String, Any>()
    }

    private fun mapError(error: Exception): String {
        if (error is MemorialModeException) return error.message ?: error.toString()
        if (error is FirebaseFunctionsException) {
            return error.message ?: error.code.name
        }
        return error.message ?: error.toString()
    }

    companion object {
        private const val TAG = "MemorialMode"
    }
}

sealed class MemorialModeException(message: String) : Exception(message) {
    data object NotSignedIn : MemorialModeException("Sign in required")
}
