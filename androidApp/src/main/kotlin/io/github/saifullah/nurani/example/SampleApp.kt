package io.github.saifullah.nurani.example

import android.app.Application

class SampleApp : Application() {
    override fun onCreate() {
        super.onCreate()
        startDownloads(this)
    }
}
