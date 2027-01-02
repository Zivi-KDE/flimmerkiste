package de.zivi.flimmerkiste

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.request.crossfade
import de.zivi.flimmerkiste.skip.SkipJobService
import java.io.File
import okio.Path.Companion.toOkioPath

class FlimmerkisteApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        SkipJobService.schedule(this)
    }

    /** Bilder liegen im internen Speicher statt im Cache, damit sie auch ohne Internet erhalten bleiben. */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .diskCache {
                DiskCache.Builder()
                    .directory(File(filesDir, "bilder").toOkioPath())
                    .maxSizeBytes(IMAGE_STORE_BYTES)
                    .build()
            }
            .crossfade(true)
            .build()

    private companion object {
        const val IMAGE_STORE_BYTES = 1024L * 1024L * 1024L
    }
}

val Context.container: AppContainer
    get() = (applicationContext as FlimmerkisteApp).container
