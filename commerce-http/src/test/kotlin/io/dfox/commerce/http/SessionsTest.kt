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
}
