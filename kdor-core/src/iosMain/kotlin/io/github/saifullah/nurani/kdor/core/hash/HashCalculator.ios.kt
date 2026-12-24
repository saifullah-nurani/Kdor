@file:OptIn(ExperimentalForeignApi::class)

package io.github.saifullah.nurani.kdor.core.hash

import kotlinx.cinterop.CPointed
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_MD5_CTX
import platform.CoreCrypto.CC_MD5_Final
import platform.CoreCrypto.CC_MD5_Init
import platform.CoreCrypto.CC_MD5_Update
import platform.CoreCrypto.CC_SHA1_CTX
import platform.CoreCrypto.CC_SHA1_Final
import platform.CoreCrypto.CC_SHA1_Init
import platform.CoreCrypto.CC_SHA1_Update
import platform.CoreCrypto.CC_SHA224_Final
import platform.CoreCrypto.CC_SHA224_Init
import platform.CoreCrypto.CC_SHA224_Update
import platform.CoreCrypto.CC_SHA256_CTX
import platform.CoreCrypto.CC_SHA256_Final
import platform.CoreCrypto.CC_SHA256_Init
import platform.CoreCrypto.CC_SHA256_Update
import platform.CoreCrypto.CC_SHA384_Final
import platform.CoreCrypto.CC_SHA384_Init
import platform.CoreCrypto.CC_SHA384_Update
import platform.CoreCrypto.CC_SHA512_CTX
import platform.CoreCrypto.CC_SHA512_Final
import platform.CoreCrypto.CC_SHA512_Init
import platform.CoreCrypto.CC_SHA512_Update

public actual class HashCalculator actual constructor(private val algorithm: HashAlgorithm) {

    // The state is plain data without pointers. In a Kotlin array it needs no cleaning up.
    private val state = ByteArray(
        when (algorithm) {
            HashAlgorithm.MD5 -> sizeOf<CC_MD5_CTX>()
            HashAlgorithm.SHA1 -> sizeOf<CC_SHA1_CTX>()
            HashAlgorithm.SHA224, HashAlgorithm.SHA256 -> sizeOf<CC_SHA256_CTX>()
            HashAlgorithm.SHA384, HashAlgorithm.SHA512 -> sizeOf<CC_SHA512_CTX>()
        }.toInt(),
    )

    init {
        useState { state ->
            when (algorithm) {
                HashAlgorithm.MD5 -> CC_MD5_Init(state.reinterpret())
                HashAlgorithm.SHA1 -> CC_SHA1_Init(state.reinterpret())
                HashAlgorithm.SHA224 -> CC_SHA224_Init(state.reinterpret())
                HashAlgorithm.SHA256 -> CC_SHA256_Init(state.reinterpret())
                HashAlgorithm.SHA384 -> CC_SHA384_Init(state.reinterpret())
                HashAlgorithm.SHA512 -> CC_SHA512_Init(state.reinterpret())
            }
        }
    }

    public actual fun update(bytes: ByteArray, offset: Int, length: Int) {
        if (length == 0) return
        require(offset >= 0 && length > 0 && offset + length <= bytes.size) { "Outside of the array" }
        useState { state ->
            bytes.usePinned { pinned ->
                val data = pinned.addressOf(offset)
                when (algorithm) {
                    HashAlgorithm.MD5 -> CC_MD5_Update(state.reinterpret(), data, length.convert())
                    HashAlgorithm.SHA1 -> CC_SHA1_Update(state.reinterpret(), data, length.convert())
                    HashAlgorithm.SHA224 -> CC_SHA224_Update(state.reinterpret(), data, length.convert())
                    HashAlgorithm.SHA256 -> CC_SHA256_Update(state.reinterpret(), data, length.convert())
                    HashAlgorithm.SHA384 -> CC_SHA384_Update(state.reinterpret(), data, length.convert())
                    HashAlgorithm.SHA512 -> CC_SHA512_Update(state.reinterpret(), data, length.convert())
                }
            }
        }
    }

    @OptIn(ExperimentalStdlibApi::class)
    public actual fun digest(): String {
        val result = ByteArray(algorithm.hexLength / 2)
        useState { state ->
            result.usePinned { pinned ->
                val hash: CPointer<UByteVar> = pinned.addressOf(0).reinterpret()
                when (algorithm) {
                    HashAlgorithm.MD5 -> CC_MD5_Final(hash, state.reinterpret())
                    HashAlgorithm.SHA1 -> CC_SHA1_Final(hash, state.reinterpret())
                    HashAlgorithm.SHA224 -> CC_SHA224_Final(hash, state.reinterpret())
                    HashAlgorithm.SHA256 -> CC_SHA256_Final(hash, state.reinterpret())
                    HashAlgorithm.SHA384 -> CC_SHA384_Final(hash, state.reinterpret())
                    HashAlgorithm.SHA512 -> CC_SHA512_Final(hash, state.reinterpret())
                }
            }
        }
        return result.toHexString()
    }

    private inline fun <T> useState(block: (CPointer<out CPointed>) -> T): T = state.usePinned { block(it.addressOf(0)) }
}
