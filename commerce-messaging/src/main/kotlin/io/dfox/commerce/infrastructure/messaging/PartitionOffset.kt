package io.dfox.commerce.infrastructure.messaging

/** A record's partition, and its offset in that partition, as Kafka has */
data class PartitionOffset(val partition: Int, val offset: Long) : LogPosition {
    override val stream: String
        get() = streamOf(partition)

    override fun encoded(): String = "$partition@$offset"

    override fun reaches(other: LogPosition): Boolean =
        other is PartitionOffset && other.partition == partition && offset >= other.offset

    override fun toString() = "p$partition@$offset"

    companion object {
        private val ENCODED = Regex("(\\d+)@(\\d+)")

        /** The stream that [partition] is, such as "p7" */
        fun streamOf(partition: Int): String = "p$partition"

        /**
         * The position that [encoded] names, as [encoded] wrote it
         *
         * @throws IllegalArgumentException if it isn't one, which indicates a bug
         */
        fun parse(encoded: String): PartitionOffset {
            val (partition, offset) = ENCODED.matchEntire(encoded)?.destructured
                ?: throw IllegalArgumentException("Not a partition and offset: $encoded")
            return PartitionOffset(partition.toInt(), offset.toLong())
        }
    }
}
