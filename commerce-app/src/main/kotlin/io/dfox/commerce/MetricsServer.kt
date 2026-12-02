package io.dfox.commerce

import io.ktor.http.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry

/**
 * Builds a server of its own that gives the metrics at `/metrics`, for Prometheus to scrape. It's
 * apart from the shop's port, so the balancer, which only forwards that one, never shows the metrics
 * to shoppers, and Prometheus reads each node's on their own.
 *
 * @param registry the metrics
 * @param port where it listens
 * @return the server, not yet started
 */
fun metricsServer(registry: PrometheusMeterRegistry, port: Int): EmbeddedServer<*, *> =
    embeddedServer(Netty, port = port) {
        routing {
            get("/metrics") {
                call.respondText(registry.scrape(), PROMETHEUS_TEXT)
            }
        }
    }

// The format Prometheus reads, which it tells apart by this content type
private val PROMETHEUS_TEXT = ContentType.parse("text/plain; version=0.0.4; charset=utf-8")
