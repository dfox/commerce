# Build and test

[← README](../../README.md)

## The build

A project with a Kotlin backend and a React frontend usually ends up with two builds, and two sets of instructions for getting started. Here Gradle owns the whole thing, frontend included, so there's no separate frontend step.

Every module applies `commerce.kotlin`, a convention plugin in `build-logic`. It sets the JVM toolchain, the return-value checker, warnings as errors, JaCoCo and `kotlin.test`. Versions are in `gradle/libs.versions.toml`, and Ktor's have a catalog of their own. A module uses `api` dependencies only for what its public types expose, such as `commerce-core`'s `Result` and `Flow`, and `implementation` for everything else.

The frontend belongs to `commerce-http`, since its routes are what serve it. The `node-gradle` plugin downloads a pinned version of Node. `buildFrontend` runs `tsc --noEmit`, esbuild and Tailwind's CLI, which builds the stylesheet every page shares, and `processResources` copies the output to `static`, where Ktor serves it from the classpath.

esbuild resolves an import a little differently from TypeScript: it tries `.tsx` before `.ts`, so a module named like a page's entry point, such as `product.ts` beside `product.tsx`, would type check but bundle as the entry point, and its imports would be `undefined`. That's why the entry points are in `pages`, where no module shares their names. The build makes esbuild's warning about an import that's always `undefined` an error, so that fails the build rather than the page.

No dependency is allowed to run an install script. npm blocks them unless `allowScripts` in `package.json` approves them. esbuild's is denied there, which also stops npm warning about it. Its native binary already comes from an `@esbuild/<platform>` package in the lockfile, so its `postinstall` would only check that binary again. The same goes for `@parcel/watcher`, which Tailwind's CLI uses to watch files: its `install` script would only build a binary that an `@parcel/watcher-<platform>` package already has.

The build is also cached. Parallel builds, the build cache and the configuration cache are turned on, and the npm tasks declare their inputs and outputs. So when nothing has changed, `./gradlew check` takes a second or two.

## API docs

The documents in `docs/` explain the design, and the code's own KDoc explains each class. When a document needs the detail of one class, it links to the class's source file, where the KDoc is. Dokka also turns the KDoc into a site you can browse. Every module applies Dokka through `commerce.kotlin`, and the root project gathers them with `commerce.docs`, so `./gradlew dokkaGenerate` writes the whole site to `build/dokka/html`. A module doesn't write a site of its own as well. It isn't published anywhere, since the repository is private.

The site can't be read by opening `index.html` from the disk, because its pages load their navigation with `fetch`, which a browser refuses for a file. So `./gradlew serveDocs` builds it and serves it on http://localhost:8000 with the web server the JDK comes with, run on the build's own JDK, so there's nothing to install. Ctrl-C stops it.

Internal declarations are documented as well as public ones, since much of what the documents explain, such as `KafkaEventLog` and the topologies, is internal to its module. The classes generated from the Avro IDL are left out, since the IDL is their documentation. Each declaration links to its source on GitHub. A KDoc link that doesn't resolve fails the build, as a compiler warning does, so a renamed parameter can't leave a link pointing nowhere. So does a declaration with no KDoc at all, since the site should be complete enough to follow without reading the code. Dokka can't tell whether a KDoc describes what it should, so `SourceRulesTest` checks that each function's has an `@param` for every parameter and an `@return` unless it returns `Unit`. Each module's `module.md` is its page, with a description of each of its packages. CI builds the site on every change, after the integrated suite, so a gap is caught before it's merged.

## Working on the frontend

Run `./start.sh` in one terminal and `./gradlew -t :commerce-http:processResources` in another. Whenever a frontend file changes, Gradle rebuilds the app without restarting the server, and you refresh the browser to see it. That works because `./start.sh` runs the server with `./gradlew :commerce-app:run`, which puts `commerce-http`'s resources directory ahead of its jar on the classpath. There's no dev server, which gives up hot reloading in exchange for fewer tools *(inferred)*.

## Testing a layer at a time

