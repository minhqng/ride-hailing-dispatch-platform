package dev.ridehailing.mobile.data.auth

/**
 * The one bounded diagnostic vocabulary for the auth lifecycle.
 *
 * Why a fixed code set: the only questions this subsystem ever needs answered
 * from a device log are "did a request leave without a credential", "did the
 * single refresh attempt run", and "which bounded condition stopped it". A free
 * text message answers none of those consistently, and every one of them can be
 * answered without exposing session material.
 *
 * Rules:
 * - Codes only. Never a token, a refresh token, a header value, an account
 *   identifier, a request URL or a response body.
 * - A status code may be appended (`refresh:rejected-401`): it is protocol
 *   metadata, not session material.
 * - Emitting is best effort: a diagnostic failure must never change a decision,
 *   which is why the default sink swallows its own errors (the platform logging
 *   facade is not available to plain JVM unit tests either).
 */
internal object AuthDiagnostics {
    const val TAG = "AuthRefresh"

    /** A credential read found no session; the request therefore carried none. */
    const val ATTACH_NO_SESSION = "attach:no-session"

    /** The stored access token had already expired when a credential was built. */
    const val ATTACH_EXPIRED_REFRESHING = "attach:expired-refreshing"

    /** The pre-attach refresh produced nothing; the expired token is still sent. */
    const val ATTACH_EXPIRED_FALLBACK = "attach:expired-refresh-failed"

    /** The token store threw while reading; the session is unreadable right now. */
    const val STORE_READ_FAILED = "store:read-failed"

    /** A refresh attempt found no stored session. */
    const val REFRESH_NO_SESSION = "refresh:no-session"

    /** The refresh credential itself is expired; local state is discarded. */
    const val REFRESH_CREDENTIAL_EXPIRED = "refresh:credential-expired"

    /** The refresh call threw: transport failure with no server answer. */
    const val REFRESH_TRANSPORT_FAILED = "refresh:transport-failed"

    /** The refresh call was answered but produced no usable token. */
    const val REFRESH_UNUSABLE_RESPONSE = "refresh:unusable-response"

    /** The refresh call produced a replacement session. */
    const val REFRESH_ROTATED = "refresh:rotated"

    /** The refresh was answered with a non-2xx status; [code] is that status. */
    fun refreshRejected(code: Int): String = "refresh:rejected-$code"

    /** No replay happened because a retry would target the auth endpoints themselves. */
    const val SKIP_AUTH_ENDPOINT = "authenticator:skip-auth-endpoint"

    /** No replay happened because this request has already been replayed once. */
    const val SKIP_ALREADY_RETRIED = "authenticator:skip-already-retried"

    /** No replay happened because replaying a consumed request body would corrupt it. */
    const val SKIP_ONE_SHOT_BODY = "authenticator:skip-one-shot-body"

    /** A 401 recovered a request that carried no credential and now can be replayed. */
    const val RETRY_WITH_ROTATED_CREDENTIAL = "authenticator:retry-rotated"

    /** A 401 could not be recovered: no usable credential existed, so it fails closed. */
    const val SKIP_NO_CREDENTIAL = "authenticator:skip-no-credential"

    val defaultSink: (String) -> Unit = { code ->
        runCatching { android.util.Log.w(TAG, code) }
    }
}
