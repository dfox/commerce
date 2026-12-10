package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceEvent
import io.dfox.commerce.service.ServiceLog
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger(TopicServiceLog::class.java)

/**
 * A service's log on the operations topic, where each service's messages stay in order. Losing a
 * message mustn't fail the request that caused it, so if the topic can't take one, or it can't be
 * written as JSON, it goes to the application's logger instead.
 *
 * @param source the service whose messages it holds, such as "cart"
 * @param log the operations topic
 */
class TopicServiceLog(private val source: String, private val log: EventLog<OperationRecord>) : ServiceLog {

    /** Publishes [event] to the operations topic, or logs it if the topic can't take it */
    override suspend fun recordEvent(event: ServiceEvent) = publish(event)

    /** Publishes [error] to the operations topic, or logs it if the topic can't take it */
    override suspend fun recordError(error: ServiceError) = publish(error)

    /** Publishes [message] as an [OperationRecord], or logs it if it can't be written or the topic can't take it */
    private suspend fun publish(message: Any) {
        try {
            log.publish(JsonMessages.operation(message, source))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Couldn't publish ${message::class.simpleName} from $source to ${log.name}: $message", e)
        }
    }
}
