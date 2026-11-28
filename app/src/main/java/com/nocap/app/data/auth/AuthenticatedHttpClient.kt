package com.nocap.app.data.auth

import com.nocap.app.domain.repository.AuthTokenProvider
import com.nocap.app.data.sync.Profiles
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resumeWithException

class AuthenticatedHttpClient(
    private val tokenProvider: AuthTokenProvider,
    private val okHttpClient: OkHttpClient = OkHttpClient()
) {
    private val mediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun execute(
        url: String,
        method: String = "GET",
        jsonBody: String? = null,
        expectedProfile: String? = null
    ): Response {
        val owner = expectedProfile ?: Profiles.active.value
        fun checkOwner() { check(Profiles.active.value == owner) { "Tài khoản đã thay đổi" } }
        checkOwner()
        val token = tokenProvider.getIdToken(forceRefresh = false)
            ?.takeIf { it.isNotBlank() } ?: throw IllegalStateException("Người dùng chưa được xác thực")
        checkOwner()

        val body = jsonBody?.toRequestBody(mediaType)
            ?: if (method in listOf("POST", "PUT", "PATCH")) "".toRequestBody(mediaType) else null

        var request = Request.Builder()
            .url(url)
            .method(method, body)
            .header("Authorization", "Bearer $token")
            .build()

        var response = executeRequest(request)

        // 401 stale token: force refresh token and retry at most once
        if (response.code == 401) {
            val freshToken = try {
                checkOwner()
                tokenProvider.getIdToken(forceRefresh = true).also { checkOwner() }
            } catch (error: Throwable) {
                response.close()
                throw error
            }
            if (!freshToken.isNullOrBlank()) {
                response.close()
                request = Request.Builder()
                    .url(url)
                    .method(method, body)
                    .header("Authorization", "Bearer $freshToken")
                    .build()
                response = executeRequest(request)
            }
        }

        // A successful response can also arrive after logout/account switching.
        // Do not let callers apply the previous account's result to the new UI.
        try {
            checkOwner()
        } catch (error: Throwable) {
            response.close()
            throw error
        }
        return response
    }

    private suspend fun executeRequest(request: Request): Response = suspendCancellableCoroutine { continuation ->
        val call = okHttpClient.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                if (continuation.isActive) continuation.resumeWithException(error)
            }
            override fun onResponse(call: Call, response: Response) {
                continuation.resume(response) { _, value, _ -> value.close() }
            }
        })
    }
}

