package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Err
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.time.Duration

/**
 * Simulates records this reader can't read, such as ones a newer writer added: every record in
 * [delegate] under [key] comes back as a decode failure, giving [reason], and the rest as they are
 */
class UnreadableRecordLog<E : Any>(
    private val delegate: EventLog<E>,
    private val key: String,
    private val reason: String = "Unknown event"
) : EventLog<E> by delegate {

    override fun consumer(group: String, ownership: Ownership): EventConsumer<E> {
        val consumer = delegate.consumer(group, ownership)
        return object : EventConsumer<E> by consumer {
            override suspend fun poll(max: Int, wait: Duration) =
                consumer.poll(max, wait).map { records -> records.map { it.unreadable() } }
        }
    }

    override fun readAll(after: Collection<LogPosition>, streams: (String) -> Boolean): Flow<LogRecord<E>> =
        delegate.readAll(after, streams).map { it.unreadable() }

    override fun follow(recent: Int): Flow<LogRecord<E>> = delegate.follow(recent).map { it.unreadable() }

    private fun LogRecord<E>.unreadable(): LogRecord<E> =
        if (key == this@UnreadableRecordLog.key) copy(event = Err(EventDecodeFailed(reason))) else this
}
