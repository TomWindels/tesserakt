
import dev.tesserakt.concurrent.CopyOnGrowConcurrentList
import dev.tesserakt.concurrent.SegmentedConcurrentList
import dev.tesserakt.util.SimpleList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Shared test suite for the concurrent [SimpleList] implementations
 */
abstract class ConcurrentSimpleListTest {

    abstract fun <T> create(initialCapacity: Int, waitTimeout: Duration = 10.seconds): SimpleList<T>

    /**
     * Claims the next index of [list] without writing to it, mimicking an `add` that failed after claiming its index
     */
    abstract fun claimIndexWithoutWriting(list: SimpleList<*>): Int

    @Test
    fun sequential() {
        listOf(0, 1, 10, 1_000).forEach { initialCapacity ->
            val list = create<Int>(initialCapacity)
            repeat(100_000) {
                // we expect the index to match the value we inserted in this specific sequence
                assertEquals(it, list.add(it))
            }
            assertEquals(100_000, list.size)
            repeat(100_000) {
                assertEquals(it, list[it])
            }
        }
    }

    @Test
    fun outOfBounds() {
        val list = create<Int>(10)
        assertFailsWith<IndexOutOfBoundsException> { list[0] }
        list.add(1)
        assertEquals(1, list[0])
        assertFailsWith<IndexOutOfBoundsException> { list[1] }
        assertFailsWith<IndexOutOfBoundsException> { list[-1] }
    }

    @Test
    fun nullElements() {
        val list = create<String?>(4)
        repeat(100) {
            list.add(if (it % 2 == 0) null else "$it")
        }
        repeat(100) {
            if (it % 2 == 0) {
                assertNull(list[it])
            } else {
                assertEquals("$it", list[it])
            }
        }
    }

    @Test
    fun clear() {
        val list = create<Int>(10)
        repeat(1_000) { list.add(it) }
        list.clear()
        assertEquals(0, list.size)
        assertFailsWith<IndexOutOfBoundsException> { list[0] }
        repeat(1_000) { assertEquals(it, list.add(-it)) }
        repeat(1_000) { assertEquals(-it, list[it]) }
    }

    /**
     * Oversubscribes the CPU with writers, so threads are regularly preempted in the middle of an `add` while other
     *  threads grow the list. Every element has to end up at the index its `add` returned, and has to be readable
     *  immediately after its `add` returned.
     */
    @Test
    fun concurrentWriters() {
        val threads = Runtime.getRuntime().availableProcessors() * 4
        val count = 5_000
        repeat(50) { run ->
            // small initial capacity, so many resizes / segment allocations happen
            val list = create<Int>(1)
            val indices = Array(threads) { IntArray(count) }
            val failure = AtomicReference<Throwable>()
            val start = CyclicBarrier(threads)
            List(threads) { threadId ->
                thread {
                    try {
                        start.await()
                        repeat(count) { i ->
                            val value = threadId * count + i
                            val index = list.add(value)
                            indices[threadId][i] = index
                            // must be visible right away, even if another thread is resizing
                            assertEquals(value, list[index], "Element not readable right after being added")
                        }
                    } catch (t: Throwable) {
                        failure.compareAndSet(null, t)
                    }
                }
            }.forEach { it.join() }
            failure.get()?.let { fail("Writer failed during run $run", it) }

            assertEquals(threads * count, list.size)
            val seen = BooleanArray(threads * count)
            for (threadId in 0 ..< threads) {
                for (i in 0 ..< count) {
                    val index = indices[threadId][i]
                    if (seen[index]) {
                        fail("Index $index was returned twice during run $run")
                    }
                    seen[index] = true
                    assertEquals(threadId * count + i, list[index], "Wrong element at index $index during run $run")
                }
            }
        }
    }

