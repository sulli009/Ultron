package com.sohail.ultron

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import java.io.File

/**
 * Saathi's offline chat model (Qwen 2.5 1.5B, MediaPipe .task file). It is NOT inside the APK: it is downloaded
 * once (about 1.6 GB) or picked from a file the user already downloaded, then it works with no internet.
 */
object OfflineModel {
    const val URL = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"
    private const val EXPECTED = 1_597_913_616L

    private fun sp(c: Context) = c.getSharedPreferences("ultron_offline", Context.MODE_PRIVATE)

    fun dir(c: Context): File = (c.getExternalFilesDir("models") ?: File(c.filesDir, "models")).also { it.mkdirs() }
    fun file(c: Context) = File(dir(c), "chat-model.task")

    fun ready(c: Context): Boolean {
        if (!file(c).let { it.exists() && it.length() > 100_000_000 }) return false
        if (sp(c).getString("dl", "").isNullOrEmpty()) return true
        return progress(c) == "mukammal"
    }

    fun download(c: Context): String {
        if (ready(c)) return "Offline AI model pehle se mojood hai."
        if (!sp(c).getString("dl", "").isNullOrEmpty() && progress(c) != null) return "Download chal raha hai: ${progress(c)}"
        file(c).delete()
        val dm = c.getSystemService(DownloadManager::class.java)
        val req = DownloadManager.Request(Uri.parse(URL))
            .setTitle("Ultron offline AI (~1.6 GB)")
            .setDescription("Saathi wala offline dimagh (sirf ek dafa)")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationUri(Uri.fromFile(file(c)))
            .setAllowedOverMetered(true)
        sp(c).edit().putString("dl", dm.enqueue(req).toString()).apply()
        return "Offline AI model (~1.6 GB) ka download shuru. WiFi behtar rahega. Mukammal hone par khud istemal hoga."
    }

    /** "45% (720 / 1598 MB)", "mukammal", a failure note, or null when no download is running. */
    fun progress(c: Context): String? {
        val id = sp(c).getString("dl", "")?.toLongOrNull() ?: return null
        val dm = c.getSystemService(DownloadManager::class.java)
        dm.query(DownloadManager.Query().setFilterById(id))?.use { cur ->
            if (!cur.moveToFirst()) { sp(c).edit().putString("dl", "").apply(); return null }
            val st = cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val done = cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)).coerceAtLeast(0)
            var total = cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            if (total <= 0) total = EXPECTED
            val pct = (done * 100 / total).coerceIn(0, 100)
            val mb = "${done / 1_000_000} / ${total / 1_000_000} MB"
            return when (st) {
                DownloadManager.STATUS_SUCCESSFUL -> { sp(c).edit().putString("dl", "").apply(); "mukammal" }
                DownloadManager.STATUS_FAILED -> { sp(c).edit().putString("dl", "").apply(); "nakaam, dobara download dabayein" }
                DownloadManager.STATUS_PAUSED -> "$pct% ruka hua, internet/WiFi ka intezar ($mb)"
                DownloadManager.STATUS_PENDING -> "line mein hai ($mb)"
                else -> "$pct% ($mb)"
            }
        }
        return null
    }

    /** Copies a model file the user picked (e.g. from Downloads, or Saathi's own folder) into Ultron's folder. */
    fun import(c: Context, uri: Uri, onProgress: (Int) -> Unit): String {
        sp(c).getString("dl", "")?.toLongOrNull()?.let { id -> try { c.getSystemService(DownloadManager::class.java).remove(id) } catch (_: Exception) {} }
        sp(c).edit().putString("dl", "").apply()
        OfflineBrain.release()
        var total = -1L
        try {
            c.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE, android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cur ->
                if (cur.moveToFirst()) {
                    total = cur.getLong(0)
                    val name = cur.getString(1) ?: ""
                    if (!name.endsWith(".task") && !name.endsWith(".bin")) return "Ye file \"$name\" offline AI model nahi lagti (.task honi chahiye)."
                }
            }
        } catch (_: Exception) {}
        if (total <= 0) total = EXPECTED
        val dest = file(c)
        val tmp = File(dest.parentFile, dest.name + ".part")
        try {
            c.contentResolver.openInputStream(uri)?.use { inp ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 20)
                    var done = 0L
                    var last = -1
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val p = (done * 100 / total).toInt().coerceIn(0, 100)
                        if (p != last) { last = p; onProgress(p) }
                    }
                }
            } ?: return "File khul nahi saki."
        } catch (e: Exception) {
            tmp.delete()
            return "Copy nahi ho saki: ${e.message} (shayad jagah kam hai)"
        }
        dest.delete()
        if (!tmp.renameTo(dest)) { tmp.delete(); return "File rakhne mein masla aaya." }
        return if (ready(c)) "Offline AI tayyar ✅" else "File copy hui lekin chhoti lag rahi hai, shayad poori download nahi hui."
    }

    fun status(c: Context): String = when {
        ready(c) -> "Offline AI: tayyar ✅ (internet na ho ya Claude jawab na de to ye jawab dega)"
        !sp(c).getString("dl", "").isNullOrEmpty() -> "Offline AI: download " + (progress(c) ?: "")
        else -> "Offline AI: model nahi hai (download karein ya file chunein)"
    }
}
