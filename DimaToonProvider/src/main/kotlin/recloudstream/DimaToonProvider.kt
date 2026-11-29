package recloudstream

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.TvSeriesSearchResponse
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.jsoup.Jsoup
import java.net.URLDecoder

/**
 * Provider for dima-toon.com, an Arabic cartoon streaming site built on WordPress.
 *
 * The site exposes an open REST API which this provider uses entirely:
 * - Series (seasons) are terms of the `cartoon` taxonomy
 * - Episodes are posts of the `cartoon-episode` post type, each holding a
 *   direct MP4 `<source>` in `content.rendered`
 */
class DimaToonProvider : MainAPI() {
    override var mainUrl = "https://www.dima-toon.com"
    override var name = "Dima Toon"
    override val supportedTypes = setOf(TvType.TvSeries)
    override var lang = "ar"
    override val hasMainPage = true

    private val apiUrl get() = "$mainUrl/wp-json/wp/v2"

    companion object {
        private const val SERIES_PER_PAGE = 24
        private const val EPISODES_PER_PAGE = 100
        private const val MAX_EPISODE_PAGES = 5

        // Episode titles look like "سلاحف النينجا الجزء الرابع الحلقة 12"
        private val EPISODE_NUMBER_REGEX = Regex("""الحلقة\s*(\d+)""")
        private val POSTER_REGEX = Regex("""<img[^>]+src="([^"]+)"""")
        private val SOURCE_REGEX = Regex("""<source[^>]+src="([^"]+)"""")
        private val IFRAME_REGEX = Regex("""<iframe[^>]+src="([^"]+)"""")
    }

    // ---- WordPress REST API JSON models ----

    private data class WpRendered(val rendered: String? = null)

    /** A series (a `cartoon` taxonomy term = one season/part). */
    private data class CartoonTerm(
        val id: Int? = null,
        val name: String? = null,
        val link: String? = null,
        // The description only holds the poster <img> tag
        val description: String? = null,
    )

    /** An episode (`cartoon-episode` post). */
    private data class EpisodePost(
        val id: Int? = null,
        val link: String? = null,
        val title: WpRendered? = null,
        val content: WpRendered? = null,
        @JsonProperty("_embedded") val embedded: WpEmbedded? = null,
    )

    private data class WpEmbedded(
        @JsonProperty("wp:featuredmedia") val featuredMedia: List<WpMedia>? = null,
    )

    private data class WpMedia(
        @JsonProperty("source_url") val sourceUrl: String? = null,
    )

    // ---- Helpers ----

    /** Decode HTML entities and strip zero-width characters WP adds to Arabic titles. */
    private fun String.cleanName(): String =
        Jsoup.parse(this).text().replace("\u200B", "").trim()

    private fun extractPoster(html: String?): String? =
        html?.let { POSTER_REGEX.find(it)?.groupValues?.get(1) }

    private fun extractPageSlug(url: String, prefix: String): String {
        val rawSlug = url.substringAfter(prefix).trimEnd('/')
        // WP slugs are stored percent-encoded; decode so the ?slug= query matches
        return try {
            URLDecoder.decode(rawSlug, "UTF-8")
        } catch (e: Exception) {
            rawSlug
        }
    }

    private fun CartoonTerm.toSeriesSearchResponse(): TvSeriesSearchResponse? {
        val termName = name?.cleanName() ?: return null
        val termLink = link ?: return null
        return newTvSeriesSearchResponse(termName, termLink, TvType.TvSeries) {
            posterUrl = extractPoster(description)
        }
    }

    private fun EpisodePost.toEpisodeSearchResponse(): MovieSearchResponse? {
        val episodeLink = link ?: return null
        val episodeName = title?.rendered?.cleanName() ?: return null
        return newMovieSearchResponse(episodeName, episodeLink, TvType.TvSeries) {
            posterUrl = embedded?.featuredMedia?.firstOrNull()?.sourceUrl
        }
    }

    // ---- API ----

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        return try {
            val rows = mutableListOf<HomePageList>()
            var hasNext = false

            val series = tryParseJson<List<CartoonTerm>>(
                app.get(
                    "$apiUrl/cartoon",
                    params = mapOf(
                        "per_page" to SERIES_PER_PAGE.toString(),
                        "page" to page.toString(),
                    )
                ).text
            ).orEmpty()
            if (series.isNotEmpty()) {
                hasNext = series.size >= SERIES_PER_PAGE
                rows += HomePageList("جميع المسلسلات الكرتونية", series.mapNotNull { it.toSeriesSearchResponse() })
            }

            if (page == 1) {
                val episodes = tryParseJson<List<EpisodePost>>(
                    app.get(
                        "$apiUrl/cartoon-episode",
                        params = mapOf(
                            "per_page" to "30",
                            "_embed" to "true",
                        )
                    ).text
                ).orEmpty()
                if (episodes.isNotEmpty()) {
                    rows += HomePageList(
                        "أحدث الحلقات",
                        episodes.mapNotNull { it.toEpisodeSearchResponse() },
                        isHorizontalImages = true
                    )
                }
            }

            newHomePageResponse(rows, hasNext)
        } catch (e: Exception) {
            logError(e)
            newHomePageResponse(emptyList(), false)
        }
    }

    override suspend fun search(query: String): List<SearchResponse>? {
        return tryParseJson<List<CartoonTerm>>(
            app.get(
                "$apiUrl/cartoon",
                params = mapOf(
                    "search" to query,
                    "per_page" to "30",
                )
            ).text
        )?.mapNotNull { it.toSeriesSearchResponse() }
    }

    override suspend fun load(url: String): LoadResponse {
        return if (url.contains("/cartoon-episode/")) {
            loadEpisode(url)
        } else {
            loadSeries(url)
        }
    }

    private suspend fun loadSeries(url: String): LoadResponse {
        val slug = extractPageSlug(url, "/cartoon/")
        val term = tryParseJson<List<CartoonTerm>>(
            app.get(
                "$apiUrl/cartoon",
                params = mapOf("slug" to slug)
            ).text
        )?.firstOrNull()
            ?: throw ErrorLoadingException("Series not found: $slug")

        // Fetch all episodes of this series, paginating if needed
        val termId = term.id ?: throw ErrorLoadingException("Series has no id: $slug")
        val episodes = mutableListOf<EpisodePost>()
        var page = 1
        while (page <= MAX_EPISODE_PAGES) {
            val batch = tryParseJson<List<EpisodePost>>(
                app.get(
                    "$apiUrl/cartoon-episode",
                    params = mapOf(
                        "cartoon" to termId.toString(),
                        "per_page" to EPISODES_PER_PAGE.toString(),
                        "page" to page.toString(),
                        "order" to "asc",
                        "orderby" to "date",
                    )
                ).text
            ).orEmpty()
            episodes += batch
            if (batch.size < EPISODES_PER_PAGE) break
            page++
        }

        // Numbers come from titles like "... الحلقة 12"; if no title carries a
        // number, fall back to publication order instead
        val parsed = episodes.map { ep ->
            ep to EPISODE_NUMBER_REGEX.find(ep.title?.rendered?.cleanName() ?: "")
                ?.groupValues?.get(1)?.toIntOrNull()
        }
        val hasAnyNumber = parsed.any { it.second != null }

        val episodeList = parsed.mapIndexed { index, (ep, number) ->
            // Data must be an absolute url: cs3 runs newEpisode data through
            // fixUrl, which would prefix a bare id with mainUrl
            newEpisode("$apiUrl/cartoon-episode/${ep.id}") {
                name = ep.title?.rendered?.cleanName()
                episode = number ?: if (!hasAnyNumber) index + 1 else null
            }
        }.sortedWith(compareBy(nullsLast()) { it.episode })

        return newTvSeriesLoadResponse(
            term.name?.cleanName() ?: "Unknown",
            url,
            TvType.TvSeries,
            episodeList
        ) {
            posterUrl = extractPoster(term.description)
        }
    }

    private suspend fun loadEpisode(url: String): LoadResponse {
        val slug = extractPageSlug(url, "/cartoon-episode/")
        val episode = tryParseJson<List<EpisodePost>>(
            app.get(
                "$apiUrl/cartoon-episode",
                params = mapOf("slug" to slug)
            ).text
        )?.firstOrNull()
            ?: throw ErrorLoadingException("Episode not found: $slug")

        return newMovieLoadResponse(
            episode.title?.rendered?.cleanName() ?: "Episode",
            url,
            TvType.Movie,
            "$apiUrl/cartoon-episode/${episode.id}"
        ) {
            posterUrl = episode.embedded?.featuredMedia?.firstOrNull()?.sourceUrl
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        // Data is ".../cartoon-episode/<id>" (older builds may pass a bare id
        // or a mainUrl-prefixed id, both handled by taking the last segment)
        val id = data.substringAfterLast('/').trim()
        if (id.isBlank() || id.any { !it.isDigit() }) return false
        val episode = tryParseJson<EpisodePost>(app.get("$apiUrl/cartoon-episode/$id").text)
            ?: return false
        val content = episode.content?.rendered ?: return false

        // The site embeds direct MP4 files via Plyr (easy-video-player)
        val sources = SOURCE_REGEX.findAll(content)
            .mapNotNull { it.groupValues.getOrNull(1) }
            .toList()
        for (source in sources) {
            callback(
                newExtractorLink(name, name, source) {
                    this.type = ExtractorLinkType.VIDEO
                    this.quality = Qualities.Unknown.value
                    this.referer = ""
                }
            )
        }

        // Fallback: try any embedded players through registered extractors
        for (iframe in IFRAME_REGEX.findAll(content)) {
            try {
                loadExtractor(iframe.groupValues[1], mainUrl, subtitleCallback, callback)
            } catch (e: Exception) {
                logError(e)
            }
        }

        return sources.isNotEmpty()
    }
}
