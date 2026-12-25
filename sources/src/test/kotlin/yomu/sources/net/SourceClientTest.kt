package yomu.sources.net

import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.serializer
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.Cache
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import yomu.source.Limits
import yomu.source.Problem
import yomu.sources.FakeServer
import yomu.sources.assertProblem

@OptIn(ExperimentalCoroutinesApi::class)
class SourceClientTest {
    private val server = FakeServer()
    private val other = FakeServer()
    private val key = Credential.ApiKey("s3cret")

    @AfterTest
    fun close() {
        server.close()
        other.close()
    }

    @Test
    fun `answers turn into the right problem`() = runBlocking {
        val client = server.client()
        val expected = mapOf(
            401 to Problem.SIGN_IN, 403 to Problem.NOT_ALLOWED, 404 to Problem.GONE, 410 to Problem.GONE,
            429 to Problem.BUSY, 503 to Problem.BUSY, 500 to Problem.BROKEN, 418 to Problem.BROKEN,
            // A proxy in front of a home server that restarts or is slow.
            408 to Problem.BUSY, 502 to Problem.BUSY, 504 to Problem.BUSY, 522 to Problem.BUSY, 530 to Problem.BUSY,
        )
        for ((code, problem) in expected) {
            server.on("GET /x") { MockResponse(code = code) }
            assertProblem(problem) { client.send(server.url("/x")) }
        }
    }

    @Test
    fun `waits as long as a busy server asks`() = runBlocking {
        server.on("GET /x") { FakeServer.answer("", "Retry-After" to "120", code = 429) }
        assertEquals(120_000, assertProblem(Problem.BUSY) { server.client().send(server.url("/x")) }.retryAfterMs)
    }

    @Test
    fun `reads both ways of writing retry-after`() {
        val now = Instant.parse("2026-12-24T12:00:00Z")
        assertEquals(30_000, SourceClient.retryAfterMs("30", now))
        assertEquals(90_000, SourceClient.retryAfterMs("Thu, 24 Dec 2026 12:01:30 GMT", now))
        listOf(null, "", "soon", "-5", "99999999999", "Thu, 24 Dec 2026 11:00:00 GMT", "Thu, 24 Dec 2099 11:00:00 GMT").forEach {
            assertNull(SourceClient.retryAfterMs(it, now), "$it")
        }
    }

    @Test
    fun `a dropped line is an IOException, not a problem to react to`() = runBlocking {
        server.on("GET /x") { MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build() }
        assertFailsWith<IOException> { server.client().send(server.url("/x")) }
        server.on("GET /half") {
            MockResponse.Builder().body("x".repeat(100_000)).onResponseBody(SocketEffect.CloseSocket()).build()
        }
        assertFailsWith<IOException> { server.client().send(server.url("/half")) }
        Unit
    }

