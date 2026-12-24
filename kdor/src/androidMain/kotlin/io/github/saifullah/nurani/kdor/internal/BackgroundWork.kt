package io.github.saifullah.nurani.kdor.internal

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.saifullah.nurani.kdor.SystemBackgroundExecution
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.core.NetworkRequirement

/**
 * Asks Android to let the app run, for all instances of Kdor together.
 *
 * - Since Android 14: a job for transfers that the user has started. It runs as long as it needs. When the network is lost,
 *   Android ends the job, and starts it again later, even if the app does not run any more. Some phones, for example from
 *   OPPO, freeze the app in spite of its job. So there is also a foreground service, if the app has the permission for it.
 * - Before that: a foreground service while something is downloaded, and a normal job to wait for the network.
 * - When Android allows neither, because the user has not used the app just now: a normal job. It gets some minutes at a
 *   time, and what is left is done in the next one. As soon as the user opens the app, the better way takes over.
 * - When the app ends in the middle of its work, for example after a crash, older versions do not start the service again.
 *   Android 14 and newer keep the job, but may not start it for a long time. So there is always a second job that looks every
 *   15 minutes whether something is left to do.
 *
 * Everything here happens on the main thread.
 */
@SuppressLint("StaticFieldLeak") // It only holds a job or a service while that is running.
internal object BackgroundWork {

    /** What one instance of Kdor has to do. */
    class Need(val active: List<Download>, val network: NetworkRequirement, val execution: SystemBackgroundExecution)

    private class RunningJob(val service: JobService, val parameters: JobParameters)

    private enum class ServiceState { Off, Starting, On }

    const val JOB_ID = 0x4B444F52
    const val SECOND_JOB_ID = JOB_ID + 1
    private const val PATIENCE_MILLIS = 30_000L

    /** How long the service waits for the network. After that, the job does it alone, and Android starts it with the network. */
    private const val WAIT_WITH_SERVICE_MILLIS = 10 * 60_000L

    /** Android ends the app when a job has no notification after ten seconds. */
    private const val SHOW_AFTER_MILLIS = 5_000L

    private val handler = Handler(Looper.getMainLooper())

    /** By the name of the instance. */
    private val needs = mutableMapOf<String, Need>()

    /** By their id. */
    private val jobs = mutableMapOf<Int, RunningJob>()

    /** Whether Android will start the first job as soon as it can, or has done so. Not after it was stopped, or the app has ended. */
    private var isJobActive = false

    private var service: Service? = null
    private var serviceState = ServiceState.Off
    private val stopWaiting = Runnable { stopService() }
    private var watcher: AppWatcher? = null

    fun update(context: Context, name: String, need: Need?) {
        handler.post {
            if (need == null) needs -= name else needs[name] = need
            if (watcher == null) {
                watcher = AppWatcher { if (needs.isNotEmpty()) apply(it) }
                (context.applicationContext as? Application)?.registerActivityLifecycleCallbacks(watcher)
            }
            apply(context)
        }
    }

    private fun apply(context: Context) {
        if (needs.isEmpty()) {
            // Android may freeze the app as soon as this ends, so the last notifications come first.
            Notifications.queue.whenEmpty { handler.post { stopIfDone(context) } }
            return
        }
        val network = if (needs.values.any { it.network == NetworkRequirement.Any }) NetworkRequirement.Any else NetworkRequirement.Unmetered
        val isWorking = needs.values.any { need -> need.active.any { it.status != DownloadStatus.WaitingForNetwork } }
        when {
            Build.VERSION.SDK_INT >= 34 -> {
                scheduleJob(context, network, isWorking)
                when {
                    !mayUseService(context) -> stopService()
                    isWorking -> startService(context)
                    // In the background, Android would not let it start again when the network is back.
                    serviceState != ServiceState.Off && !handler.hasCallbacks(stopWaiting) ->
                        handler.postDelayed(stopWaiting, WAIT_WITH_SERVICE_MILLIS)
                }
            }

            isWorking && startService(context) -> stopFirstJob(context)
            else -> {
                if (!isWorking) stopService()
                scheduleJob(context, network, isWorking)
            }
        }
        scheduleSecondJob(context, network)
        Notifications.queue.show("background", state = null) { handler.post { showNotification() } }
    }

    private fun stopIfDone(context: Context) {
        // When another Kdor is still reading its list, it will tell us as well, and may need the job or service that runs.
        if (needs.isNotEmpty() || KdorRegistry.isLoading) return
        stopService()
        stopJobs(context)
    }

    private fun notification() = (needs.values.firstOrNull()?.execution ?: SystemBackgroundExecution())
        .notification(needs.values.flatMap { it.active })

    private fun showNotification() {
        if (Build.VERSION.SDK_INT >= 34) jobs[JOB_ID]?.let { showForJob(it) }
        service?.let { if (!startForeground(it)) continueWithJob(it) }
    }

