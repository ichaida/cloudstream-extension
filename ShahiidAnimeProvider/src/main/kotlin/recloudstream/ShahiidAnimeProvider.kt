package recloudstream

import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.amapIndexed
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * Provider for shahiid-anime.net, an Arabic anime streaming site on WordPress.
 *
 * - Anime movies live under /anime/, seasons under /seasons|seasonsDubbed/,
 *   series (season collections) under /series|serieses|seriesDubbed/ and
 *   episodes under /episodes|episodesDubbed|episodeses/
 * - Player iframes are resolved through the theme's admin-ajax endpoint and
 *   delegated to extractors (Share4Max/Megamax have their own extractor here,
 *   the rest are built into CloudStream)
 */
class ShahiidAnimeProvider : MainAPI() {
    override var mainUrl = "https://shahiid-anime.net"
    override var name = "Shahiid Anime"
    override val supportedTypes = setOf(TvType.TvSeries, TvType.Movie)
    override var lang = "ar"
    override val hasMainPage = true

    companion object {
        private const val MAX_SEASONS = 12

        // Episode titles look like "... الحلقة 01 مترجمة"
        private val EPISODE_NUMBER_REGEX = Regex("""الحلقة\s*(\d+)""")
        private val TITLE_SUFFIX_REGEX = Regex("""\s*[–-]\s*Shahiid Anime\s*$""")
    }

    // ---- Episode server model (parsed per page, never serialized as data) ----

    private data class Source(
        val label: String? = null,
        val serverId: String? = null,
        val postId: String? = null,
        val iframe: String? = null,
    )

    private enum class PageKind { MOVIE, SEASON, SERIES }

    // ---- Helpers ----

    private fun String.cleanName(): String = replace("\u200B", "").trim()

    /**
     * Jsoup's absUrl needs a non-empty baseUri, which NiceHttp fragments don't
     * carry; resolve manually against the known absolute attribute values.
     */
    private fun String.toAbsoluteUrl(): String = when {
        startsWith("http") -> this
        startsWith("//") -> "https:$this"
        startsWith("/") -> mainUrl + this
        else -> this
    }

    private fun Document.ogTitle(): String? =
        selectFirst("meta[property=og:title]")?.attr("content")
            ?.replace(TITLE_SUFFIX_REGEX, "")?.cleanName()

    private fun Document.ogImage(): String? =
        selectFirst("meta[property=og:image]")?.attr("content")

    private fun Document.ogDescription(): String? =
        selectFirst("meta[property=og:description]")?.attr("content")?.cleanName()

    private fun Document.pageTitle(): String =
        ogTitle() ?: selectFirst("h1")?.text()?.cleanName() ?: "Unknown"

    private fun urlKind(url: String): PageKind {
        val segment = url.substringAfter("shahiid-anime.net/", "").substringBefore('/')
        return when (segment) {
            "anime" -> PageKind.MOVIE
            "seasons", "seasonsDubbed" -> PageKind.SEASON
            "series", "serieses", "seriesDubbed" -> PageKind.SERIES
            else -> throw ErrorLoadingException("Unsupported URL: $url")
        }
    }

    /** Parse the `.one-poster` card grid used by the homepage and every listing. */
    private fun parseCards(container: Element): List<SearchResponse> =
        container.select(".one-poster").mapNotNull { card ->
            val wrap = card.selectFirst(".wrap-poster") ?: return@mapNotNull null
            val link = wrap.selectFirst("h2 a[href]") ?: wrap.selectFirst("a[href]")
                ?: return@mapNotNull null
            val url = link.attr("href").toAbsoluteUrl()
                .takeIf { it.startsWith("http") } ?: return@mapNotNull null
            val title = link.text().ifBlank { wrap.selectFirst("img")?.attr("alt") ?: "" }
                .cleanName()
                .ifBlank { return@mapNotNull null }
            val poster = wrap.selectFirst("img")?.attr("src")?.toAbsoluteUrl()
            when {
                url.contains("/anime/") -> newMovieSearchResponse(title, url, TvType.Movie) {
                    this.posterUrl = poster
                }
                url.contains("/season") || url.contains("/series") -> newTvSeriesSearchResponse(
                    title,
                    url,
                    TvType.TvSeries
                ) {
                    this.posterUrl = poster
                }
                else -> newMovieSearchResponse(title, url, TvType.Movie) {
                    this.posterUrl = poster
                }
            }
        }

