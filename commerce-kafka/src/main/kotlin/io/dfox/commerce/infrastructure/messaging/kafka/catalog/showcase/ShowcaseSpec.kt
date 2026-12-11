package io.dfox.commerce.infrastructure.messaging.kafka.catalog.showcase

import io.dfox.commerce.domain.catalog.showcase.Showcase
import io.dfox.commerce.domain.catalog.showcase.ShowcaseCreated
import io.dfox.commerce.domain.catalog.showcase.ShowcaseEvent
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.infrastructure.avro.ShowcaseAvro
import io.dfox.commerce.infrastructure.avro.StoredShowcaseAvro
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.AggregateSpec

/**
 * Showcases as commands. Each name is unique, which the task that owns its partition checks,
 * since a showcase's ID is made to go to its name's partition, as a product's is to its SKU's.
 */
internal object ShowcaseSpec {
    /**
     * Finds a name's place, which is also the unique key it claims.
     *
     * @param name the showcase's name
     * @return its place
     */
    fun placeOf(name: ShowcaseName): String = "name/${name.value}"

    /** How showcases are saved */
    val spec = AggregateSpec<ShowcaseEvent, Showcase>(
        name = TopicSpecs.showcases.name,
        events = ShowcaseAvro,
        state = StoredShowcaseAvro,
        keyOf = { event -> event.showcaseId.toString() },
        sequenceNumberOf = ShowcaseEvent::sequenceNumber,
        creates = { event -> event is ShowcaseCreated },
        versionOf = Showcase::version,
        apply = { current, event ->
            if (event is ShowcaseCreated) {
                Showcase.applyCreate(event)
            }
            else {
                checkNotNull(current) { "${event.showcaseId} was changed before it was created" }.applyEvent(event)
            }
        },
        indexesOf = { showcase -> listOf(placeOf(showcase.name)) },
        uniqueKeysOf = { event -> if (event is ShowcaseCreated) listOf(placeOf(event.name)) else emptyList() }
    )
}
