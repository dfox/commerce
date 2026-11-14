import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters

/**
 * Held by a module's tests while they run, and by one module's at a time. Each module's tests
 * start their own Kafka, Redis and OpenSearch in containers, and run their test classes side by
 * side, so two modules at once on a laptop starve the broker until it fences itself off.
 */
abstract class TestRuns : BuildService<BuildServiceParameters.None>
