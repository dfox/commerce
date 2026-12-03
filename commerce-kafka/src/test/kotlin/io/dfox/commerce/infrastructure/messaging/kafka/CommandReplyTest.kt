package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.CartNotFound
import io.dfox.commerce.infrastructure.avro.ProcessorAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CommandReplyTest {

    @Test
    fun `every reply is read back as it was written`() {
        val replies = listOf(
            CommandReply.Accepted,
            CommandReply.AlreadyExists,
            CommandReply.Removed,
            CommandReply.NotFound,
            CommandReply.Conflict(3),
            CommandReply.Duplicate("sku:LAMP-1"),
            CommandReply.Refused("Out of sequence: with a colon"),
            CommandReply.Rejected(CartNotFound(CartId.random())),
            CommandReply.Handled(4),
            CommandReply.Handled(null),
            CommandReply.Answered(ProcessorAnswer.Done)
        )

        replies.forEach { reply -> assertEquals(reply, CommandReply.parse(reply.encoded())) }
    }

    @Test
    fun `a reply only a bug could write can't be read`() {
        val error = assertFailsWith<IllegalStateException> { CommandReply.parse("maybe") }

        assertEquals("Unreadable reply to a command: maybe", error.message)
    }
}
