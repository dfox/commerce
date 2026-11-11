# Build and test

[← README](../README.md)

## The build

Gradle owns the whole build, including the frontend, so there's no separate frontend step:

- **Every module applies `commerce.kotlin`**, a convention plugin in `build-logic` that sets the JVM toolchain, the return-value checker, warnings as errors, JaCoCo and `kotlin.test`. Versions are in `gradle/libs.versions.toml`, with Ktor's in its own catalog.
- **`api` dependencies are for what a module's public types expose**, such as `commerce-core`'s `Result` and `Flow`, and `implementation` for everything else.
- **The frontend belongs to `commerce-http`**, whose routes serve it. The `node-gradle` plugin downloads a pinned Node, `buildFrontend` runs `tsc --noEmit` and esbuild, and `processResources` copies the output to `static`, where Ktor serves it from the classpath.
- **No dependency runs an install script.** npm blocks them unless `allowScripts` in `package.json` approves them. esbuild's is denied there, which also stops npm warning about it: its native binary comes from an `@esbuild/<platform>` package in the lockfile, so its `postinstall` would only check that binary again.
- **The build is cached.** Parallel builds, the build cache and the configuration cache are on, and the npm tasks declare their inputs and outputs, so an unchanged `./gradlew check` takes a second or two.

## Working on the frontend

Run `./gradlew run` in one terminal and `./gradlew -t :commerce-http:processResources` in another. Gradle rebuilds the app whenever a frontend file changes, without restarting the server, and you refresh the browser to see it. That works because `run` puts `commerce-http`'s resources directory ahead of its jar on the classpath. There's no dev server, which trades hot reloading for fewer tools *(inferred)*.

## Tests

`./gradlew check` runs everything, and GitHub Actions runs it on every push to `main` and every pull request.

- **Server tests** use `kotlin.test`. Domain and service tests call the code directly with in-memory repositories and an injected clock, so expiry and races can be set up exactly. `ServerTest` drives the HTTP API through Ktor's test host.
- **Each test lives in the lowest module that has what it needs.** Domain and validation tests are beside their code. Service, infrastructure and HTTP tests need the in-memory repositories, so they're in `commerce-app`. Product helpers are `commerce-core`'s test fixtures. `commerce-messaging`'s test fixtures hold `EventLogContract`, which `InMemoryEventLogTest` runs, and `UnreadableRecordLog`, for testing what happens to a record that can't be read.
- **The Redis store is tested against a real server.** `RedisStoreTest` runs the same `StoreContract` as `InMemoryStoreTest`, against Redis started in Docker by Testcontainers, with a key prefix of its own for each test.
- **The application is restarted on a real Redis.** `RedisRestartTest` starts the components twice over the same topics and Redis, from `RedisTestServer` in `commerce-redis`'s test fixtures, and checks that the second start finds everything without reading it from the topics again. `StoreCodecsTest` needs no Docker: it runs a purchase and a return on a store that writes every value with its codec and reads it back, as Redis would, so a value without a codec fails.
- **The Kafka log is tested against a real broker.** `KafkaEventLogTest` runs the same `EventLogContract` against Kafka, started in Docker by Testcontainers. `KafkaTestBroker` starts it once for the whole run, and each test makes topics and groups with a prefix of its own, so tests never see each other's records. It also checks what only a broker does, such as a transaction that fails part way leaving nothing behind. `check` needs Docker running for these and `RedisRestartTest`, and nothing else does: every other test, including the services', uses the log and the store in memory.
- **Frontend tests** use Node's built-in test runner through the `testFrontend` task, so they need no test library. esbuild bundles each test first, because Node can't load JSX or JSON imports. There's no DOM, so they cover logic such as reading typed prices, ordering the event log and explaining API errors.

## Architecture rules

`SourceRulesTest` uses [Konsist](https://docs.konsist.lemonappdev.com/) to check the design rules the compiler can't. It fails if:

- main code unwraps a `Result`
- anything in `commerce-core` but `now()` reads the clock
- `commerce-http` imports a repository
- a domain object has a `var` or a mutable collection
- a string-wrapping value class or an aggregate has a public constructor
- anything but `Cart` makes a `CartItem`
- an event or error family doesn't extend its marker
- anything but a repository saves through an `AggregateLog`
- a package doesn't match its directory

Each failure names the line and says what to do instead.

## Coverage

`./gradlew testCodeCoverageReport` writes one coverage report across every module to `commerce-app/build/reports/jacoco/testCodeCoverageReport/html`. It's one report because the services are tested from `commerce-app`, so a module's own report would show them uncovered.
