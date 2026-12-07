package dev.ridehailing.mobile.presentation.account

import dev.ridehailing.mobile.domain.auth.AccountProfile
import dev.ridehailing.mobile.domain.auth.AccountProfileUpdate
import dev.ridehailing.mobile.domain.auth.AuthException
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * State-holder proofs for the account personal-information editor (docs/09 P1-2).
 *
 * The server is the only writer: these tests pin load/retry behaviour, the
 * prefill of drafts from the persisted profile, the local validation contract
 * (100-character name, E.164 phone, blank phone = clear), the save gate that
 * blocks a double submit, and the rule that a refused save keeps every typed
 * character instead of showing an optimistic success.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountProfileViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun profile(
        accountId: String = "rider-1",
        displayName: String? = "Ngọc Anh",
        phone: String? = "+84912345678",
        role: UserRole = UserRole.RIDER,
        approved: Boolean = true
    ) = AccountProfile(
        accountId = accountId,
        role = role,
        displayName = displayName,
        phone = phone,
        approved = approved
    )

    /**
     * Scripted Identity port. [updateGate] lets a test hold one write open and
     * prove that a second submit is refused while it is still in flight.
     */
    private class FakeAuthRepository(
        val readOutcomes: ArrayDeque<Result<AccountProfile>> = ArrayDeque(),
        val updateOutcomes: ArrayDeque<Result<AccountProfile>> = ArrayDeque()
    ) : AuthRepository {
        var readCalls = 0
        var updateCalls = 0
        val updates = mutableListOf<AccountProfileUpdate>()
        var updateGate: CompletableDeferred<Unit>? = null

        override suspend fun readProfile(): Result<AccountProfile> {
            readCalls++
            return readOutcomes.removeFirstOrNull()
                ?: Result.failure(AuthException("UNSCRIPTED", "No scripted profile read."))
        }

        override suspend fun updateProfile(update: AccountProfileUpdate): Result<AccountProfile> {
            updateCalls++
            updates.add(update)
            updateGate?.await()
            return updateOutcomes.removeFirstOrNull()
                ?: Result.failure(AuthException("UNSCRIPTED", "No scripted profile update."))
        }

        override suspend fun getSessionState(): SessionState = SessionState.Unauthenticated

        override suspend fun login(accountIdentifier: String): Result<UserRole> =
            Result.success(UserRole.RIDER)

        override suspend fun logout() = Unit
    }

    private fun content(viewModel: AccountProfileViewModel): AccountProfileUiState.Content {
        val state = viewModel.uiState.value
        assertTrue("expected Content but was $state", state is AccountProfileUiState.Content)
        return state as AccountProfileUiState.Content
    }

    private fun open(viewModel: AccountProfileViewModel): AccountEditorState.Open {
        val editor = content(viewModel).editor
        assertTrue("expected an open editor but was $editor", editor is AccountEditorState.Open)
        return editor as AccountEditorState.Open
    }

    private fun AccountProfileViewModel.editingProfile(): AccountProfileViewModel {
        onAction(AccountProfileUiAction.BeginEdit)
        return this
    }

    // --- load -----------------------------------------------------------------

    @Test
    fun `load success exposes content with the server profile`() = runTest {
        val repo = FakeAuthRepository(readOutcomes = ArrayDeque(listOf(Result.success(profile()))))

        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = content(viewModel)
        assertEquals(profile(), state.profile)
        assertEquals(AccountEditorState.Closed, state.editor)
        assertEquals(1, repo.readCalls)
    }

    @Test
    fun `retry after a load failure re-reads and settles on content`() = runTest {
        val repo = FakeAuthRepository(
            readOutcomes = ArrayDeque(
                listOf(
                    Result.failure(AuthException("SERVICE_DOWN", "unavailable")),
                    Result.success(profile())
                )
            )
        )

        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value is AccountProfileUiState.Error)

        viewModel.onAction(AccountProfileUiAction.Retry)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(profile(), content(viewModel).profile)
        assertEquals(2, repo.readCalls)
    }

    @Test
    fun `network failure on first load is a retryable error`() = runTest {
        val repo = FakeAuthRepository(
            readOutcomes = ArrayDeque(
                listOf(Result.failure(AuthException("NETWORK_UNAVAILABLE", "offline")))
            )
        )

        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is AccountProfileUiState.Error)
        val error = state as AccountProfileUiState.Error
        assertEquals("Không kết nối được máy chủ. Kiểm tra mạng và thử lại.", error.message)
        assertTrue(error.retryable)
    }

    @Test
    fun `an ended session is reported as a non-retryable error`() = runTest {
        val repo = FakeAuthRepository(
            readOutcomes = ArrayDeque(
                listOf(Result.failure(AuthException("UNAUTHENTICATED", "no session")))
            )
        )

        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        val error = viewModel.uiState.value as AccountProfileUiState.Error
        assertEquals("Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.", error.message)
        assertFalse(error.retryable)
    }

    @Test
    fun `a disabled account is reported as a non-retryable error`() = runTest {
        val repo = FakeAuthRepository(
            readOutcomes = ArrayDeque(
                listOf(Result.failure(AuthException("ACCOUNT_DISABLED", "locked")))
            )
        )

        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        val error = viewModel.uiState.value as AccountProfileUiState.Error
        assertEquals("Tài khoản đã bị khoá.", error.message)
        assertFalse(error.retryable)
    }

    @Test
    fun `an offline refresh keeps the settled profile instead of blanking it`() = runTest {
        val repo = FakeAuthRepository(
            readOutcomes = ArrayDeque(
                listOf(
                    Result.success(profile()),
                    Result.failure(AuthException("NETWORK_UNAVAILABLE", "offline"))
                )
            )
        )

        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(AccountProfileUiAction.Retry)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = content(viewModel)
        assertEquals(profile(), state.profile)
        assertEquals(AccountEditorState.Closed, state.editor)
    }

    // --- edit drafts ----------------------------------------------------------

    @Test
    fun `begin edit prefills both drafts from the persisted profile`() = runTest {
        val repo = FakeAuthRepository(readOutcomes = ArrayDeque(listOf(Result.success(profile()))))
        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(AccountProfileUiAction.BeginEdit)

        val editor = open(viewModel)
        assertEquals("Ngọc Anh", editor.nameDraft)
        assertEquals("+84912345678", editor.phoneDraft)
        assertEquals("Ngọc Anh", editor.initialName)
        assertEquals("+84912345678", editor.initialPhone)
        assertFalse(editor.isDirty)
        assertFalse(editor.canSave)
    }

    @Test
    fun `begin edit on a profile with no phone starts from an empty phone draft`() = runTest {
        val repo = FakeAuthRepository(
            readOutcomes = ArrayDeque(listOf(Result.success(profile(phone = null))))
        )
        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onAction(AccountProfileUiAction.BeginEdit)

        assertEquals("", open(viewModel).phoneDraft)
    }

    @Test
    fun `cancel edit discards drafts and never writes to the server`() = runTest {
        val repo = FakeAuthRepository(readOutcomes = ArrayDeque(listOf(Result.success(profile()))))
        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.editingProfile()
        viewModel.onAction(AccountProfileUiAction.NameChanged("Tên đã gõ"))
        viewModel.onAction(AccountProfileUiAction.CancelEdit)

        val state = content(viewModel)
        assertEquals(AccountEditorState.Closed, state.editor)
        assertEquals(profile(), state.profile)
        assertEquals(0, repo.updateCalls)

        // Re-opening starts from the persisted values, not the discarded draft.
        viewModel.onAction(AccountProfileUiAction.BeginEdit)
        assertEquals("Ngọc Anh", open(viewModel).nameDraft)
    }

    // --- validation -----------------------------------------------------------

    @Test
    fun `a display name longer than one hundred characters is a field error`() = runTest {
        val repo = FakeAuthRepository(readOutcomes = ArrayDeque(listOf(Result.success(profile()))))
        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.editingProfile()

        viewModel.onAction(AccountProfileUiAction.NameChanged("a".repeat(101)))

        val editor = open(viewModel)
        assertEquals("Tên hiển thị tối đa 100 ký tự.", editor.nameError)
        assertFalse(editor.canSave)

        // The boundary itself is still accepted: only >100 is rejected.
        viewModel.onAction(AccountProfileUiAction.NameChanged("b".repeat(100)))
        assertNull(open(viewModel).nameError)
    }

    @Test
    fun `a phone that is not E 164 is a field error`() = runTest {
        val repo = FakeAuthRepository(readOutcomes = ArrayDeque(listOf(Result.success(profile()))))
        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.editingProfile()

        listOf("0912345678", "+0912345678", "+84 912345678", "+849123", "abc", "+8491234567890123")
            .forEach { invalid ->
                viewModel.onAction(AccountProfileUiAction.PhoneChanged(invalid))
                assertEquals(
                    "violates E.164 but was accepted: $invalid",
                    "Số điện thoại phải ở dạng quốc tế, ví dụ +84912345678.",
                    open(viewModel).phoneError
                )
                assertFalse(open(viewModel).canSave)
            }

        viewModel.onAction(AccountProfileUiAction.PhoneChanged("+84912345678"))
        assertNull(open(viewModel).phoneError)
    }

    @Test
    fun `a blank phone is allowed and saving it sends an explicit clear`() = runTest {
        val repo = FakeAuthRepository(
            readOutcomes = ArrayDeque(listOf(Result.success(profile()))),
            updateOutcomes = ArrayDeque(
                listOf(Result.success(profile(phone = null)))
            )
        )
        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.editingProfile()

        viewModel.onAction(AccountProfileUiAction.PhoneChanged("   "))

        val editor = open(viewModel)
        assertNull("a blank phone means clear, not a format error", editor.phoneError)
        assertTrue(editor.canSave)

        viewModel.onAction(AccountProfileUiAction.Save)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, repo.updateCalls)
        val update = repo.updates.single()
        assertNull(update.phone)
        assertTrue(update.clearPhone)
        assertFalse(update.clearDisplayName)
    }

    // --- save gate ------------------------------------------------------------

    @Test
    fun `can save is false without a change and true once a field changes`() = runTest {
        val repo = FakeAuthRepository(readOutcomes = ArrayDeque(listOf(Result.success(profile()))))
        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.editingProfile()

        assertFalse(open(viewModel).canSave)

        viewModel.onAction(AccountProfileUiAction.NameChanged("Ngọc Anh"))
        assertFalse("an identical draft is not a change", open(viewModel).canSave)

        viewModel.onAction(AccountProfileUiAction.NameChanged("Ngọc Anh 2"))
        assertTrue(open(viewModel).canSave)
    }

    @Test
    fun `can save is false while a write is in flight`() = runTest {
        val repo = FakeAuthRepository(
            readOutcomes = ArrayDeque(listOf(Result.success(profile()))),
            updateOutcomes = ArrayDeque(listOf(Result.success(profile(displayName = "Mới"))))
        )
        repo.updateGate = CompletableDeferred()
        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.editingProfile()
        viewModel.onAction(AccountProfileUiAction.NameChanged("Mới"))

        viewModel.onAction(AccountProfileUiAction.Save)
        testDispatcher.scheduler.runCurrent()

        val editor = open(viewModel)
        assertTrue(editor.saving)
        assertFalse(editor.canSave)

        repo.updateGate?.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("Mới", content(viewModel).profile.displayName)
    }

    @Test
    fun `a second save while one is in flight issues no second repository call`() = runTest {
        val repo = FakeAuthRepository(
            readOutcomes = ArrayDeque(listOf(Result.success(profile()))),
            updateOutcomes = ArrayDeque(
                listOf(Result.success(profile(displayName = "Mới")))
            )
        )
        repo.updateGate = CompletableDeferred()
        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.editingProfile()
        viewModel.onAction(AccountProfileUiAction.NameChanged("Mới"))

        viewModel.onAction(AccountProfileUiAction.Save)
        testDispatcher.scheduler.runCurrent()
        viewModel.onAction(AccountProfileUiAction.Save)
        testDispatcher.scheduler.runCurrent()

        assertEquals(1, repo.updateCalls)

        repo.updateGate?.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, repo.updateCalls)
        assertEquals(AccountEditorState.Closed, content(viewModel).editor)
    }

    @Test
    fun `save with a field error never reaches the server`() = runTest {
        val repo = FakeAuthRepository(readOutcomes = ArrayDeque(listOf(Result.success(profile()))))
        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.editingProfile()
        viewModel.onAction(AccountProfileUiAction.PhoneChanged("0912345678"))

        viewModel.onAction(AccountProfileUiAction.Save)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(0, repo.updateCalls)
        assertTrue(open(viewModel).phoneError != null)
    }

    // --- save outcome ---------------------------------------------------------

    @Test
    fun `save success adopts the server profile and closes the editor`() = runTest {
        val persisted = profile(displayName = "Tên máy chủ", phone = "+84987654321")
        val repo = FakeAuthRepository(
            readOutcomes = ArrayDeque(listOf(Result.success(profile()))),
            updateOutcomes = ArrayDeque(listOf(Result.success(persisted)))
        )
        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.editingProfile()
        viewModel.onAction(AccountProfileUiAction.NameChanged("Tên đã gõ"))
        viewModel.onAction(AccountProfileUiAction.PhoneChanged("+84987654321"))

        viewModel.onAction(AccountProfileUiAction.Save)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = content(viewModel)
        assertEquals("the server answer is the new truth", persisted, state.profile)
        assertEquals(AccountEditorState.Closed, state.editor)

        val update = repo.updates.single()
        assertEquals("Tên đã gõ", update.displayName)
        assertEquals("+84987654321", update.phone)
        assertFalse(update.clearDisplayName)
        assertFalse(update.clearPhone)
    }

    @Test
    fun `a refused save keeps every typed character and shows no success`() = runTest {
        val repo = FakeAuthRepository(
            readOutcomes = ArrayDeque(listOf(Result.success(profile()))),
            updateOutcomes = ArrayDeque(
                listOf(Result.failure(AuthException("INVALID_REQUEST", "rejected")))
            )
        )
        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.editingProfile()
        viewModel.onAction(AccountProfileUiAction.NameChanged("Tên đã gõ"))
        viewModel.onAction(AccountProfileUiAction.PhoneChanged("+84987654321"))

        viewModel.onAction(AccountProfileUiAction.Save)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = content(viewModel)
        assertEquals("a rejected save must not replace the profile", profile(), state.profile)
        val editor = open(viewModel)
        assertEquals("Tên đã gõ", editor.nameDraft)
        assertEquals("+84987654321", editor.phoneDraft)
        assertEquals("Thông tin chưa hợp lệ. Vui lòng kiểm tra lại.", editor.saveError)
        assertFalse(editor.saving)
        assertTrue("the corrected draft can be retried", editor.canSave)
    }

    @Test
    fun `a phone owned by another account surfaces the duplicate phone message`() = runTest {
        val repo = FakeAuthRepository(
            readOutcomes = ArrayDeque(listOf(Result.success(profile()))),
            updateOutcomes = ArrayDeque(
                listOf(Result.failure(AuthException("PHONE_ALREADY_IN_USE", "409")))
            )
        )
        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.editingProfile()
        viewModel.onAction(AccountProfileUiAction.PhoneChanged("+84900000000"))

        viewModel.onAction(AccountProfileUiAction.Save)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            "Số điện thoại này đã thuộc một tài khoản khác.",
            open(viewModel).saveError
        )
        assertEquals(profile(), content(viewModel).profile)
    }

    @Test
    fun `an offline save reports that the change was not stored`() = runTest {
        val repo = FakeAuthRepository(
            readOutcomes = ArrayDeque(listOf(Result.success(profile()))),
            updateOutcomes = ArrayDeque(
                listOf(Result.failure(AuthException("NETWORK_UNAVAILABLE", "offline")))
            )
        )
        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.editingProfile()
        viewModel.onAction(AccountProfileUiAction.NameChanged("Tên đã gõ"))

        viewModel.onAction(AccountProfileUiAction.Save)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(
            "Không kết nối được máy chủ. Thay đổi chưa được lưu.",
            open(viewModel).saveError
        )
    }

    @Test
    fun `editing a field clears the previous save error`() = runTest {
        val repo = FakeAuthRepository(
            readOutcomes = ArrayDeque(listOf(Result.success(profile()))),
            updateOutcomes = ArrayDeque(
                listOf(Result.failure(AuthException("PHONE_ALREADY_IN_USE", "409")))
            )
        )
        val viewModel = AccountProfileViewModel(repo)
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.editingProfile()
        viewModel.onAction(AccountProfileUiAction.PhoneChanged("+84900000000"))
        viewModel.onAction(AccountProfileUiAction.Save)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(open(viewModel).saveError != null)

        viewModel.onAction(AccountProfileUiAction.PhoneChanged("+84900000001"))

        assertNull(open(viewModel).saveError)
    }
}
