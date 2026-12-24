package io.github.saifullah.nurani.kdor.core.hash

import java.security.MessageDigest

public actual class HashCalculator actual constructor(algorithm: HashAlgorithm) {
    private val digest = MessageDigest.getInstance(algorithm.javaName)

    public actual fun update(bytes: ByteArray, offset: Int, length: Int) {
        digest.update(bytes, offset, length)
    }

    @OptIn(ExperimentalStdlibApi::class)
    public actual fun digest(): String = digest.digest().toHexString()
}
