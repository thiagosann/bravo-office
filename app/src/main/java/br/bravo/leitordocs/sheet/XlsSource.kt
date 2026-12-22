package br.bravo.leitordocs.sheet

import br.bravo.leitordocs.ole.Cfb
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Excel 97-2003 (.xls, BIFF8): valores, textos, datas e o último resultado salvo das fórmulas. */
class XlsSource(cfb: Cfb) : EditableSheets() {
    private val wb: ByteArray = cfb.stream("Workbook") ?: if (cfb.has("Book")) error("Excel 95 ou anterior: formato não suportado") else error("sem Workbook")
    private val b = ByteBuffer.wrap(wb).order(ByteOrder.LITTLE_ENDIAN)
    override val names = ArrayList<String>()
    private val offsets = ArrayList<Int>()
    private val sst = ArrayList<String>()
    private val xfFmt = ArrayList<Int>()
    private val fmtCodes = HashMap<Int, String>()
    private val loaded = HashMap<Int, SheetData>()

    init {
        if (wb.size >= 8) {
            val bofVer = b.getShort(4).toInt() and 0xFFFF
            if (bofVer != 0x0600) error("versão do Excel não suportada (só 97-2003)")
        }
        var pos = 0
        while (pos + 4 <= wb.size) {
            val type = u16(pos); val len = u16(pos + 2); val d = pos + 4
            if (d + len > wb.size) break
            when (type) {
                0x0085 -> { // BOUNDSHEET
                    val off = b.getInt(d); val kind = wb[d + 5].toInt()
                    val cch = wb[d + 6].toInt() and 0xFF; val hi = wb[d + 7].toInt() and 1
                    val name = if (hi == 1) String(wb, d + 8, cch * 2, Charsets.UTF_16LE) else String(wb, d + 8, cch, Charsets.ISO_8859_1)
                    if (kind == 0) { names.add(name); offsets.add(off) }
                }
                0x041E -> { val id = u16(d); fmtCodes[id] = xlString(d + 2).first }
                0x00E0 -> xfFmt.add(u16(d + 2))
                0x00FC -> pos = readSst(pos)
                0x000A -> break
            }
            if (type == 0x00FC) continue
            pos = d + len
        }
    }

    private fun u16(p: Int) = b.getShort(p).toInt() and 0xFFFF

    /** XLUnicodeString (cch u16, flags u8, chars) a partir de [p]; devolve (texto, bytes lidos). */
    private fun xlString(p: Int): Pair<String, Int> {
        val cch = u16(p); val hi = wb[p + 2].toInt() and 1
        return if (hi == 1) String(wb, p + 3, cch * 2, Charsets.UTF_16LE) to 3 + cch * 2
        else String(wb, p + 3, cch, Charsets.ISO_8859_1) to 3 + cch
    }

