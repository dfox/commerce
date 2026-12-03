package io.dfox.commerce.api

import io.dfox.commerce.service.Actor as ServiceActor
import kotlin.uuid.Uuid

/**
 * Who started the work an event came from, for clients. The client owns how it's shown, and
 * frontend/src/events/types.ts mirrors this.
 *
 * @property kind a stable name for which kind of actor it is
 */
sealed class Actor(val kind: String) {
    /**
     * A shopper, anonymous or signed in.
     *
     * @property id the shopper's ID
     */
    data class Shopper(val id: Uuid) : Actor("SHOPPER")

    /**
     * An admin, or a program signed in as one.
     *
     * @property id their ID in the identity provider's realm
     */
    data class Admin(val id: String) : Actor("ADMIN")

    /** Someone with no session */
    data object Visitor : Actor("VISITOR")

    /**
     * A periodic job, or a subscription handling a record that named no actor.
     *
     * @property name its name
     */
    data class Process(val name: String) : Actor("PROCESS")
}

/**
 * Maps an actor for clients.
 *
 * @return its [Actor]
 */
fun ServiceActor.toApi(): Actor =
    when (this) {
        is ServiceActor.Shopper -> Actor.Shopper(shopperId.value)
        is ServiceActor.Admin -> Actor.Admin(subject)
        ServiceActor.Visitor -> Actor.Visitor
        is ServiceActor.Process -> Actor.Process(name)
    }
