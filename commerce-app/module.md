# Module commerce-app

What puts it all together and runs it: `Dependencies`, which builds the repositories and services by hand, `EventLogger`, which logs every topic, and `main`. Its `integrationTest` source set is the integrated suite, which tests them all together on every server.

# Package io.dfox.commerce

`main`, which runs a node, `Dependencies`, which wires every component by hand, `EventLogger`, and what the server does around the routes: a correlation ID for each request, a 503 until the node has started, its metrics on a port of their own, and a dump of where coroutines wait.
