package dev.ridehailing.mobile.domain.driver


interface DriverSessionGrants {
    /** Called synchronously before a different principal can acquire upload authority. */
    fun addInvalidationListener(listener: (String?) -> Unit): () -> Unit = {}

    /** Adopted server grant epoch for the bound account; null when no grant is bound (fresh install or legacy seam). */
    suspend fun persistedSessionEpoch(): Long?

    suspend fun isCurrentGrantAuthorized(state: DriverState): Boolean {
        val epoch = persistedSessionEpoch() ?: return false
        return epoch > 0 && epoch == state.sessionEpoch && epoch !in retiredSessionEpochs()
    }

    /** Checked at dequeue and send; production checks owner, session and pending recovery. */
    suspend fun canUpload(sample: dev.ridehailing.mobile.domain.location.LocationSample): Boolean =
        sample.sessionEpoch !in retiredSessionEpochs()

    /** Server epochs known to be retired for this account; samples carrying them are suppressed client-side. */
    suspend fun retiredSessionEpochs(): Set<Long>
}
