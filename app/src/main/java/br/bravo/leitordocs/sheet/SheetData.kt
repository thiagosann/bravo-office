package br.bravo.leitordocs.sheet

import java.math.BigDecimal
import java.math.MathContext
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.BitSet
import java.util.Locale

/** Uma aba: linhas esparsas de textos já formatados; bit "numérico" para alinhar à direita. */
class SheetData {
    val rows = ArrayList<Array<String?>?>()
    val nums = ArrayList<BitSet?>()
    var maxCol = 0; private set

    fun set(r: Int, c: Int, v: String, num: Boolean) {
        if (r < 0 || c < 0 || r > 1_048_576 || c > 16_384 || v.isEmpty()) return
        while (rows.size <= r) { rows.add(null); nums.add(null) }
        var row = rows[r] ?: arrayOfNulls<String>(c + 1).also { rows[r] = it }
        if (row.size <= c) { row = row.copyOf(maxOf(c + 1, row.size * 2)); rows[r] = row }
        row[c] = v
        if (num) (nums[r] ?: BitSet().also { nums[r] = it }).set(c)
        if (c + 1 > maxCol) maxCol = c + 1
    }

    fun clear(r: Int, c: Int) { rows.getOrNull(r)?.let { if (c < it.size) it[c] = null }; nums.getOrNull(r)?.clear(c) }

    fun get(r: Int, c: Int): String? = rows.getOrNull(r)?.getOrNull(c)
    fun isNum(r: Int, c: Int) = nums.getOrNull(r)?.get(c) == true
    val rowCount get() = rows.size
}

interface SheetSource {
    val names: List<String>
    fun load(i: Int): SheetData
    fun close() {}
    /** Extensão ao salvar e se pode sobrescrever o original (false = salva uma cópia .xlsx). */
    val saveExt: String get() = "xlsx"
    val canOverwrite: Boolean get() = false
    val dirty: Boolean
    /** Aplica o valor digitado; devolve o texto mostrado na célula. */
    fun edit(sheet: Int, r: Int, c: Int, input: String): String
    fun write(out: java.io.OutputStream)
    fun markSaved()
}

/** Guarda as edições (acumuladas desde a abertura) e atualiza a grade na hora. */
abstract class EditableSheets : SheetSource {
    protected val edits = HashMap<Int, LinkedHashMap<Long, CellValue>>()
    final override var dirty = false; private set
    override fun markSaved() { dirty = false }

    override fun edit(sheet: Int, r: Int, c: Int, input: String): String {
        val v = CellValue.parse(input)
        edits.getOrPut(sheet) { LinkedHashMap() }[(r.toLong() shl 20) or c.toLong()] = v
        dirty = true
        val d = load(sheet)
        val old = d.get(r, c)?.trim() ?: ""
        // número novo herda a cara do antigo (R$, %) para a tela não destoar do que o Excel vai mostrar
        val shown = if (v is CellValue.Num && old.isNotEmpty() && d.isNum(r, c)) when {
            old.startsWith("R$") -> "R$ " + java.text.DecimalFormat("#,##0.00", java.text.DecimalFormatSymbols(Locale("pt", "BR"))).format(v.v)
            old.endsWith("%") && !input.contains('%') -> input.trim() + "%"
            else -> input.trim()
        } else input.trim()
        d.clear(r, c)
        if (v !is CellValue.Empty) d.set(r, c, shown, v is CellValue.Num || v is CellValue.Date)
        return shown
    }
}

/** Formatação de números e datas no padrão brasileiro (vírgula decimal, dd/MM/aaaa). */
object NumFmt {
    private val sym = DecimalFormatSymbols(Locale("pt", "BR"))
    private val builtinDates = (14..22).toSet() + (27..36) + (45..47) + (50..58)

    fun isDate(id: Int, code: String?): Boolean {
        if (id in builtinDates) return true
        if (code == null) return false
        val c = code.replace(Regex("\"[^\"]*\"|\\[[^]]*]|\\\\."), "").lowercase()
        if (c == "general") return false
        return c.contains('d') || c.contains('y') || (c.contains('h') && c.contains('m')) || c.contains("mmm")
    }

    fun format(v: Double, id: Int, code: String?): String {
        if (v.isNaN() || v.isInfinite()) return v.toString()
        if (isDate(id, code)) return date(v, id, code)
        val c = code ?: builtinCode(id)
        if (c == null || c.equals("General", true) || c == "@") return general(v)
        val first = c.split(';')[0].replace(Regex("\"[^\"]*\"|\\[[^]]*]|\\\\.|_.|\\*."), "")
        val pct = first.contains('%')
        val dot = first.indexOf('.')
        val dec = if (dot < 0) 0 else first.substring(dot + 1).takeWhile { it == '0' || it == '#' }.length
        val group = first.contains("#,#") || first.contains(",0")
        val pat = StringBuilder(if (group) "#,##0" else "0")
        if (dec > 0) pat.append('.').append("0".repeat(dec))
        val df = DecimalFormat(pat.toString(), sym)
        val x = if (pct) v * 100 else v
        val cur = when { c.contains("R$") -> "R$ "; c.contains('$') -> "$ "; c.contains('€') -> "€ "; else -> "" }
        val s = df.format(kotlin.math.abs(x))
        return (if (x < 0) "-" else "") + cur + s + if (pct) "%" else ""
    }

    private fun builtinCode(id: Int): String? = when (id) {
        1 -> "0"; 2 -> "0.00"; 3 -> "#,##0"; 4 -> "#,##0.00"; 9 -> "0%"; 10 -> "0.00%"
        37, 38 -> "#,##0"; 39, 40 -> "#,##0.00"; 5, 6 -> "R$ #,##0"; 7, 8 -> "R$ #,##0.00"; 44 -> "R$ #,##0.00"
        else -> null
    }

    fun general(v: Double): String {
        if (v == Math.rint(v) && kotlin.math.abs(v) < 1e15) return v.toLong().toString()
        if (kotlin.math.abs(v) >= 1e15 || (kotlin.math.abs(v) < 1e-9 && v != 0.0)) return String.format(Locale.ROOT, "%.5E", v).replace('.', ',')
        return BigDecimal(v).round(MathContext(11)).stripTrailingZeros().toPlainString().replace('.', ',')
    }

    private fun date(v: Double, id: Int, code: String?): String {
        val days = Math.floor(v).toLong()
        val ms = Math.round((v - days) * 86_400_000L)
        val cal = java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC"))
        cal.timeInMillis = (days - 25569) * 86_400_000L + ms
        val c = code?.lowercase() ?: ""
        val timeOnly = id in 18..21 || id in 45..47 || (c.isNotEmpty() && !c.contains('d') && !c.contains('y') && c.contains('h'))
        val hasTime = timeOnly || id == 22 || c.contains('h')
        val f = when {
            timeOnly -> if (c.contains(":ss") || id == 19 || id == 21 || id == 46) "HH:mm:ss" else "HH:mm"
            hasTime && ms > 0 -> "dd/MM/yyyy HH:mm"
            else -> "dd/MM/yyyy"
        }
        return java.text.SimpleDateFormat(f, Locale("pt", "BR")).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(cal.time)
    }
}
