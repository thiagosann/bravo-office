package br.bravo.leitordocs

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import br.bravo.leitordocs.docx.Block
import br.bravo.leitordocs.docx.DocxParser
import br.bravo.leitordocs.ole.Cfb
import br.bravo.leitordocs.ole.DocText
import br.bravo.leitordocs.sheet.CsvSource
import br.bravo.leitordocs.sheet.SheetSource
import br.bravo.leitordocs.sheet.XlsSource
import br.bravo.leitordocs.sheet.XlsxSource
import java.io.File
import java.util.zip.ZipFile

sealed class Loaded {
    class Pdf(val renderer: PdfRenderer, val pfd: ParcelFileDescriptor) : Loaded()
    class Doc(val blocks: List<Block>, val zip: ZipFile?) : Loaded()
    class Sheet(val source: SheetSource) : Loaded()
    class Failed(val msg: String) : Loaded()
}

object DocLoader {
    fun displayName(c: Context, uri: Uri): String {
        if (uri.scheme == "content") runCatching {
            c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) return it.getString(0) ?: "" }
        }
        return Uri.decode(uri.lastPathSegment ?: "documento").substringAfterLast('/')
    }

    fun load(c: Context, uri: Uri, mime: String?, name: String): Loaded = try {
        val lower = name.lowercase()
        // PDF: tenta abrir direto pelo descritor (sem copiar) para a 1ª página sair na hora.
        if (mime == "application/pdf" || lower.endsWith(".pdf")) runCatching {
            val pfd = c.contentResolver.openFileDescriptor(uri, "r")!!
            try { return Loaded.Pdf(PdfRenderer(pfd), pfd) } catch (e: Exception) { pfd.close(); if (e is SecurityException) throw e }
        }.onFailure { if (it is SecurityException) return Loaded.Failed("PDF protegido por senha (ainda não suportado).") }
        val f = copyToCache(c, uri, lower.substringAfterLast('.', "bin"))
        val head = ByteArray(8).also { b -> f.inputStream().use { it.read(b) } }
        when {
            head[0] == '%'.code.toByte() && head[1] == 'P'.code.toByte() -> {
                val pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
                try { Loaded.Pdf(PdfRenderer(pfd), pfd) } catch (e: SecurityException) { pfd.close(); Loaded.Failed("PDF protegido por senha (ainda não suportado).") }
            }
            head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() -> {
                val z = ZipFile(f)
                when {
                    z.getEntry("word/document.xml") != null -> Loaded.Doc(DocxParser(z).parse(), z)
                    z.getEntry("xl/workbook.xml") != null -> Loaded.Sheet(XlsxSource(z))
                    z.getEntry("ppt/presentation.xml") != null -> { z.close(); Loaded.Failed("Apresentações (PowerPoint) ainda não são suportadas.") }
                    else -> { z.close(); Loaded.Failed("Formato não reconhecido.") }
                }
            }
            (head[0].toInt() and 0xFF) == 0xD0 && (head[1].toInt() and 0xFF) == 0xCF -> {
                val cfb = Cfb(f.readBytes())
                when {
                    cfb.has("EncryptedPackage") -> Loaded.Failed("Arquivo protegido por senha (ainda não suportado).")
                    cfb.has("WordDocument") -> Loaded.Doc(DocText.parse(cfb), null)
                    cfb.has("Workbook") || cfb.has("Book") -> Loaded.Sheet(XlsSource(cfb))
                    else -> Loaded.Failed("Formato Office antigo não reconhecido.")
                }
            }
            lower.endsWith(".csv") || lower.endsWith(".tsv") || mime?.contains("csv") == true || mime?.startsWith("text/") == true ->
                Loaded.Sheet(CsvSource(f, name))
            else -> Loaded.Failed("Formato não suportado.")
        }
    } catch (e: OutOfMemoryError) {
        Loaded.Failed("Arquivo grande demais para a memória do aparelho.")
    } catch (e: Exception) {
        Loaded.Failed("Não consegui abrir: ${e.message ?: e.javaClass.simpleName}")
    }

    private fun copyToCache(c: Context, uri: Uri, ext: String): File {
        val dir = File(c.cacheDir, "open").apply { mkdirs() }
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { if (now - it.lastModified() > 6 * 3600_000L) it.delete() }
        val f = File(dir, "$now.${ext.take(5)}")
        val input = if (uri.scheme == "file") File(uri.path!!).inputStream() else c.contentResolver.openInputStream(uri) ?: error("sem acesso ao arquivo")
        input.use { i -> f.outputStream().use { o -> i.copyTo(o, 256 * 1024) } }
        return f
    }
}
