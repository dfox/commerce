package io.dfox.commerce.infrastructure.search.opensearch

import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.DockerImageName
import java.time.Duration
import kotlin.uuid.Uuid

/** One OpenSearch, in a container, shared by every test in the run. Testcontainers removes it when the run ends. */
object OpenSearchTestServer {
    private const val PORT = 9200

    private val openSearch = GenericContainer(DockerImageName.parse("opensearchproject/opensearch:3.9.0"))
        .withExposedPorts(PORT)
        .withEnv("discovery.type", "single-node")
        // Plain HTTP with no password, as for a server only the application can reach
        .withEnv("DISABLE_SECURITY_PLUGIN", "true")
        .withEnv("DISABLE_INSTALL_DEMO_CONFIG", "true")
        .withEnv("OPENSEARCH_JAVA_OPTS", "-Xms512m -Xmx512m")
        // A CI runner's disk can be over 95% full by the integrated suite, and OpenSearch would then refuse
        // to make any index, which protects nothing in a container thrown away after the run
        .withEnv("cluster.routing.allocation.disk.threshold_enabled", "false")
        .waitingFor(Wait.forHttp("/_cluster/health").forPort(PORT).forStatusCode(200).withStartupTimeout(Duration.ofMinutes(3)))
        .apply { start() }

    val url: String
        get() = "http://${openSearch.host}:${openSearch.getMappedPort(PORT)}"

    /** An index of its own, sorting by [sorts], so that one test never finds another's documents. Whoever asks for it closes it. */
    fun index(sorts: Set<String>): OpenSearchIndex = OpenSearchIndex(OpenSearchConfig(url, index = "test-${Uuid.random()}"), sorts)

    /** An index of records of its own, so that one test never finds another's records. Whoever asks for it closes it. */
    fun recordIndex(): OpenSearchRecordIndex = OpenSearchRecordIndex(OpenSearchConfig(url, records = "test-records-${Uuid.random()}"))
}
