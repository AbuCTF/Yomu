package yomu.sources

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import yomu.source.Problem
import yomu.sources.net.Credential

class ServersTest {
    private val http = OkHttpClient()

    @Test
    fun `every kind of server opens under its own id and name`() {
        for (kind in ServerKind.entries) {
            val source = SavedServer("id-$kind", kind, "My $kind", "192.168.1.20:5000").open(http, Credential.None)
            assertEquals("id-$kind", source.id)
            assertEquals("My $kind", source.name)
            assertTrue(kind.signIns.isNotEmpty())
        }
    }

    @Test
    fun `knows a server at home from one on the internet`() {
        fun local(address: String) = SavedServer("a", ServerKind.KOMGA, "K", address).open(http, Credential.None).limits.local
        assertTrue(local("nas.local:25600"))
        assertFalse(local("https://comics.example.com"))
    }

    @Test
    fun `a bad address says so before anything is asked`() = runBlocking {
        assertProblem(Problem.BROKEN) { SavedServer("a", ServerKind.KAVITA, "K", "not an address").open(http, Credential.None) }
        Unit
    }

    @Test
    fun `an opds address with a key in it is not printed`() {
        val server = SavedServer(newServerId(), ServerKind.OPDS, "O", "https://comics.example.com/api/opds/s3cret")
        assertFalse("s3cret" in server.toString())
        assertFalse("s3cret" in server.open(http, Credential.None).toString())
        assertNotEquals(newServerId(), newServerId())
    }
}
