package yomu.sources

import java.util.UUID
import okhttp3.OkHttpClient
import yomu.source.ChapterSource
import yomu.source.Limits
import yomu.sources.kavita.KavitaSource
import yomu.sources.komga.KomgaSource
import yomu.sources.net.Credential
import yomu.sources.net.SourceClient
import yomu.sources.net.isHomeHost
import yomu.sources.net.serverAddress
import yomu.sources.opds.OpdsSource

enum class SignIn { API_KEY, PASSWORD, NONE }

/** The kinds of server a person can add. [signIns] come in the order to offer them. */
enum class ServerKind(val label: String, val signIns: List<SignIn>) {
    KOMGA("Komga", listOf(SignIn.API_KEY, SignIn.PASSWORD)),
    KAVITA("Kavita", listOf(SignIn.API_KEY)),
    OPDS("OPDS catalog", listOf(SignIn.PASSWORD, SignIn.NONE)),
}

/**
 * A server the user added, ready to be saved. The sign-in is not part of it: keep that in Android's keystore under [id].
 *
 * @property id random, from [newServerId]. Stays when the name or address changes, so the downloads stay too
 * @property address as typed. An OPDS address can hold the user's key, so it belongs with the sign-in and never in a log
 */
class SavedServer(val id: String, val kind: ServerKind, val name: String, val address: String) {
    override fun toString(): String = "SavedServer($id, $kind)"
}

fun newServerId(): String = UUID.randomUUID().toString()

/**
 * Makes the source for a saved server. Asks the server nothing yet: call [ChapterSource.check] for that.
 * Throws a [yomu.source.SourceException] when the address makes no sense.
 *
 * @param client the app's one OkHttpClient
 */
fun SavedServer.open(client: OkHttpClient, credential: Credential): ChapterSource {
    val address = serverAddress(address)
    // The user's own machine needs no pause between requests, only a cap on how many run at once.
    val limits = Limits(requestsPerSecond = Double.POSITIVE_INFINITY, atOnce = 2, local = isHomeHost(address.host))
    val signed = SourceClient(client, address, credential, limits = limits)
    return when (kind) {
        ServerKind.KOMGA -> KomgaSource(id, name, signed)
        ServerKind.KAVITA -> KavitaSource(id, name, signed)
        ServerKind.OPDS -> OpdsSource(id, name, signed)
    }
}
