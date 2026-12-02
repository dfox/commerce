package io.dfox.commerce.domain.operations.deadletter

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.validation.MaxLengthExceeded
import io.dfox.commerce.validation.Required
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class DeadLetterTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val later = at + 5.minutes

    // Waiting, at version 0, after failing [attempts] times to restock
    private fun deadLettered(attempts: Int = 10) =
        DeadLetter.applyCreate(
            DeadLetter.create(
                DeadLetterId.random(),
                subscription = "inventory-from-sales",
                source = "sales",
                position = "0@12",
                key = "order-1",
                eventType = "ReturnAccepted",
                reason = "InventoryRefused",
                attempts,
                at = at
            )
        )

    private fun restored(version: Int = 0, failedReplays: Int = 0) =
        deadLettered().let { deadLetter ->
            DeadLetter.restore(
                deadLetter.id,
                version,
                deadLetter.subscription,
                deadLetter.source,
                deadLetter.position,
                deadLetter.key,
                deadLetter.eventType,
                deadLetter.reason,
                deadLetter.attempts,
                failedReplays,
                deadLetter.deadLetteredAt,
                deadLetter.status
            )
        }

    private val reason = DismissalReason.of("Refunded by hand").unwrap()

    @Test
    fun `a new dead letter is waiting with where its record is and why it failed`() {
        val deadLetter = deadLettered()

        assertEquals(DeadLetterStatus.Waiting, deadLetter.status)
        assertEquals("0@12", deadLetter.position)
        assertEquals("InventoryRefused", deadLetter.reason)
        assertEquals(at, deadLetter.deadLetteredAt)
    }

    @Test
    fun `a replay that fails keeps it waiting with the new reason`() {
        val deadLetter = deadLettered()

        val failed = deadLetter.applyEvent(deadLetter.replayFailed("Unknown type", later).unwrap())

        assertEquals(DeadLetterStatus.Waiting, failed.status)
        assertEquals("Unknown type", failed.reason)
        assertEquals(1, failed.failedReplays)
        assertEquals(1, failed.version)
    }

    @Test
    fun `once replayed or dismissed it can be neither again`() {
        val deadLetter = deadLettered()
        val replayed = deadLetter.applyEvent(deadLetter.replayed(later).unwrap())
        val dismissed = deadLetter.applyEvent(deadLetter.dismiss(reason, later).unwrap())

        assertEquals(DeadLetterStatus.Replayed(later), replayed.status)
        assertEquals(DeadLetterStatus.Dismissed(reason, later), dismissed.status)
        listOf(replayed, dismissed).forEach { closed ->
            assertEquals(DeadLetterClosed(closed.status), closed.replayed(later).getError())
            assertEquals(DeadLetterClosed(closed.status), closed.replayFailed("Again", later).getError())
            assertEquals(DeadLetterClosed(closed.status), closed.dismiss(reason, later).getError())
        }
    }

    @Test
    fun `a dismissal needs a reason that isn't too long`() {
        assertEquals(Required, DismissalReason.of("  ").getError())
        assertEquals(
            MaxLengthExceeded(DismissalReason.MAX_LENGTH, DismissalReason.MAX_LENGTH + 1),
            DismissalReason.of("x".repeat(DismissalReason.MAX_LENGTH + 1)).getError()
        )
        assertEquals("Refunded by hand", DismissalReason.of(" Refunded by hand ").unwrap().value)
    }

    @Test
    fun `applying another dead letter's event or one out of order is a bug`() {
        val deadLetter = deadLettered()

        val _ = assertFailsWith<IllegalStateException> {
            deadLetter.applyEvent(deadLettered().replayed(later).unwrap())
        }
        val _ = assertFailsWith<IllegalStateException> {
            deadLetter.applyEvent(DeadLetterReplayed(deadLetter.id, sequenceNumber = 2, createdAt = later))
        }
    }

    @Test
    fun `a dead letter that never failed or failed a negative number of replays is a bug`() {
        val _ = assertFailsWith<IllegalArgumentException> { deadLettered(attempts = 0) }
        val _ = assertFailsWith<IllegalArgumentException> { restored(failedReplays = -1) }
    }

    @Test
    fun `restoring a negative version is a bug`() {
        val _ = assertFailsWith<IllegalArgumentException> { restored(version = -1) }
    }

    @Test
    fun `applying an event to a closed dead letter is a bug`() {
        val deadLetter = deadLettered()
        val replayed = deadLetter.applyEvent(deadLetter.replayed(later).unwrap())

        val _ = assertFailsWith<IllegalStateException> {
            replayed.applyEvent(DeadLetterReplayFailed(deadLetter.id, sequenceNumber = 2, createdAt = later, reason = "Again"))
        }
    }

    @Test
    fun `a dismissal reason reads as its text`() {
        assertEquals("Refunded by hand", reason.toString())
    }
}
