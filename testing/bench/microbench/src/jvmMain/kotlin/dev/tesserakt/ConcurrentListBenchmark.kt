package dev.tesserakt

import dev.tesserakt.concurrent.CopyOnGrowConcurrentList
import dev.tesserakt.concurrent.SegmentedConcurrentList
import dev.tesserakt.concurrent.SimpleConcurrentList
import dev.tesserakt.util.SimpleList
import kotlinx.benchmark.*
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Compares the concurrent [SimpleList] implementations.
 *
 * `simple` is the original [SimpleConcurrentList], included as a performance reference only: it can lose elements
 *  when used concurrently.
 *
 * Run using `./gradlew :testing:bench:microbench:jvmConcurrentListBenchmark`
 */
@State(Scope.Benchmark)
class ConcurrentListBenchmark {

    @Param("simple", "segmented", "copyOnGrow")
    var implementation: String = ""

    @Param("1", "4", "8")
    var threads: Int = 1

    private lateinit var executor: ExecutorService

    /** A pre-filled list, used by [get] */
    private lateinit var filled: SimpleList<Int>

    @Setup
    fun setup() {
        executor = Executors.newFixedThreadPool(threads)
        filled = create()
        repeat(ELEMENTS) { filled.add(it) }
    }

    @TearDown
    fun teardown() {
        executor.shutdownNow()
    }

    /**
     * Adds [ELEMENTS] elements to a new list, spread across [threads] threads, starting from a small initial
     *  capacity so the cost of growing the list is included.
     */
    @Benchmark
    fun add(): Int {
        val list = create()
        if (threads == 1) {
            repeat(ELEMENTS) { list.add(it) }
        } else {
            val perThread = ELEMENTS / threads
            executor.invokeAll(List(threads) { Callable { repeat(perThread) { list.add(it) } } })
                .forEach { it.get() }
        }
        return list.size
    }

    /**
     * Reads every element of a pre-filled list of [ELEMENTS] elements, spread across [threads] threads.
     */
    @Benchmark
    fun get(): Long {
        val list = filled
        if (threads == 1) {
            return sum(list, 0, ELEMENTS)
        }
        val perThread = ELEMENTS / threads
        return executor.invokeAll(List(threads) { t -> Callable { sum(list, t * perThread, (t + 1) * perThread) } })
            .sumOf { it.get() }
    }

    private fun sum(list: SimpleList<Int>, from: Int, until: Int): Long {
        var sum = 0L
        for (i in from ..< until) {
            sum += list[i]
        }
        return sum
    }

    private fun create(): SimpleList<Int> = when (implementation) {
        "simple" -> SimpleConcurrentList(INITIAL_CAPACITY)
        "segmented" -> SegmentedConcurrentList(INITIAL_CAPACITY)
        "copyOnGrow" -> CopyOnGrowConcurrentList(INITIAL_CAPACITY)
        else -> throw IllegalArgumentException("Unknown implementation `$implementation`")
    }

    private companion object {
        const val ELEMENTS = 1_000_000
        const val INITIAL_CAPACITY = 16
    }

}
