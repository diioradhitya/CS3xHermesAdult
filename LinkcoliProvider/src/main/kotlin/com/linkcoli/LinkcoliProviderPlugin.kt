package com.linkcoli

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class LinkcoliProviderPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(LinkcoliProvider())
        registerExtractorAPI(MumuExtractor())
    }
}
