package io.github.saifullah.nurani.kdor.core.hash

/** Calculates a hash piece by piece, so that a file of any size fits in memory. */
public expect class HashCalculator(algorithm: HashAlgorithm) {
    /** Adds [length] bytes of [bytes], beginning at [offset]. */
    public fun update(bytes: ByteArray, offset: Int, length: Int)

    /** The hash of everything that was added, in lower case hexadecimal. The calculator cannot be used after that. */
    public fun digest(): String
}

/** The hash of these bytes in lower case hexadecimal. */
public fun ByteArray.hash(algorithm: HashAlgorithm = HashAlgorithm.SHA256): String {
    val calculator = HashCalculator(algorithm)
    calculator.update(this, 0, size)
    return calculator.digest()
}
