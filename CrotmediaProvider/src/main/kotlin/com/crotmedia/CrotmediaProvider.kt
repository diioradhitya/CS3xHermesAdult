package com.crotmedia

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.*
import android.util.Log
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.jsoup.nodes.Element

class CrotmediaProvider : MainAPI() {
    override var mainUrl = "https://crotmedia.com"
    override var name = "Crot Media"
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
        val a = el.selectFirst("a[href^=/media/]") ?: el.selectFirst("a.block") ?: return null
        val href = a.attr("href")
        val url = fixUrl(href)
        val title = el.selectFirst(".video-card-title")?.text()?.trim()
            ?: a.attr("title").trim().ifBlank { null }
            ?: return null
        val poster = el.selectFirst("img.video-card-image")?.attr("src")
            ?: el.selectFirst("img")?.attr("src")
        val dur = el.selectFirst(".video-badge-duration")?.text()?.trim()
        return newMovieSearchResponse(title, url) {
            this.posterUrl = poster?.let { fixUrl(it) }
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

    // slug groups combined into one homepage row
    private val homepageGroups: List<Pair<String, List<String>>> = listOf(
        "Terbaru" to listOf("__terbaru__"),
        "Populer" to listOf("__populer__"),
        "Bokep Hijab / Bokep Jilbab / Hijab / Jilbab" to listOf("bokep-hijab", "bokep-jilbab", "hijab-jilbab", "hijab", "jilbab"),
        "Bokep Tante / Bokep STW / Bokep Binor STW" to listOf("tante", "stw", "bokep-binor-stw", "binor"),
        "Bokep Premium" to listOf("premium"),
        "Bokep Indonesia" to listOf("bokep-indonesia", "indonesia", "bokep-indo", "indo")
    )

    override val mainPage = mainPageOf(
        "$mainUrl/terbaru?page={page}" to "Terbaru",
        "$mainUrl/?sort=popular&page={page}" to "Populer"
    )

    // We override getMainPage entirely to handle combined categories.
    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        // For page > 1 only the single-row endpoints are paginated; combined rows return empty.
        // Simpler: only serve page 1 fully.
        if (page > 1) {
            // paginate the requested single source if possible
            val url = request.data.replace("{page}", page.toString())
            val doc = try { app.get(url).document } catch (e: Exception) { null }
            val items = doc?.select("article.video-card")?.mapNotNull { parseCard(it) } ?: emptyList()
            val row = HomePageList(request.name, items, false)
            return newHomePageResponse(listOf(row), items.isNotEmpty())
        }

        // page 1: build all rows concurrently
        val rows = coroutineScope {
            homepageGroups.map { (title, slugs) ->
                async {
                    val items = fetchGroup(slugs)
                    Log.d(TAG, "row '$title' -> ${items.size}")
                    HomePageList(title, items, false)
                }
            }.map { it.await() }
        }
        return newHomePageResponse(rows, rows.any { it.list.isNotEmpty() })
    }

    private suspend fun fetchGroup(slugs: List<String>): List<SearchResponse> {
        if (slugs == listOf("__terbaru__")) {
            val doc = try { app.get("$mainUrl/terbaru").document } catch (e: Exception) { null }
            return doc?.select("article.video-card")?.mapNotNull { parseCard(it) }?.distinctBy { it.url } ?: emptyList()
        }
        if (slugs == listOf("__populer__")) {
            val doc = try { app.get("$mainUrl/?sort=popular").document } catch (e: Exception) { null }
            return doc?.select("article.video-card")?.mapNotNull { parseCard(it) }?.distinctBy { it.url } ?: emptyList()
        }
        // combined: fetch each slug concurrently, merge & dedupe
        val results = coroutineScope {
            slugs.map { slug ->
                async {
                    val doc = try { app.get("$mainUrl/kategori/$slug").document } catch (e: Exception) { null }
                    doc?.select("article.video-card")?.mapNotNull { parseCard(it) } ?: emptyList()
                }
            }.map { it.await() }
        }
        val merged = mutableListOf<SearchResponse>()
        val seen = mutableSetOf<String>()
        for (list in results) {
            for (item in list) {
                if (seen.add(item.url)) merged.add(item)
            }
        }
        return merged
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val url = "$mainUrl/?search=${java.net.URLEncoder.encode(query, "UTF-8")}"
        val doc = app.get(url).document
        return doc.select("article.video-card").mapNotNull { parseCard(it) }
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url).document
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.substringBefore(" - ")?.trim()
            ?: "Crot Media Video"
        // Hero/main thumbnail lives in #video-placeholder as an img with
        // loading="eager" / fetchpriority="high" / width>=1000 (hosted on
        // imgds.net/snaps/*.jpg OR cdn.teknolur). Sidebar cards are 384x216.
        val allImgs = doc.select("img")
        val poster = allImgs.firstOrNull { el ->
            val w = el.attr("width").toIntOrNull() ?: 0
            el.attr("loading") == "eager" || el.attr("fetchpriority") == "high" ||
                (el.attr("class").contains("object-cover") && w >= 1000)
        }?.attr("src")
            ?: allImgs.firstOrNull { (it.attr("width").toIntOrNull() ?: 0) >= 1000 }?.attr("src")
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
        val plot = doc.selectFirst("meta[property=og:description]")?.attr("content")
        val duration = doc.selectFirst("script")?.data()?.let { js ->
            Regex("embedUrl").find(js); null
        }
        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
            this.plot = plot
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val resp = app.get(data)
        val raw = resp.text
        val doc = resp.document
        val embedUrl = Regex("""embedUrl\s*=\s*"([^"]+)"""").find(raw)?.groupValues?.get(1)
            ?.replace("\\/", "/")
        val playerUrl = embedUrl ?: doc.selectFirst("a[href*='bigdood']")?.attr("href")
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
            playerDoc.select("iframe").forEach { iframe ->
                // iframe data-source carries the real mirror URL (bigdood proxy uses data-source, not src)
                val ds = iframe.attr("data-source")
                if (!ds.isNullOrBlank()) mirrors.add(decodeUrl(ds))
                val src = iframe.attr("src")
                if (src.isNotBlank() && !src.startsWith("about:")) mirrors.add(src)
            }
        }
        if (mirrors.isEmpty()) mirrors.add(playerUrl)

        val distinct = mirrors.map { it.trim() }.distinct()
        if (distinct.isEmpty()) return false

        var produced = false
        distinct.forEach { url ->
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
        return try {
            val decoded = java.net.URLDecoder.decode(u, "UTF-8")
            if (decoded.startsWith("http")) decoded else u
        } catch (e: Exception) { u }
    }

    companion object {
        private const val TAG = "Crotmedia"
    }
}