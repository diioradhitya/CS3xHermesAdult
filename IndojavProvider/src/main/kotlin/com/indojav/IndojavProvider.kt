package com.indojav

import android.util.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element
import java.net.URLEncoder

/**
 * IndojavProvider for indojav.video
 *
 * Site structure:
 *   Homepage:       https://indojav.video/           -> "Update Video Terbaru" (latest videos)
 *   Category pages: https://indojav.video/tag?q=...    -> videos by genre/tag
 *   Detail page:    https://indojav.video/nonton/{id}/{slug}
 *   Video player:   iframe#videoPlayer src + changeServer('...') onclick handlers
 *   Search:         https://indojav.video/cari?q=...
 *
 * Homepage categories (exactly as requested):
 *   1. "Update Video Terbaru" -> /jav-sub-indo
 *   2. "Mother"               -> /tag?q=Mother
 *   3. "Female Teacher"       -> /tag?q=Female Teacher
 *   4. "Mature Women"         -> /tag?q=Mature Woman
 *   5. "Married Women"        -> /tag?q=Married Woman
 *   6. "Sister"               -> /tag?q=Sister
 */
class IndojavProvider : MainAPI() {

    override var mainUrl = "https://indojav.video"
    override var name = "Indojav"
    override val hasMainPage = true
    override var lang = "id"
    override val supportedTypes = setOf(TvType.NSFW)
    override val vpnStatus = VPNStatus.MightBeNeeded

