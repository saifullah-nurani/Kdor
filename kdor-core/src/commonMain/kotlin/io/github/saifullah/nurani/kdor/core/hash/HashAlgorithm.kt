package io.github.saifullah.nurani.kdor.core.hash

/**
 * @property hexLength How many characters a hash of this kind has in hexadecimal form.
 */
public enum class HashAlgorithm(internal val javaName: String, public val hexLength: Int) {
    /** Finds damaged files. It does not protect against somebody who changes a file on purpose. */
    MD5("MD5", 32),

    /** Finds damaged files. It does not protect against somebody who changes a file on purpose. */
    SHA1("SHA-1", 40),
    SHA224("SHA-224", 56),

    /** The best choice if you can choose. */
    SHA256("SHA-256", 64),
    SHA384("SHA-384", 96),
    SHA512("SHA-512", 128),
}
