package io.dfox.commerce.infrastructure.store.redis

import io.dfox.commerce.infrastructure.store.StoreCodec
import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.DockerImageName
import kotlin.uuid.Uuid

/** One Redis, in a container, shared by every test in the run. Testcontainers removes it when the run ends. */
object RedisTestServer {
    private const val PORT = 6379

    private val redis = GenericContainer(DockerImageName.parse("redis:8.2")).withExposedPorts(PORT).apply { start() }

    val url: String
        get() = "redis://${redis.host}:${redis.getMappedPort(PORT)}"

    /**
     * A store whose keys have a prefix of their own, so that one test's never meet another's, and
     * which writes on [writers] connections. Whoever asks for it closes it.
     */
    fun store(codecs: List<StoreCodec<*>>, writers: Int = WRITERS): RedisStore =
        RedisStore(RedisConfig(url, prefix = "test-${Uuid.random()}:"), codecs, writers)

    // A test writes far less than a server, and tests run at the same time, each with its own connections
    private const val WRITERS = 2
}
