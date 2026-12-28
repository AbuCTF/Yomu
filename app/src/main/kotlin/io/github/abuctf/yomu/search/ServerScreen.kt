package io.github.abuctf.yomu.search

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Server
import io.github.abuctf.yomu.library.wide
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Choice
import io.github.abuctf.yomu.look.Field
import io.github.abuctf.yomu.look.Group
import io.github.abuctf.yomu.look.LocalSide
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TextRoom
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.Wait
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.textRoom
import io.github.abuctf.yomu.look.waitWords
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import yomu.engine.Net
import yomu.source.Problem
import yomu.source.SourceException
import yomu.sources.ServerKind
import yomu.sources.SignIn
import yomu.sources.net.Credential
import yomu.sources.net.OtherKind
import yomu.sources.net.isHomeHost
import yomu.sources.net.serverAddress
import yomu.sources.newServerId

/**
 * Adds a server, or signs in to one again. Many go to the browser for the key meanwhile, and Android can close the app then. What was
 * typed is still there after that, but never what opens the server, because Android would write it down.
 */
@Composable
fun ServerScreen(graph: Graph, id: String?, onDone: (String) -> Unit, onGone: () -> Unit, onBack: () -> Unit, onNotice: (Notice) -> Unit) {
    val sources = graph.downloads.sources
    var before by remember { mutableStateOf<Server?>(null) }
    // Yomu can't ask it any more, as after a move to a new phone. Then there is no list from which it could be disconnected.
    var isLost by remember { mutableStateOf(false) }
    var kind by rememberSaveable { mutableStateOf(ServerKind.KOMGA) }
    var address by rememberSaveable(saver = Saver({ it.value.takeIf { typed -> mayKeep(kind, typed) }.orEmpty() }, ::mutableStateOf)) { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var way by rememberSaveable { mutableStateOf(SignIn.API_KEY) }
    var key by remember { mutableStateOf("") }
    var user by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var trouble by remember { mutableStateOf<Trouble?>(null) }
    // When the search for it began, and whether something is there.
    var asking by remember { mutableStateOf<Long?>(null) }
    var isFound by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    val names by remember { sources.servers.map { all -> all.filter { it.id != id }.map { it.name } } }.collectAsStateWithLifecycle(emptyList())
    val focus = LocalFocusManager.current
    val fields = remember { Part.entries.associateWith { FocusRequester() } }
    // The cursor goes to where something has to change.
    LaunchedEffect(trouble) { trouble?.let { runCatching { fields.getValue(it.at).requestFocus() } } }
    DisposableEffect(Unit) { onDispose { job?.cancel() } }
    // Only once. After that it is what somebody has typed, also when Android has closed the app meanwhile.
    var isFilled by rememberSaveable { mutableStateOf(false) }
    // If the address that was typed couldn't be kept, the field is empty. The old one isn't where they want to go.
    var isNewAddress by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(id) {
        val server = sources.servers.first().firstOrNull { it.id == id } ?: return@LaunchedEffect
        before = server
        kind = server.kind
        if (!isFilled) {
            name = server.name
            way = server.kind.signIns.first()
        }
        if (!isNewAddress) address = sources.addressOf(server).orEmpty()
        isFilled = true
        graph.downloads.start()
        isLost = sources[server.id] == null
    }

    // At home that is usual, and said at the end. Anywhere else it is said at the address, but not while the address is still being typed.
    val url = remember(address) { if (address.isBlank()) null else try { serverAddress(address) } catch (_: SourceException) { null } }
    val isOpen = url?.scheme == "http"
    val isAway = isOpen && !isHomeHost(url.host)
    var isTyping by remember { mutableStateOf(false) }
    var isWarned by remember { mutableStateOf(false) }
    LaunchedEffect(isAway, isTyping) { if (!isAway) isWarned = false else if (!isTyping) isWarned = true }

    val context = LocalContext.current
    var tellAgain by remember { mutableStateOf<(() -> Unit)?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        if (yes) tellAgain?.invoke() else trouble = Trouble(Part.ADDRESS, "Android doesn’t let Yomu reach servers in your home network. Allow “Nearby devices” for Yomu.", Way.SETTINGS)
        tellAgain = null
    }

    /** What is asked is always what stands in the fields. Who changes something there doesn't want to know any more what comes of the old one. */
    fun stop() {
        job?.cancel()
        asking = null
    }

    fun changeAddress(to: String) {
        address = to
        isNewAddress = true
        stop()
    }

    fun connect() {
        if (asking != null) return
        focus.clearFocus()
        if (address.isBlank()) {
            trouble = Trouble(Part.ADDRESS, "Type the address first")
            return
        }
        val credential = when {
            way == SignIn.API_KEY -> Credential.ApiKey(key.trim())
            user.isBlank() && password.isEmpty() -> Credential.None
            else -> Credential.Password(user.trim(), password)
        }
        if (way == SignIn.API_KEY && key.isBlank() || way == SignIn.PASSWORD && kind != ServerKind.OPDS && credential == Credential.None) {
            trouble = if (way == SignIn.API_KEY) Trouble(Part.KEY, "Type the key first") else Trouble(Part.USER, "Type your name and password first")
            return
        }
        trouble = null
        val now = SystemClock.elapsedRealtime()
        asking = now
        isFound = false
        job = graph.scope.launch {
            try {
                // Without this permission Android 17 lets every request to a server at home run into nothing.
                if (Build.VERSION.SDK_INT >= 37 && context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED && isAtHome(address)) {
                    tellAgain = ::connect
                    withContext(Dispatchers.Main) { permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) }
                    return@launch
                }
                // One that was disconnected gets its old id again, or the chapters that wait for it would never find it.
                val (server, check) = sources.add(kind, name.ifBlank { usualName(address, names) }, address.trim(), credential, id ?: newServerId()) { isFound = true }
                graph.downloads.signedIn(server.id)
                graph.finder.again()
                onNotice(Notice((listOf("Connected to ${server.name}") + check.warnings).joinToString(". ")))
                onDone(server.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (asking == now) trouble = whyNot(e, kind, way, address, user.isNotBlank(), graph.downloads.connection.value)
            } finally {
                if (asking == now) asking = null
            }
        }
    }

    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize().page().windowInsetsPadding(WindowInsets.safeDrawing).edges(scroll).verticalScroll(scroll), horizontalAlignment = Alignment.CenterHorizontally) {
        TopBar(if (before == null) "Your own server" else "Sign in again", onBack)
        Column(Modifier.widthIn(max = 600.dp).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp), Arrangement.spacedBy(12.dp)) {
            if (before == null) Choice(ServerKind.entries.map { Triple(it, if (it == ServerKind.OPDS) "OPDS" else it.label, null) }, kind) {
                // What is chosen already changes nothing, here and below.
                if (it == kind) return@Choice
                kind = it
                way = it.signIns.first()
                trouble = null
                stop()
            }
            if (before == null && id != null) Text("Your waiting chapters come from a server that isn’t connected anymore. Connect it again.")
            // How to get a key is said where the key goes.
            if (kind == ServerKind.OPDS) Text(kind.about, Type.small, light.soft)
            Asked(address, ::changeAddress, "Address", fields.getValue(Part.ADDRESS), Modifier.onFocusChanged { isTyping = it.isFocused }.semantics { if (address.isEmpty()) stateDescription = "For example ${kind.example}" }, trouble?.takeIf { it.at == Part.ADDRESS }, onWay = { chosen ->
                if (chosen == Way.HTTP) {
                    changeAddress("http://" + address.trim().substringAfter("://"))
                    connect()
                } else context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            }, hint = if (textRoom == TextRoom.USUAL) "Such as ${kind.example}" else kind.example, keys = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, KeyboardType.Uri, ImeAction.Next))
            if (isWarned) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("$OPEN the sign-in.", modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                Button("Use https://", kind = ButtonKind.QUIET, height = 48.dp) { changeAddress("https://" + address.trim().substringAfter("://")) }
            }
            if (kind == ServerKind.KOMGA) Choice(listOf(Triple(SignIn.API_KEY, "API key", null), Triple(SignIn.PASSWORD, "Password", null)), way, even = true, style = Type.chip) {
                if (it == way) return@Choice
                way = it
                stop()
            }
            if (way == SignIn.API_KEY) {
                Text(kind.about, Type.small, light.soft)
                Asked(key, { key = it; stop() }, "API key", fields.getValue(Part.KEY), trouble = trouble?.takeIf { it.at == Part.KEY }, secret = true, keys = SECRET, onDone = ::connect)
            } else {
                Asked(user, { user = it; stop() }, if (kind == ServerKind.OPDS) "Name, if it asks for one" else "Name or email", fields.getValue(Part.USER), trouble = trouble?.takeIf { it.at == Part.USER }, keys = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, KeyboardType.Email, ImeAction.Next))
                Asked(password, { password = it; stop() }, "Password", fields.getValue(Part.PASSWORD), trouble = trouble?.takeIf { it.at == Part.PASSWORD }, secret = true, keys = SECRET, onDone = ::connect)
            }
            Field(name, { name = it }, "What to call it", hint = usualName(address, names), keys = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), onDone = ::connect)
            val since = asking
            Button(if (since != null) "Stop" else if (before == null) "Connect" else "Sign in", Modifier.align(Alignment.CenterHorizontally).wide(), kind = if (since != null) ButtonKind.QUIET else ButtonKind.MAIN) { if (since != null) stop() else connect() }
            if (since != null) {
                val words = if (isFound) "Signing in" else if (waitWords(since) >= Wait.SLOW) "Still looking. A server that sleeps can take half a minute." else "Looking for ${hostOf(address) ?: address.trim()}"
                Text(words, Type.small, light.soft, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, align = TextAlign.Center)
            }
            Text("The address and the sign-in are kept encrypted on this phone" + if (!isOpen) ", and only this server gets them." else if (isWarned) "." else ". $OPEN them.", Type.small, light.soft, Modifier.fillMaxWidth(), align = TextAlign.Center)
            before?.takeIf { isLost }?.let { server -> CompositionLocalProvider(LocalSide provides 18.dp) { Group(Modifier.padding(top = 12.dp)) { DisconnectRow(graph, server, onNotice, onGone) } } }
        }
    }
}

