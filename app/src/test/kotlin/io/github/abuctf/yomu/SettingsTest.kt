package io.github.abuctf.yomu

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Backdrop
import io.github.abuctf.yomu.data.Kept
import io.github.abuctf.yomu.data.Prefs
import io.github.abuctf.yomu.data.Settings
import io.github.abuctf.yomu.data.Sort
import io.github.abuctf.yomu.look.Look
import java.lang.reflect.Modifier
import org.junit.Test
import org.junit.runner.RunWith
import yomu.sources.catalog.Order

@RunWith(AndroidJUnit4::class)
class SettingsTest {
    @Test
    fun `whatever somebody has chosen is still chosen the next time the app starts`() {
        val chosen = Prefs(
            look = Look.DIMMED, sort = Sort.TITLE, newestFirst = true, flow = true, backdrop = Backdrop.DARK_GREY, tapToMove = true, twoPages = true, volumeKeys = true,
            keepScreenOn = false, stayUpright = false, light = 0.5f, warmth = 0.25f, rollSpeed = 4, onlyWifi = false, stayAhead = 20, useMobile = true, lookup = false, tellsNewer = false,
            searches = listOf("salt", "kite"), titles = listOf("a", "b"), askedForNotes = true, savedAt = 5, makesRoom = true, history = false,
            keepsOpened = false, listOrder = Order.BEST, hidesOwn = true, showsMature = true,
            kept = Kept("somewhere", byItself = true, failedSince = 7, what = 8, soughtAt = 9),
        )
        val fields = Prefs::class.java.declaredFields.filter { !Modifier.isStatic(it.modifiers) }.onEach { it.isAccessible = true }
        assertWithMessage("a new setting is in this test as well, with something else than at first").that(fields.filter { it.get(chosen) == it.get(Prefs()) }.map { it.name }).isEmpty()
        val context: Context = ApplicationProvider.getApplicationContext()
        Settings(context).change { chosen }
        assertThat(Settings(context).prefs.value).isEqualTo(chosen)
    }
}
