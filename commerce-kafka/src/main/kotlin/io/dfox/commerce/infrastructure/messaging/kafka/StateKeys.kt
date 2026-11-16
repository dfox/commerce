package io.dfox.commerce.infrastructure.messaging.kafka

import kotlin.time.Instant

/** How a state topic, and the global table every node reads it into, keys each aggregate and each place in a list */
internal object StateKeys {
    fun aggregateOf(key: String) = "state/$key"

    fun indexOf(place: String) = "index/$place"

    /** Below every place in [list] */
    fun firstOf(list: String) = indexOf("$list/")

    /** Above every place in [list] */
    fun lastOf(list: String) = indexOf("$list/￿")

    /**
     * A place in [list] for [id] at [at], the earliest first, written so that comparing their
     * bytes puts them in order: the seconds, with the sign bit flipped so earlier times come
     * first, then the nanoseconds, each as hex, then the ID, which breaks a tie
     */
    fun soonestFirst(list: String, at: Instant, id: String) =
        "$list/" + "%016x".format(at.epochSeconds xor Long.MIN_VALUE) + "%08x".format(at.nanosecondsOfSecond) + "/" + id
}
