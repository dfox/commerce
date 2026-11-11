package io.dfox.commerce.infrastructure.store.redis

import org.testcontainers.containers.GenericContainer
import org.testcontainers.utility.DockerImageName

/** One Redis, in a container, shared by every test in the run. Testcontainers removes it when the run ends. */
object RedisTestServer {
    private const val PORT = 6379

    private val redis = GenericContainer(DockerImageName.parse("redis:8.2")).withExposedPorts(PORT).apply { start() }

    val url: String
        get() = "redis://${redis.host}:${redis.getMappedPort(PORT)}"
}
