package br.bravo.leitordocs.sheet

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** CSV/TSV: detecta separador (; , ou tab) e codificação (UTF-8, senão Windows-1252). */
class CsvSource(file: File, name: String) : EditableSheets() {
    private var sep = ';'
    override val saveExt = "csv"
    override val canOverwrite = true
    override val names = listOf(name.substringBeforeLast('.'))
    private val data: SheetData

    init {
        val bytes = file.readBytes()
        val text = runCatching {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        }.getOrElse { String(bytes, charset("windows-1252")) }.removePrefix("\uFEFF")
        val firstLine = text.lineSequence().firstOrNull() ?: ""
        sep = listOf(';', ',', '\t').maxByOrNull { c -> firstLine.count { it == c } } ?: ','
        data = SheetData()
        var r = 0; var c = 0; val cell = StringBuilder(); var q = false; var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (q) {
                if (ch == '"') { if (i + 1 < text.length && text[i + 1] == '"') { cell.append('"'); i++ } else q = false } else cell.append(ch)
            } else when (ch) {
                '"' -> q = true
                sep -> { put(r, c++, cell); cell.setLength(0) }
                '\n' -> { put(r, c, cell); cell.setLength(0); r++; c = 0 }
                '\r' -> {}
                else -> cell.append(ch)
            }
            i++
        }
        if (cell.isNotEmpty()) put(r, c, cell)
    }

    private fun put(r: Int, c: Int, s: CharSequence) {
        val v = s.toString(); if (v.isEmpty()) return
        val isNum = v.matches(Regex("-?[0-9.]*[0-9]([,.][0-9]+)?"))
        data.set(r, c, v, isNum)
    }

    override fun load(i: Int) = data

    override fun write(out: java.io.OutputStream) {
        val w = out.bufferedWriter(Charsets.UTF_8)
        w.write("\uFEFF")
        for (r in 0 until data.rowCount) {
            val row = data.rows[r]
            if (row != null) {
                var last = row.size - 1; while (last >= 0 && row[last] == null) last--
                for (c in 0..last) {
                    if (c > 0) w.write(sep.toString())
                    val v = row[c] ?: ""
                    w.write(if (v.contains(sep) || v.contains('"') || v.contains('\n')) "\"" + v.replace("\"", "\"\"") + "\"" else v)
                }
            }
            w.write("\r\n")
        }
        w.flush()
    }
}
