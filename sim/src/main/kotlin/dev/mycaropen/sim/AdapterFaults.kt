package dev.mycaropen.sim

/**
 * The ways a cheap adapter and a tired car misbehave.
 *
 * Every real OBD session meets some of these, and a dashboard that has only ever been
 * tested against a perfect bus will show a frozen gauge the first time one appears. They
 * are all deterministic: given the same sequence of commands the simulator fails in the
 * same places, so a bug found here can be replayed exactly.
 *
 * @param busUp false simulates a key-off car or an adapter not plugged in
 * @param silentPids parameters the ECU simply never answers, despite claiming support
 * @param dropEveryNth drop one reply in N; 0 disables. Models a flaky Bluetooth link
 * @param garbleEveryNth return a partial line one time in N; 0 disables
 * @param searchFails the automatic protocol search fails this many times before it works
 */
data class AdapterFaults(
    val busUp: Boolean = true,
    val silentPids: Set<Int> = emptySet(),
    val dropEveryNth: Int = 0,
    val garbleEveryNth: Int = 0,
    val searchFails: Int = 0,
) {
    init {
        require(dropEveryNth >= 0) { "dropEveryNth cannot be negative" }
        require(garbleEveryNth >= 0) { "garbleEveryNth cannot be negative" }
        require(searchFails >= 0) { "searchFails cannot be negative" }
    }

    companion object {
        /** Everything works. */
        val NONE = AdapterFaults()

        /** The adapter is in the socket but the key is off. */
        val KEY_OFF = AdapterFaults(busUp = false)

        /** A Bluetooth link losing roughly one reply in five. */
        val FLAKY_LINK = AdapterFaults(dropEveryNth = 5)

        /**
         * An ECU that advertises the oil temperature and the fuel rate but never sends
         * them — common enough that the backoff logic exists because of it.
         */
        val LYING_SUPPORT = AdapterFaults(silentPids = setOf(0x5C, 0x5E))
    }
}
