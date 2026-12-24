package io.github.saifullah.nurani.kdor.core.file

import io.github.saifullah.nurani.kdor.core.DownloadRequest
import io.github.saifullah.nurani.kdor.core.http.HttpHeader
import io.github.saifullah.nurani.kdor.core.http.ResponseHead
import io.github.saifullah.nurani.kdor.core.http.mimeType

/** Chooses the name of a file, after the server has answered. */
public fun interface FileNameResolver {
    public fun resolve(request: DownloadRequest, response: ResponseHead): String
}

/**
 * Takes the first name that there is:
 * 1. the one in the request
 * 2. the one that the server suggests in `Content-Disposition`
 * 3. the end of the address
 *
 * A name without an ending gets one that fits the type of the file. Characters that are not allowed in file names are
 * replaced.
 */
public open class DefaultFileNameResolver : FileNameResolver {

    override fun resolve(request: DownloadRequest, response: ResponseHead): String {
        request.fileName?.let { return cleanFileName(it) }
        val name = nameFromServer(response)
            ?: nameFromUrl(response.url, response.mimeType)
            ?: nameFromUrl(request.url, response.mimeType)
            ?: fallbackName(request)
        return cleanFileName(withExtension(name, response.mimeType))
    }

    /** The name when there is nothing better. */
    protected open fun fallbackName(request: DownloadRequest): String = "download"

    protected open fun nameFromServer(response: ResponseHead): String? =
        response.headers[HttpHeader.CONTENT_DISPOSITION]?.let(::parseContentDisposition)

    protected open fun nameFromUrl(url: String, mimeType: String?): String? {
        val path = url.substringBefore('#').substringBefore('?').substringAfter("://", "").substringAfter('/', "")
        val name = percentDecode(path.trimEnd('/').substringAfterLast('/')).takeIf { it.isNotBlank() } ?: return null
        // "download.php" is the program that sends the file and says nothing about the file itself.
        val isProgram = name.substringAfterLast('.', "").lowercase() in PROGRAMS
        return if (isProgram && MimeTypes.extension(mimeType) != null) name.substringBeforeLast('.') else name
    }

    private fun withExtension(name: String, mimeType: String?): String {
        val extension = MimeTypes.extension(mimeType)
        return if (extension == null || hasExtension(name)) name else "$name.$extension"
    }

    private fun hasExtension(name: String): Boolean {
        val end = name.substringAfterLast('.', "")
        // "Version 2.0 of the plan" has a dot, but no ending.
        return end.length in 1..10 && end.all { it.isLetterOrDigit() } && end.any { it.isLetter() } && !name.startsWith(".$end")
    }

    private companion object {
        val PROGRAMS = setOf("php", "asp", "aspx", "jsp", "cgi", "do", "action", "ashx")
    }
}

/** Reads the name from a Content-Disposition header, as in RFC 6266. */
internal fun parseContentDisposition(header: String): String? {
    val parameters = parseParameters(header)
    // filename* says how it is encoded, so it is better when both are there.
    val extended = parameters["filename*"]?.let { value ->
        val (charset, _, text) = value.split('\'', limit = 3).takeIf { it.size == 3 } ?: return@let null
        percentDecode(text, latin1 = charset.equals("ISO-8859-1", ignoreCase = true))
    }
    val name = extended ?: parameters["filename"]?.let { repairUtf8(it) }.let { if (it != null && '%' in it) percentDecode(it) else it }
    // Some servers send a whole path.
    return name?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf { it.isNotBlank() }
}

/** The parameters after the first semicolon. Values can be in quotes, and quotes can contain semicolons. */
private fun parseParameters(header: String): Map<String, String> {
    val parameters = mutableMapOf<String, String>()
    var index = header.indexOf(';')
    while (index in header.indices) {
        val equals = header.indexOf('=', index)
        if (equals < 0) break
        val name = header.substring(index + 1, equals).trim(' ', ';', '\t').lowercase()
        var position = equals + 1
        while (position < header.length && header[position] == ' ') position++
        val value = StringBuilder()
        if (position < header.length && header[position] == '"') {
            position++
            while (position < header.length && header[position] != '"') {
                // A backslash protects a quote. Before other characters it belongs to a Windows path.
                if (header[position] == '\\' && header.getOrNull(position + 1) in listOf('"', '\\')) position++
                value.append(header[position++])
            }
        } else {
            while (position < header.length && header[position] != ';') value.append(header[position++])
        }
        parameters.getOrPut(name) { value.toString().trim() }
        index = header.indexOf(';', position)
    }
    return parameters
}

/**
 * Many servers send names in UTF-8, although headers are Latin-1 by default. Then "é" arrives as "Ã©". If the characters
 * make sense as UTF-8 bytes, that is what they are.
 */
private fun repairUtf8(text: String): String {
    if (text.all { it.code < 0x80 } || text.any { it.code > 0xFF }) return text
    val bytes = ByteArray(text.length) { text[it].code.toByte() }
    return try {
        bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        text
    }
}

/** Decodes "%20" and the like. What is not valid stays as it is. */
internal fun percentDecode(text: String, latin1: Boolean = false): String {
    if ('%' !in text) return text
    val bytes = ArrayList<Byte>(text.length)
    var index = 0
    while (index < text.length) {
        val high = if (text[index] == '%') text.getOrNull(index + 1)?.digitToIntOrNull(16) else null
        val low = if (high != null) text.getOrNull(index + 2)?.digitToIntOrNull(16) else null
        if (high != null && low != null) {
            bytes += (high * 16 + low).toByte()
            index += 3
        } else {
            // Take surrogate pairs together, otherwise an emoji breaks.
            val length = if (text[index].isHighSurrogate() && index + 1 < text.length) 2 else 1
            text.substring(index, index + length).encodeToByteArray().forEach { bytes += it }
            index += length
        }
    }
    val array = bytes.toByteArray()
    if (latin1) return array.joinToString("") { (it.toInt() and 0xFF).toChar().toString() }
    return array.decodeToString()
}

/**
 * Makes a name that every file system accepts. A name from a server must never lead out of the folder, so there are no
 * slashes left either.
 */
public fun cleanFileName(name: String): String {
    val allowed = name.map { if (it in "/\\:*?\"<>|" || it.isISOControl() || it.category == CharCategory.FORMAT) '_' else it }
        .joinToString("")
        .trim()
        .trimEnd('.', ' ')
    if (allowed.isEmpty() || allowed.all { it == '.' || it == '_' }) return "download"
    val extension = allowed.substringAfterLast('.', "").takeIf { it.length in 1..20 }?.let { ".$it" }.orEmpty()
    // File systems allow 255 bytes. Leave room for " (12)" and for the ending of incomplete files.
    return shorten(allowed.removeSuffix(extension), MAX_NAME_BYTES - extension.encodeToByteArray().size) + extension
}

private fun shorten(text: String, maxBytes: Int): String {
    if (text.encodeToByteArray().size <= maxBytes) return text
    var size = 0
    var index = 0
    while (index < text.length) {
        val length = if (text[index].isHighSurrogate() && index + 1 < text.length) 2 else 1
        size += text.substring(index, index + length).encodeToByteArray().size
        if (size > maxBytes) break
        index += length
    }
    return text.substring(0, index).trimEnd()
}

private const val MAX_NAME_BYTES = 200
