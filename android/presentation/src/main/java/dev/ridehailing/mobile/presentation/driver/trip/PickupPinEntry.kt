package dev.ridehailing.mobile.presentation.driver.trip

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Driver pickup PIN entry (D-W12-02 / D-W12-10 / D-W12-12).
 *
 * Durable invariants:
 * - The PIN is a one-time, assignment-bound challenge secret (RHI-029). It lives only in
 *   transient composition state: never saved state, persistence, navigation arguments,
 *   ViewModel state, logs, or telemetry (ARCH-RH-016). Changing [resetKey] (assignment or
 *   session context) discards it; it never survives process recreation.
 * - [onSubmit] is a presentation event only. Verification is server-authoritative
 *   (ARCH-RH-016); this component never produces a verified state and never enables
 *   StartTrip (RHI-022, RHI-030). The owning layer must call VerifyPickupPin and apply the
 *   server outcome.
 * - [expectedLength] is supplied by the owning layer from the pickup challenge contract;
 *   no PIN length policy is invented here.
 *
 * System-bar insets are owned by the host scaffold; only IME padding is applied here so
 * the submit action stays reachable while the keyboard is visible (D-W12-10).
 */
@Composable
fun PickupPinEntry(
    expectedLength: Int,
    onSubmit: (String) -> Unit,
    modifier: Modifier = Modifier,
    resetKey: Any? = null,
    enabled: Boolean = true,
    errorMessage: String? = null
) {
    require(expectedLength > 0) { "expectedLength must come from the challenge contract and be positive" }

    var pin by remember(resetKey) { mutableStateOf("") }
    // A repeated tap on the same completed PIN cannot emit concurrent submissions.
    // Editing the PIN or changing the assignment/session key re-arms the action.
    var dispatchedPin by remember(resetKey, enabled) { mutableStateOf<String?>(null) }

    fun submitIfComplete() {
        if (enabled && pin.length == expectedLength && pin != dispatchedPin) {
            dispatchedPin = pin
            onSubmit(pin)
        }
    }

    Column(
        modifier = modifier.imePadding(),
        verticalArrangement = Arrangement.spacedBy(Spacing.small)
    ) {
        SectionCard(contentSpacing = Spacing.small) {
            OutlinedTextField(
                value = pin,
                onValueChange = { input ->
                    pin = input.filter { it in '0'..'9' }.take(expectedLength)
                    if (pin != dispatchedPin) dispatchedPin = null
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("pickup_pin_input"),
                enabled = enabled,
                colors = OutlinedTextFieldDefaults.colors(
                    disabledTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    disabledSupportingTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                label = { Text("Mã PIN đón khách") },
                supportingText = {
                    Text(errorMessage ?: "Nhập mã PIN của hành khách để xác minh trước khi bắt đầu.")
                },
                isError = errorMessage != null,
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = { submitIfComplete() })
            )
            Text(
                text = "Đã nhập ${pin.length}/$expectedLength chữ số",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("pickup_pin_progress")
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.small)
            ) {
                TextButton(
                    onClick = { pin = ""; dispatchedPin = null },
                    enabled = enabled && pin.isNotEmpty(),
                    colors = ButtonDefaults.textButtonColors(
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("pickup_pin_clear")
                ) {
                    Text("Xoá")
                }
                PrimaryButton(
                    text = "Gửi mã PIN",
                    onClick = { submitIfComplete() },
                    enabled = enabled && pin.length == expectedLength,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("pickup_pin_submit")
                )
            }
        }
    }
}