/** A field, and below it what is wrong with what stands in it, and what helps. */
@Composable
private fun Asked(value: String, onValue: (String) -> Unit, label: String, focus: FocusRequester, modifier: Modifier = Modifier, trouble: Trouble?, onWay: (Way) -> Unit = {}, hint: String = "", secret: Boolean = false, keys: KeyboardOptions, onDone: () -> Unit = {}) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Field(value, onValue, label, modifier.focusRequester(focus).semantics { if (trouble != null) error(trouble.text) }, hint, secret, keys, onDone)
        if (trouble != null) {
            Text(trouble.text, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (trouble.way != null) Button(trouble.way.label, kind = ButtonKind.QUIET, height = 48.dp) { onWay(trouble.way) }
        }
    }
}

/** Said when the address begins with http://. */
private const val OPEN = "This connection isn’t encrypted, so others in the same network can read"

/**
 * The address of an OPDS catalog can have somebody's key in it, and every other one a name and a password before an @. It can also stand
 * in the field while another kind is still chosen, so a path that looks like one, or like a key, isn't kept either.
 */
internal fun mayKeep(kind: ServerKind, address: String) = kind != ServerKind.OPDS && '@' !in address && '?' !in address &&
    address.trim().substringAfter("://").split('/').drop(1).none { it.equals("opds", ignoreCase = true) || it.length >= 20 || it.length >= 8 && it.any(Char::isDigit) }

