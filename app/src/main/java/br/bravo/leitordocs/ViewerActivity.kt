package br.bravo.leitordocs

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import br.bravo.leitordocs.docx.Block
import br.bravo.leitordocs.docx.DocView
import br.bravo.leitordocs.pdf.PdfDocView
import br.bravo.leitordocs.pdf.SignaturePad
import br.bravo.leitordocs.sheet.MiniXlsx
import br.bravo.leitordocs.sheet.SheetData
import br.bravo.leitordocs.sheet.SheetSource
import br.bravo.leitordocs.sheet.SheetView
import br.bravo.leitordocs.sheet.XlsxSource
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.zip.ZipFile

/** Tela de leitura e edição: abre direto o arquivo vindo do "Abrir com" (WhatsApp, Arquivos, e-mail…). */
class ViewerActivity : Activity() {
    companion object {
        const val ACTION_SCAN = "br.bravo.office.action.SCAN"
        const val EXTRA_TITLE = "br.bravo.office.extra.TITLE"
        const val EXTRA_NEW = "novo"          // "doc" | "sheet"
        const val EXTRA_SIGN = "assinar"
    }

    private val io = Executors.newSingleThreadExecutor()
    private lateinit var root: LinearLayout
    private lateinit var top: LinearLayout
    private lateinit var title: TextView
    private lateinit var saveBtn: TextView
    private lateinit var searchBtn: TextView
    private lateinit var searchBar: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchCount: TextView
    private lateinit var content: FrameLayout
    private lateinit var bottom: LinearLayout

    private var uri: Uri? = null
    private var mime: String? = null
    private var docName = ""
    private var searchable: Searchable? = null
    private var pdf: PdfDocView? = null
    private var release: (() -> Unit)? = null
    private var loadGen = 0
    private var signOnOpen = false

