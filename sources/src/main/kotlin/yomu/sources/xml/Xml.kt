package yomu.sources.xml

import java.io.StringReader
import java.nio.charset.Charset
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/** One element. [name] is without its prefix, and [space] is the namespace address or "". */
internal class Node(val space: String, val name: String, private val attributes: Map<String, String>) {
    /** Text and elements as they follow each other. */
    private val parts = mutableListOf<Any>()

    val children: List<Node> get() = parts.filterIsInstance<Node>()

    /** Text directly inside this element, without the text of its children. */
    val text: String get() = parts.filterIsInstance<StringBuilder>().joinToString("").trim()

    /** By local name: `pse:count` is "count". */
    fun attribute(name: String): String? = attributes[name]

    fun all(name: String, space: String? = null): List<Node> = children.filter { it.name == name && (space == null || it.space == space) }
    fun first(name: String, space: String? = null): Node? = all(name, space).firstOrNull()

    /** The text of this element and everything in it, for descriptions written as HTML. */
    fun allText(): String = buildString { collect(this) }.replace(Regex("\\s+"), " ").trim()

    fun add(child: Node) { parts += child }

    fun add(text: CharArray, start: Int, length: Int) {
        val last = parts.lastOrNull() as? StringBuilder ?: StringBuilder().also { parts += it }
        last.append(text, start, length)
    }

    private fun collect(into: StringBuilder) {
        for (part in parts) if (part is Node) part.collect(into.append(' ')) else into.append(part)
        into.append(' ')
    }
}

internal class BadXml(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Reads XML from a server or a file nobody has checked. Document types are refused outright: they are how XML
 * reads files off the phone and blows up memory, and neither catalogs nor ComicInfo need them.
 *
 * Android's parser lacks the switches that turn those off, so the text is decoded and searched here first.
 */
internal fun parseXml(bytes: ByteArray): Node {
    val text = decode(bytes)
    if (text.contains("<!DOCTYPE", ignoreCase = true) || text.contains("<!ENTITY", ignoreCase = true)) throw BadXml("Refused a document type")
    val handler = Builder()
    try {
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        factory.newSAXParser().parse(InputSource(StringReader(text)), handler)
    } catch (e: SAXException) {
        throw BadXml("Not readable XML", e)
    }
    return handler.root ?: throw BadXml("Empty XML")
}

private fun decode(bytes: ByteArray): String {
    fun starts(vararg head: Int) = bytes.size >= head.size && head.indices.all { bytes[it].toInt() and 0xFF == head[it] }
    val charset = when {
        starts(0xFE, 0xFF) || starts(0x00, 0x3C) -> Charsets.UTF_16BE
        starts(0xFF, 0xFE) || starts(0x3C, 0x00) -> Charsets.UTF_16LE
        starts(0xEF, 0xBB, 0xBF) -> Charsets.UTF_8
        else -> {
            val head = String(bytes, 0, minOf(bytes.size, 200), Charsets.ISO_8859_1)
            val named = Regex("""^\s*<\?xml[^>]*encoding=["']([\w.-]+)["']""").find(head)?.groupValues?.get(1)
            // A name that cannot be right, like "utf-16" on text with one byte a letter, shows at once.
            named?.let { runCatching { Charset.forName(it) }.getOrNull() }
                ?.takeIf { String(bytes, 0, minOf(bytes.size, 200), it).trimStart().startsWith("<?xml") } ?: Charsets.UTF_8
        }
    }
    return String(bytes, charset).removePrefix("\uFEFF").trimStart()
}

private class Builder : DefaultHandler() {
    var root: Node? = null
    private val open = ArrayDeque<Node>()
    private var count = 0

    override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes) {
        if (open.size >= 100 || ++count > 200_000) throw SAXException("Too much XML")
        val name = localName?.ifEmpty { null } ?: qName.substringAfter(':')
        val named = (0 until attributes.length).associate { i ->
            (attributes.getLocalName(i)?.ifEmpty { null } ?: attributes.getQName(i).substringAfter(':')) to attributes.getValue(i)
        }
        val node = Node(uri.orEmpty(), name, named)
        open.lastOrNull()?.add(node)
        if (root == null) root = node
        open.addLast(node)
    }

    override fun characters(text: CharArray, start: Int, length: Int) {
        open.lastOrNull()?.add(text, start, length)
    }

    override fun endElement(uri: String?, localName: String?, qName: String) {
        open.removeLast()
    }

    override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))
}
