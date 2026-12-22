package br.bravo.leitordocs.docx

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.LeadingMarginSpan
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.ListView
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import br.bravo.leitordocs.C
import br.bravo.leitordocs.Searchable
import br.bravo.leitordocs.dp
import br.bravo.leitordocs.dpi
import java.util.concurrent.Executors
import java.util.zip.ZipFile

/** Mostra os blocos em lista reciclada (rola liso mesmo em documentos longos). Pinça muda o tamanho da letra. */
class DocView(ctx: Context, blocks0: List<Block>, private val zip: ZipFile?) : ListView(ctx) {
    private val blocks = blocks0.toMutableList()
    /** true = .docx original: grava só os parágrafos editados. false = .doc/novo: gera um .docx com o texto todo. */
    val patchMode = zip != null
    private val edits = HashMap<Int, CharSequence>()
    var dirty = false; private set
    var editingPos = -1
        set(v) { field = v; invalidateViews() }
    /** Chamado ao tocar num parágrafo editável (posição na lista). */
    var onEditRequest: ((Int, Block.Para) -> Unit)? = null
    var onNotEditable: (() -> Unit)? = null
    private var scale = 1f
    private val imgExec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val imgCache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val failed = HashSet<String>()
    private val editBg = GradientDrawable().apply { setColor(0xFFFBF6F1.toInt()); setStroke(ctx.dpi(2), C.BRONZE); cornerRadius = ctx.dp(8f) }

    // busca: (bloco, início, tamanho)
    private val matches = ArrayList<IntArray>()
    private var cur = -1

    init {
        setBackgroundColor(0xFFFFFFFF.toInt()); divider = null; dividerHeight = 0
        setPadding(ctx.dpi(18), ctx.dpi(12), ctx.dpi(18), ctx.dpi(40)); clipToPadding = false
        isFastScrollEnabled = blocks.size > 60
        selector = GradientDrawable().apply { setColor(0) }
        adapter = Adapter()
        setOnItemClickListener { _, _, pos, _ ->
            val b = blocks[pos]
            if (b is Block.Para && b.pIdx >= 0) onEditRequest?.invoke(pos, b) else onNotEditable?.invoke()
        }
    }

