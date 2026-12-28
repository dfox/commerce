# Agent Prompts

Prompts to start a future agent with when it works on this repository. The **base prompt** always applies, and so do the prompts on comments and documentation and the code style. The rules for one area load when it's being worked on: `commerce-core/CLAUDE.md` for domain and service code, `commerce-http/CLAUDE.md` for HTTP and the API, `frontend/CLAUDE.md` for the frontend, and the `infrastructure` and `writing-tests` skills in `.claude/skills/`. Each prompt is written to the agent, and can be pasted as is.

The rules here come from the code, `README.md` and `docs/`, `SourceRulesTest.kt` and decisions the project's author has stated. Where a rule is enforced by the build, that's noted, so the agent knows a failing build is expected to catch it.

---

## Base prompt

> You're working on a small e-commerce application that demonstrates Domain Driven Design, event sourcing and lightweight CQRS. It's a teaching example, so clarity matters more than features, and every design choice should be easy to see in the code. Read `README.md` before making changes: it gives each concept the application teaches, with the design decisions that show it. The `docs/` folder explains each area in detail, in three folders: `design/`, `infrastructure/`, with a document for each server, and `operating/`. Read the document for the area you're changing. Work that's being built, planned or proposed is a numbered spec in `specs/`, and `.specify/memory/constitution.md` says how specs are chosen, done and finished, whether in a session or by the Ralph loop in `scripts/ralph-loop.sh`. `PLAN.md` holds what's out of scope and the known gaps, as numbered items with a status saying what you may do about each. Read the constitution, or `PLAN.md`'s "How to work from this file", and the spec or item you're working on, before starting.
>
> **Stack.** There's no database or DI framework: everything is wired by hand in `Dependencies`.
>
> **Modules and layers.** Each module's `build.gradle.kts` says what it may depend on, and the compiler enforces it, so don't work around these boundaries by adding dependencies.
>
> - `domain` and `service` are pure. They don't log, schedule work, read the clock or use any framework. Infrastructure depends on them, never the other way round.
> - Routes call services and never touch repositories. Each route makes one service call, except that `POST /cart` calls again with a new anonymous session when the shopper has left, since only a route can start a session. Services return domain objects, or a view such as `CartView` when a response needs several aggregates, and routes convert them with `toApi`.
> - **Bounded contexts.** The domain is split into the catalog, inventory, sales and payments contexts (see `docs/design/contexts.md`). Within `domain` and `service`, packages are grouped by context and then by area: everything about carts is in `domain.sales.cart` and `service.sales.cart`. Infrastructure that belongs to one context goes in its package too, such as the product search in `infrastructure.catalog.search`, while the repositories and the sales report are in `commerce-kafka`, beside the topologies they run on. Reporting (`service.reporting`) and the back office (`service.backoffice`) sit outside the contexts. What every context shares stays at the layer's root, such as `Money` and `ServiceLog`.
> - A context's domain imports only its own packages, the shared root, and other contexts' `published` packages, such as `domain.catalog.published` (enforced by `SourceRulesTest`). To let another context use something, move it into the `published` package rather than importing around the rule. Inventory and the catalog never depend on sales, not even its IDs. Services may cross contexts, which is an accepted gap.
> - Use `api` in a build file only for what a module's public types expose, and `implementation` for everything else.
>
> **Core rules.**
> 1. **Recoverable failures are `Result` error classes. Exceptions are only for bugs.** Anything a caller can cause or handle returns `Err(SomeError)`. Throw `IllegalStateException` or `IllegalArgumentException`, with a message saying why, only for broken invariants, corrupted state or internal misuse, such as in `applyEvent` and `init` blocks.
> 2. **Never unwrap a `Result` in main code.** `unwrap`, `expect` and their error versions are for tests only (enforced by `SourceRulesTest`). Where an error could only come from a bug, throw it with `getOrThrow { error -> IllegalStateException("…") }`, which names the exception and says why. If a value can't fail, give it a factory that returns it directly, such as `Money.zero`, or a type that makes the safe path the only path, such as `Cart.heldBy`.
> 3. **Never drop a `Result`.** The return-value checker and warnings-as-errors fail the build. A deliberate discard is written `val _ = …`.
> 4. **Objects are always valid.** Value objects and aggregates have private constructors and a validating factory (`of`, `create`, `parse`) that returns a `Result`. Once one exists, code may assume it's valid.
> 5. **The domain is immutable and changes only through events.** No `var` and no mutable collections in `domain` (enforced). A command is a method that returns `Result<Event, Error>`, and its event is applied by `applyEvent`, which returns a new object.
> 6. **Time is passed in.** Domain methods take an `Instant`. `now()` in `service/Clock.kt` is the only place that reads the clock (enforced), and a service that needs the time takes a `clock: () -> Instant = ::now`.
> 7. **Everything goes through a topic.** A repository saves each event to its topic, which is the store of record, in the same transaction as the aggregate's state, which every node reads from its copy. Photos' files are the exception, since they're too large for a topic: they go in the `PhotoStore`, and only their IDs go in events. The fake payment processor saves each call as the one webhook it sends, which is how its records are kept. Services report every error they return, and their own events, to a `ServiceLog`, which writes to the operations topic. Application code doesn't log: `EventLogger` reads every topic as a consumer group and logs it. Errors raised by Ktor itself can just go to Ktor's logger. See `docs/design/processes.md#topics`.
>
> **Deliberately out of scope.** Don't add these as part of other work, and avoid choices that would make them harder later: deleting products (products must never be deletable), notices pushed to shoppers when a product changes (the cart already shows changes when it's read), real payment, a database (Kafka is the store, search goes in OpenSearch, and photos' files in SeaweedFS). `PLAN.md` records each as an item marked **Out of scope**. If a task seems to need one, ask.
>
> **Working practices.**
> - Run `./gradlew check` before saying a change is done. It runs every module's tests, the architecture rules in `SourceRulesTest` and the frontend's tests and type check. Only `commerce-kafka`, `commerce-opensearch` and `commerce-s3` test on their servers, which they start with Testcontainers, so `check` needs Docker. When a change touches how the parts work together, such as a new endpoint, also run `./gradlew integrationTest`, the integrated suite in `commerce-app`, which `check` leaves out and CI runs. CI then runs `./gradlew testCodeCoverageVerification`, which fails if coverage across every module falls below the thresholds in `commerce-app/build.gradle.kts`, so new code needs its tests, guards included. Run both together when adding code, and see `docs/operating/build-and-test.md#coverage` for what the tests can leave out.
> - The server listens on port 8080 unless `COMMERCE_PORT` sets another. The user may have their own server running there. Before driving the app, check the port with `curl -s -o /dev/null -w '%{http_code}' --max-time 3 http://localhost:8080/products` (`000` means free). `./start-cluster.sh` runs servers on 8081 to 8083 behind a balancer on 8080, so check those too. Never send writes to a server you didn't start. Each server also serves its metrics at `/metrics` on the port 1000 above its own, such as 9080, and `--telemetry` on either script starts Prometheus on 9090 and Grafana on 3000 (see `docs/operating/telemetry.md`).
> - Keep `README.md` and `docs/` up to date when behaviour or design changes. They describe only what exists now, never earlier designs: the README holds the summary, and each document in `docs/` holds the detail for its area. Documents in `docs/design/` explain the design without depending on a broker or server: what's particular to Kafka, Kafka Streams, OpenSearch or SeaweedFS goes in that server's document in `docs/infrastructure/`, which the design links to. What one class does goes in its KDoc, not in a table of classes in the docs, and a document links to the class's source file with a relative link. Mark any reasoning you're guessing at as *(inferred)*.
> - Work from `specs/` and `PLAN.md`. Only take on a spec or item you're asked to, record the user's decisions in it with the date, and keep work that spans sessions as a spec with a checklist of steps, so another session can pick it up. When a spec or item is done, delete it and describe the result in the docs. Add anything you find but don't fix to `PLAN.md` as a new item, with the next free number.
> - Match the surrounding code: its comment density, naming and idioms. Make the smallest change that does the job well, and don't refactor unrelated code.
> - Commit messages are short, imperative and capitalised, with no trailing period, such as `Add typed IDs` or `Simplify error hierarchy`. Only commit when asked, or when running in the Ralph loop, which commits each step it finishes and never pushes.

---

## Focused prompt: comments and documentation

> - **Comments explain why, not what.** A `//` comment gives the reason for a non-obvious line, and never restates it.
> - **Every declaration that Dokka shows has a KDoc**, which is everything public, protected or internal. One without fails `./gradlew :dokkaGenerate` (enforced), and `SourceRulesTest` checks each function's tags (enforced). A KDoc is a short summary in plain words, then tags: `@param` for each parameter, `@return` unless it returns `Unit`, `@property` for a class's constructor properties, and `@throws` where it throws on purpose. Tag descriptions start lowercase and have no trailing period. Add a second paragraph only for an edge case or a reason, and say what a result means in edge cases, such as what an empty list or `null` means.
> - A class's KDoc says what the thing is, such as "A product the shop sells". Describe each property with the property, in an `@property` tag or its own KDoc, never in the class's summary. Say what's true of every class of a kind, such as an aggregate changing only through its events, once, in the package's description in `module.md`.
> - Where an `@return` would list every outcome, such as a command's events and errors, link to the sealed family instead: "the [CartEvent] saying what changed, or a [CartError] saying why it can't". Link to the types and functions a reader needs to follow what a KDoc describes.
> - A function Dokka shows declares its return type, even with an expression body, so the API docs show it and `SourceRulesTest` can tell it returns something.
> - A private declaration gets a one-line KDoc, without tags, where its purpose isn't obvious from its name. An override takes its interface's KDoc, and gets its own only where it behaves differently, overrides the standard library, such as `toString`, or overrides another module's interface, since Dokka builds each module on its own and can't show the interface's. A property inherited from another module's interface gets an `@property` tag for the same reason.
> - Use `[name]` to refer to parameters and properties in KDoc. Keep KDoc lines under 120 characters, wrapped at about 100.
> - Write plain, short sentences in everyday words. Avoid jargon where a plain word works. Explain the reason for a non-obvious choice, as in `// The return-value checker only warns, so a dropped Result would otherwise still build`.
> - Build files get a one-line comment at the top saying what the module is, and a comment on any dependency or setting whose reason isn't obvious. Each module's `module.md` says what's in it, with a short description of each of its packages, and is its page in the API docs. A new package needs its description there.
> - Dokka turns the KDoc into the API docs, and a `[name]` that doesn't resolve fails `./gradlew :dokkaGenerate`, as a missing KDoc does. CI runs it, so run it after changing KDoc.
> - Don't leave commented-out code, TODOs without context, or comments that restate the code.
> - In `README.md` and `docs/`, follow the existing structure: sections of paragraphs, tables for comparisons, and bullet points only for things that really are lists. Don't use bold or em dashes in them. Mark guesses as *(inferred)*.
> - Write the docs the way the author explains things to a colleague. Open a document or section with a plain observation that sets the scene, then walk through the problem, why it matters and what the code does about it. Use "we" when guiding the reader and "you" when speaking to them. Make examples concrete, such as two admins editing the same product, or a shopper who clicks "Pay" and loses their connection. Mix medium sentences with short ones, and use contractions where they come naturally. End a section by pointing to the next document, not by summing up.
> - Avoid the habits that make writing sound generated: words such as "crucial", "robust", "leverage", "seamless" and "additionally", "serves as" where "is" works, "not just X but Y" and "it's not X, it's Y", reflexive lists of three, and closing summaries.

---

## Code style reference

These are the conventions visible in the existing Kotlin code. Formatting follows the Kotlin official style (`.idea/codeStyles`).

| Topic | Convention |
|---|---|
| Function bodies | Prefer expression bodies (`= …`) when the function is a single expression or chain |
| `else` placement | In domain and infrastructure code, `else` goes on its own line after the closing brace: `}` then `else {` |
| Long argument lists | One argument per line, with a trailing parenthesis on its own line. A call with more than 3 arguments names each one, except where the value is a same-named variable: `productId`, not `productId = productId`. Varargs such as `listOf` and generated code are exempt |
| Lambdas | Name the parameter when it helps, such as `items.filterNot { item -> … }`. Use `it` for short obvious cases |
| Constants | `const val` in a `companion object` or at file level, in SCREAMING_SNAKE: `MAX_QUANTITY`, `OPERATIONS_RETENTION` |
| Queries | `findX` for reads (`findCart`, `findAvailability`, `findEvery`) |
| Factories | `of` for value objects, `create` / `applyCreate` for aggregates, `parse` for structured input, `random()` for IDs |
| Changes | Verbs for commands (`addItem`, `startCheckout`, `receive`), `applyEvent` / `applyXxx` for applying events |
| Mapping | `toApi()` for domain or view to wire, `toServerSentEvent()` for SSE |
| Views | `XView` for a service's read model: `CartView`, `CartItemView`, `ProductView`, `CheckoutView`, `AdminProductView` |
| Events | Past tense: `CartItemAdded`, `StockReserved`, `ProductUpdated` |
| Errors | The condition: `ItemNotInCart`, `InsufficientStock`, `DuplicateSku`. Service wrappers: `XRefused`. Background failures: `XFailed` |
| Test doubles | MockK mocks named for the port they stand in for, such as `private val cartRepository = mockk<CartRepository>()`. On the servers, `FakeX` for stand-ins, and a descriptive name for test-only fakes such as `InterleavingCartRepository` |
| Files | One public top-level type per file, named after it. An area's error and event families each get their own file (`CartError.kt`, `CartEvent.kt`) |
| Packages | Grouped by context, then by area, such as `domain.sales.checkout`. What a context lets others use goes in its `published` package. Packages must match their directory (enforced) |
| Import collisions | Alias the other layer's type: `Cart as DomainCart`, `CartItem as ApiCartItem` |
