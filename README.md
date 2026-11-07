# Commerce Example

An e-commerce application which demonstrates DDD and CQRS concepts.

## Building & Running
To build or run the project, use one of the following tasks:


| Task | Description |
|------|-------------|
| `./gradlew test`    | Run the tests     |
| `./gradlew build`   | Build the project |
| `./gradlew run`     | Run the server    |

If the server starts successfully, you'll see the following output:
```
2024-12-04 14:32:45.584 [main] INFO  Application - Application started in 0.303 seconds.
2024-12-04 14:32:45.682 [main] INFO  Application - Responding at http://0.0.0.0:8080
```

## Inventory and checkout
Every stock change is recorded in a ledger of `StockReceived`, `StockReserved`, `StockReleased` and `StockCommitted` events. A product's available stock is what's on hand minus what's reserved.

1. **Adding to a cart** checks availability but holds nothing, so two carts can both add the last unit.
2. **Starting a checkout** reserves everything in the cart for 10 minutes, or nothing if any item is short. The cart can't be changed until the checkout ends.
3. **Completing a checkout** empties the cart, places an order that keeps what was bought and its prices, and turns the reservation into a sale. Payment isn't implemented, so completing a checkout means that it succeeded.
4. **Cancelling or expiring** returns the stock. An expired reservation's stock counts as available straight away, and a sweep releases the reservation within 5 seconds.

| Route | Description |
|-------|-------------|
| `POST /cart/{id}/checkout` | Start a checkout, or return the cart's active one |
| `GET /cart/{id}/checkout` | Get the cart's active checkout |
| `POST /checkout/{id}/complete` | Complete the checkout. Safe to retry. |
| `POST /checkout/{id}/cancel` | Cancel the checkout. Safe to retry. |

## Pricing
Every product has a price in USD. The cart always shows current prices, and starting a checkout fixes the prices for as long as that checkout lasts, so a later price change doesn't affect what the shopper pays. Money is sent as an amount in the currency's smallest unit, such as `{"amount":3000,"currency":"USD"}` for $30.00, and the client formats it for the chosen language.

## Admin
The admin page at http://localhost:8080/admin creates and edits products and changes stock. It has no authentication, so anyone who can reach the server can use it. Products can't be deleted. A panel at the top shows the money made from orders, updating live, and the left column switches between products and the order history.

- **Editing a product** records a `ProductUpdated` event and affects carts straight away, but not a checkout that has started. If the product changed after you opened it, your save is rejected rather than overwriting that change. A SKU can't change.
- **Changing stock** receives or removes an amount, rather than setting a total, so it can't overwrite a sale. Stock that a checkout holds can't be removed.

| Route | Description |
|-------|-------------|
| `GET /admin/revenue` | Stream the money made from orders over SSE |
| `GET /admin/orders` | Get all orders, newest first |
| `GET /admin/products` | Get all products with their versions and stock levels |
| `POST /admin/products` | Create a product |
| `PUT /admin/products/{id}` | Change a product's name and description in each language, and its price |
| `POST /admin/products/{id}/stock/receive` | Add stock |
| `POST /admin/products/{id}/stock/remove` | Remove stock that isn't reserved |

## Logging
The domain and service layers don't log. Repositories and services publish events and errors on flows, `Dependencies.events` merges those into one stream, and `launchEventLogger` writes it to logback as JSON under the `io.dfox.commerce.EventLogger` logger: events at INFO, errors a caller caused at WARN, and background job failures at ERROR with their cause. This is separate from the event log in the UI, which only shows domain events. Ktor's own errors go to Ktor's logger.

## Languages
A product's name and description are translated, and responses follow the request's `Accept-Language`. `es-MX` falls back to `es`, and then to the default language, `en`, which every product must have. The admin page edits each language, and leaving a language empty removes its translation. Orders keep every translation as it was when they were placed.

## Frontend
The React app lives in `frontend/`, with the shop and the admin page as separate bundles. Gradle downloads Node, builds the app and packages it into the server's resources, so they're served at http://localhost:8080/ and http://localhost:8080/admin with no separate step.

To work on the frontend, run `./gradlew run` in one terminal and `./gradlew -t processResources` in another. Gradle rebuilds the app whenever a frontend file changes, without restarting the server, and you refresh the browser to see the result.
