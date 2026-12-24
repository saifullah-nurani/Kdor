package io.github.saifullah.nurani.kdor.core

/** Gets a line of text about everything that Kdor does. By default nothing is logged. */
public fun interface KdorLogger {
    public fun log(level: LogLevel, message: String, cause: Throwable?)

    public enum class LogLevel { Info, Warning }

    public companion object {
        public val None: KdorLogger = KdorLogger { _, _, _ -> }

        /** Writes into the log of the system: Logcat on Android, the console of Xcode on iOS. */
        public val System: KdorLogger = KdorLogger { level, message, cause -> writeToSystemLog(level, message, cause) }
    }
}

public fun KdorLogger.info(message: String): Unit = log(KdorLogger.LogLevel.Info, message, null)

public fun KdorLogger.warning(message: String, cause: Throwable? = null): Unit = log(KdorLogger.LogLevel.Warning, message, cause)

internal expect fun writeToSystemLog(level: KdorLogger.LogLevel, message: String, cause: Throwable?)
