package io.github.abuctf.yomu.downloads

import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Whether the phone takes today for another day. No safe connection works then, and it looks as if no site answers.
 *
 * That is so on any day before this was written, and when two sites have a certificate that isn't valid yet, or not any more.
 */
class Dates(private val now: () -> Long = System::currentTimeMillis) : Interceptor {
    private val refused: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** What the phone takes for now, or null if there is nothing wrong with that. */
    val wrong: Long? get() = now().takeIf { it < WRITTEN || refused.size > 1 }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        return try {
            chain.proceed(request).also { if (it.handshake != null) refused.clear() }
        } catch (e: SSLException) {
            if (generateSequence<Throwable>(e) { it.cause }.take(9).any { it is CertificateNotYetValidException || it is CertificateExpiredException }) refused += request.url.host
            throw e
        }
    }

    private companion object {
        val WRITTEN = LocalDate.of(2026, 12, 24).toEpochDay() * 86_400_000
    }
}
