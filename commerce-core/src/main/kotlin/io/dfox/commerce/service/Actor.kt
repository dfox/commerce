package io.dfox.commerce.service

import com.github.michaelbull.result.get
import io.dfox.commerce.domain.sales.shopper.ShopperId
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Who started a piece of work, such as the shopper whose request it is, so that every record the
 * work leads to can say who it was for.
 *
 * It rides in the coroutine context, as the correlation ID does, so services never take it as a
 * parameter. The HTTP layer sets it from the session, and infrastructure writes it beside each
 * record. It's here, rather than in infrastructure, because both of them need it, and so does the
 * back office, which shows it beside each event. It only ever holds an opaque ID, never a name or an
 * email, since the topics keep it for good.
 */
sealed class Actor : AbstractCoroutineContextElement(Actor) {
    /**
     * A shopper, anonymous or signed in.
     *
     * @property shopperId the shopper
     */
    data class Shopper(val shopperId: ShopperId) : Actor() {
        /**
         * Writes the actor as a record's header holds it.
         *
         * @return `shopper:` and the shopper's ID
         */
        override fun toString() = "$SHOPPER:$shopperId"
    }

    /**
     * An admin, or a program signed in as one, such as the simulated admin.
     *
     * @property subject their ID in the identity provider's realm
     */
    data class Admin(val subject: String) : Actor() {
        /**
         * Writes the actor as a record's header holds it.
         *
         * @return `admin:` and the admin's ID
         */
        override fun toString() = "$ADMIN:$subject"
    }

    /** Someone with no session, who has only looked at the shop */
    data object Visitor : Actor() {
        /**
         * Writes the actor as a record's header holds it.
         *
         * @return `visitor`
         */
        override fun toString() = VISITOR
    }

    /**
     * Work that no one asked for, such as a periodic job, or a subscription handling a record that
     * names no actor.
     *
     * @property name the job's or subscription's name
     */
    data class Process(val name: String) : Actor() {
        /**
         * Writes the actor as a record's header holds it.
         *
         * @return `process:` and the process's name
         */
        override fun toString() = "$PROCESS:$name"
    }

    /** The key the actor is found under in a coroutine context, which also reads one back */
    companion object Key : CoroutineContext.Key<Actor> {
        private const val SHOPPER = "shopper"
        private const val ADMIN = "admin"
        private const val VISITOR = "visitor"
        private const val PROCESS = "process"

        /**
         * Reads an actor, as [toString] wrote it, such as from a record's header.
         *
         * @param text the actor as text
         * @return the actor [text] names, or null if it isn't one
         */
        fun parse(text: String): Actor? {
            if (text == VISITOR) {
                return Visitor
            }
            val kind = text.substringBefore(':', missingDelimiterValue = "")
            val id = text.substringAfter(':').takeIf { it.isNotEmpty() } ?: return null
            return when (kind) {
                SHOPPER -> ShopperId.of(id).get()?.let(::Shopper)
                ADMIN -> Admin(id)
                PROCESS -> Process(id)
                else -> null
            }
        }
    }
}
