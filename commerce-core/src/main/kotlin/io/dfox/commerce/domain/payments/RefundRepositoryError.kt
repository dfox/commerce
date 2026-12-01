package io.dfox.commerce.domain.payments

import io.dfox.commerce.domain.DomainError

/** Why a [RefundRepository] couldn't record an outcome */
sealed interface RefundRepositoryError : DomainError

/**
 * The refund already has an outcome.
 *
 * @property reference the caller's name for the refund
 */
data class RefundAlreadyRecorded(val reference: String): RefundRepositoryError