    /**
     * Android can start the app again only for its downloads. Then Kdor reads its list first, so it takes a moment until we know
     * what to do and what to show. If Kdor says nothing at all, nobody needs this job or service any more.
     */
    private fun waitForKdor(giveUp: () -> Unit) {
        handler.postDelayed({ if (needs.isEmpty()) showNotification() }, SHOW_AFTER_MILLIS)
        handler.postDelayed({ if (needs.isEmpty()) giveUp() }, PATIENCE_MILLIS)
    }

    /** @return whether there is a Kdor that can go on with the downloads */
    private fun hasKdor(): Boolean {
        if (!KdorRegistry.isEmpty) return true
        Log.w("Kdor", "Create your Kdor in Application.onCreate(), so that downloads also continue while the app is closed")
        return false
    }

    // region Job

    private fun scheduleJob(context: Context, network: NetworkRequirement, isWorking: Boolean) {
        val type = network.jobType
        val scheduler = context.getSystemService(JobScheduler::class.java)
        @Suppress("DEPRECATION")
        val pending = scheduler.getPendingJob(JOB_ID)?.takeIf {
            // While the app is in the background, there may be no other job that is as good. So it stays until its work is done.
            val isStillGood = Build.VERSION.SDK_INT >= 34 && it.isUserInitiated && it.networkType == JobInfo.NETWORK_TYPE_ANY
            it.networkType == type || (isWorking && isStillGood)
        }
        val kinds = buildList<JobInfo.Builder.() -> Unit> {
            // Only allowed while the user sees the app, or has just tapped a notification.
            if (Build.VERSION.SDK_INT >= 34 && !(isJobActive && pending?.isUserInitiated == true) && mayUseBestJob(context)) {
                add { setUserInitiated(true) }
            }
            // Scheduling the same job again would interrupt the one that runs.
            if (pending != null) return@buildList
            // Starts at once, but an app only gets a few of these.
            if (Build.VERSION.SDK_INT >= 31) add { setExpedited(true) }
            add {}
        }
        if (kinds.any { schedule(context, JOB_ID, type, it) }) {
            isJobActive = true
        } else if (pending == null) {
            Log.w("Kdor", "Downloads only continue while the app is open")
        }
    }

    private fun scheduleSecondJob(context: Context, network: NetworkRequirement) {
        @Suppress("DEPRECATION")
        val pendingType = context.getSystemService(JobScheduler::class.java).getPendingJob(SECOND_JOB_ID)?.networkType
        if (pendingType == network.jobType) return
        schedule(context, SECOND_JOB_ID, network.jobType) { setPeriodic(JobInfo.getMinPeriodMillis()) }
    }

    private fun schedule(context: Context, id: Int, networkType: Int, configure: JobInfo.Builder.() -> Unit): Boolean = try {
        val builder = JobInfo.Builder(id, ComponentName(context, KdorJobService::class.java)).setRequiredNetworkType(networkType)
        val job = builder.apply(configure).build()
        context.getSystemService(JobScheduler::class.java).schedule(job) == JobScheduler.RESULT_SUCCESS
    } catch (e: RuntimeException) {
        // For example, the app has too many jobs already.
        Log.w("Kdor", "Android does not accept the job", e)
        false
    }

    private val NetworkRequirement.jobType
        get() = if (this == NetworkRequirement.Unmetered) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY

    /** An app can remove this permission from its manifest. */
    @RequiresApi(34)
    private fun mayUseBestJob(context: Context) =
        context.checkSelfPermission(Manifest.permission.RUN_USER_INITIATED_JOBS) == PackageManager.PERMISSION_GRANTED

    private fun stopJobs(context: Context) {
        stopFirstJob(context)
        context.getSystemService(JobScheduler::class.java).cancel(SECOND_JOB_ID)
    }

    /** The service does the work now. The second job does not run either, but Android starts it again later. */
    private fun stopFirstJob(context: Context) {
        jobs.values.forEach { it.service.jobFinished(it.parameters, false) }
        jobs.clear()
        isJobActive = false
        context.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
    }

    /** @return whether there is something to do */
    fun onJobStarted(service: JobService, parameters: JobParameters): Boolean {
        if (!hasKdor()) {
            stopJobs(service)
            return false
        }
        if (parameters.jobId == JOB_ID) isJobActive = true else if (isJobActive || serviceState != ServiceState.Off) return false
        jobs[parameters.jobId] = RunningJob(service, parameters)
        if (needs.isEmpty()) waitForKdor { stopJobs(service) } else showNotification()
        return true
    }

    /** @return whether Android should start the job again */
    fun onJobStopped(parameters: JobParameters): Boolean {
        jobs -= parameters.jobId
        if (service == null) Notifications.onTitleRemoved()
        if (parameters.jobId == JOB_ID) isJobActive = false
        return needs.isNotEmpty() || KdorRegistry.isLoading
    }

