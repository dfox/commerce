package io.dfox.commerce.infrastructure.catalog.photo.s3

import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.DockerImageName
import java.time.Duration
import kotlin.uuid.Uuid


/** One SeaweedFS, in a container, shared by every test in the run. Testcontainers removes it when the run ends. */
object S3TestServer {
    private const val PORT = 8333
    const val ACCESS_KEY = "commerce"
    const val SECRET_KEY = "commerce-secret"
    const val DOCKER_IMAGE_NAME = "chrislusf/seaweedfs:4.51"

    private val seaweed = GenericContainer(DockerImageName.parse(DOCKER_IMAGE_NAME))
        .withExposedPorts(PORT)
        // Each test's bucket takes 7 volumes of its own. By default the limit on volumes is the free disk
        // divided by their size, which on a CI runner's small disk runs out partway through the run, and
        // every save after that fails. An empty volume takes almost no disk, so the limit is set instead
        .withCommand("server", "-dir=/data", "-s3", "-master.volumeSizeLimitMB=64", "-volume.max=1000")
        // Only requests signed with these keys are let in, so the tests check the signing too
        .withEnv("AWS_ACCESS_KEY_ID", ACCESS_KEY)
        .withEnv("AWS_SECRET_ACCESS_KEY", SECRET_KEY)
        .waitingFor(Wait.forLogMessage(".*Start Seaweed S3 API Server.*", 1).withStartupTimeout(Duration.ofMinutes(2)))
        .apply { start() }

    val url: String
        get() = "http://${seaweed.host}:${seaweed.getMappedPort(PORT)}"

    /** A store with a bucket of its own, so that one test never finds another's photos. Whoever asks for it closes it. */
    fun store(): S3PhotoStore = S3PhotoStore(config(bucket = "test-${Uuid.random()}"))

    fun config(bucket: String): S3Config = S3Config(url, ACCESS_KEY, SECRET_KEY, bucket)
}