    private val baseHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Mobile Safari/537.36",
        "Referer" to "$mainUrl/",
        "Accept-Language" to "id-ID,id;q=0.9,en;q=0.8"
    )

    private val seen: MutableSet<String> = java.util.Collections.synchronizedSet(LinkedHashSet())

    /** Homepage source definition: display title + fetch URL */
    private data class HomeSource(val title: String, val url: String)

    /**
     * Requested homepage categories mapped to their real URLs on the site.
     * Titles are exactly as the user wrote them.
     */
    private val homepageSources = listOf(
        HomeSource("Update Video Terbaru", "$mainUrl/jav-sub-indo"),
        HomeSource("Mother", "$mainUrl/tag?q=Mother"),
        HomeSource("Female Teacher", "$mainUrl/tag?q=Female Teacher"),
        HomeSource("Mature Women", "$mainUrl/tag?q=Mature Woman"),
        HomeSource("Married Women", "$mainUrl/tag?q=Married Woman"),
        HomeSource("Sister", "$mainUrl/tag?q=Sister"),
    )

    /** Resolve a possibly relative href against this provider's base. */
    private fun absolute(href: String): String = when {
        href.startsWith("http") -> href
        href.startsWith("//") -> "https:$href"
        href.startsWith("/") -> mainUrl + href
        else -> "$mainUrl/$href"
    }

    /**
     * Option A: WordPress image hosts (cumakentang1.wordpress.com,
     * imageswap.wordpress.com, ...) return HTTP 403 to CloudStream's Coil
     * loader in-app (200 via plain curl, but blocked for the app). Route
     * `*.wordpress.com` images through WordPress Photon CDN `i0.wp.com`,
     * which serves a cached 200 copy. Non-wordpress hosts are unchanged.
     */
    private fun rewriteCdn(u: String): String {
        if (u.isBlank()) return u
        val host = try {
            java.net.URI(u).host.orEmpty()
        } catch (e: Exception) { "" }
        val isWp = host == "wordpress.com" || host.endsWith(".wordpress.com")
        return if (isWp) {
            "https://i0.wp.com/" + u.removePrefix("https://").removePrefix("http://")
        } else u
    }

    /** Fetch a document with standard headers. */
    private suspend fun get(url: String, referer: String = "$mainUrl/"): org.jsoup.nodes.Document? = try {
        Log.d(TAG, "GET $url")
        val doc = app.get(url, headers = baseHeaders + ("Referer" to referer)).document
        Log.d(TAG, "GET $url -> ok (${doc.title().take(60)})")
        doc
    } catch (e: Exception) {
        Log.e(TAG, "GET $url failed: ${e.message}")
        null
    }

    /**
     * One listing card. The site has several markup variants across the homepage,
     * tag pages and search results:
     *   <div class="grid-item"><a href="/nonton/ID/slug">...<img src="..."><div class="grid-title">Title</div></a></div>
     *   <div class="mini-card"><a href="/nonton/ID/slug"><img src="..."><a class="mini-title">Title</a></a></div>
     *   <div class="grid-item">...<img...><a href=...><b>Title</b></a></div>
     */
    private fun Element.toSearch(): SearchResponse? {
        // Find the video anchor (all variants link to /nonton/...)
        val link = selectFirst("a[href*='/nonton/']")
            ?: selectFirst("a.grid-title[href]")
            ?: selectFirst("a.mini-title[href]")
            ?: return null

        val href = link.attr("href").trim()
        if (href.isBlank()) return null
        val url = absolute(href)
        if (!url.startsWith("http")) return null

        // Collect candidate titles from the many possible places
        val titleCandidates: List<String?> = listOf(
            link.attr("title").trim().takeIf { it.isNotBlank() },
            link.selectFirst(".grid-title")?.text()?.trim()?.takeIf { it.isNotBlank() },
            link.selectFirst(".mini-title")?.text()?.trim()?.takeIf { it.isNotBlank() },
            selectFirst(".grid-title")?.text()?.trim()?.takeIf { it.isNotBlank() },
            selectFirst(".mini-title")?.text()?.trim()?.takeIf { it.isNotBlank() },
            link.selectFirst("b")?.text()?.trim()?.takeIf { it.isNotBlank() },
            link.selectFirst("img")?.attr("alt")?.trim()?.takeIf { it.isNotBlank() },
            link.text()?.trim()?.takeIf { it.isNotBlank() }
        )
        val title = titleCandidates.firstOrNull { it != null } ?: return null

        // Collect poster (image may be inside the anchor or elsewhere in the card)
        val img = link.selectFirst("img") ?: selectFirst("img")
        var poster = ""
        if (img != null) {
            // jsoup attr() returns "" when not present; prefer lazy-loading attrs, then src
            val raw = listOf("data-src", "data-lazy-src", "data-original", "src", "srcset")
                .mapNotNull { attr ->
                    img.attr(attr).trim().takeIf { it.isNotBlank() }
                }
                .firstOrNull().orEmpty()
            // srcset can contain "url width, url2 width2"; take the first url
            poster = raw.substringBefore(",").substringBefore(" ").trim()
        }
        // Make poster absolute against the provider base, then Option A CDN rewrite
        val fullPoster = rewriteCdn(when {
            poster.isBlank() -> ""
            poster.startsWith("http") -> poster
            poster.startsWith("//") -> "https:$poster"
            poster.startsWith("/") -> "$mainUrl$poster"
            else -> "$mainUrl/$poster"
        })

        // Dedupe
        if (!seen.add(url)) return null

        return newMovieSearchResponse(title, url, TvType.NSFW) {
            if (fullPoster.isNotBlank()) {
                this.posterUrl = fullPoster
                // Image hosts (wordpress.com / xtgem.com / dmm / blogger) return HTTP 403
                // when CloudStream's image loader sends no Referer/UA; supply them.
                this.posterHeaders = mapOf(
                    "Referer" to "$mainUrl/",
                    "User-Agent" to baseHeaders["User-Agent"].orEmpty()
                )
            }
        }
    }

    /**
     * Parse a listing page (homepage, tag page, search results).
     * Multiple HTML structures exist, try them all.
     */
    private fun org.jsoup.nodes.Document.parseVideoList(): List<SearchResponse> {
        val items = mutableListOf<SearchResponse>()

        // Pattern 1: .grid-item (tag pages, /jav-sub-indo)
        select(".grid-item").forEach { card ->
            card.toSearch()?.let { items.add(it) }
        }

        // Pattern 2: .mini-card (homepage)
        select(".mini-card").forEach { card ->
            card.toSearch()?.let { items.add(it) }
        }

        // Pattern 3: .grid-item with different structure (detail page "New Update")
        select("div.grid-item").forEach { card ->
            card.toSearch()?.let { items.add(it) }
        }

        return items.distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        // Page 1: show all 6 requested homepage categories as rows.
        // Subsequent pages return empty to stop pagination (each category is a fixed set).
        if (page <= 1) {
            val rows = homepageSources.map { src ->
                val items = fetchCategoryPosts(src.url)
                Log.d(TAG, "Homepage row '${src.title}' -> ${items.size} items")
                HomePageList(src.title, items, false)
            }
            val total = rows.sumOf { it.list.size }
            Log.d(TAG, "main page 1 -> ${rows.size} rows, $total new items")
            return newHomePageResponse(rows, rows.any { it.list.isNotEmpty() })
        }

        return newHomePageResponse(emptyList(), false)
    }

    /** Fetch posts from a category URL (homepage or tag page). */
    private suspend fun fetchCategoryPosts(url: String): List<SearchResponse> {
        val doc = get(url) ?: return emptyList()
        val items = doc.parseVideoList()
        items.forEach { seen.add(it.url) }
        return items
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val url = "$mainUrl/cari?q=${URLEncoder.encode(query.trim(), "UTF-8")}"
        val doc = get(url) ?: return emptyList()
        val items = doc.parseVideoList()
        Log.d(TAG, "search '$query' -> ${items.size} items")
        return items
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = get(url) ?: return null

        // Title from h1 or og:title or <title>
        var title = doc.selectFirst("h1")?.text()?.trim()
        if (title.isNullOrBlank()) {
            title = doc.selectFirst("meta[property='og:title']")?.attr("content")?.trim()
        }
        if (title.isNullOrBlank()) {
            title = doc.title().substringBefore(" - ").trim()
        }
        if (title.isNullOrBlank()) return null

        // Poster from og:image or the on-page poster image
        var poster = doc.selectFirst("meta[property='og:image']")?.attr("content")?.trim()
        if (poster.isNullOrBlank()) {
            poster = doc.selectFirst("img[itemprop=image]")?.attr("src")?.trim()
        }
        if (poster.isNullOrBlank()) {
            poster = doc.selectFirst(".poster-col img")?.attr("src")?.trim()
        }

        // Plot / description
        var plot = doc.selectFirst("meta[property='og:description']")?.attr("content")?.trim()
        if (plot.isNullOrBlank()) {
            plot = doc.selectFirst("meta[name='description']")?.attr("content")?.trim()
        }

        // Tags / genres
        val tags = doc.select("a[href*='/tag?q=']").map { it.text().trim() }.distinct()

        // loadLinks will read the video player from this same URL
        return newMovieLoadResponse(title, url, TvType.NSFW, url) {
            if (!poster.isNullOrBlank() && poster.startsWith("http")) posterUrl = rewriteCdn(poster)
            if (!plot.isNullOrBlank()) this.plot = plot
            this.tags = tags
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (data.isBlank()) return false

        val postDoc = get(data) ?: return false

        val serverUrls = linkedSetOf<String>()

        // Primary player iframe (iframe#videoPlayer / any iframe with a src)
        postDoc.selectFirst("iframe#videoPlayer, iframe[src]")?.let { iframe ->
            val src = iframe.attr("src").trim()
            if (src.isNotBlank()) {
                serverUrls.add(absolute(src))
            }
        }

        // Server-switch buttons use onclick="changeServer('URL', this)"
        val scriptText = postDoc.select("script").map { it.data() }.joinToString("\n")
        val serverUrlRegex = Regex("""changeServer\(\s*['"]([^'"]+)['"]""")
        serverUrlRegex.findAll(scriptText).forEach { m ->
            serverUrls.add(absolute(m.groupValues[1]))
        }

        // Also any onclick handler on buttons that embeds a url
        postDoc.select(".server-buttons [onclick]").forEach { el ->
            val onclick = el.attr("onclick")
            Regex("""https?://[^\s'\"\)]+""").findAll(onclick).forEach { m ->
                serverUrls.add(absolute(m.groupValues[0]))
            }
        }

        val usable = serverUrls.filter { it.startsWith("http") && !it.contains("indojav.video") }
        if (usable.isEmpty()) {
            Log.e(TAG, "no video player url found on $data")
            return false
        }

        Log.d(TAG, "${usable.size} server url(s) found on detail page")
        usable.forEachIndexed { i, u -> Log.d(TAG, "SRV[$i] $u") }

        // Route each server url through loadExtractor so registered extractors
        // (this plugin's VidaraExtractor + CloudStream built-ins for
        // streamtape.com / doodstream.com / ...) resolve it to a real stream.
        var producedAny = false
        usable.forEachIndexed { i, url ->
            try {
                loadExtractor(url, mainUrl, subtitleCallback) { link ->
                    producedAny = true
                    callback(link)
                }
            } catch (e: Exception) {
                Log.e(TAG, "extractor failed for SRV[$i] $url: ${e.message}")
            }
        }

        return producedAny
    }

    companion object {
        private const val TAG = "Indojav"
    }
}