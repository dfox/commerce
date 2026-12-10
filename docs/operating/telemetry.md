# Telemetry

[← README](../../README.md)

The shoppers' report tells you how the shop looks from outside: which route was slow, and how many requests failed. It can't tell you why. When completing a checkout takes 170 milliseconds, is that a dozen saves of 15 each, or two slow payment calls and some quick saves? Is the sales report keeping up, or falling further behind every second? Each server knows, so each one publishes metrics, Prometheus collects them, and Grafana shows them on a dashboard as they happen.

## Running it

Start either script with `--telemetry`:

```
./start.sh --telemetry
./start-cluster.sh --telemetry
```

As well as the usual servers, that starts Prometheus on http://localhost:9090 and Grafana on http://localhost:3000, both from `compose.yaml` under the `telemetry` profile. Without the option, neither starts, so a plain `./start.sh` is as light as ever. Grafana opens on the Commerce dashboard, with no login, since only this machine reaches it.

Prometheus keeps what it collects in a volume, for 15 days, so the dashboard still has its history after a restart. `./reset.sh` deletes it along with the topics, since a history of a shop that's been cleared would only confuse. When the cluster stops, Prometheus and Grafana keep running, so you can look back over what just happened.

## Where the metrics come from

Micrometer sits between the code and Prometheus. `main` makes one registry for the node, and hands it to each part that has something to measure, the same way it hands out everything else. Most of what we want is measured for us. The rest is a timer or a gauge where the work happens.

| What | Metric | Recorded by |
|---|---|---|
| Each request, by route template, method and status | `ktor_http_server_requests_seconds` | Ktor's `MicrometerMetrics` plugin |
| A save, by aggregate and reply, from sending its command until this node's copy shows it | `commerce_saves_seconds` | `StreamsAggregates` |
| A call to the payment processor, by call and answer | `commerce_payment_calls_seconds` | `StreamsAggregates` |
| Dead letters waiting, across every subscription | `commerce_dead_letters_waiting` | `StreamsAggregates` |
| Each periodic job's runs, by job and outcome | `commerce_jobs_seconds` | `PeriodicJob` |
| Kafka Streams' commits, processing and fetch lag, for the aggregates and the sales report | `kafka_stream_*`, `kafka_consumer_*` | Micrometer's `KafkaStreamsMetrics` |
| Each subscription's, and the logger's, backlog in each partition, labelled with its group as `client` and its `topic`, since the logger's group reads every topic | `commerce_consumer_backlog` | Each consumer, after each poll |
| Each consumer's fetches and rebalances | `kafka_consumer_*` | Micrometer's `KafkaClientMetrics` |
| The JVM's heap, garbage collection, threads and CPU | `jvm_*`, `process_*` | The plugin's own binders |

The timers publish buckets, as well as a count and a sum. A percentile can't be averaged, so a node that worked out its own p95 would leave us no way to get the cluster's. With buckets, Prometheus adds the nodes' together and works out any percentile from those.

Kafka reports a consumer's lag as the records it hasn't fetched yet. A poll fetches more than it hands over, though, so a subscription with a hundred records fetched and waiting to be handled would show a lag of none. So each consumer works out its own backlog after every poll, without asking the broker: what it hasn't fetched, as the last fetch said, and what it has fetched but not yet had acknowledged. Each node reports only the partitions it has, so adding up every node's gives the whole group's.

Kafka Streams fetches ahead in the same way, and keeps what it fetches until it's processed, so its lag on the dashboard is only what's left to fetch. For the sales report that leaves out up to a thousand records a partition that it has fetched but not yet counted, so its figure is lower than how far behind it really is ([#78 in the plan](../../PLAN.md#78-the-sales-reports-lag-leaves-out-what-streams-has-buffered)).

A save's time runs until this node's copy shows the change, rather than until the reply comes. That's what a request waits for, as [Kafka Streams](../infrastructure/kafka-streams.md#how-a-save-works) explains, so it's the figure to compare with a route's time.

## The metrics port

Each node serves its metrics at `/metrics` on a port of its own, beside the shop's: 9080 for a server on 8080, and 9081 to 9083 for the cluster's three. `COMMERCE_METRICS_PORT` sets another. The balancer only forwards the shop's port, so shoppers never see the metrics, and it needn't know to refuse them. Prometheus scrapes each node's port directly, every 5 seconds, and labels each one with its shop's port, as `node`. It looks for all four, so whichever isn't running shows as down, and the dashboard reads the rest.

## Labels stay few

Every distinct combination of labels is a series of its own, kept for 15 days. A route's template, such as `/checkout/{id}/complete`, is one series, while its paths would be one for every checkout ever made. So a label is a route template, an aggregate, a reply, a client or a partition, and never an ID.

Kafka's clients label their metrics with a client ID that changes every time a node starts, which a dashboard can't group by. So each one also has a `client` label that names what it is: `aggregates` for the saves' Kafka Streams, `sales-report` for the sales report's, and a consumer group's name, such as `inventory-from-sales` or `logger`, for the rest. Every Kafka client has it for a second reason. Prometheus refuses a metric whose labels differ from another of the same name, and Micrometer then drops it without a word. Before the subscriptions' consumers had the label, their lag simply wasn't there.

## Keeping the dashboard honest

The dashboard is a file, `telemetry/grafana/dashboards/commerce.json`, which Grafana loads as it starts, and it's changed by editing the file rather than in Grafana. Its queries name metrics, and so does `bench.sh`. A metric that's renamed, or that stops being recorded, would leave a panel empty without anyone noticing. So `MetricsTest` starts a node as `main` does, buys something through it, reads `/metrics`, and fails if any metric that the dashboard or `bench.sh` names isn't there.

The domain and services don't measure anything. They say what happened through events and the service log, and the time things take is measured around them, in infrastructure and `commerce-app`. Micrometer isn't a dependency of `commerce-core`, and `SourceRulesTest` checks that it stays that way.

## In a benchmark

`./bench.sh` starts its cluster with `--telemetry`, and after each run asks Prometheus what the servers saw over that run's window. A few figures go in its table, beside the shoppers' own, and the rest in a file beside each run's report. [Shoppers](shoppers.md#comparing-settings) explains the columns. The next document, [Build and test](build-and-test.md), covers the tests, `MetricsTest` among them.
