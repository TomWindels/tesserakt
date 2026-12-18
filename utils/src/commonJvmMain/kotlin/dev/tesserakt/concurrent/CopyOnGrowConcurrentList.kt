package dev.tesserakt.concurrent

import dev.tesserakt.util.SimpleList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray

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
 * [clear] is not safe to call while other threads are calling [add].
 */
class CopyOnGrowConcurrentList<T>(
    private val initialCapacity: Int = 10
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

    override operator fun get(index: Int): T {
        if (index < 0 || index >= _size.get()) {
            throw IndexOutOfBoundsException("Index $index out of bounds for size $size")
        }
        var current: Buffer? = buffer
        while (current != null) {
            // reading `previous` before the slot: if it is `null`, the copy is complete and visible to the read below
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
        throw IndexOutOfBoundsException("Element at index $index is still being added")
    }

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
        while (current.elements.length() < index) {
            spinLoopHint()
            current = buffer
        }
        return if (current.elements.length() == index) grow(current) else current
    }

    private fun grow(current: Buffer): Buffer {
        // the previous resize has to finish copying first, otherwise we could copy its not-yet-copied (empty) slots
        while (current.previous != null) {
            spinLoopHint()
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
