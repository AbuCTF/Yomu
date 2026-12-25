package yomu.sources

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Assumptions.assumeTrue
import yomu.source.ArchiveSource
import yomu.source.ChapterSource
import yomu.sources.cbz.openComic
import yomu.sources.net.Credential

/**
 * Reads a real server from end to end. Skipped unless the address and sign-in are in the environment:
 * `YOMU_KOMGA="http://127.0.0.1:25600 key"`, `YOMU_KAVITA="http://127.0.0.1:5000 key"`, `YOMU_OPDS="address user password"`.
 *
 * It asks for a lot, so point it at a small library of your own.
 */
class LiveServerTest {
    private val http = OkHttpClient()

    @Test
    fun `reads a real Komga`() = readAll(ServerKind.KOMGA)

    @Test
    fun `reads a real Kavita`() = readAll(ServerKind.KAVITA)

    @Test
    fun `reads a real OPDS catalog`() = readAll(ServerKind.OPDS)

    private fun readAll(kind: ServerKind) {
        val given = System.getenv("YOMU_$kind")?.split(' ').orEmpty()
        assumeTrue(given.isNotEmpty(), "YOMU_$kind is not set")
        val credential = when (given.size) {
            1 -> Credential.None
            2 -> Credential.ApiKey(given[1])
            else -> Credential.Password(given[1], given[2])
        }
        val source = SavedServer("live", kind, "Live $kind", given[0]).open(http, credential)
        runBlocking {
            assertEquals(emptyList(), source.check().warnings)
            if (source !is ArchiveSource) checkContract(source, given.drop(1))
            download(source)
        }
    }

    /** The first chapter of the first series, every page. */
    private suspend fun download(source: ChapterSource) {
        var page = source.browse()
        while (page.items.isEmpty()) page = source.browse(assertNotNull(page.next, "no series"))
        val chapter = assertNotNull(source.chapters(page.items.first().key)).chapters.first()
        val archive = (source as? ArchiveSource)?.archive(chapter.key)
        if (archive != null) {
            val file = File.createTempFile("live", ".cbz")
            try {
                file.writeBytes(fetch(archive.url, archive.headers))
                openComic(file).use { comic -> comic.pages.forEach { page -> assertTrue(comic.open(page).use { it.readBytes() }.isNotEmpty()) } }
            } finally {
                file.delete()
            }
        } else {
            source.pages(chapter.key).forEach { ref ->
                val bytes = fetch(ref.url, ref.headers)
                assertTrue(bytes.isNotEmpty())
                ref.bytes?.let { assertEquals(it, bytes.size.toLong(), "page ${ref.name}") }
            }
        }
    }

    private fun fetch(url: String, headers: Map<String, String>): ByteArray {
        val request = Request.Builder().url(url).apply { headers.forEach { (name, value) -> header(name, value) } }.build()
        return http.newCall(request).execute().use { reply ->
            assertEquals(200, reply.code)
            reply.body.bytes()
        }
    }
}
