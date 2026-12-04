package com.indojav

import android.util.Log
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.*
import java.net.URI

/**
 * Streamtape extractor for `streamtape.com` (and `.net`/`.xyz`).
 *
 * indojav.video exposes a Streamtape server via `changeServer('https://streamtape.com/e/<id>/...')`.
 * The built-in CloudStream `StreamTape` for `.com` produced `ERROR_CODE_IO_BAD_HTTP_STATUS`
 * (error 2001 source error) in-app, so this plugin resolves it itself, exactly as
 * `JavSegarProvider.StreamTapeToExtractor` does for `streamtape.to`.
 *
 * Flow (verified live against DMBMZ89921udr0):
 *   1. GET /e/<id> -> embed page. Streamtape hides the URL with substring obfuscation
 *      in an inline script, in EITHER shape:
 *        a) document.getElementById('botlink').innerHTML = '<prefix>' + ('<fragment>').substring(<n>)
 *           e.g. '//streamtape.com' + ('xyza/get_video?...').substring(4)
 *                '//streamtape.com/get_vid' + ('xyzaeo?...').substring(4)   -> .../get_video?...
 *      The static <span id="botlink"> text is a DECOY; <span id="robotlink"> shifts the
 *      file id by one char. Only the rebuilt value is valid.
 *      (Older builds used a literal: innerHTML = "<...get_video?...>")
 *   2. Rebuild `<scheme>://<host>/get_video?<query>`, GET it + "&stream=1" answers 302 to
 *      `https://<node>.tapecontent.net/radosgw/<id>/<signed>/<title>.mp4` -> a direct MP4.
 *      Referer must stay on the embed page or Streamtape rejects the token.
 *   3. Do NOT force ExtractorLinkType.M3U8: it would feed an MP4 to the HLS loader
 *      ("encoding error 3002"). Leave INFER_TYPE so the player picks by extension.
 */
class StreamTapeComExtractor : ExtractorApi() {
    override val name = "StreamTape"
    override val mainUrl = "https://streamtape.com"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        val host = runCatching { URI(url).host }.getOrNull()
            ?: runCatching { URI(referer ?: "").host }.getOrNull()
            ?: "streamtape.com"
        val base = "https://$host"
        val id = idFromUrl(url)
        if (id.isBlank()) { Log.e(TAG, "cannot parse id from $url"); return }

        val refererPage = "$base/e/$id"

        val html = try {
            app.get("$base/e/$id", referer = "$base/").document.outerHtml()
        } catch (e: Exception) { Log.e(TAG, "fetch failed for $url: ${e.message}"); return }

        if (html.contains("Video not found", ignoreCase = true)) {
            Log.e(TAG, "upstream video is gone ($id)"); return
        }

        val media = resolveMediaUrl(html, base) ?: run {
            Log.e(TAG, "could not rebuild get_video URL for $id"); return
        }

        // CRITICAL: `...&stream=1` answers **302** to a signed
        // `https://<node>.tapecontent.net/...mp4`. The Android player
        // (`MediaHTTPConnection`) was handed `streamtape.com/get_video?...` and
        // `SocketTimeoutException: failed to connect to streamtape.com ... port 443`
        // (error 2001 source error). Resolve the 302 OURSELVES and emit the FINAL
        // `tapecontent.net` mp4 so the player never connects to streamtape.com.
        val finalUrl = followRedirect(media, refererPage, base) ?: media

        Log.d(TAG, "resolved $id -> ${finalUrl.take(80)}...")

        callback(
            newExtractorLink(name, name, finalUrl, INFER_TYPE) {
                this.referer = refererPage
                this.headers = mapOf("User-Agent" to USER_AGENT, "Referer" to refererPage)
            }
        )
    }

    /**
     * Follows the `get_video?...&stream=1` 302 (Location -> tapecontent.net mp4)
     * without downloading the body. Returns the absolute final URL, or null to
     * let caller fall back to [url]. Uses a non-following OkHttp call on Dispatchers.IO.
     */
    private suspend fun followRedirect(url: String, referer: String, base: String): String? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val client = okhttp3.OkHttpClient.Builder()
                    .followRedirects(false).followSslRedirects(false).build()
                val req = okhttp3.Request.Builder().url(url)
                    .header("User-Agent", USER_AGENT)
                    .header("Referer", referer)
                    .header("Accept", "*/*")
                    .build()
                client.newCall(req).execute().use { resp ->
                    val loc = resp.header("Location")
                    when {
                        !loc.isNullOrBlank() -> absolutize(loc.trim(), base)
                        resp.isSuccessful -> url
                        else -> null
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "followRedirect failed: ${e.message}")
                null
            }
        }

    /** Resolve a possibly relative Location against the request base. */
    private fun absolutize(loc: String, base: String): String = when {
        loc.startsWith("http://") || loc.startsWith("https://") -> loc
        loc.startsWith("//") -> "https:$loc"
        loc.startsWith("/") -> base + loc
        else -> base + "/" + loc
    }

    /**
     * Rebuilds the signed get_video URL. Handles the current substring obfuscation
     * (both `prefix + (frag).substring(n)` forms) first, then a literal assignment.
     */
    private fun resolveMediaUrl(html: String, base: String): String? {
        val qs = SUBSTRING_ASSIGN.find(html)?.let { m ->
            val prefix = m.groupValues[1]
            val fragment = m.groupValues[2]
            val offset = m.groupValues[3].toIntOrNull() ?: 0
            if (offset !in 0..fragment.length) return@let null
            prefix + fragment.substring(offset)
        } ?: LITERAL_ASSIGN.find(html)?.let { m ->
            m.groupValues[1].replace("\\/", "/")
        } ?: return null

        val queryAt = qs.indexOf("get_video?")
        if (queryAt < 0) return null
        val query = qs.substring(queryAt + "get_video?".length)
            .substringBefore('"').substringBefore('\'').substringBefore('`').trim()

        // qs prefix can be protocol-relative ("//host/get_video?..."), absolute, or path-only
        val pre = qs.substring(0, queryAt)
        val streamBase = when {
            pre.startsWith("http://") || pre.startsWith("https://") -> pre
            pre.startsWith("//") -> "https:$pre"
            pre.isBlank() -> base
            else -> base + pre
        }.trimEnd('/')

        return "$streamBase/get_video?$query&stream=1"
    }

    private fun idFromUrl(url: String): String {
        Regex("""/[efv]/([A-Za-z0-9]+)""").find(url)?.let { return it.groupValues[1] }
        return url.substringAfterLast('/').substringBefore('?').removeSuffix(".mp4").ifBlank {
            url.trimEnd('/').substringAfterLast('/')
        }
    }

    companion object {
        private const val TAG = "StreamTapeCom"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/149.0.0.0 Safari/537.36"

        // '<prefix>' + ('<fragment>').substring(<offset>)
        private val SUBSTRING_ASSIGN = Regex(
            """getElementById\('botlink'\)\.innerHTML\s*=\s*'([^']*)'\s*\+\s*\('([^']*)'\)\.substring\((\d+)\)"""
        )
        private val LITERAL_ASSIGN = Regex(
            """getElementById\('botlink'\)\.innerHTML\s*=\s*["']([^"']*get_video\?[^"']*)["']"""
        )
    }
}