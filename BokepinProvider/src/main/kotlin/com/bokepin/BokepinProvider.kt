package com.bokepin

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.*
import android.util.Log
import org.jsoup.nodes.Element

class BokepinProvider : MainAPI() {
    override var mainUrl = "https://bokepin.my"
    override var name = "Bokepin"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val hasDownloadSupport = false
    override val supportedTypes = setOf(TvType.Movie, TvType.NSFW)

    private fun fixUrl(url: String): String {
        return when {
            url.startsWith("http") -> url
            url.startsWith("//") -> "https:$url"
            url.startsWith("/") -> "$mainUrl$url"
            else -> "$mainUrl/$url"
        }
    }

    private fun parseCard(el: Element): SearchResponse? {
        val a = el.selectFirst("a.video-card") ?: el.selectFirst("a[href^=/nonton/]") ?: return null
        val href = a.attr("href")
        val url = fixUrl(href)
        val title = a.attr("title").ifBlank { a.selectFirst(".title")?.text() }.orEmpty().trim()
        if (title.isBlank()) return null
        val poster = a.selectFirst("img")?.let { img ->
            val src = img.attr("data-src").ifBlank { img.attr("src") }
            fixUrl(src)
        }
        val dur = a.selectFirst(".duration")?.text()
        return newMovieSearchResponse(title, url) {
            this.posterUrl = poster
        }
    }

    private fun parseDuration(s: String): Int? {
        val parts = s.trim().split(":")
        return try {
            when (parts.size) {
                2 -> parts[0].toInt() * 60 + parts[1].toInt()
                3 -> parts[0].toInt() * 3600 + parts[1].toInt() * 60 + parts[2].toInt()
                else -> null
            }
        } catch (e: Exception) { null }
    }

    override val mainPage = mainPageOf(
        "$mainUrl/?page={page}" to "Update Terbaru",
        "$mainUrl/kategori/bokep-indonesia?page={page}" to "Bokep Indonesia",
        "$mainUrl/kategori/bokep-jilbab?page={page}" to "Bokep Jilbab",
        "$mainUrl/kategori/bokep-viral?page={page}" to "Bokep Viral"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = request.data.replace("{page}", page.toString())
        val doc = app.get(url).document
        val items = doc.select("a.video-card").mapNotNull { parseCard(it) }
        val row = HomePageList(request.name, items, false)
        return newHomePageResponse(listOf(row), items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val url = "$mainUrl/?search=${java.net.URLEncoder.encode(query, "UTF-8")}"
        val doc = app.get(url).document
        return doc.select("a.video-card").mapNotNull { parseCard(it) }
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url).document
        val title = doc.selectFirst("h1.video-title")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.substringBefore(" - ")?.trim()
            ?: "Bokepin Video"
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
        val duration = doc.selectFirst("meta[property=og:video:duration]")?.attr("content")?.toIntOrNull()
            ?: doc.selectFirst("script[type=application/ld+json]")?.data()?.let { json ->
                Regex("\"duration\"\\s*:\\s*\"PT(\\d+)M(\\d+)S\"").find(json)?.let { m ->
                    m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
                }
            }
        val cats = doc.select(".video-cats a").map { it.text().trim() }

        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.plot = plot
            this.duration = duration
            this.tags = cats
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = app.get(data).document

        // player page URL (iframe or meta contentUrl)
        val playerUrl = doc.selectFirst("iframe[src*='bigdood']")?.attr("src")
            ?: doc.selectFirst("meta[property=og:video]")?.attr("content")
            ?: doc.selectFirst("script[type=application/ld+json]")?.data()?.let { json ->
                Regex("\"embedUrl\"\\s*:\\s*\"([^\"]+)\"").find(json)?.groupValues?.get(1)
            }
        if (playerUrl.isNullOrBlank()) {
            Log.e(TAG, "no player url on $data")
            return false
        }

        val playerDoc = try { app.get(playerUrl).document } catch (e: Exception) { null }
        val mirrors = mutableListOf<String>()
        if (playerDoc != null) {
            playerDoc.select("[data-url]").forEach { el ->
                val u = el.attr("data-url")
                if (u.isNotBlank()) mirrors.add(decodeUrl(u))
            }
            // also try iframe src
            playerDoc.select("iframe").forEach { iframe ->
                val src = iframe.attr("src")
                if (src.isNotBlank() && !src.startsWith("about:")) mirrors.add(src)
            }
        }
        // fallback: try the playerUrl itself
        if (mirrors.isEmpty()) mirrors.add(playerUrl)

        val distinct = mirrors.map { it.trim() }.distinct()
        if (distinct.isEmpty()) return false

        // Prioritize Vidara source first; keep other mirrors after, stable order.
        val vidaraFirst = distinct.filter { it.contains("vidara", ignoreCase = true) }
        val rest = distinct.filterNot { it.contains("vidara", ignoreCase = true) }
        val ordered = vidaraFirst + rest

        var produced = false
        ordered.forEach { url ->
            try {
                loadExtractor(url, mainUrl, subtitleCallback) { link ->
                    produced = true
                    callback(link)
                }
            } catch (e: Exception) {
                Log.e(TAG, "extractor failed for $url: ${e.message}")
            }
        }
        return produced
    }

    private fun decodeUrl(u: String): String {
        // data-url is sometimes URL-encoded (e.g. https%3A%2F%2F...)
        val raw = u.trim()

        // Bigdood wraps real mirrors in a proxy:
        //   https://player.bigdood.asia/p/<url-encoded inner embed>
        // Unwrap to the inner embed URL (firestream.to / vidara.so / peeplayer / ...).
        val proxied = BIGDOOD_PROXY.find(raw)
        if (proxied != null) {
            val innerEncoded = proxied.groupValues[1]
            val inner = try { java.net.URLDecoder.decode(innerEncoded, "UTF-8") } catch (e: Exception) { innerEncoded }
            if (inner.startsWith("http")) return inner
        }

        return try {
            val decoded = java.net.URLDecoder.decode(raw, "UTF-8")
            if (decoded.startsWith("http")) decoded else raw
        } catch (e: Exception) { raw }
    }

    companion object {
        private const val TAG = "Bokepin"
        // matches https://player.bigdood.asia/p/<encoded inner URL>  (and play1/play2.*)
        private val BIGDOOD_PROXY = Regex("""https?://[^/]*bigdood[^/]*/p/(.+)$""")
    }
}