    @RequiresApi(34)
    private fun showForJob(job: RunningJob) {
        if (!job.parameters.isUserInitiatedJob) return
        // The service shows the same notification, and still needs it when Android ends the job.
        val policy = if (service == null) JobService.JOB_END_NOTIFICATION_POLICY_REMOVE else JobService.JOB_END_NOTIFICATION_POLICY_DETACH
        job.service.setNotification(job.parameters, Notifications.ID, notification(), policy)
    }

    // endregion
    // region Foreground service

    /** Before Android 14, no permission is needed, and there is nothing else that is as good. */
    @RequiresApi(34)
    private fun mayUseService(context: Context) = needs.values.any { it.execution.usesForegroundService } &&
        context.checkSelfPermission(Manifest.permission.FOREGROUND_SERVICE_DATA_SYNC) == PackageManager.PERMISSION_GRANTED

    /** @return false when Android does not allow it now */
    private fun startService(context: Context): Boolean {
        handler.removeCallbacks(stopWaiting)
        if (serviceState != ServiceState.Off) return true
        return try {
            ContextCompat.startForegroundService(context, Intent(context, KdorForegroundService::class.java))
            serviceState = ServiceState.Starting
            true
        } catch (e: IllegalStateException) {
            // Since Android 12, not while the app is in the background.
            false
        }
    }

    private fun stopService() {
        handler.removeCallbacks(stopWaiting)
        serviceState = ServiceState.Off
        // While it is starting, it must not be stopped, or Android ends the whole app. Then onServiceStarted() does it.
        val old = service ?: return
        service = null
        val job = jobs[JOB_ID]?.takeIf { Build.VERSION.SDK_INT >= 34 && it.parameters.isUserInitiatedJob }
        if (job == null) {
            ServiceCompat.stopForeground(old, ServiceCompat.STOP_FOREGROUND_REMOVE)
            Notifications.onTitleRemoved()
        } else if (Build.VERSION.SDK_INT >= 34) {
            // The job goes on with the same notification, and takes it away in the end.
            ServiceCompat.stopForeground(old, ServiceCompat.STOP_FOREGROUND_DETACH)
            showForJob(job)
        }
        old.stopSelf()
    }

    /** Since Android 15, such a service gets six hours a day while the user does not look at the app. The job goes on. */
    fun onServiceTimeout() = stopService()

    /** @param isRestart whether Android has ended the app and now starts the service again */
    fun onServiceStarted(service: Service, isRestart: Boolean) {
        this.service = service
        when {
            isRestart -> {
                serviceState = ServiceState.On
                when {
                    !hasKdor() -> stopService()
                    needs.isEmpty() -> waitForKdor { stopService() }
                    else -> apply(service)
                }
            }
            // This comes first in any case, or Android ends the whole app.
            !startForeground(service) -> continueWithJob(service)
            // Everything was done before the service has started.
            serviceState == ServiceState.Off -> stopService()
            else -> {
                serviceState = ServiceState.On
                if (Build.VERSION.SDK_INT >= 34) jobs[JOB_ID]?.let { showForJob(it) }
            }
        }
    }

    /** Android does not let a service live long that is not in the foreground. */
    private fun continueWithJob(service: Service) {
        stopService()
        // Since Android 14 there is always a job.
        if (needs.isNotEmpty() && Build.VERSION.SDK_INT < 34) scheduleJob(service, NetworkRequirement.Any, isWorking = true)
    }

    fun onServiceDestroyed(service: Service) {
        if (this.service !== service) return
        this.service = null
        serviceState = ServiceState.Off
        Notifications.onTitleRemoved()
    }

    @SuppressLint("InlinedApi") // ServiceCompat ignores the type before Android 10.
    private fun startForeground(service: Service): Boolean = try {
        ServiceCompat.startForeground(service, Notifications.ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        true
    } catch (e: IllegalStateException) {
        Log.w("Kdor", "Android does not allow the foreground service now", e)
        false
    }

    // endregion
}

/** Tells when the user sees the app. */
private class AppWatcher(private val onVisible: (Context) -> Unit) : Application.ActivityLifecycleCallbacks {
    override fun onActivityResumed(activity: Activity) = onVisible(activity.applicationContext)
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}

internal class KdorJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean = BackgroundWork.onJobStarted(this, params)

    override fun onStopJob(params: JobParameters): Boolean = BackgroundWork.onJobStopped(params)
}

internal class KdorForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        BackgroundWork.onServiceStarted(this, isRestart = intent == null)
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) = BackgroundWork.onServiceTimeout()

    override fun onDestroy() {
        BackgroundWork.onServiceDestroyed(this)
    }
}
