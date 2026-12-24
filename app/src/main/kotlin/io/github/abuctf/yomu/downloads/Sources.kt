package io.github.abuctf.yomu.downloads

import io.github.abuctf.yomu.data.DownloadDao
import io.github.abuctf.yomu.data.Server
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import yomu.source.ChapterSource
import yomu.source.SourceCheck
import yomu.source.SourceException
import yomu.sources.SavedServer
import yomu.sources.ServerKind
import yomu.sources.net.Credential
import yomu.sources.net.serverAddress
import yomu.sources.newServerId
import yomu.sources.open

/** The places Yomu can get comics from: servers that the user added, and comics whose makers let everybody copy them. */
class Sources(private val dao: DownloadDao, private val vault: Vault, private val http: OkHttpClient, private val everybodys: List<ChapterSource>, private val now: () -> Long = System::currentTimeMillis) {
    // The downloader looks into it from its own thread.
    private val open = ConcurrentHashMap<String, ChapterSource>().apply { everybodys.associateByTo(this) { it.id } }

    val servers: Flow<List<Server>> = dao.serversFlow()

    operator fun get(id: String): ChapterSource? = open[id]

    /** The user's own servers first. */
    fun all(): List<ChapterSource> = open.values.sortedWith(compareBy({ source -> everybodys.any { it.id == source.id } }, { it.name.lowercase() }))

    /** Whether it can be asked. A server can't after a move to a new phone, until the user has signed in again. */
    fun isOpen(id: String) = open.containsKey(id)

    suspend fun load() = withContext(Dispatchers.IO) {
        for (server in dao.servers()) if (!isOpen(server.id)) secretOf(server)?.let { secret -> runCatching { open[server.id] = connect(server.id, server.kind, server.name, secret) } }
    }

    /** Asks the server first, and saves it only if it answers. Throws what a source throws. */
    suspend fun add(kind: ServerKind, name: String, address: String, credential: Credential, id: String = newServerId()): Pair<Server, SourceCheck> = withContext(Dispatchers.IO) {
        val secret = Secret.of(address, credential)
        val host = serverAddress(address).host
        val shown = name.trim().ifEmpty { host }
        val source = connect(id, kind, shown, secret)
        val check = source.check()
        val server = Server(id, kind, shown, host, vault.seal(Json.encodeToString(secret)), now())
        dao.save(server)
        open[id] = source
        server to check
    }

    /** With a new key or password. The address stays if none is given. */
    suspend fun signIn(server: Server, address: String?, credential: Credential): Pair<Server, SourceCheck> =
        add(server.kind, server.name, address ?: withContext(Dispatchers.IO) { secretOf(server) }?.address ?: throw NoAddress(), credential, server.id)

    /** The address of a server that the user added, to show it to them again. Null if this phone can't open it. */
    suspend fun addressOf(server: Server): String? = withContext(Dispatchers.IO) { secretOf(server)?.address }

    suspend fun forget(id: String) {
        open.remove(id)
        dao.forgetServer(id)
    }

    private fun secretOf(server: Server): Secret? = vault.open(server.secret)?.let { runCatching { Json.decodeFromString<Secret>(it) }.getOrNull() }

    private fun connect(id: String, kind: ServerKind, name: String, secret: Secret): ChapterSource = SavedServer(id, kind, name, secret.address).open(http, secret.credential())

    class NoAddress : Exception("type the address again")

    /** An address can hold a key too. So all of it is sealed. */
    @Serializable
    private class Secret(val address: String, val user: String? = null, val password: String? = null, val key: String? = null) {
        fun credential(): Credential = when {
            key != null -> Credential.ApiKey(key)
            user != null -> Credential.Password(user, password.orEmpty())
            else -> Credential.None
        }

        companion object {
            fun of(address: String, credential: Credential) = when (credential) {
                Credential.None -> Secret(address)
                is Credential.ApiKey -> Secret(address, key = credential.key)
                is Credential.Password -> Secret(address, credential.user, credential.password)
            }
        }
    }
}

/** What to tell someone about a source that didn't do what it was asked. */
fun Throwable.sourceWords(): String = when (this) {
    is SourceException -> message ?: "It could not answer"
    is Sources.NoAddress -> "Type its address again"
    is java.net.UnknownHostException -> "There is no server at this address, or this phone is offline"
    is java.net.SocketTimeoutException -> "It didn’t answer in time"
    is javax.net.ssl.SSLException -> "It has no safe connection. If it is at home, start the address with http://"
    is java.io.IOException -> "It can’t be reached. Is the server on, and are you on the same Wi-Fi?"
    else -> "Something went wrong"
}