Ask most teams about test coverage and they'll tell you the last few percent cost more than they're worth. Much of that cost comes from testing several layers at once. Say a test wants to check what happens when a shopper's card is declined after their stock is held. Through the HTTP API, it has to start the servers, make a product, give it stock, fill a cart and start a checkout before it gets anywhere near the line it's about. Every branch on the way multiplies the cases, and the tests get slow and hard to follow long before they reach the corners.

Ports and adapters give each layer a boundary of its own, so each can be tested on its own. That's what keeps the tests small enough to cover nearly everything, as the [coverage check](#coverage) holds them to.

| Layer | How it's tested |
|---|---|
| Domain | Aggregates and value objects are immutable and their methods are pure, so a test makes one in some state, calls a method, and checks what it returned. Nothing needs mocking |
| Services | A service only reaches the outside through its ports, so a test mocks them. It runs in milliseconds, and it can hand the service an error that's hard to cause on a real server, such as a version conflict at just the wrong moment |
| Adapters | Each port's implementation is tested on its real server, against a contract that every implementation must pass, which shows that the mocks above answer as the real thing does |
| The whole application | Every layer below is already covered, so the integrated suite only follows green paths: a request that succeeds for each endpoint, which shows the parts are wired together |

The sections that follow go through each of them.

## Tests

`./gradlew check` runs every module's tests, and `./gradlew integrationTest` runs the whole application on every server, which `check` leaves out. GitHub Actions runs both on every push to `main` and every pull request, and then the [coverage check](#coverage).

The server tests use `kotlin.test`. Domain and service tests call the code directly, with an injected clock. That way a test can set up expiry or a race exactly, without waiting on a real clock.

There's one rule about servers: only the module that implements one tests on it. `commerce-kafka` tests on Kafka, `commerce-opensearch` on OpenSearch and `commerce-s3` on SeaweedFS, and every other module tests against mocks of its ports. A module's tests can then only fail because of its own code, not because a broker was slow to start, and most of the build runs in seconds without Docker. The whole application, every part on every server, is tested by the integrated suite in `commerce-app`, but only on its green paths, since every edge case is tested in the layer it belongs to. `SourceRulesTest` fails the build if any other test code imports a server's client, its Testcontainers or its module's code.

Each test lives in the lowest module that has what it needs. Domain and validation tests sit beside their code, and so do the services' tests, in `commerce-core`. The subscriptions and `TopicEntityEvents` are tested in `commerce-messaging`, against a mocked log, and the product search in `commerce-infrastructure`, against a mocked log and index. The routes are tested in `commerce-http`, against mocked services, and `EventLogger` in `commerce-app`, against mocked logs. The Streams repositories are tested in `commerce-kafka`, which implements them, and so are the races and processes that only they settle. The seed data and the `Seeder` are tested in `commerce-seed`. Test fixtures hold what's shared: `commerce-core`'s have the product helpers, `RecordingServiceLog` and `coVerifyCalled`, `commerce-messaging`'s have `EventLogContract`, `UnreadableRecordLog` and the `events` and `types` helpers, `commerce-search`'s have `SearchIndexContract`, and `commerce-kafka`'s have `TestLogs` and the fake processor's test cards.

## Against mocks

