package app.mybooks.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.retryWhen

/** Failed readers wait for an explicit successful recovery check, preserving the last good value. */
class LibraryReadRecovery {
    private val failed = MutableStateFlow(false)
    val failure = failed.asStateFlow()
    private val generation = MutableStateFlow(0L)

    fun checked() {
        failed.value = false
        generation.value += 1
    }

    fun <T> protect(source: Flow<T>): Flow<T> = source.retryWhen { error, _ ->
        if (error is CancellationException) throw error
        if (error !is Exception) throw error
        val attempt = generation.value
        failed.value = true
        generation.first { it != attempt }
        true
    }
}
