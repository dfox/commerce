# Module commerce-http

The HTTP API. `http` holds the routes, grouped by who uses them, and their serialization, and `api` holds the wire types and their mapping from the domain. The module's build also builds the React frontend, which its routes serve.

# Package io.dfox.commerce.http

The routes, grouped by who uses them, the helpers they share, such as reading the client's languages and a page's cursor, and how the API's types are written as JSON. Sessions are sealed cookies, and `Keycloak` is the server's view of the realm that admins and shoppers sign in to.

# Package io.dfox.commerce.api

The wire types, which are separate from the domain's even where the names match, and their mapping from the domain. Each mapping only picks the language and formats IDs and money, and errors are stable codes, so the client owns the wording.
