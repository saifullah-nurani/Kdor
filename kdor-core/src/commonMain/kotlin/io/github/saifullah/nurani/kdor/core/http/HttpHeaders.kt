package io.github.saifullah.nurani.kdor.core.http

import io.github.saifullah.nurani.kdor.core.KdorDsl

/**
 * HTTP headers. Upper and lower case do not matter in names, and a name can have several values.
 *
 * An instance never changes. [with], [without], [plus] and [newBuilder] make changed copies.
 */
public class HttpHeaders private constructor(private val entries: List<HttpHeader>) : Iterable<HttpHeader> {

    public val size: Int get() = entries.size

    public fun isEmpty(): Boolean = entries.isEmpty()

    /** The first value of [name], or null. */
    public operator fun get(name: String): String? = entries.firstOrNull { it.name.equals(name, ignoreCase = true) }?.value

    public fun getAll(name: String): List<String> = entries.filter { it.name.equals(name, ignoreCase = true) }.map { it.value }

    public operator fun contains(name: String): Boolean = entries.any { it.name.equals(name, ignoreCase = true) }

    override fun iterator(): Iterator<HttpHeader> = entries.iterator()

    /** For clients that take a map. Several values of a name become one text with commas, which means the same in HTTP. */
    public fun toMap(): Map<String, String> = entries.groupBy { it.name.lowercase() }.values
        .associate { same -> same.first().name to same.joinToString(", ") { it.value } }

    /** A copy in which [name] has only this [value]. */
    public fun with(name: String, value: String): HttpHeaders = newBuilder().set(name, value).build()

    /** A copy without [name]. */
    public fun without(name: String): HttpHeaders = newBuilder().remove(name).build()

    /** A copy with the headers of both. Where both have a name, [other] wins. */
    public operator fun plus(other: HttpHeaders): HttpHeaders {
        if (other.isEmpty()) return this
        if (isEmpty()) return other
        return HttpHeaders(entries.filterNot { it.name in other } + other.entries)
    }

    public fun newBuilder(): Builder = Builder().also { builder -> entries.forEach { builder.add(it.name, it.value) } }

    override fun equals(other: Any?): Boolean = other is HttpHeaders && comparable() == other.comparable()

    override fun hashCode(): Int = comparable().hashCode()

    private fun comparable() = entries.map { it.name.lowercase() to it.value }

    /** Leaves out passwords, tokens and cookies, because this text often ends up in a log. */
    override fun toString(): String = entries.joinToString(prefix = "[", postfix = "]") { (name, value) ->
        if (SECRET.any { it.equals(name, ignoreCase = true) }) "$name: (hidden)" else "$name: $value"
    }

    @KdorDsl
    public class Builder {
        private val entries = mutableListOf<HttpHeader>()

        /** Adds a value and keeps those that [name] already has. */
        public fun add(name: String, value: String): Builder = apply { entries += HttpHeader(name, value) }

        /** Replaces all values of [name]. */
        public fun set(name: String, value: String): Builder = remove(name).add(name, value)

        public fun remove(name: String): Builder = apply { entries.removeAll { it.name.equals(name, ignoreCase = true) } }

        public fun build(): HttpHeaders = if (entries.isEmpty()) Empty else HttpHeaders(entries.toList())
    }

    public companion object {
        private val SECRET = listOf(
            HttpHeader.AUTHORIZATION, HttpHeader.PROXY_AUTHORIZATION, HttpHeader.COOKIE, HttpHeader.SET_COOKIE,
        )

        public val Empty: HttpHeaders = HttpHeaders(emptyList())

        public fun of(vararg headers: Pair<String, String>): HttpHeaders = of(headers.toMap())

        public fun of(headers: Map<String, String>): HttpHeaders =
            Builder().also { builder -> headers.forEach { (name, value) -> builder.add(name, value) } }.build()
    }
}
