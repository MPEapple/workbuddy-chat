package com.workbuddy.gateway

import android.app.Application
import android.content.Intent
import com.workbuddy.gateway.service.GwService

class GwApp : Application() {

    override fun onCreate() {
        super.onCreate()
        Gw.init(this)
        if (Gw.settings.current().autoStart) {
            runCatching {
                startForegroundService(Intent(this, GwService::class.java).setAction(GwService.ACTION_START))
            }
        }
    }
}
