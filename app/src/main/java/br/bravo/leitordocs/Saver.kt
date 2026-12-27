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
            if (android.os.Build.VERSION.SDK_INT < 29) return saveLegacy(c, tmp, name)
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

    /** Android 7–9: grava direto em Download/Bravo Office (pede WRITE_EXTERNAL_STORAGE antes). */
    @Suppress("DEPRECATION")
    private fun saveLegacy(c: Context, tmp: File, name: String): Result {
        val dir = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "Bravo Office").apply { mkdirs() }
        var f = File(dir, name); var n = 2
        val base = name.substringBeforeLast('.'); val ext = name.substringAfterLast('.', "")
        while (f.exists()) { f = File(dir, "$base ($n)" + if (ext.isEmpty()) "" else ".$ext"); n++ }
        tmp.inputStream().use { i -> f.outputStream().use { i.copyTo(it) } }
        android.media.MediaScannerConnection.scanFile(c, arrayOf(f.absolutePath), null, null)
        return Result(androidx.core.content.FileProvider.getUriForFile(c, "${c.packageName}.files", f), false, f.name)
    }

    val needsStoragePermission get() = android.os.Build.VERSION.SDK_INT < 29

    fun stamp(): String = java.text.SimpleDateFormat("yyyy-MM-dd HH'h'mm", java.util.Locale("pt", "BR")).format(java.util.Date())

    const val MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    const val MIME_XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
}
