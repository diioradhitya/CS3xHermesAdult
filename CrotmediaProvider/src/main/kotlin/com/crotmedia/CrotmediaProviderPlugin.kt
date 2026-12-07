package com.crotmedia

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class CrotmediaProviderPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(CrotmediaProvider())
    }
}