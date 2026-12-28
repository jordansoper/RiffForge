package com.riffforge.storage

import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

/** Reads an Apple property list, binary or XML: maps, lists, text, numbers (Long or Double) and flags. Dates and data are left out. Null if it is neither. */
fun readPlist(data: ByteArray): Any? = runCatching { if (data.size > 40 && String(data, 0, 6, Charsets.ISO_8859_1) == "bplist") Binary(data).root() else xml(data) }.getOrNull()

private const val Deepest = 32
private const val MostValues = 200_000

private class Binary(val d: ByteArray) {
    private val tail = d.size - 32
    private val offsetSize = d[tail + 6].toInt(); private val refSize = d[tail + 7].toInt()
    private val table = int(tail + 24, 8).toInt()
    private var read = 0

    private fun int(at: Int, n: Int): Long { var v = 0L; for (i in 0 until n) v = (v shl 8) or (d[at + i].toLong() and 0xFF); return v }
    init { require(offsetSize in 1..8 && refSize in 1..8) }
    fun root() = value(int(tail + 16, 8).toInt(), 0)

    private fun value(index: Int, depth: Int): Any? {
        // A list may hold itself, or the same thing over and over.
        require(depth < Deepest && ++read < MostValues)
        var at = int(table + index * offsetSize, offsetSize).toInt()
        val mark = d[at++].toInt() and 0xFF; val kind = mark shr 4; var n = mark and 0x0F
        if (kind >= 4 && n == 15) { val size = 1 shl (d[at++].toInt() and 0x0F); n = int(at, size).toInt(); at += size }
        require(n in 0..d.size)
        fun ref(i: Int) = int(at + i * refSize, refSize).toInt()
        return when (kind) {
            0 -> when (n) { 8 -> false; 9 -> true; else -> null }
            1 -> int(at, 1 shl n)
            2 -> if (n == 2) Float.fromBits(int(at, 4).toInt()).toDouble() else Double.fromBits(int(at, 8))
            5 -> String(d, at, n, Charsets.US_ASCII)
            6 -> String(d, at, n * 2, Charsets.UTF_16BE)
            10, 11, 12 -> List(n) { value(ref(it), depth + 1) }
            13 -> (0 until n).associate { value(ref(it), depth + 1).toString() to value(ref(n + it), depth + 1) }
            else -> null
        }
    }
}

private fun xml(data: ByteArray): Any? {
    // The document type names a file at Apple, which is not to be fetched.
    val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder().apply { setEntityResolver { _, _ -> InputSource(StringReader("")) }; setErrorHandler(null) }
    fun Element.inside() = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }
    fun value(e: Element): Any? = when (e.tagName) {
        "dict" -> e.inside().chunked(2).filter { it.size == 2 }.associate { (k, v) -> k.textContent to value(v) }
        "array" -> e.inside().map(::value)
        "string" -> e.textContent
        "integer" -> e.textContent.trim().toLongOrNull()
        "real" -> e.textContent.trim().toDoubleOrNull()
        "true" -> true
        "false" -> false
        else -> null
    }
    return builder.parse(data.inputStream()).documentElement.inside().firstOrNull()?.let(::value)
}
