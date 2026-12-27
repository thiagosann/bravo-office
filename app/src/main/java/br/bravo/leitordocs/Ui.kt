package br.bravo.leitordocs

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.TextView

fun Context.dp(v: Float): Float = v * resources.displayMetrics.density
fun Context.dpi(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

object C {
    const val BG = 0xFF121212.toInt()
    const val BAR = 0xFF1A1A1A.toInt()
    const val LINE = 0xFF2A2A2A.toInt()
    const val BRONZE = 0xFFC18C5D.toInt()
    const val TEXT = 0xFFEDEDED.toInt()
    const val MUTED = 0xFF9A9A9A.toInt()
    const val HILITE = 0x66C18C5D
    const val HILITE_CUR = 0xAAF0A030.toInt()
}

/** Botão de texto simples da barra (sem AppCompat, para abrir rápido). */
fun Context.barButton(label: String, sizeSp: Float = 20f, onClick: () -> Unit): TextView = TextView(this).apply {
    text = label; textSize = sizeSp; setTextColor(C.TEXT); gravity = Gravity.CENTER
    minWidth = dpi(48); minHeight = dpi(48); setPadding(dpi(8), 0, dpi(8), 0)
    background = GradientDrawable().apply { setColor(0); cornerRadius = dp(24f) }
    isClickable = true; setOnClickListener { onClick() }
    val ta = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless))
    foreground = ta.getDrawable(0); ta.recycle()
}

/**
 * Margens das barras do sistema. Só o Android 15+ desenha o app atrás das barras (edge-to-edge
 * obrigatório com targetSdk 35); nos anteriores o sistema já posiciona a tela, então margem zero.
 */
fun android.view.View.onBars(withIme: Boolean = false, apply: (Int, Int, Int, Int) -> Unit) {
    if (android.os.Build.VERSION.SDK_INT >= 35) setOnApplyWindowInsetsListener { _, ins ->
        val t = android.view.WindowInsets.Type.systemBars() or (if (withIme) android.view.WindowInsets.Type.ime() else 0)
        val b = ins.getInsets(t); apply(b.left, b.top, b.right, b.bottom); ins
    } else apply(0, 0, 0, 0)
}

interface Searchable {
    /** Busca [q]; [cb] recebe (total, terminou). */
    fun search(q: String, cb: (Int, Boolean) -> Unit)
    /** Vai para o próximo (+1) ou anterior (-1); devolve o índice atual (0-based) ou -1. */
    fun step(dir: Int): Int
    fun clearSearch()
}
