# Shoppers

[← README](../README.md)

Clicking through the shop shows one cart at a time. That's fine for seeing how a checkout works, but it never shows what the shop does when hundreds of people use it at once: whether the revenue keeps up, how far the subscriptions fall behind, or which request gets slow first. `./shoppers.sh` sends simulated shoppers to a running shop, along with an admin who looks after it, so you can watch that happen.

It has two uses. In a demo, a light run goes beside the admin page, and the revenue, the orders, the Subscriptions view and the event log page all move as people buy. In a stress test, a heavy run, or a ramp, turns the traffic up until something gives, and the report shows where.

## Running it

Start a shop first, with `./start.sh` or `./start-cluster.sh`, and then point the shoppers at it:

```
./shoppers.sh --target http://localhost:8080
./shoppers.sh --target http://localhost:8080 --profile heavy
./shoppers.sh --target http://localhost:8080 --ramp 10,20,40,80 --step 30s --pause 0
```

`--target` is required. The shoppers really buy things, so the script never guesses where a shop is. A shop on port 8080 could be someone else's, and filling it with orders isn't a kind thing to do.

| Option | What it sets |
|---|---|
| `--profile` | `light`, the default, is about one shopper a second, each reading the pages as a person would. `heavy` is about 50 a second, each moving on quickly. Both run for 2 minutes, and any other option changes what the profile sets |
| `--rate` | How many shoppers arrive each second, on average |
| `--duration` | How long they keep arriving, such as `30s` or `5m` |
| `--ramp`, `--step` | Rates to step through in turn, each for `--step`, 30 seconds unless it's set |
| `--pause` | How long shoppers spend on each page. 1 is about a person's, and 0 is none at all, for a stress test |
| `--seed` | Picks when every shopper arrives and everything they do. Each run prints its seed, so you can run it again and send the same requests |
| `--no-admin` | Leaves the admin out |

The script is a module of its own, `commerce-shoppers`, which `shoppers.sh` builds and runs. It speaks to the shop over HTTP only, so it works the same against one server, against the cluster's balancer on 8080, or against a single node of the cluster. It uses the server's own wire types from `commerce-http`'s `api` package, so what it sends and reads can't drift from what the server does.

## What a shopper does

Each shopper is a coroutine that follows a plan, drawn at random before the run, and pauses between steps for about as long as a person would spend on the page. They browse the first page of products, and some search for a word from a product's name, narrow the list by an attribute's value, or read the next page. Then they make a cart and add one to three products that were available when the run started.

From there it goes the way real shops find it does. A quarter leave with things in their cart, which expires later. Some change a quantity or take something out first. A product they added may have been edited by the admin meanwhile, and they acknowledge the change when the cart shows it, as a person reading the notice would. The rest start a checkout. A few cancel it, and a few walk away from it, so it expires 10 minutes later with its stock.

Everyone else pays. Most use `pm_card_visa`. The others pick a failing card at random: one of the four declines, such as `pm_card_chargeDeclinedInsufficientFunds`, which is a 402, or a token the processor doesn't know, which is a 400. The checkout stays active after a decline, so most try another card and some give up. A few click "Pay" twice at once, and a few send it again after it worked, as if the first answer was lost. The shop promises that both of those are one payment, and the script checks that it keeps that promise.

A shopper whose add is refused, which only happens if a product sells out anyway, carries on with the rest of their plan, and one whose checkout is refused leaves. Anything a page would never show, such as a 500 or no answer at all, ends their visit as failed, and the report counts it.

## Runs that can be repeated

Here's the problem with comparing two load tests. If shoppers decide what to do from what the shop tells them, then a shop that answers a little faster or slower sends them down different paths. Say two shoppers want the last mug. Whoever gets there first buys it, and the other's checkout is refused, so they leave, and the requests they'd have made never happen. Over a few thousand shoppers, the conflicts alone differed by half from one run to the next with the same seed, so two runs of the same build weren't doing the same work.

So a run decides everything first. It reads the whole catalog once, and the facets in English and Spanish, and draws every arrival, each a moment in its step, with a plan of everything that shopper will do. Then it adds up how much of each product the plans could have in carts at once, and receives that much stock before the first shopper arrives. Nothing sells out, so no refusal depends on timing. Products sold out on purpose stay sold out, since plans only choose products that were available, and every product ends the run with at least what it started with. The report's first line says how many products it stocked up.

