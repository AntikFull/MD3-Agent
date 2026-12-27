package dev.huecoder.md3agent.conversation

import dev.huecoder.md3agent.llm.ProviderException
import dev.huecoder.md3agent.net.NetworkFailureKind
import kotlin.random.Random

object ReplyRetry {
    data class Plan(val delayMs: Long, val limit: Int)

    const val MAX_ATTEMPTS = 6
    const val MAX_ATTEMPTS_RATE_LIMIT = 4
    const val MAX_ATTEMPTS_MALFORMED = 3
    private const val FIRST_DELAY_MS = 2_000L
    private const val MAX_DELAY_MS = 60_000L
    private const val MAX_DOUBLINGS = 5
    private const val REQUEST_TIMEOUT = 408
    private const val TOO_EARLY = 425
    private const val TOO_MANY_REQUESTS = 429
    private const val IN_STREAM_ERROR = 0
    private val SERVER_ERRORS = 500..599
    private val TRANSIENT_MARKERS = listOf("overloaded", "internal server error", "temporarily", "try again", "unavailable", "timeout", "timed out", "capacity")
    private val QUOTA_MARKERS = listOf("quota", "billing", "credit", "insufficient", "rate limit", "too many requests")
    private val HARD_QUOTA_MARKERS = listOf("quota", "billing", "credit", "insufficient")

    fun plan(failure: Throwable, attempt: Int): Plan? {
        val limit = limitFor(failure)
        if (limit == 0 || attempt !in 1..limit) return null
        val serverDelay = (failure as? ProviderException.Http)?.retryAfterMs?.coerceIn(0L, MAX_DELAY_MS)
        return Plan(serverDelay ?: delayMs(attempt), limit)
    }

    fun planWithJitter(failure: Throwable, attempt: Int): Plan? {
        val base = plan(failure, attempt) ?: return null
        val serverHint = (failure as? ProviderException.Http)?.retryAfterMs
        if (serverHint != null) return base
        val jitterFactor = 0.8 + Random.nextDouble() * 0.4
        return base.copy(delayMs = (base.delayMs * jitterFactor).toLong().coerceIn(500L, MAX_DELAY_MS))
    }

    fun delayMs(attempt: Int): Long =
        (FIRST_DELAY_MS shl (attempt - 1).coerceIn(0, MAX_DOUBLINGS)).coerceAtMost(MAX_DELAY_MS)

    private fun limitFor(failure: Throwable): Int = when (failure) {
        is ProviderException.Network -> if (failure.kind == NetworkFailureKind.INSECURE) 0 else MAX_ATTEMPTS
        is ProviderException.Http -> when {
            isTransientRateLimit(failure) -> MAX_ATTEMPTS_RATE_LIMIT
            isTransient(failure) -> MAX_ATTEMPTS
            else -> 0
        }
        is ProviderException.MalformedResponse -> MAX_ATTEMPTS_MALFORMED
        else -> 0
    }

    private fun isTransientRateLimit(failure: ProviderException.Http): Boolean {
        if (failure.code != TOO_MANY_REQUESTS) return false
        val text = failure.message.orEmpty()
        return HARD_QUOTA_MARKERS.none { text.contains(it, ignoreCase = true) }
    }

    private fun isTransient(failure: ProviderException.Http): Boolean = when (failure.code) {
        IN_STREAM_ERROR -> failure.message.orEmpty().let { text ->
            QUOTA_MARKERS.none { text.contains(it, ignoreCase = true) } && TRANSIENT_MARKERS.any { text.contains(it, ignoreCase = true) }
        }
        REQUEST_TIMEOUT, TOO_EARLY -> true
        else -> failure.code in SERVER_ERRORS
    }
}
