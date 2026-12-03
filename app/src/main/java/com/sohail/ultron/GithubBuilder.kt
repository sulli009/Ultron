package com.sohail.ultron

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Lets Ultron push a file into your GitHub repo and (optionally) kick off its Actions build,
 * the same way you build the Ultron APK itself. Needs a GitHub token and repo set in Settings.
 */
object GithubBuilder {

    fun pushFile(ctx: Context, a: JSONObject): String {
        val token = Prefs.githubToken(ctx)
        val repo = Prefs.githubRepo(ctx)
        if (token.isBlank() || repo.isBlank()) {
            return "GitHub is not set up. Ask the user to add a GitHub token and repo (owner/name) in Ultron settings."
        }
        val path = a.optString("path").trim().trimStart('/')
        val content = a.optString("content")
        if (path.isBlank()) return "Error: no file path given."
        val message = a.optString("message").ifBlank { "Ultron: update $path" }

        return try {
            val sha = currentSha(repo, path, token)
            val body = JSONObject()
                .put("message", message)
                .put("content", Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
            if (sha != null) body.put("sha", sha)
            val (code, text) = call(
                "https://api.github.com/repos/$repo/contents/$path", token, "PUT", body.toString()
            )
            if (code !in 200..299) return "GitHub error: ${text.take(300)}"

            if (a.optString("run_build").lowercase() in listOf("true", "yes", "1")) {
                val workflow = a.optString("workflow").ifBlank { "build.yml" }
                val (wc, wt) = call(
                    "https://api.github.com/repos/$repo/actions/workflows/$workflow/dispatches",
                    token, "POST", JSONObject().put("ref", a.optString("branch").ifBlank { "main" }).toString()
                )
                if (wc !in 200..299) {
                    return "Saved $path, but could not start the build: ${wt.take(200)}"
                }
                return "Saved $path and started the build. Tell the user to check in a minute or two."
            }
            "Saved $path to $repo."
        } catch (e: Exception) {
            "GitHub error: ${e.message}"
        }
    }

    private fun currentSha(repo: String, path: String, token: String): String? {
        val (code, text) = call("https://api.github.com/repos/$repo/contents/$path", token, "GET", null)
        if (code != 200) return null
        return JSONObject(text).optString("sha").ifBlank { null }
    }

    private fun call(url: String, token: String, method: String, body: String?): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return code to text
        } finally {
            conn.disconnect()
        }
    }
}
