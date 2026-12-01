package io.dfox.commerce.service.backoffice

import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.operations.deadletter.DeadLetter

/** Where a dead letter's record is handed to its subscription again */
interface DeadLetterReplayer {
    /**
     * Reads [deadLetter]'s record from its source afresh, and hands it to the subscription that
     * gave up on it, as if it had just arrived, or says why that failed, such as the subscription
     * refusing it again. It's handled once, here and now: it isn't retried, and no other
     * subscription sees it again.
     *
     * @param deadLetter the dead letter
     * @return nothing if the subscription handled the record, or the [ReplayFailure] saying why not
     */
    suspend fun replay(deadLetter: DeadLetter): Result<Unit, ReplayFailure>
}
