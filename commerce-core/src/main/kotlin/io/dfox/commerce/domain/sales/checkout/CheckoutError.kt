package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.DomainError
import kotlin.time.Instant

sealed interface CheckoutError : DomainError

/** The checkout is being paid for, so it can't change until that's over */
data class CheckoutCompleting(val checkoutId: CheckoutId): CheckoutError

/** The checkout has completed or ended, as [status] says */
data class CheckoutClosed(val status: CheckoutStatus): CheckoutError

/** The checkout can't expire before [expiresAt] */
data class CheckoutNotExpired(val checkoutId: CheckoutId, val expiresAt: Instant): CheckoutError
