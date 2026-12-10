# Domain and service code

Rules for changing `commerce-core`, on top of the base prompt in the root `CLAUDE.md`.

## Domain code

You're changing the domain, in `commerce-core/src/main/kotlin/io/dfox/commerce/domain`.

**Aggregates** (`Cart`, `Checkout`, `Order`, `Product`, `InventoryItem`, `Reservation`):
- Have a `private constructor` (enforced for any class with an `apply…` function) and are made through a `create` that returns an event and an `applyCreate` that turns the creation event into the aggregate.
- Split every change into **handling a command** and **applying its event**. A command is a method such as `addItem(productId, quantity, updatedAt)`, which checks the request and returns `Result<XEvent, XError>`, changing nothing. Don't name commands with a `handle` prefix: the method name is the command. `applyEvent(event)` returns a new instance and is used both for live changes and replaying history.
- `applyEvent` checks that the event belongs to this aggregate and that its `sequenceNumber` is `version + 1`, and throws `IllegalStateException` otherwise. Match on the sealed event type exhaustively, with one `private fun applyXxx(event)` per non-trivial case.
- Use `init` blocks to enforce constructor invariants, throwing `IllegalArgumentException`.
- If only a particular caller may perform an operation, express that with a type rather than a check, as `Cart.heldBy(checkoutId)` returns a `HeldCart`, and `Checkout.completing` a `CompletingCheckout`, whose methods can't fail.
- Use `@ConsistentCopyVisibility` on data classes with private constructors, so `copy` can't get around them.

**Events** are past-tense facts in a sealed interface per aggregate, such as `CartEvent` with `CartItemAdded`, `CartItemQuantityUpdated` and `CartCheckedOut`. Each event is a `data class` carrying the aggregate's ID, `sequenceNumber`, `createdAt` and only the fields that describe the change. A creation event fixes its sequence number at 0 with a private primary constructor. Every family extends `DomainEvent` (enforced). A new or changed event also needs its record in the topic's Avro IDL in `commerce-avro/src/main/avro`, and a case in both directions of its family's mapping, such as `CartAvro`. Writing is exhaustive, so the compiler points to it, and `AvroMappingTest` checks every type has an example. Events are kept for good, so once a changed schema is ready, run `./gradlew :commerce-avro:recordSchemas` to add it to its history; `SchemaHistoryTest` fails until you do, and refuses a change that can't read older records, such as a new field without a default.

**Errors** are a sealed interface per area, such as `CartError`, extending `DomainError` (enforced), with one `data class` or `data object` per case. Name them as the condition: `InvalidQuantity`, `ItemNotInCart`, `CheckoutInProgress`, `CartVersionConflict`. Carry the values a caller needs to explain the error, such as `QuantityLimitExceeded(productId, existingQuantity, requestedQuantity)`. A repository's errors, such as `CartRepositoryError`, extend the area's error type.

**Value objects:**
- IDs are `@JvmInline value class XId(val value: Uuid)` with `override fun toString() = value.toString()` and `companion object : IdFactory<XId>(::XId)`.
- A value class wrapping a `String` must have a private constructor and a factory `fun of(value: String): Result<X, ValidationError>` (enforced). Compose checks from the `validation` package with `andThen` and finish with `.map(::X)`, as `Sku.of` does. Put limits in the companion as constants, such as `MAX_LENGTH`.
- Multi-field input is validated with `collect(X::prop.field(check), …) { a, b, c -> … }`, so every problem is reported at once. Prefer `X::prop.field(…)` over a string name, since it also checks the check's type against the property's.

**Repositories** are interfaces in the domain package, in the language of the domain: `findX` returns `X?`, `findEvents(id, fromSequenceNumber)`, and `save(event): Result<Unit, XRepositoryError>`. Functions are `suspend`. A list that can grow without limit is read with `findPage(after, size)`, returning a `Page` that starts after the last item's place, such as an `OrderCursor`, never with a `findAll`. Products are the exception: their lists come from `ProductSearch`, a read model, since they're ordered by name in each language. Repositories don't publish anything beyond their own events: saving to the topic is the save. Document what's returned for edge cases, such as an empty list for an unknown ID.

**Money** is `domain.Money`, always held to its currency's decimal places. Use `Money.of`/`usd` to make one from input and `Money.zero` when it can't fail. Never use floating point for money.

## Service code

You're changing a service, in `commerce-core/src/main/kotlin/io/dfox/commerce/service`.

- A service is a class named `XService`, taking repository interfaces, a `serviceLog: ServiceLog` and, when it needs the time, `clock: () -> Instant = ::now` in its constructor. The back office's `RecordService` takes no `serviceLog`, since it only reads and has no errors to report. It loads aggregates, gives them commands, saves the events and returns domain objects or views. It holds no business rules that belong on an aggregate.
- When a caller needs more than one aggregate, such as a cart with its products, the service puts them together in a view named `XView` (`CartView`, `ProductView`, `CheckoutView`, `AdminProductView`), in its own file in the service's package. A view holds domain values, including any totals worked out from them, and never a language or wire format. The one exception is `RecordView`, which holds any record from any topic for a person to read: its `details` are the record as JSON, standing for data the application doesn't look inside, and its `level` is a log level's name. Don't add separate query methods for a route to combine.
- Report the service's own events with `serviceLog.recordEvent`. Don't expose a repository's events: `/events` reads the domain topics through `DomainEventFeed`.
- **Every error a public method returns is also reported**, through a small extension such as `private suspend fun <T> Result<T, XServiceError>.publishError() = onErr { error -> serviceLog.recordError(error) }`. The one exception is `createCart`'s `ShopperRemoved` for a shopper who has left, which `POST /cart` recovers from by starting a new session.
- Errors are one sealed interface per service, `XServiceError : ServiceError`, in `XServiceError.kt`, with every case nested inside it. Pass a domain error on unchanged inside one wrapper per domain family, named `XRefused`, such as `CartRefused(val error: CartError)`. Add cases of the service's own only for what the domain can't say, such as `CartEmpty` or `ProductsNotFound`. Where a nested name collides with a domain one, import the domain's under an alias, such as `RepositoryInsufficientStock`.
- Chain results with `toResultOr`, `andThen`, `map` and `mapError` rather than nested `when`s. Keep each step a small private function with a KDoc saying what it checks or does.
- Background work is an ordinary method, such as `updateSnapshots()` or `expireReservations()`, that does one run, reports what happened and returns it. It catches `Exception` (rethrowing `CancellationException`) and reports it as a `ServiceFailure` case named `XFailed`, holding `createdAt` and `cause`. The timer belongs to `PeriodicJob` in infrastructure, never the service.
- If a wrapped domain error can't happen for this operation, throw `IllegalStateException` saying why rather than inventing a recovery.
