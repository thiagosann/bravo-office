package br.bravo.leitordocs.sheet

import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Valor digitado numa célula, já interpretado no padrão brasileiro. */
sealed class CellValue {
    object Empty : CellValue()
    class Num(val v: Double) : CellValue()
    class Date(val serial: Double, val text: String) : CellValue()
    class Text(val s: String) : CellValue()

    companion object {
        private val dateRe = Regex("""(\d{1,2})/(\d{1,2})/(\d{2,4})(?:\s+(\d{1,2}):(\d{2}))?""")
        fun parse(input: String): CellValue {
            val t = input.trim()
            if (t.isEmpty()) return Empty
            dateRe.matchEntire(t)?.let { m ->
                val d = m.groupValues[1].toInt(); val mo = m.groupValues[2].toInt(); var y = m.groupValues[3].toInt()
                if (y < 100) y += 2000
                if (d in 1..31 && mo in 1..12) {
                    val cal = java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC")).apply { clear(); set(y, mo - 1, d) }
                    var serial = cal.timeInMillis / 86_400_000.0 + 25569
                    if (m.groupValues[4].isNotEmpty()) serial += (m.groupValues[4].toInt() * 60 + m.groupValues[5].toInt()) / 1440.0
                    return Date(serial, t)
                }
            }
            var s = t.replace("R$", "").replace("\u00A0", "").replace(" ", "")
            val pct = s.endsWith("%"); if (pct) s = s.dropLast(1)
            if (!Regex("""-?[\d.,]+""").matches(s) || s.none { it.isDigit() }) return Text(t)
            // "0123" é código (CEP, telefone), não número
            if (s.length > 1 && s.startsWith("0") && !s.startsWith("0,") && !s.startsWith("0.")) return Text(t)
            s = when {
                s.contains(',') -> s.replace(".", "").replace(',', '.')
                Regex("""-?\d{1,3}(\.\d{3})+""").matches(s) -> s.replace(".", "")
                else -> s
            }
            val v = s.toDoubleOrNull() ?: return Text(t)
            return Num(if (pct) v / 100 else v)
        }
    }
}

/** Grava alterações num .xlsx existente mexendo só nas células editadas (o resto do arquivo fica igual). */
object XlsxPatcher {
    fun colName(c: Int) = SheetView.colName(c)

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        .filter { it == '\t' || it == '\n' || it == '\r' || it >= ' ' }

