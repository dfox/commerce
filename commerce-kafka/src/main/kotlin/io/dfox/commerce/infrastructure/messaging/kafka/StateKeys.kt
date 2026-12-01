package io.dfox.commerce.infrastructure.messaging.kafka

import kotlin.time.Instant

/** How a state topic, and the global table every node reads it into, keys each aggregate and each place in a list */
internal object StateKeys {
    /**
     * Keys an aggregate's state.
     *
     * @param key the aggregate's key
     * @return the key of its current state
     */
    fun aggregateOf(key: String): String = "state/$key"

    /**
     * Keys a place in a list.
     *
     * @param place the place, as [soonestFirst] or [newestFirst] makes it
     * @return the key of the place, whose value is the aggregate's key
     */
    fun indexOf(place: String): String = "index/$place"

    /**
     * Keys an aggregate as it was, for one that keeps its history.
     *
     * @param key the aggregate's key
     * @param sequenceNumber the event it was at
     * @return the key of that version
     */
    fun versionOf(key: String, sequenceNumber: Int): String = "version/$key/${"%010d".format(sequenceNumber)}"

    /**
     * Keys an aggregate's event, written with its type, for one that keeps its history.
     *
     * @param key the aggregate's key
     * @param sequenceNumber the event's sequence number
     * @return the key of the event
     */
    fun eventOf(key: String, sequenceNumber: Int): String = "event/$key/${"%010d".format(sequenceNumber)}"

    /**
     * Keys a unique key an aggregate has claimed, in the store of the task that checks it.
     *
     * @param key the unique key, such as a SKU
     * @return the key of the claim, whose value names the aggregate
     */
    fun uniqueOf(key: String): String = "unique/$key"

    /**
     * Keys the mark that an aggregate was removed, so its ID can't be used again, in the store of
     * the task that checks it.
     *
     * @param key the aggregate's key
     * @return the key of the mark
     */
    fun removedOf(key: String): String = "removed/$key"

    /**
     * Keys a note an earlier save left for a check that spans aggregates, in the store of the task
     * that checks it.
     *
     * @param name the note's name
     * @return the key of the note
     */
    fun noteOf(name: String): String = "note/$name"

    /**
     * Keys a count, in the state topic and the store of the task that keeps it.
     *
     * @param name the count's name
     * @return the key of how many aggregates are in it
     */
    fun countOf(name: String): String = "count/$name"

    /**
     * Keys the start of a list.
     *
     * @param list the list's name
     * @return a key below every place in it
     */
    fun firstOf(list: String): String = indexOf("$list/")

    /**
     * Keys the end of a list.
     *
     * @param list the list's name
     * @return a key above every place in it
     */
    fun lastOf(list: String): String = indexOf("$list/\uffff")

    /**
     * Makes a place in a list that's ordered earliest first, written so that comparing their bytes
     * puts them in order: the seconds, with the sign bit flipped so earlier times come first, then
     * the nanoseconds, each as hex, then the ID, which breaks a tie.
     *
     * @param list the list's name
     * @param at the time the aggregate is ordered by
     * @param id the aggregate's ID
     * @return the place
     */
    fun soonestFirst(list: String, at: Instant, id: String): String = "$list/" + sortable(at) + "/" + id

    /**
     * Makes a place in a list that's ordered latest first, and the greatest ID first among the
     * same: the time and the ID as hex, with each digit swapped for its opposite, which reverses
     * their order, then the ID as it is, to read back.
     *
     * @param list the list's name
     * @param at the time the aggregate is ordered by
     * @param id the aggregate's ID, a UUID
     * @return the place
     */
    fun newestFirst(list: String, at: Instant, id: String): String =
        "$list/" + (sortable(at) + id.replace("-", "")).map { digit -> "fedcba9876543210"[digit.digitToInt(16)] }.joinToString("") + "/" + id

    /** [at] as hex that sorts in time order */
    private fun sortable(at: Instant) = "%016x".format(at.epochSeconds xor Long.MIN_VALUE) + "%08x".format(at.nanosecondsOfSecond)
}
