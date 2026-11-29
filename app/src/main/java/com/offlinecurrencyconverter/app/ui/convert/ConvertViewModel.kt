package com.offlinecurrencyconverter.app.ui.convert

import com.offlinecurrencyconverter.app.domain.usecase.SyncExchangeRatesUseCase
import com.offlinecurrencyconverter.app.data.PairQuotes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offlinecurrencyconverter.app.data.CurrencyInitializer
import com.offlinecurrencyconverter.app.data.PreferencesManager
import com.offlinecurrencyconverter.app.data.local.entity.HistoricalRateEntity
import com.offlinecurrencyconverter.app.domain.model.ConversionResult
import com.offlinecurrencyconverter.app.domain.model.Currency
import com.offlinecurrencyconverter.app.data.SelectedQuote
import com.offlinecurrencyconverter.app.domain.repository.CurrencyRepository
import com.offlinecurrencyconverter.app.domain.repository.ExchangeRateRepository
import com.offlinecurrencyconverter.app.domain.repository.HistoricalRateRepository
import com.offlinecurrencyconverter.app.domain.repository.RecentConversionRepository
import com.offlinecurrencyconverter.app.domain.usecase.ConvertCurrencyUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.offlinecurrencyconverter.app.ui.components.NumberFormatter
import java.util.Locale

data class DisplayedRate(
    val fetched: Long,
    val quoted: String?,
    val failed: Boolean,
    val pairQuote: SelectedQuote? = null
)

data class MultiCurrencyResult(
    val currency: Currency,
    val rate: Double,
    val convertedAmount: Double?
)

data class ConvertUiState(
    val sourceCurrency: Currency? = null,
    val targetCurrency: Currency? = null,
    val conversionResult: ConversionResult? = null,
    val error: String? = null,
    val isCurrenciesLoading: Boolean = true,
    val currenciesError: String? = null,
    val lastSyncTime: Long? = null,
    val recentCurrencies: List<Currency> = emptyList(),
    val historicalRates: List<HistoricalRateEntity> = emptyList(),
    val filteredHistoricalRates: List<HistoricalRateEntity> = emptyList(),
    val selectedDateRange: Int = 30,
    val multiCurrencyConversions: List<MultiCurrencyResult> = emptyList(),
    val multiCurrencyView: Boolean = false,
    val quote: com.offlinecurrencyconverter.app.data.SelectedQuote? = null,
    val historicalRatesChart: Boolean = true
)

