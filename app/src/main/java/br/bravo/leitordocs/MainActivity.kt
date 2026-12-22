package br.bravo.leitordocs

import android.app.Activity
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast

/** Tela inicial: abrir arquivo e lista de recentes. */
class MainActivity : Activity() {
    private lateinit var list: ListView
    private lateinit var empty: TextView
    private var items = listOf<Recent>()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(C.BG); setPadding(dpi(20), dpi(28), dpi(20), 0) }
        root.addView(TextView(this).apply { text = "Bravo Office"; setTextColor(C.BRONZE); textSize = 28f })
        root.addView(TextView(this).apply { text = "PDF, Word e Excel. Leve, sem anúncio."; setTextColor(C.MUTED); textSize = 14f; setPadding(0, dpi(4), 0, dpi(24)) })
        root.addView(TextView(this).apply {
            text = "Abrir arquivo"; setTextColor(0xFF121212.toInt()); textSize = 17f; gravity = Gravity.CENTER
            background = GradientDrawable().apply { setColor(C.BRONZE); cornerRadius = dp(14f) }
            setOnClickListener { pick() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dpi(56)))
        val quick = LinearLayout(this).apply { setPadding(0, dpi(12), 0, 0) }
        fun q(icon: String, label: String, onClick: () -> Unit) = quick.addView(TextView(this).apply {
            text = "$icon\n$label"; setTextColor(C.TEXT); textSize = 12f; gravity = Gravity.CENTER; setLineSpacing(0f, 1.15f)
            background = GradientDrawable().apply { setColor(0); setStroke(dpi(1), 0xFF2A2A2A.toInt()); cornerRadius = dp(12f) }
            setPadding(0, dpi(10), 0, dpi(10)); setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dpi(4); marginEnd = dpi(4) })
        q("＋", "Documento") { startActivity(Intent(this, ViewerActivity::class.java).putExtra(ViewerActivity.EXTRA_NEW, "doc")) }
        q("＋", "Planilha") { startActivity(Intent(this, ViewerActivity::class.java).putExtra(ViewerActivity.EXTRA_NEW, "sheet")) }
        if (android.os.Build.VERSION.SDK_INT >= 37) q("✎", "Assinar PDF") { pickPdfToSign() }
        root.addView(quick)
        root.addView(TextView(this).apply { text = "Recentes"; setTextColor(C.TEXT); textSize = 15f; setPadding(0, dpi(24), 0, dpi(8)) })
        empty = TextView(this).apply { text = "Os arquivos que você abrir aparecem aqui.\nDica: abra um PDF pelo WhatsApp e escolha \"Bravo Office\" > \"Sempre\"."; setTextColor(C.MUTED); textSize = 14f }
        root.addView(empty)
        list = ListView(this).apply { divider = null; adapter = Adapter() }
        root.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        list.setOnItemClickListener { _, _, pos, _ -> openRecent(items[pos]) }
        list.setOnItemLongClickListener { _, _, pos, _ -> Recents.remove(this, items[pos].uri); refresh(); true }
        root.setOnApplyWindowInsetsListener { v, ins ->
            val b = ins.getInsets(WindowInsets.Type.systemBars()); v.setPadding(dpi(20) + b.left, dpi(28) + b.top, dpi(20) + b.right, b.bottom); ins
        }
        setContentView(root)
        Updater.checkLater(this)
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun refresh() { items = Recents.list(this); empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE; (list.adapter as BaseAdapter).notifyDataSetChanged() }

    private fun pick() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/pdf", "application/msword",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/vnd.ms-excel",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "text/csv", "text/comma-separated-values"))
        @Suppress("DEPRECATION") startActivityForResult(i, 1)
    }

    private fun pickPdfToSign() {
        @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pdf"), 2)
    }

    @Deprecated("API antiga, mas leve")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(req, res, data)
        val u = data?.data ?: return
        runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            .onFailure { runCatching { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        view(u, req == 2)
    }

    private fun view(u: Uri, sign: Boolean = false) = startActivity(Intent(this, ViewerActivity::class.java).setData(u)
        .putExtra(ViewerActivity.EXTRA_SIGN, sign).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))

    private fun openRecent(r: Recent) {
        val u = Uri.parse(r.uri)
        val ok = runCatching { contentResolver.openFileDescriptor(u, "r")?.close(); true }.getOrDefault(false)
        if (ok) view(u) else { Toast.makeText(this, "Sem acesso a este arquivo agora. Abra de novo pelo app de origem.", Toast.LENGTH_LONG).show(); Recents.remove(this, r.uri); refresh() }
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(p: Int) = items[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
            val row = (cv as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(0, dpi(9), 0, dpi(9))
                addView(TextView(context).apply {
                    textSize = 10f; gravity = Gravity.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD
                    background = GradientDrawable().apply { setColor(0xFF1E1E1E.toInt()); cornerRadius = dp(9f) }
                }, LinearLayout.LayoutParams(dpi(38), dpi(38)).apply { marginEnd = dpi(12) })
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(context).apply { setTextColor(C.TEXT); textSize = 15f; maxLines = 1; ellipsize = TextUtils.TruncateAt.MIDDLE })
                    addView(TextView(context).apply { setTextColor(C.MUTED); textSize = 12f })
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            val r = items[p]
            val ext = r.name.substringAfterLast('.', "").lowercase()
            val (tag, color) = when (ext) {
                "pdf" -> "PDF" to 0xFFE06C5A.toInt()
                "doc", "docx" -> "DOC" to 0xFF6C9BE0.toInt()
                "xls", "xlsx" -> "XLS" to 0xFF6CC08A.toInt()
                "csv" -> "CSV" to 0xFF6CC08A.toInt()
                else -> "ARQ" to C.MUTED
            }
            (row.getChildAt(0) as TextView).apply { text = tag; setTextColor(color) }
            val texts = row.getChildAt(1) as LinearLayout
            (texts.getChildAt(0) as TextView).text = r.name
            (texts.getChildAt(1) as TextView).text = DateUtils.getRelativeTimeSpanString(r.time)
            return row
        }
    }
}
