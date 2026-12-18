package dev.tesserakt.concurrent

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The default time the concurrent lists wait on another thread: [SegmentedConcurrentList.get] and
 *  [CopyOnGrowConcurrentList.get] for an in-progress `add`, and [CopyOnGrowConcurrentList.add] for the list to grow.
 *  Under normal circumstances, either completes in well under a millisecond; this is only exceeded if the other
 *  thread is suspended for a very long time (e.g. a heavily overloaded system), or if its operation failed.
 */
internal val DEFAULT_WAIT_TIMEOUT: Duration = 10.seconds

/**
 * Raised by a concurrent list's `get` when the element at [index] has not been written in time.
 */
internal fun incompleteAddException(index: Int, timeout: Duration) = IllegalStateException(
    "The element at index $index has not been written within $timeout of waiting. Its index was claimed by an `add` " +
    "that either failed after claiming it (e.g. due to an OutOfMemoryError while growing the list, or because the " +
    "list's capacity was exceeded), leaving the index permanently empty, or its thread has been suspended for " +
    "longer than this timeout."
)

/**
 * Raised by [CopyOnGrowConcurrentList.add] when the list has not grown to fit [index] in time.
 */
internal fun failedGrowthException(index: Int, timeout: Duration) = IllegalStateException(
    "The list has not grown to fit index $index within $timeout of waiting. Growing the list is the responsibility " +
    "of the `add` that claimed the first index beyond its current capacity; that `add` either failed (e.g. due to " +
    "an OutOfMemoryError while allocating the larger array), in which case all subsequent additions fail as well, " +
    "or its thread has been suspended for longer than this timeout."
)
