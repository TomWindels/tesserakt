import dev.tesserakt.rdf.types.EncodingContextPriority
import dev.tesserakt.rdf.types.MutableEncodingContext
import dev.tesserakt.rdf.types.Quad
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

class ConcurrentEncodingContextTest {

    @Test
    fun prioritizeEncodePerformance() = concurrentEncoding(EncodingContextPriority.PrioritizeEncodePerformance)

    @Test
    fun prioritizeDecodePerformance() = concurrentEncoding(EncodingContextPriority.PrioritizeDecodePerformance)

    /**
     * Many threads encoding overlapping sets of terms, every term should get a single ID
     */
    private fun concurrentEncoding(priority: EncodingContextPriority) {
        val threads = Runtime.getRuntime().availableProcessors() * 2
        val terms = List(20_000) { Quad.NamedTerm("http://example.org/term_$it") }
        val context = MutableEncodingContext {
            concurrent = true
            initialCapacity = 1
            this.priority = priority
        }
        val encoded = Array(threads) { IntArray(terms.size) }
        val failure = AtomicReference<Throwable>()
        val start = CyclicBarrier(threads)
        List(threads) { t ->
            thread {
                try {
                    start.await()
                    // every thread visits all terms, in a different order, so the same term is encoded concurrently
                    val order = terms.indices.shuffled(Random(t))
                    order.forEach { i ->
                        val id = context.encode(terms[i])
                        encoded[t][i] = id
                        assertEquals(terms[i], context.decode(id), "Term not decodable right after being encoded")
                    }
                } catch (e: Throwable) {
                    failure.compareAndSet(null, e)
                }
            }
        }.forEach { it.join() }
        failure.get()?.let { fail("An encoding thread failed", it) }
        terms.indices.forEach { i ->
            val id = encoded[0][i]
            (1 ..< threads).forEach { t ->
                assertEquals(id, encoded[t][i], "Term ${terms[i]} received different IDs")
            }
            assertEquals(terms[i], context.decode(id))
        }
        assertEquals(terms.size, terms.indices.map { encoded[0][it] }.toSet().size, "IDs are not unique")
    }

}
