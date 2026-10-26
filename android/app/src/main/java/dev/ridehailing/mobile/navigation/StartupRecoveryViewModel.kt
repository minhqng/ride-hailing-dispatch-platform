package dev.ridehailing.mobile.navigation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.auth.SessionProvider
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.presentation.startup.StartupRecoveryCoordinator
import dev.ridehailing.mobile.presentation.startup.StartupRecoveryPlan
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** One cold-start read, retained across Activity recreation. No business commands. */
class StartupRecoveryViewModel(
    private val coordinator: StartupRecoveryCoordinator
) : ViewModel() {
    private val _plan = MutableStateFlow<StartupRecoveryPlan?>(null)
    val plan = _plan.asStateFlow()
    private val _navigationApplied = MutableStateFlow(false)
    val navigationApplied = _navigationApplied.asStateFlow()

    init {
        viewModelScope.launch {
            _plan.value = coordinator.resolveStartupDestination()
        }
    }

    suspend fun validateForNavigation(plan: StartupRecoveryPlan): StartupRecoveryPlan =
        coordinator.validateForNavigation(plan)

    fun markNavigationApplied() {
        _navigationApplied.value = true
    }

    class Factory(
        private val sessionProvider: SessionProvider,
        private val recoveryPreferencesRepository: RecoveryPreferencesRepository,
        private val tripRepository: TripRepository,
        private val driverRepository: DriverRepository
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(StartupRecoveryViewModel::class.java))
            @Suppress("UNCHECKED_CAST")
            return StartupRecoveryViewModel(
                StartupRecoveryCoordinator(
                    sessionProvider,
                    recoveryPreferencesRepository,
                    tripRepository,
                    driverRepository
                )
            ) as T
        }
    }
}
