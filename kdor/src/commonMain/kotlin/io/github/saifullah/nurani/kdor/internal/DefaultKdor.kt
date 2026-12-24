package io.github.saifullah.nurani.kdor.internal

import io.github.saifullah.nurani.kdor.DownloadTask
import io.github.saifullah.nurani.kdor.Kdor
import io.github.saifullah.nurani.kdor.KdorConfig
import io.github.saifullah.nurani.kdor.KdorSettings
import io.github.saifullah.nurani.kdor.core.Download
import io.github.saifullah.nurani.kdor.core.DownloadError
import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.DownloadListener
import io.github.saifullah.nurani.kdor.core.DownloadNotifier
import io.github.saifullah.nurani.kdor.core.DownloadRequest
import io.github.saifullah.nurani.kdor.core.DownloadStatus
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.NetworkRequirement
import io.github.saifullah.nurani.kdor.core.NetworkStatus
import io.github.saifullah.nurani.kdor.core.asKdorException
import io.github.saifullah.nurani.kdor.core.engine.DownloadJob
import io.github.saifullah.nurani.kdor.core.engine.Segment
import io.github.saifullah.nurani.kdor.core.engine.TransferOptions
import io.github.saifullah.nurani.kdor.core.engine.TransferState
import io.github.saifullah.nurani.kdor.core.file.FileTarget
import io.github.saifullah.nurani.kdor.core.file.MimeTypes
import io.github.saifullah.nurani.kdor.core.file.WritableFile
import io.github.saifullah.nurani.kdor.core.hash.HashCalculator
import io.github.saifullah.nurani.kdor.core.http.HttpRequest
import io.github.saifullah.nurani.kdor.core.http.ResponseHead
import io.github.saifullah.nurani.kdor.core.http.isSuccessful
import io.github.saifullah.nurani.kdor.core.http.mimeType
import io.github.saifullah.nurani.kdor.core.info
import io.github.saifullah.nurani.kdor.core.warning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** For blocking work, such as writing files. */
internal expect val ioDispatcher: CoroutineDispatcher

/**
 * Everything that changes a download goes through one queue of [commands] and is done one after the other. So there are no
 * locks, and nothing happens at the same time as something else. Only the engines work outside of it, each download in a
 * coroutine of its own, and report back with a command.
 */
