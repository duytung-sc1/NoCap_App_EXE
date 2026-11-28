package com.nocap.app.data.research

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.resumeWithException

/** Cancellation closes the actual network call, including when leaving the screen. */
internal suspend fun awaitResearchJson(call: Call, checkProfile: () -> Unit): JSONObject = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if(continuation.isActive) continuation.resumeWithException(e)
        }
        override fun onResponse(call: Call, response: Response) {
            val result=runCatching { response.use {
                checkProfile()
                check(it.isSuccessful) { "Không thể đồng bộ chủ đề (HTTP ${it.code})" }
                JSONObject(it.body?.string().orEmpty())
            } }
            if(continuation.isActive) continuation.resumeWith(result)
        }
    })
}
