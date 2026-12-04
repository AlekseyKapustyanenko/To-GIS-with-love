package ru.bettercompanion.hybrid

import android.app.Application
import ru.bettercompanion.wear.map.MapKit

class HybridApp : Application() {
    override fun onCreate() { super.onCreate(); MapKit.init(this) }
}
