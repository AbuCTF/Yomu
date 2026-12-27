package yomu.comic

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

/**
 * Who made a picture, and what others may do with it.
 *
 * @property rights line to show with it, such as "Pepper&Carrot by David Revoy, CC BY 4.0"
 * @property license web page of the license
 * @property source web page that the picture belongs to
 */
data class Credit(
    val title: String,
    val makers: List<String> = emptyList(),
    val rights: String? = null,
    val license: String? = null,
    val source: String? = null,
)

private const val XMP_IN_JPEG = "http://ns.adobe.com/xap/1.0/\u0000"
private const val XMP_IN_PNG = "XML:com.adobe.xmp\u0000"
private const val XMP_IN_GIF = "XMP DataXMP"

/** What fits in one part of a JPEG, whose length has two bytes. */
private const val MOST_IN_JPEG = 65_535 - 2 - XMP_IN_JPEG.length

/**
 * [page] with [credit] written inside, where galleries, search engines and picture editors look for it (XMP). The picture itself stays as it is, to the last byte.
 * What a picture editor has written there stays too. A file that says already who made it comes back unchanged, and null means that this one has no place for such words
 * (AVIF), or is damaged.
 */
fun withCredit(page: ByteArray, credit: Credit): ByteArray? {
    if (checkPage(page) !is PageCheck.Whole) return null
    return when (imageType(page)) {
        ImageType.JPEG -> jpegWith(page, credit)
        ImageType.PNG -> pngWith(page, credit)
        ImageType.GIF -> gifWith(page, credit)
        ImageType.WEBP -> webpWith(page, credit)
        else -> null
    }
}

/** What to write into a file that has the words [old] so far. Null if they say already who made it. */
private fun words(old: String?, credit: Credit): ByteArray? {
    if (old != null && WHOSE.any { it in old }) return null
    val end = old?.lastIndexOf("</rdf:RDF>") ?: -1
    if (old == null || end < 0) return xmp(credit).toByteArray()
    // All parts have to be about the same thing, and say each thing once.
    val about = Regex("rdf:about=(\"[^\"]*\"|'[^']*')").find(old)?.groupValues?.get(1) ?: "\"\""
    return (old.substring(0, end) + description(credit, about) { it !in old } + old.substring(end)).toByteArray()
}

/** Whoever has written one of these has said who made it, or what others may do with it. */
private val WHOSE = listOf("dc:creator", "dc:rights", "xmpRights:Owner", "xmpRights:UsageTerms", "xmpRights:WebStatement", "cc:license", "cc:attribution")

internal fun xmp(credit: Credit): String = buildString {
    append("<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>")
    append("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">")
    append(description(credit, "\"\"") { true })
    append("</rdf:RDF></x:xmpmeta><?xpacket end=\"r\"?>")
}

/** Everything about [credit] whose name [isNew]. */
private fun description(credit: Credit, about: String, isNew: (String) -> Boolean) = buildString {
    append("<rdf:Description rdf:about=$about xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:xmpRights=\"http://ns.adobe.com/xap/1.0/rights/\" xmlns:cc=\"http://creativecommons.org/ns#\">")
    if (isNew("dc:title")) append("<dc:title>${inAnyLanguage(credit.title)}</dc:title>")
    if (credit.makers.isNotEmpty()) append("<dc:creator><rdf:Seq>${credit.makers.joinToString("") { "<rdf:li>${escaped(it)}</rdf:li>" }}</rdf:Seq></dc:creator>")
    credit.rights?.let { append("<dc:rights>${inAnyLanguage(it)}</dc:rights>") }
    if (isNew("dc:source")) credit.source?.let { append("<dc:source>${escaped(it)}</dc:source>") }
    credit.license?.let { append("<xmpRights:WebStatement>${escaped(it)}</xmpRights:WebStatement><cc:license rdf:resource=\"${escaped(it)}\"/>") }
    append("</rdf:Description>")
}

private fun inAnyLanguage(text: String) = "<rdf:Alt><rdf:li xml:lang=\"x-default\">${escaped(text)}</rdf:li></rdf:Alt>"

/** XML has no place for most control characters, not even as a number. */
private fun escaped(text: String) = buildString {
    for (c in text) when {
        c == '&' -> append("&amp;")
        c == '<' -> append("&lt;")
        c == '>' -> append("&gt;")
        c == '"' -> append("&quot;")
        c == '\n' || c == '\r' || c == '\t' -> append(' ')
        c < ' ' || c == '\uFFFE' || c == '\uFFFF' -> {}
        else -> append(c)
    }
}

/** After the parts that have to be the first ones, the one of JFIF and the one of the camera. */
private fun jpegWith(b: ByteArray, credit: Credit): ByteArray? {
    var place = 2
    var isStart = true
    var old: IntRange? = null
    var at = 2
    while (at + 4 <= b.size && b.at(at) == 0xFF) {
        val mark = b.at(at + 1)
        // What comes from here on is the picture.
        if (mark == 0xDA) break
        // Marks may have any number of these before them.
        if (mark == 0xFF) {
            at++
            continue
        }
        val next = at + 2 + ((b.at(at + 2) shl 8) or b.at(at + 3))
        if (mark == 0xE1 && old == null && b.says(at + 4, XMP_IN_JPEG)) old = at until minOf(next, b.size)
        at = next
        if (mark != 0xE0 && mark != 0xE1) isStart = false else if (isStart) place = at
    }
    val words = words(old?.let { b.text(it.first + 4 + XMP_IN_JPEG.length, it.last + 1) }, credit) ?: return b
    if (words.size > MOST_IN_JPEG) return null
    val length = 2 + XMP_IN_JPEG.length + words.size
    return b.with(old ?: (place until place), byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (length shr 8).toByte(), length.toByte()) + XMP_IN_JPEG.bytes() + words)
}

