package io.github.saifullah.nurani.kdor.internal

import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationManagerCompat
import io.github.saifullah.nurani.kdor.NotificationTexts
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** What the notifications of single downloads and the one for the background work have in common. */
internal object Notifications {
    const val PROGRESS_CHANNEL = "kdor_progress"
    const val RESULT_CHANNEL = "kdor_finished"

    /** For all of them, except the titles of groups. Those of single downloads also have a tag. */
    const val ID = 0x4B444F52

    /** For the titles of groups. Their tag is the group. */
    const val TITLE_ID = ID + 1

    @Volatile
    private var titleRemoved: TimeMark? = null

    /** The work in the background has ended, so Android takes away its notification and all others in the same group. */
    fun onTitleRemoved() {
        titleRemoved = TimeSource.Monotonic.markNow()
    }

    /** Whether it could be Android, and not the user, that has taken away a running download that was [shown] at this time. */
    fun mayBeRemovedByAndroid(shown: TimeMark): Boolean {
        val removed = titleRemoved ?: return false
        // It takes a moment until everything is gone.
        return shown.elapsedNow() > removed.elapsedNow() - 5.seconds
    }

    /** One for the whole app, because Android counts the notifications of an app. */
    val queue = NotificationQueue()

    fun createChannels(context: Context, texts: NotificationTexts) {
        NotificationManagerCompat.from(context).createNotificationChannelsCompat(
            listOf(
                NotificationChannelCompat.Builder(PROGRESS_CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(texts.progressChannel).setShowBadge(false).build(),
                NotificationChannelCompat.Builder(RESULT_CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                    .setName(texts.resultChannel).build(),
            ),
        )
    }

    /** Opens the app like a tap on its icon. */
    fun openApp(context: Context): PendingIntent? {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