A service mostly decides what to do with what its ports tell it. Say a shopper adds a lamp to a cart: the cart service finds the cart and the lamp, asks inventory how many are available, and saves the cart's event, or reports why it can't. Whether that's right doesn't depend on Kafka. So each service is tested against [MockK](https://mockk.io) mocks of the ports it takes, such as its repositories, `Inventory`, `PaymentProcessor`, `ProductSearch` and `ServiceLog`. A test says what each port answers with `coEvery`, calls the service, and checks what it returned and what it asked the ports to do.

The routes are tested the same way, one layer up. `MockedServices`, in `commerce-http`'s tests, holds a mock of every service, and `routesOn` serves the real routes on them in Ktor's test host. So a test of adding a lamp to a cart says what the cart service answers, sends the request, and checks the status and the body: that a refusal for too little stock is a 409 naming the lamp in the reader's language, say. `ServerTest` sends the same requests to the whole application in the integrated suite.

A mock answers whatever the test tells it to, though, so a test can hand a service an error that the real repository never returns. That's why each repository error a service handles, such as a version conflict or a duplicate SKU, is also shown to happen by the repository's own test in `commerce-kafka`. The mocked test says what the service does with the answer, and the repository's test says the answer is real. A mocked log works the same way. A subscription's test scripts what each poll hands over, and `EventLogContract` is what shows a real log hands records over like that.

Some behaviour only exists in the implementations, and those tests are in `commerce-kafka`, on the real repositories. Two requests racing to pay for one checkout are stopped by the checkout's version check, which only a real save makes, and a sale that a request left half finished is put right by inventory and the processor's own records. So `CheckoutProcessTest` has the races between requests and the recovery after a request stops part way, `ReturnChoreographyTest` has a return passing between the contexts through their topics, and `DeadLetterReplayTest` has a subscription giving up on a record and handling it once it's replayed. They drive the real services, with a mock of any port that isn't Kafka's, such as the product search.

A mock also accepts whatever it's told to accept. Say the checkout service saved the wrong event when a sale went through, or authorized $49.00 rather than $50.00. A stub written `checkoutRepository.save(any()) returns Ok(Unit)` answers that just as happily, and a check written `coVerifyCalled { orderRepository.save(any()) }` only says that some order was saved. So the tests name the arguments they expect. The clock is fixed and new IDs are stubbed, so every event a service should save can be built exactly. Each repository's saves are captured into a list, and a test compares the whole list, as in `assertEquals(listOf(began, completed), checkoutSaves)`, which checks the events, their order and that nothing else was saved. Stubs name their arguments too, so a call with the wrong ones finds no answer. Where part of an argument is random, such as an authorization's idempotency key, a test matches the part it knows, its prefix.

There are two places `any()` stays. One is a default that stands in for how a port behaves rather than for what the service asks, such as `findCart(any()) returns null` for a cart nobody made, a fake catalog answering `findByIds` from what it holds, or a log's scripted polls. The other is a check that something wasn't called, such as `coVerifyCalled(times = 0) { cartRepository.save(any()) }`, where naming an argument would let a save of some other event pass. When a test expects other calls, it matches as widely as it can, such as any event for one cart.

A few things about MockK are worth knowing. The build's return-value checker sees `coVerify { repository.save(event) }` as dropping the save's `Result`, so the tests use `coVerifyCalled`, in `commerce-core`'s test fixtures, which hands the call's result back to MockK instead. When an `answers` block reads an argument that's a value class, such as a `ProductId`, MockK gives it the `Uuid` inside, so a test stubs each ID on its own, as `CartServiceTest`'s `catalogHas` does. And a suspend function whose `Result` holds a value class, such as `PhotoService.upload`'s `PhotoId`, can't be mocked at all, since MockK hands back the `Uuid` inside that too. The upload routes are tested with a real `PhotoService` on a mocked `PhotoStore` instead. Finally, an exception a mock throws can reach the code as a copy that coroutines made, so a test matches it by its message.

## On the servers

The modules that implement a server test on the real thing. A log that kept events in memory would hand every record over at once, never encode it and never move a partition, so a test on it could pass where Kafka would fail. So `commerce-kafka`'s tests use Kafka, started in Docker by Testcontainers the first time a test asks for it, and shared by every test in the module, as OpenSearch and SeaweedFS are in theirs. A test never sees another's data, though. `TestLogs`, in `commerce-kafka`'s test fixtures, gives a test its own topics, each made with a prefix of its own the first time it's asked for. The test closes it when it's done.

Saves are the exception, in one way. A node saves through a Kafka Streams topology, and starting Streams on the broker takes a few seconds, far longer than most tests, and longer still when many tests start at once. One Streams shared by every test would mean shared topics, so every test's subscriptions would handle every other test's events. So `TestLogs.aggregates` runs the same topology in-process, with Kafka Streams' `TopologyTestDriver`, as `DrivenCommandRunner` in `commerce-kafka`'s test fixtures does. Each command goes through the processors a node runs, and what they write goes to the test's own topics before the save returns, so subscriptions read it as they would on a node. What the driver doesn't do is commit transactions or move tasks between nodes, so the `StreamsXRepositoryTest` tests, and the cluster tests, run Streams on the broker.

Each port is held to its contract against the real thing: `KafkaEventLogTest` runs `EventLogContract`, `OpenSearchIndexTest` runs `SearchIndexContract`, and `S3PhotoStoreTest` checks the photo store on SeaweedFS, including that a request signed with the wrong key is refused, so the signing is checked for real.

## The integrated suite

The integrated suite is `commerce-app`'s `integrationTest` source set, which `./gradlew integrationTest` runs. It's where the parts are tested together, on every server, as a node runs them, and only on their green paths. Say a shopper adds a lamp to a cart with too little stock. The 409 and the lamp's name in the body are the route's business, and the shortage is the cart service's, and each is tested there. What only the suite can show is a request that succeeds going all the way through: the route, the service, the repository's save on Kafka, and the event reaching its topic. So the suite holds a request that succeeds for each endpoint, and the running application's own green paths, and nothing that a layer's test already covers. `TestServers`, in the suite, gives a test its own topics, a search index and a photo store with a bucket of its own, and `TestServers.dependencies()` builds the whole application on them. `ServerTest` sends a request that succeeds to every endpoint through Ktor's test host, `RestartTest` starts the application twice over the same topics, on Kafka Streams on the broker, and checks that the second start finds everything the first saved, and `MetricsTest` starts a node as `main` does, buys something through it, and checks that its `/metrics` has every metric that Grafana's dashboard and `bench.sh` read, as [Telemetry](telemetry.md#keeping-the-dashboard-honest) explains. The cluster tests, a shop seeded with the catalog, the logger reading a real topic, what reaches each topic, a record no subscription can read becoming a dead letter, and `ShoppersTest`, which runs the [shoppers](shoppers.md) against the application, are here too.

`check` leaves the suite out, so that a change can be checked in seconds, but every endpoint on the whole application is only tested here. So CI runs it on every change, after `check`.

A test on real servers spends most of its time waiting for them, so tests run at the same time, a class's own included, since JUnit gives each test an instance of its own. When a class's tests ran one after another, `ServerTest`'s 151, as it had then, took over six minutes while every other class waited, done. At most one test runs for each core, though. JUnit would otherwise add threads while a class waited for its tests, and so many ran at once, each with its own connections to every server, that the test JVM ran out of files. Only one module's tests run at a time, held by the `TestRuns` build service, since two modules each starting their containers at once starved a laptop's broker until it fenced itself. A test that waits on a server that never answers fails after 2 minutes, saying where it waited. A record that's ready on Kafka a moment after it's written doesn't suit a test that runs a subscription once, so tests that drive messaging wait for it with `runUntilSettled`. Docker has to be running for the servers' own modules and for the suite.

The frontend tests use Node's built-in test runner through the `testFrontend` task, so there's no test library to install. esbuild bundles each test first, because Node can't load JSX or JSON imports. There's no DOM, so the tests cover logic, such as reading typed prices, ordering the event log and explaining API errors.

The frontend keeps its own copy of the wire types it switches on: `ApiError` and `FieldProblem` in `types.ts`, `ProductChange` in `catalog/published/types.ts`, and `Event` as `LogEvent` and `EntityVersion` in `events/types.ts`. Each compiler checks its own side, but neither can see the other. Say someone adds an error code on the server and forgets the client: the shopper gets a band reading `undefined`. So `FrontendMirrorTest` in `commerce-http` builds an example of every case, checks there's one for each subclass, and writes them as the server would into `build/frontend-mirror/examples.ts`, each typed by the frontend's copy. Events are mapped from domain events, so every reason and error code in them is one the server really sends. The `checkFrontendMirrors` task then type checks that file with `tsconfig.mirror.json`. A case, field or value the frontend doesn't know of fails, and so does a case the frontend has that the server never sends. A string field the frontend narrows to a list of values, such as a decline reason, is only checked one way: a value the frontend lists and the server never sends goes unnoticed.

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
- a package doesn't match its directory, or its name isn't lowercase, which a file system that ignores case, such as macOS's, would otherwise let through until a build on Linux
- a module's tests use Kafka, OpenSearch, SeaweedFS or Testcontainers when the module doesn't implement them, outside the integrated suite

Each failure names the line and says what to do instead. The rules read every module's code, most of which isn't on their classpath, so `commerce-app`'s test task lists every source file as an input, and a change to any of them runs the rules again.

The frontend has rules of its own, in `frontend/src/sourceRules.test.ts`, which runs with its other tests in Node and reads every source file's imports. It fails if a context imports another context's files outside its `published` folder, if `ui` imports anything but itself and the root, if the root imports from a folder, if anything but a page imports a page, or if anything but an area's API module makes a request or opens a stream. Each failure names the file and the import, and says what to do instead.

## Coverage

`./gradlew testCodeCoverageReport` writes one coverage report across every module to `commerce-app/build/reports/jacoco/testCodeCoverageReport/html`. It has to be one report, because the repositories are tested from `commerce-kafka`, and the parts together from `commerce-app`'s integrated suite, whose coverage is added once it has run. A module's own report would show them as never run. Two things are left out of it. `main.kt` only reads the environment and starts the servers, which the integrated suite does through `TestServers`. The `collect` overloads only pass their results on to the list version, which is where the tests are.

`./gradlew integrationTest testCodeCoverageVerification` fails if the report's lines or branches fall below thresholds set in `commerce-app/build.gradle.kts`. CI runs it after the integrated suite. `check` doesn't, since the report needs the suite's results. The thresholds sit a little under what the tests reach, since a few branches depend on timing, such as two reads of a log landing at once. So a change that leaves new code untested fails the build, and once the tests reach further, the thresholds can be raised to match.

Getting this close meant testing what usually goes untested. Every bug guard, the throw for a state that should be impossible, has a test that builds the impossible state and checks that it throws. Where only a server could give the answer that reaches a guard, and no server would, the test uses a small stand-in instead, as `StreamsRepositoryRepliesTest` does for a reply no aggregate gets, and `S3PhotoStoreTest` does for a store that answers with an error. The properties of errors and service events are only read by Jackson, as it writes them to the operations topic, so `OperationPayloadTest` writes an example of each that way and checks that every property is there. It finds each family's cases by reflection, so a new error or event fails the test until it has an example.

What's left is code no test can reach, and each piece falls into one of these kinds:

- A branch that the code before it already rules out. Each aggregate's `applyEvent` has a branch for its creation event, but a creation event's sequence number is always 0, so the check that an event is the next one throws first. `Money` checks its decimal places, but every factory and operation keeps them. A union field read in `RemoteAvro` has an `else`, but Avro only decodes the records the schema names. The null side of a safe call on something that can't be missing, such as a cart that disappears after it was found, is the same.
- A guard that only a broken build or a bug in the topology reaches, such as `Catalog`'s resource being missing, or a command in `AggregatesTopology` without the header that the topology itself always writes.
- What only the running system reaches. A broker that misbehaves reaches waits that run out, a Streams instance that stops as it starts, and partitions a group takes away as lost, none of which a test can cause against a broker that always answers ([#114](../../PLAN.md#114-nothing-tests-what-happens-when-the-broker-misbehaves)). A check made again under a lock is only reached by a race between two nodes. A default that only the application's wiring uses, such as `OpenSearchConfig.index`, is never used by a test, since the tests pass every argument.
- What the compiler adds and no source line shows, such as a default argument's bridge in an interface, one type of a `when` case that names several, or the hash branches of a `when` on a string. JaCoCo also counts a line only once the call on it returns, so the line that calls a guard which throws, such as the failure of `POST /carts`, stays missed even though the guard's test runs it.

When the check fails, the HTML report shows each line it missed in red, and each it only partly ran in yellow. A new line of one of these kinds is the only reason to lower a threshold. Anything else is behaviour that needs a test.
