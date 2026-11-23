# Frontend

[← README](../README.md)

Frontends tend to collect libraries: a router, a state library, a data-fetching library, each with its own way of doing things. This one has six simple pages, the shop, a product's page, the cart, the admin page, the event log and the entity log, so it doesn't need any of them. It's React 19 with TypeScript in strict mode, bundled by esbuild, and styled with Tailwind. `useState`, `useEffect` and `fetch` are enough. The pages are separate bundles and link to each other with plain links. The server serves them all, so there's one origin and no CORS or proxy to set up.

## The server is the source of truth

Most of the bugs in a frontend like this come from the client guessing what the server did. So the client holds a copy of the server's state and never predicts how it will change.

Every action reloads. On each of the shop's pages, `runAction` runs the action and then reloads the cart, its checkout and whatever else the page shows, such as the products, whether the action worked or not. A failure usually means the page was out of date, because a checkout expired or stock ran out, so that's exactly when a reload is needed. Mutation responses are ignored. Having one path for loading state keeps the logic simple, and the cost is a few extra requests.

The server does all the money arithmetic. It sends every line total and total, and `formatMoney` only displays them. `parseMoneyInput` turns a typed price into an exact decimal string, which `Intl.NumberFormat` formats without ever turning it into a float.

The server also decides the business rules. The UI disables what it knows won't work, but it's the server that decides. The checkout countdown is a good example. When it reaches zero, the client doesn't announce that the checkout has expired. It asks the server first, because clocks can differ, and only says so if the server agrees. If the browser's clock is running ahead, the server still has the checkout active, so the client asks again every 5 seconds until the server agrees. It skips a check while an action is running.

Long lists show a page at a time, in one of two ways. The products and the admin's products show one page at once, through `usePages`, with Previous and Next buttons in a `Pager` below them. The server only says where the next page starts, so the way back is kept on the client, as where each page up to the one showing started. A reload reads the page showing again from where it started. If renames have moved everything out of it, it comes back empty, so `loadPageAt` goes back to the page before. The buttons stay where they are when a page turns, so focus stays on the one pressed, the new page number is announced in a `role="status"` region, and the top of the list is scrolled into view, since you were reading the end of the page before. Two loads that overlap keep the page from the one that began last, and a page that fails to load leaves the one showing in place.

The orders and dead letters come from `usePagedList`, with a "Show more" button that adds the next page. When the list reloads, `loadPages` reads the pages again from the first until it has as many items as were showing. That way the user keeps their place and every row still comes from the server. Two edge cases are handled. A page asked for before a reload is dropped, so it can't be added to the new list. When two reloads overlap, the list from the one that began last is kept, whichever finishes first. The product being edited is loaded on its own, from `GET /admin/products/{id}`, since it might be on a page that isn't showing.

The shop's search box is in its header, `ShopHeader`, which stays at the top as the page scrolls, with the language switcher and the mini cart. The admin's search box is above its list. `SearchBox` waits until typing has paused for 300 milliseconds before it passes on what was typed, so the list isn't fetched again for every letter. The query goes to the server as `q`, and a list with a new query is another list, so `usePages` goes back to its first page. So does a change of language, since the list is ordered by name in that language and a page's start would mean little there. The old rows stay until the new ones arrive, which keeps the page from jumping while you type. When nothing matches, `NoProducts` says so in a `role="status"` region, since a screen reader user typing in the box wouldn't otherwise know the list had emptied. The search is kept up from the products topic, so a product you've just created can take a moment to appear.

Above the shop's list, `FacetPanel` lists the attributes the products found have, each a `<details>` section of checkboxes with how many products have each value. Picking one narrows the list, and the picks go to the server as `attribute` parameters, which `pagePath` adds. Different picks make a different list, so the list goes back to its first page, as it does for a new query. Some attributes have many values, such as colours, so the sections start closed, except one with something picked, and an open one shows its five most common values with a button for the rest, though a picked value always shows. When the products column has room, the panel sits beside the list rather than above it. That depends on the column's width rather than the window's, since the cart beside it takes some, so it's a container query on the section. The counts come from `GET /products/facets`, a request of their own, which `useFacets` makes, and the old ones stay until the new ones arrive, so the boxes don't jump. The server counts each attribute as if nothing were picked for it, so a count says what picking that value too would give, and a value that's picked stays even when nothing has it, so it can be unpicked. The client never works out a count. Above the list, `PickedValues` shows each pick with a button that unpicks it, so a pick in a closed section is still in view, and "Clear choices" unpicks everything. Unpicking removes a button, so focus moves to the next pick, or the one before, or to the group once nothing's left. When the picks leave nothing, `NoProducts` says no product has the values picked, which is a different reason from a search that matches nothing.

