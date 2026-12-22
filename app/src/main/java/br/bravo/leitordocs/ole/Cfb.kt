package br.bravo.leitordocs.ole

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Leitor mínimo de Compound File Binary (OLE2), o "contêiner" dos .doc e .xls antigos. */
class Cfb(private val data: ByteArray) {
    private val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
    private val ss: Int
    private val miniCutoff: Int
    private val fat: IntArray
    private val miniFat: IntArray
    private class Entry(val name: String, val type: Int, val start: Int, val size: Int)
    private val entries = ArrayList<Entry>()
    private val miniStream: ByteArray

    init {
        require(data.size >= 512 && bb.getInt(0) == 0xE011CFD0.toInt()) { "não é um arquivo OLE" }
        ss = 1 shl bb.getShort(0x1E).toInt()
        miniCutoff = bb.getInt(0x38)
        // DIFAT: 109 no cabeçalho + cadeia
        val fatSectors = ArrayList<Int>()
        for (i in 0 until 109) { val s = bb.getInt(0x4C + i * 4); if (s >= 0) fatSectors.add(s) }
        var difat = bb.getInt(0x44); var guard = 0
        val per = ss / 4 - 1
        while (difat >= 0 && guard++ < 10000) {
            val off = sectorOff(difat)
            for (i in 0 until per) { val s = bb.getInt(off + i * 4); if (s >= 0) fatSectors.add(s) }
            difat = bb.getInt(off + per * 4)
        }
        val f = IntArray(fatSectors.size * (ss / 4))
        var k = 0
        for (s in fatSectors) { val off = sectorOff(s); for (i in 0 until ss / 4) { f[k++] = if (off + i * 4 + 4 <= data.size) bb.getInt(off + i * 4) else -2 } }
        fat = f
        val dir = chain(bb.getInt(0x30), Int.MAX_VALUE)
        val dbb = ByteBuffer.wrap(dir).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until dir.size / 128) {
            val o = i * 128
            val nl = dbb.getShort(o + 64).toInt()
            val type = dir[o + 66].toInt()
            if (type == 0 || nl < 2) continue
            val name = String(dir, o, minOf(nl - 2, 64), Charsets.UTF_16LE)
            entries.add(Entry(name, type, dbb.getInt(o + 116), dbb.getInt(o + 120)))
        }
        miniFat = run {
            val raw = chain(bb.getInt(0x3C), Int.MAX_VALUE)
            val b2 = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            IntArray(raw.size / 4) { b2.getInt(it * 4) }
        }
        val root = entries.firstOrNull { it.type == 5 }
        miniStream = if (root != null && root.start >= 0) chain(root.start, root.size) else ByteArray(0)
    }

    private fun sectorOff(s: Int) = (s + 1) * ss

    private fun chain(start: Int, size: Int): ByteArray {
        if (start < 0) return ByteArray(0)
        val out = java.io.ByteArrayOutputStream()
        var s = start; var guard = 0
        while (s >= 0 && s < fat.size.coerceAtLeast(1) && guard++ < 2_000_000 && out.size() < size) {
            val off = sectorOff(s)
            if (off >= data.size) break
            out.write(data, off, minOf(ss, data.size - off))
            s = if (s < fat.size) fat[s] else -2
        }
        val b = out.toByteArray()
        return if (size in 0 until b.size) b.copyOf(size) else b
    }

    private fun miniChain(start: Int, size: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var s = start; var guard = 0
        while (s >= 0 && guard++ < 2_000_000 && out.size() < size) {
            val off = s * 64
            if (off >= miniStream.size) break
            out.write(miniStream, off, minOf(64, miniStream.size - off))
            s = if (s < miniFat.size) miniFat[s] else -2
        }
        return out.toByteArray().copyOf(size)
    }

    fun has(name: String) = entries.any { it.type == 2 && it.name.equals(name, true) }

    fun stream(name: String): ByteArray? {
        val e = entries.firstOrNull { it.type == 2 && it.name.equals(name, true) } ?: return null
        return if (e.size < miniCutoff) miniChain(e.start, e.size) else chain(e.start, e.size)
    }
}
