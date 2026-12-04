package ru.bettercompanion.wear.map

import android.content.Context

/** Общие для приложения тайловый кэш и предзагрузка (используются и компаньоном, и гибридом). */
object MapKit {
    lateinit var tiles: TileCache
        private set
    lateinit var prefetcher: TilePrefetcher
        private set

    fun init(context: Context) {
        if (::tiles.isInitialized) return
        tiles = TileCache(context.applicationContext)
        prefetcher = TilePrefetcher(tiles)
    }
}
