package yomu.comic

/** What a ComicInfo.xml says. Many programs put one into a CBZ. */
data class ComicInfo(
    val series: String? = null,
    val number: String? = null,
    val volume: String? = null,
    val title: String? = null,
    val rightToLeft: Boolean = false,
    val strip: Boolean = false,
)

const val COMIC_INFO = "ComicInfo.xml"

/** Takes the few fields that Yomu uses. Not an XML parser, so nothing in the file can reach out of it. */
fun readComicInfo(text: String): ComicInfo {
    // The fields stand at the start. Only a list of the pages follows, or something that shouldn't be there.
    val xml = text.take(65_536)
    fun field(name: String): String? =
        Regex("""<$name(?:\s[^<>]*)?>([^<]*)</$name\s*>""").find(xml)?.groupValues?.get(1)?.let(::unescape)?.trim()?.ifEmpty { null }
    val format = field("Format")?.lowercase().orEmpty()
    val tags = (field("Genre").orEmpty() + "," + field("Tags").orEmpty()).lowercase().split(',').map { it.trim() }
    return ComicInfo(
        series = field("Series"),
        number = field("Number")?.takeIf(PLAIN_NUMBER::matches)?.let(::numberLabel),
        volume = field("Volume")?.takeIf(PLAIN_NUMBER::matches)?.let(::numberLabel),
        title = field("Title"),
        rightToLeft = field("Manga").equals("YesAndRightToLeft", ignoreCase = true),
        strip = "webtoon" in format || tags.any { it == "webtoon" || it == "long strip" || it == "webtoons" },
    )
}

private val PLAIN_NUMBER = Regex("""\d{1,5}(\.\d{1,3})?""")
private val ENTITY = Regex("""&(#x[0-9a-fA-F]{1,6}|#\d{1,7}|\w+);""")

private fun unescape(text: String): String = ENTITY.replace(text) { m ->
    val name = m.groupValues[1]
    when {
        name.startsWith("#") -> {
            val code = if (name[1] == 'x') name.drop(2).toInt(16) else name.drop(1).toInt()
            if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else m.value
        }
        else -> when (name) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            else -> m.value
        }
    }
}
