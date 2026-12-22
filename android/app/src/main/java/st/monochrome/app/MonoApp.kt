package st.monochrome.app

import st.monochrome.app.i18n.AppText
import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.map.Mapper
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import java.io.File
import st.monochrome.app.ui.theme.Appearance
import st.monochrome.app.data.ScrobbleHook

class MonoApp : Application(), SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        AppText.init(this)
        Appearance.init(this)
        container = AppContainer(this)
        Appearance.attachFonts(container.core.themeFonts())
        ScrobbleHook.init(this)
    }

    private val imageHttp by lazy { container.http.newBuilder().addInterceptor(RetryImages()).build() }

    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components {
            add(Mapper<String, File> { url, _ -> container.offlineArtwork(url) })
            add(OkHttpNetworkFetcherFactory(callFactory = { imageHttp }))
        }
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.2).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("images")).maxSizeBytes(256L * 1024 * 1024).build() }
        .crossfade(220)
        .build()
}

private class RetryImages : okhttp3.Interceptor {
    private val delays = longArrayOf(1000, 3000)

    override fun intercept(chain: okhttp3.Interceptor.Chain): okhttp3.Response {
        val req = chain.request()
        var attempt = 0
        while (true) {
            val last = attempt >= delays.size
            val res = try {
                chain.proceed(req)
            } catch (e: java.io.IOException) {
                if (last || chain.call().isCanceled()) throw e
                null
            }
            if (res != null) {
                val retry = res.code >= 500 || res.code == 429 || res.code == 408
                if (!retry || last) return res
                res.close()
            }
            try {
                Thread.sleep(delays[attempt])
            } catch (e: InterruptedException) {
                throw java.io.InterruptedIOException()
            }
            attempt++
        }
    }
}
