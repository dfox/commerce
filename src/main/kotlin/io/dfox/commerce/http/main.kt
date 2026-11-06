package io.dfox.commerce.http

import io.dfox.commerce.Dependencies
import io.dfox.commerce.http.configureRouting
import io.dfox.commerce.launchBusLogger
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.autohead.*

fun main(args: Array<String>) {

    embeddedServer(Netty, port = 8080) {
        configureSerialization()
        install(AutoHeadResponse)

        val dependencies = Dependencies()
        val _ = launchBusLogger(dependencies.bus)
        val _ = dependencies.cartSnapshotUpdates.launchIn(this)
        val _ = dependencies.reservationExpiry.launchIn(this)

        configureRouting(
            dependencies.cartService,
            dependencies.checkoutService,
            dependencies.adminService,
            dependencies.serviceErrors::publish
        )

    }.start(wait = true)
}