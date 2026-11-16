package io.dfox.commerce.infrastructure.messaging.kafka

import kotlin.time.Instant

/** How a state topic, and the global table every node reads it into, keys each aggregate and each place in a list */
internal object StateKeys {
    fun aggregateOf(key: String) = "state/$key"

    fun indexOf(place: String) = "index/$place"

    /** [key]'s aggregate as it was at [sequenceNumber], for one that keeps its history */
    fun versionOf(key: String, sequenceNumber: Int) = "version/$key/${"%010d".format(sequenceNumber)}"

    /** [key]'s event at [sequenceNumber], written with its type, for one that keeps its history */
    fun eventOf(key: String, sequenceNumber: Int) = "event/$key/${"%010d".format(sequenceNumber)}"

    /** A unique key an aggregate has claimed, in the store of the task that checks it, naming the aggregate */
    fun uniqueOf(key: String) = "unique/$key"

    /** That [key]'s aggregate was removed, so its ID can't be used again, in the store of the task that checks it */
    fun removedOf(key: String) = "removed/$key"

    /** A note an earlier save left for a check that spans aggregates, in the store of the task that checks it */
    fun noteOf(name: String) = "note/$name"

    /** How many aggregates are in the count [name], in the state topic and the store of the task that keeps it */
    fun countOf(name: String) = "count/$name"

    /** Below every place in [list] */
    fun firstOf(list: String) = indexOf("$list/")

    /** Above every place in [list] */
    fun lastOf(list: String) = indexOf("$list/\uffff")

    /**
     * A place in [list] for [id] at [at], the earliest first, written so that comparing their
     * bytes puts them in order: the seconds, with the sign bit flipped so earlier times come
     * first, then the nanoseconds, each as hex, then the ID, which breaks a tie
     */
    fun soonestFirst(list: String, at: Instant, id: String) = "$list/" + sortable(at) + "/" + id

    /**
     * A place in [list] for [id] at [at], the latest first, and the greatest ID first among the
     * same: the time and the ID as hex, with each digit swapped for its opposite, which reverses
     * their order, then the ID as it is, to read back
     */
    fun newestFirst(list: String, at: Instant, id: String) =
        "$list/" + (sortable(at) + id.replace("-", "")).map { digit -> "fedcba9876543210"[digit.digitToInt(16)] }.joinToString("") + "/" + id

    private fun sortable(at: Instant) = "%016x".format(at.epochSeconds xor Long.MIN_VALUE) + "%08x".format(at.nanosecondsOfSecond)
}
