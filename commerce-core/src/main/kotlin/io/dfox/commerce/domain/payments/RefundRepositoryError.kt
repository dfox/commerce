package io.dfox.commerce.domain.payments

import io.dfox.commerce.domain.DomainError

sealed interface RefundRepositoryError : DomainError

data class RefundAlreadyRecorded(val reference: String): RefundRepositoryError
