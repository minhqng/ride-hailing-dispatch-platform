package dev.ridehailing.mobile.data.auth

import okhttp3.Authenticator

/**
 * Opaque refresh policy handed from the Identity wiring to the transport
 * composition. The internal OkHttp type stays inside :data so app-level code
 * never needs an OkHttp dependency.
 */
class AuthorizationRefresher internal constructor(
    internal val authenticator: Authenticator
)
