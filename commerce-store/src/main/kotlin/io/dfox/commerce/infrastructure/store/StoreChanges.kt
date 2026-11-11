package io.dfox.commerce.infrastructure.store

/**
 * Changes that a [Store] makes together, in the order they were added. Each one returns the
 * changes, so that they can be chained.
 */
class StoreChanges {

    sealed interface Change {
        data class Put<V : Any>(val spec: ValueSpec<V>, val key: String, val value: V) : Change
        data class Delete(val spec: ValueSpec<*>, val key: String) : Change
        data class Index(val index: String, val member: String) : Change
        data class Unindex(val index: String, val member: String) : Change

        /** [log] has been applied up to [position] in [stream] */
        data class Position(val log: String, val stream: String, val position: String) : Change

        /**
         * The write is from the owner of [log]'s [stream] that claimed it with [epoch], so the
         * store refuses all of it if a later owner has claimed it since
         */
        data class Fence(val log: String, val stream: String, val epoch: Long) : Change
    }

    private val added = mutableListOf<Change>()

    val changes: List<Change>
        get() = added.toList()

    @IgnorableReturnValue
    fun <V : Any> put(spec: ValueSpec<V>, key: String, value: V): StoreChanges = add(Change.Put(spec, key, value))

    @IgnorableReturnValue
    fun delete(spec: ValueSpec<*>, key: String): StoreChanges = add(Change.Delete(spec, key))

    @IgnorableReturnValue
    fun index(index: String, member: String): StoreChanges = add(Change.Index(index, member))

    @IgnorableReturnValue
    fun unindex(index: String, member: String): StoreChanges = add(Change.Unindex(index, member))

    @IgnorableReturnValue
    fun position(log: String, stream: String, position: String): StoreChanges = add(Change.Position(log, stream, position))

    @IgnorableReturnValue
    fun fence(log: String, stream: String, epoch: Long): StoreChanges = add(Change.Fence(log, stream, epoch))

    @IgnorableReturnValue
    private fun add(change: Change): StoreChanges {
        added.add(change)
        return this
    }
}
