package io.github.saifullah.nurani.example

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import io.github.saifullah.nurani.kdor.HttpUrlConnectionEngine
import io.github.saifullah.nurani.kdor.KdorConfig
import io.github.saifullah.nurani.kdor.NotificationTexts
import io.github.saifullah.nurani.kdor.SystemBackgroundExecution
import io.github.saifullah.nurani.kdor.SystemDownloadNotifier
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.ktor.KtorEngine
import io.github.saifullah.nurani.kdor.okhttp.OkHttpEngine
import io.github.saifullah.nurani.kdor.openIntent
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import okhttp3.ConnectionPool

@SuppressLint("StaticFieldLeak") // The context of the app lives as long as the app.
private lateinit var appContext: Context

/** Call this in `Application.onCreate`. Android can start the app without any screen, only to go on with downloads. */
fun startDownloads(context: Context) {
    appContext = context.applicationContext
    Downloads.start()
}

actual val engines = listOf(
    EngineChoice("HttpURLConnection", "Comes with Android, so it adds nothing to the size of the app.") { HttpUrlConnectionEngine() },
    EngineChoice("OkHttp", "Can use the OkHttpClient of your app, with its interceptors and certificates.") { OkHttpEngine() },
    EngineChoice("Ktor", "Can use the HttpClient of your app. The same engine works on iOS.") {
        // With connections of its own, downloads go on at once after the network has changed.
        KtorEngine { HttpClient(OkHttp) { engine { config { connectionPool(ConnectionPool()) } } } }
    },
)

private val preferences get() = appContext.getSharedPreferences("sample", Context.MODE_PRIVATE)

internal actual var savedEngine: String?
    get() = preferences.getString("engine", null)
    set(value) = preferences.edit { putString("engine", value) }

internal actual fun KdorConfig.customize() {
    notifier = ColoredNotifier(texts)
    background = ColoredBackground(texts)
}

/** The notifications of Kdor, in the color of this app. */
private class ColoredNotifier(texts: NotificationTexts) : SystemDownloadNotifier(texts) {
    override fun customize(builder: NotificationCompat.Builder, download: Download) {
        builder.setColor(0xFF00677D.toInt())
    }

    override fun customizeTitle(builder: NotificationCompat.Builder, group: String, downloads: List<Download>) {
        builder.setColor(0xFF00677D.toInt())
    }
}

private class ColoredBackground(texts: NotificationTexts) : SystemBackgroundExecution(texts) {
    override fun customize(builder: NotificationCompat.Builder, active: List<Download>) {
        builder.setColor(0xFF00677D.toInt())
    }
}

actual fun openFile(download: Download) {
    val intent = download.openIntent(appContext) ?: return
    try {
        appContext.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(appContext, "There is no app for this type of file", Toast.LENGTH_SHORT).show()
    }
}
