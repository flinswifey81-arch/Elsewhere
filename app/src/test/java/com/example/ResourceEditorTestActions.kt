package com.example

import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement

internal fun ComposeContentTestRule.replaceResourceText(label: String, text: String, legacyTag: String? = null) {
    if (BuildConfig.BUILD_TYPE == "phoneIntegration") {
        val openEditor = onNodeWithTag("open_long_text_$label")
        if (!openEditor.isDisplayed()) openEditor.performScrollTo()
        openEditor.performClick()
        onNodeWithTag("long_text_body").performTextReplacement(text)
        onNodeWithTag("long_text_done").performClick()
    } else {
        val field = legacyTag?.let { onNodeWithTag(it) } ?: onNodeWithText(label)
        if (!field.isDisplayed()) field.performScrollTo()
        field.performTextReplacement(text)
    }
}
