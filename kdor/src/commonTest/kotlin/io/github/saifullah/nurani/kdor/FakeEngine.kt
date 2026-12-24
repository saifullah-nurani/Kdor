package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.engine.DownloadEngine
import io.github.saifullah.nurani.kdor.core.engine.DownloadJob
import io.github.saifullah.nurani.kdor.core.engine.Segment
import io.github.saifullah.nurani.kdor.core.engine.httpRequest
import io.github.saifullah.nurani.kdor.core.http.HttpHeaders
import io.github.saifullah.nurani.kdor.core.http.HttpRequest
import io.github.saifullah.nurani.kdor.core.http.ResponseHead
import kotlinx.coroutines.CompletableDeferred

/** An engine without a network. A run writes [firstBytes], and then it waits for the test to say how it goes on. */
class FakeEngine(override val runsOutsideApp: Boolean = false) : DownloadEngine {

    override val name = "Fake"

    /** The ids of the downloads, in the order in which they were started. */
    val runs = mutableListOf<String>()

    /** How much each run found when it started. */
    val starts = mutableListOf<Long>()
    val requests = mutableListOf<HttpRequest>()
    val discarded = mutableListOf<String>()
    var networkChanges = 0
    var isClosed = false

    var headers = HttpHeaders.Empty
    var totalBytes: Long? = CONTENT.size.toLong()

    /** How far a run gets before it waits. */
    var firstBytes: (run: Int) -> Int = { 40 }
    var acceptsRanges = true

    /** Called in the end of a run, whatever its result is. */
    var onEnd: suspend () -> Unit = {}

    private val results = mutableMapOf<String, CompletableDeferred<Throwable?>>()

    private val receivers = mutableMapOf<String, (Int) -> Unit>()

    /** Lets a running download get everything until [end]. */
    fun receive(id: String, end: Int) = receivers.getValue(id)(end)

    fun finish(id: String) = results.getValue(id).complete(null)

    fun fail(id: String, error: Throwable) = results.getValue(id).complete(error)

    override suspend fun download(job: DownloadJob) {
        val id = job.download.id
        runs += id
        starts += job.state.downloadedBytes
        val result = CompletableDeferred<Throwable?>().also { results[id] = it }
        val run = runs.count { it == id }
        try {
            requests += job.prepare(job.httpRequest())
            val response = Response(headers, job.download.url)
            job.inspect(response)
            if (!acceptsRanges && job.state.segments.isNotEmpty()) job.startOver()
            if (job.state.segments.isEmpty()) {
                job.begin(response, totalBytes)
                job.state.acceptsRanges = acceptsRanges
                job.state.segments = listOf(Segment(0, totalBytes))
            }
            job.openFile().use { file ->
                val segment = job.state.segments.single()
                fun writeUntil(end: Int) {
                    val count = end - segment.position.toInt()
                    if (count <= 0) return
                    file.write(segment.position, CONTENT, segment.position.toInt(), count)
                    segment.downloadedBytes += count
                }
                receivers[id] = ::writeUntil
                writeUntil(firstBytes(run))
                result.await()?.let { throw it }
                writeUntil(CONTENT.size)
                segment.end = segment.position
            }
        } finally {
            onEnd()
        }
    }

    override suspend fun discard(id: String) {
        discarded += id
    }

    override fun networkChanged() {
        networkChanges++
    }

    override fun close() {
        isClosed = true
    }

    private class Response(override val headers: HttpHeaders, override val url: String) : ResponseHead {
        override val status = 200
    }

    companion object {
        val CONTENT = ByteArray(100) { it.toByte() }
    }
}
