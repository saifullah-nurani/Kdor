package io.github.saifullah.nurani.kdor.core.engine

import io.github.saifullah.nurani.kdor.core.DownloadErrorCode
import io.github.saifullah.nurani.kdor.core.KdorException
import io.github.saifullah.nurani.kdor.core.asKdorException
import io.github.saifullah.nurani.kdor.core.file.WritableFile
import io.github.saifullah.nurani.kdor.core.http.HttpHeader
import io.github.saifullah.nurani.kdor.core.http.HttpMethod
import io.github.saifullah.nurani.kdor.core.http.HttpRequest
import io.github.saifullah.nurani.kdor.core.http.HttpResponse
import io.github.saifullah.nurani.kdor.core.http.HttpStatus
import io.github.saifullah.nurani.kdor.core.http.ResponseHead
import io.github.saifullah.nurani.kdor.core.http.acceptsRanges
import io.github.saifullah.nurani.kdor.core.http.asKdorException
import io.github.saifullah.nurani.kdor.core.http.contentRange
import io.github.saifullah.nurani.kdor.core.http.fileSize
import io.github.saifullah.nurani.kdor.core.http.isSuccessful
import io.github.saifullah.nurani.kdor.core.info
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One run of a download over HTTP.
 *
 * The first request asks for "everything from byte 0". The answer tells the size, whether the server can send parts, and
 * it is the beginning of the file at the same time. No separate request is needed to find that out, which also makes
 * addresses work that can be used only once. When the file is worth splitting, more connections get the later parts. The
 * first one simply goes on into the next part when nobody else has taken it, so a server that allows only one connection
 * is no problem.
 *
 * Some clients cannot slow a server down. When there is a speed limit, they get the file in many small answers instead.
 */
internal class SegmentedTransfer(private val engine: StreamingDownloadEngine, private val job: DownloadJob) {

    private val state = job.state
    private val canUseRanges = job.download.request.method == HttpMethod.GET

    private val lock = Mutex()

    /** The parts that no connection is working on. */
    private val unclaimed = ArrayDeque<Segment>()

    private val needsSmallAnswers get() = canUseRanges && !engine.slowsServerDown && job.hasSpeedLimit

