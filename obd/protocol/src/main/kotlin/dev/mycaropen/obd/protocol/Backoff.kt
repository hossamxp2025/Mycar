package dev.mycaropen.obd.protocol

/**
 * Stops the poller from asking for parameters the vehicle does not have.
 *
 * Most cars support a fraction of the J1979 parameter list, and an unsupported request is
 * not free: the adapter waits out its timeout before reporting NO DATA, which on a busy
 * round costs more time than several good reads. Left unchecked, a handful of dead
 * parameters will visibly slow the live gauges.
 *
 * The rule: after [threshold] consecutive failures a parameter is rested for
 * [cooldownMs], then allowed one attempt. A success clears its record completely, because
 * some parameters only answer once the engine is running.
 *
 * Not thread-safe; the poller owns one instance and calls it from its own loop.
 */
class Backoff(
    private val threshold: Int = DEFAULT_THRESHOLD,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    init {
        require(threshold >= 1) { "threshold must be at least 1" }
        require(cooldownMs >= 0) { "cooldown cannot be negative" }
    }

    private class Record(
        var failures: Int = 0,
        var restingUntil: Long = 0L,
        /** Set when the vehicle has said this parameter does not exist. */
        var permanent: Boolean = false,
    )

    private val records = HashMap<String, Record>()

    /** True when [key] may be requested now. */
    fun isReady(key: String): Boolean {
        val r = records[key] ?: return true
        if (r.permanent) return false
        if (r.restingUntil == 0L) return true
        return clock() >= r.restingUntil
    }

    /** Record a usable answer. The parameter goes back to full speed. */
    fun onSuccess(key: String) {
        records.remove(key)
    }

    /**
     * Record a failure.
     *
     * @return true if this failure put the parameter to rest
     */
    fun onFailure(key: String): Boolean {
        val r = records.getOrPut(key) { Record() }
        r.failures++
        if (r.failures >= threshold) {
            r.restingUntil = clock() + cooldownMs
            r.failures = 0
            return true
        }
        return false
    }

    /**
     * Record a failure that settles the question: the ECU has said this parameter does
     * not exist, as with an "identifier out of range" response.
     *
     * Rests it for the rest of the connection, not for the cooldown. The cooldown exists
     * for parameters that might start answering — one that only wakes with the engine,
     * say. An identifier the ECU has rejected is not one of those: asking again in thirty
     * seconds spends a round trip on a certainty, and over a long drive that adds up to
     * hundreds of them.
     *
     * [reset] clears it, which is what a new connection does — a different car may well
     * support the same identifier.
     */
    fun onPermanentFailure(key: String) {
        val r = records.getOrPut(key) { Record() }
        r.failures = 0
        r.permanent = true
    }

    /**
     * Milliseconds until [key] may be tried again; 0 when it is ready.
     *
     * [Long.MAX_VALUE] means not until the next connection.
     */
    fun waitMs(key: String): Long {
        val r = records[key] ?: return 0
        if (r.permanent) return Long.MAX_VALUE
        return (r.restingUntil - clock()).coerceAtLeast(0)
    }

    /** Forget everything. Call on a new connection: a different car has different answers. */
    fun reset() = records.clear()

    /** Keys currently resting, for the diagnostics screen. */
    fun resting(): Set<String> {
        val now = clock()
        return records.filterValues { it.permanent || it.restingUntil > now }.keys.toSet()
    }

    /** Keys the vehicle has said it does not have. */
    fun unsupported(): Set<String> =
        records.filterValues { it.permanent }.keys.toSet()

    companion object {
        /**
         * Three strikes. One or two failures happen on a healthy bus during a hot start or
         * a burst of traffic; three in a row is a pattern.
         */
        const val DEFAULT_THRESHOLD = 3

        /**
         * Thirty seconds. Long enough that a dead parameter stops costing anything,
         * short enough that a parameter which only wakes with the engine appears within
         * half a minute of starting the car rather than after a reconnect.
         */
        const val DEFAULT_COOLDOWN_MS = 30_000L
    }
}
