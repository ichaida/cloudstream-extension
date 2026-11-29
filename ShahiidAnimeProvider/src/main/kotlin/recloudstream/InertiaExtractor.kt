package recloudstream

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.AppUtils.tryParseJson
import com.lagradost.cloudstream3.utils.ExtractorApi
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor

/**
 * Extractor for the Share4Max/Megamax platform used by shahiid-anime.net.
 *
 * These players are Laravel Inertia apps: the stream list is fetched with a
 * partial reload of the player page, and each "stream" holds several mirrors
 * hosted on well-known providers (LuluStream, Mp4upload, DoodStream, Voe,
 * Krakenfiles, MixDrop, ...) which all have built-in CloudStream extractors.
 */
open class InertiaStreamExtractor(
    override val name: String,
    override val mainUrl: String,
) : ExtractorApi() {
    override val requiresReferer = false

    override fun getExtractorUrl(id: String): String = mainUrl

    private data class InertiaPage(
        val component: String? = null,
        val version: String? = null,
    )

    private data class InertiaStreamsPage(
        val props: InertiaProps? = null,
    )

    private data class InertiaProps(
        val streams: InertiaStreams? = null,
    )

    private data class InertiaStreams(
        val status: String? = null,
        val data: List<InertiaStream> = emptyList(),
    )

    private data class InertiaStream(
        val label: String? = null,
        val mirrors: List<InertiaMirror> = emptyList(),
    )

    private data class InertiaMirror(
        val driver: String? = null,
        val link: String? = null,
    )

    override suspend fun getUrl(
        url: String,
        referer: String?,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ) {
        // 1. Fetch the player page to read the Inertia version + component
        val pageResponse = app.get(url, referer = referer)
        val page = PAGE_JSON_REGEX.find(pageResponse.text)?.groupValues?.get(1)
            ?.let { tryParseJson<InertiaPage>(it) }
            ?: return
        val component = page.component ?: return
        val version = page.version ?: return

        // 2. Partial reload to get the streams JSON
        val streamsResponse = app.get(
            url,
            headers = mapOf(
                "X-Inertia" to "true",
                "X-Inertia-Version" to version,
                "X-Inertia-Partial-Component" to component,
                "X-Inertia-Partial-Data" to "streams",
            ),
            referer = referer
        )
        val streams = tryParseJson<InertiaStreamsPage>(streamsResponse.text)?.props?.streams
            ?: return
        if (streams.status != "success") return

        // 3. Delegate every mirror link to its (built-in) extractor
        for (stream in streams.data) {
            for (mirror in stream.mirrors) {
                val link = mirror.link ?: continue
                val full = if (link.startsWith("//")) "https:$link" else link
                loadExtractor(full, url, subtitleCallback, callback)
            }
        }
    }

    companion object {
        private val PAGE_JSON_REGEX = Regex(
            """<script data-page="app" type="application/json">(.*?)</script>""",
            RegexOption.DOT_MATCHES_ALL
        )
    }
}

class Share4MaxExtractor : InertiaStreamExtractor("Share4Max", "https://share4max.com")

class MegamaxExtractor : InertiaStreamExtractor("Megamax", "https://megamax.me")

class MegamaxLeechExtractor : InertiaStreamExtractor("Megamax Leech", "https://leech.megamax.me")
