package io.github.abuctf.yomu.downloads

import io.github.abuctf.yomu.data.DownloadDao
import io.github.abuctf.yomu.data.Server
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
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
class Sources(private val dao: DownloadDao, private val vault: Vault, private val http: OkHttpClient, everybodys: () -> List<ChapterSource>, private val now: () -> Long = System::currentTimeMillis) {
    /** The list of them is read from a file, so not before [load]. */
    private val everybodys by lazy(everybodys)

    // The downloader looks into it from its own thread.
    private val open = ConcurrentHashMap<String, ChapterSource>()

    @Volatile private var sites: Set<String> = emptySet()

    val servers: Flow<List<Server>> = dao.serversFlow()

    private val _opened = MutableStateFlow<Set<String>?>(null)

    /** The ids of all that can be asked, or null before anybody has looked. A server can't after a move to a new phone, until the user has signed in again. */
    val opened: StateFlow<Set<String>?> = _opened

    private fun tell() {
        _opened.value = open.keys.toSet()
    }

    operator fun get(id: String): ChapterSource? = open[id]

    /** Its id is one of a server that somebody has added, and maybe removed again. */
    fun isOwn(id: String): Boolean = id !in sites

    /** The user's own servers first. */
    fun all(): List<ChapterSource> = open.values.sortedWith(compareBy({ source -> everybodys.any { it.id == source.id } }, { it.name.lowercase() }))

    suspend fun load() = withContext(Dispatchers.IO) {
        sites = everybodys.mapTo(HashSet()) { it.id }
        for (source in everybodys) open.putIfAbsent(source.id, source)
        for (server in dao.servers()) if (!open.containsKey(server.id)) secretOf(server)?.let { secret -> runCatching { open[server.id] = connect(server.id, server.kind, server.name, secret) } }
        tell()
    }

    /** Asks the server first, and saves it only if it answers. Throws what a source throws. [onFound] is as soon as something is there, before it has said anything. */
    suspend fun add(kind: ServerKind, name: String, address: String, credential: Credential, id: String = newServerId(), onFound: () -> Unit = {}): Pair<Server, SourceCheck> = withContext(Dispatchers.IO) {
        val secret = Secret.of(address, credential)
        val host = serverAddress(address).host
        val shown = name.trim().ifEmpty { host }
        // One that sleeps needs a while to wake up.
        val patient = http.newBuilder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).eventListener(object : EventListener() {
            override fun connectionAcquired(call: Call, connection: Connection) = onFound()
        }).build()
        val check = connect(id, kind, shown, secret, patient).check()
        val server = Server(id, kind, shown, host, vault.seal(Json.encodeToString(secret)), now())
        dao.save(server)
        open[id] = connect(id, kind, shown, secret)
        tell()
        server to check
    }

    /** The address of a server that the user added, to show it to them again. Null if this phone can't open it. */
    suspend fun addressOf(server: Server): String? = withContext(Dispatchers.IO) { secretOf(server)?.address }

    suspend fun forget(id: String) {
        open.remove(id)
        tell()
        dao.forgetServer(id)
    }

    suspend fun putBack(server: Server) {
        dao.save(server)
        load()
    }

    private fun secretOf(server: Server): Secret? = vault.open(server.secret)?.let { runCatching { Json.decodeFromString<Secret>(it) }.getOrNull() }

    private fun connect(id: String, kind: ServerKind, name: String, secret: Secret, http: OkHttpClient = this.http): ChapterSource = SavedServer(id, kind, name, secret.address).open(http, secret.credential())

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
    is java.net.UnknownHostException -> "There is no server at this address, or this phone is offline"
    is java.net.SocketTimeoutException -> "It didn’t answer in time"
    is javax.net.ssl.SSLException -> "It has no safe connection. If it is at home, start the address with http://"
    is java.io.IOException -> "It can’t be reached. Is the server on, and are you on the same Wi-Fi?"
    else -> "Something went wrong"
}
