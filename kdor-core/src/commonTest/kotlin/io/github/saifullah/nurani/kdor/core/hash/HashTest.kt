package io.github.saifullah.nurani.kdor.core.hash

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class HashTest {

    @Test
    fun calculatesKnownHashes() {
        val abc = "abc".encodeToByteArray()
        assertEquals("900150983cd24fb0d6963f7d28e17f72", abc.hash(HashAlgorithm.MD5))
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", abc.hash(HashAlgorithm.SHA1))
        assertEquals("23097d223405d8228642a477bda255b32aadbce4bda0b3f7e36c9da7", abc.hash(HashAlgorithm.SHA224))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", abc.hash())
        assertEquals(
            "cb00753f45a35e8bb5a03d699ac65007272c32ab0eded1631a8b605a43ff5bed8086072ba1e7cc2358baeca134c825a7",
            abc.hash(HashAlgorithm.SHA384),
        )
        assertEquals(
            "ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a2192992a274fc1a836ba3c23a3feebbd" +
                "454d4423643ce80e2a9ac94fa54ca49f",
            abc.hash(HashAlgorithm.SHA512),
        )
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", ByteArray(0).hash())
    }

    @Test
    fun takesDataInPieces() {
        val bytes = ByteArray(100_000) { (it * 31).toByte() }
        for (algorithm in HashAlgorithm.entries) {
            val calculator = HashCalculator(algorithm)
            var position = 0
            var size = 0
            while (position < bytes.size) {
                val count = minOf(size++, bytes.size - position)
                calculator.update(bytes, position, count)
                position += count
            }
            val hash = calculator.digest()
            assertEquals(bytes.hash(algorithm), hash, algorithm.name)
            assertEquals(algorithm.hexLength, hash.length, algorithm.name)
        }
    }

    @Test
    fun findsAlgorithmByLength() {
        for (algorithm in HashAlgorithm.entries) {
            assertEquals(algorithm, Checksum.of("a".repeat(algorithm.hexLength)).algorithm)
        }
        assertEquals("900150983cd24fb0d6963f7d28e17f72", Checksum.of(" 900150983CD24FB0D6963F7D28E17F72\n").value)
    }

    @Test
    fun refusesWrongHashes() {
        assertFailsWith<IllegalArgumentException> { Checksum.of("abc") }
        assertFailsWith<IllegalArgumentException> { Checksum.md5("a".repeat(31)) }
        assertFailsWith<IllegalArgumentException> { Checksum.sha256("x".repeat(64)) }
    }
}