    /**
     * Readers polling valid indices whilst writers are appending: we expect valid elements every time, even
     *  if the `add` for that index is still in progress (in which case the read waits for it to complete).
     */
    @Test
    fun concurrentReadersAndWriters() {
        val writers = Runtime.getRuntime().availableProcessors() * 2
        val readers = 4
        val count = 20_000
        // every writer adds 0 ..< count, so readers can validate the range of what they see
        val list = create<Long>(1)
        val done = AtomicBoolean(false)
        val failure = AtomicReference<Throwable>()
        val writerThreads = List(writers) {
            thread {
                try {
                    repeat(count) {
                        list.add(it.toLong())
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
        }
        val readerThreads = List(readers) { seed ->
            thread {
                val random = Random(seed)
                try {
                    while (!done.get()) {
                        val size = list.size
                        if (size == 0) {
                            // can't read anything yet
                            continue
                        }
                        val index = random.nextInt(size)
                        val value = list[index]
                        if (value !in 0L ..< count) {
                            fail("Read unexpected value $value at index $index")
                        }
                    }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
        }
        writerThreads.forEach { it.join() }
        done.set(true)
        readerThreads.forEach { it.join() }
        failure.get()?.let { fail("A thread failed", it) }
        assertEquals(writers * count, list.size)
        // every writer wrote 0 ..< count exactly once
        val occurrences = IntArray(count)
        repeat(list.size) { occurrences[list[it].toInt()]++ }
        occurrences.forEachIndexed { value, n -> assertEquals(writers, n, "Occurrences of $value") }
    }

    /**
     * An index whose `add` never completes should not block a `get` forever, but fail after the configured timeout
     */
    @Test
    fun getTimesOutOnUnwrittenIndex() {
        val timeout = 200.milliseconds
        val list = create<Int>(10, waitTimeout = timeout)
        list.add(0)
        val unwritten = claimIndexWithoutWriting(list)
        list.add(2)
        // the surrounding elements remain readable
        assertEquals(0, list[0])
        assertEquals(2, list[2])
        val start = TimeSource.Monotonic.markNow()
        val failure = assertFailsWith<IllegalStateException> { list[unwritten] }
        val waited = start.elapsedNow()
        assertTrue(waited >= timeout, "Only waited $waited")
        assertContains(failure.message!!, "index $unwritten")
    }

    /**
     * A `get` waiting on an index should stop waiting once a `clear` makes that index invalid
     */
    @Test
    fun waitingGetStopsOnClear() {
        val list = create<Int>(10)
        val unwritten = claimIndexWithoutWriting(list)
        val result = AtomicReference<Throwable>()
        val reader = thread {
            try {
                list[unwritten]
            } catch (t: Throwable) {
                result.set(t)
            }
        }
        // giving the reader some time to start waiting
        Thread.sleep(100)
        assertTrue(reader.isAlive, "Reader should be waiting for the element")
        list.clear()
        reader.join(5_000)
        assertFalse(reader.isAlive, "Reader is still waiting after the list was cleared")
        assertIs<IndexOutOfBoundsException>(result.get())
    }

}

class SegmentedConcurrentListTest : ConcurrentSimpleListTest() {

    override fun <T> create(initialCapacity: Int, waitTimeout: Duration): SimpleList<T> =
        SegmentedConcurrentList(initialCapacity, waitTimeout)

    override fun claimIndexWithoutWriting(list: SimpleList<*>): Int =
        (list as SegmentedConcurrentList<*>).claimIndexWithoutWriting()

    /**
     * Segments are allocated by whichever `add` needs them first, so additions never depend on another `add` having
     *  completed, not even one that claimed the first index of a segment
     */
    @Test
    fun addDoesNotDependOnFailedAdds() {
        val list = SegmentedConcurrentList<Int>(8, waitTimeout = 200.milliseconds)
        val added = mutableListOf<Int>()
        repeat(10_000) {
            // regularly claiming indices without writing them, covering the start of every segment
            if (it % 8 == 0) {
                claimIndexWithoutWriting(list)
            } else {
                added += list.add(it)
            }
        }
        added.forEach { assertEquals(it, list[it]) }
    }

}

class CopyOnGrowConcurrentListTest : ConcurrentSimpleListTest() {

    override fun <T> create(initialCapacity: Int, waitTimeout: Duration): SimpleList<T> =
        CopyOnGrowConcurrentList(initialCapacity, waitTimeout)

    override fun claimIndexWithoutWriting(list: SimpleList<*>): Int =
        (list as CopyOnGrowConcurrentList<*>).claimIndexWithoutWriting()

    /**
     * The `add` that claims the first index beyond the current capacity is responsible for growing the list; if it
     *  fails, subsequent additions should not wait forever, but fail after the configured timeout
     */
    @Test
    fun addTimesOutWhenGrowthFails() {
        val timeout = 200.milliseconds
        val list = CopyOnGrowConcurrentList<Int>(1, waitTimeout = timeout)
        list.add(0)
        // claims index 1, the first index beyond the capacity, without ever growing the list
        claimIndexWithoutWriting(list)
        val start = TimeSource.Monotonic.markNow()
        val failure = assertFailsWith<IllegalStateException> { list.add(2) }
        val waited = start.elapsedNow()
        assertTrue(waited >= timeout, "Only waited $waited")
        assertContains(failure.message!!, "index 2")
        // elements added before the failure remain readable
        assertEquals(0, list[0])
    }

}
