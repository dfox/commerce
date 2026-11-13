# Build and test

[← README](../README.md)

## The build

A project with a Kotlin backend and a React frontend usually ends up with two builds, and two sets of instructions for getting started. Here Gradle owns the whole thing, frontend included, so there's no separate frontend step.

Every module applies `commerce.kotlin`, a convention plugin in `build-logic`. It sets the JVM toolchain, the return-value checker, warnings as errors, JaCoCo and `kotlin.test`. Versions are in `gradle/libs.versions.toml`, and Ktor's have a catalog of their own. A module uses `api` dependencies only for what its public types expose, such as `commerce-core`'s `Result` and `Flow`, and `implementation` for everything else.

The frontend belongs to `commerce-http`, since its routes are what serve it. The `node-gradle` plugin downloads a pinned version of Node. `buildFrontend` runs `tsc --noEmit` and esbuild, and `processResources` copies the output to `static`, where Ktor serves it from the classpath.

No dependency is allowed to run an install script. npm blocks them unless `allowScripts` in `package.json` approves them. esbuild's is denied there, which also stops npm warning about it. Its native binary already comes from an `@esbuild/<platform>` package in the lockfile, so its `postinstall` would only check that binary again.

The build is also cached. Parallel builds, the build cache and the configuration cache are turned on, and the npm tasks declare their inputs and outputs. So when nothing has changed, `./gradlew check` takes a second or two.

## Working on the frontend

Run `./gradlew run` in one terminal and `./gradlew -t :commerce-http:processResources` in another. Whenever a frontend file changes, Gradle rebuilds the app without restarting the server, and you refresh the browser to see it. That works because `run` puts `commerce-http`'s resources directory ahead of its jar on the classpath. There's no dev server, which gives up hot reloading in exchange for fewer tools *(inferred)*.

## Tests

`./gradlew check` runs everything, and GitHub Actions runs it on every push to `main` and every pull request.

The server tests use `kotlin.test`. Domain and service tests call the code directly with in-memory repositories and an injected clock. That way a test can set up expiry or a race exactly, without waiting on a real clock. `ServerTest` drives the HTTP API through Ktor's test host.

Each test lives in the lowest module that has what it needs. Domain and validation tests sit beside their code. Service and infrastructure tests need the in-memory repositories, so they're in `commerce-infrastructure`, whose test fixtures hold the helpers for reading what reached a topic. Tests that need the whole application, such as `ServerTest`, the restart tests, the cluster tests and `ShoppersTest`, which runs the [shoppers](shoppers.md) against it, are in `commerce-app`, because that's where `Dependencies` is. Product helpers are in `commerce-core`'s test fixtures. `commerce-messaging`'s test fixtures hold `EventLogContract`, which `InMemoryEventLogTest` runs, and `UnreadableRecordLog`, for testing what happens to a record that can't be read.

Some things can only really be tested against the real server:

- The Redis store. `RedisStoreTest` runs the same `StoreContract` as `InMemoryStoreTest`, against Redis started in Docker by Testcontainers, with a key prefix of its own for each test.
- Restarting on Redis. `RedisRestartTest` starts the components twice over the same topics and Redis, from `RedisTestServer` in `commerce-redis`'s test fixtures. It checks that the second start finds everything without reading it from the topics again.
- The Kafka log. `KafkaEventLogTest` runs the same `EventLogContract` against Kafka, started in Docker by Testcontainers. `KafkaTestBroker` starts it once for the whole run, and each test makes topics and groups with a prefix of its own, so tests never see each other's records.

`check` needs Docker running for those, and nothing else does. Every other test, the services' included, uses the log and the store in memory. `StoreCodecsTest` is worth a mention here, because it covers a lot of what Redis would catch without needing Docker. It runs a purchase and a return on a store that writes every value with its codec and reads it back, as Redis would, so a value without a codec fails.

The frontend tests use Node's built-in test runner through the `testFrontend` task, so there's no test library to install. esbuild bundles each test first, because Node can't load JSX or JSON imports. There's no DOM, so the tests cover logic, such as reading typed prices, ordering the event log and explaining API errors.

The frontend keeps its own copy of the wire types it switches on: `ApiError` and `FieldProblem` in `apiError.ts`, `ProductChange` in `productChange.ts` and `Event` as `LogEvent` in `EventLog.tsx`. Each compiler checks its own side, but neither can see the other. Say someone adds an error code on the server and forgets the client: the shopper gets a band reading `undefined`. So `FrontendMirrorTest` in `commerce-http` builds an example of every case, checks there's one for each subclass, and writes them as the server would into `build/frontend-mirror/examples.ts`, each typed by the frontend's copy. Events are mapped from domain events, so every reason and error code in them is one the server really sends. The `checkFrontendMirrors` task then type checks that file with `tsconfig.mirror.json`. A case, field or value the frontend doesn't know of fails, and so does a case the frontend has that the server never sends. A string field the frontend narrows to a list of values, such as a decline reason, is only checked one way: a value the frontend lists and the server never sends goes unnoticed.

## Architecture rules

Some design rules are beyond what the compiler can check. `SourceRulesTest` uses [Konsist](https://docs.konsist.lemonappdev.com/) to check those. It fails if:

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

`./gradlew testCodeCoverageReport` writes one coverage report across every module to `commerce-app/build/reports/jacoco/testCodeCoverageReport/html`. It has to be one report, because the services are tested from `commerce-infrastructure` and the routes from `commerce-app`. A module's own report would show them as never run.
