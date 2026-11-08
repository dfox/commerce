package io.dfox.commerce

import io.dfox.commerce.http.configureRouting
import io.dfox.commerce.http.configureSerialization
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.autohead.*

fun main(args: Array<String>) {

    embeddedServer(Netty, port = 8080) {
        configureSerialization()
        install(AutoHeadResponse)

        val dependencies = Dependencies()
        val _ = launchEventLogger(dependencies.events)
        val _ = dependencies.cartSnapshotUpdates.launchIn(this)
        val _ = dependencies.reservationExpiry.launchIn(this)
        val _ = dependencies.revenueService.launchIn(this)

        configureRouting(
            dependencies.cartService,
            dependencies.checkoutService,
            dependencies.adminService,
            dependencies.revenueService.total
        )

    }.start(wait = true)
}