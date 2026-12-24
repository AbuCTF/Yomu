package yomu.sources.xml

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class XmlTest {
    private fun parse(text: String) = parseXml(text.encodeToByteArray())

    @Test
    fun `reads names, spaces, attributes and text`() {
        val feed = parse(
            """<?xml version="1.0"?><feed xmlns="http://www.w3.org/2005/Atom" xmlns:pse="http://vaemendis.net/opds-pse/ns">
            <title>  Home &amp; away </title><link href="/a" pse:count="12"/><link href="/b"/><content>One <b>two</b> three</content></feed>""",
        )
        assertEquals("feed", feed.name)
        assertEquals("http://www.w3.org/2005/Atom", feed.space)
        assertEquals("Home & away", feed.first("title")?.text)
        assertEquals("12", feed.all("link")[0].attribute("count"))
        assertNull(feed.all("link")[1].attribute("count"))
        assertEquals("One two three", feed.first("content")?.allText())
    }

    @Test
    fun `refuses document types in any encoding`() {
        val bomb = """<!DOCTYPE a [<!ENTITY b "bbbbbbbbbb"><!ENTITY c "&b;&b;&b;&b;">]><a>&c;</a>"""
        val file = """<!DOCTYPE a [<!ENTITY x SYSTEM "file:///etc/hostname">]><a>&x;</a>"""
        assertFailsWith<BadXml> { parseXml("<?xml version='1.0' encoding='Shift_JIS'?>$bomb".encodeToByteArray()) }
        for (text in listOf(bomb, file, bomb.lowercase())) {
            listOf(Charsets.UTF_8, Charsets.UTF_16LE, Charsets.UTF_16BE).forEach { charset ->
                assertFailsWith<BadXml>("$charset") { parseXml(text.toByteArray(charset)) }
                assertFailsWith<BadXml>("$charset") { parseXml("\uFEFF$text".toByteArray(charset)) }
            }
        }
        // An encoding named only to hide something is not believed.
        assertFailsWith<BadXml> { parse("<?xml version=\"1.0\" encoding=\"UTF-7\"?>+ADwAIQ-DOCTYPE a+AD4-<a/>") }
    }

    @Test
    fun `reads the encodings comic files come in`() {
        assertEquals("é한", parseXml("\uFEFF<a>é한</a>".toByteArray(Charsets.UTF_16LE)).text)
        assertEquals("é한", parseXml("\uFEFF<a>é한</a>".encodeToByteArray()).text)
        for ((name, text) in listOf("Shift_JIS" to "雨の街", "gb2312" to "雨中", "windows-1251" to "Дождь", "EUC-KR" to "비", "utf-16" to "é", "IBM037" to "é", "nonsense" to "é")) {
            val bytes = "<?xml version='1.0' encoding='$name'?><a>$text</a>".toByteArray(if (text == "é") Charsets.UTF_8 else charset(name))
            assertEquals(text, parseXml(bytes).text, name)
        }
        assertEquals("é", parseXml("<?xml version=\"1.0\" encoding=\"windows-1252\"?><a>é</a>".toByteArray(charset("windows-1252"))).text)
    }

    @Test
    fun `gives up on broken, endless and empty input`() {
        listOf("", "   ", "not xml", "<a>", "<a></b>", "<a/><b/>", "<a>&nope;</a>").forEach { assertFailsWith<BadXml>(it) { parse(it) } }
        assertFailsWith<BadXml> { parse("<a>".repeat(200) + "</a>".repeat(200)) }
        assertFailsWith<BadXml> { parse("<a>" + "<b/>".repeat(200_001) + "</a>") }
    }
}
