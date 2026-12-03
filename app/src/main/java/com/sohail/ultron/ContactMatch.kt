package com.sohail.ultron

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import java.util.Locale

/**
 * Picks the RIGHT contact for a spoken name. Before, "Fahad Readycash" / "فہد ریڈی کش" took the first contact
 * that contained "Fahad" (Fahad Alvi). Now every word counts, spelling from speech ("ready kash", "redicash")
 * is matched by sound, and when two contacts fit equally Ultron asks which one instead of guessing.
 */
object ContactMatch {
    class Hit(val name: String, val number: String, val score: Double)
    /** null = nothing found; one item = sure; several = ask the user. */
    class Result(val best: Hit?, val ties: List<Hit>)

    private fun key(s: String) = s.lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace("ck", "k").replace('c', 'k').replace('q', 'k').replace("ph", "f").replace("sh", "s")
        .replace("ee", "i").replace("oo", "u").replace('y', 'i').replace("aa", "a").replace("h", "")
        .replace(Regex("(.)\\1+"), "$1")
        .trim()

    private fun lev(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) {
                val t = d[j]
                d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = t
            }
        }
        return d[b.length]
    }

    private fun close(a: String, b: String): Boolean {
        if (a == b) return true
        if (a.length >= 3 && b.startsWith(a)) return true
        val allowed = if (a.length <= 3) 0 else if (a.length <= 6) 1 else 2
        return lev(a, b) <= allowed
    }

    /** 0..1: how well the contact name fits what was said. */
    private fun score(query: String, name: String): Double {
        val q = key(query); val n = key(name)
        if (q.isEmpty() || n.isEmpty()) return 0.0
        val qc = q.replace(" ", ""); val nc = n.replace(" ", "")
        if (qc == nc) return 1.0
        val qw = q.split(' ').filter { it.isNotEmpty() }
        val nw = n.split(' ').filter { it.isNotEmpty() }
        // each spoken word must match a word of the name, or a part of the joined name ("ready kash" -> "readycash")
        var hit = 0
        for (w in qw) if (nw.any { close(w, it) } || (w.length >= 4 && nc.contains(w))) hit++
        val joinedOk = qw.size > 1 && (nc.contains(qc) || nw.any { lev(qc.takeLast(it.length), it) <= 1 && it.length >= 5 })
        if (hit == 0 && !joinedOk) return if (lev(qc, nc) <= maxOf(1, qc.length / 6)) 0.8 else 0.0
        var s = hit.toDouble() / qw.size
        if (joinedOk) s = maxOf(s, 0.9)
        // fewer extra words in the contact name = closer
        s -= 0.05 * maxOf(0, nw.size - qw.size)
        return s.coerceIn(0.0, 0.99)
    }

    fun find(c: Context, who: String): Result {
        val q = who.trim()
        if (q.isEmpty() || c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
            return Result(null, emptyList())
        val all = HashMap<String, Hit>()
        c.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, null
        )?.use {
            while (it.moveToNext()) {
                val name = it.getString(0) ?: continue
                val num = it.getString(1) ?: continue
                val s = score(q, name)
                if (s >= 0.5 && (all[name]?.score ?: -1.0) < s) all[name] = Hit(name, num, s)
            }
        }
        val sorted = all.values.sortedByDescending { it.score }
        if (sorted.isEmpty()) return Result(null, emptyList())
        val top = sorted[0]
        val ties = sorted.filter { it.score >= top.score - 0.05 }
        return if (ties.size == 1 || top.score >= 1.0) Result(top, emptyList()) else Result(null, ties.take(5))
    }

    /**
     * For instant (no-AI) commands only: the one contact that fits almost perfectly (score 0.9+), with no other
     * contact anywhere close (every other name at least 0.3 lower). Anything less sure returns null -> Claude decides.
     */
    fun sure(c: Context, who: String): Hit? {
        val q = who.trim()
        if (q.isEmpty() || key(q).isEmpty() || c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val best = HashMap<String, Hit>()
        c.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, null
        )?.use {
            while (it.moveToNext()) {
                val name = it.getString(0) ?: continue
                val num = it.getString(1) ?: continue
                val s = score(q, name)
                if (s > 0.0 && (best[name]?.score ?: -1.0) < s) best[name] = Hit(name, num, s)
            }
        }
        val sorted = best.values.sortedByDescending { it.score }
        val top = sorted.firstOrNull() ?: return null
        if (top.score < 0.9) return null
        val second = sorted.getOrNull(1)
        if (second != null && second.score > top.score - 0.3) return null
        return top
    }

    /** Message for the brain when several contacts fit. */
    fun askWhich(who: String, r: Result): String =
        "Several contacts match '$who': ${r.ties.joinToString(", ") { it.name }}. Nothing was sent. Ask the user which one " +
            "(say the names), then call again with the full contact name."
}
