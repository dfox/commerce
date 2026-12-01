# Module commerce-messaging

The broker-neutral messaging port, `EventLog` and `EventConsumer`, and what runs on it whatever the broker: `Topics`, the subscriptions and their dead letters, and `TopicServiceLog`, which writes the services' reports to the operations topic. Its test fixtures hold `EventLogContract`, which every log must pass.

# Package io.dfox.commerce.infrastructure

`keepRunning`, the loop that keeps background work going when a step throws.

# Package io.dfox.commerce.infrastructure.messaging

The `EventLog` port and everything that runs on it whatever the broker. A log's positions are opaque `LogPosition`s that only it reads, a consumer says what happened to each record with `acknowledge` and `retryLater`, and the log owns how to retry and when to set a record aside as a dead letter.