/** Right after the first part, which says how large it is. */
private fun pngWith(b: ByteArray, credit: Credit): ByteArray? {
    val first = 8 + 12 + b.be32(8)
    var place = first until first
    var old: String? = null
    var at = 8
    // Whatever is behind the end isn't part of the picture.
    while (at + 12 <= b.size && !b.says(at + 4, "IEND")) {
        val end = at + 12 + b.be32(at)
        if (old == null && b.says(at + 4, "iTXt$XMP_IN_PNG")) {
            val from = at + 8 + XMP_IN_PNG.length
            // Packed, nobody sees what it says without unpacking it.
            if (b.at(from) != 0) return null
            // Behind that come its language and its name in that language, each up to a zero.
            var text = from + 2
            repeat(2) { while (text < end && b.at(text++) != 0) Unit }
            old = b.text(text, end - 4)
            place = at until end
        }
        at = end
    }
    // Not packed, in no language, and with no translation of its name.
    val part = "iTXt$XMP_IN_PNG\u0000\u0000\u0000\u0000".bytes() + (words(old, credit) ?: return b)
    val crc = CRC32().apply { update(part) }.value.toInt()
    return b.with(place, int(part.size - 4) + part + int(crc))
}

/** Before the end. A GIF counts words in small pieces, and ones that are written in one go need a tail that leads whoever counts to their end. */
private fun gifWith(b: ByteArray, credit: Credit): ByteArray? {
    fun colors(flags: Int) = if (flags and 0x80 != 0) 3 shl ((flags and 7) + 1) else 0
    var old: IntRange? = null
    var at = 13 + colors(b.at(10))
    while (b.at(at) != 0x3B) {
        val start = at
        at += if (b.at(at) == 0x21) 2 else 11 + colors(b.at(at + 9))
        while (at < b.size && b.at(at) != 0) at += 1 + b.at(at)
        at++
        if (at >= b.size) return null
        if (old == null && b.at(start) == 0x21 && b.at(start + 1) == 0xFF && b.says(start + 3, XMP_IN_GIF)) old = start until at
    }
    // The old tail begins with a byte that no words can have.
    val words = words(old?.let { b.text(it.first + 3 + XMP_IN_GIF.length, it.last + 1).substringBefore('\u0001') }, credit) ?: return b
    val tail = byteArrayOf(1) + ByteArray(256) { (255 - it).toByte() } + byteArrayOf(0)
    val file = b.with(old ?: (at until at), byteArrayOf(0x21, 0xFF.toByte(), XMP_IN_GIF.length.toByte()) + XMP_IN_GIF.bytes() + words + tail)
    // The older kind has no words.
    "GIF89a".bytes().copyInto(file)
    return file
}

/** At the end, and with a first part that says so. The simplest files don't have that part yet. */
private fun webpWith(b: ByteArray, credit: Credit): ByteArray? {
    var hasFirst = false
    var alpha = 0
    var old: String? = null
    val out = ByteArrayOutputStream(b.size + 4096)
    var at = 12
    val end = minOf(b.size, 8 + b.le32(4))
    while (at + 8 <= end) {
        val length = b.le32(at + 4)
        val next = at + 8 + length + (length and 1)
        if (b.says(at, "VP8X")) hasFirst = true
        if (b.says(at, "VP8L")) alpha = b.at(at + 12) and 0x10
        if (b.says(at, "XMP ")) old = b.text(at + 8, at + 8 + length) else {
            out.write(b, at, minOf(next, end) - at)
            // The last part may have left out the byte that makes its length even.
            if (next > end) out.write(0)
        }
        at = next
    }
    out.write(webpPart("XMP ", words(old, credit) ?: return b))
    var parts = out.toByteArray()
    if (hasFirst) parts[8] = (parts[8].toInt() or 4).toByte()
    else {
        val size = imageSize(b) ?: return null
        val first = byteArrayOf((4 or alpha).toByte(), 0, 0, 0) + le(size.width - 1, 3) + le(size.height - 1, 3)
        parts = webpPart("VP8X", first) + parts
    }
    return "RIFF".bytes() + le(4 + parts.size, 4) + "WEBP".bytes() + parts
}

private fun webpPart(name: String, what: ByteArray) = name.bytes() + le(what.size, 4) + what + if (what.size % 2 == 1) byteArrayOf(0) else byteArrayOf()

private fun ByteArray.at(i: Int): Int = if (i < size) this[i].toInt() and 255 else 0
private fun ByteArray.be32(i: Int): Int = (at(i) shl 24) or (at(i + 1) shl 16) or (at(i + 2) shl 8) or at(i + 3)
private fun ByteArray.le32(i: Int): Int = at(i) or (at(i + 1) shl 8) or (at(i + 2) shl 16) or (at(i + 3) shl 24)
private fun ByteArray.says(i: Int, text: String) = size >= i + text.length && text.indices.all { at(i + it) == text[it].code }
private fun ByteArray.text(from: Int, to: Int) = String(this, from, maxOf(0, minOf(to, size) - from), Charsets.UTF_8)

/** With [more] in the place of what is [there]. */
private fun ByteArray.with(there: IntRange, more: ByteArray) = copyOfRange(0, there.first) + more + copyOfRange(there.last + 1, size)

private fun String.bytes() = toByteArray(Charsets.ISO_8859_1)
private fun int(n: Int) = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
private fun le(n: Int, bytes: Int) = ByteArray(bytes) { (n shr (8 * it)).toByte() }
