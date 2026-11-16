package io.dfox.commerce.service.backoffice

import com.github.michaelbull.result.*
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.attribute.AttributeRepository
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.inventory.ReservationRepository
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.domain.sales.checkout.CheckoutRepository
import io.dfox.commerce.domain.sales.order.OrderRepository
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.backoffice.EntityHistoryServiceError.*

/**
 * Any entity's log, and the entity as it was at any version in it, so the admin can see that an
 * aggregate is its events. It reads across contexts, as the back office does, and each kind of
 * entity reads its own repository.
 */
class EntityHistoryService(
    private val productRepository: ProductRepository,
    private val attributeRepository: AttributeRepository,
    private val cartRepository: CartRepository,
    private val checkoutRepository: CheckoutRepository,
    private val orderRepository: OrderRepository,
    private val reservationRepository: ReservationRepository,
    private val serviceLog: ServiceLog
) {
    /**
     * A page of [entity]'s events, newest first, starting before [before] or from the latest. A
     * page reads only its own events, so an old page costs no more than a new one.
     */
    suspend fun findEvents(
        entity: EntityRef,
        before: EntityHistoryCursor? = null,
        size: Int = Page.SIZE
    ): Result<Page<EntityEvent, EntityHistoryCursor>, EntityHistoryServiceError> =
        findLatestVersion(entity)
            .toResultOr { EntityNotFound(entity) }
            .map { latest -> pageOf(entity, latest, before, size) }
            .publishError()

    /** [entity] as it was straight after its event with sequence number [version] */
    suspend fun findVersion(entity: EntityRef, version: Int): Result<EntityVersionView, EntityHistoryServiceError> =
        findLatestVersion(entity)
            .toResultOr { EntityNotFound(entity) }
            .andThen { findVersionOf(entity, version).toResultOr { VersionNotFound(entity, version) } }
            .publishError()

    /** Up to [size] of [entity]'s events before [before], or from [latest], newest first */
    private suspend fun pageOf(
        entity: EntityRef,
        latest: Int,
        before: EntityHistoryCursor?,
        size: Int
    ): Page<EntityEvent, EntityHistoryCursor> {
        if (size < 1) {
            throw IllegalArgumentException("A page must hold at least one event, not $size")
        }
        val newest = minOf(before?.sequenceNumber?.minus(1) ?: latest, latest)
        if (newest < 0) {
            return Page(emptyList(), null)
        }
        val oldest = (newest - size + 1).coerceAtLeast(0)
        val events = findEventsOf(entity, oldest, newest)
        return Page(events.reversed(), if (oldest > 0) EntityHistoryCursor(oldest) else null)
    }

    /** The sequence number of [entity]'s latest event, or null if there's no such entity */
    private suspend fun findLatestVersion(entity: EntityRef): Int? =
        when (entity) {
            is EntityRef.Product -> productRepository.findById(entity.id)?.version
            is EntityRef.Attribute -> attributeRepository.findById(entity.id)?.version
            is EntityRef.Cart -> cartRepository.findCart(entity.id)?.version
            is EntityRef.Checkout -> checkoutRepository.findById(entity.id)?.version
            is EntityRef.Order -> orderRepository.findById(entity.id)?.version
            is EntityRef.Reservation -> reservationRepository.findReservation(entity.id)?.version
        }

    /** [entity]'s events from [from] to [to], oldest first */
    private suspend fun findEventsOf(entity: EntityRef, from: Int, to: Int): List<EntityEvent> =
        when (entity) {
            is EntityRef.Product -> productRepository.findEvents(entity.id, from, to).map(EntityEvent::Product)
            is EntityRef.Attribute -> attributeRepository.findEvents(entity.id, from, to).map(EntityEvent::Attribute)
            is EntityRef.Cart -> cartRepository.findEvents(entity.id, from, to).map(EntityEvent::Cart)
            is EntityRef.Checkout -> checkoutRepository.findEvents(entity.id, from, to).map(EntityEvent::Checkout)
            is EntityRef.Order -> orderRepository.findEvents(entity.id, from, to).map(EntityEvent::Order)
            is EntityRef.Reservation ->
                reservationRepository.findEvents(entity.id, from, to).map(EntityEvent::Reservation)
        }

    /** [entity] at [version], or null if it was never at that version */
    private suspend fun findVersionOf(entity: EntityRef, version: Int): EntityVersionView? =
        when (entity) {
            is EntityRef.Product -> productRepository.findVersion(entity.id, version)?.let(EntityVersionView::Product)
            is EntityRef.Attribute -> attributeRepository.findVersion(entity.id, version)?.let(EntityVersionView::Attribute)
            is EntityRef.Cart -> cartRepository.findVersion(entity.id, version)?.let(EntityVersionView::Cart)
            is EntityRef.Checkout -> checkoutRepository.findVersion(entity.id, version)?.let(EntityVersionView::Checkout)
            is EntityRef.Order -> orderRepository.findVersion(entity.id, version)?.let(EntityVersionView::Order)
            is EntityRef.Reservation ->
                reservationRepository.findVersion(entity.id, version)?.let(EntityVersionView::Reservation)
        }

    private suspend fun <T> Result<T, EntityHistoryServiceError>.publishError(): Result<T, EntityHistoryServiceError> =
        onErr { error -> serviceLog.recordError(error) }
}
