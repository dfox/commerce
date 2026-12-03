# Module commerce-core

The business logic, with no framework or infrastructure at all. It can't log, use Ktor, see how a repository is implemented or schedule work, and it only uses coroutines because its functions suspend and its events are flows. The one place it reads the clock is `now()` in `service/Clock.kt`.

`domain` holds the aggregates, their events and errors, and the repository and payment ports, grouped by context and then by area, such as `domain.sales.cart`. What a context lets the others use is in its `published` package.

`service` holds the services, grouped the same way: `CartService`, `CheckoutService` and `ReturnService` in sales, `InventoryService` in inventory, `RefundService` in payments, `ProductFamilyService`, `ShowcaseService` and `PhotoService` in the catalog, and the back office's `AdminService`, `DeadLetterService` and `EntityHistoryService`. Its test fixtures hold the product helpers, `RecordingServiceLog` and `coVerifyCalled`.

# Package io.dfox.commerce.domain

What every context shares, such as `Money` and the markers each family of events and errors extends.

Every aggregate in the domain works the same way. It has a private constructor, and is made by a `create` that returns its first event and an `applyCreate` that turns that event into the aggregate. Each change is a command, a method that checks the request and returns the event saying what happened, or an error saying why it can't, and changes nothing. `applyEvent` then turns the event into a new aggregate, both for a live change and when the aggregate's events are replayed. An aggregate's `version` is the sequence number of its latest event, and an event must be the next one to be applied. Only a store may rebuild an aggregate from what it kept, with `restore`.

# Package io.dfox.commerce.domain.sales.cart

Carts, which hold what a shopper has chosen until they check out. A checkout holds its cart while it's being bought, through [io.dfox.commerce.domain.sales.cart.Cart.HeldCart], so its items can't change underneath it.

# Package io.dfox.commerce.domain.sales.shopper

Shoppers, whether they've signed in or not, and the cart each is using. A shopper has one cart at a time, which [io.dfox.commerce.domain.sales.shopper.Shopper] records, so their cart is found from them.

# Package io.dfox.commerce.service

What every service shares, such as the [ServiceLog] they report to and the clock they're given, and the [Actor] who started a piece of work, which infrastructure records beside each event, and the back office reads back with it as a [Recorded] event.

Every service works the same way. It loads aggregates from its repositories, gives them commands, saves the events they return, and hands back a domain object, or a view such as `CartView` when a caller needs several aggregates together. Its errors are one sealed family, such as `CartServiceError`, which passes on what the domain refused unchanged, inside a wrapper such as `CartRefused`, and adds only what the domain can't say. Every error a public method returns is also reported to the [ServiceLog]. Background work, such as expiring carts, is an ordinary method that does one run and returns what happened, and a periodic job in infrastructure repeats it.

# Package io.dfox.commerce.service.sales.cart

What a shopper does in the shop before checking out: finding products, and filling a cart, through [io.dfox.commerce.service.sales.cart.CartService].

# Package io.dfox.commerce.domain.catalog.attribute

Attributes, such as Color or Material, that products are described by and a shopper can narrow the list by.

# Package io.dfox.commerce.domain.catalog.family

Product families: products that are versions of one thing, such as a dog lead in four colours, which the shop shows as one.

# Package io.dfox.commerce.domain.catalog.photo

Photos: the image files a product shows, which are kept in a [io.dfox.commerce.domain.catalog.photo.PhotoStore] rather than in a topic.

# Package io.dfox.commerce.domain.catalog.product

Products, the things the shop sells, each with its own SKU, price and stock.

# Package io.dfox.commerce.domain.catalog.published

What the catalog lets the other contexts use: a product's ID, SKU and text, and a photo's ID.

# Package io.dfox.commerce.domain.catalog.showcase

Showcases: the products the shop puts in front of shoppers, in order, such as on its home page.

# Package io.dfox.commerce.domain.inventory

Each product's stock, and the reservations that hold stock across several products for a checkout. Inventory knows nothing of sales.

# Package io.dfox.commerce.domain.inventory.published

What inventory lets the other contexts use: a reservation's and a restock's IDs, and what it tells them.

# Package io.dfox.commerce.domain.operations.deadletter

Dead letters: records a subscription gave up on, which wait for a person to replay or dismiss them. Operations is about running the application, not the business, so it's no context.

# Package io.dfox.commerce.domain.payments

The payment processor's port, modelled on vendors' card APIs, and what came of each refund.

# Package io.dfox.commerce.domain.payments.published

What payments tells the other contexts about the refunds it was asked for.

# Package io.dfox.commerce.domain.sales.checkout

Checkouts: a shopper buying a cart, which decides whether it can still be paid for, cancelled or expired.

# Package io.dfox.commerce.domain.sales.order

Orders: completed purchases, and the returns that come back from them.

# Package io.dfox.commerce.domain.sales.published

What sales lets the other contexts use: a checkout's, an order's and a return's IDs, and what it tells them.

# Package io.dfox.commerce.service.backoffice

The admin page's services, which span every context: editing the catalog and stock, reading the sales and an entity's log, and dealing with dead letters.

# Package io.dfox.commerce.service.catalog.family

Putting products in families, which saves the family and then the product.

# Package io.dfox.commerce.service.catalog.photo

Uploading photos' files, which a product then adds by ID.

# Package io.dfox.commerce.service.catalog.search

The product search's port and its inputs: what a shopper typed, the values they picked, and the language a list is ordered in.

# Package io.dfox.commerce.service.catalog.showcase

Changing what a showcase shows.

# Package io.dfox.commerce.service.inventory

Inventory as the other services use it, which runs anything spanning products as a process of separate saves, and inventory's part in what sales does.

# Package io.dfox.commerce.service.payments

Payments' part in returns: refunding what sales asks for.

# Package io.dfox.commerce.service.reporting

The sales report: a read model of what each product has sold, which can be rebuilt from sales' log.

# Package io.dfox.commerce.service.sales.checkout

Taking a cart through checkout: holding its stock, paying, and finishing the sale, which a checkout orchestrates.

# Package io.dfox.commerce.service.sales.order

Sales' part in returns, which are choreographed: each step is recorded on the order as sales hears of it.
