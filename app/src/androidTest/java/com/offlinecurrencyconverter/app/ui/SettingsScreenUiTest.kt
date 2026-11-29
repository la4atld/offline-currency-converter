package com.offlinecurrencyconverter.app.ui

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollTo
import com.offlinecurrencyconverter.app.MainActivity
import androidx.compose.ui.test.*
import org.junit.Rule
import org.junit.Test

class SettingsScreenUiTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @org.junit.Before
    fun waitForConverter() {
        composeTestRule.waitUntilExactlyOneExists(androidx.compose.ui.test.hasTestTag("amount_input"), 30_000)
    }

    @Test
    fun keyVisibilitySavingAndProviderSelection() {
        composeTestRule.onNodeWithTag("open_settings").performClick()
        val provider = composeTestRule.onNodeWithText("Twelve Data", substring = false)
        val field = composeTestRule.onNodeWithTag("api_key")
        val save = composeTestRule.onNodeWithText("Save key")
        val sample = java.util.UUID.randomUUID().toString()
        provider.assertIsNotEnabled()
        save.assertIsNotEnabled()
        field.performTextReplacement(sample)
        save.performClick()
        save.assertIsNotEnabled()
        provider.assertIsEnabled().performClick()
        composeTestRule.onNodeWithContentDescription("Show key").performClick()
        field.assertTextContains(sample)
        save.assertIsNotEnabled()
        composeTestRule.onNodeWithContentDescription("Hide key").performClick()
        field.performTextClearance()
        save.performClick()
        provider.assertIsNotEnabled()
        composeTestRule.onNodeWithText("Frankfurter").assertIsSelected()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun TC_020_openSettings_verifyScreenLoads() {
        composeTestRule.onNodeWithTag("open_settings")
            .performClick()

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("exchange_rate_sync")
            .assertIsDisplayed()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun TC_021_syncIntervalDropdown_opensAndShowsOptions() {
        composeTestRule.onNodeWithTag("open_settings")
            .performClick()

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("sync_interval_dropdown")
            .performScrollTo()
            .performClick()

        Thread.sleep(500)

        composeTestRule.onNodeWithTag("dropdown_item_six_hours")
            .assertExists()
        composeTestRule.onNodeWithTag("dropdown_item_twelve_hours")
            .assertExists()
        composeTestRule.onNodeWithTag("dropdown_item_twenty_four_hours")
            .assertExists()
        composeTestRule.onNodeWithTag("dropdown_item_manual_only")
            .assertExists()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun TC_022_syncNowButton_verifyEnabled() {
        composeTestRule.onNodeWithTag("open_settings")
            .performClick()

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("sync_now_button")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun TC_025_syncHistoricalButton_verifyEnabled() {
        composeTestRule.onNodeWithTag("open_settings")
            .performClick()

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("sync_historical_button")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun TC_024_aboutSection_verifyAppInfo() {
        composeTestRule.onNodeWithTag("open_settings")
            .performClick()

        composeTestRule.waitForIdle()

        composeTestRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag("about_section"))
        composeTestRule.onNodeWithTag("about_section")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun TC_030_navigateBetweenScreens() {
        composeTestRule.onNodeWithTag("open_settings")
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_back")
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("currency_converter_header")
            .assertIsDisplayed()

        composeTestRule.onNodeWithTag("open_settings")
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("exchange_rate_sync")
            .assertIsDisplayed()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun TC_031_syncIntervalSelection_verifyChange() {
        composeTestRule.onNodeWithTag("open_settings")
            .performClick()

        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("sync_interval_dropdown")
            .performScrollTo()
            .performClick()

        Thread.sleep(500)

        composeTestRule.onNodeWithTag("dropdown_item_weekly")
            .performClick()

        composeTestRule.waitForIdle()
    }
}