/** What somebody types to connect a server. */
internal enum class Part { ADDRESS, KEY, USER, PASSWORD }

/** What can help with one tap. */
internal enum class Way(val label: String) { HTTP("Use http://"), SETTINGS("Open settings") }

/** Why there is no connection, said at the field [at] which that can be changed. */
internal class Trouble(val at: Part, val text: String, val way: Way? = null)

private fun hostOf(address: String): String? = try {
    serverAddress(address).host
} catch (_: SourceException) {
    null
}

/** What a server is called that nobody has given a name: for one at home its address says nothing. */
internal fun usualName(address: String, others: List<String>): String {
    val host = hostOf(address)
    if (host != null && !isHomeHost(host)) return host
    return generateSequence(1) { it + 1 }.map { if (it == 1) "Home server" else "Home server $it" }.first { it !in others }
}

/** What to tell somebody whose server didn't let them in. */
internal fun whyNot(e: Exception, kind: ServerKind, way: SignIn, address: String, hasName: Boolean, net: Net): Trouble {
    val short = if (kind == ServerKind.OPDS) "OPDS" else kind.label
    val url = try {
        serverAddress(address)
    } catch (_: SourceException) {
        return Trouble(Part.ADDRESS, "Yomu can’t read this address. It looks like this: ${kind.example}")
    }
    val isHome = isHomeHost(url.host)
    val hasNumber = url.port != HttpUrl.defaultPort(url.scheme)
    val place = if (hasNumber) "${url.host}:${url.port}" else url.host
    return when {
        e is OtherKind -> Trouble(Part.ADDRESS, "Something answers there, but it isn’t $short. Is it ${ServerKind.entries.filter { it != kind }.joinToString(" or ") { if (it == ServerKind.OPDS) "OPDS" else it.label }}?")
        e is SourceException && e.problem == Problem.SIGN_IN -> when {
            way == SignIn.API_KEY -> Trouble(Part.KEY, "$short didn’t accept this key. Copy it again from your account settings there.")
            hasName -> Trouble(Part.PASSWORD, "The server didn’t accept this name and password.")
            else -> Trouble(Part.USER, "This server wants a name and a password.")
        }
        e is SourceException -> Trouble(Part.ADDRESS, "${e.message.orEmpty().removeSuffix(".")}.")
        e is SSLException -> Trouble(Part.ADDRESS, "It has no safe connection.", Way.HTTP.takeIf { isHome })
        !net.online && !net.wifi -> Trouble(Part.ADDRESS, "This phone isn’t connected to anything right now.")
        isHome && !net.wifi -> Trouble(Part.ADDRESS, "${url.host} is a home address, and this phone is on mobile data. Connect to that Wi-Fi first.")
        e is UnknownHostException -> Trouble(Part.ADDRESS, "This phone can’t find ${url.host}." + if (isHome) " The number of the server works more often, such as ${kind.example}." else " Is the address right?")
        hasNumber -> Trouble(Part.ADDRESS, "Nothing answers at $place. Is the server on, and is the number after the colon right?")
        isHome -> Trouble(Part.ADDRESS, "Nothing answers at $place. Is the server on? Most have a number after a colon, as in ${kind.example}.")
        else -> Trouble(Part.ADDRESS, "Nothing answers at $place. Is the server on?")
    }
}

