package dev.mycaropen.obd.engine

import dev.mycaropen.obd.protocol.Backoff
import dev.mycaropen.obd.protocol.Dtc
import dev.mycaropen.obd.protocol.DtcKind
import dev.mycaropen.obd.protocol.Pid
import dev.mycaropen.obd.protocol.PollPlan
import dev.mycaropen.obd.protocol.UdsParam
import dev.mycaropen.obd.protocol.VehicleSnapshot
import dev.mycaropen.obd.transport.ElmSession
import dev.mycaropen.obd.transport.TransportException

/**
 * The loop that keeps a dashboard fed.
 *
 * Connects, discovers what the car has, polls it on the schedule [PollPlan] sets, and
 * publishes an immutable [VehicleSnapshot] whenever something changes. When the link
 * drops it reconnects on its own.
 *
 * Three decisions shape the whole class:
 *
 * **It has no thread of its own.** [tick] does one unit of work and returns how long to
 * wait; [run] is a convenience loop over it. Owning a thread would mean owning a
 * lifecycle, and on Android the lifecycle belongs to the component hosting it — a
 * foreground service, usually. An engine that insists on its own thread is one that
 * leaks when that component dies.
 *
 * **A lost link is a state, not an exception.** Bluetooth drops. Cars get switched off
 * mid-journey at a petrol station. None of that is exceptional, and modelling it as an
 * error forces every caller to write the same recovery code. [EngineState] names the
 * situation and the engine handles it.
 *
 * **A timeout and a missing sensor are told apart.** Both produce no reading, and the
 * right response is opposite: a sensor this car lacks should stop being asked for, while
 * a timed-out link should stop everything and reconnect. [ElmSession.readDetailed]
 * carries the distinction and [tick] acts on it.
 *
 * Not thread-safe. One engine, one driving thread; listeners are called on that thread.
 *
 * @param openSession opens a fresh session. Called again on every reconnect, because a
 *   closed socket cannot be reopened — a factory is the only honest shape here
 * @param extended manufacturer parameters to poll alongside the standard ones
 */