The shopper's cart ID is kept in `localStorage`. On the first visit there's none, so `fetchCart` asks for a new cart with `POST /carts` and saves its ID. If the saved cart comes back 404, because it was left long enough to expire, it does the same. The ID is also kept in memory, so in a private window, where storage can be unavailable, the cart still lasts as long as the page. The checkout is found from the cart, so it's fetched once the cart is known. Every page of the shop reads both through `useShopperCart`, and the requests that read and change a cart are in `carts.ts` and `checkout.ts`, which the pages share.

The shop's products are a grid of cards, each with its main photo, its name, price, how many are left and how many are in the cart, and an "Add to cart" button. The grid has more columns as the page widens, which is a container query too, with the facets beside it. The page scrolls as a shop's does, rather than each column on its own.

Each card's name and photo link to the product's own page, `product.html?id=…`, which is a bundle of its own, `ProductPage`, rather than a route, so there's still no router. It reads `GET /products/{id}`, and shows every photo, one large with a button for each, its price, description, what's left, its SKU and attributes, and a quantity to add. As on the home page, adding reloads the product and the cart whether it worked or not, and a `role="status"` region says what was added, with a link to the cart. A product that doesn't exist, which an old link can name, gets a page saying so. The header is the same `ShopHeader`, but there's no list or cart on the page for it to drive, so its search is a plain form that opens the home page at `/?q=…`, which the home page reads as it opens, and the mini cart works as it does everywhere. The shop's name is the home page's main heading, and a product's page has the product's name instead.

Above the grid, on the home page, `FeaturedCarousel` shows the `home` showcase one product at a time, with its photo, description, price and its own "Add to cart". It moves only with its Previous and Next buttons, never by itself, since a carousel that moves on its own is hard to read and to use with a keyboard, and which one is showing is announced in a `role="status"` region. It's a group named as a carousel, and each product as a slide, so a screen reader says what it is. It's the home page's, so it makes way for a search or a pick, and it isn't there at all until the showcase loads, or if it holds nothing. An action reloads it with the rest, since what's available of a featured product can change.

The cart is a button in the header, `MiniCart`, which says how many items it holds. It opens a panel below it with each item's name, quantity and line total, so the lines add up to the total under them, and whether any item has changed, so a change like those in the next section isn't missed. Under the total, "View cart" opens the cart's page and "Checkout" starts a checkout and then opens it, since that's where the timer and payment are. While there's a checkout, the panel says so and offers "Continue to payment" instead. Escape, or a click outside, closes the panel, and Escape gives focus back to the button, which says whether it's open with `aria-expanded`. Adding from a list or the carousel shows nowhere else on the page, so the count is also in a `role="status"` region, which a screen reader announces as it changes.

The cart's own page, `cart.html`, is a bundle of its own, `CartPage`. It lists the items, newest first, each with its photo and name linking to the product's page, its unit price, what's changed and the Dismiss button, its line total, and buttons that change the quantity or remove it. Beside them, or under them on a narrow screen, the order summary has the total and "Checkout", and then the checkout's timer, a test card to pay with, "Place order" and "Cancel". Notices such as "Order placed" go in a `role="status"` region that's in the page from the start, since one added with its text isn't always announced, with a link back to the shop.

A shopper browsing a long list wants the room for it, so the facets have a button that hides them. The list then takes the page's full width, and the picks still show above it. `FacetPanel` stays mounted while it's hidden, so its sections are as the shopper left them. `useCollapsed` keeps the choice in `localStorage`, as the cart ID is, so a shopper who hides them finds them hidden next time. They're open on a first visit, and when storage can't be read.

Loading state is a discriminated union (`loading`, `error` or `loaded`), so there's no way to be loading and in error at the same time. Effects cancel requests that are still running with `AbortController`.

## Product changes

Say a shopper adds a Dutch oven at $45, and the admin drops the price to $39 the next day. When the shopper comes back, the cart line shows "This product has changed since you added it:" and a list of what changed, from the server's `changes`. `describeChange` words each one. A price or name shows its old and new values. A description just says it changed, since the new one is already on screen.

A Dismiss button under the list sends the item's `productVersion` to `/acknowledge`, so the server records what the shopper was shown, and then the cart reloads as it does after any action. Dismissing removes the button, so focus moves to the item's name. If the notice is still there, because the request failed or the product changed again, the button keeps focus.

## Errors

Each failed action or load is shown in its own band, in a stack at the top of the window, until it's dismissed or 10 seconds pass. `frontend/src/apiError.ts` mirrors `ApiError` and turns each code into a translated message. `FrontendMirrorTest` checks that the two match, as [Build and test](build-and-test.md#tests) explains.

## Styles

