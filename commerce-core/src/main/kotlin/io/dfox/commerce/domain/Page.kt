package io.dfox.commerce.domain

/**
 * Part of a long list, in the list's order. [next] is where the following page starts, as the
 * last item's place in that order, or null if this is the last page. A place, unlike a count of
 * items to skip, still points to the same spot after items are added before it.
 */
data class Page<T, C>(val items: List<T>, val next: C?) {

    fun <R> map(transform: (T) -> R): Page<R, C> = Page(items.map(transform), next)

    companion object {
        /** How many items a page holds when the caller has no reason to choose */
        const val SIZE = 50

        /**
         * The first [size] of [items], which are already in order, with [placeOf] the last one as
         * [next] if there are more. Only one more than [size] is read, to find out.
         */
        fun <T, C> of(items: Sequence<T>, size: Int, placeOf: (T) -> C): Page<T, C> {
            if (size < 1) {
                throw IllegalArgumentException("A page must hold at least one item, not $size")
            }
            val read = items.take(size + 1).toList()
            return if (read.size > size) {
                Page(read.take(size), placeOf(read[size - 1]))
            }
            else {
                Page(read, null)
            }
        }
    }
}
