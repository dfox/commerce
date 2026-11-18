package io.dfox.commerce.infrastructure.payments

import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.infrastructure.messaging.TopicSpecs

/**
 * Where a test's processor sends its webhooks, which are also its records. With one partition, as
 * a test that reads them back makes its servers, they're read back in the order the processor sent them.
 */
fun TestServers.webhooks() = log(TopicSpecs.paymentWebhooks)
