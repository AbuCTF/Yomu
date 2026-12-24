package yomu.engine

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The pretend disk of the other tests is only worth something if the real one behaves the same way. */
class FileDiskTest {
    @TempDir lateinit var root: Path

    @Test fun `it does what the engine counts on`() {
        val d = FileDisk(root.resolve("yomu"))
        d.mkdir("a"); d.write("a/1", byteArrayOf(1, 2, 3)); d.sync("a/1"); d.syncDir("a"); d.syncDir("")
        assertEquals(3, d.size("a/1")); assertEquals(-1, d.size("a/2")); assertEquals(-1, d.size("a")); assertNull(d.read("a/2")); assertEquals(emptyList(), d.list("nowhere"))
        d.write("a/2", byteArrayOf(9)); d.rename("a/2", "a/1"); assertContentEquals(byteArrayOf(9), d.read("a/1")); assertEquals(listOf("1"), d.list("a"))
        d.rename("a", "b"); assertTrue(!d.exists("a")); assertEquals(listOf("1"), d.list("b"))
        d.mkdir("c"); d.write("c/1", ByteArray(1)); assertFailsWith<IOException> { d.rename("b", "c") }; assertEquals(listOf("1"), d.list("b"))
        d.delete("c/1"); d.delete("c/1"); d.rename("b", "c"); assertEquals(listOf("1"), d.list("c")); assertFailsWith<IOException> { d.delete("c") }
        assertTrue(d.free() > 0)
    }

    @Test fun `a chapter is saved, repaired, renewed and deleted on a real disk`() = runTest {
        val r = Rig(this, disk = FileDisk(root)); val c = r.source.chapter("1", 6); var e = r.engine(); e.add(listOf(c)); e.work(DAY); assertNull(r.wrong(e, c))
        Files.write(root.resolve(e.pages(c.key)[2].path!!), ByteArray(4)); r.boot++; e = r.engine(); e.work(DAY); assertNull(r.wrong(e, c))
        r.source.chapters["1"]!!.add(0, FakePage("cover", Pictures.png(1))); Files.delete(root.resolve(e.pages(c.key)[3].path!!)); e.verify(listOf(c.key)); e.work(DAY); assertNull(r.wrong(e, c))
        assertEquals(8, Files.list(root.resolve("library/${c.key.id}")).use { it.count() }); e.delete(listOf(c.key))
        for (d in listOf("library", "staging", "trash")) assertEquals(0, Files.list(root.resolve(d)).use { it.count() }, d)
    }
}
