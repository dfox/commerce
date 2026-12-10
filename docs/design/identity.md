# Identity and sessions

[← README](../../README.md)

Two kinds of people use the shop. Shoppers fill carts and pay, and admins change the catalog, give refunds and can read every cart. The server has to know which is asking, and for a shopper, which cart is theirs. Most shoppers never sign in, though, so it has to know that much about someone it knows nothing else about.

## Identity is a generic subdomain

Every shop needs people to sign in, and no shop is better for building its own sign-in. Passwords, resetting them, locking out guessers and remembering a browser are a whole product. In Domain Driven Design's terms, identity is a generic subdomain: something the business needs but doesn't compete on, which is best bought rather than built. So people sign in to an OpenID Connect provider, which holds their names, emails and passwords, and the shop never sees any of them. All it learns is an ID that means nothing on its own, and whether the person has the `admin` role.

That matters more here than in most shops, because the topics keep everything for good. A shopper's email written into a cart's event would be there for as long as the topic is, beyond the reach of anyone who asked for it to be removed. An opaque ID in its place can be kept forever, since it says nothing about anyone once the provider forgets them.

The provider is [Keycloak](../infrastructure/keycloak.md), which runs beside Kafka, OpenSearch and SeaweedFS. Nothing in the domain or the services knows about it: [`Keycloak`](../../commerce-http/src/main/kotlin/io/dfox/commerce/http/Keycloak.kt), in `commerce-http`, is the server's whole view of it.

## Three kinds of session

A session is an anonymous shopper, a signed-in shopper, or an admin. The provider has one role, `admin`, and shoppers have none. Whether a shopper is anonymous or signed in is a fact about their session, not a role, since the shop treats them the same apart from where their cart can be found. Splitting the admin's work into roles, such as one for refunds, waits until something needs it.

A shopper's ID is a `ShopperId`, which the sales context owns, since only carts and checkouts refer to a shopper. An anonymous shopper's is random, and a signed-in shopper's is their ID in the provider. The shopper records which it is, so that a signed-in shopper is kept when their cart expires, as [Shoppers leave](domain.md#shoppers-leave) explains. [Shoppers and their carts](domain.md#shoppers-and-their-carts) explains how a cart is found from it.

## Anonymous shoppers

A visitor who hasn't signed in still needs a cart that nobody else can use. So our server gives them an identity of its own: a random shopper ID in a sealed cookie. Making a user in the provider for every visitor was the alternative, but it would fill the provider with people who never come back, and send every visitor through it for nothing they'd notice.

A visitor only gets one when they first need one, which is when their first item makes their cart. A visitor who only browses gets no cookie, so a crawler doesn't make a shopper for every page it reads. Signing in later moves their cart to their account, as [Signing in with a cart](domain.md#signing-in-with-a-cart) explains.

## Sessions are sealed cookies

The cart routes don't name a cart. A cart belongs to a shopper, and the server finds the shopper from their session, so two shoppers asking for `/cart` get their own carts, and nobody can reach another's by guessing an ID.

The session is a cookie, rather than a token the browser holds and sends in a header. The pages and the API share an origin, so a cookie goes with every request without the pages doing anything, and the event log's `EventSource` can't send a header at all. A token the browser held would have to sit in `localStorage`, where any script on the page could read it. A cookie marked `HttpOnly` can't be read by the page's scripts, and `SameSite=Lax` keeps another site's form from posting to the shop as the shopper.

The session lives in the cookie itself. The balancer doesn't send a browser to the same node each time, so whatever holds the session must be readable by every node. The cookie is sealed: encrypted and signed with a key every node shares, from `COMMERCE_SESSION_KEY`, so a browser can neither read it nor change it, and any node can open one that another made. A changed cookie fails its seal and counts as no session at all. A sessions topic, which every node would read, was the alternative, at the cost of a lookup on every request.

A sealed cookie can't be ended early, though. Nothing on the server says it's over, so a copied cookie, or an admin who's been removed, keeps working until it expires. That's what sets how long each lasts. The expiry is inside the cookie as well as on it, since a browser can be told to keep a copied cookie for good.

| Session | Cookie | Lasts |
|---|---|---|
| A shopper, anonymous or signed in | `commerce-shopper`, holding their ID, when it stops working and whether they signed in | 30 days, starting again with every request, which is as long as a cart left alone. It only reaches that shopper's own cart and checkouts. An anonymous shopper whose cart expired first has left, and `POST /cart` starts them a fresh session. |
| An admin | `commerce-admin`, holding their ID, when they signed in and when it stops working | An hour, starting again with every request, and never more than 8 hours after signing in, since it reaches everything |
| A sign-in, while the browser is away at the provider | `commerce-sign-in`, sent only to `/auth` | 10 minutes, and cleared as soon as it's used |

An admin's session is a cookie of its own, beside the shopper's, so an admin who signs in to the admin page in a browser that has a cart doesn't lose it.

Only `POST /cart` and signing in start a shopper's session. A request to the other cart and checkout routes without one is answered with 404, as for a shopper with no cart.

A node won't start without `COMMERCE_SESSION_KEY`, and there's no key in the repository to fall back to, since anyone who read it could make sessions. `./start.sh` and `./start-cluster.sh` make a random one for the run when it isn't set, and give every node the same one, so restarting them signs everyone out, unless you set it yourself. It's at least 32 bytes in base64, such as `openssl rand -base64 32` gives, and the keys that encrypt and sign are each made from it, so neither is used for both. Tests seal their sessions with a fixed key.

