package br.bravo.leitordocs.docx

import android.graphics.Typeface
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Grava parágrafos editados de volta no .docx. Só os parágrafos tocados são reescritos: mantém o
 * estilo do parágrafo (pPr) e a fonte do 1º trecho; negrito/itálico/sublinhado/tachado/cor/tamanho
 * vêm do texto editado. Cada linha do editor vira um parágrafo (texto vazio apaga o parágrafo).
 */
object DocxEditor {
    private val rprOrder = listOf("rStyle", "rFonts", "b", "bCs", "i", "iCs", "caps", "smallCaps", "strike", "dstrike", "outline", "shadow",
        "emboss", "imprint", "noProof", "snapToGrid", "vanish", "webHidden", "color", "spacing", "w", "kern", "position", "sz", "szCs",
        "highlight", "u", "effect", "bdr", "shd", "fitText", "vertAlign", "rtl", "cs", "em", "lang", "eastAsianLayout", "specVanish", "oMath")
    private val controlled = setOf("b", "bCs", "i", "iCs", "u", "strike", "dstrike", "color", "sz", "szCs")

    fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .filter { it == '\t' || it >= ' ' }

    /** Texto com spans → sequência de w:r (prefixo [w] = "w:"). [baseRpr] = filhos do rPr a manter (fontes etc.). */
    fun runs(text: CharSequence, w: String, baseRpr: List<Pair<String, String>>): String {
        if (text.isEmpty()) return ""
        val sp = text as? Spanned
        val cuts = sortedSetOf(0, text.length)
        sp?.getSpans(0, text.length, Any::class.java)?.forEach { cuts.add(sp.getSpanStart(it).coerceIn(0, text.length)); cuts.add(sp.getSpanEnd(it).coerceIn(0, text.length)) }
        val pts = cuts.toList(); val out = StringBuilder()
        for (k in 0 until pts.size - 1) {
            val a = pts[k]; val b = pts[k + 1]; if (b <= a) continue
            var bold = false; var italic = false; var under = false; var strike = false; var color = 0; var size = 0f
            sp?.getSpans(a, b, Any::class.java)?.forEach { o ->
                if (sp.getSpanStart(o) > a || sp.getSpanEnd(o) < b) return@forEach
                when (o) {
                    is StyleSpan -> { if (o.style and Typeface.BOLD != 0) bold = true; if (o.style and Typeface.ITALIC != 0) italic = true }
                    is UnderlineSpan -> under = true
                    is StrikethroughSpan -> strike = true
                    is ForegroundColorSpan -> color = o.foregroundColor
                    is RelativeSizeSpan -> size = o.sizeChange
                }
            }
            val props = ArrayList(baseRpr)
            if (bold) props.add("b" to "<${w}b/>")
            if (italic) props.add("i" to "<${w}i/>")
            if (strike) props.add("strike" to "<${w}strike/>")
            if (color != 0) props.add("color" to "<${w}color ${w}val=\"%06X\"/>".format(color and 0xFFFFFF))
            if (size > 0f) { val hp = (size * 22).toInt().coerceIn(8, 144); props.add("sz" to "<${w}sz ${w}val=\"$hp\"/>"); props.add("szCs" to "<${w}szCs ${w}val=\"$hp\"/>") }
            if (under) props.add("u" to "<${w}u ${w}val=\"single\"/>")
            props.sortBy { rprOrder.indexOf(it.first).let { i -> if (i < 0) 999 else i } }
            val rpr = if (props.isEmpty()) "" else "<${w}rPr>" + props.joinToString("") { it.second } + "</${w}rPr>"
            val seg = text.subSequence(a, b).toString().split('\t')
            out.append("<${w}r>").append(rpr)
            seg.forEachIndexed { i, part ->
                if (i > 0) out.append("<${w}tab/>")
                if (part.isNotEmpty()) out.append("<${w}t xml:space=\"preserve\">").append(esc(part)).append("</${w}t>")
            }
            out.append("</${w}r>")
        }
        return out.toString()
    }

    private fun splitLines(t: CharSequence): List<CharSequence> {
        val res = ArrayList<CharSequence>(); var st = 0
        for (i in t.indices) if (t[i] == '\n') { res.add(t.subSequence(st, i)); st = i + 1 }
        res.add(t.subSequence(st, t.length)); return res
    }

