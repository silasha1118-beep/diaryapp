package com.silasha.diaryvault.service

import android.util.Log
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import com.silasha.diaryvault.auth.AliyunSmsAuthProvider
import kotlinx.coroutines.tasks.await

/**
 * Settings「意見提供」— calls Cloud Function [submitAppFeedback].
 * Recipient address stays server-side only (never shown in UI).
 */
object FeedbackSubmitter {
    private const val TAG = "FeedbackSubmitter"
    private const val CALLABLE = "submitAppFeedback"

    suspend fun submit(message: String, appVersion: String): Result<Unit> {
        val trimmed = message.trim()
        if (trimmed.length < 3) {
            return Result.failure(FeedbackSubmitError.Empty)
        }
        return try {
            val functions = FirebaseFunctions.getInstance(AliyunSmsAuthProvider.FUNCTIONS_REGION)
            val payload = hashMapOf<String, Any>(
                "message" to trimmed,
                "platform" to "android",
                "appVersion" to appVersion,
            )
            functions.getHttpsCallable(CALLABLE).call(payload).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Log.w(TAG, "submitAppFeedback failed", e)
            Result.failure(mapError(e))
        }
    }

    private fun mapError(error: Exception): FeedbackSubmitError {
        if (error is FeedbackSubmitError) return error
        if (error is FirebaseFunctionsException) {
            return when (error.code) {
                FirebaseFunctionsException.Code.INVALID_ARGUMENT -> FeedbackSubmitError.Empty
                FirebaseFunctionsException.Code.FAILED_PRECONDITION,
                FirebaseFunctionsException.Code.NOT_FOUND,
                -> FeedbackSubmitError.Unavailable
                else -> FeedbackSubmitError.Failed
            }
        }
        val msg = error.message.orEmpty()
        if (msg.contains("NOT_FOUND", ignoreCase = true)) {
            return FeedbackSubmitError.Unavailable
        }
        return FeedbackSubmitError.Failed
    }
}

sealed class FeedbackSubmitError : Exception() {
    data object Empty : FeedbackSubmitError()
    data object Unavailable : FeedbackSubmitError()
    data object Failed : FeedbackSubmitError()
}
