package yomu.sources.opds

import java.util.concurrent.CopyOnWriteArrayList
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import yomu.source.Limits
import yomu.sources.net.Credential
import yomu.sources.net.SourceClient

const val NAVIGATION = "application/atom+xml;profile=opds-catalog;kind=navigation"
const val CBZ = "application/vnd.comicbook+zip"
const val FILE = "http://opds-spec.org/acquisition"
const val STREAM = "http://vaemendis.net/opds-pse/stream"

/** A server that answers with whatever a test put at an address. Keeps the order in which it was asked. */
class FakeCatalog : AutoCloseable {
    private val server = MockWebServer()
    private val answers = HashMap<String, () -> MockResponse>()
    private val seen = CopyOnWriteArrayList<RecordedRequest>()

    val asked: List<String> get() = seen.map { it.target }
    val requests: List<RecordedRequest> get() = seen

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += request
                return answers[request.target]?.invoke() ?: MockResponse(404)
            }
        }
        server.start()
    }

    fun forget() = seen.clear()

    fun url(target: String): HttpUrl = server.url(target)

    fun answer(target: String, response: () -> MockResponse) {
        answers[target] = response
    }

    fun xml(target: String, body: String) = answer(target) {
        MockResponse.Builder().setHeader("Content-Type", "application/atom+xml;charset=UTF-8").body(body).build()
    }

    fun source(start: String, credential: Credential = Credential.None): OpdsSource {
        val fast = Limits(requestsPerSecond = Double.POSITIVE_INFINITY, atOnce = 2, local = true)
        val client = SourceClient(OkHttpClient(), server.url(start), credential, limits = fast)
        return OpdsSource("cat", "My catalog", client)
    }

    override fun close() = server.close()
}

fun feed(title: String, vararg parts: String): String = """<?xml version="1.0" encoding="UTF-8"?>
<feed xmlns="http://www.w3.org/2005/Atom" xmlns:pse="http://vaemendis.net/opds-pse/ns" xmlns:opds="http://opds-spec.org/2010/catalog"
      xmlns:opensearch="http://a9.com/-/spec/opensearch/1.1/" xmlns:dcterms="http://purl.org/dc/terms/">
<id>${title.lowercase()}</id><title>$title</title><updated>2026-12-24T10:00:00Z</updated>
<author><name>Some server</name><uri>https://server.example</uri></author>
${parts.joinToString("\n")}
</feed>"""

fun link(rel: String, href: String, type: String = NAVIGATION, more: String = "", inside: String = "") =
    """<link rel="$rel" href="$href" type="$type" $more>$inside</link>"""

fun next(href: String) = link("next", href)

fun folder(title: String, href: String, id: String = title, vararg links: String) =
    """<entry><title>$title</title><id>$id</id><updated>2026-12-24T10:00:00Z</updated><content></content>
${link("subsection", href)}${links.joinToString("")}</entry>"""

fun book(title: String, id: String?, vararg links: String, more: String = "") =
    """<entry><title>$title</title>${id?.let { "<id>$it</id>" }.orEmpty()}<updated>2026-12-24T10:00:00Z</updated>$more${links.joinToString("")}</entry>"""

fun file(href: String, type: String = CBZ, rel: String = FILE, more: String = "", inside: String = "") = link(rel, href, type, more, inside)

fun stream(href: String, count: Int = 20) = link(STREAM, href, "image/jpeg", "pse:count=\"$count\"")
