package yomu.sources.cbz

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import yomu.source.Layout

class ComicInfoTest {
    private fun parse(body: String) = ComicInfo.parse("""<?xml version="1.0" encoding="utf-8"?>$body""".encodeToByteArray())

    @Test fun `reads what the label says`() {
        val info = parse(
            """<ComicInfo xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
              <Title>Rain &amp; Tin</Title><Series>Lantern Street</Series><Number>10.10</Number><Volume>2</Volume>
              <Summary>A walk home.</Summary><Year>2025</Year><Month>3</Month><Day>9</Day>
              <Writer>Ana Bell, Bo Carr</Writer><Penciller>Bo Carr</Penciller><Colorist> Cy Dunn </Colorist>
              <Web>https://example.com/a https://example.com/b</Web><LanguageISO>pt-BR</LanguageISO>
              <Manga>YesAndRightToLeft</Manga><PageCount>24</PageCount><Pages><Page Image="0"/></Pages></ComicInfo>""",
        )
        assertEquals(
            ComicInfo(
                title = "Rain & Tin", series = "Lantern Street", number = "10.10", volume = "2", summary = "A walk home.",
                authors = listOf("Ana Bell", "Bo Carr", "Cy Dunn"), language = "pt-BR", layout = Layout.RIGHT_TO_LEFT,
                web = "https://example.com/a", published = Instant.parse("2025-03-09T00:00:00Z"), pageCount = 24,
            ),
            info,
        )
    }

    @Test fun `empty and unfilled fields stay empty`() =
        assertEquals(ComicInfo(), parse("<ComicInfo><Title/><Number> </Number><Volume>-1</Volume><Year>-1</Year><Manga>Yes</Manga><PageCount>0</PageCount><Web>javascript:alert(1)</Web></ComicInfo>"))

    @Test fun `a year alone is enough and nonsense dates are dropped`() {
        assertEquals(Instant.parse("2024-01-01T00:00:00Z"), parse("<ComicInfo><Year>2024</Year></ComicInfo>")?.published)
        assertNull(parse("<ComicInfo><Year>2024</Year><Month>14</Month></ComicInfo>")?.published)
    }

    @Test fun `reads labels saved as UTF-16`() =
        assertEquals("Zoë", ComicInfo.parse("\uFEFF<?xml version=\"1.0\" encoding=\"utf-16\"?><ComicInfo><Title>Zoë</Title></ComicInfo>".toByteArray(Charsets.UTF_16LE))?.title)

    @Test fun `refuses labels that reach for other files, and labels that are not labels`() {
        assertNull(parse("""<!DOCTYPE ComicInfo [<!ENTITY x SYSTEM "file:///etc/passwd">]><ComicInfo><Title>&x;</Title></ComicInfo>"""))
        assertNull(parse("<ComicInfo><Title>cut off"))
        assertNull(parse("<Other/>"))
        assertNull(ComicInfo.parse(ByteArray(0)))
    }
}
