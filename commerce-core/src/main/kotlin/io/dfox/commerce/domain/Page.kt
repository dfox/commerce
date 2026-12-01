package io.dfox.commerce.domain

/**
 * Part of a long list, in the list's order. A page starts after a place in the list rather than
 * after a count of items, since a place still points to the same spot after items are added before
 * it.
 *
 * @property items the page's items, in order
 * @property next where the following page starts, as the last item's place, or null if this is the
 * last page
 */
data class Page<T, C>(val items: List<T>, val next: C?) {

    /**
     * Changes each item, keeping the page's place.
     *
     * @param transform makes the new item from each one
     * @return a page of the new items, with the same [next]
     */
    fun <R> map(transform: (T) -> R): Page<R, C> = Page(items.map(transform), next)

    /** Makes pages, and says how big one is by default */
    companion object {
        /** How many items a page holds when the caller has no reason to choose */
        const val SIZE = 50

        /**
         * Makes a page from the start of a list. Only one more than [size] is read, to find out
         * whether there are more.
         *
         * @param items the list, already in order, from where the page starts
         * @param size the most items the page holds
         * @param placeOf finds an item's place in the list
         * @return the first [size] of [items], with the last one's place as [Page.next] if there
         * are more
         * @throws IllegalArgumentException if [size] is less than one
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
