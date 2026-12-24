package com.mafiabokep

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URLEncoder

class MafiabokepProvider : MainAPI() {
    override var mainUrl = "https://mafiabokep.com"
    override var name = "Mafia Bokep"
    override val hasMainPage = true
    override var lang = "id"
    override val supportedTypes = setOf(TvType.NSFW)
    override val vpnStatus = VPNStatus.MightBeNeeded

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Mobile Safari/537.36"
    )

    override val mainPage = mainPageOf(
        "$mainUrl/" to "Latest",
        "$mainUrl/category/bokep-indo" to "Bokep Indo",
        "$mainUrl/category/bokep-viral" to "Bokep Viral",
        "$mainUrl/category/bokep-hijab" to "Bokep Hijab"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = if (page == 1) request.data else "${request.data.trimEnd('/')}/page/$page/"
        val document = app.get(url, headers = headers).document
        val home = document.select("a.card").mapNotNull { it.toSearchResult() }
        return newHomePageResponse(request.name, home)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val url = "$mainUrl/search?q=" + URLEncoder.encode(query, "UTF-8")
        val document = app.get(url, headers = headers).document
        return document.select("a.card").mapNotNull { it.toSearchResult() }
    }

    private fun Element.toSearchResult(): SearchResponse? {
        val href = attr("href").ifBlank { selectFirst("a")?.attr("href") ?: "" }
        if (href.isBlank()) return null
        val url = fixUrl(href)
        val img = selectFirst("img")
        val title = img?.attr("alt")?.ifBlank { text() }?.trim() ?: text().trim()
        if (title.isBlank()) return null
        val posterUrl = img?.attr("src")
        return newMovieSearchResponse(title, url, TvType.NSFW) {
            this.posterUrl = posterUrl
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val document = app.get(url, headers = headers).document
        val title = document.selectFirst("h1")?.text()?.trim() ?: "Unknown Title"
        val poster = document.selectFirst("meta[property=og:image]")?.attr("content")
        val description = document.selectFirst("meta[name=description]")?.attr("content")
        val recommended = document.select("a.card").mapNotNull { it.toSearchResult() }
        return newMovieLoadResponse(title, url, TvType.NSFW, url) {
            this.posterUrl = poster
            this.plot = description
            this.recommendations = recommended
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val document = app.get(data, headers = headers).document
        val iframes = document.select("iframe[src]").map { fixUrl(it.attr("src")) }.filter { it.startsWith("http") }
        if (iframes.isEmpty()) return false
        var emitted = false
        for (u in iframes) {
            try {
                loadExtractor(u, data, subtitleCallback) { link ->
                    emitted = true
                    callback(link)
                }
            } catch (e: Exception) {}
        }
        return emitted
    }
}