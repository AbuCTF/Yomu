package yomu.sources.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class OfficialPlaceTest {
    private fun place(url: String, kind: String? = "webplatform") = officialPlace(url, kind, "en")

    @Test
    fun `the right kind of link to a listed site is kept, under our own name for it`() {
        assertEquals(OfficialPlace("WEBTOON", "https://www.webtoons.com/en/-/-/list?title_no=1571", "en"), place("https://www.webtoons.com/en/-/-/list?title_no=1571"))
        assertEquals("Tapas", place("https://tapas.io/series/who-made-me-a-princess/info")?.name)
        assertEquals("Tappytoon", place("https://www.tappytoon.com/en/book/whoprincess")?.name)
        assertEquals("Lezhin", place("https://www.lezhinus.com/en/comic/killingstalking")?.name)
        assertEquals("Manta", place("https://manta.net/under-the-oak-tree")?.name)
        assertEquals("MANGA Plus", place("https://mangaplus.shueisha.co.jp/titles/100020")?.name)
        assertEquals("K MANGA", place("https://kmanga.kodansha.com/title/10001")?.name)
        assertEquals("BOOK WALKER", place("https://global.bookwalker.jp/series/1/", "retailer")?.name)
        assertEquals("Yen Press", place("https://yenpress.com/series/solo-leveling-comic", "publisher")?.name)
        assertEquals("WEBTOON", place("HTTPS://M.WEBTOONS.COM:443/en/")?.name)
    }

    @Test
    fun `other kinds are dropped even on a listed site`() {
        for (kind in listOf("piracy", "other", "info", "social", "news", "", "Webplatform ", null)) {
            assertNull(place("https://www.webtoons.com/en/", kind), "$kind")
        }
    }

    @Test
    fun `other sites are dropped whatever they are called`() {
        val hostile = listOf(
            "https://scans.example/solo-leveling",
            "https://webtoons.com.evil.example/en/",
            "https://evilwebtoons.com/",
            "https://www.webtoons.com@evil.example/en/",
            "https://www.webtoons.com:x@evil.example/en/",
            "https://evil.example/https://www.webtoons.com/",
            "https://evil.example#www.webtoons.com",
            "https://evil.example\\@www.webtoons.com/",
            // A Cyrillic "е".
            "https://www.w\u0435btoons.com/",
            "https://forums.tapas.io/t/free-chapters",
            "https://blog.naver.com/anyone",
        )
        hostile.forEach { assertNull(place(it), it) }
    }

    @Test
    fun `only plain https without a name, password or port`() {
        val odd = listOf(
            "http://www.webtoons.com/en/",
            "https://name@www.webtoons.com/en/",
            "https://name:secret@www.webtoons.com/en/",
            "https://www.webtoons.com:8443/en/",
            "javascript:alert(1)//www.webtoons.com",
            "intent://www.webtoons.com/#Intent;scheme=https;end",
            "//www.webtoons.com/en/",
            "www.webtoons.com",
            "",
        )
        odd.forEach { assertNull(place(it), it) }
    }

    @Test
    fun `the link shown is the link that was checked`() {
        assertEquals("https://www.webtoons.com/en/a%22b", place(" https:\\\\WWW.webtoons.com/en/x/../a\"b\n")?.url)
    }
}
