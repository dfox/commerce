package io.dfox.commerce.domain.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.DomainError
import kotlin.time.Instant

/** Why a checkout refused a command */
sealed interface CheckoutError : DomainError

/**
 * The checkout is being paid for, so it can't change until that's over.
 *
 * @property checkoutId the checkout's ID
 */
data class CheckoutCompleting(val checkoutId: CheckoutId): CheckoutError

/**
 * The checkout has completed or ended.
 *
 * @property status how
 */
data class CheckoutClosed(val status: CheckoutStatus): CheckoutError

/**
 * The checkout hasn't run out of time yet.
 *
 * @property checkoutId the checkout's ID
 * @property expiresAt when it does
 */
data class CheckoutNotExpired(val checkoutId: CheckoutId, val expiresAt: Instant): CheckoutError