    /** Episode list on a season page: `nav.navbar-dark` blocks, one per episode. */
    private fun parseEpisodeNavs(doc: Document): List<Pair<String, String>> =
        doc.select("nav.navbar-dark").mapNotNull { nav ->
            val link = nav.selectFirst("a[href*=/episodes]") ?: return@mapNotNull null
            val href = link.attr("href").toAbsoluteUrl()
                .takeIf { it.startsWith("http") } ?: return@mapNotNull null
            val title = link.text().cleanName().ifBlank { return@mapNotNull null }
            href to title
        }.distinctBy { it.first }

    /**
     * Player servers of a single episode/movie page. Episodes carry
     * `data-server-id` (resolved through admin-ajax), movies carry inline
     * `data-frameserver` iframes.
     */
    private fun parseServerButtons(doc: Document): List<Source> {
        val serverButtons = doc.select("a.buttosn[data-server-id]").mapNotNull { el ->
            val serverId = el.attr("data-server-id").ifBlank { return@mapNotNull null }
            Source(
                label = el.text().cleanName(),
                serverId = serverId,
                postId = el.attr("data-post").ifBlank { null },
            )
        }
        if (serverButtons.isNotEmpty()) return serverButtons

        return doc.select("a.buttosn[data-frameserver]").mapNotNull { el ->
            val frameHtml = el.attr("data-frameserver").ifBlank { return@mapNotNull null }
            val iframe = Jsoup.parseBodyFragment(frameHtml).selectFirst("iframe[src]")
                ?: return@mapNotNull null
            Source(
                label = el.text().cleanName(),
                iframe = iframe.attr("src").toAbsoluteUrl().takeIf { it.startsWith("http") },
            )
        }
    }

    // ---- API ----

    override val mainPage = mainPageOf(
        "$mainUrl/" to "الرئيسية",
        "$mainUrl/episodes/" to "أحدث الحلقات المترجمة",
        "$mainUrl/episodesDubbed/" to "أحدث الحلقات المدبلجة",
        "$mainUrl/episodeses/" to "حلقات المسلسلات الأجنبية",
        "$mainUrl/anime/" to "أفلام الآنمي",
        "$mainUrl/series/" to "أنميات مترجمة",
        "$mainUrl/seriesDubbed/" to "أنميات مدبلجة",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        return try {
            if (request.data == "$mainUrl/") {
                if (page > 1) return newHomePageResponse(emptyList(), false)
                val doc = app.get(mainUrl).document
                val rows = doc.select(".one-home-box").mapNotNull { box ->
                    val title = box.selectFirst(".box-title h2")?.text()?.cleanName()
                        ?: return@mapNotNull null
                    val cards = parseCards(box)
                    if (cards.isEmpty()) return@mapNotNull null
                    HomePageList(title, cards, isHorizontalImages = true)
                }
                newHomePageResponse(rows, hasNext = false)
            } else {
                val pageUrl = request.data.removeSuffix("/") + "/page/$page/"
                val doc = app.get(pageUrl).document
                newHomePageResponse(
                    listOf(HomePageList(request.name, parseCards(doc))),
                    hasNext = doc.selectFirst("link[rel=next]") != null
                )
            }
        } catch (e: Exception) {
            logError(e)
            newHomePageResponse(emptyList(), false)
        }
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        return try {
            parseCards(app.get(mainUrl, params = mapOf("s" to query)).document)
        } catch (e: Exception) {
            logError(e)
            null
        }
    }

    override suspend fun load(url: String): LoadResponse {
        return when (urlKind(url)) {
            PageKind.MOVIE -> loadSingle(url)
            PageKind.SEASON -> loadSeason(url)
            PageKind.SERIES -> loadSeries(url)
        }
    }

