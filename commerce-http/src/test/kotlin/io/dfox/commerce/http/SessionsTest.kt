package io.dfox.commerce.http

import io.dfox.commerce.domain.sales.shopper.ShopperId
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class SessionsTest {

    private fun base64Of(size: Int) = Base64.getEncoder().encodeToString(ByteArray(size) { it.toByte() })

    @Test
    fun `a session key is read from base64 of at least 32 bytes`() {
        assertNotNull(SessionKey.parse(base64Of(SessionKey.MIN_BYTES)))
        assertNotNull(SessionKey.parse(" ${base64Of(64)}\n"))
    }

    @Test
    fun `a session key that is too short or not base64 is refused`() {
        assertNull(SessionKey.parse(base64Of(SessionKey.MIN_BYTES - 1)))
        assertNull(SessionKey.parse("not base64!"))
        assertNull(SessionKey.parse(""))
    }

    @Test
    fun `a session is read back as it was written`() {
        val session = ShopperSession(ShopperId.random(), Instant.parse("2026-01-31T12:00:00Z"))

        assertEquals(session, ShopperSessionSerializer.deserialize(ShopperSessionSerializer.serialize(session)))
    }

    @Test
    fun `a session this server did not write is a bug, since its seal would have failed`() {
        for (text in listOf("", "not-a-uuid 100", "${ShopperId.random()}", "${ShopperId.random()} soon", "${ShopperId.random()} 1 2")) {
            val _ = assertFailsWith<IllegalStateException>(text) { ShopperSessionSerializer.deserialize(text) }
        }
    }

    @Test
    fun `an admin's session and a sign-in are read back as they were written, with spaces in what the realm chose`() {
        val session = AdminSession("an admin", Instant.parse("2026-01-31T12:00:00Z"), Instant.parse("2026-01-31T13:00:00Z"))
        val attempt = SignInAttempt(
            state = "state",
            nonce = "nonce",
            verifier = "verifier",
            returnTo = "/admin/log?kind=product&id=a b",
            expiresAt = Instant.parse("2026-01-31T12:10:00Z")
        )

        assertEquals(session, AdminSessionSerializer.deserialize(AdminSessionSerializer.serialize(session)))
        assertEquals(attempt, SignInAttemptSerializer.deserialize(SignInAttemptSerializer.serialize(attempt)))
    }

    @Test
    fun `an admin's session or a sign-in this server did not write is a bug`() {
        for (text in listOf("", "1 2", "soon 2 admin", "1 later admin")) {
            val _ = assertFailsWith<IllegalStateException>(text) { AdminSessionSerializer.deserialize(text) }
        }
        for (text in listOf("", "state nonce verifier /", "state nonce verifier soon /")) {
            val _ = assertFailsWith<IllegalStateException>(text) { SignInAttemptSerializer.deserialize(text) }
        }
    }
}
