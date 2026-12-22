package br.bravo.leitordocs.ole

import br.bravo.leitordocs.docx.Block
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Word 97-2003 (.doc): extrai só o texto do corpo pela tabela de peças (piece table).
 * Sem formatação, imagens nem tabelas desenhadas (as células viram texto separado por tabulação).
 */
object DocText {
    fun parse(cfb: Cfb): List<Block> {
        val wd = cfb.stream("WordDocument") ?: error("sem WordDocument")
        val w = ByteBuffer.wrap(wd).order(ByteOrder.LITTLE_ENDIAN)
        require(w.getShort(0).toInt() and 0xFFFF == 0xA5EC) { "arquivo .doc não reconhecido (Word 6/95?)" }
        val flags = w.getShort(0x0A).toInt()
        if (flags and 0x0100 != 0) error("documento protegido por senha")
        val table = cfb.stream(if (flags and 0x0200 != 0) "1Table" else "0Table") ?: error("sem tabela")
        val ccpText = w.getInt(76)
        val fcClx = w.getInt(418); val lcbClx = w.getInt(422)
        val t = ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN)
        var pos = fcClx
        while (pos < fcClx + lcbClx && table[pos].toInt() == 1) pos += 3 + (t.getShort(pos + 1).toInt() and 0xFFFF)
        require(table[pos].toInt() == 2) { "tabela de peças inválida" }
        val lcb = t.getInt(pos + 1); val plc = pos + 5
        val n = (lcb - 4) / 12
        val sb = StringBuilder()
        val cp1252 = charset("windows-1252")
        for (i in 0 until n) {
            val cpStart = t.getInt(plc + i * 4); val cpEnd = t.getInt(plc + (i + 1) * 4)
            if (cpStart >= ccpText) break
            val len = minOf(cpEnd, ccpText) - cpStart
            if (len <= 0) continue
            val fcRaw = t.getInt(plc + (n + 1) * 4 + i * 8 + 2)
            if (fcRaw and 0x40000000 != 0) {
                val off = (fcRaw and 0x3FFFFFFF) / 2
                if (off + len <= wd.size) sb.append(String(wd, off, len, cp1252))
            } else if (fcRaw + len * 2 <= wd.size) sb.append(String(wd, fcRaw, len * 2, Charsets.UTF_16LE))
        }
        return clean(sb).split('\r').map { line ->
            Block.Para(line.trimEnd(), 0, 0f, 0)
        }.fold(ArrayList<Block>()) { acc, b ->
            val empty = (b as Block.Para).text.isEmpty()
            if (!(empty && (acc.lastOrNull() as? Block.Para)?.text?.isEmpty() == true)) acc.add(b); acc
        }
    }

    /** Remove códigos de campo (mantém o resultado) e caracteres de controle do Word. */
    private fun clean(s: CharSequence): String {
        val out = StringBuilder(s.length); var depth = 0; val inCode = ArrayList<Boolean>()
        for (c in s) when (c) {
            '\u0013' -> { depth++; inCode.add(true) }
            '\u0014' -> if (inCode.isNotEmpty()) inCode[inCode.size - 1] = false
            '\u0015' -> if (inCode.isNotEmpty()) { inCode.removeAt(inCode.size - 1); depth-- }
            else -> {
                if (inCode.any { it }) continue
                when (c) {
                    '\u0007' -> out.append('\t')
                    '\u000B', '\u000C', '\u000E' -> out.append('\r')
                    '\t', '\r' -> out.append(c)
                    '\u001E' -> out.append('-')
                    '\u00A0' -> out.append(' ')
                    else -> if (c >= ' ') out.append(c)
                }
            }
        }
        return out.toString()
    }
}
