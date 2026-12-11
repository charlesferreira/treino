package dev.charlesferreira.treino.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** [TreinoApi] over OkHttp. [baseUrl] without the trailing slash; blank means no server set up. */
class HttpTreinoApi(baseUrl: String, private val client: OkHttpClient = defaultClient) : TreinoApi {
    private val base = baseUrl.trimEnd('/')
    val configured get() = base.isNotBlank()

    override suspend fun signInWithGoogle(idToken: String): SignedIn =
        signedIn(call("POST", "/auth/google", body = obj("id_token" to idToken)))

    override suspend fun startEmail(email: String) {
        call("POST", "/auth/email/start", body = obj("email" to email))
    }

    override suspend fun verifyEmail(email: String, code: String): SignedIn =
        signedIn(call("POST", "/auth/email/verify", body = obj("email" to email, "code" to code)))

    override suspend fun me(token: String): RemoteUser = user(call("GET", "/api/me", token))

    override suspend fun signOut(token: String) {
        call("POST", "/api/sign-out", token, JsonObject(emptyMap()))
    }

    override suspend fun deleteAccount(token: String) {
        call("DELETE", "/api/me", token)
    }

    override suspend fun sync(token: String, since: Long, changes: JsonObject): SyncPage {
        val res = call("POST", "/api/sync", token, JsonObject(mapOf("since" to JsonPrimitive(since), "changes" to changes)))
        return SyncPage(
            accepted = res["accepted"]?.jsonPrimitive?.int ?: 0,
            stale = res["stale"]?.jsonPrimitive?.int ?: 0,
            cursor = res.getValue("cursor").jsonPrimitive.long,
            more = res["more"]?.jsonPrimitive?.boolean ?: false,
            changes = (res["changes"] as? JsonObject).orEmpty().mapValues { (_, rows) ->
                (rows as JsonArray).map { it.jsonObject }
            },
        )
    }

    private fun obj(vararg pairs: Pair<String, String>) = JsonObject(pairs.associate { (k, v) -> k to JsonPrimitive(v) })

    private fun user(o: JsonObject) = RemoteUser(
        id = o.getValue("id").jsonPrimitive.content,
        email = o.getValue("email").jsonPrimitive.content,
        displayName = o["display_name"]?.jsonPrimitive?.contentOrNull,
    )

    private fun signedIn(o: JsonObject) = SignedIn(o.getValue("token").jsonPrimitive.content, user(o.getValue("user").jsonObject))

    private suspend fun call(method: String, path: String, token: String? = null, body: JsonElement? = null): JsonObject =
        withContext(Dispatchers.IO) {
            if (!configured) throw ApiException(0, "not_configured", "API_BASE_URL is empty")
            val request = Request.Builder()
                .url(base + path)
                .method(method, body?.toString()?.toRequestBody(jsonType))
                .apply { if (token != null) header("Authorization", "Bearer $token") }
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    val text = response.body.string()
                    val json = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
                    if (!response.isSuccessful) {
                        throw ApiException(response.code, json?.get("error")?.jsonPrimitive?.contentOrNull, json?.get("message")?.jsonPrimitive?.contentOrNull)
                    }
                    json ?: JsonObject(emptyMap())
                }
            } catch (e: IOException) {
                throw ApiException(0, "offline", e.message)
            }
        }

    private companion object {
        val jsonType = "application/json".toMediaType()
        val defaultClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}
