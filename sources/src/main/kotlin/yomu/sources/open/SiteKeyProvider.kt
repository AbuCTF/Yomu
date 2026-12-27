package yomu.sources.open

/** The key material that Comix signs and decrypts with, read from the site's own module. */
class ComixSiteKeyMaterial(val id: String, val bytes: ByteArray)

/** The request signing and response keys that MangaFire uses for one build of its site. */
class MangaFireSiteKeys(val prefix: String, val sign: ByteArray, val data: ByteArray)

/** One answer from a request that the app's WebView made on the source's behalf. */
class WebAnswer(val code: Int, val headers: Map<String, String>, val body: ByteArray)

/**
 * Reads the rotating site keys from the partner's own JavaScript. The sources stay plain Kotlin; the app runs
 * the small extraction page in a hidden WebView, and tests bring their own fixed keys.
 */
interface SiteKeyProvider {
    suspend fun comix(baseUrl: String, secureScript: String): ComixSiteKeyMaterial?

    suspend fun mangaFire(baseUrl: String, polyfillUrl: String): MangaFireSiteKeys?

    /**
     * Comix sometimes asks a third-party client for a site check. The app can make that one request from its
     * browser engine, where the challenge is already satisfied. Null means this provider cannot.
     */
    suspend fun comixFetch(baseUrl: String, url: String, headers: Map<String, String>): WebAnswer? = null
}

/** Used when a source is constructed without a key reader. It refuses instead of guessing. */
object NoSiteKeyProvider : SiteKeyProvider {
    override suspend fun comix(baseUrl: String, secureScript: String): ComixSiteKeyMaterial? = null

    override suspend fun mangaFire(baseUrl: String, polyfillUrl: String): MangaFireSiteKeys? = null
}
