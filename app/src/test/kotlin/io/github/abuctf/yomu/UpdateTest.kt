package io.github.abuctf.yomu

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Db
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.State
import java.io.File
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith

/** A new version over an old one. Whoever updates keeps the library and every place in it. */
@RunWith(AndroidJUnit4::class)
class UpdateTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private fun schema(version: Int) = JSONObject(File("schemas/io.github.abuctf.yomu.data.Db/$version.json").readText()).getJSONObject("database")
    private fun JSONObject.list(name: String): List<Any> = optJSONArray(name)?.let { all -> List(all.length()) { all.get(it) } }.orEmpty()

    /** The library as that version of the app has made it. */
    private fun write(version: Int, name: String) {
        val file = context.getDatabasePath(name).also { it.parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            val schema = schema(version)
            for (table in schema.list("entities").map { it as JSONObject }) {
                fun make(sql: String) = db.execSQL(sql.replace("\${TABLE_NAME}", table.getString("tableName")))
                make(table.getString("createSql"))
                for (index in table.list("indices")) make((index as JSONObject).getString("createSql"))
            }
            for (sql in schema.list("setupQueries")) db.execSQL("$sql")
            db.execSQL("INSERT INTO Series (id, `key`, title, shape, rightToLeft, cover, addedAt, openedAt, hidden) VALUES (7, 'salt tower', 'Salt Tower', 'STRIP', 0, 1, 5, 9, 0)")
            for (i in 1..2) db.execSQL("INSERT INTO Chapter (id, seriesId, `key`, position, number, fileName, kind, place, bytes, state, pages, notes, addedAt) VALUES ($i, 7, '$i', $i, '$i', 'Salt Tower $i.cbz', 'ZIP', 'content://card/$i', 100, 'READY', 6, '', 5)")
            db.execSQL("INSERT INTO Progress (seriesKey, chapterKey, page, inPage, part, finished, at) VALUES ('salt tower', '1', 4, 0.25, 0.7, 0, 9)")
            db.execSQL("INSERT INTO Root (uri, name, addedAt) VALUES ('content://card', 'Comics', 5)")
            if (version >= 3) {
                db.execSQL("INSERT INTO Series (id, `key`, title, shape, rightToLeft, cover, addedAt, openedAt, hidden) VALUES (8, 'moss kingdom', 'Moss Kingdom', 'STRIP', 0, 1, 5, 9, 1)")
                for ((id, keep, newToo) in listOf(Triple(7, "NEXT", 0), Triple(8, "PICKED", 1))) {
                    val wished = if (id == 7) 50 else 10
                    db.execSQL("INSERT INTO Origin (seriesId, source, series, sourceName, authors, keep, newToo, lookedAt${if (version >= 4) ", ahead" else ""}${if (version >= 5) ", wished" else ""}) VALUES ($id, 'shelf', 'series $id', 'Open Shelf', '', '$keep', ${if (version >= 5) 0 else newToo}, 5${if (version >= 4) ", 50" else ""}${if (version >= 5) ", $wished" else ""})")
                }
            }
            db.version = version
        }
    }

    @Test
    fun `the library and the places in it are still there after an update`() = test {
        val newest = schema(File("schemas/io.github.abuctf.yomu.data.Db").list()!!.maxOf { it.removeSuffix(".json").toInt() }).getInt("version")
        assertThat(newest).isAtLeast(4)
        for (version in 1 until newest) {
            write(version, "from-$version.db")
            val db = Db.open(context, "from-$version.db")
            try {
                val row = db.library().shelf().first().single()
                assertWithMessage("from $version").that(row.series.title).isEqualTo("Salt Tower")
                assertThat(row.series.openedAt).isEqualTo(9)
                val chapters = db.library().chapterRows(7).first()
                assertThat(chapters.map { it.chapter.state }).containsExactly(State.READY, State.READY)
                assertThat(chapters.map { it.chapter.place }).containsExactly("content://card/1", "content://card/2").inOrder()
                assertThat(chapters.map { it.part }).containsExactly(0.7, null).inOrder()
                // Yomu looks for these after the update.
                assertThat(chapters.map { it.chapter.picture }).containsExactly(0, 0)
                assertThat(row.series.scene to row.series.tones).isEqualTo(0 to null)
                val origin = db.downloads().origin(7)
                if (version < 3) assertThat(origin).isNull() else {
                    assertThat(origin!!.keep).isEqualTo(Keep.NEXT)
                    // It was always 20 before there was a choice.
                    assertThat(origin.ahead).isEqualTo(if (version < 4) 20 else 50)
                    assertThat(origin.newToo).isFalse()
                    assertThat(origin.wished).isEqualTo(origin.ahead)
                    // Nobody who has picked single chapters gets new ones without having asked for them.
                    val picked = db.downloads().origin(8)!!
                    assertThat(Triple(picked.keep, picked.newToo, picked.wished)).isEqualTo(Triple(Keep.PICKED, false, 10))
                }
                assertThat(db.downloads().servers()).isEmpty()
                assertThat(db.openHelper.readableDatabase.version).isEqualTo(newest)
            } finally {
                db.close()
            }
        }
    }
}
