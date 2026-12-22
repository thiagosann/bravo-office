package br.bravo.leitordocs.sheet

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller
import br.bravo.leitordocs.C
import br.bravo.leitordocs.Searchable
import br.bravo.leitordocs.dp
import kotlin.math.max

/** Grade de planilha desenhada à mão: só as células visíveis, cabeçalhos fixos, rolagem 2D com fling e pinça. */
class SheetView(ctx: Context) : View(ctx) {
    private var data: SheetData? = null
    private val rowH = ctx.dp(30f)
    private val headW = ctx.dp(44f)
    private val headH = ctx.dp(26f)
    private val pad = ctx.dp(6f)
    private var colX = FloatArray(1)
    private var cols = 0; private var rows = 0
    private var zoom = 1f; private var sx = 0f; private var sy = 0f
    var selR = -1; private set
    var selC = -1; private set
    var onSelect: ((Int, Int, String?) -> Unit)? = null

    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = ctx.dp(14f); color = 0xFF1A1A1A.toInt() }
    private val headText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = ctx.dp(12f); color = 0xFF555555.toInt(); textAlign = Paint.Align.CENTER }
    private val grid = Paint().apply { color = 0xFFDADADA.toInt(); strokeWidth = 1f }
    private val headBg = Paint().apply { color = 0xFFF1F1F1.toInt() }
    private val selPaint = Paint().apply { color = C.BRONZE; style = Paint.Style.STROKE; strokeWidth = ctx.dp(2f) }
    private val hlPaint = Paint().apply { color = C.HILITE }
    private val curPaint = Paint().apply { color = C.HILITE_CUR }
    private val scroller = OverScroller(ctx)

    fun setData(d: SheetData) {
        data = d
        colW = FloatArray(0); measureAll()
        sx = 0f; sy = 0f; zoom = 1f; selR = -1; selC = -1; matches.clear(); cur = -1
        invalidate()
    }

    private var colW = FloatArray(0)

    // linhas e colunas vazias a mais para dar espaço de digitar
    private fun measureAll() {
        val d = data ?: return
        rows = max(d.rowCount + 30, 60); cols = max(d.maxCol + 4, 10)
        val old = colW; colW = FloatArray(cols)
        val minW = context.dp(64f); val maxW = context.dp(300f)
        for (c in 0 until cols) {
            if (c < old.size) { colW[c] = old[c]; continue }
            var w = minW
            for (r in 0 until minOf(d.rowCount, 400)) { val s = d.get(r, c) ?: continue; w = max(w, text.measureText(s, 0, minOf(s.length, 60)) + 2 * pad) }
            colW[c] = w.coerceAtMost(maxW)
        }
        colX = FloatArray(cols + 1); for (c in 0 until cols) colX[c + 1] = colX[c] + colW[c]
    }

    /** Depois de uma edição: alarga a coluna se precisar e cresce a grade. */
    fun refreshCell(r: Int, c: Int) {
        val d = data ?: return
        measureAll()
        d.get(r, c)?.let { s -> val w = (text.measureText(s, 0, minOf(s.length, 60)) + 2 * pad).coerceAtMost(context.dp(300f))
            if (c < colW.size && w > colW[c]) { colW[c] = w; for (k in 0 until cols) colX[k + 1] = colX[k] + colW[k] } }
        invalidate()
    }

    fun selectCell(r: Int, c: Int) { if (r >= rows || c >= cols) { rows = max(rows, r + 30); cols = max(cols, c + 4); measureAll() }; select(r, c); reveal(r, c) }

    private fun maxX() = max(0f, colX[cols] * zoom - (width - headW * zoom))
    private fun maxY() = max(0f, rows * rowH * zoom - (height - headH * zoom))
    private fun clamp() { sx = sx.coerceIn(0f, maxX()); sy = sy.coerceIn(0f, maxY()) }

    private fun colAt(x: Float): Int {
        var lo = 0; var hi = cols - 1
        while (lo < hi) { val m = (lo + hi + 1) / 2; if (colX[m] <= x) lo = m else hi = m - 1 }
        return lo
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0xFFFFFFFF.toInt())
        val d = data ?: return
        val hw = headW * zoom; val hh = headH * zoom
        val x0 = sx / zoom; val x1 = (sx + width - hw) / zoom
        val y0 = sy / zoom; val y1 = (sy + height - hh) / zoom
        val c0 = colAt(x0); val c1 = colAt(x1)
        val r0 = (y0 / rowH).toInt().coerceAtLeast(0); val r1 = minOf(rows - 1, (y1 / rowH).toInt())
        val base = rowH / 2 - (text.ascent() + text.descent()) / 2

        canvas.save(); canvas.clipRect(hw, hh, width.toFloat(), height.toFloat())
        canvas.translate(hw - sx, hh - sy); canvas.scale(zoom, zoom)
        for ((k, m) in matches.withIndex()) if (m[0] in r0..r1 && m[1] in c0..c1)
            canvas.drawRect(colX[m[1]], m[0] * rowH, colX[m[1] + 1], (m[0] + 1) * rowH, if (k == cur) curPaint else hlPaint)
        for (r in r0..r1) canvas.drawLine(colX[c0], (r + 1) * rowH, colX[c1 + 1], (r + 1) * rowH, grid)
        for (c in c0..c1) canvas.drawLine(colX[c + 1], r0 * rowH, colX[c + 1], (r1 + 1) * rowH, grid)
        for (r in r0..r1) {
            val row = d.rows.getOrNull(r) ?: continue
            for (c in c0..minOf(c1, row.size - 1)) {
                val s0 = row[c] ?: continue
                val s = if (s0.length > 200) s0.substring(0, 200) else s0
                val one = s.replace('\n', ' ')
                val w = text.measureText(one); val cw = colX[c + 1] - colX[c] - 2 * pad
                val tx = if (d.isNum(r, c)) colX[c + 1] - pad - w else colX[c] + pad
                if (w > cw) {
                    canvas.save(); canvas.clipRect(colX[c] + 1, r * rowH, colX[c + 1] - 1, (r + 1) * rowH)
                    canvas.drawText(one, colX[c] + pad, r * rowH + base, text); canvas.restore()
                } else canvas.drawText(one, tx, r * rowH + base, text)
            }
        }
        if (selR >= 0) canvas.drawRect(colX[selC], selR * rowH, colX[selC + 1], (selR + 1) * rowH, selPaint)
        canvas.restore()

        // cabeçalho de colunas
        canvas.save(); canvas.clipRect(hw, 0f, width.toFloat(), hh)
        canvas.drawRect(hw, 0f, width.toFloat(), hh, headBg)
        canvas.translate(hw - sx, 0f); canvas.scale(zoom, zoom)
        val hb = headH / 2 - (headText.ascent() + headText.descent()) / 2
        for (c in c0..c1) {
            canvas.drawLine(colX[c + 1], 0f, colX[c + 1], headH, grid)
            canvas.drawText(colName(c), (colX[c] + colX[c + 1]) / 2, hb, headText)
        }
        canvas.restore()
        // cabeçalho de linhas
        canvas.save(); canvas.clipRect(0f, hh, hw, height.toFloat())
        canvas.drawRect(0f, hh, hw, height.toFloat(), headBg)
        canvas.translate(0f, hh - sy); canvas.scale(zoom, zoom)
        for (r in r0..r1) {
            canvas.drawLine(0f, (r + 1) * rowH, headW, (r + 1) * rowH, grid)
            canvas.drawText((r + 1).toString(), headW / 2, r * rowH + base, headText)
        }
        canvas.restore()
        canvas.drawRect(0f, 0f, hw, hh, headBg)
        canvas.drawLine(hw, 0f, hw, height.toFloat(), grid); canvas.drawLine(0f, hh, width.toFloat(), hh, grid)
    }

    private val gd = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { scroller.forceFinished(true); return true }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean { sx += dx; sy += dy; clamp(); invalidate(); return true }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            scroller.fling(sx.toInt(), sy.toInt(), -vx.toInt(), -vy.toInt(), 0, maxX().toInt(), 0, maxY().toInt()); postInvalidateOnAnimation(); return true
        }
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val hw = headW * zoom; val hh = headH * zoom
            if (e.x < hw || e.y < hh) return true
            val x = (e.x - hw + sx) / zoom; val y = (e.y - hh + sy) / zoom
            if (x > colX[cols]) return true
            select((y / rowH).toInt(), colAt(x)); return true
        }
    })
    private val sgd = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val nz = (zoom * d.scaleFactor).coerceIn(0.35f, 3f)
            val hw = headW * zoom; val hh = headH * zoom
            val cx = (sx + d.focusX - hw) / zoom; val cy = (sy + d.focusY - hh) / zoom
            zoom = nz; sx = cx * nz - (d.focusX - headW * nz); sy = cy * nz - (d.focusY - headH * nz); clamp(); invalidate(); return true
        }
    }).apply { isQuickScaleEnabled = false }

    private fun select(r: Int, c: Int) {
        if (r < 0 || r >= rows || c < 0 || c >= cols) return
        selR = r; selC = c; invalidate(); onSelect?.invoke(r, c, data?.get(r, c))
    }

    private fun reveal(r: Int, c: Int) {
        val hw = headW * zoom; val hh = headH * zoom
        val left = colX[c] * zoom; val right = colX[c + 1] * zoom; val top = r * rowH * zoom; val bottom = top + rowH * zoom
        if (left < sx) sx = left; if (right > sx + width - hw) sx = right - (width - hw)
        if (top < sy) sy = top; if (bottom > sy + height - hh) sy = bottom - (height - hh) + rowH * zoom * 2
        clamp(); invalidate()
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        sgd.onTouchEvent(ev); if (!sgd.isInProgress) gd.onTouchEvent(ev); return true
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) { sx = scroller.currX.toFloat(); sy = scroller.currY.toFloat(); clamp(); postInvalidateOnAnimation() }
    }

    private val matches = ArrayList<IntArray>(); private var cur = -1
    val searchable = object : Searchable {
        override fun search(q: String, cb: (Int, Boolean) -> Unit) {
            matches.clear(); cur = -1
            val d = data
            if (d != null && q.isNotBlank()) for (r in 0 until d.rowCount) { val row = d.rows[r] ?: continue
                for (c in row.indices) if (row[c]?.contains(q, true) == true) matches.add(intArrayOf(r, c)) }
            if (matches.isNotEmpty()) step(0) else invalidate()
            cb(matches.size, true)
        }
        override fun step(dir: Int): Int {
            if (matches.isEmpty()) return -1
            cur = if (cur < 0) 0 else (cur + dir + matches.size) % matches.size
            val m = matches[cur]; select(m[0], m[1]); reveal(m[0], m[1]); return cur
        }
        override fun clearSearch() { matches.clear(); cur = -1; invalidate() }
    }

    companion object {
        fun colName(c: Int): String { var x = c + 1; val sb = StringBuilder(); while (x > 0) { x--; sb.insert(0, 'A' + x % 26); x /= 26 }; return sb.toString() }
    }
}