A few requests still depend on the answers. When the admin edits a product that's in a shopper's cart, the shopper acknowledges the change, and only shoppers who read their cart after the edit see it. A double click, or a payment that hasn't finished, gets `CHECKOUT_IN_PROGRESS`, and how many times the shopper asks again depends on how long the payment takes. A request that fails or isn't answered ends that visit early. And the times are fixed only for arrivals: within a visit, each request waits for the one before it. So a slow shop gets the same requests later, and the number shopping at once grows, which is what we want it to show. Two runs with one seed, back to back on a cluster, sent 7,563 and 7,538 requests, with every one of 869 visits ending the same way, and the difference was those retries and one acknowledgement. Their times still differed by twice, which is why comparing settings takes the steps [below](#comparing-settings).

## The admin

An admin works alongside the shoppers. Every 5 seconds they may edit a product, changing its price by up to a tenth or adding "(new)" to its English name. Shoppers who have it in their cart see the change the next time they read it. An edit sends the version the admin read, so one that loses to another change gets a 409, and the admin reads the product again and makes the edit on top of it. All of this puts admin writes on the same products that checkouts are buying, which is a useful load in itself.

## Traffic

Shoppers arrive at random moments, so many a second on average, rather than a fixed number of them taking turns. The difference matters for a stress test. If a fixed number take turns, each waits for its last request before making the next, so a slow shop just gets fewer requests, and the slowness hides itself. Shoppers who arrive at a rate keep arriving however slow the shop gets, so the number shopping at once grows, as it would in a real shop, and the report shows the queue building.

A ramp steps the rate up, holding each one for a while. That's the way to find where the shop stops keeping up. Each step is timed apart from the others, so the summary shows the requests each step made a second, and how long they took, side by side.

The shoppers share one HTTP client, Ktor's on the JDK's own, which opens a connection for each request in flight and keeps it open for the next. That matters more than it sounds. A connection that closes holds its port on the shoppers' side for about half a minute, and a Mac has about 16,000 ports for them. A client that opened a connection for each request, as Ktor's CIO engine does unless it pipelines, ran out at a few hundred requests a second, and every request after that failed with a `BindException` before it left the script. Pipelining would keep connections too, but a fast request would then wait behind a slow one on the same connection, which would change the very times the report measures.

## Reading the report

Every 5 seconds it prints a line about the requests since the last one:

```
   15s  shopping 338  paid 75  requests 231/s  p95 1989ms  slowest POST /checkout/{id}/complete 4268ms  errors 0  backlog 91
```

That's how many shoppers are in the shop, how many have paid so far, the requests a second, how long 95 in 100 of them took at most, the route that was slowest by that measure, the errors, and the backlog of every subscription added up. The backlog is how many events the contexts haven't handled yet, so it shows how far the work after a request, such as counting a sale or selling a paid checkout's stock, falls behind the requests themselves. The script's own requests for the report aren't counted in it.

At the end, it prints how each shopper's visit ended, what the admin edited, and a table of every route, with how many requests it had, how many were errors, how long they took at the 50th, 95th and 99th percentiles and at most, and how many the shop refused with each status. A refusal, such as a 402 for a declined card or a 409 for a checkout that's paying already, is the shop working as it should. Only a 5xx, or no answer within 30 seconds, counts as an error.

Last, it checks that the shop adds up. It waits for the subscriptions to catch up, for up to a minute, and then compares the sales summary with what it was before the run. The sales should have counted exactly as many new orders as the shoppers paid for, and exactly their totals. A shopper whose payment went through counts as paid even if a later request failed, such as sending the payment again, since the money was still taken. If they have, it says "The shop adds up" and exits with 0. If not, it exits with 1. Anything else using the shop during the run, such as a person buying something, would also make the numbers differ.

## What a stress test shows

Here's a heavy run of 2 minutes against the three servers of `./start-cluster.sh` on one laptop, which a moment before had had a light run of 30 seconds to warm up:

```
6002 shoppers in 136s
  paid                   3188   53.1%
  paid after decline      718   12.0%
  ...
route                                           count errors      p50      p95      p99      max
GET /products                                    9339      0     13ms     28ms     39ms     69ms
POST /cart/{id}/items                           11993      0     46ms    106ms    145ms    261ms
POST /checkout/{id}/complete                     5901      0    227ms    504ms    682ms    935ms
```

The shop took between 550 and 780 requests a second, and every request got an answer. Completing a checkout was the slowest route, at half a second at the 95th percentile, and about 110 shoppers were in the shop at once. The subscriptions' backlog grew to about 1,200 events half a minute in, and was down to about 200 by the end. Every one of the 3,906 orders was counted by the sales, so the shop added up. A run straight after the cluster starts is much slower, as #64 in [the plan](../PLAN.md) says, which is why this one followed a warm-up.

The reasons we'd expect a heavy run to find are these *(inferred)*. Completing is the slowest route, since it makes the most saves, and two of them are payment calls. Every save waits until its event has been read back from its topic, as #31 in [the plan](../PLAN.md) says. A popular product's stock changes take turns under the product's lock, as [Concurrency](concurrency.md) explains. One node counts every sale, so the `product-sales` backlog grows on a cluster before the others do.

## Seeing what requests wait on

The report says which route is slow, but not why. A thread dump doesn't help much either. Nearly everything the server does is a coroutine, and a coroutine waiting for a lock, a store or its event to come back from a topic gives up its thread, so under load the threads look idle while hundreds of requests queue.

So the server can say how long each step of a save took, and where its coroutines wait. Send it `kill -5` while the shoppers run, and it writes how long each step took since the last time you sent one, so a `kill -5` just before a run starts it counting from there:

```
kill -5 $(lsof -t -i :8080 -s TCP:LISTEN)
```

It writes to standard output, which is the console for `./start.sh` and `build/cluster` for the cluster, where each node listens on a port from 8081 to 8083. On a cluster each node counts its own saves, so a save sent to another node is timed on both: on the one that sent it, as one step, and on the owner, step by step.

```
Save timings since the last, in ms          count      p50      p95      p99      max
carts          lock                          8812      0.1      410     2900     9800
carts          write to topic                8812      4.1       12       31      140
carts          wait for projection           8812       95     1800     6100    10000
carts          run: wait for its turn       14020       40      180      260      410
carts          run: whole                    2210       35      110      180      330
carts          run: read topic               2210       22       61       90      210
carts          batch: read and apply         2210      5.8       19       44       70
carts          batch: write store            2210      3.9       11       25       60
carts          sent to another node          5874      120     2400     9900    20000
```

The first three are a save's: waiting for its aggregate's lock, writing its event to the topic, and waiting until the store has it. That last wait is made of the rest, which are the projection's. Every save, and every read a handler makes, waits for its turn, since runs take turns, and once one has its turn, the run reads the topic and then applies and writes a batch at a time. A whole run is timed too, so if its parts add up to much less, the time went somewhere they don't cover, such as waiting for a thread. A run goes on in the coroutine of whichever save or read began it, so if that one fails or stops waiting, the run stops with it, and "run: given up" counts how often that happened and how far each got. Reading the topic includes asking Kafka for the end offsets and fetching, which the timings can't tell apart, since only the log knows about Kafka. A percentile is the top of a bucket, so it can be up to a fifth more than the real time, and the max is exact.

Recording a step is a few atomic adds, so the timings are always on. `SaveTimings` in `commerce-messaging` keeps them, and every repository on a node shares one through its `AggregateLog`.

To see where requests wait, rather than how long, start the server with `COMMERCE_DEBUG_PROBES` set too, and each `kill -5` also writes a summary of its coroutines. Coroutines waiting in the same place are counted together, most first, with the application's own frames below the place, so you can see which request is waiting and for what:

```
Coroutines: 0 created, 86 running, 157 suspended
     5 waiting in io.dfox.commerce.infrastructure.messaging.EventSourcedRepository.project(EventSourcedRepository.kt:413)
         from io.dfox.commerce.infrastructure.messaging.EventSourcedRepository.read(EventSourcedRepository.kt:116)
         from io.dfox.commerce.service.sales.cart.CartService.findCart-MsmnpiU(CartService.kt:105)
         from io.dfox.commerce.http.ShopRoutingKt$shopRoutes$2.invokeSuspend(ShopRouting.kt:65)
```

The biggest group is usually Ktor's connections waiting for their next request, with no frames of ours, and the subscriptions and periodic jobs waiting for work. Those are idle. What matters is a group under a route that grows as the rate goes up. A coroutine counted as running is ready to go but may be queued for a thread, so a lot of them means the server is short of CPU.

Keeping track of every coroutine slows each one down a little, so the probes are off unless the variable is set, and a run with them on isn't one to compare times with. `CoroutineDump` in `commerce-app` installs them as the server starts, and the JVM warns that an agent was loaded while it ran, which is expected.

## Comparing settings

Say you've changed how a save waits for its event and want to know if checkouts got faster. Run the shoppers against the old build, then the new one, and the second run might well be quicker. But it would also follow a cluster that the first had warmed up, on a laptop that the first had warmed up in the other sense, and two runs of the same build have differed by twice. So a comparison needs to start every run the same way, and run each setting more than once.

`./bench.sh` does that. A setting is a name, a git ref, and any JVM options for its servers:

```
./bench.sh before=HEAD~1 after=HEAD
./bench.sh gc2=HEAD 'gc8=HEAD -XX:ParallelGCThreads=8 -XX:ConcGCThreads=2'
./bench.sh --rounds 3 before=HEAD~1 after=. -- --profile heavy --duration 2m --seed 2
```

Each ref is built once, in a git worktree of its own under `build/bench/worktrees`, so you can compare commits without checking them out, and `.` builds the checkout as it is, uncommitted changes and all. Options for the nodes come after the server's own, so the JVM takes them over its defaults. Then every run resets Kafka, Redis and OpenSearch as `./reset.sh` does, starts the cluster with `./start-cluster.sh`, and waits 45 seconds after it answers, since a cluster that has just started is slow while it seeds (#64). It warms the servers up with a short run that isn't counted, sends `kill -5` so the save timings start from nothing, runs the shoppers with a fixed seed, sends `kill -5` again and stops the cluster. Anything after `--` goes to the shoppers for the run that counts, which is a heavy run of 2 minutes with seed 2 unless you say otherwise, and `--warmup` gives the warm-up's options.

The settings take turns, and every other round goes the other way round, so a machine that drifts, such as one getting hotter over half an hour, doesn't always favour the same setting. A difference is only worth believing if every round agrees on it. That's what the table at the end is for, with a row for each run. Here's the second command above, on 2026-11-15, comparing the two GC threads that `./start-cluster.sh` gives each server with eight:

```
round setting      requests errors    p50    p95 start-p50  done-p50  done-p95  backlog  cores busy% therm
1     gc2             51651      0     13    103        62        94       158       22   2.38    87    ok
1     gc8             51642      0     13    101        61        94       150       24   2.40    86    ok
2     gc8             51649      0     13    104        63        97       153       26   2.47    87    ok
2     gc2             51649      0     13    102        62        94       157       22   2.38    87    ok
```

Each setting's two runs are within about 3% of each other on every column, and the two settings are too, with neither ahead in both rounds. So the GC threads make no difference at this load, which makes sense now that garbage collection takes a fraction of a percent of a run. Before runs started this way, the same build's p95 differed by twice from one run to the next, so a result like this one couldn't be told from noise.

Times are in milliseconds. `start` and `done` are starting and completing a checkout, which make the most saves. `backlog` is the largest the subscriptions reached, `cores` the three servers' CPU averaged over the run, `busy%` the whole machine's, Docker's VM included, and `therm` says whether macOS recorded a thermal or performance warning from `pmset -g therm` before or after the run. A row that ends "doesn't add up" had a report that didn't (#63). Everything behind the table is in `build/bench/<time>`, a folder for each run with the shoppers' report, the warm-up's, each node's save timings and the machine's CPU every 5 seconds.

It runs a cluster of its own, so ports 8080 to 8083 have to be free, and it deletes the shop's data on every run. A benchmark of four runs takes about 25 minutes.

## Tests

`SettingsTest`, `StatsTest` and `PlanTest` in `commerce-shoppers` check the options, the percentiles and that a seed draws the same plans, and `SaveTimingsTest` in `commerce-messaging` the save timings' buckets. `CoroutineDumpTest` in `commerce-app` checks that coroutines waiting in the same place are counted together. `ShoppersTest` in `commerce-app` runs the shoppers against the whole application in Ktor's test host, at 30 a second for 2 seconds, and checks that no visit failed, that some cards were declined, that stocking up left no shopper refused for stock, that the admin edited products, that a ramp reports each step, and that the shop adds up. It's in `commerce-app` because that's where `Dependencies` is.

[Build and test](build-and-test.md) has more on how the tests are laid out.
