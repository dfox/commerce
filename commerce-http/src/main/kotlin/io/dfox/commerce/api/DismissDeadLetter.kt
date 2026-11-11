package io.dfox.commerce.api

/** Sets a dead letter aside for good, for [reason], which says why it shouldn't be handled */
data class DismissDeadLetter(val reason: String)
