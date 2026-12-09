package io.atlas.forwarder

import android.app.Application
import android.util.Log
import io.atlas.forwarder.sync.ForwarderService
import io.atlas.forwarder.sync.WatchdogWorker

class ForwarderApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val locator = ServiceLocator.get(this)
        if (locator.settingsStore.current().isPaired) {
            ForwarderService.start(this)
            WatchdogWorker.schedule(this)
        }
        Log.i("AtlasForwarder", "Atlas Forwarder ${BuildConfig.VERSION_NAME} started")
    }
}