class ObdEngine(
    private val openSession: () -> ElmSession,
    private val reconnect: ReconnectPolicy = ReconnectPolicy(),
    private val extended: List<UdsParam> = emptyList(),
    private val dtcIntervalMs: Long = DEFAULT_DTC_INTERVAL_MS,
    private val extendedIntervalMs: Long = DEFAULT_EXTENDED_INTERVAL_MS,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    var state: EngineState = EngineState.IDLE
        private set

    /** Why the engine stopped or is retrying. Null while all is well. */
    var detail: String? = null
        private set

    var snapshot: VehicleSnapshot = VehicleSnapshot.EMPTY
        private set

    var stats: EngineStats = EngineStats()
        private set

    private val listeners = mutableListOf<EngineListener>()

    private var session: ElmSession? = null
    private var plan: PollPlan? = null
    private var backoff = Backoff(clock = clock)

    private var attempt = 0
    private var nextAttemptAt = 0L
    private var lastDtcAt: Long? = null
    private var lastExtendedAt: Long? = null
    private var extendedCursor = 0
    private var stopped = false
    private var dirty = false

    fun addListener(l: EngineListener) { listeners += l }
    fun removeListener(l: EngineListener) { listeners -= l }

    /** Parameters this vehicle turned out to support. Empty until connected. */
    val supported: List<Pid> get() = session?.supported.orEmpty()

    /**
     * Do one unit of work.
     *
     * @return how many milliseconds the caller should wait before calling again
     */
    fun tick(): Long {
        if (stopped) return 0
        return when (state) {
            EngineState.IDLE, EngineState.RECONNECTING -> attemptConnect()
            EngineState.RUNNING -> poll()
            EngineState.CONNECTING -> attemptConnect()
            EngineState.FAILED, EngineState.STOPPED -> 0
        }
    }

    /**
     * Drive the engine until [stop] is called.
     *
     * @param sleeper how to wait. Injected so a test can run a simulated hour instantly,
     *   and so a caller on Android can use whatever its scheduler prefers
     */
    fun run(sleeper: (Long) -> Unit = { Thread.sleep(it) }) {
        while (!stopped && state != EngineState.FAILED) {
            val wait = tick()
            if (stopped) break
            if (wait > 0) sleeper(wait)
        }
    }

    /** Stop and release the link. The engine cannot be restarted; make a new one. */
    fun stop() {
        stopped = true
        runCatching { session?.close() }
        session = null
        plan = null
        move(EngineState.STOPPED, null)
    }

    // ── connecting ──────────────────────────────────────────────────────────

    private fun attemptConnect(): Long {
        val now = clock()
        if (state == EngineState.RECONNECTING && now < nextAttemptAt) {
            return nextAttemptAt - now
        }

        move(EngineState.CONNECTING, null)
        val s = try {
            openSession().also { it.connect() }
        } catch (e: TransportException) {
            return backOff("could not open the link: ${e.message}")
        } catch (e: Exception) {
            return backOff("connect failed: ${e.message}")
        }

        if (s.state != dev.mycaropen.obd.transport.LinkState.READY) {
            runCatching { s.close() }
            return backOff(s.failure ?: "the handshake did not complete")
        }

        session = s
        backoff = Backoff(clock = clock)
        plan = PollPlan(s.supported, backoff, clock)
        attempt = 0
        lastDtcAt = null
        lastExtendedAt = null

        // A new connection may be a different car. Carrying readings across would show
        // one vehicle's numbers under another's.
        snapshot = VehicleSnapshot.EMPTY.copy(
            protocol = s.protocol,
            vin = runCatching { s.readVin() }.getOrNull(),
            connectedSince = now,
        )
        dirty = true
        stats = stats.copy(connects = stats.connects + 1)
        move(EngineState.RUNNING, null)
        publish()
        return 0
    }

    private fun backOff(why: String): Long {
        attempt++
        stats = stats.copy(drops = stats.drops + 1)
        if (!reconnect.shouldRetry(attempt)) {
            move(EngineState.FAILED, why)
            return 0
        }
        val delay = reconnect.delayFor(attempt)
        nextAttemptAt = clock() + delay
        move(EngineState.RECONNECTING, why)
        return delay
    }

    // ── polling ─────────────────────────────────────────────────────────────

    private fun poll(): Long {
        val s = session ?: return backOff("no session")
        val p = plan ?: return backOff("no poll plan")
        val now = clock()

        try {
            for (pid in p.next()) {
                val result = s.readDetailed(pid)
                if (result.skipped) continue
                stats = stats.copy(requests = stats.requests + 1)

                if (result.isLinkFailure) {
                    // One timeout is noise; the link has not necessarily gone. But the
                    // transport knows whether the far end is actually gone, so ask it
                    // rather than guessing from a count.
                    stats = stats.copy(failures = stats.failures + 1)
                    if (!s.linkAlive) return dropLink("the adapter stopped responding")
                    continue
                }

                val value = result.value
                if (value == null) {
                    stats = stats.copy(failures = stats.failures + 1)
                } else {
                    stats = stats.copy(values = stats.values + 1)
                    snapshot = snapshot.with(pid, value, now, p.freshnessFor(pid))
                    dirty = true
                }
            }

            pollExtended(s, now)
            refreshDtcs(s, now)
        } catch (e: TransportException) {
            return dropLink(e.message ?: "the link failed")
        } catch (e: IllegalStateException) {
            return dropLink(e.message ?: "the session is no longer usable")
        }

        publish()
        return p.sleepMs()
    }

    /**
     * Manufacturer parameters, one per round.
     *
     * Kept off the standard rotation deliberately. They are the least certain readings in
     * the app — a DID means different things on different makes — so they must never slow
     * down the gauges that are known to be right.
     */
    private fun pollExtended(s: ElmSession, now: Long) {
        if (extended.isEmpty()) return
        val last = lastExtendedAt
        if (last != null && now - last < extendedIntervalMs) return
        lastExtendedAt = now

        for (i in extended.indices) {
            val param = extended[(extendedCursor + i) % extended.size]
            val result = s.readDetailed(param)
            if (result.skipped) continue
            extendedCursor = (extendedCursor + i + 1) % extended.size
            stats = stats.copy(requests = stats.requests + 1)
            val value = result.value
            if (value == null) {
                stats = stats.copy(failures = stats.failures + 1)
            } else {
                stats = stats.copy(values = stats.values + 1)
                snapshot = snapshot.with(
                    dev.mycaropen.obd.protocol.Reading(
                        param.key, value, param.unit, now,
                        dev.mycaropen.obd.protocol.PollTier.SLOW,
                        extendedIntervalMs * 2,
                    ),
                )
                dirty = true
            }
            return
        }
    }

    private fun refreshDtcs(s: ElmSession, now: Long) {
        val last = lastDtcAt
        if (last != null && now - last < dtcIntervalMs) return
        lastDtcAt = now
        val stored = s.readDtcs(DtcKind.STORED)
        val pending = s.readDtcs(DtcKind.PENDING)
        val all = stored + pending
        if (all != snapshot.dtcs || stored.isNotEmpty() != snapshot.milOn) {
            snapshot = snapshot.copy(dtcs = all, milOn = stored.isNotEmpty())
            dirty = true
        }
    }

    /** Read the trouble codes now, outside the usual interval. */
    fun refreshDtcsNow(): List<Dtc> {
        val s = session ?: return emptyList()
        lastDtcAt = null
        refreshDtcs(s, clock())
        publish()
        return snapshot.dtcs
    }

    private fun dropLink(why: String): Long {
        runCatching { session?.close() }
        session = null
        plan = null
        return backOff(why)
    }

    // ── telling the world ───────────────────────────────────────────────────

    private fun publish() {
        if (!dirty) return
        dirty = false
        stats = stats.copy(snapshots = stats.snapshots + 1)
        val s = snapshot
        for (l in listeners.toList()) l.onSnapshot(s)
    }

    private fun move(next: EngineState, why: String?) {
        if (state == next && detail == why) return
        state = next
        detail = why
        for (l in listeners.toList()) l.onState(next, why)
    }

    companion object {
        /**
         * Thirty seconds between trouble-code checks.
         *
         * A fault lamp that appears half a minute late is fine; three extra requests on
         * every polling round are not — they would come straight out of the budget the
         * live gauges run on.
         */
        const val DEFAULT_DTC_INTERVAL_MS = 30_000L

        /** Two seconds between manufacturer parameters. */
        const val DEFAULT_EXTENDED_INTERVAL_MS = 2_000L
    }
}
