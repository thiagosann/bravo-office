package br.bravo.leitordocs.pdf

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.LruCache
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import br.bravo.leitordocs.C
import br.bravo.leitordocs.Searchable
import br.bravo.leitordocs.dp
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * Visualizador de PDF contínuo, feito à mão sobre o PdfRenderer nativo:
 * - páginas renderizadas sob demanda numa thread só (o PdfRenderer não é thread-safe), com cache LRU;
 * - camada base na largura da tela + "remendo" em alta resolução da área visível quando há zoom;
 * - rolagem com fling, pinça, toque duplo, barra de rolagem arrastável e busca (Android 15+).
 */
class PdfDocView(ctx: Context, private val renderer: PdfRenderer, private val pfd: ParcelFileDescriptor) : View(ctx) {
    val pageCount = renderer.pageCount
    private val exec = Executors.newSingleThreadExecutor { Thread(it, "pdf-render") }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false

    // tamanhos em pontos; preenchidos aos poucos (página 0 primeiro, o resto em lotes)
    private val pw = FloatArray(pageCount); private val ph = FloatArray(pageCount)
    private var sized = false
    private var fit = 1f
    private val tops = FloatArray(pageCount + 1)
    private val gap = ctx.dp(6f)

    private var zoom = 1f; private var sx = 0f; private var sy = 0f
    @Volatile private var visFirst = 0
    @Volatile private var visLast = 0
    private var pendingPage = -1

