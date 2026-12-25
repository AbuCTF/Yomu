package yomu.sources.net

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import yomu.source.Problem
import yomu.sources.assertProblem

class ServerAddressTest {
    @Test
    fun `understands what people type`() {
        val typed = mapOf(
            "192.168.1.20:25600" to "http://192.168.1.20:25600/",
            " komga.local:25600/komga/ " to "http://komga.local:25600/komga/",
            "nas:5000" to "http://nas:5000/",
            "localhost" to "http://localhost/",
            "comics.example.com" to "https://comics.example.com/",
            "comics.example.com:8443/kavita" to "https://comics.example.com:8443/kavita",
            "http://comics.example.com" to "http://comics.example.com/",
            "HTTPS://Comics.Example.com/#library" to "https://comics.example.com/",
            "[fd00::1]:5000" to "http://[fd00::1]:5000/",
            "[fd00::1]" to "http://[fd00::1]/",
            "[fd00::1]/komga" to "http://[fd00::1]/komga",
            "[2001:db8::1]" to "https://[2001:db8::1]/",
        )
        typed.forEach { (text, url) -> assertEquals(url, serverAddress(text).toString(), text) }
    }

    @Test
    fun `drops a password typed into the address`() {
        assertEquals("https://comics.example.com/", serverAddress("https://me:s3cret@comics.example.com/").toString())
    }

    @Test
    fun `says no to what is not an address`() = runBlocking {
        listOf("", "   ", "ftp://comics.example.com", "http://", "file:///sdcard", "two words").forEach {
            assertProblem(Problem.BROKEN) { serverAddress(it) }
        }
    }

    @Test
    fun `knows the home network from the internet`() {
        listOf("localhost", "nas", "nas.local", "nas.lan", "10.0.0.2", "127.0.0.1", "192.168.0.9", "172.16.0.1", "172.31.255.1", "169.254.1.1", "::1", "[fe80::1]", "fd12::9")
            .forEach { assertTrue(isHomeHost(it), it) }
        listOf("example.com", "172.32.0.1", "172.15.0.1", "8.8.8.8", "192.169.0.1", "2001:db8::1", "10.example.com", "local.example.com", "", "fd.example.com")
            .forEach { assertFalse(isHomeHost(it), it) }
    }
}
