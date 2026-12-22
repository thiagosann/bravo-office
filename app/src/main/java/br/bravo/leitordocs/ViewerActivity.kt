package br.bravo.leitordocs

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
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
import br.bravo.leitordocs.docx.DocView
import br.bravo.leitordocs.pdf.PdfDocView
import br.bravo.leitordocs.sheet.SheetSource
import br.bravo.leitordocs.sheet.SheetView
import java.util.concurrent.Executors

/** Tela de leitura: abre direto o arquivo vindo do "Abrir com" (WhatsApp, Arquivos, e-mail…). */
class ViewerActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var root: LinearLayout
    private lateinit var top: LinearLayout
    private lateinit var title: TextView
    private lateinit var searchBtn: TextView
    private lateinit var searchBar: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchCount: TextView
    private lateinit var content: FrameLayout
    private lateinit var bottom: LinearLayout

    private var uri: Uri? = null
    private var mime: String? = null
    private var searchable: Searchable? = null
    private var pdf: PdfDocView? = null
    private var release: (() -> Unit)? = null
    private var loadGen = 0

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        buildUi()
        open(intent)
        Updater.checkLater(this)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); open(i) }

    private fun buildUi() {
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(C.BG) }
        top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(C.BAR); setPadding(dpi(4), 0, dpi(4), 0) }
        top.addView(barButton("‹", 30f) { finish() })
        title = TextView(this).apply { setTextColor(C.TEXT); textSize = 16f; maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE }
        top.addView(title, LinearLayout.LayoutParams(0, dpi(52), 1f).apply { }).also { title.gravity = Gravity.CENTER_VERTICAL }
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

        root.setOnApplyWindowInsetsListener { v, ins ->
            val b = ins.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom); ins
        }
        setContentView(root)
    }

    // barButton com acesso à própria view (para ancorar o menu)
    private fun barButton(label: String, size: Float, onClick: (() -> View) -> Unit): TextView {
        lateinit var tv: TextView
        tv = (this as android.content.Context).barButton(label, size) { onClick { tv } }
        return tv
    }

    private fun open(i: Intent) {
        val u = i.data ?: run { Toast.makeText(this, "Nenhum arquivo recebido", Toast.LENGTH_SHORT).show(); finish(); return }
        cleanup()
        uri = u; mime = i.type ?: contentResolver.getType(u)
        val name = DocLoader.displayName(this, u)
        title.text = name
        Recents.add(this, u, name)
        content.addView(ProgressBar(this).apply { isIndeterminate = true }, FrameLayout.LayoutParams(dpi(40), dpi(40), Gravity.CENTER))
        val gen = ++loadGen
        io.execute {
            val r = DocLoader.load(applicationContext, u, mime, name)
            runOnUiThread {
                if (gen != loadGen || isDestroyed) { discard(r); return@runOnUiThread }
                show(r)
            }
        }
    }

    private fun discard(r: Loaded) = when (r) {
        is Loaded.Pdf -> { runCatching { r.renderer.close() }; runCatching { r.pfd.close() }; Unit }
        is Loaded.Doc -> { runCatching { r.zip?.close() }; Unit }
        is Loaded.Sheet -> r.source.close()
        is Loaded.Failed -> Unit
    }

    private fun show(r: Loaded) {
        content.removeAllViews(); bottom.removeAllViews()
        when (r) {
            is Loaded.Pdf -> {
                if (r.renderer.pageCount == 0) { discard(r); fail("PDF sem páginas."); return }
                val v = PdfDocView(this, r.renderer, r.pfd)
                v.scrollToPage(Recents.page(this, uri!!))
                v.onTap = { val vis = top.visibility == View.VISIBLE; top.visibility = if (vis) View.GONE else View.VISIBLE; if (vis) toggleSearch(false) }
                content.addView(v); pdf = v; searchable = v.searchable
                searchBtn.visibility = if (v.searchSupported) View.VISIBLE else View.GONE
                release = { Recents.setPage(this, uri!!, v.currentPage()); v.release() }
            }
            is Loaded.Doc -> {
                val v = DocView(this, r.blocks, r.zip)
                content.addView(v); searchable = v.searchable; release = { v.release() }
            }
            is Loaded.Sheet -> showSheet(r.source)
            is Loaded.Failed -> fail(r.msg)
        }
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

    private fun showSheet(src: SheetSource) {
        val sheet = SheetView(this)
        content.addView(sheet); searchable = sheet.searchable
        val info = TextView(this).apply {
            setTextColor(C.TEXT); textSize = 14f; setPadding(dpi(14), dpi(8), dpi(14), dpi(8)); maxLines = 4
            setTextIsSelectable(true); text = "Toque numa célula para ver o conteúdo inteiro"
        }
        sheet.onSelect = { r, c, v -> info.text = "${SheetView.colName(c)}${r + 1}   ${v ?: ""}" }
        bottom.addView(info)
        val tabs = LinearLayout(this)
        val tabViews = ArrayList<TextView>()
        fun select(i: Int) {
            tabViews.forEachIndexed { k, t -> t.setTextColor(if (k == i) C.BRONZE else C.MUTED); t.background = if (k == i) GradientDrawable().apply { setColor(0xFF262626.toInt()); cornerRadius = dp(8f) } else null }
            io.execute { val d = runCatching { src.load(i) }; runOnUiThread { d.onSuccess { sheet.setData(it) }.onFailure { Toast.makeText(this, "Erro na aba: ${it.message}", Toast.LENGTH_LONG).show() } } }
        }
        src.names.forEachIndexed { i, n ->
            val t = TextView(this).apply { text = n; textSize = 14f; setPadding(dpi(14), dpi(10), dpi(14), dpi(10)); setOnClickListener { select(i) } }
            tabViews.add(t); tabs.addView(t)
        }
        if (src.names.size > 1) bottom.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tabs) })
        if (src.names.isEmpty()) fail("Planilha sem abas.") else select(0)
        release = { src.close() }
    }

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
        if (p != null) {
            m.menu.add(0, 1, 0, "Ir para página…")
            m.menu.add(0, 2, 0, if (p.night) "Modo dia" else "Modo noite")
        }
        m.menu.add(0, 3, 0, "Compartilhar")
        m.menu.add(0, 4, 0, "Abrir com outro app (editar)")
        m.menu.add(0, 5, 0, "Bravo Office ${BuildConfig.VERSION_NAME}").isEnabled = false
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> goToPage()
                2 -> p?.night = !(p?.night ?: false)
                3 -> uri?.let { u -> startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime ?: "*/*")
                    .putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Compartilhar")) }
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
        val u = uri ?: return
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(u, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val chooser = Intent.createChooser(i, "Abrir com").putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, ViewerActivity::class.java)))
        runCatching { startActivity(chooser) }.onFailure { Toast.makeText(this, "Nenhum outro app abre este arquivo", Toast.LENGTH_SHORT).show() }
    }

    override fun onPause() { super.onPause(); val p = pdf; val u = uri; if (p != null && u != null) Recents.setPage(this, u, p.currentPage()) }

    private fun cleanup() {
        loadGen++
        release?.invoke(); release = null; pdf = null; searchable = null
        content.removeAllViews(); bottom.removeAllViews(); searchBtn.visibility = View.VISIBLE
        if (::searchBar.isInitialized) { searchBar.visibility = View.GONE; searchCount.text = "" }
    }

    override fun onDestroy() { cleanup(); io.shutdown(); super.onDestroy() }
}