@OptIn(FlowPreview::class)
@HiltViewModel
class ConvertViewModel @Inject constructor(
    private val convertCurrencyUseCase: ConvertCurrencyUseCase,
    private val currencyRepository: CurrencyRepository,
    private val recentConversionRepository: RecentConversionRepository,
    private val exchangeRateRepository: ExchangeRateRepository,
    private val historicalRateRepository: HistoricalRateRepository,
    private val preferencesManager: PreferencesManager,
    private val currencyInitializer: CurrencyInitializer,
    private val rateSync: SyncExchangeRatesUseCase = SyncExchangeRatesUseCase(exchangeRateRepository)
) : ViewModel() {

    private val _uiState = MutableStateFlow(ConvertUiState())
    val uiState: StateFlow<ConvertUiState> = _uiState.asStateFlow()

    private val _amount = MutableStateFlow("")
    val amount: StateFlow<String> = _amount.asStateFlow()

    val currencies: StateFlow<List<Currency>> = currencyRepository.getAllCurrencies()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentConversions: StateFlow<List<ConversionResult>> = recentConversionRepository.getRecentConversions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _recentCurrencies = MutableStateFlow<List<Currency>>(emptyList())
    val recentCurrencies: StateFlow<List<Currency>> = _recentCurrencies.asStateFlow()

    private var historicalRatesJob: Job? = null
    private var conversionJob: Job? = null

    init {
        loadSavedCurrencies()
        loadLastSyncTime()
        observeRatesForLastSyncTime()
        loadRecentCurrencies()
        retryLoadingCurrencies()
        loadInitialHistoricalRates()
        loadMultiCurrencyViewPreference()
        loadHistoricalRatesChartPreference()
        loadSavedAmount()
        loadSavedChartDateRange()
        observeAmountForConversion()
    }

    private fun observeAmountForConversion() {
        viewModelScope.launch {
            _amount.debounce(300).collect { amount ->
                val source = _uiState.value.sourceCurrency ?: return@collect
                val target = _uiState.value.targetCurrency ?: return@collect
                val parsedAmount = NumberFormatter.parseInput(amount, Locale.getDefault())
            if (amount.isNotEmpty() && parsedAmount != null) {
                    performConversion(parsedAmount, source, target)
                } else {
                    _uiState.value = _uiState.value.copy(conversionResult = null)
                    recomputeMultiCurrency()
                }
            }
        }
    }

    private fun loadSavedCurrencies() {
        viewModelScope.launch {
            currencies.collect { list ->
                if (list.isNotEmpty()) {
                    val savedSource = preferencesManager.sourceCurrency.first()
                    val savedTarget = preferencesManager.targetCurrency.first()

                    val sourceCurrency = list.find { it.code == savedSource }
                        ?: list.find { it.code == "USD" }
                        ?: list.first()

                    val targetCurrency = list.find { it.code == savedTarget }
                        ?: list.find { it.code == "EUR" }
                        ?: list.getOrNull(1)
                        ?: list.first()

                    _uiState.value = _uiState.value.copy(
                        sourceCurrency = sourceCurrency,
                        targetCurrency = targetCurrency
                    )

                    val amount = NumberFormatter.parseInput(_amount.value, Locale.getDefault())
                    if (amount != null) {
                        performConversion(amount, sourceCurrency, targetCurrency)
                    }

                    if (_uiState.value.multiCurrencyView) {
                        recomputeMultiCurrency()
                    }
                }
            }
        }
    }

    private fun loadInitialHistoricalRates() {
        viewModelScope.launch {
            uiState.first { it.sourceCurrency != null && it.targetCurrency != null }
            loadHistoricalRates()
        }
    }

    fun retryLoadingCurrencies() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(
                isCurrenciesLoading = true,
                currenciesError = null
            )
            val result = currencyInitializer.initializeIfNeeded()
            result.fold(
                onSuccess = {
                    _uiState.value = _uiState.value.copy(isCurrenciesLoading = false)
                },
                onFailure = { _ ->
                    _uiState.value = _uiState.value.copy(
                        isCurrenciesLoading = false,
                        currenciesError = "Internet connection is required on first launch to download currency data"
                    )
                }
            )
        }
    }

    private fun loadLastSyncTime() {
        viewModelScope.launch {
            val lastSync = exchangeRateRepository.getLastUpdateTime()
            _uiState.value = _uiState.value.copy(lastSyncTime = lastSync)
        }
    }

    private fun observeRatesForLastSyncTime() {
        viewModelScope.launch {
            exchangeRateRepository.getOfflineAvailableRates().collect { rates ->
                if (rates.isNotEmpty()) {
                    val lastSync = exchangeRateRepository.getLastUpdateTime()
                    _uiState.value = _uiState.value.copy(lastSyncTime = lastSync)
                }
            }
        }
    }

    private fun loadSavedAmount() {
        viewModelScope.launch {
            val saved = preferencesManager.amount.first()
            if (saved.isNotEmpty()) {
                _amount.value = NumberFormatter.formatInput(saved, Locale.getDefault())
            }
        }
    }

    private fun loadSavedChartDateRange() {
        viewModelScope.launch {
            val saved = preferencesManager.chartDateRange.first()
            _uiState.value = _uiState.value.copy(selectedDateRange = saved)
        }
    }

    private fun loadMultiCurrencyViewPreference() {
        viewModelScope.launch {
            preferencesManager.multiCurrencyView.collect { enabled ->
                _uiState.value = _uiState.value.copy(multiCurrencyView = enabled)
                if (!enabled) {
                    _uiState.value = _uiState.value.copy(multiCurrencyConversions = emptyList())
                } else {
                    recomputeMultiCurrency()
                }
            }
        }
        viewModelScope.launch {
            currencies.collect {
                if (_uiState.value.multiCurrencyView) {
                    recomputeMultiCurrency()
                }
            }
        }
    }

    private fun recomputeMultiCurrency() {
        val source = _uiState.value.sourceCurrency
        if (_uiState.value.multiCurrencyView && source != null) {
            performMultiCurrencyConversion(NumberFormatter.parseInput(_amount.value, Locale.getDefault()), source)
        }
    }

    private fun loadHistoricalRatesChartPreference() {
        viewModelScope.launch {
            preferencesManager.historicalRatesChart.collect { enabled ->
                _uiState.value = _uiState.value.copy(historicalRatesChart = enabled)
                if (enabled) {
                    loadHistoricalRates()
                } else {
                    historicalRatesJob?.cancel()
                    _uiState.value = _uiState.value.copy(historicalRates = emptyList())
                }
            }
        }
    }

    private fun loadRecentCurrencies() {
        viewModelScope.launch {
            preferencesManager.recentCurrencies.collect { recentCodes ->
                val allCurrencies = currencies.value
                val recent = recentCodes.mapNotNull { code ->
                    allCurrencies.find { it.code == code }
                }
                _recentCurrencies.value = recent
                _uiState.value = _uiState.value.copy(recentCurrencies = recent)
            }
        }
    }

    fun observeSelectedRate(source: String, target: String, twelve: Boolean, store: PairQuotes) =
        if (twelve) {
            rateSync.changes.map {
                store.resolve("$source/$target", false)?.let {
                    DisplayedRate(it.quote.fetched, it.quote.displayTime, it.failed, it)
                }
            }
        } else {
            // ExchangeRate equality is pair identity. Project the persisted fetch metadata
            // before putting it into Compose state, even when both currency legs are unchanged.
            exchangeRateRepository.getRatesForCurrency("EUR").combine(rateSync.changes) { _, _ ->
                exchangeRateRepository.getRate(source, target)?.let {
                    DisplayedRate(it.lastUpdated, it.rateDate, store.frankFailed())
                }
            }
        }

    suspend fun refreshRate(store: PairQuotes, symbol: String, interval: Long? = null) =
        rateSync.refresh(store, symbol, interval)

    suspend fun refreshFrankHistory() = exchangeRateRepository.fetchAndStoreHistoricalRates()

    fun onAmountChange(newAmount: String) {
        val locale = Locale.getDefault()
        val formatted = NumberFormatter.formatEditedInput(newAmount, locale)
        _amount.value = formatted
        val parsed = NumberFormatter.parseInput(formatted, locale)
        if (formatted.isEmpty() || parsed == null) {
            _uiState.value = _uiState.value.copy(conversionResult = null)
            recomputeMultiCurrency()
        }
    }

    fun onSourceCurrencyChange(currency: Currency) {
        _uiState.value = _uiState.value.copy(sourceCurrency = currency, error = null, quote = null, conversionResult = null)
        viewModelScope.launch {
            preferencesManager.saveSourceCurrency(currency.code)
            preferencesManager.addRecentCurrency(currency.code)
        }
        val amount = NumberFormatter.parseInput(_amount.value, Locale.getDefault())
        if (amount != null) {
            performConversion(amount, currency, _uiState.value.targetCurrency ?: return)
        }
        recomputeMultiCurrency()
        loadHistoricalRates()
    }

    fun onTargetCurrencyChange(currency: Currency) {
        _uiState.value = _uiState.value.copy(targetCurrency = currency, error = null, quote = null, conversionResult = null)
        viewModelScope.launch {
            preferencesManager.saveTargetCurrency(currency.code)
            preferencesManager.addRecentCurrency(currency.code)
        }
        val amount = NumberFormatter.parseInput(_amount.value, Locale.getDefault())
        if (amount != null) {
            performConversion(amount, _uiState.value.sourceCurrency ?: return, currency)
        }
        recomputeMultiCurrency()
        loadHistoricalRates()
    }

    fun onFavoriteToggle(currencyCode: String, isFavorite: Boolean) {
        viewModelScope.launch {
            currencyRepository.updateFavorite(currencyCode, isFavorite)
        }
    }

    fun swapCurrencies() {
        val current = _uiState.value
        val newSource = current.targetCurrency
        val newTarget = current.sourceCurrency

        _uiState.value = current.copy(
            sourceCurrency = newSource,
            targetCurrency = newTarget,
            quote = null, conversionResult = null,
            error = null
        )

        viewModelScope.launch {
            newSource?.let { preferencesManager.saveSourceCurrency(it.code) }
            newTarget?.let { preferencesManager.saveTargetCurrency(it.code) }
        }

        val amount = NumberFormatter.parseInput(_amount.value, Locale.getDefault())
        if (amount != null && newSource != null && newTarget != null) {
            performConversion(amount, newSource, newTarget)
        }
        recomputeMultiCurrency()
        loadHistoricalRates()
    }

    private fun loadHistoricalRates() {
        if (!_uiState.value.historicalRatesChart) return
        val source = _uiState.value.sourceCurrency ?: return
        val target = _uiState.value.targetCurrency ?: return

        historicalRatesJob?.cancel()
        historicalRatesJob = viewModelScope.launch {
            historicalRateRepository.observeHistoricalRates(source.code, target.code)
                .collect { rates ->
                    _uiState.value = _uiState.value.copy(historicalRates = rates)
                    applyDateRangeFilter()
                }
        }
    }

    fun onDateRangeChange(days: Int) {
        _uiState.value = _uiState.value.copy(selectedDateRange = days)
        applyDateRangeFilter()
        viewModelScope.launch {
            preferencesManager.saveChartDateRange(days)
        }
    }

    private fun applyDateRangeFilter() {
        val allRates = _uiState.value.historicalRates
        val days = _uiState.value.selectedDateRange
        val filtered = if (allRates.size <= days) {
            allRates
        } else {
            allRates.takeLast(days)
        }
        _uiState.value = _uiState.value.copy(filteredHistoricalRates = filtered)
    }

    fun acceptQuote(symbol: String, quote: com.offlinecurrencyconverter.app.data.SelectedQuote?) {
        val state = _uiState.value
        val source = state.sourceCurrency ?: return
        val target = state.targetCurrency ?: return
        if (symbol != "${source.code}/${target.code}") return
        _uiState.value = state.copy(quote = quote)
        NumberFormatter.parseInput(_amount.value, Locale.getDefault())?.let { performConversion(it, source, target) }
    }

    val syncHours get() = preferencesManager.syncInterval
    private var twelveMode = false

    private var quoteStore: com.offlinecurrencyconverter.app.data.PairQuotes? = null
    fun useProvider(twelve: Boolean, store: com.offlinecurrencyconverter.app.data.PairQuotes) {
        quoteStore = store
        if (twelveMode == twelve) return
        twelveMode = twelve
        recomputeMultiCurrency()
        _uiState.value = _uiState.value.copy(quote = null, conversionResult = null, error = null)
    }

    private fun performConversion(amount: Double, source: Currency, target: Currency) {
        conversionJob?.cancel()
        conversionJob = viewModelScope.launch {
            val quote = _uiState.value.quote?.quote?.takeIf { it.symbol == "${source.code}/${target.code}" }
            val twelve = twelveMode
            val result = if (twelve && quote == null && source.code != target.code) {
                Result.failure(IllegalStateException("No saved Twelve Data quote. Use Sync now."))
            } else if (quote == null) convertCurrencyUseCase(amount, source, target) else runCatching {
                val converted = amount * quote.rate
                require(amount >= 0 && converted.isFinite()) { "Conversion result is out of range" }
                ConversionResult(amount, source, converted, target, quote.rate)
            }
            val current = _uiState.value
            if (twelveMode != twelve || current.sourceCurrency != source || current.targetCurrency != target ||
                NumberFormatter.parseInput(_amount.value, Locale.getDefault()) != amount ||
                current.quote?.quote?.takeIf { it.symbol == "${source.code}/${target.code}" } != quote) return@launch
            result.fold(
                onSuccess = { conversion ->
                    _uiState.value = _uiState.value.copy(
                        conversionResult = conversion,
                        error = null
                    )
                },
                onFailure = { error ->
                    _uiState.value = _uiState.value.copy(
                        conversionResult = null,
                        error = error.message
                    )
                }
            )
            if (_uiState.value.multiCurrencyView) {
                performMultiCurrencyConversion(amount, source)
            }
        }
    }

    private fun performMultiCurrencyConversion(amount: Double?, source: Currency) {
        viewModelScope.launch {
            val mode = twelveMode
            if (mode) {
                val results = currencies.value.filter { it.isFavorite && it.code != source.code }.mapNotNull {
                    val rate = quoteStore?.resolve("${source.code}/${it.code}", false)?.quote?.rate ?: return@mapNotNull null
                    MultiCurrencyResult(it, rate, amount?.times(rate))
                }
                if (twelveMode && _uiState.value.sourceCurrency == source) {
                    _uiState.value = _uiState.value.copy(multiCurrencyConversions = results)
                }
                return@launch
            }
            val allRates = exchangeRateRepository.getAllRatesForCurrency(source.code)
            if (twelveMode || _uiState.value.sourceCurrency != source) return@launch
            if (allRates.isEmpty()) {
                _uiState.value = _uiState.value.copy(multiCurrencyConversions = emptyList())
                return@launch
            }

            val favorites = currencies.value.filter { it.isFavorite && it.code != source.code }

            if (favorites.isEmpty()) {
                _uiState.value = _uiState.value.copy(multiCurrencyConversions = emptyList())
                return@launch
            }

            val conversions = favorites.mapNotNull { currency ->
                val rate = allRates.find { it.targetCurrency == currency.code }?.rate
                    ?: return@mapNotNull null
                MultiCurrencyResult(
                    currency = currency,
                    rate = rate,
                    convertedAmount = amount?.times(rate)
                )
            }

            _uiState.value = _uiState.value.copy(multiCurrencyConversions = conversions)
        }
    }

    fun saveConversion() {
        val result = _uiState.value.conversionResult ?: return
        viewModelScope.launch {
            recentConversionRepository.saveConversion(result)
        }
    }

    override fun onCleared() {
        super.onCleared()
        viewModelScope.launch {
            preferencesManager.saveAmount(_amount.value)
        }
    }

}
