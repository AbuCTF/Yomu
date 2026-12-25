package yomu.sources.search

import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient

/** On the real clock, because the requests are real too. */
class MangaBakaPaceTest {
    @Test
    fun `two seconds between requests, and a search given up on costs no turn`() {
        val times = Collections.synchronizedList(mutableListOf<Long>())
        val words = Collections.synchronizedList(mutableListOf<String?>())
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    times += System.nanoTime()
                    words += request.url.queryParameter("q")
                    return MockResponse.Builder().body("""{"data":[]}""").build()
                }
            }
            server.start()
            val lookup = MangaBakaLookup(OkHttpClient(), server.url("/"))
            runBlocking(Dispatchers.Default) {
                lookup.find("solo")
                // Typed over three times while waiting for a turn.
                repeat(3) { n ->
                    val old = launch { lookup.find("solo $n") }
                    delay(100)
                    old.cancel()
                }
                lookup.find("solo leveling")
            }
        }
        assertEquals(listOf<String?>("solo", "solo leveling"), words.toList())
        val gap = (times[1] - times[0]) / 1_000_000
        assertTrue(gap in 1_900..3_500, "gap was $gap ms")
    }
}
