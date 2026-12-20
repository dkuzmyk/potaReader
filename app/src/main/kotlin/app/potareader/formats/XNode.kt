package app.potareader.formats

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.InputStream
import javax.xml.parsers.SAXParser
import javax.xml.parsers.SAXParserFactory

/**
 * A minimal XML element tree keyed by local names (namespace prefixes are dropped).
 * Built with SAX so it works the same on Android and in JVM unit tests.
 */
class XNode(val name: String, val attrs: Map<String, String>) {
    val children = ArrayList<Any>(2) // XNode or String

    fun attr(local: String): String? = attrs[local]

    fun child(name: String): XNode? {
        for (c in children) if (c is XNode && c.name == name) return c
        return null
    }

    fun elements(): Sequence<XNode> = children.asSequence().filterIsInstance<XNode>()
    fun elements(name: String): Sequence<XNode> = elements().filter { it.name == name }

    /** First descendant (depth-first) with this name. */
    fun find(name: String): XNode? {
        for (c in children) {
            if (c is XNode) {
                if (c.name == name) return c
                c.find(name)?.let { return it }
            }
        }
        return null
    }

    fun findAll(name: String, out: MutableList<XNode> = ArrayList()): MutableList<XNode> {
        for (c in children) {
            if (c is XNode) {
                if (c.name == name) out.add(c)
                c.findAll(name, out)
            }
        }
        return out
    }

    /** All descendant text, concatenated. */
    fun text(): String {
        val sb = StringBuilder()
        appendText(sb)
        return sb.toString()
    }

    private fun appendText(sb: StringBuilder) {
        for (c in children) if (c is String) sb.append(c) else (c as XNode).appendText(sb)
    }

    companion object {
        const val REL_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

        fun parse(input: InputStream): XNode {
            val handler = TreeHandler()
            newParser().parse(InputSource(input), handler)
            return handler.root ?: XNode("", emptyMap())
        }

        fun newParser(): SAXParser {
            val f = SAXParserFactory.newInstance()
            f.isNamespaceAware = true
            for (feature in listOf(
                "http://xml.org/sax/features/external-general-entities",
                "http://xml.org/sax/features/external-parameter-entities",
            )) {
                try { f.setFeature(feature, false) } catch (_: Exception) {}
            }
            try { f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) } catch (_: Exception) {}
            return f.newSAXParser()
        }

        fun localName(localName: String?, qName: String?): String =
            if (!localName.isNullOrEmpty()) localName else qName.orEmpty().substringAfter(':')

        fun attrMap(a: Attributes): Map<String, String> {
            if (a.length == 0) return emptyMap()
            val m = HashMap<String, String>(a.length * 2)
            for (i in 0 until a.length) {
                val qn = a.getQName(i).orEmpty()
                if (qn == "xmlns" || qn.startsWith("xmlns:")) continue
                val local = localName(a.getLocalName(i), qn)
                if (a.getURI(i) == REL_NS) {
                    // r:id and id can sit on the same element (e.g. <p:sldId id r:id>): keep both.
                    m["r:$local"] = a.getValue(i)
                    if (!m.containsKey(local)) m[local] = a.getValue(i)
                } else {
                    m[local] = a.getValue(i)
                }
            }
            return m
        }
    }

    private class TreeHandler : DefaultHandler() {
        var root: XNode? = null
        private val stack = ArrayList<XNode>()
        private val text = StringBuilder()

        private fun flushText() {
            if (text.isEmpty()) return
            val parent = stack.lastOrNull()
            if (parent != null) {
                // Drop indentation-only whitespace (contains a newline); keep meaningful spaces.
                val s = text.toString()
                if (!(s.isBlank() && s.indexOf('\n') >= 0)) parent.children.add(s)
            }
            text.setLength(0)
        }

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            flushText()
            val node = XNode(XNode.localName(localName, qName), attrMap(attributes))
            val parent = stack.lastOrNull()
            if (parent == null) root = node else parent.children.add(node)
            stack.add(node)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            flushText()
            if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            text.append(ch, start, length)
        }
    }
}
