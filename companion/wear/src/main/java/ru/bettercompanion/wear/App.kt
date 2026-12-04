package ru.bettercompanion.wear

import android.app.Application
import ru.bettercompanion.wear.map.MapKit
import ru.bettercompanion.wear.map.TileCache
import ru.bettercompanion.wear.map.TilePrefetcher

class App : Application() {
    val tiles: TileCache get() = MapKit.tiles
    val prefetcher: TilePrefetcher get() = MapKit.prefetcher

    override fun onCreate() {
        super.onCreate()
        instance = this
        MapKit.init(this)
    }

    companion object {
        lateinit var instance: App
            private set
    }
}
