# Module commerce-kafka

The event logs on Kafka, and everything saved or counted on Kafka Streams. `KafkaTopics` opens a `KafkaEventLog` for each topic. `StreamsAggregates` saves every aggregate as commands on Kafka Streams, with a `StreamsXRepository` for each, such as `StreamsCartRepository`, and `StreamsPaymentProcessor`, which answers the fake payment processor's calls the same way. `StreamsProductSalesReport` counts the sales. Its test fixtures hold `TestLogs`, which gives a test its own topics and the aggregates' topology, and `KafkaTestServer`.

# Package io.dfox.commerce.infrastructure.messaging.kafka

The log on Kafka, `KafkaEventLog`, which `KafkaTopics` opens for each topic, and the aggregates on Kafka Streams. Each aggregate is an `AggregateSpec`, or a `CommandSpec` where the task runs the command itself, and `StreamsAggregates` runs every one in `AggregatesTopology`. A check that spans aggregates is made by the one task that owns their shared partition, and every node reads each state topic, keyed as `StateKeys` says, into a copy of its own. `StreamsProductSalesReport` runs the sales report.

# Package io.dfox.commerce.infrastructure.messaging.kafka.catalog.attribute

How attributes are saved, and their repository.

# Package io.dfox.commerce.infrastructure.messaging.kafka.catalog.family

How product families are saved, and their repository.

# Package io.dfox.commerce.infrastructure.messaging.kafka.catalog.product

How products are saved, each SKU unique, and their repository.

# Package io.dfox.commerce.infrastructure.messaging.kafka.catalog.showcase

How showcases are saved, each name unique, and their repository.

# Package io.dfox.commerce.infrastructure.messaging.kafka.inventory

How reservations and finished restocks are saved, and the repositories for them and for each product's stock.

# Package io.dfox.commerce.infrastructure.messaging.kafka.payments

The fake payment processor's calls on Kafka Streams, and how refunds' outcomes are saved.

# Package io.dfox.commerce.infrastructure.messaging.kafka.reporting

The sales report's topology, which counts sales, and how the report is keyed and read.

# Package io.dfox.commerce.infrastructure.messaging.kafka.sales.cart

How carts are saved, and their repository.

# Package io.dfox.commerce.infrastructure.messaging.kafka.sales.shopper

How shoppers are saved, and their repository.

# Package io.dfox.commerce.infrastructure.messaging.kafka.sales.checkout

How checkouts are saved, and their repository.

# Package io.dfox.commerce.infrastructure.messaging.kafka.sales.order

How orders are saved, and their repository.
