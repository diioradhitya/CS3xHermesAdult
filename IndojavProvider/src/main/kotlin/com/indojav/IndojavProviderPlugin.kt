package com.indojav

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class IndojavProviderPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(IndojavProvider())
        registerExtractorAPI(VidaraExtractor())
        registerExtractorAPI(StreamTapeComExtractor())
    }
}
