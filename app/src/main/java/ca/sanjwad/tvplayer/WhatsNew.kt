package ca.sanjwad.tvplayer

import android.content.Context
import org.json.JSONArray

/**
 * The plain-English list of changes, newest first (assets/whatsnew.json). Add an entry at the top
 * with each update people will notice; the build also puts the newest entry in the update window.
 */
object WhatsNew {
    data class Entry(val date: String, val notes: List<String>)

    fun all(ctx: Context): List<Entry> = runCatching {
        val a = JSONArray(ctx.assets.open("whatsnew.json").bufferedReader().readText())
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val n = o.getJSONArray("notes")
            Entry(o.getString("date"), (0 until n.length()).map { n.getString(it) })
        }
    }.getOrDefault(emptyList())

    /** Entries newer than the last ones shown on this TV (once, after an update). Empty on a fresh install. */
    fun unseen(ctx: Context): List<Entry> {
        val sp = ctx.getSharedPreferences("whatsnew", Context.MODE_PRIVATE)
        val list = all(ctx)
        val newest = list.firstOrNull()?.date ?: return emptyList()
        val seen = sp.getString("seen", null)
        if (seen == null) {
            // A brand-new install has nothing to catch up on; someone already using TV Pal does.
            val existing = Prefs(ctx).let { it.isStalker || it.xtUser.isNotBlank() }
            if (!existing) { markSeen(ctx); return emptyList() }
            return list.take(1)
        }
        return list.filter { it.date > seen }
    }

    fun markSeen(ctx: Context) {
        val newest = all(ctx).firstOrNull()?.date ?: return
        ctx.getSharedPreferences("whatsnew", Context.MODE_PRIVATE).edit().putString("seen", newest).apply()
    }

    /** "23 Dec 2026" */
    fun pretty(date: String): String = runCatching {
        val d = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(date)!!
        java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(d)
    }.getOrDefault(date)
}
