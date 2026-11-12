package io.dfox.commerce

import com.fasterxml.jackson.databind.node.ObjectNode
import com.github.michaelbull.result.mapBoth
import io.dfox.commerce.infrastructure.messaging.EventConsumer
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.JsonMessages
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.infrastructure.messaging.OperationRecord
import io.dfox.commerce.infrastructure.messaging.Ownership
import io.dfox.commerce.infrastructure.keepRunning
import io.dfox.commerce.infrastructure.messaging.SoleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val logger = LoggerFactory.getLogger("io.dfox.commerce.EventLogger")

/**
 * Logs every record in [logs], as the consumer group "logger". This is the only logging in the
 * application's own code, because its state and actions all go to a topic. Each record is logged
 * as JSON in its envelope, with its log and position, at the level the envelope gives, and a
 * failure's stack trace follows the JSON. Being a group, it carries on where it left off, as it
 * would after a restart with a broker. Each node logs the streams that [ownership] says it owns,
 * so that every record is logged by one node.
 */
class EventLogger(
    logs: List<EventLog<*>>,
    ownership: Ownership = SoleOwner,
    private val pollInterval: Duration = 1.seconds
) {
    // Each log's consumer, by the log's name
    private val consumers: Map<String, EventConsumer<*>> = logs.associate { it.name to it.consumer(GROUP, ownership) }

    /** Logs everything that's waiting, and returns how many it logged */
    suspend fun runOnce(): Int = consumers.values.sumOf { consumer -> logBatch(consumer, Duration.ZERO) }

    /**
     * Keeps logging until [scope] is cancelled, reading each log side by side, as a broker would.
     * A log that can't be read is logged here, since this is the logger, and tried again after
     * [pollInterval], while the others carry on.
     */
    fun launchIn(scope: CoroutineScope): Job = scope.launch(Dispatchers.Default) {
        consumers.forEach { (name, consumer) ->
            launch {
                keepRunning(
                    pause = pollInterval,
                    report = { e -> logger.error("Logging $name failed, and will be tried again", e) }
                ) {
                    val _ = logBatch(consumer, pollInterval)
                }
            }
        }
    }

    /** Logs what [consumer] has ready, waiting up to [wait] for something, and returns how many */
    private suspend fun <E : Any> logBatch(consumer: EventConsumer<E>, wait: Duration): Int {
        val records = consumer.poll(BATCH_SIZE, wait).flatten()
        records.forEach { record ->
            log(record)
            consumer.acknowledge(record)
        }
        return records.size
    }

    private companion object {
        const val GROUP = "logger"
        const val BATCH_SIZE = 100
    }
}

private fun log(record: LogRecord<*>) {
    record.event.mapBoth(
        success = { event -> log(record, envelopeOf(event, record.key)) },
        // A record that can't be read must not stop everything after it from being logged
        failure = { error -> logger.warn("${record.log} ${record.position} can't be read: ${error.reason}") }
    )
}

/** An operation was written as JSON by the service that reported it, and anything else is written here */
private fun envelopeOf(event: Any, key: String): ObjectNode =
    if (event is OperationRecord) {
        JsonMessages.mapper.createObjectNode()
            .put("type", event.type)
            .put("level", event.level)
            .put("key", key)
            .set<ObjectNode>("payload", JsonMessages.mapper.readTree(event.payload))
            .apply { event.stackTrace?.let { put("stackTrace", it) } }
    }
    else {
        JsonMessages.envelope(event, key)
    }

private fun log(record: LogRecord<*>, envelope: ObjectNode) {
    val level = envelope.remove("level")?.asText()
    val stackTrace = envelope.remove("stackTrace")?.asText()
    val json = JsonMessages.mapper.createObjectNode()
        .set<ObjectNode>("type", envelope["type"])
        .put("log", record.log)
        .put("position", record.position.toString())
        .setAll<ObjectNode>(envelope)
        .toString()
    val message = if (stackTrace == null) json else "$json\n$stackTrace"
    when (level) {
        "ERROR" -> logger.error(message)
        "WARN" -> logger.warn(message)
        else -> logger.info(message)
    }
}
