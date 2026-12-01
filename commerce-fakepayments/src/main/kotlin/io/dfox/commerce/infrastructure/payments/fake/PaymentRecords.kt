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
    /**
     * Finds the webhook that answered a call, so a repeated call gets the same answer.
     *
     * @param idempotencyKey the call's idempotency key
     * @return the webhook, or null if no call with that key has been answered
     */
    suspend fun findAnswer(idempotencyKey: String): PaymentEvent?

    /**
     * Finds the latest webhook with a key, whose sequence number the next one with that key follows.
     *
     * @param key what the webhooks are about, as [FakeProcessorRules.keyOf] names it
     * @return the webhook, or null if there's none
     */
    suspend fun findLatest(key: String): PaymentEvent?

    /**
     * Finds an authorization.
     *
     * @param authorizationId the authorization's ID
     * @return the webhook that made it, or null if there's none
     */
    suspend fun findAuthorization(authorizationId: String): PaymentAuthorized?

    /**
     * Finds what closed an authorization.
     *
     * @param authorizationId the authorization's ID
     * @return its capture or its void, or null if it's still held
     */
    suspend fun findClosing(authorizationId: String): PaymentEvent?

    /**
     * Finds a capture.
     *
     * @param captureId the capture's ID
     * @return the webhook that made it, or null if there's none
     */
    suspend fun findCapture(captureId: String): PaymentCaptured?

    /**
     * Finds how much of a capture has been refunded.
     *
     * @param captureId the capture's ID
     * @return the total refunded, or null if none has been
     */
    suspend fun findRefunded(captureId: String): Money?
}
