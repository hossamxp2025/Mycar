package dev.mycaropen.obd.engine

/** Where the engine is, as far as anything watching it is concerned. */
enum class EngineState {
    /** Created, not started. */
    IDLE,

    /** Opening a link and running the handshake. */
    CONNECTING,

    /** Connected and polling. Snapshots are arriving. */
    RUNNING,

    /** The link went away. Waiting out a delay before trying again. */
    RECONNECTING,

    /** Given up: the reconnect policy ran out of attempts. */
    FAILED,

    /** Stopped on request. */
    STOPPED,
    ;

    val isLive: Boolean get() = this == RUNNING
}

/**
 * How hard to try after a link drops.
 *
 * The delay grows, which matters more than it sounds. A car that is switched off will not
 * answer for hours, and an app that retries every second for those hours will keep the
 * radio awake and flatten a phone battery for nothing. But the delay is also capped,
 * because the moment that actually matters is the one where the driver turns the key —
 * and waiting ten minutes to notice that would be its own kind of broken.
 *
 * @param firstDelayMs wait before the first retry
 * @param maxDelayMs ceiling, no matter how many attempts have failed
 * @param factor multiplier applied per failed attempt
 * @param maxAttempts give up after this many consecutive failures; 0 means never give up
 */
data class ReconnectPolicy(
    val firstDelayMs: Long = 1_000,
    val maxDelayMs: Long = 30_000,
    val factor: Double = 2.0,
    val maxAttempts: Int = 0,
) {
    init {
        require(firstDelayMs >= 0) { "the first delay cannot be negative" }
        require(maxDelayMs >= firstDelayMs) { "the ceiling cannot be below the first delay" }
        require(factor >= 1.0) { "a factor below 1 would retry faster the worse it gets" }
        require(maxAttempts >= 0) { "maxAttempts cannot be negative" }
    }

    /** How long to wait before attempt number [attempt], counting the first failure as 1. */
    fun delayFor(attempt: Int): Long {
        if (attempt <= 1) return firstDelayMs
        var d = firstDelayMs.toDouble()
        repeat(attempt - 1) { d *= factor }
        return if (d >= maxDelayMs) maxDelayMs else d.toLong()
    }

    /** True when [attempt] failures is still worth another try. */
    fun shouldRetry(attempt: Int): Boolean = maxAttempts == 0 || attempt < maxAttempts

    companion object {
        /** Give up immediately. For a one-shot read rather than a dashboard. */
        val NEVER = ReconnectPolicy(maxAttempts = 1)
    }
}

/** Counters worth putting on a diagnostics screen. */
data class EngineStats(
    val requests: Long = 0,
    val values: Long = 0,
    val failures: Long = 0,
    val snapshots: Long = 0,
    val connects: Long = 0,
    val drops: Long = 0,
) {
    /** Share of requests that produced a usable reading, 0..1. */
    val successRate: Double get() = if (requests == 0L) 0.0 else values.toDouble() / requests
}

/**
 * Something watching the engine.
 *
 * Both methods are called from whatever thread drives the engine, which is not the UI
 * thread. An implementation must hand the value over rather than touching views directly.
 */
interface EngineListener {
    /** A new picture of the vehicle. Immutable, safe to pass anywhere. */
    fun onSnapshot(snapshot: dev.mycaropen.obd.protocol.VehicleSnapshot) {}

    /** The engine changed state. [detail] carries a reason on failures. */
    fun onState(state: EngineState, detail: String?) {}
}
