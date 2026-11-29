package com.offlinecurrencyconverter.app.worker

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.first
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.offlinecurrencyconverter.app.domain.model.isRetryable
import com.offlinecurrencyconverter.app.domain.usecase.SyncHistoricalRatesUseCase
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

@HiltWorker
class SyncHistoricalRatesWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val preferences: com.offlinecurrencyconverter.app.data.PreferencesManager,
    private val syncHistoricalRatesUseCase: SyncHistoricalRatesUseCase
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val hours = preferences.syncInterval.first()
        if (hours <= 0 || !preferences.historicalRatesChart.first()) return Result.success()
        val quotes = com.offlinecurrencyconverter.app.data.PairQuotes(applicationContext.noBackupFilesDir)
        if (quotes.usesTwelve()) {
            val source = preferences.sourceCurrency.first() ?: "USD"
            val target = preferences.targetCurrency.first() ?: "EUR"
            if (source == target) return Result.success()
            val history = quotes.history("$source/$target", true, hours * 3_600_000)
            return if (history.failed) Result.retry() else Result.success()
        }
        val result = syncHistoricalRatesUseCase()
        return result.fold(
            onSuccess = { Result.success() },
            onFailure = { error ->
                // Retry retryable errors indefinitely, but give other errors a
                // few extra attempts: a single rejected response (e.g. the
                // upstream feed briefly listing a currency we do not know yet)
                // would otherwise leave the app without history for good.
                if (error.isRetryable() || runAttemptCount < MAX_ATTEMPTS - 1) {
                    Result.retry()
                } else {
                    Log.w(TAG, "Historical sync failed permanently: ${error.message}")
                    Result.failure()
                }
            }
        )
    }

    companion object {
        const val WORK_NAME = "historical_rates_sync"
        const val MAX_ATTEMPTS = 3
        private const val TAG = "SyncHistoricalRates"
    }
}