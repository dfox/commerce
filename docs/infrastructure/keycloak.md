# Keycloak

[← README](../../README.md)

People sign in to an OpenID Connect provider, and the shop only learns an opaque ID and whether they're an admin, as [Identity and sessions](../design/identity.md) explains. Keycloak is that provider. It's open source, runs in a container beside the other servers, and does everything the shop asks of it from a realm file checked into the repository, so a fresh checkout signs people in with nothing set up by hand.

## Running it

`compose.yaml` runs Keycloak on http://localhost:8180, since the shop has 8080. It runs in development mode, `start-dev`, on plain HTTP, with its database inside the container. It has no volume, since everything it needs is in the realm file, `keycloak/commerce-realm.json`, which it imports when the container is made, and in the theme for its sign-in pages. A realm that's already there isn't imported again, so after changing the file, run `docker compose up -d --force-recreate keycloak`. Keycloak's own console is at http://localhost:8180/admin, as `keycloak` with the password `keycloak`.

`./start.sh` and `./start-cluster.sh` start it with the others, and wait until the realm answers, which takes about 15 seconds. Its image has no `curl`, so the scripts ask for the realm with bash's own `/dev/tcp`. They give each node `KEYCLOAK_URL`, the realm's address, `KEYCLOAK_CLIENT_SECRET`, and `COMMERCE_URL`, where browsers reach the shop, which in a cluster is the balancer. A node refuses to start without them. `./reset.sh` leaves Keycloak alone, since the topics' shoppers are only IDs, and an account with no cart is fine.

Development mode is for one machine. It turns off the checks a real deployment would want, such as requiring HTTPS, and keeps its data where removing the container loses it *(inferred: a deployment would run `start` with a database and a hostname of its own)*.

## The realm file

The `commerce` realm has one role, `admin`, and self-registration is off. It has two clients and three users.

| Client | What it's for | Set up |
|---|---|---|
| `commerce` | The shop's server, which signs admins and shoppers in with the authorization code flow | Confidential, with a secret. It only sends browsers back to `http://localhost:8080/*`, after signing in or out, and needs PKCE with `S256`. A mapper puts the realm's roles in the ID token as a `roles` claim. |
| `commerce-shoppers` | The simulated admin in `commerce-shoppers` | A service account, with the `admin` role, which gets its tokens with the client credentials grant. Its tokens carry `roles` too, and a mapper adds `commerce` to their audience, so the shop takes them. |

The users are `admin`, with the `admin` role, and `shopper`, with none, whose passwords are their names, and the service account's own user. The clients' secrets are in the file as well. Everything in it is for running the shop on this machine, so nothing in it needs keeping secret.

Keycloak only sends a browser back to an address a client lists, so signing in only works with the shop on port 8080. A server started with another `COMMERCE_PORT` serves the shop, but can't sign anyone in.

## The sign-in pages

The page where you type your password is Keycloak's, not the shop's, so out of the box it looks like Keycloak: a card on a dark picture, in Keycloak's blue. A shopper who clicks "Sign in" would seem to have left the shop. So the realm names a login theme of its own, `commerce`, in `keycloak/themes/commerce`, which `compose.yaml` mounts where Keycloak looks for themes.

The theme doesn't build its own pages. Its parent is Keycloak's own theme, `keycloak.v2`, whose templates still make every page, and the theme adds one stylesheet, `commerce.css`, after Keycloak's. Keycloak's pages are built with PatternFly, which takes its colours, font and corners from CSS variables, so most of the stylesheet sets those to the shop's: its ink, lines and accent, the Jost font and square corners. The rest makes the card, the fields and the buttons look like the shop's, with a plain page behind the card, labels in small capitals and buttons in ink that turn to the accent. The same theme covers every page Keycloak shows a person, so asking whether you meant to sign out, and its error pages, look the same. The form's fields keep their names, which is what `SignInOnKeycloakTest` fills in.

The stylesheet can't use the shop's `app.css`, which Keycloak can't reach, so it has a copy of the colours, light and dark, and of Jost's files, and `app.css` says to change both together. Seven colours didn't seem worth a build step that copies them. Keycloak shows the dark ones when the browser asks for dark, as the shop does.

Development mode reads a theme afresh for every page, so after changing the stylesheet, reloading the page shows it. Changing which theme the realm names is a change to the realm file, which needs the container made again, as above.

## What the server asks of it

[`Keycloak`](../../commerce-http/src/main/kotlin/io/dfox/commerce/http/Keycloak.kt) uses four of the realm's endpoints, under `/realms/commerce/protocol/openid-connect`.

| Endpoint | For |
|---|---|
| `/auth` | Where a browser goes to sign in, with the client, `state`, `nonce` and the hash of the verifier |
| `/token` | Swapping a sign-in's code for the ID token, with the client's secret and the verifier. The service account gets its tokens here too. |
| `/certs` | The realm's public keys, which every token is checked against. They're fetched when a token first needs one, kept for a day, and fetched at most ten times a minute, so a token naming a key that doesn't exist can't make the server ask over and over. If they can't be fetched, a sign-in is answered as Keycloak being unreachable, a 502, rather than as a sign-in that expired, and a bearer token is refused. |
| `/logout` | Where a browser goes to sign out of the realm, with the client and where to come back to. The server doesn't keep the ID token that would let Keycloak skip it, so Keycloak asks whether you meant to sign out. |

A token has to name the realm's address as its issuer. Keycloak names the address it was reached at *(inferred: in development mode it takes it from each request)*, so the server and the browser must both reach it at the same one, which is why the server is given `KEYCLOAK_URL` rather than finding Keycloak inside Docker's network.

Keycloak says what kind of token it is in a `typ` claim, `ID` or `Bearer`, and the server checks it, so an ID token can't be sent as a bearer token, or the other way round. An ID token's audience is the client it was made for, and a service account's access token names `commerce` because of the realm's mapper. A person's ID in the realm, `sub`, is a UUID, which becomes a signed-in shopper's `ShopperId`.

## Tests

Most tests never run Keycloak. `TestRealm`, in `commerce-http`'s test fixtures, is a realm that exists only in tests. It signs tokens with a key made for the run, and stands in for the token endpoint with Ktor's mock engine, so `SignInTest` checks the whole flow against the routes: the `state`, the `nonce`, the verifier, refused tokens, and sending the browser back. The rest of the route tests and the integrated suite seal an admin's or shopper's cookie with the test key, or sign a token, as if they'd signed in.

`SignInOnKeycloakTest`, in the integrated suite, is the one that runs Keycloak itself, from `KeycloakTestServer`, which starts it in a container from the same realm file and theme. It fills in Keycloak's form as a browser would, takes the address Keycloak sends the browser back to, and asks the shop for it, so the shop needn't listen on 8080. It signs an admin in and out, signs a shopper in from two browsers whose carts are merged, and gets the service account's token, so the realm file, the server's flow and the tokens are shown to agree. It carries Keycloak's cookies between the form and its answer itself, since the JDK's cookie store won't keep cookies for `localhost`. A real browser would show more, as [#116](../../specs/116-tests-in-a-real-browser.md) says.
