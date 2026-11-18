package io.dfox.commerce.service

import io.mockk.MockKVerificationScope
import io.mockk.coVerify

/**
 * Checks that [call] was made, [times] times if it's given, or else at least once. It's MockK's
 * coVerify, but [call] returns what it calls, so a verified call that returns a Result, such as a
 * save, isn't a dropped Result to the return-value checker.
 */
fun coVerifyCalled(times: Int? = null, call: suspend MockKVerificationScope.() -> Any?) =
    if (times == null) {
        coVerify { val _ = call() }
    }
    else {
        coVerify(exactly = times) { val _ = call() }
    }
