package com.styx.app

import android.app.Application
import android.content.Context

/**
 * Application entry point. The [com.styx.app.state.AppController] is
 * created by MainActivity through the ViewModel store, not here; this class
 * only keeps a process-wide context reference for code that needs one
 * outside an Activity (for example the VPN service).
 *
 * The manifest must declare android:name=".StyxApplication".
 */
class StyxApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    companion object {
        lateinit var instance: StyxApplication
            private set

        val appContext: Context
            get() = instance.applicationContext
    }
}
