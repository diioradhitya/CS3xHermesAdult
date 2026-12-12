package com.bokepin

import android.util.Log
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Vidara (vidara.so / vidara.to) embed extractor.
 *
 * Verified live against `https://vidara.so/e/<filecode>`:
 *   POST https://vidara.so/api/stream
 *   Content-Type: application/json
 *   {"filecode":"<code>","device":"desktop","codecs":[]}
 *   -> {"streaming_url":"https://<node>/hls/.../master.m3u8?token=...", ...}
 *
 * Bigdood mirrors expose vidara.so (proxied); unwrapping yields this URL.
 */
class VidaraSoExtractor : ExtractorApi() {
    override val name = "Vidara"
    override val mainUrl = "https://vidara.so"
    override val requiresReferer = true

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        // pick base from actual host (vidara.so or vidara.to)
        val host = url.substringAfter("://").substringBefore('/')
        val base = if (host.isNotBlank()) "https://${host.removePrefix("www.")}" else "https://vidara.so"

        val filecode = FILECODE.find(url)?.groupValues?.get(1)
            ?: url.substringAfterLast('/').substringBefore('?').trim().ifBlank { null }
        if (filecode.isNullOrBlank()) {
            Log.e(TAG, "cannot parse filecode from $url")
            return
        }

        val body = buildString {
            append("{\"filecode\":\"").append(filecode.replace("\"", "\\\"")).append("\"")
            append(",\"device\":\"desktop\",\"codecs\":[]}")
        }

        val resp = try {
            app.post(
                "$base/api/stream",
                headers = mapOf(
                    "Content-Type" to "application/json",
                    "Accept" to "application/json",
                    "Referer" to "$base/",
                    "User-Agent" to USER_AGENT
                ),
                requestBody = body.toByteArray(Charsets.UTF_8).toRequestBody(JSON_MEDIA)
            ).text
        } catch (e: Exception) {
            Log.e(TAG, "POST /api/stream failed for $filecode: ${e.message}")
            return
        }

        val streamingUrl = STREAMING_URL.find(resp)?.groupValues?.get(1)?.replace("\\/", "/")
            ?: run {
                Log.e(TAG, "no streaming_url for $filecode :: ${resp.take(160)}")
                return
            }

        val linkType = if (streamingUrl.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
        callback(
            newExtractorLink(name, name, streamingUrl, linkType) {
                this.referer = "$base/"
                this.headers = mapOf("User-Agent" to USER_AGENT, "Referer" to "$base/")
            }
        )
    }

    companion object {
        private const val TAG = "Vidara"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/149.0.0.0 Safari/537.36"
        private val JSON_MEDIA = "application/json".toMediaTypeOrNull()
        private val FILECODE = Regex("""/[efv]/([A-Za-z0-9]+)""")
        private val STREAMING_URL = Regex(""""streaming_url"\s*:\s*"([^"]+)"""")
    }
}