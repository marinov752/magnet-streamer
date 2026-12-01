package com.magnetstreamer

import android.app.Application
import kotlin.concurrent.thread

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        StreamServer.init(this)
        // Loading the native libtorrent library takes a moment; keep it off the main thread.
        thread(name = "engine-start") {
            TorrentEngine.start(this)
            StreamServer.ensureStarted()
        }
    }
}
