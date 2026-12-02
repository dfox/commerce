package io.dfox.commerce.service.backoffice

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.operations.deadletter.DeadLetter
import io.dfox.commerce.domain.operations.deadletter.DeadLetterClosed
import io.dfox.commerce.domain.operations.deadletter.DeadLetterEvent
import io.dfox.commerce.domain.operations.deadletter.DeadLetterId
import io.dfox.commerce.domain.operations.deadletter.DeadLetterNotFound
import io.dfox.commerce.domain.operations.deadletter.DeadLetterRepository
import io.dfox.commerce.domain.operations.deadletter.DeadLetterStatus
import io.dfox.commerce.domain.operations.deadletter.DismissalReason
import io.dfox.commerce.domain.operations.deadletter.EarlierDeadLetterWaiting
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.backoffice.DeadLetterServiceError.DeadLetterRefused
import io.dfox.commerce.service.backoffice.DeadLetterServiceError.InvalidDismissalReason
import io.dfox.commerce.service.backoffice.DeadLetterServiceError.ReplayFailed
import io.dfox.commerce.service.coVerifyCalled
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.validation.Required
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import io.dfox.commerce.domain.operations.deadletter.DeadLetterAlreadyExists
import io.dfox.commerce.domain.operations.deadletter.DeadLetterVersionConflict
import io.dfox.commerce.domain.operations.deadletter.DeadLetterCursor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * What a person does with the dead letters. A subscription giving up on a record, and handling it
 * once it's replayed, is tested on a real log in commerce-kafka, as DeadLetterReplayTest.
 */
class DeadLetterServiceTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val repository = mockk<DeadLetterRepository>()
    private val replayer = mockk<DeadLetterReplayer>()
    private val serviceLog = mockk<ServiceLog>(relaxed = true)
    private val service = DeadLetterService(repository, replayer, serviceLog) { at }

    // Every event the repository saved, in order
    private val saves = mutableListOf<DeadLetterEvent>()

    init {
        coEvery { repository.save(capture(saves)) } returns Ok(Unit)
        coEvery { repository.findOldestWaiting(any(), any()) } returns null
    }

    /** A waiting dead letter from [subscription] at [position], as the repository has it, which replays if asked */
    private fun waiting(position: String, key: String = position, subscription: String = "inventory-from-sales"): DeadLetter {
        val deadLetter = DeadLetter.applyCreate(
            DeadLetter.create(
                DeadLetterId.random(),
                subscription,
                source = "sales",
                position,
                key,
                eventType = "ReturnAccepted",
                reason = "InventoryRefused",
                attempts = 10,
                at = at
            )
        )
        coEvery { replayer.replay(deadLetter) } returns Ok(Unit)
        return stored(deadLetter)
    }

    private fun stored(deadLetter: DeadLetter): DeadLetter {
        coEvery { repository.findDeadLetter(deadLetter.id) } returns deadLetter
        return deadLetter
    }

    @Test
    fun `recording saves what the subscription gave up on`() = runBlocking {
        val id = DeadLetterId.random()
        every { repository.newId("inventory-from-sales") } returns id

        val deadLetter = service.record(
            subscription = "inventory-from-sales",
            source = "sales",
            position = "0@1",
            key = "order-1",
            eventType = "ReturnAccepted",
            reason = "InventoryRefused",
            attempts = 10
        ).unwrap()

        assertEquals(DeadLetterStatus.Waiting, deadLetter.status)
        val created = DeadLetter.create(
            id,
            subscription = "inventory-from-sales",
            source = "sales",
            position = "0@1",
            key = "order-1",
            eventType = "ReturnAccepted",
            reason = "InventoryRefused",
            attempts = 10,
            at = at
        )
        assertEquals(listOf<DeadLetterEvent>(created), saves)
    }

    @Test
    fun `a replay that works is recorded`() = runBlocking {
        val deadLetter = waiting("0@1")

        assertEquals(DeadLetterStatus.Replayed(at), service.replay(deadLetter.id).unwrap().status)
        coVerifyCalled { replayer.replay(deadLetter) }
        assertEquals(listOf<DeadLetterEvent>(deadLetter.replayed(at).unwrap()), saves)
    }

    @Test
    fun `a replay that fails is recorded and reported and the dead letter keeps waiting`() = runBlocking {
        val deadLetter = waiting("0@1")
        coEvery { replayer.replay(deadLetter) } returns Err(ReplayFailure("Can't be read: unknown type"))

        val error = service.replay(deadLetter.id).getError()

        val stillWaiting = deadLetter.applyEvent(deadLetter.replayFailed("Can't be read: unknown type", at).unwrap())
        assertEquals(ReplayFailed(stillWaiting, "Can't be read: unknown type"), error)
        assertEquals(1, stillWaiting.failedReplays)
        assertEquals(DeadLetterStatus.Waiting, stillWaiting.status)
        assertEquals(listOf<DeadLetterEvent>(deadLetter.replayFailed("Can't be read: unknown type", at).unwrap()), saves)
        coVerifyCalled { serviceLog.recordError(ReplayFailed(stillWaiting, "Can't be read: unknown type")) }
    }

    @Test
    fun `a later dead letter with the same key waits for the earlier one`() = runBlocking {
        val earlier = waiting("0@1", key = "order-1")
        val later = waiting("0@5", key = "order-1")
        coEvery { repository.findOldestWaiting("inventory-from-sales", "order-1") } returns earlier

        assertEquals(DeadLetterRefused(EarlierDeadLetterWaiting(earlier.id)), service.replay(later.id).getError())
        coVerifyCalled(times = 0) { replayer.replay(any()) }
    }

    @Test
    fun `a closed dead letter is neither replayed nor dismissed again`() = runBlocking {
        val waiting = waiting("0@1")
        val replayed = stored(waiting.applyEvent(waiting.replayed(at).unwrap()))

        assertEquals(DeadLetterRefused(DeadLetterClosed(replayed.status)), service.replay(replayed.id).getError())
        assertEquals(DeadLetterRefused(DeadLetterClosed(replayed.status)), service.dismiss(replayed.id, "Done").getError())
        coVerifyCalled(times = 0) { replayer.replay(any()) }
    }

    @Test
    fun `an unknown dead letter is refused`() = runBlocking {
        val unknown = DeadLetterId.random()
        coEvery { repository.findDeadLetter(unknown) } returns null

        assertEquals(DeadLetterRefused(DeadLetterNotFound(unknown)), service.replay(unknown).getError())
    }

    @Test
    fun `dismissing needs a reason and sets the dead letter aside without replaying it`() = runBlocking {
        val deadLetter = waiting("0@1")
        val reason = DismissalReason.of("Refunded by hand").unwrap()

        assertEquals(InvalidDismissalReason(FieldInvalid("reason", Required)), service.dismiss(deadLetter.id, " ").getError())
        assertEquals(DeadLetterStatus.Dismissed(reason, at), service.dismiss(deadLetter.id, "Refunded by hand").unwrap().status)
        assertEquals(listOf<DeadLetterEvent>(deadLetter.dismiss(reason, at).unwrap()), saves)
        coVerifyCalled(times = 0) { replayer.replay(any()) }
    }

    @Test
    fun `replaying a subscriptions dead letters goes oldest first and holds back a key that fails again`() = runBlocking {
        val first = waiting("0@1", key = "order-1")
        val second = waiting("0@2", key = "order-2")
        val third = waiting("0@3", key = "order-1")
        coEvery { repository.findWaiting("inventory-from-sales", null, Page.SIZE) } returns Page(listOf(first, second, third), next = null)
        // The first fails, so it's still the oldest waiting with its key
        coEvery { replayer.replay(first) } returns Err(ReplayFailure("InventoryRefused"))
        coEvery { repository.findOldestWaiting("inventory-from-sales", "order-1") } returns first

        val run = service.replayWaiting("inventory-from-sales")

        assertEquals(ReplayRunView(replayed = 1, failed = 1, skipped = 1), run)
        coVerifyCalled { replayer.replay(first) }
        coVerifyCalled { replayer.replay(second) }
        coVerifyCalled(times = 0) { replayer.replay(third) }
        assertEquals(listOf<DeadLetterEvent>(first.replayFailed("InventoryRefused", at).unwrap(), second.replayed(at).unwrap()), saves)
        coVerifyCalled { serviceLog.recordEvent(DeadLettersReplayed(at, "inventory-from-sales", run)) }
    }

    @Test
    fun `recording reports a dead letter that could not be saved`() = runBlocking {
        val id = DeadLetterId.random()
        every { repository.newId("inventory-from-sales") } returns id
        val refused = DeadLetterAlreadyExists(id)
        coEvery { repository.save(any()) } returns Err(refused)

        val error = service.record(
            subscription = "inventory-from-sales",
            source = "sales",
            position = "0@1",
            key = "order-1",
            eventType = "ReturnAccepted",
            reason = "InventoryRefused",
            attempts = 10
        ).getError()

        assertEquals(DeadLetterRefused(refused), error)
        coVerifyCalled { serviceLog.recordError(DeadLetterRefused(refused)) }
    }

    @Test
    fun `a replay recorded first by another request is refused`() = runBlocking {
        val deadLetter = waiting("0@1")
        val refused = DeadLetterVersionConflict(deadLetter.id, currentVersion = 1, sequenceNumber = 1)
        coEvery { repository.save(deadLetter.replayed(at).unwrap()) } returns Err(refused)

        assertEquals(DeadLetterRefused(refused), service.replay(deadLetter.id).getError())
    }

    @Test
    fun `replaying a subscriptions dead letters reads every page`() = runBlocking {
        val first = waiting("0@1")
        val second = waiting("0@2")
        val after = DeadLetterCursor(at, first.id)
        coEvery { repository.findWaiting("inventory-from-sales", null, Page.SIZE) } returns Page(listOf(first), next = after)
        coEvery { repository.findWaiting("inventory-from-sales", after, Page.SIZE) } returns Page(listOf(second), next = null)

        assertEquals(ReplayRunView(replayed = 2, failed = 0, skipped = 0), service.replayWaiting("inventory-from-sales"))
    }
}
