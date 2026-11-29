package com.offlinecurrencyconverter.app.data

import com.google.gson.JsonParser
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

data class PairQuote(val symbol: String, val rate: Double, val timestamp: Long, val fetched: Long) {
    fun fresh(now: Long) = now >= fetched && now - fetched < 300_000
    val displayTime: String get() = localTime(timestamp * 1000)

    companion object {
        fun localTime(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss O", java.util.Locale.ENGLISH).withZone(zone).format(Instant.ofEpochMilli(millis))

        fun parse(body: String, symbol: String, fetched: Long): PairQuote? = runCatching {
            val json = JsonParser.parseString(body).asJsonObject
            require(json.get("symbol").asString == symbol)
            val rate = json.get("rate").asDouble
            val timestamp = json.get("timestamp").asString.toLong()
            require(rate.isFinite() && rate > 0 && timestamp in 1..253402300799L)
            PairQuote(symbol, rate, timestamp, fetched)
        }.getOrNull()
    }
}

data class SelectedQuote(val quote: PairQuote, val cached: Boolean, val failed: Boolean = false)

class PairQuotes(
    private val directory: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val fetch: (String, String) -> String? = ::fetchExchangeRate
) {
    private val keyFile = File(directory, "twelve-data-key")
    fun key() = if (keyFile.exists()) keyFile.readText() else ""
    private val selection = File(directory, "rate-provider")
    fun usesTwelve(): Boolean = key().isNotEmpty() && (!selection.exists() || selection.readText() == "twelve")
    fun selectTwelve(enabled: Boolean) = replace(selection, if (enabled && key().isNotEmpty()) "twelve" else "frankfurter")

    fun saveKey(value: String) {
        if (value.isBlank() || key().isEmpty()) selectTwelve(false)
        if (value.isBlank()) Files.deleteIfExists(keyFile.toPath())
        else replace(keyFile, value.trim())
    }

    suspend fun resolve(symbol: String, allowNetwork: Boolean, interval: Long = 300_000, force: Boolean = false): SelectedQuote? = withContext(Dispatchers.IO) {
        if (!PAIR.matches(symbol) || symbol.substringBefore('/') == symbol.substringAfter('/')) return@withContext null
        // A pair lock also coalesces simultaneous requests from two converter screens.
        val lock = synchronized(locks) { locks.getOrPut(symbol) { Mutex() } }
        lock.withLock {
            val file = File(directory, "quote-" + symbol.replace('/', '-'))
            val failed = File(directory, file.name + "-failed")
            val cached = runCatching {
                val (received, body) = file.readText().split('\n', limit = 2)
                PairQuote.parse(body, symbol, received.toLong())
            }.getOrNull()
            val refresh = allowNetwork && (force || cached == null || now() - cached.fetched !in 0L until maxOf(interval, 300_000L))
            if (refresh) {
                try {
                    val key = key()
                    if (key.isNotEmpty() && key.all { it.code in 33..126 }) {
                        val body = fetch(symbol, key)
                        val received = now()
                        val quote = body?.let { PairQuote.parse(it, symbol, received) }
                        if (quote != null) {
                            val clean = """{"symbol":"$symbol","rate":${quote.rate},"timestamp":${quote.timestamp}}"""
                            replace(file, "$received\n$clean")
                            failed.delete()
                            return@withLock SelectedQuote(quote, false)
                        }
                    }
                } catch (_: IOException) {
                    // Keep the last successful quote through transient network and disk failures.
                }
            }
            if (refresh && cached != null) failed.createNewFile()
            cached?.let { SelectedQuote(it, true, failed.exists()) }
        }
    }

    data class History(val points: List<Pair<String, Double>>, val failed: Boolean = false)

    suspend fun history(symbol: String, allowNetwork: Boolean, interval: Long, force: Boolean = false): History = withContext(Dispatchers.IO) {
        if (!PAIR.matches(symbol) || symbol.substringBefore('/') == symbol.substringAfter('/')) return@withContext History(emptyList())
        val lock = synchronized(locks) { locks.getOrPut("history-$symbol") { Mutex() } }
        lock.withLock {
            val file = File(directory, "history-" + symbol.replace('/', '-'))
            val cached = runCatching {
                val lines = file.readLines()
                lines.first().toLong() to lines.drop(1).map {
                    it.substringBefore(' ') to it.substringAfter(' ').toDouble()
                }
            }.getOrNull()
            if (!allowNetwork || (!force && cached != null && now() - cached.first in 0L until maxOf(interval, 300_000L))) {
                return@withLock History(cached?.second.orEmpty())
            }
            val points = runCatching {
                val url = "https://api.twelvedata.com/time_series".toHttpUrl().newBuilder()
                    .addQueryParameter("symbol", symbol).addQueryParameter("interval", "1day")
                    .addQueryParameter("outputsize", "91").addQueryParameter("timezone", "UTC").build()
                val request = Request.Builder().url(url).header("Authorization", "apikey ${key()}").build()
                val body = client.newCall(request).execute().use { check(it.isSuccessful); it.body.string() }
                parseHistory(body, symbol)
            }.getOrNull()
            if (points == null) History(cached?.second.orEmpty(), true) else {
                replace(file, now().toString() + "\n" + points.joinToString("\n") { "${it.first} ${it.second}" })
                History(points)
            }
        }
    }

    private val frankFailure get() = File(directory, "frankfurter-refresh-failed")
    fun frankFailed() = frankFailure.exists()
    fun markFrankResult(success: Boolean) {
        if (success) frankFailure.delete() else frankFailure.createNewFile()
    }

    private fun replace(file: File, text: String) {
        val tmp = File.createTempFile("fx-", ".tmp", directory)
        try {
            tmp.writeText(text)
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            tmp.delete()
        }
    }

    companion object {
        fun parseHistory(body: String, symbol: String): List<Pair<String, Double>> {
            val json = JsonParser.parseString(body).asJsonObject
            require(json.getAsJsonObject("meta").get("symbol").asString == symbol)
            val today = java.time.LocalDate.now(java.time.ZoneOffset.UTC)
            return json.getAsJsonArray("values").map {
                val row = it.asJsonObject
                val date = java.time.LocalDate.parse(row.get("datetime").asString)
                val close = row.get("close").asDouble
                require(close.isFinite() && close > 0)
                date to close
            }.filter { it.first < today }.sortedBy { it.first }.takeLast(90)
                .map { it.first.toString() to it.second }.also { require(it.isNotEmpty()) }
        }
        private val PAIR = Regex("[A-Z]{3}/[A-Z]{3}")
        private val locks = mutableMapOf<String, Mutex>()
    }
}

private val client = OkHttpClient.Builder().followRedirects(false).build()

private fun fetchExchangeRate(symbol: String, key: String): String? {
    val url = "https://api.twelvedata.com/exchange_rate".toHttpUrl().newBuilder()
        .addQueryParameter("symbol", symbol).build()
    val request = Request.Builder().url(url).header("Authorization", "apikey $key").build()
    return client.newCall(request).execute().use { if (it.isSuccessful) it.body?.string() else null }
}
