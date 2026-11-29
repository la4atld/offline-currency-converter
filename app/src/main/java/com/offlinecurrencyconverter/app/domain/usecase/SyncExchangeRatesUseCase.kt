package com.offlinecurrencyconverter.app.domain.usecase

import com.offlinecurrencyconverter.app.data.PairQuotes
import com.offlinecurrencyconverter.app.domain.repository.ExchangeRateRepository
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

@Singleton
class SyncExchangeRatesUseCase @Inject constructor(
    private val exchangeRateRepository: ExchangeRateRepository
) {
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = mutableMapOf<String, Deferred<Result<Unit>?>>()

    /** A null interval means an explicit refresh, including in Manual Only mode. */
    suspend fun refresh(store: PairQuotes, symbol: String, interval: Long? = null): Result<Unit> {
        val twelve = store.usesTwelve()
        if (interval == 0L || (twelve && symbol.substringBefore('/') == symbol.substringAfter('/'))) {
            return Result.success(Unit)
        }
        val key = if (twelve) symbol else BASE_CURRENCY
        while (true) {
            val request = synchronized(pending) {
                pending[key]?.takeUnless { it.isCompleted } ?: scope.async(start = CoroutineStart.LAZY) {
                    fetch(store, symbol, twelve, interval)
                }.also { task ->
                    pending[key] = task
                    task.invokeOnCompletion { synchronized(pending) { pending.remove(key, task) } }
                }
            }
            val result = request.await()
            if (result != null) return result
            if (interval != null) return Result.success(Unit)
            // An explicit request joined a scheduled cache check that skipped the fetch.
        }
    }

    private suspend fun fetch(store: PairQuotes, symbol: String, twelve: Boolean, interval: Long?): Result<Unit>? {
        val result = try {
            if (twelve) {
                val quote = store.resolve(symbol, true, interval ?: 0L, force = interval == null)
                when {
                    quote == null || quote.failed -> Result.failure(IOException("Quote refresh failed. Saved rates are still available."))
                    quote.cached -> return null
                    else -> Result.success(Unit)
                }
            } else {
                if (interval != null && !isCacheStale(exchangeRateRepository.getLastUpdateTime(), interval)) return null
                exchangeRateRepository.fetchLatestRates(BASE_CURRENCY, emptyList()).also {
                    store.markFrankResult(it.isSuccess)
                }
            }
        } catch (error: IOException) {
            Result.failure(error)
        }
        revision.update { it + 1 }
        return result
    }

    companion object {
        const val BASE_CURRENCY = "EUR"

        fun isCacheStale(lastUpdated: Long?, maxAgeMillis: Long): Boolean {
            if (lastUpdated == null) return true
            val elapsed = maxOf(0L, System.currentTimeMillis() - lastUpdated)
            return elapsed >= maxAgeMillis
        }
    }
}
