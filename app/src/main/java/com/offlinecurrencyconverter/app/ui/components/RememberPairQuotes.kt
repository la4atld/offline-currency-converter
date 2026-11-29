package com.offlinecurrencyconverter.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.offlinecurrencyconverter.app.data.PairQuotes

@Composable
fun rememberPairQuotes(): PairQuotes {
    val directory = LocalContext.current.noBackupFilesDir
    return remember(directory) { PairQuotes(directory) }
}
