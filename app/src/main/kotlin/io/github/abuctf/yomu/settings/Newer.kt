package io.github.abuctf.yomu.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.abuctf.yomu.BuildConfig
import io.github.abuctf.yomu.data.Settings
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import yomu.source.SourceException
import yomu.sources.release.Release
import yomu.sources.release.Releases

/**
 * Whether there is a newer Yomu than this one. It asks once a day at most, only while somebody has the app open, and not at all if they
 * have turned that off. What it has found stays on the phone, so it can be read without internet too.
 *
 * @param releases null for a build that no release takes the place of. That one never asks.
 */
class Newer(
    context: Context, private val settings: Settings, isSeen: StateFlow<Boolean>, scope: CoroutineScope, private val releases: (() -> Releases)?,
    private val version: String = BuildConfig.VERSION_NAME, private val now: () -> Long = System::currentTimeMillis, private val soon: Long = SOON,
) {
    private val store: SharedPreferences by lazy { context.getSharedPreferences("newer", Context.MODE_PRIVATE) }
    private val found = MutableStateFlow<Release?>(null)

    /** The newest one, if it is newer than this one. */
    val release: StateFlow<Release?> = found.asStateFlow()
    val canAsk get() = releases != null

    init {
        if (releases != null) scope.launch(Dispatchers.IO) {
            found.value = kept()
            val all by lazy(releases)
            combine(settings.prefs, isSeen) { prefs, seen -> if (prefs.tellsNewer) seen else null }.distinctUntilChanged().collectLatest { isWanted ->
                if (isWanted == null) forget()
                // The start of the app has the line to itself.
                while (isWanted == true) {
                    delay(untilNext().coerceAtLeast(soon))
                    look(all)
                }
            }
        }
    }

    private suspend fun look(all: Releases) {
        val wait = try {
            val new = all.newerThan(version)
            found.value = new
            store.edit { putString(RELEASE, new?.let { Json.encodeToString(Release.serializer(), it) }) }
            DAY
        } catch (_: IOException) {
            // Without internet. That may be over in a moment, and the next one who opens the app asks at once.
            return delay(OFFLINE)
        } catch (_: SourceException) {
            HOUR
        }
        store.edit { putLong(NEXT, now() + wait) }
    }

    /** Never more than a day, whatever the clock of the phone has said before. */
    private fun untilNext(): Long = (store.getLong(NEXT, 0) - now()).takeIf { it <= DAY } ?: 0

    private fun kept(): Release? = try {
        store.getString(RELEASE, null)?.let { Json.decodeFromString(Release.serializer(), it) }?.takeIf { Releases.isNewer(it.version, version) }
    } catch (_: SerializationException) {
        null
    }

    private fun forget() {
        found.value = null
        store.edit { remove(RELEASE).remove(NEXT) }
    }

    /** True if nobody was told of this one yet. Each version is told of once, and after that it only stands in the settings. */
    fun isUntold(release: Release): Boolean = store.getString(TOLD, null) != release.version
    fun told(release: Release) = store.edit { putString(TOLD, release.version) }

    private companion object {
        const val RELEASE = "release"
        const val NEXT = "next"
        const val TOLD = "told"
        const val SOON = 4_000L
        const val OFFLINE = 10 * 60_000L
        const val HOUR = 60 * 60_000L
        const val DAY = 24 * HOUR
    }
}
