# Frontend

[← README](../README.md)

React 19 with TypeScript in strict mode, bundled by esbuild, with plain CSS. There's no router, state library or data-fetching library: `useState`, `useEffect` and `fetch` cover two simple pages, the shop and the admin page, which are separate bundles and navigate with plain links. The server serves both, so there's one origin and no CORS or proxy.

## The server is the source of truth

The client holds a copy of server state and never predicts changes:

- **Every action reloads.** `runAction` runs the action and then reloads the cart, its checkout and the products, **whether or not the action worked**, because a failure usually means the page was out of date, such as when a checkout expired or stock ran out.
- **Mutation responses are ignored.** One reload path keeps the logic simple, at the cost of extra requests.
- **The server does all the money arithmetic.** It sends every line total and total, and `formatMoney` only displays them. `parseMoneyInput` turns a typed price into an exact decimal string, which `Intl.NumberFormat` formats without converting to a float.
- **The server decides business rules.** The UI disables what it knows won't work, but the server decides. When the checkout countdown reaches zero, the client asks the server, because "clocks can differ", and only says the checkout expired if the server agrees. If the browser's clock is ahead, the server still has it active, so the client asks again every 5 seconds until it agrees, skipping a check while an action is running.

- **Long lists show a page at a time.** The products, the admin's products and the orders each come from `usePagedList`, with a "Show more" button that adds the next page. A reload reads pages again from the first until it has as many items as were showing, with `loadPages`, so the user keeps their place and every row is still the server's. A page asked for before a reload is dropped rather than added to the new list, and when two reloads overlap, the list from the one that began last is kept, whichever finishes first. The product being edited is loaded on its own, from `GET /admin/products/{id}`, since it can be on a page that isn't showing.

Loading state is a discriminated union (`loading`, `error` or `loaded`), so invalid combinations can't be represented. Effects cancel in-flight requests with `AbortController`.

## Product changes

A cart line whose product has changed since it was added shows "This product has changed since you added it:" and a list of what changed, from the server's `changes`. `describeChange` words each one: a price or name as its old and new values, and a description only as having changed, since the new one is already showing.

A Dismiss button under the list sends the item's `productVersion` to `/acknowledge`, so the server records what the shopper was shown, and the cart reloads as after any action. Dismissing removes the button, so focus moves to the item's name. If the notice is still there, because the request failed or the product changed again, the button keeps focus.

## Errors

Each failed action or load is shown in its own band, in a stack at the top of the window, until it's dismissed or 10 seconds pass. `frontend/src/apiError.ts` mirrors `ApiError` and turns each code into a translated message.

## Admin page

The admin page lists products with their stock, edits one at a time, and shows revenue live over its own `EventSource`. It can also show the order history, return items from an order, and show the sales for each product.

- **Each form remembers the version it was filled from**, so saving can't overwrite a change made since. When a newer version arrives, the form offers to load it without discarding what's been typed.
- **Rejected fields are marked with `aria-invalid`**, using each problem's field path, and the form switches to a language that has a problem so a mistake can't hide in a language that isn't showing.
- **Prices accept either decimal separator and no group separators**, because `1,000` could mean 1 or 1000.
- **The product panel shows its history**, newest first, using `describeChange` as the cart does. It reloads when the product's version changes, so a save appears straight away. A version with no changes to show changed only text in another language, or is an older save that changed nothing, which is no longer recorded.
- **An order's items are returned from the orders view.** "Return items" opens a quantity for each line that can still come back, limited by the server's `returnable`. An order's returns appear in a small table under it, with when each started, its items, its amount and a status badge. Each badge has a symbol as well as its text, so the status isn't told by colour alone, and a refused refund is marked "Needs attention" in the error colour. The form takes focus when it opens and gives it back to the button when it closes. A return comes back just started, so the orders reload every second until every return has finished.
- **The sales view can rebuild its read model.** "Rebuild from events" asks the server to build the sales again and then reloads them, as after any action. How many orders they're counted from is a `role="status"` region, so the result of a rebuild is announced.
- **The subscriptions view shows the contexts catching up.** It lists each subscription with how much it has handled in each partition, its backlog, its dead letters and its latest error, and refreshes every second. See [Processes across contexts](processes.md#seeing-it-lag).
- **Dead letters are dealt with one at a time, or a subscription's all at once.** Under the subscriptions, `DeadLettersTable` lists those waiting, oldest first, with why each failed. "Replay" hands one to its subscription again, and "Dismiss" opens a field for the reason, which takes focus. A subscription with dead letters has "Replay all". The list reloads after every action and whenever the subscriptions' count changes, and what an action did is announced in a `role="status"` region. See [Dead letters](processes.md#dead-letters).

## Event log

The event log shows the `/events` stream. It only displays events: it doesn't drive updates to the cart or products.

- Events are placed by `createdAt` and then sequence number, not by arrival, because replay and concurrent saves can deliver them out of order. Duplicates from reconnecting are removed by ID, and the log is capped at 500 events.
- `LogEvent` is a union that mirrors `api.Event`, and each type is formatted by its own case, so a new event type is a compile error until it has one. An event from a newer server shows as raw JSON rather than being lost.

## Internationalization

Text uses `i18next` in English and Spanish, with keys type-checked from `en.json`, so a missing key fails `tsc`. The language comes from a switcher in the header, remembered in `localStorage`, or else the browser. `apiFetch` sends it as `Accept-Language`, so product text arrives translated, and prices are formatted for it through `Intl.NumberFormat`. To add a language, add its file to `frontend/src/locales` and list it in `i18n.ts`.

## Accessibility

Accessibility is a design requirement, and several decisions exist only for it:

- **`ActionButton` uses `aria-disabled`, not `disabled`.** A disabled button loses keyboard focus, which would send the user back to the top of the page each time it was briefly disabled during a request.
- **Focus moves deliberately when the focused element is removed**, such as a removed cart line or a dismissed error band.
- **Live regions:** errors use `role="alert"`, notices and connection status use `role="status"`, and the event log uses `role="log"`.
- **Labels:** icon-like buttons have specific labels, such as "Decrease quantity of …".
