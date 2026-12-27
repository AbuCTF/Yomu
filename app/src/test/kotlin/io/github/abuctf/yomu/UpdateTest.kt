package io.github.abuctf.yomu

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.Db
import io.github.abuctf.yomu.data.Details
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Listed
import io.github.abuctf.yomu.data.OwnList
import io.github.abuctf.yomu.data.Purpose
import io.github.abuctf.yomu.data.Sitting
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.Tones
import io.github.abuctf.yomu.data.dayOf
import java.io.File
import java.time.Instant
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
            if (version >= 6) {
                db.execSQL("UPDATE Series SET scene = 3, chosenShape = 'PAGES', coverOf = 1, pageHue = 210, pageStrength = 0.04, lightHue = 60, lightStrength = 0.15, rule = 1 WHERE id = 7")
                db.execSQL("UPDATE Chapter SET picture = 2, dropped = 1, title = 'The tower' WHERE id = 2")
                db.execSQL("INSERT INTO Server (id, kind, name, host, secret, addedAt) VALUES ('home', 'KOMGA', 'Home', '192.168.1.20', 'sealed', 5)")
                db.execSQL("INSERT INTO Note (`key`, value) VALUES ('c/shelf series 7', '{}')")
            }
            if (version >= 9) db.execSQL("UPDATE Origin SET artist = 'Jun Park', status = 'Ongoing', genres = 'Drama', otherTitles = '' WHERE seriesId = 7")
            if (version >= 10) {
                db.execSQL("UPDATE Chapter SET aside = 1 WHERE id = 2")
                db.execSQL("INSERT INTO Purpose (seriesKey, aim, at) VALUES ('salt tower', 'PAUSED', 5)")
            }
            if (version >= 11) db.execSQL("INSERT INTO Sitting (day, seriesKey, chapterKey, title, chapter, time, at) VALUES (20000, 'salt tower', '1', 'Salt Tower', 'Chapter 1', 60000, 9)")
            if (version >= 12) {
                db.execSQL("INSERT INTO OwnList (id, name, position) VALUES (1, 'Weekend', 1)")
                db.execSQL("INSERT INTO Listed (list, seriesKey, at) VALUES (1, 'salt tower', 9)")
            }
            if (version >= 7) {
                db.execSQL("UPDATE Series SET sceneOf = 'tower.jpg', spotChapter = 1, spotPage = 4, spotInPage = 0.25, earlierAsked = 1 WHERE id = 7")
                db.execSQL("UPDATE Chapter SET isListed = 1 WHERE id = 2")
                db.execSQL("INSERT INTO CoverLight (name, pageHue, pageStrength, lightHue, lightStrength, rule) VALUES ('moss.jpg', 120, 0.03, 40, 0.1, 1)")
                db.execSQL("INSERT INTO Parting (chapterId, comesBack) VALUES (2, 1)")
            }
            db.version = version
        }
    }

    /** Every value in every table that [version] of the app knew, by table, row and column. */
    private fun everything(version: Int, query: (String) -> Cursor): Map<String, String?> = buildMap {
        for (table in schema(version).list("entities").map { (it as JSONObject).getString("tableName") }) query("SELECT * FROM `$table` ORDER BY 1, 2").use { rows ->
            while (rows.moveToNext()) for (column in rows.columnNames) put("$table ${rows.position} $column", rows.getString(rows.getColumnIndexOrThrow(column)))
        }
    }

    @Test
    fun `the update that clears the colors changes nothing else`() = test {
        write(6, "colors.db")
        val before = SQLiteDatabase.openDatabase(context.getDatabasePath("colors.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db -> everything(6) { db.rawQuery(it, null) } }
        assertThat(schema(6).list("entities").map { (it as JSONObject).getString("tableName") }.filter { table -> before.keys.none { it.startsWith("$table ") } }).isEmpty()
        val db = Db.open(context, "colors.db")
        try {
            val after = everything(6) { db.openHelper.readableDatabase.query(it) }
            val cleared = listOf("pageHue", "pageStrength", "lightHue", "lightStrength", "rule").map { "Series 0 $it" }
            assertThat(before.keys).containsAtLeastElementsIn(cleared)
            assertThat(after.filterKeys { it in before }).isEqualTo(before + cleared.associateWith { null })
            // Yomu works them out again, and nothing is about to go.
            assertThat(db.library().withoutTones(1)).containsExactly(7L, 8L)
            assertThat(db.downloads().partings()).isEmpty()
            // What is new says that nobody knows yet, and claims nothing.
            assertThat(db.library().series(7)!!.let { listOf(it.sceneOf, it.spot, it.earlierAsked) }).containsExactly(null, null, false).inOrder()
            assertThat(db.library().chapters(7).map { it.isListed }).containsExactly(null, null)
        } finally {
            db.close()
        }
    }

    @Test
    fun `the update for large folders changes nothing at all`() = test {
        write(7, "large.db")
        val before = SQLiteDatabase.openDatabase(context.getDatabasePath("large.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db -> everything(7) { db.rawQuery(it, null) } }
        assertThat(schema(7).list("entities").map { (it as JSONObject).getString("tableName") }.filter { table -> before.keys.none { it.startsWith("$table ") } }).isEmpty()
        val db = Db.open(context, "large.db")
        try {
            assertThat(everything(7) { db.openHelper.readableDatabase.query(it) }.filterKeys { it in before }).isEqualTo(before)
        } finally {
            db.close()
        }
    }

    @Test
    fun `the update that keeps what a source says changes nothing else, and claims nothing`() = test {
        write(8, "details.db")
        val before = SQLiteDatabase.openDatabase(context.getDatabasePath("details.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db -> everything(8) { db.rawQuery(it, null) } }
        assertThat(schema(8).list("entities").map { (it as JSONObject).getString("tableName") }.filter { table -> before.keys.none { it.startsWith("$table ") } }).isEmpty()
        val db = Db.open(context, "details.db")
        try {
            assertThat(everything(8) { db.openHelper.readableDatabase.query(it) }.filterKeys { it in before }).isEqualTo(before)
            assertThat(db.downloads().origins().map { it.details }).containsExactly(null)
            val details = Details("Jun Park", null, "Ongoing", null, "Drama\nFar away", "")
            details.run { db.downloads().details(7, artist, publisher, status, description, genres, otherTitles) }
            assertThat(db.downloads().origin(7)!!.details).isEqualTo(details)
            assertThat(db.downloads().origin(8)!!.details).isNull()
        } finally {
            db.close()
        }
    }

    @Test
    fun `the update that brings a status for each comic changes nothing else, and all are being read`() = test {
        write(9, "status.db")
        val before = SQLiteDatabase.openDatabase(context.getDatabasePath("status.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db -> everything(9) { db.rawQuery(it, null) } }
        assertThat(schema(9).list("entities").map { (it as JSONObject).getString("tableName") }.filter { table -> before.keys.none { it.startsWith("$table ") } }).isEmpty()
        val db = Db.open(context, "status.db")
        try {
            assertThat(everything(9) { db.openHelper.readableDatabase.query(it) }.filterKeys { it in before }).isEqualTo(before)
            assertThat(db.library().purposes()).isEmpty()
            assertThat(db.library().aim(7)).isEqualTo(Aim.READING)
            assertThat(db.library().chapters(7).map { it.aside }).containsExactly(0, 0)
            assertThat(db.library().shelf().first().single().run { aim to gathered }).isEqualTo(Aim.READING to 0)
            db.library().aim(7, Aim.PAUSED, 12)
            assertThat(db.library().purposes()).containsExactly(Purpose("salt tower", Aim.PAUSED, 12))
        } finally {
            db.close()
        }
    }

    @Test
    fun `the update that keeps a history knows on which day somebody was last in a chapter, and claims no time`() = test {
        write(10, "history.db")
        val at = Instant.parse("2026-12-20T12:00:00Z").toEpochMilli()
        SQLiteDatabase.openDatabase(context.getDatabasePath("history.db").path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("UPDATE Progress SET at = $at")
            // Only marked as read, and one of a comic that nobody knows any more.
            db.execSQL("INSERT INTO Progress (seriesKey, chapterKey, page, inPage, part, finished, at) VALUES ('salt tower', '2', 0, 0, 1, 1, $at), ('gone', '1', 3, 0.5, 0.5, 0, $at)")
        }
        val before = SQLiteDatabase.openDatabase(context.getDatabasePath("history.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db -> everything(10) { db.rawQuery(it, null) } }
        assertThat(schema(10).list("entities").map { (it as JSONObject).getString("tableName") }.filter { table -> before.keys.none { it.startsWith("$table ") } }).isEmpty()
        val db = Db.open(context, "history.db")
        try {
            assertThat(everything(10) { db.openHelper.readableDatabase.query(it) }.filterKeys { it in before }).isEqualTo(before)
            assertThat(db.library().allSittings()).containsExactly(Sitting(dayOf(at), "salt tower", "1", "Salt Tower", "Chapter 1", 0, at))
            assertThat(db.library().dayTimes().first()).isEmpty()
        } finally {
            db.close()
        }
    }

    @Test
    fun `the update that brings lists changes nothing else, and begins with none`() = test {
        write(11, "lists.db")
        val before = SQLiteDatabase.openDatabase(context.getDatabasePath("lists.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db -> everything(11) { db.rawQuery(it, null) } }
        assertThat(schema(11).list("entities").map { (it as JSONObject).getString("tableName") }.filter { table -> before.keys.none { it.startsWith("$table ") } }).isEmpty()
        val db = Db.open(context, "lists.db")
        try {
            assertThat(everything(11) { db.openHelper.readableDatabase.query(it) }.filterKeys { it in before }).isEqualTo(before)
            assertThat(db.library().lists()).isEmpty()
            val id = db.library().insert(OwnList(name = "Weekend", position = 1))
            db.library().putOn(listOf(Listed(id, "salt tower", 12)))
            db.library().deleteList(id)
            assertThat(db.library().listed()).isEmpty()
        } finally {
            db.close()
        }
    }

    @Test
    fun `the update that lets a comic say when a new chapter is out changes nothing else, and nobody has asked for that`() = test {
        write(12, "tell.db")
        val before = SQLiteDatabase.openDatabase(context.getDatabasePath("tell.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db -> everything(12) { db.rawQuery(it, null) } }
        assertThat(schema(12).list("entities").map { (it as JSONObject).getString("tableName") }.filter { table -> before.keys.none { it.startsWith("$table ") } }).isEmpty()
        val db = Db.open(context, "tell.db")
        try {
            assertThat(everything(12) { db.openHelper.readableDatabase.query(it) }.filterKeys { it in before }).isEqualTo(before)
            assertThat(db.downloads().origins().map { it.tellNew }).containsExactly(false)
            db.downloads().tellNew(7, true)
            assertThat(db.downloads().origin(7)!!.tellNew).isTrue()
            assertThat(db.downloads().origin(8)!!.tellNew).isFalse()
        } finally {
            db.close()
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
                assertThat(chapters.map { it.chapter.picture }).containsExactly(0, if (version < 6) 0 else 2).inOrder()
                assertThat(row.series.scene to row.series.tones).isEqualTo((if (version < 6) 0 else 3) to if (version < 7) null else Tones(210f, 0.04f, 60f, 0.15f, 1))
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
                assertThat(db.downloads().servers().map { it.secret }).isEqualTo(if (version < 6) emptyList() else listOf("sealed"))
                assertThat(db.openHelper.readableDatabase.version).isEqualTo(newest)
            } finally {
                db.close()
            }
        }
    }
}
