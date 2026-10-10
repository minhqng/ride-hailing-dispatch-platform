package dev.ridehailing.mobile.data.location

import android.content.ContextWrapper
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Test

class AndroidLocationServicesCheckerTest {

    private class TestContext : ContextWrapper(null)

    @Test
    fun isLocationEnabled_nullLocationManager_returnsFalse() = runTest {
        val checker = AndroidLocationServicesChecker(
            context = TestContext(),
            locationManagerProvider = { null }
        )
        assertFalse(checker.isLocationEnabled())
    }
}
