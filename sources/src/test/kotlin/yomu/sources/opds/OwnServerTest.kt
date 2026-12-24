package yomu.sources.opds

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import yomu.source.Problem
import yomu.source.SourceException

class OwnServerTest {
    private fun server(start: String, address: String = start) = OwnServer(address.toHttpUrl(), start.toHttpUrl())

    @Test
    fun `ids lead back to the same address`() {
        val pairs = listOf(
            "http://h/opds" to "http://h/opds",
            "http://h/opds" to "http://h/opds/",
            "http://h/opds/" to "http://h/opds/series/7",
            "http://h/opds/" to "http://h/opds/series/7/",
            "http://h/opds/v1.2/catalog" to "http://h/opds/v1.2/series/0B7",
            "http://h/opds/v1.2/catalog" to "http://h/other?a=1&b=%26",
            "http://h/opds/v1.2/catalog" to "http://h/",
            "http://h/cops/feed.php" to "http://h/cops/feed.php?page=7&id=12",
            "http://h/cops/feed.php?page=1" to "http://h/cops/feed.php",
            "http://h/" to "http://h/opds/Caf%C3%A9%20%26%20co/1",
            "http://h/opds" to "http://h/opds/{0}/x",
        )
        for ((start, link) in pairs) {
            val own = server(start)
            assertEquals(link.toHttpUrl(), own.url(own.id(link.toHttpUrl())), "$start to $link by ${own.id(link.toHttpUrl())}")
        }
    }

    @Test
    fun `the start itself has a short id`() = assertEquals(".", server("http://h/api/opds/KEY12345").id("http://h/api/opds/KEY12345".toHttpUrl()))

    @Test
    fun `a key in the path is left out of ids and put back when the address is used`() {
        val old = server("https://h/api/opds/0f4c2d7e-key-one")
        val id = old.id("https://h/api/opds/0f4c2d7e-key-one/series/7".toHttpUrl())
        assertEquals("series/7", id)
        assertEquals("https://h/api/opds/9a8b7c6d-key-two/series/7", server("https://h/api/opds/9a8b7c6d-key-two").url(id).toString())
    }

    @Test
    fun `a key in an odd place is left out too`() {
        val own = server("https://h/0f4c2d7e1234/opds")
        val link = "https://h/files/0f4c2d7e1234/7".toHttpUrl()
        assertFalse("0f4c2d7e1234" in own.id(link))
        assertEquals(link, own.url(own.id(link)))
    }

    @Test
    fun `a key in the query is left out and put back`() {
        val own = server("https://h/opds?apikey=s3cret&lang=en")
        val link = "https://h/opds/list?folder=9&apikey=s3cret".toHttpUrl()
        assertEquals("list?folder=9", own.id(link))
        assertEquals(link, own.url(own.id(link)))
        assertEquals("list?folder=9", own.id("https://h/opds/list?folder=9&token=other".toHttpUrl()))
    }

    @Test
    fun `ids survive a move to another address and folder`() {
        val id = server("http://192.168.1.5:8080/opds/v1.2/catalog").id("http://192.168.1.5:8080/opds/v1.2/series/0B7".toHttpUrl())
        assertEquals("https://comics.example/komga/opds/v1.2/series/0B7", server("https://comics.example/komga/opds/v1.2/catalog").url(id).toString())
    }

    @Test
    fun `an id cannot lead off the server`() {
        val own = server("https://h/opds")
        for (id in listOf("//evil.example/x", "https://evil.example/x", "x/../../..//evil.example", "@evil.example", "\\\\evil.example")) {
            assertEquals("h", own.url(id).host, id)
        }
        assertEquals(Problem.GONE, assertFailsWith<SourceException> { own.url("../../x") }.problem)
    }

    @Test
    fun `links to other servers do not resolve`() {
        val own = server("http://h:8080/opds")
        val from = "http://h:8080/opds/".toHttpUrl()
        assertEquals("http://h:8080/opds/a", own.resolve(from, "a").toString())
        assertEquals("http://h:8080/a", own.resolve(from, " /a ").toString())
        for (href in listOf("http://other/opds", "//other/opds", "http://h:9090/opds", "ftp://h/x", "javascript:x", "data:image/png;base64,AA", "file:///etc/passwd")) {
            assertNull(own.resolve(from, href), href)
        }
    }

    @Test
    fun `a server behind an https proxy may call itself http`() {
        val own = server("https://h/opds")
        assertEquals("https://h/opds/a", own.resolve("https://h/opds".toHttpUrl(), "http://h/opds/a").toString())
        assertEquals("https://h/opds/a", own.resolve("https://h/opds".toHttpUrl(), "http://h:25600/opds/a").toString())
        assertNull(own.resolve("https://h/opds".toHttpUrl(), "http://komga:25600/opds/a"))
    }

    @Test
    fun `server ids are kept unless they hold a key or are empty`() {
        val own = server("https://h/api/opds/0f4c2d7e1234")
        assertEquals("urn:uuid:12", own.lasting(" urn:uuid:12 "))
        assertEquals("series/7", own.lasting("https://h/api/opds/series/7")?.removePrefix("../"))
        assertEquals("https://books.example/7", own.lasting("https://books.example/7"))
        assertNull(own.lasting("urn:0f4c2d7e1234:7"))
        assertNull(own.lasting("https://books.example/7?apikey=abc"))
        assertNull(own.lasting(" "))
    }

    @Test
    fun `the catalog has to be on the server that was added`() {
        assertFailsWith<IllegalArgumentException> { server("https://other/opds", address = "https://h/") }
    }
}