internal class DefaultKdor(
    private val config: KdorConfig,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val io: CoroutineDispatcher = ioDispatcher,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
    private val currentTimeMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : Kdor {

    override val name: String = config.name
    private val logger = config.logger
    private val engine = config.engine
    private val storage = config.storage
    private val notifier = config.notifier
    private val background = config.background
    private val networkMonitor = config.networkMonitor
    private val interceptors = config.interceptors.toList()

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val commands = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val writer = RecordWriter(config.store, logger)
    private val loaded = CompletableDeferred<Unit>()
    private val terminated = CompletableDeferred<Unit>()

    /** In the order in which they were added. */
    private val entries = LinkedHashMap<String, Entry>()

    /** Removed downloads whose run has not ended yet. Their files are still in use. */
    private val leaving = mutableMapOf<String, Entry>()

    private val list = MutableStateFlow(emptyList<Download>())
    private var isListOutdated = false
    private var ticker: Job? = null
    /** What the [background] knows. Null before the first time. */
    private var activeIds: List<Pair<String, DownloadStatus>>? = null
    private var lastCreatedAt = 0L
    private var lastNetwork: NetworkStatus? = null

    /** They were running the last time, but do not continue by themselves. */
    private val stoppedOnStart = mutableListOf<Entry>()

    private val currentSettings = MutableStateFlow(config.settings)
    private val listeners = MutableStateFlow(emptyList<DownloadListener>())

    @Volatile
    var isClosed = false
        private set

    /** Whether the downloads from the last time are loaded, so that the [background] gets to know what is left to do. */
    @Volatile
    var isReady = false
        private set

    override val downloads: StateFlow<List<Download>> = list.asStateFlow()

    override var settings: KdorSettings
        get() = currentSettings.value
        set(value) {
            currentSettings.value = value
            config.bandwidthLimiter.bytesPerSecond = value.speedLimit
            command { schedule() }
        }

    init {
        val previous = KdorRegistry.add(this)
        config.bandwidthLimiter.bytesPerSecond = settings.speedLimit
        scope.launch {
            // The last instance with this name may still be writing its files.
            previous?.terminated?.await()
            launch(io) { writer.run() }
            guarded { load() }
            loaded.complete(Unit)
            guarded { connectParts() }
            launch { networkMonitor.status.collect { command { schedule() } } }
            for (command in commands) guarded(command)
        }
    }

    private suspend fun guarded(action: suspend () -> Unit) {
        tolerating("Something went wrong inside of Kdor") { action() }
        if (isListOutdated) publishList()
    }

    /** For calls into parts that an app can replace. When one of them has a bug, the downloads must go on. */
    private inline fun <T> tolerating(message: String, action: () -> T): T? = try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.warning(message, e)
        null
    }

    private fun command(action: suspend () -> Unit) {
        commands.trySend(action)
    }

    // region What an app can do

    override fun enqueue(request: DownloadRequest): DownloadTask {
        check(!isClosed) { "This Kdor is closed" }
        @OptIn(ExperimentalUuidApi::class)
        val id = request.id ?: Uuid.random().toString()
        val entry = Entry(Download(id, request, createdAtMillis = currentTimeMillis()), TransferState(), address = null, timeSource)
        command { add(entry) }
        return Task(id, entry.state.asStateFlow())
    }

    override fun find(id: String): Download? = list.value.firstOrNull { it.id == id }

    override fun observe(id: String): Flow<Download?> =
        list.map { downloads -> downloads.firstOrNull { it.id == id } }.distinctUntilChanged()

    override suspend fun awaitLoaded() = loaded.await()

    override fun pause(id: String) = command { entries[id]?.let { pause(it) } }

    override fun resume(id: String) = command { entries[id]?.let { resume(it) } }

    override fun cancel(id: String) = command { entries[id]?.let { cancel(it) } }

    override fun remove(id: String, deleteFile: Boolean) = command { entries[id]?.let { remove(it, deleteFile) } }

    override fun pauseAll(tag: String?) = command { withTag(tag).forEach { pause(it) } }

    override fun resumeAll(tag: String?) = command {
        withTag(tag).filter { it.download.status != DownloadStatus.Cancelled }.forEach { resume(it) }
    }

    override fun cancelAll(tag: String?) = command { withTag(tag).forEach { cancel(it) } }

    override fun removeFinished(deleteFiles: Boolean) = command {
        entries.values.filter { it.download.status.isFinished }.forEach { remove(it, deleteFiles) }
    }

    override fun addListener(listener: DownloadListener) = listeners.update { it + listener }

    override fun removeListener(listener: DownloadListener) = listeners.update { it - listener }

    override fun close() {
        if (isClosed) return
        isClosed = true
        command { shutDown() }
    }

    private inner class Task(override val id: String, override val state: StateFlow<Download>) : DownloadTask {
        override fun pause() = pause(id)
        override fun resume() = resume(id)
        override fun cancel() = cancel(id)
        override fun remove(deleteFile: Boolean) = remove(id, deleteFile)

        override suspend fun await(): Download {
            val closed = flow<Download?> {
                terminated.await()
                emit(null)
            }
            val result = merge(state.filter { it.status.isFinished }, closed).first()
                ?: throw KdorException(DownloadErrorCode.Cancelled, "Kdor was closed before the download was finished")
            when (result.status) {
                DownloadStatus.Failed ->
                    throw KdorException(result.error ?: DownloadError(DownloadErrorCode.Unknown, "The download failed"))

                DownloadStatus.Cancelled -> throw KdorException(DownloadErrorCode.Cancelled, "The download was cancelled")
                else -> return result
            }
        }
    }

    // endregion
    // region Commands. Everything from here on runs one after the other, if it does not say something else.

    private suspend fun load() {
        val records = try {
            config.store.load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warning("The downloads from the last time could not be loaded", e)
            emptyList()
        }
        isListOutdated = true
        records.sortedBy { it.download.createdAtMillis }.forEach { record ->
            val status = record.download.status
            val download = record.download.copy(
                status = when {
                    !status.isActive -> status
                    config.continueOnStart -> DownloadStatus.Queued
                    else -> DownloadStatus.Paused
                },
                file = record.address?.takeIf { status == DownloadStatus.Completed }?.let(storage::locate),
            )
            val entry = Entry(download, record.transfer, record.address, timeSource)
            entries[record.id] = entry
            if (status.isActive && download.status == DownloadStatus.Paused) stoppedOnStart += entry
            lastCreatedAt = maxOf(lastCreatedAt, download.createdAtMillis)
        }
    }

    private suspend fun connectParts() {
        notify { attach(this@DefaultKdor) }
        guarded { background.attach(this) }
        // Their notifications may still say that they are running.
        stoppedOnStart.forEach { entry -> notify { update(entry.download) } }
        stoppedOnStart.clear()
        isReady = true
        schedule()
    }

    private suspend fun add(entry: Entry) {
        val existing = entries[entry.id]
        if (existing == null) {
            // Never the same time twice, so that the order is the same after a restart.
            lastCreatedAt = maxOf(entry.download.createdAtMillis, lastCreatedAt + 1)
            entries[entry.id] = entry
            logger.info("${entry.download.displayName} added")
            change(entry) { it.copy(createdAtMillis = lastCreatedAt) }
            writer.save(entry)
            schedule()
            return
        }

        // This download exists already. The new address may be fresh while the old one has expired, so take that.
        val request = entry.download.request
        entry.state.value = existing.download
        existing.mirrors += entry.state
        val isDone = existing.download.status == DownloadStatus.Completed && existing.address.let { it != null && storage.exists(it) }
        if (isDone) return
        change(existing) { it.copy(request = request) }
        writer.save(existing)
        if (existing.download.status == DownloadStatus.Completed) {
            clear(existing)
            restart(existing)
        } else {
            resume(existing)
        }
    }

    private fun pause(entry: Entry) {
        if (!entry.download.status.canPause) return
        stop(entry)
        change(entry) { it.copy(status = DownloadStatus.Paused, bytesPerSecond = 0, error = null, attempt = 0) }
        writer.save(entry)
        schedule()
    }

    private fun resume(entry: Entry) {
        if (entry.download.status.canResume) restart(entry)
    }

    private fun restart(entry: Entry) {
        entry.bytesAtLastError = entry.transfer.downloadedBytes
        change(entry) {
            it.copy(status = DownloadStatus.Queued, error = null, attempt = 0, finishedAtMillis = null, file = null, bytesPerSecond = 0)
        }
        writer.save(entry)
        schedule()
    }

    private suspend fun cancel(entry: Entry) {
        val status = entry.download.status
        if (status == DownloadStatus.Completed || status == DownloadStatus.Cancelled) return
        stop(entry)
        change(entry) {
            it.copy(
                status = DownloadStatus.Cancelled, bytesPerSecond = 0, error = null, attempt = 0, downloadedBytes = 0,
                finishedAtMillis = currentTimeMillis(),
            )
        }
        // While something still writes to the file, it cannot be deleted. Then this happens in ended().
        if (entry.run == null) clear(entry)
        writer.save(entry)
        schedule()
    }

    private suspend fun remove(entry: Entry, deleteFile: Boolean) {
        val wasCompleted = entry.download.status == DownloadStatus.Completed
        stop(entry)
        entries -= entry.id
        entry.isRemoved = true
        isListOutdated = true
        writer.delete(entry.id)
        notify { remove(entry.id) }
        tellListeners { it.onRemoved(entry.id) }
        // Whoever waits for this download must not wait forever.
        if (!entry.download.status.isFinished) setState(entry, entry.download.copy(status = DownloadStatus.Cancelled, bytesPerSecond = 0))
        when {
            entry.run != null -> leaving[entry.id] = entry
            !wasCompleted -> clear(entry)
            deleteFile -> deleteFile(entry)
        }
        schedule()
    }

    /** Ends the run of this download. That takes a moment, and [ended] is called when nothing of it is left. */
    private fun stop(entry: Entry) {
        entry.retryTimer?.cancel()
        entry.retryTimer = null
        entry.run?.let {
            it.isStopped = true
            it.job.cancel()
        }
    }

    /** Deletes the incomplete file and forgets how far the download was. */
    private suspend fun clear(entry: Entry) {
        deleteFile(entry)
        entry.transfer.clear()
        entry.bytesAtLastError = 0
        tolerating("The engine could not forget ${entry.id}") { engine.discard(entry.id) }
    }

    private suspend fun deleteFile(entry: Entry) {
        val address = entry.address ?: return
        entry.address = null
        tolerating("The file of ${entry.download.displayName} could not be deleted") { storage.delete(address) }
    }

    /** Looks what can start now, and what has to wait or to stop because of the network. */
    private fun schedule() {
        if (isClosed) return
        if (!engine.runsOutsideApp) applyNetwork(networkMonitor.status.value)

        val limit = if (engine.runsOutsideApp) Int.MAX_VALUE else settings.maxConcurrentDownloads
        var free = limit - entries.values.count { it.run != null } - leaving.size
        val next = entries.values
            .filter { it.download.status == DownloadStatus.Queued && it.run == null && it.id !in leaving }
            .sortedWith { a, b -> config.queueOrder.compare(a.download, b.download) }
        for (entry in next) {
            if (free-- <= 0) break
            start(entry)
        }

        if (entries.values.any { it.run != null }) startTicker()
        updateBackground()
    }

    private fun applyNetwork(network: NetworkStatus) {
        if (network != lastNetwork) {
            if (lastNetwork != null) tolerating("The engine does not like the new network") { engine.networkChanged() }
            lastNetwork = network
        }
        entries.values.toList().forEach { entry ->
            val fits = network.satisfies(networkFor(entry.download))
            when (entry.download.status) {
                DownloadStatus.Queued, DownloadStatus.Retrying -> if (!fits) {
                    stop(entry)
                    change(entry) { it.copy(status = DownloadStatus.WaitingForNetwork) }
                }

                DownloadStatus.WaitingForNetwork -> if (fits) change(entry) { it.copy(status = DownloadStatus.Queued, error = null) }

                // Without any network the connection may survive a short break. But mobile data would work, so here we have to stop.
                DownloadStatus.Connecting, DownloadStatus.Downloading -> if (!fits && network != NetworkStatus.Offline) {
                    stop(entry)
                    change(entry) { it.copy(status = DownloadStatus.WaitingForNetwork, bytesPerSecond = 0) }
                } else {
                    entry.run?.takeIf { it.network != network }?.let { run ->
                        run.network = network
                        run.doubt = Entry.Doubt(timeSource.markNow(), entry.transfer.downloadedBytes)
                    }
                }

                else -> Unit
            }
        }
    }

    private fun start(entry: Entry) {
        val run = Entry.Run()
        run.network = networkMonitor.status.value
        entry.run = run
        entry.speed.reset(entry.transfer.downloadedBytes)
        change(entry) { it.copy(status = DownloadStatus.Connecting, bytesPerSecond = 0) }
        run.job = scope.launch(io, start = CoroutineStart.LAZY) {
            var error: Throwable? = null
            try {
                download(entry, run)
            } catch (e: Throwable) {
                error = e
            } finally {
                command { ended(entry, run, error) }
            }
        }
        run.job.start()
    }

    /** Nothing of this run is left: no coroutine, no open file, no connection. */
    private suspend fun ended(entry: Entry, run: Entry.Run, error: Throwable?) {
        if (entry.run !== run) return
        entry.run = null
        entry.openFile = null
        when {
            entry.isRemoved || entry.download.status == DownloadStatus.Cancelled -> {
                clear(entry)
                leaving -= entry.id
                if (!entry.isRemoved) writer.save(entry)
            }

            // It was complete a moment before somebody pressed pause.
            error == null -> complete(entry)

            run.isStopped -> {
                refreshProgress(entry)
                writer.save(entry)
            }

            else -> failed(entry, error.asKdorException())
        }
        schedule()
    }

    private fun complete(entry: Entry) {
        val size = entry.transfer.downloadedBytes
        logger.info("${entry.download.displayName} is complete")
        change(entry) {
            it.copy(
                status = DownloadStatus.Completed, downloadedBytes = size, totalBytes = size, bytesPerSecond = 0, error = null,
                attempt = 0, finishedAtMillis = currentTimeMillis(), file = entry.address?.let(storage::locate),
            )
        }
        writer.save(entry)
    }

    private suspend fun failed(entry: Entry, exception: KdorException) {
        val error = exception.error
        refreshProgress(entry)
        // It has come further than ever before, so the connection works in principle.
        val bytes = entry.transfer.downloadedBytes
        val attempt = if (bytes > entry.bytesAtLastError) 1 else entry.download.attempt + 1
        entry.bytesAtLastError = maxOf(bytes, entry.bytesAtLastError)

        val network = networkMonitor.status.value
        val delay = tolerating("The retry policy does not work") { config.retryPolicy.delayMillis(attempt, error) }
        when {
            delay != null && !engine.runsOutsideApp && !network.satisfies(networkFor(entry.download)) -> {
                logger.info("${entry.download.displayName} waits for a network: ${error.message}")
                change(entry) { it.copy(status = DownloadStatus.WaitingForNetwork, error = error, bytesPerSecond = 0) }
            }

            delay != null -> {
                logger.info("${entry.download.displayName} tries again in $delay ms: ${error.message}")
                change(entry) { it.copy(status = DownloadStatus.Retrying, error = error, attempt = attempt, bytesPerSecond = 0) }
                val timer = scope.launch(start = CoroutineStart.LAZY) {
                    delay(delay)
                    command { retry(entry) }
                }
                entry.retryTimer = timer
                timer.start()
            }

            else -> {
                logger.warning("${entry.download.displayName} failed", exception)
                // The complete file is wrong, so there is nothing to continue.
                if (error.code == DownloadErrorCode.ChecksumMismatch || error.code == DownloadErrorCode.Rejected) clear(entry)
                change(entry) {
                    it.copy(
                        status = DownloadStatus.Failed, error = error, attempt = attempt, bytesPerSecond = 0,
                        downloadedBytes = entry.transfer.downloadedBytes, finishedAtMillis = currentTimeMillis(),
                    )
                }
            }
        }
        writer.save(entry)
    }

    private fun retry(entry: Entry) {
        if (entry.isRemoved || entry.download.status != DownloadStatus.Retrying) return
        entry.retryTimer = null
        change(entry) { it.copy(status = DownloadStatus.Queued) }
        schedule()
    }

    /** Looks at the running downloads from time to time. This way the engines do not have to report every step. */
    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            var ticks = 0
            while (true) {
                delay(config.progressIntervalMillis)
                ticks++
                val shouldSave = ticks * config.progressIntervalMillis >= SAVE_INTERVAL_MILLIS
                if (shouldSave) ticks = 0
                val done = CompletableDeferred<Boolean>()
                command { done.complete(tick(shouldSave)) }
                if (!done.await()) break
            }
        }
    }

    /** @return whether something is still running */
    private fun tick(shouldSave: Boolean): Boolean {
        val running = entries.values.filter { it.run != null }
        running.forEach { entry ->
            if (entry.download.status != DownloadStatus.Downloading) return@forEach
            refreshProgress(entry)
            if (shouldSave) writer.save(entry)
        }
        val dead = running.filter { hasDied(it) }
        dead.forEach { entry ->
            val hasNetwork = networkMonitor.status.value.satisfies(networkFor(entry.download))
            logger.info("${entry.download.displayName} " + if (hasNetwork) "gets nothing since the network has changed" else "waits for a network")
            stop(entry)
            // When there is a network, it starts again as soon as this run has ended.
            change(entry) {
                it.copy(status = if (hasNetwork) DownloadStatus.Queued else DownloadStatus.WaitingForNetwork, bytesPerSecond = 0)
            }
        }
        if (dead.isNotEmpty()) schedule()
        if (running.isEmpty()) ticker = null
        return running.isNotEmpty()
    }

    /**
     * A connection through a network that is gone often looks as if the server were only slow. Without any network it can even
     * look alive: the system has received several megabytes in advance, and with a speed limit they last for minutes.
     */
    private fun hasDied(entry: Entry): Boolean {
        val run = entry.run ?: return false
        val doubt = run.doubt ?: return false
        if (entry.download.status != DownloadStatus.Connecting && entry.download.status != DownloadStatus.Downloading) return false
        // Otherwise it would have to start from the beginning, so then it gets everything that still arrives.
        val canContinue = entry.transfer.acceptsRanges || entry.transfer.downloadedBytes == 0L
        if (run.network == NetworkStatus.Offline && canContinue && doubt.since.elapsedNow() >= OFFLINE_AFTER) return true
        val bytes = entry.transfer.downloadedBytes
        if (bytes == doubt.bytes) return doubt.lastArrival.elapsedNow() >= DEAD_AFTER
        doubt.bytes = bytes
        doubt.lastArrival = timeSource.markNow()
        if (run.network != NetworkStatus.Offline && doubt.since.elapsedNow() >= DEAD_AFTER) run.doubt = null
        return false
    }

    private fun refreshProgress(entry: Entry) {
        val bytes = entry.transfer.downloadedBytes
        val isDownloading = entry.download.status == DownloadStatus.Downloading
        val speed = if (isDownloading) entry.speed.update(bytes) else 0
        change(entry) {
            it.copy(downloadedBytes = bytes, totalBytes = entry.transfer.totalBytes ?: it.totalBytes, bytesPerSecond = speed)
        }
    }

    private fun updateBackground() {
        val active = entries.values.map { it.download }.filter { it.status.isActive }
        val ids = active.map { it.id to it.status }
        if (ids == activeIds) return
        activeIds = ids
        if (active.isEmpty()) return background.stop()
        val isAnyEnough = active.any { networkFor(it) == NetworkRequirement.Any }
        background.start(active, if (isAnyEnough) NetworkRequirement.Any else NetworkRequirement.Unmetered)
    }

    private fun networkFor(download: Download): NetworkRequirement = download.request.network ?: settings.network

    private suspend fun shutDown() {
        ticker?.cancel()
        val running = (entries.values + leaving.values).mapNotNull { it.run }
        running.forEach {
            it.isStopped = true
            it.job.cancel()
        }
        running.map { it.job }.joinAll()
        // The status stays as it is. An active download continues with the next start.
        entries.values.filter { it.download.status.isActive }.forEach { writer.save(it) }
        leaving.values.forEach { clear(it) }
        writer.flush()
        tolerating("The background execution could not be closed") { background.close() }
        notify { close() }
        tolerating("The network monitor could not be closed") { networkMonitor.close() }
        tolerating("The engine could not be closed") { engine.close() }
        KdorRegistry.remove(this)
        terminated.complete(Unit)
        scope.cancel()
    }

    // endregion
    // region Telling others

    private fun change(entry: Entry, transform: (Download) -> Download) {
        val old = entry.download
        val new = transform(old)
        if (new == old) return
        setState(entry, new)
        if (entry.isRemoved) return
        isListOutdated = true
        notify { update(new) }
        tellListeners { listener ->
            listener.onChanged(new)
            if (new.status != old.status) {
                if (new.status == DownloadStatus.Completed) listener.onCompleted(new)
                if (new.status == DownloadStatus.Failed) new.error?.let { listener.onFailed(new, it) }
            }
        }
    }

    private fun notify(action: DownloadNotifier.() -> Unit) {
        tolerating("The notifier does not work") { notifier.action() }
    }

    private fun setState(entry: Entry, download: Download) {
        entry.state.value = download
        entry.mirrors.forEach { it.value = download }
    }

    private fun publishList() {
        isListOutdated = false
        list.value = entries.values.map { it.download }
    }

    private val listenerCalls = Channel<(DownloadListener) -> Unit>(Channel.UNLIMITED)
    private var listenerJob: Job? = null

    private fun tellListeners(call: (DownloadListener) -> Unit) {
        if (listeners.value.isEmpty()) return
        listenerCalls.trySend(call)
        if (listenerJob != null) return
        listenerJob = scope.launch(Dispatchers.Main) {
            for (next in listenerCalls) listeners.value.forEach(next)
        }
    }

    private fun withTag(tag: String?): List<Entry> = entries.values.filter { tag == null || it.download.request.tag == tag }

    // endregion
    // region The work of one run. This is outside of the command loop, several of them run at the same time.

    private suspend fun download(entry: Entry, run: Entry.Run) {
        // The user or the system may have deleted the incomplete file.
        if (entry.address.let { it == null || !storage.exists(it) }) {
            entry.address = null
            entry.transfer.clear()
        }
        val job = RunningJob(entry, run)
        val isComplete = entry.transfer.segments.let { segments -> segments.isNotEmpty() && segments.all { it.isComplete } }
        if (!isComplete) engine.download(job)

        report(entry, run) { it.copy(status = DownloadStatus.Finishing, bytesPerSecond = 0, downloadedBytes = entry.transfer.downloadedBytes) }
        // Until everything that was reported so far is visible, entry.download is older than what we know.
        settle()
        val address = checkNotNull(entry.address) { "The engine ${engine.name} has not called begin()" }
        verifyChecksum(entry, address)
        interceptors.forEach { it.onFileReady(entry.download, storage.locate(address)) }

        currentCoroutineContext().ensureActive()
        val target = job.target(checkNotNull(entry.download.fileName), entry.download.mimeType, entry.transfer.downloadedBytes)
        // From here on nobody can stop it any more. Otherwise the file could have its name without us knowing it.
        withContext(NonCancellable) {
            val published = storing { storage.publish(address, target) }
            entry.address = published.address
            report(entry, run) { it.copy(fileName = published.fileName) }
        }
    }

    /** Waits until all commands so far are done. */
    internal suspend fun settle() {
        val done = CompletableDeferred<Unit>()
        command { done.complete(Unit) }
        done.await()
    }

    private suspend fun verifyChecksum(entry: Entry, address: String) {
        val expected = entry.download.request.checksum ?: return
        val calculator = HashCalculator(expected.algorithm)
        storing {
            storage.openForReading(address).use { file ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = file.read(buffer)
                    if (count < 0) break
                    calculator.update(buffer, 0, count)
                }
            }
        }
        val actual = calculator.digest()
        if (actual != expected.value) {
            throw KdorException(
                DownloadErrorCode.ChecksumMismatch, "The ${expected.algorithm.name} of the file is $actual instead of ${expected.value}",
            )
        }
    }

    /** Changes a download from inside of a run, unless the run was stopped meanwhile. */
    private fun report(entry: Entry, run: Entry.Run, transform: (Download) -> Download) = command {
        if (entry.run === run && !run.isStopped) change(entry, transform)
    }

    private inner class RunningJob(private val entry: Entry, private val run: Entry.Run) : DownloadJob {
        override val download = entry.download
        override val state = entry.transfer
        override val logger = config.logger
        override val options = TransferOptions(
            connections = download.request.connections ?: settings.connectionsPerDownload,
            minSegmentBytes = config.minSegmentBytes,
            bufferBytes = config.bufferBytes,
            timeouts = config.timeouts,
            headers = config.headers,
            network = networkFor(download),
        )

        fun target(fileName: String, mimeType: String?, sizeBytes: Long?) =
            FileTarget(download.request.destination, fileName, mimeType, download.request.ifFileExists, sizeBytes)

        override suspend fun prepare(request: HttpRequest) =
            interceptors.fold(request) { current, interceptor -> interceptor.onRequest(entry.download, current) }

        override suspend fun inspect(response: ResponseHead) {
            interceptors.forEach { it.onResponse(entry.download, response) }
            if (response.isSuccessful) report(entry, run) { it.copy(status = DownloadStatus.Downloading, error = null) }
        }

        override suspend fun begin(response: ResponseHead, totalBytes: Long?) {
            val fileName = config.fileNameResolver.resolve(download.request, response)
            // Many servers say "just some bytes" for types they do not know. Then the ending of the file is better.
            val mimeType = response.mimeType?.takeUnless { it == MimeTypes.UNKNOWN || it == "binary/octet-stream" }
                ?: MimeTypes.fromFileName(fileName)
                ?: MimeTypes.UNKNOWN
            val target = target(fileName, mimeType, totalBytes)
            storing {
                val free = storage.freeBytes(target)
                if (totalBytes != null && free != null && free < totalBytes) {
                    throw KdorException(DownloadErrorCode.NoSpace, "The file has $totalBytes bytes, but only $free are free")
                }
                // The system has a file of its own. If we reserved space too, the download would need it twice.
                // Another Kdor of this app can have a download with the same id, and both can use the same folder.
                val id = "${config.name}/${entry.id}"
                entry.address = storage.create(id, if (engine.runsOutsideApp) target(fileName, mimeType, sizeBytes = null) else target)
            }
            state.totalBytes = totalBytes
            report(entry, run) { it.copy(fileName = fileName, mimeType = mimeType, totalBytes = totalBytes) }
            command { writer.save(entry) }
        }

        override suspend fun openFile(): WritableFile {
            val address = checkNotNull(entry.address) { "Call begin() before openFile()" }
            return SyncedFile(storing { storage.open(address) }).also { entry.openFile = it }
        }

        override val hasSpeedLimit: Boolean get() = config.bandwidthLimiter.bytesPerSecond != null

        override suspend fun throttle(byteCount: Int) = config.bandwidthLimiter.acquire(byteCount)

        override suspend fun startOver() {
            entry.address?.let { storing { storage.delete(it) } }
            entry.address = null
            state.clear()
        }

        override suspend fun importFile(path: String) {
            val address = checkNotNull(entry.address) { "Call begin() before importFile()" }
            storing { storage.importFile(address, path) }
            val size = state.totalBytes ?: state.downloadedBytes
            state.segments = listOf(Segment(0, size, size))
        }

        /** Everything is on the disk before the file is closed, so what we write down afterwards is always true. */
        private inner class SyncedFile(private val file: WritableFile) : WritableFile {
            override fun write(position: Long, buffer: ByteArray, offset: Int, length: Int) =
                storing { file.write(position, buffer, offset, length) }

            override fun sync() = storing { file.sync() }

            override fun close() {
                try {
                    sync()
                } finally {
                    entry.openFile = null
                    file.close()
                }
            }
        }
    }

    /** What goes wrong here is a problem of the disk. Without this, an IOException would look like a lost connection. */
    private inline fun <T> storing(action: () -> T): T = try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val error = e.asKdorException().error
        throw if (e is KdorException) e else KdorException(
            if (error.code == DownloadErrorCode.NoSpace) error.code else DownloadErrorCode.Storage, error.message, e,
        )
    }

    // endregion

    private companion object {
        /** After a crash, at most this much of the progress is lost. */
        const val SAVE_INTERVAL_MILLIS = 2_000L
        val DEAD_AFTER = 10.seconds

        /** A change from Wi-Fi to mobile data can take a moment, and this is no reason to stop. */
        val OFFLINE_AFTER = 3.seconds
    }
}
