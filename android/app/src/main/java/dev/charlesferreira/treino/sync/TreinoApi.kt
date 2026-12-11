package dev.charlesferreira.treino.sync

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** A signed-in person as the server returns it. */
data class RemoteUser(val id: String, val email: String, val displayName: String?)

data class SignedIn(val token: String, val user: RemoteUser)

/** One answer of POST /api/sync. [changes] by server table name (exercise, workout_session...). */
data class SyncPage(
    val accepted: Int,
    val stale: Int,
    val cursor: Long,
    val more: Boolean,
    val changes: Map<String, List<Map<String, JsonElement>>>,
)

/**
 * The server said no. [code] is its error field ("not_allowed", "missing_parent"...); [status] 0
 * means the server was not reached (no network, timeout).
 */
class ApiException(val status: Int, val code: String?, message: String? = null) : Exception(message ?: "$status $code") {
    val offline get() = status == 0
}

/** The server's API (server/README.md). Every call throws [ApiException]. */
interface TreinoApi {
    suspend fun signInWithGoogle(idToken: String): SignedIn
    suspend fun startEmail(email: String)
    suspend fun verifyEmail(email: String, code: String): SignedIn
    suspend fun me(token: String): RemoteUser
    suspend fun signOut(token: String)
    suspend fun deleteAccount(token: String)
    suspend fun sync(token: String, since: Long, changes: JsonObject): SyncPage
}
