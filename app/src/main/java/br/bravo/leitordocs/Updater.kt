package br.bravo.leitordocs

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Atualização automática (mesmo esquema da Câmera Bravo): lê version.json (versionCode, versionName,
 * apkUrl, notes) do release mais novo no GitHub. Se houver versão maior, pergunta, baixa o APK e abre
 * o instalador do Android. Roda 3 s depois de abrir, em thread própria, no máximo 1 vez a cada 12 h.
 */
object Updater {
    private const val INTERVAL = 12 * 3600_000L

    fun checkLater(a: Activity) {
        val p = a.getSharedPreferences("updater", Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - p.getLong("last", 0) < INTERVAL) return
        thread(isDaemon = true, name = "updater") {
            Thread.sleep(3000)
            val info = runCatching { JSONObject(get(BuildConfig.UPDATE_URL).decodeToString()) }.getOrNull() ?: return@thread
            p.edit().putLong("last", System.currentTimeMillis()).apply()
            if (info.optInt("versionCode") <= BuildConfig.VERSION_CODE) return@thread
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                AlertDialog.Builder(a)
                    .setTitle("Nova versão ${info.optString("versionName")}")
                    .setMessage(info.optString("notes", "Melhorias no leitor."))
                    .setPositiveButton("Atualizar") { _, _ -> download(a, info.getString("apkUrl")) }
                    .setNegativeButton("Depois", null)
                    .show()
            }
        }
    }

    private fun get(url: String, maxRedirects: Int = 5): ByteArray {
        var u = url
        repeat(maxRedirects) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 60000; c.instanceFollowRedirects = false
            when (c.responseCode) {
                in 300..399 -> { u = c.getHeaderField("Location"); c.disconnect() }
                200 -> return c.inputStream.use { it.readBytes() }
                else -> error("HTTP ${c.responseCode}")
            }
        }
        error("redirecionamentos demais")
    }

    private fun download(a: Activity, apkUrl: String) {
        if (android.os.Build.VERSION.SDK_INT >= 26 && !a.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(a, "Permita instalar apps desta fonte e toque em Atualizar de novo", Toast.LENGTH_LONG).show()
            a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
            return
        }
        Toast.makeText(a, "Baixando atualização…", Toast.LENGTH_SHORT).show()
        thread(name = "updater-dl") {
            try {
                val dir = File(a.cacheDir, "updates").apply { mkdirs() }
                val f = File(dir, "update.apk"); f.writeBytes(get(apkUrl))
                val uri = FileProvider.getUriForFile(a, "${a.packageName}.files", f)
                a.runOnUiThread {
                    a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            } catch (e: Exception) {
                a.runOnUiThread { Toast.makeText(a, "Falha ao baixar: ${e.message}", Toast.LENGTH_LONG).show() }
            }
        }
    }
}
