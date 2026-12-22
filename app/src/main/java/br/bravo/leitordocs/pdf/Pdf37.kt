package br.bravo.leitordocs.pdf

import android.graphics.Path
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer

/**
 * Edição nativa de PDF do Android 17 (API 37: android.graphics.pdf.component), chamada por reflexão
 * porque o AGP 8.7 não compila contra a API 37. Só usar com SDK_INT >= 37.
 */
object Pdf37 {
    private const val PKG = "android.graphics.pdf.component."
    private val annotCls by lazy { Class.forName(PKG + "PdfAnnotation") }
    private val objCls by lazy { Class.forName(PKG + "PdfPageObject") }
    private val pageCls = PdfRenderer.Page::class.java

    fun addPath(page: PdfRenderer.Page, path: Path, color: Int, width: Float): Int {
        val c = Class.forName(PKG + "PdfPagePathObject")
        val o = c.getConstructor(Path::class.java).newInstance(path)
        c.getMethod("setStrokeColor", Int::class.javaPrimitiveType).invoke(o, color)
        c.getMethod("setStrokeWidth", Float::class.javaPrimitiveType).invoke(o, width)
        c.getMethod("setRenderMode", Int::class.javaPrimitiveType).invoke(o, c.getField("RENDER_MODE_STROKE").getInt(null))
        return pageCls.getMethod("addPageObject", objCls).invoke(page, o) as Int
    }

    fun addFreeText(page: PdfRenderer.Page, r: RectF, text: String, color: Int): Int {
        val c = Class.forName(PKG + "FreeTextAnnotation")
        val a = c.getConstructor(RectF::class.java, String::class.java).newInstance(r, text)
        c.getMethod("setTextColor", Int::class.javaPrimitiveType).invoke(a, color)
        c.getMethod("setBackgroundColor", Int::class.javaPrimitiveType).invoke(a, 0)
        return pageCls.getMethod("addPageAnnotation", annotCls).invoke(page, a) as Int
    }

    fun addHighlight(page: PdfRenderer.Page, r: RectF, color: Int): Int {
        val c = Class.forName(PKG + "HighlightAnnotation")
        val a = c.getConstructor(List::class.java).newInstance(listOf(r))
        c.getMethod("setColor", Int::class.javaPrimitiveType).invoke(a, color)
        return pageCls.getMethod("addPageAnnotation", annotCls).invoke(page, a) as Int
    }

    fun remove(page: PdfRenderer.Page, annot: Boolean, id: Int) {
        pageCls.getMethod(if (annot) "removePageAnnotation" else "removePageObject", Int::class.javaPrimitiveType).invoke(page, id)
    }
}
