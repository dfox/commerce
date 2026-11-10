# Errors

[← README](../README.md)

## The core rule

Recoverable failures are error classes returned through `Result`, and exceptions are only for fatal errors or those which indicate a bug. 

| Failure | Mechanism | Example |
|---|---|---|
| Anything a caller can cause or handle | `Result` error class | `InvalidQuantity`, `CartVersionConflict`, `InsufficientStock` |
| Corrupted state or a broken invariant | Exception | Bad sequence number in `applyEvent`, `reserved > onHand` |
| Internal misuse | Exception | Reserving a non-new reservation, committing a reservation that isn't pinned |

Results use `kotlin-result`. The build makes them hard to misuse:

- **A `Result` can't be dropped.** `-Xreturn-value-checker=full` reports ignored return values, and every warning fails the build. A deliberate discard is written `val _ = …`.
- **`unwrap` is only for tests.** Unwrapping means the caller knows a result can't be an error, and that knowledge belongs in the type. So a value that's always valid comes from a factory that can't fail, such as `Money.zero`, and a failure that only a bug could cause throws an `IllegalStateException` that says why. `SourceRulesTest` fails the build if main code uses `unwrap`, `expect` or `getOrThrow`, except for the seed data in `Dependencies`.

## Each layer has its own error types

Errors are sealed hierarchies, so every `when` is exhaustive and a new error forces each mapping to be updated.

```
Domain:   CartError ◀── CartRepositoryError   InventoryError, PaymentError   ProductError   ValidationError
              │                                  │                           │              │
Service:  CartServiceError              CheckoutServiceError            AdminServiceError ◀─┘
              │                                  │                  │
HTTP:     status code + ApiError
```

- **A domain error is passed on unchanged, wrapped.** Each service returns what the domain refused inside one case per domain hierarchy, such as `CartServiceError.CartRefused` or `CheckoutServiceError.PaymentRefused`. Routes match the wrapper and then the error inside it, so both levels are exhaustive.
- **A service's own errors are what the domain can't say,** such as `CartEmpty` or `ProductsNotFound`. `ProductShortage` adds a product's translations to the domain's `StockShortage`, so the HTTP layer can name the product in the request's language while services stay free of languages.
- **Each service's errors are nested in its own sealed interface**, so an error such as `InsufficientStock` can have a version in each layer. A file that uses both imports the domain's under an alias, such as `RepositoryInsufficientStock`.
- **Every error a service returns is also reported** to its `ServiceLog`, which writes it to the operations topic, so it reaches the logs whoever called the service. See [Events](events.md).
- **Background failures are `ServiceFailure`s** holding the exception, such as `CheckoutServiceError.CheckoutExpiryFailed`. They have no caller to tell, so the log is the only place they appear, at ERROR.
- **Impossible cases throw.** A wrapped domain error can be one the operation can't produce, such as `CartAlreadyExists` when changing an existing cart. The type allows it, so the routes have a case for it, but reaching one is a bug.

How errors become HTTP responses is in [HTTP API](http-api.md#status-codes).
