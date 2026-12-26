package com.halo.sleepchime

import android.app.Application
import com.halo.sleepchime.core.AppGraph

/**
 * Process entry point. Wires the real platform integration (Health Connect,
 * AlarmManager, Shizuku, foreground monitor) before booting the app graph, so
 * every entry point (activity / receiver / service) sees a live repository.
 */
class SleepChimeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        AppGraph.install(SleepChimeIntegrationImpl(this))
        AppGraph.init(this)
        com.halo.skylark.sdk.HubClient.init(this, SleepHub)
    }

    companion object {
        lateinit var instance: SleepChimeApp
            private set
    }
}
