# HTTP API

[← README](../README.md)

## Routes

| Method and path | Purpose |
|---|---|
| `GET /products` | All products sorted by name in the language asked for, with availability |
| `GET /cart/{id}` | The cart with product details |
| `POST /cart/{id}/items` | Add a product, summing with any existing quantity |
| `PATCH /cart/{id}/items/{productId}` | Set an absolute quantity |
| `DELETE /cart/{id}/items/{productId}` | Remove a line. Repeating it returns 404. |
| `POST /cart/{id}/checkout` | Start a checkout, or return the active one |
| `GET /cart/{id}/checkout` | The active checkout, or 404 |
| `POST /checkout/{id}/complete` | Complete, paying with the `paymentMethod` token in the body. Safe to retry. |
| `POST /checkout/{id}/cancel` | Cancel. Safe to retry. |
| `GET /events` | SSE stream of domain events. See [Events](events.md#the-event-stream-over-sse). |
| `GET /admin/revenue` | SSE stream of the money made from orders |
| `GET /admin/orders` | All orders, newest first |
| `GET /admin/products` | All products with their versions and stock levels |
| `POST /admin/products` | Create a product, with no stock. Returns 201. |
| `PUT /admin/products/{id}` | Change a product's translations and price, sending the version that was read |
| `POST /admin/products/{id}/stock/receive` | Add stock |
| `POST /admin/products/{id}/stock/remove` | Remove stock that isn't reserved |
| `GET /`, `GET /admin` | The shop and the admin page, from static resources |

Checkout actions are `POST` sub-resources such as `/complete` and `/cancel`, because they're commands rather than state replacements *(inferred)*. Mutations return the full updated cart or checkout.

The `api` package has its own wire types, separate from the domain ones, and routes convert domain objects with `toApi`. IDs are UUIDs, and money is a decimal string with its currency.

Each cart item has a `changes` list saying what's different about the product since it was added, in the request's language, such as `{"type":"PRICE_CHANGED","from":{"amount":"45.00","currency":"USD"},"to":{"amount":"39.00","currency":"USD"}}`. The types are `PRICE_CHANGED`, `NAME_CHANGED` and `DESCRIPTION_CHANGED`, and the list is empty if nothing has changed. `frontend/src/productChange.ts` mirrors the type.

## Status codes

| Status | Meaning | Body |
|---|---|---|
| 400 | Invalid input: a quantity or stock over the limit, an invalid product, an unknown payment method, a malformed ID or body | `ApiError`, except for a malformed ID or body |
| 402 | The card was declined | `ApiError` with the reason |
| 404 | Unknown cart, checkout, product or cart item | Empty |
| 409 | A valid request that conflicts with current state: the cart or product changed, insufficient stock, a checkout in progress or closed, products in the cart gone, an empty cart, a duplicate SKU | `ApiError` |
| 503 | The payment processor is unavailable | `ApiError` |

`ApiError` is JSON with a stable `code` and the values a message needs, such as `{"code":"INSUFFICIENT_STOCK","shortages":[{"productId":"…","name":"Dutch Oven","available":2}]}`. The client owns the wording, so all translations live in one place.

A product's field problems are each a `FieldProblem` with a dotted path, a code and its values, such as `{"field":"translations.es.name","error":"MAX_LENGTH_EXCEEDED","expected":200,"actual":201}`. Every problem comes back in one response, so a form can mark every wrong field at once.

## Language

Product text in a response follows the request's `Accept-Language`, read with its weights. `es-MX` falls back to `es`, and then to the default language, `en`. A header that can't be read gets the default language rather than an error. The routes resolve the language and pass it to the mapping, so services and the domain never see a current language.