## Signing in

The server runs the sign-in itself, with OpenID Connect's authorization code flow, and the browser never holds a token. An admin who opens `/admin` with no session, or a shopper who presses "Sign in", is sent to `/auth/sign-in`, which sends them on to the provider's form. The provider sends the browser back to `/auth/callback` with a code, and the server swaps the code for the person's ID token, straight from the provider, checks it, keeps their ID, and starts a session. Then it drops the token. The code on its own is no use to anyone who sees it, since swapping it needs the client's secret, which only the server has, and a verifier, whose hash the server sent with the sign-in (PKCE).

While the browser is away, it keeps the sealed `commerce-sign-in` cookie of what the server sent: a random `state`, a random `nonce`, the verifier, the page to come back to, and when it runs out, 10 minutes later. That time is inside the cookie as well as on it, as a session's is, so a copied cookie can't be used after it. Without it, someone could send you a link to `/auth/callback` with a code from their own sign-in, and you'd be signed in as them, doing your shopping in their account. So the callback refuses an answer whose `state` isn't the one in this browser's cookie, and an ID token whose `nonce` isn't the one it sent. The page to come back to has to be on this site, so a link can't use the sign-in to send someone elsewhere. That takes more than a leading slash. Browsers drop tabs and line breaks from a URL before reading it, so `/`, a tab and `/` reads as `//elsewhere.test/`, another site, and a page with any space or control character in it is refused. Ktor has an OAuth provider of its own, but it doesn't tie `state` to the browser unless we add that ourselves *(inferred)*, and the flow is short enough to read in full.

A token counts only if the provider signed it, which is checked against the provider's public keys, and only if it names the provider as its issuer, this server's client as its audience, and hasn't expired. [Keycloak](../infrastructure/keycloak.md#what-the-server-asks-of-it) says what that takes there.

Where the sign-in goes back to says what it's for. One that goes back to an admin page signs an admin in, and any other signs a shopper in, whatever their roles, so an admin who signs in from the shop is just shopping. Someone without the `admin` role who signs in to an admin page gets no admin's session, and a page that says so, with a button to sign out and try another account. A shopper who had an anonymous session has their cart moved to their account, and the anonymous shopper leaves, since nothing will find them again. If another request changed the cart while they were away, the sign-in is refused with 409, and signing in again moves it. A shopper who was signed in already keeps their cart where it is. The shop asks `/auth/session` whether the visitor signed in, to show "Sign in" or "Sign out".

A route that refuses an admin answers 401, and the admin page, seeing that, sends itself to sign in, so an admin whose session ran out comes back to the same page. The admin pages themselves send a browser with no session to sign in before they start. They hold nothing secret, only the scripts that fetch the data, so this is so the admin is asked first, rather than to hide them.

## Programs sign in too

A program isn't a person, and shouldn't have to fill in a form. So an admin's route also takes a bearer token from the provider, `Authorization: Bearer …`, for someone with the `admin` role. The simulated admin in `commerce-shoppers` gets one as a service account, with OAuth's client credentials grant: it sends its client's ID and secret, and gets a token back, as [Shoppers](../operating/shoppers.md#the-admin) explains. Browsers only use the cookie. A service account is a user in the provider like any other, with an ID of its own, so what it does can be told apart from what a person does.

## Who acted

Knowing who's asking lets every record a request leads to say who it was for, as [Who acted](processes.md#who-acted) explains. [`actAsCaller`](../../commerce-http/src/main/kotlin/io/dfox/commerce/http/Actors.kt) handles each request as its actor, once the route has checked who's asking: the admin on an admin's route, whether they came with a session or a bearer token, and otherwise the shopper whose session it is, or a visitor with no session. It reads the shopper's session without starting its time again, since only a route that uses the session should keep it going.

Two routes change who's acting part way through. A visitor whose `POST /cart` makes them a shopper becomes that shopper, so their new cart is theirs rather than a visitor's. A shopper who signs in has their cart moved as their account, since that's who they've just proved they are. An admin who's also shopping in the same browser is the admin on the admin's routes and the shopper in the shop, since each has a cookie of their own.

Only the ID goes in a record, never a name, since the topics keep it for good. A service account's ID is a user's like any other, so the simulated admin's changes can be told from a person's.

## Signing out

Signing out is a form's `POST /auth/sign-out`, so another site can't sign anyone out with a link or an image. A form on another site could still post to it, though. `SameSite=Lax` keeps the browser from sending the cookies with it, but not from taking the answer that clears them, so the admin would find themselves signed out. So the route also checks what the browser says sent the request, `Sec-Fetch-Site`, or `Origin` from an older browser, and refuses anything but the shop's own pages with a 403. It clears the admin's session and a signed-in shopper's. The shopper becomes a visitor with no cart, while their cart stays with their account, where signing in again finds it. An anonymous shopper's session is kept, since only an admin signed out, and their cart is all it reaches.

Then the browser goes to the provider to sign out there too. Without that, the provider would remember the browser, and the next sign-in would happen without asking, so signing out would seem not to work. The provider keeps one session for the browser, so signing out there signs out both the admin and the shopper.

How Keycloak is set up for all of this, and how it's tested, is in [Keycloak](../infrastructure/keycloak.md).
