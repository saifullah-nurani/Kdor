package io.github.saifullah.nurani.kdor

import android.content.Context
import androidx.startup.AppInitializer
import androidx.startup.Initializer

/**
 * Gives Kdor the context of the app. This happens by itself when the app starts.
 *
 * If your app has turned off `androidx.startup`, call this before you create a [Kdor]:
 * `AppInitializer.getInstance(context).initializeComponent(KdorInitializer::class.java)`
 */
public class KdorInitializer : Initializer<Unit> {

    override fun create(context: Context) {
        applicationContext = context.applicationContext
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()

    internal companion object {
        @Volatile
        private var applicationContext: Context? = null

        val context: Context
            get() = checkNotNull(applicationContext) {
                "Kdor has no context. Call ${AppInitializer::class.simpleName}.getInstance(context)" +
                    ".initializeComponent(KdorInitializer::class.java) first"
            }
    }
}
