package dev.ridehailing.mobile.data.notification

/**
 * Debug/local-only [PushTokenSource]: there is no Firebase project or
 * `google-services.json` yet, so no real FCM token can be minted.
 *
 * Lives in the `debug` source set and is therefore absent from release builds.
 * [token] is a seam for manual QA and tests; it must never contain a real
 * production token.
 */
class FakePushTokenSource(initialToken: String? = null) : PushTokenSource {

    var token: String? = initialToken

    override suspend fun currentToken(): String? = token
}