    /** A directly playable page: an episode or an anime movie. */
    private suspend fun loadSingle(url: String): LoadResponse {
        val doc = app.get(url, referer = mainUrl).document
        // Data is the page url itself; loadLinks re-fetches it to resolve the
        // player servers. It is absolute so cs3's fixUrl leaves it untouched.
        return newMovieLoadResponse(doc.pageTitle(), url, TvType.Movie, url) {
            posterUrl = doc.ogImage()
            plot = doc.ogDescription()
        }
    }

    /** A season page: its episodes are listed as `nav.navbar-dark` blocks. */
    private suspend fun loadSeason(url: String): LoadResponse {
        val doc = app.get(url, referer = mainUrl).document
        val episodes = parseEpisodeNavs(doc).mapIndexed { index, (episodeUrl, episodeTitle) ->
            newEpisode(episodeUrl) {
                name = episodeTitle
                episode = EPISODE_NUMBER_REGEX.find(episodeTitle)
                    ?.groupValues?.get(1)?.toIntOrNull() ?: (index + 1)
            }
        }.sortedBy { it.episode }

        return newTvSeriesLoadResponse(
            doc.pageTitle(),
            url,
            TvType.TvSeries,
            episodes
        ) {
            posterUrl = doc.ogImage()
            plot = doc.ogDescription()
        }
    }

    /** A series page: a collection of season pages, merged into one response. */
    private suspend fun loadSeries(url: String): LoadResponse {
        val doc = app.get(url, referer = mainUrl).document
        val poster = doc.ogImage()
        val plot = doc.ogDescription()

        val seasonUrls = doc.select("a[href*=/seasons]")
            .map { it.attr("href").toAbsoluteUrl() }
            .filter { it.startsWith("http") }
            .filterNot { it == "$mainUrl/seasons/" || it == "$mainUrl/seasonsDubbed/" }
            .distinct()
            .take(MAX_SEASONS)
        if (seasonUrls.isEmpty()) throw ErrorLoadingException("No seasons found: $url")

        val episodes = seasonUrls.amapIndexed { seasonIndex, seasonUrl ->
            val seasonDoc = app.get(seasonUrl, referer = mainUrl).document
            parseEpisodeNavs(seasonDoc).map { (episodeUrl, episodeTitle) ->
                Triple(seasonIndex + 1, episodeUrl, episodeTitle)
            }
        }.flatten().distinctBy { it.second }.map { (season, episodeUrl, episodeTitle) ->
            newEpisode(episodeUrl) {
                name = episodeTitle
                this.season = season
                episode = EPISODE_NUMBER_REGEX.find(episodeTitle)
                    ?.groupValues?.get(1)?.toIntOrNull()
            }
        }.sortedWith(compareBy({ it.season }, { it.episode ?: Int.MAX_VALUE }))

        return newTvSeriesLoadResponse(doc.pageTitle(), url, TvType.TvSeries, episodes) {
            this.posterUrl = poster
            this.plot = plot
        }
    }

    /** Fetch the player iframe of one episode server through admin-ajax. */
    private suspend fun getServerIframe(postId: String?, serverId: String?): String? {
        if (postId.isNullOrBlank() || serverId.isNullOrBlank()) return null
        val doc = app.get(
            "$mainUrl/wp-admin/admin-ajax.php",
            params = mapOf(
                "action" to "codecanal_ajax_request",
                "post" to postId,
                "server_id" to serverId,
                "serv" to "_server_movie_$serverId",
            ),
            referer = mainUrl
        ).document
        return doc.selectFirst("iframe[src]")?.attr("src")?.toAbsoluteUrl()
            ?.takeIf { it.startsWith("http") }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        // Episode data is the absolute episode/movie page url
        if (!data.startsWith("http")) return false
        val sources = parseServerButtons(app.get(data, referer = mainUrl).document)
        if (sources.isEmpty()) return false

        sources.amap { source ->
            try {
                val iframe = source.iframe ?: getServerIframe(source.postId, source.serverId)
                    ?: return@amap
                loadExtractor(iframe, mainUrl, subtitleCallback, callback)
            } catch (e: Exception) {
                // One dead server/mirror must not kill the others
                logError(e)
            }
        }
        return true
    }
}
