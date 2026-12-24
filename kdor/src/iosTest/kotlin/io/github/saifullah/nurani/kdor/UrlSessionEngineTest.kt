package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.testkit.EngineContractTest

class UrlSessionEngineTest : EngineContractTest() {
    override fun createEngine() = UrlSessionEngine()
}
