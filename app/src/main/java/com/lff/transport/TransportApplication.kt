package com.lff.transport

import android.app.Application
import com.lff.transport.core.root.RootShellHelper

class TransportApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        RootShellHelper.initialize(this)
    }
}
