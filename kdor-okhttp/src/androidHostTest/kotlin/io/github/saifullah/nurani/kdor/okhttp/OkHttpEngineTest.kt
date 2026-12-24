package io.github.saifullah.nurani.kdor.okhttp

import io.github.saifullah.nurani.kdor.testkit.EngineContractTest
import io.github.saifullah.nurani.kdor.testkit.ServedFile
import io.github.saifullah.nurani.kdor.testkit.serve
import io.github.saifullah.nurani.kdor.testkit.testBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OkHttpEngineTest : EngineContractTest() {
    override fun createEngine() = OkHttpEngine()

    @Test
    fun opensNewConnectionAfterNetworkChange() {
        val changingEngine = createEngine()
        test({ engine = changingEngine }) {
            val url = server.serve("/a.bin", ServedFile(testBytes(10)))
            repeat(3) { kdor.enqueue(url).await() }
            assertEquals(1, server.requests.map { it.connection }.distinct().size)
            val old = server.requests.map { it.connection }
            repeat(2) {
                changingEngine.networkChanged()
                kdor.enqueue(url).await()
            }
            assertTrue(server.requests.takeLast(2).none { it.connection in old }, server.requests.toString())
        }
    }
}
