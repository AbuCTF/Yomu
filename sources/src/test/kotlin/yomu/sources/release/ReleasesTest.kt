package yomu.sources.release

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import yomu.source.Problem
import yomu.source.SourceException

/** The answers have the shape that GitHub's had on 2026-12-27. */
class ReleasesTest {
    private val server = MockWebServer()
    private var latest: Pair<Int, String> = 404 to """{"message":"Not Found","status":"404"}"""
    private var list: Pair<Int, String> = 200 to "[]"

    @BeforeTest
    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val (code, body) = if (request.url.encodedPath.endsWith("/latest")) latest else list
                return MockResponse.Builder().code(code).addHeader("Content-Type", "application/json; charset=utf-8").body(body).build()
            }
        }
        server.start()
    }

    @AfterTest
    fun stop() = server.close()

    private fun release(version: String, vararg changes: String, draft: Boolean = false, prerelease: Boolean = false, state: String = "uploaded", at: String = "https://github.com/AbuCTF/Yomu/releases/download/v$version/Yomu-$version.apk") = """
        {"url":"https://api.github.com/repos/AbuCTF/Yomu/releases/1","tag_name":"v$version","name":"v$version","draft":$draft,"prerelease":$prerelease,"author":{"login":"somebody"},
        "assets":[
          {"name":"SHA256SUMS","size":82,"state":"uploaded","browser_download_url":"https://github.com/AbuCTF/Yomu/releases/download/v$version/SHA256SUMS"},
          {"name":"Yomu-$version.apk","size":23650725,"state":"$state","browser_download_url":"$at"}],
        "body":"## v$version\r\n\r\n${changes.joinToString("\\r\\n") { "- $it" }}\r\n\r\nFull changelog: https://github.com/AbuCTF/Yomu/compare/a...b\r\n"}"""

    private fun ask(have: String) = runBlocking { Releases(OkHttpClient(), server.url("/")).newerThan(have) }

    private fun out(vararg releases: String) {
        latest = 200 to releases.first()
        list = 200 to releases.joinToString(",", "[", "]")
    }

    @Test
    fun `a newer one comes with its size and with all that has changed since`() {
        out(
            release("0.1.10", "reader: a page stays where it was", "tests: more of them", "docs: the picture is new"),
            release("0.1.9", "library: a row for what is new", "reader: a page stays where it was", "smaller by a third"),
            release("0.1.8", "search: finds more"),
        )
        val found = ask("0.1.8")!!
        assertEquals("0.1.10", found.version)
        assertEquals(23650725, found.bytes)
        assertEquals("https://github.com/AbuCTF/Yomu/releases/download/v0.1.10/Yomu-0.1.10.apk", found.file)
        assertEquals("https://github.com/AbuCTF/Yomu/releases/tag/v0.1.10", found.page)
        assertEquals(listOf(Change("reader", "a page stays where it was"), Change("library", "a row for what is new"), Change(what = "smaller by a third")), found.changes)
    }

    @Test
    fun `the question says nothing about this phone`() {
        out(release("0.1.10", "reader: a page stays where it was"))
        ask("0.1.8")
        val asked = List(server.requestCount) { server.takeRequest() }
        assertEquals(listOf("/repos/AbuCTF/Yomu/releases/latest", "/repos/AbuCTF/Yomu/releases?per_page=30"), asked.map { it.target })
        for (request in asked) {
            assertEquals("GET", request.method)
            assertEquals(mapOf("user-agent" to "Yomu", "accept" to "application/json", "accept-encoding" to "gzip", "connection" to "Keep-Alive"), request.headers.filter { (name) -> !name.equals("host", true) }.associate { (name, value) -> name.lowercase() to value })
        }
    }

    @Test
    fun `nothing is said of the same one, an older one, or one that isn't out yet`() {
        out(release("0.1.10"))
        assertNull(ask("0.1.10"))
        assertNull(ask("0.1.11"))
        assertNull(ask("0.2.0"))
        assertEquals(3, server.requestCount, "The long list is only for when there is something new")
        out(release("0.1.11", prerelease = true))
        assertNull(ask("0.1.10"))
        out(release("0.1.11", draft = true))
        assertNull(ask("0.1.10"))
        out(release("0.1.11", state = "starter"))
        assertNull(ask("0.1.10"), "Its file is still on the way to GitHub")
        out(release("nightly"))
        assertNull(ask("0.1.10"))
        latest = 404 to "{}"
        assertNull(ask("0.1.10"))
    }

    @Test
    fun `the file has to be on Yomu's own page`() {
        out(release("0.1.11", at = "https://example.com/Yomu-0.1.11.apk"))
        assertNull(ask("0.1.10"))
        out(release("0.1.11", at = "https://github.com/AbuCTF-Yomu/Yomu/releases/download/v0.1.11/Yomu-0.1.11.apk"))
        assertNull(ask("0.1.10"))
    }

    @Test
    fun `without the long list there is still what the newest one says`() {
        out(release("0.1.11", "reader: faster"))
        list = 500 to "no"
        assertEquals(listOf(Change("reader", "faster")), ask("0.1.9")!!.changes)
    }

    @Test
    fun `too many questions from one connection is a problem, and not an answer`() {
        latest = 429 to """{"message":"API rate limit exceeded"}"""
        assertEquals(Problem.BUSY, assertFailsWith<SourceException> { ask("0.1.9") }.problem)
        latest = 200 to "<html>Sign in to the Wi-Fi</html>"
        assertEquals(Problem.BROKEN, assertFailsWith<SourceException> { ask("0.1.9") }.problem)
    }

    @Test
    fun `which of two versions is newer`() {
        assertTrue(Releases.isNewer("0.1.10", "0.1.9"))
        assertTrue(Releases.isNewer("1.0", "0.9.9"))
        assertTrue(Releases.isNewer("v0.2", "0.1.99"))
        assertFalse(Releases.isNewer("0.1", "0.1.0"))
        assertFalse(Releases.isNewer("0.1.9", "0.1.9"))
        assertFalse(Releases.isNewer("soon", "0.1.9"))
    }

    @Test
    fun `reads the notes of a release line by line`() {
        assertEquals(
            listOf(Change("comic page", "artist and publisher: both are there"), Change(what = "It says \"Go on: next\" now"), Change(what = "faster")),
            Releases.changesIn("## v0.1.9\n\n- comic page: artist and publisher: both are there\n- It says \"Go on: next\" now\n* faster\n- CI: six machines\n-\n- \nFull changelog: https://example.com"),
        )
    }
}
