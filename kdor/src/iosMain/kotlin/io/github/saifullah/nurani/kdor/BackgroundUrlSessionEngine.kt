@file:OptIn(ExperimentalForeignApi::class)

package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.NetworkRequirement
import io.github.saifullah.nurani.kdor.core.asKdorException
import io.github.saifullah.nurani.kdor.core.engine.DownloadEngine
import io.github.saifullah.nurani.kdor.core.engine.DownloadJob
import io.github.saifullah.nurani.kdor.core.engine.Segment
import io.github.saifullah.nurani.kdor.core.engine.httpRequest
import io.github.saifullah.nurani.kdor.core.http.HttpRequest
import io.github.saifullah.nurani.kdor.core.http.ResponseHead
import io.github.saifullah.nurani.kdor.core.http.asKdorException
import io.github.saifullah.nurani.kdor.core.http.isSuccessful
import io.github.saifullah.nurani.kdor.internal.Files
import io.github.saifullah.nurani.kdor.internal.Inbox
import io.github.saifullah.nurani.kdor.internal.UrlResponseHead
import io.github.saifullah.nurani.kdor.internal.toUrlRequest
import io.github.saifullah.nurani.kdor.internal.use
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSLock
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLAuthenticationChallenge
import platform.Foundation.NSURLCredential
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionAuthChallengeDisposition
import platform.Foundation.NSURLSessionAuthChallengePerformDefaultHandling
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDownloadDelegateProtocol
import platform.Foundation.NSURLSessionDownloadTask
import platform.Foundation.NSURLSessionDownloadTaskResumeData
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSURLSessionTaskStateCanceling
import platform.Foundation.NSURLSessionTaskStateCompleted
import platform.darwin.NSObject
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.seconds

/**
 * Lets iOS do the downloads. They go on while the app sleeps, and also after iOS has ended the app to get memory. When they
 * are complete, iOS starts the app in the background. For this, the app has to pass on [BackgroundEvents].
 *
 * This is what it does differently from [UrlSessionEngine], because iOS does not allow more:
 * - Each file uses one connection. All downloads start at once, and iOS decides which one is next.
 * - There is no speed limit.
 * - When the server cannot be reached, there is no error. iOS tries again from time to time, for up to a week.
 * - A download that continues sends the headers of its first request. When a token has expired meanwhile, it fails and
 *   starts from the beginning with the next try.
 * - When the user closes the app in the app switcher, all downloads stop until the app is opened again.
 *
 * @param identifier Only needed for several engines in one app. Two of them must not have the same one.
 */
public open class BackgroundUrlSessionEngine(private val identifier: String = "kdor.downloads") : DownloadEngine {

    override val name: String get() = "URLSession in the background"
    override val runsOutsideApp: Boolean get() = true

    private val connections = Connections()
    private val inbox by lazy { Inbox("${Files.applicationSupport}/kdor/sessions/$identifier") }

    @Volatile
    private var session: NSURLSession? = null
    private val sessionMutex = Mutex()
    private val hasEnded = CompletableDeferred<Unit>()

    /** The settings of the session. Called once. */
    protected open fun configuration(identifier: String): NSURLSessionConfiguration =
        NSURLSessionConfiguration.backgroundSessionConfigurationWithIdentifier(identifier).apply {
            sessionSendsLaunchEvents = true
            // Otherwise iOS may wait until the device is charging.
            discretionary = false
        }

    /** Called for each request before it is sent. */
    protected open fun configure(request: NSMutableURLRequest) {}

    /** A server shows its certificate or asks for a password. Call [answer] once. By default iOS decides. */
    protected open fun answerChallenge(
        challenge: NSURLAuthenticationChallenge,
        answer: (NSURLSessionAuthChallengeDisposition, NSURLCredential?) -> Unit,
    ) {
        answer(NSURLSessionAuthChallengePerformDefaultHandling, null)
    }

    /** iOS has one session for each name. While the last one is still ending, it would give us that one again. */
    private suspend fun session(): NSURLSession = sessionMutex.withLock {
        session?.let { return it }
        withTimeoutOrNull(5.seconds) {
            while (true) {
                val owner = lock.use { owners.getOrPut(identifier) { this@BackgroundUrlSessionEngine } }
                if (owner === this@BackgroundUrlSessionEngine) break
                owner.hasEnded.await()
            }
        } ?: error("Another engine uses the session $identifier. Each engine needs its own identifier.")
        NSURLSession.sessionWithConfiguration(configuration(identifier), Delegate(), delegateQueue = null).also { session = it }
    }

