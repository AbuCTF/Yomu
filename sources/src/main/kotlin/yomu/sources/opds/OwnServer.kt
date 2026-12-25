package yomu.sources.opds

import okhttp3.HttpUrl
import yomu.source.Problem
import yomu.source.SourceException
import yomu.sources.net.sameServer

/**
 * Turns links into addresses on the user's own server, and addresses into ids that can be saved.
 *
 * Kavita and others put the user's key into the path of every address, so an id is written relative to
 * [start], the address that brought the key: `/api/opds/<key>/series/7` becomes `series/7`. That also keeps ids
 * working when the key or the server's address changes.
 */
internal class OwnServer(private val address: HttpUrl, private val start: HttpUrl) {
    private val base = start.encodedPathSegments.dropLastWhile { it.isEmpty() }
    private val keyParameters = parameters(start).filter { (name, _) -> SECRET.matches(name) }

    private val keys = keyParameters.mapNotNull { it.second }.filter { it.isNotEmpty() }

    /** Parts of [start] that could be a key. */
    private val secrets = base.filter { it.length >= 20 || (it.length >= 8 && it.any(Char::isDigit)) } + keys

    init {
        require(address.sameServer(start)) { "The catalog has to be on the server that was added" }
    }

    /** Null for a link that leads anywhere else. */
    fun resolve(from: HttpUrl, href: String): HttpUrl? {
        val url = from.resolve(href.trim()) ?: return null
        if (address.sameServer(url)) return url
        // A server behind an https proxy often does not know it, and writes http links to itself.
        val meansItself = address.isHttps && !url.isHttps && url.host == address.host
        return if (meansItself) url.newBuilder().scheme("https").port(address.port).build() else null
    }

    fun id(url: HttpUrl): String {
        val path = url.encodedPathSegments
        val shared = base.zip(path).takeWhile { (mine, its) -> mine == its }.size
        val rest = path.drop(shared).map { part -> if (part in secrets) "{${(base + keys).indexOf(part)}}" else part }
        val query = openQuery(url)
        // "/" alone is the slash at the end of an address, which some servers insist on.
        val where = "../".repeat(base.size - shared) + if (rest == listOf("")) "/" else rest.joinToString("/")
        return when {
            query.isNotEmpty() -> "$where?$query"
            where.isNotEmpty() -> where
            else -> if (openQuery(start).isEmpty()) HERE else "?"
        }
    }

    fun url(id: String): HttpUrl {
        if (id == HERE) return start
        var path = id.substringBefore('?')
        var up = 0
        while (path.startsWith("../")) {
            path = path.removePrefix("../")
            up++
        }
        if (up > base.size) throw SourceException(Problem.GONE, "No longer on the server")
        val rest = when (path) {
            "" -> emptyList()
            "/" -> listOf("")
            else -> path.split('/').map { part -> PLACE.matchEntire(part)?.let { (base + keys).getOrNull(it.groupValues[1].toInt()) } ?: part }
        }
        val query = parameters(id.substringAfter('?', ""))
        val names = query.map { it.first }
        return start.newBuilder()
            .encodedPath("/" + (base.dropLast(up) + rest).joinToString("/"))
            .query(null)
            .apply { (query + keyParameters.filter { it.first !in names }).forEach { addEncodedQueryParameter(it.first, it.second) } }
            .build()
    }

    /** The server's own id for something, or null when it is no good for keeping. */
    fun lasting(id: String): String? {
        val text = id.trim()
        if (text.isEmpty() || secrets.any { it in text } || HIDDEN_SECRET.containsMatchIn(text)) return null
        // An id that is an address changes with the address the user reaches the server by.
        if (text.startsWith("http://", ignoreCase = true) || text.startsWith("https://", ignoreCase = true)) {
            return resolve(address, text)?.let(::id) ?: text
        }
        return text
    }

    private fun openQuery(url: HttpUrl) = parameters(url)
        .filterNot { (name, value) -> SECRET.matches(name) || value in secrets }
        .joinToString("&") { (name, value) -> if (value == null) name else "$name=$value" }

    private fun parameters(url: HttpUrl) = parameters(url.encodedQuery.orEmpty())

    private fun parameters(query: String): List<Pair<String, String?>> = query.split('&').filter { it.isNotEmpty() }.map {
        it.substringBefore('=') to if ('=' in it) it.substringAfter('=') else null
    }

    private companion object {
        /** The id of the start itself. */
        const val HERE = "."
        const val SECRET_NAMES = "[\\w.-]*api[_-]?key|key|[\\w.-]*token|auth|auth[_-]?(?:key|code)|authorization|pass\\w*|pwd|secret|sig|signature|sid|session\\w*|jwt"
        val SECRET = Regex(SECRET_NAMES, RegexOption.IGNORE_CASE)
        val HIDDEN_SECRET = Regex("[?&;]($SECRET_NAMES)=", RegexOption.IGNORE_CASE)
        val PLACE = Regex("\\{(\\d{1,3})\\}")
    }
}
