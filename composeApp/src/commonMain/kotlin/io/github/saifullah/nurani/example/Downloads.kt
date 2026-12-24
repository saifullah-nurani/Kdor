package io.github.saifullah.nurani.example

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.saifullah.nurani.kdor.Kdor
import io.github.saifullah.nurani.kdor.KdorConfig
import io.github.saifullah.nurani.kdor.KdorSettings
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.KdorLogger
import io.github.saifullah.nurani.kdor.core.engine.DownloadEngine
import io.github.saifullah.nurani.kdor.core.http.HttpHeaders

/** An engine that the user of this sample can pick. */
class EngineChoice(val name: String, val description: String, val create: () -> DownloadEngine)

/** The first one is what Kdor uses when nobody chooses. */
expect val engines: List<EngineChoice>

/** After iOS has done downloads in the background, it starts the app again, and then the same engine is needed. */
internal expect var savedEngine: String?

/** Replaces parts of Kdor by classes that only exist on this platform. */
internal expect fun KdorConfig.customize()

/** Opens a finished file in another app, or in a preview. */
expect fun openFile(download: Download)

/** The one Kdor of this app. */
object Downloads {

    var engine by mutableStateOf(engines.firstOrNull { it.name == savedEngine } ?: engines.first())
        private set

    var kdor: Kdor by mutableStateOf(create(engine, KdorSettings()))
        private set

    /** Call this when the app starts, so that unfinished downloads go on. Creating this object is all that it takes. */
    fun start() {}

    /**
     * A real app has one engine and keeps it. Here you can change it at any time, even in the middle of a download: the
     * new Kdor finds the unfinished downloads and goes on with them.
     */
    fun use(choice: EngineChoice) {
        if (choice.name == engine.name) return
        val settings = kdor.settings
        kdor.close()
        engine = choice
        savedEngine = choice.name
        kdor = create(choice, settings)
    }

    private fun create(choice: EngineChoice, current: KdorSettings) = Kdor {
        engine = choice.create()
        settings = current
        logger = KdorLogger.System
        // Some servers refuse the names that HTTP clients have by default.
        headers = HttpHeaders.of("User-Agent" to "KdorSample/1.0")
        customize()
    }
}