    /** Aplica o texto editado ao parágrafo [pos] (mostra na hora; grava no salvar). */
    fun applyEdit(pos: Int, newRaw: CharSequence) {
        val b = blocks[pos] as? Block.Para ?: return
        edits[b.pIdx] = android.text.SpannableStringBuilder(newRaw)
        val disp = android.text.SpannableStringBuilder(newRaw)
        val label = if (newRaw.isEmpty()) null else b.label
        label?.let { disp.insert(0, it) }
        if (b.heading > 0 && disp.isNotEmpty()) {
            disp.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, disp.length, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
            disp.setSpan(android.text.style.RelativeSizeSpan(when (b.heading) { 1 -> 1.55f; 2 -> 1.3f; 3 -> 1.15f; else -> 1.05f }), 0, disp.length, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
        }
        blocks[pos] = Block.Para(disp, b.align, b.indent, b.heading, b.pIdx, android.text.SpannableStringBuilder(newRaw), b.label)
        dirty = true; invalidateViews()
    }

    /** Novo parágrafo vazio depois de [pos] (só no modo .doc/novo). */
    fun addAfter(pos: Int): Int {
        val next = (blocks.filterIsInstance<Block.Para>().maxOfOrNull { it.pIdx } ?: -1) + 1
        blocks.add(pos + 1, Block.Para("", 0, 0f, 0, next, "", null)); dirty = true; invalidateViews(); return pos + 1
    }

    fun write(out: java.io.OutputStream) {
        if (patchMode) DocxEditor.writeEdited(zip!!, out, edits)
        else MiniDocx.write(out, blocks.filterIsInstance<Block.Para>().map { it.raw ?: it.text })
    }

    fun markSaved() { dirty = false }

    private val sgd = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val ns = (scale * d.scaleFactor).coerceIn(0.7f, 2.6f)
            if (kotlin.math.abs(ns - scale) > 0.04f) { scale = ns; invalidateViews() }
            return true
        }
    })

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        sgd.onTouchEvent(ev)
        if (sgd.isInProgress) { val c = MotionEvent.obtain(ev); c.action = MotionEvent.ACTION_CANCEL; super.dispatchTouchEvent(c); c.recycle(); return true }
        return super.dispatchTouchEvent(ev)
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = blocks.size
        override fun getItem(p: Int) = blocks[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getViewTypeCount() = 3
        override fun getItemViewType(p: Int) = when (blocks[p]) { is Block.Para -> 0; is Block.Img -> 1; is Block.Table -> 2 }
        override fun isEnabled(position: Int) = true

        override fun getView(pos: Int, convert: View?, parent: ViewGroup): View = when (val b = blocks[pos]) {
            is Block.Para -> para(pos, b, convert as? TextView)
            is Block.Img -> image(b, convert as? ImageView)
            is Block.Table -> table(b, convert as? HorizontalScrollView)
        }
    }

    private fun para(pos: Int, b: Block.Para, cv: TextView?): TextView {
        val tv = cv ?: TextView(context).apply { setTextColor(0xFF1A1A1A.toInt()); setLineSpacing(0f, 1.15f); setTextIsSelectable(false) }
        tv.textSize = 16f * scale
        tv.gravity = when (b.align) { 1 -> Gravity.CENTER_HORIZONTAL; 2 -> Gravity.END; else -> Gravity.START }
        val top = if (b.heading > 0) context.dpi(10) else 0
        tv.setPadding(0, top, 0, context.dpi(if (b.text.isEmpty()) 2 else 8))
        var text: CharSequence = b.text
        val mine = matches.withIndex().filter { it.value[0] == pos }
        if (b.indent > 0 || mine.isNotEmpty()) {
            val s = SpannableString(b.text)
            if (b.indent > 0) s.setSpan(LeadingMarginSpan.Standard(context.dp(b.indent.coerceAtMost(150f)).toInt()), 0, s.length, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
            for ((k, m) in mine) s.setSpan(BackgroundColorSpan(if (k == cur) C.HILITE_CUR else C.HILITE), m[1], m[1] + m[2], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text = s
        }
        tv.text = text
        tv.background = if (pos == editingPos) editBg else null
        return tv
    }

    private fun image(b: Block.Img, cv: ImageView?): ImageView {
        val iv = cv ?: ImageView(context).apply { adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(0, context.dpi(6), 0, context.dpi(6)) }
        iv.tag = b.path
        val bmp = imgCache.get(b.path)
        iv.setImageBitmap(bmp)
        iv.minimumHeight = if (bmp == null && b.path !in failed) context.dpi(120) else 0
        if (bmp == null && b.path !in failed && zip != null) {
            val target = width.coerceAtLeast(720)
            imgExec.execute {
                val decoded = runCatching { decode(b.path, target) }.getOrNull()
                main.post {
                    if (decoded == null) failed.add(b.path) else imgCache.put(b.path, decoded)
                    if (iv.tag == b.path) { iv.setImageBitmap(decoded); iv.minimumHeight = 0 }
                }
            }
        }
        return iv
    }

    private fun decode(path: String, target: Int): Bitmap? {
        val z = zip ?: return null; val e = z.getEntry(path) ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        z.getInputStream(e).use { BitmapFactory.decodeStream(it, null, o) }
        if (o.outWidth <= 0) return null
        var s = 1; while (o.outWidth / (s * 2) >= target) s *= 2
        return z.getInputStream(e).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) }
    }

    private fun table(b: Block.Table, cv: HorizontalScrollView?): HorizontalScrollView {
        val hs = cv ?: HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = true; setPadding(0, context.dpi(4), 0, context.dpi(10))
            addView(TableLayout(context))
            layoutParams = AbsListView.LayoutParams(AbsListView.LayoutParams.MATCH_PARENT, AbsListView.LayoutParams.WRAP_CONTENT)
        }
        val tl = hs.getChildAt(0) as TableLayout
        tl.removeAllViews()
        val border = GradientDrawable().apply { setColor(0xFFFFFFFF.toInt()); setStroke(1, 0xFFBBBBBB.toInt()) }
        val head = GradientDrawable().apply { setColor(0xFFF3ECE5.toInt()); setStroke(1, 0xFFBBBBBB.toInt()) }
        b.rows.forEachIndexed { ri, row ->
            val tr = TableRow(context)
            row.forEach { cell ->
                tr.addView(TextView(context).apply {
                    text = cell; textSize = 14f * scale; setTextColor(0xFF1A1A1A.toInt())
                    maxWidth = context.dpi(260); setPadding(context.dpi(8), context.dpi(6), context.dpi(8), context.dpi(6))
                    background = if (ri == 0) head else border
                })
            }
            tl.addView(tr)
        }
        return hs
    }

    val searchable = object : Searchable {
        override fun search(q: String, cb: (Int, Boolean) -> Unit) {
            matches.clear(); cur = -1
            if (q.isNotBlank()) blocks.forEachIndexed { i, b ->
                val t = when (b) { is Block.Para -> b.text.toString(); is Block.Table -> b.rows.joinToString(" ") { it.joinToString(" ") }; else -> "" }
                var k = t.indexOf(q, ignoreCase = true)
                while (k >= 0) { matches.add(intArrayOf(i, k, q.length)); k = t.indexOf(q, k + q.length, ignoreCase = true) }
            }
            if (matches.isNotEmpty()) { cur = 0; show() } else invalidateViews()
            cb(matches.size, true)
        }
        override fun step(dir: Int): Int { if (matches.isEmpty()) return -1; cur = (cur + dir + matches.size) % matches.size; show(); return cur }
        override fun clearSearch() { matches.clear(); cur = -1; invalidateViews() }
    }

    private fun show() { invalidateViews(); setSelectionFromTop(matches[cur][0], context.dpi(80)) }

    fun release() { imgExec.shutdownNow(); runCatching { zip?.close() } }
}
