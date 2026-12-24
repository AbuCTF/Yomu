package io.github.abuctf.yomu

import android.app.Application
import android.content.Context
import io.github.abuctf.yomu.data.ComicFiles
import io.github.abuctf.yomu.data.Covers
import io.github.abuctf.yomu.data.Db
import io.github.abuctf.yomu.data.Library
import io.github.abuctf.yomu.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Everything that lives as long as the app does. */
class Graph(
    context: Context,
    db: Db = Db.open(context),
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /** Pages go straight to the graphics chip. Tests draw without one. */
    val graphicsMemory: Boolean = true,
) {
    val settings = Settings(context)
    val library = Library(context, db, ComicFiles(context), Covers(context), scope)
}

open class YomuApp : Application() {
    open val graph by lazy { Graph(this) }
}
