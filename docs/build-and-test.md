# Build and test

[← README](../README.md)

## The build

A project with a Kotlin backend and a React frontend usually ends up with two builds, and two sets of instructions for getting started. Here Gradle owns the whole thing, frontend included, so there's no separate frontend step.

Every module applies `commerce.kotlin`, a convention plugin in `build-logic`. It sets the JVM toolchain, the return-value checker, warnings as errors, JaCoCo and `kotlin.test`. Versions are in `gradle/libs.versions.toml`, and Ktor's have a catalog of their own. A module uses `api` dependencies only for what its public types expose, such as `commerce-core`'s `Result` and `Flow`, and `implementation` for everything else.

The frontend belongs to `commerce-http`, since its routes are what serve it. The `node-gradle` plugin downloads a pinned version of Node. `buildFrontend` runs `tsc --noEmit` and esbuild, and `processResources` copies the output to `static`, where Ktor serves it from the classpath.

No dependency is allowed to run an install script. npm blocks them unless `allowScripts` in `package.json` approves them. esbuild's is denied there, which also stops npm warning about it. Its native binary already comes from an `@esbuild/<platform>` package in the lockfile, so its `postinstall` would only check that binary again.

The build is also cached. Parallel builds, the build cache and the configuration cache are turned on, and the npm tasks declare their inputs and outputs. So when nothing has changed, `./gradlew check` takes a second or two.

## Working on the frontend

Run `./start.sh` in one terminal and `./gradlew -t :commerce-http:processResources` in another. Whenever a frontend file changes, Gradle rebuilds the app without restarting the server, and you refresh the browser to see it. That works because `./start.sh` runs the server with `./gradlew run`, which puts `commerce-http`'s resources directory ahead of its jar on the classpath. There's no dev server, which gives up hot reloading in exchange for fewer tools *(inferred)*.

## Tests

`./gradlew check` runs everything, and GitHub Actions runs it on every push to `main` and every pull request.

The server tests use `kotlin.test`. Domain and service tests call the code directly, with an injected clock. That way a test can set up expiry or a race exactly, without waiting on a real clock. `ServerTest` drives the HTTP API through Ktor's test host.

Each test lives in the lowest module that has what it needs. Domain and validation tests sit beside their code. Service and infrastructure tests need the repositories, so they're in `commerce-infrastructure`. So are the subscriptions' tests, though `Subscription` is in `commerce-messaging`, because they run on Kafka, whose module depends on that one. `commerce-infrastructure`'s test fixtures hold `TestServers` and the helpers for reading what reached a topic. Tests that need the whole application, such as `ServerTest`, the restart tests, the cluster tests, `SeedTest` and `ShoppersTest`, which runs the [shoppers](shoppers.md) against it, are in `commerce-app`, because that's where `Dependencies` is. The tests of the seed data itself, such as `CatalogTest`, which needs no servers, are beside it in `commerce-seed`. Product helpers are in `commerce-core`'s test fixtures. `commerce-messaging`'s test fixtures hold `EventLogContract`, which `KafkaEventLogTest` runs, and `UnreadableRecordLog`, for testing what happens to a record that can't be read.

Tests run on the same servers as the application does. A log that kept events in memory would hand every record over at once, never encode it and never move a partition, so a test on it could pass where Kafka would fail. So every test that saves anything uses Kafka and OpenSearch, and SeaweedFS for photos, started in Docker by Testcontainers the first time a test asks for one, and shared by every test in the module. A test never sees another's data, though. `TestServers`, in `commerce-infrastructure`'s test fixtures, gives a test its own topics, each made with a prefix of its own the first time it's asked for, its own search index, and a photo store with a bucket of its own. The test closes it when it's done. `TestServers.dependencies()` in `commerce-app` builds the whole application on them.

Saves are the exception, in one way. A node saves through a Kafka Streams topology, and starting Streams on the broker takes a few seconds, far longer than most tests, and longer still when many tests start at once. One Streams shared by every test would mean shared topics, so every test's subscriptions would handle every other test's events. So `TestServers.aggregates` runs the same topology in-process, with Kafka Streams' `TopologyTestDriver`, as `DrivenCommandRunner` in `commerce-kafka`'s test fixtures does. Each command goes through the processors a node runs, and what they write goes to the test's own topics before the save returns, so subscriptions read it as they would on a node. What the driver doesn't do is commit transactions or move tasks between nodes, so the tests of the Streams repositories in `commerce-kafka`, and the cluster tests, run Streams on the broker.

