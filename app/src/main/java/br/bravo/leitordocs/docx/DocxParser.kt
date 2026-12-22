package br.bravo.leitordocs.docx

import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.util.zip.ZipFile

/** Blocos de um documento já pronto para a tela. */
sealed class Block {
    /** [align]: 0 esquerda, 1 centro, 2 direita. [indent] em pontos. [heading]: 0 normal, 1..3 título. */
    class Para(val text: CharSequence, val align: Int, val indent: Float, val heading: Int,
               /** ordem do w:p no document.xml (-1 = não editável: tabela, imagem, caixa de texto) */
               val pIdx: Int = -1, val raw: CharSequence? = null, val label: String? = null) : Block()
    class Img(val path: String) : Block()
    class Table(val rows: List<List<CharSequence>>) : Block()
}

/** Nome local do elemento ("w:p" -> "p"), sem depender do prefixo. */
internal fun XmlPullParser.local(): String = name.substringAfter(':')
internal fun XmlPullParser.attr(local: String): String? {
    for (i in 0 until attributeCount) if (getAttributeName(i).substringAfter(':') == local) return getAttributeValue(i)
    return null
}
internal fun ZipFile.xml(path: String): XmlPullParser? {
    val e = getEntry(path) ?: return null
    return Xml.newPullParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        setInput(getInputStream(e), null)
    }
}

/**
 * Leitura leve de .docx: abre o zip e percorre word/document.xml com XmlPullParser (sem Apache POI).
 * Mantém parágrafos, negrito/itálico/sublinhado/tachado, tamanho e cor de fonte, realce, títulos, listas
 * (com numeração), alinhamento, recuo, tabelas e imagens. Cabeçalho/rodapé, notas, caixas de texto
 * posicionadas e paginação ficam de fora.
 */
class DocxParser(private val zip: ZipFile) {
    private class Style(val heading: Int, val basedOn: String?, val numId: String?, val ilvl: Int)
    private class Lvl(val fmt: String, val text: String, val start: Int)

    private val rels = HashMap<String, String>()
    private val styles = HashMap<String, Style>()
    private val numToAbs = HashMap<String, String>()
    private val absLvls = HashMap<String, HashMap<Int, Lvl>>()
    private val counters = HashMap<String, IntArray>()

    fun parse(): List<Block> {
        readRels(); readStyles(); readNumbering()
        val p = zip.xml("word/document.xml") ?: error("documento sem word/document.xml")
        return Walker(p).run()
    }

