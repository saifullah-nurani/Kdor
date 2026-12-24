package io.github.saifullah.nurani.kdor.core

/**
 * Asks the system to let the app run while there is something to download. Without it, the system stops the app soon
 * after the user has left it.
 *
 * The functions are called in the background, one after the other.
 */
public interface BackgroundExecution {

    /** Called once, before the other functions. */
    public fun attach(controller: DownloadController) {}

    /**
     * There is something to do.
     *
     * @param active All downloads that run or wait. Called again when this changes, but not for progress.
     * @param network The network that is enough for at least one of them.
     */
    public fun start(active: List<Download>, network: NetworkRequirement)

    /** Nothing is left to do. */
    public fun stop()

    public fun close(): Unit = stop()

    public companion object {
        /** Downloads only while the app is open. */
        public val None: BackgroundExecution = object : BackgroundExecution {
            override fun start(active: List<Download>, network: NetworkRequirement) = Unit
            override fun stop() = Unit
        }
    }
}