/** Whether this leads to a machine in the same network. An address that can't be looked up is taken for one, because names at home often can't. */
internal suspend fun isAtHome(address: String): Boolean = withContext(Dispatchers.IO) {
    val host = address.trim().let { if ("://" in it) it else "http://$it" }.toHttpUrlOrNull()?.host ?: return@withContext false
    val found = try {
        InetAddress.getAllByName(host)
    } catch (_: IOException) {
        return@withContext true
    }
    // Java knows the ranges for homes from the time before fc00::/7.
    found.any { it.isSiteLocalAddress || it.isLinkLocalAddress || it is Inet6Address && it.address[0].toInt() and 0xFE == 0xFC }
}

private val SECRET = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, KeyboardType.Password, ImeAction.Go)

/** Without http://, because Yomu adds that itself. In large letters the number at the end might have no room behind “Such as”, and it is what people forget. So there it stands alone. */
private val ServerKind.example get() = when (this) {
    ServerKind.KOMGA -> "192.168.1.5:25600"
    ServerKind.KAVITA -> "192.168.1.5:5000"
    ServerKind.OPDS -> "192.168.1.5/opds"
}

private val ServerKind.about get() = when (this) {
    ServerKind.KOMGA -> "Make an API key in Komga, in your account settings. You can delete it later and keep your password."
    ServerKind.KAVITA -> "Kavita shows your API key in your user settings there."
    ServerKind.OPDS -> "A catalog of comics as CBZ files. Many book and comic servers have one."
}
