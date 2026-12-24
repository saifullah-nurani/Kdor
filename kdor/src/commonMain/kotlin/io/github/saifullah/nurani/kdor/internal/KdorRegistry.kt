package io.github.saifullah.nurani.kdor.internal

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * All instances that exist. Two with the same name would write to the same files. The system also calls us with nothing
 * but a name, for example when the user taps a button in a notification.
 */
internal object KdorRegistry {
    private val instances = MutableStateFlow(emptyMap<String, DefaultKdor>())

    val isEmpty: Boolean get() = instances.value.isEmpty()

    /** Whether one of them does not know yet what is left to do from the last time. */
    val isLoading: Boolean get() = instances.value.values.any { !it.isReady }

    fun find(name: String): DefaultKdor? = instances.value[name]?.takeUnless { it.isClosed }

    /** @return the instance with this name that is about to end, or null */
    fun add(kdor: DefaultKdor): DefaultKdor? {
        while (true) {
            val current = instances.value
            val previous = current[kdor.name]
            check(previous == null || previous.isClosed) {
                "There is a Kdor with the name \"${kdor.name}\" already. Keep one for the whole app, close() it before you " +
                    "create another one, or give this one another name"
            }
            if (instances.compareAndSet(current, current + (kdor.name to kdor))) return previous
        }
    }

    fun remove(kdor: DefaultKdor) {
        instances.update { if (it[kdor.name] === kdor) it - kdor.name else it }
    }
}
