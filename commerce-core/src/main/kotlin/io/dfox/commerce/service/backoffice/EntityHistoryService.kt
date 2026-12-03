package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.catalog.showcase.Showcase
import com.github.michaelbull.result.*
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.service.Recorded
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.backoffice.EntityHistoryServiceError.*

/**
 * Any entity's log, and the entity as it was at any version in it, so the admin can see that an
 * aggregate is its events. It's a tool for looking into one entity, so it reads the events from
 * where they're kept for good, through [entityEvents], rather than keeping a copy of them, and
 * rebuilds a version with the aggregate's own `replay`, as the application would.
 *
 * @param entityEvents where every entity's events are read from
 * @param serviceLog where errors are reported
 */
class EntityHistoryService(
    private val entityEvents: EntityEvents,
    private val serviceLog: ServiceLog
) {
    /**
     * Finds a page of an entity's events, newest first.
     *
     * @param entity the entity
     * @param before the place to start before, or null to start with the latest
     * @param size the most events the page holds
     * @return a page of its events, each with who it was for, and where the next page starts, or
     * [EntityHistoryServiceError.EntityNotFound] if it has had none
     */
    suspend fun findEvents(
        entity: EntityRef,
        before: EntityHistoryCursor? = null,
        size: Int = Page.SIZE
    ): Result<Page<Recorded<EntityEvent>, EntityHistoryCursor>, EntityHistoryServiceError> =
        historyOf(entity)
            .toResultOr { EntityNotFound(entity) }
            .map { history -> pageOf(history.events, before, size) }
            .publishError()

    /**
     * Rebuilds an entity as it was straight after one of its events.
     *
     * @param entity the entity
     * @param version the event's sequence number
     * @return the entity at [version], or an [EntityHistoryServiceError] if there's no such entity
     * or version
     */
    suspend fun findVersion(entity: EntityRef, version: Int): Result<EntityVersionView, EntityHistoryServiceError> =
        historyOf(entity)
            .toResultOr { EntityNotFound(entity) }
            .andThen { history -> history.versionAt(version).toResultOr { VersionNotFound(entity, version) } }
            .publishError()

    /** Up to [size] of [events] before [before], or from the latest, newest first */
    private fun pageOf(
        events: List<Recorded<EntityEvent>>,
        before: EntityHistoryCursor?,
        size: Int
    ): Page<Recorded<EntityEvent>, EntityHistoryCursor> {
        if (size < 1) {
            throw IllegalArgumentException("A page must hold at least one event, not $size")
        }
        val newer = events.filter { recorded -> before == null || recorded.event.sequenceNumber < before.sequenceNumber }
        val page = newer.takeLast(size).reversed()

        val next = if (newer.size > size) {
            EntityHistoryCursor(page.last().event.sequenceNumber)
        } else {
            null
        }
        return Page(page, next)
    }

    /** [entity]'s events, with how to rebuild it at each, or null if it has none */
    private suspend fun historyOf(entity: EntityRef): EntityHistory? =
        when (entity) {
            is EntityRef.Product ->
                historyOf(entityEvents.findProductEvents(entity.id), EntityEvent::Product) { events ->
                    Product.replay(events)?.let(EntityVersionView::Product)
                }
            is EntityRef.Attribute ->
                historyOf(entityEvents.findAttributeEvents(entity.id), EntityEvent::Attribute) { events ->
                    Attribute.replay(events)?.let(EntityVersionView::Attribute)
                }
            is EntityRef.ProductFamily ->
                historyOf(entityEvents.findProductFamilyEvents(entity.id), EntityEvent::ProductFamily) { events ->
                    ProductFamily.replay(events)?.let(EntityVersionView::ProductFamily)
                }
            is EntityRef.Showcase ->
                historyOf(entityEvents.findShowcaseEvents(entity.id), EntityEvent::Showcase) { events ->
                    Showcase.replay(events)?.let(EntityVersionView::Showcase)
                }
            is EntityRef.Cart ->
                historyOf(entityEvents.findCartEvents(entity.id), EntityEvent::Cart) { events ->
                    Cart.replay(events)?.let(EntityVersionView::Cart)
                }
            is EntityRef.Checkout ->
                historyOf(entityEvents.findCheckoutEvents(entity.id), EntityEvent::Checkout) { events ->
                    Checkout.replay(events)?.let(EntityVersionView::Checkout)
                }
            is EntityRef.Order ->
                historyOf(entityEvents.findOrderEvents(entity.id), EntityEvent::Order) { events ->
                    Order.replay(events)?.let(EntityVersionView::Order)
                }
            is EntityRef.Reservation ->
                historyOf(entityEvents.findReservationEvents(entity.id), EntityEvent::Reservation) { events ->
                    Reservation.replay(events)?.let(EntityVersionView::Reservation)
                }
        }

    /**
     * [recorded]'s events, each wrapped as an [EntityEvent] by [wrap], and rebuilt at a version by
     * [replay], which is given the events up to it. Null if there are none.
     */
    private fun <E : Any> historyOf(
        recorded: List<Recorded<E>>,
        wrap: (E) -> EntityEvent,
        replay: (List<E>) -> EntityVersionView?
    ): EntityHistory? {
        if (recorded.isEmpty()) {
            return null
        }
        val wrapped = recorded.map { it.map(wrap) }
        val events = recorded.map { it.event }
        return EntityHistory(wrapped) { version ->
            if (wrapped.none { it.event.sequenceNumber == version }) {
                null
            }
            else {
                replay(events.filterIndexed { index, _ -> wrapped[index].event.sequenceNumber <= version })
            }
        }
    }

    /**
     * An entity's events, oldest first, each with who it was for, and the entity at a version, or
     * null if it never had that one
     */
    private class EntityHistory(val events: List<Recorded<EntityEvent>>, val versionAt: (Int) -> EntityVersionView?)

    /** Reports the error, if there is one, to the service log */
    private suspend fun <T> Result<T, EntityHistoryServiceError>.publishError(): Result<T, EntityHistoryServiceError> =
        onErr { error -> serviceLog.recordError(error) }
}
