package io.dfox.commerce.infrastructure.messaging

import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Members of a store's indexes, written so that comparing their UTF-8 bytes puts them in the order
 * an index needs. Each ends with the ID it's for, which breaks ties and is read back with [idOf].
 */
object IndexMembers {

    /** Earliest [at] first */
    fun soonestFirst(at: Instant, id: Uuid): String = sortable(at) + id

    /** Latest [at] first, and the greatest ID first among the same [at] */
    fun newestFirst(at: Instant, id: Uuid): String = invert(sortable(at) + id.toHexString()) + id

    /** Largest [value] first, and the greatest ID first among the same [value] */
    fun largestFirst(value: Long, id: Uuid): String = invert(sortable(value) + id.toHexString()) + id

    /** The ID a member is for */
    fun idOf(member: String): Uuid = Uuid.parse(member.takeLast(ID_LENGTH))

    private fun sortable(at: Instant): String = sortable(at.epochSeconds) + "%08x".format(at.nanosecondsOfSecond)

    // Flipping the sign bit makes a number sort as unsigned hex, negative ones included
    private fun sortable(value: Long): String = "%016x".format(value xor Long.MIN_VALUE)

    /** Each hex digit swapped for its opposite, which reverses the order */
    private fun invert(hex: String): String = hex.map { digit -> "fedcba9876543210"[digit.digitToInt(16)] }.joinToString("")

    private const val ID_LENGTH = 36
}
