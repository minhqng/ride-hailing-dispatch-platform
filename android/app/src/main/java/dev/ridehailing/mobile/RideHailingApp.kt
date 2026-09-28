package dev.ridehailing.mobile

import android.app.Application

/**
 * Composition root home. Dependency wiring for the four modules lands here
 * (W2, Member D); no domain rules ever live in `:app`.
 */
class RideHailingApp : Application()
