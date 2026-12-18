package dev.tesserakt.concurrent

import dev.tesserakt.util.SimpleList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.time.Duration

/**
 * An append-only [SimpleList] backed by a single array that is safe to [add] to and [get] from concurrently.
 *
 * When the array is full, it is replaced with a larger copy. A thread suspended during [add] may still write into the
 *  old array after this happens, so every writer re-checks which array is current after its write, and writes again
 *  if it changed. For this to be correct, the resizing thread must:
 *  1. **publish** the new (empty) array first, and
 *  2. only **then** copy the old array's elements over.
 *
 * Every writer either completed its write to the old array before the new one was published, in which case the copy
 *  picks it up, or it sees the new array on its re-check and writes there as well. Copying *before* publishing would
 *  allow a writer to fill a slot just after the copy read it, while still observing the old array, losing the element.
 *
 * Until a copy completes, [get] falls back to the previous array for slots that have not been copied yet.
 *
 * Both [get] and [add] may have to wait on another thread, for at most [waitTimeout] each, after which they throw an
 *  [IllegalStateException] instead of waiting forever:
 *  * [get] waits for an index that was claimed by an in-progress [add]. This only times out if that [add] failed after
 *    claiming its index (e.g. through an [OutOfMemoryError]), or if its thread was suspended for longer than
 *    [waitTimeout].
 *  * [add] waits when its index lies beyond the current array, until the thread responsible for growing the array has
 *    done so. This only times out if growing failed (e.g. through an [OutOfMemoryError] allocating the new array),
 *    after which every subsequent [add] fails as well, or if that thread was suspended for longer than [waitTimeout].
 *
 * [clear] is not safe to call while other threads are calling [add].
 */
class CopyOnGrowConcurrentList<T>(
    private val initialCapacity: Int = 10,
    /** How long [get] and [add] wait on another thread, see the class documentation. */
    private val waitTimeout: Duration = DEFAULT_WAIT_TIMEOUT,
): SimpleList<T> {

    private object NullElement

    private class Buffer(
        val elements: AtomicReferenceArray<Any?>,
        /** The buffer that is still being copied into this one, or `null` once the copy has completed. */
        @Volatile
        var previous: Buffer?,
    )

    private val _size = AtomicInteger(0)

    override val size: Int get() = _size.get()

    @Volatile
    private var buffer = Buffer(AtomicReferenceArray(initialCapacity.coerceAtLeast(0)), previous = null)

    /**
     * Adds [element] to the back of this list, returning its index. If this requires the list to grow, and another
     *  thread is responsible for growing it, this waits for that to happen, for at most [waitTimeout].
     *
     * @throws IllegalStateException if the list did not grow to fit the new element after waiting for [waitTimeout]
     */
    override fun add(element: T): Int {
        val index = _size.getAndIncrement()
        if (index < 0) {
            throw IllegalStateException("CopyOnGrowConcurrentList capacity exceeded")
        }
        val value = element ?: NullElement
        var target = bufferForIndex(index)
        while (true) {
            target.elements.set(index, value)
            val current = buffer
            if (current === target) {
                return index
            }
            // a resize was published since we obtained `target`; it may have copied our slot before we wrote it
            target = current
        }
    }

    /**
     * Returns the element at [index]. If the [add] that claimed [index] is still in progress, this waits for it to
     *  complete, for at most [waitTimeout].
     *
     * @throws IndexOutOfBoundsException if [index] is not in `0 ..< size`
     * @throws IllegalStateException if the element at [index] has not been written after waiting for [waitTimeout]
     */
    override operator fun get(index: Int): T {
        var wait: SpinWait? = null
        while (true) {
            // re-checked every attempt, so a concurrent `clear` can't leave us waiting on an element that never arrives
            if (index < 0 || index >= _size.get()) {
                throw IndexOutOfBoundsException("Index $index out of bounds for size $size")
            }
            var current: Buffer? = buffer
            while (current != null) {
                // reading `previous` before the slot: if it is `null`, the copy is complete and visible to the read
                //  below
                val previous = current.previous
                if (index < current.elements.length()) {
                    val element = current.elements.get(index)
                    if (element != null) {
                        @Suppress("UNCHECKED_CAST")
                        return (if (element === NullElement) null else element) as T
                    }
                }
                current = previous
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
        buffer = Buffer(AtomicReferenceArray(initialCapacity.coerceAtLeast(0)), previous = null)
        // an `add` that was in progress may have incremented the size in between; its element is discarded
        _size.set(0)
    }

    /**
     * Returns a buffer that can hold [index]. The thread that claimed the index equal to the current buffer's length
     *  is the (only) thread that grows it; other threads past the end wait for that to happen.
     */
    private fun bufferForIndex(index: Int): Buffer {
        var current = buffer
        if (current.elements.length() < index) {
            val wait = SpinWait(waitTimeout)
            while (current.elements.length() < index) {
                if (!wait.await()) {
                    throw failedGrowthException(index, waitTimeout)
                }
                current = buffer
            }
        }
        return if (current.elements.length() == index) grow(current, index) else current
    }

    private fun grow(current: Buffer, index: Int): Buffer {
        // the previous resize has to finish copying first, otherwise we could copy its not-yet-copied (empty) slots
        if (current.previous != null) {
            val wait = SpinWait(waitTimeout)
            while (current.previous != null) {
                if (!wait.await()) {
                    throw failedGrowthException(index, waitTimeout)
                }
            }
        }
        val oldElements = current.elements
        val oldSize = oldElements.length()
        val newSize = (oldSize.toLong() + (oldSize shr 1).coerceAtMost(MAX_GROWTH) + 1)
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val new = Buffer(AtomicReferenceArray(newSize), previous = current)
        // publishing first, see the class documentation
        buffer = new
        (0 ..< oldSize).forEach { i ->
            val element = oldElements.get(i)
            // writers that saw the new buffer already wrote the same element here; never overwrite with `null`
            if (element != null) {
                new.elements.lazySet(i, element)
            }
        }
        // the volatile write makes the copied elements visible to readers observing `previous == null`
        new.previous = null
        return new
    }

    private companion object {
        // limiting the growth rate, as we otherwise grow exponentially at rates that reach OOM quite quickly
        const val MAX_GROWTH = 20_000
    }

}
