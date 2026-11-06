package io.dfox.commerce.http

import io.dfox.commerce.Dependencies
import io.dfox.commerce.http.configureRouting
import io.dfox.commerce.service.launchCartSnapshotUpdates
import io.dfox.commerce.service.launchReservationExpiry
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.autohead.*

fun main(args: Array<String>) {

    embeddedServer(Netty, port = 8080) {
        configureSerialization()
        install(AutoHeadResponse)

        val dependencies = Dependencies()
        val _ = launchCartSnapshotUpdates(dependencies.cartRepository)
        val _ = launchReservationExpiry(dependencies.inventoryRepository)

        configureRouting(dependencies.cartService, dependencies.checkoutService, dependencies.adminService)

    }.start(wait = true)
}