    private fun readRels() {
        val p = zip.xml("word/_rels/document.xml.rels") ?: return
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG && p.local() == "Relationship") {
                val id = p.attr("Id") ?: continue; val t = p.attr("Target") ?: continue
                rels[id] = when {
                    t.startsWith("/") -> t.removePrefix("/")
                    t.startsWith("../") -> t.removePrefix("../")
                    else -> "word/$t"
                }
            }
        }
    }

    private fun readStyles() {
        val p = zip.xml("word/styles.xml") ?: return
        var id: String? = null; var name = ""; var outline = -1; var based: String? = null; var numId: String? = null; var ilvl = 0
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG) when (p.local()) {
                "style" -> { id = if (p.attr("type") == "paragraph") p.attr("styleId") else null; name = ""; outline = -1; based = null; numId = null; ilvl = 0 }
                "name" -> if (id != null) name = p.attr("val") ?: ""
                "basedOn" -> if (id != null) based = p.attr("val")
                "outlineLvl" -> if (id != null) outline = p.attr("val")?.toIntOrNull() ?: -1
                "numId" -> if (id != null) numId = p.attr("val")
                "ilvl" -> if (id != null) ilvl = p.attr("val")?.toIntOrNull() ?: 0
            } else if (p.eventType == XmlPullParser.END_TAG && p.local() == "style" && id != null) {
                val n = name.lowercase()
                val h = when {
                    n == "title" -> 1
                    n.startsWith("heading ") -> n.removePrefix("heading ").trim().toIntOrNull() ?: 0
                    outline in 0..8 -> outline + 1
                    else -> 0
                }
                styles[id!!] = Style(h, based, numId, ilvl); id = null
            }
        }
    }

    private fun styleHeading(id: String?): Int {
        var s = id; var guard = 0
        while (s != null && guard++ < 10) { val st = styles[s] ?: return 0; if (st.heading > 0) return st.heading; s = st.basedOn }
        return 0
    }

    private fun readNumbering() {
        val p = zip.xml("word/numbering.xml") ?: return
        var abs: String? = null; var num: String? = null; var lvl = -1; var fmt = "bullet"; var text = ""; var start = 1
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG) when (p.local()) {
                "abstractNum" -> abs = p.attr("abstractNumId")
                "lvl" -> { lvl = p.attr("ilvl")?.toIntOrNull() ?: 0; fmt = "bullet"; text = ""; start = 1 }
                "numFmt" -> if (lvl >= 0) fmt = p.attr("val") ?: "bullet"
                "lvlText" -> if (lvl >= 0) text = p.attr("val") ?: ""
                "start" -> if (lvl >= 0) start = p.attr("val")?.toIntOrNull() ?: 1
                "num" -> num = p.attr("numId")
                "abstractNumId" -> if (num != null) p.attr("val")?.let { numToAbs[num!!] = it }
            } else if (p.eventType == XmlPullParser.END_TAG) when (p.local()) {
                "lvl" -> { if (abs != null && lvl >= 0) absLvls.getOrPut(abs!!) { HashMap() }[lvl] = Lvl(fmt, text, start); lvl = -1 }
                "abstractNum" -> abs = null
                "num" -> num = null
            }
        }
    }

    private fun listLabel(numId: String, ilvl: Int): String? {
        if (numId == "0") return null
        val lvls = absLvls[numToAbs[numId]]
        val lvl = lvls?.get(ilvl) ?: return "•"
        if (lvl.fmt == "bullet") return if (ilvl % 2 == 0) "•" else "◦"
        if (lvl.fmt == "none") return null
        val c = counters.getOrPut(numId) { IntArray(9) { -1 } }
        c[ilvl] = if (c[ilvl] < 0) lvl.start else c[ilvl] + 1
        for (k in ilvl + 1 until 9) c[k] = -1
        var t = lvl.text.ifEmpty { "%${ilvl + 1}." }
        for (k in 0..ilvl) {
            val l = lvls[k] ?: continue
            val v = if (c[k] < 0) l.start else c[k]
            t = t.replace("%${k + 1}", fmtNum(v, l.fmt))
        }
        return t
    }

    private fun fmtNum(n: Int, fmt: String): String = when (fmt) {
        "lowerLetter" -> letters(n).lowercase()
        "upperLetter" -> letters(n)
        "lowerRoman" -> roman(n).lowercase()
        "upperRoman" -> roman(n)
        else -> n.toString()
    }
    private fun letters(n: Int): String { var x = n; val sb = StringBuilder(); while (x > 0) { x--; sb.insert(0, 'A' + x % 26); x /= 26 }; return sb.toString() }
    private fun roman(n: Int): String {
        val v = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val s = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        var x = n; val sb = StringBuilder(); for (i in v.indices) while (x >= v[i]) { sb.append(s[i]); x -= v[i] }; return sb.toString()
    }

    private inner class Walker(val p: XmlPullParser) {
        val out = ArrayList<Block>()
        // tabelas (pilha para tabelas aninhadas: as internas viram texto da célula)
        inner class Tbl { val rows = ArrayList<ArrayList<CharSequence>>(); var row: ArrayList<CharSequence>? = null; var cell: SpannableStringBuilder? = null }
        val tables = ArrayList<Tbl>()

        var sb: SpannableStringBuilder? = null
        var pDepth = 0
        var pStyle: String? = null; var jc = 0; var numId: String? = null; var ilvl = 0; var indLeft = 0f
        var inPPr = false; var inRun = false; var inRPr = false; var inT = false; var skip = 0
        var runStart = 0
        var bold = false; var italic = false; var under = false; var strike = false
        var size = 0; var color = 0; var hl = 0
        var emptyStreak = 0
        var mp = ""
        var pOrdinal = -1; var curP = -1; var pHasImage = false; var pNested = false

        fun norm(name: String): String = if (mp.isNotEmpty() && name.startsWith(mp)) name.substring(mp.length) else if (mp.isEmpty()) name.substringAfter(':') else name

        fun run(): List<Block> {
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> { if (pOrdinal == -1 && mp.isEmpty() && p.name.contains(':') && p.depth == 1) mp = p.name.substringBefore(':') + ":"; start(norm(p.name)) }
                    XmlPullParser.END_TAG -> end(norm(p.name))
                    XmlPullParser.TEXT -> if (inT && skip == 0) sb?.append(p.text)
                }
                ev = p.next()
            }
            return out
        }

        fun start(n: String) {
            if (skip > 0) { if (n.endsWith("Fallback")) skip++; return }
            if (n.endsWith("Fallback")) { skip = 1; return }
            if (n.endsWith(":blip")) { p.attr("embed")?.let { image(it) }; return }
            if (n.endsWith(":imagedata")) { p.attr("id")?.let { image(it) }; return }
            when (n) {
                "tbl" -> tables.add(Tbl())
                "tr" -> tables.lastOrNull()?.row = ArrayList()
                "tc" -> tables.lastOrNull()?.cell = SpannableStringBuilder()
                "p" -> {
                    pDepth++; pOrdinal++
                    if (pDepth == 1) { sb = SpannableStringBuilder(); pStyle = null; jc = 0; numId = null; ilvl = 0; indLeft = 0f; curP = pOrdinal; pHasImage = false; pNested = false }
                    else { sb?.append('\n'); pNested = true }
                }
                "pPr" -> inPPr = true
                "pStyle" -> if (inPPr && pDepth == 1) pStyle = p.attr("val")
                "jc" -> if (inPPr && pDepth == 1) jc = when (p.attr("val")) { "center" -> 1; "right", "end" -> 2; else -> 0 }
                "numId" -> if (inPPr && pDepth == 1) numId = p.attr("val")
                "ilvl" -> if (inPPr && pDepth == 1) ilvl = p.attr("val")?.toIntOrNull() ?: 0
                "ind" -> if (inPPr && pDepth == 1) indLeft = ((p.attr("left") ?: p.attr("start"))?.toFloatOrNull() ?: 0f) / 20f
                "r" -> { inRun = true; runStart = sb?.length ?: 0; bold = false; italic = false; under = false; strike = false; size = 0; color = 0; hl = 0 }
                "rPr" -> inRPr = true
                "b" -> if (inRPr && !inPPr) bold = on()
                "i" -> if (inRPr && !inPPr) italic = on()
                "u" -> if (inRPr && !inPPr) under = p.attr("val") != "none"
                "strike", "dstrike" -> if (inRPr && !inPPr) strike = on()
                "sz" -> if (inRPr && !inPPr) size = p.attr("val")?.toIntOrNull() ?: 0
                "color" -> if (inRPr && !inPPr) color = parseColor(p.attr("val"))
                "highlight" -> if (inRPr && !inPPr) hl = highlight(p.attr("val"))
                "t" -> inT = inRun
                "tab" -> if (inRun && !inPPr) sb?.append('\t')
                "br", "cr" -> if (inRun) sb?.append('\n')
                "noBreakHyphen" -> if (inRun) sb?.append('-')
            }
        }

        fun on(): Boolean { val v = p.attr("val"); return v == null || (v != "0" && v != "false" && v != "off") }

        fun end(n: String) {
            if (skip > 0) { if (n.endsWith("Fallback")) skip--; return }
            when (n) {
                "t" -> inT = false
                "rPr" -> inRPr = false
                "pPr" -> inPPr = false
                "r" -> { inRun = false; applyRun() }
                "p" -> { pDepth--; if (pDepth == 0) endPara() }
                "tc" -> tables.lastOrNull()?.let { t -> t.cell?.let { t.row?.add(trimEnd(it)) }; t.cell = null }
                "tr" -> tables.lastOrNull()?.let { t -> t.row?.let { if (it.isNotEmpty()) t.rows.add(it) }; t.row = null }
                "tbl" -> {
                    val t = tables.removeAt(tables.size - 1)
                    val parent = tables.lastOrNull()
                    if (parent?.cell != null) {
                        t.rows.forEach { r -> r.forEachIndexed { i, c -> if (i > 0) parent.cell!!.append(" | "); parent.cell!!.append(c) }; parent.cell!!.append('\n') }
                    } else if (t.rows.isNotEmpty()) { out.add(Block.Table(t.rows)); emptyStreak = 0 }
                }
            }
        }

        fun applyRun() {
            val s = sb ?: return
            val a = runStart; val b = s.length
            if (b <= a) return
            fun span(o: Any) = s.setSpan(o, a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (bold && italic) span(StyleSpan(Typeface.BOLD_ITALIC)) else if (bold) span(StyleSpan(Typeface.BOLD)) else if (italic) span(StyleSpan(Typeface.ITALIC))
            if (under) span(UnderlineSpan())
            if (strike) span(StrikethroughSpan())
            if (size > 0 && size != 22 && size != 24) span(RelativeSizeSpan((size / 22f).coerceIn(0.6f, 2.6f)))
            if (color != 0) span(ForegroundColorSpan(color))
            if (hl != 0) span(BackgroundColorSpan(hl))
        }

        fun image(id: String) {
            val path = rels[id] ?: return
            pHasImage = true
            if (tables.isNotEmpty()) { tables.last().cell?.append("[imagem]"); return }
            flushText(false)
            out.add(Block.Img(path)); emptyStreak = 0
            runStart = 0
        }

        /** Emite o texto acumulado como parágrafo (usado no fim do parágrafo e antes de uma imagem). */
        fun flushText(final: Boolean) {
            val s = sb ?: return
            val heading = styleHeading(pStyle)
            val st = pStyle?.let { styles[it] }
            val nId = numId ?: st?.numId
            val lv = if (numId != null) ilvl else st?.ilvl ?: ilvl
            val editable = final && !pHasImage && !pNested && tables.isEmpty()
            val raw = if (editable) SpannableStringBuilder(s).also { trimEnd(it) } else null
            var label: String? = null
            if (final && nId != null && s.isNotEmpty()) listLabel(nId, lv)?.let { label = "$it\u2002"; s.insert(0, label) }
            if (heading > 0 && s.isNotEmpty()) {
                s.setSpan(StyleSpan(Typeface.BOLD), 0, s.length, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
                s.setSpan(RelativeSizeSpan(when (heading) { 1 -> 1.55f; 2 -> 1.3f; 3 -> 1.15f; else -> 1.05f }), 0, s.length, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
            }
            val indent = indLeft + if (nId != null) lv * 18f else 0f
            val text = trimEnd(s)
            if (tables.isNotEmpty()) {
                tables.last().cell?.let { c -> if (c.isNotEmpty()) c.append('\n'); c.append(text) }
            } else if (text.isEmpty()) {
                if (final && ++emptyStreak <= 1) out.add(Block.Para("", jc, 0f, 0, if (editable) curP else -1, raw, null))
            } else {
                emptyStreak = 0
                out.add(Block.Para(text, jc, indent, heading, if (editable) curP else -1, raw, label))
            }
            sb = if (final) null else SpannableStringBuilder()
        }

        fun endPara() = flushText(true)
    }

    private fun trimEnd(s: SpannableStringBuilder): SpannableStringBuilder {
        var e = s.length; while (e > 0 && (s[e - 1] == '\n' || s[e - 1] == ' ')) e--
        if (e < s.length) s.delete(e, s.length)
        return s
    }

    private fun parseColor(v: String?): Int {
        if (v == null || v == "auto" || v.length != 6) return 0
        val c = v.toIntOrNull(16) ?: return 0
        if (c == 0) return 0
        return Color.rgb(c shr 16 and 255, c shr 8 and 255, c and 255)
    }

    private fun highlight(v: String?): Int = when (v) {
        "yellow" -> 0xFFFFFF00.toInt(); "green" -> 0xFF00FF00.toInt(); "cyan" -> 0xFF00FFFF.toInt()
        "magenta" -> 0xFFFF00FF.toInt(); "red" -> 0xFFFF6060.toInt(); "lightGray" -> 0xFFD3D3D3.toInt()
        "darkYellow" -> 0xFFBDB76B.toInt(); "blue" -> 0xFF8080FF.toInt()
        else -> 0
    }
}
