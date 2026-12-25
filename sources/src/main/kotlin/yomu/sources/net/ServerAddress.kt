package yomu.sources.net

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import yomu.source.Problem
import yomu.source.SourceException

/** Turns what a person types ("192.168.1.20:25600", "https://komga.example.com/komga/") into an address. */
fun serverAddress(typed: String): HttpUrl {
    val text = typed.trim()
    if (text.isEmpty()) throw SourceException(Problem.BROKEN, "Type the server's address")
    val withScheme = when {
        text.contains("://") -> text
        isHomeHost(text.substringBefore('/').replace(Regex(":\\d*$"), "")) -> "http://$text"
        else -> "https://$text"
    }
    val url = withScheme.toHttpUrlOrNull() ?: throw SourceException(Problem.BROKEN, "That is not a web address")
    // A name and password typed into the address would end up in every page address.
    return url.newBuilder().username("").password("").fragment(null).build()
}

/** True for a server on the user's own network, which needs Wi-Fi but not working internet. */
fun isHomeHost(host: String): Boolean {
    val name = host.lowercase().removeSurrounding("[", "]")
    if (name == "localhost" || name.endsWith(".local") || name.endsWith(".lan") || name.endsWith(".home.arpa")) return true
    val v4 = name.split('.').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 4 && name.count { c -> c == '.' } == 3 }
    if (v4 != null) {
        val (a, b) = v4
        return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31) || (a == 169 && b == 254)
    }
    if (':' in name) return name == "::1" || name.startsWith("fe80") || name.startsWith("fc") || name.startsWith("fd")
    return '.' !in name && name.isNotEmpty()
}

/** Scheme, host and port, as the user would type it. */
internal fun HttpUrl.origin(): String =
    HttpUrl.Builder().scheme(scheme).host(host).port(port).build().toString().removeSuffix("/")

internal fun HttpUrl.sameServer(other: HttpUrl): Boolean =
    host == other.host && (
        (scheme == other.scheme && port == other.port) ||
            // The same server moving a request up to https. Down to http is never the same.
            (scheme == "http" && other.scheme == "https")
        )
