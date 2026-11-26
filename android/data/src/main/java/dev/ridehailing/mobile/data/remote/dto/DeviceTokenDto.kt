package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/**
 * Device registration wire body (Notification `DeviceRegistration` record).
 * Only the push token travels in JSON; Rider/Driver identity comes from the JWT.
 */
@Serializable
data class DeviceTokenRequest(val token: String)
