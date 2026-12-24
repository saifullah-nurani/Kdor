package io.github.saifullah.nurani.kdor.ktor

import io.github.saifullah.nurani.kdor.testkit.EngineContractTest

class KtorEngineTest : EngineContractTest() {
    override fun createEngine() = KtorEngine()
}
