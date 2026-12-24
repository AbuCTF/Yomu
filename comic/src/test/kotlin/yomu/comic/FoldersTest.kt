package yomu.comic

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FoldersTest {
    /** "a/b/1.jpg" and so on, as the folder they would be in. */
    private fun folder(name: String, vararg paths: String): Folder<String> {
        val direct = paths.filter { '/' !in it }
        val deeper = paths.filter { '/' in it }.groupBy({ it.substringBefore('/') }, { it.substringAfter('/') })
        return Folder(name, name, deeper.map { (n, rest) -> folder(n, *rest.toTypedArray()) }, direct.map { Item(it, it) })
    }

    private fun shelf(root: Folder<String>) = findSeries(root).associate { s -> s.title to s.chapters.map { it.fileName } }

    @Test
    fun `a folder of chapters is one series, in reading order`() {
        assertThat(shelf(folder("Lantern Courier", "Ch 10.cbz", "Ch 2.cbz", "Ch 1.cbz", "notes.txt")))
            .isEqualTo(mapOf("Lantern Courier" to listOf("Ch 1.cbz", "Ch 2.cbz", "Ch 10.cbz")))
    }

    @Test
    fun `a folder of folders of pictures is one series`() {
        assertThat(shelf(folder("Lantern Courier", "Chapter 2/1.jpg", "Chapter 2/2.jpg", "Chapter 1/1.jpg", "Chapter 1/2.jpg", "Chapter 1/3.jpg", "cover.jpg")))
            .isEqualTo(mapOf("Lantern Courier" to listOf("Chapter 1", "Chapter 2")))
    }

    @Test
    fun `a picture next to the chapters is the cover`() {
        assertThat(findSeries(folder("Salt Tower", "1.cbz", "2.cbz", "cover.jpg")).single().cover).isEqualTo("cover.jpg")
        assertThat(findSeries(folder("Salt Tower", "1.cbz", "2.cbz")).single().cover).isNull()
    }

    @Test
    fun `a folder of pictures is one chapter`() {
        assertThat(shelf(folder("Moss Kingdom", "1.jpg", "2.jpg", "3.jpg"))).isEqualTo(mapOf("Moss Kingdom" to listOf("Moss Kingdom")))
        assertThat(shelf(folder("Moss Kingdom - Chapter 3", "1.jpg", "2.jpg", "3.jpg"))).isEqualTo(mapOf("Moss Kingdom" to listOf("Moss Kingdom - Chapter 3")))
    }

    @Test
    fun `a shelf has a series for each folder`() {
        val root = folder("Comics", "Salt Tower/1.cbz", "Salt Tower/2.cbz", "Moss Kingdom/Ch 1/1.jpg", "Moss Kingdom/Ch 1/2.jpg", "Moss Kingdom/Ch 1/3.jpg", "Deep Line - 4.cbz")
        assertThat(shelf(root)).isEqualTo(mapOf("Deep Line" to listOf("Deep Line - 4.cbz"), "Moss Kingdom" to listOf("Ch 1"), "Salt Tower" to listOf("1.cbz", "2.cbz")))
    }

    @Test
    fun `loose files of several series are told apart by name`() {
        val root = folder("Downloads", "Salt Tower Ch 1.cbz", "Salt Tower Ch 2.cbz", "Moss Kingdom Ch 1.cbz")
        assertThat(shelf(root).keys).containsExactly("Salt Tower", "Moss Kingdom")
        val picked = findSeries(listOf(Item("Salt Tower Ch 2.cbz", ""), Item("salt tower ch 1.cbz", ""), Item("Moss Kingdom.cbz", ""), Item("a.pdf", "")))
        assertThat(picked.map { it.title }).containsExactly("Salt Tower", "Moss Kingdom")
        assertThat(picked[0].chapters.map { it.name.number }).containsExactly("1", "2").inOrder()
    }

    @Test
    fun `files with bare numbers belong to the folder they are in`() {
        assertThat(shelf(folder("Salt Tower", "001.cbz", "002.cbz")).keys).containsExactly("Salt Tower")
    }

    @Test
    fun `numbers that start again in each volume follow the volume`() {
        val root = folder("Salt Tower", "v2 c1.cbz", "v1 c2.cbz", "v1 c1.cbz")
        assertThat(shelf(root).values.single()).containsExactly("v1 c1.cbz", "v1 c2.cbz", "v2 c1.cbz").inOrder()
    }

    @Test
    fun `chapters without a volume come first next to a second season, and last when they are the newest`() {
        assertThat(shelf(folder("Salt Tower", "Season 2/1.cbz", "Season 2/2.cbz", "1.cbz", "2.cbz", "3.cbz")).values.single())
            .containsExactly("1.cbz", "2.cbz", "3.cbz", "1.cbz", "2.cbz").inOrder()
        assertThat(shelf(folder("Moss Kingdom", "v1 c1.cbz", "v1 c2.cbz", "v2 c1.cbz", "c9.cbz")).values.single())
            .containsExactly("v1 c1.cbz", "v1 c2.cbz", "v2 c1.cbz", "c9.cbz").inOrder()
        // Volume 1 was never here, and one chapter is there twice.
        assertThat(shelf(folder("Deep Line", "v2 c10.cbz", "v3 c11.cbz", "c11.cbz", "c12.cbz")).values.single())
            .containsExactly("v2 c10.cbz", "v3 c11.cbz", "c11.cbz", "c12.cbz").inOrder()
        assertThat(shelf(folder("Kite", "Season 2/1.cbz", "Season 2/5.cbz", "5.cbz", "6.cbz")).values.single())
            .containsExactly("5.cbz", "6.cbz", "1.cbz", "5.cbz").inOrder()
    }

    @Test
    fun `the group that translated a chapter is not the series`() {
        assertThat(shelf(folder("Comics", "Solo Climb/Flame Scans_Chapter 1.cbz", "Solo Climb/Other Group_Chapter 2.cbz", "Solo Climb/Flame Scans_Chapter 2.cbz")))
            .isEqualTo(mapOf("Solo Climb" to listOf("Flame Scans_Chapter 1.cbz", "Flame Scans_Chapter 2.cbz", "Other Group_Chapter 2.cbz")))
    }

    @Test
    fun `a folder inside a series doesn't tear its chapters apart`() {
        assertThat(shelf(folder("Salt Tower", "1 - Rain.cbz", "2 - Fog.cbz", "extras/notes.txt")).keys).containsExactly("Salt Tower")
    }

    @Test
    fun `volumes and seasons belong to the series above them`() {
        val root = folder("Comics", "Salt Tower/Volume 1/001.cbz", "Salt Tower/Volume 2/001.cbz", "Moss Kingdom/Volume 1/001.cbz", "Deep Line/Season 2/Chapter 7/1.jpg", "Deep Line/Season 2/Chapter 7/2.jpg", "Deep Line/Season 2/Chapter 7/3.jpg")
        val found = findSeries(root)
        assertThat(found.map { it.title }).containsExactly("Salt Tower", "Moss Kingdom", "Deep Line")
        assertThat(found.first { it.title == "Salt Tower" }.chapters.map { it.name.volume to it.name.number }).containsExactly("1" to "1", "2" to "1").inOrder()
        assertThat(found.first { it.title == "Deep Line" }.chapters.single().name.let { it.volume to it.number }).isEqualTo("2" to "7")
        assertThat(shelf(folder("Volume 1", "001.cbz")).keys).containsExactly("Volume 1")
        assertThat(shelf(folder("Comics", "86/001.cbz", "86/002.cbz")).keys).containsExactly("86")
    }

    @Test(timeout = 5000)
    fun `five thousand files in one folder take no time`() {
        val names = (1..5000).map { "Salt Tower - Chapter $it - The way up.cbz" }.toTypedArray()
        assertThat(findSeries(folder("Salt Tower", *names)).single().chapters).hasSize(5000)
    }

    @Test
    fun `nothing readable gives nothing`() {
        assertThat(findSeries(folder("Holiday", "a.txt", "b/c.pdf"))).isEmpty()
    }
}
