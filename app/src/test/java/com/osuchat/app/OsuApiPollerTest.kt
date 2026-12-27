package com.osuchat.app

import com.google.gson.GsonBuilder
import com.osuchat.app.data.network.NerinyanApiService
import com.osuchat.app.data.network.OAuthConfig
import com.osuchat.app.data.network.OAuthTokenExchangeRequest
import com.osuchat.app.data.network.OsuApiException
import com.osuchat.app.data.network.OsuApiPoller
import com.osuchat.app.data.network.OsuApiPollerEvent
import com.osuchat.app.data.network.OsuApiService
import com.osuchat.app.data.network.OsuAuthService
import com.osuchat.app.data.network.PublicBeatmapApiService
import com.osuchat.app.data.preferences.CredentialCipher
import com.osuchat.app.data.preferences.OAuthTokenData
import com.osuchat.app.data.preferences.OAuthTokenStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.KeyGenerator

class OsuApiPollerTest {

    private lateinit var authProxyServer: MockWebServer
    private lateinit var osuServer: MockWebServer
    private lateinit var catboyServer: MockWebServer
    private lateinit var nerinyanServer: MockWebServer
    private lateinit var tokenStore: InMemoryTokenStore
    private lateinit var authService: OsuAuthService
    private lateinit var apiService: OsuApiService
    private lateinit var publicBeatmapApi: PublicBeatmapApiService
    private lateinit var nerinyanApi: NerinyanApiService
    private lateinit var poller: OsuApiPoller

    private class InMemoryTokenStore(
        initial: OAuthTokenData? = null,
        private val onBeforeUpdate: (suspend () -> Unit)? = null
    ) : OAuthTokenStore {
        private val ref = AtomicReference(initial)
        val updateCount = AtomicInteger(0)
        val clearCount = AtomicInteger(0)

        override suspend fun getOAuthTokens(): OAuthTokenData? = ref.get()

        override suspend fun updateOAuthTokens(
            accessToken: String,
            refreshToken: String,
            expiresAtMillis: Long
        ) {
            onBeforeUpdate?.invoke()
            updateCount.incrementAndGet()
            ref.set(OAuthTokenData(accessToken, refreshToken, expiresAtMillis))
        }

        override suspend fun clearOAuthTokens() {
            clearCount.incrementAndGet()
            ref.set(null)
        }
    }

    @Before
    fun setUp() {
        authProxyServer = MockWebServer()
        osuServer = MockWebServer()
        catboyServer = MockWebServer()
        nerinyanServer = MockWebServer()
        authProxyServer.start()
        osuServer.start()
        catboyServer.start()
        nerinyanServer.start()

        val gson = GsonBuilder().create()
        val client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .build()

        val authProxyRetrofit = Retrofit.Builder()
            .baseUrl(authProxyServer.url("/"))
            .client(client)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .build()
        val osuRetrofit = Retrofit.Builder()
            .baseUrl(osuServer.url("/"))
            .client(client)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .build()
        val catboyRetrofit = Retrofit.Builder()
            .baseUrl(catboyServer.url("/"))
            .client(client)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .build()
        val nerinyanRetrofit = Retrofit.Builder()
            .baseUrl(nerinyanServer.url("/"))
            .client(client)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .build()

        authService = authProxyRetrofit.create(OsuAuthService::class.java)
        apiService = osuRetrofit.create(OsuApiService::class.java)
        publicBeatmapApi = catboyRetrofit.create(PublicBeatmapApiService::class.java)
        nerinyanApi = nerinyanRetrofit.create(NerinyanApiService::class.java)

        tokenStore = InMemoryTokenStore(
            OAuthTokenData(
                accessToken = "stale-access-1",
                refreshToken = "stale-refresh-1",
                expiresAtMillis = System.currentTimeMillis() + 3_600_000L
            )
        )
        poller = OsuApiPoller(
            authService = authService,
            apiService = apiService,
            publicBeatmapApi = publicBeatmapApi,
            nerinyanApi = nerinyanApi,
            prefs = tokenStore,
            cloudflareChallengeManagerOrNull = null
        )
    }

