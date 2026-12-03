package io.dfox.commerce.shoppers

import com.github.michaelbull.result.getOrElse
import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.defaultRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds

/**
 * Runs shoppers against the shop that `--target` names, prints what happened, and exits with 1 if
 * the shop didn't add up at the end or couldn't be reached, so a script can tell, or with 2 if the
 * arguments don't make a run.
 *
 * @param args the options, as [Settings.USAGE] describes them
 */
fun main(args: Array<String>) {
    val settings = Settings.parse(args.toList()).getOrElse { invalid ->
        System.err.println(invalid.reason)
        System.err.println(Settings.USAGE)
        exitProcess(2)
    }
    val summary = client(settings.target).use { client ->
        // On every core, since on runBlocking's one thread a busy run let shoppers in late
        val account = ServiceAccount(client, settings.keycloak)
        runBlocking(Dispatchers.Default) { Simulation(settings, client, account::token).run() }
    }.getOrElse { refusal ->
        System.err.println("${settings.target} didn't answer as a shop does: ${refusal.status} ${refusal.code ?: ""}")
        exitProcess(1)
    }
    exitProcess(if (summary.adds) 0 else 1)
}

/**
 * A client for [target] on the JDK's own, which opens as many connections as there are requests
 * at once, so that the client is never what limits the load, and keeps them open for the next.
 * Each connection that closes holds its port for a while, and a Mac has about 16,000 of them, so a
 * client that opened one for each request couldn't send more than a few hundred a second. A
 * request that takes longer than [REQUEST_TIMEOUT] counts as one with no answer.
 */
private fun client(target: String): HttpClient =
    HttpClient(Java) {
        expectSuccess = false
        engine {
            // Plain HTTP/1.1, rather than asking each new connection to upgrade to HTTP/2
            protocolVersion = java.net.http.HttpClient.Version.HTTP_1_1
        }
        install(HttpTimeout) {
            requestTimeoutMillis = REQUEST_TIMEOUT.inWholeMilliseconds
        }
        defaultRequest {
            url("$target/")
        }
    }

private val REQUEST_TIMEOUT = 30.seconds
