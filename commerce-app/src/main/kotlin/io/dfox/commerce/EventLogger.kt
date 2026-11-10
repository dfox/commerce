package io.dfox.commerce

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.node.ObjectNode
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.JsonMessages
import io.dfox.commerce.infrastructure.messaging.LogRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val logger = LoggerFactory.getLogger("io.dfox.commerce.EventLogger")

/**
 * Logs every record in [logs], as the consumer group "logger". This is the only logging in the
 * application's own code, because its state and actions all go to a topic. Each record is logged
 * at the level its envelope gives, as its envelope with its log and position, and a failure's
 * stack trace follows the JSON. Being a group, it carries on where it left off, as it would
 * after a restart with a broker.
 */
class EventLogger(
    private val logs: List<EventLog>,
    private val pollInterval: Duration = 1.seconds
) {
    private val consumers = logs.map { it.consumer(GROUP) }

    /** Logs everything that's waiting, and returns how many it logged */
    suspend fun runOnce(): Int =
        consumers.sumOf { consumer ->
            val records = consumer.poll(BATCH_SIZE).flatten()
            records.forEach { record ->
                log(record)
                consumer.acknowledge(record)
            }
            records.size
        }

    /** Keeps logging until [scope] is cancelled, waking when a log grows, or polling */
    fun launchIn(scope: CoroutineScope): Job = scope.launch(Dispatchers.Default) {
        while (true) {
            val seen = logs.map { it.size.value }
            val _ = runOnce()
            val grown = logs.mapIndexed { index, log -> log.size.filter { it > seen[index] } }
            val _ = withTimeoutOrNull(pollInterval) { merge(*grown.toTypedArray()).first() }
        }
    }

    private companion object {
        const val GROUP = "logger"
        const val BATCH_SIZE = 100
    }
}

private fun log(record: LogRecord) {
    val envelope = try {
        JsonMessages.mapper.readTree(record.value) as? ObjectNode
    } catch (_: JsonProcessingException) {
        null
    }
    if (envelope == null) {
        // A record that isn't an envelope must not stop everything after it from being logged
        logger.warn("${record.log} ${record.position}: ${record.value}")
        return
    }
    // An integration event has no level, since it's a fact for other contexts rather than a report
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