A shop is judged by how it looks before anyone reads a word, so the pages share one look, a light and spare one, with the products' photos doing most of the talking. It's built with Tailwind. Its classes go on the elements, in the TSX, so a component's look is in the same file as its markup, and what repeats is a component rather than a class name, as `ActionButton`'s variants are: `primary` for the one thing a page wants you to do, `secondary` and `small` beside it, and `quiet` for a button that reads as a link. A form's submit button can't be an `ActionButton`, so `buttonClass` gives it the same look. The admin's tables, inputs and panels repeat across many files, so their class lists are in `ui.ts`, such as `TABLE`, `TD`, `INPUT` and `PANEL`, and `tabClass` styles a set of buttons that shows which is chosen.

There's one trap. Two classes that set the same property, such as a list's `py-2` and another `py-1` added beside it, don't override in the order they're written, since Tailwind orders its rules itself, and which wins can look like chance. So nothing is given a second class for a property it has already, each of `ui.ts`'s lists sets only what the others don't, and a cell's alignment, for one, is left to a base rule so that `NUMBER` can set it. A variant, such as `aria-pressed:`, is the exception: its selector is more specific, so it always wins over the plain class.

Every page links one stylesheet, `app.css`, which Tailwind's CLI builds from `src/app.css`, with Tailwind's reset. Its theme names the shop's colours, such as `ink`, `muted`, `line` and `accent`, and gives each a dark value, so the pages follow the system's light or dark setting. Tailwind's own colours are turned off, since one of them, such as `bg-white`, would have no dark value. A few base rules sit beside the theme: links are underlined, since one in a sentence needs it, and a link on its own, such as one in a header, says `no-underline`. The font, Jost, is bundled from npm rather than loaded from a font service, so everything comes from the one origin. Each page's script imports it, and esbuild copies its files beside the bundles.

## Admin page

The admin page lists products with their stock, edits one at a time, and shows revenue live over its own `EventSource`. Its views are tabs along the top. The products, featured products, attributes, orders, sales and dead letters each fill the wide column, and the revenue and the product being edited are in a narrower one beside them, which stays in view and scrolls on its own as the page scrolls. It can also show the order history, return items from an order, and show the sales for each product.

Editing a product has to cope with someone else editing it too. Each form remembers the version it was filled from, so saving can't overwrite a change made since. When a newer version arrives, the form offers to load it, without throwing away what's been typed.

Mistakes need to be easy to find. Rejected fields are marked with `aria-invalid`, using each problem's field path. If a problem is in a language that isn't showing, the form switches to that language, so an error in the Spanish name can't hide behind the English tab.

Prices accept either decimal separator and no group separators, because `1,000` could mean 1 or 1000.

A product's attributes are edited in the same form. `AttributeFields` shows each attribute the product has, with its values, and an attribute can be added from a list of every one. A value is typed and added with Enter or the Add button, and one typed but not added is added when the field loses focus, so it isn't lost by pressing Save straight away. The field suggests the values other products already have, from the facet counts, since the server tells "Blue" and "blue" apart and the shop would show both. Removing a value removes its button, so focus moves to the field. An attribute whose values are all removed is one the product no longer has.

The featured view lists the home page's showcase, in the order the shop shows it, with Earlier, Later and Remove buttons for each product, as the photos have. A product is featured from its own panel, where a button features it, or stops featuring it, and says where it is in the list. That button stays where it is when it changes, so focus stays on it, and removing a product from the list moves focus to the list's heading, since its buttons have gone. `useShowcase` loads the showcase once for both, and an action reloads it with everything else.

The attributes view lists every attribute, oldest first, with its name in each language, and a form above it that creates one, or renames the one being edited. The form takes focus when it changes, since it can be a long way above the button that opened it. Attributes can't be deleted, because products name them.

The product panel shows the product's history, newest first, a page at a time with `usePagedList` and `ShowMore`, using `describeChange` as the cart does. It reloads when the product's version changes, so a save appears straight away. If a version shows no changes, it changed only the text in another language.

Items are returned from the orders view. "Return items" opens a quantity for each line that can still come back, up to the server's `returnable`. An order's returns appear in a small table under it, with when each started, its items, its amount and a status badge. Each badge has a symbol as well as its text, so colour isn't the only way to tell the status, and a refused refund is marked "Needs attention" in the error colour. The form takes focus when it opens and gives it back to the button when it closes. A return comes back just started, so the orders reload every second until every return has finished.

A product's photos are edited under its form, each with Earlier and Later buttons, which move it a place, and Remove. The first is the one the shop's list shows. Choosing a file uploads it and adds it to the product, as two requests, and the panel reloads either way. Each change sends the version showing, as a save does, so one made from out of date photos is refused. Removing a photo removes its buttons, so focus moves to the Photos heading. `ProductPhoto` shows a product's main photo, cropped to the same shape whatever its own, and a product with none gets an empty frame of the same size, which a screen reader passes over, so the rows still line up. The admin's product list has one on each row, and the orders view a smaller one on each line, which is the photo the product had when it was bought.