    @After
    fun tearDown() {
        poller.stopPolling()
        authProxyServer.shutdown()
        osuServer.shutdown()
        catboyServer.shutdown()
        nerinyanServer.shutdown()
    }

    @Test
    fun `concurrent 401 responses trigger only one token refresh request`() = runBlocking {
        val refreshCount = AtomicInteger(0)
        val capturedAuthHeader = AtomicReference<String?>(null)
        val capturedContentType = AtomicReference<String?>(null)
        val capturedAccept = AtomicReference<String?>(null)
        val capturedRefreshBody = AtomicReference<String>("")

        authProxyServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return if (request.path == "/") {
                    refreshCount.incrementAndGet()
                    capturedAuthHeader.set(request.getHeader("Authorization"))
                    capturedContentType.set(request.getHeader("Content-Type"))
                    capturedAccept.set(request.getHeader("Accept"))
                    capturedRefreshBody.set(request.body.readUtf8())
                    Thread.sleep(120)
                    MockResponse()
                        .setResponseCode(200)
                        .setBody(
                            """{"access_token":"fresh-access-2","refresh_token":"fresh-refresh-2","expires_in":3600}"""
                        )
                } else {
                    MockResponse().setResponseCode(404)
                }
            }
        }

        osuServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/api/v2/me" -> {
                        if (request.getHeader("Authorization") == "Bearer fresh-access-2") {
                            MockResponse()
                                .setResponseCode(200)
                                .setBody("""{"id":2,"username":"peppy"}""")
                        } else {
                            MockResponse().setResponseCode(401)
                        }
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val users = coroutineScope {
            (1..5).map {
                async {
                    poller.withBearerRetry { bearer ->
                        apiService.getMe(bearer)
                    }
                }
            }.awaitAll()
        }

        assertEquals(5, users.size)
        assertTrue(users.all { it.username == "peppy" })
        assertEquals(1, refreshCount.get())
        assertEquals(1, tokenStore.updateCount.get())
        assertNull(capturedAuthHeader.get())
        assertTrue(capturedContentType.get().orEmpty().contains("application/json"))
        assertEquals("application/json", capturedAccept.get())
        val refreshBody = capturedRefreshBody.get()
        assertTrue(refreshBody.contains("\"grant_type\":\"refresh_token\""))
        assertTrue(refreshBody.contains("\"refresh_token\":\"stale-refresh-1\""))
        assertFalse(refreshBody.contains("client_secret"))
        val updated = tokenStore.getOAuthTokens()
        assertNotNull(updated)
        assertEquals("fresh-access-2", updated?.accessToken)
        assertEquals("fresh-refresh-2", updated?.refreshToken)
    }

    @Test
    fun `revoked refresh token clears OAuth tokens and emits AuthFailed`() = runBlocking {
        authProxyServer.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant"}"""))

        val nextEvent = async { poller.events.first() }
        val result = poller.getValidBearerToken(forceRefresh = true, failedBearerToken = "Bearer stale-access-1")

        assertNull(result)
        assertNull(tokenStore.getOAuthTokens())
        assertEquals(1, tokenStore.clearCount.get())
        val event = nextEvent.await()
        assertTrue(event is OsuApiPollerEvent.AuthFailed)
        assertEquals(
            OsuApiPoller.SESSION_EXPIRED_MESSAGE,
            (event as OsuApiPollerEvent.AuthFailed).message
        )
    }

    @Test
    fun `authorization_code exchange posts JSON to worker proxy without client_secret or Bearer header`() = runBlocking {
        authProxyServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"token_type":"Bearer","expires_in":86400,"access_token":"acc-1","refresh_token":"ref-1"}""")
        )
        authProxyServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"token_type":"Bearer","expires_in":86400,"access_token":"acc-2","refresh_token":"ref-2"}""")
        )

        val resWithoutVerifier = authService.exchangeAuthorizationCode(
            OAuthTokenExchangeRequest(
                code = "code-no-pkce",
                redirectUri = OAuthConfig.REDIRECT_URI,
                codeVerifier = null
            )
        )
        assertEquals("acc-1", resWithoutVerifier.accessToken)
        val req1 = authProxyServer.takeRequest()
        assertEquals("POST", req1.method)
        assertEquals("/", req1.path)
        assertNull(req1.getHeader("Authorization"))
        assertTrue(req1.getHeader("Content-Type").orEmpty().contains("application/json"))
        assertEquals("application/json", req1.getHeader("Accept"))
        val body1 = req1.body.readUtf8()
        assertTrue(body1.contains("\"grant_type\":\"authorization_code\""))
        assertTrue(body1.contains("\"code\":\"code-no-pkce\""))
        assertTrue(body1.contains("\"redirect_uri\":\"http://127.0.0.1:42069/callback\""))
        assertFalse(body1.contains("code_verifier"))
        assertFalse(body1.contains("client_secret"))

        val resWithVerifier = authService.exchangeAuthorizationCode(
            OAuthTokenExchangeRequest(
                code = "code-with-pkce",
                redirectUri = OAuthConfig.REDIRECT_URI,
                codeVerifier = "verifier-abc"
            )
        )
        assertEquals("acc-2", resWithVerifier.accessToken)
        val req2 = authProxyServer.takeRequest()
        assertNull(req2.getHeader("Authorization"))
        val body2 = req2.body.readUtf8()
        assertTrue(body2.contains("\"code_verifier\":\"verifier-abc\""))
        assertFalse(body2.contains("client_secret"))
    }

    @Test
    fun `429 with Retry-After honors backoff delay and retries`() = runBlocking {
        val attempts = AtomicInteger(0)
        osuServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/api/v2/me") {
                    return if (attempts.incrementAndGet() == 1) {
                        MockResponse()
                            .setResponseCode(429)
                            .addHeader("Retry-After", "1")
                    } else {
                        MockResponse()
                            .setResponseCode(200)
                            .setBody("""{"id":777,"username":"cookiezi"}""")
                    }
                }
                return MockResponse().setResponseCode(404)
            }
        }

        val startMs = System.currentTimeMillis()
        val me = poller.withBearerRetry { bearer ->
            apiService.getMe(bearer)
        }
        val elapsedMs = System.currentTimeMillis() - startMs

        assertEquals("cookiezi", me.username)
        assertEquals(2, attempts.get())
        assertTrue("Expected >=900ms Retry-After backoff, actual=${elapsedMs}ms", elapsedMs >= 900L)
    }

    @Test
    fun `mirror fallback activates on 403 429 and 5xx`() = runBlocking {
        val codesToTest = listOf(403, 429, 503)
        for (code in codesToTest) {
            poller.resetAuthState()
            osuServer.enqueue(MockResponse().setResponseCode(code))
            catboyServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"id":75,"beatmapset_id":1,"version":"Normal","difficulty_rating":2.4}""")
            )

            val beatmap = poller.withMirrorFallback(
                primary = {
                    poller.withBearerRetry { bearer ->
                        apiService.getBeatmap(bearer, 75L)
                    }
                },
                fallback = {
                    poller.getBeatmapFromMirrors(75L)
                }
            )

            assertNotNull("Expected mirror beatmap fallback on HTTP $code", beatmap)
            assertEquals(75L, beatmap?.id)
            assertEquals("Normal", beatmap?.version)
        }

        // Verify catboy -> nerinyan search mirror chain when catboy returns 500
        catboyServer.enqueue(MockResponse().setResponseCode(500))
        nerinyanServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""[{"id":129891,"title":"Freedom Dive","artist":"xi","creator":"Nakagawa-Kanon"}]""")
        )
        val searchResults = poller.searchBeatmapsetsFromMirrors(query = "freedom dive", modeInt = 0, limit = 10)
        assertEquals(1, searchResults.size)
        assertEquals("Freedom Dive", searchResults.first().title)

        assertFalse(poller.shouldFallbackToMirror(OsuApiException(404, "Not found")))
        assertTrue(poller.shouldFallbackToMirror(OsuApiException(500, "Internal error")))
        assertTrue(poller.shouldFallbackToMirror(OsuApiException(503, "Unavailable")))
    }

    @Test
    fun `CredentialCipher AES-GCM encrypt decrypt roundtrip produces unique IV ciphertexts`() {
        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        val key = keyGen.generateKey()

        val secret = "super-secret-oauth-token-123"
        val enc1 = CredentialCipher.encrypt(secret, key)
        val enc2 = CredentialCipher.encrypt(secret, key)

        assertTrue(CredentialCipher.isEncrypted(enc1))
        assertTrue(CredentialCipher.isEncrypted(enc2))
        assertNotEquals(secret, enc1)
        assertNotEquals("Fresh random IV must yield unique ciphertexts", enc1, enc2)
        assertEquals(secret, CredentialCipher.decrypt(enc1, key))
        assertEquals(secret, CredentialCipher.decrypt(enc2, key))
        assertEquals("legacy-plaintext-token", CredentialCipher.decrypt("legacy-plaintext-token", key))
    }

    @Test
    fun `rotated refresh token persists even when caller coroutine cancels during token store write`() = runBlocking {
        val writeStarted = CompletableDeferred<Unit>()
        val cancellingStore = InMemoryTokenStore(
            initial = OAuthTokenData(
                accessToken = "stale-access-1",
                refreshToken = "stale-refresh-1",
                expiresAtMillis = System.currentTimeMillis() - 1_000L
            ),
            onBeforeUpdate = {
                writeStarted.complete(Unit)
                delay(80L)
            }
        )
        val testPoller = OsuApiPoller(
            authService = authService,
            apiService = apiService,
            publicBeatmapApi = publicBeatmapApi,
            nerinyanApi = nerinyanApi,
            prefs = cancellingStore,
            cloudflareChallengeManagerOrNull = null
        )

        authProxyServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"access_token":"rotated-access-2","refresh_token":"rotated-refresh-2","expires_in":3600}""")
        )

        val job = launch {
            testPoller.getValidBearerToken(forceRefresh = true)
        }
        writeStarted.await()
        job.cancel()
        job.join()

        val persisted = cancellingStore.getOAuthTokens()
        assertNotNull("Rotated tokens must persist despite caller cancellation", persisted)
        assertEquals("rotated-access-2", persisted?.accessToken)
        assertEquals("rotated-refresh-2", persisted?.refreshToken)
        assertEquals(1, cancellingStore.updateCount.get())
    }

    @Test
    fun `429 marks poller rate-limited immediately before inline retry completes`() = runBlocking {
        val sawRateLimitedDuringRetry = CompletableDeferred<Boolean>()
        val attempts = AtomicInteger(0)
        osuServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/api/v2/me") {
                    return if (attempts.incrementAndGet() == 1) {
                        MockResponse()
                            .setResponseCode(429)
                            .addHeader("Retry-After", "2")
                    } else {
                        MockResponse()
                            .setResponseCode(200)
                            .setBody("""{"id":9,"username":"rafis"}""")
                    }
                }
                return MockResponse().setResponseCode(404)
            }
        }

        val probeJob = launch {
            delay(150L)
            sawRateLimitedDuringRetry.complete(poller.isRateLimited())
        }
        val me = poller.withBearerRetry { bearer -> apiService.getMe(bearer) }
        probeJob.join()

        assertEquals("rafis", me.username)
        assertTrue("Expected poller.isRateLimited() == true during 429 backoff", sawRateLimitedDuringRetry.await())
    }

    @Test
    fun `coalesceGet keeps in-flight request shared when first caller cancels`() = runBlocking {
        val executions = AtomicInteger(0)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()

        val firstCaller = launch {
            poller.coalesceGet<String>("shared_key", minIntervalMs = 0L) {
                executions.incrementAndGet()
                started.complete(Unit)
                gate.await()
                "result-ok"
            }
        }
        started.await()
        firstCaller.cancel()
        firstCaller.join()

        val secondCaller = async {
            poller.coalesceGet("shared_key", minIntervalMs = 0L) {
                executions.incrementAndGet()
                "should-not-run"
            }
        }
        delay(50L)
        gate.complete(Unit)

        assertEquals("result-ok", secondCaller.await())
        assertEquals("In-flight request should execute once despite first caller cancel", 1, executions.get())
    }
}
