package br.bravo.leitordocs

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import java.io.OutputStream

/** Fotos (digitalização da Câmera Bravo ou imagens da galeria) → um PDF, uma página por imagem. */
object ImagesToPdf {
    fun write(c: Context, uris: List<Uri>, out: OutputStream) {
        val doc = PdfDocument()
        try {
            uris.forEachIndexed { i, u ->
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                c.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, o) }
                if (o.outWidth <= 0) return@forEachIndexed
                var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= 2200) s *= 2
                val bmp = c.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) } ?: return@forEachIndexed
                // largura A4 (595 pt), altura pela proporção da foto (sem tarja branca)
                val w = 595; val h = (595f * bmp.height / bmp.width).toInt().coerceIn(200, 1800)
                val page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, i + 1).create())
                page.canvas.drawColor(Color.WHITE)
                page.canvas.drawBitmap(bmp, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
                doc.finishPage(page); bmp.recycle()
            }
            if (doc.pages.isEmpty()) error("nenhuma imagem válida")
            doc.writeTo(out)
        } finally { doc.close() }
    }
}
