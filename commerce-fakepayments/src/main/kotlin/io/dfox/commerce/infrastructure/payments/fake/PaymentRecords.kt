package io.dfox.commerce.infrastructure.payments.fake

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payments.PaymentAuthorized
import io.dfox.commerce.domain.payments.PaymentCaptured
import io.dfox.commerce.domain.payments.PaymentEvent

/**
 * What the fake processor has recorded, as its webhooks, wherever its processor keeps them. A call
 * only reads records about its own payment, which are all in its partition.
 */
interface PaymentRecords {
    /** The webhook that answered the call with [idempotencyKey], or null if none has */
    suspend fun findAnswer(idempotencyKey: String): PaymentEvent?

    /** The latest webhook with [key], whose sequence number the next one with that key follows, or null if there's none */
    suspend fun findLatest(key: String): PaymentEvent?

    suspend fun findAuthorization(authorizationId: String): PaymentAuthorized?

    /** What closed the authorization: its capture or its void, or null if it's still held */
    suspend fun findClosing(authorizationId: String): PaymentEvent?

    suspend fun findCapture(captureId: String): PaymentCaptured?

    /** How much of the capture has gone back, or null if none has */
    suspend fun findRefunded(captureId: String): Money?
}
