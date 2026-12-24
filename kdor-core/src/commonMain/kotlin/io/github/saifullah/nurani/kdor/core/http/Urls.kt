package io.github.saifullah.nurani.kdor.core.http

/**
 * Encodes the characters that are not allowed in an address, for example a space or "ü". What is encoded already stays
 * as it is, and so does the name of the server.
 */
public fun encodeUrl(url: String): String {
    val server = url.indexOf("://")
    val start = if (server < 0) 0 else url.indexOfAny(charArrayOf('/', '?', '#'), server + 3)
    if (start < 0) return url

    val bytes = url.substring(start).encodeToByteArray()
    return buildString(url.length) {
        append(url, 0, start)
        bytes.forEachIndexed { index, byte ->
            val char = (byte.toInt() and 0xFF).toChar()
            val isEscape = char == '%' && bytes.isHexDigit(index + 1) && bytes.isHexDigit(index + 2)
            if (isEscape || char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-._~:/?#@!$&'()*+,;=") {
                append(char)
            } else {
                append('%').append(HEX[char.code shr 4]).append(HEX[char.code and 0xF])
            }
        }
    }
}

private const val HEX = "0123456789ABCDEF"

private fun ByteArray.isHexDigit(index: Int) = getOrNull(index)?.toInt()?.toChar()?.digitToIntOrNull(16) != null
