package br.bravo.leitordocs.pdf

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import br.bravo.leitordocs.dp

/** Área para assinar com o dedo. Guarda os traços como texto para reaproveitar a assinatura depois. */
class SignaturePad(ctx: Context) : View(ctx) {
    private val strokes = ArrayList<ArrayList<Float>>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1A2A6C.toInt(); style = Paint.Style.STROKE; strokeWidth = ctx.dp(3f); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val line = Paint().apply { color = 0xFFCCCCCC.toInt(); strokeWidth = ctx.dp(1f) }

    val isEmpty get() = strokes.isEmpty()
    fun clear() { strokes.clear(); invalidate() }

    override fun onDraw(c: Canvas) {
        c.drawColor(0xFFFFFFFF.toInt())
        c.drawLine(width * 0.08f, height * 0.75f, width * 0.92f, height * 0.75f, line)
        c.drawPath(pathOf(strokes, 1f, 0f, 0f), paint)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { parent.requestDisallowInterceptTouchEvent(true); strokes.add(arrayListOf(e.x, e.y)) }
            MotionEvent.ACTION_MOVE -> { val s = strokes.lastOrNull() ?: return true; for (h in 0 until e.historySize) { s.add(e.getHistoricalX(h)); s.add(e.getHistoricalY(h)) }; s.add(e.x); s.add(e.y) }
        }
        invalidate(); return true
    }

    /** Serializa normalizado: largura do traço = 1, origem no canto do retângulo que envolve a assinatura. */
    fun serialize(): String {
        val b = bounds() ?: return ""
        val w = b.width().coerceAtLeast(1f)
        return strokes.joinToString("|") { s -> s.chunked(2).joinToString(";") { "%.4f,%.4f".format(java.util.Locale.ROOT, (it[0] - b.left) / w, (it[1] - b.top) / w) } }
    }

    private fun bounds(): RectF? {
        if (strokes.isEmpty()) return null
        val r = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        strokes.forEach { s -> s.chunked(2).forEach { r.union(it[0], it[1]) } }
        return r
    }

    companion object {
        fun pathOf(strokes: List<List<Float>>, scale: Float, dx: Float, dy: Float): Path {
            val p = Path()
            for (s in strokes) {
                if (s.size < 2) continue
                p.moveTo(s[0] * scale + dx, s[1] * scale + dy)
                if (s.size == 2) p.lineTo(s[0] * scale + dx + 0.5f, s[1] * scale + dy)
                var i = 2; while (i + 1 < s.size) { p.lineTo(s[i] * scale + dx, s[i + 1] * scale + dy); i += 2 }
            }
            return p
        }

        /** Texto salvo → (traço normalizado com largura 1, proporção altura/largura). */
        fun parse(sv: String): Pair<Path, Float>? {
            if (sv.isBlank()) return null
            val strokes = sv.split('|').map { st -> st.split(';').flatMap { pt -> pt.split(',').map { it.toFloat() } } }
            val maxY = strokes.flatMap { s -> s.filterIndexed { i, _ -> i % 2 == 1 } }.maxOrNull() ?: return null
            return pathOf(strokes, 1f, 0f, 0f) to maxY.coerceIn(0.1f, 1.5f)
        }
    }
}
