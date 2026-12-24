package com.couli.app.trade

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * 同一个键并发时只做一次、结果大家共用。工作跑在 [scope] 里而不是第一个调用方里，所以谁取消都只是自己不等了；一个等的人都没有才取消工作。
 * 做完（成功或失败）就不再登记，下一次重新做——这里不缓存结果。
 */
internal class SingleFlight<K : Any, V>(
    private val scope: CoroutineScope,
) {
    private class Flight<V>(
        val work: Deferred<V>,
    ) {
        var waiters = 0
    }

    private val flights = HashMap<K, Flight<V>>()

    suspend fun run(
        key: K,
        work: suspend () -> V,
    ): V {
        val flight = join(key, work)
        try {
            return flight.work.await()
        } finally {
            leave(key, flight)
        }
    }

    private fun join(
        key: K,
        work: suspend () -> V,
    ): Flight<V> =
        synchronized(flights) {
            val flight = flights[key] ?: start(key, work)
            flight.waiters++
            flight
        }

    private fun start(
        key: K,
        work: suspend () -> V,
    ): Flight<V> {
        val flight = Flight(scope.async(start = CoroutineStart.LAZY) { work() })
        flights[key] = flight
        // 比任何等待者都先登记，所以等待者拿到失败时它已经不在表里，马上重试就是新的一次
        flight.work.invokeOnCompletion { forget(key, flight) }
        return flight
    }

    private fun leave(
        key: K,
        flight: Flight<V>,
    ) {
        val abandoned =
            synchronized(flights) {
                flight.waiters--
                (flight.waiters == 0).also { if (it) forget(key, flight) }
            }
        if (abandoned) flight.work.cancel()
    }

    private fun forget(
        key: K,
        flight: Flight<V>,
    ) {
        synchronized(flights) { if (flights[key] === flight) flights.remove(key) }
    }
}
