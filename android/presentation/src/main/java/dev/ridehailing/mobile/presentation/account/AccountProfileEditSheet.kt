package dev.ridehailing.mobile.presentation.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.domain.auth.AccountProfile
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.toi.ToiBrand

/**
 * Personal-information editor for both roles.
 *
 * Prefilled from the persisted profile, it distinguishes the read-only login
 * identity from the editable contact values, keeps the action bar above the
 * keyboard, and stays open with the user's text when a save fails.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountProfileEditSheet(
    profile: AccountProfile,
    editor: AccountEditorState.Open,
    onAction: (AccountProfileUiAction) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color.White,
        contentColor = ToiBrand.Navy,
        scrimColor = Color.Black.copy(alpha = 0.38f),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { BottomSheetDefaults.DragHandle(color = ToiBrand.Line) }
    ) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp)
        ) {
            Text(
                text = "THÔNG TIN CÁ NHÂN",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Chỉnh sửa thông tin",
                style = MaterialTheme.typography.titleLarge,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 2.dp)
            )
            Text(
                text = "Thay đổi được lưu trên máy chủ TỚI và áp dụng cho mọi thiết bị.",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted,
                modifier = Modifier.padding(top = 4.dp)
            )

            Spacer(modifier = Modifier.height(16.dp))

            ReadOnlyIdentityRow(
                label = if (profile.role == dev.ridehailing.mobile.domain.auth.UserRole.DRIVER) {
                    "Tài khoản đăng nhập (tài xế)"
                } else {
                    "Tài khoản đăng nhập (hành khách)"
                },
                value = profile.accountId
            )

            Spacer(modifier = Modifier.height(16.dp))

            OutlinedTextField(
                value = editor.nameDraft,
                onValueChange = { onAction(AccountProfileUiAction.NameChanged(it)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("profile-name-field")
                    .semantics { contentDescription = "Họ và tên" },
                label = { Text(text = "Họ và tên") },
                singleLine = true,
                enabled = !editor.saving,
                isError = editor.nameError != null,
                supportingText = editor.nameError?.let { message ->
                    { Text(text = message) }
                },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Next
                )
            )

            Spacer(modifier = Modifier.height(12.dp))

            OutlinedTextField(
                value = editor.phoneDraft,
                onValueChange = { onAction(AccountProfileUiAction.PhoneChanged(it)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("profile-phone-field")
                    .semantics { contentDescription = "Số điện thoại" },
                label = { Text(text = "Số điện thoại") },
                placeholder = { Text(text = "+84912345678") },
                singleLine = true,
                enabled = !editor.saving,
                isError = editor.phoneError != null,
                supportingText = {
                    Text(
                        text = editor.phoneError
                            ?: "Dùng dạng quốc tế, ví dụ +84912345678. Để trống nếu không muốn lưu."
                    )
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Phone,
                    imeAction = ImeAction.Done
                )
            )

            editor.saveError?.let { message ->
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("profile-save-error")
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 640.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { onAction(AccountProfileUiAction.CancelEdit) },
                    modifier = Modifier
                        .heightIn(min = 56.dp)
                        .weight(1f),
                    enabled = !editor.saving
                ) {
                    Text(text = "Huỷ")
                }
                PrimaryButton(
                    text = if (editor.saving) "Đang lưu…" else "Lưu thay đổi",
                    onClick = { onAction(AccountProfileUiAction.Save) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("profile-save-button"),
                    enabled = editor.canSave,
                    isLoading = editor.saving
                )
            }
        }
    }
}

@Composable
private fun ReadOnlyIdentityRow(label: String, value: String) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = ToiBrand.Muted,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyLarge,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Medium
        )
        Text(
            text = "Không thể thay đổi — đây là định danh đăng nhập.",
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted
        )
    }
}
