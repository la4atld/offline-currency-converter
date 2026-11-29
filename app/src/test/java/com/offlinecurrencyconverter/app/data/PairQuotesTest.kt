package com.offlinecurrencyconverter.app.data

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PairQuotesTest {
    @get:Rule val folder = TemporaryFolder()

    private fun body(pair: String) =
        """{"symbol":"$pair","rate":1.25,"timestamp":1602714051}"""

    @Test fun providerTimeIsUnixSecondsAndPairMustMatch() {
        val quote = PairQuote.parse(body("GBP/EUR"), "GBP/EUR", 999)!!
        assertEquals("2020-10-15 05:20:51 GMT+7", PairQuote.localTime(quote.timestamp * 1000, java.time.ZoneId.of("Asia/Bangkok")))
        assertEquals(999L, quote.fetched)
        assertNull(PairQuote.parse(body("EUR/GBP"), "GBP/EUR", 999))
        assertNull(PairQuote.parse("""{"code":429}""", "GBP/EUR", 999))
    }

    @Test fun keyMigrationSelectionAndClear() {
        val key = java.util.UUID.randomUUID().toString()
        val store = PairQuotes(folder.root)
        assertFalse(store.usesTwelve())
        store.selectTwelve(true)
        assertFalse(store.usesTwelve())
        store.saveKey(key)
        assertFalse(store.usesTwelve())
        store.selectTwelve(true)
        assertTrue(PairQuotes(folder.root).usesTwelve())
        store.saveKey("")
        assertFalse(store.usesTwelve())
        val old = folder.newFolder()
        java.io.File(old, "twelve-data-key").writeText(key)
        assertTrue(PairQuotes(old).usesTwelve())
    }

    @Test fun onlyCompleteDailyClosesForRequestedPair() {
        val body = """{"meta":{"symbol":"USD/EUR"},"values":[{"datetime":"2025-01-03","close":"2"},{"datetime":"2025-01-02","close":"1"}]}"""
        assertEquals(listOf("2025-01-02" to 1.0, "2025-01-03" to 2.0), PairQuotes.parseHistory(body, "USD/EUR"))
        assertTrue(runCatching { PairQuotes.parseHistory(body, "EUR/USD") }.isFailure)
    }

    @Test fun manualReadsNeverFetchAndAutomaticSyncUsesChosenInterval() = runBlocking {
        var time = 1_000L
        var requests = 0
        var offline = false
        val store = PairQuotes(folder.root, { time }) { symbol, _ ->
            requests++
            if (offline) throw IOException()
            body(symbol)
        }
        store.saveKey(java.util.UUID.randomUUID().toString())
        assertNull(store.resolve("GBP/JPY", false))
        assertEquals(0, requests)
        val interval = 6L * 3_600_000
        store.resolve("GBP/JPY", true, interval, force = true)
        time += 600_000
        assertTrue(store.resolve("GBP/JPY", true, interval)!!.cached)
        assertEquals(1, requests)
        time += interval
        store.resolve("GBP/JPY", true, interval)
        assertEquals(2, requests)
        offline = true
        assertTrue(store.resolve("GBP/JPY", true, interval, force = true)!!.failed)
        val persisted = PairQuotes(folder.root).resolve("GBP/JPY", false)!!
        assertTrue(persisted.failed)
        assertEquals(1.25, persisted.quote.rate, 0.0)
    }

    @Test fun pairSwitchExpiryAndRestart() = runBlocking {
        var clock = 1234000L
        val calls = mutableListOf<String>()
        val quotes = PairQuotes(folder.root, { clock }) { symbol, _ ->
            calls.add(symbol)
            body(symbol)
        }
        quotes.saveKey(java.util.UUID.randomUUID().toString())
        assertFalse(quotes.resolve("GBP/EUR", true)!!.cached)
        assertFalse(quotes.resolve("EUR/GBP", true)!!.cached)
        clock += 299999
        assertTrue(quotes.resolve("GBP/EUR", true)!!.cached)
        assertEquals(2, calls.size)
        clock++
        assertFalse(quotes.resolve("GBP/EUR", true)!!.cached)
        assertEquals(3, calls.size)
        clock += 300000
        val restarted = PairQuotes(folder.root, { clock }) { _, _ -> throw IOException() }
        val saved = restarted.resolve("GBP/EUR", true)!!
        assertTrue(saved.cached)
        assertEquals(2.5, saved.quote.rate * 2, 0.0)
        assertNull(restarted.resolve("EUR/JPY", true))
    }
}
