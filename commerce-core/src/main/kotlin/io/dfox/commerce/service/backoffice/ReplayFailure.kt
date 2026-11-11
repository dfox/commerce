package io.dfox.commerce.service.backoffice

/** Why replaying a dead letter failed, in the words of whatever failed */
data class ReplayFailure(val reason: String)