    private fun num(v: Double): String = if (v == Math.rint(v) && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()

    /** [isDateStyle] diz se o índice de estilo (atributo s) é de data. */
    fun patchSheet(xml0: String, edits: Map<Long, CellValue>, isDateStyle: (Int) -> Boolean): String {
        var xml = xml0
        val p = Regex("<(\\w+:)?sheetData[\\s>/]").find(xml)?.groupValues?.get(1) ?: ""
        xml = xml.replace(Regex("<${p}sheetData(\\s[^>]*)?/>")) { "<${p}sheetData${it.groupValues[1]}></${p}sheetData>" }
        xml = xml.replace(Regex("<${p}dimension\\b[^>]*/>"), "")
        for ((key, value) in edits.entries.sortedBy { it.key }) {
            val r = (key shr 20).toInt(); val c = (key and 0xFFFFF).toInt()
            val ref = colName(c) + (r + 1)
            val cellRe = Regex("<${p}c\\b(?=[^>]*\\br=\"$ref\")[^>]*?(?:/>|>[\\s\\S]*?</${p}c>)")
            val old = cellRe.find(xml)
            val sAttr = old?.let { Regex("\\bs=\"(\\d+)\"").find(it.value.substringBefore('>'))?.groupValues?.get(1) }
            val sPart = if (sAttr != null) " s=\"$sAttr\"" else ""
            val cell = when (value) {
                is CellValue.Empty -> ""
                is CellValue.Num -> "<${p}c r=\"$ref\"$sPart><${p}v>${num(value.v)}</${p}v></${p}c>"
                is CellValue.Date -> if (sAttr != null && isDateStyle(sAttr.toInt())) "<${p}c r=\"$ref\"$sPart><${p}v>${num(value.serial)}</${p}v></${p}c>"
                    else inline(p, ref, sPart, value.text)
                is CellValue.Text -> inline(p, ref, sPart, value.s)
            }
            if (old != null) { xml = xml.replaceRange(old.range, cell); continue }
            if (cell.isEmpty()) continue
            val rowRe = Regex("<${p}row\\b(?=[^>]*\\br=\"${r + 1}\")[^>]*?(?:/>|>[\\s\\S]*?</${p}row>)")
            val row = rowRe.find(xml)
            if (row != null) {
                val rv = row.value
                if (rv.endsWith("/>") && !rv.contains("</${p}row>")) {
                    xml = xml.replaceRange(row.range, rv.dropLast(2) + ">" + cell + "</${p}row>")
                } else {
                    var insertAt = rv.lastIndexOf("</${p}row>")
                    for (m in Regex("<${p}c\\b[^>]*\\br=\"([A-Z]+)\\d+\"").findAll(rv)) {
                        if (XlsxSource.colOf(m.groupValues[1]) > c) { insertAt = m.range.first; break }
                    }
                    xml = xml.replaceRange(row.range, rv.substring(0, insertAt) + cell + rv.substring(insertAt))
                }
            } else {
                var insertAt = xml.indexOf("</${p}sheetData>")
                for (m in Regex("<${p}row\\b[^>]*\\br=\"(\\d+)\"").findAll(xml)) {
                    if (m.groupValues[1].toInt() > r + 1) { insertAt = m.range.first; break }
                }
                xml = xml.substring(0, insertAt) + "<${p}row r=\"${r + 1}\">$cell</${p}row>" + xml.substring(insertAt)
            }
        }
        return xml
    }

    private fun inline(p: String, ref: String, sPart: String, s: String) =
        "<${p}c r=\"$ref\"$sPart t=\"inlineStr\"><${p}is><${p}t xml:space=\"preserve\">${esc(s)}</${p}t></${p}is></${p}c>"

    /** Pede ao Excel/WPS para recalcular as fórmulas ao abrir. */
    fun patchWorkbook(xml: String): String {
        val p = Regex("<(\\w+:)?workbook[\\s>]").find(xml)?.groupValues?.get(1) ?: ""
        val calc = Regex("<${p}calcPr\\b[^>]*?/?>").find(xml)
        if (calc != null) {
            if (calc.value.contains("fullCalcOnLoad")) return xml
            val v = calc.value.replaceFirst("<${p}calcPr", "<${p}calcPr fullCalcOnLoad=\"1\"")
            return xml.replaceRange(calc.range, v)
        }
        for (tag in listOf("definedNames", "externalReferences", "functionGroups", "sheets")) {
            val end = xml.indexOf("</${p}$tag>")
            if (end >= 0) { val at = end + "</${p}$tag>".length; return xml.substring(0, at) + "<${p}calcPr fullCalcOnLoad=\"1\"/>" + xml.substring(at) }
        }
        return xml
    }

    /** Copia o zip trocando as partes alteradas e removendo a cadeia de cálculo (o Excel refaz). */
    fun rewriteZip(zip: java.util.zip.ZipFile, out: OutputStream, replaced: Map<String, String>) {
        ZipOutputStream(out).use { zo ->
            for (e in zip.entries()) {
                if (e.name == "xl/calcChain.xml") continue
                zo.putNextEntry(ZipEntry(e.name))
                val rep = replaced[e.name] ?: when (e.name) {
                    "[Content_Types].xml" -> zip.getInputStream(e).use { it.readBytes().decodeToString() }
                        .replace(Regex("<Override[^>]*PartName=\"/xl/calcChain.xml\"[^>]*/>"), "")
                    "xl/_rels/workbook.xml.rels" -> zip.getInputStream(e).use { it.readBytes().decodeToString() }
                        .replace(Regex("<Relationship[^>]*Target=\"[^\"]*calcChain.xml\"[^>]*/>"), "")
                    else -> null
                }
                if (rep != null) zo.write(rep.toByteArray()) else zip.getInputStream(e).use { it.copyTo(zo) }
                zo.closeEntry()
            }
        }
    }
}

/** Gera um .xlsx simples (só valores) — usado para planilha nova e para salvar .xls/.csv como .xlsx. */
object MiniXlsx {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        .filter { it == '\t' || it == '\n' || it >= ' ' }

