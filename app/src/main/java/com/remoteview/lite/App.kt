package com.remoteview.lite

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
    }
}

/** "482913056" -> "482 913 056" */
fun formatAddress(address: String): String = address.chunked(3).joinToString(" ")
