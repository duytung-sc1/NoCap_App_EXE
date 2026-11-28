package com.nocap.app

import com.nocap.app.data.research.awaitResearchJson
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchCancellationTest {
    @Test fun leavingDuringNetworkWaitCancelsTheActualCall() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.start()
            val call=OkHttpClient().newCall(Request.Builder().url(server.url("/" )).build())
            runBlocking {
                try { withTimeout(250) { awaitResearchJson(call) {} } }
                catch (_: TimeoutCancellationException) { }
            }
            assertTrue(call.isCanceled())
        }
    }
}
