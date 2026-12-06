package com.offlinecurrencyconverter.app.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.offlinecurrencyconverter.app.data.CurrencyInitializer
import com.offlinecurrencyconverter.app.data.PairQuotes
import com.offlinecurrencyconverter.app.data.PreferencesManager
import com.offlinecurrencyconverter.app.data.local.CurrencyDatabase
import com.offlinecurrencyconverter.app.data.local.entity.ExchangeRateEntity
import com.offlinecurrencyconverter.app.data.remote.api.FrankfurterApi
import com.offlinecurrencyconverter.app.data.remote.dto.ExchangeRateItem
import com.offlinecurrencyconverter.app.data.repository.ExchangeRateRepositoryImpl
import com.offlinecurrencyconverter.app.data.repository.HistoricalRateRepositoryImpl
import com.offlinecurrencyconverter.app.data.repository.RecentConversionRepositoryImpl
import com.offlinecurrencyconverter.app.domain.model.Currency
import com.offlinecurrencyconverter.app.domain.repository.CurrencyRepository
import com.offlinecurrencyconverter.app.domain.usecase.*
import com.offlinecurrencyconverter.app.domain.validation.ExchangeRateResponseValidator
import com.offlinecurrencyconverter.app.ui.convert.ConvertScreen
import com.offlinecurrencyconverter.app.ui.convert.ConvertViewModel
import com.offlinecurrencyconverter.app.ui.settings.SettingsScreen
import com.offlinecurrencyconverter.app.ui.settings.SettingsViewModel
import io.mockk.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.*
import retrofit2.Response
import java.io.File
import java.io.IOException
import java.nio.file.Files

