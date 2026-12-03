# HTTP API

[← README](../../README.md)

## Routes

The API serves two audiences: the shop, used by shoppers, and the admin page. Every route under `/admin`, and `/events`, is only for an admin, as [Signing in](#signing-in) explains, and answers anyone else with 401. Here's every route.

| Method and path | Purpose |
|---|---|
| `GET /products` | A page of listings in order of their names in the request's language, with availability and photos. A listing is a product, or a whole family, whose `family` holds its products' IDs, whether their prices differ and how many values they have for each attribute, beside the lowest price, how many are available of them all, and the ID and photos of the product that shows for it. See [Listing a family once](search.md#listing-a-family-once). `?q=…` finds only those it matches, and `?attribute=…` only those with the values picked. See [Long lists come in pages](#long-lists-come-in-pages) and [Finding products](#finding-products). |
| `GET /products/facets` | The attributes the products that `q` matches have, each with its name in the request's language and how many listings have each value, taking the same `q` and `attribute` as `GET /products`. See [Narrowing by attributes](#narrowing-by-attributes). |
| `GET /products/{id}` | One product as its own page shows it: its text, price, availability and photos, and its values for each attribute, with the attribute's name in the request's language. One in a family has the `family` too: its name and description, the attributes its products differ by with their values, and each product's values and how many are available. 404 for a product that doesn't exist. |
| `GET /showcases/{name}` | A showcase's products in the order they show, each as `GET /products` gives a product that's in no family, with the showcase's version. The home page's is `home`. 404 for a name no showcase has. See [Showcases](domain.md#showcases). |
| `POST /cart` | Give the shopper a cart and return it: the one they have, or a new, empty one. A visitor with no session becomes an anonymous shopper, and gets one. See [Sessions](#sessions) and [Shoppers and their carts](domain.md#shoppers-and-their-carts). |
| `GET /cart` | The shopper's cart with product details and photos, or 404 if they have none, which includes a visitor with no session and a cart that expired |
| `GET /photos/{id}` | A photo's file, with its type, or 404. A photo never changes, so it's sent with `Cache-Control: public, max-age=31536000, immutable`. See [Photos](#photos). |
| `POST /cart/items` | Add a product to the shopper's cart, summing with any existing quantity |
| `PATCH /cart/items/{productId}` | Set an absolute quantity |
| `POST /cart/items/{productId}/acknowledge` | Stop showing the product's changes up to the `productVersion` in the body |
| `DELETE /cart/items/{productId}` | Remove a line. Repeating it returns 404. |
| `POST /cart/checkout` | Start a checkout of the shopper's cart, or return the active one |
| `GET /cart/checkout` | The active checkout, 204 if the cart has none, or 404 if the shopper has no cart |
| `POST /checkout/{id}/complete` | Complete, paying with the `paymentMethod` token in the body. Safe to retry. 404 for a checkout that isn't of the shopper's cart. |
| `POST /checkout/{id}/cancel` | Cancel. Safe to retry. 404 for a checkout that isn't of the shopper's cart. |
| `GET /events` | SSE stream of domain events, for the event log. See [Events](events.md#the-event-stream-over-sse). |
| `GET /admin/revenue` | SSE stream of the money made from orders |
| `GET /admin/orders` | A page of orders, newest first, each with its returns |
| `POST /admin/orders/{id}/returns` | Start returning items from an order, as `{"requestId":…,"lines":[{"productId":…,"quantity":1}]}`, where `requestId` is a UUID the client makes once and sends again with any retry. Returns 201 with the order, with the return `STARTED`, and how many of each line can still come back. The same request sent again returns the order without starting a second return, and sent again with other items is 409 `RETURN_REQUEST_REUSED`. Inventory, payments and sales finish it on their own a moment later. See [Returns](returns.md). |
| `GET /admin/sales` | A page of the units sold and revenue for each product that has sold, best seller first. It can be a moment behind the latest order. |
| `GET /admin/sales/summary` | How many orders the sales are counted from, and the revenue from them, as `{"orders":3,"revenue":…}` |
| `POST /admin/sales/rebuild` | Throw the sales away and build them again from everything in sales' log, and return the summary |
| `POST /admin/search/rebuild` | Write every product into the product search again from the products topic, and return how many there were, as `{"products":14}` |
| `GET /admin/subscriptions` | How far events have got between contexts: for each subscription, its progress in each partition, its backlog, how many of its dead letters are waiting, and its latest error |
| `POST /admin/subscriptions/{name}/replay` | Replay every dead letter waiting from the subscription, oldest first, and say how many were replayed, failed again, or were left behind an older one with the same key that failed |
| `GET /admin/dead-letters` | A page of the dead letters that are waiting, oldest first, each with where its record is and why it failed. See [Dead letters](processes.md#dead-letters). |
| `POST /admin/dead-letters/{id}/replay` | Hand the record to its subscription again, and return the dead letter, replayed. 409 `REPLAY_FAILED` with the reason if it fails again, which leaves it waiting, and 409 `EARLIER_DEAD_LETTER_WAITING` if an older one with the same key has to be dealt with first. |
| `POST /admin/dead-letters/{id}/dismiss` | Set it aside for good, as `{"reason":…}`, without handling it. 400 `INVALID_DISMISSAL` without a reason. |
| `GET /admin/attributes` | A page of attributes, oldest first, each with its version, its name in the request's language and its names in every language |
| `POST /admin/attributes` | Create an attribute, as `{"names":{"en":"Color","es":"Color"}}`. Returns 201. 400 `INVALID_ATTRIBUTE` with every problem, such as no name in English. |
| `PUT /admin/attributes/{id}` | Rename an attribute, as `{"version":…,"names":{…}}`, sending the version that was read. 409 `ATTRIBUTE_CHANGED` if it changed since. Attributes can't be deleted. |
| `POST /admin/showcases/{name}/products` | Feature a product after the showcase's others, as `{"version":…,"productId":…}`, sending the version that was read. 400 `PRODUCT_NOT_FOUND` for a product that doesn't exist, and 409 `PRODUCT_ALREADY_SHOWN`, `SHOWCASE_FULL` with its `maxProducts`, or `SHOWCASE_CHANGED`. |
| `PUT /admin/showcases/{name}/products` | Put the showcase's products in a new order, as `{"version":…,"products":[…]}`. 400 `INVALID_SHOWCASE_ORDER` unless it holds each of them once. |
| `POST /admin/showcases/{name}/products/{productId}/remove` | Stop featuring a product, as `{"version":…}`. 409 `PRODUCT_NOT_SHOWN` if the showcase doesn't have it. |
| `GET /admin/products` | A page of products in order of their names in the request's language, with their versions and stock levels. `?q=…` finds only those it matches |
| `GET /admin/products/{id}` | One product with its version, stock levels and attributes, or 404 |
| `POST /admin/products` | Create a product, with no stock, and its values for each attribute, as `"attributes":[{"attributeId":…,"values":["Blue"]}]`. Returns 201. 400 `ATTRIBUTES_NOT_FOUND` naming any attribute that doesn't exist. |
| `PUT /admin/products/{id}` | Change a product's translations, attributes and price, sending the version that was read. An attribute that isn't listed, or has no values, is one the product no longer has. |
| `GET /admin/products/{id}/history` | A page of the product's versions, latest first, each with what changed from the one before, in the request's language |
| `POST /admin/families` | Make a family from a product, as `{"productId":…,"values":[{"attributeId":…,"value":…}]}`, whose products will differ by those attributes, in that order. 409 `PRODUCT_IN_ANOTHER_FAMILY`. See [Product families](domain.md#product-families). |
| `GET /admin/families/{id}` | A family's text in every language, what its products differ by, and each product with its values and whether it has joined |
| `PUT /admin/families/{id}/text` | Change its text, as `{"version":…,"translations":{…}}`. 400 `INVALID_FAMILY`. Each change to a family is 409 `FAMILY_CHANGED` if it has changed since that version. |
| `PUT /admin/families/{id}/attributes` | Change what its products differ by, as `{"version":…,"attributes":[…]}`. 400 `INVALID_FAMILY_ATTRIBUTES` or `VARIANT_VALUES_MISSING`, or 409 `DUPLICATE_VARIANT` if two products would be the same. |
| `POST /admin/families/{id}/products` | Add a product that exists, as `{"version":…,"sku":…,"values":[…]}`, which also finishes adding one that stopped part way. 400 `SKU_NOT_FOUND`, or 409 `DUPLICATE_VARIANT`, `PRODUCT_ALREADY_IN_FAMILY`, `PRODUCT_IN_ANOTHER_FAMILY` or `FAMILY_FULL`. |
| `POST /admin/families/{id}/variants` | Make a new product in it, as `POST /admin/products` takes one, with `version` and `values`. Refused as either is. |
| `GET /admin/entities/{kind}/{id}/events` | A page of an entity's events, newest first, as they're written on `/events`. The kind is `products`, `attributes`, `families`, `showcases`, `carts`, `checkouts`, `orders` or `reservations`, and any other is a 400. 404 for an entity that has no events. It's read from the topics rather than the store, so it can be slow, and an expired cart's events are still there |
| `GET /admin/entities/{kind}/{id}/versions/{version}` | The entity as it was straight after its event with that sequence number, with a `type` saying its kind and any text in the request's language. 404 for a version it never had, or one with nothing left of it, such as a cart's expiry |
| `POST /admin/photos` | Upload a photo, with the file as the body, and return 201 with its ID, as `{"id":…}`. It shows nowhere until a product adds it. 400 `UNSUPPORTED_PHOTO_TYPE` for a file that isn't a JPEG, PNG or WebP, and `PHOTO_TOO_LARGE` for one over 5 MB. |
| `POST /admin/products/{id}/photos` | Add an uploaded photo after the product's others, as `{"version":…,"photoId":…}`. 400 `PHOTOS_NOT_FOUND` for one that was never uploaded, and 409 `PHOTO_ALREADY_ADDED`, `PHOTO_LIMIT_REACHED` or `PRODUCT_CHANGED`. |
| `PUT /admin/products/{id}/photos` | Put the product's photos in a new order, as `{"version":…,"photos":[…]}`. 400 `INVALID_PHOTO_ORDER` unless it holds each of them once. |
| `POST /admin/products/{id}/photos/{photoId}/remove` | Stop showing a photo with the product, as `{"version":…}`. Its file is kept. 409 `PHOTO_NOT_ON_PRODUCT` if the product doesn't have it. |
| `POST /admin/products/{id}/stock/receive` | Add stock |
| `POST /admin/products/{id}/stock/remove` | Remove stock that isn't reserved |
| `GET /auth/sign-in` | Send the browser to Keycloak to sign in, and back to the page in `?to=…` afterwards, which must be on this site, or the shop if there's none. One that goes back to an admin page signs an admin in, and any other a shopper. See [Signing in](#signing-in). |
| `GET /auth/callback` | Where Keycloak sends the browser back. A shopper's cart moves to their account, as [Signing in with a cart](domain.md#signing-in-with-a-cart) explains, or an admin gets a session, and either goes on to the page they asked for. 400 for an answer to a sign-in this browser didn't start, or that Keycloak won't stand by, 403 for someone without the `admin` role signing in to an admin page, 409 when the cart changed while the shopper signed in, and 502 when Keycloak can't be reached. |
| `GET /auth/session` | Whether the visitor signed in, as `{"signedIn":true}`, which is false for an anonymous shopper and a visitor with no session |
| `POST /auth/sign-out` | End the admin's session and a signed-in shopper's, and send the browser to sign out of Keycloak too |
| `GET /`, `GET /admin`, `GET /admin/events`, `GET /admin/log` | The shop, the admin page, the event log and the entity log, from static resources. An admin page sends a browser with no admin's session to sign in. |

Checkout actions are `POST` sub-resources, such as `/complete` and `/cancel`. Paying for a checkout is a command, and it doesn't fit neatly into replacing the checkout's state with a `PUT` *(inferred)*. Mutations return the full updated cart or checkout.

The `api` package has its own wire types, separate from the domain ones. That way the API can change without changing the model, and the other way around. Each route makes one service call and converts what it returns with `toApi`. When a response needs more than one aggregate, the service returns a view that holds everything the response needs: `CartView` and `CartItemView` (the cart with its products, line totals, total and changes), `ProductView` (a product with its availability), `CheckoutView` (a checkout with its products) and `AdminProductView` (a product with its stock). Views hold domain values, so all `toApi` does is pick the request's language and format IDs and money. IDs are UUIDs, and money is a decimal string with its currency, such as `"39.00"` in `USD`.

## Long lists come in pages

A store with 12 products can send them all at once. A store with 12,000 can't, and its order history grows every day. So the product, order and sales lists, a product's history and an entity's log each return a page of at most 50, as `{"items":[…],"next":"…"}`. To get the next page, the client sends `next` back as `?after=…`. On the last page, `next` is null.

A page starts after a place in the list, not after a count of items. `next` is the last item's place in the list's order: its name and SKU for products, when it was placed plus its ID for orders, and its units sold plus its ID for sales. Think about what an offset would do here. If the admin is looking at orders 51 to 100 and a new order comes in, every order shifts down by one, and the next page shows order 100 again. Starting after a place avoids that, so nothing is shown twice or skipped. It also means a database could read a page straight from an index.

The order of each list is fixed. Products are in order of their names, ignoring case and accents, with the SKU breaking a tie. A product's name depends on the language, so the order does too, and the product search keeps one for each language the shop is written in, English and Spanish. A request in any other language gets the nearest of those, or English. The search is a read model kept up from the products topic, so a product you've just created can take a moment to be listed. Orders are newest first, and the ID breaks a tie between two placed at the same moment. Sales are the best seller first, and the ID breaks a tie there too. Unlike an order, a product moves along that list as it sells, so one that sells while you page through can turn up twice, or not at all.

`next` is opaque on purpose. It's base64, so a client simply passes it back and never tries to build one, which leaves the server free to change what's inside it. One that can't be read gets a 400 with an empty body, the same as a malformed ID.

The server picks the page size, `Page.SIZE`, so there's no limit parameter to check. A client that wants more makes more requests.

## Finding products

A shopper looking for a lamp shouldn't have to page through the whole catalog. So both product lists take `q`, which is whatever was typed in a search box. A product matches if `q` is the start of its SKU, or if every word of `q` is the start of a word in one of its names, in any language. Case and accents don't matter, so `lampara de` finds "Lámpara de escritorio", and a Spanish name finds a product for a reader in English, who then sees its English name. A product can also match by its description, but those come after every product that matched by SKU or name. [Matching and order](search.md#matching-and-order) has the rules. A blank `q`, or none at all, lists every product.

The results come in the same pages as the whole list, and in the same order within the products that matched by SKU or name, and then within those that matched by description. To get the next page, send `q` again with `next` as `after`. A `next` only says which of those two the last product was in and where it was in the order, so it works whatever `q` is sent with it, but it only makes sense with the query it came from. A `q` longer than 200 characters gets a 400 with `INVALID_QUERY`, with the problem on the field `q`.

## Narrowing by attributes

The shop's list can be narrowed by the products' attributes. Each value picked is an `attribute` parameter, with the attribute's ID, a colon and the value, such as `?attribute=4f1c…:Blue&attribute=4f1c…:Red`. An ID can't hold a colon, so the value is everything after the first one, and it's matched exactly, case and all. Values picked for one attribute are or'd, and attributes are and'ed, so that asks for products that are blue or red. One that isn't an ID and a value is a 400 with `INVALID_QUERY`, with the problem on the field `attribute`.

`GET /products/facets` takes the same `q` and `attribute` and returns what to show beside the list, in order of the attributes' names in the request's language: `[{"attributeId":"…","name":"Color","values":[{"value":"Blue","count":4,"picked":true},{"value":"Red","count":6,"picked":false}]}]`. A value's count is how many products have it, narrowed by what's picked for the other attributes but not for its own, so Red's 6 is how many red products there are, even with Blue picked. [Product search](search.md#narrowing-by-attributes) explains why. Values aren't translated, so `Blue` is `Blue` in every language. The list and the counts are separate requests, so that turning a page doesn't count everything again.

## Product changes in the cart

Prices and names change while things sit in carts. Each cart item has a `changes` list saying what's different about the product since it was added, in the request's language, such as `{"type":"PRICE_CHANGED","from":{"amount":"45.00","currency":"USD"},"to":{"amount":"39.00","currency":"USD"}}`. The types are `PRICE_CHANGED`, `NAME_CHANGED` and `DESCRIPTION_CHANGED`, and the list is empty if nothing has changed. `frontend/src/catalog/published/types.ts` mirrors the type, and `FrontendMirrorTest` checks that it does.

Each cart item also has the product's current `productVersion`. To dismiss the changes, the client sends that version back to `/acknowledge`. Why not have the server use the latest version? Because the price might change again between the shopper reading the cart and clicking Dismiss, and they'd never see that second change. Sending the version means only what the shopper was actually shown gets dismissed. Acknowledging a version the cart already has, or an earlier one, returns 409 `CHANGES_ALREADY_ACKNOWLEDGED`, and a version the product hasn't reached returns 400 `INVALID_PRODUCT_VERSION`.

## Status codes

Each status code means one kind of failure, so a client can decide what to do from the code alone.

| Status | Meaning | Body |
|---|---|---|
| 400 | Invalid input: a quantity or stock over the limit, an invalid product or attribute, a product with values for an attribute that doesn't exist, a search that's too long or an attribute filter that can't be read, a product version that doesn't exist, a return of nothing or of more than can come back, an unknown payment method, a file that isn't a photo or is too large, a photo that was never uploaded, a photo order that doesn't hold each photo once, a malformed ID or body | `ApiError`, except for a malformed ID or body |
| 401 | A request to an admin's route with no admin's session or token, or one that ran out | Empty |
| 402 | The card was declined | `ApiError` with the reason |
| 404 | Unknown cart, checkout, product, attribute, photo or cart item | Empty |
| 409 | A valid request that conflicts with current state: the cart, product or attribute changed, insufficient stock, a checkout in progress or closed, products in the cart gone, changes already acknowledged, an order changed by another request, an empty cart, a duplicate SKU, a photo the product already has or doesn't have, a product with as many photos as it can have | `ApiError` |
| 503 | The payment processor is unavailable, or the server is still starting, with `Retry-After` | `ApiError` for the payment processor. While starting, a page saying so for a browser, and empty for anything else |

`ApiError` is JSON with a stable `code` and the values a message needs, such as `{"code":"INSUFFICIENT_STOCK","shortages":[{"productId":"…","name":"Dutch Oven","available":2}]}`. The client owns the wording, so all the translations live in one place, and the server never has to know how to phrase a message in Spanish.

A product's field problems are each a `FieldProblem` with a dotted path, a code and its values, such as `{"field":"translations.es.name","error":"MAX_LENGTH_EXCEEDED","expected":200,"actual":201}`. Every problem comes back in one response, so a form can mark every wrong field at once. Nobody likes fixing one field only to be told about the next.

## Photos

Every product the API returns, in the shop's list, a cart or the admin page, has its `photos` in the order they show, each as `{"id":…,"url":"/photos/…","alt":"Ceramic Pour-Over Coffee Dripper"}`. The first is the one a list shows, and a product can have none. The `alt` is the product's name in the request's language, since a photo carries no text of its own. An order's line has the product's main photo from when it was placed, as `photo`, which is null if it had none.

Adding a photo takes two requests. The file goes first, to `POST /admin/photos`, as the request's body, and gets an ID. Then the product adds it with `POST /admin/products/{id}/photos`, which, like any change to a product, sends the version that was read. Keeping the file out of the product's change means a product's events only ever hold IDs, as [Photos](domain.md#photos) explains. The server reads no more of an upload than a photo may be, so a huge one can't fill its memory.

## Sessions

The cart routes don't name a cart. A cart belongs to a shopper, and the server finds the shopper from their session, so two shoppers asking for `/cart` get their own carts, and nobody can reach another's by guessing an ID.

The session is a cookie, `commerce-shopper`, holding the shopper's ID, when the session stops working, and whether they signed in. It's sealed: encrypted and signed with a key every node shares, from `COMMERCE_SESSION_KEY`, so a browser can neither read it nor change it, and any node can open one that another made. A changed cookie fails its seal and counts as no session at all. The expiry is inside the cookie as well as on it, since a copied cookie would otherwise last for good. A session lasts 30 days, as long as a cart left alone does, and every request that uses it starts the 30 days again.

The cookie is `HttpOnly`, so the page's scripts can't read it, and `SameSite=Lax`, so another site's form can't post to the shop as the shopper. The pages and the API share an origin, so the browser sends it with every request, the event stream's included.

Only `POST /cart` and signing in start a session. A visitor who only browses gets no cookie, so a crawler doesn't make a shopper for every page it reads. A request to the other cart and checkout routes without a session is answered with 404, as for a shopper with no cart.

A node won't start without `COMMERCE_SESSION_KEY`, and there's no key in the repository to fall back to, since anyone who read it could make sessions. `./start.sh` and `./start-cluster.sh` make a random one for the run when it isn't set, so restarting them signs every shopper out, unless you set it yourself. It's at least 32 bytes in base64, such as `openssl rand -base64 32` gives, and the keys that encrypt and sign are each made from it, so neither is used for both.

## Signing in

Anyone who can reach the admin page can change the catalog, give refunds and read every cart, so it needs to know who's asking. A shopper who signs in can find their cart again on another device, or after clearing their cookies. People sign in to Keycloak, which holds their names, emails and passwords, and the shop only ever learns an ID that means nothing on its own, and whether they have the `admin` role. That keeps people's details out of the topics, which are kept for good.

The server runs the sign-in itself, with OpenID Connect's authorization code flow, and the browser never holds a token. An admin who opens `/admin` with no session, or a shopper who presses "Sign in", is sent to `/auth/sign-in`, which sends them on to Keycloak's form. Keycloak sends the browser back to `/auth/callback` with a code, and the server swaps the code for the person's ID token, straight from Keycloak, checks it, and starts a session. Then it drops the token. The code on its own is no use to anyone who sees it, since swapping it needs the client's secret, which only the server has, and a verifier, whose hash the server sent with the sign-in (PKCE).

While the browser is away, it keeps a sealed cookie, `commerce-sign-in`, of what the server sent: a random `state`, a random `nonce`, the verifier, and the page to come back to. Without it, someone could send you a link to `/auth/callback` with a code from their own sign-in, and you'd be signed in as them, doing your work in their account. So the callback refuses an answer whose `state` isn't the one in this browser's cookie, and an ID token whose `nonce` isn't the one it sent. The cookie is cleared as soon as it's used. The page to come back to has to be on this site, so a link can't use the sign-in to send someone elsewhere.

[`Keycloak`](../../commerce-http/src/main/kotlin/io/dfox/commerce/http/Keycloak.kt) is the server's whole view of the realm. A token counts only if the realm signed it, which is checked against the realm's public keys, fetched once and kept, and only if it names the realm as its issuer, this server's client as its audience, and hasn't expired. Keycloak says what kind of token it is in `typ`, so an ID token can't be passed off as an access token, or the other way round. The realm file puts the realm's roles in a `roles` claim, which is where the server looks for `admin`.

Where the sign-in goes back to says what it's for. One that goes back to an admin page signs an admin in, and any other signs a shopper in, whatever their roles, so an admin who signs in from the shop is just shopping. A shopper's ID is their account's ID in Keycloak, and their session says they signed in. If they had an anonymous session, its cart moves to their account, as [Signing in with a cart](domain.md#signing-in-with-a-cart) explains, and if another request changed the cart while they were away, the sign-in is refused with 409, and signing in again moves it. A shopper who was signed in already keeps their cart where it is. The shop asks `/auth/session` whether the visitor signed in, to show "Sign in" or "Sign out".

An admin's session is a cookie of its own, `commerce-admin`, beside the shopper's, so signing in to the admin page doesn't take a visitor's cart away. It's sealed as the shopper's is, and holds the admin's ID, when they signed in and when the session stops working. It lasts an hour after its last use and never more than 8 hours after signing in, since it reaches everything and, being only a cookie, can't be ended early. Someone without the `admin` role who signs in to an admin page gets no admin's session, and a page that says so, with a button to sign out and try another account.

A program isn't a person, and shouldn't have to fill in a form. So an admin's route also takes a bearer token, `Authorization: Bearer …`, from Keycloak, for someone with the `admin` role. The simulated admin in `commerce-shoppers` gets one as a service account, with the client credentials grant, as [Shoppers](../operating/shoppers.md#the-admin) explains. Browsers only use the cookie: the event log's `EventSource` couldn't send the header anyway.

A route that refuses a request answers 401, and the admin page, seeing that, sends itself to sign in, so an admin whose session ran out comes back to the same page. The pages themselves send a browser with no session to sign in before they start. They hold nothing secret, only the scripts that fetch the data, so this is so the admin is asked first, rather than to hide them.

Signing out is a form's `POST /auth/sign-out`, so another site can't sign anyone out with a link. It clears the admin's session and a signed-in shopper's, who becomes a visitor with no cart, while their cart stays with their account. An anonymous shopper's session is kept, since only an admin signed out. Then it sends the browser to Keycloak to sign out there too, or opening the admin page again would sign the admin straight back in without asking. The server doesn't keep the ID token Keycloak would need to skip it, so Keycloak asks whether you meant to sign out. Keycloak keeps one session for the browser, so signing out there signs out both the admin and the shopper.

A node reads where the realm is from `KEYCLOAK_URL`, its client's secret from `KEYCLOAK_CLIENT_SECRET`, and the shop's own address, which Keycloak sends browsers back to, from `COMMERCE_URL`. In a cluster that's the balancer, not the node. Keycloak only sends browsers back to an address the realm file lists, which is `http://localhost:8080`.

## Correlation IDs

Every response has an `X-Correlation-ID` header. It's the ID that the events and errors the request caused carry, so someone reporting a problem can quote it and we can find all of them. A client may send its own as a UUID, which is kept, so it knows the ID even if no answer comes back. Anything else is replaced with a new one. [Following a request](processes.md#following-a-request) explains how the ID travels.

## Language

Product text in a response follows the request's `Accept-Language`, read with its weights. `es-MX` falls back to `es`, and then to the default language, `en`. A header that can't be read gets the default language. It isn't worth failing a request over. The routes resolve the language and pass it to the mapping, so services and the domain never see a current language. The one exception is the product lists' order, which depends on the language, so the route passes a `SortLanguage` to the service. The service only hands it to the search, and never reads text in it. [Product search](search.md#matching-and-order) explains why.

## Seed data

A shop with a dozen products doesn't give search much to do, but a test that seeds a thousand products every time it starts would make the build slow. So there are two sets of seed data, both in `commerce-seed`, and its `Seeder` saves whichever it's given through the same events as any other product.

`Fixtures` is a small shop of 12 products, each with a stock level chosen so the UI shows its healthy, low-stock and out-of-stock cases. A product with no stock listed, such as `OUT-4001`, is out of stock. It's all the tests seed, so they start quickly and every seeded product fits on one page.

A running server seeds `Catalog` as well, which `main` reads from `catalog.json` in `commerce-seed`'s resources. It lists about 150 base products across the kitchen, home, office, outdoors, bath, garden, pets, travel, games, clothing and pantry, many of them in a few variants, such as a mug in six glazes or a hoodie in three colours and four sizes. Each variant is seeded as a product of its own, named and given a SKU after its base, so `KIT-1101-SAG` is "Speckled Stoneware Mug, Sage Green", and it costs what its base does unless it has a price of its own. That gives a little over 550 products, and searches like "navy" or "taza" find a good handful. Like the small shop, some are sold out and some are low. On Kafka, the first start takes a while to save them all, one at a time, but a later start finds them already there.

Both seed the same attributes, so the shop has something to narrow by: Department, Color, Size, Scent, Finish, Flavor, Style and Variety. Every product is in the department its SKU starts with, so `KIT-1001` is in Kitchen. In `catalog.json`, a base product with variants says which attributes its variants' names are values of, with `variantAttributes`. The mug's are `["color"]`, so `KIT-1101-SAG` has the Color "Sage Green", and a hoodie's are `["color", "size"]`, so "Navy, Size M" is a color then a size, whose value is just "M", since it's shown beside its attribute's name. Style and Variety are for variants that are none of the others, such as a jigsaw's pictures and a coffee's origins.

A base product with variants is seeded as a [family](domain.md#product-families) too, with the base's own name and description, so the shop lists the mug once rather than six times. The families come after the products. The `Seeder` saves each one, then lists its products and has each join, as an admin's change would. A family's ID comes from its base's SKU, so a later seed finds it and carries on where it stopped, and a shop seeded before there were families gets them on its next start, except where its products have no value for what a family differs by, which a seed never gives to a product that's there already. A product's values are its own as they are by then, since an admin may have changed them, and a product that's in another family, or that this one refuses, is left as it is. An attribute's ID comes from its key, so seeding it again on a later start, or on another node, finds it there already, as a product is found by its SKU.

A product's ID is drawn at random the first time it's seeded, in its SKU's partition, as [Kafka Streams](../infrastructure/kafka-streams.md#keys-kept-in-one-partition) explains, and kept from then on. So tests find a seeded product by its SKU, not its ID.

Each seed also says which products the home page features, in order. The small shop features three that are in stock, and `catalog.json` lists eight in `featured`, from a lamp to a watering can, which take the small shop's place when both are seeded, since together they'd be more than a showcase holds. The `Seeder` creates the `home` showcase with them once the products are saved, in one event, so a seed that stops part way leaves it whole or not there. A later seed finds it there and leaves it as it is, since an admin may have changed it since.