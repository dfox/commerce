package io.dfox.commerce.shoppers

import com.github.michaelbull.result.getOrElse
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.defaultRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds

/**
 * Runs shoppers against the shop that `--target` names, prints what happened, and exits with 1
 * if the shop didn't add up at the end or couldn't be reached, so a script can tell
 */
fun main(args: Array<String>) {
    val settings = Settings.parse(args.toList()).getOrElse { invalid ->
        System.err.println(invalid.reason)
        System.err.println(Settings.USAGE)
        exitProcess(2)
    }
    val summary = client(settings.target).use { client ->
        // On every core, since on runBlocking's one thread a busy run let shoppers in late
        runBlocking(Dispatchers.Default) { Simulation(settings, client).run() }
    }.getOrElse { refusal ->
        System.err.println("${settings.target} didn't answer as a shop does: ${refusal.status} ${refusal.code ?: ""}")
        exitProcess(1)
    }
    exitProcess(if (summary.adds) 0 else 1)
}

/**
 * A client for [target] that can hold as many connections as a heavy run has requests at once,
 * so that the client is never what limits the load. A request that takes longer than
 * [REQUEST_TIMEOUT] counts as one with no answer.
 */
private fun client(target: String): HttpClient =
    HttpClient(CIO) {
        expectSuccess = false
        engine {
            maxConnectionsCount = MAX_CONNECTIONS
            endpoint.maxConnectionsPerRoute = MAX_CONNECTIONS
        }
        install(HttpTimeout) {
            requestTimeoutMillis = REQUEST_TIMEOUT.inWholeMilliseconds
        }
        defaultRequest {
            url("$target/")
        }
    }

private const val MAX_CONNECTIONS = 4096

private val REQUEST_TIMEOUT = 30.seconds
