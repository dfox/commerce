package io.dfox.commerce.infrastructure.payment

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.onErr
import com.github.michaelbull.result.onOk
import io.dfox.commerce.domain.payment.Authorization
import io.dfox.commerce.domain.payment.AuthorizationClosed
import io.dfox.commerce.domain.payment.AuthorizationNotFound
import io.dfox.commerce.domain.payment.Capture
import io.dfox.commerce.domain.payment.DeclineReason
import io.dfox.commerce.domain.payment.InvalidPaymentMethod
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payment.PaymentAuthorized
import io.dfox.commerce.domain.payment.PaymentCaptured
import io.dfox.commerce.domain.payment.PaymentDeclined
import io.dfox.commerce.domain.payment.PaymentError
import io.dfox.commerce.domain.payment.PaymentEvent
import io.dfox.commerce.domain.payment.PaymentFailed
import io.dfox.commerce.domain.payment.PaymentMethod
import io.dfox.commerce.domain.payment.PaymentProcessor
import io.dfox.commerce.domain.payment.PaymentVoided
import io.dfox.commerce.service.eventFlow
import io.dfox.commerce.service.now
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Stands in for a card processor. Like a vendor's test mode, it decides each payment from the
 * token, which is named after one of Stripe's test payment methods, and moves no real money.
 */
class FakePaymentProcessor(
    private val clock: () -> Instant = ::now
) : PaymentProcessor {

    enum class Status {
        AUTHORIZED,
        CAPTURED,
        VOIDED
    }

    private class Held(val authorization: Authorization, val status: Status)

    private val mutex = Mutex()

    private val held = mutableMapOf<String, Held>()

    /** Each call's result by its idempotency key, so that repeating a call returns it again */
    private val results = mutableMapOf<String, Result<Any, PaymentError>>()

    private var sequenceNumber = 0

    private val _events = eventFlow<PaymentEvent>()

    override val events: SharedFlow<PaymentEvent> = _events.asSharedFlow()

    private val _errors = eventFlow<PaymentFailed>()

    override val errors: SharedFlow<PaymentFailed> = _errors.asSharedFlow()

    override suspend fun authorize(
        amount: Money,
        method: PaymentMethod,
        reference: String,
        idempotencyKey: String
    ): Result<Authorization, PaymentError> =
        once(idempotencyKey) {
            val decline = DECLINES[method.token]
            val result: Result<Authorization, PaymentError> = when {
                method.token == SUCCEEDS -> {
                    val authorization = Authorization("auth_${Uuid.random()}", amount, reference)
                    held[authorization.id] = Held(authorization, Status.AUTHORIZED)
                    Ok(authorization)
                }
                decline != null -> Err(PaymentDeclined(decline))
                else -> Err(InvalidPaymentMethod(method.token))
            }
            result
                .onOk { authorization ->
                    publish(PaymentAuthorized(
                        sequenceNumber = next(),
                        createdAt = clock(),
                        reference,
                        authorizationId = authorization.id,
                        amount
                    ))
                }
                .onErr { error -> fail(reference, null, error) }
        }

    override suspend fun capture(authorizationId: String, idempotencyKey: String): Result<Capture, PaymentError> =
        once(idempotencyKey) {
            close(authorizationId, Status.CAPTURED) { authorization ->
                val capture = Capture("cap_${Uuid.random()}", authorization.id, authorization.amount)
                publish(
                    PaymentCaptured(
                        sequenceNumber = next(),
                        createdAt = clock(),
                        reference = authorization.reference,
                        authorizationId = authorization.id,
                        captureId = capture.id,
                        amount = capture.amount
                    )
                )
                capture
            }
        }

    override suspend fun void(authorizationId: String, idempotencyKey: String): Result<Unit, PaymentError> =
        once(idempotencyKey) {
            close(authorizationId, Status.VOIDED) { authorization ->
                publish(PaymentVoided(
                    sequenceNumber = next(),
                    createdAt = clock(),
                    reference = authorization.reference,
                    authorizationId = authorization.id
                ))
            }
        }

    /** What has happened to the authorization, as a vendor's dashboard would show it */
    suspend fun findStatus(authorizationId: String): Status? =
        mutex.withLock { held[authorizationId]?.status }

    /** Only a held authorization can be captured or voided, and only once */
    private fun <T> close(
        authorizationId: String,
        status: Status,
        result: (Authorization) -> T
    ): Result<T, PaymentError> {
        val current = held[authorizationId]
        val error = when {
            current == null -> AuthorizationNotFound(authorizationId)
            current.status != Status.AUTHORIZED -> AuthorizationClosed(authorizationId)
            else -> {
                held[authorizationId] = Held(current.authorization, status)
                return Ok(result(current.authorization))
            }
        }
        fail(current?.authorization?.reference, authorizationId, error)
        return Err(error)
    }

    private fun next(): Int = ++sequenceNumber

    private fun publish(event: PaymentEvent) {
        val _ = _events.tryEmit(event)
    }

    private fun fail(reference: String?, authorizationId: String?, error: PaymentError) {
        val _ = _errors.tryEmit(PaymentFailed(
            sequenceNumber = next(),
            createdAt = clock(),
            reference,
            authorizationId,
            error
        ))
    }

    /** Runs [call] the first time that [idempotencyKey] is used, under the lock, so that it publishes once */
    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> once(
        idempotencyKey: String,
        call: () -> Result<T, PaymentError>
    ): Result<T, PaymentError> =
        mutex.withLock {
            results.getOrPut(idempotencyKey) { call() as Result<Any, PaymentError> } as Result<T, PaymentError>
        }

    companion object {
        const val SUCCEEDS = "pm_card_visa"

        private val DECLINES = mapOf(
            "pm_card_chargeDeclined" to DeclineReason.CARD_DECLINED,
            "pm_card_chargeDeclinedInsufficientFunds" to DeclineReason.INSUFFICIENT_FUNDS,
            "pm_card_chargeDeclinedExpiredCard" to DeclineReason.EXPIRED_CARD,
            "pm_card_chargeDeclinedProcessingError" to DeclineReason.PROCESSING_ERROR
        )
    }
}
