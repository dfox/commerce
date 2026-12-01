# Errors

[← README](../../README.md)

## The core rule

Most codebases use exceptions for two very different things. One is a shopper asking for more of something than is in stock, which is perfectly normal and should get a helpful answer. The other is a bug, such as an event applied out of order, where the right thing to do is stop. Mixing them makes it hard to tell which failures a caller is supposed to handle.

So here the rule is simple. A failure the caller can cause or handle is an error class returned through a `Result`. Exceptions are only for failures that are fatal or that mean there's a bug.

| Failure | Mechanism | Example |
|---|---|---|
| Anything a caller can cause or handle | `Result` error class | `InvalidQuantity`, `CartVersionConflict`, `InsufficientStock` |
| Corrupted state or a broken invariant | Exception | Bad sequence number in `applyEvent`, `reserved > onHand` |
| Internal misuse | Exception | Reserving a non-new reservation, committing a reservation that isn't pinned |

Results use `kotlin-result`, and the build makes them hard to misuse in two ways.

First, a `Result` can't be dropped. `-Xreturn-value-checker=full` reports ignored return values, and every warning fails the build. If you really do mean to throw one away, you write `val _ = …`.

Second, `unwrap` is only for tests. When code unwraps a result, it's claiming to know the result can't be an error, and that knowledge belongs in the type. So a value that's always valid comes from a factory that can't fail, such as `Money.zero`. A failure that only a bug could cause throws an `IllegalStateException` that says why, with `getOrThrow { error -> IllegalStateException(…) }`. That form of `getOrThrow` is given the exception to throw, so it says the error is a bug rather than claiming there can't be one. `SourceRulesTest` fails the build if main code uses `unwrap` or `expect`. Even seed data, which is part of the build, throws with `getOrThrow` if the domain refuses it.

## Each layer has its own error types

Errors are sealed hierarchies, so every `when` over them is exhaustive. When someone adds a new error, the compiler points to every mapping that needs updating.

```
Domain:   CartError ◀── CartRepositoryError   InventoryError, PaymentError   ProductError   ValidationError
              │                                  │                           │              │
Service:  CartServiceError              CheckoutServiceError            AdminServiceError ◀─┘
              │                                  │                  │
HTTP:     status code + ApiError
```

A domain error is passed on unchanged, inside a wrapper. Each service returns what the domain refused inside one case per domain hierarchy, such as `CartServiceError.CartRefused` or `CheckoutServiceError.PaymentRefused`. The routes match the wrapper and then the error inside it, so both levels are exhaustive.

A service only adds errors of its own for things the domain can't say, such as `CartEmpty` or `ProductsNotFound`. `ProductShortage` is a good example. It adds a product's translations to the domain's `StockShortage`, so the HTTP layer can name the product in the shopper's language, and the services never have to know about languages.

Each service's errors are nested in its own sealed interface. That means an error like `InsufficientStock` can have a version in each layer. A file that uses both imports the domain's under an alias, such as `RepositoryInsufficientStock`.

Every error a service returns is also reported to its `ServiceLog`, which writes it to the operations topic. That way it reaches the logs no matter who called the service. [Events](events.md) has more on that.

Background work has nobody to return an error to. So its failures are `ServiceFailure`s holding the exception, such as `CheckoutServiceError.CheckoutExpiryFailed`, and the log is the only place they show up, at ERROR.

Finally, impossible cases throw. A wrapped domain error can be one the operation could never produce, such as `CartAlreadyExists` when changing a cart that already exists. The type allows it, so the routes still need a case for it, but reaching that case means there's a bug.

How errors turn into HTTP responses is covered in [HTTP API](http-api.md#status-codes).
