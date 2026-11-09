package io.dfox.commerce.domain

/** [event] at [position] in its log, where positions start at 1 and only go up */
data class Positioned<out E>(val position: Long, val event: E)
