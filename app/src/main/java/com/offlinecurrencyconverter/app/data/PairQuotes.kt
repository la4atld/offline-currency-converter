package com.offlinecurrencyconverter.app.data

import com.google.gson.JsonParser
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneOffset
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
    val displayTime: String get() = FORMAT.format(Instant.ofEpochSecond(timestamp))

    companion object {
        private val FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC)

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

data class SelectedQuote(val quote: PairQuote, val cached: Boolean)

class PairQuotes(
    private val directory: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val fetch: (String, String) -> String? = ::fetchExchangeRate
) {
    private val keyFile = File(directory, "twelve-data-key")
    fun key() = if (keyFile.exists()) keyFile.readText() else ""
    fun saveKey(value: String) {
        if (value.isBlank()) Files.deleteIfExists(keyFile.toPath())
        else replace(keyFile, value.trim())
    }

    suspend fun resolve(symbol: String, allowNetwork: Boolean): SelectedQuote? = withContext(Dispatchers.IO) {
        if (!PAIR.matches(symbol) || symbol.substringBefore('/') == symbol.substringAfter('/')) return@withContext null
        // A pair lock also coalesces simultaneous requests from two converter screens.
        val lock = synchronized(locks) { locks.getOrPut(symbol) { Mutex() } }
        lock.withLock {
            val file = File(directory, "quote-" + symbol.replace('/', '-'))
            val cached = runCatching {
                val (received, body) = file.readText().split('\n', limit = 2)
                PairQuote.parse(body, symbol, received.toLong())
            }.getOrNull()
            if (allowNetwork && cached?.fresh(now()) != true) {
                try {
                    val key = key()
                    if (key.isNotEmpty() && key.all { it.code in 33..126 }) {
                        val body = fetch(symbol, key)
                        val received = now()
                        val quote = body?.let { PairQuote.parse(it, symbol, received) }
                        if (quote != null) {
                            val clean = """{"symbol":"$symbol","rate":${quote.rate},"timestamp":${quote.timestamp}}"""
                            replace(file, "$received\n$clean")
                            return@withLock SelectedQuote(quote, false)
                        }
                    }
                } catch (_: IOException) {
                    // Keep the last successful quote through transient network and disk failures.
                }
            }
            cached?.let { SelectedQuote(it, true) }
        }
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
