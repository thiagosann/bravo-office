package br.bravo.leitordocs

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

data class Recent(val uri: String, val name: String, val time: Long, val page: Int)

object Recents {
    private const val MAX = 30
    private fun prefs(c: Context) = c.getSharedPreferences("recents", Context.MODE_PRIVATE)

    fun list(c: Context): List<Recent> {
        val arr = runCatching { JSONArray(prefs(c).getString("list", "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .map { Recent(it.getString("u"), it.optString("n"), it.optLong("t"), it.optInt("p")) }
    }

    private fun save(c: Context, l: List<Recent>) {
        val arr = JSONArray()
        l.take(MAX).forEach { arr.put(JSONObject().put("u", it.uri).put("n", it.name).put("t", it.time).put("p", it.page)) }
        prefs(c).edit().putString("list", arr.toString()).apply()
    }

    fun add(c: Context, uri: Uri, name: String) {
        val l = list(c); val old = l.firstOrNull { it.uri == uri.toString() }
        save(c, listOf(Recent(uri.toString(), name, System.currentTimeMillis(), old?.page ?: 0)) + l.filter { it.uri != uri.toString() })
    }

    fun setPage(c: Context, uri: Uri, page: Int) {
        save(c, list(c).map { if (it.uri == uri.toString()) it.copy(page = page) else it })
    }

    fun page(c: Context, uri: Uri): Int = list(c).firstOrNull { it.uri == uri.toString() }?.page ?: 0

    fun remove(c: Context, uri: String) = save(c, list(c).filter { it.uri != uri })
}
