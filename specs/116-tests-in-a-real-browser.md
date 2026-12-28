# #116. Tests in a real browser

**Status:** Proposed · Build

## Overview

Nothing runs the shop in a browser. The frontend's tests run in Node, on logic that needs no DOM, and the integrated suite drives the API through Ktor's test host. So what only a browser does goes untested: the pages themselves, the cookies a browser keeps or refuses, `SameSite` and redirects, the admin page sending itself to sign in on a 401, and the shop's "Sign in" and "Sign out". `SignInOnKeycloakTest` already plays a browser by hand, finding Keycloak's form with a regex and carrying its cookies itself, which breaks if Keycloak's page changes and doesn't show what a real browser would do.

Playwright could drive a real browser through a few whole journeys: buying something, signing in with a cart, and an admin editing a product. They'd sit beside the integrated suite's green paths, not replace the route and service tests, since a browser test is slow and has more ways to fail for reasons that aren't the code's. Playwright has a Java API, so the journeys could run in the integrated suite against a node listening on a real port, as `MetricsTest` starts one, rather than as a second test runner in Node. Either way, CI would download a browser, and the frontend's test rule, which allows React Testing Library but no other test library, would need revisiting. Keycloak only sends browsers back to `http://localhost:8080`, so the node would need that port, or the test's realm another redirect.

## Acceptance criteria

Written when it's planned.

## Steps

Written when it's planned.
