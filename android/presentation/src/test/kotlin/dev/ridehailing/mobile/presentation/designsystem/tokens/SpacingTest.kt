package dev.ridehailing.mobile.presentation.designsystem.tokens

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class SpacingTest {
    @Test
    fun `spacing tokens have expected values`() {
        assertEquals(4.dp, Spacing.extraSmall)
        assertEquals(8.dp, Spacing.small)
        assertEquals(16.dp, Spacing.medium)
        assertEquals(24.dp, Spacing.large)
        assertEquals(32.dp, Spacing.extraLarge)
    }
}
