package br.bravo.leitordocs.sheet

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** CSV/TSV: detecta separador (; , ou tab) e codificação (UTF-8, senão Windows-1252). */
class CsvSource(file: File, name: String) : SheetSource {
    override val names = listOf(name.substringBeforeLast('.'))
    private val data: SheetData

    init {
        val bytes = file.readBytes()
        val text = runCatching {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        }.getOrElse { String(bytes, charset("windows-1252")) }.removePrefix("\uFEFF")
        val firstLine = text.lineSequence().firstOrNull() ?: ""
        val sep = listOf(';', ',', '\t').maxByOrNull { c -> firstLine.count { it == c } } ?: ','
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
}