Each port is held to its contract against the real thing: `KafkaEventLogTest` runs `EventLogContract`, `OpenSearchIndexTest` runs `SearchIndexContract`, and `S3PhotoStoreTest` checks the photo store on SeaweedFS, including that a request signed with the wrong key is refused, so the signing is checked for real. `RestartTest` starts the application twice over the same topics, on Kafka Streams on the broker, and checks that the second start finds everything the first saved. `MetricsTest` starts a node as `main` does, buys something through it, and checks that its `/metrics` has every metric that Grafana's dashboard and `bench.sh` read, as [Telemetry](telemetry.md#keeping-the-dashboard-honest) explains.

A test on real servers spends most of its time waiting for them, so tests run at the same time, a class's own included, since JUnit gives each test an instance of its own. When a class's tests ran one after another, `ServerTest`'s 151 took over six minutes while every other class waited, done. At most one test runs for each core, though. JUnit would otherwise add threads while a class waited for its tests, and so many ran at once, each with its own connections to every server, that the test JVM ran out of files. Only one module's tests run at a time, held by the `TestRuns` build service, since two modules each starting their containers at once starved a laptop's broker until it fenced itself. A full run takes about 4 minutes on a laptop, about 2 of them `commerce-app`'s tests and 1 `commerce-infrastructure`'s. A test that waits on a server that never answers fails after 2 minutes, saying where it waited. A record that's ready on Kafka a moment after it's written doesn't suit a test that runs a subscription once, so tests that drive messaging wait for it with `runWhenReady` or `runUntilSettled`. `check` needs Docker running for all of this.

The frontend tests use Node's built-in test runner through the `testFrontend` task, so there's no test library to install. esbuild bundles each test first, because Node can't load JSX or JSON imports. There's no DOM, so the tests cover logic, such as reading typed prices, ordering the event log and explaining API errors.

The frontend keeps its own copy of the wire types it switches on: `ApiError` and `FieldProblem` in `apiError.ts`, `ProductChange` in `productChange.ts`, `Event` as `LogEvent` in `EventLog.tsx` and `EntityVersion` in `entityVersion.ts`. Each compiler checks its own side, but neither can see the other. Say someone adds an error code on the server and forgets the client: the shopper gets a band reading `undefined`. So `FrontendMirrorTest` in `commerce-http` builds an example of every case, checks there's one for each subclass, and writes them as the server would into `build/frontend-mirror/examples.ts`, each typed by the frontend's copy. Events are mapped from domain events, so every reason and error code in them is one the server really sends. The `checkFrontendMirrors` task then type checks that file with `tsconfig.mirror.json`. A case, field or value the frontend doesn't know of fails, and so does a case the frontend has that the server never sends. A string field the frontend narrows to a list of values, such as a decline reason, is only checked one way: a value the frontend lists and the server never sends goes unnoticed.

## Architecture rules

Some design rules are beyond what the compiler can check. `SourceRulesTest` uses [Konsist](https://docs.konsist.lemonappdev.com/) to check those. It fails if:

- main code unwraps a `Result`
- anything in `commerce-core` but `now()` reads the clock
- anything in `commerce-core` imports Micrometer, since metrics are recorded around the domain and services, never in them
- `commerce-http` imports a repository
- a domain object has a `var` or a mutable collection
- a string-wrapping value class or an aggregate has a public constructor
- anything but `Cart` makes a `CartItem`
- an event or error family doesn't extend its marker
- anything outside infrastructure calls an aggregate's `restore`
- a context's domain imports another context's packages other than its `published` one
- a package doesn't match its directory

Each failure names the line and says what to do instead.

## Coverage

`./gradlew testCodeCoverageReport` writes one coverage report across every module to `commerce-app/build/reports/jacoco/testCodeCoverageReport/html`. It has to be one report, because the services are tested from `commerce-infrastructure` and the routes from `commerce-app`. A module's own report would show them as never run.
