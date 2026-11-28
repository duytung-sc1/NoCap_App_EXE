package com.nocap.app

import com.nocap.app.data.auth.AuthenticatedHttpClient
import com.nocap.app.data.sync.Profiles
import com.nocap.app.domain.repository.AuthTokenProvider
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class AuthenticatedHttpClientReliabilityTest {
    @Before fun selectOwner() { Profiles.select("ACCOUNT:qa-a") }
    @After fun resetOwner() { Profiles.select(Profiles.LOCAL) }

    @Test fun `an action queued for A cannot obtain B token after account switch`() = runBlocking {
        var tokenCalls = 0
        var requests = 0
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("{}".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val provider = object : AuthTokenProvider {
            override suspend fun getIdToken(forceRefresh: Boolean): String { tokenCalls++; return "qa-token-b" }
        }
        Profiles.select("ACCOUNT:qa-b")
        val result = runCatching {
            AuthenticatedHttpClient(provider, transport).execute("http://localhost/api/v1/me", "PATCH", "{}", expectedProfile = "ACCOUNT:qa-a").close()
        }
        assertTrue(result.isFailure)
        assertEquals(0, tokenCalls)
        assertEquals(0, requests)
    }

    @Test fun `a private mutation is not retried under another account after a 401`() = runBlocking {
        val sent = mutableListOf<String?>()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            sent.add(request.header("Authorization"))
            Profiles.select("ACCOUNT:qa-b")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(401).message("Unauthorized")
                .body("{}".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val provider = object : AuthTokenProvider {
            override suspend fun getIdToken(forceRefresh: Boolean) = if (forceRefresh) "qa-token-b" else "qa-token-a"
        }
        val result = runCatching { AuthenticatedHttpClient(provider, transport).execute("http://localhost/api/v1/me", "PATCH", "{\"displayName\":\"Account A\"}").close() }
        assertTrue("An account switch must interrupt the old mutation", result.isFailure)
        assertEquals(listOf("Bearer qa-token-a"), sent)
    }

    @Test fun `an account switch while obtaining a token prevents sending the old operation`() = runBlocking {
        var sent = 0
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            sent++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("{}".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val provider = object : AuthTokenProvider {
            override suspend fun getIdToken(forceRefresh: Boolean): String {
                Profiles.select("ACCOUNT:qa-b")
                return "qa-token-b"
            }
        }
        val result = runCatching { AuthenticatedHttpClient(provider, transport).execute("http://localhost/api/v1/me", "DELETE").close() }
        assertTrue(result.isFailure)
        assertEquals(0, sent)
    }

    @Test fun `a 401 body remains readable when no refreshed token is available`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(401).setBody("{\"error\":\"expired\"}"))
            val provider = object : AuthTokenProvider {
                override suspend fun getIdToken(forceRefresh: Boolean) = if (forceRefresh) null else "qa-token-a"
            }
            AuthenticatedHttpClient(provider).execute(server.url("/api/v1/me").toString()).use {
                assertEquals(401, it.code)
                assertEquals("{\"error\":\"expired\"}", it.body!!.string())
            }
            assertEquals(1, server.requestCount)
        } finally { server.shutdown() }
    }

    @Test fun `a successful old account reply is rejected and closed`() = runBlocking {
        var closed = false
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            Profiles.select("ACCOUNT:qa-b")
            val data = okio.Buffer().writeUtf8("{\"id\":\"qa-a\"}")
            val body = object : okhttp3.ResponseBody() {
                private val source = object : okio.ForwardingSource(data) {
                    override fun close() { closed = true; super.close() }
                }.buffer()
                override fun contentType() = "application/json".toMediaType()
                override fun contentLength() = -1L
                override fun source() = source
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body).build()
        }.build()
        val provider = object : AuthTokenProvider {
            override suspend fun getIdToken(forceRefresh: Boolean) = "qa-token-a"
        }
        val result = runCatching {
            AuthenticatedHttpClient(provider, transport).execute("http://localhost/api/v1/me").close()
        }
        assertTrue(result.isFailure)
        assertTrue("Discarded private response must release its body", closed)
    }

    @Test fun `canceling a suspended request cancels the socket without waiting for read timeout`() = runBlocking {
        val server = MockWebServer()
        server.start()
        val transport = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
        val provider = object : AuthTokenProvider {
            override suspend fun getIdToken(forceRefresh: Boolean) = "qa-token-a"
        }
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val operation = launch { AuthenticatedHttpClient(provider, transport).execute(server.url("/wait").toString()).use {} }
        try {
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(3, TimeUnit.SECONDS) })
            withTimeout(1000) { operation.cancelAndJoin() }
        } finally { operation.cancel(); server.shutdown() }
    }
}