    private val cache = object : LruCache<Int, Bitmap>((Runtime.getRuntime().maxMemory() / 5).toInt()) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
    }
    private val pending = HashSet<Int>()

    private class Patch(val page: Int, val rect: RectF, val bmp: Bitmap)
    private var patches = listOf<Patch>()
    private var patchGen = 0

    private val paperPaint = Paint().apply { color = 0xFFF2F2F2.toInt() }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val hlPaint = Paint().apply { color = C.HILITE }
    private val hlCurPaint = Paint().apply { color = C.HILITE_CUR }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC000000.toInt() }
    private val pillText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = ctx.dp(13f); textAlign = Paint.Align.CENTER }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = C.BRONZE }

    var night = false
        set(v) {
            field = v
            bmpPaint.colorFilter = if (v) ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                -1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f))) else null
            paperPaint.color = if (v) 0xFF0D0D0D.toInt() else 0xFFF2F2F2.toInt()
            invalidate()
        }
    var onTap: (() -> Unit)? = null

    private var lastActivity = 0L
    private val scroller = OverScroller(ctx)
    private var draggingThumb = false

    init {
        exec.execute {
            renderer.openPage(0).use { p -> pw.fill(p.width.toFloat()); ph.fill(p.height.toFloat()) }
            main.post { sized = true; relayout(); }
            measureFrom(1)
        }
    }

    /** Mede as páginas restantes em lotes de 40, reenfileirando: a renderização das visíveis passa na frente. */
    private fun measureFrom(start: Int) {
        if (start >= pageCount || closed) return
        val end = min(pageCount, start + 40)
        var changed = false
        for (i in start until end) {
            if (closed) return
            renderer.openPage(i).use { p ->
                if (p.width.toFloat() != pw[i] || p.height.toFloat() != ph[i]) changed = true
                pw[i] = p.width.toFloat(); ph[i] = p.height.toFloat()
            }
        }
        if (changed) main.post { relayout() }
        exec.execute { measureFrom(end) }
    }

    // ---------- layout ----------
    private fun relayout() {
        if (!sized || width == 0) return
        val anchor = currentPage(); val frac = if (tops[pageCount] > 0) (sy / zoom - tops[anchor]) / max(1f, pageH(anchor)) else 0f
        val maxW = pw.max()
        fit = (width - 2 * gap) / maxW
        var y = gap
        for (i in 0 until pageCount) { tops[i] = y; y += ph[i] * fit + gap }
        tops[pageCount] = y
        cache.evictAll(); patches = emptyList()
        if (pendingPage >= 0) { val p = pendingPage; pendingPage = -1; scrollToPage(p) }
        else { sy = (tops[anchor] + frac * pageH(anchor)) * zoom; clamp() }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { relayout() }

    private fun pageH(i: Int) = ph[i] * fit
    private fun pageLeft(i: Int) = (width - pw[i] * fit) / 2f
    private fun pageRect(i: Int) = RectF(pageLeft(i), tops[i], pageLeft(i) + pw[i] * fit, tops[i] + pageH(i))
    private fun maxX() = max(0f, width * zoom - width)
    private fun maxY() = max(0f, tops[pageCount] * zoom - height)
    private fun clamp() { sx = sx.coerceIn(0f, maxX()); sy = sy.coerceIn(0f, maxY()) }

    private fun pageAt(docY: Float): Int {
        var lo = 0; var hi = pageCount - 1
        while (lo < hi) { val m = (lo + hi + 1) / 2; if (tops[m] <= docY) lo = m else hi = m - 1 }
        return lo
    }

    fun currentPage(): Int = if (!sized) max(0, pendingPage) else pageAt((sy + height / 2f) / zoom)

    fun scrollToPage(p: Int) {
        if (!sized || width == 0) { pendingPage = p; return }
        sy = (tops[p.coerceIn(0, pageCount - 1)] - gap) * zoom; clamp(); touch(); invalidate()
    }

    // ---------- desenho ----------
    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(C.BG)
        if (!sized) return
        val top = sy / zoom; val bottom = (sy + height) / zoom
        val first = pageAt(top); val last = pageAt(bottom)
        visFirst = first; visLast = last
        canvas.save(); canvas.translate(-sx, -sy); canvas.scale(zoom, zoom)
        for (i in first..last) {
            val r = pageRect(i)
            canvas.drawRect(r, paperPaint)
            val b = cache.get(i)
            if (b != null) canvas.drawBitmap(b, null, r, bmpPaint) else request(i)
            for (p in patches) if (p.page == i) canvas.drawBitmap(p.bmp, null, p.rect, bmpPaint)
            drawMatches(canvas, i, r)
        }
        canvas.restore()
        markRect?.let { canvas.drawRect(it, markPaint) }
        for (k in 1..2) { if (last + k < pageCount) request(last + k); if (first - k >= 0) request(first - k) }
        drawOverlay(canvas)
    }

    private fun drawOverlay(canvas: Canvas) {
        val age = SystemClock.uptimeMillis() - lastActivity
        if (age > 1500 && !draggingThumb) return
        val txt = "${currentPage() + 1} / $pageCount"
        val w = pillText.measureText(txt) + context.dp(24f); val h = context.dp(30f)
        val cx = width / 2f; val by = height - context.dp(24f)
        canvas.drawRoundRect(cx - w / 2, by - h, cx + w / 2, by, h / 2, h / 2, pillPaint)
        canvas.drawText(txt, cx, by - h / 2 - (pillText.ascent() + pillText.descent()) / 2, pillText)
        if (pageCount > 3 && maxY() > 0) {
            val th = context.dp(44f); val tw = context.dp(5f)
            val ty = (sy / maxY()) * (height - th)
            canvas.drawRoundRect(width - tw - context.dp(3f), ty, width - context.dp(3f), ty + th, tw, tw, thumbPaint)
        }
        postInvalidateDelayed(1600)
    }

    private fun touch() { lastActivity = SystemClock.uptimeMillis() }

    private fun request(i: Int) {
        if (i in pending || cache.get(i) != null) return
        pending.add(i)
        val w = max(1, (pw[i] * fit).toInt()); val h = max(1, (ph[i] * fit).toInt())
        exec.execute {
            if (closed) return@execute
            if (i < visFirst - 3 || i > visLast + 3) { main.post { pending.remove(i) }; return@execute }
            val bmp = runCatching {
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
                    b.eraseColor(0xFFFFFFFF.toInt())
                    renderer.openPage(i).use { renderPage(it, b, null) }
                }
            }.getOrNull()
            main.post { pending.remove(i); if (bmp != null && w == (pw[i] * fit).toInt()) { cache.put(i, bmp); invalidate() } }
        }
    }

    /** Depois que a tela para, com zoom, renderiza só o trecho visível na resolução real. */
    private val hiRes = Runnable {
        if (zoom < 1.15f || !sized) { if (patches.isNotEmpty()) { patches = emptyList(); invalidate() }; return@Runnable }
        val gen = ++patchGen
        val view = RectF(sx / zoom, sy / zoom, (sx + width) / zoom, (sy + height) / zoom)
        val z = zoom; val f = fit
        val jobs = (pageAt(view.top)..pageAt(view.bottom)).mapNotNull { i ->
            val r = pageRect(i); val inter = RectF(r)
            if (!inter.intersect(view)) null else Triple(i, inter, r)
        }
        exec.execute {
            val out = ArrayList<Patch>()
            for ((i, inter, r) in jobs) {
                if (closed || gen != patchGen) return@execute
                val bw = (inter.width() * z).toInt(); val bh = (inter.height() * z).toInt()
                if (bw <= 0 || bh <= 0) continue
                val b = runCatching { Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888) }.getOrNull() ?: continue
                b.eraseColor(0xFFFFFFFF.toInt())
                val m = Matrix().apply { setScale(f * z, f * z); postTranslate((r.left - inter.left) * z, (r.top - inter.top) * z) }
                renderer.openPage(i).use { renderPage(it, b, m) }
                out.add(Patch(i, inter, b))
            }
            main.post { if (gen == patchGen) { patches = out; invalidate() } }
        }
    }

    private fun scheduleHiRes() { removeCallbacks(hiRes); postDelayed(hiRes, 140) }

    /** Renderiza mostrando também as anotações (marca-texto, texto, carimbo) no Android 15+. */
    private fun renderPage(p: PdfRenderer.Page, b: Bitmap, m: Matrix?) {
        if (Build.VERSION.SDK_INT >= 35) renderWithAnnots(p, b, m) else p.render(b, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
    }

    @android.annotation.TargetApi(35)
    @android.annotation.SuppressLint("WrongConstant") // 8 e 16 são flags do Android 17, ausentes no SDK 35
    private fun renderWithAnnots(p: PdfRenderer.Page, b: Bitmap, m: Matrix?) {
        // texto(2) + marca-texto(4); no Android 17 também carimbo(8) e texto livre(16)
        val flags = android.graphics.pdf.RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS or android.graphics.pdf.RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS or
            (if (Build.VERSION.SDK_INT >= 37) 8 or 16 else 0)
        p.render(b, null, m, android.graphics.pdf.RenderParams.Builder(android.graphics.pdf.RenderParams.RENDER_MODE_FOR_DISPLAY).setRenderFlags(flags).build())
    }

    // ---------- edição (Android 17+: anotações gravadas no próprio PDF) ----------
    enum class Tool { NONE, SIGN, TEXT, MARK }
    var tool = Tool.NONE
        set(v) { field = v; markRect = null; invalidate() }
    val editSupported get() = Build.VERSION.SDK_INT >= 37
    var dirty = false; private set
    /** Assinatura normalizada (largura 1). */
    var signature: android.graphics.Path? = null
    var signatureAspect = 0.4f
    /** Pede o texto para a ferramenta Texto: (página, x, y em pontos). */
    var onTextRequest: ((Int, Float, Float) -> Unit)? = null
    var onEdited: (() -> Unit)? = null
    private class Op(val page: Int, val annot: Boolean, val id: Int)
    private val ops = ArrayList<Op>()
    val canUndo get() = ops.isNotEmpty()
    private var markRect: RectF? = null
    private var toolTapped = false
    private var markStart: android.graphics.PointF? = null
    private val markPaint = Paint().apply { color = 0x66FFEB3B }

    /** Ponto da tela → (página, x, y) em pontos da página. */
    private fun toPage(x: Float, y: Float): Triple<Int, Float, Float>? {
        if (!sized) return null
        val dx = (sx + x) / zoom; val dy = (sy + y) / zoom
        val i = pageAt(dy); val r = pageRect(i)
        if (!r.contains(dx, dy)) return null
        return Triple(i, (dx - r.left) / fit, (dy - r.top) / fit)
    }

    private fun refreshPage(i: Int) { cache.remove(i); patches = patches.filter { it.page != i }; invalidate(); scheduleHiRes() }

    private fun commit(page: Int, annot: Boolean, add: (PdfRenderer.Page) -> Int) {
        exec.execute {
            val id = runCatching { renderer.openPage(page).use { add(it) } }.getOrElse { -1 }
            main.post {
                if (id >= 0) { ops.add(Op(page, annot, id)); dirty = true; refreshPage(page); onEdited?.invoke() }
                else android.widget.Toast.makeText(context, "Não consegui editar esta página", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

        private fun placeSignature(page: Int, x: Float, y: Float) {
        val sig = signature ?: return
        val w = min(pw[page] * 0.38f, 200f); val h = w * signatureAspect
        val path = android.graphics.Path(sig)
        path.transform(Matrix().apply { setScale(w, w); postTranslate(x - w / 2, y - h / 2) })
        commit(page, false) { p -> Pdf37.addPath(p, path, 0xFF1A2A6C.toInt(), 1.4f) }
    }

        fun addText(page: Int, x: Float, y: Float, text: String) {
        if (text.isBlank()) return
        val lines = text.split('\n'); val wpt = (lines.maxOf { it.length } * 6.2f + 10f).coerceAtMost(pw[page] - x); val hpt = lines.size * 15f + 6f
        commit(page, true) { p -> Pdf37.addFreeText(p, RectF(x, y - 8f, x + wpt, y - 8f + hpt), text, 0xFF111111.toInt()) }
    }

        private fun addHighlight(page: Int, r: RectF) {
        commit(page, true) { p -> Pdf37.addHighlight(p, r, 0x80FFEB3B.toInt()) }
    }

        fun undo() {
        val op = ops.removeLastOrNull() ?: return
        exec.execute {
            runCatching { renderer.openPage(op.page).use { Pdf37.remove(it, op.annot, op.id) } }
            main.post { dirty = ops.isNotEmpty(); refreshPage(op.page); onEdited?.invoke() }
        }
    }

    /** Grava o PDF com as edições em [file] (na thread do renderizador). */
    @android.annotation.TargetApi(35)
    fun writeTo(file: java.io.File, done: (Throwable?) -> Unit) {
        exec.execute {
            val err = runCatching {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE).use { renderer.write(it, false) }
            }.exceptionOrNull()
            main.post { if (err == null) dirty = false; done(err) }
        }
    }

    /** Toques das ferramentas; devolve true se consumiu o gesto. */
    private fun toolTouch(ev: MotionEvent): Boolean {
        if (tool == Tool.NONE || ev.pointerCount > 1) return false
        when (tool) {
            Tool.MARK -> {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { markStart = android.graphics.PointF(ev.x, ev.y); markRect = null }
                    MotionEvent.ACTION_MOVE -> markStart?.let { st -> markRect = RectF(min(st.x, ev.x), min(st.y, ev.y), max(st.x, ev.x), max(st.y, ev.y)); invalidate() }
                    MotionEvent.ACTION_UP -> {
                        val r = markRect; val st = markStart; markRect = null; markStart = null; invalidate()
                        if (r != null && st != null && r.width() > 12) {
                            val a = toPage(r.left, st.y) ?: toPage(r.left, r.centerY()); val b = toPage(r.right, ev.y) ?: toPage(r.right, r.centerY())
                            if (a != null && b != null && a.first == b.first && Build.VERSION.SDK_INT >= 37) {
                                val hLine = max(12f, kotlin.math.abs(b.third - a.third))
                                val top = min(a.third, b.third) - if (kotlin.math.abs(b.third - a.third) < 12f) 6f else 0f
                                addHighlight(a.first, RectF(min(a.second, b.second), top, max(a.second, b.second), top + hLine))
                            }
                        }
                    }
                }
                return true
            }
            Tool.SIGN, Tool.TEXT -> {
                if (ev.actionMasked == MotionEvent.ACTION_UP && ev.eventTime - ev.downTime < 400) {
                    val t = toPage(ev.x, ev.y) ?: return true
                    if (Build.VERSION.SDK_INT >= 37) { if (tool == Tool.SIGN) placeSignature(t.first, t.second, t.third) else onTextRequest?.invoke(t.first, t.second, t.third) }
                    toolTapped = true; tool = Tool.NONE; onEdited?.invoke()
                }
                // deixa rolar e dar zoom normalmente; só o toque curto posiciona
                return false
            }
            else -> return false
        }
    }

    // ---------- gestos ----------
    private val gd = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { scroller.forceFinished(true); return true }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            sx += dx; sy += dy; clamp(); touch(); invalidate(); return true
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            scroller.fling(sx.toInt(), sy.toInt(), -vx.toInt(), -vy.toInt(), 0, maxX().toInt(), 0, maxY().toInt())
            postInvalidateOnAnimation(); return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean { animateZoom(if (zoom < 1.5f) 2.5f else 1f, e.x, e.y); return true }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { if (!toolTapped) onTap?.invoke(); toolTapped = false; return true }
    })
    private val sgd = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { zoomAround(zoom * d.scaleFactor, d.focusX, d.focusY); return true }
    }).apply { isQuickScaleEnabled = false }

    private fun zoomAround(nz: Float, fx: Float, fy: Float) {
        val z = nz.coerceIn(1f, 6f)
        val dx = (sx + fx) / zoom; val dy = (sy + fy) / zoom
        zoom = z; sx = dx * z - fx; sy = dy * z - fy; clamp(); touch(); invalidate()
    }

    private fun animateZoom(target: Float, fx: Float, fy: Float) {
        ValueAnimator.ofFloat(zoom, target).apply {
            duration = 220; interpolator = DecelerateInterpolator()
            addUpdateListener { zoomAround(it.animatedValue as Float, fx, fy) }
            start()
        }
        postDelayed({ scheduleHiRes() }, 240)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val thumbZone = pageCount > 3 && ev.x > width - context.dp(36f) && SystemClock.uptimeMillis() - lastActivity < 1500
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && thumbZone) {
            val th = context.dp(44f); val ty = (sy / max(1f, maxY())) * (height - th)
            if (ev.y in ty - th..ty + 2 * th) { draggingThumb = true; scroller.forceFinished(true) }
        }
        if (draggingThumb) {
            val th = context.dp(44f)
            sy = ((ev.y - th / 2) / (height - th)).coerceIn(0f, 1f) * maxY(); touch(); invalidate()
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) { draggingThumb = false; scheduleHiRes() }
            return true
        }
        if (toolTouch(ev) && tool == Tool.MARK) return true
        sgd.onTouchEvent(ev)
        if (!sgd.isInProgress) gd.onTouchEvent(ev)
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) scheduleHiRes()
        return true
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            sx = scroller.currX.toFloat(); sy = scroller.currY.toFloat(); clamp(); touch()
            postInvalidateOnAnimation()
            if (scroller.isFinished) scheduleHiRes()
        }
    }

    // ---------- busca ----------
    private class Match(val page: Int, val rects: List<RectF>)
    private val matches = ArrayList<Match>()
    private var cur = -1
    private var searchGen = 0

    private fun drawMatches(canvas: Canvas, i: Int, r: RectF) {
        if (matches.isEmpty()) return
        for ((k, m) in matches.withIndex()) {
            if (m.page != i) continue
            for (b in m.rects) canvas.drawRect(r.left + b.left * fit, r.top + b.top * fit, r.left + b.right * fit, r.top + b.bottom * fit,
                if (k == cur) hlCurPaint else hlPaint)
        }
    }

    val searchSupported get() = Build.VERSION.SDK_INT >= 35

    val searchable = object : Searchable {
        override fun search(q: String, cb: (Int, Boolean) -> Unit) {
            clearSearch()
            if (!searchSupported || q.isBlank()) { cb(0, true); return }
            val gen = ++searchGen
            fun step(page: Int) {
                if (closed || gen != searchGen) return
                if (page >= pageCount) { main.post { if (gen == searchGen) cb(matches.size, true) }; return }
                val found = runCatching {
                    renderer.openPage(page).use { p -> searchPage(p, q) }
                }.getOrDefault(emptyList())
                main.post {
                    if (gen != searchGen) return@post
                    found.forEach { matches.add(Match(page, it)) }
                    if (cur < 0 && matches.isNotEmpty()) { cur = 0; showMatch() }
                    cb(matches.size, false); if (found.isNotEmpty()) invalidate()
                }
                exec.execute { step(page + 1) }
            }
            exec.execute { step(0) }
        }

        override fun step(dir: Int): Int {
            if (matches.isEmpty()) return -1
            cur = (cur + dir + matches.size) % matches.size; showMatch(); return cur
        }

        override fun clearSearch() { searchGen++; matches.clear(); cur = -1; invalidate() }
    }

    @android.annotation.TargetApi(35)
    private fun searchPage(p: PdfRenderer.Page, q: String): List<List<RectF>> = p.searchText(q).map { it.bounds }

    private fun showMatch() {
        val m = matches.getOrNull(cur) ?: return
        val b = m.rects.firstOrNull() ?: return
        val r = pageRect(m.page)
        val docY = r.top + b.top * fit; val docX = r.left + b.left * fit
        sy = docY * zoom - height / 3f
        if (zoom > 1f) sx = docX * zoom - width / 4f
        clamp(); touch(); invalidate(); scheduleHiRes()
    }

    fun release() {
        closed = true; removeCallbacks(hiRes)
        exec.execute { runCatching { renderer.close() }; runCatching { pfd.close() } }
        exec.shutdown()
    }
}
