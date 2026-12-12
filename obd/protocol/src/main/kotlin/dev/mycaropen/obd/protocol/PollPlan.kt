package dev.mycaropen.obd.protocol

/**
 * Decides what to ask the vehicle for, and when.
 *
 * An OBD-II link is a request-and-wait channel shared by every parameter on screen. On a
 * 500 kbit/s CAN bus a round trip is a few milliseconds; on ISO 9141 it can be fifty. So the
 * budget is small and fixed, and the only real decision is how to spend it.
 *
 * This plan spends it on movement. Road speed gets its own short round because it drives the
 * largest number on the dashboard and a stale speed reading is the one thing a driver
 * notices immediately. RPM and the other live values share a slightly longer round.
 * Temperatures, levels and voltages change over minutes, so they ride a slow rotation — one
 * parameter per slow round, not all of them at once, which keeps any single round short.
 *
 * Nothing here is adaptive by design: a fixed cadence that the user can observe beats a
 * clever one they cannot predict. The one concession is [FLOOR_MS], which stops a fast bus
 * from being polled so hard that the adapter's buffer becomes the bottleneck.
 */
class PollPlan(
    /** Parameters the vehicle reported as supported, in whatever order they should rotate. */
    private val available: List<Pid>,
    private val backoff: Backoff = Backoff(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private var lastFast = 0L
    private var lastLive = 0L
    private var lastSlow = 0L
    private var lastRare = 0L
    private var slowCursor = 0
    private var rareCursor = 0

    private val fast = available.filter { it.tier == PollTier.FAST }
    private val live = available.filter { it.tier == PollTier.LIVE }
    private val slow = available.filter { it.tier == PollTier.SLOW }
    private val rare = available.filter { it.tier == PollTier.RARE }

    /**
     * How long a full lap of the slow rotation takes.
     *
     * This is the number that decides whether a slow reading can ever be considered
     * current: a parameter asked for once every lap cannot be fresher than one lap old.
     * Trip counters rotate separately, so adding one does not slow the coolant gauge.
     */
    val slowRotationMs: Long get() = SLOW_MS * maxOf(1, slow.size)

    /** The same, for the counters. */
    val rareRotationMs: Long get() = RARE_MS * maxOf(1, rare.size)

    /**
     * The parameters to request right now, in the order they should go on the wire.
     *
     * Returns an empty list when no round is due; the caller should then sleep for
     * [sleepMs] rather than spinning.
     */
    fun next(): List<Pid> {
        val now = clock()
        val out = ArrayList<Pid>(4)

        if (now - lastFast >= FAST_MS) {
            lastFast = now
            out += fast.filter { backoff.isReady(it.key) }
        }
        if (now - lastLive >= LIVE_MS) {
            lastLive = now
            out += live.filter { backoff.isReady(it.key) }
        }
        if (now - lastSlow >= SLOW_MS) {
            lastSlow = now
            pick(slow, slowCursor)?.let { (pid, cursor) -> out += pid; slowCursor = cursor }
        }
        if (now - lastRare >= RARE_MS) {
            lastRare = now
            pick(rare, rareCursor)?.let { (pid, cursor) -> out += pid; rareCursor = cursor }
        }
        return out
    }

    /**
     * One parameter from [list], taken round-robin from [cursor].
     *
     * Walks at most one full lap so that a list where everything is resting returns null
     * instead of looping.
     *
     * @return the parameter and the cursor to resume from, or null if none is ready
     */
    private fun pick(list: List<Pid>, cursor: Int): Pair<Pid, Int>? {
        if (list.isEmpty()) return null
        for (i in list.indices) {
            val p = list[(cursor + i) % list.size]
            if (backoff.isReady(p.key)) return p to (cursor + i + 1) % list.size
        }
        return null
    }

    /** How long the caller may sleep before the next round is due. */
    fun sleepMs(): Long {
        val now = clock()
        val due = minOf(
            lastFast + FAST_MS,
            lastLive + LIVE_MS,
            lastSlow + SLOW_MS,
            lastRare + RARE_MS,
        )
        return (due - now).coerceIn(FLOOR_MS, SLOW_MS)
    }

    /**
     * How long a reading of [pid] stays current under *this* plan.
     *
     * The tier constants in [freshnessMs] are a floor, not the answer. A parameter on a
     * rotation is only asked for once a lap, so on a car with many slow parameters a
     * ten-second window would mark the coolant gauge stale permanently — the reading would
     * expire before its turn came round again. The window therefore allows two laps, which
     * tolerates one missed turn without declaring a working gauge dead.
     */
    fun freshnessFor(pid: Pid): Long = when (pid.tier) {
        PollTier.SLOW -> maxOf(freshnessMs(pid.tier), 2 * slowRotationMs)
        PollTier.RARE -> maxOf(freshnessMs(pid.tier), 2 * rareRotationMs)
        else -> freshnessMs(pid.tier)
    }

    /** Whether a reading of [pid] taken at [takenAt] is still worth showing. */
    fun isFresh(pid: Pid, takenAt: Long, now: Long = clock()): Boolean =
        now - takenAt <= freshnessFor(pid)

    companion object {
        /** Road speed. Roughly five times a second. */
        const val FAST_MS = 180L

        /** RPM and the other live values. Roughly three times a second. */
        const val LIVE_MS = 320L

        /** One slow parameter per round, a little under once a second. */
        const val SLOW_MS = 1100L

        /** One counter per round. Trip totals do not need to keep up with anything. */
        const val RARE_MS = 5_000L

        /**
         * Never ask again sooner than this, whatever the arithmetic says.
         *
         * Below about this interval an ELM327 starts returning buffered or partial lines,
         * and the extra requests buy nothing a human eye can see.
         */
        const val FLOOR_MS = 60L

        /** After this long with no answer, a reading stops being shown as current. */
        fun freshnessMs(tier: PollTier): Long = when (tier) {
            PollTier.FAST -> 3_000L
            PollTier.LIVE -> 3_500L
            PollTier.SLOW -> 10_000L
            PollTier.RARE -> 60_000L
        }
    }
}