    /** Como salvar o documento aberto. [produce] grava o resultado num arquivo (roda fora da tela). */
    private class SaveSpec(val mime: String, val name: String, val overwrite: Boolean, val reopen: Boolean,
                           val produce: (File) -> Unit, val markSaved: () -> Unit)
    private var saveSpec: SaveSpec? = null
    private var isDirty: () -> Boolean = { false }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        buildUi()
        open(intent)
        Updater.checkLater(this)
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        confirmDiscard { setIntent(i); open(i) }
    }

    private fun buildUi() {
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(C.BG) }
        top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(C.BAR); setPadding(dpi(4), 0, dpi(4), 0) }
        top.addView(barButton("‹", 30f) { confirmDiscard { finish() } })
        title = TextView(this).apply { setTextColor(C.TEXT); textSize = 16f; maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE; gravity = Gravity.CENTER_VERTICAL }
        top.addView(title, LinearLayout.LayoutParams(0, dpi(52), 1f))
        saveBtn = TextView(this).apply {
            text = "Salvar"; setTextColor(0xFF121212.toInt()); textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(C.BRONZE); cornerRadius = dp(10f) }
            setPadding(dpi(14), dpi(7), dpi(14), dpi(7)); visibility = View.GONE; setOnClickListener { save() }
        }
        top.addView(saveBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dpi(4) })
        searchBtn = barButton("⌕", 24f) { toggleSearch(true) }
        top.addView(searchBtn)
        top.addView(barButton("⋮", 22f) { menu(it()) })
        root.addView(top)

        searchBar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(C.BAR); visibility = View.GONE; setPadding(dpi(12), 0, dpi(4), dpi(6)) }
        searchInput = EditText(this).apply {
            hint = "Buscar no documento"; setHintTextColor(C.MUTED); setTextColor(C.TEXT); textSize = 15f; isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT; imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = GradientDrawable().apply { setColor(0xFF262626.toInt()); cornerRadius = dp(10f) }
            setPadding(dpi(12), dpi(8), dpi(12), dpi(8))
            setOnEditorActionListener { _, a, e -> if (a == EditorInfo.IME_ACTION_SEARCH || e?.keyCode == KeyEvent.KEYCODE_ENTER) { runSearch(); true } else false }
        }
        searchBar.addView(searchInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        searchCount = TextView(this).apply { setTextColor(C.MUTED); textSize = 13f; setPadding(dpi(8), 0, dpi(4), 0) }
        searchBar.addView(searchCount)
        searchBar.addView(barButton("˄", 20f) { stepSearch(-1) })
        searchBar.addView(barButton("˅", 20f) { stepSearch(1) })
        searchBar.addView(barButton("✕", 18f) { toggleSearch(false) })
        root.addView(searchBar)

        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(C.BAR) }
        root.addView(bottom)

        root.onBars(withIme = true) { l, t, r, b -> root.setPadding(l, t, r, b) }
        setContentView(root)
    }

    // barButton com acesso à própria view (para ancorar o menu)
    private fun barButton(label: String, size: Float, onClick: (() -> View) -> Unit): TextView {
        lateinit var tv: TextView
        tv = (this as Context).barButton(label, size) { onClick { tv } }
        return tv
    }

    private fun updateSave() { saveBtn.visibility = if (isDirty()) View.VISIBLE else View.GONE }

    // ---------- abrir ----------
    private fun open(i: Intent) {
        cleanup()
        signOnOpen = i.getBooleanExtra(EXTRA_SIGN, false)
        val novo = i.getStringExtra(EXTRA_NEW)
        if (novo != null) { openNew(novo); return }
        if (i.action == ACTION_SCAN || i.action == Intent.ACTION_SEND_MULTIPLE || (i.action == Intent.ACTION_SEND && i.type?.startsWith("image/") == true)) {
            openScan(i); return
        }
        val u = i.data ?: run { Toast.makeText(this, "Nenhum arquivo recebido", Toast.LENGTH_SHORT).show(); finish(); return }
        uri = u; mime = i.type ?: contentResolver.getType(u)
        docName = DocLoader.displayName(this, u)
        title.text = docName
        Recents.add(this, u, docName)
        spinner()
        val gen = ++loadGen
        io.execute {
            val r = DocLoader.load(applicationContext, u, mime, docName)
            runOnUiThread { if (gen != loadGen || isDestroyed) discard(r) else show(r) }
        }
    }

    private fun spinner() = content.addView(ProgressBar(this).apply { isIndeterminate = true }, FrameLayout.LayoutParams(dpi(40), dpi(40), Gravity.CENTER))

    private fun openNew(kind: String) {
        uri = null
        if (kind == "sheet") {
            docName = "Planilha ${Saver.stamp()}.xlsx"; mime = Saver.MIME_XLSX
            val f = File(File(cacheDir, "open").apply { mkdirs() }, "nova-${System.nanoTime()}.xlsx")
            f.outputStream().use { MiniXlsx.write(it, listOf("Planilha1" to SheetData())) }
            title.text = docName
            show(Loaded.Sheet(XlsxSource(ZipFile(f))))
        } else {
            docName = "Documento ${Saver.stamp()}.docx"; mime = Saver.MIME_DOCX
            title.text = docName
            show(Loaded.Doc(listOf(Block.Para("", 0, 0f, 0, 0, "", null)), null))
        }
    }

    /** Digitalização da Câmera Bravo (ou imagens compartilhadas) → PDF salvo em Download/Bravo Office e aberto. */
    private fun openScan(i: Intent) {
        if (!withStorage { openScan(i) }) return
        val uris = ArrayList<Uri>()
        i.clipData?.let { cd -> for (k in 0 until cd.itemCount) cd.getItemAt(k).uri?.let { uris.add(it) } }
        if (uris.isEmpty()) {
            @Suppress("DEPRECATION")
            (i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: (i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { arrayListOf(it) } ?: i.data?.let { arrayListOf(it) })?.let { uris.addAll(it) }
        }
        if (uris.isEmpty()) { Toast.makeText(this, "Nenhuma imagem recebida", Toast.LENGTH_SHORT).show(); finish(); return }
        val name = (i.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: "Digitalização ${Saver.stamp()}") + ".pdf"
        title.text = name; spinner()
        io.execute {
            val r = runCatching { Saver.save(applicationContext, null, name, "application/pdf", false) { ImagesToPdf.write(applicationContext, uris, it) } }
            runOnUiThread {
                r.onSuccess { res ->
                    Toast.makeText(this, "PDF salvo em Download/Bravo Office (${uris.size} pág.)", Toast.LENGTH_LONG).show()
                    open(Intent(Intent.ACTION_VIEW).setDataAndType(res.uri, "application/pdf"))
                }.onFailure { fail("Não consegui montar o PDF: ${it.message}") }
            }
        }
    }

    private fun discard(r: Loaded) = when (r) {
        is Loaded.Pdf -> { runCatching { r.renderer.close() }; runCatching { r.pfd.close() }; Unit }
        is Loaded.Doc -> { runCatching { r.zip?.close() }; Unit }
        is Loaded.Sheet -> r.source.close()
        is Loaded.Failed -> Unit
    }

    private fun baseName() = docName.substringBeforeLast('.').ifEmpty { "Documento" }

    private fun show(r: Loaded) {
        content.removeAllViews(); bottom.removeAllViews()
        when (r) {
            is Loaded.Pdf -> showPdf(r)
            is Loaded.Doc -> showDoc(r)
            is Loaded.Sheet -> showSheet(r.source)
            is Loaded.Failed -> fail(r.msg)
        }
        updateSave()
    }

    private fun fail(msg: String) {
        content.removeAllViews()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dpi(32), 0, dpi(32), 0) }
        box.addView(TextView(this).apply { text = msg; setTextColor(C.TEXT); textSize = 16f; gravity = Gravity.CENTER })
        box.addView(TextView(this).apply {
            text = "Abrir com outro app"; setTextColor(C.BRONZE); textSize = 15f; gravity = Gravity.CENTER; setPadding(0, dpi(24), 0, dpi(12))
            setOnClickListener { openWithOther() }
        })
        content.addView(box)
        searchBtn.visibility = View.GONE
    }

    // ---------- PDF ----------
    private fun showPdf(r: Loaded.Pdf) {
        if (r.renderer.pageCount == 0) { discard(r); fail("PDF sem páginas."); return }
        val v = PdfDocView(this, r.renderer, r.pfd)
        uri?.let { v.scrollToPage(Recents.page(this, it)) }
        v.onTap = { val vis = top.visibility == View.VISIBLE; top.visibility = if (vis) View.GONE else View.VISIBLE; if (vis) toggleSearch(false) }
        content.addView(v); pdf = v; searchable = v.searchable
        searchBtn.visibility = if (v.searchSupported) View.VISIBLE else View.GONE
        release = { uri?.let { u -> Recents.setPage(this, u, v.currentPage()) }; v.release() }
        isDirty = { v.dirty }
        saveSpec = SaveSpec("application/pdf", baseName().removeSuffix(" (editado)") + " (editado).pdf", overwrite = false, reopen = true,
            produce = { f -> val l = CountDownLatch(1); var err: Throwable? = null; v.writeTo(f) { err = it; l.countDown() }; l.await(); err?.let { throw it } },
            markSaved = {})
        if (v.editSupported) pdfTools(v)
        if (signOnOpen && v.editSupported) startSign(v)
    }

    private fun pdfTools(v: PdfDocView) {
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, dpi(2), 0, dpi(2)) }
        val items = ArrayList<TextView>()
        fun tool(icon: String, label: String, onClick: () -> Unit): TextView = TextView(this).apply {
            text = "$icon\n$label"; textSize = 12f; gravity = Gravity.CENTER; setTextColor(C.TEXT); setLineSpacing(0f, 1.1f)
            setPadding(0, dpi(6), 0, dpi(6)); setOnClickListener { onClick() }
        }.also { bar.addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)); items.add(it) }
        lateinit var mark: TextView; lateinit var undo: TextView
        fun refresh() {
            mark.setTextColor(if (v.tool == PdfDocView.Tool.MARK) C.BRONZE else C.TEXT)
            undo.alpha = if (v.canUndo) 1f else 0.35f
            if (v.dirty) top.visibility = View.VISIBLE
            updateSave()
        }
        tool("✎", "Assinar") { startSign(v) }.setOnLongClickListener { drawSignature(v); true }
        tool("T", "Texto") { v.tool = PdfDocView.Tool.TEXT; toast("Toque onde vai o texto") }
        mark = tool("▮", "Marcar") {
            v.tool = if (v.tool == PdfDocView.Tool.MARK) PdfDocView.Tool.NONE else PdfDocView.Tool.MARK
            if (v.tool == PdfDocView.Tool.MARK) toast("Passe o dedo sobre o trecho. Toque em Marcar de novo para sair.")
            refresh()
        }
        undo = tool("↶", "Desfazer") { if (Build.VERSION.SDK_INT >= 37) v.undo() }
        tool("☾", "Noite") { v.night = !v.night }
        v.onEdited = { refresh() }
        v.onTextRequest = { page, x, y ->
            val input = EditText(this).apply { hint = "Texto"; setPadding(dpi(20), dpi(12), dpi(20), dpi(12)) }
            AlertDialog.Builder(this).setTitle("Escrever no PDF").setView(input)
                .setPositiveButton("Colocar") { _, _ -> if (Build.VERSION.SDK_INT >= 37) v.addText(page, x, y, input.text.toString()) }
                .setNegativeButton("Cancelar", null).show()
            input.requestFocus()
        }
        refresh()
        bottom.addView(bar)
    }

    private fun startSign(v: PdfDocView) {
        val saved = getSharedPreferences("assinatura", MODE_PRIVATE).getString("traco", "") ?: ""
        val parsed = SignaturePad.parse(saved)
        if (parsed == null) { drawSignature(v); return }
        v.signature = parsed.first; v.signatureAspect = parsed.second
        v.tool = PdfDocView.Tool.SIGN
        toast("Toque onde vai a assinatura (segure Assinar para refazer)")
    }

    private fun drawSignature(v: PdfDocView) {
        val pad = SignaturePad(this)
        val box = FrameLayout(this).apply { setPadding(dpi(12), dpi(8), dpi(12), 0); addView(pad, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dpi(210))) }
        val d = AlertDialog.Builder(this).setTitle("Assine com o dedo").setView(box)
            .setPositiveButton("Usar", null).setNeutralButton("Limpar", null).setNegativeButton("Cancelar", null).show()
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { pad.clear() }
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (pad.isEmpty) return@setOnClickListener
            getSharedPreferences("assinatura", MODE_PRIVATE).edit().putString("traco", pad.serialize()).apply()
            d.dismiss(); startSign(v)
        }
    }

    // ---------- Word ----------
    private fun showDoc(r: Loaded.Doc) {
        val v = DocView(this, r.blocks, r.zip)
        content.addView(v); searchable = v.searchable; release = { v.release() }
        isDirty = { v.dirty }
        val name = if (v.patchMode) docName else baseName() + ".docx"
        saveSpec = SaveSpec(Saver.MIME_DOCX, name, overwrite = v.patchMode && uri != null, reopen = false,
            produce = { f -> f.outputStream().use { v.write(it) } }, markSaved = { v.markSaved() })
        v.onEditRequest = { pos, para -> docEditor(v, pos, para) }
        v.onNotEditable = { toast("Tabelas, imagens e caixas de texto ainda não são editáveis") }
        if (r.blocks.size == 1 && uri == null) v.post { docEditor(v, 0, r.blocks[0] as Block.Para) }
    }

    private fun docEditor(v: DocView, pos: Int, para: Block.Para) {
        bottom.removeAllViews(); v.editingPos = pos
        val edit = EditText(this).apply {
            setText(normalize(para.raw ?: para.text)); textSize = 16f; setTextColor(0xFF1A1A1A.toInt()); setBackgroundColor(0xFFFFFFFF.toInt())
            setPadding(dpi(14), dpi(10), dpi(14), dpi(10)); maxLines = 7; minLines = 2; gravity = Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val original = SpannableStringBuilder(edit.text)
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(6), dpi(2), dpi(8), dpi(2)) }
        fun btn(t: String, style: Int = Typeface.NORMAL, under: Boolean = false, onClick: () -> Unit) = TextView(this).apply {
            text = t; textSize = 18f; setTextColor(C.TEXT); typeface = Typeface.defaultFromStyle(style); gravity = Gravity.CENTER
            if (under) paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
            setOnClickListener { onClick() }
        }.also { bar.addView(it, LinearLayout.LayoutParams(dpi(46), dpi(44))) }
        btn("↶") { edit.text = SpannableStringBuilder(original); edit.setSelection(edit.text.length) }
        btn("B", Typeface.BOLD) { toggle(edit, { StyleSpan(Typeface.BOLD) }) { it is StyleSpan && it.style == Typeface.BOLD } }
        btn("I", Typeface.ITALIC) { toggle(edit, { StyleSpan(Typeface.ITALIC) }) { it is StyleSpan && it.style == Typeface.ITALIC } }
        btn("U", under = true) { toggle(edit, { UnderlineSpan() }) { it is UnderlineSpan } }
        btn("S̶") { toggle(edit, { StrikethroughSpan() }) { it is StrikethroughSpan } }
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(barButton("✕", 18f) { closeEditor(v, edit) })
        bar.addView(TextView(this).apply {
            text = "OK"; setTextColor(0xFF121212.toInt()); textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(C.BRONZE); cornerRadius = dp(10f) }; setPadding(dpi(16), dpi(7), dpi(16), dpi(7))
            setOnClickListener { v.applyEdit(pos, SpannableStringBuilder(edit.text)); closeEditor(v, edit); updateSave() }
        })
        bottom.addView(bar); bottom.addView(edit)
        edit.requestFocus(); edit.setSelection(edit.text.length)
        getSystemService(InputMethodManager::class.java).showSoftInput(edit, 0)
        v.postDelayed({ v.setSelectionFromTop(pos, dpi(40)) }, 350)
    }

    private fun closeEditor(v: DocView, edit: EditText) {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(edit.windowToken, 0)
        bottom.removeAllViews(); v.editingPos = -1
    }

    /** Separa negrito+itálico em dois spans, para o B e o I ligarem/desligarem independentes. */
    private fun normalize(t: CharSequence): SpannableStringBuilder {
        val s = SpannableStringBuilder(t)
        for (sp in s.getSpans(0, s.length, StyleSpan::class.java)) if (sp.style == Typeface.BOLD_ITALIC) {
            val a = s.getSpanStart(sp); val b = s.getSpanEnd(sp); s.removeSpan(sp)
            s.setSpan(StyleSpan(Typeface.BOLD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); s.setSpan(StyleSpan(Typeface.ITALIC), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return s
    }

    /** Liga/desliga um estilo no trecho selecionado (sem seleção: na palavra do cursor). */
    private fun toggle(e: EditText, make: () -> Any, isIt: (Any) -> Boolean) {
        val t = e.text as Spannable
        var a = e.selectionStart.coerceAtLeast(0); var b = e.selectionEnd.coerceAtLeast(0)
        if (a == b) { while (a > 0 && !t[a - 1].isWhitespace()) a--; while (b < t.length && !t[b].isWhitespace()) b++ }
        if (a >= b) return
        val spans = t.getSpans(a, b, Any::class.java).filter(isIt)
        val covered = (a until b).all { i -> spans.any { t.getSpanStart(it) <= i && t.getSpanEnd(it) > i } }
        if (covered) {
            for (sp in spans) {
                val st = t.getSpanStart(sp); val en = t.getSpanEnd(sp); t.removeSpan(sp)
                if (st < a) t.setSpan(make(), st, a, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (en > b) t.setSpan(make(), b, en, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } else t.setSpan(make(), a, b, Spanned.SPAN_EXCLUSIVE_INCLUSIVE)
    }

    // ---------- Planilha ----------
    private fun showSheet(src: SheetSource) {
        val sheet = SheetView(this)
        content.addView(sheet); searchable = sheet.searchable
        var cur = 0
        isDirty = { src.dirty }
        val name = if (src.canOverwrite) docName else baseName() + ".xlsx"
        saveSpec = SaveSpec(if (src.saveExt == "csv") "text/csv" else Saver.MIME_XLSX, name, overwrite = src.canOverwrite && uri != null, reopen = false,
            produce = { f -> f.outputStream().use { src.write(it) } }, markSaved = { src.markSaved() })

        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(10), dpi(8), dpi(10), dpi(8)) }
        val ref = TextView(this).apply { setTextColor(C.BRONZE); textSize = 13f; text = "—"; gravity = Gravity.CENTER }
        bar.addView(ref, LinearLayout.LayoutParams(dpi(50), LinearLayout.LayoutParams.WRAP_CONTENT))
        val input = EditText(this).apply {
            hint = "Toque numa célula"; setHintTextColor(C.MUTED); setTextColor(C.TEXT); textSize = 16f; isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            background = GradientDrawable().apply { setColor(0xFF262626.toInt()); cornerRadius = dp(10f) }
            setPadding(dpi(12), dpi(9), dpi(12), dpi(9)); isEnabled = false
        }
        bar.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        fun commit(dr: Int, dc: Int) {
            val r = sheet.selR; val c = sheet.selC; if (r < 0) return
            val d = runCatching { src.load(cur) }.getOrNull() ?: return
            val newV = input.text.toString()
            if (newV != (d.get(r, c) ?: "")) { src.edit(cur, r, c, newV); sheet.refreshCell(r, c); updateSave() }
            sheet.selectCell(r + dr, c + dc)
        }
        fun sq(t: String, onClick: () -> Unit) = TextView(this).apply {
            text = t; textSize = 18f; setTextColor(0xFF121212.toInt()); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(C.BRONZE); cornerRadius = dp(10f) }; setOnClickListener { onClick() }
        }.also { bar.addView(it, LinearLayout.LayoutParams(dpi(44), dpi(44)).apply { marginStart = dpi(8) }) }
        sq("⇥") { commit(0, 1) }
        sq("✓") { commit(1, 0) }
        input.setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_DONE) { commit(1, 0); true } else false }
        var lastSel = -1L
        sheet.onSelect = { r, c, v ->
            ref.text = "${SheetView.colName(c)}${r + 1}"
            // texto todo selecionado: digitar substitui (como no Excel); tocar no campo posiciona o cursor
            input.isEnabled = true; input.setText(v ?: ""); input.selectAll()
            val key = (r.toLong() shl 20) or c.toLong()
            if (key == lastSel || input.hasFocus()) { input.requestFocus(); getSystemService(InputMethodManager::class.java).showSoftInput(input, 0) }
            lastSel = key
        }
        bottom.addView(bar)

        val tabs = LinearLayout(this)
        val tabViews = ArrayList<TextView>()
        fun select(i: Int) {
            cur = i
            tabViews.forEachIndexed { k, t -> t.setTextColor(if (k == i) C.BRONZE else C.MUTED); t.background = if (k == i) GradientDrawable().apply { setColor(0xFF262626.toInt()); cornerRadius = dp(8f) } else null }
            io.execute { val d = runCatching { src.load(i) }; runOnUiThread { d.onSuccess { sheet.setData(it); ref.text = "—"; input.setText(""); input.isEnabled = false }.onFailure { toast("Erro na aba: ${it.message}") } } }
        }
        src.names.forEachIndexed { i, n ->
            val t = TextView(this).apply { text = n; textSize = 14f; setPadding(dpi(14), dpi(10), dpi(14), dpi(10)); setOnClickListener { select(i) } }
            tabViews.add(t); tabs.addView(t)
        }
        if (src.names.size > 1) bottom.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tabs) })
        if (src.names.isEmpty()) fail("Planilha sem abas.") else select(0)
        release = { src.close() }
    }

    // ---------- salvar ----------
    private fun save() {
        val spec = saveSpec ?: return
        if (!withStorage { save() }) return
        saveBtn.isEnabled = false; saveBtn.text = "Salvando…"
        val original = uri
        io.execute {
            val res = runCatching {
                val tmp = File(cacheDir, "out-${System.nanoTime()}")
                try {
                    spec.produce(tmp)
                    Saver.save(applicationContext, original, spec.name, spec.mime, spec.overwrite) { o -> tmp.inputStream().use { it.copyTo(o) } }
                } finally { tmp.delete() }
            }
            runOnUiThread {
                saveBtn.isEnabled = true; saveBtn.text = "Salvar"
                res.onSuccess { r ->
                    spec.markSaved()
                    toast(if (r.overwritten) "Salvo" else "Salvo em Download/Bravo Office: ${r.name}")
                    if (!r.overwritten) { uri = r.uri; docName = r.name; title.text = r.name; mime = spec.mime; Recents.add(this, r.uri, r.name)
                        saveSpec = SaveSpec(spec.mime, r.name, overwrite = !spec.reopen, reopen = spec.reopen, produce = spec.produce, markSaved = spec.markSaved) }
                    updateSave()
                    if (spec.reopen && !r.overwritten) open(Intent(Intent.ACTION_VIEW).setDataAndType(r.uri, spec.mime))
                }.onFailure { toast("Não consegui salvar: ${it.message}") }
            }
        }
    }

    // Android 7–9: gravar em Download exige pedir a permissão de armazenamento (uma vez).
    private var afterPermission: (() -> Unit)? = null
    private fun withStorage(then: () -> Unit): Boolean {
        if (!Saver.needsStoragePermission || checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED) return true
        afterPermission = then
        requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 7)
        return false
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        val next = afterPermission; afterPermission = null
        if (code == 7 && res.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) next?.invoke()
        else toast("Sem a permissão de armazenamento não dá para salvar em Download")
    }

    private fun confirmDiscard(then: () -> Unit) {
        if (!isDirty()) { then(); return }
        AlertDialog.Builder(this).setTitle("Salvar alterações?")
            .setPositiveButton("Salvar") { _, _ -> save() }
            .setNegativeButton("Descartar") { _, _ -> isDirty = { false }; then() }
            .setNeutralButton("Cancelar", null).show()
    }

    @Deprecated("Activity sem AndroidX: o voltar passa por aqui para perguntar se salva")
    override fun onBackPressed() { confirmDiscard { @Suppress("DEPRECATION") super.onBackPressed() } }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ---------- busca e menu ----------
    private fun toggleSearch(on: Boolean) {
        val imm = getSystemService(InputMethodManager::class.java)
        if (on) {
            top.visibility = View.VISIBLE
            searchBar.visibility = View.VISIBLE; searchInput.requestFocus(); imm.showSoftInput(searchInput, 0)
        } else {
            searchBar.visibility = View.GONE; imm.hideSoftInputFromWindow(searchInput.windowToken, 0)
            searchable?.clearSearch(); searchCount.text = ""
        }
    }

    private fun runSearch() {
        val q = searchInput.text.toString().trim()
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(searchInput.windowToken, 0)
        searchCount.text = "…"
        searchable?.search(q) { n, done -> searchCount.text = if (n == 0) (if (done) "0" else "…") else "1/$n" + if (done) "" else "…" }
    }

    private fun stepSearch(d: Int) {
        val s = searchable ?: return
        val i = s.step(d)
        if (i >= 0) searchCount.text = "${i + 1}/" + searchCount.text.toString().substringAfter('/')
    }

    private fun menu(anchor: View) {
        val m = PopupMenu(this, anchor)
        val p = pdf
        if (p != null) m.menu.add(0, 1, 0, "Ir para página…")
        if (saveSpec != null) m.menu.add(0, 6, 0, "Salvar")
        m.menu.add(0, 3, 0, "Compartilhar")
        m.menu.add(0, 4, 0, "Abrir com outro app")
        m.menu.add(0, 5, 0, "Bravo Office ${BuildConfig.VERSION_NAME}").isEnabled = false
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> goToPage()
                6 -> save()
                3 -> uri?.let { u -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime ?: "*/*")
                    .putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Compartilhar")) } ?: toast("Salve primeiro")
                4 -> openWithOther()
            }
            true
        }
        m.show()
    }

    private fun goToPage() {
        val p = pdf ?: return
        val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; hint = "1 a ${p.pageCount}" }
        AlertDialog.Builder(this).setTitle("Ir para página").setView(input)
            .setPositiveButton("Ir") { _, _ -> input.text.toString().toIntOrNull()?.let { p.scrollToPage(it - 1) } }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun openWithOther() {
        val u = uri ?: run { toast("Salve primeiro"); return }
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(u, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val chooser = Intent.createChooser(i, "Abrir com").putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, ViewerActivity::class.java)))
        runCatching { startActivity(chooser) }.onFailure { toast("Nenhum outro app abre este arquivo") }
    }

    override fun onPause() { super.onPause(); val p = pdf; val u = uri; if (p != null && u != null) Recents.setPage(this, u, p.currentPage()) }

    private fun cleanup() {
        loadGen++
        release?.invoke(); release = null; pdf = null; searchable = null; saveSpec = null; isDirty = { false }
        content.removeAllViews(); bottom.removeAllViews(); searchBtn.visibility = View.VISIBLE
        if (::saveBtn.isInitialized) saveBtn.visibility = View.GONE
        if (::searchBar.isInitialized) { searchBar.visibility = View.GONE; searchCount.text = "" }
    }

    override fun onDestroy() { cleanup(); io.shutdown(); super.onDestroy() }
}