    /** What iOS reports about a task. */
    private sealed interface Event {
        class Progress(val head: ResponseHead, val bytes: Long, val totalBytes: Long?) : Event

        /** The last one. Without an [error], the file is in the [inbox]. */
        class Ended(val error: KdorException?) : Event
    }

    override suspend fun download(job: DownloadJob) {
        // Another engine has begun this download. It had its bytes in our file, but iOS has its own.
        if (job.state.engineData == null && job.state.segments.isNotEmpty()) job.startOver()
        try {
            Run(job).download()
        } catch (e: Throwable) {
            // Whatever it was, a pause or a full disk: iOS would go on without us.
            if (session != null) withContext(NonCancellable) { stopTask(job.download.id) }
            throw e
        }
    }

    private inner class Run(private val job: DownloadJob) {
        private val id = job.download.id
        private var isInspected = false

        suspend fun download() {
            // iOS keeps a task until it has told us the result, also if the task has ended while the app was closed.
            findTask(id)?.let { task ->
                val hadEnded = task.state == NSURLSessionTaskStateCompleted || task.state == NSURLSessionTaskStateCanceling
                val error = follow(task)
                // An old error says nothing about now. For example, iOS stops all tasks when the user closes the app.
                if (error != null && !hadEnded) throw error
            }
            if (inbox.file(id) == null) follow(createTask())?.let { throw it }
            importFile()
        }

        private suspend fun createTask(): NSURLSessionDownloadTask {
            val request = job.prepare(job.httpRequest())
            // What iOS has saved belongs to one address. The app may have a new one meanwhile.
            val resumeData = inbox.takeResumeData(id)?.takeIf { job.state.engineData == request.url }
            val task = when (resumeData) {
                null -> session().downloadTaskWithRequest(request.toBackgroundRequest(job.options.network))
                else -> session().downloadTaskWithResumeData(resumeData)
            }
            job.state.engineData = request.url
            // iOS gives this back to us when it starts the app again.
            task.taskDescription = id
            isInspected = false
            return task
        }

        /** Waits for the end of the [task]. @return what went wrong, or null if the file should be in the [inbox] */
        private suspend fun follow(task: NSURLSessionDownloadTask): KdorException? {
            val events = connections.open(task) ?: return null
            try {
                task.currentProgress()?.let { onProgress(it) }
                // A new task does not run yet. For all others, this does nothing.
                task.resume()
                while (true) {
                    when (val event = events.receive()) {
                        is Event.Progress -> onProgress(event)
                        is Event.Ended -> return event.error
                    }
                }
            } finally {
                connections.close(task)
            }
        }

        private suspend fun onProgress(event: Event.Progress) {
            // iOS also downloads the text of an error page.
            if (!event.head.isSuccessful) return
            accept(event.head, event.totalBytes)
            // The end stays open, because our file is still empty. It is complete when we have the file of iOS.
            job.state.segments = listOf(Segment(0, end = null, event.bytes))
        }

        private suspend fun accept(head: ResponseHead, totalBytes: Long?) {
            if (!isInspected) job.inspect(head)
            isInspected = true
            if (job.state.segments.isEmpty()) job.begin(head, totalBytes)
            job.state.totalBytes = totalBytes
        }

        private suspend fun importFile() {
            val file = inbox.file(id) ?: throw KdorException(DownloadErrorCode.Storage, "The file of iOS has disappeared")
            if (!file.head.isSuccessful) {
                inbox.clear(id)
                throw file.head.asKdorException()
            }
            accept(file.head, file.size)
            job.importFile(file.path)
            inbox.clear(id)
        }
    }

    private fun HttpRequest.toBackgroundRequest(network: NetworkRequirement) = toUrlRequest().also {
        it.setAllowsExpensiveNetworkAccess(network != NetworkRequirement.Unmetered)
        it.setAllowsConstrainedNetworkAccess(network != NetworkRequirement.Unmetered)
        configure(it)
    }

    /** Ends the task in a way that it can continue later. */
    private suspend fun stopTask(id: String) {
        val task = findTask(id) ?: return
        val resumeData = suspendCancellableCoroutine { continuation ->
            task.cancelByProducingResumeData { continuation.resume(it) }
        }
        if (resumeData != null) inbox.putResumeData(id, resumeData)
    }

    override suspend fun discard(id: String): Unit = withTask(id) { task ->
        if (task != null) {
            // Even now it can be complete, and its file on the way to us.
            connections.end(task)
            task.cancel()
        }
        inbox.clear(id)
    }

    private suspend fun findTask(id: String): NSURLSessionDownloadTask? = withTask(id) { it }