    suspend fun run() {
        val url = job.download.request.url
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            throw KdorException(DownloadErrorCode.InvalidRequest, "The address does not begin with http:// or https://")
        }
        if (state.segments.isNotEmpty()) {
            if (canUseRanges && state.acceptsRanges) {
                try {
                    return continueSaved()
                } catch (e: FileChangedException) {
                    job.logger.info("${job.download.displayName} starts from the beginning: ${e.message}")
                }
            }
            job.startOver()
        }
        try {
            begin(job.options.connections)
        } catch (e: FileChangedException) {
            // The parts did not fit together. A single connection gets everything in one answer, so nothing has to fit.
            job.logger.info("${job.download.displayName} goes on with one connection: ${e.message}")
            job.startOver()
            begin(connections = 1)
        }
    }

    private suspend fun continueSaved() {
        val open = state.segments.filterNot { it.isComplete }
        if (open.isEmpty()) return
        job.openFile().use { file ->
            unclaimed += open
            coroutineScope {
                repeat(minOf(open.size, job.options.connections)) { launch { help(file) } }
            }
            fetchRest(file)
        }
    }

    private suspend fun begin(connections: Int) {
        val request = job.httpRequest()
        if (!canUseRanges) return receive(request, connections = 1)
        try {
            receive(request.withHeader(HttpHeader.RANGE, range(0, null)), connections)
        } catch (e: KdorException) {
            // An empty file has no byte 0, and a few servers do not like the Range header at all.
            if (e.error.httpStatus !in RANGE_REFUSED) throw e
            receive(request, connections = 1)
        }
    }

    private suspend fun receive(request: HttpRequest, connections: Int) {
        var file: WritableFile? = null
        try {
            coroutineScope {
                val helpers = this
                val open = send(request) { response ->
                    val range = response.contentRange
                    if (!response.isSuccessful) throw response.asKdorException()
                    if (response.status == HttpStatus.PARTIAL_CONTENT && range != null && range.start != 0L) {
                        throw KdorException(DownloadErrorCode.Unknown, "The server sent the wrong part of the file")
                    }
                    state.totalBytes = response.fileSize
                    state.acceptsRanges = response.acceptsRanges
                    state.etag = response.headers[HttpHeader.ETAG]
                    state.lastModified = response.headers[HttpHeader.LAST_MODIFIED]
                    job.begin(response, state.totalBytes)

                    val output = job.openFile().also { file = it }
                    val segments = planSegments(
                        state.totalBytes, if (state.acceptsRanges) connections else 1, job.options.minSegmentBytes,
                    )
                    state.segments = segments
                    unclaimed.clear()
                    unclaimed += segments.drop(1)
                    repeat(segments.size - 1) { helpers.launch { help(output) } }
                    copy(response, output, segments.first(), answerEnd = range?.end, mayGoOn = true)
                }
                if (open != null) lock.withLock { unclaimed.addFirst(open) }
                file?.let { help(it) }
            }
            file?.let { fetchRest(it) }
        } finally {
            file?.close()
        }
    }

    /**
     * Gets parts as long as there are any. The server may allow fewer connections than we want, so a problem here is no
     * reason to give up: the part goes back, and [fetchRest] takes care of it when the other connections are done.
     */
    private suspend fun help(file: WritableFile) {
        while (true) {
            val segment = claim() ?: return
            try {
                fetch(segment, file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lock.withLock { unclaimed.addFirst(segment) }
                if (e !is FileChangedException && e.asKdorException().error.code !in CONNECTION_PROBLEMS) throw e
                job.logger.info("${job.download.displayName} uses one connection less: ${e.message}")
                return
            }
        }
    }

    /** What [help] did not finish, over a single connection. Here an error counts. */
    private suspend fun fetchRest(file: WritableFile) {
        state.segments.forEach { fetch(it, file) }
    }

    private suspend fun fetch(segment: Segment, file: WritableFile) {
        while (!segment.isComplete) {
            val before = segment.position
            send(rangeRequest(segment)) { response -> receivePart(response, segment, file) }
            if (!segment.isComplete && segment.position == before) {
                throw KdorException(DownloadErrorCode.Network, "The server sent an empty part of the file")
            }
        }
    }

    private suspend fun receivePart(response: HttpResponse, segment: Segment, file: WritableFile) {
        val range = response.contentRange
        when {
            response.status == HttpStatus.PARTIAL_CONTENT -> {
                val total = state.totalBytes
                when {
                    range?.start != segment.position -> throw FileChangedException("the server sent another part")
                    total != null && range.total != null && range.total != total -> throw FileChangedException("its size has changed")
                    !isSameVersion(response) -> throw FileChangedException("it has changed on the server")
                }
                if (total == null && range.total != null) {
                    state.totalBytes = range.total
                    segment.end = range.total
                }
                copy(response, file, segment, answerEnd = range.end, mayGoOn = false)
            }

            // When the size was unknown, we may have had the last byte already without knowing it.
            response.status == HttpStatus.RANGE_NOT_SATISFIABLE && segment.end == null && range?.total == segment.position ->
                complete(segment)

            response.status == HttpStatus.RANGE_NOT_SATISFIABLE -> throw FileChangedException("it is shorter than before")

            // The whole file instead of a part: it is another version, or the server cannot send parts after all.
            response.isSuccessful -> throw FileChangedException("the server sent the whole file")

            else -> throw response.asKdorException()
        }
    }

    /**
     * Writes the body into [first].
     *
     * @param answerEnd Where the server said that its answer ends. It may send less than we asked for.
     * @param mayGoOn The body does not end with this part. Go on into the next one if no other connection has it.
     * @return the part for which another request is needed, or null
     */
    private suspend fun copy(
        response: HttpResponse,
        file: WritableFile,
        first: Segment,
        answerEnd: Long?,
        mayGoOn: Boolean,
    ): Segment? {
        val buffer = ByteArray(job.options.bufferBytes)
        var segment = first
        while (true) {
            currentCoroutineContext().ensureActive()
            val end = segment.end
            val room = if (end == null) buffer.size else minOf(end - segment.position, buffer.size.toLong()).toInt()
            if (room == 0) {
                segment = (if (mayGoOn && segment.end != answerEnd) claimAfter(segment) else null) ?: return null
                continue
            }
            val count = response.read(buffer, 0, room)
            when {
                count > 0 -> {
                    job.throttle(count)
                    file.write(segment.position, buffer, 0, count)
                    segment.downloadedBytes += count
                    // The speed limit has just been set, and this answer would go on at full speed into the memory.
                    val isAnswerTooLong = answerEnd == null || answerEnd - segment.position > SMALL_ANSWER_BYTES
                    if (isAnswerTooLong && state.acceptsRanges && needsSmallAnswers) return segment
                }

                count == 0 -> Unit

                end == null -> {
                    complete(segment)
                    return null
                }

                segment.position == answerEnd -> return segment

                else -> throw KdorException(
                    DownloadErrorCode.Network, "The connection was closed after ${segment.position} of ${state.totalBytes} bytes",
                )
            }
        }
    }

    private fun complete(segment: Segment) {
        segment.end = segment.position
        state.totalBytes = segment.position
    }

    private suspend fun claim(): Segment? = lock.withLock { unclaimed.removeFirstOrNull() }

    private suspend fun claimAfter(segment: Segment): Segment? = lock.withLock {
        unclaimed.firstOrNull { it.start == segment.end && it.downloadedBytes == 0L }?.also { unclaimed.remove(it) }
    }

    private suspend fun <T> send(request: HttpRequest, block: suspend (HttpResponse) -> T): T =
        engine.execute(job.prepare(request)) { response ->
            job.inspect(response)
            block(response)
        }

    private fun rangeRequest(segment: Segment): HttpRequest {
        val request = job.httpRequest().withHeader(HttpHeader.RANGE, range(segment.position, segment.end))
        // With this, the server sends the whole file when it is not the same any more. Weak tags are not allowed here.
        val version = state.etag?.takeUnless { it.startsWith("W/") } ?: state.lastModified
        return if (version == null) request else request.withHeader(HttpHeader.IF_RANGE, version)
    }

    private fun range(start: Long, end: Long?): String {
        val smallEnd = if (needsSmallAnswers) start + SMALL_ANSWER_BYTES else null
        val last = listOfNotNull(end, smallEnd).minOrNull()?.minus(1)
        return "bytes=$start-${last ?: ""}"
    }

    private fun isSameVersion(response: ResponseHead): Boolean {
        val saved = state.etag?.removePrefix("W/")
        val current = response.headers[HttpHeader.ETAG]?.removePrefix("W/")
        return saved == null || current == null || saved == current
    }

    /** What we have and what the server has do not belong together. */
    private class FileChangedException(message: String) : Exception(message)

    private companion object {
        const val SMALL_ANSWER_BYTES = 1024L * 1024
        val RANGE_REFUSED = setOf(HttpStatus.BAD_REQUEST, HttpStatus.RANGE_NOT_SATISFIABLE, HttpStatus.NOT_IMPLEMENTED)
        val CONNECTION_PROBLEMS = setOf(DownloadErrorCode.Network, DownloadErrorCode.Timeout, DownloadErrorCode.HttpStatus)
    }
}

/** Splits a file into equal parts, but not into more than are worth a connection. */
internal fun planSegments(totalBytes: Long?, connections: Int, minSegmentBytes: Long): List<Segment> {
    if (totalBytes == null) return listOf(Segment(0, null))
    val count = (totalBytes / minSegmentBytes).coerceIn(1, connections.toLong())
    val size = totalBytes / count
    return (0..<count).map { index -> Segment(index * size, if (index == count - 1) totalBytes else (index + 1) * size) }
}
