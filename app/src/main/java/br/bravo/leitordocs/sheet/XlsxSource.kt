package br.bravo.leitordocs.sheet

import br.bravo.leitordocs.docx.attr
import br.bravo.leitordocs.docx.local
import br.bravo.leitordocs.docx.xml
import org.xmlpull.v1.XmlPullParser
import java.util.zip.ZipFile

/** .xlsx lido direto do XML (sem Apache POI). Cada aba é lida só quando aberta. Fórmulas mostram o último valor salvo. */
class XlsxSource(private val zip: ZipFile) : EditableSheets() {
    override val names = ArrayList<String>()
    private val paths = ArrayList<String>()
    private val shared = ArrayList<String>()
    private val xfFmt = ArrayList<Int>()
    private val fmtCodes = HashMap<Int, String>()
    private val loaded = HashMap<Int, SheetData>()

    init {
        val rels = HashMap<String, String>()
        zip.xml("xl/_rels/workbook.xml.rels")?.let { p ->
            while (p.next() != XmlPullParser.END_DOCUMENT) if (p.eventType == XmlPullParser.START_TAG && p.local() == "Relationship") {
                val t = p.attr("Target") ?: continue
                rels[p.attr("Id") ?: continue] = if (t.startsWith("/")) t.removePrefix("/") else "xl/$t"
            }
        }
        val wb = zip.xml("xl/workbook.xml") ?: error("planilha sem xl/workbook.xml")
        while (wb.next() != XmlPullParser.END_DOCUMENT) if (wb.eventType == XmlPullParser.START_TAG && wb.local() == "sheet") {
            val path = rels[wb.attr("id")] ?: continue
            if (zip.getEntry(path) == null) continue
            names.add(wb.attr("name") ?: "Aba ${names.size + 1}"); paths.add(path)
        }
        readShared(); readStyles()
    }

    private fun readShared() {
        val p = zip.xml("xl/sharedStrings.xml") ?: return
        val sb = StringBuilder(); var inT = false; var skip = 0
        while (p.next() != XmlPullParser.END_DOCUMENT) when (p.eventType) {
            XmlPullParser.START_TAG -> when (p.local()) { "si" -> sb.setLength(0); "t" -> inT = true; "rPh" -> skip++ }
            XmlPullParser.END_TAG -> when (p.local()) { "si" -> shared.add(sb.toString()); "t" -> inT = false; "rPh" -> skip-- }
            XmlPullParser.TEXT -> if (inT && skip == 0) sb.append(p.text)
        }
    }

    private fun readStyles() {
        val p = zip.xml("xl/styles.xml") ?: return
        var inXfs = false
        while (p.next() != XmlPullParser.END_DOCUMENT) when (p.eventType) {
            XmlPullParser.START_TAG -> when (p.local()) {
                "numFmt" -> { val id = p.attr("numFmtId")?.toIntOrNull(); val c = p.attr("formatCode"); if (id != null && c != null) fmtCodes[id] = c }
                "cellXfs" -> inXfs = true
                "xf" -> if (inXfs) xfFmt.add(p.attr("numFmtId")?.toIntOrNull() ?: 0)
            }
            XmlPullParser.END_TAG -> if (p.local() == "cellXfs") inXfs = false
        }
    }

    override fun load(i: Int): SheetData = synchronized(loaded) { loaded[i] } ?: parseSheet(paths[i]).also { synchronized(loaded) { loaded[i] = it } }

    private fun parseSheet(path: String): SheetData {
        val d = SheetData()
        val p = zip.xml(path) ?: return d
        var row = -1; var col = -1; var t: String? = null; var s = 0
        val v = StringBuilder(); var inV = false; var inIs = false; var nextRow = 0
        while (p.next() != XmlPullParser.END_DOCUMENT) when (p.eventType) {
            XmlPullParser.START_TAG -> when (p.local()) {
                "row" -> { row = (p.attr("r")?.toIntOrNull() ?: (nextRow + 1)) - 1; nextRow = row + 1; col = -1 }
                "c" -> {
                    val ref = p.attr("r")
                    col = if (ref != null) colOf(ref) else col + 1
                    if (ref != null) rowOf(ref)?.let { row = it }
                    t = p.attr("t"); s = p.attr("s")?.toIntOrNull() ?: 0; v.setLength(0)
                }
                "v" -> inV = true
                "is" -> inIs = true
                "t" -> if (inIs) inV = true
            }
            XmlPullParser.END_TAG -> when (p.local()) {
                "v" -> inV = false
                "t" -> if (inIs) inV = false
                "is" -> inIs = false
                "c" -> if (v.isNotEmpty()) put(d, row, col, t, s, v.toString())
            }
            XmlPullParser.TEXT -> if (inV) v.append(p.text)
        }
        return d
    }

    private fun put(d: SheetData, r: Int, c: Int, t: String?, s: Int, raw: String) {
        when (t) {
            "s" -> d.set(r, c, shared.getOrNull(raw.trim().toIntOrNull() ?: -1) ?: "", false)
            "str", "inlineStr", "e" -> d.set(r, c, raw, false)
            "b" -> d.set(r, c, if (raw == "1") "VERDADEIRO" else "FALSO", false)
            else -> {
                val x = raw.toDoubleOrNull()
                if (x == null) d.set(r, c, raw, false)
                else { val id = xfFmt.getOrNull(s) ?: 0; d.set(r, c, NumFmt.format(x, id, fmtCodes[id]), true) }
            }
        }
    }

    override fun close() { runCatching { zip.close() } }

    override val canOverwrite = true

    override fun write(out: java.io.OutputStream) {
        val replaced = HashMap<String, String>()
        for ((sheet, e) in edits) {
            if (e.isEmpty()) continue
            val path = paths[sheet]
            val xml = zip.getInputStream(zip.getEntry(path)).use { it.readBytes().decodeToString() }
            replaced[path] = XlsxPatcher.patchSheet(xml, e) { s -> val id = xfFmt.getOrNull(s) ?: 0; NumFmt.isDate(id, fmtCodes[id]) }
        }
        zip.getEntry("xl/workbook.xml")?.let { we -> replaced["xl/workbook.xml"] = XlsxPatcher.patchWorkbook(zip.getInputStream(we).use { it.readBytes().decodeToString() }) }
        XlsxPatcher.rewriteZip(zip, out, replaced)
    }

    companion object {
        fun colOf(ref: String): Int { var c = 0; for (ch in ref) { if (ch !in 'A'..'Z') break; c = c * 26 + (ch - 'A' + 1) }; return c - 1 }
        fun rowOf(ref: String): Int? = ref.dropWhile { it in 'A'..'Z' }.toIntOrNull()?.minus(1)
    }
}
