# Module commerce-avro

How events and stored state are written as Avro, which the log on Kafka and Kafka Streams' state topics share. The classes are generated from the IDL in `src/main/avro`, and `AvroCodec` reads a record written with any schema in each record's history, which `./gradlew :commerce-avro:recordSchemas` adds to.

# Package io.dfox.commerce.infrastructure.avro

An `AvroMapping` for each family of events and a `StoredMapping` for each kind of stored state, which write a record of the value's own type and read it back as the domain checks input. `AvroCodec` writes and reads the bytes, and `RemoteAvro` writes what one node sends the node that owns an entity.
