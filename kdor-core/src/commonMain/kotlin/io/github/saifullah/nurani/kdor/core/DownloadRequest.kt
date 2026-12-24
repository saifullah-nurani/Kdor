package io.github.saifullah.nurani.kdor.core

import io.github.saifullah.nurani.kdor.core.hash.Checksum
import io.github.saifullah.nurani.kdor.core.http.HttpHeader
import io.github.saifullah.nurani.kdor.core.http.HttpHeaders
import io.github.saifullah.nurani.kdor.core.http.HttpMethod
import io.github.saifullah.nurani.kdor.core.http.requireValid
import io.github.saifullah.nurani.kdor.core.http.withoutQuery

/** Describes what to download. Only the address is needed. */
public fun DownloadRequest(url: String, configure: DownloadRequest.Builder.() -> Unit = {}): DownloadRequest =
    DownloadRequest.Builder(url).apply(configure).build()

/**
 * What to download, and how. Make one with the function of the same name:
 *
 * ```kotlin
 * DownloadRequest("https://example.com/report.pdf") {
 *     fileName = "Report.pdf"
 *     destination = Destination.PublicDownloads("Reports")
 *     header("Authorization", "Bearer $token")
 * }
 * ```
 */
public class DownloadRequest private constructor(builder: Builder) {

    public val url: String = builder.url.trim()

    /** See [Builder.id]. */
    public val id: String? = builder.id

    /** See [Builder.fileName]. */
    public val fileName: String? = builder.fileName?.takeIf { it.isNotBlank() }

    /** See [Builder.destination]. */
    public val destination: Destination = builder.destination

    /** See [Builder.ifFileExists]. */
    public val ifFileExists: FileConflict = builder.ifFileExists

    public val method: HttpMethod = builder.method
    public val headers: HttpHeaders = builder.headers.build()
    public val body: ByteArray? = builder.body

    /** See [Builder.connections]. */
    public val connections: Int? = builder.connections

    /** See [Builder.priority]. */
    public val priority: DownloadPriority = builder.priority

    /** See [Builder.network]. */
    public val network: NetworkRequirement? = builder.network

    /** See [Builder.checksum]. */
    public val checksum: Checksum? = builder.checksum

    /** See [Builder.title]. */
    public val title: String? = builder.title

    /** See [Builder.tag]. */
    public val tag: String? = builder.tag

    /** See [Builder.metadata]. */
    public val metadata: Map<String, String> = builder.metadata.toMap()

    /** See [Builder.showNotification]. */
    public val showNotification: Boolean = builder.showNotification

    init {
        require(url.isNotEmpty()) { "A download needs an address" }
        require(id == null || id.isNotBlank()) { "The id must not be blank" }
        require(connections == null || connections >= 1) { "A download needs at least one connection" }
        require(body == null || method == HttpMethod.POST) { "Only a request with HttpMethod.POST can have a body" }
        require(HttpHeader.RANGE !in headers && HttpHeader.IF_RANGE !in headers) {
            "Kdor sets the headers Range and If-Range itself, to continue and to split downloads"
        }
        headers.requireValid()
    }

    public fun newBuilder(): Builder = Builder(url).also {
        it.id = id
        it.fileName = fileName
        it.destination = destination
        it.ifFileExists = ifFileExists
        it.method = method
        it.headers = headers.newBuilder()
        it.body = body
        it.connections = connections
        it.priority = priority
        it.network = network
        it.checksum = checksum
        it.title = title
        it.tag = tag
        it.metadata += metadata
        it.showNotification = showNotification
    }

    override fun toString(): String = "DownloadRequest(${url.withoutQuery()})"

    @KdorDsl
    public class Builder(public var url: String) {
        /**
         * Your own name for this download, for example the id of an episode. Adding a request with an id that Kdor
         * knows continues that download with the new address and headers, instead of starting a second one. If it is
         * complete and its file still exists, nothing is downloaded. Without an id, every request is a new download.
         */
        public var id: String? = null

        /** Without this, the name comes from the server or from the address. */
        public var fileName: String? = null
        public var destination: Destination = Destination.AppFolder()
        public var ifFileExists: FileConflict = FileConflict.Rename

        /** Downloads with [HttpMethod.POST] cannot be split, and after an interruption they start from the beginning. */
        public var method: HttpMethod = HttpMethod.GET

        /** The body for [HttpMethod.POST]. */
        public var body: ByteArray? = null

        /** Into how many parts the file is split, if the server allows it. Without this, the setting of Kdor counts. */
        public var connections: Int? = null

        /** Decides which waiting download is next. It does not interrupt running ones. */
        public var priority: DownloadPriority = DownloadPriority.Normal

        /** Without this, the setting of Kdor counts. */
        public var network: NetworkRequirement? = null

        /** Checked after the download. */
        public var checksum: Checksum? = null

        /** For the notification. Without this, it shows the file name. */
        public var title: String? = null

        /** Puts downloads into a group, for example to pause them together. */
        public var tag: String? = null

        /** Your own data. Kdor saves it and gives it back in [Download.request]. */
        public val metadata: MutableMap<String, String> = mutableMapOf()

        public var showNotification: Boolean = true

        internal var headers = HttpHeaders.Builder()

        /**
         * Sets a header. Kdor saves it together with the download, so that the download continues after a restart.
         * For tokens that expire, use a [DownloadInterceptor] instead.
         */
        public fun header(name: String, value: String): Builder = apply { headers.set(name, value) }

        public fun headers(values: Map<String, String>): Builder = apply { values.forEach { (name, value) -> header(name, value) } }

        /**
         * @throws IllegalArgumentException when something does not fit together
         */
        public fun build(): DownloadRequest = DownloadRequest(this)
    }
}

public enum class DownloadPriority { Low, Normal, High }

public enum class NetworkRequirement {
    Any,

    /** Wi-Fi, cable or another network without a data limit. */
    Unmetered,
}
