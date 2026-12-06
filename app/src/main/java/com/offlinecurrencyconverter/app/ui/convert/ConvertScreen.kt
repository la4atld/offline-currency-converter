package com.offlinecurrencyconverter.app.ui.convert

import kotlinx.coroutines.launch
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.pullrefresh.PullRefreshIndicator
import androidx.compose.material.pullrefresh.pullRefresh
import androidx.compose.material.pullrefresh.rememberPullRefreshState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.offlinecurrencyconverter.app.ui.components.rememberPairQuotes
import com.offlinecurrencyconverter.app.data.PairQuotes
import com.offlinecurrencyconverter.app.R
import com.offlinecurrencyconverter.app.ui.components.ConversionCard
import com.offlinecurrencyconverter.app.ui.components.CurrencyPickerBottomSheet
import com.offlinecurrencyconverter.app.ui.components.RateChart
import com.offlinecurrencyconverter.app.ui.components.RateChartSummary
import com.offlinecurrencyconverter.app.ui.components.RecentConversionItem

@OptIn(ExperimentalMaterialApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ConvertScreen(
    onNavigateToSettings: () -> Unit = {},
    viewModel: ConvertViewModel = hiltViewModel(),
    quotes: PairQuotes = rememberPairQuotes()
) {
    val uiState by viewModel.uiState.collectAsState()
    val source = uiState.sourceCurrency?.code
    val target = uiState.targetCurrency?.code
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val twelve = remember(quotes) { quotes.usesTwelve() }
    val hours by viewModel.syncHours.collectAsState(initial = -1L)
    val pair = "$source/$target"
    var rate by remember(pair, twelve) { mutableStateOf<DisplayedRate?>(null) }
    var daily by remember(pair, twelve) { mutableStateOf(PairQuotes.History(emptyList())) }
    var busy by remember(pair, twelve) { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    LaunchedEffect(source, target, twelve, quotes) {
        viewModel.useProvider(twelve, quotes)
        if (source != null && target != null) {
            viewModel.observeSelectedRate(source, target, twelve, quotes).collect {
                rate = it
                viewModel.acceptQuote(pair, it?.pairQuote)
            }
        }
    }
    val amount by viewModel.amount.collectAsState()
    val needsQuote = twelve && source != null && target != null && source != target && amount.any { it.isDigit() }
    var quoteFailed by remember(pair, twelve) { mutableStateOf(false) }
    // Manual Only still permits a lookup requested by entering an amount or changing its pair.
    LaunchedEffect(pair, needsQuote, hours) {
        if (needsQuote && hours == 0L && quotes.resolve(pair, false) == null) {
            quoteFailed = false
            quoteFailed = viewModel.refreshRate(quotes, pair).isFailure
        }
    }
    val currentResult = uiState.conversionResult
    val quietLookup = needsQuote && !quoteFailed && (rate == null ||
        currentResult?.sourceCurrency?.code != source || currentResult?.targetCurrency?.code != target)
    var previousRate by remember(twelve) { mutableStateOf<DisplayedRate?>(null) }
    var previousPair by remember(twelve) { mutableStateOf(pair) }
    var previousResult by remember(twelve) {
        mutableStateOf<com.offlinecurrencyconverter.app.domain.model.ConversionResult?>(null)
    }
    androidx.compose.runtime.SideEffect {
        if (!quietLookup) {
            previousResult = currentResult
            previousRate = rate
            previousPair = pair
        }
    }
    val interval = hours * 3_600_000
    LaunchedEffect(pair, twelve, hours, lifecycle, uiState.historicalRatesChart) {
        if (!twelve || source == null || target == null || source == target || hours < 0) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            if (uiState.historicalRatesChart) daily = quotes.history(pair, false, interval)
            while (hours > 0) {
                quoteFailed = viewModel.refreshRate(quotes, pair, interval).isFailure
                val fetchedAt = quotes.resolve(pair, false)?.quote?.fetched
                if (uiState.historicalRatesChart) daily = quotes.history(pair, true, interval)
                val age = fetchedAt?.let { System.currentTimeMillis() - it } ?: interval
                kotlinx.coroutines.delay(if (age in 0L until interval) interval - age else interval)
            }
        }
    }
    val sync: () -> Unit = {
        if (!busy && source != null && target != null) {
            busy = true
            scope.launch {
                val result = try { viewModel.refreshRate(quotes, pair) } finally { busy = false }
                if (result.isSuccess && uiState.historicalRatesChart) {
                    if (twelve) daily = quotes.history(pair, true, interval, force = true)
                    else viewModel.refreshFrankHistory()
                }
            }
        }
    }
    val provider = if (twelve) "Twelve Data" else "Frankfurter"
    val fetched = rate?.fetched
    val badgeRate = if (quietLookup) previousRate else rate
    val badgePair = if (quietLookup) previousPair else pair
    val quoted = badgeRate?.quoted
    val chart = if (twelve) daily.points.takeLast(uiState.selectedDateRange)
        else uiState.filteredHistoricalRates.filter { it.baseCurrency == source && it.targetCurrency == target }.map { it.date to it.rate }
    val currencies by viewModel.currencies.collectAsState()
    val recentConversions by viewModel.recentConversions.collectAsState()

    var showSourceCurrencyPicker by remember { mutableStateOf(false) }
    var showTargetCurrencyPicker by remember { mutableStateOf(false) }


    if (uiState.currenciesError != null && currencies.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = uiState.currenciesError!!,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("currencies_error")
                )
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = viewModel::retryLoadingCurrencies,
                    modifier = Modifier.testTag("retry_button")
                ) {
                    Text(stringResource(R.string.retry))
                }
            }
        }
    } else if (currencies.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(modifier = Modifier.testTag("loading_indicator"))
        }
    } else {
        val pullRefreshState = rememberPullRefreshState(
            refreshing = busy,
            onRefresh = sync
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag("converter_refresh")
                .pullRefresh(pullRefreshState)
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.currency_converter),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.testTag("currency_converter_header")
                        )
                        IconButton(
                            onClick = onNavigateToSettings,
                            modifier = Modifier.testTag("open_settings")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = stringResource(R.string.nav_settings)
                            )
                        }
                    }
                }

                item {
                    ConversionCard(
                        amount = amount,
                        onAmountChange = viewModel::onAmountChange,
                        sourceCurrency = uiState.sourceCurrency,
                        targetCurrency = uiState.targetCurrency,
                        onSourceCurrencyClick = { showSourceCurrencyPicker = true },
                        onTargetCurrencyClick = { showTargetCurrencyPicker = true },
                        onSwap = viewModel::swapCurrencies,
                        conversionResult = if (quietLookup) previousResult else currentResult,
                        error = uiState.error.takeUnless { quietLookup },
                        lastSyncTime = badgeRate?.fetched,
                        refreshFailed = badgeRate?.failed == true,
                        details = "$provider · $badgePair\nQuote: ${quoted ?: "Unavailable"}\nFetched: ${badgeRate?.fetched?.let { com.offlinecurrencyconverter.app.data.PairQuote.localTime(it) } ?: "Never"}",
                        multiCurrencyConversions = uiState.multiCurrencyConversions
                    )
                }

                if (source != null && target != null && source != target && fetched == null && !quietLookup) {
                    item { TextButton(onClick = sync) { Text("No saved rate · Sync now") } }
                }

                if (uiState.historicalRatesChart) {
                    item {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("rate_chart"),
                            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.rate_trend,
                                        uiState.sourceCurrency?.code ?: "",
                                        uiState.targetCurrency?.code ?: ""
                                    ),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(if (twelve) "Twelve Data · Daily closes" else "Frankfurter · Daily reference rates")
                                if (twelve && daily.failed && chart.isNotEmpty()) Text("Refresh failed · showing saved history")
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    listOf(7, 30, 90).forEach { days ->
                                        FilterChip(
                                            selected = uiState.selectedDateRange == days,
                                            onClick = { viewModel.onDateRangeChange(days) },
                                            label = {
                                                Text(
                                                    text = stringResource(
                                                        R.string.chart_range_days,
                                                        days
                                                    )
                                                )
                                            }
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                when {
                                    chart.size >= 2 -> {
                                        RateChart(
                                            dataPoints = chart
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                        RateChartSummary(
                                            dataPoints = chart
                                        )
                                    }
                                    else -> {
                                        Text(
                                            text = "$provider · " + stringResource(R.string.historical_rates_unavailable),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        TextButton(onClick = sync) { Text("Sync now") }
                                    }
                                }
                            }
                        }
                    }
                }

                if (recentConversions.isNotEmpty()) {
                    item {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.recent_conversions),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.testTag("recent_conversions_header")
                        )
                    }

                    items(recentConversions.take(5)) { conversion ->
                        RecentConversionItem(conversion = conversion)
                    }
                }
            }

            PullRefreshIndicator(
                refreshing = busy,
                state = pullRefreshState,
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }
    }

    CurrencyPickerBottomSheet(
        isVisible = showSourceCurrencyPicker,
        currencies = currencies,
        selectedCurrency = uiState.sourceCurrency,
        recentCurrencies = uiState.recentCurrencies,
        onCurrencySelected = { currency ->
            viewModel.onSourceCurrencyChange(currency)
            showSourceCurrencyPicker = false
        },
        onDismiss = { showSourceCurrencyPicker = false },
        onFavoriteToggle = viewModel::onFavoriteToggle
    )

    CurrencyPickerBottomSheet(
        isVisible = showTargetCurrencyPicker,
        currencies = currencies,
        selectedCurrency = uiState.targetCurrency,
        recentCurrencies = uiState.recentCurrencies,
        onCurrencySelected = { currency ->
            viewModel.onTargetCurrencyChange(currency)
            showTargetCurrencyPicker = false
        },
        onDismiss = { showTargetCurrencyPicker = false },
        onFavoriteToggle = viewModel::onFavoriteToggle
    )
}
