package io.dfox.commerce.infrastructure.catalog.showcase

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.showcase.DuplicateShowcaseName
import io.dfox.commerce.domain.catalog.showcase.Showcase
import io.dfox.commerce.domain.catalog.showcase.ShowcaseAlreadyExists
import io.dfox.commerce.domain.catalog.showcase.ShowcaseCreated
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.domain.catalog.showcase.ShowcaseNotFound
import io.dfox.commerce.domain.catalog.showcase.ShowcaseProductAdded
import io.dfox.commerce.domain.catalog.showcase.ShowcaseVersionConflict
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events
import io.dfox.commerce.infrastructure.messaging.kafka.TestLogs
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.showcase.StreamsShowcaseRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class ShowcaseRepositoryTest {

    private val logs = TestLogs()
    private val aggregates = logs.aggregates()

    @AfterTest
    fun closeLogs() = logs.close()

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val showcases = logs.log(TopicSpecs.showcases)
    private val repository = StreamsShowcaseRepository(aggregates)

    private fun created(name: ShowcaseName = ShowcaseName.HOME): ShowcaseCreated =
        Showcase.create(repository.newId(name), name, emptyList(), at).unwrap()

    private fun added(id: ShowcaseId, sequenceNumber: Int, productId: ProductId = ProductId.random()) =
        ShowcaseProductAdded(id, sequenceNumber, createdAt = at, productId)

    @Test
    fun `find returns null for an unknown showcase`() = runBlocking {
        assertNull(repository.findById(ShowcaseId.random()))
        assertNull(repository.findByName(ShowcaseName.HOME))
    }

    @Test
    fun `find reflects saved events which reach the topic`() = runBlocking {
        val productId = ProductId.random()
        val created = created()
        val added = added(created.showcaseId, 1, productId)
        repository.save(created).unwrap()
        repository.save(added).unwrap()

        val showcase = assertNotNull(repository.findById(created.showcaseId))
        assertEquals(1, showcase.version)
        assertEquals(listOf(productId), showcase.products)
        assertEquals(showcase, repository.findByName(ShowcaseName.HOME))
        assertEquals(listOf(created, added), showcases.events())
    }

    @Test
    fun `find by name finds only the showcase with that name`() = runBlocking {
        val summer = ShowcaseName.of("summer").unwrap()
        repository.save(created()).unwrap()
        repository.save(created(summer)).unwrap()

        assertEquals(summer, repository.findByName(summer)?.name)
        assertEquals(ShowcaseName.HOME, repository.findByName(ShowcaseName.HOME)?.name)
    }

    @Test
    fun `save refuses a stale change`() = runBlocking {
        val created = created()
        repository.save(created).unwrap()
        repository.save(added(created.showcaseId, 1)).unwrap()

        assertEquals(
            ShowcaseVersionConflict(created.showcaseId, currentVersion = 1, sequenceNumber = 1),
            repository.save(added(created.showcaseId, 1)).getError()
        )
    }

    @Test
    fun `save refuses a change to a showcase that does not exist`() = runBlocking {
        val id = ShowcaseId.random()

        assertEquals(ShowcaseNotFound(id), repository.save(added(id, 1)).getError())
    }

    @Test
    fun `save refuses creating a showcase twice`() = runBlocking {
        val created = created()
        repository.save(created).unwrap()

        assertEquals(ShowcaseAlreadyExists(created.showcaseId), repository.save(created).getError())
    }

    @Test
    fun `a duplicate name fails and saves nothing`() = runBlocking {
        val first = created()
        val second = created()
        repository.save(first).unwrap()

        assertEquals(DuplicateShowcaseName(ShowcaseName.HOME), repository.save(second).getError())
        assertNull(repository.findById(second.showcaseId))
        assertEquals(listOf(first), showcases.events())
    }

    @Test
    fun `only one of many concurrent creates gets the name`() = runBlocking {
        val results = (1..20).map {
            async(Dispatchers.Default) { repository.save(created()) }
        }.awaitAll()

        assertEquals(1, results.count { it.isOk })
        val _ = assertNotNull(repository.findByName(ShowcaseName.HOME))
    }
}
