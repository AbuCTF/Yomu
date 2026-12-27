package yomu.sources

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okio.Buffer
import yomu.source.Limits
import yomu.source.Problem
import yomu.source.SourceException
import yomu.sources.net.Credential
import yomu.sources.net.SourceClient

/** A server on this computer that answers by path. Anything without an answer is a 404. */
class FakeServer : AutoCloseable {
    private val answers = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()
    private val seen = CopyOnWriteArrayList<RecordedRequest>()
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                return answers["${request.method} ${request.url.encodedPath}"]?.invoke(request) ?: MockResponse(code = 404)
            }
        }
        start()
    }
    val http = OkHttpClient()
    val requests: List<RecordedRequest> get() = seen
    val paths: List<String> get() = seen.map { "${it.method} ${it.url.encodedPath}" }

    fun url(path: String = "/"): HttpUrl = server.url(path)
    fun on(call: String, answer: (RecordedRequest) -> MockResponse) { answers[call] = answer }
    fun json(call: String, body: String, vararg headers: Pair<String, String>) = on(call) { answer(body, *headers) }

    fun client(credential: Credential = Credential.None, path: String = "/") =
        SourceClient(http, url(path), credential, FAST)

    override fun close() {
        server.close()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    companion object {
        val FAST = Limits(requestsPerSecond = Double.POSITIVE_INFINITY, atOnce = 4)

        fun answer(body: String, vararg headers: Pair<String, String>, code: Int = 200) =
            MockResponse.Builder().code(code).body(body).apply { headers.forEach { (name, value) -> addHeader(name, value) } }.build()

        fun answerBytes(body: ByteArray, vararg headers: Pair<String, String>, code: Int = 200) =
            MockResponse.Builder().code(code).body(Buffer().write(body)).apply { headers.forEach { (name, value) -> addHeader(name, value) } }.build()
    }
}

suspend fun assertProblem(problem: Problem, block: suspend () -> Any?): SourceException {
    val thrown = assertFailsWith<SourceException> { block() }
    assertEquals(problem, thrown.problem, thrown.message)
    return thrown
}
