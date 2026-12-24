package io.github.saifullah.nurani.kdor

import io.github.saifullah.nurani.kdor.core.engine.DownloadEngine

internal actual fun defaultEngine(): DownloadEngine = HttpUrlConnectionEngine()
