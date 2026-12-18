package dev.tesserakt.concurrent

import dev.tesserakt.util.SimpleList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.time.Duration

/**
 * An append-only [SimpleList] that is safe to [add] to and [get] from concurrently, without any locking.
 *
 * Elements are stored in segments that double in size: segment `s` holds `base * 2^s` elements. Segments are never
 *  copied or replaced, so every index maps to a single fixed storage location for the lifetime of the list (until
 *  [clear]). This means a thread that is suspended in the middle of an [add] can never write its element into storage
 *  that has since been superseded.
 *
 * [clear] is not safe to call while other threads are calling [add].
 */
class SegmentedConcurrentList<T>(
    initialCapacity: Int = 16,
    /** How long [get] waits for an in-progress [add] to complete, see the class documentation. */
    private val waitTimeout: Duration = DEFAULT_WAIT_TIMEOUT,
): SimpleList<T> {

    private object NullElement

    /** Size of the first segment; always a power of two. */
    private val base = initialCapacity
        .coerceIn(MIN_BASE, MAX_BASE)
        .let { requested ->
            val highest = requested.takeHighestOneBit()
            if (highest == requested) {
                requested
            } else {
                highest shl 1
            }
        }

    private val baseShift = base.countTrailingZeroBits()

    /** The largest index that can be stored: `index + base` must not overflow. */
    private val maxIndex = Int.MAX_VALUE - base

    private val _size = AtomicInteger(0)

    override val size: Int get() = _size.get()

    @Volatile
    private var table = createTable()

    override fun add(element: T): Int {
        val index = _size.getAndIncrement()
        if (index < 0 || index > maxIndex) {
            throw IllegalStateException("SegmentedConcurrentList capacity exceeded")
        }
        val table = table
        val pos = index + base
        val segmentSize = pos.takeHighestOneBit()
        val segmentIndex = segmentSize.countTrailingZeroBits() - baseShift
        val offset = pos - segmentSize
        segment(table, segmentIndex).set(offset, element ?: NullElement)
        // halfway through a segment, we make sure the next one exists, so threads crossing the boundary rarely race
        //  to allocate it (which would result in large, discarded allocations)
        if (offset == segmentSize ushr 1 && segmentIndex + 1 < table.length()) {
            segment(table, segmentIndex + 1)
        }
        return index
    }

    /**
     * Returns the element at [index]. If the [add] that claimed [index] is still in progress, this waits for it to
     *  complete, for at most [waitTimeout].
     *
     * @throws IndexOutOfBoundsException if [index] is not in `0 ..< size`
     * @throws IllegalStateException if the element at [index] has not been written after waiting for [waitTimeout]
     */
    override operator fun get(index: Int): T {
        val pos = index + base
        val segmentSize = pos.takeHighestOneBit()
        val segmentIndex = segmentSize.countTrailingZeroBits() - baseShift
        val offset = pos - segmentSize
        var wait: SpinWait? = null
        while (true) {
            // re-checked every attempt, so a concurrent `clear` can't leave us waiting on an element that never arrives
            if (index < 0 || index >= _size.get()) {
                throw IndexOutOfBoundsException("Index $index out of bounds for size $size")
            }
            val element = table.get(segmentIndex)?.get(offset)
            if (element != null) {
                @Suppress("UNCHECKED_CAST")
                return (if (element === NullElement) null else element) as T
            }
            // the `add` for this index is still in progress
            val w = wait ?: SpinWait(waitTimeout).also { wait = it }
            if (!w.await()) {
                throw incompleteAddException(index, waitTimeout)
            }
        }
    }

    /**
     * Claims the next index without ever writing an element to it, mimicking an [add] that failed after claiming its
     *  index. Only meant for testing.
     */
    internal fun claimIndexWithoutWriting(): Int = _size.getAndIncrement()

    override fun clear() {
        _size.set(0)
        table = createTable()
        // an `add` that was in progress may have incremented the size in between; its element is discarded
        _size.set(0)
    }

    private fun createTable(): AtomicReferenceArray<AtomicReferenceArray<Any?>?> {
        // pos = index + base is at most Int.MAX_VALUE, so its highest bit is at most bit 30
        val table = AtomicReferenceArray<AtomicReferenceArray<Any?>?>(31 - baseShift)
        table.set(0, AtomicReferenceArray(base))
        return table
    }

    private fun segment(table: AtomicReferenceArray<AtomicReferenceArray<Any?>?>, s: Int): AtomicReferenceArray<Any?> {
        table.get(s)?.let { return it }
        val created = AtomicReferenceArray<Any?>(base shl s)
        return if (table.compareAndSet(s, null, created)) created else table.get(s)!!
    }

    private companion object {
        const val MIN_BASE = 8
        const val MAX_BASE = 1 shl 20
    }

}