    /** Calls [action] on the queue of the session. As long as it runs, iOS reports nothing. */
    private suspend fun <T> withTask(id: String, action: (NSURLSessionDownloadTask?) -> T): T {
        val session = session()
        return suspendCancellableCoroutine { continuation ->
            session.getAllTasksWithCompletionHandler { tasks ->
                val task = tasks.orEmpty().filterIsInstance<NSURLSessionDownloadTask>()
                    .firstOrNull { it.taskDescription == id && !connections.hasEnded(it) }
                continuation.resumeWith(runCatching { action(task) })
            }
        }
    }

    private fun NSURLSessionTask.currentProgress(): Event.Progress? {
        val head = UrlResponseHead(response as? NSHTTPURLResponse ?: return null)
        return Event.Progress(head, countOfBytesReceived, countOfBytesExpectedToReceive.takeIf { it > 0 })
    }

    override fun close() {
        // Kdor has stopped its downloads before, so they can continue later.
        session?.invalidateAndCancel() ?: release()
    }

    private fun release() {
        lock.use { if (owners[identifier] === this) owners -= identifier }
        hasEnded.complete(Unit)
    }

    private companion object {
        val lock = NSLock()

        /** Who has a session now, by its name. */
        val owners = mutableMapOf<String, BackgroundUrlSessionEngine>()
    }

    private inner class Delegate : NSObject(), NSURLSessionDownloadDelegateProtocol {

        override fun URLSession(
            session: NSURLSession,
            downloadTask: NSURLSessionDownloadTask,
            didWriteData: Long,
            totalBytesWritten: Long,
            totalBytesExpectedToWrite: Long,
        ) {
            val head = UrlResponseHead(downloadTask.response as? NSHTTPURLResponse ?: return)
            connections.send(downloadTask, Event.Progress(head, totalBytesWritten, totalBytesExpectedToWrite.takeIf { it > 0 }))
        }

        override fun URLSession(session: NSURLSession, downloadTask: NSURLSessionDownloadTask, didFinishDownloadingToURL: NSURL) {
            if (connections.hasEnded(downloadTask)) return
            val id = downloadTask.taskDescription ?: return
            val head = UrlResponseHead(downloadTask.response as? NSHTTPURLResponse ?: return)
            // iOS deletes the file as soon as this function returns.
            try {
                inbox.putFile(id, didFinishDownloadingToURL.path.orEmpty(), head)
            } catch (e: KdorException) {
                connections.end(downloadTask, e)
            }
        }

        /** This is the last call for each task, also for those that are complete. */
        override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
            if (connections.hasEnded(task)) return
            val resumeData = didCompleteWithError?.userInfo?.get(NSURLSessionDownloadTaskResumeData) as? NSData
            if (resumeData != null) task.taskDescription?.let { inbox.putResumeData(it, resumeData) }
            connections.end(task, didCompleteWithError?.asKdorException())
        }

        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            didReceiveChallenge: NSURLAuthenticationChallenge,
            completionHandler: (NSURLSessionAuthChallengeDisposition, NSURLCredential?) -> Unit,
        ) {
            answerChallenge(didReceiveChallenge, completionHandler)
        }

        override fun URLSessionDidFinishEventsForBackgroundURLSession(session: NSURLSession) {
            BackgroundEvents.finish(identifier)
        }

        override fun URLSession(session: NSURLSession, didBecomeInvalidWithError: NSError?) {
            release()
        }
    }

    /** Who waits for which task. The numbers of the tasks are unique, also after a restart of the app. */
    private class Connections {
        private val lock = NSLock()
        private val open = mutableMapOf<ULong, Channel<Event>>()
        private val ended = mutableSetOf<ULong>()

        /** @return null if the task has ended and nothing more will come */
        fun open(task: NSURLSessionTask): Channel<Event>? = lock.use {
            if (task.taskIdentifier in ended) null else Channel<Event>(Channel.UNLIMITED).also { open[task.taskIdentifier] = it }
        }

        fun close(task: NSURLSessionTask): Unit = lock.use { open -= task.taskIdentifier }

        fun send(task: NSURLSessionTask, event: Event) {
            lock.use { open[task.taskIdentifier] }?.trySend(event)
        }

        /** Nobody is interested in this task any more after this. */
        fun end(task: NSURLSessionTask, error: KdorException? = null) {
            if (lock.use { ended.add(task.taskIdentifier) }) send(task, Event.Ended(error))
        }

        fun hasEnded(task: NSURLSessionTask): Boolean = lock.use { task.taskIdentifier in ended }
    }
}
