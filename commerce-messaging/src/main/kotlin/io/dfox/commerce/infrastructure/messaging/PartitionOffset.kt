package io.dfox.commerce.infrastructure.messaging

/**
 * A record's place in a log split into partitions, as Kafka has.
 *
 * @property partition the partition it's in
 * @property offset where it is in that partition
 */
data class PartitionOffset(val partition: Int, val offset: Long) : LogPosition {
    override val stream: String
        get() = streamOf(partition)

    override fun encoded(): String = "$partition@$offset"

    /** The partition and offset with leading zeros to their longest, so that text sorts as numbers do */
    override fun ordered(): String = "%010d@%019d".format(partition, offset)

    override fun reaches(other: LogPosition): Boolean =
        other is PartitionOffset && other.partition == partition && offset >= other.offset

    /**
     * Writes the position for people to read, such as in logs.
     *
     * @return the partition and offset, such as "p7@42"
     */
    override fun toString() = "p$partition@$offset"

    /** Names streams and reads positions back from text */
    companion object {
        private val ENCODED = Regex("(\\d+)@(\\d+)")

        /**
         * Names a partition as a stream.
         *
         * @param partition the partition
         * @return the stream it is, such as "p7"
         */
        fun streamOf(partition: Int): String = "p$partition"

        /**
         * Reads a position that [encoded] wrote.
         *
         * @param encoded the position as text
         * @return the position it names
         * @throws IllegalArgumentException if it isn't one, which indicates a bug
         */
        fun parse(encoded: String): PartitionOffset {
            val (partition, offset) = ENCODED.matchEntire(encoded)?.destructured
                ?: throw IllegalArgumentException("Not a partition and offset: $encoded")
            return PartitionOffset(partition.toInt(), offset.toLong())
        }
    }
}
