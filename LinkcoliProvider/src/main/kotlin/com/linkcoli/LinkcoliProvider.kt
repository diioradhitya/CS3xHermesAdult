package com.linkcoli

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URLEncoder

class LinkcoliProvider : MainAPI() {
    override var mainUrl = "https://linkcoli.com"
    override var name = "Linkcoli"
    override val hasMainPage = true
    override var lang = "id"
    override val supportedTypes = setOf(TvType.NSFW)

    override val mainPage = mainPageOf(
        "$mainUrl/" to "Latest",
        "$mainUrl/category/bokep-indo" to "Bokep Indo",
        "$mainUrl/category/bokep-viral" to "Bokep Viral",
        "$mainUrl/category/bokep-hijab" to "Bokep Hijab"
    )

    private fun pageUrl(base: String, page: Int): String {
        val clean = base.removeSuffix("/")
        if (page <= 1) return if (clean == mainUrl) "$mainUrl/" else clean
        return "$clean/page/$page"
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val url = pageUrl(request.data, page)
        val document = app.get(url).document
        val items = document.select("a.card").mapNotNull { it.toSearch() }
        return newHomePageResponse(request.name, items)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val url = "$mainUrl/search?q=" + URLEncoder.encode(query, "UTF-8")
        val document = app.get(url).document
        return document.select("a.card").mapNotNull { it.toSearch() }
    }

    private fun Element.toSearch(): SearchResponse? {
        val href = attr("href").trim()
        if (href.isBlank()) return null
        val url = fixUrl(href)
        val title = selectFirst(".title")?.text()?.trim().orEmpty()
            .ifBlank { attr("title").trim() }
        if (title.isBlank()) return null
        val poster = selectFirst("img")?.attr("src")
        return newMovieSearchResponse(title, url, TvType.NSFW) {
            this.posterUrl = poster
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val document = app.get(url).document
        val title = document.selectFirst("h1, meta[property=og:title]")?.let {
            if (it.tagName() == "meta") it.attr("content") else it.text()
        }?.trim() ?: return null
        val poster = document.selectFirst("meta[property=og:image]")?.attr("content")
        val description = document.selectFirst("meta[property=og:description], meta[name=description]")?.attr("content")
        return newMovieLoadResponse(title, url, TvType.NSFW, url) {
            this.posterUrl = poster
            this.plot = description
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val document = app.get(data).document
        val iframes = document.select("iframe").mapNotNull { iframe ->
            val src = iframe.attr("src").trim().takeIf { it.startsWith("http") }
                ?: iframe.attr("data-src").trim().takeIf { it.isNotBlank() }
                ?: iframe.attr("data-lazy-src").trim().takeIf { it.isNotBlank() }
            src?.let { fixUrl(it) }
        }.distinct()

        var emitted = false
        for (u in iframes) {
            val host = u.lowercase()
            if (host.contains("mumu.watch")) {
                MumuExtractor().getUrl(u, data, subtitleCallback) { link ->
                    emitted = true
                    callback(link)
                }
            } else {
                loadExtractor(u, data, subtitleCallback) { link ->
                    emitted = true
                    callback(link)
                }
            }
        }
        return emitted
    }
}
