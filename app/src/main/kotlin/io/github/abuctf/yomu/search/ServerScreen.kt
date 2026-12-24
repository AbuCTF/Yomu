package io.github.abuctf.yomu.search

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Server
import io.github.abuctf.yomu.downloads.sourceWords
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Choice
import io.github.abuctf.yomu.look.Field
import io.github.abuctf.yomu.look.NeedsYouMark
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import yomu.sources.ServerKind
import yomu.sources.SignIn
import yomu.sources.net.Credential
import yomu.sources.newServerId

/** Adds a server, or signs in to one again. What is typed here isn't kept when Android closes the app, because it would write the password down. */
@Composable
fun ServerScreen(graph: Graph, id: String?, onDone: (String) -> Unit, onBack: () -> Unit, onNotice: (Notice) -> Unit) {
    val sources = graph.downloads.sources
    var before by remember { mutableStateOf<Server?>(null) }
    var kind by remember { mutableStateOf(ServerKind.KOMGA) }
    var address by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var way by remember { mutableStateOf(SignIn.API_KEY) }
    var key by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var trouble by remember { mutableStateOf<String?>(null) }
    var asking by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    LaunchedEffect(id) {
        val server = sources.servers.first().firstOrNull { it.id == id } ?: return@LaunchedEffect
        before = server
        kind = server.kind
        name = server.name
        way = server.kind.signIns.first()
        address = sources.addressOf(server).orEmpty()
    }

    val context = LocalContext.current
    var tellAgain by remember { mutableStateOf<(() -> Unit)?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        if (yes) tellAgain?.invoke() else trouble = "Android doesn’t let Yomu reach servers in your home network. Allow it under “Nearby devices” in the phone’s settings for Yomu."
        tellAgain = null
    }

    fun connect() {
        if (asking) return
        focus.clearFocus()
        if (address.isBlank()) {
            trouble = "Type the address first"
            return
        }
        val credential = when {
            way == SignIn.API_KEY -> Credential.ApiKey(key.trim())
            user.isBlank() && password.isEmpty() -> Credential.None
            else -> Credential.Password(user.trim(), password)
        }
        if (way == SignIn.API_KEY && key.isBlank() || way == SignIn.PASSWORD && kind != ServerKind.OPDS && credential == Credential.None) {
            trouble = if (way == SignIn.API_KEY) "Type the key first" else "Type your name and password first"
            return
        }
        trouble = null
        asking = true
        graph.scope.launch {
            try {
                // Without this permission Android 17 lets every request to a server at home run into nothing.
                if (Build.VERSION.SDK_INT >= 37 && context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED && isAtHome(address)) {
                    tellAgain = ::connect
                    withContext(Dispatchers.Main) { permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK) }
                    return@launch
                }
                // One that was disconnected gets its old id again, or the chapters that wait for it would never find it.
                val (server, check) = sources.add(kind, name, address.trim(), credential, id ?: newServerId())
                graph.downloads.signedIn(server.id)
                graph.finder.again()
                onDone(server.id)
                onNotice(Notice((listOf("Connected to ${server.name}") + check.warnings).joinToString(". ")))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                trouble = e.sourceWords()
            } finally {
                asking = false
            }
        }
    }

    Column(Modifier.fillMaxSize().background(ink.ground).windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())) {
        TopBar(if (before == null) "Your server" else "Sign in again", onBack)
        Column(Modifier.widthIn(max = 600.dp).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp), Arrangement.spacedBy(12.dp)) {
            if (before == null) Choice(ServerKind.entries.map { Triple(it, if (it == ServerKind.OPDS) "OPDS" else it.label, null) }, kind) {
                kind = it
                way = it.signIns.first()
                trouble = null
            }
            if (before == null && id != null) Text("Connect the server again that the waiting chapters come from.")
            Text(kind.about, Type.small, ink.second)
            Field(address, { address = it }, "Address", hint = kind.example, keys = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, KeyboardType.Uri, ImeAction.Next))
            if (kind == ServerKind.KOMGA) Choice(listOf(Triple(SignIn.API_KEY, "API key", null), Triple(SignIn.PASSWORD, "Password", null)), way) { way = it }
            if (way == SignIn.API_KEY) {
                Field(key, { key = it }, "API key", secret = true, keys = SECRET, onDone = ::connect)
            } else {
                Field(user, { user = it }, if (kind == ServerKind.OPDS) "Name, if it asks for one" else "Name or email", keys = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, KeyboardType.Email, ImeAction.Next))
                Field(password, { password = it }, "Password", secret = true, keys = SECRET, onDone = ::connect)
            }
            Field(name, { name = it }, "What to call it", hint = "My server", keys = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), onDone = ::connect)
            trouble?.let {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NeedsYouMark(description = null)
                    Text(it, color = ink.needsYou, modifier = Modifier.weight(1f))
                }
            }
            Button(if (asking) "Connecting" else "Connect", Modifier.fillMaxWidth(), kind = if (asking) ButtonKind.QUIET else ButtonKind.MAIN, height = 56.dp, onClick = ::connect)
            Text("The address and the sign-in are kept encrypted on this phone, and only this server gets them.", Type.small, ink.third)
        }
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

private val ServerKind.example get() = when (this) {
    ServerKind.KOMGA -> "http://192.168.1.20:25600"
    ServerKind.KAVITA -> "http://192.168.1.20:5000"
    ServerKind.OPDS -> "http://192.168.1.20/opds"
}

private val ServerKind.about get() = when (this) {
    ServerKind.KOMGA -> "Komga makes API keys in your account settings there. You can take one back later without changing your password."
    ServerKind.KAVITA -> "Kavita shows your API key in your user settings there."
    ServerKind.OPDS -> "A catalog of comics as CBZ files. Many book and comic servers have one."
}
