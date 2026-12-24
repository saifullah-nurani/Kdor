package io.github.saifullah.nurani.kdor.core.hash

/**
 * The hash that a file must have. Kdor compares it after the download, and a file that does not match fails with
 * [ChecksumMismatch][io.github.saifullah.nurani.kdor.core.DownloadErrorCode.ChecksumMismatch].
 *
 * @throws IllegalArgumentException when [value] is not a hash of this kind
 */
public class Checksum(public val algorithm: HashAlgorithm, value: String) {

    /** In lower case hexadecimal. */
    public val value: String = value.trim().lowercase()

    init {
        require(this.value.length == algorithm.hexLength && this.value.all { it in '0'..'9' || it in 'a'..'f' }) {
            "Not a ${algorithm.name} hash: \"$value\". It must have ${algorithm.hexLength} hexadecimal characters"
        }
    }

    override fun equals(other: Any?): Boolean = other is Checksum && algorithm == other.algorithm && value == other.value

    override fun hashCode(): Int = 31 * algorithm.hashCode() + value.hashCode()

    override fun toString(): String = "${algorithm.name}:$value"

    public companion object {
        public fun md5(value: String): Checksum = Checksum(HashAlgorithm.MD5, value)

        public fun sha256(value: String): Checksum = Checksum(HashAlgorithm.SHA256, value)

        /** Finds the algorithm by the length of [value]. */
        public fun of(value: String): Checksum {
            val length = value.trim().length
            val algorithm = HashAlgorithm.entries.firstOrNull { it.hexLength == length }
            requireNotNull(algorithm) { "No algorithm makes hashes with $length characters: \"$value\"" }
            return Checksum(algorithm, value)
        }
    }
}
