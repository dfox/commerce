package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceEvent
import io.dfox.commerce.service.ServiceLog
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger(TopicServiceLog::class.java)

/**
 * A service's events and errors, published to the operations topic under [source], such as
 * "cart", so that each service's messages stay in order. Losing a message mustn't fail the request
 * that caused it, so if the topic can't take one, it goes to the application's logger instead.
 */
class TopicServiceLog(private val source: String, private val log: EventLog) : ServiceLog {

    override suspend fun recordEvent(event: ServiceEvent) = publish(event)

    override suspend fun recordError(error: ServiceError) = publish(error)

    private suspend fun publish(message: Any) {
        val json = JsonMessages.encode(message, source)
        try {
            log.publish(source, json)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Couldn't publish to ${log.name}: $json", e)
        }
    }
}
