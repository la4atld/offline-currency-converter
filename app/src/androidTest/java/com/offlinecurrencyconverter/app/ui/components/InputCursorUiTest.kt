package com.offlinecurrencyconverter.app.ui.components

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextRange
import com.offlinecurrencyconverter.app.MainActivity
import org.junit.Rule
import org.junit.Test
import java.util.Locale

class InputCursorUiTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @OptIn(ExperimentalTestApi::class)
    @org.junit.Before
    fun waitForAmountField() {
        rule.waitUntilExactlyOneExists(hasTestTag("amount_input"), 30_000)
    }

    private fun assertInput(text: String, cursor: Int) {
        rule.onNodeWithTag("amount_input")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText,
                androidx.compose.ui.text.AnnotatedString(text)))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(cursor)))
    }

    @Test fun typingAcrossGroupingBoundariesKeepsCursorAtEnd() {
        val field = rule.onNodeWithTag("amount_input")
        field.performTextClearance()
        var raw = ""
        for (digit in "12345678") {
            raw += digit
            field.performTextInput(digit.toString())
            val expected = NumberFormatter.formatInput(raw, Locale.getDefault())
            assertInput(expected, expected.length)
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun editingInMiddlePreservesPosition() {
        val field = rule.onNodeWithTag("amount_input")
        field.performTextReplacement("1234")
        field.performTextInputSelection(TextRange(3))
        field.performTextInput("9")
        val expected = NumberFormatter.formatInput("12934", Locale.getDefault())
        assertInput(expected, 4)
    }

    @Test fun clearingThenTypingStartsAtEnd() {
        val field = rule.onNodeWithTag("amount_input")
        field.performTextReplacement("1234")
        field.performTextClearance()
        field.performTextInput("5")
        assertInput("5", 1)
    }
}
