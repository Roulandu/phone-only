package com.phoneonly.core

enum class Outcome { Verified, Changed, Retry, Abort }

/** Reserve a step before invoking the model. Failures are never refunded. */
class Steps {
    var count = 0
        private set
    var terminal: String? = null
        private set
    private var busy = false
    private var failures = 0

    fun begin(): Boolean {
        if (busy || terminal != null) return false
        busy = true
        count++
        return true
    }

    fun finish(outcome: Outcome) {
        check(busy)
        busy = false
        failures = if (outcome == Outcome.Retry) failures+1 else 0
        terminal = when {
            outcome == Outcome.Verified -> "success"
            outcome == Outcome.Abort -> "blocked"
            failures >= 2 -> "failed"
            count >= 5 -> "limit"
            else -> null
        }
    }
}
