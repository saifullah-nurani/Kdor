package io.github.saifullah.nurani.kdor.internal

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/** The buttons in notifications. */
internal class KdorActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val name = intent.getStringExtra(NAME) ?: return
        val id = intent.getStringExtra(ID) ?: return
        val kdor = KdorRegistry.find(name)
        if (kdor == null) {
            // Android has started the app only for this button, and no activity will open.
            Log.w("Kdor", "Create your Kdor in Application.onCreate(), so that notifications also work while the app is closed")
            return
        }
        when (intent.action) {
            PAUSE -> kdor.pause(id)
            RESUME -> kdor.resume(id)
            CANCEL -> kdor.cancel(id)
        }
        // Android may end the app as soon as this is over. So wait until the download has started its background work.
        val result = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                // Android does not wait much longer than this.
                withTimeoutOrNull(8.seconds) {
                    kdor.settle()
                    withContext(Dispatchers.Main) {}
                }
            } finally {
                result.finish()
            }
        }
    }

    companion object {
        const val PAUSE = "io.github.saifullah.nurani.kdor.PAUSE"
        const val RESUME = "io.github.saifullah.nurani.kdor.RESUME"
        const val CANCEL = "io.github.saifullah.nurani.kdor.CANCEL"
        private const val NAME = "name"
        private const val ID = "id"

        fun intent(context: Context, name: String, id: String, action: String): PendingIntent {
            val intent = Intent(context, KdorActionReceiver::class.java)
                .setAction(action)
                .putExtra(NAME, name)
                .putExtra(ID, id)
                // Android does not look at the extras to tell two intents apart, only at the address.
                .setData(Uri.fromParts("kdor", "$name/$id", null))
            return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
    }
}
