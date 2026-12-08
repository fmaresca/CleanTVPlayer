package com.frank.cleantvplayer.dvr

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

internal class TunerGate(
    private val maxTunersProvider: () -> Int
) {
    private val mutex = Mutex()
    private var runningTuners = 0
    private val waiters = ArrayDeque<CompletableDeferred<Unit>>()

    suspend fun acquire(cancelToken: AtomicBoolean): Boolean {
        while (!cancelToken.get()) {
            var waiter: CompletableDeferred<Unit>? = null
            val acquired = mutex.withLock {
                val maxTuners = maxTunersProvider().coerceIn(1, 2)
                if (runningTuners < maxTuners) {
                    runningTuners++
                    true
                } else {
                    val def = CompletableDeferred<Unit>()
                    waiters.addLast(def)
                    waiter = def
                    false
                }
            }
            if (acquired) return true
            val w = waiter!!
            try {
                w.await()
                if (cancelToken.get()) {
                    withContext(NonCancellable) { release() }
                    return false
                }
                return true
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    val removed = mutex.withLock { waiters.remove(w) }
                    if (!removed && w.isCompleted && !w.isCancelled) {
                        release()
                    }
                }
                throw e
            }
        }
        return false
    }

    suspend fun release() {
        mutex.withLock {
            if (runningTuners > 0) runningTuners--
            val maxTuners = maxTunersProvider().coerceIn(1, 2)
            while (runningTuners < maxTuners && waiters.isNotEmpty()) {
                val next = waiters.removeFirst()
                if (next.isActive && next.complete(Unit)) {
                    runningTuners++
                }
            }
        }
    }

    suspend fun snapshotState(): Pair<Int, Int> = mutex.withLock {
        runningTuners to waiters.size
    }
}
