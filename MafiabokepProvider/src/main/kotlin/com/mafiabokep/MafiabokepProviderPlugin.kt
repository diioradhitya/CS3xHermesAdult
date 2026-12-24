package com.mafiabokep

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class MafiabokepProviderPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(MafiabokepProvider())
    }
}