    /** SST com CONTINUE: as strings podem atravessar registros (com byte de flag no recomeço). Devolve a posição seguinte. */
    private fun readSst(start: Int): Int {
        val segs = ArrayList<IntArray>() // [início, fim]
        var pos = start
        segs.add(intArrayOf(pos + 4, pos + 4 + u16(pos + 2))); pos += 4 + u16(pos + 2)
        while (pos + 4 <= wb.size && u16(pos) == 0x003C) { segs.add(intArrayOf(pos + 4, pos + 4 + u16(pos + 2))); pos += 4 + u16(pos + 2) }
        var si = 0; var p = segs[0][0]
        fun avail() = segs[si][1] - p
        fun ensure() { while (si < segs.size - 1 && avail() <= 0) { si++; p = segs[si][0] } }
        fun rb(): Int { ensure(); return (wb[p++].toInt() and 0xFF) }
        fun r16(): Int = rb() or (rb() shl 8)
        fun r32(): Int = r16() or (r16() shl 16)
        fun skip(n: Int) { var k = n; while (k > 0) { ensure(); val s = minOf(k, avail()); if (s <= 0) return; p += s; k -= s } }
        val total = b.getInt(segs[0][0] + 4)
        p += 8
        repeat(total) {
            if (si >= segs.size - 1 && avail() <= 0) return pos
            val cch = r16(); val flags = rb()
            var hi = flags and 1
            val runs = if (flags and 8 != 0) r16() else 0
            val ext = if (flags and 4 != 0) r32() else 0
            val sb = StringBuilder(cch)
            var left = cch
            while (left > 0) {
                if (avail() <= 0) { if (si >= segs.size - 1) break; si++; p = segs[si][0]; hi = rb() and 1 }
                val can = if (hi == 1) avail() / 2 else avail()
                val n = minOf(left, can)
                if (n <= 0) { if (si >= segs.size - 1) break; si++; p = segs[si][0]; hi = rb() and 1; continue }
                if (hi == 1) { sb.append(String(wb, p, n * 2, Charsets.UTF_16LE)); p += n * 2 } else { sb.append(String(wb, p, n, Charsets.ISO_8859_1)); p += n }
                left -= n
            }
            skip(runs * 4 + ext)
            sst.add(sb.toString())
        }
        return pos
    }

    override fun write(out: java.io.OutputStream) = MiniXlsx.write(out, names.indices.map { names[it] to load(it) })

    override fun load(i: Int): SheetData = synchronized(loaded) { loaded.getOrPut(i) { parseSheet(offsets[i]) } }

    private fun num(xf: Int, v: Double): String { val id = xfFmt.getOrNull(xf) ?: 0; return NumFmt.format(v, id, fmtCodes[id]) }

    private fun rk(v: Int): Double {
        val x = if (v and 2 != 0) (v shr 2).toDouble() else java.lang.Double.longBitsToDouble((v.toLong() and 0xFFFFFFFCL) shl 32)
        return if (v and 1 != 0) x / 100 else x
    }

    private fun parseSheet(start: Int): SheetData {
        val d = SheetData()
        var pos = start; var pendingStr: IntArray? = null
        while (pos + 4 <= wb.size) {
            val type = u16(pos); val len = u16(pos + 2); val q = pos + 4
            if (q + len > wb.size) break
            when (type) {
                0x00FD -> d.set(u16(q), u16(q + 2), sst.getOrNull(b.getInt(q + 6)) ?: "", false)
                0x0203 -> d.set(u16(q), u16(q + 2), num(u16(q + 4), b.getDouble(q + 6)), true)
                0x027E -> d.set(u16(q), u16(q + 2), num(u16(q + 4), rk(b.getInt(q + 6))), true)
                0x00BD -> { val r = u16(q); val c0 = u16(q + 2); val n = (len - 6) / 6
                    for (k in 0 until n) d.set(r, c0 + k, num(u16(q + 4 + k * 6), rk(b.getInt(q + 6 + k * 6))), true) }
                0x0204 -> d.set(u16(q), u16(q + 2), xlString(q + 6).first, false)
                0x0205 -> { val v = wb[q + 6].toInt(); val err = wb[q + 7].toInt() != 0
                    d.set(u16(q), u16(q + 2), if (err) "#ERRO" else if (v != 0) "VERDADEIRO" else "FALSO", false) }
                0x0006 -> {
                    val r = u16(q); val c = u16(q + 2)
                    if (u16(q + 12) == 0xFFFF) when (wb[q + 6].toInt()) {
                        0 -> pendingStr = intArrayOf(r, c)
                        1 -> d.set(r, c, if (wb[q + 8].toInt() != 0) "VERDADEIRO" else "FALSO", false)
                        2 -> d.set(r, c, "#ERRO", false)
                    } else d.set(r, c, num(u16(q + 4), b.getDouble(q + 6)), true)
                }
                0x0207 -> pendingStr?.let { d.set(it[0], it[1], xlString(q).first, false); pendingStr = null }
                0x000A -> return d
            }
            pos = q + len
        }
        return d
    }
}
