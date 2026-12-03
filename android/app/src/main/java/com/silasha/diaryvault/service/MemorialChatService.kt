package com.silasha.diaryvault.service

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import com.silasha.diaryvault.config.MemorialConfig
import com.silasha.diaryvault.config.FirebaseBootstrap
import kotlinx.coroutines.tasks.await

data class MemorialLookupResult(
    val authorUid: String,
    val displayName: String?,
    val phoneMasked: String?,
    /** Server memorialStatus: cooling | active when discoverable. */
    val memorialStatus: String? = null,
)

data class MemorialChatMessage(
    val id: String,
    val role: MemorialChatRole,
    val text: String,
    val createdAtMs: Long,
)

enum class MemorialChatRole {
    Visitor,
    Memorial,
}

data class MemorialChatSession(
    val authorUid: String,
    val displayName: String?,
    val messages: List<MemorialChatMessage>,
)

/**
 * Guest memorial social space — Cloud Functions only.
 * Never reads `users/{author}/entries` from the client.
 */
object MemorialChatService {
    suspend fun lookupByPhone(phoneE164: String): MemorialLookupResult {
        val data = call(
            MemorialConfig.LOOKUP_CALLABLE,
            mapOf("phoneE164" to phoneE164),
        )
        val authorUid = data["authorUid"] as? String
            ?: throw MemorialChatException.NotFound
        return MemorialLookupResult(
            authorUid = authorUid,
            displayName = data["displayName"] as? String,
            phoneMasked = data["phoneMasked"] as? String,
            memorialStatus = data["memorialStatus"] as? String,
        )
    }

    suspend fun openChat(authorUid: String): MemorialChatSession {
        val data = call(
            MemorialConfig.OPEN_CHAT_CALLABLE,
            mapOf("authorUid" to authorUid),
        )
        return MemorialChatSession(
            authorUid = data["authorUid"] as? String ?: authorUid,
            displayName = data["displayName"] as? String,
            messages = parseMessages(data["messages"]),
        )
    }

    /** Author own memorial page — uses openAuthorMemorialSpace (__author__ thread). */
    suspend fun openAuthorSpace(): MemorialChatSession {
        val data = call(MemorialConfig.OPEN_AUTHOR_SPACE_CALLABLE, emptyMap<String, Any>())
        val authorUid = data["authorUid"] as? String
            ?: throw MemorialChatException.NotFound
        return MemorialChatSession(
            authorUid = authorUid,
            displayName = data["displayName"] as? String,
            messages = parseMessages(data["messages"]),
        )
    }

    suspend fun sendMessage(authorUid: String, text: String): Pair<MemorialChatMessage, MemorialChatMessage> {
        val data = call(
            MemorialConfig.SEND_CHAT_CALLABLE,
            mapOf(
                "authorUid" to authorUid,
                "text" to text,
            ),
        )
        return parseSendPair(data)
    }

    /** Author own memorial page send — sendAuthorMemorialMessage. */
    suspend fun sendAuthorMessage(text: String): Pair<MemorialChatMessage, MemorialChatMessage> {
        val data = call(
            MemorialConfig.SEND_AUTHOR_MESSAGE_CALLABLE,
            mapOf("text" to text),
        )
        return parseSendPair(data)
    }

    private fun parseSendPair(data: Map<*, *>): Pair<MemorialChatMessage, MemorialChatMessage> {
        val visitor = parseMessage(data["visitorMessage"])
            ?: throw MemorialChatException.Underlying("Missing visitor message")
        val memorial = parseMessage(data["memorialMessage"])
            ?: throw MemorialChatException.Underlying("Missing memorial reply")
        return visitor to memorial
    }

    private fun parseMessages(raw: Any?): List<MemorialChatMessage> {
        val list = raw as? List<*> ?: return emptyList()
        return list.mapNotNull { parseMessage(it) }
    }

    private fun parseMessage(raw: Any?): MemorialChatMessage? {
        val map = raw as? Map<*, *> ?: return null
        val id = map["id"] as? String ?: return null
        val text = map["text"] as? String ?: return null
        val roleRaw = map["role"] as? String ?: "visitor"
        val role = if (roleRaw == "memorial") MemorialChatRole.Memorial else MemorialChatRole.Visitor
        val createdAtMs = when (val ms = map["createdAtMs"]) {
            is Number -> ms.toLong()
            else -> 0L
        }
        return MemorialChatMessage(id = id, role = role, text = text, createdAtMs = createdAtMs)
    }

    private suspend fun call(name: String, payload: Map<String, Any>): Map<*, *> {
        if (!FirebaseBootstrap.isConfigured || FirebaseAuth.getInstance().currentUser == null) {
            throw MemorialChatException.NotSignedIn
        }
        val functions = FirebaseFunctions.getInstance(MemorialConfig.FUNCTIONS_REGION)
        try {
            val result = functions.getHttpsCallable(name).call(payload).await()
            @Suppress("UNCHECKED_CAST")
            return (result.getData() as? Map<*, *>) ?: emptyMap<String, Any>()
        } catch (error: Exception) {
            throw mapError(error)
        }
    }

    private fun mapError(error: Exception): MemorialChatException {
        if (error is MemorialChatException) return error
        if (error is FirebaseFunctionsException) {
            return when (error.code) {
                FirebaseFunctionsException.Code.UNAUTHENTICATED -> MemorialChatException.NotSignedIn
                FirebaseFunctionsException.Code.NOT_FOUND -> MemorialChatException.NotFound
                FirebaseFunctionsException.Code.FAILED_PRECONDITION ->
                    MemorialChatException.Precondition(error.message ?: error.code.name)
                FirebaseFunctionsException.Code.INVALID_ARGUMENT ->
                    MemorialChatException.Invalid(error.message ?: error.code.name)
                else -> MemorialChatException.Underlying(error.message ?: error.code.name)
            }
        }
        return MemorialChatException.Underlying(error.message ?: error.toString())
    }
}

sealed class MemorialChatException(message: String) : Exception(message) {
    data object NotSignedIn : MemorialChatException("Sign in required")
    data object NotFound : MemorialChatException("Memorial space not available")
    data class Precondition(val detail: String) : MemorialChatException(detail)
    data class Invalid(val detail: String) : MemorialChatException(detail)
    data class Underlying(val detail: String) : MemorialChatException(detail)
}
