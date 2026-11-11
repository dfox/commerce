package io.dfox.commerce.infrastructure.inventory

import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.inventory.ReservationRepository
import io.dfox.commerce.domain.inventory.RestockRepository
import io.dfox.commerce.service.inventory.Inventory
import io.dfox.commerce.service.now
import kotlin.time.Instant

/** Inventory over topics in memory, as the services use it */
fun testInventory(
    items: InventoryRepository = EventSourcedInventoryRepository(),
    reservations: ReservationRepository = EventSourcedReservationRepository(),
    restocks: RestockRepository = EventSourcedRestockRepository(),
    clock: () -> Instant = ::now
): Inventory = Inventory(items, reservations, restocks, clock)

/** Simulates a sweep that fails, by failing to read which reservations are due */
fun failingSweeps(failure: Exception, delegate: ReservationRepository = EventSourcedReservationRepository()): ReservationRepository =
    object : ReservationRepository by delegate {
        override suspend fun findDue(at: Instant, after: io.dfox.commerce.domain.inventory.ReservationCursor?, size: Int) =
            throw failure
    }
