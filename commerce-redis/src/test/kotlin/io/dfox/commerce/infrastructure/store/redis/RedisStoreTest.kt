package io.dfox.commerce.infrastructure.store.redis

import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.StoreContract
import io.dfox.commerce.infrastructure.store.TestValue
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.DockerImageName
import kotlin.test.AfterTest
import kotlin.uuid.Uuid

/** The store on a real Redis, held to the same contract as the store in memory */
class RedisStoreTest : StoreContract() {

    private val stores = mutableListOf<RedisStore>()

    // Each test has keys of its own, so tests never see each other's
    override fun store(): Store =
        RedisStore(
            RedisConfig(RedisTestServer.url, prefix = "test-${Uuid.random()}:"),
            codecs = listOf(StoreCodec(things, encode = { it.text.toByteArray() }, decode = { TestValue(String(it)) }))
        ).also { stores.add(it) }

    @AfterTest
    fun closeStores() = stores.forEach { it.close() }
}

/** One Redis, in a container, shared by every test in the run. Testcontainers removes it when the run ends. */
internal object RedisTestServer {
    private const val PORT = 6379

    private val redis = GenericContainer(DockerImageName.parse("redis:8.2")).withExposedPorts(PORT).apply { start() }

    val url: String
        get() = "redis://${redis.host}:${redis.getMappedPort(PORT)}"
}
