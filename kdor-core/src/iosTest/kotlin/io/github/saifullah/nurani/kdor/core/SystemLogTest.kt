package io.github.saifullah.nurani.kdor.core

import kotlin.test.Test

class SystemLogTest {

    // A mistake here does not throw, it ends the whole app.
    @Test
    fun writesAnyText() {
        KdorLogger.System.info("50 % of %@, %s, %d and %n")
        KdorLogger.System.warning("Zu groß für 📱 100%", IllegalStateException("because of %@"))
    }
}
