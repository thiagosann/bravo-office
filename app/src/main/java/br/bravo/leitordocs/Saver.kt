package br.bravo.leitordocs

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import java.io.OutputStream

/**
 * Salvar: grava primeiro num arquivo temporário (se der erro, o original fica intacto) e depois
 * tenta sobrescrever o original. Se o app de origem não deixa (WhatsApp, e-mail…), salva uma cópia
 * em Download/Bravo Office e devolve a nova Uri (as próximas gravações vão nela).
 */
object Saver {
    class Result(val uri: Uri, val overwritten: Boolean, val name: String)

    fun save(c: Context, original: Uri?, name: String, mime: String, allowOverwrite: Boolean, write: (OutputStream) -> Unit): Result {
        val tmp = File(c.cacheDir, "save-${System.nanoTime()}.tmp")
        try {
            tmp.outputStream().use { write(it) }
            if (allowOverwrite && original != null) {
                val ok = runCatching {
                    c.contentResolver.openOutputStream(original, "wt")!!.use { o -> tmp.inputStream().use { it.copyTo(o) } }
                }.isSuccess
                if (ok) return Result(original, true, name)
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Bravo Office")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = c.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("não consegui criar o arquivo")
            c.contentResolver.openOutputStream(uri, "w")!!.use { o -> tmp.inputStream().use { it.copyTo(o) } }
            c.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return Result(uri, false, DocLoader.displayName(c, uri).ifEmpty { name })
        } finally { tmp.delete() }
    }

    fun stamp(): String = java.text.SimpleDateFormat("yyyy-MM-dd HH'h'mm", java.util.Locale("pt", "BR")).format(java.util.Date())

    const val MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    const val MIME_XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
}
