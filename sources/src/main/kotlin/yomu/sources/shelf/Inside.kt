package yomu.sources.shelf

import java.io.IOException
import java.io.InputStream
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * The files that came with the app: the list, small covers and a few chapters.
 *
 * Add it to the app's OkHttpClient with `addInterceptor`. Then a cover or page from inside the app is fetched like any
 * other, only without a connection. Its address ends in ".invalid", which no server can ever have.
 */
class Inside(private val open: (String) -> InputStream? = ::resource) : Interceptor {
    /** Null when the app came without it. */
    internal fun read(path: String): ByteArray? = if (isPlain(path)) open(path)?.use { it.readBytes() } else null

    internal fun has(path: String): Boolean = isPlain(path) && open(path)?.close() != null

    internal fun address(path: String): HttpUrl = HttpUrl.Builder().scheme("https").host(HOST).addPathSegments(path).build()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.host != HOST) return chain.proceed(request)
        val path = request.url.pathSegments.joinToString("/")
        val bytes = try { read(path) } catch (e: Exception) { throw IOException("A file in the app cannot be read", e) }
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(if (bytes == null) 404 else 200).message(if (bytes == null) "Not in the app" else "OK")
            .body((bytes ?: ByteArray(0)).toResponseBody(TYPES[path.substringAfterLast('.')]?.toMediaTypeOrNull())).build()
    }

    internal companion object {
        const val HOST = "inside.yomu.invalid"
        private val TYPES = mapOf("webp" to "image/webp", "jpg" to "image/jpeg", "png" to "image/png", "json" to "application/json")

        /** No way out of the folder. */
        fun isPlain(path: String) = path.isNotEmpty() && path.split('/').all { it.isNotEmpty() && it != "." && it != ".." && '\\' !in it }
    }
}

private fun resource(path: String): InputStream? = Inside::class.java.getResourceAsStream("/yomu/shelf/$path")
