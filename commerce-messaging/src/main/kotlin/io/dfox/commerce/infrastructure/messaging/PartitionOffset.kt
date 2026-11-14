package io.dfox.commerce.infrastructure.messaging

/**
 * A record's partition, and its offset in that partition, as Kafka has, with the [epoch] in force
 * there, which a reader starting after it begins from. See [StreamEpoch].
 */
data class PartitionOffset(val partition: Int, val offset: Long, val epoch: Long = EventLog.UNFENCED) : LogPosition {
    override val stream: String
        get() = streamOf(partition)

    // Positions kept before epochs were written have none, which reads back as unfenced
    override fun encoded(): String = if (epoch == EventLog.UNFENCED) "$partition@$offset" else "$partition@$offset/$epoch"

    override fun reaches(other: LogPosition): Boolean =
        other is PartitionOffset && other.partition == partition && offset >= other.offset

    override fun toString() = "p$partition@$offset"

    companion object {
        private val ENCODED = Regex("(\\d+)@(\\d+)(?:/(\\d+))?")

        /** The stream that [partition] is, such as "p7" */
        fun streamOf(partition: Int): String = "p$partition"

        /**
         * The position that [encoded] names, as [encoded] wrote it
         *
         * @throws IllegalArgumentException if it isn't one, which indicates a bug
         */
        fun parse(encoded: String): PartitionOffset {
            val (partition, offset, epoch) = ENCODED.matchEntire(encoded)?.destructured
                ?: throw IllegalArgumentException("Not a partition and offset: $encoded")
            return PartitionOffset(partition.toInt(), offset.toLong(), epoch.toLongOrNull() ?: EventLog.UNFENCED)
        }
    }
}
