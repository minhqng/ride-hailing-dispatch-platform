package dev.ridehailing.mobile.presentation.auth

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
        // The redesigned login page uses a welcome headline; "Đăng nhập" is the
        // submit control, selected here by its text and click action.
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

    @Test
    fun loginScreen_registerLink_dispatchesNavigation() {
        var navigated = false

        composeTestRule.setContent {
            RideHailingTheme {
                LoginScreenContent(
                    uiState = AuthUiState.Content(),
                    onAction = {},
                    onNavigateToRegister = { navigated = true }
                )
            }
        }

        composeTestRule
            .onNodeWithContentDescription("Mở màn hình đăng ký tài khoản")
            .assertExists()
            .assertHasClickAction()
            .performClick()

        assertTrue("Register link must request registration navigation", navigated)
    }

    @Test
    fun loginScreen_passwordFieldOffersAccessibleVisibilityToggle() {
        composeTestRule.setContent {
            RideHailingTheme {
                LoginScreenContent(
                    uiState = AuthUiState.Content(password = "secret"),
                    onAction = {}
                )
            }
        }

        composeTestRule.onNodeWithContentDescription("Hiện mật khẩu").assertExists().performClick()
        composeTestRule.onNodeWithContentDescription("Ẩn mật khẩu").assertExists()
    }

    @Test
    fun loginScreen_pendingDriver_showsWaitingCardAndActions() {
        var lastAction: AuthUiAction? = null

        composeTestRule.setContent {
            RideHailingTheme {
                LoginScreenContent(
                    uiState = AuthUiState.DriverPendingApproval(displayName = "Anh"),
                    onAction = { lastAction = it }
                )
            }
        }

        composeTestRule.onNodeWithText("Hồ sơ tài xế đang chờ duyệt").assertExists()
        composeTestRule.onNodeWithText("Đang chờ duyệt").assertExists()
        composeTestRule.onNodeWithText("Kiểm tra lại").assertExists().performClick()
        assertTrue(lastAction is AuthUiAction.CheckApproval)

        composeTestRule.onNodeWithText("Đăng xuất").assertExists().performClick()
        assertTrue(lastAction is AuthUiAction.Logout)
    }
}
