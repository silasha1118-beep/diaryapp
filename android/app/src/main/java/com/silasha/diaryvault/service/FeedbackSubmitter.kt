package com.silasha.diaryvault.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.util.Log
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import com.silasha.diaryvault.auth.AliyunSmsAuthProvider
import kotlinx.coroutines.tasks.await
import java.io.ByteArrayOutputStream

/**
 * Settings「意見提供」— calls Cloud Function [submitAppFeedback].
 * Recipient address stays server-side only (never shown in UI).
 * Photos: max [MAX_IMAGES], JPEG-compressed before upload.
 */
object FeedbackSubmitter {
    private const val TAG = "FeedbackSubmitter"
    private const val CALLABLE = "submitAppFeedback"

    /** Must match Cloud Function `MAX_FEEDBACK_IMAGES`. */
    const val MAX_IMAGES = 5

    private const val MAX_PIXEL = 1280
    private const val JPEG_QUALITY = 72
    private const val MAX_ENCODED_BYTES = 1 * 1024 * 1024

    data class FeedbackImage(
        val contentType: String,
        val dataBase64: String,
    )

    suspend fun submit(
        message: String,
        appVersion: String,
        images: List<FeedbackImage> = emptyList(),
    ): Result<Unit> {
        val trimmed = message.trim()
        if (trimmed.length < 3) {
            return Result.failure(FeedbackSubmitError.Empty)
        }
        if (images.size > MAX_IMAGES) {
            return Result.failure(FeedbackSubmitError.TooManyImages)
        }
        return try {
            val functions = FirebaseFunctions.getInstance(AliyunSmsAuthProvider.FUNCTIONS_REGION)
            val payload = hashMapOf<String, Any>(
                "message" to trimmed,
                "platform" to "android",
                "appVersion" to appVersion,
            )
            if (images.isNotEmpty()) {
                payload["images"] = images.map { img ->
                    hashMapOf(
                        "contentType" to img.contentType,
                        "dataBase64" to img.dataBase64,
                    )
                }
            }
            functions.getHttpsCallable(CALLABLE).call(payload).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Log.w(TAG, "submitAppFeedback failed", e)
            Result.failure(mapError(e))
        }
    }

    /** Compress a content Uri to JPEG base64 for the callable payload. */
    fun encodeImage(context: Context, uri: Uri): FeedbackImage? {
        val bitmap = context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input)
        } ?: return null
        val resized = resizeBitmap(bitmap, MAX_PIXEL)
        if (resized !== bitmap) bitmap.recycle()
        val out = ByteArrayOutputStream()
        val ok = resized.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        resized.recycle()
        if (!ok) return null
        val bytes = out.toByteArray()
        if (bytes.isEmpty() || bytes.size > MAX_ENCODED_BYTES) return null
        return FeedbackImage(
            contentType = "image/jpeg",
            dataBase64 = Base64.encodeToString(bytes, Base64.NO_WRAP),
        )
    }

    private fun resizeBitmap(bitmap: Bitmap, maxPixel: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxPixel || longest <= 0) return bitmap
        val scale = maxPixel.toFloat() / longest
        val w = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val h = (bitmap.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, w, h, true)
    }

    private fun mapError(error: Exception): FeedbackSubmitError {
        if (error is FeedbackSubmitError) return error
        if (error is FirebaseFunctionsException) {
            return when (error.code) {
                FirebaseFunctionsException.Code.INVALID_ARGUMENT -> {
                    val msg = error.message.orEmpty()
                    if (msg.contains("photo", ignoreCase = true) ||
                        msg.contains("image", ignoreCase = true) ||
                        msg.contains("At most", ignoreCase = true)
                    ) {
                        FeedbackSubmitError.TooManyImages
                    } else {
                        FeedbackSubmitError.Empty
                    }
                }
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
    data object TooManyImages : FeedbackSubmitError()
    data object Unavailable : FeedbackSubmitError()
    data object Failed : FeedbackSubmitError()
}
