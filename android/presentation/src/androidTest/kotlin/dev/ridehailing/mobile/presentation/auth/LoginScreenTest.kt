package dev.ridehailing.mobile.presentation.auth

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Instrumented Compose UI tests for the Auth screen shell (D-W02-08, D-W02-09).
 * Uses semantics/text selectors; verifies state rendering and action dispatch.
 */
class LoginScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun loginScreen_initialState_displaysHeaderAndDisabledButton() {
        composeTestRule.setContent {
            RideHailingTheme {
                LoginScreenContent(
                    uiState = AuthUiState.Content(accountIdentifier = "", isSubmitEnabled = false),
                    onAction = {}
                )
            }
        }

        composeTestRule.onNodeWithText("tới").assertExists()
        // The redesigned login page shows "Đăng nhập" both as a heading and on
        // the CTA. The submit control is the clickable node with that text.
        composeTestRule.onNode(hasText("Đăng nhập") and hasClickAction())
            .assertExists()
            .assertIsNotEnabled()
    }

    @Test
    fun loginScreen_withInput_enablesSubmitButton() {
        var submitted = false

        composeTestRule.setContent {
            RideHailingTheme {
                LoginScreenContent(
                    uiState = AuthUiState.Content(accountIdentifier = "rider-101", isSubmitEnabled = true),
                    onAction = { action ->
                        if (action is AuthUiAction.SubmitLogin) {
                            submitted = true
                        }
                    }
                )
            }
        }

        val button = composeTestRule.onNode(hasText("Đăng nhập") and hasClickAction())
        button.assertExists().assertIsEnabled().assertHasClickAction()
        button.performClick()

        assertTrue("Clicking Sign In button must emit SubmitLogin action", submitted)
    }

    @Test
    fun loginScreen_loadingState_showsProgressIndicator() {
        composeTestRule.setContent {
            RideHailingTheme {
                LoginScreenContent(
                    uiState = AuthUiState.Loading,
                    onAction = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Đang xác thực phiên.").assertExists()
    }

    @Test
    fun loginScreen_errorState_showsErrorMessageAndRetryAction() {
        var retried = false

        composeTestRule.setContent {
            RideHailingTheme {
                LoginScreenContent(
                    uiState = AuthUiState.Error(
                        message = "Authentication service unavailable",
                        canRetry = true
                    ),
                    onAction = { action ->
                        if (action is AuthUiAction.Retry) {
                            retried = true
                        }
                    }
                )
            }
        }

        composeTestRule.onNodeWithText("Không thể đăng nhập").assertExists()
        composeTestRule.onNodeWithText("Authentication service unavailable").assertExists()
        composeTestRule.onNodeWithText("Thử lại").assertExists().performClick()

        assertTrue("Clicking Retry must emit Retry action", retried)
    }
}