    @Test
    fun `a cut answer over HTTP 2 is an IOException too`() = runBlocking {
        val cut = MockWebServer()
        cut.protocols = listOf(Protocol.H2_PRIOR_KNOWLEDGE)
        cut.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                MockResponse.Builder().body("[1,2,3,").setHeader("Content-Length", "5000").build()
        }
        cut.use {
            it.start()
            val http = OkHttpClient.Builder().protocols(cut.protocols).build()
            val client = SourceClient(http, it.url("/"), limits = FakeServer.FAST)
            assertFailsWith<IOException> { client.json(it.url("/x"), Int.serializer(), what = "it") }
        }
        Unit
    }

    @Test
    fun `an empty answer means the thing is gone`() = runBlocking {
        server.on("GET /x") { MockResponse(code = 204) }
        assertProblem(Problem.GONE) { server.client().json(server.url("/x"), Int.serializer(), what = "it") }
        Unit
    }

    @Test
    fun `a pasted key loses what does not belong in it`() = runBlocking {
        server.json("GET /x", "1")
        for (pasted in listOf(" s3cret\n", "s3cret\u200B", "s3c\r\nret", "\uFEFFs3cret\u00A0")) {
            val client = server.client(Credential.ApiKey(pasted))
            client.send(server.url("/x"))
            assertEquals("s3cret", server.requests.last().headers["X-API-Key"])
            assertEquals("s3cret", client.apiKey)
        }
    }

    @Test
    fun `an unreadable answer is not quoted, it can hold the key`() = runBlocking {
        server.json("GET /x", """{"apiKey":"s3cret","cut":""")
        val thrown = assertProblem(Problem.BROKEN) { server.client(key).json(server.url("/x"), Int.serializer(), what = "it") }
        assertFalse("s3cret" in thrown.stackTraceToString())
    }

    @Test
    fun `the app's cache and cookies are left out`() = runBlocking {
        val folder = Files.createTempDirectory("cache").toFile()
        val jar = object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = error("saved a cookie")
            override fun loadForRequest(url: HttpUrl) = listOf(Cookie.Builder().name("session").value("other").domain(url.host).build())
        }
        Cache(folder, 1_000_000).use { cache ->
            val client = SourceClient(server.http.newBuilder().cache(cache).cookieJar(jar).build(), server.url(), limits = FakeServer.FAST)
            var chapters = 1
            server.on("GET /s3cret/list") { FakeServer.answer("${chapters++}", "Cache-Control" to "max-age=3600", "Set-Cookie" to "a=b") }
            assertEquals(listOf("1", "2"), List(2) { client.send(server.url("/s3cret/list")).text })
            assertNull(server.requests.last().headers["Cookie"])
            assertEquals(0, cache.writeSuccessCount())
        }
        assertTrue(folder.deleteRecursively())
    }

    @Test
    fun `the sign-in goes to the user's server and nowhere else`() = runBlocking {
        val client = server.client(key)
        server.on("GET /moved") { FakeServer.answer("", "Location" to other.url("/x").toString(), code = 302) }
        other.json("GET /x", "1")
        client.send(server.url("/moved"))
        assertEquals("s3cret", server.requests.single().headers["X-API-Key"])
        assertNull(other.requests.single().headers["X-API-Key"])
        assertNull(client.image(other.url("/cover.jpg")).headers["X-API-Key"])
        assertEquals("s3cret", client.image(server.url("/cover.jpg")).headers["X-API-Key"])
    }

    @Test
    fun `the sign-in survives a move within the server`() = runBlocking {
        server.on("GET /moved") { FakeServer.answer("", "Location" to "/x", code = 301) }
        server.json("GET /x", "1")
        server.client(Credential.Password("me", "pässword")).send(server.url("/moved"))
        assertEquals(listOf("Basic bWU6cMOkc3N3b3Jk"), server.requests.map { it.headers["Authorization"] }.distinct())
    }

    @Test
    fun `the same server is one host, one port, and never less encryption`() {
        val home = "http://home.example:8080/".toHttpUrl()
        assertTrue(home.sameServer("http://home.example:8080/a/b".toHttpUrl()))
        assertTrue(home.sameServer("https://home.example/".toHttpUrl()))
        listOf("http://home.example:9090/", "http://home.example.evil.example:8080/", "http://example:8080/").forEach {
            assertFalse(home.sameServer(it.toHttpUrl()), it)
        }
        assertFalse("https://home.example/".toHttpUrl().sameServer("http://home.example/".toHttpUrl()))
        assertFalse("https://home.example/".toHttpUrl().sameServer("https://home.example:8443/".toHttpUrl()))
    }

    @Test
    fun `gives up on redirects that go round or lead nowhere`() = runBlocking {
        server.on("GET /round") { FakeServer.answer("", "Location" to "/round", code = 302) }
        assertProblem(Problem.BROKEN) { server.client().send(server.url("/round")) }
        assertEquals(6, server.requests.size)
        server.on("GET /nowhere") { MockResponse(code = 302) }
        assertProblem(Problem.BROKEN) { server.client().send(server.url("/nowhere")) }
        Unit
    }

    @Test
    fun `a moved server asks for its new address instead of losing the question`() = runBlocking {
        server.on("POST /list") { FakeServer.answer("", "Location" to "https://new.example:8443/list", code = 301) }
        val thrown = assertProblem(Problem.BROKEN) { server.client(key).send(server.url("/list"), post = "{}") }
        assertTrue("moved to https://new.example:8443." in thrown.message!!, thrown.message)
    }

    @Test
    fun `a wifi sign-in page is not offered as the server's new address`() = runBlocking {
        server.on("POST /list") { FakeServer.answer("", "Location" to "http://login.hotel.example/start?from=x", code = 302) }
        val thrown = assertProblem(Problem.BROKEN) { server.client(key).send(server.url("/list"), post = "{}") }
        assertTrue("Wi-Fi" in thrown.message!! && "moved" !in thrown.message!!, thrown.message)
    }

    @Test
    fun `a server that moved to another name does not blame the key`() = runBlocking {
        server.on("GET /me") { FakeServer.answer("", "Location" to other.url("/me").toString(), code = 301) }
        other.on("GET /me") { FakeServer.answer("", code = 401) }
        val thrown = assertProblem(Problem.BROKEN) { server.client(key).send(server.url("/me")) }
        assertTrue(other.url().toString().removeSuffix("/") in thrown.message!!, thrown.message)
    }

    @Test
    fun `a wifi sign-in page is named as such`() = runBlocking {
        server.json("GET /x", "<!doctype html><html><body>Welcome to the hotel</body></html>")
        val thrown = assertProblem(Problem.BROKEN) { server.client().json(server.url("/x"), Int.serializer(), what = "it") }
        assertTrue("web page" in thrown.message!!)
        server.json("GET /x", "{\"cut\":")
        assertProblem(Problem.BROKEN) { server.client().json(server.url("/x"), Int.serializer(), what = "it") }
        Unit
    }

    @Test
    fun `stops reading an answer that never ends`() = runBlocking {
        server.json("GET /x", "1".repeat(200_000))
        val client = SourceClient(server.http, server.url(), limits = FakeServer.FAST, maxBytes = 100_000)
        assertProblem(Problem.BROKEN) { client.send(server.url("/x")) }
        Unit
    }

    @Test
    fun `keeps the pace even when asked all at once`() = runTest {
        server.json("GET /x", "1")
        val client = SourceClient(
            server.http, server.url(), limits = Limits(requestsPerSecond = 2.0, atOnce = 3),
            nanoTime = { testScheduler.currentTime * 1_000_000 },
        )
        (1..5).map { async { client.send(server.url("/x")) } }.awaitAll()
        // Four gaps of half a second.
        assertTrue(currentTime in 2000..2010, "$currentTime")
    }

    @Test
    fun `a request dropped while it waits costs nobody a turn`() = runTest {
        server.json("GET /x", "1")
        val client = SourceClient(server.http, server.url(), limits = Limits(1.0, 1), nanoTime = { testScheduler.currentTime * 1_000_000 })
        client.send(server.url("/x"))
        repeat(9) {
            val dropped = launch { client.send(server.url("/x")) }
            delay(100)
            dropped.cancelAndJoin()
        }
        client.send(server.url("/x"))
        assertTrue(currentTime in 1000..1010, "$currentTime")
    }

    @Test
    fun `https is never swapped for http`() = runBlocking {
        val asked = CopyOnWriteArrayList<String>()
        val app = OkHttpClient.Builder().addInterceptor { chain ->
            asked += chain.request().url.toString()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("").body("1".toResponseBody())
                .code(if (chain.request().url.isHttps) 302 else 200).header("Location", "http://home.example/x").build()
        }.build()
        val client = SourceClient(app, "https://home.example/".toHttpUrl(), key, FakeServer.FAST)
        assertProblem(Problem.BROKEN) { client.send("https://home.example/x".toHttpUrl()) }
        assertEquals(listOf("https://home.example/x"), asked)
    }

    @Test
    fun `a cancelled request lets go of its place`() = runBlocking {
        server.on("GET /slow") { MockResponse.Builder().headersDelay(30, TimeUnit.SECONDS).build() }
        server.json("GET /x", "1")
        val client = SourceClient(server.http, server.url(), limits = Limits(Double.POSITIVE_INFINITY, atOnce = 1))
        val slow = launch { client.send(server.url("/slow")) }
        delay(100)
        slow.cancel()
        withTimeout(5_000) { client.send(server.url("/x")) }
        // The line itself has to be let go as well, not only our place in the queue.
        withTimeout(5_000) { while (server.http.dispatcher.runningCallsCount() > 0) delay(10) }
        Unit
    }

    @Test
    fun `nothing prints a credential`() {
        listOf(key, Credential.Password("me", "s3cret")).forEach { assertFalse("s3cret" in it.toString()) }
    }

    @Test
    fun `leaves the app's own client as it was`() {
        val app = OkHttpClient()
        SourceClient(app, server.url())
        assertTrue(app.followRedirects)
    }
}
