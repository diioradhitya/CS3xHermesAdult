package com.bokepin

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class BokepinProviderPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(BokepinProvider())
        registerExtractorAPI(VidaraSoExtractor())
    }
}