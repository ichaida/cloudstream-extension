package recloudstream

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class ShahiidAnimePlugin : BasePlugin() {
    override fun load() {
        registerExtractorAPI(MegamaxLeechExtractor())
        registerExtractorAPI(MegamaxExtractor())
        registerExtractorAPI(Share4MaxExtractor())
        // All providers should be added in this manner. Please don't edit the providers list directly.
        registerMainAPI(ShahiidAnimeProvider())
    }
}
