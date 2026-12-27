package io.github.abuctf.yomu

import android.content.Context
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Settings
import io.github.abuctf.yomu.settings.Newer
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import yomu.sources.release.Releases

/** A new Yomu has come out. */
@RunWith(AndroidJUnit4::class)
class NewerTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val asked = AtomicInteger()
    private val isSeen = MutableStateFlow(false)
    @Volatile private var newest = "9.0.1"
    @Volatile private var code = 200
    @Volatile private var time = 1_800_000_000_000L

    @Before
    fun setUp() = WorkManagerTestInitHelper.initializeTestWorkManager(context)

    @After
    fun tearDown() = scope.cancel()

    private fun release(version: String, vararg changes: String) =
        """{"tag_name":"v$version","body":"## v$version\n\n${changes.joinToString("\\n") { "- $it" }}","assets":[{"name":"Yomu-$version.apk","size":24312000,"state":"uploaded","browser_download_url":"https://github.com/AbuCTF/Yomu/releases/download/v$version/Yomu-$version.apk"}]}"""

    /** GitHub, on this computer. A [code] of 0 is no internet. */
    private fun github(http: OkHttpClient = OkHttpClient()) = Releases(http.newBuilder().addInterceptor { chain ->
        val isLatest = chain.request().url.encodedPath.endsWith("/latest")
        if (isLatest) asked.incrementAndGet()
        if (code == 0) throw IOException("No internet")
        val last = release(newest, "reader: the strip goes on into the next chapter while that still arrives", "library: comics can be sorted by when you read them last", "docs: a new picture", "reader: a tap on the edge of the screen turns the page again")
        val before = release("9.0.0", "downloads: a chapter that failed says why, and a button does something about it", "widget: shows the last five comics", "moving in: a file from Mihon brings your comics and your places")
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("").body((if (isLatest) last else "[$last,$before]").toResponseBody("application/json".toMediaType())).build()
    }.build())

    private fun newer(settings: Settings = Settings(context), version: String = "9.0.0") = Newer(context, settings, isSeen, scope, { github() }, version, { time }, soon = 1)

    private suspend fun Newer.version(): String = withTimeout(20_000) { release.first { it != null }!!.version }

    @Test
    fun `it asks once a day at most, and only while somebody has the app open`() = test {
        val newer = newer()
        delay(300)
        assertThat(asked.get()).isEqualTo(0)
        isSeen.value = true
        assertThat(newer.version()).isEqualTo("9.0.1")
        // Every new visit on the same day.
        repeat(3) {
            isSeen.value = false
            delay(50)
            time += 3_600_000
            isSeen.value = true
            delay(100)
        }
        assertThat(asked.get()).isEqualTo(1)
        isSeen.value = false
        delay(50)
        time += 22 * 3_600_000L
        newest = "9.0.2"
        isSeen.value = true
        withTimeout(20_000) { newer.release.first { it?.version == "9.0.2" } }
        assertThat(asked.get()).isEqualTo(2)
    }

    @Test
    fun `what was found stays without internet, and goes when it is installed`() = test {
        isSeen.value = true
        val first = newer()
        assertThat(first.version()).isEqualTo("9.0.1")
        first.told(first.release.value!!)
        code = 0
        val second = newer()
        assertThat(second.version()).isEqualTo("9.0.1")
        assertWithMessage("each one is only told of once").that(second.isUntold(second.release.value!!)).isFalse()
        val installed = newer(version = "9.0.1")
        delay(300)
        assertThat(installed.release.value).isNull()
    }

    @Test
    fun `an answer that isn't one is asked for again an hour later, and not all the time`() = test {
        code = 403
        isSeen.value = true
        val newer = newer()
        withTimeout(20_000) { while (asked.get() == 0) delay(10) }
        delay(300)
        assertThat(asked.get()).isEqualTo(1)
        isSeen.value = false
        delay(50)
        code = 200
        time += 3_600_000
        isSeen.value = true
        assertThat(newer.version()).isEqualTo("9.0.1")
    }

    @Test
    fun `whoever turns it off is never asked for, and it forgets what it knew`() = test {
        val settings = Settings(context)
        settings.change { it.copy(tellsNewer = false) }
        isSeen.value = true
        val newer = newer(settings)
        delay(300)
        assertThat(asked.get()).isEqualTo(0)
        settings.change { it.copy(tellsNewer = true) }
        assertThat(newer.version()).isEqualTo("9.0.1")
        settings.change { it.copy(tellsNewer = false) }
        withTimeout(20_000) { newer.release.first { it == null } }
        assertThat(Settings(context).prefs.value.tellsNewer).isFalse()
    }

    @Test
    fun `somebody hears of it once, reads what is new, and finds it in the settings later`() {
        val source = TestSource("big", "Big Shelf")
        Phone(compose, temporary.newFolder("Comics"), source, releases = { github(it) }).use { phone ->
            phone.size(360, 800)
            phone.startInLibrary()
            phone.isHeard()
            phone.waitFor("Yomu 9.0.1 is out")
            phone.shoot("newer-line")
            phone.tap("What’s new")
            phone.waitFor("Download it, 24 MB")
            phone.waitFor("You have ${BuildConfig.VERSION_NAME}.")
            phone.waitFor("A chapter that failed says why, and a button does something about it")
            assertWithMessage("nobody who reads comics wants to know that").that(phone.sees("A new picture")).isFalse()
            phone.shootAll("newer")
            compose.onNodeWithText("Download it, 24 MB").performScrollTo().performClick()
            phone.settle()
            assertThat(phone.ask { shadowOf(it).nextStartedActivity }.dataString).isEqualTo("https://github.com/AbuCTF/Yomu/releases/download/v9.0.1/Yomu-9.0.1.apk")
            phone.back()

            phone.startAgain()
            phone.tap("Library")
            phone.settle(12)
            assertThat(phone.sees("Yomu 9.0.1 is out")).isFalse()
            phone.press("Settings")
            compose.onNodeWithText("Yomu 9.0.1 is out").performScrollTo()
            phone.shoot("newer-settings")
            compose.onNodeWithText("Tell me about new versions").performScrollTo().performClick()
            compose.waitUntil(20_000) { !phone.sees("Yomu 9.0.1 is out") }
        }
        source.close()
    }

    @Test
    fun `a build that no release replaces neither asks nor offers to`() {
        val source = TestSource("big", "Big Shelf")
        Phone(compose, temporary.newFolder("Comics"), source).use { phone ->
            phone.size(360, 800)
            phone.startInLibrary()
            phone.press("Settings")
            compose.onNodeWithText("Credits and licenses").performScrollTo()
            assertThat(phone.sees("Tell me about new versions")).isFalse()
            assertThat(phone.graph.newer.canAsk).isFalse()
        }
        source.close()
    }
}
