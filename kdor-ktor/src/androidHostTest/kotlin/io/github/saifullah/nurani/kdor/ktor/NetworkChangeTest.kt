package io.github.saifullah.nurani.kdor.ktor

import io.github.saifullah.nurani.kdor.testkit.EngineContractTest
import io.github.saifullah.nurani.kdor.testkit.ServedFile
import io.github.saifullah.nurani.kdor.testkit.serve
import io.github.saifullah.nurani.kdor.testkit.testBytes
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import okhttp3.ConnectionPool
import kotlin.test.Test
import kotlin.test.assertTrue

/** The client from the documentation of [KtorEngine]. */
class NetworkChangeTest : EngineContractTest() {
    override fun createEngine() = KtorEngine {
        HttpClient(OkHttp) {
            engine { config { connectionPool(ConnectionPool()) } }
        }
    }

    @Test
    fun opensNewConnectionAfterNetworkChange() {
        val changingEngine = createEngine()
        test({ engine = changingEngine }) {
            val url = server.serve("/a.bin", ServedFile(testBytes(10)))
            repeat(3) { kdor.enqueue(url).await() }
            val old = server.requests.map { it.connection }
            repeat(2) {
                changingEngine.networkChanged()
                kdor.enqueue(url).await()
            }
            assertTrue(server.requests.takeLast(2).none { it.connection in old }, server.requests.toString())
        }
    }
}