    /** Aplica as edições (pIdx → novo texto) no XML original do documento. */
    fun patch(xml: String, edits: Map<Int, CharSequence>): String {
        val w = Regex("<(\\w+:)?document[\\s>]").find(xml)?.groupValues?.get(1) ?: "w:"
        val tok = Regex("<${Regex.escape(w)}p(?=[\\s>/])[^>]*?(/?)>|</${Regex.escape(w)}p>")
        // localiza cada w:p (início, fim) em ordem de abertura
        val spans = ArrayList<IntArray>(); val stack = ArrayList<Int>()
        for (m in tok.findAll(xml)) {
            if (m.value.startsWith("</")) { val idx = stack.removeAt(stack.size - 1); spans[idx][1] = m.range.last + 1 }
            else if (m.groupValues[1] == "/") spans.add(intArrayOf(m.range.first, m.range.last + 1, m.range.last + 1))
            else { spans.add(intArrayOf(m.range.first, -1, m.range.last + 1)); stack.add(spans.size - 1) }
        }
        val sb = StringBuilder(xml)
        for ((idx, text) in edits.entries.sortedByDescending { it.key }) {
            val s = spans.getOrNull(idx) ?: continue
            if (s[1] < 0) continue
            val para = xml.substring(s[0], s[1])
            val openTag = xml.substring(s[0], s[2])
            val body = para.substring(openTag.length)
            val pPr = Regex("^\\s*(<${w}pPr\\b[^>]*/>|<${w}pPr\\b[\\s\\S]*?</${w}pPr>)").find(body)?.groupValues?.get(1) ?: ""
            val firstRpr = Regex("<${w}r\\b[^>]*>\\s*<${w}rPr>([\\s\\S]*?)</${w}rPr>").find(body)?.groupValues?.get(1) ?: ""
            val base = Regex("<${w}(\\w+)\\b[^>]*?(?:/>|>[\\s\\S]*?</${w}\\1>)").findAll(firstRpr)
                .map { it.groupValues[1] to it.value }.filter { it.first !in controlled }.toList()
            val lines = splitLines(text)
            val pPrNoSect = pPr.replace(Regex("<${w}sectPr\\b[\\s\\S]*?</${w}sectPr>"), "")
            val open = if (openTag.endsWith("/>")) openTag.dropLast(2) + ">" else openTag
            val built = StringBuilder()
            if (text.isEmpty() && !pPr.contains("sectPr")) { sb.replace(s[0], s[1], ""); continue }
            lines.forEachIndexed { i, line ->
                val last = i == lines.size - 1
                built.append(if (i == 0) open else "<${w}p>")
                built.append(if (last) pPr else pPrNoSect)
                built.append(runs(line, w, base))
                built.append("</${w}p>")
            }
            sb.replace(s[0], s[1], built.toString())
        }
        return sb.toString()
    }

    fun writeEdited(zip: ZipFile, out: OutputStream, edits: Map<Int, CharSequence>) {
        ZipOutputStream(out).use { zo ->
            for (e in zip.entries()) {
                zo.putNextEntry(ZipEntry(e.name))
                if (e.name == "word/document.xml") zo.write(patch(zip.getInputStream(e).use { it.readBytes().decodeToString() }, edits).toByteArray())
                else zip.getInputStream(e).use { it.copyTo(zo) }
                zo.closeEntry()
            }
        }
    }
}

/** .docx mínimo (documento novo, ou .doc antigo convertido para poder editar). */
object MiniDocx {
    fun write(out: OutputStream, paragraphs: List<CharSequence>) {
        ZipOutputStream(out).use { z ->
            fun put(n: String, s: String) { z.putNextEntry(ZipEntry(n)); z.write(s.toByteArray()); z.closeEntry() }
            put("[Content_Types].xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>")
            put("_rels/.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>")
            val body = StringBuilder()
            for (p in paragraphs.ifEmpty { listOf("") }) body.append("<w:p>").append(DocxEditor.runs(p, "w:", emptyList())).append("</w:p>")
            put("word/document.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>$body<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1417\" w:right=\"1701\" w:bottom=\"1417\" w:left=\"1701\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/></w:sectPr></w:body></w:document>")
        }
    }
}