    fun write(out: OutputStream, sheets: List<Pair<String, SheetData>>) {
        ZipOutputStream(out).use { z ->
            fun put(n: String, s: String) { z.putNextEntry(ZipEntry(n)); z.write(s.toByteArray()); z.closeEntry() }
            val ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
            val rns = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
            put("[Content_Types].xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/><Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>" +
                sheets.indices.joinToString("") { "<Override PartName=\"/xl/worksheets/sheet${it + 1}.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>" } + "</Types>")
            put("_rels/.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"$rns/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>")
            put("xl/workbook.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><workbook xmlns=\"$ns\" xmlns:r=\"$rns\"><sheets>" +
                sheets.withIndex().joinToString("") { (i, s) -> "<sheet name=\"${esc(s.first.take(31).ifEmpty { "Planilha${i + 1}" })}\" sheetId=\"${i + 1}\" r:id=\"rId${i + 1}\"/>" } + "</sheets><calcPr fullCalcOnLoad=\"1\"/></workbook>")
            put("xl/_rels/workbook.xml.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                sheets.indices.joinToString("") { "<Relationship Id=\"rId${it + 1}\" Type=\"$rns/worksheet\" Target=\"worksheets/sheet${it + 1}.xml\"/>" } +
                "<Relationship Id=\"rId${sheets.size + 1}\" Type=\"$rns/styles\" Target=\"styles.xml\"/></Relationships>")
            put("xl/styles.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><styleSheet xmlns=\"$ns\"><numFmts count=\"1\"><numFmt numFmtId=\"164\" formatCode=\"&quot;R$&quot;\\ #,##0.00\"/></numFmts><fonts count=\"1\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts><fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills><borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs><cellXfs count=\"4\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/><xf numFmtId=\"14\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/><xf numFmtId=\"164\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/><xf numFmtId=\"10\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/></cellXfs></styleSheet>")
            sheets.forEachIndexed { i, (_, d) ->
                val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><worksheet xmlns=\"$ns\"><sheetData>")
                for (r in 0 until d.rowCount) {
                    val row = d.rows[r] ?: continue
                    sb.append("<row r=\"${r + 1}\">")
                    for (c in row.indices) {
                        val s = row[c] ?: continue
                        val ref = SheetView.colName(c) + (r + 1)
                        val v = if (d.isNum(r, c) || s.firstOrNull()?.isDigit() == true || s.startsWith("R$") || s.startsWith("-")) CellValue.parse(s) else CellValue.Text(s)
                        when (v) {
                            is CellValue.Num -> {
                                val st = when { s.startsWith("R$") || s.startsWith("-R$") -> " s=\"2\""; s.endsWith("%") -> " s=\"3\""; else -> "" }
                                sb.append("<c r=\"$ref\"$st><v>${v.v}</v></c>")
                            }
                            is CellValue.Date -> sb.append("<c r=\"$ref\" s=\"1\"><v>${v.serial}</v></c>")
                            else -> sb.append("<c r=\"$ref\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${esc(s)}</t></is></c>")
                        }
                    }
                    sb.append("</row>")
                }
                sb.append("</sheetData></worksheet>")
                put("xl/worksheets/sheet${i + 1}.xml", sb.toString())
            }
        }
    }
}