A product's photos are all on its own page, one large, with a small one of each underneath that shows it when pressed and says which is showing with `aria-current`. The lists, the carousel and the cart show only the main photo, which links to the product's page.

The products view can rebuild the product search. "Rebuild search" asks the server to write every product into it again from the products topic, and then reloads the list, as after any other action.

The sales view can rebuild its read model. "Rebuild from events" asks the server to build the sales again and then reloads them, as it would after any action. How many orders the sales are counted from is shown in a `role="status"` region, so a screen reader announces the result of a rebuild.

The dead letters view is where a person deals with the records a subscription gave up on. Dead letters can be dealt with one at a time, or a whole subscription's at once. `DeadLettersView` lists each subscription that has some waiting, with how many and a "Replay all" button, and reads the counts again every 5 seconds. Under them, `DeadLettersTable` lists those waiting, oldest first, with why each one failed. "Replay" hands one to its subscription again, and "Dismiss" opens a field for the reason, which takes focus. The list reloads after every action and whenever the count waiting changes, and what an action did is announced in a `role="status"` region. There's more in [Dead letters](processes.md#dead-letters).

How far each subscription has got isn't on the admin page. It's on Grafana's dashboard, with everything else that can lag, as [Telemetry](telemetry.md) explains.

## Event log

The event log is a page of its own at `/admin/events`, linked from the admin page's header, and it shows the `/events` stream. It's there for whoever runs the shop to watch the domain at work, so the shop itself doesn't show it. It has the whole window to itself, so on a wide screen it fills the height that's left under the header and scrolls inside it. It's only there to look at, and it doesn't drive any updates to the products or stock.

Events can arrive out of order, through replay or saves happening at the same time. So the log places them by `createdAt` and then sequence number, not by when they arrived. Duplicates from reconnecting are removed by ID, and the log keeps at most 500 events.

`LogEvent` is a union that mirrors `api.Event`, and each type is formatted by its own case. So when someone adds a new event type, `FrontendMirrorTest` fails until `LogEvent` has it, and then it's a compile error until it has a case. An event from a newer server shows as raw JSON, so it isn't lost.

A cart or product ID in the log links to that entity's log, which comes next.

## Entity log

The event log shows everything as it happens, but it's hard to follow one cart through it. So there's an entity log, a page of its own at `/admin/log`, which shows one entity's events and what they built. It needs the whole width of the window, which the admin page's columns don't have room for. You can pick a kind and paste an ID, or follow an ID from the event log or the orders view, or a product's "Show its events" link.

The entity is in the address, as `/admin/log?kind=orders&id=…`, so every ID is a plain link, and the form is a plain `GET` form that builds the same address. That's how we get by without a router: going from an order to its cart is a new page load, the back button goes back to the order, and any entity's log can be bookmarked or sent to someone.

`EntityLog` reads the events newest first, a page at a time with `usePagedList` and `ShowMore`, and formats each with the event log's own `EventDetails`, so a new event type is still one case. Each event has a "Show" button, which loads the entity as it was straight after it, and until one is chosen the latest is shown. The heading above it, "As it was at version 3" for instance, is a `role="status"` region, so choosing a version is announced. IDs in that version link to their own logs, so you can go from an order to its cart, and from the cart to its checkout. "Reload" reads the events and the version again, since the page doesn't follow the stream.

`EntityVersion` in `entityVersion.ts` mirrors the server's wire type, and `VersionDetails` switches over it exhaustively, as the event log does over `LogEvent`. Attribute, showcase and reservation events are in `LogEvent` too, though only an entity's log shows them, since `/events` doesn't carry them.

## Internationalization

Text uses `i18next` in English and Spanish, with keys type-checked from `en.json`, so a missing key fails `tsc`. The language comes from a switcher in the header, remembered in `localStorage`, or else from the browser. `apiFetch` sends it as `Accept-Language`, so product text arrives already translated, and prices are formatted for it through `Intl.NumberFormat`. To add a language, add its file to `frontend/src/locales` and list it in `i18n.ts`.

## Accessibility

Accessibility is a requirement here, and some of the design decisions exist only because of it.

`ActionButton` uses `aria-disabled`, not `disabled`. A disabled button loses keyboard focus. If every button were disabled for the moment a request was running, a keyboard user would be sent back to the top of the page every time they clicked one.

Focus moves deliberately when the focused element is removed, such as a cart line that's been removed or an error band that's been dismissed.

Live regions tell screen readers what changed. Errors use `role="alert"`, notices and the connection status use `role="status"`, and the event log uses `role="log"`.

Icon-like buttons have specific labels, such as "Decrease quantity of …", so a screen reader user knows which line a "−" belongs to.