@OptIn(ExperimentalTestApi::class)
class ManualRefreshUiTest {
    @get:Rule val compose = createComposeRule()
    private val old = System.currentTimeMillis() - 31 * 60_000
    private val date = "2026-11-27"
    private val rows = listOf(ExchangeRateItem(date, "EUR", "GBP", 0.8), ExchangeRateItem(date, "EUR", "JPY", 160.0))
    private val history = CompletableDeferred<Unit>()
    private val api = mockk<FrankfurterApi>()
    private lateinit var database: CurrencyDatabase
    private lateinit var directory: File
    private lateinit var converter: ConvertViewModel
    private lateinit var settings: SettingsViewModel
    private val storageScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private lateinit var prefs: PreferencesManager
    private lateinit var store: PairQuotes

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        directory = Files.createTempDirectory(context.cacheDir.toPath(), "refresh").toFile()
        store = PairQuotes(directory)
        database = Room.inMemoryDatabaseBuilder(context, CurrencyDatabase::class.java).build()
        runBlocking {
            database.exchangeRateDao().insertRates(rows.map {
                ExchangeRateEntity(it.base, it.quote, it.rate, old, true, date)
            })
        }
        val currencies = mockk<CurrencyRepository>()
        every { currencies.getAllCurrencies() } returns flowOf(listOf("EUR", "GBP", "JPY").map { Currency(it, it, it) })
        val dataStore = androidx.datastore.preferences.core.PreferenceDataStoreFactory.create(scope = storageScope) {
            File(directory, "sync.preferences_pb")
        }
        prefs = PreferencesManager(context, dataStore)
        runBlocking {
            prefs.saveSourceCurrency("GBP")
            prefs.saveTargetCurrency("JPY")
            prefs.saveSyncInterval(0)
            prefs.saveAmount("1")
            prefs.saveMultiCurrencyView(false)
            prefs.saveHistoricalRatesChart(true)
            prefs.setCurrenciesInitialized(true)
            prefs.saveLastInstalledVersion(com.offlinecurrencyconverter.app.BuildConfig.VERSION_CODE)
            prefs.setCurrenciesLastRefreshed(System.currentTimeMillis())
            prefs.saveFavoritesInitialized(true)
        }
        coEvery { currencies.hasCurrencies() } returns true
        val initializer = CurrencyInitializer(currencies, prefs)
        coEvery { api.getRates("EUR", null) } returns Response.success(rows)
        coEvery { api.getHistoricalRates(any(), any(), any(), any()) } coAnswers {
            history.await()
            throw IOException("History unavailable")
        }
        val rates = ExchangeRateRepositoryImpl(database.exchangeRateDao(), database.historicalRateDao(),
            api, ExchangeRateResponseValidator(currencies, 1), initializer)
        val sync = SyncExchangeRatesUseCase(rates)
        converter = ConvertViewModel(ConvertCurrencyUseCase(rates), currencies,
            RecentConversionRepositoryImpl(database.recentConversionDao(), database.currencyDao()), rates,
            HistoricalRateRepositoryImpl(database.historicalRateDao()), prefs, initializer, sync)
        settings = SettingsViewModel(rates, sync, SyncHistoricalRatesUseCase(rates, prefs), prefs, com.offlinecurrencyconverter.app.worker.SyncScheduler(context), currencies)
    }

    @After fun tearDown() {
        history.complete(Unit)
        compose.runOnIdle {
            converter.viewModelScope.cancel()
            settings.viewModelScope.cancel()
        }
        storageScope.cancel()
        database.close()
        directory.deleteRecursively()
    }

    private fun openConverter() {
        compose.setContent {
            var showSettings by remember { mutableStateOf(false) }
            if (showSettings) SettingsScreen({ showSettings = false }, settings, store)
            else ConvertScreen({ showSettings = true }, converter, store)
        }
        // Cold device startup can cross the minute boundary after seeding the old fetch.
        compose.waitUntilExactlyOneExists(hasTestTag("last_sync_info") and hasText("min ago", substring = true), 60_000)
    }

    private fun waitFor(text: String) = compose.waitUntilExactlyOneExists(hasText(text), 15_000)

    @Test fun swipeUpdatesIdenticalCrossRateWhileHistoryIsPending() {
        openConverter()
        compose.onNodeWithTag("converter_refresh").performTouchInput { swipeDown() }
        waitFor("Last synced: Just now")
        coVerify(exactly = 1) { api.getRates("EUR", null) }
        Assert.assertEquals(200.0, converter.uiState.value.conversionResult!!.rate, 0.0)
    }

    @Test fun settingsUpdatesTheSamePairWhileHistoryIsPending() {
        openConverter()
        compose.onNodeWithTag("open_settings").performClick()
        compose.onNodeWithTag("sync_now_button").performScrollTo().performClick()
        compose.waitUntil(15_000) { settings.uiState.value.syncSuccess }
        compose.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToIndex(0)
        compose.onNodeWithTag("settings_back").performClick()
        waitFor("Last synced: Just now")
        coVerify(exactly = 1) { api.getRates("EUR", null) }
    }

    @Test fun twelveDataSwipeUpdatesOnlyTheDisplayedPairInManualMode() {
        var fetchedAt = old
        val calls = mutableListOf<String>()
        store = PairQuotes(directory, { fetchedAt }) { symbol, _ ->
            calls.add(symbol)
            """{"symbol":"$symbol","rate":200,"timestamp":1602714051}"""
        }
        store.saveKey(java.util.UUID.randomUUID().toString())
        store.selectTwelve(true)
        runBlocking { store.resolve("GBP/JPY", true) }
        fetchedAt = System.currentTimeMillis()
        runBlocking { prefs.saveHistoricalRatesChart(false) }
        openConverter()
        compose.onNodeWithTag("converter_refresh").performTouchInput { swipeDown() }
        waitFor("Last synced: Just now")
        Assert.assertEquals(listOf("GBP/JPY", "GBP/JPY"), calls)
        coVerify(exactly = 0) { api.getRates(any(), any()) }
    }

    @Test fun resultIsCenteredAndCopiesOnlyTheAmount() {
        openConverter()
        val formatted = com.offlinecurrencyconverter.app.ui.components.NumberFormatter.formatAmount(200.0)
        val value = compose.onNodeWithText("JPY$formatted", useUnmergedTree = true)
        val center = compose.onNodeWithText("Result", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center.x
        Assert.assertEquals(center, value.fetchSemanticsNode().boundsInRoot.center.x, 1f)
        compose.onNodeWithTag("result_amount").performClick()
        compose.runOnIdle {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            Assert.assertEquals(formatted, clipboard.primaryClip?.getItemAt(0)?.text.toString())
        }
    }

    @Test fun longYenResultDisplaysEveryDigit() {
        openConverter()
        compose.runOnIdle { converter.onAmountChange("5500") }
        val number = com.offlinecurrencyconverter.app.ui.components.NumberFormatter.formatAmount(1_100_000.0)
        val matcher = hasText("JPY$number")
        compose.waitUntilExactlyOneExists(matcher, 15_000)
        compose.onNode(matcher).performSemanticsAction(
            androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult
        ) { getLayout ->
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            Assert.assertTrue(getLayout(layouts))
            val layout = layouts.single()
            Assert.assertFalse(layout.hasVisualOverflow)
            Assert.assertEquals(layout.layoutInput.text.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
        }
    }

    @Test fun switchingWithAnAmountFetchesMissingPairQuietly() {
        val release = java.util.concurrent.CountDownLatch(1)
        val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
        store = PairQuotes(directory) { symbol, _ ->
            calls.add(symbol)
            if (symbol == "GBP/EUR") release.await(30, java.util.concurrent.TimeUnit.SECONDS)
            """{"symbol":"$symbol","rate":2,"timestamp":1602714051}"""
        }
        store.saveKey(java.util.UUID.randomUUID().toString())
        store.selectTwelve(true)
        runBlocking { prefs.saveHistoricalRatesChart(false) }
        compose.setContent { ConvertScreen(viewModel = converter, quotes = store) }
        try {
            waitFor("Last synced: Just now")
            compose.runOnIdle { converter.onTargetCurrencyChange(Currency("EUR", "EUR", "EUR")) }
            compose.waitUntil(15_000) { "GBP/EUR" in calls }
            compose.onNodeWithTag("result_amount").assertExists()
            compose.onNodeWithText("No saved rate · Sync now").assertDoesNotExist()
        } finally {
            release.countDown()
        }
        compose.waitUntil(15_000) { converter.uiState.value.conversionResult?.targetCurrency?.code == "EUR" }
        Assert.assertEquals(listOf("GBP/JPY", "GBP/EUR"), calls)
    }

    @Test fun failedSwipeKeepsSavedCrossRateAndFetchTime() {
        coEvery { api.getRates("EUR", null) } throws IOException("Unavailable")
        openConverter()
        compose.onNodeWithTag("converter_refresh").performTouchInput { swipeDown() }
        compose.waitUntilExactlyOneExists(
            hasText("Using saved rate · Last synced:", substring = true) and hasText("min ago", substring = true),
            15_000
        )
        runBlocking { Assert.assertEquals(old, database.exchangeRateDao().getLastUpdateTime()) }
        Assert.assertEquals(200.0, converter.uiState.value.conversionResult!!.rate, 0.0)
    }
}
